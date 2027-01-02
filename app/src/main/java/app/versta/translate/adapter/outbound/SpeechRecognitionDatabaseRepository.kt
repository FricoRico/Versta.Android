package app.versta.translate.adapter.outbound

import app.versta.translate.core.entity.SpeechRecognitionMetadata
import app.versta.translate.core.entity.SpeechRecognitionModel
import app.versta.translate.core.entity.SpeechRecognitionWithFiles
import app.versta.translate.database.DatabaseContainer
import app.versta.translate.utils.executeAsListFlow
import kotlinx.coroutines.flow.map
import okio.Path.Companion.toPath
import timber.log.Timber
import java.io.IOException
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.absolutePathString
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import java.app.versta.translate.database.sqldelight.SpeechRecognitionModel as SpeechRecognitionDatabaseModel

class SpeechRecognitionDatabaseRepository(
    private val database: DatabaseContainer,
) : SpeechRecognitionRepository {
    override fun getSpeechRecognitionModels() =
        database.speechRecognitionModels
            .getAll()
            .executeAsListFlow()
            .map { it.mapNotNull { model -> mapSpeechRecognitionDatabaseModelToSpeechRecognitionFiles(model) } }

    override fun upsertSpeechRecognitionModel(metadata: SpeechRecognitionModel) {
        val data =
            mapSpeechRecognitionMetadataToSpeechRecognitionDatabaseModel(
                data = metadata.model,
            )

        upsertSpeechRecognitionModel(data)
    }

    @OptIn(ExperimentalPathApi::class)
    override fun deleteSpeechRecognitionModel(id: String) {
        database.speechRecognitionModels
            .getById(id = id)
            .executeAsList()
            .map { it.path.toPath().toNioPath() }
            .distinct()
            .forEach { it.deleteRecursively() }

        database.speechRecognitionModels.deleteById(id = id)
    }

    /**
     * Deletes each installed model whose raw architecture row this build no
     * longer supports: first the model directory, then the bundle directory
     * above it when that still holds the bundle `metadata.json`, then the row.
     * A model whose files or row cannot be removed is logged and left in place,
     * so the next app start retries it.
     */
    @OptIn(ExperimentalPathApi::class)
    override fun deleteUnsupportedSpeechRecognitionModels() {
        database.speechRecognitionModels
            .getAll()
            .executeAsList()
            .filter { model -> model.architectures.any { it in UNSUPPORTED_ARCHITECTURES } }
            .forEach { model ->
                try {
                    deleteModelFiles(model)
                    database.speechRecognitionModels.deleteById(id = model.id)
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Failed to delete unsupported speech recognition model '%s'", model.id)
                }
            }
    }

    @OptIn(ExperimentalPathApi::class)
    private fun deleteModelFiles(model: SpeechRecognitionDatabaseModel) {
        val directory =
            model.path
                .takeIf { it.isNotBlank() }
                ?.toPath()
                ?.toNioPath()

        if (directory != null && directory.isAbsolute) {
            if (directory.exists() && !directory.toFile().deleteRecursively()) {
                throw IOException("Could not delete speech recognition model directory '$directory'")
            }

            val bundle = directory.parent
            if (bundle != null && bundle.resolve(BUNDLE_METADATA_FILE).exists() && !bundle.toFile().deleteRecursively()) {
                throw IOException("Could not delete speech recognition model bundle '$bundle'")
            }
        }
    }

    private fun upsertSpeechRecognitionModel(data: SpeechRecognitionDatabaseModel) {
        database.speechRecognitionModels.upsert(
            id = data.id,
            baseModel = data.baseModel,
            architectures = data.architectures,
            path = data.path,
            version = data.version,
        )
    }

    private fun mapSpeechRecognitionMetadataToSpeechRecognitionDatabaseModel(
        data: SpeechRecognitionMetadata,
    ): SpeechRecognitionDatabaseModel =
        SpeechRecognitionDatabaseModel(
            id = data.id,
            baseModel = data.baseModel,
            architectures = data.architectures.map { it.value },
            path = data.root?.absolutePathString() ?: "",
            version = data.version,
        )

    private fun mapSpeechRecognitionDatabaseModelToSpeechRecognitionFiles(data: SpeechRecognitionDatabaseModel?): SpeechRecognitionWithFiles? {
        if (data == null) {
            return null
        }

        val path = data.path.toPath().toNioPath()

        try {
            return SpeechRecognitionWithFiles.load(id = data.id, path = path)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Failed to load speech recognition model files")
            return null
        }
    }

    companion object {
        private val TAG: String =
            SpeechRecognitionDatabaseRepository::class.java.simpleName

        // Architecture values earlier builds stored and this build cannot run.
        private val UNSUPPORTED_ARCHITECTURES = setOf("Whisper")

        private const val BUNDLE_METADATA_FILE = "metadata.json"
    }
}
