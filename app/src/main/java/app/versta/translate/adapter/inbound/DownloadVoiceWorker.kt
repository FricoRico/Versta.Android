package app.versta.translate.adapter.inbound

import android.content.Context
import androidx.work.WorkerParameters
import app.versta.translate.MainApplication
import app.versta.translate.core.entity.DownloadStatus
import app.versta.translate.core.entity.VoiceBundleMetadata
import app.versta.translate.core.entity.VoiceModel
import app.versta.translate.core.entity.VoiceModelMetadata
import timber.log.Timber
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

const val DOWNLOAD_VOICE_STATUS_INTENT = "DOWNLOAD_VOICE_STATUS_UPDATE"

class DownloadVoiceWorker(
    context: Context,
    parameters: WorkerParameters,
) : DownloadWorker(context, parameters) {
    override val downloadStatusAction = DOWNLOAD_VOICE_STATUS_INTENT

    private val _voiceExtractor = MainApplication.module.extractor
    private val _voiceRepository = MainApplication.module.voiceRepository

    /**
     * Extracts the downloaded language model.
     */
    override fun extractDownload(
        taskId: UUID,
        file: File,
    ): Boolean {
        try {
            unpack(_voiceExtractor, file) { output ->
                val metadata = readMetadata(output)

                if (isStopped) {
                    throw CancellationException("Download cancelled")
                }

                _voiceRepository.upsertVoiceModel(metadata)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setStatus(taskId, DownloadStatus.Error(e))
            Timber.tag(TAG).e(e, "Extracting file ${file.absolutePath}")
            return false
        }

        return true
    }

    /**
     * Reads the metadata file from the extracted model.
     */
    private fun readMetadata(output: File?): VoiceModel {
        if (output == null) {
            throw Exception("Output directory is null")
        }

        val bundleMetadataFile = File(output, "metadata.json")
        val voiceBundleMetadata =
            _serializer.decodeFromString<VoiceBundleMetadata>(bundleMetadataFile.readText())

        if (!voiceBundleMetadata.isValid()) {
            throw Exception("Invalid metadata file")
        }

        val voiceMetadataEntry =
            voiceBundleMetadata.metadata.firstOrNull()
                ?: error("No voice synthesis module metadata found")

        val modelDir = output.resolve(voiceMetadataEntry.directory)
        val voiceMetadataFile = File(modelDir, "metadata.json")
        val voiceMetadata =
            _serializer
                .decodeFromString<VoiceModelMetadata>(voiceMetadataFile.readText())
                .setRootPath(
                    path = modelDir.toPath(),
                )

        if (!voiceMetadata.isValid()) {
            throw Exception("Invalid voice metadata file")
        }

        return VoiceModel(
            bundle = voiceBundleMetadata,
            model = voiceMetadata,
        )
    }

    companion object {
        private val TAG = DownloadVoiceWorker::class.java.simpleName
    }
}
