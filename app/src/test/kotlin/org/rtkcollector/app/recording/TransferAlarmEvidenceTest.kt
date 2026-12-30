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
import org.rtkcollector.app.alarms.TransferIncident
import org.rtkcollector.app.alarms.TransferEvidence
import org.rtkcollector.app.alarms.TransferEvidenceKind
import org.rtkcollector.app.alarms.TransferReason
import org.rtkcollector.core.correction.NtripCasterUploadController
import org.rtkcollector.core.correction.NtripCasterUploadRequest
import org.rtkcollector.core.correction.NtripCasterUploadResult
import org.rtkcollector.core.correction.NtripCasterUploadRuntimeConfig
import org.rtkcollector.core.correction.NtripConnectionState
import org.rtkcollector.core.correction.NtripEndpointSecurityPolicy
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.correction.UploadProgress
import org.rtkcollector.core.correction.UploadProgressKind
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.session.SessionWriterCloseReport
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class TransferAlarmEvidenceTest {
    private val endpoint = TransferEndpoint("caster.example", 2101, "TARGET")

    @Test fun onlyAProvenNetworkFailureCanOwnTheTimedAlarm() {
        val settings = AlarmSettingsSnapshot.defaults()
        val proof = TransferIncident(7, TransferDirection.DOWNLOAD, 10)
        for ((waiting, evidenceGap) in listOf(false to false, true to false, true to true)) {
            val producer = TransferAlarmEvidence()
            val tracker = NtripAlarmTracker(TransferDirection.DOWNLOAD)
            fun apply(events: List<TransferEvidence>) = events.flatMap { tracker.accept(it, settings) }
            apply(producer.committed(endpoint, 1, 0, currentDial = 10, waitForPayload = waiting))
            apply(producer.physical(1, 10, 10, TransferEvidenceKind.DISCONNECT, TransferReason.NETWORK_FAILURE, proof))
            if (evidenceGap) tracker.noteEvidenceGap()
            val raised = tracker.tick(30_010, settings).single()
            assertEquals(TransferChangeKind.RAISE, raised.kind)
            assertEquals(proof.takeIf { waiting && !evidenceGap }, raised.failureIncident)
        }
    }

    @Test fun committedCasterProfileIdentityDistinguishesTheSameAddress() {
        val producer = TransferAlarmEvidence()
        val tracker = NtripAlarmTracker(TransferDirection.DOWNLOAD)
        val settings = AlarmSettingsSnapshot.defaults()
        fun reduce(events: List<TransferEvidence>) = events.flatMap { tracker.accept(it, settings) }
        val first = endpoint.copy(casterId = "first-configured-caster")
        val second = endpoint.copy(casterId = "other-configured-caster")
        val enabled = producer.committed(first, worker = 1, at = 0, currentDial = 10).single()
        reduce(listOf(enabled))
        assertEquals(TransferChangeKind.RAISE, reduce(producer.physical(1, 10, 20, TransferEvidenceKind.REJECTION,
            TransferReason.AUTHENTICATION)).single().kind)
        assertTrue(reduce(producer.physical(2, 20, 21, TransferEvidenceKind.REJECTION,
            TransferReason.AUTHENTICATION)).isEmpty())
        val renewed = producer.committed(first, worker = 3, at = 22, currentDial = 30)
        assertEquals(enabled.sourceGeneration, renewed.single().sourceGeneration)
        assertTrue(reduce(renewed).isEmpty())
        assertTrue(producer.readyIfSelected(second, 23).isEmpty())
        val switched = producer.committed(second, worker = 4, at = 24, currentDial = 40)
        assertNotEquals(enabled.sourceGeneration, switched.single().sourceGeneration)
        assertEquals(TransferChangeKind.RETIRE, reduce(switched).single().kind)
    }

    @Test fun queuedFlushCannotReDateAnAuditReceiptAcrossDetach() {
        val clock = AtomicLong(1_000_000L)
        val upload = UploadTransferAlarmEvidence(endpoint, clock::get)
        val observer = LinkedBlockingQueue<UploadProgress>()
        val admissions = LinkedBlockingQueue<List<TransferEvidence>>()
        val receiptTaken = CountDownLatch(1)
        val resumeOffer = CountDownLatch(1)
        val output = ByteArrayOutputStream()
        val controller = NtripCasterUploadController(
            uploadOnce = { _, state, drain ->
                state(NtripConnectionState.STREAMING)
                drain(output)
                NtripCasterUploadResult.Completed(output.size().toLong())
            },
            progressObserver = { observer.add(it) },
            monotonicNanos = clock::get,
        )
        val auditFile = SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3
        val audit = ByteArrayOutputStream()
        val writers = LiveSolutionWriters(setOf(auditFile), append = { _, _ -> error("Expected binary audit") },
            flush = {}, close = { SessionWriterCloseReport(emptyList()) }, appendBytes = { _, bytes -> audit.write(bytes) })
        val frame = byteArrayOf(0xd3.toByte(), 0, 2, 0x3e, 0xd0.toByte(), 0, 0, 0)
        val crc = Rtcm3Extractor.crc24q(frame, frame.size - 3)
        for (i in 0..2) frame[5 + i] = (crc shr (16 - 8 * i)).toByte()
        fun next(kind: UploadProgressKind): UploadProgress =
            requireNotNull(observer.poll(5, TimeUnit.SECONDS)) { "Missing $kind" }.also { assertEquals(kind, it.kind) }
        fun enqueue(pause: Boolean) = writers.offerBytes(auditFile, frame) { audited ->
            val receipt = clock.get()
            // Model a successful receiver-ownership check immediately before detach.
            if (pause) {
                receiptTaken.countDown()
                check(resumeOffer.await(5, TimeUnit.SECONDS))
            }
            check(controller.offer(audited, 1005, receipt))
            admissions.add(upload.frameAdmitted(receipt))
        }
        try {
            upload.started()
            controller.start(NtripCasterUploadRuntimeConfig(NtripCasterUploadRequest(
                policy = NtripEndpointSecurityPolicy.systemTrust(endpoint.host, endpoint.port),
                mountpoint = endpoint.mountpoint, credentials = null)))
            upload.observe(next(UploadProgressKind.DIALING))
            clock.set(2_000_000L)
            assertTrue(enqueue(pause = true))
            assertTrue(receiptTaken.await(5, TimeUnit.SECONDS))
            assertArrayEquals(frame, audit.toByteArray())
            clock.set(3_000_000L)
            upload.receiverLost()
            clock.set(4_000_000L)
            resumeOffer.countDown()
            assertTrue(requireNotNull(admissions.poll(5, TimeUnit.SECONDS)).isEmpty())
            assertTrue(upload.observe(next(UploadProgressKind.ELIGIBLE)).isEmpty())
            val lateFlush = next(UploadProgressKind.PAYLOAD_FLUSHED)
            assertEquals(2_000_000L, lateFlush.admittedNanos)
            assertEquals(4_000_000L, lateFlush.monotonicNanos)
            assertTrue(upload.observe(lateFlush).isEmpty())
            assertArrayEquals(frame, output.toByteArray())

            clock.set(5_000_000L)
            assertTrue(enqueue(pause = false))
            assertEquals(listOf(TransferEvidenceKind.ELIGIBLE),
                requireNotNull(admissions.poll(5, TimeUnit.SECONDS)).map { it.kind })
            assertEquals(listOf(TransferEvidenceKind.ELIGIBLE, TransferEvidenceKind.PAYLOAD),
                upload.observe(next(UploadProgressKind.PAYLOAD_FLUSHED)).map { it.kind })
            assertArrayEquals(frame + frame, output.toByteArray())
        } finally {
            resumeOffer.countDown()
            writers.beginFinish()
            try { assertTrue(writers.awaitFinish(5_000).pending.isEmpty()) }
            finally { assertTrue(controller.stop(5_000)) }
        }
    }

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
