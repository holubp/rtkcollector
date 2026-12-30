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
    canonical.takeIf { parent != null && root == File(parent, directory.name) &&
        file.absoluteFile.parentFile?.canonicalFile == root && it == File(root, file.name) &&
        it.isFile && it.length() in 1L..(4L * 1024 * 1024) }
}.getOrNull()

private val alarmMediaUri: Uri get() = Uri.parse("file:///alarm-clip")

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
    private val current: () -> Boolean) : AlarmClipPlayback {
    constructor(context: Context, handler: Handler, uri: Uri, builtIn: Boolean, devices: AlarmAudioDevices,
        current: () -> Boolean) : this(context, handler, ClipRequest(uri, true, builtIn, 0), devices,
        AlarmRoutingPolicy(), current)

    private val alive = AtomicBoolean(true)
    private val track = AtomicReference<AudioTrack?>(null)
    private val gate = AlarmFrameGate<AudioTrack>(request.preferBluetooth)
    private val submitted = AtomicBoolean(false)
    private val preferred = AtomicReference<AudioDeviceInfo?>(null)
    private var appliedTrack: AudioTrack? = null
    private var appliedDevice: Int? = null
    private var retriedSpeaker = false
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
                    override fun play() { if (alive.get() && current()) output.play() }
                    override fun write(buffer: ByteBuffer, size: Int, presentationTimeUs: Long): Boolean {
                        if (!gate.canWrite(native, { alive.get() && current() && track.get() === native }) {
                            runCatching { native?.routedDevice?.id }.getOrNull()
                        }) return false
                        val before = buffer.position()
                        try {
                            return output.write(buffer, size, presentationTimeUs)
                        } finally {
                            if (buffer.position() > before) submitted.set(true)
                        }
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
        startCurrentAlarmPlayback(current, { player.setMediaSource(source) }, {
            val route = applyRoute(now).also { lastRoute = it }
            if (route.failed) finish(AlarmClipState.FAILED, AlarmClipFailure.OUTPUT)
            !route.failed
        }, player::prepare, player::play)
    }

    override fun poll(now: Long): AlarmClipStatus {
        terminal?.let { return it }
        if (!current() || !alive.get()) return finish(AlarmClipState.ENDED)
        // Media3 reaches ENDED only after renderer drain. A later device change cannot revive it.
        if (player.playbackState == Player.STATE_ENDED &&
            progress.observe(now, playing = false, ended = true, error = false, speaker = false) == AlarmPlaybackAction.ENDED) {
            return if (submitted.get()) finish(AlarmClipState.ENDED)
                else finish(AlarmClipState.FAILED, AlarmClipFailure.SOURCE)
        }
        val error = player.playerError
        if (error != null && error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED &&
            error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED &&
            error.errorCode != PlaybackException.ERROR_CODE_TIMEOUT) {
            return finish(AlarmClipState.FAILED, AlarmClipFailure.SOURCE)
        }
        var decision = if (error == null) applyRoute(now).also { lastRoute = it } else lastRoute
        val failedAttempt = attempts.failure()
        if (decision?.failed == true) return finish(AlarmClipState.FAILED, AlarmClipFailure.OUTPUT)
        val playing = decision?.confirmed == true && submitted.get() && player.isPlaying
        val canRetry = request.preferBluetooth && !retriedSpeaker && !submitted.get() && failedAttempt.deviceId != null
        when (progress.observe(now, playing, false, error != null, failedAttempt.speaker, canRetry)) {
            AlarmPlaybackAction.RETRY_SPEAKER -> {
                retriedSpeaker = true
                failedAttempt.deviceId?.let { routes.reject(it, AlarmRouteKind.BLUETOOTH) }
                progress.retryOnSpeaker(now)
                gate.clear()
                startCurrentAlarmPlayback({ current() && !submitted.get() }, {}, {
                    val route = applyRoute(now)
                    lastRoute = route
                    decision = route
                    !route.failed
                }, { if (error != null) player.prepare() }, { if (error != null) player.play() })
                if (decision?.failed == true) return finish(AlarmClipState.FAILED, AlarmClipFailure.OUTPUT)
            }
            AlarmPlaybackAction.FAILED -> return finish(AlarmClipState.FAILED,
                if (error == null && track.get() == null && !submitted.get()) AlarmClipFailure.SOURCE
                else AlarmClipFailure.OUTPUT)
            AlarmPlaybackAction.ENDED -> return finish(AlarmClipState.ENDED)
            AlarmPlaybackAction.CONTINUE -> Unit
        }
        return AlarmClipStatus(if (playing) AlarmClipState.PLAYING else AlarmClipState.PREPARING,
            decision?.label?.takeIf { request.preferBluetooth }, decision?.warning, attempt = request.attempt)
    }

    private fun finish(state: AlarmClipState, failure: AlarmClipFailure? = null): AlarmClipStatus {
        alive.set(false)
        gate.clear()
        val route = lastRoute
        val warning = if (failure == null) route?.warning else
            route?.takeIf { it.failed }?.warning ?: "Alarm sound could not be played."
        return AlarmClipStatus(state, route?.label?.takeIf { request.preferBluetooth }, warning,
            failure, request.attempt).also { terminal = it }
    }

    private fun applyRoute(now: Long): AlarmRouteDecision {
        val audioDevices = devices?.takeIf { request.preferBluetooth }
            ?: return AlarmRouteDecision(null, true, false, false, "System audio")
        val output = track.get()?.takeIf {
            runCatching { it.state == AudioTrack.STATE_INITIALIZED }.getOrDefault(false)
        }
        // During drain Media3 may stop AudioTrack while queued frames still play. Do not start a
        // new confirmation timer on a stopped track.
        val playing = runCatching { output?.playState == AudioTrack.PLAYSTATE_PLAYING }.getOrDefault(false)
        val actual = if (playing) runCatching { output?.routedDevice?.id }.getOrNull() else null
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
            preferred.set(device)
            if (output == null) {
                gate.clear()
                attempts.prepare(decision)
                return decision
            }
            if (requested == appliedDevice && output === appliedTrack) return decision
            gate.clear()
            if (device != null && runCatching { output.setPreferredDevice(device) }.getOrDefault(false)) {
                appliedTrack = output
                appliedDevice = requested
                attempts.request(decision)
                gate.request(output, requested)
                return decision
            }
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
