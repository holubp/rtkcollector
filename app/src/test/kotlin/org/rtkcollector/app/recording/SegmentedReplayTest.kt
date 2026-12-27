package org.rtkcollector.app.recording

import java.io.ByteArrayOutputStream
import java.io.StringWriter
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.session.CorrectionSpan
import org.rtkcollector.core.session.FrameRange
import org.rtkcollector.core.session.InputCursor
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.receiver.ublox.UbloxFrame

class SegmentedReplayTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun stagesOnlyAdmittedProbeFramesAndOneContinuousSuffix() {
        val setup = frame(1005)
        val excluded = frame(1077, 23)
        val proof = frame(1077, 47)
        val next = frame(1087, 13)
        val nextSocket = frame(1097, 63)
        val beforeEnd = setup + excluded + proof
        val suffix = ByteArray(16 * 1024 - 2) + next
        val end = beforeEnd.size + suffix.size + nextSocket.size / 2
        val raw = folder.newFile().toPath()
        Files.write(raw, beforeEnd + suffix + nextSocket)
        val proofStart = setup.size + excluded.size
        val span = CorrectionSpan(1, "a", InputCursor(0, 0), SegmentDecision.Admit(
            listOf(FrameRange(0, setup.size.toLong()), FrameRange(proofStart.toLong(), beforeEnd.size.toLong())),
            beforeEnd.size.toLong(),
        ), InputCursor(0, beforeEnd.size.toLong()), InputCursor(10, end.toLong()))
        val staged = ByteArrayOutputStream()
        SegmentedReplay.stageBase(raw, span, staged)
        assertArrayEquals(setup + proof + next, staged.toByteArray())
    }

    @Test
    fun scansFullRawxExtentAcrossReadBoundaryAndPreservesNavigation() {
        val nav = UbloxFrame.build(2, 0x13, byteArrayOf(1))
        val rawx = UbloxFrame.build(2, 0x15, ByteArray(80))
        val noise = ByteArray(16 * 1024 - 1 - nav.size)
        val raw = folder.newFile().toPath()
        Files.write(raw, nav + noise + rawx + rawx)
        val seen = mutableListOf<SegmentedReplay.RoverFrame>()
        SegmentedReplay.scanRover(raw, "UBX_RXM_RAWX_SFRBX", seen::add)
        assertEquals(listOf(false, true, true), seen.map { it.observation })
        assertArrayEquals(nav, seen[0].bytes)
        val boundary = 16 * 1024L
        assertTrue(seen[1].range.start < boundary && seen[1].range.endExclusive > boundary)
        assertEquals(seen[1].range.endExclusive, seen[2].range.start)
    }

    @Test
    fun mergesDatedGroupsAcrossMidnightAndKeepsFirstOwnerOfSharedEpoch() {
        fun group(clock: String, date: String, marker: String) =
            "\$GNRMC,$clock,A,,,,,,,$date,,,A*00\n\$GNGGA,$clock,$marker*00\n"
        val early = group("235959.95", "271226", "a")
        val midnight = group("000000.00", "281226", "a")
        val next = group("000000.05", "281226", "b")
        val first = folder.newFile().toPath()
        val second = folder.newFile().toPath()
        Files.write(first, (early + midnight).toByteArray())
        Files.write(second, (group("000000.00", "281226", "b") + next).toByteArray())
        val out = StringWriter()
        val merger = SegmentedReplay.Merger(out, nmea = true)
        merger.append(first)
        merger.append(second)
        assertEquals(3L, merger.epochs)
        assertEquals(early + midnight + next, out.toString())
        try {
            merger.append(first)
            fail("Expected chronological order check")
        } catch (_: IllegalStateException) {
            assertEquals(early + midnight + next, out.toString())
        }
    }

    private fun frame(type: Int, marker: Int = 0): ByteArray = ByteArray(9).apply {
        this[0] = 0xd3.toByte()
        this[2] = 3
        this[3] = (type shr 4).toByte()
        this[4] = (type shl 4).toByte()
        this[5] = marker.toByte()
        val crc = Rtcm3Extractor.crc24q(this, 6)
        this[6] = (crc shr 16).toByte()
        this[7] = (crc shr 8).toByte()
        this[8] = crc.toByte()
    }
}
