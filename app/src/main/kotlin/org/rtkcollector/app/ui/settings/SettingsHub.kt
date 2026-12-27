package org.rtkcollector.app.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import org.rtkcollector.app.ui.common.HelpOverlay
import org.rtkcollector.app.ui.common.HelpTopic
import org.rtkcollector.app.ui.common.TidyColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsHub(
    activeSettingsSetLabel: String,
    activeWorkflowLabel: String,
    deviceFilterLabel: String = "Any",
    activeSettingsSetOutsideDeviceFilter: Boolean = false,
    initProfileOutsideDeviceFilter: Boolean = false,
    onActiveSettingsSet: () -> Unit,
    onDeviceFilter: () -> Unit = {},
    onActiveChoices: () -> Unit = {},
    canReapplySettingsSet: Boolean = false,
    onReapplySettingsSet: () -> Unit = {},
    onSettingsSets: () -> Unit,
    onWorkflowSelection: () -> Unit,
    onBaseCoordinates: () -> Unit,
    dashboardLayoutLabel: String,
    onDashboardLayout: () -> Unit,
    onNtripCaster: () -> Unit,
    onNtripSwitching: () -> Unit = {},
    onNtripCasterUpload: () -> Unit,
    onNtripMountpoint: () -> Unit,
    onUsbBaud: () -> Unit,
    onCommands: () -> Unit,
    onReceiverProfile: () -> Unit,
    onRecordingOutputs: () -> Unit,
    onRtklibProfiles: () -> Unit,
    onSolutionPolicy: () -> Unit,
    onStorage: () -> Unit,
    onSessions: () -> Unit,
    onExportSettings: () -> Unit,
    onImportSettings: () -> Unit,
    onDeviceConsole: () -> Unit,
    onFirmware: () -> Unit,
    onAppDiagnostics: () -> Unit,
    onAlarms: () -> Unit = {},
    onBack: () -> Unit,
) {
    var helpTopic by remember { mutableStateOf<HelpTopic?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("Back")
                    }
                },
                actions = {
                    OutlinedButton(
                        onClick = onDeviceFilter,
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        Text(
                            "Device: $deviceFilterLabel",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = { helpTopic = HelpTopic.SETTINGS_GROUPS }) {
                        Text("?")
                    }
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SettingsSection("Active setup") {
                    SettingsRow(
                        icon = "◎",
                        label = activeSettingsSetLabel,
                        onClick = onActiveSettingsSet,
                        subtitle = buildList {
                            add("Workflow: $activeWorkflowLabel")
                            if (activeSettingsSetOutsideDeviceFilter) {
                                add("Outside Device filter")
                            }
                        }.joinToString(" · "),
                        warning = activeSettingsSetOutsideDeviceFilter,
                    )
                    SettingsDivider()
                    SettingsRow("⇄", "Active profile choices", onActiveChoices)
                    if (canReapplySettingsSet) {
                        SettingsDivider()
                        SettingsRow(
                            icon = "+",
                            label = "Re-apply settings set",
                            onClick = onReapplySettingsSet,
                            subtitle = "Reset choices to the settings set",
                        )
                    }
                }

                SettingsSection("Sessions") {
                    SettingsRow("↗", "Recent sessions and sharing", onSessions)
                }

                SettingsSection("Session setup") {
                    SettingsRow("◎", "Settings sets", onSettingsSets)
                    SettingsDivider()
                    SettingsRow("⇄", "Workflow selection", onWorkflowSelection)
                    SettingsDivider()
                    SettingsRow("⌖", "Base coordinates", onBaseCoordinates)
                    SettingsDivider()
                    SettingsRow("▤", "Dashboard layout", onDashboardLayout, subtitle = dashboardLayoutLabel)
                    SettingsDivider()
                    SettingsRow("!", "Alarms", onAlarms)
                    SettingsDivider()
                    SettingsRow("●", "Recording outputs", onRecordingOutputs)
                    SettingsDivider()
                    SettingsRow("RTK", "RTKLIB profiles", onRtklibProfiles)
                    SettingsDivider()
                    SettingsRow("★", "Solution and mock policy", onSolutionPolicy)
                    SettingsDivider()
                    SettingsRow("▣", "Storage location profiles", onStorage)
                }

                SettingsSection("Receiver and USB") {
                    SettingsRow("USB", "USB device and baud", onUsbBaud)
                    SettingsDivider()
                    SettingsRow(
                        "⌁",
                        "Init/shutdown profiles",
                        onCommands,
                        subtitle = "Outside Device filter".takeIf { initProfileOutsideDeviceFilter },
                        warning = initProfileOutsideDeviceFilter,
                    )
                    SettingsDivider()
                    SettingsRow("SEL", "Active init/shutdown profile", onReceiverProfile)
                }

                SettingsSection("Corrections") {
                    SettingsRow("⇄", "NTRIP switching", onNtripSwitching)
                    SettingsDivider()
                    SettingsRow("N", "NTRIP casters", onNtripCaster)
                    SettingsDivider()
                    SettingsRow("M", "NTRIP mountpoints", onNtripMountpoint)
                    SettingsDivider()
                    SettingsRow("UP", "NTRIP caster upload", onNtripCasterUpload)
                }

                SettingsSection("Settings transfer") {
                    SettingsRow("⇧", "Export settings backup", onExportSettings)
                    SettingsDivider()
                    SettingsRow("⇩", "Import settings backup", onImportSettings)
                }

                SettingsSection("Developer tools") {
                    SettingsRow("IO", "Device console", onDeviceConsole)
                    SettingsDivider()
                    SettingsRow("FW", "Firmware", onFirmware)
                    SettingsDivider()
                    SettingsRow("ADV", "Advanced settings", onAppDiagnostics)
                }
            }
            HelpOverlay(topic = helpTopic, onDismiss = { helpTopic = null })
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, TidyColors.Divider),
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
        ) {
            Text(
                text = title.uppercase(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
            )
            content()
        }
    }
}

@Composable
private fun SettingsRow(
    icon: String,
    label: String,
    onClick: () -> Unit,
    subtitle: String? = null,
    warning: Boolean = false,
) {
    val description = if (subtitle.isNullOrBlank()) label else "$label: $subtitle"
    val iconContainer = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant
    val iconContent = if (warning) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
    val primaryText = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    val secondaryText = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .clickable(onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(width = 30.dp, height = 22.dp)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = iconContainer,
            ) {
                Text(
                    text = icon,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = iconContent,
                    maxLines = 1,
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = primaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = secondaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 52.dp, end = 12.dp),
        color = TidyColors.Divider,
    )
}

@Preview(showBackground = true, widthDp = 390, heightDp = 780)
@Composable
private fun SettingsHubPreview() {
    MaterialTheme {
        SettingsHub(
            activeSettingsSetLabel = "UM980 rover + NTRIP",
            activeWorkflowLabel = "Rover + NTRIP",
            deviceFilterLabel = "Any",
            onActiveSettingsSet = {},
            onDeviceFilter = {},
            canReapplySettingsSet = true,
            onReapplySettingsSet = {},
            onSettingsSets = {},
            onWorkflowSelection = {},
            onBaseCoordinates = {},
            dashboardLayoutLabel = "Compact field dashboard",
            onDashboardLayout = {},
            onNtripCaster = {},
            onNtripCasterUpload = {},
            onNtripMountpoint = {},
            onUsbBaud = {},
            onCommands = {},
            onReceiverProfile = {},
            onRecordingOutputs = {},
            onRtklibProfiles = {},
            onSolutionPolicy = {},
            onStorage = {},
            onSessions = {},
            onExportSettings = {},
            onImportSettings = {},
            onDeviceConsole = {},
            onFirmware = {},
            onAppDiagnostics = {},
            onBack = {},
        )
    }
}
