package org.rtkcollector.app.diagnostics

import org.rtkcollector.app.alarms.CuePhase
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal enum class RecoveryStage {
    DISCONNECTED, COMMUNICATION_FAILED, ACCESS_GRANTED, RATE_ATTEMPT, RATE_VERIFIED, RATE_INCONCLUSIVE, COMMANDS_COMPLETE,
    FIRST_RX, FIRST_VALID_STREAM, FIRST_SELECTED_FIX, ALARM_RAISED, ALARM_ACKNOWLEDGED, ALARM_CLEARED,
    PLAYER_CLAIMED, PLAYER_STARTED, PLAYER_FINISHED, PLAYER_FAILED, PLAYER_CANCELLED, STOP_CONFIRMED,
    SPEECH_QUEUED, SPEECH_REQUESTED, SPEECH_READY, SPEECH_FAILED, SPEECH_CANCELLED,
    PROVISIONAL_RETRY, PROVISIONAL_INITIALIZING, PROVISIONAL_APPLYING_PROFILE, PROVISIONAL_AWAITING_STREAM,
    ;

    val diagnosticLevel: DiagnosticLevel get() = when (this) {
        PROVISIONAL_RETRY -> DiagnosticLevel.VERBOSE
        PROVISIONAL_INITIALIZING, PROVISIONAL_APPLYING_PROFILE, PROVISIONAL_AWAITING_STREAM -> DiagnosticLevel.DEBUG
        else -> DiagnosticLevel.MINIMAL
    }
}

/** A recording generation and its current interruption, not the USB device or profile ID. */
internal class RecoveryEvidenceOwner {
    class Attempt(val generation: Long, val number: Long, val startedAt: Long) {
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

    private val history = AtomicReference(emptyList<Attempt>())
    fun begin(generation: Long) = history.set(listOf(Attempt(generation, 0, Long.MIN_VALUE)))
    fun current(): Attempt? = history.get().firstOrNull()
    fun at(generation: Long, elapsedMs: Long): Attempt? =
        history.get().firstOrNull { it.generation == generation && it.startedAt <= elapsedMs }

    fun retryEpisode(elapsedMs: Long): Attempt? {
        while (true) {
            val old = history.get()
            val previous = old.firstOrNull() ?: return null
            val next = Attempt(previous.generation, previous.number + 1L, maxOf(previous.startedAt, elapsedMs))
            if (history.compareAndSet(old, listOf(next) + old.take(3))) return next
        }
    }
}

internal data class RecoveryMilestone(
    val stage: RecoveryStage,
    val generation: Long,
    val attempt: Long,
    val wallMs: Long,
    val elapsedMs: Long,
    val playbackAttempt: Long? = null,
    val cue: RecoveryCueEvidence? = null,
    val failureCode: DiagnosticCode? = null,
    val reason: DiagnosticCause? = null,
) {
    val code: String get() = failureCode?.wireCode
        ?: "recovery-" + stage.name.lowercase(java.util.Locale.ROOT).replace('_', '-')
    fun fields(): Map<String, String> = buildMap {
        put("ownerId", generation.toString())
        put("incidentId", attempt.toString())
        playbackAttempt?.let { put("playbackAttempt", it.toString()) }
        reason?.let { put("causeCode", it.name) }
        cue?.let {
            put("cuePhase", it.phase.name)
            put("cueDueElapsedMs", it.dueAt.toString())
            put("alarmEpisodeRevision", it.episodeRevision.toString())
            it.preparation?.let { sequence -> put("speechPreparation", sequence.toString()) }
        }
    }

    fun toRecord(): RuntimeDiagnosticRecord = RuntimeDiagnosticRecord(
        timestampMillis = wallMs,
        category = if (stage.diagnosticLevel == DiagnosticLevel.MINIMAL) DiagnosticCategory.SERVICE else DiagnosticCategory.USB,
        severity = when (stage.diagnosticLevel) {
            DiagnosticLevel.MINIMAL -> "NOTICE"
            DiagnosticLevel.VERBOSE -> "WARNING"
            DiagnosticLevel.DEBUG -> "DEBUG"
        },
        message = code,
        attributes = fields(),
        code = code,
        elapsedRealtimeMillis = elapsedMs,
    )
}

internal data class RecoveryCueEvidence(val phase: CuePhase, val dueAt: Long, val episodeRevision: Long, val preparation: Long? = null)

/** Accepts an advisory sink that enqueues, never a writer or a waiting callback. */
internal class RecoveryTimeline(
    private val wallMs: () -> Long,
    private val offer: (RecoveryMilestone) -> Boolean,
) {
    fun mark(stage: RecoveryStage, generation: Long, attempt: Long, elapsedMs: Long,
        playbackAttempt: Long? = null, cue: RecoveryCueEvidence? = null,
        failureCode: DiagnosticCode? = null, reason: DiagnosticCause? = null): Boolean =
        runCatching { offer(RecoveryMilestone(stage, generation, attempt, wallMs(), elapsedMs, playbackAttempt, cue,
            failureCode, reason)) }.getOrDefault(false)
}
