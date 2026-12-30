package app.versta.translate.adapter.inbound

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.versta.translate.MainApplication.Companion.DOWNLOAD_NOTIFICATION_CHANNEL_ID
import app.versta.translate.MainApplication.Companion.DOWNLOAD_NOTIFICATION_ID
import app.versta.translate.R
import app.versta.translate.core.entity.DownloadStatus
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.net.URI
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

abstract class DownloadWorker(
    private val context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    protected abstract val downloadStatusAction: String

    private val _workManager = WorkManager.getInstance(context)

    private val _notification =
        NotificationCompat
            .Builder(applicationContext, DOWNLOAD_NOTIFICATION_CHANNEL_ID)
            .setContentTitle(context.getString(R.string.download_progress_notification_title))
            .setTicker(context.getString(R.string.download_progress_notification_title))
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_delete,
                context.getString(R.string.cancel),
                _workManager.createCancelPendingIntent(
                    id,
                ),
            )

    private val _downloadDirectory = context.cacheDir.resolve("downloads")

    protected open val downloadClient: DownloadClient by lazy { HttpDownloadClient(_downloadDirectory) }

    override suspend fun doWork(): Result {
        val taskId = UUID.fromString(inputData.getString("taskId"))

        val name = inputData.getString("name")
        val uri = inputData.getString("uri")?.let { URI(it) }
        val checksum = inputData.getString("checksum")?.let { URI(it) }

        if (uri == null || checksum == null) {
            return Result.failure()
        }

        return coroutineScope {
            var own: ForegroundInfo? = null
            var installed = false

            val foreground =
                launch {
                    activeForeground.filterNotNull().collect { info ->
                        setForegroundAsync(info)
                    }
                }

            try {
                val runner =
                    DownloadRunner(
                        client = downloadClient,
                        isStopped = { isStopped },
                        onPercent = { percent ->
                            val info = createForegroundInfo(name, percent)
                            own = info
                            activeForeground.value = info
                        },
                        onStatus = { status -> setStatus(taskId, status) },
                        claimInstall = { DownloadInstallGate.claim(id) },
                        importer = { file -> extractDownload(taskId, file) },
                    )

                installed = runner.run(uri, checksum)

                if (installed) {
                    Result.success()
                } else {
                    Result.failure()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).e(e)
                Result.failure()
            } finally {
                if (!installed) {
                    DownloadInstallGate.release(id)
                }

                own?.let { activeForeground.compareAndSet(it, null) }
                foreground.cancel()
            }
        }
    }

    /**
     * Extracts the downloaded model.
     *
     * @return true when the download was extracted and imported successfully,
     * false on failure. A failed extraction broadcasts [DownloadStatus.Error]
     * from the implementation and fails the worker result instead of reporting
     * [DownloadStatus.Completed].
     */
    protected open fun extractDownload(
        taskId: UUID,
        file: File,
    ): Boolean = true

    /**
     * Extracts [file] into a staging directory and swaps it in as the installed
     * bundle, so a cancelled extraction never replaces the installed model.
     * [register] runs once the new bundle is in place; if it throws, the
     * previous bundle is restored and the exception is rethrown.
     *
     * @return the installed model directory.
     */
    protected fun unpack(
        extractor: CompressedFileExtractor,
        file: File,
        register: (File) -> Unit,
    ): File {
        val staging = File(context.filesDir, "unpacked")
        staging.deleteRecursively()

        try {
            val staged =
                file.inputStream().use { stream ->
                    extractor.extract(
                        stream = CancellationInputStream(stream, isStopped = { isStopped }),
                        outputDir = File(staging, file.name.removeSuffix(".tar.gz")),
                    )
                } ?: error("Extracted model is missing")

            if (isStopped) {
                throw CancellationException("Download cancelled")
            }

            val installed = File(context.filesDir, staged.name)
            val backup = File(context.filesDir, "${staged.name}.backup")
            swapModelBundle(staged, installed, backup, register)

            return installed
        } finally {
            staging.deleteRecursively()

            if (!file.delete()) {
                Timber.tag(TAG).e("Deleting file ${file.absolutePath}")
            }
        }
    }

    internal fun setStatus(
        taskId: UUID,
        status: DownloadStatus,
    ) {
        sendStatus(context, downloadStatusAction, taskId, status)
    }

    private fun createForegroundInfo(
        name: String?,
        progress: Int = 0,
    ): ForegroundInfo {
        val notification =
            _notification
                .setProgress(100, progress, progress == 0)
                .apply {
                    if (name != null) {
                        setContentText(
                            applicationContext.getString(
                                R.string.download_progress_notification_content,
                                name,
                            ),
                        )
                    }
                }.build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                DOWNLOAD_NOTIFICATION_ID,
                notification,
                FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(DOWNLOAD_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        /**
         * The notification of the download that currently holds the lock. Every
         * running worker mirrors it, so a promoted waiting worker shows the
         * download that is actually running and its Cancel action targets it.
         */
        private val activeForeground = MutableStateFlow<ForegroundInfo?>(null)

        /**
         * Installs [staged] at [installed], keeping the model already there as
         * [backup] until [register] succeeds.
         *
         * A previous attempt may have died after moving the installed model
         * aside but before installing its replacement, leaving the last
         * known-good bundle only in [backup]. It is recovered before another
         * swap starts. When [register] throws, the previous bundle is restored,
         * the failure is rethrown and a failed restore is attached as
         * suppressed.
         */
        internal fun swapModelBundle(
            staged: File,
            installed: File,
            backup: File,
            register: (File) -> Unit,
        ) {
            if (!installed.exists() && backup.exists() && !backup.renameTo(installed)) {
                error("Could not restore the previous model")
            }

            val hadInstalled = installed.exists()

            backup.deleteRecursively()

            if (hadInstalled && !installed.renameTo(backup)) {
                error("Could not move the installed model aside")
            }

            if (!staged.renameTo(installed)) {
                if (hadInstalled && !backup.renameTo(installed)) {
                    error("Could not install the downloaded model or restore the previous one")
                }
                error("Could not install the downloaded model")
            }

            val failure = runCatching { register(installed) }.exceptionOrNull()

            if (failure != null) {
                installed.deleteRecursively()

                if (hadInstalled && !backup.renameTo(installed)) {
                    failure.addSuppressed(IllegalStateException("Could not restore the previous model"))
                }

                throw failure
            }

            backup.deleteRecursively()
        }

        /**
         * Broadcasts a fresh [Intent] for [status], so a queued broadcast can
         * never have its extras overwritten by a later one.
         */
        internal fun sendStatus(
            context: Context,
            action: String,
            taskId: UUID,
            status: DownloadStatus,
        ) {
            val intent =
                Intent(action).apply {
                    putExtra("taskId", taskId.toString())
                    putExtra("status", status)
                }

            context.sendBroadcast(intent)
        }

        internal val _serializer =
            Json {
                ignoreUnknownKeys = true
                classDiscriminator = "type"
            }

        private val TAG = DownloadWorker::class.java.simpleName
    }
}
