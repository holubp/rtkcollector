package org.rtkcollector.app.alarms

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import org.rtkcollector.app.diagnostics.DiagnosticCode

data class AlarmAudioEnvironment(val alarmVolume: Int? = null, val alarmMuted: Boolean? = null,
    val interruptionFilter: Int? = null)

/** A failed platform read stays unknown without discarding the other evidence. */
internal fun readAlarmAudioEnvironment(context: Context): AlarmAudioEnvironment {
    val app = context.applicationContext
    val filter = runCatching { app.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter }.getOrNull()
    val audio = runCatching { app.getSystemService(AudioManager::class.java) }.getOrNull()
    return AlarmAudioEnvironment(
        alarmVolume = runCatching { audio?.getStreamVolume(AudioManager.STREAM_ALARM) }.getOrNull(),
        alarmMuted = runCatching { audio?.isStreamMute(AudioManager.STREAM_ALARM) }.getOrNull(),
        interruptionFilter = filter,
    )
}

/** Worker confined; only a known clear observation ends an existing condition. */
internal class AlarmAudibilityEvidence {
    private var owner = -1L
    private var dndReported = false
    private var muteReported = false

    fun observe(generation: Long, environment: AlarmAudioEnvironment, emit: (DiagnosticCode) -> Unit) {
        if (owner != generation) {
            owner = generation
            dndReported = false
            muteReported = false
        }
        when (environment.interruptionFilter?.let(::isAlarmDndEnabled)) {
            true -> if (!dndReported) {
                dndReported = true
                emit(DiagnosticCode.ALARM_DND_RESTRICTED)
            }
            false -> dndReported = false
            null -> Unit
        }
        val volume = environment.alarmVolume
        if (volume == 0 || environment.alarmMuted == true) {
            if (!muteReported) {
                muteReported = true
                emit(DiagnosticCode.ALARM_STREAM_MUTED)
            }
        } else if (volume != null && volume > 0 && environment.alarmMuted == false) {
            muteReported = false
        }
    }
}

fun alarmAudibilityWarning(recording: Boolean, acousticEnabled: Boolean, environment: AlarmAudioEnvironment): String? {
    if (!recording || !acousticEnabled) return null
    if (environment.interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE)
        return "Do Not Disturb is silencing alarms. No audible alarm will be heard."
    if (environment.alarmVolume == 0 || environment.alarmMuted == true)
        return "Alarm audio is muted or at zero volume. No audible alarm will be heard."
    return alarmDndWarning(recording, acousticEnabled, environment.interruptionFilter?.let(::isAlarmDndEnabled))
}

fun alarmDndWarning(recording: Boolean, acousticEnabled: Boolean, dndEnabled: Boolean?): String? =
    "Do Not Disturb is on. Audible alarms may not work."
        .takeIf { recording && acousticEnabled && dndEnabled == true }

fun isAlarmDndEnabled(filter: Int): Boolean? = when (filter) {
    NotificationManager.INTERRUPTION_FILTER_ALL -> false
    NotificationManager.INTERRUPTION_FILTER_PRIORITY,
    NotificationManager.INTERRUPTION_FILTER_NONE,
    NotificationManager.INTERRUPTION_FILTER_ALARMS -> true
    else -> null
}
