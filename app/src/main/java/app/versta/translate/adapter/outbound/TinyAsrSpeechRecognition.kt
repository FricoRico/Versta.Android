package app.versta.translate.adapter.outbound

import app.versta.translate.bridge.tinyasr.SpeechRecognitionEngine
import app.versta.translate.bridge.tinyasr.TinyAsr
import app.versta.translate.bridge.tinyasr.TinyAsrEngine
import app.versta.translate.core.entity.SpeechRecognitionInferenceFiles
import app.versta.translate.core.entity.SpeechRecognitionSegment
import app.versta.translate.utils.SPECTRUM_BAND_COUNT
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

/**
 * TinyASR-backed speech recognition, transcribing whole utterances rather than
 * fixed-size streaming windows. Audio is captured via [MicrophoneCapture] and
 * fed into [TinyAsrEngine], which cuts utterances on trailing silence or at a
 * forced ceiling and transcribes each with one whole-clip pass. There is no
 * live partial/provisional text — [segments] only ever receives finished
 * utterances.
 *
 * [stop] cuts the microphone but keeps transcribing audio that is already
 * buffered — [finalizing] stays true until the last segment lands. Capture is
 * joined before the tail is flushed, so a buffer read just before the cut is
 * still transcribed. [close] is the hard-teardown path and does not wait for
 * that drain.
 *
 * [rtf] reports the running real-time factor of the transcription path only.
 *
 * @param engineFactory       creates the endpointing recognizer for a pack, VAD
 *                            and language. Swappable for tests; the default
 *                            loads a real [TinyAsr].
 * @param captureFactory      creates the microphone capture feeding the
 *                            recognizer. Swappable for tests; the default
 *                            builds a real [MicrophoneCapture].
 * @param processDispatcher   the dispatcher the transcription loop runs on.
 *                            Defaults to [Dispatchers.Default] because the
 *                            native calls are blocking; tests inject a test
 *                            scheduler.
 */
class TinyAsrSpeechRecognition(
    private val engineFactory: (
        packPath: Path,
        vadPath: Path,
        threads: Int,
        language: String?,
        onSegment: (SpeechRecognitionSegment) -> Unit,
    ) -> SpeechRecognitionEngine = { pack, vad, threads, language, onSegment -> createEngine(pack, vad, threads, language, onSegment) },
    private val captureFactory: (recognizer: SpeechRecognitionEngine) -> AudioCapture = { MicrophoneCapture(it) },
    private val processDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : SpeechRecognitionInference,
    AutoCloseable {
    private var sourceLanguageIsoCode: String? = null

    override fun setSourceLanguage(isoCode: String?) {
        sourceLanguageIsoCode = isoCode
    }

    private var _engine: SpeechRecognitionEngine? = null
    private var _capture: AudioCapture? = null

    // Cached identity of the loaded pack+language pair: TinyAsr.load takes both,
    // so either one changing rebuilds the recognizer, while repeated start
    // toggles within a screen visit reuse it.
    private var _loadedPack: String? = null
    private var _loadedLanguage: String? = null

    private val _segments = MutableStateFlow<List<SpeechRecognitionSegment>>(emptyList())
    override val segments = _segments.asStateFlow()

    private val _rtf = MutableStateFlow<Float?>(null)
    override val rtf = _rtf.asStateFlow()

    private val _listening = MutableStateFlow(false)
    override val listening = _listening.asStateFlow()

    private val _finalizing = MutableStateFlow(false)
    override val finalizing = _finalizing.asStateFlow()

    // Spectrum is a cold view over the CURRENT capture's spectrum: no internal
    // forwarding job, so nothing leaks when the session scope dies and a stop
    // (capture.spectrum := silence) surfaces without extra bookkeeping.
    // Between sessions (no capture yet, or after teardown) it reads as silence.
    private val _captureFlow = MutableStateFlow<AudioCapture?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    override val spectrum: Flow<FloatArray> =
        _captureFlow.flatMapLatest {
            it?.spectrum ?: flowOf(SILENT_SPECTRUM)
        }

    // Set by stop() to keep the process loop alive after the microphone is
    // cut, so audio already buffered is still committed instead of discarded.
    // Cleared by close() (hard teardown) and by the loop's finally block.
    @Volatile
    private var _draining = false

    // Identifies the session that owns _draining/_finalizing/_listening. A
    // retired worker can outlive teardownSession() inside its NonCancellable
    // finalizer, and must not clear the flags of a session that replaced it.
    private val _session = AtomicLong(0L)

    // Identifies which load owns the transcript. A retired worker can still
    // flush its engine after teardownSession() has moved on, and its segment
    // callback must not append to the replacement session's transcript.
    // Cleared by teardownSession(); written from the worker thread, so
    // @Volatile.
    @Volatile
    private var _segmentOwner: Any? = null

    private var _processJob: Job? = null

    // Serializes native transcription passes against the post-loop reset and
    // deferred close teardown, so a start() racing a teardown cannot transcribe
    // on a handle that is being destroyed.
    private val processMutex = Mutex()

    override fun load(
        files: SpeechRecognitionInferenceFiles,
        threads: Int,
    ) {
        val pack = files.model.toString()
        val language = sourceLanguageIsoCode

        if (_engine != null && _loadedPack == pack && _loadedLanguage == language) {
            Timber.tag(TAG).d("load: pack and language already loaded, reusing")
            return
        }

        teardownSession()

        val owner = Any()
        _segmentOwner = owner
        val engine =
            engineFactory(files.model, files.vad, threads, language) { segment ->
                if (_segmentOwner === owner && !isDegenerate(segment.text)) {
                    _segments.value = _segments.value + segment
                }
            }
        _engine = engine
        _capture = captureFactory(engine)
        _captureFlow.value = _capture
        _loadedPack = pack
        _loadedLanguage = language
        Timber.tag(TAG).d("load: ready (pack=%s language=%s threads=%d)", pack, language.orEmpty(), threads)
    }

    override fun start(scope: CoroutineScope) {
        val engine = checkNotNull(_engine) { NOT_LOADED }
        val capture = checkNotNull(_capture) { NOT_LOADED }

        // Rejecting while draining is load-bearing: the previous session's job
        // still owns the recognizer and calls reset() in its finally block,
        // which would wipe the new session's timeline out from under it.
        if (_listening.value || _draining) {
            Timber.tag(TAG).d("start: ignored (listening=%s draining=%s)", _listening.value, _draining)
            return
        }

        // _listening flips only after the microphone is actually running: a
        // mic held by another app throws here, and flipping first would wedge
        // the session (listening=true with no capture and no job).
        try {
            capture.start(scope)
        } catch (e: IllegalStateException) {
            throw MicrophoneCaptureException(e)
        }

        val session = _session.incrementAndGet()
        _listening.value = true
        _segments.value = emptyList()
        _rtf.value = null

        Timber.tag(TAG).d("start: listening=true")

        _processJob = scope.launch(processDispatcher) { runSession(engine, capture, session) }
    }

    override fun stop() {
        if (!_listening.value) {
            return
        }

        Timber.tag(TAG).d("stop: listening=false, draining buffered audio (segments=%d)", _segments.value.size)
        // Draining must be visible before _listening clears: the worker polls
        // `_listening || _draining` between blocking capture teardown, and
        // seeing neither would finalize early and strand _finalizing.
        _draining = true
        _finalizing.value = true
        _listening.value = false
        // Microphone off immediately — the user asked to stop recording, not
        // to discard what they already said.
        _capture?.stop()
        // The process job is deliberately NOT cancelled: it keeps transcribing
        // buffered audio until process() runs dry, then flushes in its finally
        // block. close() is the hard-teardown path.
    }

    override fun close() {
        teardownSession()
    }

    private suspend fun CoroutineScope.runSession(
        engine: SpeechRecognitionEngine,
        capture: AudioCapture,
        session: Long,
    ) {
        var drainStartNs = 0L
        var metricsLogNs = 0L
        try {
            while (isActive && (_listening.value || _draining)) {
                val draining = _draining
                if (draining && drainStartNs == 0L) {
                    drainStartNs = System.nanoTime()
                }

                val consumed = processMutex.withLock { engine.process() }

                val nowNs = System.nanoTime()
                if (nowNs - metricsLogNs >= METRICS_LOG_INTERVAL_NS) {
                    metricsLogNs = nowNs
                    logMetrics(engine, session)
                }

                if (drainFinished(draining, consumed, drainStartNs, nowNs)) {
                    break
                }
                if (!draining) {
                    delay(RECOGNITION_POLL_MS)
                }
            }
        } catch (_: CancellationException) {
            // expected on close()
        } finally {
            // NonCancellable because on the close() path this runs inside an
            // already-cancelled coroutine: a contended (therefore suspending)
            // mutex acquisition would throw straight back out, skipping the
            // reset and leaving the next session on stale recognizer state.
            withContext(NonCancellable) {
                finalizeSession(engine, capture, session)
            }
        }
    }

    /** True once the stop drain has no audio left or ran out of time. */
    private fun drainFinished(
        draining: Boolean,
        consumed: Long,
        drainStartNs: Long,
        nowNs: Long,
    ): Boolean {
        val exhausted = draining && consumed == 0L
        val timedOut = draining && (nowNs - drainStartNs) / NANOS_PER_MILLI >= MAX_DRAIN_MS

        when {
            exhausted -> Timber.tag(TAG).d("drain: buffered audio exhausted, flushing remainder")
            timedOut -> Timber.tag(TAG).w("drain: exceeded %dms, flushing remainder early", MAX_DRAIN_MS)
        }

        return exhausted || timedOut
    }

    private suspend fun finalizeSession(
        engine: SpeechRecognitionEngine,
        capture: AudioCapture,
        session: Long,
    ) {
        try {
            // Join capture first: a buffer read just before stop() may still
            // land in the engine after the drain went dry.
            capture.join()
            processMutex.withLock {
                // A retired session's engine belongs to a transcript nobody
                // will see, so its buffered audio must not be transcribed. It
                // still needs resetting before a later reuse.
                if (_session.get() == session) {
                    engine.flush()
                }
                engine.reset()
            }
        } finally {
            // Must run even if the flush failed, or the UI is stuck in
            // `finalizing` with no job left alive to clear it. A retired
            // session's finalizer must leave a replacement session's flags
            // alone: it may finish long after teardownSession() moved on.
            if (_session.get() == session) {
                _draining = false
                _finalizing.value = false
                _listening.value = false
            }
            Timber.tag(TAG).d("finalize: done (segments collected=%d)", _segments.value.size)
        }
    }

    private fun logMetrics(
        engine: SpeechRecognitionEngine,
        session: Long,
    ) {
        val metrics = engine.metrics() ?: return

        // A retired worker's in-flight pass must not overwrite the rtf the
        // replacement session just reset.
        if (_session.get() == session) {
            _rtf.value = metrics.rtf.toFloat()
        }
        Timber.tag(TAG).d(
            "metrics: pass=%d audioSec=%.3f computeMs=%.0f rtf=%.2f",
            metrics.passCount,
            metrics.processedAudioSec,
            metrics.commitComputeMs,
            metrics.rtf,
        )
    }

    /**
     * Tears down the current recognizer/capture pair. Destroys the native
     * handle on a background thread only after both the process worker and the
     * capture coroutine have fully exited, preventing a use-after-free if the
     * worker is still inside a native transcription (native calls are not
     * interrupted by cancellation).
     */
    private fun teardownSession() {
        stop()
        // Retire the session before clearing its flags: a worker already in
        // its NonCancellable finalizer must not clear the flags of whatever
        // session replaces this one.
        _session.incrementAndGet()
        // Any further segment from the recognizer being retired belongs to a
        // transcript nobody will see, not to whatever load replaces it.
        _segmentOwner = null
        // Unlike stop(), do NOT wait for buffered audio to drain — this runs
        // from a hard teardown (close()) or a load() reload, where blocking
        // for seconds of catch-up transcription nobody will see is pure
        // latency. Clearing _draining first stops the loop re-entering the
        // drain branch; the finally block still resets the retired engine but
        // leaves its buffered audio unflushed.
        _draining = false
        _finalizing.value = false
        _processJob?.cancel()
        val job = _processJob
        val capture = _capture
        val engine = _engine
        _processJob = null
        _engine = null
        _capture = null
        _captureFlow.value = null
        _loadedPack = null
        _loadedLanguage = null

        if (job == null && capture == null && engine == null) {
            return
        }

        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            job?.join()
            capture?.join()
            engine?.close()
        }
    }

    companion object {
        private const val TAG = "TinyAsrSpeechRecognition"
        private const val NOT_LOADED = "Speech recognition is not loaded"
        private const val RECOGNITION_POLL_MS = 200L

        private const val NANOS_PER_MILLI = 1_000_000L
        private const val METRICS_LOG_INTERVAL_NS = 1_000_000_000L

        private val SILENT_SPECTRUM = FloatArray(SPECTRUM_BAND_COUNT)

        // Upper bound on post-stop draining. Hitting this means the device
        // cannot keep up; flush what is left rather than hold the UI in a
        // finalizing state indefinitely.
        private const val MAX_DRAIN_MS = 15_000L
    }
}

/** Loads a native recognizer into the endpointing engine, or closes it again. */
private fun createEngine(
    pack: Path,
    vad: Path,
    threads: Int,
    language: String?,
    onSegment: (SpeechRecognitionSegment) -> Unit,
): SpeechRecognitionEngine {
    val recognizer = TinyAsr()
    try {
        recognizer.load(pack, vad, threads, language)
    } catch (e: IllegalStateException) {
        recognizer.close()
        throw e
    }

    return TinyAsrEngine(recognizer::transcribe, recognizer::close, onSegment)
}

// Punctuation-only segments: a decode of near-silence can emit stray
// punctuation with nothing else. Includes CJK clause punctuation, not just
// ASCII, so this stays a no-op for languages without spaces.
private const val DEGENERATE_PUNCTUATION = ".,?!;:'’“”\"、。！，．：；？"

// Orphan contraction tails ("'s", "'d", "'m", "'re", "'ve", "'ll") that a
// decode can produce on quiet or low-confidence audio without anything else.
// CJK-safe by construction: matching requires an apostrophe followed ONLY by
// one or two ASCII letters — a Chinese or Japanese span may open with U+2019,
// but never continues into a bare ASCII letter pair.
private val ORPHAN_CONTRACTION = Regex("^['’][A-Za-z]{1,2}$")

internal fun isDegenerate(text: String): Boolean {
    if (text.isEmpty()) {
        return true
    }

    val punctuationOnly = text.all { it.isWhitespace() || it in DEGENERATE_PUNCTUATION }
    return punctuationOnly || ORPHAN_CONTRACTION.matches(text)
}
