package org.rtkcollector.app.recording

import org.rtkcollector.app.alarms.TransferEvidence
import org.rtkcollector.app.alarms.TransferEvidenceKind
import org.rtkcollector.app.alarms.TransferReason
import java.util.Locale

internal data class TransferEndpoint(val host: String, val port: Int, val mountpoint: String) {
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
        reason: TransferReason = TransferReason.NONE): List<TransferEvidence> {
        require(kind in PHYSICAL_EVENTS)
        val owner = current?.takeIf { it.worker == worker && it.physicalAttempt == physicalAttempt }
            ?: return emptyList()
        return listOf(owner.event(at, kind, reason))
    }

    @Synchronized
    fun prerequisite(worker: Long, at: Long, eligible: Boolean): List<TransferEvidence> {
        val owner = current?.takeIf { it.worker == worker } ?: return emptyList()
        return listOf(if (eligible) owner.event(at, TransferEvidenceKind.ELIGIBLE) else
            owner.event(at, TransferEvidenceKind.WAIT, TransferReason.MISSING_PREREQUISITE))
    }

    @Synchronized
    fun retire(worker: Long, at: Long): List<TransferEvidence> {
        val owner = current?.takeIf { it.worker == worker } ?: return emptyList()
        current = null
        return listOf(owner.event(at, TransferEvidenceKind.RETIRE))
    }

    private fun Owner.event(at: Long, kind: TransferEvidenceKind, reason: TransferReason = TransferReason.NONE) =
        TransferEvidence(source, attempt, at, kind, reason)

    private companion object {
        val PHYSICAL_EVENTS = setOf(TransferEvidenceKind.PAYLOAD, TransferEvidenceKind.DISCONNECT,
            TransferEvidenceKind.REJECTION, TransferEvidenceKind.WAIT)
    }
}
