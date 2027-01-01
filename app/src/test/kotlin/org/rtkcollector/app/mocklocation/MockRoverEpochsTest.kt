package org.rtkcollector.app.mocklocation

import org.junit.Assert.*
import org.junit.Test
import org.rtkcollector.core.rtklib.RtklibMockProvenance
import org.rtkcollector.core.solution.*
import org.rtkcollector.receiver.ublox.UbloxFrame
import org.rtkcollector.receiver.ublox.UbloxStreamParser
import org.rtkcollector.receiver.unicore.Um980StreamParser
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MockRoverEpochsTest {
    @Test fun alarmIndexRetainsTheConfiguredWindowAtFiftyHzWithoutExtendingMock() {
        var clock = 0L
        val alarms = MockRoverEpochs.forAlarm(60_000L) { clock }
        val mock = MockRoverEpochs { clock }
        val first = rawx(2300, 0.0)
        val firstEpoch = gpst(2300, 0)
        mock.record(first, 1, clock)
        alarms.record(first, 1, clock)
        for (i in 1..3000) {
            clock = i * 20L
            alarms.record(rawx(2300, clock / 1000.0), 1, clock)
        }
        assertEquals(0L, alarms.receipt(firstEpoch, 1))
        assertNull(mock.receipt(firstEpoch, 1))
        clock++
        assertNull(alarms.receipt(firstEpoch, 1))
        alarms.record(rawx(2300, 60.001), 2, clock)
        assertNull(alarms.receipt(gpst(2300, 60_000), 1))
        assertEquals(clock, alarms.receipt(gpst(2300, 60_001), 2))
    }

    @Test fun duplicateBetweenLookupAndOfferCannotResurrectReceipt() {
        val epochs = MockRoverEpochs { 0 }
        val feed = MockFixFeed(SolutionSourcePolicy.RTKLIB_ONLY)
        val generation = feed.generation()
        val frame = rawx(2300, 1.0)
        epochs.record(frame, generation, 0)
        val receipt = epochs.lookupReceipt(gpst(2300, 1000), generation)!!
        epochs.record(frame, generation, 0)
        feed.offerRover(rtk, receipt)
        assertNull(feed.select(0))
    }

    @Test fun lateRoverSolutionIsNotNewUsbInput() {
        var clock = 100L
        val epochs = MockRoverEpochs { clock }
        val feed = MockFixFeed(SolutionSourcePolicy.RTKLIB_ONLY)
        val old = feed.generation()
        val oldEpoch = gpst(2300, 1000)
        epochs.record(rawx(2300, 1.0), old, 100)
        val oldSolution = RtklibMockProvenance(old, oldEpoch, oldEpoch - 18_001)
        feed.disconnect()
        val restored = feed.generation()
        clock = 130
        epochs.record(rawx(2300, 1.0), restored, 130)
        repeat(5) { epochs.offerNative(feed, rtk, oldSolution) } // Correction polling emits a retained result.
        assertNull(epochs.receipt(oldEpoch, restored))
        assertNull(feed.select(clock))
        val newEpoch = gpst(2300, 2000)
        val newReceipt = 140L
        clock = newReceipt
        epochs.record(rawx(2300, 2.0), restored, newReceipt)
        assertEquals(newReceipt, epochs.receipt(newEpoch, restored))
        epochs.offerNative(feed, rtk, oldSolution.copy(roverEpochMillis = newEpoch))
        assertNull(feed.select(clock))
        val correctedUtc = newEpoch - 18_017
        epochs.offerNative(feed, rtk, RtklibMockProvenance(restored, newEpoch, correctedUtc))
        assertEquals(correctedUtc, feed.select(clock)?.updatedAtMillis)
        clock = newReceipt + 5000
        assertEquals(newReceipt, epochs.receipt(newEpoch, restored))
        clock++
        assertNull(epochs.receipt(newEpoch, restored))
        assertNull(feed.select(clock))
    }

    @Test fun validatedFramesUsePinnedRouteEpochAtMillisecondPrecisionIncludingWeekRollover() {
        val epochs = MockRoverEpochs { 10 }
        val ubx = rawx(2300, 604799.9989)
        val um = unicore(id = 12, week = 2301, tow = 0)
        val compact = unicore(id = 138, week = 2301, tow = 17)
        val ublox = UbloxStreamParser()
        assertTrue(ublox.accept(ubx.copyOf(15)).isEmpty())
        val framed = ublox.accept(ubx.copyOfRange(15, ubx.size)).single()
        epochs.record(framed.bytes, 1, 1)
        val stream = Um980StreamParser()
        val (obs, cmp) = stream.accept(um + compact)
        epochs.record(obs.bytes, 1, 2)
        epochs.record(cmp.bytes, 1, 3)
        assertEquals(1L, epochs.receipt(gpst(2300, 604799999), 1))
        assertEquals(2L, epochs.receipt(gpst(2301, 0), 1))
        assertEquals(3L, epochs.receipt(gpst(2301, 17), 1))
        assertNull(epochs.receipt(gpst(2301, 16), 1)) // No epsilon join.
    }

    @Test fun duplicateBucketsBadFramesAndUnstampedIngressFailClosed() {
        val epochs = MockRoverEpochs { 10 }
        epochs.record(rawx(2300, 1.0), 1, 1)
        epochs.record(rawx(2300, 1.0001), 1, 2)
        assertNull(epochs.receipt(gpst(2300, 1000), 1))
        val corrupt = unicore(138, 2300, 2000).apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        epochs.record(corrupt, 1, 3)
        assertNull(epochs.receipt(gpst(2300, 2000), 1))
        epochs.record(unicore(138, 2300, 3000), 0, 4)
        epochs.record(unicore(138, 2300, 3000), 2, 5)
        assertNull(epochs.receipt(gpst(2300, 3000), 2))
        epochs.record(rawx(2300, Double.NaN), 2, 6)
        epochs.record(rawx(0, 4.0), 2, 7)
        epochs.record(unicore(12, 2300, 4000, status = 201), 2, 8)
        epochs.record(unicore(12, 2300, 4000, timeRef = 1), 2, 8)
        assertNull(epochs.receipt(gpst(2300, 4000), 2))
        epochs.record(unicore(12, 2300, 4000), 2, 9)
        assertEquals(9L, epochs.receipt(gpst(2300, 4000), 2))
    }

    @Test fun verifiedRtkAloneWorksOnlyForMockPoliciesThatAllowIt() {
        val epochs = MockRoverEpochs { 1 }
        epochs.record(rawx(2300, 1.0), 1, 1)
        val epoch = gpst(2300, 1000)
        for (policy in SolutionSourcePolicy.entries) {
            val feed = MockFixFeed(policy)
            epochs.offerNative(feed, rtk, null)
            assertNull(feed.select(1))
            epochs.offerNative(feed, rtk, RtklibMockProvenance(1, epoch, epoch - 18_000))
            val expected = if (policy in setOf(
                SolutionSourcePolicy.AUTO_BEST, SolutionSourcePolicy.RTKLIB_ONLY, SolutionSourcePolicy.RTKLIB_PREFERRED,
            )) {
                SolutionEngine.RTKLIB_REALTIME
            } else null
            assertEquals(expected, feed.select(1)?.engine)
        }
    }

    companion object {
        internal fun unicore(id: Int, week: Int, tow: Int, status: Int = 160, timeRef: Int = 0): ByteArray {
            val payload = 4 + if (id == 12) 40 else 24
            val buffer = ByteBuffer.allocate(24 + payload + 4).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(0, 0xaa.toByte()).put(1, 0x44).put(2, 0xb5.toByte())
            buffer.putShort(4, id.toShort()).putShort(6, payload.toShort())
            buffer.put(8, timeRef.toByte()).put(9, status.toByte()).putShort(10, week.toShort()).putInt(12, tow).putInt(24, 1)
            var crc = 0u
            for (index in 0 until buffer.capacity() - 4) {
                crc = crc xor (buffer[index].toUInt() and 0xffu)
                repeat(8) { crc = (crc shr 1) xor (if (crc and 1u != 0u) 0xedb88320u else 0u) }
            }
            buffer.putInt(buffer.capacity() - 4, crc.toInt())
            return buffer.array()
        }
        internal val rtk = SolutionCandidate(
            "RTKLIB", "receiver", SolutionEngine.RTKLIB_REALTIME, FixClass.RTK_FIXED, 1,
            latDeg = 50.0, lonDeg = 14.0, ellipsoidalHeightM = 300.0, horizontalAccuracyM = 0.15,
        )
        internal fun gpst(week: Int, tow: Long) = 315964800000L + week * 604800000L + tow
        internal fun rawx(week: Int, tow: Double): ByteArray {
            val payload = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
            payload.putDouble(0, tow).putShort(8, week.toShort()).put(11, 1).put(13, 1)
            return UbloxFrame.build(2, 0x15, payload.array())
        }
    }
}
