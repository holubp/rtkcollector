package org.rtkcollector.app.receiver

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.app.recording.ProcessReceiverConnectionOwnership
import org.rtkcollector.core.transport.SerialTransport

class FirmwareQueryTest {
    private class Port(
        val reply: ByteArray = byteArrayOf(),
        val beforeClose: () -> Unit = {},
    ) : SerialTransport {
        override var isOpen = false
        val writes = mutableListOf<String>()
        var closed = false
        override fun open() { isOpen = true }
        override fun close() { beforeClose(); isOpen = false; closed = true }
        override fun readAvailable(maxBytes: Int) = reply
        override fun write(bytes: ByteArray) { writes += bytes.decodeToString() }
    }

    @Test fun `UM980 query signals closing before native close and releases only afterwards`() {
        var closing = false
        var notifiedWhileOwned = false
        val port = Port(("#VERSIONA,79,GPS,FINE,2326,378237000,17548,0,18,889;" +
            "\"UM980\",\"R4.10Build17548\",\"private\"*69785d16\r\n").toByteArray()) {
            notifiedWhileOwned = closing && ProcessReceiverConnectionOwnership.isOwned
        }
        val version = queryFirmware("um980-n4", { true }, { port }, onClosing = { closing = true })
        assertTrue(notifiedWhileOwned)
        assertEquals(FirmwareVersion("UM980", "R4.10Build17548"), version)
        assertEquals(listOf("VERSIONA\r\n"), port.writes)
        assertTrue(port.closed)
        assertFalse(ProcessReceiverConnectionOwnership.isOwned)
    }

    @Test fun `unsupported or busy receivers are never opened`() {
        val port = Port()
        assertThrows(IllegalArgumentException::class.java) {
            queryFirmware("generic-nmea", { true }, { port })
        }
        assertThrows(IllegalStateException::class.java) {
            queryFirmware("um980-n4", { false }, { port })
        }
        checkNotNull(ProcessReceiverConnectionOwnership.tryAcquire()).use {
            assertThrows(IllegalStateException::class.java) {
                queryFirmware("um980-n4", { true }, { port })
            }
        }
        assertFalse(port.closed)
        assertTrue(port.writes.isEmpty())
    }

    @Test fun `timeout writes one poll and retires USB without setup or save`() {
        val port = Port()
        var time = 0L
        assertThrows(IllegalStateException::class.java) {
            queryFirmware("um980-n4", { true }, { port }) { time += 500L; time }
        }
        assertEquals(listOf("VERSIONA\r\n"), port.writes)
        assertTrue(port.closed)
        assertFalse(ProcessReceiverConnectionOwnership.isOwned)
    }

    @Test fun `cancellation during open prevents poll and releases lease`() {
        val port = Port()
        assertThrows(IllegalStateException::class.java) {
            queryFirmware("um980-n4", { !port.isOpen }, { port })
        }
        assertTrue(port.closed)
        assertTrue(port.writes.isEmpty())
        assertFalse(ProcessReceiverConnectionOwnership.isOwned)
    }
}
