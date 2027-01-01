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
) {
    val code: String get() = "recovery-" + stage.name.lowercase(java.util.Locale.ROOT).replace('_', '-')
    fun fields(): Map<String, String> = mapOf(
        "ownerId" to generation.toString(),
        "incidentId" to attempt.toString(),
    )

    fun toRecord(): RuntimeDiagnosticRecord = RuntimeDiagnosticRecord(
        timestampMillis = wallMs,
        category = DiagnosticCategory.SERVICE,
        severity = "NOTICE",
        message = code,
        attributes = fields(),
        code = code,
        elapsedRealtimeMillis = elapsedMs,
    )
}

/** Accepts an advisory sink that enqueues, never a writer or a waiting callback. */
internal class RecoveryTimeline(
    private val wallMs: () -> Long,
    private val offer: (RecoveryMilestone) -> Boolean,
) {
    fun mark(stage: RecoveryStage, generation: Long, attempt: Long, elapsedMs: Long): Boolean =
        runCatching { offer(RecoveryMilestone(stage, generation, attempt, wallMs(), elapsedMs)) }.getOrDefault(false)
}
