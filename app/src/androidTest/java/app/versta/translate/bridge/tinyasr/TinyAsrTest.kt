package app.versta.translate.bridge.tinyasr

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import timber.log.Timber
import java.io.File

/**
 * Real-driver tests for the TinyASR bridge. The guard tests run with the real
 * library and no model, mirroring [app.versta.translate.bridge.leanmt.LeanmtTest].
 *
 * With no TinyASR instrumentation arguments the known-text test is skipped
 * (never faked): see [TinyAsrTestSupport] for the argument names and the
 * committed public-domain clip it uses. A provided but unreadable bundle fails.
 */
class TinyAsrTest {
    @Test
    fun createThenClose_succeeds() {
        TinyAsr().close()
    }

    @Test
    fun load_withMissingPack_throwsLoadErrorAndCanClose() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // A readable VAD keeps the loader from failing on the VAD first, so the
        // missing pack is what the native call reports.
        val readableVad = File.createTempFile("tinyasr-missing-pack", ".onnx", context.cacheDir)
        readableVad.writeText("this is not a Silero VAD")
        val missingPack = File("/nonexistent/tinyasr-model.tzf")
        val recognizer = TinyAsr()

        try {
            assertTrue("VAD fixture should exist: $readableVad", readableVad.isFile)
            assertTrue("pack path should not exist: $missingPack", !missingPack.exists())

            recognizer.load(
                packPath = missingPack.toPath(),
                vadPath = readableVad.toPath(),
            )
            fail("Expected RuntimeException")
        } catch (e: RuntimeException) {
            assertEquals(
                "Failed to load TinyASR model from /nonexistent/tinyasr-model.tzf",
                e.message,
            )
        } finally {
            recognizer.close()
            readableVad.delete()
        }
    }

    @Test
    fun load_withCorruptPack_throwsLoadErrorAndCanClose() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val corrupt = File.createTempFile("tinyasr-corrupt", ".tzf", context.cacheDir)
        corrupt.writeText("this is not a TinyASR pack")
        val corruptVad = File.createTempFile("tinyasr-corrupt", ".onnx", context.cacheDir)
        corruptVad.writeText("this is not a Silero VAD")
        val recognizer = TinyAsr()

        try {
            recognizer.load(
                packPath = corrupt.toPath(),
                vadPath = corruptVad.toPath(),
            )
            fail("Expected RuntimeException")
        } catch (e: RuntimeException) {
            assertTrue(
                "expected a load failure, was '${e.message}'",
                e.message?.startsWith("Failed to load TinyASR model from ") == true,
            )
        } finally {
            recognizer.close()
            corrupt.delete()
            corruptVad.delete()
        }
    }

    @Test
    fun transcribe_beforeLoad_throwsTranscriptionFailed() {
        val recognizer = TinyAsr()

        try {
            recognizer.transcribe(FloatArray(1600))
            fail("Expected RuntimeException")
        } catch (e: RuntimeException) {
            assertEquals("Transcription failed", e.message)
        } finally {
            recognizer.close()
        }
    }

    @Test
    fun transcribe_afterClose_throwsNotInitialized() {
        val recognizer = TinyAsr()
        recognizer.close()

        try {
            recognizer.transcribe(FloatArray(1600))
            fail("Expected RuntimeException")
        } catch (e: RuntimeException) {
            assertEquals("Recognizer is not initialized", e.message)
        }
    }

    @Test
    fun load_afterClose_throwsNotInitialized() {
        val recognizer = TinyAsr()
        recognizer.close()

        try {
            recognizer.load(
                packPath = File("/nonexistent/tinyasr-model.tzf").toPath(),
                vadPath = File("/nonexistent/silero_vad.onnx").toPath(),
            )
            fail("Expected RuntimeException")
        } catch (e: RuntimeException) {
            assertEquals("Recognizer is not initialized", e.message)
        }
    }

    @Test
    fun closeTwice_isIdempotent() {
        val recognizer = TinyAsr()

        recognizer.close()
        recognizer.close()
    }

    @Test
    fun transcribesKnownClip_whenBundleProvided() {
        val group = TinyAsrTestSupport.tinyAsrArguments()
        if (group == null) {
            TinyAsrTestSupport.skip("Set -e tinyasrPack and tinyasrVad (optionally -e asrClip)")
            return
        }
        val pcm = TinyAsrTestSupport.readClip(group.clip)

        TinyAsr().use { recognizer ->
            recognizer.load(
                packPath = TinyAsrTestSupport.requireFile("tinyasrPack", group.pack),
                vadPath = TinyAsrTestSupport.requireFile("tinyasrVad", group.vad),
                nThreads = TinyAsrTestSupport.THREADS,
                language = TinyAsrTestSupport.argument("tinyasrLanguage"),
            )

            val text = recognizer.transcribe(pcm)
            TinyAsrTestSupport.assertKnownText(text)
            Timber.tag(TAG).i("TinyASR known-clip text: $text")
        }
    }

    private companion object {
        val TAG = TinyAsrTest::class.java.simpleName
    }
}
