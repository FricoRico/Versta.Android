package app.versta.translate.core.model

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.versta.translate.adapter.inbound.DOWNLOAD_SPEECH_RECOGNITION_STATUS_INTENT
import app.versta.translate.adapter.inbound.DownloadSpeechRecognitionWorker
import app.versta.translate.adapter.outbound.ExternalSpeechRecognitionModelsRepository
import app.versta.translate.adapter.outbound.MicrophoneCaptureException
import app.versta.translate.adapter.outbound.SpeechRecognitionInference
import app.versta.translate.adapter.outbound.SpeechRecognitionRepository
import app.versta.translate.core.entity.DownloadStatus
import app.versta.translate.core.entity.ExternalSpeechRecognitionDownloadTask
import app.versta.translate.core.entity.ExternalSpeechRecognitionModelDefinition
import app.versta.translate.core.entity.ExternalSpeechRecognitionModels
import app.versta.translate.core.entity.SpeechRecognitionSegment
import app.versta.translate.core.entity.SpeechRecognitionSelection
import app.versta.translate.core.entity.selectSpeechRecognition
import app.versta.translate.core.entity.speechRecognitionLanguageCode
import app.versta.translate.core.entity.supportedLanguageIsoCodes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Outcome of [SpeechRecognitionViewModel.start]. [NotLoaded] means the
 * recognizer is not ready yet — a load is running, or a reload was kicked off
 * — and the caller may queue a retry; [MicrophoneUnavailable] means the
 * recognizer is fine but the mic could not be captured — retrying immediately
 * is pointless, so callers should surface this instead of queueing.
 * [Unavailable] means no installed pack serves the source language, so there
 * is nothing to start.
 */
enum class StartResult {
    Started,
    NotLoaded,
    MicrophoneUnavailable,
    Unavailable,
}

class SpeechRecognitionViewModel(
    context: Context,
    private val speechRecognitionRepository: SpeechRecognitionRepository,
    private val externalSpeechRecognitionModelsRepository: ExternalSpeechRecognitionModelsRepository,
    private val speechRecognitionInference: SpeechRecognitionInference,
    private val languageViewModel: LanguageViewModel,
) : ViewModel() {
    val speechRecognitionModels = externalSpeechRecognitionModelsRepository.getDefinitions().distinctUntilChanged()

    val translationLanguageIsoCodes: Flow<Set<String>> =
        languageViewModel.languageModels
            .map { models ->
                models
                    .supportedLanguageIsoCodes()
                    .mapNotNull { speechRecognitionLanguageCode(it) }
                    .toSet()
            }.distinctUntilChanged()

    private val importedModels = speechRecognitionRepository.getSpeechRecognitionModels().distinctUntilChanged()

    val speechRecognitionModelsByState =
        externalSpeechRecognitionModelsRepository
            .getDefinitionsByState(
                importedModels,
            ).distinctUntilChanged()

    /**
     * The installed pack dictation must use and the language it serves, or
     * null when the source is unset, Detect language, or not covered by any
     * installed pack. Derived from the installed packs directly rather than
     * from [speechRecognitionModelsByState], whose `installed` list needs an
     * exact catalog version match.
     */
    val selection: StateFlow<SpeechRecognitionSelection?> =
        combine(
            importedModels,
            languageViewModel.sourceLanguage.distinctUntilChanged(),
        ) { packs, source ->
            selectSpeechRecognition(packs, source)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * The speech settings list: only packs covering at least one language the
     * translation catalog offers. [speechRecognitionModelsByState] stays
     * unfiltered for the details screen.
     */
    val speechRecognitionSettingsModels: StateFlow<ExternalSpeechRecognitionModels> =
        combine(
            speechRecognitionModelsByState,
            translationLanguageIsoCodes,
        ) { models, languages ->
            models.covering(languages)
        }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, ExternalSpeechRecognitionModels())

    private val downloadManager =
        DownloadManager<ExternalSpeechRecognitionDownloadTask>(
            context = context,
            statusIntentAction = DOWNLOAD_SPEECH_RECOGNITION_STATUS_INTENT,
            workerClass = DownloadSpeechRecognitionWorker::class.java,
        )
    val downloadTasks: StateFlow<List<ExternalSpeechRecognitionDownloadTask>> =
        downloadManager.downloadTasks.asStateFlow()

    // Dictation session state, forwarded from the inference so screens depend
    // only on this ViewModel rather than reaching into the adapter layer
    // directly.
    val segments: Flow<List<SpeechRecognitionSegment>> = speechRecognitionInference.segments
    val listening: Flow<Boolean> = speechRecognitionInference.listening
    val finalizing: Flow<Boolean> = speechRecognitionInference.finalizing
    val rtf: Flow<Float?> = speechRecognitionInference.rtf
    val spectrum: Flow<FloatArray> = speechRecognitionInference.spectrum

    /**
     * Starts a dictation session for the current selection. Never starts a
     * recognizer loaded for a different pack or language, and never starts at
     * all without a selection.
     */
    fun start(scope: CoroutineScope): StartResult {
        val selected = selection.value

        return when {
            selected == null -> {
                StartResult.Unavailable
            }

            loadedSelection != selected || _speechRecognitionReadyState.value != ReadyState.Ready -> {
                // Force a reload only when no load is running: the loader is
                // idle, or its last attempt failed. Bumping the trigger while
                // a load runs makes the loader run a redundant second pass
                // after the first Ready, which can strand a queued start.
                val progress = _loadingProgress.value
                if (progress == LoadingProgress.Idle || progress is LoadingProgress.Error) {
                    invalidate()
                }
                StartResult.NotLoaded
            }

            else -> {
                try {
                    speechRecognitionInference.start(scope)
                    StartResult.Started
                } catch (e: MicrophoneCaptureException) {
                    Timber.tag(TAG).e(e, "start: microphone unavailable")
                    StartResult.MicrophoneUnavailable
                } catch (e: IllegalStateException) {
                    Timber.tag(TAG).e(e, "start: inference reported not loaded, forcing a reload")
                    invalidate()
                    StartResult.NotLoaded
                }
            }
        }
    }

    /**
     * Cuts the microphone; buffered audio keeps transcribing until
     * [finalizing] clears.
     */
    fun stop() {
        speechRecognitionInference.stop()
    }

    // Serializes load() attempts against each other. The reactive loader can
    // fire again (a rapid language swap) while a previous load is still in
    // flight.
    private val _loadMutex = Mutex()

    private val _loadingProgress = MutableStateFlow<LoadingProgress>(LoadingProgress.Idle)
    val loadingProgress: Flow<LoadingProgress> = _loadingProgress.asStateFlow()

    // What the inference is currently loaded for. Kept beside the ready state
    // so start() can reject a recognizer left over from a previous selection.
    @Volatile
    private var loadedSelection: SpeechRecognitionSelection? = null

    // The reload trigger that produced the current recognizer, so a selection
    // that changes and reverts (or the first replay of an unchanged one) does
    // not reload a pack that is still loaded.
    @Volatile
    private var appliedTrigger: Int = 0

    // Whether the recognizer is loaded and ready for start() to be called
    // immediately. Eager and reactive rather than driven by the dictation
    // button — mirrors how TranslationViewModel loads translation models as
    // soon as the language pair + files are available, so the FIRST
    // dictation attempt does not pay the full load latency.
    private val _speechRecognitionReadyState = MutableStateFlow<ReadyState>(ReadyState.NotReady)
    val speechRecognitionReadyState: StateFlow<ReadyState> = _speechRecognitionReadyState.asStateFlow()

    // Bumped by [invalidate] to force the reactive loader to re-run even when
    // its natural inputs (installed pack, source language) are unchanged.
    private val _reloadTrigger = MutableStateFlow(0)

    /**
     * Forces a reload on the next collector pass. Call when the inference is
     * observed to be unloaded despite [speechRecognitionReadyState] claiming
     * otherwise — the reload itself is cheap when the pack is genuinely still
     * resident, since [app.versta.translate.adapter.outbound.TinyAsrSpeechRecognition.load]
     * early-returns.
     */
    fun invalidate() {
        _reloadTrigger.value += 1
    }

    fun getSpeechRecognitionModelDefinition(id: String): Flow<ExternalSpeechRecognitionModelDefinition> = externalSpeechRecognitionModelsRepository.getDefinition(id).distinctUntilChanged()

    fun queueDownload(model: ExternalSpeechRecognitionModelDefinition) {
        val task =
            ExternalSpeechRecognitionDownloadTask(
                model = model,
                status = DownloadStatus.Queued,
            )
        downloadManager.queueDownload(task)
    }

    fun cancelDownload() {
        downloadManager.cancelDownload()
    }

    fun deleteSpeechRecognitionModel(id: String) {
        viewModelScope.launch {
            speechRecognitionRepository.deleteSpeechRecognitionModel(id)
        }
    }

    private data class LoadRequest(
        val selection: SpeechRecognitionSelection?,
        val trigger: Int,
    )

    /**
     * Reactively (re)loads the recognizer whenever the selection changes.
     * With no selection the loaded recognizer is released so a pack can never
     * outlive the language it serves. A replacement that keeps the same
     * language — another pack that also serves it, or an in-place update — is
     * deferred until the active session has stopped listening AND finished
     * draining, so it cannot be torn down mid-utterance. A language change is
     * a hard boundary and is applied immediately.
     */
    private suspend fun applyRequest(request: LoadRequest) {
        val selected = request.selection
        if (selected == null) {
            // Nothing may be dictated for this source. Release at once,
            // even mid-session: no pack may outlive its language. The
            // mutex keeps that close from racing a load still unwinding on
            // a native thread.
            withContext(Dispatchers.IO) {
                _loadMutex.withLock {
                    _speechRecognitionReadyState.value = ReadyState.NotReady
                    _loadingProgress.value = LoadingProgress.Idle
                    loadedSelection = null
                    speechRecognitionInference.close()
                }
            }
            return
        }

        val loaded = loadedSelection
        if (selected == loaded &&
            request.trigger == appliedTrigger &&
            _speechRecognitionReadyState.value == ReadyState.Ready
        ) {
            // The latest selection is already loaded: nothing to replace.
            return
        }

        val languageChanged = loaded != null && loaded.language != selected.language

        if (!languageChanged) {
            // Same-language replacement: closing the recognizer while it
            // listens or finalizes would cut an utterance. Both flags are
            // checked together because stop() raises finalizing just
            // before clearing listening, so either one alone can read as
            // idle across the hand-off.
            combine(
                speechRecognitionInference.listening,
                speechRecognitionInference.finalizing,
            ) { listening, finalizing -> !listening && !finalizing }
                .first { it }
        }

        load(selected)
        appliedTrigger = request.trigger
    }

    private suspend fun load(selection: SpeechRecognitionSelection) {
        withContext(Dispatchers.IO) {
            _loadMutex.withLock {
                val previous = loadedSelection
                _speechRecognitionReadyState.value = ReadyState.NotReady
                _loadingProgress.value = LoadingProgress.InProgress
                loadedSelection = null
                try {
                    if (previous != null && (previous.model != selection.model || previous.language != selection.language)) {
                        // An update installs under the same path, so the
                        // inference would reuse the recognizer it already
                        // holds. A pack can also serve several languages, so a
                        // language change must rebuild it too. Close first so
                        // the new version or language is loaded.
                        speechRecognitionInference.close()
                    }
                    if (!selection.model.inference.isValid()) {
                        Timber.tag(TAG).w("reload: pack '%s' files not found on disk", selection.model.id)
                        _loadingProgress.value = LoadingProgress.Idle
                        return@withLock
                    }
                    speechRecognitionInference.setSourceLanguage(selection.language)
                    speechRecognitionInference.load(selection.model.inference, threads = SPEECH_RECOGNITION_THREADS)
                    loadedSelection = selection
                    _speechRecognitionReadyState.value = ReadyState.Ready
                    _loadingProgress.value = LoadingProgress.Completed
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "reload: failed to load pack '%s'", selection.model.id)
                    _loadingProgress.value = LoadingProgress.Error(e)
                }
            }
        }
    }

    init {
        downloadManager.register()
        viewModelScope.launch {
            combine(
                selection,
                _reloadTrigger,
            ) { selection, trigger -> LoadRequest(selection, trigger) }
                .distinctUntilChanged()
                // A newer request cancels a deferred wait, so only the latest
                // selection is ever applied.
                .collectLatest { request -> applyRequest(request) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        downloadManager.unregister()
        // This ViewModel owns the native recognizer's lifetime (it is what
        // loads it, in the reactive loader), so it is also what releases it. Screens that
        // use the recognizer only stop() it — see the DisposableEffect in
        // Conversation.kt. Being app-scoped, this effectively runs at process
        // death, which is the intent of preloading: the pack stays resident so
        // dictation is instant on every visit.
        speechRecognitionInference.close()
    }

    companion object {
        private val TAG: String = SpeechRecognitionViewModel::class.java.simpleName
        private const val SPEECH_RECOGNITION_THREADS = 4
    }
}

/** Drops every definition whose languages are not offered by the catalog. */
private fun ExternalSpeechRecognitionModels.covering(catalogLanguages: Set<String>): ExternalSpeechRecognitionModels =
    ExternalSpeechRecognitionModels(
        installed = installed.filter { it.definition.covers(catalogLanguages) },
        updates = updates.filter { it.definition.covers(catalogLanguages) },
        available = available.filter { it.definition.covers(catalogLanguages) },
    )

private fun ExternalSpeechRecognitionModelDefinition.covers(catalogLanguages: Set<String>): Boolean = languages.any { code -> speechRecognitionLanguageCode(code)?.let { it in catalogLanguages } == true }
