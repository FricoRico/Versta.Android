package app.versta.translate.bridge.tinyasr

import timber.log.Timber
import java.nio.file.Path

/**
 * Owns a TinyASR native recognizer and transcribes 16 kHz mono float PCM.
 *
 * Creation is separate from model loading: the handle exists immediately, so
 * the lifecycle guards can be exercised without a model bundle. [load] is
 * blocking and installs a `.tzf` pack plus `silero_vad.onnx`; [transcribe] is
 * blocking and runs one full-context pass over the whole clip. Both must run
 * off the main thread.
 *
 * TinyASR recognizes exactly one language per pass. When [language] is null
 * the pack's first declared language is used; pass a code from the pack when
 * it carries several.
 *
 * A failed [load] leaves the instance open but unloaded, so it can be retried
 * or closed. A successful repeated [load] replaces the previous engine.
 * Dictation and conversation remain on Whisper; this bridge is evaluation
 * only.
 */
class TinyAsr : AutoCloseable {
    @Volatile
    private var handle: Long

    init {
        handle = create()

        if (handle == 0L) {
            error("Failed to create TinyASR")
        }
    }

    /**
     * Loads [packPath] and [vadPath] and sets the worker thread count.
     *
     * @param language one language code declared by the pack, or null to use
     *   the pack's first declared language.
     */
    fun load(
        packPath: Path,
        vadPath: Path,
        nThreads: Int = 1,
        language: String? = null,
    ) {
        if (handle == 0L) {
            error("Recognizer is not initialized")
        }

        if (!loadModel(handle, packPath.toString(), vadPath.toString(), nThreads, language.orEmpty())) {
            error("Failed to load TinyASR model from $packPath")
        }
    }

    /**
     * Transcribes [pcm] (16 kHz mono float, [-1, 1]) and returns the text.
     * Silence returns an empty string.
     */
    fun transcribe(pcm: FloatArray): String {
        if (handle == 0L) {
            error("Recognizer is not initialized")
        }

        return transcribePcm(handle, pcm, pcm.size)
            ?: error("Transcription failed")
    }

    override fun close() {
        if (handle == 0L) {
            Timber.tag(TAG).w("Already closed")
            return
        }

        destroy(handle)
        handle = 0L
    }

    private external fun create(): Long

    private external fun destroy(handle: Long)

    private external fun loadModel(
        handle: Long,
        packPath: String,
        vadPath: String,
        nThreads: Int,
        language: String,
    ): Boolean

    private external fun transcribePcm(
        handle: Long,
        pcm: FloatArray,
        nSamples: Int,
    ): String?

    companion object {
        private val TAG: String = TinyAsr::class.java.simpleName

        init {
            System.loadLibrary("app_versta_translate_bridge")
        }
    }
}
