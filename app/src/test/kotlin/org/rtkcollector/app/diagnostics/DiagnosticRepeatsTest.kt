package org.rtkcollector.app.diagnostics

import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagnosticRepeatsTest {
    @Test fun anOverflowedStopDoesNotRetainTheOldOwnerOrLoseAdmittedRepeatCounts() {
        val repeats = DiagnosticRepeats(firstCapacity = 2, keyCapacity = 1)
        val first = stalled(0)
        assertTrue(repeats.offer(first))
        assertTrue(repeats.offer(stalled(1)))
        val unrelated = stalled(2, owner = 2).copy(code = DiagnosticCode.RECEIVER_STREAM_VERIFIED,
            severity = DiagnosticSeverity.INFO, cause = DiagnosticCause.RECOVERED)
        assertTrue(repeats.offer(unrelated))
        val stop = stalled(3).copy(code = DiagnosticCode.RECORDING_STOPPED, severity = DiagnosticSeverity.INFO)
        assertFalse(repeats.offer(stop), "The two first-record slots are both occupied")
        val drained = repeats.drain(4, force = false)
        val next = stalled(5, owner = 3)
        assertTrue(repeats.offer(next), "Overflowed Stop must release the old owner before the next recording")
        assertEquals(listOf(firstBatch(first), firstBatch(unrelated), DiagnosticBatch(first, 1, 1, 1)), drained)
        assertEquals(listOf(firstBatch(next)), repeats.drain(5, force = false))
    }

    @Test fun liveUsbStallStillAggregatesWhenTheWatchdogSampleIsLate() {
        val repeats = DiagnosticRepeats()
        val first = stalled(0)
        assertTrue(repeats.offer(first))
        assertEquals(listOf(firstBatch(first)), repeats.drain(0, force = false))
        assertTrue(repeats.drain(10_000, force = false).isEmpty())
        assertTrue(repeats.offer(stalled(10_001)))
        assertTrue(repeats.drain(10_001, force = false).isEmpty(), "A delayed tick belongs to the same USB incident")
        val recovery = stalled(10_010).copy(code = DiagnosticCode.RECEIVER_STREAM_VERIFIED,
            severity = DiagnosticSeverity.INFO, cause = DiagnosticCause.RECOVERED)
        assertTrue(repeats.offer(recovery))
        assertEquals(listOf(DiagnosticBatch(first, 1, 10_001, 10_001), firstBatch(recovery)),
            repeats.drain(10_010, force = false))
    }

    @Test fun discardCountsAllLostOccurrencesNotJustBatches() {
        val repeats = DiagnosticRepeats()
        val first = stalled(0)
        assertTrue(repeats.offer(first))
        assertEquals(1, repeats.drain(0, force = false).size)
        for (elapsed in 1L..187L) assertTrue(repeats.offer(stalled(elapsed)))
        val changed = stalled(188).copy(cause = DiagnosticCause.TRANSPORT)
        assertTrue(repeats.offer(changed))
        assertTrue(repeats.offer(changed.copy(elapsedMs = 189)))
        assertTrue(repeats.offer(changed.copy(elapsedMs = 190)))
        assertEquals(190L, repeats.discard())
        assertEquals(0L, repeats.discard())
        assertTrue(repeats.offer(stalled(191)))
        assertEquals(1, repeats.drain(191, force = false).size)
    }

    @Test fun burstKeepsIndependentFailures() {
        val repeats = DiagnosticRepeats()
        val first = stalled(0)
        assertTrue(repeats.offer(first))
        assertEquals(listOf(firstBatch(first)), repeats.drain(0, force = false))

        for (time in 1L..187L) assertTrue(repeats.offer(stalled(time)), "Repeat at $time ms")
        val otherOwner = stalled(188, owner = 2)
        val storage = stalled(189).copy(code = DiagnosticCode.RAW_STORAGE_FAILED,
            severity = DiagnosticSeverity.ERROR, cause = DiagnosticCause.IO)
        assertTrue(repeats.offer(otherOwner))
        assertTrue(repeats.offer(storage))
        assertEquals(listOf(firstBatch(otherOwner), firstBatch(storage)), repeats.drain(189, force = false))
        assertTrue(repeats.drain(9_999, force = false).isEmpty())
        assertEquals(listOf(DiagnosticBatch(first, 187, 1, 187)), repeats.drain(10_000, force = false))
        assertTrue(repeats.drain(10_000, force = true).isEmpty(), "Summary must not be emitted twice")
    }

    @Test fun recoveryFlushesBeforeTransitionAndNewIncidentStartsFresh() {
        val repeats = DiagnosticRepeats()
        val first = stalled(0)
        assertTrue(repeats.offer(first))
        assertEquals(listOf(firstBatch(first)), repeats.drain(0, force = false))
        assertTrue(repeats.offer(stalled(5)))
        assertTrue(repeats.offer(stalled(9_998)))
        val recovery = stalled(9_999).copy(code = DiagnosticCode.RECEIVER_STREAM_VERIFIED,
            severity = DiagnosticSeverity.INFO, cause = DiagnosticCause.RECOVERED)
        assertTrue(repeats.offer(recovery))
        assertEquals(listOf(DiagnosticBatch(first, 2, 5, 9_998), firstBatch(recovery)),
            repeats.drain(9_999, force = false))

        val next = stalled(10_000).copy(incident = 2)
        assertTrue(repeats.offer(next))
        assertEquals(listOf(firstBatch(next)), repeats.drain(10_000, force = false))
    }

    @Test fun changedCauseFlushesBeforeNewFailure() {
        val repeats = DiagnosticRepeats()
        val first = stalled(0)
        assertTrue(repeats.offer(first))
        assertEquals(listOf(firstBatch(first)), repeats.drain(0, force = false))
        assertTrue(repeats.offer(stalled(10)))
        val changed = stalled(11).copy(cause = DiagnosticCause.TRANSPORT)
        assertTrue(repeats.offer(changed))

        assertEquals(listOf(DiagnosticBatch(first, 1, 10, 10), firstBatch(changed)),
            repeats.drain(11, force = false))
    }

    @Test fun verifiedUsbStreamRetiresSupersededStartupButNotNewerFailures() {
        val repeats = DiagnosticRepeats()
        val startup = stalled(0).copy(incident = 0, code = DiagnosticCode.USB_RECONNECT_ATTEMPT_FAILED)
        val current = stalled(1).copy(incident = 1, code = DiagnosticCode.USB_RX_READ_FAILED)
        val newer = stalled(2).copy(incident = 2)
        for (event in listOf(startup, current, newer)) assertTrue(repeats.offer(event))
        repeats.drain(2, force = false)
        assertTrue(repeats.offer(startup.copy(elapsedMs = 3)))
        assertTrue(repeats.offer(current.copy(elapsedMs = 4)))
        val verified = current.copy(elapsedMs = 5, code = DiagnosticCode.RECEIVER_STREAM_VERIFIED,
            cause = DiagnosticCause.RECOVERED, severity = DiagnosticSeverity.INFO)
        assertTrue(repeats.offer(verified))
        assertEquals(listOf(DiagnosticBatch(startup, 1, 3, 3), DiagnosticBatch(current, 1, 4, 4), firstBatch(verified)),
            repeats.drain(5, force = false))
        assertEquals(10_002L, repeats.nextDueMs())
    }

    @Test fun receiverRecoveryDoesNotCloseADownloadWithTheSameIncidentNumber() {
        val repeats = DiagnosticRepeats()
        val usb = stalled(0)
        val download = usb.copy(code = DiagnosticCode.DOWNLOAD_PAYLOAD_STALLED)
        assertTrue(repeats.offer(usb))
        assertTrue(repeats.offer(download))
        repeats.drain(0, force = false)
        assertTrue(repeats.offer(usb.copy(elapsedMs = 1)))
        assertTrue(repeats.offer(download.copy(elapsedMs = 2)))
        val verified = usb.copy(code = DiagnosticCode.RECEIVER_STREAM_VERIFIED,
            cause = DiagnosticCause.RECOVERED, severity = DiagnosticSeverity.INFO, elapsedMs = 3)
        assertTrue(repeats.offer(verified))
        assertEquals(listOf(DiagnosticBatch(usb, 1, 1, 1), firstBatch(verified)), repeats.drain(3, force = false))
        assertTrue(repeats.offer(download.copy(elapsedMs = 4)))
        assertEquals(listOf(DiagnosticBatch(download, 2, 2, 4)), repeats.drain(4, force = true))
    }

    @Test fun forcedDrainFlushesEachLiveIncidentOnlyOnce() {
        val repeats = DiagnosticRepeats()
        val first = stalled(0)
        val independent = stalled(1).copy(incident = 2)
        assertTrue(repeats.offer(first))
        assertTrue(repeats.offer(independent))
        assertEquals(listOf(firstBatch(first), firstBatch(independent)), repeats.drain(1, force = false))
        assertTrue(repeats.offer(stalled(2)))
        assertTrue(repeats.offer(stalled(3).copy(incident = 2)))
        assertTrue(repeats.offer(stalled(4).copy(incident = 2)))

        assertTrue(repeats.drain(5, force = false).isEmpty())
        assertEquals(listOf(DiagnosticBatch(first, 1, 2, 2), DiagnosticBatch(independent, 2, 3, 4)),
            repeats.drain(5, force = true).sortedBy { it.first.incident })
        assertTrue(repeats.drain(5, force = true).isEmpty())
    }

    @Test fun distinctKeyAndPendingLimitsLeaveRoomForStop() {
        val repeats = DiagnosticRepeats(firstCapacity = 4, keyCapacity = 3)
        val first = stalled(0)
        assertTrue(repeats.offer(first))
        assertTrue(repeats.offer(stalled(1, owner = 2)))
        assertTrue(repeats.offer(stalled(2, owner = 3)))
        assertFalse(repeats.offer(stalled(3, owner = 4)))
        assertTrue(repeats.offer(stalled(4)))
        val stop = stalled(5).copy(code = DiagnosticCode.RECORDING_STOPPED, severity = DiagnosticSeverity.INFO)
        assertTrue(repeats.offer(stop))
        val drained = repeats.drain(5, force = false)
        assertEquals(listOf(0L, 0L, 0L, 1L, 0L), drained.map { it.additional })
        assertEquals(stop, drained.last().first)
        assertTrue(repeats.offer(stalled(6, owner = 4)))
        assertFalse(repeats.offer(stalled(7, owner = 5)), "Draining firsts does not remove live identities")
    }

    @Test fun concurrentProducersKeepExactCountAndTimestampBounds() {
        val repeats = DiagnosticRepeats()
        val first = stalled(0)
        assertTrue(repeats.offer(first))
        val start = CountDownLatch(1)
        val tasks = List(4) { producer ->
            FutureTask {
                start.await()
                for (n in 1L..100) assertTrue(repeats.offer(stalled(producer * 100L + n)))
            }.also { Thread(it).apply { isDaemon = true; this.start() } }
        }
        start.countDown()
        tasks.forEach { it.get(10, TimeUnit.SECONDS) }
        assertEquals(listOf(firstBatch(first), DiagnosticBatch(first, 400, 1, 400)),
            repeats.drain(10_000, force = false))
    }

    private fun stalled(time: Long, owner: Long = 1) = OperatorDiagnostic(
        DiagnosticCode.USB_RX_STALLED, owner, 1, DiagnosticSeverity.WARNING,
        DiagnosticCause.TIMEOUT, atMs = 100_000 + time, elapsedMs = time,
    )

    private fun firstBatch(event: OperatorDiagnostic) = DiagnosticBatch(event, 0, null, null)
}
