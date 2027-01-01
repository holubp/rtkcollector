package org.rtkcollector.app.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagnosticRepeatsTest {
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

    private fun stalled(time: Long, owner: Long = 1) = OperatorDiagnostic(
        DiagnosticCode.USB_RX_STALLED, owner, 1, DiagnosticSeverity.WARNING,
        DiagnosticCause.TIMEOUT, atMs = 100_000 + time, elapsedMs = time,
    )

    private fun firstBatch(event: OperatorDiagnostic) = DiagnosticBatch(event, 0, null, null)
}
