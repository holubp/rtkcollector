package org.rtkcollector.app.alarms

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class AlarmPlaybackAction { CONTINUE, RETRY_SPEAKER, ENDED, FAILED }

data class AlarmPlaybackAttempt(val deviceId: Int?, val speaker: Boolean)
class AlarmPlaybackAttempts {
    private var active = AlarmPlaybackAttempt(null, false)
    fun prepare(route: AlarmRouteDecision) { active = AlarmPlaybackAttempt(route.deviceId, route.fallback) }
    fun request(route: AlarmRouteDecision) { if (!route.failed) prepare(route) }
    fun confirm(route: AlarmRouteDecision, playing: Boolean) { if (playing && route.confirmed) prepare(route) }
    fun failure(): AlarmPlaybackAttempt = active
}

/** A preference is not permission to send PCM. Hold the same buffer until its track actually routes. */
internal class AlarmFrameGate<T : Any>(private val preferBluetooth: Boolean) {
    private class Target<T>(val track: T, val deviceId: Int)
    private val target = AtomicReference<Target<T>?>(null)

    fun clear() { target.set(null) }
    fun request(track: T, deviceId: Int) { target.set(Target(track, deviceId)) }
    fun canWrite(track: T?, current: () -> Boolean, actualDeviceId: () -> Int?): Boolean {
        if (!current()) return false
        if (!preferBluetooth) return true
        val requested = target.get() ?: return false
        return requested.track === track && actualDeviceId() == requested.deviceId &&
            target.get() === requested && current()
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
    private var preparingSince: Long? = null
    private var terminal: AlarmPlaybackAction? = null
    fun start(now: Long) { startedAt = now; preparingSince = now; terminal = null }
    fun retryOnSpeaker(now: Long) { preparingSince = now }
    fun observe(now: Long, playing: Boolean, ended: Boolean, error: Boolean, speaker: Boolean,
        mayRetry: Boolean = true): AlarmPlaybackAction {
        terminal?.let { return it }
        fun finish(result: AlarmPlaybackAction): AlarmPlaybackAction = result.also { terminal = it }
        fun failure() = if (!speaker && mayRetry) AlarmPlaybackAction.RETRY_SPEAKER
            else finish(AlarmPlaybackAction.FAILED)
        if (ended) return finish(AlarmPlaybackAction.ENDED)
        if (now - (startedAt ?: now.also { startedAt = it }) >= 30_000) return finish(AlarmPlaybackAction.FAILED)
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
