package org.rtkcollector.core.capture

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RecordingHealthMonitorTest {
    @Test fun `reopen just before the deadline does not restart an unresolved protocol incident`() {
        val monitor = RecordingHealthMonitor(receiverStallMillis = 60_000L)
        monitor.reset(0)
        for (now in 0L..14_000L step 1_000L) {
            monitor.recordReceiverProtocolBytes(128, now)
        }
        assertTrue(monitor.checkReceiverProtocol(14_999L, true, "um980-n4").isEmpty())

        monitor.receiverReopened(14_999L)
        assertTrue(monitor.checkReceiverProtocol(14_999L, true, "um980-n4").isEmpty())
        // The replacement need not deliver another byte before an already
        // unresolved incident is reported.
        val events = monitor.checkReceiverProtocol(15_000L, true, "um980-n4")
        val stalled = events.singleOrNull() as? RecordingHealthEvent.ReceiverProtocolStalled
        assertEquals(15_000L, stalled?.staleForMillis, "Reopen must not move the deadline to 29,999 ms")
        assertEquals("um980-n4", stalled?.receiverFamily)
        assertEquals(
            listOf(RecordingHealthEvent.CorrectionsStalled(15_000L)),
            monitor.checkCorrections(15_000L, correctionsExpected = true),
        )

        assertEquals(
            listOf(RecordingHealthEvent.ReceiverProtocolRecovered("um980-n4")),
            monitor.recordValidReceiverProtocolFrame(15_001L, "um980-n4"),
        )
        monitor.recordReceiverProtocolBytes(128, 15_002L)
        assertTrue(monitor.checkReceiverProtocol(15_002L, true, "um980-n4").isEmpty())
    }

    @Test fun `raw reads ahead of the decoder are not evidence of protocol corruption`() {
        val monitor = RecordingHealthMonitor()
        monitor.reset(0)
        monitor.recordReceiverProtocolBytes(4, 100L)
        monitor.recordValidReceiverProtocolFrame(100L, "um980-n4")
        for (now in 1_000L..30_000L step 1_000L) {
            assertTrue(monitor.recordReceiverRead(128, now).isEmpty())
        }
        // There is no confirmed invalid traffic; the decoder has not consumed
        // these raw reads. A dropped decoder chunk is not an invalid frame either.
        assertTrue(monitor.checkReceiverProtocol(30_000L, true, "um980-n4").isEmpty())
        monitor.breakProtocolContinuity(30_000L)
        assertTrue(monitor.checkReceiverProtocol(30_001L, true, "um980-n4").isEmpty())
        assertTrue(monitor.recordValidReceiverProtocolFrame(30_002L, "um980-n4").isEmpty())
    }

    @Test fun `an observer gap discards old corruption timing even after reopening`() {
        val monitor = RecordingHealthMonitor().apply { reset(0) }
        fun invalid(at: Long) = monitor.observeConfirmedReceiverProtocolBytes(128, at,
            caughtUp = true, receiverFamily = "um980")
        for (now in 0L..6_000L step 1_000L) assertTrue(invalid(now).isEmpty())
        monitor.receiverReopened(6_001)
        for (now in 7_000L..12_000L step 1_000L) assertTrue(invalid(now).isEmpty())
        monitor.breakConfirmedInvalidContinuity()
        for (now in 13_000L..27_000L step 1_000L) assertTrue(invalid(now).isEmpty())
        val stalled = invalid(28_000).single() as RecordingHealthEvent.ReceiverProtocolStalled
        assertEquals(15_000L, stalled.staleForMillis)
        assertEquals(16 * 128L, stalled.bytesSinceLastValidFrame)
        monitor.breakConfirmedInvalidContinuity()
        assertEquals(listOf(RecordingHealthEvent.ReceiverProtocolRecovered("um980")),
            monitor.recordValidReceiverProtocolFrame(28_001, "um980"))
    }

    @Test fun `reopen restarts the RX silence window but does not claim recovery or reset corrections`() {
        val monitor = RecordingHealthMonitor(receiverStallMillis = 1_000,
            receiverProtocolStallMillis = 1_000, correctionStallMillis = 1_000)
        monitor.reset(0)
        monitor.recordReceiverProtocolBytes(3, 500)
        assertTrue(monitor.recordReceiverRead(0, 1_000).single() is RecordingHealthEvent.ReceiverRxStalled)
        assertTrue(monitor.checkReceiverProtocol(1_000, true, "um980").single() is RecordingHealthEvent.ReceiverProtocolStalled)
        monitor.receiverReopened(1_100)
        monitor.recordReceiverProtocolBytes(3, 1_101)
        assertTrue(monitor.recordReceiverRead(0, 1_101).isEmpty())
        assertTrue(monitor.checkReceiverProtocol(1_101, true, "um980").isEmpty())
        assertTrue(monitor.checkCorrections(1_101, true).single() is RecordingHealthEvent.CorrectionsStalled)
        assertEquals(RecordingHealthEvent.ReceiverRxRecovered, monitor.recordReceiverRead(3, 1_102).single())
        assertEquals(RecordingHealthEvent.ReceiverProtocolRecovered("um980"),
            monitor.recordValidReceiverProtocolFrame(1_102, "um980").single())
    }

    @Test fun `protocol recovery during reopen invalidates an already queued stall event`() {
        val monitor = RecordingHealthMonitor(receiverProtocolStallMillis = 1_000)
        monitor.reset(0)
        monitor.recordReceiverProtocolBytes(10, 0)
        val stalled = monitor.checkReceiverProtocol(1_000, true, "UM980").single()
        assertTrue(monitor.isCurrent(stalled))
        val recovered = monitor.recordValidReceiverProtocolFrame(1_001, "UM980").single()
        assertTrue(!monitor.isCurrent(stalled))
        assertTrue(monitor.isCurrent(recovered))
    }

    @Test fun `historical valid frame resets the corruption interval but not the live alarm`() {
        val monitor = RecordingHealthMonitor()
        monitor.reset(0)
        val family = "um980"
        monitor.observeConfirmedReceiverProtocolBytes(20, 1_000, false, family)
        val stalled = monitor.observeConfirmedReceiverProtocolBytes(20, 16_000, true, family, 1_000).single()
        monitor.recordCheckedReceiverProtocolBreak(17_000)
        assertTrue(monitor.isCurrent(stalled))
        assertTrue(monitor.observeConfirmedReceiverProtocolBytes(20, 32_999, true, family, 18_000).isEmpty())
        val later = monitor.observeConfirmedReceiverProtocolBytes(20, 33_000, true, family, 18_000)
        assertEquals(listOf(RecordingHealthEvent.ReceiverProtocolStalled(family, 15_000, 40)), later)
        assertEquals(listOf(RecordingHealthEvent.ReceiverProtocolRecovered(family)),
            monitor.recordValidReceiverProtocolFrame(33_001, family))
    }
    @Test
    fun `receiver stall is reported after threshold and repeated at bounded cadence`() {
        val monitor = RecordingHealthMonitor(
            receiverStallMillis = 10_000,
            correctionStallMillis = 20_000,
            repeatMillis = 5_000,
        )
        monitor.reset(nowMillis = 1_000)

        assertTrue(monitor.recordReceiverRead(byteCount = 0, nowMillis = 10_999).isEmpty())

        val first = monitor.recordReceiverRead(byteCount = 0, nowMillis = 11_000)
        assertEquals(listOf(RecordingHealthEvent.ReceiverRxStalled(10_000)), first)

        assertTrue(monitor.recordReceiverRead(byteCount = 0, nowMillis = 14_999).isEmpty())

        val repeated = monitor.recordReceiverRead(byteCount = 0, nowMillis = 16_000)
        assertEquals(listOf(RecordingHealthEvent.ReceiverRxStalled(15_000)), repeated)
    }

    @Test
    fun `receiver recovery is reported after a stall once bytes arrive`() {
        val monitor = RecordingHealthMonitor(receiverStallMillis = 1_000, repeatMillis = 1_000)
        monitor.reset(nowMillis = 0)

        monitor.recordReceiverRead(byteCount = 0, nowMillis = 1_000)
        val events = monitor.recordReceiverRead(byteCount = 3, nowMillis = 1_100)

        assertEquals(listOf(RecordingHealthEvent.ReceiverRxRecovered), events)
        assertTrue(monitor.recordReceiverRead(byteCount = 0, nowMillis = 1_500).isEmpty())
    }

    @Test
    fun `receiver protocol stall is reported when bytes arrive without valid frames`() {
        val monitor = RecordingHealthMonitor(
            receiverProtocolStallMillis = 15_000,
            repeatMillis = 5_000,
        )
        monitor.reset(nowMillis = 1_000)

        monitor.recordReceiverProtocolBytes(byteCount = 4096, nowMillis = 5_000)

        assertTrue(
            monitor.checkReceiverProtocol(
                nowMillis = 15_999,
                protocolFramesExpected = true,
                receiverFamily = "um980-n4",
            ).isEmpty(),
        )

        val first = monitor.checkReceiverProtocol(
            nowMillis = 16_000,
            protocolFramesExpected = true,
            receiverFamily = "um980-n4",
        )

        assertEquals(
            listOf(
                RecordingHealthEvent.ReceiverProtocolStalled(
                    receiverFamily = "um980-n4",
                    staleForMillis = 15_000,
                    bytesSinceLastValidFrame = 4096,
                ),
            ),
            first,
        )

        assertTrue(
            monitor.checkReceiverProtocol(
                nowMillis = 20_999,
                protocolFramesExpected = true,
                receiverFamily = "um980-n4",
            ).isEmpty(),
        )

        val repeated = monitor.checkReceiverProtocol(
            nowMillis = 21_000,
            protocolFramesExpected = true,
            receiverFamily = "um980-n4",
        )

        assertEquals(
            listOf(
                RecordingHealthEvent.ReceiverProtocolStalled(
                    receiverFamily = "um980-n4",
                    staleForMillis = 20_000,
                    bytesSinceLastValidFrame = 4096,
                ),
            ),
            repeated,
        )
    }

    @Test
    fun `receiver protocol stall is not reported when no receiver bytes arrived`() {
        val monitor = RecordingHealthMonitor(
            receiverProtocolStallMillis = 15_000,
            repeatMillis = 5_000,
        )
        monitor.reset(nowMillis = 1_000)

        val events = monitor.checkReceiverProtocol(
            nowMillis = 30_000,
            protocolFramesExpected = true,
            receiverFamily = "um980-n4",
        )

        assertTrue(events.isEmpty())
    }

    @Test
    fun `receiver protocol recovery is reported after a stalled protocol frame resumes`() {
        val monitor = RecordingHealthMonitor(
            receiverProtocolStallMillis = 1_000,
            repeatMillis = 1_000,
        )
        monitor.reset(nowMillis = 0)
        monitor.recordReceiverProtocolBytes(byteCount = 128, nowMillis = 100)
        monitor.checkReceiverProtocol(
            nowMillis = 1_000,
            protocolFramesExpected = true,
            receiverFamily = "ublox-m8t",
        )

        val events = monitor.recordValidReceiverProtocolFrame(
            nowMillis = 1_100,
            receiverFamily = "ublox-m8t",
        )

        assertEquals(
            listOf(RecordingHealthEvent.ReceiverProtocolRecovered(receiverFamily = "ublox-m8t")),
            events,
        )
        assertTrue(
            monitor.checkReceiverProtocol(
                nowMillis = 1_500,
                protocolFramesExpected = true,
                receiverFamily = "ublox-m8t",
            ).isEmpty(),
        )
    }

    @Test
    fun `correction stall is only reported when corrections are expected`() {
        val monitor = RecordingHealthMonitor(correctionStallMillis = 10_000, repeatMillis = 5_000)
        monitor.reset(nowMillis = 5_000)

        assertTrue(monitor.checkCorrections(nowMillis = 20_000, correctionsExpected = false).isEmpty())

        val events = monitor.checkCorrections(nowMillis = 20_000, correctionsExpected = true)

        assertEquals(listOf(RecordingHealthEvent.CorrectionsStalled(15_000)), events)
    }

    @Test
    fun `correction recovery is reported after stalled corrections resume`() {
        val monitor = RecordingHealthMonitor(correctionStallMillis = 1_000, repeatMillis = 1_000)
        monitor.reset(nowMillis = 0)

        monitor.checkCorrections(nowMillis = 1_000, correctionsExpected = true)
        val events = monitor.recordCorrectionBytes(byteCount = 10, nowMillis = 1_100)

        assertEquals(listOf(RecordingHealthEvent.CorrectionsRecovered), events)
    }
}
