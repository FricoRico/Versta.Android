package app.versta.translate.bridge.tinyasr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Trailing hangover: speech that decays below the energy gate before the
 * endpoint commits must keep its quiet tail, or the last word is truncated
 * ("not" becoming "notch" on the committed JFK clip). The floor is non-zero
 * here because a zero-silence floor drops the gate to its absolute minimum and
 * would hide the defect.
 */
class TinyAsrEngineHangoverTest {
    @Test
    fun process_quietTailBelowGate_keepsItWithTheUtterance() {
        val clips = mutableListOf<FloatArray>()
        val engine =
            TinyAsrEngine(
                transcribe = { clip ->
                    clips += clip.copyOf()
                    "text"
                },
                release = {},
                onSegment = {},
            )

        val audio =
            tone(1_024, FLOOR_LEVEL) +
                tone(960, SPEECH_LEVEL) +
                tone(TAIL_MS, TAIL_LEVEL) +
                tone(800, FLOOR_LEVEL)
        engine.feed(audio)
        engine.flush()

        assertEquals(1, clips.size)
        val clip = clips.single()
        val lastVoiced = clip.indices.lastOrNull { abs(clip[it]) > SPEECH_LEVEL / 2 } ?: -1
        assertTrue("clip has no speech", lastVoiced >= 0)
        assertTrue(
            "clip of ${clip.size} samples dropped the quiet tail after the last speech frame",
            clip.drop(lastVoiced + 1).any { abs(it) >= TAIL_LEVEL - LEVEL_TOLERANCE },
        )
        val trailing = clip.size - (lastVoiced + 1)
        assertTrue("$trailing trailing samples is not a bounded hangover", trailing <= samples(400))
    }

    private fun samples(ms: Int): Int = ms * SAMPLES_PER_MS

    /** Square wave at [level], signed in runs so every sample keeps that RMS. */
    private fun tone(
        ms: Int,
        level: Float,
    ): FloatArray = FloatArray(samples(ms)) { if (it / RUN % 2 == 0) level else -level }

    private companion object {
        const val SAMPLES_PER_MS = 16
        const val RUN = 40

        const val FLOOR_LEVEL = 0.016f
        const val SPEECH_LEVEL = 0.2f

        // Below 1.45 times the floor (0.0232), so the gate closes on it.
        const val TAIL_LEVEL = 0.02f
        const val TAIL_MS = 224
        const val LEVEL_TOLERANCE = 0.0001f
    }
}
