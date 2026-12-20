package app.versta.translate.core.model

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.versta.translate.adapter.outbound.DefaultTransliteratorFactory
import app.versta.translate.adapter.outbound.Transliteration
import app.versta.translate.adapter.outbound.TransliteratorFactory
import app.versta.translate.core.entity.AutoDetectLanguage
import app.versta.translate.core.entity.Language
import app.versta.translate.core.entity.LanguageOptionPair
import app.versta.translate.core.entity.LanguagePair
import app.versta.translate.core.entity.PivotPairModelFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

@OptIn(FlowPreview::class)
class TextTranslationViewModel(
    private val translationViewModel: TranslationRunner,
    private val languageViewModel: TranslationLanguageProvider,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val transliteratorFactory: TransliteratorFactory = DefaultTransliteratorFactory,
) : ViewModel() {
    private val _loadingProgress = MutableStateFlow<LoadingProgress>(LoadingProgress.Idle)
    val loadingProgress: Flow<LoadingProgress> = _loadingProgress.asStateFlow().sample(10)

    private val _input = MutableStateFlow("")
    val input = _input

    private val _inputTransliteration = MutableStateFlow("")
    val inputTransliteration = _inputTransliteration

    private val _intermediate = MutableStateFlow("")
    val intermediate = _intermediate

    private val _translated = MutableStateFlow("")
    val translated = _translated

    private val _translateOnInput = MutableStateFlow(false)
    val translateOnInput = _translateOnInput

    private val _translatedTransliteration = MutableStateFlow("")
    val translatedTransliteration = _translatedTransliteration

    private val _languageOptions = languageViewModel.languageOptions.distinctUntilChanged()
    private val _languages = languageViewModel.languagePair.distinctUntilChanged()

    private var _inputTransliterator: Transliteration? = null
    private var _translationTransliterator: Transliteration? = null
    private var _transliteratorTargetCode: String? = null

    private val _inputRevision = MutableStateFlow(0L)
    private val _swapPending = MutableStateFlow(false)
    private val _resultRevision = MutableStateFlow(0L)

    /** Monotonic identity of the currently displayed translation result. */
    val resultRevision = _resultRevision.asStateFlow()

    @VisibleForTesting
    internal fun installedTransliteratorTarget(): String? = _transliteratorTargetCode

    @VisibleForTesting
    internal fun installedTransliterator(): Transliteration? = _translationTransliterator

    private var requestSequence = 0L
    private var transliteratorRevision = 0L
    private var observedDirection: DirectionKey? = null
    private var observedOptions: LanguageOptionPair? = null
    private var hasObservedDirection = false
    private var publishedDirection: DirectionKey? = null
    private var loadedTargetCode: String? = null
    private var activeSwapId = 0L

    private var pendingPromotion: PendingPromotion? = null
    private var pendingSwapCompleted = false
    private var pendingSwapObserved = false
    private var swapBaseline: DirectionKey? = null
    private var swapTapCount = 0
    private var swapSettledCount = 0
    private var swapCommittedCount = 0
    private var swapSessionStartId = 0L
    private var latestSelection: Selection? = null
    private val echo = SwapEcho()

    private var reservedTargetRequest: Long = -1L
    private var reservedTargetCode: String? = null
    private var retriedRequest: Long = -1L

    private val autoDetection = languageViewModel.autoDetection

    private val selection: Flow<Selection> =
        combine(
            _languageOptions,
            _languages,
            autoDetection,
            _inputRevision,
            _swapPending,
        ) { options, pair, detection, inputRevision, swapPending ->
            Selection(options, pair, detection, inputRevision, swapPending)
        }

    /**
     * Reserve a request synchronously at the user trigger so delayed retries and
     * availability prompts keep the original identity. Returns null when the text
     * is empty or no longer matches the live input.
     */
    fun reserveTranslation(text: String): Long? {
        if (text.isEmpty() || text != _input.value) {
            return null
        }

        pendingPromotion = null
        val request = newRequest()
        // Only one request can be current, so keep just its reservation instead
        // of growing a map on every submit in this application-scoped view model.
        reservedTargetRequest = request
        reservedTargetCode = observedOptions?.target?.normalizedCode
        echo.start(request)
        clearDerived()
        return request
    }

    fun isRequestCurrent(request: Long): Boolean = isCurrent(request)

    fun translate(text: String) {
        val request = reserveTranslation(text) ?: return
        translate(text, request)
    }

    fun translate(
        text: String,
        request: Long,
    ) {
        if (!isCurrent(request)) {
            return
        }

        viewModelScope.launch {
            when (val prepared = prepare(text, request)) {
                is Prepared.Ready -> {
                    executeTranslate(text, request, prepared)
                }

                is Prepared.Unavailable -> {
                    abandonRequest(request)
                    reportUnavailable(prepared.options, prepared.pair)
                }

                Prepared.Stale -> {
                    abandonRequest(request)
                }
            }
        }
    }

    /**
     * Submission entry point for the UI. Resolves availability for the submitted
     * input's ordered pair and, when prompting is allowed and no model is
     * installed, reports [SubmitResult.ModelUnavailable] instead of surfacing an
     * error. A retry is consumed at most once per request.
     */
    suspend fun submitTranslation(
        text: String,
        request: Long,
        allowPrompt: Boolean,
    ): SubmitResult {
        if (!allowPrompt && !consumeRetry(request)) {
            return SubmitResult.DuplicateRetry
        }

        return when (val prepared = prepare(text, request)) {
            is Prepared.Ready -> {
                if (executeTranslate(text, request, prepared)) {
                    SubmitResult.Started
                } else {
                    SubmitResult.Stale
                }
            }

            is Prepared.Unavailable -> {
                if (!allowPrompt) {
                    // The single retry still could not resolve a model; surface
                    // the recoverable error instead of failing silently.
                    abandonRequest(request)
                    reportUnavailable(prepared.options, prepared.pair)
                }
                SubmitResult.ModelUnavailable
            }

            Prepared.Stale -> {
                SubmitResult.Stale
            }
        }
    }

    private suspend fun prepare(
        text: String,
        request: Long,
    ): Prepared {
        if (!isCurrent(request) || text != _input.value) {
            return Prepared.Stale
        }

        val reservedTarget =
            reservedTargetCode.takeIf { reservedTargetRequest == request }
        val settled =
            selection.first { snapshot ->
                !isCurrent(request) || (isResolved(snapshot) && !snapshot.swapPending)
            }

        return when {
            !isCurrent(request) -> {
                Prepared.Stale
            }

            reservedTarget != null && settled.options?.target?.normalizedCode != reservedTarget -> {
                // The target moved after the trigger; never steer this request to a
                // different target while its auto detection is still resolving.
                abandonRequest(request)
                Prepared.Stale
            }

            else -> {
                resolvePrepared(settled, request)
            }
        }
    }

    private suspend fun resolvePrepared(
        settled: Selection,
        request: Long,
    ): Prepared {
        val direction = directionOf(settled)
        val pair = settled.pair
        if (direction == null || pair == null) {
            return Prepared.Unavailable(settled.options, pair)
        }

        val files = languageViewModel.modelFilesFor(pair)
        return when {
            !isCurrent(request) -> {
                Prepared.Stale
            }

            files == null -> {
                Prepared.Unavailable(settled.options, pair)
            }

            else -> {
                Prepared.Ready(
                    pair = pair,
                    files = files,
                    direction = direction,
                    autoDetect = settled.options?.source is AutoDetectLanguage,
                )
            }
        }
    }

    private suspend fun executeTranslate(
        text: String,
        request: Long,
        prepared: Prepared.Ready,
    ): Boolean {
        if (!isCurrent(request)) {
            return false
        }

        if (prepared.autoDetect) {
            withContext(workerDispatcher) {
                translationViewModel.load(prepared.files, prepared.pair)
            }
        }

        return if (!isCurrent(request)) {
            false
        } else {
            val output =
                withContext(workerDispatcher) {
                    translationViewModel.translate(text, prepared.pair)
                }

            if (isCurrent(request)) {
                setTranslation(request, output, prepared.direction)
            }

            // The transliteration inside setTranslation may suspend; recheck so a
            // stale submission never reports Started (which would expand the
            // legacy sheet or fire the UI callback for obsolete work).
            if (isCurrent(request) && text == _input.value) {
                true
            } else {
                abandonRequest(request)
                false
            }
        }
    }

    private fun consumeRetry(request: Long): Boolean {
        if (!isCurrent(request) || retriedRequest == request) {
            return false
        }

        retriedRequest = request
        return true
    }

    private fun transliterateInput(text: String) {
        if (text.isEmpty()) {
            _inputTransliteration.value = ""
            return
        }

        val transliterator =
            _inputTransliterator?.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q }
                ?: return
        val request = requestSequence

        viewModelScope.launch {
            val transliteration =
                withContext(workerDispatcher) {
                    transliterator.transliterate(text)
                }

            if (isCurrent(request)) {
                _inputTransliteration.value = transliteration
            }
        }
    }

    private suspend fun setTranslation(
        request: Long,
        text: String,
        direction: DirectionKey,
    ) {
        if (!isCurrent(request)) {
            return
        }

        if (echo.finish(request)) {
            // The pair moved away from the committed direction while this
            // request's inference was running: a real choice, not a delayed
            // echo. Adopt it instead of publishing a stale direction.
            latestSelection?.let { resolveDirection(it) }
            if (isCurrent(request)) {
                invalidateDirection()
            }
            return
        }

        _translated.value = text
        _translatedTransliteration.value = ""
        publishedDirection = direction
        _resultRevision.value += 1

        val targetCode = direction.target
        _translationTransliterator
            ?.takeIf { _transliteratorTargetCode == targetCode }
            ?.let { transliterator ->
                val transliteration =
                    withContext(workerDispatcher) {
                        transliterator.transliterate(text)
                    }

                if (isCurrent(request) && _transliteratorTargetCode == targetCode) {
                    _translatedTransliteration.value = transliteration
                }
            }
    }

    /**
     * Set the input.
     */
    fun setInput(text: String) {
        if (text != _input.value) {
            pendingPromotion = null
            _input.value = text
            val revision = incrementInputRevision()
            newRequest()
            clearDerived()
            _inputTransliteration.value = ""
            transliterateInput(text)
            languageViewModel.setAutoDetectInput(text, revision)
            return
        }

        languageViewModel.setAutoDetectInput(text, _inputRevision.value)
    }

    /**
     * Clear the input.
     */
    fun clearInput() {
        pendingPromotion = null
        _input.value = ""
        val revision = incrementInputRevision()
        newRequest()
        clearDerived()
        _inputTransliteration.value = ""
        languageViewModel.setAutoDetectInput("", revision)
    }

    /**
     * Clear the translation.
     */
    fun clearTranslation() {
        pendingPromotion = null
        newRequest()
        clearDerived()
    }

    /**
     * Enable or disable automatic translation on input.
     */
    fun setTranslateOnInput(value: Boolean) {
        _translateOnInput.value = value
    }

    /**
     * Snapshot the current result before a legacy language swap and clear the
     * stale output. Promotion happens only after a successful swap and an
     * observed exact reversal.
     */
    fun beginLanguageSwap(promote: Boolean = true): Long {
        val direction = publishedDirection
        val output = _translated.value
        val live = observedDirection ?: publishedDirection

        if (_swapPending.value) {
            // A second tap before the first swap is observed must not reuse the
            // same baseline, and any pre-swap output can no longer be promoted.
            // The session keeps every tap and completion so settlement can be
            // derived from the writes that actually committed, not tap parity.
            pendingPromotion = null
        } else {
            pendingPromotion =
                if (promote && direction != null && output.isNotEmpty()) {
                    PendingPromotion(
                        output = output,
                        expectedSource = direction.target,
                        expectedTarget = direction.source,
                    )
                } else {
                    null
                }
            swapBaseline = live
            swapTapCount = 0
            swapSettledCount = 0
            swapCommittedCount = 0
            swapSessionStartId = activeSwapId + 1
        }
        swapTapCount += 1
        pendingSwapCompleted = false
        pendingSwapObserved = false
        activeSwapId += 1
        newRequest()
        clearDerived()
        _inputTransliteration.value = ""
        _swapPending.value = true
        return activeSwapId
    }

    /**
     * Report the result of a legacy language swap, scoped to the session opened
     * by [beginLanguageSwap]. Settles from the writes that committed: a
     * superseded failure still counts, so a later success cannot be compared
     * against tap parity that includes a write which never happened. Promotion
     * requires both a success and an observed exact reversal, in either order.
     */
    fun completeLanguageSwap(
        swapId: Long,
        success: Boolean,
    ) {
        if (!_swapPending.value || swapId < swapSessionStartId) {
            return
        }

        swapSettledCount = minOf(swapSettledCount + 1, swapTapCount)
        if (success) {
            swapCommittedCount += 1
        }

        if (swapId != activeSwapId) {
            // A superseded callback still counts above, but only the latest
            // operation may settle the session. When this callback completes the
            // batch after the latest one already reported, re-evaluate against
            // the latest coherent selection so out-of-order completions cannot
            // leave the swap stuck.
            if (swapSettledCount >= swapTapCount && pendingSwapCompleted) {
                latestSelection?.let { resolvePendingSwap(it) }
            }
            return
        }

        if (!success) {
            pendingPromotion = null
        }

        pendingSwapCompleted = true
        // A superseded extra tap can flip the expected direction back to the
        // current selection, and a conflated flow then emits nothing because
        // neither swapPending nor the pair changed. Re-evaluate settlement
        // explicitly against the latest coherent selection while still pending
        // so the swap never stays unresolved and blocks later submissions.
        if (_swapPending.value) {
            latestSelection?.let { resolvePendingSwap(it) }
        }
        promoteIfReady()
    }

    /**
     * Copy the translated text.
     */
    fun copyTranslatedText(context: Context) {
        val text = _translated.value
        if (text.isEmpty()) {
            return
        }

        viewModelScope.launch {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("Translated text", text)
            clipboard.setPrimaryClip(clip)
        }
    }

    /**
     * Share the translated text.
     */
    fun shareTranslatedText(context: Context) {
        val text = _translated.value
        if (text.isEmpty()) {
            return
        }

        viewModelScope.launch {
            val shareIntent =
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }

            val chooser = Intent.createChooser(shareIntent, "Share this translation")
            context.startActivity(chooser, null)
        }
    }

    /**
     * Load the transliterator for the current target language. Only the latest
     * requested direction may install its adapter.
     */
    fun load(languages: LanguagePair) {
        val targetCode = languages.target.normalizedCode
        val revision = ++transliteratorRevision

        // Retire the previous adapter immediately: a translation published in the
        // new direction must never transliterate with the old target while the new
        // adapter is still being constructed.
        _translationTransliterator = null
        _transliteratorTargetCode = targetCode

        viewModelScope.launch {
            _loadingProgress.value = LoadingProgress.InProgress

            try {
                val transliterator =
                    withContext(workerDispatcher) {
                        transliteratorFactory.create(languages.target.locale)
                    }

                if (revision != transliteratorRevision) {
                    return@launch
                }

                if (transliterator == null) {
                    _loadingProgress.value = LoadingProgress.Completed
                    return@launch
                }

                _translationTransliterator = transliterator
                _transliteratorTargetCode = targetCode
                _loadingProgress.value = LoadingProgress.Completed
            } catch (e: Exception) {
                if (revision != transliteratorRevision) {
                    return@launch
                }

                // Never reuse a retired adapter for a different target after a
                // failed load.
                _translationTransliterator = null
                Timber.tag(TAG).e(e)
                _loadingProgress.value = LoadingProgress.Error(e)
            }
        }
    }

    private fun observeLanguages() {
        viewModelScope.launch {
            selection.distinctUntilChanged().collect { snapshot ->
                latestSelection = snapshot
                val pair = snapshot.pair
                if (pair != null && pair.target.normalizedCode != loadedTargetCode) {
                    loadedTargetCode = pair.target.normalizedCode
                    load(pair)
                }

                observedOptions = snapshot.options

                if (isDetectionPending(snapshot)) {
                    // The current input is waiting for its own auto detection.
                    // The edit already invalidated the old result, so mark the
                    // direction unsettled without clearing again.
                    observedDirection = null
                    return@collect
                }

                if (snapshot.swapPending) {
                    resolvePendingSwap(snapshot)
                    return@collect
                }

                if (echo.consume(snapshot)) {
                    // A just-settled multi-tap swap can emit the other toggle
                    // direction while the last committed write propagates; the
                    // reserved request must survive that echo.
                    return@collect
                }

                resolveDirection(snapshot)
            }
        }
    }

    /**
     * A legacy swap is unresolved; never publish, clear, or promote against the
     * stale direction. Settlement is derived from the writes that actually
     * committed once every tap reports, never from tap parity alone: the latest
     * tap can fail while an earlier one committed. Release only on a coherent
     * committed direction, a third direction after every write settled, or a
     * missing baseline once every write settled.
     */
    private fun resolvePendingSwap(snapshot: Selection) {
        val swapDirection = coherenceOf(snapshot) ?: return
        rememberObservedReverse(swapDirection)

        // A swap is authoritative only once every tap's write has reported.
        // Before that the pair may still be the pre-write baseline even though
        // the latest callback has returned, so releasing would start stale work.
        if (swapSettledCount >= swapTapCount) {
            val expected = swapBaseline?.let { expectedCommittedSwapDirection(it, swapCommittedCount) }
            if (swapReleases(swapDirection, expected)) {
                settleSwap(swapDirection, expected)
            }
        }
    }

    private fun rememberObservedReverse(swapDirection: DirectionKey) {
        val baseline = swapBaseline ?: return
        if (swapDirection.matches(reverseOf(baseline))) {
            // Remember the reverse even when the swap is not settled yet, so a
            // success arriving afterwards can promote in either order.
            pendingSwapObserved = true
        }
    }

    /**
     * Whether the latest coherent selection and the committed writes now agree
     * on an authoritative direction: the expected committed direction, a
     * missing baseline after every write, or a third direction once the latest
     * callback completed.
     */
    private fun swapReleases(
        direction: DirectionKey,
        expected: DirectionKey?,
    ): Boolean =
        when {
            swapBaseline == null -> {
                pendingPromotion = null
                pendingSwapCompleted
            }

            expected != null && direction.matches(expected) -> {
                pendingSwapCompleted
            }

            pendingSwapCompleted && isThirdDirection(direction) -> {
                // A direct target choice supersedes the reverse after the swap
                // settled; release without promoting pre-swap output.
                pendingPromotion = null
                true
            }

            else -> {
                false
            }
        }

    /**
     * Record the settled direction and the transient echo it may still emit.
     * The echo is tolerated only while the reservation made during the swap is
     * still in flight and at least two writes committed, because only then can a
     * delayed intermediate reversal appear; once that request publishes or a
     * newer one starts, a reverse is a genuine selection.
     */
    private fun settleSwap(
        direction: DirectionKey,
        expected: DirectionKey?,
    ) {
        observedDirection = direction
        hasObservedDirection = true
        echo.arm(direction, expected, swapCommittedCount, requestSequence)
        swapBaseline = null
        swapTapCount = 0
        swapSettledCount = 0
        swapCommittedCount = 0
        _swapPending.value = false
    }

    /**
     * A coherent direction outside the original pair and its reverse means a
     * direct selection replaced the swap; only then may it settle the swap.
     */
    private fun isThirdDirection(direction: DirectionKey): Boolean {
        val baseline = swapBaseline ?: return false
        val reverse = reverseOf(baseline)
        return !direction.matches(baseline) && !direction.matches(reverse)
    }

    private fun resolveDirection(snapshot: Selection) {
        val direction = coherenceOf(snapshot)

        when {
            direction == null -> {
                if (hasObservedDirection && observedDirection != null) {
                    observedDirection = null
                    invalidateDirection()
                }
            }

            !hasObservedDirection -> {
                hasObservedDirection = true
                observedDirection = direction
                handlePromotion(direction)
            }

            // A selection transition has settled; allow a request made after
            // that change to proceed with the new direction.
            observedDirection == null -> {
                observedDirection = direction
                handlePromotion(direction)
            }

            direction == observedDirection -> {
                handlePromotion(direction)
            }

            else -> {
                observedDirection = direction
                invalidateDirection()
                handlePromotion(direction)
            }
        }
    }

    private fun handlePromotion(direction: DirectionKey) {
        val pending = pendingPromotion ?: return

        if (direction.matches(pending)) {
            pendingSwapObserved = true
            promoteIfReady()
            return
        }

        discardPromotion()
    }

    private fun promoteIfReady() {
        val pending = pendingPromotion ?: return
        if (!pendingSwapCompleted || !pendingSwapObserved) {
            return
        }

        discardPromotion()
        _input.value = pending.output
        _inputTransliteration.value = ""
        val revision = incrementInputRevision()
        newRequest()
        clearDerived()
        languageViewModel.setAutoDetectInput(pending.output, revision)
        transliterateInput(pending.output)
    }

    private fun invalidateDirection() {
        newRequest()
        clearDerived()
        _inputTransliteration.value = ""
    }

    private fun discardPromotion() {
        pendingPromotion = null
    }

    private fun newRequest(): Long {
        requestSequence += 1
        echo.reset()
        return requestSequence
    }

    private fun abandonRequest(request: Long) {
        echo.abandon(request)
    }

    private fun incrementInputRevision(): Long {
        _inputRevision.value += 1
        return _inputRevision.value
    }

    private fun isCurrent(request: Long): Boolean = request == requestSequence

    private fun clearDerived() {
        _intermediate.value = ""
        _translated.value = ""
        _translatedTransliteration.value = ""
        publishedDirection = null
        _resultRevision.value += 1
    }

    private fun reportUnavailable(
        options: LanguageOptionPair?,
        pair: LanguagePair?,
    ) {
        val error = LanguageModelUnavailableException()
        Timber.tag(TAG).w("Translation unavailable (options=$options, pair=$pair)")
        _loadingProgress.value = LoadingProgress.Error(error)
        translationViewModel.setTranslationError(error)
    }

    init {
        observeLanguages()
    }

    companion object {
        private val TAG = TextTranslationViewModel::class.java.simpleName
    }
}

/**
 * Outcome of [TextTranslationViewModel.submitTranslation]. The UI only prompts
 * for a download on [ModelUnavailable] when it is the first (prompting) attempt;
 * retries are consumed at most once per request.
 */
sealed interface SubmitResult {
    data object Started : SubmitResult

    data object Stale : SubmitResult

    data object ModelUnavailable : SubmitResult

    data object DuplicateRetry : SubmitResult
}

/**
 * Raised as [LoadingProgress.Error] and [TranslationRunner.setTranslationError]
 * when a translation is requested without an installed model (or resolvable
 * language pair), so callers never observe a silent no-op.
 */
class LanguageModelUnavailableException :
    Exception(
        "No language model installed for the selected language pair",
    )

private data class Selection(
    val options: LanguageOptionPair?,
    val pair: LanguagePair?,
    val detection: AutoDetection,
    val inputRevision: Long,
    val swapPending: Boolean,
)

private data class DirectionKey(
    val source: String,
    val target: String,
    val pair: String,
)

private class SettledSelection(
    val authoritative: DirectionKey,
    val transient: DirectionKey,
    val request: Long,
) {
    var sawTransient: Boolean = false
}

private fun isDetectionPending(snapshot: Selection): Boolean {
    val source = snapshot.options?.source
    return source is AutoDetectLanguage && snapshot.detection.revision != snapshot.inputRevision
}

private fun isResolved(snapshot: Selection): Boolean {
    val options = snapshot.options ?: return true

    return when {
        isDetectionPending(snapshot) -> {
            false
        }

        snapshot.pair == null -> {
            // Auto detection succeeded for this revision but the pair flow
            // has not caught up yet; wait instead of reporting the model as
            // unavailable.
            !(options.source is AutoDetectLanguage && snapshot.detection.language != null)
        }

        else -> {
            coherenceOf(snapshot) != null
        }
    }
}

private fun directionOf(snapshot: Selection): DirectionKey? {
    if (isDetectionPending(snapshot)) {
        return null
    }

    return coherenceOf(snapshot)
}

private fun coherenceOf(snapshot: Selection): DirectionKey? {
    val options = snapshot.options
    val pair = snapshot.pair
    if (options == null || pair == null) {
        return null
    }

    val sourceMatches =
        when (val source = options.source) {
            is AutoDetectLanguage -> {
                pair.source.normalizedCode == snapshot.detection.language?.normalizedCode
            }

            is Language -> {
                source.normalizedCode == pair.source.normalizedCode
            }

            else -> {
                false
            }
        }

    // Use registry-normalized codes to match the transliterator adapter, so
    // script/region variants (zh_hant vs zh) keep distinct identities.
    return if (options.target.normalizedCode == pair.target.normalizedCode && sourceMatches) {
        DirectionKey(
            source = pair.source.normalizedCode,
            target = pair.target.normalizedCode,
            pair = pair.id,
        )
    } else {
        null
    }
}

private fun expectedCommittedSwapDirection(
    baseline: DirectionKey,
    committedCount: Int,
): DirectionKey = if (committedCount % 2 == 1) reverseOf(baseline) else baseline

private fun reverseOf(direction: DirectionKey): DirectionKey =
    DirectionKey(
        source = direction.target,
        target = direction.source,
        pair = "",
    )

private data class PendingPromotion(
    val output: String,
    val expectedSource: String,
    val expectedTarget: String,
)

private sealed interface Prepared {
    data class Ready(
        val pair: LanguagePair,
        val files: PivotPairModelFiles,
        val direction: DirectionKey,
        val autoDetect: Boolean,
    ) : Prepared

    data class Unavailable(
        val options: LanguageOptionPair?,
        val pair: LanguagePair?,
    ) : Prepared

    data object Stale : Prepared
}

private fun DirectionKey.matches(pending: PendingPromotion): Boolean = source == pending.expectedSource && target == pending.expectedTarget

private fun DirectionKey.matches(other: DirectionKey): Boolean = source == other.source && target == other.target

private class SwapEcho {
    private var settledSelection: SettledSelection? = null
    private var inFlightRequest = -1L

    fun start(request: Long) {
        inFlightRequest = request
    }

    fun reset() {
        settledSelection = null
        inFlightRequest = -1L
    }

    fun abandon(request: Long) {
        if (inFlightRequest == request) {
            reset()
        }
    }

    fun arm(
        direction: DirectionKey,
        expected: DirectionKey?,
        committedCount: Int,
        requestSequence: Long,
    ) {
        settledSelection =
            expected
                ?.takeIf { direction.matches(it) }
                ?.takeIf { committedCount >= 2 }
                ?.takeIf { inFlightRequest == requestSequence }
                ?.let { SettledSelection(it, reverseOf(it), requestSequence) }
    }

    fun consume(snapshot: Selection): Boolean {
        val settled = settledSelection
        return when {
            settled == null -> {
                false
            }

            inFlightRequest != settled.request -> {
                settledSelection = null
                false
            }

            else -> {
                coherenceOf(snapshot)?.let { tolerateTransient(settled, it) } ?: false
            }
        }
    }

    private fun tolerateTransient(
        settled: SettledSelection,
        direction: DirectionKey,
    ): Boolean =
        when {
            direction.matches(settled.transient) -> {
                settled.sawTransient = true
                true
            }

            direction.matches(settled.authoritative) && settled.sawTransient -> {
                settledSelection = null
                false
            }

            !direction.matches(settled.authoritative) -> {
                settledSelection = null
                false
            }

            else -> {
                false
            }
        }

    fun finish(request: Long): Boolean {
        val settled = settledSelection
        reset()
        return settled != null && settled.request == request && settled.sawTransient
    }
}
