package app.versta.translate.adapter.inbound

import java.util.UUID

/**
 * Decides whether a download may start installing or must stop instead.
 *
 * The download worker claims a request just before its import starts, and
 * [app.versta.translate.core.model.DownloadManager] cancels it when the user
 * stops the downloads. Whichever action comes first wins, so a cancel that
 * wins prevents the install and a claim that wins spares a running install.
 */
internal object DownloadInstallGate {
    private val claimed = mutableSetOf<UUID>()
    private val cancelled = mutableSetOf<UUID>()

    /**
     * Claims the install of [id].
     *
     * @return true when the install may proceed, false when [id] was cancelled.
     */
    @Synchronized
    fun claim(id: UUID): Boolean {
        if (id in cancelled) return false
        claimed += id
        return true
    }

    /**
     * Cancels [id] unless its install was already claimed.
     *
     * @return true when the cancel won, false when the install must continue.
     */
    @Synchronized
    fun cancel(id: UUID): Boolean {
        if (id in claimed) return false
        cancelled += id
        return true
    }

    /**
     * Releases a claim whose install did not succeed, so a later cancel can win.
     */
    @Synchronized
    fun release(id: UUID) {
        claimed -= id
    }
}
