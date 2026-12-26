package app.versta.translate.adapter.inbound

import app.versta.translate.core.entity.DownloadStatus
import kotlin.coroutines.cancellation.CancellationException

/**
 * Coalesces download progress to one update per whole percent step, so a large
 * pack emits at most 101 status broadcasts instead of one per network chunk.
 *
 * Cancellation is checked on every callback, before coalescing, so a stopped
 * download still reports [DownloadStatus.Cancelled] and throws immediately.
 */
internal class DownloadProgressReporter(
    private val isStopped: () -> Boolean,
    private val onPercent: (Int) -> Unit,
    private val onStatus: (DownloadStatus) -> Unit,
) {
    private var previous: Int? = null

    fun update(
        downloaded: Long,
        total: Long,
    ) {
        if (isStopped()) {
            onStatus(DownloadStatus.Cancelled)
            throw CancellationException("Download cancelled")
        }

        val percent = if (total > 0) (downloaded * 100 / total).toInt() else 0
        if (percent == previous) {
            return
        }

        previous = percent
        onPercent(percent)
        onStatus(DownloadStatus.Progress(downloaded, total))
    }
}
