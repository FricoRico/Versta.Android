package app.versta.translate.core.entity

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SpeechRecognitionMetadataTest {
    private fun bundleMetadata(
        directories: List<String> = listOf("fr-de"),
        modules: List<String> = listOf("recognition"),
    ): SpeechRecognitionBundleMetadata =
        SpeechRecognitionBundleMetadata(
            id = "fr-de",
            version = "v2.0.0",
            languages = listOf("fr", "de"),
            modules = modules,
            metadata =
                directories.map { directory ->
                    SpeechRecognitionMetadataFile(
                        directory = directory,
                        languages = listOf("fr", "de"),
                        module = SpeechRecognitionModule.Recognition,
                    )
                },
        )

    @Test
    fun bundleMetadata_validFields_isValid() {
        assertTrue(bundleMetadata().isValid())
    }

    @Test
    fun bundleMetadata_emptyModules_isInvalid() {
        assertFalse(bundleMetadata(modules = emptyList()).isValid())
    }

    @Test
    fun bundleMetadata_emptyDirectory_isInvalid() {
        assertFalse(bundleMetadata(directories = listOf("")).isValid())
    }

    @Test
    fun bundleMetadata_noMetadataEntries_isValidWhenModulesPresent() {
        assertTrue(bundleMetadata(directories = emptyList()).isValid())
    }

    @Test
    fun bundleMetadata_serializesAndDeserializes() {
        val json = Json.encodeToString(SpeechRecognitionBundleMetadata.serializer(), bundleMetadata())

        val decoded = Json.decodeFromString(SpeechRecognitionBundleMetadata.serializer(), json)

        assertEquals(bundleMetadata().id, decoded.id)
        assertEquals(bundleMetadata().modules, decoded.modules)
        assertEquals(bundleMetadata().metadata, decoded.metadata)
    }

    @Test
    fun metadataFile_serializesModule() {
        val file =
            SpeechRecognitionMetadataFile(
                directory = "fr-de",
                languages = listOf("fr", "de"),
                module = SpeechRecognitionModule.Recognition,
            )

        val json = Json.encodeToString(SpeechRecognitionMetadataFile.serializer(), file)

        assertTrue(json.contains("\"module\":\"recognition\""))
    }

    @Test
    fun architecture_tinyAsr_value() {
        assertEquals("TinyASR", SpeechRecognitionArchitecture.TinyASR.value)
    }

    @Test
    fun filesMetadata_tinyAsrPack_decodes() {
        val json =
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

        val metadata = Json.decodeFromString(SpeechRecognitionMetadata.serializer(), json)

        assertEquals(listOf(SpeechRecognitionArchitecture.TinyASR), metadata.architectures)
        assertEquals("fr-de.tzf", metadata.files.inference.model)
        assertEquals("silero_vad.onnx", metadata.files.inference.vad)
    }

    @Test
    fun filesMetadata_unknownArchitecture_isRejected() {
        val json =
            """
            {
                "id": "fr-de",
                "version": "v2.0.0",
                "base_model": "ggerganov/whisper.cpp",
                "languages": ["fr", "de"],
                "architectures": ["Whisper"],
                "files": {
                    "inference": {
                        "model": "model.bin",
                        "vad": "vad.bin"
                    }
                }
            }
            """.trimIndent()

        try {
            Json.decodeFromString(SpeechRecognitionMetadata.serializer(), json)
            fail("Expected SerializationException")
        } catch (_: SerializationException) {
        }
    }
}
