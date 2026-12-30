package app.versta.translate.adapter.inbound

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.coroutines.cancellation.CancellationException

class CancellationInputStreamTest {
    @Test
    fun singleByteRead_returnsNextByteWhileNotStopped() {
        val stream = CancellationInputStream(ByteArrayInputStream(byteArrayOf(1, 2)), isStopped = { false })

        assertEquals(1, stream.read())
        assertEquals(2, stream.read())
    }

    @Test
    fun bufferRead_returnsRemainingBytesWhileNotStopped() {
        val stream = CancellationInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)), isStopped = { false })
        val buffer = ByteArray(3)
        stream.read()

        assertEquals(3, stream.read(buffer, 0, buffer.size))
        assertArrayEquals(byteArrayOf(2, 3, 4), buffer)
    }

    @Test
    fun bufferRead_returnsEndOfStreamWhileNotStopped() {
        val stream = CancellationInputStream(ByteArrayInputStream(byteArrayOf()), isStopped = { false })
        val buffer = ByteArray(1)

        assertEquals(-1, stream.read(buffer, 0, buffer.size))
    }

    @Test
    fun singleByteRead_throwsOnceStopped() {
        val stream = CancellationInputStream(ByteArrayInputStream(byteArrayOf(1)), isStopped = { true })

        assertThrows(CancellationException::class.java) { stream.read() }
    }

    @Test
    fun bufferRead_throwsOnceStopped() {
        val stream = CancellationInputStream(ByteArrayInputStream(byteArrayOf(1)), isStopped = { true })
        val buffer = ByteArray(1)

        assertThrows(CancellationException::class.java) { stream.read(buffer, 0, buffer.size) }
    }
}
