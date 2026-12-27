package org.rtkcollector.app.mocklocation

import org.junit.Assert.*
import org.junit.Test
import org.rtkcollector.core.solution.*

class MockFixFeedTest {
    @Test fun unicoreTimeUsesReportedLeapSecondsAndRequiresQualifiedGpsTime() {
        val header = java.nio.ByteBuffer.allocate(28).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put(9, 160.toByte()).putShort(10, 1900).putInt(12, 4321).put(21, 17)
        val epoch = MockRoverEpochsTest.gpst(1900, 4321)
        assertEquals(MockDeviceTime(epoch, epoch - 17_000), MockDeviceTime.unicoreBinary(header.array()))
        header.put(21, 0)
        assertNull(MockDeviceTime.unicoreBinary(header.array()))
        header.put(21, 17).put(8, 1)
        assertNull(MockDeviceTime.unicoreBinary(header.array()))
    }

    @Test fun ageUsesReceiptAndPreservesSourceTimeAcrossUtcJump() {
        val feed = MockFixFeed(SolutionSourcePolicy.AUTO_BEST)
        feed.offer(candidate("A", time = 1700000000000), feed.generation(), 100, 1)
        val first = feed.select(5100)!!
        assertEquals(5000L, first.ageMillis)
        assertEquals(1700000000000L, first.updatedAtMillis)
        assertNull(feed.select(5101))
        feed.offer(candidate("A", time = 1600000000000), feed.generation(), 5101, 2)
        assertEquals(1600000000000L, feed.select(5101)?.updatedAtMillis)
    }

    @Test fun oldGenerationDeviceEpochIsRememberedWithoutReusingItsReceipt() {
        val feed = MockFixFeed(SolutionSourcePolicy.DEVICE_INTERNAL_ONLY)
        val source = candidate("D")
        val old = feed.generation()
        val a = MockDeviceTime(1, source.updatedAtMillis)
        val b = MockDeviceTime(2, a.utcMillis + 1_000)
        val c = MockDeviceTime(3, b.utcMillis + 1_000)
        feed.observeDevice(source, old, 100, a)
        feed.published(checkNotNull(feed.select(100)))

        feed.disconnect()
        feed.observeDevice(source, old, 200, b) // Buffered frame decoded after the fence.
        assertNull(feed.select(200))
        feed.observeDevice(source, feed.generation(), 5201, b)
        assertNull(feed.select(5201))
        feed.observeDevice(candidate("other"), feed.generation(), 5201, b)
        assertEquals("other", feed.select(5201)?.sourceId) // The watermark is per source.
        feed.observeDevice(source, feed.generation(), 5202, c)
        assertEquals(c.utcMillis, feed.select(5202)?.updatedAtMillis)
    }

    @Test fun autoPolicyKeepsTheFreshWinnerAfterPublishingAndFallsBackOnlyWhenItExpires() {
        val feed = MockFixFeed(SolutionSourcePolicy.AUTO_BEST)
        val generation = feed.generation()
        val native = candidate("A", fix = FixClass.RTK_FIXED)
        val screen = candidate("B", engine = SolutionEngine.RTKLIB_REALTIME)
        feed.offer(native, generation, 0, 1)
        feed.offer(screen, generation, 1, 1)
        val first = feed.select(1)!!
        assertEquals("A", first.sourceId)
        feed.published(first)
        assertNull(feed.select(1))
        assertNull(feed.select(5000))
        val second = feed.select(5001)!!
        assertEquals("B", second.sourceId)
        feed.published(second)
        feed.offer(native, generation, 5001, 1)
        assertNull(feed.select(5001))
        feed.offer(native, generation, 5001, 2)
        assertEquals("A", feed.select(5001)?.sourceId)
    }

    @Test fun rtkOnlyNeedsNoReceiverFixAndRejectsLateOrInvalidOffers() {
        val feed = MockFixFeed(SolutionSourcePolicy.RTKLIB_ONLY)
        val old = feed.generation()
        val rtk = candidate("B", engine = SolutionEngine.RTKLIB_REALTIME)
        feed.offer(rtk, old, 0, 1)
        feed.disconnect()
        val current = feed.generation()
        feed.offer(rtk, old, 100, 2)
        feed.offer(candidate("A"), current, 100, 3)
        feed.offer(rtk.copy(fixClass = FixClass.NONE), current, 100, 3)
        assertNull(feed.select(100))
        feed.offer(rtk, current, 101, 4)
        assertEquals("B", feed.select(101)?.sourceId)
    }

    @Test fun rtkPreferredUsesEligibleSolverThenFallsBackAndReturns() {
        val feed = MockFixFeed(SolutionSourcePolicy.valueOf("RTKLIB_PREFERRED"))
        val generation = feed.generation()
        val device = candidate("receiver", fix = FixClass.RTK_FIXED)
        val solver = candidate("solver", engine = SolutionEngine.RTKLIB_REALTIME)
        feed.offer(device, generation, 0, 1)
        feed.offer(solver.copy(horizontalAccuracyM = null), generation, 0, 1)
        assertEquals("receiver", feed.select(0)?.sourceId)
        feed.offer(solver, generation, 1, 2)
        val published = checkNotNull(feed.select(1))
        assertEquals("solver", published.sourceId)
        feed.published(published)
        feed.offer(device, generation, 2, 2)
        assertEquals("receiver", feed.select(2)?.sourceId)
        feed.offer(solver, generation, 3, 3)
        assertEquals("solver", feed.select(3)?.sourceId)
    }

    @Test fun autoRanksOnlyCompleteCandidatesWithoutChangingTheirFields() {
        val feed = MockFixFeed(SolutionSourcePolicy.AUTO_BEST)
        val generation = feed.generation()
        val complete = candidate("D")
        val highQuality = candidate("R", fix = FixClass.RTK_FIXED, engine = SolutionEngine.RTKLIB_REALTIME)
        feed.offer(highQuality.copy(horizontalAccuracyM = null), generation, 0, 1)
        feed.offer(complete, generation, 0, 1)
        assertEquals("D", feed.select(0)?.sourceId)
        feed.offer(highQuality.copy(horizontalAccuracyM = Double.NaN), generation, 1, 2)
        assertEquals("D", feed.select(1)?.sourceId)
        feed.offer(highQuality, generation, 2, 3)
        assertEquals("R", feed.select(2)?.sourceId)
        assertEquals(highQuality.horizontalAccuracyM, feed.select(2)?.horizontalAccuracyM)
    }

    @Test fun orderedNativeInvalidationRevokesPendingSelectionButLeavesDeviceSource() {
        val feed = MockFixFeed(SolutionSourcePolicy.AUTO_BEST)
        val generation = feed.generation()
        val rtk = candidate("R", fix = FixClass.RTK_FIXED, engine = SolutionEngine.RTKLIB_REALTIME)
        feed.offer(candidate("D"), generation, 0, 1)
        feed.offer(rtk, generation, 0, 1)
        val pending = checkNotNull(feed.selectWinner(0))
        feed.invalidateNative(generation - 1)
        assertTrue(feed.isEligible(pending))
        feed.invalidateNative(generation)
        assertFalse(feed.isEligible(pending))
        assertEquals("D", feed.select(0)?.sourceId)
    }

    private fun candidate(
        id: String,
        time: Long = 1700000000000,
        fix: FixClass = FixClass.SINGLE,
        engine: SolutionEngine = SolutionEngine.DEVICE_INTERNAL,
    ) = SolutionCandidate(id, "receiver", engine, fix, time, latDeg = 50.0, lonDeg = 14.0, horizontalAccuracyM = 0.8)
}
