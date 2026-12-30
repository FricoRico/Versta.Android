package app.versta.translate.adapter.inbound

import app.versta.translate.core.entity.DownloadStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.URI
import kotlin.coroutines.Continuation
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadRunnerTest {
    @Test
    fun queuedBehindOtherType_importsAndReportsOnlyAsItsOwnType() =
        downloadTest { client ->
            val languages = ModelType()
            val voices = ModelType()
            val language = Request(this, client, languages, "language")
            val voice = Request(this, client, voices, "voice")
            runCurrent()

            client.transfers[0].progress(50, 100)
            client.transfers[0].complete()
            runCurrent()
            client.transfers[1].progress(25, 100)
            client.transfers[1].complete()
            runCurrent()

            assertEquals(listOf("language" to File("language.tar.gz")), languages.imports)
            assertEquals(listOf("voice" to File("voice.tar.gz")), voices.imports)
            assertEquals(completedAfter(50).map { "language" to it }, languages.statuses)
            assertEquals(completedAfter(25).map { "voice" to it }, voices.statuses)
            assertEquals(Result.success(true), language.outcome)
            assertEquals(Result.success(true), voice.outcome)
        }

    @Test
    fun queuedBehindSameType_importsAndReportsItsOwnTask() =
        downloadTest { client ->
            val languages = ModelType()
            val first = Request(this, client, languages, "first")
            val second = Request(this, client, languages, "second")
            runCurrent()

            client.transfers[0].progress(50, 100)
            client.transfers[0].complete()
            runCurrent()
            client.transfers[1].progress(25, 100)
            client.transfers[1].complete()
            runCurrent()

            assertEquals(
                listOf(
                    "first" to File("first.tar.gz"),
                    "second" to File("second.tar.gz"),
                ),
                languages.imports,
            )
            assertEquals(completedAfter(50), first.statuses)
            assertEquals(completedAfter(25), second.statuses)
            assertEquals(Result.success(true), first.outcome)
            assertEquals(Result.success(true), second.outcome)
        }

    @Test
    fun eachRequest_downloadsItsOwnBundleAndChecksum() =
        downloadTest { client ->
            val first = Request(this, client, ModelType(), "first")
            val second = Request(this, client, ModelType(), "second")
            runCurrent()

            client.transfers[0].complete()
            runCurrent()
            client.transfers[1].complete()
            runCurrent()

            assertEquals(
                listOf(
                    first.uri to first.checksum,
                    second.uri to second.checksum,
                ),
                client.transfers.map { it.uri to it.checksum },
            )
        }

    @Test
    fun waitingRequest_staysQueuedAndUnfinishedUntilItsOwnTaskCompletes() =
        downloadTest { client ->
            Request(this, client, ModelType(), "first")
            val second = Request(this, client, ModelType(), "second")
            runCurrent()

            assertEquals(1, client.transfers.size)
            assertEquals(listOf(DownloadStatus.Queued), second.statuses)
            assertNull(second.outcome)

            client.transfers[0].complete()
            runCurrent()

            assertEquals(2, client.transfers.size)
            assertNull(second.outcome)

            client.transfers[1].complete()
            runCurrent()

            assertEquals(Result.success(true), second.outcome)
        }

    @Test
    fun waitingRequest_doesNotDownloadDuringAnEarlierImport() =
        downloadTest { client ->
            var transfersDuringImport = 0
            Request(this, client, ModelType(), "first") {
                runCurrent()
                transfersDuringImport = client.transfers.size
                true
            }
            val second = Request(this, client, ModelType(), "second")
            runCurrent()

            client.transfers[0].complete()
            assertEquals(1, transfersDuringImport)

            runCurrent()
            client.transfers[1].complete()
            runCurrent()

            assertEquals(Result.success(true), second.outcome)
        }

    @Test
    fun waitingRequest_publishesNoPercentUntilItsTurn() =
        downloadTest { client ->
            Request(this, client, ModelType(), "first") {
                runCurrent()
                true
            }
            val second = Request(this, client, ModelType(), "second")
            runCurrent()

            client.transfers[0].progress(50, 100)
            runCurrent()
            assertEquals(emptyList<Int>(), second.percents)

            client.transfers[0].complete()
            assertEquals(emptyList<Int>(), second.percents)

            runCurrent()
            assertEquals(listOf(0), second.percents)
        }

    @Test
    fun failedFirstDownload_failsOnlyTheFirstRequest() =
        downloadTest { client ->
            val exception = IOException("Connection reset")
            val languages = ModelType()
            val first = Request(this, client, languages, "first")
            val second = Request(this, client, ModelType(), "second")
            runCurrent()

            client.transfers[0].fail(exception)
            runCurrent()
            client.transfers[1].progress(50, 100)
            client.transfers[1].complete()
            runCurrent()

            assertEquals(listOf(DownloadStatus.Queued, DownloadStatus.Error(exception)), first.statuses)
            assertTrue(first.outcome?.exceptionOrNull() is IOException)
            assertTrue(languages.imports.isEmpty())
            assertEquals(completedAfter(50), second.statuses)
            assertEquals(Result.success(true), second.outcome)
        }

    @Test
    fun failedSecondDownload_failsOnlyTheSecondRequest() =
        downloadTest { client ->
            val exception = IOException("Connection reset")
            val voices = ModelType()
            val first = Request(this, client, ModelType(), "first")
            val second = Request(this, client, voices, "second")
            runCurrent()

            client.transfers[0].progress(50, 100)
            client.transfers[0].complete()
            runCurrent()
            client.transfers[1].fail(exception)
            runCurrent()

            assertEquals(completedAfter(50), first.statuses)
            assertEquals(Result.success(true), first.outcome)
            assertEquals(listOf(DownloadStatus.Queued, DownloadStatus.Error(exception)), second.statuses)
            assertTrue(second.outcome?.exceptionOrNull() is IOException)
            assertTrue(voices.imports.isEmpty())
        }

    @Test
    fun failedImport_failsOnlyItsOwnRequestWithoutCompleted() =
        downloadTest { client ->
            val first = Request(this, client, ModelType(), "first") { false }
            val second = Request(this, client, ModelType(), "second")
            runCurrent()

            client.transfers[0].complete()
            runCurrent()
            client.transfers[1].complete()
            runCurrent()

            assertEquals(listOf(DownloadStatus.Queued, DownloadStatus.Processing), first.statuses)
            assertEquals(Result.success(false), first.outcome)
            assertEquals(DownloadStatus.Completed, second.statuses.last())
            assertEquals(Result.success(true), second.outcome)
        }

    @Test
    fun cancelledTransfer_blocksTheNextDownloadUntilItHasUnwound() =
        downloadTest { client ->
            val first = Request(this, client, ModelType(), "first")
            val second = Request(this, client, ModelType(), "second")
            runCurrent()

            first.cancel()
            runCurrent()

            assertEquals(1, client.transfers.size)
            assertEquals(listOf(DownloadStatus.Queued), second.statuses)

            client.transfers[0].progress(10, 100)
            runCurrent()
            client.transfers[1].progress(50, 100)
            client.transfers[1].complete()
            runCurrent()

            assertEquals(completedAfter(50), second.statuses)
            assertEquals(Result.success(true), second.outcome)
        }

    @Test
    fun cancelledWaiter_reportsCancelledAndNeverDownloads() =
        downloadTest { client ->
            Request(this, client, ModelType(), "first")
            val second = Request(this, client, ModelType(), "second")
            runCurrent()

            second.cancel()
            runCurrent()
            client.transfers[0].complete()
            runCurrent()

            assertEquals(1, client.transfers.size)
            assertEquals(listOf(DownloadStatus.Queued, DownloadStatus.Cancelled), second.statuses)
            assertTrue(second.outcome?.exceptionOrNull() is CancellationException)
        }

    @Test
    fun waiterStoppedBeforeItsTurn_reportsCancelledAndNeverDownloads() =
        downloadTest { client ->
            Request(this, client, ModelType(), "first")
            val second = Request(this, client, ModelType(), "second")
            runCurrent()

            second.stopped = true
            client.transfers[0].complete()
            runCurrent()

            assertEquals(1, client.transfers.size)
            assertEquals(listOf(DownloadStatus.Queued, DownloadStatus.Cancelled), second.statuses)
            assertTrue(second.outcome?.exceptionOrNull() is CancellationException)
        }

    @Test
    fun cancelledMidDownload_reportsCancelledOnceAndNeverImports() =
        downloadTest { client ->
            val languages = ModelType()
            val request = Request(this, client, languages, "language")
            runCurrent()

            client.transfers[0].progress(50, 100)
            request.cancel()
            client.transfers[0].progress(60, 100)
            runCurrent()

            assertEquals(cancelledAfter(50), request.statuses)
            assertTrue(languages.imports.isEmpty())
            assertTrue(request.outcome?.exceptionOrNull() is CancellationException)
        }

    @Test
    fun cancelledAfterLastProgress_reportsCancelledOnceAndNeverImports() =
        downloadTest { client ->
            val languages = ModelType()
            val request = Request(this, client, languages, "language")
            runCurrent()

            client.transfers[0].progress(100, 100)
            request.cancel()
            client.transfers[0].complete()
            runCurrent()

            assertEquals(cancelledAfter(100), request.statuses)
            assertTrue(languages.imports.isEmpty())
            assertTrue(request.outcome?.exceptionOrNull() is CancellationException)
        }

    @Test
    fun cancelledDownloadThatLosesConnection_reportsCancelledInsteadOfError() =
        downloadTest { client ->
            val request = Request(this, client, ModelType(), "language")
            runCurrent()

            client.transfers[0].progress(50, 100)
            request.cancel()
            client.transfers[0].fail(IOException("Connection reset"))
            runCurrent()

            assertEquals(cancelledAfter(50), request.statuses)
        }

    @Test
    fun cancelledMidImport_reportsCancelledOnceWithoutErrorOrCompleted() =
        downloadTest { client ->
            val request =
                Request(this, client, ModelType(), "language") {
                    cancel()
                    throw CancellationException("Cancelled while unpacking")
                }
            runCurrent()

            client.transfers[0].complete()
            runCurrent()

            assertEquals(
                listOf(
                    DownloadStatus.Queued,
                    DownloadStatus.Processing,
                    DownloadStatus.Cancelled,
                ),
                request.statuses,
            )
            assertTrue(request.outcome?.exceptionOrNull() is CancellationException)
        }

    @Test
    fun refusedInstallClaim_reportsCancelledOnceAndNeverImports() =
        downloadTest { client ->
            val languages = ModelType()
            val request = Request(this, client, languages, "language", claimInstall = { false })
            runCurrent()

            client.transfers[0].progress(50, 100)
            client.transfers[0].complete()
            runCurrent()

            assertEquals(cancelledAfter(50), request.statuses)
            assertTrue(languages.imports.isEmpty())
            assertTrue(request.outcome?.exceptionOrNull() is CancellationException)
        }

    @Test
    fun installClaim_isTakenOnceAndOnlyAfterTheTransfer() =
        downloadTest { client ->
            var claims = 0
            val request =
                Request(
                    this,
                    client,
                    ModelType(),
                    "language",
                    claimInstall = {
                        claims++
                        true
                    },
                )
            runCurrent()

            client.transfers[0].progress(100, 100)
            assertEquals("A download that is not installing must stay cancellable", 0, claims)

            client.transfers[0].complete()
            runCurrent()

            assertEquals(1, claims)
            assertEquals(completedAfter(100), request.statuses)
            assertEquals(Result.success(true), request.outcome)
        }

    @Test
    fun cancellingEveryRequestOfOneType_leavesOtherTypeToComplete() =
        downloadTest { client ->
            val languages = ModelType()
            val voices = ModelType()
            val active = Request(this, client, languages, "active")
            val waiting = Request(this, client, languages, "waiting")
            val voice = Request(this, client, voices, "voice")
            runCurrent()

            active.cancel()
            waiting.cancel()
            runCurrent()
            client.transfers[0].progress(10, 100)
            runCurrent()
            client.transfers[1].progress(50, 100)
            client.transfers[1].complete()
            runCurrent()

            assertEquals(listOf(active.uri, voice.uri), client.transfers.map { it.uri })
            assertTrue(languages.imports.isEmpty())
            assertEquals(listOf(DownloadStatus.Queued, DownloadStatus.Cancelled), active.statuses)
            assertEquals(listOf(DownloadStatus.Queued, DownloadStatus.Cancelled), waiting.statuses)
            assertEquals(listOf("voice" to File("voice.tar.gz")), voices.imports)
            assertEquals(completedAfter(50), voice.statuses)
            assertEquals(Result.success(true), voice.outcome)
        }

    /**
     * Runs [block] and then unwinds whatever it left behind, so a failed
     * assertion cannot keep the process-wide download lock from other tests.
     */
    private fun downloadTest(block: TestScope.(FakeDownloadClient) -> Unit) =
        runTest {
            val client = FakeDownloadClient()

            try {
                block(client)
            } finally {
                coroutineContext.cancelChildren()
                runCurrent()
                client.transfers
                    .filter { !it.finished }
                    .forEach { it.fail(CancellationException("Test finished")) }
                runCurrent()
            }
        }

    private fun completedAfter(downloaded: Long): List<DownloadStatus> =
        listOf(
            DownloadStatus.Queued,
            DownloadStatus.Progress(downloaded, 100),
            DownloadStatus.Processing,
            DownloadStatus.Completed,
        )

    private fun cancelledAfter(downloaded: Long): List<DownloadStatus> =
        listOf(
            DownloadStatus.Queued,
            DownloadStatus.Progress(downloaded, 100),
            DownloadStatus.Cancelled,
        )

    /**
     * What one model type's importer and status action receive, by task name.
     */
    private class ModelType {
        val statuses = mutableListOf<Pair<String, DownloadStatus>>()
        val imports = mutableListOf<Pair<String, File>>()
    }

    /**
     * One work request. [outcome] stays null for as long as the request runs.
     */
    private class Request(
        scope: TestScope,
        client: DownloadClient,
        private val type: ModelType,
        private val name: String,
        claimInstall: () -> Boolean = { true },
        importer: Request.() -> Boolean = { true },
    ) {
        val uri = URI("https://models.example/$name.tar.gz")
        val checksum = URI("https://models.example/$name.sha256")
        val percents = mutableListOf<Int>()
        var stopped = false
        var outcome: Result<Boolean>? = null
            private set

        val statuses: List<DownloadStatus>
            get() = type.statuses.filter { it.first == name }.map { it.second }

        private val runner =
            DownloadRunner(
                client = client,
                isStopped = { stopped },
                onPercent = { percents += it },
                onStatus = { type.statuses += name to it },
                claimInstall = claimInstall,
            ) { file ->
                type.imports += name to file
                importer()
            }

        private val job = scope.launch { outcome = runCatching { runner.run(uri, checksum) } }

        /**
         * Stops the request like WorkManager does: the stop flag is set and the
         * worker's coroutine is cancelled.
         */
        fun cancel() {
            stopped = true
            job.cancel()
        }
    }

    /**
     * Like [HttpDownloadClient], a transfer ignores coroutine cancellation and
     * only ends through its callbacks. The test drives those callbacks.
     */
    private class FakeDownloadClient : DownloadClient {
        val transfers = mutableListOf<Transfer>()

        override suspend fun download(
            uri: URI,
            checksum: URI?,
            listener: DownloadListener,
        ) = suspendCoroutine<Unit> { continuation ->
            transfers += Transfer(uri, checksum, listener, continuation)
        }
    }

    /**
     * Mirrors [HttpDownloadClient]: completion is delivered before the caller
     * resumes, and an exception thrown by a callback goes to
     * [DownloadListener.onError] and is then thrown from the download.
     */
    private class Transfer(
        val uri: URI,
        val checksum: URI?,
        private val listener: DownloadListener,
        private val continuation: Continuation<Unit>,
    ) {
        var finished = false
            private set

        fun progress(
            downloaded: Long,
            total: Long,
        ) = deliver { listener.onProgressUpdate(downloaded, total) }

        fun complete() =
            deliver {
                listener.onCompletion(File(uri.path.substringAfterLast('/')))
                finished = true
                continuation.resume(Unit)
            }

        fun fail(exception: Exception) {
            finished = true
            listener.onError(exception)
            continuation.resumeWithException(exception)
        }

        private fun deliver(callback: () -> Unit) {
            try {
                callback()
            } catch (e: Exception) {
                fail(e)
            }
        }
    }
}
