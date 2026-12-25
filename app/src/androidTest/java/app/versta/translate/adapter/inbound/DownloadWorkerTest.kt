package app.versta.translate.adapter.inbound

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.versta.translate.core.entity.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test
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

    private class RecordingContext(
        base: Context,
    ) : ContextWrapper(base) {
        val broadcasts = mutableListOf<Intent>()

        override fun sendBroadcast(intent: Intent) {
            broadcasts += intent
        }
    }
}
