package app.versta.translate.adapter.inbound

import app.versta.translate.core.entity.DownloadStatus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs one model download end to end: queued status, a single transfer at a
 * time app-wide, progress reporting, import and a final status.
 *
 * The process-wide [mutex] serialises transfers, so a request that starts while
 * another is downloading waits and reports [DownloadStatus.Queued] until its
 * own turn. Cancellation is reported exactly once as [DownloadStatus.Cancelled].
 */
internal class DownloadRunner(
    private val client: DownloadClient,
    private val isStopped: () -> Boolean,
    private val onPercent: (Int) -> Unit,
    private val onStatus: (DownloadStatus) -> Unit,
    private val claimInstall: () -> Boolean = { true },
    private val importer: (File) -> Boolean,
) {
    private var cancelled = false

    private val reporter =
        DownloadProgressReporter(
            isStopped = isStopped,
            onPercent = onPercent,
            onStatus = ::sendStatus,
        )

    /**
     * Downloads [uri] and imports the result.
     *
     * @return true when the import succeeded, false when it failed.
     * Cancellation is thrown.
     */
    suspend fun run(
        uri: URI,
        checksum: URI?,
    ): Boolean {
        sendStatus(DownloadStatus.Queued)

        try {
            return mutex.withLock {
                if (isStopped()) {
                    cancel()
                }

                onPercent(0)

                var imported = false

                client.download(
                    uri,
                    checksum,
                    object : DownloadListener {
                        override fun onProgressUpdate(
                            downloaded: Long,
                            total: Long,
                        ) = reporter.update(downloaded, total)

                        override fun onCompletion(file: File) {
                            if (isStopped() || !claimInstall()) {
                                cancel()
                            }

                            onPercent(0)

                            sendStatus(DownloadStatus.Processing)
                            imported = importer(file)

                            if (imported) {
                                sendStatus(DownloadStatus.Completed)
                            }
                        }

                        override fun onError(exception: Exception) {
                            if (isStopped() || exception is CancellationException) {
                                sendStatus(DownloadStatus.Cancelled)
                            } else {
                                sendStatus(DownloadStatus.Error(exception))
                            }
                        }
                    },
                )

                imported
            }
        } catch (e: CancellationException) {
            sendStatus(DownloadStatus.Cancelled)
            throw e
        }
    }

    private fun cancel(): Nothing = throw CancellationException("Download cancelled")

    /**
     * Forwards [status], collapsing every cancellation into one
     * [DownloadStatus.Cancelled].
     */
    private fun sendStatus(status: DownloadStatus) {
        if (status is DownloadStatus.Cancelled) {
            if (cancelled) {
                return
            }
            cancelled = true
        }

        onStatus(status)
    }

    private companion object {
        private val mutex = Mutex()
    }
}
