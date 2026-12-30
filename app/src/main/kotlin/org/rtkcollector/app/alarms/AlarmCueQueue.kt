package org.rtkcollector.app.alarms

enum class CuePhase { FIRST_SOUND, WARNING, RECOVERY, REPEAT }

data class AlarmCueId(val episode: AlarmEpisodeId, val phase: CuePhase)

data class AlarmCue(val id: AlarmCueId, val dueAt: Long, val ready: Boolean = true)

/** Audio-lane shell for the hosted test-first checkpoint. */
class AlarmCueQueue {
    @Suppress("UNUSED_PARAMETER")
    fun reconcile(state: AlarmDesiredState) = Unit
    @Suppress("UNUSED_PARAMETER")
    fun next(nowMs: Long): AlarmCueId? = null
    @Suppress("UNUSED_PARAMETER")
    fun claim(id: AlarmCueId): Long? = null
    @Suppress("UNUSED_PARAMETER")
    fun complete(id: AlarmCueId, attempt: Long, played: Boolean): Boolean = false
}
