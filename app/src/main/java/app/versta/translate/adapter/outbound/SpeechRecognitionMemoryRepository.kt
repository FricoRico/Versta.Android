package app.versta.translate.adapter.outbound

import app.versta.translate.core.entity.SpeechRecognitionArchitecture
import app.versta.translate.core.entity.SpeechRecognitionInferenceFiles
import app.versta.translate.core.entity.SpeechRecognitionModel
import app.versta.translate.core.entity.SpeechRecognitionWithFiles
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlin.io.path.Path

class SpeechRecognitionMemoryRepository : SpeechRecognitionRepository {
    private val _mockPath = Path("")

    private val _models =
        mutableMapOf(
            "en-es-it-pt" to
                SpeechRecognitionWithFiles(
                    id = "en-es-it-pt",
                    path = _mockPath,
                    baseModel = "TelegramMessenger/TinyASR",
                    architectures = listOf(SpeechRecognitionArchitecture.TinyASR),
                    languages = listOf("en", "es", "it", "pt"),
                    version = "v2.0.0",
                    inference =
                        SpeechRecognitionInferenceFiles(
                            model = _mockPath,
                            vad = _mockPath,
                        ),
                ),
        )

    override fun getSpeechRecognitionModels(): Flow<List<SpeechRecognitionWithFiles>> = flowOf(_models.values.toList())

    override fun upsertSpeechRecognitionModel(metadata: SpeechRecognitionModel) {
        return
    }

    override fun deleteSpeechRecognitionModel(id: String) {
        _models.remove(id)
    }

    override fun deleteUnsupportedSpeechRecognitionModels() {
        return
    }
}
