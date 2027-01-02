package app.versta.translate.bridge.tinyasr

import app.versta.translate.core.entity.SpeechRecognitionMetrics
import app.versta.translate.core.entity.SpeechRecognitionSegment
import timber.log.Timber
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Endpoints [TinyAsr]'s whole-clip transcription into finished utterances.
 *
 * [TinyAsr.transcribe] recognizes one clip in a single pass and reports
 * nothing about where speech starts or ends, so this engine cuts utterances
 * itself. The first 32 ms frame uses [INITIAL_SPEECH_RMS]. Later frames open an
 * utterance at [OPEN_LEVEL_FACTOR] times the 10th-percentile RMS of the last
 * three seconds, with a minimum of [MIN_SPEECH_RMS]. Once opened, the threshold
 * drops to [CONTINUE_LEVEL_FACTOR] times that RMS so a fading word stays whole.
 * A low percentile rather than the minimum keeps a single quiet frame from
 * dragging the floor down, which would otherwise hold the gate open over
 * ordinary background. Only while that window fills is the threshold capped at
 * [INITIAL_SPEECH_RMS], so a first word can continue without an earlier pause.
 * Loud steady noise can open an initial clip, then becomes the noise floor.
 * An utterance ends after [ENDPOINT_SAMPLES] without speech. It keeps up to
 * [HANGOVER_SAMPLES] of the pause to preserve a fading word ending, and the
 * rest stays as pre-roll.
 * One that reaches [MAX_UTTERANCE_SAMPLES] is cut at the quietest frame of the
 * two seconds before the ceiling and the remainder carries over. Only 1 s of
 * audio is kept ahead of the first speech frame, so silence and noise never
 * grow the buffer.
 *
 * Audio is appended under a short lock and transcribed outside it, so capture
 * keeps feeding while a pass runs. A failed pass is logged and dropped; the
 * session continues with the next utterance.
 *
 * @param transcribe runs one whole-clip pass over 16 kHz mono float PCM.
 * @param release destroys the underlying recognizer.
 * @param onSegment receives each finished utterance.
 */
class TinyAsrEngine(
    private val transcribe: (FloatArray) -> String,
    private val release: () -> Unit,
    private val onSegment: (SpeechRecognitionSegment) -> Unit,
) : SpeechRecognitionEngine {
    private val lock = Any()
    private val buffer = EndpointBuffer()

    private var sessionSamples = 0L
    private var passes = 0L
    private var audioSeconds = 0.0
    private var computeMs = 0.0

    override fun feed(pcm: FloatArray) {
        feed(pcm, pcm.size)
    }

    override fun feed(
        pcm: FloatArray,
        length: Int,
    ) {
        synchronized(lock) {
            buffer.append(pcm, length, sessionSamples - buffer.samples)
            sessionSamples += length
        }
    }

    override fun process(): Long {
        val clip =
            synchronized(lock) {
                buffer.analyze()
                buffer.takeUtterance() ?: buffer.takeCut()
            } ?: return 0L

        commit(clip)
        return clip.samples.size.toLong()
    }

    override fun flush(): Long {
        var consumed = 0L
        while (true) {
            val clip =
                synchronized(lock) {
                    buffer.analyze()
                    buffer.takeUtterance() ?: buffer.takeCut() ?: buffer.takeRemainder()
                } ?: return consumed

            commit(clip)
            consumed += clip.samples.size
        }
    }

    override fun reset() {
        synchronized(lock) {
            buffer.clear()
            sessionSamples = 0L
            passes = 0L
            audioSeconds = 0.0
            computeMs = 0.0
        }
    }

    override fun metrics(): SpeechRecognitionMetrics =
        synchronized(lock) {
            SpeechRecognitionMetrics(
                passCount = passes,
                processedAudioSec = audioSeconds,
                commitComputeMs = computeMs,
                rtf = if (computeMs > 0.0) audioSeconds * MILLIS_PER_SECOND / computeMs else 0.0,
            )
        }

    override fun close() {
        release()
    }

    private fun commit(clip: Clip) {
        val startedNs = System.nanoTime()
        val text =
            try {
                transcribe(clip.samples)
            } catch (e: IllegalStateException) {
                Timber.tag(TAG).e(e, "Transcription failed")
                return
            }
        val elapsedMs = (System.nanoTime() - startedNs) / NANOS_PER_MILLI.toDouble()

        synchronized(lock) {
            passes += 1
            audioSeconds += clip.samples.size / SAMPLE_RATE.toDouble()
            computeMs += elapsedMs
        }

        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return
        }

        onSegment(
            SpeechRecognitionSegment(
                text = trimmed,
                startMs = clip.startMs,
                endMs = clip.startMs + clip.samples.size * MILLIS_PER_SECOND / SAMPLE_RATE,
            ),
        )
    }

    private companion object {
        val TAG: String = TinyAsrEngine::class.java.simpleName

        const val SAMPLE_RATE = 16_000
        const val MILLIS_PER_SECOND = 1_000L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

/** One cut utterance plus the session time its first sample was captured at. */
private class Clip(
    val samples: FloatArray,
    val startMs: Long,
)

/**
 * Energy-gate endpointing over the audio that has not been committed yet.
 *
 * [INITIAL_SPEECH_RMS] sets the first threshold and caps it only until the
 * three-second history fills. With a full window, [OPEN_LEVEL_FACTOR] over the
 * history's 10th-percentile RMS keeps steady background noise from opening an
 * utterance even in a loud room, while [CONTINUE_LEVEL_FACTOR] keeps a word
 * whole once it has started. A single isolated quiet frame does not lower the
 * floor, so a pause over varying background still reaches the endpoint.
 * On stop, a session that committed nothing yet hands its retained pre-roll
 * to the recognizer so a quiet word can still be transcribed; the bridge's
 * own VAD rejects it when it is only silence.
 *
 * Every method must be called under the engine's lock.
 */
private class EndpointBuffer {
    private var data = FloatArray(INITIAL_CAPACITY)
    private var frames = FloatArray(INITIAL_CAPACITY / FRAME)
    private var size = 0
    private var frameCount = 0
    private var start = 0L
    private var speechStarted = false
    private var speechEnd = 0
    private var silence = 0
    private var committed = false
    private val history = ArrayDeque<Float>()

    val samples: Int
        get() = size

    fun append(
        pcm: FloatArray,
        length: Int,
        absoluteStart: Long,
    ) {
        if (size + length > data.size) {
            data = data.copyOf(max(data.size * 2, size + length))
        }
        pcm.copyInto(data, size, 0, length)
        size += length
        start = absoluteStart
    }

    /** Analyzes frames until an utterance is ready or no complete frame is left. */
    fun analyze() {
        while (size >= (frameCount + 1) * FRAME) {
            if (speechStarted && silence >= ENDPOINT_SAMPLES) {
                return
            }
            if (speechStarted && frameCount * FRAME > MAX_UTTERANCE_SAMPLES) {
                return
            }

            analyzeFrame(frameCount)
            frameCount += 1

            while (!speechStarted && frameCount * FRAME > PRE_ROLL_SAMPLES) {
                dropPrefix(FRAME)
            }
        }
    }

    fun takeUtterance(): Clip? =
        if (speechStarted && silence >= ENDPOINT_SAMPLES) {
            cut(speechEnd + minOf(HANGOVER_SAMPLES, silence))
        } else {
            null
        }

    /** Cuts a long utterance at the quietest frame before the ceiling. */
    fun takeCut(): Clip? {
        if (!speechStarted || frameCount * FRAME <= MAX_UTTERANCE_SAMPLES) {
            return null
        }

        val window = MAX_UTTERANCE_SAMPLES - CUT_WINDOW_SAMPLES
        var quietest = -1
        var quietestRms = Float.MAX_VALUE
        for (frame in (window / FRAME) until (MAX_UTTERANCE_SAMPLES / FRAME)) {
            if (frames[frame] < quietestRms) {
                quietest = frame
                quietestRms = frames[frame]
            }
        }

        val cut = if (quietest < 0) MAX_UTTERANCE_SAMPLES / FRAME * FRAME else (quietest + 1) * FRAME
        return cut(cut)
    }

    /**
     * Emits whatever is still buffered on stop, up to the ceiling per clip.
     *
     * When nothing opened the gate and nothing has been committed in this
     * session yet, the retained pre-roll (about 1 s at most) is handed to the
     * recognizer anyway: the bridge's own Silero VAD returns an empty string
     * for non-speech, so a quiet word that starts on the first frame is not
     * dropped while silence still costs at most one cheap pass.
     */
    fun takeRemainder(): Clip? =
        when {
            speechStarted -> if (frameCount * FRAME > MAX_UTTERANCE_SAMPLES) takeCut() else cut(size)
            !committed && frameCount > 0 -> cut(size)
            else -> null
        }

    fun clear() {
        size = 0
        frameCount = 0
        speechStarted = false
        speechEnd = 0
        silence = 0
        committed = false
        start = 0L
        history.clear()
    }

    private fun analyzeFrame(frame: Int) {
        val offset = frame * FRAME
        var energy = 0.0
        for (i in offset until offset + FRAME) {
            energy += data[i].toDouble() * data[i]
        }

        val rms = sqrt(energy / FRAME).toFloat()
        val floor = quietLevel()
        val factor = if (speechStarted) CONTINUE_LEVEL_FACTOR else OPEN_LEVEL_FACTOR
        val threshold =
            when {
                floor == null -> INITIAL_SPEECH_RMS
                history.size < HISTORY_FRAMES -> max(MIN_SPEECH_RMS, min(INITIAL_SPEECH_RMS, floor * factor))
                else -> max(MIN_SPEECH_RMS, floor * factor)
            }

        if (frame >= frames.size) {
            frames = frames.copyOf(max(frames.size * 2, frame + 1))
        }
        frames[frame] = rms

        // Include even frames above the startup cap so loud, steady noise
        // can set the floor once the three-second window fills.
        history.addLast(rms)
        if (history.size > HISTORY_FRAMES) {
            history.removeFirst()
        }

        if (rms >= threshold) {
            speechStarted = true
            speechEnd = offset + FRAME
            silence = 0
        } else if (speechStarted) {
            silence += FRAME
        }
    }

    /** Low percentile of the history, so one quiet frame cannot set the floor. */
    private fun quietLevel(): Float? =
        if (history.isEmpty()) {
            null
        } else {
            val sorted = history.sorted()
            sorted[((sorted.size - 1) * QUIET_PERCENTILE).toInt()]
        }

    private fun dropPrefix(count: Int) {
        data.copyInto(data, 0, count, size)
        size -= count

        val dropped = count / FRAME
        frames.copyInto(frames, 0, dropped, frameCount)
        frameCount = if (size == 0) 0 else frameCount - dropped

        start += count
        speechEnd = (speechEnd - count).coerceAtLeast(0)
        if (speechEnd == 0) {
            speechStarted = false
            silence = 0
        }
    }

    private fun cut(end: Int): Clip {
        val clip = Clip(data.copyOf(end), start * MILLIS_PER_SECOND / SAMPLE_RATE)
        committed = true
        dropPrefix(end)
        return clip
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val SAMPLES_PER_MILLI = SAMPLE_RATE / 1_000
        const val MILLIS_PER_SECOND = 1_000L

        const val FRAME = 512
        const val INITIAL_CAPACITY = FRAME * 8

        const val MIN_SPEECH_RMS = 0.003f

        // First-frame threshold and upper bound only during the first three seconds.
        const val INITIAL_SPEECH_RMS = 0.05f
        const val OPEN_LEVEL_FACTOR = 2.1f
        const val CONTINUE_LEVEL_FACTOR = 1.45f
        const val QUIET_PERCENTILE = 0.1f
        const val HISTORY_FRAMES = 3 * SAMPLE_RATE / FRAME

        const val PRE_ROLL_SAMPLES = SAMPLE_RATE
        const val ENDPOINT_SAMPLES = 600 * SAMPLES_PER_MILLI
        const val HANGOVER_FRAMES = 10
        const val HANGOVER_SAMPLES = HANGOVER_FRAMES * FRAME
        const val MAX_UTTERANCE_SAMPLES = 15 * SAMPLE_RATE
        const val CUT_WINDOW_SAMPLES = 2 * SAMPLE_RATE
    }
}
