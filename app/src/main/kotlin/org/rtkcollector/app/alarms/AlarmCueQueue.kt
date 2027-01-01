package org.rtkcollector.app.alarms

enum class CuePhase { FIRST_SOUND, WARNING, RECOVERY, REPEAT }
enum class AlarmSpeechStage { REQUESTED, READY, FAILED, CANCELLED }

data class AlarmCueId(val episode: AlarmEpisodeId, val phase: CuePhase, val receiverWaiting: Boolean = false)

sealed interface AlarmCueMaterial {
    data class Pattern(val sound: AlarmSoundChoice) : AlarmCueMaterial
    data class Phrase(val text: String, val voiceId: String?, val rate: Float) : AlarmCueMaterial {
        override fun toString() = "Offline alarm phrase"
    }
}

data class AlarmCue(val id: AlarmCueId, val dueAt: Long, val ready: Boolean = true,
    val material: AlarmCueMaterial? = null)

data class AlarmCueAttempt(val cue: AlarmCueId, val dueAt: Long, val attempt: Long, val speechPreparation: Long? = null) {
    val generation get() = cue.episode.generation
}

/** Bounded audio-lane state. Cue identity, not the sound or speech content, owns a delivery. */
class AlarmCueQueue {
    private data class Delivery(val dueAt: Long, val played: Boolean)
    private data class Flight(val cue: AlarmCue, val attempt: Long)

    private var generation = -1L
    private var revision = -1L
    private var attemptSequence = 0L
    private var pending = emptyMap<AlarmCueId, AlarmCue>()
    private val finished = mutableMapOf<AlarmCueId, Delivery>()
    private var flight: Flight? = null
    private var offered: AlarmCueId? = null

    @Synchronized
    fun reconcile(state: AlarmDesiredState) {
        if (state.generation < generation || state.generation == generation && state.revision <= revision) return
        if (state.generation != generation) {
            finished.clear()
            flight = null
        }
        generation = state.generation
        revision = state.revision
        val active = state.activeEpisodes.take(MAX_CAUSES).mapTo(hashSetOf()) { it.id }
        val terminal = state.activeEpisodes.take(MAX_CAUSES).filter { it.terminal }.mapTo(hashSetOf()) { it.id }
        pending = state.cues.asSequence()
            .filter { it.id.episode.generation == generation }
            .filter { !state.terminalAlertPending || it.id.episode in terminal }
            .take(MAX_CUES)
            .associateBy { it.id }
        finished.keys.retainAll { it in pending || it.episode in active }
        flight?.cue?.let { activeCue ->
            if (pending[activeCue.id]?.let { it.ready && it.dueAt == activeCue.dueAt } != true) flight = null
        }
        offered = null
    }

    @Synchronized
    fun next(nowMs: Long): AlarmCueId? = nextReady(nowMs) { true }?.id

    @Synchronized
    internal fun nextReady(nowMs: Long, deliverable: (AlarmCue) -> Boolean): AlarmCue? {
        if (flight != null) return null
        val next = pending.values.asSequence().filter { candidate ->
            candidate.ready && candidate.dueAt <= nowMs && !consumed(candidate) && deliverable(candidate) &&
                (candidate.id.phase != CuePhase.WARNING ||
                    pending[AlarmCueId(candidate.id.episode, CuePhase.FIRST_SOUND)]?.let(::consumed) != false)
        }.minWithOrNull(CUE_ORDER)
        offered = next?.id
        return next
    }

    internal fun nextManagedReady(nowMs: Long, preparedSpeech: AlarmCue?, preparingSpeech: Boolean,
        owns: (AlarmCue) -> Boolean): AlarmCue? = nextReady(nowMs) {
        owns(it) && when (it.material) {
            is AlarmCueMaterial.Phrase -> it == preparedSpeech
            is AlarmCueMaterial.Pattern -> it.id.phase != CuePhase.REPEAT || !preparingSpeech
            null -> false
        }
    }

    @Synchronized
    internal fun nextPhrase(nowMs: Long, eligible: (AlarmCue) -> Boolean): AlarmCue? =
        pending.values.asSequence().filter { it.material is AlarmCueMaterial.Phrase && it.ready &&
            it.dueAt <= nowMs && !consumed(it) && it.id != flight?.cue?.id && eligible(it) }.minWithOrNull(CUE_ORDER)

    @Synchronized
    fun claim(id: AlarmCueId): Long? {
        val cue = pending[id]?.takeIf { it.ready && !consumed(it) } ?: return null
        if (flight != null || offered != id) return null
        offered = null
        return (++attemptSequence).also { flight = Flight(cue, it) }
    }

    @Synchronized
    fun complete(id: AlarmCueId, attempt: Long, played: Boolean): Boolean {
        val running = flight?.takeIf { it.cue.id == id && it.attempt == attempt } ?: return false
        if (id !in pending) return false
        flight = null
        finished[id] = Delivery(running.cue.dueAt, played)
        return true
    }

    @Synchronized
    internal fun abandon(id: AlarmCueId, attempt: Long) {
        if (owns(id, attempt)) flight = null
    }

    @Synchronized
    fun wasPlayed(id: AlarmCueId): Boolean = finished[id]?.played == true

    @Synchronized
    fun owns(id: AlarmCueId, attempt: Long): Boolean =
        flight?.let { it.cue.id == id && it.attempt == attempt } == true

    private fun consumed(cue: AlarmCue): Boolean = finished[cue.id]?.let {
        cue.id.phase != CuePhase.REPEAT || cue.dueAt <= it.dueAt
    } == true

    private companion object {
        const val MAX_CAUSES = 32
        const val MAX_CUES = MAX_CAUSES * 4
        val CUE_ORDER = compareBy<AlarmCue>(
            { when (it.id.phase) {
                CuePhase.FIRST_SOUND, CuePhase.WARNING -> 0
                CuePhase.RECOVERY -> 1
                CuePhase.REPEAT -> 2
            } },
            { -it.id.episode.cause.category.priority },
            { it.dueAt },
            { it.id.episode.revision },
        )
    }
}
