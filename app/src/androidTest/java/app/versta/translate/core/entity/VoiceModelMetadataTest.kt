package app.versta.translate.core.entity

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceModelMetadataTest {
    private val serializer = Json { ignoreUnknownKeys = true }

    private fun bundleMetadata(
        directories: List<String> = listOf("supertonic3"),
        modules: List<String> = listOf("synthesis"),
    ): VoiceBundleMetadata =
        VoiceBundleMetadata(
            id = "supertonic3",
            version = "v2.0.0",
            languages = listOf("en"),
            modules = modules,
            metadata =
                directories.map { directory ->
                    VoiceMetadataFile(
                        directory = directory,
                        languages = listOf("en"),
                        module = VoiceModule.Synthesis,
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
    fun bundleMetadata_whitespaceDirectory_isInvalid() {
        assertFalse(bundleMetadata(directories = listOf("supertonic3", "   ")).isValid())
    }

    @Test
    fun bundleMetadata_decodesSttShapedManifest() {
        val json =
            """
            {
                "id": "supertonic3",
                "version": "v2.0.0",
                "languages": ["en"],
                "modules": ["synthesis"],
                "metadata": [
                    {
                        "directory": "supertonic3",
                        "languages": ["en"],
                        "module": "synthesis"
                    }
                ]
            }
            """.trimIndent()

        val decoded = serializer.decodeFromString<VoiceBundleMetadata>(json)

        assertEquals("supertonic3", decoded.id)
        assertEquals("supertonic3", decoded.metadata.single().directory)
        assertEquals(VoiceModule.Synthesis, decoded.metadata.single().module)
        assertTrue(decoded.isValid())
    }

    @Test
    fun bundleMetadata_rejectsFlatModelManifest() {
        val json =
            """
            {
                "version": "v2.0.0",
                "base_model": "Supertone/supertonic-3",
                "languages": ["en"],
                "architectures": ["Supertonic3"],
                "files": {
                    "inference": { "models": {}, "config": "tts.json" },
                    "tokenizer": { "unicode_indexer": "unicode_indexer.json" },
                    "voices": []
                }
            }
            """.trimIndent()

        assertThrows(SerializationException::class.java) {
            serializer.decodeFromString<VoiceBundleMetadata>(json)
        }
    }

    @Test
    fun bundleMetadata_missingMetadataList_throws() {
        val json =
            """
            {
                "id": "supertonic3",
                "version": "v2.0.0",
                "languages": ["en"],
                "modules": ["synthesis"]
            }
            """.trimIndent()

        assertThrows(SerializationException::class.java) {
            serializer.decodeFromString<VoiceBundleMetadata>(json)
        }
    }

    @Test
    fun modelMetadata_decodesIdAndLanguages() {
        val metadata = serializer.decodeFromString<VoiceModelMetadata>(modelMetadataJson())

        assertEquals("supertonic3", metadata.id)
        assertEquals(listOf("en"), metadata.languages)
    }

    @Test
    fun modelMetadata_defaultsMissingId() {
        val metadata = serializer.decodeFromString<VoiceModelMetadata>(modelMetadataJson(id = null))

        assertEquals("", metadata.id)
        assertEquals(listOf("en"), metadata.languages)
    }

    @Test
    fun modelMetadata_rejectsMissingLanguages() {
        assertThrows(SerializationException::class.java) {
            serializer.decodeFromString<VoiceModelMetadata>(modelMetadataJson(languages = null))
        }
    }

    @Test
    fun metadataFile_serializesSynthesisModule() {
        val file =
            VoiceMetadataFile(
                directory = "supertonic3",
                languages = listOf("en"),
                module = VoiceModule.Synthesis,
            )

        val json = Json.encodeToString(VoiceMetadataFile.serializer(), file)

        assertTrue(json.contains("\"module\":\"synthesis\""))
    }

    private fun modelMetadataJson(
        id: String? = "supertonic3",
        languages: List<String>? = listOf("en"),
    ): String {
        val idLine = id?.let { "\"id\": \"$it\"," } ?: ""
        val languagesLine =
            languages?.let {
                "\"languages\": [${it.joinToString(", ") { language -> "\"$language\"" }}],"
            } ?: ""

        val json =
            """
            {
                $idLine
                $languagesLine
                "version": "v2.0.0",
                "base_model": "Supertone/supertonic-3",
                "architectures": ["Supertonic3"],
                "files": {
                    "inference": { "models": {}, "config": "tts.json" },
                    "tokenizer": { "unicode_indexer": "unicode_indexer.json" },
                    "voices": []
                }
            }
            """.trimIndent()

        return json
    }
}
