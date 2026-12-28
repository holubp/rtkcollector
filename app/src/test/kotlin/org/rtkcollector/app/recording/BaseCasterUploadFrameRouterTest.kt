package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.core.correction.Rtcm3Frame

class BaseCasterUploadFrameRouterTest {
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
