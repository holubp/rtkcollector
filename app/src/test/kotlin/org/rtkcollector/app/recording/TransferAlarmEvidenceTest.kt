package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.app.alarms.AlarmSettingsSnapshot
import org.rtkcollector.app.alarms.AlarmCategory
import org.rtkcollector.app.alarms.AlarmCauseKey
import org.rtkcollector.app.alarms.AlarmCommand
import org.rtkcollector.app.alarms.NtripAlarmTracker
import org.rtkcollector.app.alarms.RecordingAlarmController
import org.rtkcollector.app.alarms.RecordingAlarmPolicy
import org.rtkcollector.app.alarms.TransferChangeKind
import org.rtkcollector.app.alarms.TransferDirection
import org.rtkcollector.app.alarms.TransferEvidence
import org.rtkcollector.app.alarms.TransferEvidenceKind
import org.rtkcollector.app.alarms.TransferReason
import org.rtkcollector.core.correction.UploadProgress
import org.rtkcollector.core.correction.UploadProgressKind
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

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

    @Test fun ackWaitRetryKeepsTheOriginalIncidentQuiet() {
        val producer = TransferAlarmEvidence()
        val policy = RecordingAlarmPolicy()
        val direction = TransferDirection.DOWNLOAD
        val defaults = AlarmSettingsSnapshot.defaults()
        policy.accept(AlarmCommand.Begin(1, defaults.copy(categories = defaults.categories.mapValues {
            if (it.key == AlarmCategory.DOWNLOAD_START_FAILED) it.value.copy(repeat = true) else it.value
        }), 0))
        fun apply(events: List<TransferEvidence>) = events.forEach { policy.accept(AlarmCommand.Transfer(1, direction, it)) }
        apply(producer.committed(endpoint, 1, 0, currentDial = 10))
        val raised = policy.accept(AlarmCommand.Tick(1, 30_000)).audio!!.episodeId
        policy.accept(AlarmCommand.Acknowledge(1, setOf(raised), 30_001))
        apply(producer.prerequisite(1, 30_002, eligible = false))
        assertTrue(policy.accept(AlarmCommand.Tick(1, 50_000)).activeEpisodes.single().waiting)
        apply(producer.dialing(1, 11, 50_001))
        apply(producer.prerequisite(1, 50_002, eligible = true))
        val afterGrace = policy.accept(AlarmCommand.Tick(1, 90_000))
        assertEquals(raised, afterGrace.activeEpisodes.single().id)
        assertFalse(afterGrace.activeEpisodes.single().waiting)
        assertNull(afterGrace.audio)
    }

    @Test fun overflowCannotManufactureRecoveryOrDropARejection() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reduced = CountDownLatch(1)
        val producer = TransferAlarmEvidence()
        val direction = TransferDirection.DOWNLOAD
        val controller = RecordingAlarmController({ 25_000L }, { desired ->
            if (desired.revision == 1L) { entered.countDown(); release.await(10, TimeUnit.SECONDS) }
            if (desired.activeEpisodes.isNotEmpty()) reduced.countDown()
        })
        try {
            assertTrue(controller.post(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0)))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            fun apply(events: List<TransferEvidence>) = assertTrue(controller.postTransfers(1, direction, events))
            apply(producer.committed(endpoint, 1, 0, currentDial = 10))
            apply(producer.physical(1, 10, 1, TransferEvidenceKind.REJECTION, TransferReason.AUTHENTICATION))
            apply(producer.dialing(1, 11, 2))
            repeat(200) { apply(producer.physical(1, 11, 100L + it * 100L, TransferEvidenceKind.PAYLOAD)) }
            release.countDown()
            assertTrue(reduced.await(10, TimeUnit.SECONDS))
            assertEquals(AlarmCategory.DOWNLOAD_START_FAILED, controller.snapshot().activeEpisodes.single().id.cause.category)
        } finally {
            release.countDown()
            controller.close()
        }
    }

    @Test fun overflowPreservesProofOfEstablishedFlow() {
        val tracker = NtripAlarmTracker(TransferDirection.DOWNLOAD)
        val defaults = AlarmSettingsSnapshot.defaults()
        val source = TransferAlarmEvidence()
        fun apply(events: List<TransferEvidence>) =
            events.flatMap { tracker.accept(it, defaults, continuityLost = true) }
        assertTrue(apply(source.committed(endpoint, 1, 0, currentDial = 10)).isEmpty())
        assertTrue(apply(source.physical(1, 10, 100, TransferEvidenceKind.PAYLOAD)).isEmpty())
        assertTrue(apply(source.physical(1, 10, 29_000, TransferEvidenceKind.PAYLOAD)).isEmpty())
        assertTrue(tracker.tick(31_000, defaults).isEmpty())
        assertEquals(AlarmCategory.DOWNLOAD_INTERRUPTED, tracker.tick(44_000, defaults).single().category)
    }

    @Test fun tickCutoffDoesNotOvertakeQueuedPayload() {
        val at = AtomicLong(0L)
        val arm = AtomicBoolean(false)
        val ready = CountDownLatch(1)
        val sampling = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cutoffCompleted = CountDownLatch(1)
        val controller = RecordingAlarmController({
            if (arm.getAndSet(false)) { sampling.countDown(); release.await(10, TimeUnit.SECONDS) }
            at.get()
        }, { desired ->
            if (desired.activeEpisodes.any { it.id.cause.code == "ready" }) ready.countDown()
        }, onTick = { now -> if (now == 1_001L) cutoffCompleted.countDown() })
        val producer = TransferAlarmEvidence()
        val direction = TransferDirection.DOWNLOAD
        val defaults = AlarmSettingsSnapshot.defaults()
        val settings = defaults.copy(categories = defaults.categories.mapValues {
            if (it.key == AlarmCategory.DOWNLOAD_START_FAILED) it.value.copy(delaySeconds = 1) else it.value
        })
        try {
            assertTrue(controller.post(AlarmCommand.Begin(1, settings, 0)))
            assertTrue(controller.postTransfers(1, direction, producer.committed(endpoint, 1, 0, currentDial = 10)))
            assertTrue(controller.post(AlarmCommand.CauseRaised(1,
                AlarmCauseKey(AlarmCategory.RTKLIB_FAILED, "test", "ready"), "test", 0)))
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            arm.set(true)
            assertTrue(sampling.await(10, TimeUnit.SECONDS))
            at.set(1_001)
            assertTrue(controller.postTransfers(1, direction, producer.physical(1, 10, 999, TransferEvidenceKind.PAYLOAD)))
            release.countDown()
            assertTrue(cutoffCompleted.await(10, TimeUnit.SECONDS))
            assertFalse(controller.snapshot().activeEpisodes.any { it.id.cause.category == AlarmCategory.DOWNLOAD_START_FAILED })
        } finally {
            release.countDown()
            controller.close()
        }
    }

    @Test fun bufferedFramesCannotEndUploadWaitButFreshFlushCanPrecedeTheAuditCallback() {
        var clock = 0L
        val upload = UploadTransferAlarmEvidence(endpoint) { clock }
        val tracker = NtripAlarmTracker(TransferDirection.UPLOAD)
        val defaults = AlarmSettingsSnapshot.defaults()
        fun changes(events: List<TransferEvidence>) = events.flatMap { tracker.accept(it, defaults) }
        changes(upload.started())
        changes(upload.observe(UploadProgress(1, UploadProgressKind.DIALING, 1_000_000)))
        changes(upload.frameAdmitted(2_000_000))
        assertTrue(changes(upload.observe(UploadProgress(1, UploadProgressKind.PAYLOAD_FLUSHED, 3_000_000,
            admittedNanos = 2_000_000))).isEmpty())
        clock = 4_000_000
        upload.receiverLost()
        tracker.waitForOwnerPrerequisite(4, defaults)
        assertTrue(upload.observe(UploadProgress(1, UploadProgressKind.PAYLOAD_FLUSHED, 5_000_000,
            admittedNanos = 3_000_000)).isEmpty())
        assertTrue(upload.frameAdmitted(3_000_000).isEmpty())
        val fresh = upload.observe(UploadProgress(1, UploadProgressKind.PAYLOAD_FLUSHED, 8_000_000, admittedNanos = 7_000_000))
        assertEquals(listOf(TransferEvidenceKind.ELIGIBLE, TransferEvidenceKind.PAYLOAD), fresh.map { it.kind })
        assertTrue(changes(fresh).isEmpty())
        assertEquals(AlarmCategory.UPLOAD_INTERRUPTED, tracker.tick(15_008, defaults).single().category)
    }
}
