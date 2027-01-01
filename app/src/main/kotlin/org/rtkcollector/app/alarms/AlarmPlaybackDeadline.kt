package org.rtkcollector.app.alarms

import java.util.concurrent.atomic.AtomicReference

/** Independent of Binder/provider/player progress, including focus loss after long playback. */
class AlarmPlaybackDeadline {
    private data class State(val selection: AlarmAudioSelection? = null, val status: AlarmEffectStatus = AlarmEffectStatus.IDLE,
        val until: Long? = null, val expired: Boolean = false)
    private val state = AtomicReference(State())
    val status: AlarmEffectStatus get() = state.get().status
    fun select(selection: AlarmAudioSelection?, now: Long) {
        state.updateAndGet { old -> if (old.selection == selection) old else
            State(selection, if (selection == null) AlarmEffectStatus.IDLE else AlarmEffectStatus.PENDING,
                if (selection == null) null else now + 30_000) }
    }
    fun report(selection: AlarmAudioSelection, status: AlarmEffectStatus, now: Long) {
        state.updateAndGet { old ->
            if (old.selection != selection || old.expired || status == AlarmEffectStatus.IDLE) old else when (status) {
                AlarmEffectStatus.ACTIVE -> old.copy(status = status, until = null)
                AlarmEffectStatus.PENDING -> old.copy(status = status,
                    until = if (old.status == AlarmEffectStatus.PENDING) old.until else now + 30_000)
                AlarmEffectStatus.FAILED, AlarmEffectStatus.BLOCKED -> old.copy(status = AlarmEffectStatus.FAILED, until = null, expired = true)
            }
        }
    }
    fun allowed(selection: AlarmAudioSelection): Boolean = state.get().let { it.selection == selection && !it.expired }
    fun expire(now: Long, lastProgress: Long? = null): AlarmAudioSelection? {
        while (true) {
            val old = state.get()
            val pendingExpired = old.until?.let { now >= it } == true
            val playerStalled = old.status == AlarmEffectStatus.ACTIVE &&
                lastProgress != null && now - lastProgress >= 30_000
            if (old.expired || (!pendingExpired && !playerStalled)) return null
            if (state.compareAndSet(old, old.copy(status = AlarmEffectStatus.FAILED, until = null, expired = true))) return old.selection
        }
    }
}

/** Service-side lease: a stuck effect/player cannot hold the foreground shell open. */
internal class ManagedAlarmDeadline {
    private data class Lease(val generation: Long, val terminal: Boolean, val episodes: Set<AlarmEpisodeId>,
        val work: Boolean, val waitingUntil: Long?, val progressAt: Long, val expired: Boolean,
        val attempt: AlarmCueAttempt? = null)

    private val lease = AtomicReference<Lease?>()

    fun reconcile(state: AlarmDesiredState, now: Long, mayStartTerminal: Boolean) {
        val episodes = state.cues.mapTo(hashSetOf()) { it.id.episode }
        lease.updateAndGet { old ->
            if (old != null && state.generation < old.generation) old
            else if (episodes.isEmpty()) Lease(state.generation, state.terminalAlertPending, emptySet(), false, null, now, false)
            else if (old == null || old.generation != state.generation || old.terminal != state.terminalAlertPending ||
                !old.work || old.expired && episodes.any { it !in old.episodes })
                Lease(state.generation, state.terminalAlertPending, episodes, true, now + LIMIT, now,
                    state.terminalAlertPending && !mayStartTerminal)
            else old.copy(episodes = episodes)
        }
    }

    fun allowed(generation: Long, now: Long): Boolean =
        lease.get()?.let { it.generation == generation && it.work && !it.expired && !it.overdue(now) } == true

    fun begin(ticket: AlarmCueAttempt, now: Long): Boolean {
        while (true) {
            val old = lease.get() ?: return false
            if (ticket.generation != old.generation || !old.work || old.expired || old.overdue(now) ||
                ticket.cue.episode !in old.episodes || old.attempt != null) return false
            if (lease.compareAndSet(old, old.copy(attempt = ticket, progressAt = now))) return true
        }
    }

    fun owns(ticket: AlarmCueAttempt, now: Long): Boolean =
        lease.get()?.let { it.attempt == ticket && !it.expired && !it.overdue(now) } == true

    fun progress(ticket: AlarmCueAttempt, status: AlarmEffectStatus, now: Long) {
        lease.updateAndGet { old ->
            if (old?.attempt != ticket || old.expired || old.overdue(now)) old
            else old.copy(progressAt = now, waitingUntil = when (status) {
                AlarmEffectStatus.ACTIVE -> null
                AlarmEffectStatus.PENDING -> old.waitingUntil ?: now + LIMIT
                else -> old.waitingUntil
            })
        }
    }

    fun release(ticket: AlarmCueAttempt) {
        lease.updateAndGet { if (it?.attempt == ticket) it.copy(attempt = null) else it }
    }

    fun fail(generation: Long) {
        lease.updateAndGet { if (it?.generation == generation) it.copy(expired = true, attempt = null) else it }
    }

    fun fail(ticket: AlarmCueAttempt): Boolean {
        while (true) {
            val old = lease.get() ?: return false
            if (old.attempt != ticket || old.expired) return false
            if (lease.compareAndSet(old, old.copy(expired = true, attempt = null))) return true
        }
    }

    fun expire(generation: Long, now: Long, onExpiredAttempt: (AlarmCueAttempt) -> Unit = {}): Boolean {
        while (true) {
            val old = lease.get() ?: return false
            if (old.generation != generation || !old.work || old.expired || !old.overdue(now)) return false
            if (lease.compareAndSet(old, old.copy(expired = true, attempt = null))) {
                old.attempt?.let(onExpiredAttempt)
                return true
            }
        }
    }

    private fun Lease.overdue(now: Long) = waitingUntil?.let { now >= it } == true || now - progressAt >= LIMIT
    private companion object { const val LIMIT = 30_000L }
}
