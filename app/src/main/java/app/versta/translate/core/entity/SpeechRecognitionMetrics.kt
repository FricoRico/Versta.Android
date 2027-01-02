package app.versta.translate.core.entity

/**
 * Per-session metrics of the on-device recognizer.
 *
 * Counters are cumulative since the last
 * [app.versta.translate.bridge.tinyasr.TinyAsrEngine.reset] and are used to
 * derive [rtf] as `processedAudioSec * 1000 / commitComputeMs`. [passCount]
 * counts finished-utterance transcriptions, [processedAudioSec] the audio they
 * covered and [commitComputeMs] the compute they spent.
 */
data class SpeechRecognitionMetrics(
    val passCount: Long,
    val processedAudioSec: Double,
    val commitComputeMs: Double,
    val rtf: Double,
)
