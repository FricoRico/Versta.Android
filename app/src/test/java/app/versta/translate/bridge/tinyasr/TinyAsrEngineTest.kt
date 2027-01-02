package app.versta.translate.bridge.tinyasr

import app.versta.translate.core.entity.SpeechRecognitionSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min
import kotlin.random.Random

/**
 * Endpointing behaviour of [TinyAsrEngine] on synthetic 16 kHz audio. Levels
 * and durations stay well clear of the energy gate's tunable values; only the
 * 600 ms endpoint and the 15 s ceiling are fixed expectations.
 */
class TinyAsrEngineTest {
    private class Session(
        private val text: (FloatArray) -> String = { "text" },
    ) {
        val clips = mutableListOf<FloatArray>()
        val segments = mutableListOf<SpeechRecognitionSegment>()
        var releases = 0

        val engine: SpeechRecognitionEngine =
            TinyAsrEngine(
                transcribe = { clip ->
                    clips.add(clip.copyOf())
                    text(clip)
                },
                release = { releases++ },
                onSegment = { segment -> segments.add(segment) },
            )

        /** Feeds [audio] like the microphone does: one reused buffer, polled as it fills. */
        fun play(audio: FloatArray) {
            val buffer = FloatArray(CHUNK)
            var offset = 0
            while (offset < audio.size) {
                val read = min(CHUNK, audio.size - offset)
                audio.copyInto(buffer, 0, offset, offset + read)
                engine.feed(buffer, read)
                engine.process()
                offset += read
            }
        }

        fun drain() {
            repeat(MAX_PASSES) {
                if (engine.process() == 0L) {
                    return
                }
            }
            fail("process() never reported an exhausted buffer")
        }
    }

    private fun samples(ms: Int): Int = ms * SAMPLES_PER_MS

    private fun silence(ms: Int): FloatArray = FloatArray(samples(ms))

    private fun noise(
        ms: Int,
        level: Float,
    ): FloatArray {
        val random = Random(7)
        return FloatArray(samples(ms)) { (random.nextFloat() * 2 - 1) * level }
    }

    /**
     * Speech-like audio: 256 ms voiced, then a 64 ms dip at [dip]. Voiced
     * samples vary in level so lost, repeated or reordered audio is visible.
     */
    private fun talk(
        ms: Int,
        dip: Float = 0f,
    ): FloatArray =
        FloatArray(samples(ms)) {
            val level = if (it % samples(320) < samples(256)) 0.2f + (it % 997) * 0.0001f else dip
            if (it / 40 % 2 == 0) level else -level
        }

    private fun voiced(audio: FloatArray): List<Float> = audio.filter { abs(it) > 0.1f }

    private fun assertSpeechPreserved(
        audio: FloatArray,
        clips: List<FloatArray>,
    ) {
        val expected = voiced(audio)
        val actual = clips.flatMap { voiced(it) }
        assertEquals("voiced samples transcribed", expected.size, actual.size)
        assertTrue("voiced samples were altered or reordered", expected == actual)
    }

    private fun assertWithinCeiling(clips: List<FloatArray>) {
        clips.forEach {
            assertTrue("clip of ${it.size} samples exceeds 15 s", it.size <= samples(15_000) + FRAME)
        }
    }

    @Test
    fun process_speechThenSilence_commitsOnce() {
        val session = Session { "hello" }
        val audio = silence(320) + talk(960) + silence(10_000)

        session.play(audio)

        assertEquals(listOf("hello"), session.segments.map { it.text })
        assertEquals(1, session.clips.size)
        assertSpeechPreserved(audio, session.clips)
    }

    @Test
    fun process_commit_reportsConsumedAudio() {
        val session = Session()
        session.engine.feed(silence(320) + talk(960) + silence(800))

        assertTrue(session.engine.process() > 0)
        assertEquals(1, session.segments.size)
    }

    @Test
    fun process_ongoingSpeech_commitsNothingYet() {
        val session = Session()

        session.play(silence(320) + talk(4_800))

        assertTrue(session.clips.isEmpty())
        assertTrue(session.segments.isEmpty())
    }

    @Test
    fun process_pauseShorterThanEndpoint_keepsOneUtterance() {
        val session = Session()
        val audio = silence(320) + talk(960) + silence(400) + talk(960) + silence(800)

        session.play(audio)

        assertEquals(1, session.segments.size)
        assertSpeechPreserved(audio, session.clips)
    }

    @Test
    fun process_pauseLongerThanEndpoint_splitsUtterances() {
        val session = Session()
        val audio = silence(320) + talk(960) + silence(800) + talk(1_280) + silence(800)

        session.play(audio)

        assertEquals(2, session.segments.size)
        assertTrue(session.segments[1].startMs >= session.segments[0].endMs)
        assertSpeechPreserved(audio, session.clips)
    }

    @Test
    fun process_backloggedUtterances_stillSplitsAtPause() {
        val session = Session()
        val audio = silence(320) + talk(960) + silence(800) + talk(1_280) + silence(800)

        session.engine.feed(audio)
        session.drain()

        assertEquals(2, session.segments.size)
        assertSpeechPreserved(audio, session.clips)
    }

    @Test
    fun process_speechFromFirstSample_keepsFirstSyllable() {
        val session = Session()
        val audio = talk(960) + silence(800)

        session.play(audio)

        assertEquals(1, session.segments.size)
        assertSpeechPreserved(audio, session.clips)
    }

    @Test
    fun process_speechOverBackgroundNoise_commitsOnce() {
        val session = Session()
        val audio = noise(1_000, 0.015f) + talk(960, dip = 0.01f) + noise(800, 0.015f)

        session.play(audio)

        assertEquals(1, session.segments.size)
        assertSpeechPreserved(audio, session.clips)
    }

    @Test
    fun process_silence_neverTranscribes() {
        val session = Session()

        session.play(silence(10_000) + noise(10_000, 0.001f))

        assertTrue(session.clips.isEmpty())
        assertTrue(session.segments.isEmpty())
    }

    @Test
    fun process_steadyNoise_neverTranscribes() {
        val session = Session()

        session.play(noise(30_000, 0.05f))

        assertTrue(session.clips.isEmpty())
        assertTrue(session.segments.isEmpty())
    }

    @Test
    fun process_longSilence_doesNotGrowNextUtterance() {
        val session = Session()
        val audio = silence(60_000) + talk(960) + silence(800)

        session.play(audio)

        assertEquals(1, session.clips.size)
        assertTrue("clip kept ${session.clips[0].size} samples", session.clips[0].size <= samples(4_000))
        assertSpeechPreserved(audio, session.clips)
    }

    @Test
    fun flush_afterLongNoise_leavesBoundedAudioAndNoSegment() {
        val session = Session { "" }
        session.play(noise(30_000, 0.05f))

        session.engine.flush()

        assertTrue(session.clips.sumOf { it.size } <= samples(2_000))
        assertTrue(session.segments.isEmpty())
    }

    @Test
    fun process_emptyText_emitsNoSegment() {
        val session = Session { "" }

        session.play(silence(320) + talk(960) + silence(800))

        assertEquals(1, session.clips.size)
        assertTrue(session.segments.isEmpty())
    }

    @Test
    fun segment_afterDroppedSilence_keepsSessionTime() {
        val session = Session()

        session.play(silence(10_000) + talk(960) + silence(800))

        // Voiced audio spans 10 000-10 896 ms; allow pre-roll, the trailing
        // endpoint and one frame of rounding.
        val segment = session.segments.single()
        assertTrue("startMs=${segment.startMs}", segment.startMs in 8_900L..10_000L)
        assertTrue("endMs=${segment.endMs}", segment.endMs in 10_864L..11_900L)
    }

    @Test
    fun process_longUtterance_cutsAtQuietestFrameAndCarriesRemainder() {
        val session = Session()
        val audio = silence(320) + talk(20_000, dip = 0.01f) + silence(800)
        // The only true silence near the 15 s ceiling, so the cut belongs here.
        audio.fill(0f, samples(14_000), samples(14_100))

        session.play(audio)

        assertEquals(2, session.clips.size)
        assertEquals(2, session.segments.size)
        assertSpeechPreserved(audio.copyOf(samples(14_000)), session.clips.take(1))
        assertSpeechPreserved(audio, session.clips)
        assertWithinCeiling(session.clips)
        assertTrue(session.segments[1].startMs >= session.segments[0].endMs)
    }

    @Test
    fun process_backlogBeyondCeiling_splitsWithoutLosingAudio() {
        val session = Session()
        val audio = silence(320) + talk(40_000, dip = 0.01f)
        session.engine.feed(audio)

        session.drain()
        session.engine.flush()

        assertSpeechPreserved(audio, session.clips)
        assertWithinCeiling(session.clips)
    }

    @Test
    fun flush_backlogBeyondCeiling_emitsEverything() {
        val session = Session()
        val audio = silence(320) + talk(40_000, dip = 0.01f)
        session.engine.feed(audio)

        session.engine.flush()

        assertSpeechPreserved(audio, session.clips)
        assertEquals(session.clips.size, session.segments.size)
        assertWithinCeiling(session.clips)
    }

    @Test
    fun flush_speechWithoutTrailingSilence_commitsItOnce() {
        val session = Session()
        val audio = silence(320) + talk(2_000)
        session.play(audio)
        assertTrue(session.segments.isEmpty())

        session.engine.flush()
        session.engine.flush()

        assertEquals(1, session.segments.size)
        assertEquals(1, session.clips.size)
        assertSpeechPreserved(audio, session.clips)
    }

    // A word spoken straight after tapping the microphone has no quieter audio
    // to be measured against yet; stopping must still not discard it.
    @Test
    fun flush_shortWordBeforeAnyPause_isNotLost() {
        val session = Session()
        val audio = talk(250)
        session.play(audio)

        session.engine.flush()

        assertEquals(1, session.segments.size)
        assertSpeechPreserved(audio, session.clips)
    }

    @Test
    fun feed_reusedBuffer_keepsOnlyReadSamples() {
        val session = Session()
        val speech = silence(320) + talk(960)
        val buffer = speech + FloatArray(CHUNK) { 0.9f }

        session.engine.feed(buffer, speech.size)
        buffer.fill(0.9f)
        session.engine.feed(silence(800))
        session.drain()

        assertEquals(1, session.segments.size)
        assertSpeechPreserved(speech, session.clips)
    }

    @Test
    fun feed_duringTranscription_neitherBlocksNorLosesAudio() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val session =
            Session {
                entered.countDown()
                resume.await(TIMEOUT_SEC, TimeUnit.SECONDS)
                "text"
            }
        val first = silence(320) + talk(960) + silence(800)
        val second = talk(1_280) + silence(800)
        val executor = Executors.newFixedThreadPool(2)

        try {
            session.engine.feed(first)
            val processing = executor.submit(Callable { session.engine.process() })
            assertTrue("transcription never started", entered.await(TIMEOUT_SEC, TimeUnit.SECONDS))

            // Times out if feed() waits for the transcription to finish.
            executor.submit(Callable { session.engine.feed(second) }).get(TIMEOUT_SEC / 2, TimeUnit.SECONDS)
            resume.countDown()
            processing.get(TIMEOUT_SEC, TimeUnit.SECONDS)
        } finally {
            resume.countDown()
            executor.shutdownNow()
        }
        session.drain()

        assertEquals(2, session.segments.size)
        assertSpeechPreserved(first + second, session.clips)
    }

    @Test
    fun process_failedPass_continuesWithNextUtterance() {
        var passes = 0
        val session =
            Session {
                passes++
                check(passes > 1) { "Transcription failed" }
                "second"
            }

        session.play(silence(320) + talk(960) + silence(800) + talk(960) + silence(800))

        assertEquals(listOf("second"), session.segments.map { it.text })
        assertEquals(2, passes)
    }

    @Test
    fun flush_failedPass_doesNotThrow() {
        val session = Session { error("Transcription failed") }
        session.play(silence(320) + talk(960))

        session.engine.flush()

        assertEquals(1, session.clips.size)
        assertTrue(session.segments.isEmpty())
    }

    @Test
    fun reset_discardsBufferedAudio() {
        val session = Session()
        session.play(silence(320) + talk(960))

        session.engine.reset()
        session.engine.flush()

        assertTrue(session.segments.isEmpty())
    }

    @Test
    fun reset_restartsSessionTime() {
        val session = Session()
        session.play(silence(5_000) + talk(960) + silence(800))

        session.engine.reset()
        session.play(silence(480) + talk(960) + silence(800))

        assertEquals(2, session.segments.size)
        assertTrue(session.segments[1].startMs in 0L..480L)
    }

    @Test
    fun metrics_describeTranscribedAudioOnly() {
        val session =
            Session {
                Thread.sleep(5)
                "text"
            }
        session.play(silence(10_000) + talk(960) + silence(800))

        val metrics = checkNotNull(session.engine.metrics())

        assertEquals(1L, metrics.passCount)
        assertEquals(session.clips.single().size / 16_000.0, metrics.processedAudioSec, 0.001)
        assertTrue(metrics.commitComputeMs > 0)
        val expected = metrics.processedAudioSec * 1_000 / metrics.commitComputeMs
        assertEquals(expected, metrics.rtf, expected * 0.001)
    }

    @Test
    fun metrics_withoutPasses_haveFiniteSpeed() {
        val metrics = Session().engine.metrics()

        assertEquals(0L, metrics?.passCount ?: 0L)
        assertTrue((metrics?.rtf ?: 0.0).isFinite())
    }

    @Test
    fun reset_clearsMetrics() {
        val session = Session()
        session.play(silence(320) + talk(960) + silence(800))

        session.engine.reset()

        assertEquals(0L, session.engine.metrics()?.passCount ?: 0L)
    }

    @Test
    fun close_releasesRecognizer() {
        val session = Session()

        session.engine.close()

        assertEquals(1, session.releases)
    }

    private companion object {
        const val SAMPLES_PER_MS = 16
        const val CHUNK = 1_024
        const val FRAME = 512
        const val MAX_PASSES = 100
        const val TIMEOUT_SEC = 10L
    }
}
