package org.rtkcollector.app.mocklocation

import org.junit.Assert.*
import org.junit.Test
import org.rtkcollector.core.solution.*

class MockFixFeedTest {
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
    ) = SolutionCandidate(id, "receiver", engine, fix, time, latDeg = 50.0, lonDeg = 14.0)
}
