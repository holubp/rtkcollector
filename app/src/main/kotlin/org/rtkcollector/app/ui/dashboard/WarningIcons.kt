package org.rtkcollector.app.ui.dashboard

import androidx.annotation.DrawableRes
import org.rtkcollector.app.R
import org.rtkcollector.app.alarms.AlarmCategory
import org.rtkcollector.app.alarms.TransferDirection
import org.rtkcollector.app.recording.RecordingErrorCategory

enum class WarningIcon(@DrawableRes val drawableRes: Int) {
    USB(R.drawable.ic_rc23_unplug), POSITION(R.drawable.ic_rc23_map_pin_off),
    DOWNLOAD(R.drawable.ic_rc23_download), UPLOAD(R.drawable.ic_rc23_upload),
    BATTERY(R.drawable.ic_rc23_battery_warning), DND(R.drawable.ic_rc23_moon),
    MUTED(R.drawable.ic_rc23_bell_off), DEBUG(R.drawable.ic_rc23_file_text),
    STORAGE(R.drawable.ic_rc23_storage), RECORDING(R.drawable.ic_rc23_file_text),
    RTKLIB(R.drawable.ic_rc23_satellite_dish), CONFIGURATION(R.drawable.ic_rc23_sliders_horizontal),
    FIRMWARE(R.drawable.ic_rc23_radio_tower), ACKNOWLEDGED(R.drawable.ic_rc23_bell_off),
    GENERIC(R.drawable.ic_rc23_triangle_alert),
}

fun warningIcon(category: AlarmCategory): WarningIcon = when (category) {
    AlarmCategory.CONNECTION_LOST -> WarningIcon.USB
    AlarmCategory.POSITION_LOST -> WarningIcon.POSITION
    AlarmCategory.RECORDING_INTERRUPTED -> WarningIcon.RECORDING
    AlarmCategory.RTKLIB_FAILED -> WarningIcon.RTKLIB
    AlarmCategory.DOWNLOAD_START_FAILED, AlarmCategory.DOWNLOAD_INTERRUPTED -> WarningIcon.DOWNLOAD
    AlarmCategory.UPLOAD_START_FAILED, AlarmCategory.UPLOAD_INTERRUPTED -> WarningIcon.UPLOAD
}

fun warningIcon(category: RecordingErrorCategory, direction: TransferDirection? = null): WarningIcon = when (category) {
    RecordingErrorCategory.USB -> WarningIcon.USB
    RecordingErrorCategory.STORAGE -> WarningIcon.STORAGE
    RecordingErrorCategory.NTRIP -> when (direction) {
        TransferDirection.DOWNLOAD -> WarningIcon.DOWNLOAD
        TransferDirection.UPLOAD -> WarningIcon.UPLOAD
        null -> WarningIcon.GENERIC
    }
    RecordingErrorCategory.RECEIVER_COMMAND -> WarningIcon.CONFIGURATION
    RecordingErrorCategory.PARSER_EXPORT -> WarningIcon.RECORDING
    RecordingErrorCategory.SERVICE_LIFECYCLE, RecordingErrorCategory.NONE -> WarningIcon.GENERIC
}

fun warningIconForError(category: String, direction: TransferDirection? = null): WarningIcon {
    val typed = RecordingErrorCategory.entries.firstOrNull { it.name.equals(category.trim(), ignoreCase = true) }
    return typed?.let { warningIcon(it, direction) } ?: WarningIcon.GENERIC
}
