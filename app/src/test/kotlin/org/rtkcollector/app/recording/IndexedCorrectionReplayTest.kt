package org.rtkcollector.app.recording

import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.session.CorrectionSegmentIndex
import org.rtkcollector.core.session.FrameRange
import org.rtkcollector.core.session.InputCursor
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.core.session.fingerprintCorrectionInput

class IndexedCorrectionReplayTest {
    @Test
    fun `a short mirror cannot replace authoritative raw and a later raw tail cannot evade the digest`(@TempDir root: Path) {
        val proof = frame(1074)
        val raw = frame(1006) + byteArrayOf(7, 8, 9) + proof
        val admitted = FrameRange((raw.size - proof.size).toLong(), raw.size.toLong())
        val index = journal(raw.size.toLong(), SegmentDecision.Admit(listOf(admitted), raw.size.toLong()))
        writeSession(root, raw, index)
        Files.write(root.resolve("correction-input.rtcm3"), frame(1006))
        val verified = verifyIndexedCorrection(root)
        assertNotNull(verified)
        assertEquals(root.resolve("correction-input.raw"), verified?.corrections)
        assertEquals(listOf(admitted), (verified?.spans?.single()?.decision as SegmentDecision.Admit).probeRanges)
        Files.write(root.resolve("correction-input.rtcm3"), raw)
        Files.write(root.resolve("correction-input.raw"), proof)
        assertThrows(IllegalArgumentException::class.java) { verifyIndexedCorrection(root) }
        Files.write(root.resolve("correction-input.raw"), raw.copyOf().apply { this[0] = 0 })
        assertThrows(IllegalArgumentException::class.java) { verifyIndexedCorrection(root) }
    }

    @Test
    fun `a CRC failure or suffix inside another complete frame prevents replay even with updated digests`(@TempDir root: Path) {
        val proof = frame(1074)
        val extra = frame(1104)
        val raw = proof + extra
        writeSession(root, raw, journal(raw.size.toLong(),
            SegmentDecision.Admit(listOf(FrameRange(0, proof.size.toLong())), proof.size + 2L)))
        assertThrows(IllegalArgumentException::class.java) { verifyIndexedCorrection(root) }
        val damaged = raw.copyOf().apply { this[proof.lastIndex] = (this[proof.lastIndex].toInt() xor 1).toByte() }
        writeSession(root, damaged, journal(damaged.size.toLong(),
            SegmentDecision.Admit(listOf(FrameRange(0, proof.size.toLong())), proof.size.toLong())))
        assertThrows(IllegalArgumentException::class.java) { verifyIndexedCorrection(root) }
    }

    @Test
    fun `explicit legacy source change without an index cannot be treated as a single base`(@TempDir root: Path) {
        assertNull(verifyIndexedCorrection(root))
        Files.write(root.resolve("events.jsonl"), """{"type":"ntrip-config-updated"}""".toByteArray())
        assertThrows(IllegalArgumentException::class.java) { verifyIndexedCorrection(root) }
    }

    private fun journal(length: Long, decision: SegmentDecision): ByteArray {
        val output = StringBuilder()
        val index = CorrectionSegmentIndex { output.append(it) }
        index.begin(1L, "source-a", InputCursor(0, 0))
        index.decide(1L, decision, InputCursor(2, length))
        index.end(1L, InputCursor(4, length))
        return output.toString().toByteArray(Charsets.US_ASCII)
    }

    private fun writeSession(root: Path, raw: ByteArray, index: ByteArray) {
        val rover = byteArrayOf(1, 2, 3, 4)
        Files.write(root.resolve("correction-input.raw"), raw)
        Files.write(root.resolve("receiver-rx.raw"), rover)
        Files.write(root.resolve("correction-segments.jsonl"), index)
        val metadata = JSONObject().put("correctionIndexVersion", 1).put("stopOutcome", "FINALIZED")
            .put("stoppedAt", "2026-01-01T00:00:00Z").put("observationStorage", "RAW")
        listOf("indexedReceiver" to rover, "indexedCorrection" to raw, "correctionIndex" to index).forEach { (name, bytes) ->
            val integrity = fingerprintCorrectionInput(ByteArrayInputStream(bytes))
            metadata.put("${name}Bytes", integrity.lengthBytes).put("${name}Sha256", integrity.sha256)
        }
        Files.write(root.resolve("session.json"), metadata.toString().toByteArray())
    }

    private fun frame(type: Int): ByteArray {
        val bytes = byteArrayOf(0xd3.toByte(), 0, 2, (type shr 4).toByte(), (type shl 4).toByte(), 0, 0, 0)
        val crc = Rtcm3Extractor.crc24q(bytes, bytes.size - 3)
        bytes[5] = (crc shr 16).toByte()
        bytes[6] = (crc shr 8).toByte()
        bytes[7] = crc.toByte()
        return bytes
    }
}
