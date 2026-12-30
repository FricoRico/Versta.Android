package app.versta.translate.adapter.inbound

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.versta.translate.core.entity.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID

class DownloadWorkerTest {
    @Test
    fun sendStatus_buildsAFreshIntentPerBroadcast() {
        val context = RecordingContext(InstrumentationRegistry.getInstrumentation().targetContext)
        val firstId = UUID.randomUUID()
        val secondId = UUID.randomUUID()
        val firstStatus = DownloadStatus.Progress(1L, 2L)
        val secondStatus = DownloadStatus.Completed

        DownloadWorker.sendStatus(context, DOWNLOAD_LANGUAGE_STATUS_INTENT, firstId, firstStatus)
        DownloadWorker.sendStatus(context, DOWNLOAD_LANGUAGE_STATUS_INTENT, secondId, secondStatus)

        assertEquals(2, context.broadcasts.size)
        val first = context.broadcasts[0]
        val second = context.broadcasts[1]

        assertNotSame(first, second)
        assertEquals(DOWNLOAD_LANGUAGE_STATUS_INTENT, first.action)
        assertEquals(firstId.toString(), first.getStringExtra("taskId"))
        assertEquals(firstStatus, first.extras?.get("status"))
        assertEquals(DOWNLOAD_LANGUAGE_STATUS_INTENT, second.action)
        assertEquals(secondId.toString(), second.getStringExtra("taskId"))
        assertEquals(secondStatus, second.extras?.get("status"))
    }

    @Test
    fun interruptedReplacement_restoresPreviousBundleWhenRegistrationFails() {
        withBundleRoot { root ->
            val installed = File(root, "model")
            val backup = File(root, "model.backup")
            val staged = File(root, "staged")

            backup.mkdirs()
            File(backup, "old.txt").writeText("old")
            staged.mkdirs()
            File(staged, "new.txt").writeText("new")

            val exception =
                assertThrows(IOException::class.java) {
                    DownloadWorker.swapModelBundle(staged, installed, backup) {
                        throw IOException("Registration failed")
                    }
                }

            assertEquals("Registration failed", exception.message)
            assertTrue(File(installed, "old.txt").isFile)
            assertFalse(File(installed, "new.txt").exists())
            assertFalse(backup.exists())
        }
    }

    @Test
    fun interruptedReplacement_replacesPreviousBundleWhenRegistrationSucceeds() {
        withBundleRoot { root ->
            val installed = File(root, "model")
            val backup = File(root, "model.backup")
            val staged = File(root, "staged")

            backup.mkdirs()
            File(backup, "old.txt").writeText("old")
            staged.mkdirs()
            File(staged, "new.txt").writeText("new")

            var registered: File? = null
            DownloadWorker.swapModelBundle(staged, installed, backup) {
                registered = it
            }

            assertEquals(installed, registered)
            assertTrue(File(installed, "new.txt").isFile)
            assertFalse(File(installed, "old.txt").exists())
            assertFalse(backup.exists())
        }
    }

    private fun withBundleRoot(block: (File) -> Unit) {
        val root =
            File(
                InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
                "bundle-swap-${UUID.randomUUID()}",
            )
        root.mkdirs()

        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }

    private class RecordingContext(
        base: Context,
    ) : ContextWrapper(base) {
        val broadcasts = mutableListOf<Intent>()

        override fun sendBroadcast(intent: Intent) {
            broadcasts += intent
        }
    }
}
