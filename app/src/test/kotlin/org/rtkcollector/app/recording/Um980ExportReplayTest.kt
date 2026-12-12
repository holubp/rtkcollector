package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.core.correction.Rtcm3Extractor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Um980ExportReplayTest {
    @Test
    fun `routes binary solution ppp and quality and rejects damaged frames`() {
        val best = um980ReplayFrame(2118, 120)
        val pppFrame = um980ReplayFrame(1026, 72)
        val dop = um980ReplayFrame(954, 46)
        val damaged = best.copyOf().apply { this[30] = (this[30].toInt() xor 1).toByte() }
        val solution = Output()
        val ppp = Output()
        val quality = Output()
        Um980ExportReplay.replay(Input(best + damaged + pppFrame + dop), null, solution, ppp, quality)
        assertEquals(1, solution.toString("UTF-8").lines().count { it.isNotEmpty() })
        assertTrue(solution.toString("UTF-8").contains("\"source\":\"BESTNAVB\""))
        assertTrue(ppp.toString("UTF-8").contains("\"source\":\"PPPNAVB\""))
        assertTrue(quality.toString("UTF-8").contains("\"source\":\"STADOPB\""))
    }

    @Test
    fun `replays fragmented mixed streams without closing them`() {
        val gga = nmea("GPGGA,123519,4807.038,N,01131.000,E,4,12,0.8,545.4,M,46.9,M,,")
        val best = ascii("BESTNAVA,COM1,0;SOL_COMPUTED,NARROW_INT,50.0,14.0,287.0")
        val pppLine = ascii("PPPNAVA,COM1,0;SOL_COMPUTED,PPP,51.0,15.0,288.0")
        val frame = rtcm()
        val receiver = Input((gga + best + pppLine).encodeToByteArray() + frame + "\$GPGGA,incomplete".encodeToByteArray())
        val corrections = Input(frame + frame.copyOfRange(0, 3))
        val solution = Output()
        val ppp = Output()
        val quality = Output()

        Um980ExportReplay.replay(receiver, corrections, solution, ppp, quality)

        assertEquals("""{"replayed":true,"type":"nmea-gga","talker":"GPGGA","utcTime":"123519","latDeg":48.1173,"lonDeg":11.516666666666667,"fixQuality":4,"satelliteCount":12,"hdop":0.8,"altitudeM":545.4,"geoidSeparationM":46.9,"ellipsoidalHeightM":592.3,"differentialAgeS":null,"stationId":null}
{"replayed":true,"type":"um980-ascii-solution","logName":"BESTNAVA","solutionStatus":"SOL_COMPUTED","positionType":"NARROW_INT","latDeg":50.0,"lonDeg":14.0,"heightM":287.0}
""", solution.toString("UTF-8"))
        assertEquals("""{"replayed":true,"type":"um980-ascii-solution","logName":"PPPNAVA","solutionStatus":"SOL_COMPUTED","positionType":"PPP","latDeg":51.0,"lonDeg":15.0,"heightM":288.0}
""", ppp.toString("UTF-8"))
        assertEquals("""{"replayed":true,"type":"rtcm3-frame","payloadLength":2,"messageType":1005,"crcValid":true}
{"replayed":true,"type":"ntrip-rtcm3-frame","payloadLength":2,"messageType":1005,"crcValid":true}
""", quality.toString("UTF-8"))
        listOf(receiver, corrections).forEach { assertFalse(it.closed) }
        listOf(solution, ppp, quality).forEach { assertFalse(it.closed) }
    }

    private fun nmea(body: String): String {
        val crc = body.fold(0) { value, c -> value xor c.code }
        return "\$$body*${crc.toString(16).uppercase().padStart(2, '0')}\r\n"
    }

    private fun ascii(body: String): String {
        var crc = 0u
        body.forEach { c ->
            crc = crc xor c.code.toUInt()
            repeat(8) { crc = if (crc and 1u != 0u) (crc shr 1) xor 0xEDB88320u else crc shr 1 }
        }
        return "#$body*${crc.toString(16).uppercase().padStart(8, '0')}\r\n"
    }

    private fun rtcm(): ByteArray {
        val bytes = byteArrayOf(0xd3.toByte(), 0, 2, 0x3e, 0xd0.toByte(), 0, 0, 0)
        val crc = Rtcm3Extractor.crc24q(bytes, 5)
        bytes[5] = (crc shr 16).toByte()
        bytes[6] = (crc shr 8).toByte()
        bytes[7] = crc.toByte()
        return bytes
    }

    private class Input(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 7))
        override fun close() { closed = true; super.close() }
    }

    private class Output : ByteArrayOutputStream() {
        var closed = false
        override fun close() { closed = true; super.close() }
    }
}

internal fun um980ReplayFrame(id: Int, length: Int, configure: ByteBuffer.() -> Unit = {}): ByteArray {
    val bytes = ByteArray(24 + length + 4)
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    bytes[0] = 0xaa.toByte()
    bytes[1] = 0x44
    bytes[2] = 0xb5.toByte()
    buffer.putShort(4, id.toShort())
    buffer.putShort(6, length.toShort())
    buffer.putShort(10, 2419.toShort())
    buffer.putInt(12, 132_572_000)
    buffer.configure()
    var crc = 0u
    for (byte in bytes.copyOfRange(0, bytes.size - 4)) {
        crc = crc xor (byte.toInt() and 0xff).toUInt()
        repeat(8) { crc = if (crc and 1u != 0u) (crc shr 1) xor 0xEDB88320u else crc shr 1 }
    }
    buffer.putInt(bytes.size - 4, crc.toInt())
    return bytes
}
