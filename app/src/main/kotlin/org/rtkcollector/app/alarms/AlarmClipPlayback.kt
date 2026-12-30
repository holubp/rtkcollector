package org.rtkcollector.app.alarms

import android.net.Uri

internal data class ClipRequest(val uri: Uri, val preferBluetooth: Boolean, val builtIn: Boolean, val attempt: Long)

enum class AlarmClipState { PREPARING, PLAYING, ENDED, FAILED }
enum class AlarmClipFailure { SOURCE, OUTPUT }
data class AlarmClipStatus(val state: AlarmClipState, val route: String? = null,
    val warning: String? = null, val failure: AlarmClipFailure? = null, val attempt: Long? = null)

interface AlarmClipPlayback {
    fun play()
    fun poll(now: Long): AlarmClipStatus
    fun stop()
}

/** Worker-confined ownership; a failed native release must not accumulate players. */
class AlarmClipOwner {
    private var clip: AlarmClipPlayback? = null
    private var current: (() -> Boolean)? = null
    val hasClip: Boolean get() = clip != null
    fun install(factory: () -> AlarmClipPlayback, isCurrent: () -> Boolean) {
        stop()
        if (!isCurrent()) return
        val created = factory()
        clip = created
        current = isCurrent
        if (!isCurrent()) { stop(); return }
        created.play()
        if (!isCurrent()) stop()
    }
    fun poll(now: Long): AlarmClipStatus? {
        val owned = clip ?: return null
        val isCurrent = current ?: return null
        if (!isCurrent()) { stop(); return null }
        val status = owned.poll(now)
        if (!isCurrent()) { stop(); return null }
        if (status.state == AlarmClipState.ENDED || status.state == AlarmClipState.FAILED) stop()
        return status.takeIf { isCurrent() }
    }

    fun stop() {
        current = null
        clip?.stop() // Retain a possibly live native owner when release cannot be confirmed.
        clip = null
    }
}
