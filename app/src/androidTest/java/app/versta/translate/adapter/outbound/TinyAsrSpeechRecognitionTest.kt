package app.versta.translate.adapter.outbound

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.versta.translate.bridge.tinyasr.SpeechRecognitionEngine
import app.versta.translate.core.entity.SpeechRecognitionInferenceFiles
import app.versta.translate.core.entity.SpeechRecognitionMetrics
import app.versta.translate.core.entity.SpeechRecognitionSegment
import app.versta.translate.utils.SPECTRUM_BAND_COUNT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Adapter contract of [TinyAsrSpeechRecognition] with fakes at both seams: the
 * unchanged [SpeechRecognitionInference] flow, draining audio that arrives just
 * before capture joins after stop, and rebuilding the recognizer when the pack
 * or language changes.
 */
@RunWith(AndroidJUnit4::class)
class TinyAsrSpeechRecognitionTest {
    private val files = SpeechRecognitionInferenceFiles(Paths.get("/packs/fr-de.tzf"), Paths.get("/packs/silero_vad.onnx"))
    private val otherFiles = SpeechRecognitionInferenceFiles(Paths.get("/packs/ja.tzf"), Paths.get("/packs/silero_vad.onnx"))

    @Test
    fun startThenStop_emitsSegmentsAndReportsFinalizing() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = FakeEngine().apply { processText = "hello" }
        val capture = FakeCapture()
        val adapter = adapter(engine, capture)

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            adapter.start(scope)

            assertTrue("listening was never reported", runBlocking { adapter.listening.first { it } })
            val segments = runBlocking { withTimeout(WAIT_TIMEOUT_MS) { adapter.segments.first { it.isNotEmpty() } } }
            assertEquals(listOf("hello"), segments.map { it.text })

            adapter.stop()
            await("the session never finalized", timeoutMs = WAIT_TIMEOUT_MS) {
                engine.flushes > 0 && !adapter.finalizing.value
            }
            assertEquals(listOf("hello"), runBlocking { adapter.segments.first() }.map { it.text })
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun audioFedBeforeCaptureJoins_afterStop_isDrained() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = FakeEngine().apply { flushText = "drained" }
        val capture = FakeCapture(onJoin = { engine.feed(FloatArray(DRAINED_SAMPLES)) })
        val adapter = adapter(engine, capture)

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            adapter.start(scope)
            assertTrue("listening was never reported", runBlocking { adapter.listening.first { it } })

            adapter.stop()
            await("the pre-join buffer never drained", timeoutMs = WAIT_TIMEOUT_MS) {
                engine.flushes > 0 && !adapter.finalizing.value
            }

            assertEquals(1, engine.flushes)
            assertEquals(DRAINED_SAMPLES, engine.fedSamples())
            assertEquals(listOf("drained"), runBlocking { adapter.segments.first() }.map { it.text })
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun rtf_followsEngineMetricsAndClearsOnTheNextStart() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine =
            FakeEngine().apply {
                metricsResult =
                    SpeechRecognitionMetrics(
                        passCount = 1,
                        processedAudioSec = 1.0,
                        commitComputeMs = 500.0,
                        rtf = 2.0,
                    )
            }
        val capture = FakeCapture()
        val adapter = adapter(engine, capture)

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            assertNull("rtf before any pass", adapter.rtf.value)

            adapter.start(scope)
            await("rtf never reflected the engine metrics", timeoutMs = WAIT_TIMEOUT_MS) { adapter.rtf.value == 2.0f }

            adapter.stop()
            await("the session never finalized", timeoutMs = WAIT_TIMEOUT_MS) {
                engine.flushes > 0 && !adapter.finalizing.value
            }

            engine.metricsResult = null
            adapter.start(scope)
            assertNull("a new session must clear the previous rtf", adapter.rtf.value)
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun spectrum_followsTheCurrentCaptureAndClearsOnClose() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = FakeEngine()
        val capture = FakeCapture().apply { setSpectrum(FloatArray(SPECTRUM_BAND_COUNT) { 0.5f }) }
        val adapter = adapter(engine, capture)

        try {
            val beforeLoad = runBlocking { withTimeout(WAIT_TIMEOUT_MS) { adapter.spectrum.first() } }
            assertTrue("spectrum before load is not silent", beforeLoad.all { it == 0f })

            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            val live =
                runBlocking {
                    withTimeout(WAIT_TIMEOUT_MS) {
                        adapter.spectrum.first { bands -> bands.all { it == 0.5f } }
                    }
                }
            assertTrue("spectrum did not reflect the capture", live.all { it == 0.5f })

            adapter.close()
            val afterClose = runBlocking { withTimeout(WAIT_TIMEOUT_MS) { adapter.spectrum.first() } }
            assertTrue("spectrum after close is not silent", afterClose.all { it == 0f })
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun startBeforeLoad_throws() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val adapter = adapter(FakeEngine(), FakeCapture())

        try {
            assertTrue("start before load must throw", runCatching { adapter.start(scope) }.exceptionOrNull() is IllegalStateException)
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun stopWhenIdle_doesNothing() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = FakeEngine()
        val capture = FakeCapture()
        val adapter = adapter(engine, capture)

        try {
            adapter.stop()

            assertFalse(adapter.listening.value)
            assertFalse(adapter.finalizing.value)
            assertEquals("an idle stop must not touch the capture", 0, capture.stops)
            assertEquals("an idle stop must not flush", 0, engine.flushes)
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun degenerateText_isNotEmitted() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = FakeEngine().apply { processText = "..." }
        val capture = FakeCapture()
        val adapter = adapter(engine, capture)

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            adapter.start(scope)
            assertTrue("listening was never reported", runBlocking { adapter.listening.first { it } })
            await("the engine was never polled", timeoutMs = WAIT_TIMEOUT_MS) { engine.processes > 0 }

            adapter.stop()
            await("the session never finalized", timeoutMs = WAIT_TIMEOUT_MS) {
                engine.flushes > 0 && !adapter.finalizing.value
            }

            assertTrue("degenerate text was emitted", runBlocking { adapter.segments.first() }.isEmpty())
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun packOrLanguageChange_rebuildsRecognizer() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val factory = RecordingFactory()
        val adapter = TinyAsrSpeechRecognition(engineFactory = factory::create, captureFactory = { FakeCapture() })

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            adapter.load(files, 4)
            assertEquals("same pack and language must be reused", 1, factory.count)

            adapter.setSourceLanguage("fr")
            adapter.load(files, 4)
            assertEquals("a language change must rebuild", 2, factory.count)

            adapter.load(otherFiles, 4)
            assertEquals("a pack change must rebuild", 3, factory.count)

            assertEquals(listOf("de", "fr", "fr"), factory.languages)
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun stopWhileCaptureBlocks_stillFinalizesAndAllowsRestart() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = FakeEngine()
        val capture = FakeCapture(blockStopMs = 750)
        val adapter = adapter(engine, capture)

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            adapter.start(scope)
            assertTrue("listening was never reported", runBlocking { adapter.listening.first { it } })

            adapter.stop()

            await("the session never finalized after stop", timeoutMs = WAIT_TIMEOUT_MS) {
                engine.flushes > 0 && !adapter.finalizing.value
            }

            adapter.start(scope)
            assertTrue("a new session could not start", runBlocking { adapter.listening.first { it } })
            assertEquals(2, capture.starts)
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun microphoneUnavailable_reportsCaptureExceptionAndStaysIdle() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = FakeEngine()
        val capture = FakeCapture(failingStart = true)
        val adapter = adapter(engine, capture)

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)

            val failure =
                try {
                    adapter.start(scope)
                    null
                } catch (e: MicrophoneCaptureException) {
                    e
                }

            assertTrue("expected a microphone capture exception", failure != null)
            assertFalse("a failed capture must leave the adapter idle", adapter.listening.value)
            assertEquals(0, capture.starts)
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun startWhileListening_isIgnored() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = FakeEngine()
        val capture = FakeCapture()
        val adapter = adapter(engine, capture)

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            adapter.start(scope)
            assertTrue("listening was never reported", runBlocking { adapter.listening.first { it } })

            adapter.start(scope)

            assertEquals("a second start must not take the microphone", 1, capture.starts)
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun startWhileDraining_isIgnored() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = FakeEngine()
        val joinGate = CountDownLatch(1)
        val capture = FakeCapture(joinGate = joinGate)
        val adapter = adapter(engine, capture)

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            adapter.start(scope)
            assertTrue("listening was never reported", runBlocking { adapter.listening.first { it } })

            adapter.stop()
            assertTrue(
                "the session never started draining",
                runBlocking { withTimeout(WAIT_TIMEOUT_MS) { adapter.finalizing.first { it } } },
            )

            adapter.start(scope)
            assertEquals("a start while draining must be ignored", 1, capture.starts)

            joinGate.countDown()
            await("the drain never finished", timeoutMs = WAIT_TIMEOUT_MS) { !adapter.finalizing.value }

            adapter.start(scope)
            assertTrue("a start after the drain never took the microphone", runBlocking { adapter.listening.first { it } })
            assertEquals(2, capture.starts)
        } finally {
            joinGate.countDown()
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun rebuildAndClose_releaseRecognizer() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engines = mutableListOf(FakeEngine(), FakeEngine())
        var next = 0
        val adapter =
            TinyAsrSpeechRecognition(
                engineFactory = { _, _, _, _, onSegment ->
                    engines[next++].also { it.onSegment = onSegment }
                },
                captureFactory = { FakeCapture() },
            )

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            adapter.load(files, 4)
            assertEquals("same pack and language must be reused", 1, next)

            adapter.start(scope)
            assertTrue("listening was never reported", runBlocking { adapter.listening.first { it } })

            adapter.setSourceLanguage("fr")
            adapter.load(files, 4)
            assertEquals("a language change must rebuild", 2, next)

            await("the replaced recognizer was never released", timeoutMs = WAIT_TIMEOUT_MS) { engines[0].closes > 0 }

            adapter.close()

            await("the final recognizer was never released", timeoutMs = WAIT_TIMEOUT_MS) { engines[1].closes > 0 }
        } finally {
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun retiredSessionFinalizer_doesNotClearReplacementSession() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engines = mutableListOf(FakeEngine(), FakeEngine())
        var nextEngine = 0
        val joinGate = CountDownLatch(1)
        val firstCapture = FakeCapture(joinGate = joinGate)
        val secondCapture = FakeCapture()
        var nextCapture = 0
        val adapter =
            TinyAsrSpeechRecognition(
                engineFactory = { _, _, _, _, onSegment ->
                    engines[nextEngine++].also { it.onSegment = onSegment }
                },
                captureFactory = { if (nextCapture++ == 0) firstCapture else secondCapture },
            )

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            adapter.start(scope)
            assertTrue("listening was never reported", runBlocking { adapter.listening.first { it } })

            adapter.stop()
            assertTrue(
                "the retired session never reached its finalizer",
                firstCapture.enteringJoin.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS),
            )

            // Replace the session while the retired finalizer is still joining
            // the old capture.
            adapter.setSourceLanguage("fr")
            adapter.load(files, 4)
            adapter.start(scope)
            assertTrue("the replacement never started listening", runBlocking { adapter.listening.first { it } })
            assertFalse(adapter.finalizing.value)

            // The retired worker still finalizes its engine after this session
            // was replaced; nothing it does may reach the new transcript.
            engines[0].feed(FloatArray(DRAINED_SAMPLES))
            engines[0].flushText = "stale"
            joinGate.countDown()

            await("the retired recognizer was never released", timeoutMs = WAIT_TIMEOUT_MS) { engines[0].closes > 0 }

            assertTrue("the retired session cleared the replacement's listening", adapter.listening.value)
            assertFalse("the retired session cleared the replacement's finalizing", adapter.finalizing.value)
            assertEquals("the replacement capture was never started", 1, secondCapture.starts)
            assertTrue(
                "the retired session's flush leaked into the replacement transcript: ${adapter.segments.value.map { it.text }}",
                adapter.segments.value.isEmpty(),
            )
        } finally {
            joinGate.countDown()
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun closeWhileListening_doesNotFlushRetiredEngine() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = FakeEngine()
        val joinGate = CountDownLatch(1)
        val capture = FakeCapture(joinGate = joinGate)
        val adapter = adapter(engine, capture)

        try {
            adapter.setSourceLanguage("de")
            adapter.load(files, 4)
            adapter.start(scope)
            assertTrue("listening was never reported", runBlocking { adapter.listening.first { it } })

            engine.feed(FloatArray(DRAINED_SAMPLES))
            adapter.close()
            joinGate.countDown()

            await("the retired recognizer was never released", timeoutMs = WAIT_TIMEOUT_MS) { engine.closes > 0 }

            assertEquals("a retired session must not transcribe buffered audio", 0, engine.flushes)
        } finally {
            joinGate.countDown()
            adapter.close()
            scope.cancel()
        }
    }

    @Test
    fun isDegenerate_coversEmptyPunctuationAndOrphanContractions() {
        val degenerate = listOf("", "   ", "...", "?!", "、。！", "'s", "’d", "’ll")
        degenerate.forEach { assertTrue("expected degenerate: '$it'", isDegenerate(it)) }

        val meaningful = listOf("hello", "it's", "l'été", "你好", "a b")
        meaningful.forEach { assertFalse("unexpected degenerate: '$it'", isDegenerate(it)) }
    }

    private fun adapter(
        engine: FakeEngine,
        capture: FakeCapture,
    ): TinyAsrSpeechRecognition =
        TinyAsrSpeechRecognition(
            engineFactory = { _, _, _, _, onSegment ->
                engine.also { it.onSegment = onSegment }
            },
            captureFactory = { capture },
        )

    private fun await(
        message: String,
        timeoutMs: Long,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) {
                return
            }
            Thread.sleep(POLL_MS)
        }
        throw AssertionError(message)
    }

    private class RecordingFactory {
        @Volatile
        var count: Int = 0

        val languages: MutableList<String?> = mutableListOf()

        @Synchronized
        fun create(
            pack: Path,
            vad: Path,
            threads: Int,
            language: String?,
            onSegment: (SpeechRecognitionSegment) -> Unit,
        ): SpeechRecognitionEngine {
            count += 1
            languages += language
            return FakeEngine(onSegment = onSegment)
        }
    }

    private class FakeEngine(
        var onSegment: (SpeechRecognitionSegment) -> Unit = {},
    ) : SpeechRecognitionEngine {
        private val lock = Any()
        private val fed = mutableListOf<FloatArray>()

        @Volatile
        private var fedSinceFlush = false

        @Volatile
        var processText: String? = null

        @Volatile
        var flushText: String? = null

        @Volatile
        var metricsResult: SpeechRecognitionMetrics? = null

        @Volatile
        var processes: Int = 0

        @Volatile
        var flushes: Int = 0

        @Volatile
        var closes: Int = 0

        fun fedSamples(): Int = synchronized(lock) { fed.sumOf { it.size } }

        override fun feed(pcm: FloatArray) {
            feed(pcm, pcm.size)
        }

        override fun feed(
            pcm: FloatArray,
            length: Int,
        ) {
            synchronized(lock) { fed += pcm.copyOf(length) }
            fedSinceFlush = true
        }

        override fun process(): Long {
            processes += 1
            val text = processText ?: return 0L
            processText = null
            onSegment(segment(text))
            return 1L
        }

        override fun flush(): Long {
            flushes += 1
            val hadAudio = fedSinceFlush
            fedSinceFlush = false
            if (!hadAudio) {
                return 0L
            }
            val text = flushText ?: return 0L
            flushText = null
            onSegment(segment(text))
            return 1L
        }

        override fun reset() = Unit

        override fun metrics(): SpeechRecognitionMetrics? = metricsResult

        override fun close() {
            closes += 1
        }

        private fun segment(text: String): SpeechRecognitionSegment =
            SpeechRecognitionSegment(
                text = text,
                startMs = 0L,
                endMs = 1L,
            )
    }

    private class FakeCapture(
        private val onJoin: (() -> Unit)? = null,
        private val blockStopMs: Long = 0,
        private val failingStart: Boolean = false,
        private val joinGate: CountDownLatch? = null,
    ) : AudioCapture {
        private val _spectrum = MutableStateFlow(FloatArray(SPECTRUM_BAND_COUNT))
        override val spectrum = _spectrum.asStateFlow()

        fun setSpectrum(levels: FloatArray) {
            _spectrum.value = levels.copyOf()
        }

        val enteringJoin = CountDownLatch(1)

        @Volatile
        var starts: Int = 0

        @Volatile
        var stops: Int = 0

        override fun start(scope: CoroutineScope) {
            if (failingStart) {
                throw IllegalStateException("microphone unavailable")
            }
            starts += 1
        }

        override fun stop() {
            stops += 1
            if (blockStopMs > 0) {
                Thread.sleep(blockStopMs)
            }
        }

        override suspend fun join() {
            enteringJoin.countDown()
            joinGate?.await()
            onJoin?.invoke()
        }
    }

    private companion object {
        const val WAIT_TIMEOUT_MS = 10_000L
        const val POLL_MS = 10L
        const val DRAINED_SAMPLES = 64
    }
}
