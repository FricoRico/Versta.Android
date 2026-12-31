package app.versta.translate.bridge.tinyasr

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.roundToLong

/**
 * Shared inputs for [TinyAsrTest] and [SpeechBenchmarkTest].
 *
 * Model bundles arrive as instrumentation arguments so nothing model-dependent
 * is committed:
 * - `-e tinyasrPack <path> -e tinyasrVad <path>` plus an optional
 *   `-e asrClip <path>`; without `asrClip` the committed
 *   `assets/tinyasr/jfk.wav` clip is used.
 * - `-e tinyasrLanguage <code>` is optional; without it the pack's first
 *   declared language is used.
 * - `-e whisperModel <path> -e whisperVad <path>` enable the benchmark only.
 *
 * The committed clip is whisper.cpp's `samples/jfk.wav` (public-domain JFK
 * inaugural address excerpt, 11 s, 16 kHz mono PCM16). Its source, licence and
 * reference text are in `assets/tinyasr/jfk.txt` beside it.
 */
internal object TinyAsrTestSupport {
    const val SAMPLE_RATE = 16_000
    const val KNOWN_PHRASE = "ask not what your country can do for you"
    const val THREADS = 4
    const val RUNS = 5

    private const val CLIP_ASSET = "tinyasr/jfk.wav"
    private val TAG = TinyAsrTestSupport::class.java.simpleName

    data class TinyAsrArguments(
        val pack: String,
        val vad: String,
        val clip: String?,
    )

    data class WhisperArguments(
        val model: String,
        val vad: String,
    )

    fun argument(name: String): String? = InstrumentationRegistry.getArguments().getString(name)?.takeIf { it.isNotBlank() }

    fun tinyAsrArguments(): TinyAsrArguments? {
        val pack = argument("tinyasrPack")
        val vad = argument("tinyasrVad")
        val clip = argument("asrClip")
        if (pack == null && vad == null && clip == null) {
            return null
        }
        requireGroup("TinyASR", listOf("tinyasrPack" to pack, "tinyasrVad" to vad))
        return TinyAsrArguments(pack!!, vad!!, clip)
    }

    fun whisperArguments(): WhisperArguments? {
        val model = argument("whisperModel")
        val vad = argument("whisperVad")
        if (model == null && vad == null) {
            return null
        }
        requireGroup("Whisper", listOf("whisperModel" to model, "whisperVad" to vad))
        return WhisperArguments(model!!, vad!!)
    }

    fun requireFile(
        name: String,
        path: String,
    ): Path {
        val file = File(path).toPath()
        assertTrue("$name does not point at a readable file: $path", Files.isRegularFile(file))
        return file
    }

    fun skip(message: String) {
        assumeTrue(message, false)
    }

    fun assertKnownText(text: String) {
        val normalized =
            text
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), " ")
                .trim()
        assertTrue(
            "recognized text should contain the JFK clip's known phrase, was '$text'",
            normalized.contains(KNOWN_PHRASE),
        )
    }

    fun measureRuns(block: () -> String): List<Double> {
        val runs = mutableListOf<Double>()
        repeat(RUNS) {
            val start = System.nanoTime()
            val text = block()
            val elapsedMs = (System.nanoTime() - start) / 1_000_000.0
            assertKnownText(text)
            runs += elapsedMs
        }
        return runs
    }

    fun logEngine(
        engine: String,
        audioSeconds: Double,
        runs: List<Double>,
    ) {
        val median = runs.sorted()[runs.size / 2]
        val rtf = audioSeconds * 1000.0 / median
        val message =
            (
                "$engine benchmark: audioSec=%.3f computeMsRuns=%s medianComputeMs=%.3f rtf=%.3f " +
                    "(audioSec*1000/computeMs, higher is faster; model load excluded)"
            ).format(
                audioSeconds,
                runs.map { it.roundToLong() }.joinToString(",", "[", "]"),
                median,
                rtf,
            )
        Timber.tag(TAG).i(message)
    }

    fun cpuFeatures(): String =
        runCatching {
            File("/proc/cpuinfo").useLines { lines ->
                lines
                    .firstOrNull { it.startsWith("Features") || it.startsWith("flags") }
                    ?.substringAfter(':')
                    ?.trim()
            }
        }.getOrNull().orEmpty().ifEmpty { "unknown" }

    fun readClip(clip: String?): FloatArray {
        if (clip != null) {
            val path = requireFile("asrClip", clip)
            return readWav(Files.readAllBytes(path), path.toString())
        }
        val bytes =
            InstrumentationRegistry
                .getInstrumentation()
                .context
                .assets
                .open(CLIP_ASSET)
                .use { it.readBytes() }
        return readWav(bytes, "assets/$CLIP_ASSET")
    }

    fun readWav(
        bytes: ByteArray,
        label: String,
    ): FloatArray {
        require(bytes.size >= 12 && ascii(bytes, 0, 4) == "RIFF" && ascii(bytes, 8, 4) == "WAVE") {
            "not a RIFF/WAVE file: $label"
        }

        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var format = 0
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var dataStart = -1
        var dataLength = 0
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = ascii(bytes, offset, 4)
            val size = buffer.getInt(offset + 4)
            val body = offset + 8
            require(size >= 0 && body + size <= bytes.size) { "malformed WAV chunk '$id' in $label" }
            when (id) {
                "fmt " -> {
                    require(size >= 16) { "short fmt chunk in $label" }
                    format = buffer.getShort(body).toInt()
                    channels = buffer.getShort(body + 2).toInt()
                    sampleRate = buffer.getInt(body + 4)
                    bits = buffer.getShort(body + 14).toInt()
                }

                "data" -> {
                    dataStart = body
                    dataLength = size
                }
            }
            offset = body + size + (size and 1)
        }

        require(format == 1 && channels == 1 && sampleRate == SAMPLE_RATE && bits == 16) {
            "expected 16 kHz mono PCM16, got format=$format channels=$channels " +
                "sampleRate=$sampleRate bits=$bits: $label"
        }
        require(dataStart >= 0 && dataLength > 0) { "WAV has no data chunk: $label" }

        val samples =
            ByteBuffer
                .wrap(bytes, dataStart, dataLength)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asShortBuffer()
        return FloatArray(samples.remaining()) { samples.get() / 32768f }
    }

    private fun requireGroup(
        group: String,
        values: List<Pair<String, String?>>,
    ) {
        val missing = values.filter { it.second == null }.map { it.first }
        assertTrue("$group arguments are incomplete; missing $missing", missing.isEmpty())
    }

    private fun ascii(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): String = String(bytes, offset, length, StandardCharsets.US_ASCII)
}
