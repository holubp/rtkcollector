package org.rtkcollector.app.diagnostics

internal enum class RecoveryStage {
    DISCONNECTED, ACCESS_GRANTED, RATE_ATTEMPT, RATE_VERIFIED, RATE_INCONCLUSIVE, COMMANDS_COMPLETE,
    FIRST_RX, FIRST_VALID_STREAM, FIRST_SELECTED_FIX, ALARM_RAISED, ALARM_ACKNOWLEDGED, ALARM_CLEARED,
    PLAYER_STARTED, PLAYER_FINISHED, PLAYER_FAILED, PLAYER_CANCELLED, STOP_CONFIRMED,
}

internal data class RecoveryMilestone(
    val stage: RecoveryStage,
    val generation: Long,
    val attempt: Long,
    val wallMs: Long,
    val elapsedMs: Long,
)

/** RED checkpoint: only the typed milestone boundary is defined. */
@Suppress("UNUSED_PARAMETER")
internal class RecoveryTimeline(wallMs: () -> Long, offer: (RecoveryMilestone) -> Boolean) {
    fun mark(stage: RecoveryStage, generation: Long, attempt: Long, elapsedMs: Long): Boolean = false
}
