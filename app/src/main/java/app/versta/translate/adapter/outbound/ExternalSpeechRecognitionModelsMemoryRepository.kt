package app.versta.translate.adapter.outbound

import app.versta.translate.core.entity.ExternalSpeechRecognitionModelDefinition
import app.versta.translate.core.entity.ExternalSpeechRecognitionModelWithState
import app.versta.translate.core.entity.ExternalSpeechRecognitionModels
import app.versta.translate.core.entity.SpeechRecognitionArchitecture
import app.versta.translate.core.entity.SpeechRecognitionWithFiles
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

class ExternalSpeechRecognitionModelsMemoryRepository : ExternalSpeechRecognitionModelsRepository {
    private val _definitions =
        listOf(
            ExternalSpeechRecognitionModelDefinition(
                id = "en-es-it-pt",
                name = "TinyASR en-es-it-pt",
                baseModel = "TelegramMessenger/TinyASR",
                architectures = listOf(SpeechRecognitionArchitecture.TinyASR),
                languages = listOf("en", "es", "it", "pt"),
                size = 34194779,
                version = "v2.0.0",
                bundle = "https://mock.versta.app/tinyasr.en-es-it-pt-bundle.tar.gz",
                checksum = "https://mock.versta.app/tinyasr.en-es-it-pt-bundle.tar.sha256",
            ),
        )

    override fun getDefinitions(): Flow<List<ExternalSpeechRecognitionModelDefinition>> = flowOf(_definitions)

    override fun getDefinition(id: String): Flow<ExternalSpeechRecognitionModelDefinition> = flowOf(_definitions.first { it.id == id })

    override fun getDefinitionsByState(
        imported: Flow<List<SpeechRecognitionWithFiles>>,
    ): Flow<ExternalSpeechRecognitionModels> =
        flowOf(
            ExternalSpeechRecognitionModels(
                installed = emptyList(),
                updates = emptyList(),
                available = _definitions.map { ExternalSpeechRecognitionModelWithState(definition = it) },
            ),
        )
}
