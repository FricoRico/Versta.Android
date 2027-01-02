package app.versta.translate.bridge.tinyasr

import app.versta.translate.core.entity.SpeechRecognitionMetrics

/**
 * The recognizer operations
 * [app.versta.translate.adapter.outbound.TinyAsrSpeechRecognition] drives:
 * buffering audio, committing finished utterances, flushing the tail,
 * resetting between sessions and reading metrics. Implemented by
 * [TinyAsrEngine]; defined as an interface so the utterance driver can be
 * tested against a fake that never invokes the native library.
 */
interface SpeechRecognitionEngine : AutoCloseable {
    fun feed(pcm: FloatArray)

    /**
     * Feeds only the first [length] samples of [pcm]. Lets implementations
     * that accept a length directly (e.g. [TinyAsrEngine]'s reused capture
     * buffer) avoid trimming [pcm] into a fresh array on every call; the
     * default here falls back to a copy for implementations that don't.
     */
    fun feed(
        pcm: FloatArray,
        length: Int,
    ) {
        feed(pcm.copyOf(length))
    }

    fun process(): Long

    fun flush(): Long

    fun reset()

    fun metrics(): SpeechRecognitionMetrics?

    override fun close()
}
