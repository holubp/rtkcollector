package org.rtkcollector.app.alarms

import android.net.Uri

internal data class ClipRequest(val uri: Uri, val preferBluetooth: Boolean, val builtIn: Boolean, val attempt: Long,
    val readyBy: Long? = null)

enum class AlarmClipState { PREPARING, PLAYING, ENDED, FAILED }
enum class AlarmClipFailure { SOURCE, OUTPUT, SOURCE_TIMEOUT, ROUTE_TIMEOUT, INCOMPLETE, RELEASE }
data class AlarmClipStatus(val state: AlarmClipState, val route: String? = null,
    val warning: String? = null, val failure: AlarmClipFailure? = null, val attempt: Long? = null,
    val nextOnSpeaker: Boolean = false, val usingFallbackRoute: Boolean = false)

interface AlarmClipPlayback {
    fun play()
    fun poll(now: Long): AlarmClipStatus
    fun stop()
}

/** Worker-confined ownership; a failed native release must not accumulate players. */
class AlarmClipOwner {
    private var clip: AlarmClipPlayback? = null
    private var current: (() -> Boolean)? = null
    private var attempt: Long? = null
    private var quarantined = false
    private var startFailed = false
    val hasClip: Boolean get() = clip != null || startFailed
    fun install(factory: () -> AlarmClipPlayback, isCurrent: () -> Boolean, attempt: Long? = null) {
        stop()
        if (!isCurrent()) return
        current = isCurrent
        this.attempt = attempt
        val created = try { factory() } catch (_: Exception) {
            startFailed = true
            return
        }
        clip = created
        if (!isCurrent()) { stop(); return }
        try { created.play() } catch (_: Exception) { startFailed = true }
        if (!isCurrent()) stop()
    }
    fun poll(now: Long): AlarmClipStatus? {
        val isCurrent = current ?: return null
        if (!isCurrent()) { stop(); return null }
        val result = if (startFailed) outputFailure() else try { clip?.poll(now) ?: return null } catch (_: Exception) {
            outputFailure()
        }
        val status = result.copy(attempt = attempt ?: result.attempt)
        if (!isCurrent()) { stop(); return null }
        val terminal = if (status.state == AlarmClipState.ENDED || status.state == AlarmClipState.FAILED) {
            try { stop(); status } catch (_: Exception) {
                AlarmClipStatus(AlarmClipState.FAILED, status.route, "Alarm audio release could not be confirmed.",
                    AlarmClipFailure.RELEASE, status.attempt)
            }
        } else status
        return terminal.takeIf { isCurrent() }
    }

    fun stop() {
        current = null
        startFailed = false
        check(!quarantined) { "Alarm audio release could not be confirmed." }
        try { clip?.stop() } catch (failure: Exception) {
            quarantined = true
            throw failure
        }
        clip = null
        attempt = null
    }

    private fun outputFailure() =
        AlarmClipStatus(AlarmClipState.FAILED, warning = "Alarm audio unavailable.", failure = AlarmClipFailure.OUTPUT)
}
