package org.rtkcollector.core.correction

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Rtcm3ExtractorTest {
    @Test
    fun `recovers a valid frame covered by a false length when stream starts mid-frame`() {
        val extractor = Rtcm3Extractor()
        val valid = byteArrayOf(0xd3.toByte(), 0, 0, 0x47, 0xea.toByte(), 0x4b)
        val prefix = byteArrayOf(0x55, 0xd3.toByte(), 0xfc.toByte(), 0xff.toByte(), 0xd3.toByte(), 0, 6)
        assertTrue(extractor.accept(prefix + valid.copyOf(2)).isEmpty())
        val frames = extractor.accept(valid.copyOfRange(2, valid.size) + byteArrayOf(0, 0, 0))
        assertEquals(listOf(false, true), frames.map { it.crcValid })
        assertEquals(listOf(-5, -2), frames.map { it.startInInput })
        assertEquals(valid.toList(), frames.last().bytes.toList())
    }

    @Test
    fun `extracts valid zero length frame and ignores leading noise`() {
        val extractor = Rtcm3Extractor(validateCrc = false)
        val frames = extractor.accept(byteArrayOf(0x55, 0xd3.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00))

        assertEquals(1, frames.size)
        assertEquals(0, frames.single().payloadLength)
        assertEquals(byteArrayOf(0xd3.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00).toList(), frames.single().bytes.toList())
    }

    @Test
    fun `buffers partial frame across calls`() {
        val extractor = Rtcm3Extractor(validateCrc = false)

        assertTrue(extractor.accept(byteArrayOf(0xd3.toByte(), 0x00)).isEmpty())
        val frames = extractor.accept(byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x55,
            0xd3.toByte(), 0, 0, 0, 0, 0))

        assertEquals(listOf(-2, 5), frames.map { it.startInInput })
    }

    @Test
    fun `reports crc status when validation is enabled`() {
        val extractor = Rtcm3Extractor(validateCrc = true)

        val frames = extractor.accept(byteArrayOf(0xd3.toByte(), 0x00, 0x00, 0x47, 0xea.toByte(), 0x4b))

        assertEquals(1, frames.size)
        assertEquals(true, frames.single().crcValid)
    }
}
