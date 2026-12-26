package org.rtkcollector.app.console

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeviceConsoleModelsTest {
    @Test
    fun `line endings render bytes`() {
        assertArrayEquals(byteArrayOf(13, 10), DeviceConsoleLineEnding.CRLF.bytes)
        assertArrayEquals(byteArrayOf(10), DeviceConsoleLineEnding.LF.bytes)
        assertArrayEquals(byteArrayOf(13), DeviceConsoleLineEnding.CR.bytes)
        assertArrayEquals(byteArrayOf(), DeviceConsoleLineEnding.NONE.bytes)
    }

    @Test
    fun `formatter preserves text and marks binary bytes`() {
        val rendered = DeviceConsoleOutputFormatter.render(byteArrayOf(0x41, 0x0A, 0x00, 0x7F, 0x42))
        assertEquals("A\n<00><7F>B", rendered)
    }

    @Test
    fun `command encoder applies selected ending to each line`() {
        val encoded = DeviceConsoleCommandEncoder.encode("VERSION\nLOG COM1", DeviceConsoleLineEnding.CRLF)
        assertEquals("VERSION\r\nLOG COM1\r\n", encoded.decodeToString())
    }

    @Test
    fun `command encoder preserves text when no line ending is selected`() {
        val encoded = DeviceConsoleCommandEncoder.encode("VERSION\n", DeviceConsoleLineEnding.NONE)
        assertEquals("VERSION\n", encoded.decodeToString())
    }

    @Test
    fun `rolling buffer keeps newest content`() {
        val buffer = DeviceConsoleRollingBuffer(8)
        for (text in listOf("abc", "def", "ghi")) buffer.append(text.encodeToByteArray())
        assertEquals("bcdefghi", buffer.snapshot().decodeToString())
        assertEquals("ghi", buffer.snapshot(3).decodeToString())
        buffer.append("0123456789".encodeToByteArray())
        assertEquals("23456789", buffer.snapshot().decodeToString())
    }

    @Test
    fun `console rates prefer runtime but keep initial available without an implicit receiver switch`() {
        assertEquals(listOf(921600, 230400), consoleBaudRates(230400, 921600))
        assertEquals(listOf(230400), consoleBaudRates(230400, 230400))
    }

    @Test
    fun `send init includes both phases with separate command terminators and skips comments`() {
        val commands = DeviceConsoleCommandEncoder.startup(
            "um980-n4", "# comment\n UNLOG COM1\r\n", "\nVERSIONA COM1\n", DeviceConsoleLineEnding.CRLF,
        )
        assertEquals(listOf("UNLOG COM1\r\n", "VERSIONA COM1\r\n"), commands.map { it.decodeToString() })
        val ubx = DeviceConsoleCommandEncoder.startup(
            "ublox-m8t", "", "!UBX CFG-RATE 1000 1 1", DeviceConsoleLineEnding.CRLF,
        ).single()
        assertArrayEquals(byteArrayOf(0xB5.toByte(), 0x62), ubx.copyOf(2))
    }

    @Test
    fun `none is reserved for manual input not concatenated ASCII startup commands`() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            DeviceConsoleCommandEncoder.startup("um980-n4", "UNLOG COM1", "VERSIONA COM1", DeviceConsoleLineEnding.NONE)
        }
    }

    @Test
    fun `recording active disables console connect`() {
        val idle = DeviceConsoleAvailability.fromRecordingState(recordingActive = false)
        val recording = DeviceConsoleAvailability.fromRecordingState(recordingActive = true)

        assertTrue(idle.canConnect)
        assertFalse(recording.canConnect)
        assertEquals("Stop recording before opening the device console.", recording.message)
    }
}
