package app.versta.translate.adapter.outbound

import app.versta.translate.core.entity.SpeechRecognitionModel
import app.versta.translate.core.entity.SpeechRecognitionWithFiles
import kotlinx.coroutines.flow.Flow

interface SpeechRecognitionRepository {
    fun getSpeechRecognitionModels(): Flow<List<SpeechRecognitionWithFiles>>

    fun upsertSpeechRecognitionModel(metadata: SpeechRecognitionModel)

    fun deleteSpeechRecognitionModel(id: String)

    /**
     * Removes models this build can no longer run, freeing their files. Rows
     * whose files cannot be deleted are kept and logged so a later start
     * retries them.
     */
    fun deleteUnsupportedSpeechRecognitionModels()
}
