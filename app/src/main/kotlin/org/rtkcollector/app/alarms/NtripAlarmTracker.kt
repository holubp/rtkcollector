package org.rtkcollector.app.alarms

import org.rtkcollector.core.capture.RecordingHealthMonitor

enum class TransferDirection { DOWNLOAD, UPLOAD }
enum class TransferPhase { INITIAL, ESTABLISHED }
enum class TransferEvidenceKind { ENABLE, RETRY, PAYLOAD, DISCONNECT, REJECTION, WAIT, ELIGIBLE, RETIRE }
enum class TransferReason {
    NONE, MISSING_PREREQUISITE, SAFETY_SUSPENSION, NETWORK_FAILURE,
    AUTHENTICATION, AUTHORIZATION, TLS_VALIDATION, NONRETRYABLE_DENIAL
}
enum class TransferChangeKind { RAISE, PAUSE, RESUME_REPEATS, RECOVER, RETIRE }

data class TransferEvidence(
    val sourceGeneration: Long,
    val attempt: Long,
    val elapsedMs: Long,
    val kind: TransferEvidenceKind,
    val reason: TransferReason = TransferReason.NONE,
)

data class TransferChange(
    val sourceGeneration: Long,
    val phase: TransferPhase,
    val category: AlarmCategory,
    val kind: TransferChangeKind,
    val reason: TransferReason = TransferReason.NONE,
)

class NtripAlarmTracker(private val direction: TransferDirection) {
    private var source: Long? = null
    private var sourceWatermark: Long? = null
    private var attempt = 0L
    private var attemptLive = false
    private var lastTime = Long.MIN_VALUE
    private var flowed = false
    private var waiting = false
    private var lossSince = 0L
    private var lastPayload: Long? = null
    private var recoverySince: Long? = null
    private var incident: TransferPhase? = null
    private var repeatGraceSince: Long? = null
    private var independentFailureSince: Long? = null

    fun accept(event: TransferEvidence, settings: AlarmSettingsSnapshot): List<TransferChange> {
        if (event.elapsedMs < lastTime) return emptyList()
        if (event.kind == TransferEvidenceKind.ENABLE) return enable(event)
        if (event.sourceGeneration != source || event.attempt != attempt &&
            !(event.kind == TransferEvidenceKind.RETRY && event.attempt > attempt)) return emptyList()
        if (!attemptLive && event.kind in setOf(TransferEvidenceKind.PAYLOAD,
                TransferEvidenceKind.DISCONNECT, TransferEvidenceKind.REJECTION)) return emptyList()
        lastTime = event.elapsedMs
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
                val overdue = if (incident == null && now - lossSince >= delayMs(phase(), settings)) {
                    val phase = phase()
                    incident = phase
                    listOf(change(phase, TransferChangeKind.RAISE))
                } else emptyList()
                val previous = lastPayload
                if (previous != null && now - previous >= freshnessMs(settings)) recoverySince = null
                flowed = true
                lastPayload = now
                lossSince = now
                independentFailureSince = null
                val active = incident ?: return overdue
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
                if (waiting && event.reason == TransferReason.NETWORK_FAILURE && independentFailureSince == null) {
                    independentFailureSince = now
                }
                emptyList()
            }
            TransferEvidenceKind.REJECTION -> {
                attemptLive = false
                recoverySince = null
                if (event.reason in definitiveReasons && incident == null) {
                    val phase = phase()
                    incident = phase
                    listOf(change(phase, TransferChangeKind.RAISE, event.reason))
                } else emptyList()
            }
            TransferEvidenceKind.WAIT -> {
                if (event.reason !in waitReasons || waiting) return emptyList()
                waiting = true
                recoverySince = null
                independentFailureSince = null
                repeatGraceSince = null
                incident?.let { listOf(change(it, TransferChangeKind.PAUSE, event.reason)) } ?: emptyList()
            }
            TransferEvidenceKind.ELIGIBLE -> {
                if (waiting) {
                    waiting = false
                    lossSince = now
                    lastPayload = null
                    recoverySince = null
                    independentFailureSince = null
                    repeatGraceSince = if (incident != null) now else null
                }
                emptyList()
            }
            TransferEvidenceKind.RETIRE -> retire()
        }
    }

    fun tick(nowMs: Long, settings: AlarmSettingsSnapshot): List<TransferChange> {
        if (source == null || nowMs < lastTime) return emptyList()
        lastTime = nowMs
        val last = lastPayload
        if (last != null && nowMs - last >= freshnessMs(settings)) recoverySince = null
        val active = incident
        if (waiting) {
            val failure = independentFailureSince
            if (active == null && failure != null && nowMs - failure >= delayMs(phase(), settings)) {
                val phase = phase()
                incident = phase
                return listOf(change(phase, TransferChangeKind.RAISE, TransferReason.NETWORK_FAILURE))
            }
            return emptyList()
        }
        if (active != null) {
            val grace = repeatGraceSince
            val down = last == null || nowMs - last >= delayMs(TransferPhase.ESTABLISHED, settings)
            if (grace != null && down && nowMs - grace >= delayMs(active, settings)) {
                repeatGraceSince = null
                if (settings.categories.getValue(category(active)).repeat) {
                    return listOf(change(active, TransferChangeKind.RESUME_REPEATS))
                }
            }
            return emptyList()
        }
        val phase = phase()
        if (nowMs - lossSince >= delayMs(phase, settings)) {
            incident = phase
            return listOf(change(phase, TransferChangeKind.RAISE))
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
        lastTime = event.elapsedMs
        flowed = false
        waiting = false
        lossSince = event.elapsedMs
        lastPayload = null
        recoverySince = null
        incident = null
        repeatGraceSince = null
        independentFailureSince = null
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
        minOf(RecordingHealthMonitor.DEFAULT_CORRECTION_STALL_MILLIS, delayMs(TransferPhase.ESTABLISHED, settings))

    private fun change(phase: TransferPhase, kind: TransferChangeKind, reason: TransferReason = TransferReason.NONE) =
        TransferChange(source!!, phase, category(phase), kind, reason)

    private companion object {
        val definitiveReasons = setOf(TransferReason.AUTHENTICATION, TransferReason.AUTHORIZATION,
            TransferReason.TLS_VALIDATION, TransferReason.NONRETRYABLE_DENIAL)
        val waitReasons = setOf(TransferReason.MISSING_PREREQUISITE, TransferReason.SAFETY_SUSPENSION)
    }
}
