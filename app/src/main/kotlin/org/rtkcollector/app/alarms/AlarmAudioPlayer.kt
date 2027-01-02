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
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong

/** Readable by the speech cleanup worker even while focus or native playback blocks the player. */
internal class AlarmPlaybackStopFence {
    private val canceledThrough = AtomicLong(-1)
    fun stop(generation: Long) { canceledThrough.updateAndGet { maxOf(it, generation) } }
    fun stamp(): Long = canceledThrough.get()
    fun retired(generation: Long): Boolean = generation <= stamp()
    fun retiredPreview(generation: Long, admittedAt: Long): Boolean {
        val through = stamp()
        return through > admittedAt && generation <= through
    }
}

/** A single replaceable intent; only the process worker can resolve or call the player. */
internal class AlarmPreviewOwner(
    private val nanos: () -> Long = System::nanoTime,
    private val readBluetoothPreference: (Context) -> Boolean = { AlarmSettingsStore(it).read().preferBluetoothAudio },
    private val acquire: (Context) -> (Request, Boolean) -> Boolean,
) : AutoCloseable {
    private data class Admission(val stopEpoch: Long = 0, val latest: Request? = null)

    inner class Scope internal constructor(internal val app: Context) : AutoCloseable {
        private val closed = AtomicBoolean()

        fun submit(category: AlarmCategory, material: AlarmCueMaterial): Request? {
            val stopEpoch = admission.get().stopEpoch
            val item = Request(this, category, material)
            while (true) {
                val old = admission.get()
                if (closed.get() || old.stopEpoch != stopEpoch) return null
                if (admission.compareAndSet(old, old.copy(latest = item))) break
            }
            if (closed.get()) item.retire()
            schedule()
            return item
        }

        override fun close() {
            closed.set(true)
            admission.updateAndGet { if (it.latest?.scope === this) it.copy(latest = null) else it }
        }

        internal fun isOpen() = !closed.get()
    }

    inner class Request internal constructor(internal val scope: Scope, val category: AlarmCategory,
        val material: AlarmCueMaterial) {
        val deadline = SpeechDeadline.start(nanos)
        val dispatched = AtomicBoolean()
        fun isCurrent() = admission.get().latest === this && scope.isOpen()
        fun mayAdmit() = isCurrent() && !deadline.isExpired()
        fun retire() { admission.updateAndGet { if (it.latest === this) it.copy(latest = null) else it } }
    }

    // A confirmed Stop advances the epoch and clears the slot in one operation. An
    // already-started submit cannot retry into the new epoch, even if the slot was empty.
    private val admission = AtomicReference(Admission())
    private val scheduled = AtomicBoolean()
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
        ThreadFactory { Thread(it, "rtkcollector-alarm-preview").apply { isDaemon = true } })

    fun open(app: Context) = Scope(app)

    fun revokeForStop() { admission.updateAndGet { Admission(stopEpoch = it.stopEpoch + 1) } }

    private fun schedule() {
        if (!scheduled.compareAndSet(false, true)) return
        try {
            worker.execute {
                try {
                    admission.get().latest?.takeIf { it.dispatched.compareAndSet(false, true) }?.let { item ->
                        val admitted = item.mayAdmit() && runCatching {
                            val app = item.scope.app
                            val preferBluetooth = readBluetoothPreference(app)
                            if (!item.mayAdmit()) return@runCatching false
                            val submit = acquire(app)
                            item.mayAdmit() && submit(item, preferBluetooth)
                        }.getOrDefault(false)
                        if (!admitted) item.retire()
                    }
                } finally {
                    scheduled.set(false)
                    if (admission.get().latest?.dispatched?.get() == false) schedule()
                }
            }
        } catch (_: RejectedExecutionException) {
            scheduled.set(false)
        }
    }

    override fun close() {
        revokeForStop()
        worker.shutdown()
    }
}

/** Application-scoped playback owner shared by recording and short UI previews. */
class AlarmAudioPlayer private constructor(private val context: Context) : ManagedAlarmEffect {
    private class RoutingPreference(val enabled: Boolean)
    private class Preview(val request: AlarmPreviewOwner.Request, val cue: AlarmCue, val readyBy: Long,
        val generation: Long, val stopStamp: Long, val routingPreference: RoutingPreference)
    private class Preparation(val cue: AlarmCue, val preview: Preview?, val request: Long,
        val receipt: QueuedAlarmSpeech, val session: ManagedAlarmSession?) {
        var result: SpeechResult? = null
    }
    private class CueFlight(val cue: AlarmCue, val ticket: AlarmCueAttempt?, val session: ManagedAlarmSession?,
        val preview: Preview?, var speech: SpeechResult.Ready?, var readyBy: Long?) {
        @Volatile var live = true
        val playbackStarted = AtomicBoolean(false)
        val firstPcmAdmission = AlarmFirstPcmAdmission { ticket == null || session?.mayWriteFirstPcm(ticket) == true }
        var nativeAttempt: Long? = null
        var fallback = false
        var interrupted = false
        var completion: Boolean? = null
        var repeatOnFailure = true
        private var reportedIssues = 0

        fun reportIssue(issue: AlarmPlaybackIssue) {
            val owned = ticket ?: return
            val flag = 1 shl issue.ordinal
            if (reportedIssues and flag != 0) return
            reportedIssues = reportedIssues or flag
            runCatching { session?.playbackIssue(owned, issue) }
        }
    }
    private data class FocusOwner(val generation: Long, val terminal: Boolean)
    private val real = AtomicReference(AlarmAudioRequest(AlarmDesiredState.EMPTY) { false })
    private val preview = AtomicReference<Preview?>(null)
    private val stopFence = AlarmPlaybackStopFence()
    private val suppressed = AtomicReference<AlarmAudioSelection?>(null)
    private val scheduled = AtomicBoolean(false)
    private val bluetoothPreference = AtomicReference(RoutingPreference(false))
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val worker = HandlerThread("rtkcollector-alarm-player").apply { start() }
    private val handler = Handler(worker.looper)
    private val policy = AlarmAudioPolicy()
    private val cueQueue = AlarmCueQueue()
    private val speech by lazy { androidAlarmSpeechRenderer(context) }
    private var preparation: Preparation? = null
    private var cueFlight: CueFlight? = null
    private var focusOwner: Any? = null
    private var managedLoop = false
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    @Volatile var onStatus: ((Long, Long, AlarmEffectStatus, String?) -> Unit)? = null
    @Volatile var statusBrief: String? = null
        private set
    @Volatile var routeBrief: String? = null
        private set
    @Volatile var lastProgressElapsedMillis: Long = SystemClock.elapsedRealtime()
        private set
    val isAlarmActive: Boolean get() = real.get().let { admittedAudio(it) != null || hasLiveCues(it) }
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
    private var lastReport: List<Any?>? = null

    override fun apply(state: AlarmDesiredState, isCurrent: () -> Boolean) {
        if (!isCurrent() || stopFence.retired(state.generation)) return
        real.set(AlarmAudioRequest(state, current = isCurrent))
        if (state.audio != null) preview.get()?.let(::clearPreview)
        startTicks()
    }

    override fun applyManaged(state: AlarmDesiredState, session: ManagedAlarmSession) {
        if (stopFence.retired(state.generation)) return
        real.set(AlarmAudioRequest(state, session) { false })
        if (state.cues.isNotEmpty()) preview.get()?.let(::clearPreview)
        startTicks()
    }

    fun cancel(generation: Long) {
        // Only publish memory fences. Active playback already ticks; the independent speech
        // owner observes this even if that loop is stuck in focus, open or release.
        stopFence.stop(generation)
        real.updateAndGet {
            if (it.desired.generation != generation) it else
                AlarmAudioRequest(it.desired.copy(audio = null, cues = emptyList())) { false }
        }
        preview.get()?.takeIf(::previewRetired)?.let(::clearPreview)
    }
    fun suppress(selection: AlarmAudioSelection) { suppressed.set(selection); startTicks() }
    private fun enqueuePreview(request: AlarmPreviewOwner.Request, preferBluetooth: Boolean): Boolean {
        val stopStamp = stopFence.stamp()
        val generation = real.get().desired.generation
        if (!request.mayAdmit() || isAlarmActive) return false
        val now = SystemClock.elapsedRealtime()
        val id = AlarmEpisodeId(-1, AlarmCauseKey(request.category, "preview", "preview"), System.nanoTime())
        val item = Preview(request, AlarmCue(AlarmCueId(id, CuePhase.FIRST_SOUND), now, material = request.material),
            now + TimeUnit.NANOSECONDS.toMillis(request.deadline.remainingNanos()),
            generation, stopStamp, RoutingPreference(preferBluetooth))
        preview.set(item)
        if (!ownsPreview(item)) { clearPreview(item); return false }
        startTicks()
        return true
    }

    private fun clearPreview(item: Preview) {
        preview.compareAndSet(item, null)
        item.request.retire()
    }

    private fun previewRetired(item: Preview) = stopFence.retiredPreview(item.generation, item.stopStamp)
    private fun ownsPreview(item: Preview) =
        item.request.isCurrent() && preview.get() === item && !previewRetired(item) && !isAlarmActive

    private fun speechRevoked(cue: AlarmCue, item: Preview?): Boolean =
        if (item != null) !item.request.isCurrent() || preview.get() !== item || previewRetired(item)
        else stopFence.retired(cue.id.episode.generation) || !real.get().listsCue(cue, exactMaterial = true)

    private fun routingPreference(item: Preview?) = item?.routingPreference ?: bluetoothPreference.get()

    private fun AlarmAudioRequest.listsCue(cue: AlarmCue, exactMaterial: Boolean = false): Boolean =
        desired.generation == cue.id.episode.generation && desired.cues.any {
            it.id == cue.id && it.dueAt == cue.dueAt && (!exactMaterial || it.material == cue.material)
        }

    private fun ownsCue(cue: AlarmCue, item: Preview?, exactMaterial: Boolean = false): Boolean {
        if (item != null) return ownsPreview(item)
        val request = real.get()
        return request.listsCue(cue, exactMaterial) && !stopFence.retired(request.desired.generation) &&
            request.managed?.owns(cue) == true && !stopFence.retired(request.desired.generation)
    }

    private fun ownsFlight(flight: CueFlight): Boolean = flight.live && ownsFlightIdentity(flight)

    private fun canPlayFlight(flight: CueFlight): Boolean =
        flight.ticket?.let { flight.session?.canPlay(it) == true } ?: true

    private fun ownsFlightIdentity(flight: CueFlight): Boolean {
        flight.preview?.let { return ownsPreview(it) }
        val request = real.get()
        return request.listsCue(flight.cue) && !stopFence.retired(request.desired.generation) &&
            flight.ticket?.let { flight.session?.owns(it) == true } == true && !stopFence.retired(request.desired.generation)
    }

    private fun updateManaged(request: AlarmAudioRequest): Boolean {
        cueQueue.reconcile(request.desired)
        val now = SystemClock.elapsedRealtime()
        val realWork = hasLiveCues(request)
        val item = preview.get()?.let {
            if (!realWork && ownsPreview(it)) it else { clearPreview(it); null }
        }
        val desiredFocus = if (realWork) FocusOwner(request.desired.generation, request.desired.terminalAlertPending) else item
        val preference = routingPreference(item)
        val scopeChanged = desiredFocus != focusOwner
        val routeChanged = preference !== routing
        if (scopeChanged || routeChanged) {
            if (scopeChanged) {
                abandonFocus()
                focus = AlarmFocusState.WAITING
                focusOwner = desiredFocus
            }
            if (routeChanged) {
                routing = preference
                routes.reset()
                if (!preference.enabled) { val old = devices; devices = null; old?.close() }
            }
            cueFlight?.takeIf { it.live && it.nativeAttempt != null }?.let {
                stopClip()
                it.interrupted = true
            }
        }

        cueFlight?.let { flight ->
            if (flight.firstPcmAdmission.rejected.get() && !flight.firstPcmAdmission.submitted.get()) {
                finishManaged(flight, null, repeatOnFailure = false)
            } else if (flight.completion != null) {
                if (ownsFlightIdentity(flight)) settleManaged(flight, flight.completion, flight.repeatOnFailure)
                else if (!stillListed(flight)) settleManaged(flight, null, false)
            } else if (!ownsFlight(flight)) {
                // A settings handoff can temporarily fence the same cue. Stop native work now;
                // if the cue survives, finish the interrupted attempt rather than replaying it.
                if (flight.nativeAttempt != null && stillListed(flight)) {
                    flight.speech?.clip?.close()
                    flight.speech = null
                    if (!flight.interrupted) stopClip()
                    flight.interrupted = true
                } else finishManaged(flight, null)
            }
        }

        updateSpeechPreparation(now, item, realWork)
        if (cueFlight == null) {
            val speechReady = preparation?.takeIf { it.result != null }
            val candidate = if (realWork) cueQueue.nextManagedReady(now, speechReady?.cue, preparation != null) {
                ownsCue(it, null)
            } else item?.cue?.takeIf { it.material !is AlarmCueMaterial.Phrase || speechReady?.preview === item }
            if (candidate != null) {
                val session = request.managed.takeIf { realWork }
                val ticket = if (realWork) cueQueue.claim(candidate.id)?.let {
                    AlarmCueAttempt(candidate.id, candidate.dueAt, it, speechReady?.takeIf { it.cue == candidate }?.request)
                } else null
                if (!realWork || ticket != null && session?.begin(ticket) == true) {
                    val speechResult = if (candidate.material is AlarmCueMaterial.Phrase) {
                        speechReady?.result.also { dropPreparation(keepReady = true) }
                    } else null
                    val ready = speechResult as? SpeechResult.Ready
                    val deadline = ready?.let { if (item == null) it.clip.beginPlayback() else it.deadline }
                    val readyBy = deadline?.let {
                        SystemClock.elapsedRealtime() + TimeUnit.NANOSECONDS.toMillis(it.remainingNanos())
                    } ?: item?.readyBy
                    val flight = CueFlight(candidate, ticket, session, item, ready, readyBy)
                    cueFlight = flight
                    if (candidate.material is AlarmCueMaterial.Phrase && speechResult !is SpeechResult.Ready) {
                        statusBrief = "Offline alarm speech unavailable."
                        finishManaged(flight, false)
                    }
                } else ticket?.let { cueQueue.abandon(it.cue, it.attempt) }
            }
        }
        cueFlight?.takeIf(::ownsFlight)?.let { flight ->
            if (flight.interrupted) finishManaged(flight, false)
            else if (!canPlayFlight(flight)) finishManaged(flight, false.takeIf { flight.nativeAttempt != null })
            else playManaged(flight, preference, now)
        }
        if (focusOwner != null && (pendingManaged() || preview.get() != null)) return true
        abandonFocus()
        focusOwner = null
        policy.decideOwner(null, now, AlarmFocusState.WAITING)
        return false
    }

    private fun pendingManaged(): Boolean = hasLiveCues(real.get())

    private fun updateSpeechPreparation(now: Long, item: Preview?, realWork: Boolean) {
        val candidate = if (realWork) cueQueue.nextPhrase(now) { ownsCue(it, null) }
            else item?.cue?.takeIf { cueFlight == null && it.material is AlarmCueMaterial.Phrase }
        preparation?.let {
            if (!ownsCue(it.cue, it.preview, exactMaterial = true) ||
                it.cue.id.phase == CuePhase.RECOVERY && candidate?.id?.phase == CuePhase.WARNING) dropPreparation()
        }
        if (preparation == null) {
            val phrase = candidate?.material as? AlarmCueMaterial.Phrase
            if (candidate != null && phrase != null) {
                val receipt = if (item != null) QueuedAlarmSpeech(item.request.deadline) else QueuedAlarmSpeech.managed()
                val pending = Preparation(candidate, item, ++attempt, receipt, real.get().managed.takeIf { realWork })
                preparation = pending
                pending.report(AlarmSpeechStage.REQUESTED, now)
                runCatching {
                    speech.prepare(pending.request, phrase.text, phrase.voiceId, phrase.rate, receipt.synthesisDeadline,
                        { ownsCue(candidate, item, exactMaterial = true) }, { speechRevoked(candidate, item) },
                        readyUntil = receipt.readyUntil, done = receipt::deliver)
                }.onFailure { receipt.deliver(SpeechResult.Failed(SpeechFailure.ENGINE)) }
            }
        }
        preparation?.let { pending ->
            if (pending.result == null) {
                val result = pending.receipt.poll()
                pending.result = if (result is SpeechResult.Ready &&
                    (result.clip.isRevoked() || result.clip.isExpired() ||
                        !ownsCue(pending.cue, pending.preview, exactMaterial = true))) {
                    result.clip.close()
                    SpeechResult.Failed(SpeechFailure.TIMEOUT)
                } else result
                when (pending.result) {
                    is SpeechResult.Ready -> pending.report(AlarmSpeechStage.READY, now)
                    is SpeechResult.Failed, is SpeechResult.Unavailable -> pending.report(AlarmSpeechStage.FAILED, now)
                    null -> Unit
                }
                if (pending.result is SpeechResult.Failed) {
                    pending.receipt.close()
                    runCatching { speech.cancel(pending.request) }
                }
            }
        }
    }

    private fun dropPreparation(keepReady: Boolean = false) {
        val pending = preparation ?: return
        preparation = null
        pending.receipt.close()
        if (keepReady && pending.result is SpeechResult.Ready) return
        if (pending.result == null || pending.result is SpeechResult.Ready) {
            pending.report(AlarmSpeechStage.CANCELLED, SystemClock.elapsedRealtime())
        }
        (pending.result as? SpeechResult.Ready)?.clip?.close()
        runCatching { speech.cancel(pending.request) }
    }

    private fun Preparation.report(stage: AlarmSpeechStage, at: Long) {
        runCatching { session?.speechProgress(cue.id, cue.dueAt, request, stage, at) }
    }

    private fun playManaged(flight: CueFlight, preference: RoutingPreference, now: Long) {
        fun admitted() = ownsFlight(flight) && canPlayFlight(flight)
        if (!admitted()) return
        fun current() = admitted() && focus == AlarmFocusState.AVAILABLE &&
            routingPreference(flight.preview) === preference
        fun progress(status: AlarmEffectStatus) { flight.ticket?.let { flight.session?.progress(it, status) } }
        val group = focusOwner ?: return
        fun buildFocusRequest(): AudioFocusRequest {
            val token = Any().also { focusToken = it }
            return AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes).setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener({ change ->
                    if (focusToken === token) {
                        focus = when (change) {
                            AudioManager.AUDIOFOCUS_GAIN -> AlarmFocusState.AVAILABLE
                            AudioManager.AUDIOFOCUS_LOSS -> AlarmFocusState.PERMANENTLY_LOST
                            else -> AlarmFocusState.WAITING
                        }
                        startTicks()
                    }
                }, Handler(Looper.getMainLooper())).build()
        }
        val decision = policy.decideOwner(group, now, focus)
        if (decision.unavailable) {
            statusBrief = "Alarm audio focus unavailable."
            flight.reportIssue(AlarmPlaybackIssue.FOCUS)
            failManaged(flight)
            finishManaged(flight, false)
            return
        }
        if (flight.nativeAttempt == null && flight.readyBy?.let { now >= it } == true) {
            statusBrief = if (flight.preview != null) "Alarm preview was not ready in time."
                else "Alarm audio was not ready in time."
            flight.reportIssue(AlarmPlaybackIssue.CLIP_TIMEOUT)
            finishManaged(flight, false)
            return
        }
        if (decision.requestFocus && admitted()) {
            val result = requestManagedAlarmFocus({
                val focusRequest = request ?: buildFocusRequest().also { request = it }
                manager.requestAudioFocus(focusRequest)
            }) { issue ->
                abandonFocus()
                if (ownsFlightIdentity(flight)) {
                    statusBrief = "Alarm audio focus unavailable."
                    flight.reportIssue(issue)
                    failManaged(flight)
                }
                finishManaged(flight, false)
            } ?: return
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = AlarmFocusState.AVAILABLE
        }
        if (focus != AlarmFocusState.AVAILABLE) {
            progress(AlarmEffectStatus.PENDING)
            if (flight.nativeAttempt != null) finishManaged(flight, false)
            return
        }
        if (!current()) return
        val sound = (flight.cue.material as? AlarmCueMaterial.Pattern)?.sound
        val fallbackPattern = if (sound is AlarmSoundChoice.SystemNotification)
            (AlarmSettingsSnapshot.defaultSound(flight.cue.id.episode.cause.category) as AlarmSoundChoice.BuiltIn).pattern else null
        val fallbackWarning = "Selected sound unavailable; using built-in alarm."
        if (!clips.hasClip) {
            if (flight.nativeAttempt != null) { finishManaged(flight, false); return }
            val speech = flight.speech
            // Focus can have blocked past the lease deadline. FileDataSource opens lazily:
            // unlink cannot invalidate an open descriptor, and a missed open fails closed.
            if (speech != null && (speech.clip.isRevoked() || speech.clip.isExpired())) {
                statusBrief = "Alarm audio was not ready in time."
                flight.reportIssue(AlarmPlaybackIssue.CLIP_TIMEOUT)
                finishManaged(flight, false)
                return
            }
            val custom = (sound as? AlarmSoundChoice.SystemNotification)?.uri?.takeIf(::isAlarmSoundUri)
            if (fallbackPattern != null && custom == null) {
                flight.fallback = true
                flight.reportIssue(AlarmPlaybackIssue.SOUND_FALLBACK)
            }
            val pattern = (sound as? AlarmSoundChoice.BuiltIn)?.pattern ?: fallbackPattern.takeIf { flight.fallback }
            val uri = when {
                speech != null -> Uri.fromFile(speech.clip.file)
                pattern != null -> builtinUri(context, pattern)
                custom != null -> Uri.parse(custom)
                else -> { finishManaged(flight, false); return }
            }
            val clip = ClipRequest(uri, preference.enabled, pattern != null, ++attempt, flight.readyBy)
            flight.nativeAttempt = clip.attempt
            clips.install({
                val audioDevices = if (preference.enabled)
                    devices ?: AlarmAudioDevices(manager, handler).also { devices = it } else null
                Media3AlarmClip(context, handler, clip, audioDevices, routes, ::current, flight.firstPcmAdmission) { startedAt ->
                    val ticket = flight.ticket
                    if (ticket != null && current() && flight.playbackStarted.compareAndSet(false, true)) {
                        flight.session?.started(ticket, startedAt)
                    }
                }
            }, ::current, attempt = clip.attempt)
        }
        val result = clips.poll(SystemClock.elapsedRealtime()) ?: return
        if (!current() || result.attempt != flight.nativeAttempt) return
        routeBrief = result.route
        statusBrief = result.warning ?: fallbackWarning.takeIf { flight.fallback }
            ?: "Saved alarm voice unavailable; using a local voice.".takeIf { flight.speech?.savedVoiceMissing == true }
        if (result.usingFallbackRoute || result.nextOnSpeaker) flight.reportIssue(AlarmPlaybackIssue.ROUTE_FALLBACK)
        when (result.state) {
            AlarmClipState.ENDED -> {
                progress(AlarmEffectStatus.ACTIVE)
                finishManaged(flight, true)
            }
            AlarmClipState.FAILED -> if (fallbackPattern != null && !flight.fallback && alarmMayFallback(result.failure)) {
                flight.fallback = true
                flight.nativeAttempt = null
                if (flight.preview != null) flight.readyBy = SystemClock.elapsedRealtime() + ALARM_PREVIEW_READY_MILLIS
                statusBrief = fallbackWarning
                flight.reportIssue(AlarmPlaybackIssue.SOUND_FALLBACK)
            } else {
                val issue = when (result.failure) {
                    AlarmClipFailure.SOURCE_TIMEOUT, AlarmClipFailure.ROUTE_TIMEOUT -> AlarmPlaybackIssue.CLIP_TIMEOUT
                    else -> AlarmPlaybackIssue.CLIP
                }
                flight.reportIssue(issue)
                finishManaged(flight, false, repeatOnFailure = result.nextOnSpeaker)
            }
            AlarmClipState.PREPARING -> progress(AlarmEffectStatus.PENDING)
            AlarmClipState.PLAYING -> progress(AlarmEffectStatus.ACTIVE)
        }
    }

    private fun finishManaged(flight: CueFlight, result: Boolean?, repeatOnFailure: Boolean = true) {
        val played = result?.takeIf { ownsFlight(flight) }
        flight.live = false
        flight.speech?.clip?.close()
        flight.speech = null
        val released = runCatching { clips.stop() }.isSuccess
        if (released && played != null && flight.ticket != null && !ownsFlightIdentity(flight) && stillListed(flight)) {
            // Release can overlap a settings fence. Keep the outcome, not the player or file.
            flight.completion = played
            flight.repeatOnFailure = repeatOnFailure
            return
        }
        if (!released) {
            statusBrief = "Alarm audio release could not be confirmed."
            flight.reportIssue(AlarmPlaybackIssue.CLIP)
            failManaged(flight)
        }
        settleManaged(flight, played?.let { it && released }, repeatOnFailure && released)
    }

    private fun failManaged(flight: CueFlight) {
        flight.ticket?.let { flight.session?.fail(it) }
    }

    private fun stillListed(flight: CueFlight): Boolean {
        flight.preview?.let { return preview.get() === it }
        val request = real.get()
        return !stopFence.retired(request.desired.generation) && request.listsCue(flight.cue)
    }

    private fun settleManaged(flight: CueFlight, played: Boolean?, repeatOnFailure: Boolean) {
        cueFlight = null
        flight.ticket?.let {
            // Once waiting has begun, cancel as an unsuccessful delivery rather than
            // relinquishing it for a second playback of the same words.
            val result = played ?: false.takeIf { _ -> it.cue.receiverWaiting && flight.playbackStarted.get() }
            if (result == null) cueQueue.abandon(it.cue, it.attempt)
            else cueQueue.complete(it.cue, it.attempt, result)
            flight.session?.end(it, result, repeatOnFailure)
        }
        flight.preview?.let(::clearPreview)
    }

    private fun resetManaged() {
        dropPreparation()
        cueFlight?.let { finishManaged(it, null) }
        abandonFocus()
        focusOwner = null
        focus = AlarmFocusState.WAITING
        policy.decideOwner(null, SystemClock.elapsedRealtime(), focus)
    }
    fun setBluetoothPreference(enabled: Boolean) {
        val previous = bluetoothPreference.getAndUpdate { if (it.enabled == enabled) it else RoutingPreference(enabled) }
        if (previous.enabled != enabled) startTicks()
    }

    private fun admittedAudio(request: AlarmAudioRequest): AlarmAudioSelection? =
        request.takeIf { !stopFence.retired(it.desired.generation) }
            ?.admittedAudio()?.takeIf { it != suppressed.get() }
    private fun wanted(request: AlarmAudioRequest = real.get()): AlarmAudioSelection? = admittedAudio(request)

    private fun hasLiveCues(request: AlarmAudioRequest): Boolean =
        request.desired.managedPlayback && !stopFence.retired(request.desired.generation) &&
            request.managed?.let { session -> request.desired.cues.any(session::owns) } == true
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
        val useManaged = beforeReal.desired.managedPlayback || beforePreview != null && wanted(beforeReal) == null
        if (useManaged || managedLoop) {
            val again = try {
                if (useManaged) {
                    if (!managedLoop) {
                        cleanupFailedAlarmPlayback(::abandonFocus, ::stopClip)
                        selected = null
                        managedLoop = true
                    }
                    updateManaged(beforeReal)
                } else {
                    resetManaged()
                    managedLoop = false
                    wanted() != null
                }
            } catch (_: Exception) {
                statusBrief = "Alarm audio unavailable."
                cueFlight?.takeIf(::ownsFlightIdentity)?.let(::failManaged)
                beforePreview?.let(::clearPreview)
                runCatching { resetManaged() }
                false
            }
            if (again) {
                runCatching { check(handler.postDelayed(::tick, 100)) }.onSuccess { return }
                cueFlight?.takeIf(::ownsFlightIdentity)?.let(::failManaged)
                runCatching { resetManaged() }
            }
            scheduled.set(false)
            if (real.get() !== beforeReal || preview.get() !== beforePreview || bluetoothPreference.get() !== beforeRouting) startTicks()
            return
        }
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
        updateClip(origin, next, now, preference)
    }

    /** Legacy repeat caller. A Media3 clip cannot start the next pattern, even on route changes. */
    private fun updateClip(origin: AlarmAudioReportOrigin, next: AlarmAudioSelection, now: Long,
        preference: RoutingPreference) {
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
            val clip = ClipRequest(uri, preference.enabled, pattern != null, ++attempt)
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
                // Bundled patterns already include the inter-pattern silence.
                nextCycle = SystemClock.elapsedRealtime() +
                    if (!fallback && next.sound is AlarmSoundChoice.SystemNotification) 1_600 else 0
            }
            AlarmClipState.FAILED -> {
                if (alarmMayFallback(state.failure) && !fallback && defaultPattern != null) {
                    fallback = true
                    nextCycle = 0
                    report(origin, AlarmEffectStatus.PENDING, fallbackWarning)
                } else if (state.nextOnSpeaker) {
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
        private val previews = AlarmPreviewOwner { app -> get(app)::enqueuePreview }
        internal fun previewScope(app: Context) = previews.open(app)
        internal fun revokePreviewsForStop() = previews.revokeForStop()
        @Volatile private var instance: AlarmAudioPlayer? = null
        internal fun initialized(): AlarmAudioPlayer? = instance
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
