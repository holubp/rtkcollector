package org.rtkcollector.app.ui.alarms

import org.rtkcollector.app.alarms.*

class AlarmSettingsUiModel(private val snapshot: AlarmSettingsSnapshot) {
    fun bluetooth(enabled: Boolean) = snapshot.copy(preferBluetoothAudio = enabled)
    fun visual(category: AlarmCategory, enabled: Boolean) = change(category) { it.copy(visual = enabled) }
    fun acoustic(category: AlarmCategory, enabled: Boolean) = change(category) { it.copy(acoustic = enabled) }
    fun sound(category: AlarmCategory, sound: AlarmSoundChoice) = change(category) { it.copy(sound = sound) }
    fun update(category: AlarmCategory, value: AlarmCategorySettings): AlarmSettingsSnapshot {
        val factory = AlarmDefaults.category(category)
        require(value.warningText.length <= 180 && value.recoveryText.length <= 180)
        require(value.communicationFailureText.length <= 180 && value.waitingForPositionText.length <= 180)
        require(value.delaySeconds?.let { it in 1..120 } ?: true)
        return change(category) {
            value.copy(
                warningText = value.warningText.trim().ifEmpty { factory.warningText },
                recoveryText = value.recoveryText.trim().ifEmpty { factory.recoveryText },
                communicationFailureText = value.communicationFailureText.trim().ifEmpty { factory.communicationFailureText },
                waitingForPositionText = value.waitingForPositionText.trim().ifEmpty { factory.waitingForPositionText },
                delaySeconds = if (factory.delaySeconds == null) null else value.delaySeconds ?: factory.delaySeconds,
            )
        }
    }

    fun voice(id: String?) = snapshot.copy(voiceId = id?.also { require(it.isNotBlank() && it.length <= 512) })
    fun rateTenths(value: Int): AlarmSettingsSnapshot {
        require(value in 5..20)
        return snapshot.copy(voiceRate = value / 10f)
    }
    fun stableRecovery(seconds: Int) = snapshot.copy(ntripRecoverySeconds = seconds)
    fun baseSpeechDisabled(disabled: Boolean) = snapshot.copy(disableTtsInBaseMode = disabled)
    fun baseBeepsDisabled(disabled: Boolean) = snapshot.copy(disableBeepingInBaseMode = disabled)
    fun delaySeconds(seconds: Int): AlarmSettingsSnapshot {
        require(seconds in 1..60)
        return snapshot.copy(positionLossDelayMillis = seconds * 1_000L)
    }
    private fun change(category: AlarmCategory, edit: (AlarmCategorySettings) -> AlarmCategorySettings) =
        snapshot.copy(categories = snapshot.categories + (category to edit(snapshot.categories.getValue(category))))
}
