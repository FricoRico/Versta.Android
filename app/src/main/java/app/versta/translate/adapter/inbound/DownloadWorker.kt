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
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.net.URI
import java.util.ArrayDeque
import java.util.Queue
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

internal data class DownloadQueue(
    val id: UUID,
    val name: String?,
    val uri: URI,
    val checksum: URI,
)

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

    private val _downloadClient = HttpDownloadClient(_downloadDirectory)

    private var _activeTaskFailed = false

    override suspend fun doWork(): Result {
        val taskId = UUID.fromString(inputData.getString("taskId"))

        val name = inputData.getString("name")
        val uri = inputData.getString("uri")?.let { URI(it) }
        val checksum = inputData.getString("checksum")?.let { URI(it) }

        if (uri == null || checksum == null) {
            return Result.failure()
        }

        _queue.add(
            DownloadQueue(
                id = taskId,
                name = name,
                uri = uri,
                checksum = checksum,
            ),
        )

        setForegroundAsync(createForegroundInfo(name))
        handleDownloadQueue()

        return if (_activeTaskFailed) Result.failure() else Result.success()
    }

    /**
     * Handles the download queue.
     */
    private suspend fun handleDownloadQueue() {
        if (_downloading || _queue.isEmpty()) {
            return
        }
        _downloading = true

        try {
            _queue.poll()?.let { task ->
                val reporter =
                    DownloadProgressReporter(
                        isStopped = { isStopped },
                        onPercent = { percent -> setForegroundAsync(createForegroundInfo(task.name, percent)) },
                        onStatus = { status -> setStatus(task.id, status) },
                    )

                _downloadClient.download(
                    task.uri,
                    task.checksum,
                    object : DownloadListener {
                        override fun onProgressUpdate(
                            downloaded: Long,
                            total: Long,
                        ) {
                            reporter.update(downloaded, total)
                        }

                        override fun onCompletion(file: File) {
                            setForegroundAsync(createForegroundInfo(task.name))
                            setStatus(task.id, DownloadStatus.Processing)

                            if (!extractDownload(task.id, file)) {
                                _activeTaskFailed = true
                                return
                            }

                            setStatus(task.id, DownloadStatus.Completed)
                            removeDownloadTask(task.id)
                        }

                        override fun onError(exception: Exception) {
                            if (exception !is CancellationException) {
                                _activeTaskFailed = true
                            }

                            setStatus(task.id, DownloadStatus.Error(exception))
                            removeDownloadTask(task.id)
                        }
                    },
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) {
                return
            }

            _activeTaskFailed = true
            Timber.tag(TAG).e(e)
        } finally {
            _downloading = false
            handleDownloadQueue()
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
     * Removes the download task from the queue.
     */
    private fun removeDownloadTask(taskId: UUID) {
        _queue.removeIf { it.id == taskId }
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
        private var _downloading = false
        private val _queue: Queue<DownloadQueue> = ArrayDeque()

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
