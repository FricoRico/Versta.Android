package app.versta.translate.core.model

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.versta.translate.adapter.inbound.DownloadClient
import app.versta.translate.adapter.inbound.DownloadListener
import app.versta.translate.adapter.inbound.DownloadWorker
import app.versta.translate.core.entity.DownloadStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.SocketTimeoutException
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/**
 * Drives [DownloadManager] through real WorkManager requests and the production
 * [DownloadWorker.doWork]. Only the transfer and the install are faked, so no
 * test touches the network or installs a model.
 */
@RunWith(AndroidJUnit4::class)
class DownloadManagerTest {
    private val fixtures = mutableListOf<Downloads>()

    @After
    fun tearDown() {
        transfers.values.forEach { it.release() }
        transfers.values.filter { it.hasStarted }.forEach { it.awaitEnd() }
        fixtures.forEach { it.awaitResults() }
        onMain { fixtures.forEach { it.unregister() } }
        transfers.clear()
    }

    /** Also runs against the original app, so it uses only the client seam of [TransferWorker]. */
    @Test
    fun cancelAfterFirstDownloadFinished_stopsSecondDownload() {
        val downloads = downloads(TransferWorker::class.java)
        val first = transfer()
        val second = transfer()
        onMain { downloads.queue(first) }
        first.finish()
        assertTrue("First download must complete", awaitRows(downloads.manager))
        assertEquals(1, first.completions.get())
        // The first request has to be finished, or its worker could run the second download.
        assertNotNull("First work request must finish", downloads.awaitResults())

        onMain { downloads.queue(second) }
        assertTrue("Second download must start", second.awaitStart())
        onMain { downloads.manager.cancelDownload() }

        assertTrue("Second download must stop", second.awaitStop())
        assertTrue("Second row must return to idle", awaitRows(downloads.manager))
        assertNotNull(downloads.awaitResults())
        assertEquals("Second download must not complete", 0, second.completions.get())
    }

    @Test
    fun cancel_stopsActiveAndWaitingDownloads() {
        val downloads = downloads()
        val active = transfer()
        val waiting = transfer()
        onMain { downloads.queue(active) }
        assertTrue(active.awaitStart())
        onMain { downloads.queue(waiting) }
        assertTrue("Both workers must run", downloads.awaitRunning())

        onMain { downloads.manager.cancelDownload() }

        assertTrue("Active download must stop", active.awaitStop())
        assertTrue("All rows must return to idle", awaitRows(downloads.manager))
        assertEquals(
            listOf(WorkInfo.State.CANCELLED, WorkInfo.State.CANCELLED),
            downloads.awaitResults(),
        )
        assertFalse(active.hasInstallStarted)
        assertFalse(waiting.hasInstallStarted)
    }

    @Test
    fun cancelActiveDownload_leavesOtherManagersWaitingDownload() {
        val downloads = downloads()
        val active = transfer()
        val other = transfer()
        onMain { downloads.queue(active) }
        assertTrue(active.awaitStart())
        onMain { downloads.queue(other, downloads.otherManager) }
        assertTrue("Both workers must run", downloads.awaitRunning())

        onMain { downloads.manager.cancelDownload() }
        assertTrue(active.awaitStop())
        assertTrue(awaitRows(downloads.manager))
        other.finish()

        assertEquals(
            "Only the cancelled manager's work may stop",
            listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED),
            downloads.awaitResults(),
        )
        assertTrue("Other row must finish", awaitRows(downloads.otherManager))
        assertTrue("Other download must install", other.hasInstallStarted)
        assertEquals(1, other.completions.get())
        assertFalse(active.hasInstallStarted)
    }

    @Test
    fun cancelWaitingDownload_leavesOtherManagersActiveDownload() {
        val downloads = downloads()
        val active = transfer()
        val waiting = transfer()
        onMain { downloads.queue(active, downloads.otherManager) }
        assertTrue(active.awaitStart())
        onMain { downloads.queue(waiting) }
        assertTrue("Both workers must run", downloads.awaitRunning())

        onMain { downloads.manager.cancelDownload() }
        assertTrue("Cancelled row must return to idle", awaitRows(downloads.manager))
        assertTrue("Waiting download must be cancelled", downloads.awaitCancelled())
        active.finish()

        assertEquals(
            "Only the cancelled manager's work may stop",
            listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED),
            downloads.awaitResults(),
        )
        assertTrue("Active row must finish", awaitRows(downloads.otherManager))
        assertEquals(1, active.completions.get())
        assertFalse("Cancelled download must never start", waiting.hasStarted)
    }

    @Test
    fun downloadQueuedAfterCancel_keepsItsRowAndCanBeCancelled() {
        val downloads = downloads()
        val cancelled = transfer()
        val next = transfer()
        onMain { downloads.queue(cancelled) }
        assertTrue(cancelled.awaitStart())

        // One main-thread block: the Cancelled broadcast can only arrive after the new row exists.
        onMain {
            downloads.manager.cancelDownload()
            downloads.queue(next)
        }
        assertTrue(cancelled.awaitStop())
        assertTrue(
            "New row must survive the late broadcast and show progress",
            awaitTasks(downloads.manager) { tasks ->
                tasks.map { it.id } == listOf(next.id) && tasks.single().status is DownloadStatus.Progress
            },
        )

        onMain { downloads.manager.cancelDownload() }

        assertTrue("New download must stop", next.awaitStop())
        assertTrue(awaitRows(downloads.manager))
        assertEquals(
            listOf(WorkInfo.State.CANCELLED, WorkInfo.State.CANCELLED),
            downloads.awaitResults(),
        )
        assertFalse(next.hasInstallStarted)
    }

    @Test
    fun cancelDuringInstall_finishesInstallAndStopsWaitingDownload() {
        val downloads = downloads()
        val installing = transfer(holdInstall = true)
        val waiting = transfer()
        onMain { downloads.queue(installing) }
        assertTrue(installing.awaitStart())
        onMain { downloads.queue(waiting) }
        assertTrue("Both workers must run", downloads.awaitRunning())

        // Holding the main thread keeps the Processing broadcast undelivered until after Cancel.
        var started = false
        var rows = emptyList<UUID>()
        onMain {
            installing.finish()
            started = installing.awaitInstallStart(MAIN_HOLD_MILLIS)
            downloads.manager.cancelDownload()
            rows = downloads.manager.rows
        }
        assertTrue("Install must have started before Cancel", started)
        assertEquals("Only the installing row may stay", listOf(installing.id), rows)

        onMain { downloads.manager.cancelDownload() }
        assertEquals("A second Cancel must spare it too", listOf(installing.id), downloads.manager.rows)
        assertTrue("Waiting download must be cancelled", downloads.awaitCancelled())
        installing.releaseInstall()

        assertEquals(
            "The install must succeed and the waiting download must stop",
            listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED),
            downloads.awaitResults(),
        )
        assertTrue("Row must clear once installed", awaitRows(downloads.manager))
        assertEquals(1, installing.completions.get())
        assertFalse("Waiting download must never start", waiting.hasStarted)
    }

    @Test
    fun cancelBeforeCompletedBroadcastArrives_stillCompletes() {
        val downloads = downloads()
        val installing = transfer(holdInstall = true)
        onMain { downloads.queue(installing) }
        installing.finish()
        assertTrue(installing.awaitInstallStart())

        // Holding the main thread keeps the Completed broadcast undelivered until after Cancel.
        var installed = false
        onMain {
            installing.releaseInstall()
            installed = installing.awaitEnd(MAIN_HOLD_MILLIS)
            downloads.manager.cancelDownload()
        }

        assertTrue(installed)
        assertTrue(awaitRows(downloads.manager))
        assertEquals("An installed model must be reported", 1, installing.completions.get())
    }

    @Test
    fun cancelJustBeforeInstall_preventsIt() {
        val downloads = downloads()
        val verifying = transfer(holdVerification = true)
        onMain { downloads.queue(verifying) }
        verifying.finish()
        assertTrue(verifying.awaitVerification())

        // Released right after Cancel, when WorkManager may not have stopped the worker yet.
        onMain {
            downloads.manager.cancelDownload()
            verifying.releaseVerification()
        }

        assertTrue("Cancelled download must stop", verifying.awaitStop())
        assertTrue(awaitRows(downloads.manager))
        assertNotNull(downloads.awaitResults())
        assertFalse("Cancelled download must not install", verifying.hasInstallStarted)
        assertEquals(0, verifying.completions.get())
    }

    @Test
    fun cancelAfterFailedInstall_clearsItsRow() {
        val downloads = downloads()
        val failed = transfer(installs = false)
        onMain { downloads.queue(failed) }
        failed.finish()
        assertEquals(listOf(WorkInfo.State.FAILED), downloads.awaitResults())

        onMain { downloads.manager.cancelDownload() }

        assertTrue("Failed row must return to idle", awaitRows(downloads.manager))
        assertEquals(0, failed.completions.get())
    }

    @Test
    fun cancelWhileRetryInstalls_keepsItsRowUntilCompleted() {
        val downloads = downloads()
        val failed = transfer(installs = false)
        onMain { downloads.queue(failed) }
        failed.finish()
        assertEquals(listOf(WorkInfo.State.FAILED), downloads.awaitResults())

        // A retry is a new work request for the same task.
        val retry = transfer(id = failed.id, holdInstall = true)
        onMain { downloads.queue(retry) }
        retry.finish()
        assertTrue(retry.awaitInstallStart())

        onMain { downloads.manager.cancelDownload() }
        assertEquals(listOf(retry.id), downloads.manager.rows)
        retry.releaseInstall()

        assertEquals(
            listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED),
            downloads.awaitResults(),
        )
        assertTrue("Row must clear once installed", awaitRows(downloads.manager))
        assertEquals(1, retry.completions.get())
    }

    private fun downloads(workerClass: Class<out DownloadWorker> = InstallWorker::class.java): Downloads {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val downloads = Downloads(context, workerClass)
        onMain { downloads.register() }
        fixtures += downloads
        return downloads
    }

    private fun transfer(
        id: UUID = UUID.randomUUID(),
        holdVerification: Boolean = false,
        holdInstall: Boolean = false,
        installs: Boolean = true,
    ): FakeTransfer {
        val transfer = FakeTransfer(id, holdVerification, holdInstall, installs)
        transfers[id] = transfer
        return transfer
    }

    private fun onMain(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    private val DownloadManager<FakeTask>.rows: List<UUID>
        get() = downloadTasks.value.map { it.id }

    /** Waits until exactly the rows with [ids] are listed. */
    private fun awaitRows(
        manager: DownloadManager<FakeTask>,
        vararg ids: UUID,
    ): Boolean = awaitTasks(manager) { tasks -> tasks.map { it.id } == ids.toList() }

    private fun awaitTasks(
        manager: DownloadManager<FakeTask>,
        predicate: (List<FakeTask>) -> Boolean,
    ): Boolean = await { manager.downloadTasks.first { predicate(it) } } != null

    /**
     * Two managers that share a worker class and a status action, together with
     * the work requests they enqueued.
     */
    private class Downloads(
        context: Context,
        workerClass: Class<out DownloadWorker>,
    ) {
        private val workManager = WorkManager.getInstance(context)
        private val tag = workerClass.name
        private val previous: Set<UUID>
        private var queued = 0

        val manager = DownloadManager<FakeTask>(context, STATUS_ACTION, workerClass)
        val otherManager = DownloadManager<FakeTask>(context, STATUS_ACTION, workerClass)

        init {
            // Leftovers of an interrupted run must not take part in this one.
            workManager.cancelAllWorkByTag(tag)
            val leftovers =
                await {
                    workManager.getWorkInfosByTagFlow(tag).first { infos -> infos.all { it.state.isFinished } }
                }
            previous = checkNotNull(leftovers) { "Leftover work did not finish" }.map { it.id }.toSet()
        }

        fun register() {
            manager.register()
            otherManager.register()
        }

        fun unregister() {
            manager.unregister()
            otherManager.unregister()
        }

        fun queue(
            transfer: FakeTransfer,
            target: DownloadManager<FakeTask> = manager,
        ) {
            queued++
            target.queueDownload(FakeTask(transfer.id))
        }

        /** Waits until every queued request has a running worker. */
        fun awaitRunning(): Boolean = awaitStates { states -> states.all { it == WorkInfo.State.RUNNING } } != null

        /** Waits until WorkManager has cancelled at least one request. */
        fun awaitCancelled(): Boolean = awaitStates { states -> WorkInfo.State.CANCELLED in states } != null

        /**
         * Waits until every queued request has finished.
         *
         * @return their final states in enum order, or null on timeout.
         */
        fun awaitResults(): List<WorkInfo.State>? = awaitStates { states -> states.all { it.isFinished } }

        private fun awaitStates(predicate: (List<WorkInfo.State>) -> Boolean): List<WorkInfo.State>? =
            await {
                workManager
                    .getWorkInfosByTagFlow(tag)
                    .map { infos -> infos.filter { it.id !in previous }.map { it.state }.sorted() }
                    .first { states -> states.size == queued && predicate(states) }
            }
    }

    private class FakeTask(
        override val id: UUID,
        override val status: DownloadStatus = DownloadStatus.Idle,
    ) : DownloadTask {
        override fun copyWithStatus(status: DownloadStatus): DownloadTask = FakeTask(id, status)

        override fun getWorkData(): Map<String, Any> =
            mapOf(
                "taskId" to id.toString(),
                "name" to getName(),
                "uri" to "https://download.invalid/$id",
                "checksum" to "https://download.invalid/$id.sha256",
            )

        override fun getName(): String = "Test model"

        override fun onComplete() {
            transfers.getValue(id).completions.incrementAndGet()
        }
    }

    /** One scripted download, advanced by the test through its latches. */
    private class FakeTransfer(
        val id: UUID,
        holdVerification: Boolean,
        holdInstall: Boolean,
        private val installs: Boolean,
    ) {
        val completions = AtomicInteger()

        private val started = CountDownLatch(1)
        private val finish = CountDownLatch(1)
        private val verifying = CountDownLatch(1)
        private val verified = CountDownLatch(if (holdVerification) 1 else 0)
        private val installStarted = CountDownLatch(1)
        private val installed = CountDownLatch(if (holdInstall) 1 else 0)
        private val stopped = CountDownLatch(1)
        private val ended = CountDownLatch(1)

        val hasStarted: Boolean get() = started.count == 0L
        val hasInstallStarted: Boolean get() = installStarted.count == 0L

        fun finish() = finish.countDown()

        fun releaseVerification() = verified.countDown()

        fun releaseInstall() = installed.countDown()

        fun release() {
            finish()
            releaseVerification()
            releaseInstall()
        }

        fun awaitStart(): Boolean = started.awaitBounded()

        fun awaitVerification(): Boolean = verifying.awaitBounded()

        fun awaitInstallStart(millis: Long = TIMEOUT_MILLIS): Boolean = installStarted.awaitBounded(millis)

        /** Waits until the production listener aborted the transfer; a normal end never counts. */
        fun awaitStop(): Boolean = stopped.awaitBounded()

        fun awaitEnd(millis: Long = TIMEOUT_MILLIS): Boolean = ended.awaitBounded(millis)

        fun run(listener: DownloadListener) {
            started.countDown()
            try {
                read(listener)
                verifying.countDown()
                check(verified.awaitBounded()) { "Verification was never released" }
                listener.onCompletion(File("unused"))
            } catch (e: CancellationException) {
                stopped.countDown()
                throw e
            } finally {
                ended.countDown()
            }
        }

        /** Like the production unpacking, a stopped worker aborts the install. */
        fun install(isStopped: () -> Boolean): Boolean {
            installStarted.countDown()
            check(installed.awaitBounded()) { "Install was never released" }
            if (isStopped()) {
                throw CancellationException("Download cancelled")
            }
            return installs
        }

        private fun read(listener: DownloadListener) {
            repeat(MAX_READS) {
                listener.onProgressUpdate(1, 100)
                if (finish.await(READ_MILLIS, TimeUnit.MILLISECONDS)) {
                    return
                }
            }
            throw SocketTimeoutException("Transfer was never finished")
        }

        private fun CountDownLatch.awaitBounded(millis: Long = TIMEOUT_MILLIS): Boolean = await(millis, TimeUnit.MILLISECONDS)
    }

    /**
     * Follows the HttpDownloadClient contract: callbacks arrive on a background
     * thread, the call ignores coroutine cancellation, and every failure,
     * including one thrown by the listener, is reported and then rethrown.
     */
    private object FakeDownloadClient : DownloadClient {
        override suspend fun download(
            uri: URI,
            checksum: URI?,
            listener: DownloadListener,
        ) {
            suspendCoroutine<Unit> { coroutine ->
                thread(isDaemon = true) {
                    try {
                        transfers.getValue(UUID.fromString(uri.path.removePrefix("/"))).run(listener)
                        coroutine.resume(Unit)
                    } catch (e: Exception) {
                        listener.onError(e)
                        coroutine.resumeWithException(e)
                    }
                }
            }
        }
    }

    /** Fakes only the transfer. Public because WorkManager instantiates workers reflectively. */
    open class TransferWorker(
        context: Context,
        parameters: WorkerParameters,
    ) : DownloadWorker(context, parameters) {
        override val downloadStatusAction = STATUS_ACTION

        override val downloadClient: DownloadClient = FakeDownloadClient
    }

    /** Fakes the install as well, so a test can hold it or let it fail. */
    class InstallWorker(
        context: Context,
        parameters: WorkerParameters,
    ) : TransferWorker(context, parameters) {
        override fun extractDownload(
            taskId: UUID,
            file: File,
        ): Boolean = transfers.getValue(taskId).install { isStopped }
    }

    private companion object {
        const val STATUS_ACTION = "DOWNLOAD_MANAGER_TEST_STATUS"
        const val TIMEOUT_MILLIS = 20_000L

        /** Short enough not to trip the system's main-thread watchdogs. */
        const val MAIN_HOLD_MILLIS = 5_000L
        const val READ_MILLIS = 20L
        const val MAX_READS = 3_000

        val transfers = ConcurrentHashMap<UUID, FakeTransfer>()

        fun <R : Any> await(block: suspend () -> R): R? =
            runBlocking {
                withTimeoutOrNull(TIMEOUT_MILLIS) { block() }
            }
    }
}
