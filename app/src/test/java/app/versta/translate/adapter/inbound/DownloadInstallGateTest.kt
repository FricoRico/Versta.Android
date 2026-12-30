package app.versta.translate.adapter.inbound

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DownloadInstallGateTest {
    private val id = UUID.randomUUID()

    @Test
    fun claimedInstall_refusesCancel() {
        assertTrue(DownloadInstallGate.claim(id))

        assertFalse(DownloadInstallGate.cancel(id))
        assertFalse("A repeated cancel must be refused too", DownloadInstallGate.cancel(id))
    }

    @Test
    fun cancelledDownload_refusesClaim() {
        assertTrue(DownloadInstallGate.cancel(id))

        assertFalse(DownloadInstallGate.claim(id))
    }

    @Test
    fun releasedClaim_allowsLaterCancel() {
        assertTrue(DownloadInstallGate.claim(id))
        DownloadInstallGate.release(id)

        assertTrue(DownloadInstallGate.cancel(id))
        assertFalse(DownloadInstallGate.claim(id))
    }

    @Test
    fun release_keepsCancellation() {
        assertTrue(DownloadInstallGate.cancel(id))
        DownloadInstallGate.release(id)

        assertFalse(DownloadInstallGate.claim(id))
    }

    @Test
    fun requests_areDecidedIndependently() {
        val other = UUID.randomUUID()

        assertTrue(DownloadInstallGate.claim(id))
        assertTrue(DownloadInstallGate.cancel(other))
        assertFalse(DownloadInstallGate.cancel(id))
        assertFalse(DownloadInstallGate.claim(other))
    }

    @Test
    fun racingClaimAndCancel_haveExactlyOneWinner() {
        val pool = Executors.newFixedThreadPool(2)

        try {
            repeat(500) {
                val request = UUID.randomUUID()
                val barrier = CyclicBarrier(2)
                val claim =
                    pool.submit(
                        Callable {
                            barrier.await(10, TimeUnit.SECONDS)
                            DownloadInstallGate.claim(request)
                        },
                    )
                val cancel =
                    pool.submit(
                        Callable {
                            barrier.await(10, TimeUnit.SECONDS)
                            DownloadInstallGate.cancel(request)
                        },
                    )

                assertNotEquals(claim.get(10, TimeUnit.SECONDS), cancel.get(10, TimeUnit.SECONDS))
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
