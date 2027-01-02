package org.rtkcollector.app.alarms

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.RawResourceDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Local clips have no network transfer to estimate; ExoPlayer forbids its NO_OP sentinel. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object LocalAlarmBandwidthMeter : BandwidthMeter {
    override fun getBitrateEstimate(): Long = 1_000_000
    override fun getTransferListener(): TransferListener? = null
    override fun addEventListener(eventHandler: Handler, eventListener: BandwidthMeter.EventListener) = Unit
    override fun removeEventListener(eventListener: BandwidthMeter.EventListener) = Unit
}

internal fun alarmSpeechDirectory(context: Context): File = File(context.cacheDir, "alarm-speech")

/** The synthesizer retains file ownership and disposes it after stop/terminal delivery. */
internal fun validatedAlarmSpeechFile(directory: File, file: File): File? = runCatching {
    val root = directory.canonicalFile
    val canonical = file.canonicalFile
    val parent = directory.absoluteFile.parentFile?.canonicalFile
    val slot = file.absoluteFile.parentFile
    val ownedSlot = slot?.takeIf { it.name.startsWith("clip-") && it.parentFile?.canonicalFile == root &&
        it.canonicalFile == File(root, it.name) && file.name == "speech.wav" }
    canonical.takeIf { parent != null && root == File(parent, directory.name) &&
        (slot?.canonicalFile == root && it == File(root, file.name) ||
            ownedSlot != null && it == File(ownedSlot.canonicalFile, file.name)) &&
        it.isFile && it.length() in 1L..(4L * 1024 * 1024) }
}.getOrNull()

private val alarmMediaUri: Uri get() = Uri.parse("file:///alarm-clip")

internal class AlarmFirstPcmAdmission(private val mayWrite: () -> Boolean) {
    val rejected = AtomicBoolean(false)
    val submitted = AtomicBoolean(false)

    fun allow(clipSubmitted: Boolean): Boolean {
        if (clipSubmitted || submitted.get()) return true
        if (rejected.get()) return false
        if (runCatching(mayWrite).getOrDefault(false)) return submitted.get() || !rejected.get()
        if (submitted.get()) return true
        rejected.set(true)
        return submitted.get()
    }

    fun markSubmitted() { submitted.set(true) }
}

/** Leave provider paths and raw errors out of Media3's own exception logging as well. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class LocalAlarmSource(private val delegate: DataSource, private val localUri: () -> Uri) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) = Unit
    override fun getUri(): Uri = alarmMediaUri
    override fun open(dataSpec: DataSpec): Long = local { delegate.open(dataSpec.withUri(localUri())) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = local { delegate.read(buffer, offset, length) }
    override fun close() = local { delegate.close() }

    private inline fun <T> local(action: () -> T): T = try {
        action()
    } catch (_: Exception) {
        throw IOException("Local alarm source unavailable.")
    }
}

/** Local sound decoding and per-player routing. Called only on the alarm Looper. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class Media3AlarmClip(context: Context, handler: Handler, private val request: ClipRequest,
    private val devices: AlarmAudioDevices?, private val routes: AlarmRoutingPolicy,
    private val current: () -> Boolean, private val firstPcmAdmission: AlarmFirstPcmAdmission = AlarmFirstPcmAdmission { true },
    private val onPlaybackStarted: (Long) -> Unit = {}) : AlarmClipPlayback {
    constructor(context: Context, handler: Handler, uri: Uri, builtIn: Boolean, devices: AlarmAudioDevices,
        current: () -> Boolean) : this(context, handler, ClipRequest(uri, true, builtIn, 0), devices,
        AlarmRoutingPolicy(), current)

    private data class WriteFailure(val track: AudioTrack?, val route: AlarmTailRoute, val canRetainCursor: Boolean)

    private val alive = AtomicBoolean(true)
    private val track = AtomicReference<AudioTrack?>(null)
    private val gate = AlarmFrameGate<AudioTrack>(request.preferBluetooth)
    private val firstPcmAt = AtomicLong(-1)
    private val tail = AlarmClipTail()
    private val stopFailed = AtomicBoolean(false)
    private val writeFailure = AtomicReference<WriteFailure?>(null)
    private val preferred = AtomicReference<AudioDeviceInfo?>(null)
    private var appliedTrack: AudioTrack? = null
    private var appliedRoute: AlarmTailRoute? = null
    private var started = false
    private var terminal: AlarmClipStatus? = null
    private var lastRoute: AlarmRouteDecision? = null
    private val attempts = AlarmPlaybackAttempts()
    private val progress = AlarmPlaybackProgress()
    private val releaseGuard = AlarmReleaseGuard()
    private val player: ExoPlayer
    private val outputProvider: AudioOutputProvider
    private val source: ProgressiveMediaSource

    init {
        check(!request.preferBluetooth || devices != null)
        val uri = request.uri
        val factory = when (uri.scheme) {
            "android.resource" -> {
                require(isAlarmSoundUri(uri.toString()))
                DataSource.Factory { LocalAlarmSource(RawResourceDataSource(context)) { uri } }
            }
            "content" -> {
                require(!request.builtIn && isAlarmSoundUri(uri.toString()))
                DataSource.Factory { LocalAlarmSource(ContentDataSource(context)) { uri } }
            }
            "file" -> {
                require(!request.builtIn && uri.authority.isNullOrEmpty() && uri.query == null && uri.fragment == null)
                val file = uri.path?.let(::File)
                require(file != null && validatedAlarmSpeechFile(alarmSpeechDirectory(context), file) != null) {
                    "Invalid private alarm clip"
                }
                DataSource.Factory { LocalAlarmSource(FileDataSource()) {
                    Uri.fromFile(checkNotNull(validatedAlarmSpeechFile(alarmSpeechDirectory(context), file)))
                } }
            }
            else -> error("Unsupported alarm source")
        }
        source = ProgressiveMediaSource.Factory(factory).setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
            .createMediaSource(MediaItem.fromUri(alarmMediaUri))
        val provider = object : ForwardingAudioOutputProvider(AudioTrackAudioOutputProvider.Builder(context).build()) {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                val output = try {
                    createCurrentAlarmOutput({ alive.get() && current() }, { super.getAudioOutput(config) },
                        AudioOutput::release, releaseGuard::unconfirmed)
                } catch (failure: Exception) { throw AudioOutputProvider.InitializationException(failure) }
                val native = (output as? AudioTrackAudioOutput)?.audioTrack
                // Choose the initial native route before the track starts, but do not grant writes
                // until the worker has checked the result and the track confirms its actual device.
                if (native != null && alive.get() && current()) preferred.get()?.let {
                    runCatching { native.setPreferredDevice(it) }
                }
                track.set(native)
                return object : AudioOutput by output {
                    private var lastWrittenRoute: AlarmTailRoute? = null
                    override fun play() { if (alive.get() && current()) output.play() }
                    override fun write(buffer: ByteBuffer, size: Int, presentationTimeUs: Long): Boolean {
                        fun writable() = alive.get() && current() && track.get() === native && writeFailure.get() == null &&
                            (firstPcmAt.get() >= 0 || request.readyBy?.let { SystemClock.elapsedRealtime() < it } != false)
                        val route = if (request.preferBluetooth)
                            gate.permit(native, ::writable) { actualDevice(native) } ?: return false
                        else {
                            if (!writable()) return false
                            null
                        }
                        if (!writable() || !firstPcmAdmission.allow(firstPcmAt.get() >= 0) || !writable()) return false
                        val before = buffer.position()
                        var fault: WriteFailure? = null
                        try {
                            return output.write(buffer, size, presentationTimeUs)
                        } catch (failure: Exception) {
                            if (route == null) {
                                if (failure is AudioOutput.WriteException) throw failure
                                throw AudioOutput.WriteException(AudioTrack.ERROR_INVALID_OPERATION, false)
                            }
                            // Keep Media3's current buffer; the worker decides whether the same
                            // AudioTrack can keep draining it or whether this attempt is incomplete.
                            fault = WriteFailure(native, route, failure is AudioOutput.WriteException && !failure.isRecoverable)
                            return false
                        } finally {
                            if (buffer.position() > before) {
                                firstPcmAdmission.markSubmitted()
                                lastWrittenRoute = route
                                if (firstPcmAt.get() < 0) {
                                    val startedAt = SystemClock.elapsedRealtime()
                                    if (firstPcmAt.compareAndSet(-1, startedAt) && alive.get() && current()) {
                                        // Delivery evidence must not wait for the next progress poll.
                                        runCatching { onPlaybackStarted(startedAt) }
                                    }
                                }
                            }
                            fault?.let { writeFailure.compareAndSet(null, it) }
                        }
                    }
                    override fun stop() {
                        lastWrittenRoute?.let { tail.begin(it) { actualDevice(native) } }
                        try { output.stop() } catch (_: RuntimeException) { stopFailed.set(true) }
                    }
                    // Let the clip deadline handle stalls. Media3's stall recovery can discard
                    // the held input buffer, which is not an acceptable route transition.
                    override fun isStalled(): Boolean = false
                    override fun release() {
                        track.compareAndSet(native, null)
                        output.release()
                    }
                }
            }
        }
        outputProvider = provider
        player = ExoPlayer.Builder(context)
            .setLooper(handler.looper)
            .setAudioOutputProvider(provider)
            .setBandwidthMeter(LocalAlarmBandwidthMeter)
            .setUsePlatformDiagnostics(false)
            .setReleaseTimeoutMs(500)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(500, 2_000, 250, 500)
                .setTargetBufferBytes(512 * 1024).setPrioritizeTimeOverSizeThresholds(false).build())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_ALARM)
                .setContentType(C.AUDIO_CONTENT_TYPE_SONIFICATION).build(), false)
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlayerError(failure: PlaybackException) {
                if (failure.errorCode == PlaybackException.ERROR_CODE_TIMEOUT) releaseGuard.timeout()
            }
        })
        player.repeatMode = Player.REPEAT_MODE_OFF
    }

    override fun play() {
        if (started || !alive.get() || !current()) return
        started = true
        val now = SystemClock.elapsedRealtime()
        progress.start(now)
        prepareClip(now)
    }

    private fun prepareClip(now: Long) {
        startCurrentAlarmPlayback(current, { player.setMediaSource(source) }, {
            val route = applyRoute(now)
            if (route.failed) finish(AlarmClipState.FAILED, AlarmClipFailure.OUTPUT)
            !route.failed
        }, player::prepare, player::play)
    }

    override fun poll(now: Long): AlarmClipStatus {
        terminal?.let { return it }
        if (!current() || !alive.get()) return finish(AlarmClipState.ENDED)
        val ended = player.playbackState == Player.STATE_ENDED
        val firstPcm = firstPcmAt.get().takeIf { it >= 0 }
        val queuedTail = tail.drain
        val failedTail = queuedTail?.let {
            tail.failedRoute(if (ended) null else actualDevice(track.get()), devices?.incarnation(it.route.deviceId),
                drained = ended)
        }
        if (failedTail != null || stopFailed.get()) {
            val route = failedTail ?: queuedTail?.route
            return recoverOutput(now, route?.let { AlarmPlaybackAttempt(it.deviceId, it.speaker, it.incarnation) }
                ?: attempts.failure(), submitted = firstPcm != null, retainCursor = false)
        }
        writeFailure.get()?.let { fault ->
            return recoverOutput(now, AlarmPlaybackAttempt(fault.route.deviceId, fault.route.speaker, fault.route.incarnation),
                submitted = firstPcmAt.get() >= 0, retainCursor = fault.canRetainCursor && fault.track != null &&
                    track.get() === fault.track &&
                    runCatching { fault.track.state == AudioTrack.STATE_INITIALIZED }.getOrDefault(false))
        }
        if (ended) {
            // Media3's drained state alone is insufficient if an opted-in output lost its tail.
            return when {
                firstPcm == null -> finish(AlarmClipState.FAILED, AlarmClipFailure.SOURCE)
                request.preferBluetooth && queuedTail == null -> finish(AlarmClipState.FAILED, AlarmClipFailure.INCOMPLETE)
                else -> finish(AlarmClipState.ENDED)
            }
        }
        val error = player.playerError
        if (error != null && error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED &&
            error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED &&
            error.errorCode != PlaybackException.ERROR_CODE_TIMEOUT) {
            return finish(AlarmClipState.FAILED, AlarmClipFailure.SOURCE)
        }
        if (error != null) return recoverOutput(now, attempts.failure(), firstPcm != null, retainCursor = false)
        if (firstPcm == null && request.readyBy?.let { now >= it } == true)
            return finish(AlarmClipState.FAILED, alarmReadinessFailure(track.get() != null))

        val decision = applyRoute(now)
        if (decision.failed) return finish(AlarmClipState.FAILED,
            if (firstPcm == null) AlarmClipFailure.OUTPUT else AlarmClipFailure.INCOMPLETE)
        val playing = firstPcm != null && (queuedTail != null || decision.confirmed && player.isPlaying)
        val attempted = attempts.failure()
        val canRetry = request.preferBluetooth && firstPcm == null && attempted.deviceId != null
        when (progress.observe(now, playing, false, false, attempted.speaker, canRetry, firstPcmAt = firstPcm)) {
            AlarmPlaybackAction.RETRY_SPEAKER ->
                return recoverOutput(now, attempted, firstPcmAt.get() >= 0, retainCursor = true)
            AlarmPlaybackAction.FAILED -> return finish(AlarmClipState.FAILED,
                if (firstPcm != null) AlarmClipFailure.INCOMPLETE
                else alarmReadinessFailure(track.get() != null))
            AlarmPlaybackAction.ENDED -> return finish(AlarmClipState.ENDED)
            AlarmPlaybackAction.CONTINUE -> Unit
        }
        return pendingOrPlaying(playing)
    }

    private fun recoverOutput(now: Long, failed: AlarmPlaybackAttempt, submitted: Boolean,
        retainCursor: Boolean): AlarmClipStatus {
        gate.clear()
        val audioDevices = devices?.takeIf { request.preferBluetooth }
        audioDevices?.recheckAvailability()
        val recovery = if (audioDevices == null) AlarmOutputRecovery.FAIL else
            recoverAlarmOutput(routes, audioDevices.devices, audioDevices.version, now, failed, submitted, retainCursor,
                failed.deviceId?.let(audioDevices::incarnation))
        when (recovery) {
            AlarmOutputRecovery.RESUME_CURSOR -> {
                val heldFault = writeFailure.get()
                val oldOutput = heldFault?.track
                val decision = applyRoute(now, recoveringWrite = true)
                if (decision.failed || oldOutput != null && track.get() !== oldOutput) {
                    if (submitted || firstPcmAt.get() >= 0) return incompleteOnSpeaker(now)
                    // A timed-out output without a held write fault could still have a native
                    // write in flight. Do not start a second copy in that case.
                    return if (heldFault != null) restartUnheardOnSpeaker(now)
                    else finish(AlarmClipState.FAILED, AlarmClipFailure.OUTPUT)
                }
                writeFailure.set(null)
                progress.retryOnSpeaker(now)
            }
            AlarmOutputRecovery.RESTART_UNHEARD -> return restartUnheardOnSpeaker(now)
            AlarmOutputRecovery.INCOMPLETE_NEXT_SPEAKER -> return incompleteOnSpeaker(now)
            AlarmOutputRecovery.FAIL -> return finish(AlarmClipState.FAILED,
                if (submitted) AlarmClipFailure.INCOMPLETE else AlarmClipFailure.OUTPUT)
        }
        return pendingOrPlaying(false)
    }

    private fun restartUnheardOnSpeaker(now: Long): AlarmClipStatus {
        gate.clear()
        if (firstPcmAt.get() >= 0) return incompleteOnSpeaker(now)
        player.stop()
        writeFailure.set(null)
        stopFailed.set(false)
        progress.retryOnSpeaker(now)
        prepareClip(now)
        return terminal ?: pendingOrPlaying(false)
    }

    private fun incompleteOnSpeaker(now: Long): AlarmClipStatus {
        gate.clear()
        val speaker = applyRoute(now, emergency = true)
        return finish(AlarmClipState.FAILED, AlarmClipFailure.INCOMPLETE, nextOnSpeaker = speaker.fallback && !speaker.failed)
    }

    private fun pendingOrPlaying(playing: Boolean) =
        AlarmClipStatus(if (playing) AlarmClipState.PLAYING else AlarmClipState.PREPARING,
            lastRoute?.label?.takeIf { request.preferBluetooth }, lastRoute?.warning, attempt = request.attempt,
            usingFallbackRoute = lastRoute.isReportedFallback())

    private fun finish(state: AlarmClipState, failure: AlarmClipFailure? = null, nextOnSpeaker: Boolean = false): AlarmClipStatus {
        alive.set(false)
        gate.clear()
        val route = lastRoute
        val warning = when (failure) {
            null -> route?.warning
            AlarmClipFailure.INCOMPLETE -> if (nextOnSpeaker) "Alarm sound was incomplete; switching to phone speaker."
                else "Alarm sound was incomplete."
            AlarmClipFailure.SOURCE_TIMEOUT -> "Alarm sound was not ready in time."
            AlarmClipFailure.ROUTE_TIMEOUT -> "Alarm audio output was not ready in time."
            else -> route?.takeIf { it.failed }?.warning ?: "Alarm sound could not be played."
        }
        return AlarmClipStatus(state, route?.label?.takeIf { request.preferBluetooth }, warning,
            failure, request.attempt, nextOnSpeaker, route.isReportedFallback()).also { terminal = it }
    }

    private fun AlarmRouteDecision?.isReportedFallback(): Boolean =
        this != null && fallback && !failed && warning != null

    private fun actualDevice(output: AudioTrack?): Int? = runCatching { output?.routedDevice?.id }.getOrNull()

    private fun applyRoute(now: Long, emergency: Boolean = false, recoveringWrite: Boolean = false): AlarmRouteDecision {
        if (emergency) lastRoute = chooseRoute(now, retiringOutput = true, recoveringWrite = false)
        else tail.beforeDrain { lastRoute = chooseRoute(now, retiringOutput = false, recoveringWrite = recoveringWrite) }
        return checkNotNull(lastRoute)
    }

    private fun chooseRoute(now: Long, retiringOutput: Boolean, recoveringWrite: Boolean): AlarmRouteDecision {
        val audioDevices = devices?.takeIf { request.preferBluetooth }
            ?: return AlarmRouteDecision(null, true, false, false, "System audio")
        val output = track.get()?.takeIf {
            runCatching { it.state == AudioTrack.STATE_INITIALIZED }.getOrDefault(false)
        }
        // During drain Media3 may stop AudioTrack while queued frames still play. Do not start a
        // new confirmation timer on a stopped track.
        val playing = !retiringOutput && runCatching { output?.playState == AudioTrack.PLAYSTATE_PLAYING }.getOrDefault(false)
        val actual = if (playing) actualDevice(output) else null
        val available = audioDevices.devices
        val version = audioDevices.version
        repeat(2) {
            val decision = routes.decide(true, available, actual, now, version, playing)
            val requested = decision.deviceId
            if (requested == null || decision.failed || !current()) {
                gate.clear()
                preferred.set(null)
                return decision
            }
            val device = audioDevices.find(requested)
            val incarnation = audioDevices.incarnation(requested)
            preferred.set(device)
            if (retiringOutput) {
                // A failed/stopped track may refuse any route. Reserve speaker for the next
                // attempt without rejecting it on the evidence of this retired track.
                if (decision.fallback && device != null && output != null)
                    runCatching { output.setPreferredDevice(device) }
                return decision
            }
            if (output == null) {
                gate.clear()
                attempts.prepare(decision, incarnation)
                return decision
            }
            val route = incarnation?.let { AlarmTailRoute(requested, it, decision.fallback) }
            if (route != null && route == appliedRoute && output === appliedTrack) {
                gate.request(output, requested, route.incarnation, route.speaker)
                return decision
            }
            gate.clear()
            if (device != null && route != null && runCatching { output.setPreferredDevice(device) }.getOrDefault(false)) {
                appliedTrack = output
                appliedRoute = route
                attempts.request(decision, route.incarnation)
                gate.request(output, requested, route.incarnation, route.speaker)
                return decision
            }
            if (recoveringWrite && decision.fallback) return decision.copy(failed = true)
            routes.reject(requested)
        }
        return routes.decide(true, available, actual, now, version, playing)
    }

    override fun stop() {
        // Keep ownership on release failure. No second native engine may then be allocated.
        alive.set(false)
        gate.clear()
        preferred.set(null)
        releaseGuard.release({ outputProvider.hasPendingReleases() }) { player.release() }
        track.set(null)
    }
}
