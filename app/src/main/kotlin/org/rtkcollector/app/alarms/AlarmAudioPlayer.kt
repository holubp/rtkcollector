package org.rtkcollector.app.alarms

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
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
    private data class Preview(val selection: AlarmAudioSelection, val expires: Long)
    private val real = AtomicReference(AlarmAudioRequest(AlarmDesiredState.EMPTY) { false })
    private val preview = AtomicReference<Preview?>(null)
    private val canceledGeneration = AtomicLong(-1)
    private val suppressed = AtomicReference<AlarmAudioSelection?>(null)
    private val scheduled = AtomicBoolean(false)
    private val bluetoothPreference = AtomicBoolean(false)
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
    private var ringtone: Ringtone? = null
    private val routedClip = AlarmClipOwner()
    private var routedClipSettingsRevision: Long? = null
    private var devices: AlarmAudioDevices? = null
    private var routed = false
    private var resolvedUri: Uri? = null
    private var nextCycle = 0L
    private var fallback = false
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
    fun preview(sound: AlarmSoundChoice) {
        if (isAlarmActive) return
        val now = SystemClock.elapsedRealtime()
        preview.set(Preview(AlarmAudioSelection(AlarmEpisodeId(-1,
            AlarmCauseKey(AlarmCategory.POSITION_LOST, "preview", "preview"), System.nanoTime()), sound), now + 3_000))
        startTicks()
    }
    fun stopPreview() { preview.set(null); startTicks() }
    fun setBluetoothPreference(enabled: Boolean) {
        if (bluetoothPreference.getAndSet(enabled) != enabled) startTicks()
    }

    private fun admittedAudio(request: AlarmAudioRequest): AlarmAudioSelection? =
        request.takeIf { it.desired.generation > canceledGeneration.get() }
            ?.admittedAudio()?.takeIf { it != suppressed.get() }
    private fun wanted(now: Long, request: AlarmAudioRequest = real.get()): AlarmAudioSelection? =
        admittedAudio(request) ?: preview.get()?.takeIf { now < it.expires }?.selection
    private fun playbackIsCurrent(origin: AlarmAudioReportOrigin): Boolean {
        val request = real.get()
        val now = SystemClock.elapsedRealtime()
        val next = origin.selection ?: return origin.accepts(request.desired, wanted(now, request))
        return (next != origin.desired.audio || origin.desired.settingsRevision == request.desired.settingsRevision) &&
            next == wanted(now, request)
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
        val origin = AlarmAudioReportOrigin(beforeReal.desired, wanted(SystemClock.elapsedRealtime(), beforeReal))
        try { updatePlayback(origin) } catch (_: Exception) {
            if (playbackIsCurrent(origin)) {
                focus = AlarmFocusState.PERMANENTLY_LOST
                report(origin, AlarmEffectStatus.FAILED, "Alarm audio unavailable. Check sound and Android audio settings.")
            } else {
                runCatching { cleanupFailedAlarmPlayback(::abandonFocus, ::stopRingtone) }
                selected = null
                policy.decide(null, SystemClock.elapsedRealtime(), AlarmFocusState.WAITING)
            }
        }
        val now = SystemClock.elapsedRealtime()
        if (focus == AlarmFocusState.PERMANENTLY_LOST) {
            runCatching { cleanupFailedAlarmPlayback(::abandonFocus, ::stopRingtone) }
        }
        if (wanted(now) != null && focus != AlarmFocusState.PERMANENTLY_LOST) {
            runCatching { check(handler.postDelayed(::tick, 100)) }
                .onFailure {
                    scheduled.set(false)
                    report(origin, AlarmEffectStatus.FAILED, "Audio scheduling unavailable.")
                    runCatching { cleanupFailedAlarmPlayback(::abandonFocus, ::stopRingtone) }
                }
        } else {
            if (wanted(now) == null) {
                runCatching { cleanupFailedAlarmPlayback(::abandonFocus, ::stopRingtone) }
                selected = null
                policy.decide(null, now, AlarmFocusState.WAITING)
                report(origin, AlarmEffectStatus.IDLE, null)
            }
            scheduled.set(false)
            if (real.get() !== beforeReal || preview.get() !== beforePreview || bluetoothPreference.get() != beforeRouting) startTicks()
        }
    }
    private fun updatePlayback(origin: AlarmAudioReportOrigin) {
        val now = SystemClock.elapsedRealtime()
        if (!playbackIsCurrent(origin)) return
        val next = origin.selection
        if (next != selected) {
            cleanupFailedAlarmPlayback(::abandonFocus, ::stopRingtone)
            selected = next; resolvedUri = null; fallback = false; focus = AlarmFocusState.WAITING; nextCycle = 0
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
        if (routed != bluetoothPreference.get()) {
            stopRingtone()
            routed = bluetoothPreference.get()
            resolvedUri = null; fallback = false; nextCycle = 0
        }
        if (next == null) { report(origin, AlarmEffectStatus.IDLE, null); return }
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
        if (!decision.play) { stopRingtone(); report(origin, AlarmEffectStatus.PENDING, "Waiting for Android audio focus."); return }
        if (routed) { updateRoutedPlayback(origin, next, now); return }
        routeBrief = null
        if (ringtone != null && ringtone?.isPlaying == false) {
            ringtone = null
            nextCycle = now + if (next.sound is AlarmSoundChoice.SystemNotification) 1_600 else 0
            if (preview.get()?.selection == next) preview.set(null)
        }
        if (ringtone == null && now >= nextCycle && playbackIsCurrent(origin)) {
            val uri = resolvedUri ?: when (val sound = next.sound) {
                is AlarmSoundChoice.BuiltIn -> builtinUri(context, sound.pattern)
                is AlarmSoundChoice.SystemNotification -> Uri.parse(sound.uri.takeIf(::isAlarmSoundUri)
                    ?: error("Unsupported sound URI"))
            }
            val loaded = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r").use { checkNotNull(it) }
                if (playbackIsCurrent(origin)) RingtoneManager.getRingtone(context, uri) else null
            }.getOrNull()
            if (!playbackIsCurrent(origin)) return
            val player = loaded ?: RingtoneManager.getRingtone(context,
                builtinUri(context, if (next.episodeId.cause.category == AlarmCategory.POSITION_LOST)
                    BuiltInAlarmSound.SINGLE_LOW else BuiltInAlarmSound.TRIPLE_HIGH)).also { fallback = true }
            checkNotNull(player) { "Built-in alarm unavailable" }
            resolvedUri = if (fallback) builtinUri(context, if (next.episodeId.cause.category == AlarmCategory.POSITION_LOST)
                BuiltInAlarmSound.SINGLE_LOW else BuiltInAlarmSound.TRIPLE_HIGH) else uri
            player.audioAttributes = attributes
            if (playbackIsCurrent(origin)) {
                ringtone = player; player.play()
                if (!playbackIsCurrent(origin)) stopRingtone()
            }
        }
        report(origin, AlarmEffectStatus.ACTIVE, if (fallback) "Selected sound unavailable; using built-in alarm." else null)
    }
    private fun updateRoutedPlayback(origin: AlarmAudioReportOrigin, next: AlarmAudioSelection, now: Long) {
        val settingsRevision = origin.desired.settingsRevision.takeIf { next == origin.desired.audio }
        fun current(): Boolean {
            val request = real.get()
            return (settingsRevision == null || request.desired.settingsRevision == settingsRevision) &&
                wanted(SystemClock.elapsedRealtime(), request) == next && bluetoothPreference.get()
        }
        if (!current()) return
        if (routedClip.hasClip && routedClipSettingsRevision != settingsRevision) routedClip.stop()
        if (!routedClip.hasClip) {
            val audioDevices = devices ?: AlarmAudioDevices(manager, handler).also { devices = it }
            val sound = next.sound
            val uri = resolvedUri ?: when (sound) {
                is AlarmSoundChoice.BuiltIn -> builtinUri(context, sound.pattern)
                is AlarmSoundChoice.SystemNotification -> Uri.parse(sound.uri)
            }
            routedClip.install({ Media3AlarmClip(context, handler, uri,
                fallback || sound is AlarmSoundChoice.BuiltIn, audioDevices, ::current) }, ::current)
            routedClipSettingsRevision = settingsRevision
        }
        val state = routedClip.poll(now) ?: return
        if (!current()) return
        if (playbackIsCurrent(origin)) routeBrief = state.route
        if (state.state == AlarmClipState.FAILED) {
            if (!fallback && next.sound is AlarmSoundChoice.SystemNotification) {
                routedClip.stop()
                fallback = true
                resolvedUri = builtinUri(context, if (next.episodeId.cause.category == AlarmCategory.POSITION_LOST)
                    BuiltInAlarmSound.SINGLE_LOW else BuiltInAlarmSound.TRIPLE_HIGH)
                report(origin, AlarmEffectStatus.PENDING, "Selected sound unavailable; using built-in alarm.")
            } else {
                focus = AlarmFocusState.PERMANENTLY_LOST
                report(origin, AlarmEffectStatus.FAILED, state.warning ?: "Alarm audio unavailable.")
            }
            return
        }
        report(origin, if (state.state == AlarmClipState.PLAYING) AlarmEffectStatus.ACTIVE else AlarmEffectStatus.PENDING,
            state.warning ?: if (fallback) "Selected sound unavailable; using built-in alarm." else null)
    }
    private fun stopRingtone() {
        try {
            ringtone?.stop(); ringtone = null
        } finally {
            try {
                routedClip.stop()
                routedClipSettingsRevision = null
            } finally {
                routeBrief = null
                devices?.close(); devices = null
            }
        }
    }
    private fun abandonFocus() {
        focusToken = null
        val abandoned = request
        request = null
        abandoned?.let { runCatching { manager.abandonAudioFocusRequest(it) } }
    }
    private fun reportOrigin() = real.get().let { AlarmAudioReportOrigin(it.desired, wanted(SystemClock.elapsedRealtime(), it)) }
    private fun report(origin: AlarmAudioReportOrigin, status: AlarmEffectStatus, message: String?) {
        val now = SystemClock.elapsedRealtime()
        val request = real.get()
        if (origin.selection == null && origin.desired.audio != null ||
            !origin.accepts(request.desired, wanted(now, request))) return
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
