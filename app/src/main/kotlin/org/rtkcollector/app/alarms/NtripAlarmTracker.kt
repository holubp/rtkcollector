package org.rtkcollector.app.alarms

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

@Suppress("UNUSED_PARAMETER")
class NtripAlarmTracker(direction: TransferDirection) {
    fun accept(event: TransferEvidence, settings: AlarmSettingsSnapshot): List<TransferChange> = emptyList()
    fun tick(nowMs: Long, settings: AlarmSettingsSnapshot): List<TransferChange> = emptyList()
}
