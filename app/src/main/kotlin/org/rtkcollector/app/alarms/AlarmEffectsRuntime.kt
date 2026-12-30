package org.rtkcollector.app.alarms

import android.content.Context
import java.io.Closeable
import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

interface AlarmForegroundHost {
    fun ownsAlarmGeneration(generation: Long): Boolean
    fun ownsAlarmState(state: AlarmDesiredState): Boolean = ownsAlarmGeneration(state.generation)
    fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean): Boolean
    fun alarmDeliveryFailed(lane: String)
    fun alarmDeliveryFailed(lane: String, state: AlarmDesiredState) { alarmDeliveryFailed(lane) }
    fun alarmStartId(): Int = 0
    fun finishAlarmService(generation: Long, startId: Int) {}
    fun ownsAlarmCue(cue: AlarmCue): Boolean = false
    fun beginAlarmCue(ticket: AlarmCueAttempt): Boolean = false
    fun ownsAlarmAttempt(ticket: AlarmCueAttempt): Boolean = false
    fun alarmCueProgress(ticket: AlarmCueAttempt, status: AlarmEffectStatus) {}
    fun endAlarmCue(ticket: AlarmCueAttempt, played: Boolean?, repeatOnFailure: Boolean) {}
    fun managedAlarmFailed(ticket: AlarmCueAttempt) {}
}

interface ManagedAlarmSession {
    fun owns(cue: AlarmCue): Boolean
    fun begin(ticket: AlarmCueAttempt): Boolean
    fun owns(ticket: AlarmCueAttempt): Boolean
    fun progress(ticket: AlarmCueAttempt, status: AlarmEffectStatus)
    /** A null result relinquishes the attempt without reporting a playback completion. */
    fun end(ticket: AlarmCueAttempt, played: Boolean?, repeatOnFailure: Boolean)
    fun fail(ticket: AlarmCueAttempt)
}

interface ManagedAlarmEffect : AlarmEffect {
    fun applyManaged(state: AlarmDesiredState, session: ManagedAlarmSession)
}

/** Process-owned lanes: blocked platform calls cannot accumulate threads on service recreation. */
class AlarmEffectsRuntime(notification: AlarmEffect, audio: AlarmEffect,
    retireNotifications: (Long) -> Unit = {}) : Closeable {
    private data class VisualTicket(val generation: Long, val revision: Long, val settingsRevision: Long)
    private fun AlarmDesiredState.visualTicket() = VisualTicket(generation, revision, settingsRevision)
    private val host = AtomicReference<WeakReference<AlarmForegroundHost>?>(null)
    private val retainedTerminal = AtomicReference<VisualTicket?>()
    private fun admissible(state: AlarmDesiredState): Boolean = host.get()?.get()?.ownsAlarmState(state) == true
    private val dispatcher = AlarmEffectDispatcher(AlarmEffect { state, current ->
        val valid = { current() && (state.isCancelOnly || admissible(state) ||
            host.get()?.get() == null && state.visualTicket() == retainedTerminal.get()) }
        if (valid()) notification.apply(state, valid)
    }, AlarmEffect { state, current ->
        val valid = { current() && admissible(state) }
        val owner = host.get()?.get()?.takeIf { valid() }
        val play = if (owner != null && valid()) runCatching { owner.applyAlarmForeground(state, valid) }
            .onFailure { if (valid()) owner.alarmDeliveryFailed("foreground", state) }.getOrDefault(false) else false
        if (valid()) {
            if (state.managedPlayback && audio is ManagedAlarmEffect) {
                val reference = WeakReference(owner)
                val generation = state.generation
                audio.applyManaged(if (play) state else state.copy(cues = emptyList()), object : ManagedAlarmSession {
                    fun owner() = reference.get()?.takeIf { host.get()?.get() === it && it.ownsAlarmGeneration(generation) }
                    override fun owns(cue: AlarmCue) = owner()?.ownsAlarmCue(cue) == true
                    override fun begin(ticket: AlarmCueAttempt) = owner()?.beginAlarmCue(ticket) == true
                    override fun owns(ticket: AlarmCueAttempt) = owner()?.ownsAlarmAttempt(ticket) == true
                    override fun progress(ticket: AlarmCueAttempt, status: AlarmEffectStatus) {
                        owner()?.alarmCueProgress(ticket, status)
                    }
                    override fun end(ticket: AlarmCueAttempt, played: Boolean?, repeatOnFailure: Boolean) {
                        owner()?.endAlarmCue(ticket, played, repeatOnFailure)
                    }
                    override fun fail(ticket: AlarmCueAttempt) { owner()?.managedAlarmFailed(ticket) }
                })
            } else audio.apply(if (play) state else state.copy(audio = null), valid)
        }
    }, onScopedFailure = { lane, state ->
        host.get()?.get()?.takeIf { it.ownsAlarmGeneration(state.generation) }?.alarmDeliveryFailed(lane, state)
    }, retireNotifications = retireNotifications)
    fun attach(owner: AlarmForegroundHost) { host.set(WeakReference(owner)) }
    fun detach(owner: AlarmForegroundHost) { host.updateAndGet { if (it?.get() === owner) null else it } }
    fun offer(desired: AlarmDesiredState) = dispatcher.offer(desired)
    fun retainTerminalOnExit(owner: AlarmForegroundHost, desired: AlarmDesiredState) {
        // A terminal visual already authorized by the service may outlive its audio shell.
        // Explicit Stop still revokes dispatcher currentness before the notification can post.
        if (desired.managedPlayback && desired.terminalAlertPending && desired.visibleEpisodes.isNotEmpty() &&
            host.get()?.get() === owner && admissible(desired)) {
            val ticket = desired.visualTicket()
            retainedTerminal.updateAndGet { old ->
                if (old == null || ticket.generation > old.generation ||
                    ticket.generation == old.generation && ticket.revision >= old.revision) ticket else old
            }
        }
    }
    fun invalidate(generation: Long) = dispatcher.invalidate(generation)
    fun requestExit(owner: AlarmForegroundHost, generation: Long) {
        val reference = WeakReference(owner)
        val startId = owner.alarmStartId()
        runCatching { exits.execute {
            reference.get()?.takeIf { it.ownsAlarmGeneration(generation) }?.let {
                runCatching { it.finishAlarmService(generation, startId) }
            }
        } }.onFailure { owner.alarmDeliveryFailed("service exit") }
    }
    override fun close() { host.set(null); dispatcher.close() }
    companion object {
        private val exits = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(1),
            java.util.concurrent.ThreadFactory { Thread(it, "rtkcollector-alarm-exit").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardOldestPolicy())
        private var instance: Pair<Context, AlarmEffectsRuntime>? = null
        @Synchronized fun get(context: Context): AlarmEffectsRuntime {
            val app = context.applicationContext
            instance?.takeIf { it.first === app }?.let { return it.second }
            instance?.second?.close()
            val publisher = AlarmNotificationPublisher(app)
            return AlarmEffectsRuntime(publisher, AlarmAudioPlayer.get(app)) { through ->
                runCatching { publisher.cancelRetiredThrough(through) }
                    .onFailure { android.util.Log.w("AlarmEffectsRuntime", "Retired alarm notification cleanup failed.") }
            }
                .also { instance = app to it }
        }
    }
}
