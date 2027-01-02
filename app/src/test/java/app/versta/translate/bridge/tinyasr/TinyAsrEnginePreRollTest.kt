package app.versta.translate.bridge.tinyasr

import app.versta.translate.core.entity.SpeechRecognitionSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.min
import kotlin.random.Random

/**
 * Pre-roll behaviour when a whole backlog arrives in one chunk, as it does on
 * the stop drain: only analyzed silence may be trimmed, so the frame just
 * before the first speech frame keeps its ~1 s of lead-in. Also covers a word
 * that starts on the very first frame: with no quieter audio observed yet it
 * must still open an utterance and keep its whole tail.
 */
class TinyAsrEnginePreRollTest {
    @Test
    fun backloggedSpeech_keepsAboutOneSecondOfPreRoll() {
        val clips = mutableListOf<FloatArray>()
        val segments = mutableListOf<SpeechRecognitionSegment>()
        val engine =
            TinyAsrEngine(
                transcribe = { clip ->
                    clips += clip.copyOf()
                    "text"
                },
                release = {},
                onSegment = { segment -> segments += segment },
            )

        engine.feed(silence(3_000) + talk(960) + silence(800))
        engine.flush()

        assertEquals(1, clips.size)
        assertEquals(1, segments.size)
        assertTrue(
            "clip of ${clips[0].size} samples lost the pre-roll before speech",
            clips[0].size >= samples(1_400),
        )
    }

    // Tapping the microphone and speaking at once leaves no silence to measure
    // the first word against; a stop must still transcribe it whole.
    @Test
    fun flush_wordStartingOnFirstFrame_keepsTheWholeWord() {
        val recorder = Recorder()
        val audio = word(WORD_MS)

        recorder.play(audio)
        recorder.engine.flush()

        assertEquals(1, recorder.clips.size)
        assertEquals(1, recorder.segments.size)
        assertWordPreserved(audio, recorder.clips.single())
    }

    // A word below the first-frame gate (0.05) that starts on frame 0 never
    // opens an utterance, yet stopping must still hand it to the recognizer
    // instead of dropping it silently.
    @Test
    fun flush_quietWordStartingOnFirstFrame_isTranscribed() {
        val recorder = Recorder()
        val audio = word(WORD_MS, QUIET_WORD_LEVEL)

        recorder.play(audio + silence(300))
        recorder.engine.flush()

        assertEquals(1, recorder.clips.size)
        assertEquals(1, recorder.segments.size)
        assertWordPreserved(audio, recorder.clips.single(), QUIET_WORD_LEVEL)

        recorder.engine.flush()
        assertEquals("a second flush must not emit the fallback again", 1, recorder.clips.size)
    }

    // The same word followed by the endpoint pause must commit exactly once,
    // without being dropped or split by its own level.
    @Test
    fun process_wordStartingOnFirstFrame_thenSilence_commitsOnce() {
        val recorder = Recorder()
        val audio = word(WORD_MS)

        recorder.play(audio + silence(800))

        assertEquals(1, recorder.clips.size)
        assertEquals(1, recorder.segments.size)
        assertWordPreserved(audio, recorder.clips.single())
        assertEquals("the committed audio must not be transcribed again", 0L, recorder.engine.process())
    }

    // A silent start must not latch the gate open: once steady noise raises the
    // floor, that noise stops counting as speech, so a following word commits
    // at the endpoint instead of waiting for the 15 s ceiling.
    @Test
    fun process_silenceThenSteadyNoise_doesNotLatchTheGateOpen() {
        val recorder = Recorder()
        recorder.play(silence(1_000) + noise(NOISE_MS, NOISE_LEVEL))

        assertTrue(
            "silence-then-noise produced ${recorder.clips.size} transcription passes",
            recorder.clips.size <= 1,
        )

        val committed = recorder.clips.size
        recorder.play(talk(960) + silence(800))

        assertEquals("the word after steady noise must commit exactly once", committed + 1, recorder.clips.size)
        assertTrue(
            "clip of ${recorder.clips.last().size} samples ran to the 15 s ceiling instead of the endpoint",
            recorder.clips.last().size < samples(15_000),
        )
        assertTrue(recorder.segments.isNotEmpty())
    }

    @Test
    fun process_steadyNoiseAboveInitialGate_doesNotHoldTheGateOpen() {
        val recorder = Recorder()
        val level = 0.1f // About 0.058 RMS, above the 0.05 startup threshold.
        recorder.play(noise(40_000, level))

        val committed = recorder.clips.size
        assertTrue("steady noise produced $committed transcription passes", committed <= 1)

        // The same noise continues under the word and through the pause.
        val audio = noise(960 + 800, level)
        talk(960).forEachIndexed { index, sample -> audio[index] += sample }
        recorder.play(audio)

        assertEquals("the word must commit during the pause", committed + 1, recorder.clips.size)
        assertTrue("the clip must end before the ceiling", recorder.clips.last().size < samples(15_000))
    }

    @Test
    fun process_wordOverSteadyNoise_keepsQuieterSyllablesUntilThePause() {
        val recorder = Recorder()
        val background = 0.03f
        recorder.play(word(4_000, background))
        assertTrue("steady noise alone opened a clip", recorder.clips.isEmpty())

        // A brief onset followed by sustained quieter speech. Losing the
        // final syllables to the noise floor would split or truncate the word.
        val speech = word(320, 0.07f) + word(1_280, 0.045f)
        recorder.play(speech)
        assertTrue("the word ended while speech was still present", recorder.clips.isEmpty())
        recorder.play(word(800, background))

        assertEquals(1, recorder.clips.size)
        val clip = recorder.clips.single()
        assertEquals("lost speech over the background", speech.size, clip.count { abs(it) > background })
    }

    // A pause over ordinary background that keeps varying within a few percent
    // must still reach the 600 ms endpoint. Taking the minimum of the history
    // lets one frame near the quiet end lower the keep-open threshold below the
    // rest of the background, so no 19 silence frames ever line up; the low
    // percentile of the history keeps the floor at the background's typical
    // level instead.
    @Test
    fun process_varyingPauseBackground_thenWord_commitsAtTheEndpoint() {
        val recorder = Recorder()

        recorder.play(pauseBackground(3_200) + word(960, 0.2f) + pauseBackground(1_280))

        assertEquals("a word over varying background must commit at the endpoint", 1, recorder.clips.size)
        assertTrue(
            "clip of ${recorder.clips.single().size} samples ran to the 15 s ceiling instead of the endpoint",
            recorder.clips.single().size < samples(15_000),
        )
    }

    @Test
    fun process_varyingPauseBackgroundAlone_neverOpens() {
        val recorder = Recorder()

        recorder.play(pauseBackground(30_000))

        assertTrue("background alone opened ${recorder.clips.size} clips", recorder.clips.isEmpty())
    }

    private class Recorder {
        val clips = mutableListOf<FloatArray>()
        val segments = mutableListOf<SpeechRecognitionSegment>()

        val engine =
            TinyAsrEngine(
                transcribe = { clip ->
                    clips += clip.copyOf()
                    "word"
                },
                release = {},
                onSegment = { segment -> segments += segment },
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
    }

    private fun assertWordPreserved(
        word: FloatArray,
        clip: FloatArray,
        level: Float = WORD_LEVEL,
    ) {
        val expected = word.filter { abs(it) > level / 2 }
        val actual = clip.filter { abs(it) > level / 2 }

        assertTrue("the clip has no word audio", expected.isNotEmpty())
        assertEquals("word samples transcribed", expected.size, actual.size)
        assertTrue("word samples were altered or reordered", expected == actual)
    }

    private fun samples(ms: Int): Int = ms * SAMPLES_PER_MS

    private fun silence(ms: Int): FloatArray = FloatArray(samples(ms))

    /** Seeded uniform noise with RMS about 0.58 times [level]. */
    private fun noise(
        ms: Int,
        level: Float,
    ): FloatArray {
        val random = Random(7)
        return FloatArray(samples(ms)) { (random.nextFloat() * 2 - 1) * level }
    }

    private fun talk(ms: Int): FloatArray =
        FloatArray(samples(ms)) {
            val level = if (it % samples(320) < samples(256)) 0.2f else 0f
            if (it / 40 % 2 == 0) level else -level
        }

    /**
     * Frames whose RMS cycles through the levels measured in a real clip's
     * pauses. Each frame is a square wave, so its RMS equals that level exactly
     * and no RNG is involved.
     */
    private fun pauseBackground(ms: Int): FloatArray {
        val frames = ms * SAMPLES_PER_MS / BACKGROUND_FRAME
        return FloatArray(frames * BACKGROUND_FRAME) { sample ->
            val frame = sample / BACKGROUND_FRAME
            val level = pauseLevels[frame % pauseLevels.size]
            val sign = if ((sample % BACKGROUND_FRAME) / BACKGROUND_RUN % 2 == 0) 1f else -1f
            level * sign
        }
    }

    /** A quiet but clearly voiced word, around [level] RMS on every sample. */
    private fun word(
        ms: Int,
        level: Float = WORD_LEVEL,
    ): FloatArray = FloatArray(samples(ms)) { if (it / RUN % 2 == 0) level else -level }

    private companion object {
        const val SAMPLES_PER_MS = 16
        const val CHUNK = 1_024
        const val RUN = 40
        const val WORD_LEVEL = 0.07f
        const val QUIET_WORD_LEVEL = 0.03f
        const val WORD_MS = 400

        const val NOISE_LEVEL = 0.05f
        const val NOISE_MS = 30_000

        const val BACKGROUND_FRAME = 512
        const val BACKGROUND_RUN = 32

        // Frame RMS values observed in the JFK clip's pauses. Everything above
        // 1.3 x the minimum keeps the old gate open, while the low percentile
        // sits near 0.0070 so 1.45 x it clears the whole range.
        val pauseLevels = floatArrayOf(0.0070f, 0.0074f, 0.0078f, 0.0082f, 0.0086f, 0.0090f, 0.0094f, 0.0098f)
    }
}
