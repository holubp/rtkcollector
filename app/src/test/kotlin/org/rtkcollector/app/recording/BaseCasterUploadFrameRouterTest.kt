package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.core.capture.AdvisoryReadContext
import org.rtkcollector.core.capture.RxAdmission
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.correction.Rtcm3Frame

class BaseCasterUploadFrameRouterTest {
    @Test
    fun `split rejected RTCM points to the exact original bytes at a large offset`() {
        val source = ReceiverRawFrameRange()
        val extractor = Rtcm3Extractor(validateCrc = true)
        val frame = byteArrayOf(0xd3.toByte(), 0, 2, 0x43, 0x20, 0, 0, 0)
        val mixed = byteArrayOf(0x24, 0x55) + frame + byteArrayOf(0x55)
        val fileStart = 4_294_967_296L
        val chunks = listOf(mixed.copyOfRange(0, 3), mixed.copyOfRange(3, 5), mixed.copyOfRange(5, mixed.size))
        var offset = fileStart
        val parsed = chunks.flatMap { bytes ->
            val read = advisoryRead(offset, bytes.size)
            source.observe(read)
            offset += bytes.size
            extractor.accept(bytes)
        }.single()
        assertEquals(false, parsed.crcValid)
        val rawOffset = requireNotNull(source.offset(parsed.startInInput, parsed.bytes.size))
        assertEquals(fileStart + 2, rawOffset)
        val frameIndex = (rawOffset - fileStart).toInt()
        assertArrayEquals(frame, mixed.copyOfRange(frameIndex, frameIndex + parsed.bytes.size))
    }

    @Test
    fun `raw offsets never join reads across an unproven boundary`() {
        val source = ReceiverRawFrameRange()
        val first = advisoryRead(100, 4)
        for (next in listOf(
            advisoryRead(108, 6), // Upstream bytes were skipped before admission to the advisory worker.
            advisoryRead(104, 6, generation = 2),
            advisoryRead(104, 6, gapBefore = true),
        )) {
            source.observe(first)
            source.observe(next)
            assertNull(source.offset(-2, 8))
            assertEquals(next.admission?.rxStart, source.offset(0, 6))
        }
        source.observe(first)
        source.observe(AdvisoryReadContext(null, 0, 0, 6, false))
        assertNull(source.offset(0, 6))
        source.observe(first)
        source.observe(advisoryRead(104, 6).copy(byteCount = 5))
        assertNull(source.offset(0, 5))
        source.observe(advisoryRead(100, 6))
        assertNull(source.offset(-1, 6))
        assertNull(source.offset(1, 6))
    }

    private fun advisoryRead(start: Long, length: Int, generation: Long = 1, gapBefore: Boolean = false) =
        AdvisoryReadContext(null, 0, 0, length, gapBefore, RxAdmission(start, start + length, generation, null))

    @Test
    fun `invalid rtcm frame is audited and evented but never offered for upload`() {
        val frameBytes = byteArrayOf(0xd3.toByte(), 0x00, 0x02, 0x43, 0x20, 0x00, 0x00, 0x00)
        val events = mutableListOf<Rtcm3Frame>()
        var uploadCalled = false

        val offered = routeBaseCasterUploadFrame(
            frame = Rtcm3Frame(frameBytes, payloadLength = 2, messageType = 1074, crcValid = false),
            uploaderActive = true,
            appendDroppedEvent = events::add,
            enqueueAuditedUpload = { _, _ ->
                uploadCalled = true
                true
            },
        )

        assertEquals(false, offered)
        assertFalse(uploadCalled)
        assertEquals(1, events.size)
        assertArrayEquals(frameBytes, events.single().bytes)
        assertEquals(1074, events.single().messageType)
    }

    @Test
    fun `valid rtcm frame goes unchanged to the audit owner`() {
        val frameBytes = byteArrayOf(0xd3.toByte(), 0x00, 0x02, 0x43, 0x20, 0x12, 0x34, 0x56)
        val actions = mutableListOf<String>()
        var offeredBytes: ByteArray? = null
        var offeredMessageType: Int? = null

        val offered = routeBaseCasterUploadFrame(
            frame = Rtcm3Frame(frameBytes, payloadLength = 2, messageType = 1074, crcValid = true),
            uploaderActive = true,
            appendDroppedEvent = { actions += "event" },
            enqueueAuditedUpload = { bytes, messageType ->
                actions += "audit"
                offeredBytes = bytes
                offeredMessageType = messageType
                true
            },
        )

        assertEquals(true, offered)
        assertEquals(listOf("audit"), actions)
        assertArrayEquals(frameBytes, offeredBytes)
        assertEquals(1074, offeredMessageType)
    }

    @Test
    fun `inactive uploader does not create a base upload audit`() {
        val actions = mutableListOf<String>()

        val offered = routeBaseCasterUploadFrame(
            frame = Rtcm3Frame(byteArrayOf(0xd3.toByte()), 0, null, false),
            uploaderActive = false,
            appendDroppedEvent = { actions += "event" },
            enqueueAuditedUpload = { _, _ ->
                actions += "upload"
                true
            },
        )

        assertEquals(null, offered)
        assertTrue(actions.isEmpty())
    }

    @Test
    fun `audit queue drop is not a CRC failure`() {
        val frameBytes = byteArrayOf(0xd3.toByte(), 0, 0, 1, 2, 3)
        val events = mutableListOf<Rtcm3Frame>()
        val offered = routeBaseCasterUploadFrame(
            Rtcm3Frame(frameBytes, 0, 1005, true), true, events::add,
            { _, _ -> false },
        )
        assertEquals(false, offered)
        assertTrue(events.isEmpty())
    }
}
