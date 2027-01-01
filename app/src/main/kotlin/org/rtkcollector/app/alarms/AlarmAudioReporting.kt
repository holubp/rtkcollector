package org.rtkcollector.app.alarms

import java.util.concurrent.atomic.AtomicReference

/** Keep the effect lane's revocable admission check alive across the player handoff. */
internal class AlarmAudioRequest(val desired: AlarmDesiredState, val managed: ManagedAlarmSession? = null,
    private val current: () -> Boolean) {
    fun isCurrent(): Boolean = runCatching(current).getOrDefault(false)
    fun admittedAudio(): AlarmAudioSelection? = desired.audio?.takeIf { isCurrent() }
}

/** One nonblocking delivery slot; the audio owner times out even if no callback can enter it. */
internal class AlarmSpeechReceipt(val deadline: SpeechDeadline) : AutoCloseable {
    private val slot = AtomicReference<Any?>(null)

    fun deliver(result: SpeechResult) {
        if (!slot.compareAndSet(null, result)) (result as? SpeechResult.Ready)?.clip?.close()
    }

    fun poll(): SpeechResult? {
        if (deadline.isExpired()) {
            close()
            return SpeechResult.Failed(SpeechFailure.TIMEOUT)
        }
        val result = slot.get() as? SpeechResult ?: return null
        return result.takeIf { slot.compareAndSet(it, CLOSED) }
    }

    override fun close() {
        (slot.getAndSet(CLOSED) as? SpeechResult.Ready)?.clip?.close()
    }

    private companion object { val CLOSED = Any() }
}

/** Results remain bound to the operation that produced them, including preview work. */
data class AlarmAudioReportOrigin(val desired: AlarmDesiredState, val selection: AlarmAudioSelection?) {
    fun accepts(now: AlarmDesiredState, wanted: AlarmAudioSelection?): Boolean =
        desired.generation == now.generation && desired.revision == now.revision &&
            desired.settingsRevision == now.settingsRevision && desired.audio == now.audio && selection == wanted

    fun serviceIdentity(): Pair<Long, Long>? = (desired.generation to desired.revision)
        .takeIf { desired.generation >= 0 && (selection == null || desired.audio == selection) }
}

internal fun cleanupFailedAlarmPlayback(abandonFocus: () -> Unit, stop: () -> Unit) {
    try { abandonFocus() } finally { stop() }
}

internal fun requestManagedAlarmFocus(acquire: () -> Int, onFailure: (AlarmPlaybackIssue) -> Unit): Int? {
    val result = try { acquire() } catch (_: Exception) { null }
    if (result == null) onFailure(AlarmPlaybackIssue.FOCUS)
    return result
}

internal fun alarmCustomSoundFallback(selection: AlarmAudioSelection): BuiltInAlarmSound? =
    if (selection.sound is AlarmSoundChoice.SystemNotification)
        (AlarmSettingsSnapshot.defaultSound(selection.episodeId.cause.category) as AlarmSoundChoice.BuiltIn).pattern
    else null

internal const val ALARM_PREVIEW_READY_MILLIS = 3_000L

internal data class AlarmPreviewRequest(val selection: AlarmAudioSelection, val readyBy: Long) {
    companion object {
        fun create(category: AlarmCategory, sound: AlarmSoundChoice, now: Long, identity: Long) =
            AlarmPreviewRequest(AlarmAudioSelection(AlarmEpisodeId(-1,
                AlarmCauseKey(category, "preview", "preview"), identity), sound), now + ALARM_PREVIEW_READY_MILLIS)
    }
}
