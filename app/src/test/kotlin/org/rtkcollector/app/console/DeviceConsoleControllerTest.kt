package org.rtkcollector.app.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.core.transport.SerialTransport
import java.util.concurrent.CopyOnWriteArrayList

class DeviceConsoleControllerTest {
    @Test
    fun `console reports permission and send failures without recording private input`() {
        val events = mutableListOf<OperatorDiagnostic>()
        val privateCommand = "private receiver command"
        val controller = DeviceConsoleController({ false },
            { throw DeviceConsoleUsbPermissionRequired("private receiver metadata") },
            {}, { events += it; false })
        assertTrue(controller.connect().isFailure)
        assertTrue(controller.send(privateCommand, DeviceConsoleLineEnding.CRLF).isFailure)
        assertEquals(listOf(DiagnosticCode.CONSOLE_USB_ACCESS_REQUIRED, DiagnosticCode.CONSOLE_SEND_FAILED),
            events.map(OperatorDiagnostic::code))
        assertEquals("PERMISSION", events.first().cause.name)
        assertTrue(events.none { it.toRecord().toJsonLine().contains("private receiver") })
    }

    @Test
    fun `console cannot claim a receiver held by maintenance or early service startup`() {
        val transport = FakeTransport()
        val controller = DeviceConsoleController({ false }, { transport }, {})
        val lease = checkNotNull(org.rtkcollector.app.recording.ProcessReceiverConnectionOwnership.tryAcquire())
        try {
            assertFalse(controller.connect().isSuccess)
            assertFalse(transport.opened)
        } finally {
            lease.close()
            controller.disconnect()
        }
    }

    @Test
    fun `a binary burst does not flood the UI with complete history`() {
        val consumed = java.util.concurrent.CountDownLatch(1)
        var remaining = 128
        val transport = object : FakeTransport() {
            override fun readAvailable(maxBytes: Int): ByteArray {
                if (remaining-- > 0) return ByteArray(4096) { 0xFF.toByte() }
                consumed.countDown()
                Thread.sleep(5)
                return byteArrayOf()
            }
        }
        val updates = java.util.concurrent.atomic.AtomicInteger()
        val controller = DeviceConsoleController({ false }, { transport }, { updates.incrementAndGet() })
        try {
            assertTrue(controller.connect().isSuccess)
            assertTrue(consumed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(updates.get() <= 3, "UI received ${updates.get()} updates")
            controller.refreshOutput()
            assertEquals("<FF>".repeat(2048), controller.state.output)
            controller.setPaused(true)
            assertEquals(256, controller.state.pageCount)
            controller.page(255)
            assertEquals("<FF>".repeat(2048), controller.state.output)
            controller.page(1)
            assertEquals(1, controller.state.pageIndex)
            controller.clearOutput()
            assertEquals("", controller.state.output)
            assertEquals(1, controller.state.pageCount)
            controller.setPaused(false)
            assertEquals("", controller.state.output)
        } finally {
            controller.disconnect()
        }
    }

    @Test
    fun `console cannot open while stopped UI still has a service-owned session`() {
        val location = "console-stopping-session"
        val transport = FakeTransport()
        val controller = DeviceConsoleController({ false }, { transport }, {})
        org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry.activate(location)
        try {
            assertFalse(controller.connect().isSuccess)
            assertFalse(transport.opened)
        } finally {
            controller.disconnect()
            org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry.deactivate(location)
        }
    }

    @Test
    fun `send rechecks recording ownership rather than using connect-time state`() {
        var recording = false
        val transport = FakeTransport()
        val controller = DeviceConsoleController({ recording }, { transport }, {})
        try {
            assertTrue(controller.connect().isSuccess)
            recording = true
            assertFalse(controller.send("MODE BASE", DeviceConsoleLineEnding.CRLF).isSuccess)
            assertTrue(transport.written.isEmpty())
        } finally { controller.disconnect() }
    }
    @Test
    fun `connect is rejected while recording is active`() {
        val transport = FakeTransport()
        val states = CopyOnWriteArrayList<DeviceConsoleState>()
        val controller = DeviceConsoleController(
            recordingActive = { true },
            transportFactory = { transport },
            stateListener = states::add,
        )

        val result = controller.connect()

        assertFalse(result.isSuccess)
        assertFalse(transport.opened)
        assertEquals("Stop recording before opening the device console.", controller.state.lastError)
    }

    @Test
    fun `send writes input plus selected line ending`() {
        val transport = FakeTransport()
        val controller = DeviceConsoleController(
            recordingActive = { false },
            transportFactory = { transport },
            stateListener = {},
        )

        try {
            assertTrue(controller.connect().isSuccess)
            assertTrue(controller.send("VERSION", DeviceConsoleLineEnding.CRLF).isSuccess)
            assertEquals("VERSION\r\n", transport.written.decodeToString())
        } finally { controller.disconnect() }
    }

    @Test
    fun `console sends manual and startup commands during continuous binary input`() {
        val reading = java.util.concurrent.CountDownLatch(1)
        val transport = object : FakeTransport() {
            override fun readAvailable(maxBytes: Int): ByteArray {
                reading.countDown()
                Thread.sleep(5)
                return ByteArray(512) { 0xAA.toByte() }
            }
        }
        val controller = DeviceConsoleController({ false }, { transport }, {})
        try {
            controller.connect().getOrThrow()
            assertTrue(reading.await(5, java.util.concurrent.TimeUnit.SECONDS))
            controller.send("UNLOG COM1", DeviceConsoleLineEnding.CRLF).getOrThrow()
            controller.sendInit("um980-n4", "UNLOG COM1", "VERSIONA COM1", DeviceConsoleLineEnding.CRLF).getOrThrow()
            assertEquals("UNLOG COM1\r\nUNLOG COM1\r\nVERSIONA COM1\r\n", transport.written.decodeToString())
            assertEquals(transport.written.size.toLong(), controller.state.sentBytes)
        } finally { controller.disconnect() }
    }

    @Test
    fun `disconnect closes transport`() {
        val transport = FakeTransport()
        val controller = DeviceConsoleController(
            recordingActive = { false },
            transportFactory = { transport },
            stateListener = {},
        )

        controller.connect()
        controller.disconnect()

        assertFalse(transport.isOpen)
    }

    private open class FakeTransport : SerialTransport {
        var opened = false
        var written = ByteArray(0)
        override val isOpen: Boolean
            get() = opened

        override fun open() {
            opened = true
        }

        override fun close() {
            opened = false
        }

        override fun readAvailable(maxBytes: Int): ByteArray = byteArrayOf()

        override fun write(bytes: ByteArray) {
            written += bytes
        }
    }
}
