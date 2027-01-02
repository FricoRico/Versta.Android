package app.versta.translate.adapter.outbound

import app.versta.translate.core.entity.ExternalSpeechRecognitionModelDefinition
import app.versta.translate.core.entity.SpeechRecognitionArchitecture
import app.versta.translate.core.entity.SpeechRecognitionInferenceFiles
import app.versta.translate.core.entity.SpeechRecognitionWithFiles
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.file.Paths

class ExternalSpeechRecognitionModelsFileRepositoryTest {
    private fun definitionsJson(largeVersion: String = "v2.0.0"): String =
        """
        [
            {
                "id": "fr-de",
                "name": "TinyASR fr-de",
                "base_model": "TelegramMessenger/TinyASR",
                "architectures": ["TinyASR"],
                "languages": ["fr", "de"],
                "size": 34194779,
                "version": "v1.0.0",
                "bundle": "https://mock.versta.app/tinyasr.fr-de-bundle.tar.gz",
                "checksum": "https://mock.versta.app/tinyasr.fr-de-bundle.tar.sha256"
            },
            {
                "id": "nl-sv-no-da-is-af",
                "name": "TinyASR nl-sv-no-da-is-af",
                "base_model": "TelegramMessenger/TinyASR",
                "architectures": ["TinyASR"],
                "languages": ["nl", "sv", "no", "da", "is", "af"],
                "size": 41102914,
                "version": "$largeVersion",
                "bundle": "https://mock.versta.app/tinyasr.nl-sv-no-da-is-af-bundle.tar.gz",
                "checksum": "https://mock.versta.app/tinyasr.nl-sv-no-da-is-af-bundle.tar.sha256"
            },
            {
                "id": "ja",
                "name": "TinyASR ja",
                "base_model": "TelegramMessenger/TinyASR",
                "architectures": ["TinyASR"],
                "languages": ["ja"],
                "size": 29883021,
                "version": "v1.0.0",
                "bundle": "https://mock.versta.app/tinyasr.ja-bundle.tar.gz",
                "checksum": "https://mock.versta.app/tinyasr.ja-bundle.tar.sha256"
            }
        ]
        """.trimIndent()

    private fun repository(json: String = definitionsJson()): ExternalSpeechRecognitionModelsFileRepository = ExternalSpeechRecognitionModelsFileRepository(ByteArrayInputStream(json.toByteArray()))

    private fun importedModel(
        id: String,
        version: String,
        size: Long,
    ): SpeechRecognitionWithFiles =
        SpeechRecognitionWithFiles(
            id = id,
            path = Paths.get(""),
            baseModel = "TelegramMessenger/TinyASR",
            architectures = listOf(SpeechRecognitionArchitecture.TinyASR),
            languages = listOf("fr", "de"),
            version = version,
            size = size,
            inference =
                SpeechRecognitionInferenceFiles(
                    model = Paths.get("model.bin"),
                    vad = Paths.get("vad.bin"),
                ),
        )

    private fun awaitDefinitions(repo: ExternalSpeechRecognitionModelsFileRepository): List<ExternalSpeechRecognitionModelDefinition> = runBlocking { repo.getDefinitions().first { it.isNotEmpty() } }

    @Test
    fun getDefinitions_parsesAllModels() {
        val repo = repository()

        val definitions = awaitDefinitions(repo)

        assertEquals(3, definitions.size)
        assertEquals(
            listOf("fr-de", "nl-sv-no-da-is-af", "ja"),
            definitions.map { it.id },
        )
        assertTrue(definitions.all { it.isValid() })
    }

    @Test
    fun getDefinition_returnsMatchingModel() {
        val repo = repository()
        awaitDefinitions(repo)

        val definition = runBlocking { repo.getDefinition("nl-sv-no-da-is-af").first() }

        assertEquals("nl-sv-no-da-is-af", definition.id)
        assertEquals("TinyASR nl-sv-no-da-is-af", definition.name)
        assertEquals("TelegramMessenger/TinyASR", definition.baseModel)
    }

    @Test
    fun getDefinitionsByState_sameVersion_marksInstalled() {
        val repo = repository()
        awaitDefinitions(repo)
        val imported = listOf(importedModel("fr-de", "v1.0.0", size = 42L))

        val result =
            runBlocking {
                repo.getDefinitionsByState(flowOf(imported)).first { it.installed.isNotEmpty() }
            }

        assertEquals(listOf("fr-de"), result.installed.map { it.definition.id })
        assertEquals(42L, result.installed.first().extracted)
    }

    @Test
    fun getDefinitionsByState_olderImportedVersion_marksUpdate() {
        val repo = repository()
        awaitDefinitions(repo)
        val imported = listOf(importedModel("nl-sv-no-da-is-af", "v1.0.0", size = 99L))

        val result =
            runBlocking {
                repo.getDefinitionsByState(flowOf(imported)).first { it.updates.isNotEmpty() }
            }

        assertEquals(listOf("nl-sv-no-da-is-af"), result.updates.map { it.definition.id })
        assertEquals(99L, result.updates.first().extracted)
    }

    @Test
    fun getDefinitionsByState_olderImportedDoubleDigitVersion_marksUpdate() {
        val repo = repository(definitionsJson(largeVersion = "v1.10.0"))
        awaitDefinitions(repo)
        // Lexicographic order treats v1.2.0 as newer than v1.10.0; numeric order
        // must still surface the update.
        val imported = listOf(importedModel("nl-sv-no-da-is-af", "v1.2.0", size = 99L))

        val result =
            runBlocking {
                repo.getDefinitionsByState(flowOf(imported)).first()
            }

        assertEquals(listOf("nl-sv-no-da-is-af"), result.updates.map { it.definition.id })
        assertTrue(result.installed.isEmpty())
        assertEquals(
            listOf("fr-de", "ja"),
            result.available.map { it.definition.id },
        )
    }

    @Test
    fun getDefinitionsByState_newerImportedVersion_notMarkedAsUpdate() {
        val repo = repository()
        awaitDefinitions(repo)
        // Lexicographic order treats v10.0.0 as older than v2.0.0; numeric order
        // must not downgrade a newer install.
        val imported = listOf(importedModel("nl-sv-no-da-is-af", "v10.0.0", size = 99L))

        val result =
            runBlocking {
                repo.getDefinitionsByState(flowOf(imported)).first()
            }

        assertTrue(result.updates.none { it.definition.id == "nl-sv-no-da-is-af" })
        assertTrue(result.installed.none { it.definition.id == "nl-sv-no-da-is-af" })
        assertTrue(result.available.none { it.definition.id == "nl-sv-no-da-is-af" })
    }

    @Test
    fun getDefinitionsByState_notImported_marksAvailable() {
        val repo = repository()
        awaitDefinitions(repo)

        val result =
            runBlocking {
                repo.getDefinitionsByState(flowOf(emptyList())).first { it.available.isNotEmpty() }
            }

        assertEquals(
            listOf("fr-de", "nl-sv-no-da-is-af", "ja"),
            result.available.map { it.definition.id },
        )
        assertTrue(result.installed.isEmpty())
        assertTrue(result.updates.isEmpty())
    }

    @Test
    fun getDefinitionsByState_classifiesAllStatesAtOnce() {
        val repo = repository()
        awaitDefinitions(repo)
        val imported =
            listOf(
                importedModel("fr-de", "v1.0.0", size = 42L),
                importedModel("nl-sv-no-da-is-af", "v1.0.0", size = 99L),
            )

        val result =
            runBlocking {
                repo
                    .getDefinitionsByState(flowOf(imported))
                    .first { it.installed.isNotEmpty() && it.updates.isNotEmpty() && it.available.isNotEmpty() }
            }

        assertEquals(listOf("fr-de"), result.installed.map { it.definition.id })
        assertEquals(listOf("nl-sv-no-da-is-af"), result.updates.map { it.definition.id })
        assertEquals(listOf("ja"), result.available.map { it.definition.id })
    }
}
