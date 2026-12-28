package org.rtkcollector.core.session

import java.io.OutputStream

/** Once claimed, only the artifact worker may enter its underlying provider. */
class SessionDeferredOutput(private val open: () -> OutputStream) : OutputStream() {
    private var stream: OutputStream? = null
    private var attempted = false
    private var closed = false

    fun prepare() {
        check(!closed) { "Session artifact was closed." }
        if (stream == null) {
            check(!attempted) { "Session artifact failed to open." }
            attempted = true
            stream = open()
        }
    }

    private fun writable(): OutputStream {
        prepare()
        return checkNotNull(stream)
    }

    override fun write(value: Int) = writable().write(value)
    override fun write(bytes: ByteArray, offset: Int, length: Int) = writable().write(bytes, offset, length)
    override fun flush() { stream?.flush() }
    override fun close() {
        if (closed) return
        closed = true
        stream?.close()
    }
}
