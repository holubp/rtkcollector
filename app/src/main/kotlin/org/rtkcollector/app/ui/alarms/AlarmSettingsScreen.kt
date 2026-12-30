package org.rtkcollector.app.ui.alarms

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rtkcollector.app.alarms.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlarmSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val player = remember(context) { runCatching { AlarmAudioPlayer.get(context) }.getOrNull() }
    val scope = rememberCoroutineScope()
    var refresh by remember(context) { mutableIntStateOf(0) }
    val settingsRead by rememberAlarmSettings(context, refresh)
    var pickerCategory by remember { mutableStateOf(AlarmCategory.POSITION_LOST) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var audioStatus by remember { mutableStateOf<String?>(null) }
    var routeStatus by remember { mutableStateOf<String?>(null) }
    var previewBlocked by remember { mutableStateOf(false) }
    var visualRestrictions by remember { mutableStateOf<String?>(null) }
    fun save(edit: (AlarmSettingsSnapshot) -> AlarmSettingsSnapshot) {
        if (settingsRead?.isSuccess != true || saving) return
        saving = true
        scope.launch {
            try {
                val result = withContext(alarmSettingsUiQueries) {
                    runCatching { AlarmSettingsStore(context).update(edit) }
                }
                error = if (result.isFailure) {
                    refresh++
                    "Alarm settings could not be saved."
                } else null
            } finally { saving = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            runCatching { result.data?.let { data ->
                IntentCompat.getParcelableExtra(data, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)?.let { uri ->
                    val category = pickerCategory
                    if (isAlarmSoundUri(uri.toString())) save { AlarmSettingsUiModel(it).sound(category,
                        AlarmSoundChoice.SystemNotification(uri.toString())) }
                    else error = "Unsupported sound. Previous selection retained."
                }
            } }.onFailure { error = "Android sound selection unavailable." }
        }
    }
    DisposableEffect(player) {
        onDispose { runCatching { player?.stopPreview() } }
    }
    val preferredBluetooth = settingsRead?.getOrNull()?.preferBluetoothAudio
    LaunchedEffect(player, preferredBluetooth) {
        runCatching {
            if (preferredBluetooth == null) player?.stopPreview() else player?.setBluetoothPreference(preferredBluetooth)
        }.onFailure { error = "Sound preview unavailable." }
    }
    LaunchedEffect(context) {
        while (true) {
            audioStatus = player?.statusBrief; previewBlocked = player?.isAlarmActive != false
            routeStatus = player?.routeBrief
            visualRestrictions = withContext(Dispatchers.IO) {
                runCatching {
                    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    if (!manager.areNotificationsEnabled()) "Visual alarms are blocked by Android."
                    else AlarmCategory.entries.filter { manager.getNotificationChannel(AlarmNotificationPublisher.channelId(it))?.importance == NotificationManager.IMPORTANCE_NONE }
                        .takeIf { it.isNotEmpty() }?.joinToString(prefix = "Blocked in Android: ") { it.title }
                }.getOrElse { "Android notification availability could not be checked." }
            }
            delay(1_000)
        }
    }
    Scaffold(topBar = { TopAppBar(title = { Text("Alarms") }, navigationIcon = { TextButton(onClick = onBack) { Text("Back") } }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            visualRestrictions?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }.onFailure { error = "Open Android settings to adjust notifications." } }) {
                    Text("Android notification settings")
                }
            }
            audioStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            routeStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            val result = settingsRead
            val currentSettings = result?.getOrNull()
            if (currentSettings == null) {
                if (result == null) CircularProgressIndicator(Modifier.size(24.dp))
                else {
                    Text("Alarm settings unavailable.", color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { refresh++ }) { Text("Retry") }
                }
                return@Column
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Use Bluetooth audio for alarms", Modifier.weight(1f))
                Switch(checked = currentSettings.preferBluetoothAudio, enabled = !saving,
                    onCheckedChange = { enabled -> save { AlarmSettingsUiModel(it).bluetooth(enabled) } })
            }
            AlarmCategory.entries.sortedByDescending { it.priority }.forEach { category ->
                val value = currentSettings.categories.getValue(category)
                Text(category.title, style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Visual notification", Modifier.weight(1f))
                    Switch(checked = value.visual, enabled = !saving,
                        onCheckedChange = { enabled -> save { AlarmSettingsUiModel(it).visual(category, enabled) } })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Acoustic alarm", Modifier.weight(1f))
                    Switch(checked = value.acoustic, enabled = !saving,
                        onCheckedChange = { enabled -> save { AlarmSettingsUiModel(it).acoustic(category, enabled) } })
                }
                var expanded by remember(category) { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(onClick = { expanded = true }, enabled = !saving) {
                            Text(when (val sound = value.sound) {
                                is AlarmSoundChoice.BuiltIn -> sound.pattern.label
                                is AlarmSoundChoice.SystemNotification -> "Android notification sound"
                            })
                        }
                        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                            BuiltInAlarmSound.entries.forEach { sound ->
                                DropdownMenuItem(text = { Text(sound.label) }, onClick = {
                                    expanded = false; save { AlarmSettingsUiModel(it).sound(category, AlarmSoundChoice.BuiltIn(sound)) }
                                })
                            }
                            DropdownMenuItem(text = { Text("Android notification sounds...") }, enabled = !previewBlocked, onClick = {
                                expanded = false; pickerCategory = category
                                val uri = (value.sound as? AlarmSoundChoice.SystemNotification)?.uri?.let(Uri::parse)
                                runCatching { picker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                                    .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                    .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, uri)) }
                                    .onFailure { error = "Android sound picker unavailable. Built-in sounds remain available." }
                            })
                        }
                    }
                    IconButton(onClick = { runCatching {
                        val latest = requireNotNull(settingsRead?.getOrNull())
                        val audioPlayer = requireNotNull(player)
                        audioPlayer.setBluetoothPreference(latest.preferBluetoothAudio)
                        audioPlayer.preview(category, latest.categories.getValue(category).sound)
                    }.onFailure { error = "Sound preview unavailable." } }, enabled = player != null && !previewBlocked) {
                        Icon(painterResource(android.R.drawable.ic_media_play), "Preview ${category.title} sound")
                    }
                    IconButton(onClick = { runCatching { player?.stopPreview() } }, enabled = player != null) {
                        Icon(painterResource(android.R.drawable.ic_media_pause), "Stop preview")
                    }
                }
                if (category == AlarmCategory.POSITION_LOST) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Loss delay: ${currentSettings.positionLossDelayMillis / 1_000} s", Modifier.weight(1f))
                        TextButton(enabled = !saving && currentSettings.positionLossDelayMillis > 1_000,
                            onClick = { save { AlarmSettingsUiModel(it).delaySeconds((it.positionLossDelayMillis / 1_000).toInt() - 1) } }) { Text("-") }
                        TextButton(enabled = !saving && currentSettings.positionLossDelayMillis < 60_000,
                            onClick = { save { AlarmSettingsUiModel(it).delaySeconds((it.positionLossDelayMillis / 1_000).toInt() + 1) } }) { Text("+") }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
