package org.rtkcollector.app.alarms

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import org.rtkcollector.app.R
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong

/** Application-scoped playback owner shared by recording and short UI previews. */
class AlarmAudioPlayer private constructor(private val context: Context) : AlarmEffect {
    private class RoutingPreference(val enabled: Boolean)
    private val real = AtomicReference(AlarmAudioRequest(AlarmDesiredState.EMPTY) { false })
    private val preview = AtomicReference<AlarmPreviewRequest?>(null)
    private val canceledGeneration = AtomicLong(-1)
    private val suppressed = AtomicReference<AlarmAudioSelection?>(null)
    private val scheduled = AtomicBoolean(false)
    private val bluetoothPreference = AtomicReference(RoutingPreference(false))
    private val worker = HandlerThread("rtkcollector-alarm-player").apply { start() }
    private val handler = Handler(worker.looper)
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val policy = AlarmAudioPolicy()
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    @Volatile var onStatus: ((Long, Long, AlarmEffectStatus, String?) -> Unit)? = null
    @Volatile var statusBrief: String? = null
        private set
    @Volatile var routeBrief: String? = null
        private set
    @Volatile var lastProgressElapsedMillis: Long = SystemClock.elapsedRealtime()
        private set
    val isAlarmActive: Boolean get() = admittedAudio(real.get()) != null
    @Volatile private var focus = AlarmFocusState.WAITING
    @Volatile private var selected: AlarmAudioSelection? = null
    private var request: AudioFocusRequest? = null
    @Volatile private var focusToken: Any? = null
    private val clips = AlarmClipOwner()
    private val routes = AlarmRoutingPolicy()
    private var clipSettingsRevision: Long? = null
    private var attempt = 0L
    private var devices: AlarmAudioDevices? = null
    private var routing = bluetoothPreference.get()
    private var nextCycle = 0L
    private var fallback = false
    private var previewFallbackReadyBy: Long? = null
    private var lastReport: List<Any?>? = null

    override fun apply(state: AlarmDesiredState, isCurrent: () -> Boolean) {
        if (!isCurrent() || state.generation <= canceledGeneration.get()) return
        real.set(AlarmAudioRequest(state, isCurrent))
        if (state.audio != null) preview.set(null)
        startTicks()
    }
    fun cancel(generation: Long) {
        canceledGeneration.updateAndGet { maxOf(it, generation) }
        real.updateAndGet {
            if (it.desired.generation != generation) it else AlarmAudioRequest(it.desired.copy(audio = null)) { false }
        }
        preview.set(null); startTicks()
    }
    fun suppress(selection: AlarmAudioSelection) { suppressed.set(selection); startTicks() }
    fun preview(category: AlarmCategory, sound: AlarmSoundChoice) {
        if (isAlarmActive) return
        val now = SystemClock.elapsedRealtime()
        preview.set(AlarmPreviewRequest.create(category, sound, now, System.nanoTime()))
        startTicks()
    }
    fun stopPreview() { preview.set(null); startTicks() }
    fun setBluetoothPreference(enabled: Boolean) {
        val previous = bluetoothPreference.getAndUpdate { if (it.enabled == enabled) it else RoutingPreference(enabled) }
        if (previous.enabled != enabled) startTicks()
    }

    private fun admittedAudio(request: AlarmAudioRequest): AlarmAudioSelection? =
        request.takeIf { it.desired.generation > canceledGeneration.get() }
            ?.admittedAudio()?.takeIf { it != suppressed.get() }
    private fun wanted(request: AlarmAudioRequest = real.get()): AlarmAudioSelection? =
        admittedAudio(request) ?: preview.get()?.selection
    private fun playbackIsCurrent(origin: AlarmAudioReportOrigin): Boolean {
        val request = real.get()
        val next = origin.selection ?: return origin.accepts(request.desired, wanted(request))
        return (next != origin.desired.audio || origin.desired.settingsRevision == request.desired.settingsRevision) &&
            next == wanted(request)
    }
    private fun startTicks() {
        val origin = reportOrigin()
        if (scheduled.compareAndSet(false, true)) runCatching { check(handler.post(::tick)) }
            .onFailure { scheduled.set(false); report(origin, AlarmEffectStatus.FAILED, "Audio worker unavailable.") }
    }
    private fun tick() {
        val beforeReal = real.get()
        val beforePreview = preview.get()
        val beforeRouting = bluetoothPreference.get()
        val origin = AlarmAudioReportOrigin(beforeReal.desired, wanted(beforeReal))
        try { updatePlayback(origin) } catch (_: Exception) {
            if (playbackIsCurrent(origin)) {
                focus = AlarmFocusState.PERMANENTLY_LOST
                report(origin, AlarmEffectStatus.FAILED, "Alarm audio unavailable. Check sound and Android audio settings.")
            } else {
                runCatching { cleanupFailedAlarmPlayback(::abandonFocus, ::stopClip) }
                selected = null
                policy.decide(null, SystemClock.elapsedRealtime(), AlarmFocusState.WAITING)
            }
        }
        val now = SystemClock.elapsedRealtime()
        if (focus == AlarmFocusState.PERMANENTLY_LOST) {
            runCatching { cleanupFailedAlarmPlayback(::abandonFocus, ::stopClip) }
        }
        if (wanted() != null && focus != AlarmFocusState.PERMANENTLY_LOST) {
            runCatching { check(handler.postDelayed(::tick, 100)) }
                .onFailure {
                    scheduled.set(false)
                    report(origin, AlarmEffectStatus.FAILED, "Audio scheduling unavailable.")
                    runCatching { cleanupFailedAlarmPlayback(::abandonFocus, ::stopClip) }
                }
        } else {
            if (wanted() == null) {
                runCatching { cleanupFailedAlarmPlayback(::abandonFocus, ::stopClip) }
                selected = null
                policy.decide(null, now, AlarmFocusState.WAITING)
                report(origin, AlarmEffectStatus.IDLE, null)
            }
            scheduled.set(false)
            if (real.get() !== beforeReal || preview.get() !== beforePreview || bluetoothPreference.get() !== beforeRouting) startTicks()
        }
    }
    private fun updatePlayback(origin: AlarmAudioReportOrigin) {
        val now = SystemClock.elapsedRealtime()
        if (!playbackIsCurrent(origin)) return
        val next = origin.selection
        if (next != selected) {
            cleanupFailedAlarmPlayback(::abandonFocus, ::stopClip)
            selected = next; fallback = false; focus = AlarmFocusState.WAITING; nextCycle = 0
            previewFallbackReadyBy = null
            if (next != null) {
                val identity = next
                val token = Any().also { focusToken = it }
                request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attributes).setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener({ change ->
                        if (selected == identity && focusToken === token) {
                            focus = when (change) {
                                AudioManager.AUDIOFOCUS_GAIN -> AlarmFocusState.AVAILABLE
                                AudioManager.AUDIOFOCUS_LOSS -> AlarmFocusState.PERMANENTLY_LOST
                                else -> AlarmFocusState.WAITING
                            }
                            startTicks()
                        }
                    }, Handler(Looper.getMainLooper())).build()
            }
        }
        val preference = bluetoothPreference.get()
        if (routing !== preference) {
            stopClip()
            routing = preference
            routes.reset()
            if (!preference.enabled) {
                val oldDevices = devices
                devices = null
                oldDevices?.close()
            }
        }
        if (next == null) { report(origin, AlarmEffectStatus.IDLE, null); return }
        val activePreview = preview.get()?.takeIf { it.selection == next }
        val readyBy = activePreview?.let { previewFallbackReadyBy ?: it.readyBy }
        if (!clips.hasClip && readyBy != null && now >= readyBy) {
            focus = AlarmFocusState.PERMANENTLY_LOST
            report(origin, AlarmEffectStatus.FAILED, "Alarm sound was not ready in time.")
            return
        }
        val decision = policy.decide(next, now, focus)
        if (decision.unavailable) {
            focus = AlarmFocusState.PERMANENTLY_LOST
            report(origin, AlarmEffectStatus.FAILED, "Alarm sound could not obtain audio focus. Visual alert remains where enabled.")
            return
        }
        if (decision.requestFocus && playbackIsCurrent(origin)) {
            val result = request?.let(manager::requestAudioFocus)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = AlarmFocusState.AVAILABLE
        }
        if (!decision.play) {
            stopClip()
            report(origin, AlarmEffectStatus.PENDING, "Waiting for Android audio focus.")
            return
        }
        updateClip(origin, next, now, preference, activePreview, readyBy)
    }

    /** Legacy repeat caller. A Media3 clip cannot start the next pattern, even on route changes. */
    private fun updateClip(origin: AlarmAudioReportOrigin, next: AlarmAudioSelection, now: Long,
        preference: RoutingPreference, activePreview: AlarmPreviewRequest?, readyBy: Long?) {
        val settingsRevision = origin.desired.settingsRevision.takeIf { next == origin.desired.audio }
        fun current() = focus == AlarmFocusState.AVAILABLE &&
            bluetoothPreference.get() === preference && playbackIsCurrent(origin)
        if (!current()) return
        if (clips.hasClip && clipSettingsRevision != settingsRevision) stopClip()
        val defaultPattern = alarmCustomSoundFallback(next)
        val fallbackWarning = "Selected sound unavailable; using built-in alarm."
        if (!clips.hasClip) {
            if (now < nextCycle) {
                report(origin, AlarmEffectStatus.ACTIVE, if (fallback) fallbackWarning else null)
                return
            }
            val sound = next.sound
            val customUri = (sound as? AlarmSoundChoice.SystemNotification)?.uri?.takeIf(::isAlarmSoundUri)
            if (defaultPattern != null && customUri == null) fallback = true
            val pattern = (sound as? AlarmSoundChoice.BuiltIn)?.pattern ?: defaultPattern.takeIf { fallback }
            val uri = if (pattern != null) builtinUri(context, pattern) else Uri.parse(checkNotNull(customUri))
            val clip = ClipRequest(uri, preference.enabled, pattern != null, ++attempt, readyBy)
            clips.install({
                val audioDevices = if (preference.enabled)
                    devices ?: AlarmAudioDevices(manager, handler).also { devices = it } else null
                Media3AlarmClip(context, handler, clip, audioDevices, routes, ::current)
            }, ::current, attempt = clip.attempt)
            clipSettingsRevision = settingsRevision
        }
        val state = clips.poll(SystemClock.elapsedRealtime()) ?: return
        if (!current() || state.attempt != attempt) return
        routeBrief = state.route
        when (state.state) {
            AlarmClipState.ENDED -> {
                report(origin, AlarmEffectStatus.ACTIVE, state.warning ?: fallbackWarning.takeIf { fallback })
                if (activePreview != null) {
                    preview.compareAndSet(activePreview, null)
                } else {
                    // Bundled patterns already include the inter-pattern silence.
                    nextCycle = SystemClock.elapsedRealtime() +
                        if (!fallback && next.sound is AlarmSoundChoice.SystemNotification) 1_600 else 0
                }
            }
            AlarmClipState.FAILED -> {
                if (state.failure == AlarmClipFailure.SOURCE && !fallback && defaultPattern != null) {
                    fallback = true
                    nextCycle = 0
                    if (activePreview != null) previewFallbackReadyBy = SystemClock.elapsedRealtime() + ALARM_PREVIEW_READY_MILLIS
                    report(origin, AlarmEffectStatus.PENDING, fallbackWarning)
                } else if (state.nextOnSpeaker && activePreview == null) {
                    nextCycle = 0
                    // FAILED would suppress this selection in the legacy service. The attempt
                    // itself already ended with a typed failure; the next pattern is new work.
                    report(origin, AlarmEffectStatus.PENDING, state.warning)
                } else {
                    focus = AlarmFocusState.PERMANENTLY_LOST
                    report(origin, AlarmEffectStatus.FAILED, state.warning ?: "Alarm audio unavailable.")
                }
            }
            AlarmClipState.PREPARING, AlarmClipState.PLAYING ->
                report(origin, if (state.state == AlarmClipState.PLAYING) AlarmEffectStatus.ACTIVE else AlarmEffectStatus.PENDING,
                    state.warning ?: fallbackWarning.takeIf { fallback })
        }
    }
    private fun stopClip() {
        try {
            clips.stop()
        } finally {
            clipSettingsRevision = null
            routeBrief = null
        }
    }
    private fun abandonFocus() {
        focusToken = null
        val abandoned = request
        request = null
        abandoned?.let { runCatching { manager.abandonAudioFocusRequest(it) } }
    }
    private fun reportOrigin() = real.get().let { AlarmAudioReportOrigin(it.desired, wanted(it)) }
    private fun report(origin: AlarmAudioReportOrigin, status: AlarmEffectStatus, message: String?) {
        val now = SystemClock.elapsedRealtime()
        val request = real.get()
        if (origin.selection == null && origin.desired.audio != null ||
            !origin.accepts(request.desired, wanted(request))) return
        lastProgressElapsedMillis = now
        statusBrief = message
        val report = listOf(origin.desired.generation, origin.desired.revision, origin.selection, status, message)
        if (report != lastReport) {
            lastReport = report
            origin.serviceIdentity()?.let { (generation, revision) ->
                runCatching { onStatus?.invoke(generation, revision, status, message) }
            }
        }
    }
    companion object {
        @Volatile private var instance: AlarmAudioPlayer? = null
        fun get(context: Context): AlarmAudioPlayer = instance ?: synchronized(this) {
            instance ?: AlarmAudioPlayer(context.applicationContext).also { instance = it }
        }
        fun builtinUri(context: Context, sound: BuiltInAlarmSound): Uri = Uri.parse("android.resource://${context.packageName}/" +
            when (sound) {
                BuiltInAlarmSound.SINGLE_LOW -> R.raw.alarm_single_low
                BuiltInAlarmSound.TRIPLE_HIGH -> R.raw.alarm_triple_high
                BuiltInAlarmSound.DOUBLE_LOW -> R.raw.alarm_double_low
                BuiltInAlarmSound.DOUBLE_MEDIUM -> R.raw.alarm_double_medium
            })
    }
}
