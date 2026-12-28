package org.rtkcollector.app.receiver

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Um980MaintenanceConnectionCheckTest {
    @Test
    fun `persistent save requires its own complete acknowledgement`() {
        val unrelated = "\$command,CONFIG COM1 230400,response: OK*21\r\n"
        assertFalse(isUm980SaveConfigOkResponse(unrelated.toByteArray()))
        assertFalse(isUm980SaveConfigOkResponse("\$command,saveconfig,response: OK".toByteArray()))
        assertFalse(isUm980SaveConfigOkResponse("\$command,saveconfig,response: ERROR*55\r\n".toByteArray()))
        val chunks = listOf(unrelated, "\$command,save", "config,response: ", "OK*55\r\n").iterator()
        assertTrue(awaitUm980Reply(100, { chunks.next().toByteArray() }, ::isUm980SaveConfigOkResponse))
    }

    @Test
    fun `persistent save accepts a real reply directly after a fragmented binary frame`() {
        val ack = "\$command,saveconfig,response: OK*55\r\n".encodeToByteArray()
        val binary = ByteArray(24 + ack.size + 4)
        binary[0] = 0xaa.toByte(); binary[1] = 0x44; binary[2] = 0xb5.toByte()
        binary[6] = ack.size.toByte()
        ack.copyInto(binary, 24)
        var crc = 0u
        repeat(binary.size - 4) { i ->
            crc = crc xor (binary[i].toInt() and 0xff).toUInt()
            repeat(8) { crc = (crc shr 1) xor if (crc and 1u != 0u) 0xedb88320u else 0u }
        }
        repeat(4) { binary[binary.size - 4 + it] = (crc shr (it * 8)).toByte() }
        assertTrue(org.rtkcollector.receiver.unicore.Um980BinaryParser.isValidFrame(binary))
        assertFalse(isUm980SaveConfigOkResponse(binary))
        assertTrue(isUm980SaveConfigOkResponse(binary + ack))
        val rtcm = ByteArray(ack.size + 6)
        rtcm[0] = 0xd3.toByte()
        rtcm[2] = ack.size.toByte()
        ack.copyInto(rtcm, 3)
        val crc24 = org.rtkcollector.core.correction.Rtcm3Extractor.crc24q(rtcm, rtcm.size - 3)
        repeat(3) { rtcm[rtcm.size - 3 + it] = (crc24 shr (16 - 8 * it)).toByte() }
        assertFalse(isUm980SaveConfigOkResponse(rtcm))
        val input = binary + rtcm + ack
        val chunks = listOf(input.copyOf(12), input.copyOfRange(12, binary.size + 8),
            input.copyOfRange(binary.size + 8, input.size)).iterator()
        assertTrue(awaitUm980Reply(100, chunks::next, um980SaveConfigReplyMatcher(), overlapBytes = 0))
        val split = listOf(binary.copyOf(24), binary.copyOfRange(24, binary.size), ack).iterator()
        val port = Um980MaintenanceReplyStream(split::next)
        port.read()
        val fence = port.rxEnd
        port.read()
        assertFalse(port.acknowledgedSaveSince(fence))
        port.read()
        assertTrue(port.acknowledgedSaveSince(fence))
        val commandBody = "COMMAND,CONFIG COM1 230400,response: OK"
        val commandCrc = commandBody.fold(0) { crc, ch -> crc xor ch.code }
        val checksummedCommand = "\$${commandBody}*${"%02X".format(commandCrc)}\r\n".encodeToByteArray()
        assertTrue(org.rtkcollector.receiver.unicore.ReceiverProtocolHealth.isValidNmea(checksummedCommand))
        val afterGap = listOf(checksummedCommand, ack, rtcm, ack).iterator()
        val gapped = Um980MaintenanceReplyStream(afterGap::next)
        gapped.discardPartialFrame()
        gapped.read()
        val armedAfterGap = gapped.rxEnd
        gapped.read()
        assertFalse(gapped.acknowledgedSaveSince(armedAfterGap))
        gapped.read()
        assertFalse(gapped.acknowledgedSaveSince(armedAfterGap))
        gapped.read()
        assertTrue(gapped.acknowledgedSaveSince(armedAfterGap))
    }

    @Test fun `split version response after unrelated acknowledgments is recognized`() {
        val chunks = listOf(",response: OK", "x".repeat(60) + "#VER", "SIONA,COM1").iterator()
        assertTrue(awaitUm980Reply(1200, { chunks.next().toByteArray() }, ::isPlausibleUm980MaintenanceResponse))
    }

    @Test
    fun `version probe is ascii command with crlf`() {
        assertArrayEquals("VERSION\r\n".toByteArray(Charsets.US_ASCII), um980VersionProbeBytes())
    }

    @Test
    fun `classifies unicore version response as live`() {
        assertTrue(isPlausibleUm980MaintenanceResponse("UM980 firmware 11833\r\n".toByteArray(Charsets.US_ASCII)))
        assertTrue(isPlausibleUm980MaintenanceResponse("Unicore GNSS Receiver\r\n".toByteArray(Charsets.US_ASCII)))
        assertTrue(isPlausibleUm980MaintenanceResponse("#VERSIONA,COM1,0,62.0,FINESTEERING".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `generic nmea streaming does not authorize um980 persistent writes`() {
        assertFalse(
            isPlausibleUm980MaintenanceResponse(
                "\$GNGGA,123519,5000.0,N,01400.0,E,1,12,0.9,287.0,M,0.0,M,,*00\r\n"
                    .toByteArray(Charsets.US_ASCII),
            ),
        )
    }

    @Test
    fun `rejects empty and random bytes`() {
        assertFalse(isPlausibleUm980MaintenanceResponse(ByteArray(0)))
        assertFalse(isPlausibleUm980MaintenanceResponse(byteArrayOf(0x00, 0x01, 0x02, 0x03)))
    }

    @Test
    fun `classifies unicore command ok responses`() {
        assertTrue(isUm980CommandOkResponse("\$command,saveconfig,response: OK*55\r\n".toByteArray(Charsets.US_ASCII)))
        assertTrue(isUm980CommandOkResponse("\$command,Config com1 230400,response: OK*21\r\n".toByteArray(Charsets.US_ASCII)))
        assertFalse(isUm980CommandOkResponse("\$command,saveconfig,response: ERROR*00\r\n".toByteArray(Charsets.US_ASCII)))
    }
}
