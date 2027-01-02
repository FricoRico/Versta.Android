package app.versta.translate.core.entity

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class SpeechRecognitionWithFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var testRoot: Path
    private lateinit var modelDir: Path

    @Before
    fun setUp() {
        testRoot =
            context.cacheDir
                .toPath()
                .resolve("speech-recognition-with-files-test")
                .resolve(
                    java.util.UUID
                        .randomUUID()
                        .toString(),
                )
        modelDir = testRoot.resolve("fr-de")
        modelDir.createDirectories()
    }

    @After
    fun tearDown() {
        testRoot.deleteRecursively()
    }

    private fun writeMetadata(json: String) {
        modelDir.resolve("metadata.json").writeText(json)
    }

    private fun validMetadataJson(): String =
        """
        {
            "id": "fr-de",
            "version": "v2.0.0",
            "base_model": "TelegramMessenger/TinyASR",
            "languages": ["fr", "de"],
            "architectures": ["TinyASR"],
            "files": {
                "inference": {
                    "model": "fr-de.tzf",
                    "vad": "silero_vad.onnx"
                }
            }
        }
        """.trimIndent()

    private fun createModelFiles() {
        modelDir.resolve("fr-de.tzf").writeText("fake-model-bytes")
        modelDir.resolve("silero_vad.onnx").writeText("fake-vad-bytes")
    }

    private fun expectedSize(): Long {
        val files =
            listOf(
                modelDir.resolve("metadata.json"),
                modelDir.resolve("fr-de.tzf"),
                modelDir.resolve("silero_vad.onnx"),
            )
        return files.sumOf { Files.size(it) }
    }

    @Test
    fun load_missingMetadataFile_throws() {
        try {
            SpeechRecognitionWithFiles.load(id = "fr-de", path = modelDir)
            fail("Expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("metadata file not found"))
        }
    }

    @Test
    fun load_invalidMetadata_throws() {
        val json = validMetadataJson().replace("\"TelegramMessenger/TinyASR\"", "\"\"")
        writeMetadata(json)

        try {
            SpeechRecognitionWithFiles.load(id = "fr-de", path = modelDir)
            fail("Expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("not complete and valid"))
        }
    }

    @Test
    fun load_missingModelFile_throws() {
        writeMetadata(validMetadataJson())

        try {
            SpeechRecognitionWithFiles.load(id = "fr-de", path = modelDir)
            fail("Expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("not complete and valid"))
        }
    }

    @Test
    fun load_validBundle_loadsModel() {
        writeMetadata(validMetadataJson())
        createModelFiles()

        val model = SpeechRecognitionWithFiles.load(id = "fr-de", path = modelDir)

        assertEquals("fr-de", model.id)
        assertEquals("TelegramMessenger/TinyASR", model.baseModel)
        assertEquals(listOf("fr", "de"), model.languages)
        assertEquals("v2.0.0", model.version)
        assertEquals(listOf(SpeechRecognitionArchitecture.TinyASR), model.architectures)
        assertEquals(modelDir.resolve("fr-de.tzf"), model.inference.model)
        assertEquals(modelDir.resolve("silero_vad.onnx"), model.inference.vad)
        assertEquals(expectedSize(), model.size)
        assertTrue(model.isValid())
    }

    @Test
    fun inferenceFilesIsValid_missingModel_returnsFalse() {
        val files =
            SpeechRecognitionInferenceFiles(
                model = modelDir.resolve("fr-de.tzf"),
                vad = modelDir.resolve("silero_vad.onnx"),
            )

        assertEquals(false, files.isValid())
    }

    @Test
    fun inferenceFilesIsValid_allPresent_returnsTrue() {
        createModelFiles()
        val files =
            SpeechRecognitionInferenceFiles(
                model = modelDir.resolve("fr-de.tzf"),
                vad = modelDir.resolve("silero_vad.onnx"),
            )

        assertTrue(files.isValid())
    }
}
