package org.rtkcollector.app.alarms

import org.rtkcollector.core.capture.RecordingHealthMonitor

enum class TransferDirection { DOWNLOAD, UPLOAD }

internal fun AlarmCategory.transferDirection(): TransferDirection? = when (this) {
    AlarmCategory.DOWNLOAD_START_FAILED, AlarmCategory.DOWNLOAD_INTERRUPTED -> TransferDirection.DOWNLOAD
    AlarmCategory.UPLOAD_START_FAILED, AlarmCategory.UPLOAD_INTERRUPTED -> TransferDirection.UPLOAD
    else -> null
}

/** A physical outcome, not the longer-lived logical route alarm episode. */
data class TransferIncident(val generation: Long, val direction: TransferDirection, val physicalAttempt: Long) {
    internal fun toWire() = longArrayOf(generation, direction.ordinal.toLong(), physicalAttempt)

    internal companion object {
        fun fromWire(value: LongArray?): TransferIncident? {
            if (value == null || value.size != 3 || value[0] < 0 || value[2] <= 0) return null
            val direction = TransferDirection.entries.firstOrNull { it.ordinal.toLong() == value[1] } ?: return null
            return TransferIncident(value[0], direction, value[2])
        }
    }
}

internal const val RETIRED_TRANSFER_LIMIT = 32

internal fun List<TransferIncident>.rememberRetirements(added: List<TransferIncident>): List<TransferIncident> =
    if (added.isEmpty()) this else (this + added).distinct().takeLast(RETIRED_TRANSFER_LIMIT)

enum class TransferPhase { INITIAL, ESTABLISHED }
enum class TransferEvidenceKind { ENABLE, RETRY, PAYLOAD, DISCONNECT, REJECTION, WAIT, ELIGIBLE, RETIRE }
enum class TransferReason {
    NONE, MISSING_PREREQUISITE, SAFETY_SUSPENSION, NETWORK_FAILURE,
    AUTHENTICATION, AUTHORIZATION, TLS_VALIDATION, NONRETRYABLE_DENIAL
}
enum class TransferChangeKind { RAISE, PAUSE, WAIT_CLEARED, RESUME_REPEATS, RECOVER, RETIRE }

data class TransferEvidence(
    val sourceGeneration: Long,
    val attempt: Long,
    val elapsedMs: Long,
    val kind: TransferEvidenceKind,
    val reason: TransferReason = TransferReason.NONE,
    val failureIncident: TransferIncident? = null,
)

data class TransferChange(
    val sourceGeneration: Long,
    val phase: TransferPhase,
    val category: AlarmCategory,
    val kind: TransferChangeKind,
    val reason: TransferReason = TransferReason.NONE,
    val waiting: Boolean = false,
    val failureIncident: TransferIncident? = null,
)

// Owner evidence must be serialized in timestamp order per direction, using the same
// monotonic clock as ticks and never a future timestamp. The adapter must drain each
// ordered evidence batch before issuing its tick; an already emitted alarm cannot be
// retracted retrospectively. Events evaluate deadlines at their owner timestamp, not
// at an overtaking tick's timestamp; tick again after the batch to assess current time.
// Ticks may overtake the queue: evidence retains its owner timestamp, never dequeue
// time. Payload at or before an existing raise, or aged at least the freshness bound
// at policy time, cannot qualify recovery. RETIRE remains valid despite tick delay.
// Generations and attempts increase; only committed replacement sends ENABLE/RETIRE.
// PAYLOAD means accepted intake bytes or an accepted upload write AND flush. Task 5
// must gate RESUME_REPEATS using the existing incident Ack and effective settings.
// WAIT_CLEARED changes presentation only; a RAISE while waiting still delivers its
// independent rejection/network cue, with waiting=true for presentation.
class NtripAlarmTracker(private val direction: TransferDirection) {
    private var source: Long? = null
    private var sourceWatermark: Long? = null
    private var attempt = 0L
    private var attemptLive = false
    private var lastEvidenceTime = Long.MIN_VALUE
    private var policyTime = Long.MIN_VALUE
    private var flowed = false
    private var waiting = false
    private var lossSince = 0L
    private var lastPayload: Long? = null
    private var recoverySince: Long? = null
    private var incident: TransferPhase? = null
    private var raisedAt = Long.MIN_VALUE
    private var repeatGraceSince: Long? = null
    private var independentFailureSince: Long? = null
    private var independentFailureIncident: TransferIncident? = null

    fun accept(event: TransferEvidence, settings: AlarmSettingsSnapshot, continuityLost: Boolean = false): List<TransferChange> {
        if (event.elapsedMs < lastEvidenceTime) return emptyList()
        if (event.kind == TransferEvidenceKind.ENABLE) {
            if (sourceWatermark != null && event.sourceGeneration <= sourceWatermark!!) return emptyList()
            lastEvidenceTime = event.elapsedMs
            policyTime = maxOf(policyTime, event.elapsedMs)
            return enable(event) + if (continuityLost) emptyList() else evaluate(event.elapsedMs, settings)
        }
        if (event.sourceGeneration != source || event.attempt != attempt &&
            !(event.kind == TransferEvidenceKind.RETRY && event.attempt > attempt)) return emptyList()
        if (!attemptLive && event.kind in setOf(TransferEvidenceKind.PAYLOAD,
                TransferEvidenceKind.DISCONNECT, TransferEvidenceKind.REJECTION)) return emptyList()
        lastEvidenceTime = event.elapsedMs
        policyTime = maxOf(policyTime, event.elapsedMs)
        if (continuityLost) noteEvidenceGap()
        return acceptCurrent(event, settings, continuityLost) +
            if (continuityLost) emptyList() else evaluate(event.elapsedMs, settings)
    }

    private fun acceptCurrent(event: TransferEvidence, settings: AlarmSettingsSnapshot, continuityLost: Boolean): List<TransferChange> {
        val now = event.elapsedMs
        return when (event.kind) {
            TransferEvidenceKind.ENABLE -> emptyList()
            TransferEvidenceKind.RETRY -> {
                if (event.attempt > attempt) {
                    attempt = event.attempt
                    attemptLive = true
                    recoverySince = null
                }
                emptyList()
            }
            TransferEvidenceKind.PAYLOAD -> {
                if (waiting || !attemptLive) return emptyList()
                // Compaction guarantees a real receipt, not what happened between its edges.
                val overdue = if (continuityLost) emptyList() else raiseIfDue(now, settings)
                val previous = lastPayload
                if (previous != null && now - previous >= freshnessMs(settings)) recoverySince = null
                flowed = true
                lastPayload = now
                lossSince = now
                independentFailureSince = null
                independentFailureIncident = null
                val active = incident ?: return overdue
                if ((overdue.isEmpty() && now <= raisedAt) || policyTime - now >= freshnessMs(settings)) {
                    recoverySince = null
                    return overdue
                }
                val start = recoverySince
                if (start == null) {
                    recoverySince = now
                    overdue
                } else if (now > start && now - start >= settings.ntripRecoverySeconds * 1_000L) {
                    val change = change(active, TransferChangeKind.RECOVER)
                    incident = null
                    recoverySince = null
                    listOf(change)
                } else emptyList()
            }
            TransferEvidenceKind.DISCONNECT -> {
                attemptLive = false
                recoverySince = null
                if (event.reason == TransferReason.NETWORK_FAILURE && independentFailureSince == null) {
                    independentFailureSince = now
                    independentFailureIncident = event.failureIncident.takeUnless { continuityLost }
                }
                emptyList()
            }
            TransferEvidenceKind.REJECTION -> {
                attemptLive = false
                recoverySince = null
                if (event.reason in definitiveReasons && incident == null) {
                    val phase = phase()
                    incident = phase
                    raisedAt = policyTime
                    listOf(change(phase, TransferChangeKind.RAISE, event.reason, event.failureIncident))
                } else emptyList()
            }
            TransferEvidenceKind.WAIT -> {
                if (event.reason !in waitReasons || waiting) return emptyList()
                waiting = true
                recoverySince = null
                repeatGraceSince = null
                incident?.let { listOf(change(it, TransferChangeKind.PAUSE, event.reason)) } ?: emptyList()
            }
            TransferEvidenceKind.ELIGIBLE -> {
                if (waiting) {
                    waiting = false
                    lossSince = now
                    lastPayload = null
                    recoverySince = null
                    repeatGraceSince = if (incident != null) now else null
                    return incident?.let { listOf(change(it, TransferChangeKind.WAIT_CLEARED)) } ?: emptyList()
                }
                emptyList()
            }
            TransferEvidenceKind.RETIRE -> retire()
        }
    }

    fun tick(nowMs: Long, settings: AlarmSettingsSnapshot): List<TransferChange> {
        if (nowMs < policyTime) return emptyList()
        policyTime = nowMs
        return evaluate(nowMs, settings)
    }

    fun noteEvidenceGap() {
        recoverySince = null
        independentFailureIncident = null
    }

    fun logicalGeneration(): Long? = source

    fun waitForOwnerPrerequisite(nowMs: Long, settings: AlarmSettingsSnapshot): List<TransferChange> {
        val owner = source ?: return emptyList()
        return accept(TransferEvidence(owner, attempt, nowMs, TransferEvidenceKind.WAIT,
            TransferReason.MISSING_PREREQUISITE), settings)
    }

    private fun evaluate(nowMs: Long, settings: AlarmSettingsSnapshot): List<TransferChange> {
        if (source == null) return emptyList()
        val last = lastPayload
        if (last != null && nowMs - last >= freshnessMs(settings)) recoverySince = null
        val active = incident
        if (waiting) {
            return raiseIfDue(nowMs, settings)
        }
        if (active != null) {
            val grace = repeatGraceSince
            val down = last == null || nowMs - last >= delayMs(TransferPhase.ESTABLISHED, settings)
            if (grace != null && down && nowMs - grace >= delayMs(active, settings) &&
                settings.categories.getValue(category(active)).repeat) {
                repeatGraceSince = null
                return listOf(change(active, TransferChangeKind.RESUME_REPEATS))
            }
            return emptyList()
        }
        return raiseIfDue(nowMs, settings)
    }

    private fun raiseIfDue(nowMs: Long, settings: AlarmSettingsSnapshot): List<TransferChange> {
        if (incident != null) return emptyList()
        val phase = phase()
        val independent = independentFailureSince
        val since = if (waiting) independent ?: return emptyList()
            else if (independent == null) lossSince else minOf(lossSince, independent)
        if (nowMs - since >= delayMs(phase, settings)) {
            incident = phase
            raisedAt = policyTime
            // A timer already running from enable/payload is not proof of this
            // failure. A tie can also be an artifact of millisecond rounding.
            val provedFailure = if (independent != null && (waiting || independent < lossSince))
                independentFailureIncident else null
            return listOf(change(phase, TransferChangeKind.RAISE,
                if (independent != null && (waiting || independent <= lossSince)) TransferReason.NETWORK_FAILURE else TransferReason.NONE,
                provedFailure))
        }
        return emptyList()
    }

    private fun enable(event: TransferEvidence): List<TransferChange> {
        if (sourceWatermark != null && event.sourceGeneration <= sourceWatermark!!) return emptyList()
        val changes = if (source != null) retire() else emptyList()
        source = event.sourceGeneration
        sourceWatermark = event.sourceGeneration
        attempt = event.attempt
        attemptLive = true
        flowed = false
        waiting = false
        lossSince = event.elapsedMs
        lastPayload = null
        recoverySince = null
        incident = null
        repeatGraceSince = null
        independentFailureSince = null
        independentFailureIncident = null
        return changes
    }

    private fun retire(): List<TransferChange> {
        val changes = incident?.let { listOf(change(it, TransferChangeKind.RETIRE)) } ?: emptyList()
        source = null
        incident = null
        recoverySince = null
        return changes
    }

    private fun phase() = if (flowed) TransferPhase.ESTABLISHED else TransferPhase.INITIAL
    private fun category(phase: TransferPhase): AlarmCategory = when (direction) {
        TransferDirection.DOWNLOAD -> if (phase == TransferPhase.INITIAL) AlarmCategory.DOWNLOAD_START_FAILED else AlarmCategory.DOWNLOAD_INTERRUPTED
        TransferDirection.UPLOAD -> if (phase == TransferPhase.INITIAL) AlarmCategory.UPLOAD_START_FAILED else AlarmCategory.UPLOAD_INTERRUPTED
    }
    private fun delayMs(phase: TransferPhase, settings: AlarmSettingsSnapshot): Long =
        (settings.categories.getValue(category(phase)).delaySeconds ?: if (phase == TransferPhase.INITIAL) 30 else 15) * 1_000L

    private fun freshnessMs(settings: AlarmSettingsSnapshot): Long =
        // Intake already uses 15s; upload adopts that cap for alarm evidence only.
        minOf(RecordingHealthMonitor.DEFAULT_CORRECTION_STALL_MILLIS, delayMs(TransferPhase.ESTABLISHED, settings))

    private fun change(phase: TransferPhase, kind: TransferChangeKind, reason: TransferReason = TransferReason.NONE,
        failureIncident: TransferIncident? = null) =
        TransferChange(source!!, phase, category(phase), kind, reason, waiting, failureIncident)

    private companion object {
        val definitiveReasons = setOf(TransferReason.AUTHENTICATION, TransferReason.AUTHORIZATION,
            TransferReason.TLS_VALIDATION, TransferReason.NONRETRYABLE_DENIAL)
        val waitReasons = setOf(TransferReason.MISSING_PREREQUISITE, TransferReason.SAFETY_SUSPENSION)
    }
}
