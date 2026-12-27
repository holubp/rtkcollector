package org.rtkcollector.core.correction

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CorrectionProbeTest {
    @Test
    fun `requires a complete fresh observation after reference metadata`() {
        val probe = CorrectionProbe(GENERATION, 0, 15_000)
        val reference = baseReference()
        val proving = msm4(epochAt(UTC))
        val corrupt = proving.clone().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        var offset = 0L
        assertInstanceOf(ProbeResult.Waiting::class.java, probe.accept(GENERATION - 1, 0, proving, 0, UTC, null))
        for (frame in listOf(
            reference, msm4(epochAt(UTC - 16_000)), msm4(epochAt(UTC), hasCell = false),
            msm4(epochAt(UTC), truncated = true), msm4(epochAt(UTC), station = 8), corrupt,
        )) {
            assertInstanceOf(ProbeResult.Waiting::class.java, probe.accept(GENERATION, offset, frame, 1, UTC, null))
            offset += frame.size
        }
        val verified = assertInstanceOf(ProbeResult.Verified::class.java,
            probe.accept(GENERATION, offset, proving, 2, UTC, null))
        assertEquals(listOf(0L, offset), verified.admittedFrames.map { it.start })
        assertArrayEquals(reference, verified.admittedFrames[0].bytes)
        assertArrayEquals(proving, verified.admittedFrames[1].bytes)
        assertEquals(offset + proving.size, verified.resumeAt)
    }

    @Test
    fun `admission ranges omit stale data and stop before the unconsumed suffix across splits`() {
        val reference = baseReference()
        val stale = msm4(epochAt(UTC - 16_000))
        val proving = msm4(epochAt(UTC))
        val input = reference + stale + proving + msm4(epochAt(UTC + 1_000)).copyOf(10)
        val provingStart = reference.size + stale.size
        val resume = provingStart + proving.size
        val start = Int.MAX_VALUE.toLong() + 19L
        for (split in 0 until resume) {
            val probe = CorrectionProbe(GENERATION, 0, 15_000)
            assertInstanceOf(ProbeResult.Waiting::class.java, probe.accept(
                GENERATION, start, input.copyOf(split), 0, UTC, null,
            ))
            val verified = assertInstanceOf(ProbeResult.Verified::class.java, probe.accept(
                GENERATION, start + split, input.copyOfRange(split, input.size), 1, UTC, null,
            ))
            assertEquals(
                listOf(start to start + reference.size, start + provingStart to start + resume),
                verified.admittedFrames.map { it.start to it.endExclusive },
                "read split at $split",
            )
            assertEquals(start + resume, verified.resumeAt)
        }
    }

    @Test
    fun `deadline includes negotiation and a fresh rover clock can independently veto`() {
        val utc = UTC + 5_000
        val frames = baseReference() + msm4(epochAt(utc))
        fun arrival(at: Long, receiverTime: Long, receipt: Long) =
            CorrectionProbe(GENERATION, 0, 15_000)
                .accept(GENERATION, 0, frames, at, utc, RoverEpoch(receiverTime, receipt))
        assertInstanceOf(ProbeResult.Verified::class.java, arrival(5_000, utc, 5_000))
        assertInstanceOf(ProbeResult.Failed::class.java, arrival(20_000, utc, 20_000))
        assertInstanceOf(ProbeResult.Waiting::class.java, arrival(5_000, utc - 1_001, 5_000))
        assertInstanceOf(ProbeResult.Verified::class.java, arrival(10_001, utc - 1_001, 5_000))
        val silent = CorrectionProbe(GENERATION, 0, 15_000)
        assertInstanceOf(ProbeResult.Waiting::class.java, silent.expire(19_999))
        assertInstanceOf(ProbeResult.Failed::class.java, silent.expire(20_000))
    }

    private fun epochAt(utc: Long) = Math.floorMod(utc - GPS_EPOCH + 18_000L, 604_800_000L)

    @Test
    fun `proof is rechecked at the exact age and deadline boundaries`() {
        val probe = CorrectionProbe(GENERATION, 0, 10_000)
        val frames = baseReference() + msm4(epochAt(UTC))
        val result = assertInstanceOf(ProbeResult.Verified::class.java, probe.accept(GENERATION, 0, frames, 0, UTC, null))
        assertTrue(probe.stillEligible(result, 19_999, UTC + 10_000, null))
        assertFalse(probe.stillEligible(result, 19_999, UTC + 10_001, null))
        assertTrue(probe.stillEligible(result, 19_999, UTC - 1_000, null))
        assertFalse(probe.stillEligible(result, 19_999, UTC - 1_001, null))
        assertFalse(probe.stillEligible(result, 20_000, UTC, null))
        val replay = CorrectionProbe(GENERATION, 0, 15_000, lastAcceptedEpochUtcMs = UTC)
        assertInstanceOf(ProbeResult.Waiting::class.java, replay.accept(GENERATION, 0, frames, 0, UTC, null))
    }

    @Test
    fun `week and day rollover preserve BDT and GLONASS clock scales`() {
        val bdtTime = Instant.parse("2026-12-26T23:59:55Z").toEpochMilli()
        val bdt = msm4(Math.floorMod(bdtTime - GPS_EPOCH + 4_000L, 604_800_000L), type = 1124)
        val glotTime = Instant.parse("2026-12-26T20:59:59Z").toEpochMilli()
        val glot = msm4((6L shl 27) + 86_399_000L, type = 1084)
        for ((bytes, epoch) in listOf(bdt to bdtTime, glot to glotTime)) {
            val result = assertInstanceOf(ProbeResult.Verified::class.java, CorrectionProbe(GENERATION, 0, 15_000)
                .accept(GENERATION, 0, bytes, 2_000, epoch + 2_000, null))
            assertEquals(epoch, result.epochUtcMs)
        }
    }

    @Test
    fun `overflow and noncontiguous input cannot authorize a probe`() {
        val overflow = CorrectionProbe(GENERATION, 0, 15_000)
        assertEquals(ProbeResult.Failed(ProbeResult.Reason.BUFFER_LIMIT),
            overflow.accept(GENERATION, 0, ByteArray(CorrectionProbe.MAX_PROBE_BYTES + 1), 0, UTC, null))
        val discontinuity = CorrectionProbe(GENERATION, 0, 15_000)
        val metadata = baseReference()
        assertEquals(ProbeResult.Waiting, discontinuity.accept(GENERATION, 5, metadata, 0, UTC, null))
        assertEquals(ProbeResult.Failed(ProbeResult.Reason.DISCONTINUOUS_INPUT),
            discontinuity.accept(GENERATION, metadata.size + 6L, msm4(epochAt(UTC)), 1, UTC, null))
    }

    private fun baseReference() = frame(
        12 to 1006L, 12 to 7L, 6 to 0L, 4 to 0L, 38 to 63_781_370_000L,
        2 to 0L, 38 to 0L, 2 to 0L, 38 to 0L, 16 to 0L,
    )

    private fun msm4(epoch: Long, hasCell: Boolean = true, type: Long = 1074, station: Long = 7,
        truncated: Boolean = false): ByteArray {
        val header = arrayOf(12 to type, 12 to station, 30 to epoch, 19 to 0L,
            64 to Long.MIN_VALUE, 32 to (1L shl 30), 1 to if (hasCell) 1L else 0L,
            8 to 80L, 10 to 0L)
        return if (!hasCell || truncated) frame(*header) else frame(*header,
            15 to 5L, 22 to 7L, 4 to 0L, 1 to 0L, 6 to 40L)
    }

    private fun frame(vararg fields: Pair<Int, Long>): ByteArray {
        val size = (fields.sumOf { it.first } + 7) / 8
        val frame = ByteArray(size + 6)
        frame[0] = 0xd3.toByte()
        frame[1] = (size ushr 8).toByte()
        frame[2] = size.toByte()
        var bit = 24
        for ((width, value) in fields) {
            for (shift in width - 1 downTo 0) {
                val slot = bit / 8
                val mask = ((value ushr shift and 1L).toInt() shl (7 - bit % 8))
                frame[slot] = (frame[slot].toInt() or mask).toByte()
                bit++
            }
        }
        val crc = Rtcm3Extractor.crc24q(frame, frame.size - 3)
        repeat(3) { frame[frame.size - 3 + it] = (crc ushr ((2 - it) * 8)).toByte() }
        return frame
    }

    private companion object {
        const val GENERATION = 4L
        val GPS_EPOCH = Instant.parse("1980-01-06T00:00:00Z").toEpochMilli()
        val UTC = Instant.parse("2026-12-27T00:01:00Z").toEpochMilli()
    }
}
