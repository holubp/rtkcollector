package org.rtkcollector.app.ui.alarms

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import org.rtkcollector.app.alarms.*
import org.rtkcollector.app.ui.common.ProfileSingleLineTextField

@Composable
internal fun AlarmSwitch(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
internal fun AlarmStepper(label: String, value: Int, min: Int, max: Int, enabled: Boolean,
    display: (Int) -> String, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("$label: ${display(value)}", Modifier.weight(1f))
        IconButton(onClick = { onChange(value - 1) }, enabled = enabled && value > min) {
            Icon(painterResource(android.R.drawable.ic_media_previous), "Decrease $label")
        }
        IconButton(onClick = { onChange(value + 1) }, enabled = enabled && value < max) {
            Icon(painterResource(android.R.drawable.ic_media_next), "Increase $label")
        }
    }
}

@Composable
internal fun AlarmCategoryEditor(
    category: AlarmCategory, settings: AlarmCategorySettings, expanded: Boolean,
    onExpanded: (Boolean) -> Unit, onChange: (AlarmCategorySettings) -> Unit,
    onPreview: ((AlarmPreview) -> Unit)?, voiceId: String?, rate: Float, enabled: Boolean,
    onChooseSystemSound: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable { onExpanded(!expanded) }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(category.title, style = MaterialTheme.typography.titleSmall)
                val summary = listOfNotNull("Visual".takeIf { settings.visual }, "Sound".takeIf { settings.acoustic },
                    "Speech".takeIf { settings.speech }).joinToString(" / ").ifEmpty { "All off" }
                Text(summary, style = MaterialTheme.typography.bodySmall)
            }
            Icon(painterResource(if (expanded) android.R.drawable.arrow_up_float else android.R.drawable.arrow_down_float),
                if (expanded) "Collapse ${category.title}" else "Expand ${category.title}")
        }
        if (expanded) {
            AlarmSwitch("Visual notification", settings.visual, enabled) { onChange(settings.copy(visual = it)) }
            AlarmSwitch("Acoustic alarm", settings.acoustic, enabled) { onChange(settings.copy(acoustic = it)) }
            var menu by remember(category) { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    OutlinedButton(onClick = { menu = true }, enabled = enabled) {
                        Text(when (val sound = settings.sound) {
                            is AlarmSoundChoice.BuiltIn -> sound.pattern.label
                            is AlarmSoundChoice.SystemNotification -> "Android notification sound"
                        })
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        BuiltInAlarmSound.entries.forEach { sound ->
                            DropdownMenuItem(text = { Text(sound.label) }, onClick = {
                                menu = false; onChange(settings.copy(sound = AlarmSoundChoice.BuiltIn(sound)))
                            })
                        }
                        DropdownMenuItem(text = { Text("Android notification sounds...") }, onClick = {
                            menu = false; onChooseSystemSound()
                        })
                    }
                }
                IconButton(enabled = onPreview != null, onClick = { onPreview?.invoke(AlarmPreview.Sound(category, settings.sound)) }) {
                    Icon(painterResource(android.R.drawable.ic_media_play), "Preview ${category.title} sound")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = !settings.repeat, enabled = enabled, onClick = { onChange(settings.copy(repeat = false)) })
                Text("Once")
                RadioButton(selected = settings.repeat, enabled = enabled, onClick = { onChange(settings.copy(repeat = true)) })
                Text("Repeat")
            }
            AlarmSwitch("Spoken notification", settings.speech, enabled) { onChange(settings.copy(speech = it)) }
            AlarmSwitch("Speak on recovery", settings.speakOnRecovery, enabled && settings.speech) {
                onChange(settings.copy(speakOnRecovery = it))
            }
            settings.delaySeconds?.let { delay ->
                AlarmStepper("Loss delay", delay, 1, 120, enabled, { "$it s" }) { onChange(settings.copy(delaySeconds = it)) }
            }
            val defaults = AlarmDefaults.category(category)
            AlarmPhraseEditor("Warning", settings.warningText, defaults.warningText, voiceId, rate, enabled, onPreview) {
                onChange(settings.copy(warningText = it))
            }
            AlarmPhraseEditor("Recovery", settings.recoveryText, defaults.recoveryText, voiceId, rate, enabled, onPreview) {
                onChange(settings.copy(recoveryText = it))
            }
            if (category == AlarmCategory.CONNECTION_LOST) {
                AlarmPhraseEditor("Communication failure", settings.communicationFailureText, defaults.communicationFailureText, voiceId, rate, enabled, onPreview) {
                    onChange(settings.copy(communicationFailureText = it))
                }
                AlarmPhraseEditor("Waiting for position", settings.waitingForPositionText, defaults.waitingForPositionText, voiceId, rate, enabled, onPreview) {
                    onChange(settings.copy(waitingForPositionText = it))
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun AlarmPhraseEditor(label: String, value: String, default: String, voiceId: String?, rate: Float,
    enabled: Boolean, onPreview: ((AlarmPreview) -> Unit)?, onSave: (String) -> Unit) {
    var draft by remember(value) { mutableStateOf(value) }
    ProfileSingleLineTextField(draft, { if (it.length <= 180) draft = it }, label = "$label phrase",
        readOnly = !enabled, maxLength = 180)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("${draft.length}/180", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = enabled && draft != value, onClick = { onSave(draft) }) { Text("Save") }
        TextButton(enabled = enabled, onClick = { draft = default; onSave(default) }) { Text("Reset") }
        IconButton(enabled = onPreview != null, onClick = {
            onPreview?.invoke(AlarmPreview.Phrase(draft.trim().ifEmpty { default }, voiceId, rate))
        }) { Icon(painterResource(android.R.drawable.ic_media_play), "Preview $label phrase") }
    }
}
