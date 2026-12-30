package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.app.alarms.AlarmSettingsSnapshot
import org.rtkcollector.app.alarms.NtripAlarmTracker
import org.rtkcollector.app.alarms.TransferChangeKind
import org.rtkcollector.app.alarms.TransferDirection
import org.rtkcollector.app.alarms.TransferEvidence
import org.rtkcollector.app.alarms.TransferEvidenceKind
import org.rtkcollector.app.alarms.TransferReason

class TransferAlarmEvidenceTest {
    private val endpoint = TransferEndpoint("caster.example", 2101, "TARGET")

    @Test fun failedProbeAndSameEndpointRetryCannotReplaceAnEpisode() {
        val producer = TransferAlarmEvidence()
        val tracker = NtripAlarmTracker(TransferDirection.DOWNLOAD)
        val settings = AlarmSettingsSnapshot.defaults()
        fun changes(events: List<TransferEvidence>) = events.flatMap { tracker.accept(it, settings) }
        val first = producer.committed(endpoint, worker = 1, at = 0, currentDial = 10)
        assertTrue(changes(first).isEmpty())
        val rejected = producer.physical(1, 10, 2, TransferEvidenceKind.REJECTION, TransferReason.AUTHENTICATION)
        assertEquals(TransferChangeKind.RAISE, changes(rejected).single().kind)
        assertTrue(producer.physical(2, 20, 3, TransferEvidenceKind.REJECTION, TransferReason.TLS_VALIDATION).isEmpty())
        assertTrue(producer.dialing(2, 20, 3).isEmpty())
        val renewal = producer.committed(endpoint.copy(host = "CASTER.EXAMPLE."), worker = 3, at = 4, currentDial = 30)
        assertEquals(first.single().sourceGeneration, renewal.single().sourceGeneration)
        assertEquals(TransferEvidenceKind.RETRY, renewal.single().kind)
        assertTrue(changes(renewal).isEmpty())
        assertTrue(producer.physical(1, 10, 5, TransferEvidenceKind.PAYLOAD).isEmpty())
        val replacement = producer.committed(endpoint.copy(mountpoint = "NEW"), worker = 4, at = 6, currentDial = 40)
        assertEquals(TransferChangeKind.RETIRE, changes(replacement).single().kind)
        assertTrue(producer.retire(3, 7).isEmpty())
        assertEquals(TransferEvidenceKind.RETIRE, producer.retire(4, 8).single().kind)
        assertTrue(producer.committed(endpoint, worker = 3, at = 9).isEmpty())
    }

    @Test fun uploadWaitIsUntimedButIndependentRejectionStillRaises() {
        val producer = TransferAlarmEvidence()
        val tracker = NtripAlarmTracker(TransferDirection.UPLOAD)
        val settings = AlarmSettingsSnapshot.defaults()
        producer.committed(endpoint, 1, 0, waitForPayload = true).forEach { tracker.accept(it, settings) }
        assertTrue(tracker.tick(40_000, settings).isEmpty())
        producer.dialing(1, 12, 40_001).forEach { tracker.accept(it, settings) }
        val failure = producer.physical(1, 12, 40_002, TransferEvidenceKind.REJECTION, TransferReason.AUTHORIZATION).single()
        assertEquals(TransferChangeKind.RAISE, tracker.accept(failure, settings).single().kind)
        producer.dialing(1, 13, 40_003).forEach { tracker.accept(it, settings) }
        assertTrue(producer.physical(1, 12, 40_004, TransferEvidenceKind.PAYLOAD).isEmpty())
        val eligible = producer.prerequisite(1, 40_005, eligible = true).single()
        assertEquals(TransferChangeKind.WAIT_CLEARED, tracker.accept(eligible, settings).single().kind)
    }
}
