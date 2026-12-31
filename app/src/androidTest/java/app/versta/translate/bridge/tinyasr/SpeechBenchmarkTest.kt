package app.versta.translate.bridge.tinyasr

import android.os.Build
import app.versta.translate.bridge.whisper.Whisper
import app.versta.translate.bridge.whisper.WhisperModel
import app.versta.translate.bridge.whisper.WhisperSegmentCallback
import org.junit.Test
import timber.log.Timber

/**
 * Same-clip speed comparison between the catalogued Whisper Small
 * (`small-q8_0`) and a TinyASR pack. Pass the `small-q8_0` ggml model as
 * `whisperModel` (with its VAD as `whisperVad`) and the part-1 TinyASR pack as
 * `tinyasrPack`; all inputs are instrumentation arguments (see
 * [TinyAsrTestSupport]). Skipped unless both bundles are present, never
 * faked.
 *
 * Method: the same PCM, target and thread count for both engines. Whisper is
 * reset before every run; TinyASR starts a fresh file pass per call. One
 * warm-up is discarded, then the median of [TinyAsrTestSupport.RUNS] runs is
 * reported as `audioSeconds * 1000 / computeMs` (higher is faster). Compute
 * time includes VAD and excludes model load.
 */
class SpeechBenchmarkTest {
    @Test
    fun benchmarkAgainstWhisper_whenBothBundlesProvided() {
        val tiny = TinyAsrTestSupport.tinyAsrArguments()
        val whisper = TinyAsrTestSupport.whisperArguments()
        if (tiny == null || whisper == null) {
            TinyAsrTestSupport.skip(
                "Set -e tinyasrPack, tinyasrVad, whisperModel and whisperVad " +
                    "to run the Whisper-vs-TinyASR benchmark (asrClip optional)",
            )
            return
        }

        val pcm = TinyAsrTestSupport.readClip(tiny.clip)
        val audioSeconds = pcm.size.toDouble() / TinyAsrTestSupport.SAMPLE_RATE.toDouble()
        Timber.tag(TAG).i(
            "Benchmark target: model=${Build.MODEL} device=${Build.DEVICE} " +
                "abis=${Build.SUPPORTED_ABIS.joinToString()} cpu=${TinyAsrTestSupport.cpuFeatures()} " +
                "threads=${TinyAsrTestSupport.THREADS} runs=${TinyAsrTestSupport.RUNS} " +
                "whisperVadThreads=2",
        )

        TinyAsr().use { recognizer ->
            recognizer.load(
                packPath = TinyAsrTestSupport.requireFile("tinyasrPack", tiny.pack),
                vadPath = TinyAsrTestSupport.requireFile("tinyasrVad", tiny.vad),
                nThreads = TinyAsrTestSupport.THREADS,
                language = TinyAsrTestSupport.argument("tinyasrLanguage"),
            )
            // Warm-up excluded from the measured runs; model load finished above.
            TinyAsrTestSupport.assertKnownText(recognizer.transcribe(pcm))
            val tinyRuns = TinyAsrTestSupport.measureRuns { recognizer.transcribe(pcm) }
            TinyAsrTestSupport.logEngine("TinyASR", audioSeconds, tinyRuns)
        }

        WhisperModel(
            TinyAsrTestSupport.requireFile("whisperModel", whisper.model),
            TinyAsrTestSupport.requireFile("whisperVad", whisper.vad),
            TinyAsrTestSupport.THREADS,
        ).use { model ->
            val segments = mutableListOf<String>()
            val callback =
                object : WhisperSegmentCallback {
                    override fun onSegment(
                        text: String,
                        startMs: Long,
                        endMs: Long,
                        contextTokenIds: IntArray,
                    ) {
                        segments += text
                    }
                }
            Whisper(model, callback, language = "en", maxUtteranceMs = 15_000).use { engine ->
                fun run(): String {
                    segments.clear()
                    engine.reset()
                    engine.feed(pcm)
                    engine.flush()
                    return segments.joinToString(" ")
                }

                TinyAsrTestSupport.assertKnownText(run())
                val whisperRuns = TinyAsrTestSupport.measureRuns { run() }
                TinyAsrTestSupport.logEngine("Whisper", audioSeconds, whisperRuns)
                engine.metrics()?.let { metrics ->
                    val message =
                        "Whisper commitComputeMs=${metrics.commitComputeMs} " +
                            "processedAudioSec=${metrics.processedAudioSec} rtf=${metrics.rtf}"
                    Timber.tag(TAG).i(message)
                }
            }
        }
    }

    private companion object {
        val TAG = SpeechBenchmarkTest::class.java.simpleName
    }
}
