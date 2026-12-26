package org.rtkcollector.app.receiver

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class FirmwareProtocolTest {
    @Test fun `families are explicit and polls are exact`() {
        listOf("um980-n4", "um980", "unicore-n4", "ublox-m8t", "ublox-m8p", "ublox-m8p0", "ublox-m8p2", "ublox-f9p", "zed-f9p").forEach {
            assertNotNull(FirmwareProtocol.forFamily(it), it)
        }
        listOf("generic", "ublox", "unknown-um980", "ublox-f9p-fake", "").forEach {
            assertNull(FirmwareProtocol.forFamily(it), it)
        }
        assertArrayEquals("VERSIONA\r\n".toByteArray(), FirmwareProtocol.forFamily("um980-n4")!!.request)
        assertArrayEquals(byteArrayOf(0xb5.toByte(), 0x62, 0x0a, 0x04, 0, 0, 0x0e, 0x34), FirmwareProtocol.forFamily("ublox-m8t")!!.request)
    }

    @Test fun `unicore requires valid checksum and extracts only model and firmware`() {
        val p = FirmwareProtocol.forFamily("um980-n4")!!
        val frame = ("#VERSIONA,79,GPS,FINE,2326,378237000,15434,0,18,889;\"UM982\",\"R4.10Build15434\"," +
            "\"private-serial\",\"2024/01/01\",\"12:00:00\"*60137c7f\r\n").toByteArray()
        assertNull(p.accept(frame))
        val documented = ("#VERSIONA,79,GPS,FINE,2326,378237000,15434,0,18,889;\"UM982\",\"R4.10Build15434\"," +
            "\"HRPT00-S10C-P\",\"2310415000012-LR23A2225208904\",\"ff2740966a10124c\",\"2024/08/08\"*769fd54f\r\n").toByteArray()
        assertEquals(FirmwareVersion("UM982", "R4.10Build15434"), p.accept(documented))
        val valid = unicore("VERSIONA,79,GPS,FINE,2326,378237000,15434,0,18,889;\"UM982\",\"R4.10Build15434\",\"secret\"")
        assertNull(p.accept("VERSIONA\r\n".toByteArray() + valid.copyOfRange(0, 20)))
        assertEquals(FirmwareVersion("UM982", "R4.10Build15434"), p.accept(valid.copyOfRange(20, valid.size)))
        assertNull(p.accept(unicore("VERSIONA,79,GPS;\"UM982\",\"\",\"secret\"")))
    }

    @Test fun `ubx fragmented mixed stream selects extensions and rejects corruption`() {
        val p = FirmwareProtocol.forFamily("ublox-f9p")!!
        val response = ubx(field("EXT CORE 1.00", 30) + field("00190000", 10) + field("FWVER=HPG 1.32", 30) + field("MOD=ZED-F9P", 30))
        val bad = response.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        val incomplete = byteArrayOf(0xb5.toByte(), 0x62, 0x0a, 0x04, 0xe8.toByte(), 3)
        assertNull(p.accept(p.request + bad + incomplete + response.copyOfRange(0, 9)))
        assertEquals(FirmwareVersion("ZED-F9P", "HPG 1.32"), p.accept(response.copyOfRange(9, response.size)))
    }

    @Test fun `ubx fallback rejects malformed fields and recovers`() {
        val p = FirmwareProtocol.forFamily("ublox-m8p")!!
        assertNull(p.accept(ubx(field("SW", 30) + field("HW", 10) + byteArrayOf(1))))
        val invalid = field("SW", 30).also { it[1] = 1 }
        assertNull(p.accept(ubx(invalid + field("HW", 10))))
        assertEquals(FirmwareVersion("u-blox", "SW 1.00"), p.accept(ubx(field("SW 1.00", 30) + field("HW", 10))))
    }

    private fun field(value: String, size: Int) = ByteArray(size).also { value.toByteArray().copyInto(it) }
    private fun ubx(payload: ByteArray): ByteArray {
        val data = byteArrayOf(0x0a, 0x04, payload.size.toByte(), (payload.size shr 8).toByte()) + payload
        var a = 0; var b = 0
        data.forEach { a = (a + (it.toInt() and 255)) and 255; b = (b + a) and 255 }
        return byteArrayOf(0xb5.toByte(), 0x62) + data + byteArrayOf(a.toByte(), b.toByte())
    }
    private fun unicore(body: String): ByteArray {
        var crc = 0u
        body.forEach { c ->
            crc = crc xor c.code.toUInt()
            repeat(8) { crc = if (crc and 1u != 0u) (crc shr 1) xor 0xedb88320u else crc shr 1 }
        }
        return ("#$body*${crc.toString(16).padStart(8, '0')}\r\n").toByteArray()
    }
}
