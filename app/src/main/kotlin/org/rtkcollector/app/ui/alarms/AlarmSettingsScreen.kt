package org.rtkcollector.app.ui.alarms

import android.app.Activity
import android.content.Intent
import android.app.NotificationManager
import android.content.Context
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.rtkcollector.app.alarms.*
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.operatorFailureCause
import org.rtkcollector.app.diagnostics.reportOperatorDecision

// Do not share enumeration with live synthesis or retain a screen in a blocked query.
private val alarmVoiceInventory = AlarmOfflineVoiceInventory()

private data class NotificationRestriction(val message: String, val code: DiagnosticCode, val cause: DiagnosticCause)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlarmSettingsScreen(
    onBack: () -> Unit, onPreview: ((AlarmPreview) -> Unit)? = null, report: (OperatorDiagnostic) -> Boolean = { false },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    val settingsRead by rememberAlarmSettings(context, refresh)
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var visualRestrictions by remember { mutableStateOf<NotificationRestriction?>(null) }
    var pickerCategory by remember { mutableStateOf(AlarmCategory.POSITION_LOST) }
    val voices by alarmVoiceInventory.voices.collectAsState()
    LaunchedEffect(settingsRead) {
        settingsRead?.exceptionOrNull()?.let {
            reportOperatorDecision(report, DiagnosticCode.ALARM_SETTINGS_READ_FAILED, DiagnosticSeverity.ERROR, operatorFailureCause(it))
        }
    }
    val restrictionCode = visualRestrictions?.code
    LaunchedEffect(restrictionCode) {
        visualRestrictions?.let { reportOperatorDecision(report, it.code, DiagnosticSeverity.WARNING, it.cause) }
    }
    val requestedVoice = settingsRead?.getOrNull()?.voiceId
    val voiceUnavailable = voices?.let { available ->
        available.isEmpty() || (requestedVoice != null && available.none { it.id == requestedVoice })
    } == true
    LaunchedEffect(voiceUnavailable) {
        if (voiceUnavailable) reportOperatorDecision(report, DiagnosticCode.ALARM_VOICE_UNAVAILABLE,
            DiagnosticSeverity.WARNING, DiagnosticCause.UNAVAILABLE)
    }
    LaunchedEffect(context) {
        while (true) {
            visualRestrictions = withContext(alarmSettingsUiQueries) {
                runCatching {
                    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    if (!manager.areNotificationsEnabled()) NotificationRestriction("Visual alarms are blocked by Android.",
                        DiagnosticCode.ALARM_NOTIFICATIONS_BLOCKED, DiagnosticCause.PERMISSION)
                    else AlarmCategory.entries.filter {
                        manager.getNotificationChannel(AlarmNotificationPublisher.channelId(it))?.importance == NotificationManager.IMPORTANCE_NONE
                    }.takeIf { it.isNotEmpty() }?.let { blocked ->
                        NotificationRestriction(blocked.joinToString(prefix = "Blocked in Android: ") { it.title },
                            DiagnosticCode.ALARM_NOTIFICATIONS_BLOCKED, DiagnosticCause.PERMISSION)
                    }
                }.getOrElse {
                    NotificationRestriction("Android notification availability could not be checked.",
                        DiagnosticCode.ALARM_NOTIFICATION_STATE_UNKNOWN, operatorFailureCause(it))
                }
            }
            delay(1_000)
        }
    }
    LaunchedEffect(context) {
        alarmVoiceInventory.refresh { androidAlarmSpeechRenderer(context.applicationContext) }
    }
    fun save(edit: (AlarmSettingsSnapshot) -> AlarmSettingsSnapshot) {
        if (settingsRead?.isSuccess != true || saving) return
        saving = true
        scope.launch {
            try {
                val result = withContext(alarmSettingsUiQueries) {
                    runCatching { AlarmSettingsStore(context).update(edit) }.onFailure {
                        reportOperatorDecision(report, DiagnosticCode.ALARM_SETTINGS_SAVE_FAILED, DiagnosticSeverity.ERROR,
                            operatorFailureCause(it))
                    }
                }
                error = if (result.isFailure) "Alarm settings could not be saved." else null
            } finally { saving = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.let { IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java) }
            if (uri != null && isAlarmSoundUri(uri.toString())) {
                val category = pickerCategory
                save { AlarmSettingsUiModel(it).sound(category, AlarmSoundChoice.SystemNotification(uri.toString())) }
            } else if (uri != null) {
                reportOperatorDecision(report, DiagnosticCode.ALARM_SOUND_UNSUPPORTED, DiagnosticSeverity.WARNING, DiagnosticCause.UNSUPPORTED)
                error = "Unsupported sound. Previous selection retained."
            }
        }
    }
    Scaffold(topBar = { TopAppBar(title = { Text("Alarms") }, navigationIcon = {
        TextButton(onClick = onBack) { Text("Back") }
    }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp)) }
            visualRestrictions?.let { restriction ->
                Text(restriction.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 12.dp))
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
                        .onFailure {
                            reportOperatorDecision(report, DiagnosticCode.ALARM_SYSTEM_SETTINGS_OPEN_FAILED, DiagnosticSeverity.ERROR,
                                operatorFailureCause(it))
                            error = "Open Android settings to adjust notifications."
                        }
                }) { Text("Android notification settings") }
            }
            val result = settingsRead
            val settings = result?.getOrNull()
            if (settings == null) {
                if (result == null) CircularProgressIndicator(Modifier.padding(12.dp))
                else TextButton(onClick = { refresh++ }) { Text("Alarm settings unavailable. Retry") }
            } else {
                AlarmSettingsContent(settings, voices, !saving, onPreview,
                    onEdit = { edit -> save(edit) },
                    onChooseSystemSound = { category, sound ->
                        pickerCategory = category
                        val uri = (sound as? AlarmSoundChoice.SystemNotification)?.uri?.let(Uri::parse)
                        runCatching {
                            picker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, uri))
                        }.onFailure {
                            reportOperatorDecision(report, DiagnosticCode.ALARM_SOUND_PICKER_FAILED, DiagnosticSeverity.ERROR,
                                operatorFailureCause(it))
                            error = "Android sound picker unavailable."
                        }
                    })
            }
        }
    }
}

@Composable
internal fun AlarmSettingsContent(
    settings: AlarmSettingsSnapshot,
    voices: List<OfflineVoice>?,
    enabled: Boolean,
    onPreview: ((AlarmPreview) -> Unit)?,
    onEdit: ((AlarmSettingsSnapshot) -> AlarmSettingsSnapshot) -> Unit,
    onChooseSystemSound: (AlarmCategory, AlarmSoundChoice) -> Unit,
) {
    var expanded by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Audio & speech", style = MaterialTheme.typography.titleMedium)
        AlarmSwitch("Prefer Bluetooth audio", settings.preferBluetoothAudio, enabled) {
            onEdit { current -> AlarmSettingsUiModel(current).bluetooth(it) }
        }
        var voiceMenu by remember { mutableStateOf(false) }
        val selected = voices?.firstOrNull { it.id == settings.voiceId }
        val voiceLabel = when {
            settings.voiceId != null && voices != null && selected == null -> "Saved voice unavailable"
            selected != null -> selected.label
            voices == null -> "Loading offline voices"
            voices.isEmpty() -> "No offline voices available"
            else -> "App language default"
        }
        Box {
            OutlinedButton(onClick = { voiceMenu = true }, enabled = enabled && voices != null) { Text(voiceLabel) }
            DropdownMenu(expanded = voiceMenu, onDismissRequest = { voiceMenu = false }) {
                DropdownMenuItem(text = { Text("App language default") }, onClick = {
                    voiceMenu = false; onEdit { AlarmSettingsUiModel(it).voice(null) }
                })
                voices.orEmpty().forEach { voice ->
                    DropdownMenuItem(text = { Text(voice.label) }, onClick = {
                        voiceMenu = false; onEdit { AlarmSettingsUiModel(it).voice(voice.id) }
                    })
                }
            }
        }
        TextButton(enabled = onPreview != null, onClick = {
            onPreview?.invoke(AlarmPreview.Phrase("Alarm voice preview.", settings.voiceId, settings.voiceRate))
        }) { Text("Preview voice") }
        AlarmStepper("Speech rate", (settings.voiceRate * 10).toInt(), 5, 20, enabled,
            display = { String.format(java.util.Locale.ROOT, "%.1f", it / 10f) }) { value ->
            onEdit { AlarmSettingsUiModel(it).rateTenths(value) }
        }
        Text("Temporary and fixed base", style = MaterialTheme.typography.titleMedium)
        AlarmSwitch("Disable TTS in base mode", settings.disableTtsInBaseMode, enabled) {
            onEdit { current -> AlarmSettingsUiModel(current).baseSpeechDisabled(it) }
        }
        AlarmSwitch("Disable beeping in base mode", settings.disableBeepingInBaseMode, enabled) {
            onEdit { current -> AlarmSettingsUiModel(current).baseBeepsDisabled(it) }
        }
        if (settings.disableTtsInBaseMode || settings.disableBeepingInBaseMode) {
            Text("Base mode: " + listOfNotNull("speech".takeIf { settings.disableTtsInBaseMode },
                "sound".takeIf { settings.disableBeepingInBaseMode }).joinToString(" and ") + " suppressed",
                style = MaterialTheme.typography.bodySmall)
        }
        AlarmStepper("NTRIP stable recovery", settings.ntripRecoverySeconds, 1, 120, enabled, { "$it s" }) { value ->
            onEdit { AlarmSettingsUiModel(it).stableRecovery(value) }
        }
        AlarmStepper("Position loss delay", (settings.positionLossDelayMillis / 1000).toInt(), 1, 60, enabled, { "$it s" }) { value ->
            onEdit { AlarmSettingsUiModel(it).delaySeconds(value) }
        }
        if (onPreview == null) Text("Preview unavailable.", style = MaterialTheme.typography.bodySmall)
        Text("Alarm types", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { expanded = (1 shl AlarmCategory.entries.size) - 1 }) { Text("Expand all") }
            TextButton(onClick = { expanded = 0 }) { Text("Collapse all") }
        }
        AlarmCategory.entries.sortedByDescending { it.priority }.forEach { category ->
            val value = settings.categories.getValue(category)
            val bit = 1 shl category.ordinal
            AlarmCategoryEditor(category, value, expanded and bit != 0,
                onExpanded = { open -> expanded = if (open) expanded or bit else expanded and bit.inv() },
                onChange = { next -> onEdit { AlarmSettingsUiModel(it).update(category, next) } },
                onPreview = onPreview, voiceId = settings.voiceId, rate = settings.voiceRate,
                enabled = enabled, onChooseSystemSound = { onChooseSystemSound(category, value.sound) })
        }
    }
}
