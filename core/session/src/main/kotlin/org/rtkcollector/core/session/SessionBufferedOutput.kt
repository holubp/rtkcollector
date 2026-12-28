package org.rtkcollector.core.session

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream

/** Once a sink reports an uncertain partial write, never send its pending bytes again. */
class SessionBufferedOutput(private val sink: OutputStream, bufferSize: Int = 8192) : OutputStream() {
    private val buffered = BufferedOutputStream(sink, bufferSize)
    private var failed: Throwable? = null
    private var closed = false

    @Synchronized
    override fun write(value: Int) = writable { buffered.write(value) }

    @Synchronized
    override fun write(bytes: ByteArray, offset: Int, length: Int) =
        writable { buffered.write(bytes, offset, length) }

    @Synchronized
    override fun flush() = writable { buffered.flush() }

    @Synchronized
    override fun close() {
        if (closed) return
        var failure: Throwable? = null
        try {
            if (failed == null) flush()
        } catch (error: Throwable) {
            failure = error
        } finally {
            closed = true
            // BufferedOutputStream.close() can retry bytes from a failed flush.
            try { sink.close() } catch (error: Throwable) {
                if (failure == null) failure = error
                else if (failure !== error) failure.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }

    private inline fun writable(action: () -> Unit) {
        if (closed) throw IOException("Session output is closed.")
        failed?.let { throw IOException("Session output cannot retry a failed write.", it) }
        try { action() } catch (error: Throwable) {
            failed = error
            throw error
        }
    }
}
