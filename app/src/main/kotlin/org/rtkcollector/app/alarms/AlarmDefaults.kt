package org.rtkcollector.app.alarms

object AlarmDefaults {
    fun category(category: AlarmCategory): AlarmCategorySettings {
        val (sound, warning, recovery) = when (category) {
            AlarmCategory.RECORDING_INTERRUPTED -> Triple(BuiltInAlarmSound.TRIPLE_HIGH, "Recording interrupted. Check the recorder.", "Recording has resumed.")
            AlarmCategory.CONNECTION_LOST -> Triple(BuiltInAlarmSound.TRIPLE_HIGH, "GPS receiver disconnected.", "GPS receiver reconnected.")
            AlarmCategory.POSITION_LOST -> Triple(BuiltInAlarmSound.SINGLE_LOW, "Position lost.", "Position acquired again.")
            AlarmCategory.RTKLIB_FAILED -> Triple(BuiltInAlarmSound.DOUBLE_MEDIUM, "RTKLIB processing interrupted.", "RTKLIB processing resumed.")
            AlarmCategory.DOWNLOAD_START_FAILED -> Triple(BuiltInAlarmSound.DOUBLE_LOW, "Cannot connect to the NTRIP caster.", "NTRIP corrections are now being received.")
            AlarmCategory.DOWNLOAD_INTERRUPTED -> Triple(BuiltInAlarmSound.DOUBLE_LOW, "NTRIP corrections lost.", "NTRIP corrections restored.")
            AlarmCategory.UPLOAD_START_FAILED -> Triple(BuiltInAlarmSound.DOUBLE_LOW, "Cannot start NTRIP upload.", "NTRIP upload started successfully.")
            AlarmCategory.UPLOAD_INTERRUPTED -> Triple(BuiltInAlarmSound.DOUBLE_LOW, "NTRIP upload interrupted.", "NTRIP upload resumed.")
        }
        val delay = when (category) {
            AlarmCategory.DOWNLOAD_START_FAILED, AlarmCategory.UPLOAD_START_FAILED -> 30
            AlarmCategory.DOWNLOAD_INTERRUPTED, AlarmCategory.UPLOAD_INTERRUPTED -> 15
            else -> null
        }
        return AlarmCategorySettings(true, true, AlarmSoundChoice.BuiltIn(sound),
            repeat = category in setOf(AlarmCategory.RECORDING_INTERRUPTED, AlarmCategory.CONNECTION_LOST, AlarmCategory.POSITION_LOST),
            speech = true, speakOnRecovery = true, warningText = warning, recoveryText = recovery, delaySeconds = delay)
    }
}
