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
    fun alarmPrefersBluetooth(): Boolean = false
    fun alarmAudioStatusChanged(generation: Long, revision: Long, status: AlarmEffectStatus, message: String?) {}
    fun alarmStartId(): Int = 0
    fun finishAlarmService(generation: Long, startId: Int) {}
    fun ownsAlarmCue(cue: AlarmCue): Boolean = false
    fun beginAlarmCue(ticket: AlarmCueAttempt): Boolean = false
    fun alarmSpeechProgress(id: AlarmCueId, dueAt: Long, preparation: Long, stage: AlarmSpeechStage, at: Long) {}
    fun ownsAlarmAttempt(ticket: AlarmCueAttempt): Boolean = false
    fun mayWriteFirstPcm(ticket: AlarmCueAttempt): Boolean = ownsAlarmAttempt(ticket)
    fun ownsAlarmSettings(generation: Long, revision: Long): Boolean = ownsAlarmGeneration(generation)
    fun alarmCueProgress(ticket: AlarmCueAttempt, status: AlarmEffectStatus) {}
    /** Called on the audio output thread after the owned player accepts its first PCM. */
    fun alarmCueStarted(ticket: AlarmCueAttempt, startedElapsedMillis: Long) {}
    fun endAlarmCue(ticket: AlarmCueAttempt, played: Boolean?, repeatOnFailure: Boolean) {}
    fun managedAlarmFailed(ticket: AlarmCueAttempt) {}
    fun alarmPlaybackIssue(ticket: AlarmCueAttempt, issue: AlarmPlaybackIssue) {}
}

enum class AlarmPlaybackIssue { FOCUS, CLIP, CLIP_TIMEOUT, SOUND_FALLBACK, ROUTE_FALLBACK }

interface ManagedAlarmSession {
    fun owns(cue: AlarmCue): Boolean
    fun begin(ticket: AlarmCueAttempt): Boolean
    fun owns(ticket: AlarmCueAttempt): Boolean
    /** A superseded request may settle its ticket but may not start native playback. */
    fun canPlay(ticket: AlarmCueAttempt): Boolean = owns(ticket)
    fun mayWriteFirstPcm(ticket: AlarmCueAttempt): Boolean = canPlay(ticket)
    fun progress(ticket: AlarmCueAttempt, status: AlarmEffectStatus)
    fun started(ticket: AlarmCueAttempt, startedElapsedMillis: Long) {}
    fun speechProgress(id: AlarmCueId, dueAt: Long, preparation: Long, stage: AlarmSpeechStage, at: Long) {}
    /** A null result relinquishes the attempt without reporting a playback completion. */
    fun end(ticket: AlarmCueAttempt, played: Boolean?, repeatOnFailure: Boolean)
    fun fail(ticket: AlarmCueAttempt)
    fun playbackIssue(ticket: AlarmCueAttempt, issue: AlarmPlaybackIssue) {}
}

interface ManagedAlarmEffect : AlarmEffect {
    fun applyManaged(state: AlarmDesiredState, session: ManagedAlarmSession)
}

/** Process-owned lanes: blocked platform calls cannot accumulate threads on service recreation. */
class AlarmEffectsRuntime internal constructor(notificationFactory: () -> AlarmEffect, audioFactory: () -> AlarmEffect,
    retireNotifications: (Long) -> Unit = {},
    acknowledgeNotification: (AlarmNotificationAck) -> Unit = {},
    private val existingPlayer: () -> AlarmAudioPlayer? = { null },
    private val revokePreviewAdmission: () -> Unit = { AlarmAudioPlayer.revokePreviewsForStop() }) : Closeable {
    constructor(notification: AlarmEffect, audio: AlarmEffect, retireNotifications: (Long) -> Unit = {}) :
        this({ notification }, { audio }, retireNotifications)

    private val notification = lazy(notificationFactory)
    // A failed player constructor may have allocated a platform worker. Do not retry
    // construction on each offer or service recreation.
    private val audio = lazy { runCatching(audioFactory) }
    // The preview path can have published the singleton without the service acquiring it.
    // This accessor never triggers construction or enters the singleton's initialization lock.
    private fun readyPlayer() = existingPlayer() ?:
        if (audio.isInitialized()) audio.value.getOrNull() as? AlarmAudioPlayer else null
    private data class VisualTicket(val generation: Long, val revision: Long, val settingsRevision: Long)
    private fun AlarmDesiredState.visualTicket() = VisualTicket(generation, revision, settingsRevision)
    private val host = AtomicReference<WeakReference<AlarmForegroundHost>?>(null)
    private val retainedTerminal = AtomicReference<VisualTicket?>()
    private fun admissible(state: AlarmDesiredState): Boolean = host.get()?.get()?.ownsAlarmState(state) == true
    private val dispatcher = AlarmEffectDispatcher(AlarmEffect { state, current ->
        val valid = { current() && (state.isCancelOnly || admissible(state) ||
            host.get()?.get() == null && state.visualTicket() == retainedTerminal.get()) }
        if (valid()) {
            val effect = notification.value
            if (valid()) effect.apply(state, valid)
        }
    }, AlarmEffect { state, current ->
        val valid = { current() && admissible(state) }
        val owner = host.get()?.get()?.takeIf { valid() } ?: return@AlarmEffect
        fun promote() = if (valid()) runCatching { owner.applyAlarmForeground(state, valid) }
            .onFailure { if (valid()) owner.alarmDeliveryFailed("foreground", state) }.getOrDefault(false) else false
        val effect = readyPlayer() ?: when {
            state.audio != null || state.cues.isNotEmpty() -> audio.value.getOrThrow()
            // Cancel an existing effect, but never construct one or rethrow a cached audio
            // failure here: quiet foreground reconciliation is independent of audio.
            audio.isInitialized() -> audio.value.getOrNull()
            else -> null
        }
        if (!valid() || host.get()?.get() !== owner) return@AlarmEffect
        (effect as? AlarmAudioPlayer)?.let { player ->
            player.onStatus = { generation, revision, status, message ->
                host.get()?.get()?.alarmAudioStatusChanged(generation, revision, status, message)
            }
            player.setBluetoothPreference(owner.alarmPrefersBluetooth())
        }
        val play = promote()
        if (effect != null && valid()) {
            if (state.managedPlayback && effect is ManagedAlarmEffect) {
                val reference = WeakReference(owner)
                val generation = state.generation
                val settingsRevision = state.settingsRevision
                effect.applyManaged(if (play) state else state.copy(cues = emptyList()), object : ManagedAlarmSession {
                    fun owner() = reference.get()?.takeIf { host.get()?.get() === it && it.ownsAlarmGeneration(generation) }
                    fun settingsOwner() = owner()?.takeIf { it.ownsAlarmSettings(generation, settingsRevision) }
                    override fun owns(cue: AlarmCue) = settingsOwner()?.ownsAlarmCue(cue) == true
                    override fun begin(ticket: AlarmCueAttempt) = settingsOwner()?.beginAlarmCue(ticket) == true
                    override fun speechProgress(id: AlarmCueId, dueAt: Long, preparation: Long, stage: AlarmSpeechStage, at: Long) {
                        owner()?.alarmSpeechProgress(id, dueAt, preparation, stage, at)
                    }
                    override fun owns(ticket: AlarmCueAttempt) = owner()?.ownsAlarmAttempt(ticket) == true
                    override fun canPlay(ticket: AlarmCueAttempt) = settingsOwner()?.ownsAlarmAttempt(ticket) == true
                    override fun mayWriteFirstPcm(ticket: AlarmCueAttempt) = settingsOwner()?.mayWriteFirstPcm(ticket) == true
                    override fun progress(ticket: AlarmCueAttempt, status: AlarmEffectStatus) {
                        settingsOwner()?.alarmCueProgress(ticket, status)
                    }
                    override fun started(ticket: AlarmCueAttempt, startedElapsedMillis: Long) {
                        settingsOwner()?.takeIf { it.ownsAlarmAttempt(ticket) }
                            ?.alarmCueStarted(ticket, startedElapsedMillis)
                    }
                    override fun end(ticket: AlarmCueAttempt, played: Boolean?, repeatOnFailure: Boolean) {
                        owner()?.endAlarmCue(ticket, played, repeatOnFailure)
                    }
                    override fun fail(ticket: AlarmCueAttempt) { settingsOwner()?.managedAlarmFailed(ticket) }
                    override fun playbackIssue(ticket: AlarmCueAttempt, issue: AlarmPlaybackIssue) {
                        settingsOwner()?.takeIf { it.ownsAlarmAttempt(ticket) }?.alarmPlaybackIssue(ticket, issue)
                    }
                })
            } else effect.apply(if (play) state else state.copy(audio = null), valid)
        }
    }, onScopedFailure = { lane, state ->
        host.get()?.get()?.takeIf { it.ownsAlarmGeneration(state.generation) }?.alarmDeliveryFailed(lane, state)
    }, retireNotifications = retireNotifications, acknowledgeNotification = acknowledgeNotification)
    fun attach(owner: AlarmForegroundHost) { host.set(WeakReference(owner)) }
    fun detach(owner: AlarmForegroundHost) { host.updateAndGet { if (it?.get() === owner) null else it } }
    fun offer(desired: AlarmDesiredState) = dispatcher.offer(desired)
    internal fun acknowledge(ack: AlarmNotificationAck) = dispatcher.acknowledge(ack)
    internal fun revokePreviewsForStop() = revokePreviewAdmission()
    internal fun cancelAudio(generation: Long) { readyPlayer()?.cancel(generation) }
    internal fun suppress(selection: AlarmAudioSelection) { readyPlayer()?.suppress(selection) }
    internal fun lastAudioProgress(): Long? = readyPlayer()?.lastProgressElapsedMillis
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
            val journal = org.rtkcollector.app.diagnostics.NotificationDiagnostics.forApp(app)
            val publisher = lazy { AlarmNotificationPublisher(app, journal) }
            return AlarmEffectsRuntime({ publisher.value }, { AlarmAudioPlayer.get(app) },
                { through -> publisher.value.cancelRetiredThrough(through) },
                { ack -> publisher.value.cancelAcknowledged(ack) },
                existingPlayer = { AlarmAudioPlayer.initialized() }).also { instance = app to it }
        }
    }
}
