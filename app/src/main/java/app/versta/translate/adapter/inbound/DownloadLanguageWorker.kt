package app.versta.translate.adapter.inbound

import android.content.Context
import androidx.work.WorkerParameters
import app.versta.translate.MainApplication
import app.versta.translate.core.entity.DownloadStatus
import app.versta.translate.core.entity.LanguageBundleData
import app.versta.translate.core.entity.LanguageBundleMetadata
import app.versta.translate.core.entity.LanguageModelMetadata
import timber.log.Timber
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

const val DOWNLOAD_LANGUAGE_STATUS_INTENT = "DOWNLOAD_LANGUAGE_STATUS_UPDATE"

class DownloadLanguageWorker(
    context: Context,
    parameters: WorkerParameters,
) : DownloadWorker(context, parameters) {
    override val downloadStatusAction = DOWNLOAD_LANGUAGE_STATUS_INTENT

    private val _languageExtractor = MainApplication.module.extractor
    private val _languageRepository = MainApplication.module.languageRepository

    /**
     * Extracts the downloaded language model.
     */
    override fun extractDownload(
        taskId: UUID,
        file: File,
    ): Boolean {
        try {
            unpack(_languageExtractor, file) { output ->
                val metadata = readMetadata(output)

                if (isStopped) {
                    throw CancellationException("Download cancelled")
                }

                _languageRepository.upsertLanguageModels(metadata)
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
    private fun readMetadata(output: File?): LanguageBundleData {
        if (output == null) {
            throw Exception("Output file is null")
        }

        val bundleMetadataFile = File(output, "metadata.json")
        val languageBundleMetadata =
            _serializer.decodeFromString<LanguageBundleMetadata>(bundleMetadataFile.readText())

        if (!languageBundleMetadata.isValid()) {
            throw Exception("Invalid metadata file")
        }

        val languageModelMetadata =
            languageBundleMetadata.metadata.map {
                val languageMetadataFile = File(output.resolve(it.directory), "metadata.json")

                _serializer
                    .decodeFromString<LanguageModelMetadata>(languageMetadataFile.readText())
                    .setRootPath(
                        path = output.resolve(it.directory).toPath(),
                    )
            }

        if (languageModelMetadata.any { !it.isValid() }) {
            throw Exception("Invalid language metadata file")
        }

        val data =
            LanguageBundleData(
                bundle = languageBundleMetadata,
                languages = languageModelMetadata,
            )

        require(data.isLanguageBoundaryConsistent()) { "Bundle languages do not cover the declared module directions" }

        return data
    }

    companion object {
        private val TAG = DownloadLanguageWorker::class.java.simpleName
    }
}
