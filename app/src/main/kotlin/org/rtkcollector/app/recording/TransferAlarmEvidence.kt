package org.rtkcollector.app.recording

import org.rtkcollector.app.alarms.TransferEvidence
import org.rtkcollector.app.alarms.TransferEvidenceKind
import org.rtkcollector.app.alarms.TransferReason
import org.rtkcollector.app.alarms.TransferDirection
import org.rtkcollector.app.alarms.TransferIncident
import org.rtkcollector.core.correction.NtripCasterUploadFailureKind
import org.rtkcollector.core.correction.UploadProgress
import org.rtkcollector.core.correction.UploadProgressKind
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal data class TransferEndpoint(val host: String, val port: Int, val mountpoint: String, val casterId: String? = null) {
    fun normalized() = copy(host = host.trim().trimEnd('.').lowercase(Locale.ROOT), mountpoint = mountpoint.trimStart('/'))
}

/**
 * One directional advisory producer per recording. A committed endpoint owns
 * the incident, while a worker and its physical dial only own their evidence.
 * The caller orders these small batches before posting to the policy lane.
 */
internal class TransferAlarmEvidence {
    private data class Owner(
        val endpoint: TransferEndpoint,
        val worker: Long,
        val physicalAttempt: Long?,
        val source: Long,
        val attempt: Long,
    )

    private var current: Owner? = null
    private var workerWatermark: Long? = null
    private var nextSource = 0L
    private var nextAttempt = 0L

    @Synchronized
    fun committed(endpoint: TransferEndpoint, worker: Long, at: Long, currentDial: Long? = null,
        waitForPayload: Boolean = false): List<TransferEvidence> {
        val normalized = endpoint.normalized()
        val old = current
        if (workerWatermark?.let { worker < it || worker == it && old == null } == true) return emptyList()
        if (old != null && old.worker == worker &&
            (old.endpoint != normalized || currentDial == null || old.physicalAttempt?.let { currentDial <= it } == true)
        ) return emptyList()
        val sameRouteSource = old?.takeIf { it.endpoint == normalized }?.source
        val owner = Owner(normalized, worker, currentDial, sameRouteSource ?: ++nextSource, ++nextAttempt)
        workerWatermark = worker
        current = owner
        if (sameRouteSource != null) return listOf(owner.event(at, TransferEvidenceKind.RETRY))
        val enabled = owner.event(at, TransferEvidenceKind.ENABLE)
        return if (!waitForPayload) listOf(enabled) else listOf(enabled,
            owner.event(at, TransferEvidenceKind.WAIT, TransferReason.MISSING_PREREQUISITE))
    }

    @Synchronized
    fun dialing(worker: Long, physicalAttempt: Long, at: Long): List<TransferEvidence> {
        val owner = current?.takeIf { it.worker == worker } ?: return emptyList()
        if (owner.physicalAttempt?.let { physicalAttempt <= it } == true) return emptyList()
        val advanced = owner.copy(physicalAttempt = physicalAttempt, attempt = ++nextAttempt)
        current = advanced
        return listOf(advanced.event(at, TransferEvidenceKind.RETRY))
    }

    @Synchronized
    fun physical(worker: Long, physicalAttempt: Long, at: Long, kind: TransferEvidenceKind,
        reason: TransferReason = TransferReason.NONE, failureIncident: TransferIncident? = null): List<TransferEvidence> {
        require(kind in PHYSICAL_EVENTS)
        val owner = current?.takeIf { it.worker == worker && it.physicalAttempt == physicalAttempt }
            ?: return emptyList()
        val proof = failureIncident?.takeIf {
            it.physicalAttempt == physicalAttempt &&
                (kind == TransferEvidenceKind.REJECTION || kind == TransferEvidenceKind.DISCONNECT)
        }
        return listOf(owner.event(at, kind, reason, proof))
    }

    @Synchronized
    fun prerequisite(worker: Long, at: Long, eligible: Boolean): List<TransferEvidence> {
        val owner = current?.takeIf { it.worker == worker } ?: return emptyList()
        return listOf(if (eligible) owner.event(at, TransferEvidenceKind.ELIGIBLE) else
            owner.event(at, TransferEvidenceKind.WAIT, TransferReason.MISSING_PREREQUISITE))
    }

    @Synchronized
    fun readyIfSelected(endpoint: TransferEndpoint, at: Long): List<TransferEvidence> {
        val owner = current?.takeIf { it.endpoint == endpoint.normalized() } ?: return emptyList()
        return listOf(owner.event(at, TransferEvidenceKind.ELIGIBLE))
    }

    @Synchronized
    fun retire(worker: Long, at: Long): List<TransferEvidence> {
        val owner = current?.takeIf { it.worker == worker } ?: return emptyList()
        current = null
        return listOf(owner.event(at, TransferEvidenceKind.RETIRE))
    }

    private fun Owner.event(at: Long, kind: TransferEvidenceKind, reason: TransferReason = TransferReason.NONE,
        failureIncident: TransferIncident? = null) =
        TransferEvidence(source, attempt, at, kind, reason, failureIncident)

    private companion object {
        val PHYSICAL_EVENTS = setOf(TransferEvidenceKind.PAYLOAD, TransferEvidenceKind.DISCONNECT,
            TransferEvidenceKind.REJECTION, TransferEvidenceKind.WAIT)
    }
}

/** One non-replaceable upload controller per validated recording. */
internal class UploadTransferAlarmEvidence(
    private val endpoint: TransferEndpoint,
    private val elapsedNanos: () -> Long,
) {
    private data class Admission(val afterNanos: Long = Long.MIN_VALUE, val seen: Boolean = false, val safetyPaused: Boolean = false)
    private val source = TransferAlarmEvidence()
    private val admission = AtomicReference(Admission())
    private val worker = 1L

    fun started(): List<TransferEvidence> = source.committed(endpoint, worker, ms(elapsedNanos()), waitForPayload = true)

    fun receiverLost() {
        val now = elapsedNanos()
        admission.updateAndGet { it.copy(afterNanos = maxOf(now, it.afterNanos), seen = false) }
    }

    fun frameAdmitted(atNanos: Long): List<TransferEvidence> {
        val previous = admission.getAndUpdate {
            if (atNanos > it.afterNanos && !it.safetyPaused) it.copy(seen = true) else it
        }
        return if (!previous.seen && !previous.safetyPaused && atNanos > previous.afterNanos) {
            source.prerequisite(worker, ms(atNanos), eligible = true)
        } else emptyList()
    }

    fun observe(progress: UploadProgress, recordingGeneration: Long = -1): List<TransferEvidence> {
        val at = ms(progress.monotonicNanos)
        val attempt = progress.attempt
        val failureIncident = if (recordingGeneration >= 0 && progress.failureKind != null && attempt > 0)
            TransferIncident(recordingGeneration, TransferDirection.UPLOAD, attempt) else null
        return when (progress.kind) {
            UploadProgressKind.ELIGIBLE -> frameAdmitted(progress.monotonicNanos)
            UploadProgressKind.DIALING -> source.dialing(worker, attempt, at)
            UploadProgressKind.PAYLOAD_FLUSHED -> {
                val valid = admission.get().let { !it.safetyPaused && (progress.admittedNanos ?: Long.MIN_VALUE) > it.afterNanos }
                val flushed = source.physical(worker, attempt, at, TransferEvidenceKind.PAYLOAD)
                // A flush can win the handoff race against the audit callback, but
                // it can end a receiver wait only with a newly admitted frame.
                if (valid && flushed.isNotEmpty()) source.prerequisite(worker, at, eligible = true) + flushed
                else emptyList()
            }
            UploadProgressKind.WAITING -> {
                admission.updateAndGet { it.copy(safetyPaused = true) }
                source.physical(worker, attempt, at, TransferEvidenceKind.WAIT, TransferReason.SAFETY_SUSPENSION)
            }
            UploadProgressKind.NO_DATA_WATCHDOG -> source.physical(worker, attempt, at, TransferEvidenceKind.DISCONNECT)
            UploadProgressKind.OUTAGE -> source.physical(worker, attempt, at,
                TransferEvidenceKind.DISCONNECT, TransferReason.NETWORK_FAILURE, failureIncident)
            UploadProgressKind.REJECTION -> source.physical(worker, attempt, at, TransferEvidenceKind.REJECTION,
                when (progress.failureKind) {
                    NtripCasterUploadFailureKind.AUTHENTICATION_FAILED -> TransferReason.AUTHENTICATION
                    NtripCasterUploadFailureKind.AUTHORIZATION_FAILED -> TransferReason.AUTHORIZATION
                    NtripCasterUploadFailureKind.TLS_FAILED -> TransferReason.TLS_VALIDATION
                    else -> TransferReason.NONRETRYABLE_DENIAL
                }, failureIncident)
            UploadProgressKind.RETIRED -> source.retire(worker, at)
        }
    }

    private fun ms(nanos: Long): Long = TimeUnit.NANOSECONDS.toMillis(nanos)
}
