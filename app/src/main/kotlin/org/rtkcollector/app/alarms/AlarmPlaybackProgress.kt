package org.rtkcollector.app.alarms

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class AlarmPlaybackAction { CONTINUE, RETRY_SPEAKER, ENDED, FAILED }

data class AlarmPlaybackAttempt(val deviceId: Int?, val speaker: Boolean, val incarnation: Long? = null)
class AlarmPlaybackAttempts {
    private var active = AlarmPlaybackAttempt(null, false)
    fun prepare(route: AlarmRouteDecision, incarnation: Long? = null) {
        active = AlarmPlaybackAttempt(route.deviceId, route.fallback, incarnation)
    }
    fun request(route: AlarmRouteDecision, incarnation: Long? = null) { if (!route.failed) prepare(route, incarnation) }
    fun confirm(route: AlarmRouteDecision, playing: Boolean) { if (playing && route.confirmed) prepare(route) }
    fun failure(): AlarmPlaybackAttempt = active
}

internal enum class AlarmOutputRecovery { RESUME_CURSOR, RESTART_UNHEARD, INCOMPLETE_NEXT_SPEAKER, FAIL }

/** Rejection belongs to the failing write, not to whichever device is preferred at poll time. */
internal fun recoverAlarmOutput(routes: AlarmRoutingPolicy, outputs: List<AlarmRouteDevice>, version: Long, now: Long,
    failed: AlarmPlaybackAttempt, submitted: Boolean, canRetainCursor: Boolean,
    currentIncarnation: Long? = null): AlarmOutputRecovery {
    val device = failed.deviceId ?: return AlarmOutputRecovery.FAIL
    routes.decide(true, outputs, null, now, version, playing = false)
    val sameConnection = failed.incarnation == null || failed.incarnation == currentIncarnation
    if (sameConnection) routes.reject(device, if (failed.speaker) AlarmRouteKind.SPEAKER else AlarmRouteKind.BLUETOOTH)
    if (sameConnection && failed.speaker || routes.decide(true, outputs, null, now, version, playing = false).failed)
        return AlarmOutputRecovery.FAIL
    return when {
        canRetainCursor -> AlarmOutputRecovery.RESUME_CURSOR
        submitted -> AlarmOutputRecovery.INCOMPLETE_NEXT_SPEAKER
        else -> AlarmOutputRecovery.RESTART_UNHEARD
    }
}

internal data class AlarmTailRoute(val deviceId: Int, val incarnation: Long, val speaker: Boolean = false)

/** Serializes optional native route changes with the transition to a queued tail. */
internal class AlarmClipTail {
    data class Drain(val route: AlarmTailRoute, val confirmedAtStop: Boolean)
    @Volatile var drain: Drain? = null
        private set

    @Synchronized fun begin(route: AlarmTailRoute, actualDeviceId: () -> Int?) {
        if (drain == null) drain = Drain(route, route.deviceId == actualDeviceId())
    }

    @Synchronized fun beforeDrain(change: () -> Unit): Boolean {
        if (drain != null) return false
        change()
        return true
    }

    fun failedRoute(actualDeviceId: Int?, incarnation: Long?, drained: Boolean = false): AlarmTailRoute? = drain?.let {
        it.route.takeIf { route -> !it.confirmedAtStop || !drained && (route.incarnation != incarnation ||
            actualDeviceId != null && actualDeviceId != route.deviceId) }
    }
}

internal fun alarmReadinessFailure(outputCreated: Boolean): AlarmClipFailure =
    if (outputCreated) AlarmClipFailure.ROUTE_TIMEOUT else AlarmClipFailure.SOURCE_TIMEOUT
internal fun alarmMayFallback(failure: AlarmClipFailure?): Boolean =
    failure == AlarmClipFailure.SOURCE || failure == AlarmClipFailure.SOURCE_TIMEOUT

/** A preference is not permission to send PCM. Hold the same buffer until its track actually routes. */
internal class AlarmFrameGate<T : Any>(private val preferBluetooth: Boolean) {
    private class Target<T>(val track: T, val route: AlarmTailRoute)
    private val target = AtomicReference<Target<T>?>(null)

    fun clear() { target.set(null) }
    fun request(track: T, deviceId: Int, incarnation: Long = 0, speaker: Boolean = false) {
        val route = AlarmTailRoute(deviceId, incarnation, speaker)
        target.updateAndGet { if (it != null && it.track === track && it.route == route) it else Target(track, route) }
    }
    fun canWrite(track: T?, current: () -> Boolean, actualDeviceId: () -> Int?): Boolean {
        return if (!preferBluetooth) current() else permit(track, current, actualDeviceId) != null
    }
    fun permit(track: T?, current: () -> Boolean, actualDeviceId: () -> Int?): AlarmTailRoute? {
        if (!current()) return null
        val requested = target.get() ?: return null
        return requested.route.takeIf {
            requested.track === track && actualDeviceId() == it.deviceId && target.get() === requested && current()
        }
    }
}

/** Source first, route next, then preparation/play; recheck cancellation across native calls. */
internal fun startCurrentAlarmPlayback(current: () -> Boolean, source: () -> Unit,
    routeAvailable: () -> Boolean, prepare: () -> Unit, play: () -> Unit) {
    if (!current()) return
    source()
    if (!current() || !routeAvailable() || !current()) return
    prepare()
    if (current()) play()
}

internal fun <T> createCurrentAlarmOutput(current: () -> Boolean, create: () -> T,
    dispose: (T) -> Unit, disposalFailed: () -> Unit): T {
    check(current()) { "Alarm output canceled" }
    val output = create()
    if (!current()) {
        try { dispose(output) } catch (failure: Exception) { disposalFailed(); throw failure }
        error("Alarm output canceled")
    }
    return output
}

/** A clip is finite, including preparation and drain. Repeats belong to its caller. */
class AlarmPlaybackProgress {
    private var startedAt: Long? = null
    private var playbackSince: Long? = null
    private var preparingSince: Long? = null
    private var terminal: AlarmPlaybackAction? = null
    fun start(now: Long) { startedAt = now; playbackSince = null; preparingSince = now; terminal = null }
    fun retryOnSpeaker(now: Long) { preparingSince = now }
    fun observe(now: Long, playing: Boolean, ended: Boolean, error: Boolean, speaker: Boolean,
        mayRetry: Boolean = true, firstPcmAt: Long? = null): AlarmPlaybackAction {
        terminal?.let { return it }
        fun finish(result: AlarmPlaybackAction): AlarmPlaybackAction = result.also { terminal = it }
        fun failure() = if (!speaker && mayRetry) AlarmPlaybackAction.RETRY_SPEAKER
            else finish(AlarmPlaybackAction.FAILED)
        if (ended) return finish(AlarmPlaybackAction.ENDED)
        if (playbackSince == null) playbackSince = firstPcmAt ?: now.takeIf { playing }
        if (now - (playbackSince ?: startedAt ?: now.also { startedAt = it }) >= 30_000)
            return finish(AlarmPlaybackAction.FAILED)
        if (error) return failure()
        if (playing) preparingSince = null
        else if (now - (preparingSince ?: now.also { preparingSince = it }) >= 10_000) return failure()
        return AlarmPlaybackAction.CONTINUE
    }
}

/** Media3 reports release timeout only through its listener, even with null playerError. */
class AlarmReleaseGuard(private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wait: (Long) -> Unit = Thread::sleep) {
    private val releasing = AtomicBoolean(false)
    private val failed = AtomicBoolean(false)
    fun unconfirmed() { failed.set(true) }
    fun timeout() { if (releasing.get()) unconfirmed() }
    fun release(pending: () -> Boolean = { false }, action: () -> Unit) {
        check(!releasing.get() || !failed.get()) { "Alarm player release is unconfirmed" }
        releasing.set(true)
        try {
            action()
            val until = clock() + 500
            while (!failed.get() && pending() && clock() < until) wait(5)
            check(!failed.get() && !pending()) { "Alarm player release timed out" }
        } catch (failure: Exception) {
            unconfirmed()
            throw failure
        }
    }
}
