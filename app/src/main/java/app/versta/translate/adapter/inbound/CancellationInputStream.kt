package app.versta.translate.adapter.inbound

import java.io.FilterInputStream
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException

/**
 * An [InputStream] that stops reading once [isStopped] returns true, so an
 * extraction can be aborted between archive entries or within a large entry.
 */
internal class CancellationInputStream(
    input: InputStream,
    private val isStopped: () -> Boolean,
) : FilterInputStream(input) {
    override fun read(): Int {
        checkStopped()
        return super.read()
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkStopped()
        return super.read(buffer, offset, length)
    }

    private fun checkStopped() {
        if (isStopped()) {
            throw CancellationException("Download cancelled")
        }
    }
}
