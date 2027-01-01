package org.rtkcollector.app.diagnostics

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal enum class RecoveryStage {
    DISCONNECTED, COMMUNICATION_FAILED, ACCESS_GRANTED, RATE_ATTEMPT, RATE_VERIFIED, RATE_INCONCLUSIVE, COMMANDS_COMPLETE,
    FIRST_RX, FIRST_VALID_STREAM, FIRST_SELECTED_FIX, ALARM_RAISED, ALARM_ACKNOWLEDGED, ALARM_CLEARED,
    PLAYER_STARTED, PLAYER_FINISHED, PLAYER_FAILED, PLAYER_CANCELLED, STOP_CONFIRMED,
}

/** A recording generation and its current interruption, not the USB device or profile ID. */
internal class RecoveryEvidenceOwner {
    class Attempt(val generation: Long, val number: Long) {
        private val stages = AtomicLong()
        fun has(stage: RecoveryStage): Boolean = stages.get() and (1L shl stage.ordinal) != 0L
        fun first(stage: RecoveryStage): Boolean {
            val bit = 1L shl stage.ordinal
            while (true) {
                val old = stages.get()
                if (old and bit != 0L) return false
                if (stages.compareAndSet(old, old or bit)) return true
            }
        }
    }

    private val current = AtomicReference<Attempt?>()
    fun begin(generation: Long) = current.set(Attempt(generation, 0))
    fun current(): Attempt? = current.get()
    fun retryEpisode(): Attempt? {
        while (true) {
            val previous = current.get() ?: return null
            val next = Attempt(previous.generation, previous.number + 1L)
            if (current.compareAndSet(previous, next)) return next
        }
    }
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
