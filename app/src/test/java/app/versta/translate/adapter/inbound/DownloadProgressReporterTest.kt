package app.versta.translate.adapter.inbound

import app.versta.translate.core.entity.DownloadStatus
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.blackholeSink
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.cancellation.CancellationException

class DownloadProgressReporterTest {
    @Test
    fun knownLength_coalescesToWholePercents() {
        val total = 200L * 1024 * 1024
        val percents = mutableListOf<Int>()
        val statuses = mutableListOf<DownloadStatus>()
        var callbacks = 0
        var stopChecks = 0

        val reporter =
            DownloadProgressReporter(
                isStopped = {
                    stopChecks++
                    false
                },
                onPercent = { percents += it },
                onStatus = { statuses += it },
            )

        transfer(
            RepeatingSource(total).buffer(),
            blackholeSink().buffer(),
            total,
        ) { downloaded, reportedTotal ->
            callbacks++
            reporter.update(downloaded, reportedTotal)
        }

        assertEquals(25_600, callbacks)
        assertEquals(25_600, stopChecks)
        assertTrue(statuses.size <= 150)
        assertEquals((0..100).toList(), percents)
        assertEquals(DownloadStatus.Progress(total, total), statuses.last())
    }

    @Test
    fun unknownLength_sendsOnlyOneStatus() {
        val total = -1L
        val size = 5L * 8192
        val percents = mutableListOf<Int>()
        val statuses = mutableListOf<DownloadStatus>()

        val reporter =
            DownloadProgressReporter(
                isStopped = { false },
                onPercent = { percents += it },
                onStatus = { statuses += it },
            )

        transfer(RepeatingSource(size).buffer(), blackholeSink().buffer(), total, reporter::update)

        assertEquals(listOf(0), percents)
        assertEquals(listOf(DownloadStatus.Progress(8192, total)), statuses)
    }

    @Test
    fun twoTasksEachSendTheirFirstStatus() {
        val statusesByTask = mutableListOf<List<DownloadStatus>>()

        repeat(2) {
            val statuses = mutableListOf<DownloadStatus>()
            val reporter =
                DownloadProgressReporter(
                    isStopped = { false },
                    onPercent = {},
                    onStatus = { statuses += it },
                )

            transfer(RepeatingSource(8192).buffer(), blackholeSink().buffer(), -1L, reporter::update)
            statusesByTask += statuses
        }

        assertTrue(statusesByTask.all { it.size == 1 })
    }

    @Test
    fun stoppedAfterFirstCallback_sendsCancelledAndThrows() {
        val total = 2L * 8192
        val statuses = mutableListOf<DownloadStatus>()
        var stopChecks = 0

        val reporter =
            DownloadProgressReporter(
                isStopped = { ++stopChecks > 1 },
                onPercent = {},
                onStatus = { statuses += it },
            )

        assertThrows(CancellationException::class.java) {
            transfer(RepeatingSource(total).buffer(), blackholeSink().buffer(), total, reporter::update)
        }

        assertEquals(
            listOf(
                DownloadStatus.Progress(8192, total),
                DownloadStatus.Cancelled,
            ),
            statuses,
        )
    }

    private class RepeatingSource(
        private val size: Long,
    ) : Source {
        private val chunk = ByteArray(8192)
        private var remaining = size

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            if (remaining == 0L) {
                return -1L
            }

            val count = minOf(byteCount, remaining, chunk.size.toLong()).toInt()
            sink.write(chunk, 0, count)
            remaining -= count
            return count.toLong()
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() = Unit
    }
}
