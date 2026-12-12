package org.rtkcollector.app.ui.sessions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.rtkcollector.app.sessions.SessionBrowserEntry
import org.rtkcollector.app.sessions.SessionBrowserState
import org.rtkcollector.app.sessions.sessionPathCopyText

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionsScreen(
    state: SessionBrowserState,
    progressText: String? = null,
    progressFraction: Float? = null,
    onToggle: (String) -> Unit,
    onSelectCurrent: () -> Unit,
    onSelectRecordings: () -> Unit,
    onSelectArchives: () -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onShareSelected: () -> Unit,
    onShareNmeaSelected: () -> Unit,
    onReexportNmeaSelected: () -> Unit,
    onRegenerateRtklibSelected: () -> Unit,
    onArchiveSelected: () -> Unit,
    onRestoreSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    onCopyPath: (String) -> Unit,
    onBack: () -> Unit,
    onRecoverExports: () -> Unit = {},
) {
    var confirmation by remember(state.selectedIds) { mutableStateOf<ConfirmationAction?>(null) }
    var otherOperations by remember { mutableStateOf(false) }
    val idle = progressText == null
    val selected = state.selectedEntries
    val selectionMode = state.selectedIds.isNotEmpty()
    val canShare = selected.any(SessionBrowserEntry::canShareZip)
    val canShareNmea = selected.any(SessionBrowserEntry::canShareNmea)
    val canReexportNmea = selected.any(SessionBrowserEntry::canReexportNmea)
    val canRegenerateRtklib = selected.any(SessionBrowserEntry::canRegenerateRtklib)
    val offline = selected.filter { it.canRecoverExports }
    val canArchive = selected.any(SessionBrowserEntry::canArchive)
    val canRestore = selected.any(SessionBrowserEntry::canRestore)
    val canDelete = selected.any(SessionBrowserEntry::canDelete)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Recorded sessions", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onBack) { Text("Back") }
        }
        progressText?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            if (progressFraction == null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = { progressFraction.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        val primaryActions: @Composable () -> Unit = {
            val compact = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Button(onClick = onShareSelected, enabled = idle && canShare, contentPadding = compact) {
                    Text("Share ZIP")
                }
                Button(onClick = onShareNmeaSelected, enabled = idle && canShareNmea, contentPadding = compact) {
                    Text("Share NMEA")
                }
                OutlinedButton(
                    onClick = { confirmation = ConfirmationAction.DELETE },
                    enabled = idle && canDelete,
                    contentPadding = compact,
                ) { Text("Delete") }
            }
        }
        // On very short screens let the toolbar scroll rather than hide rows.
        val pinActions = LocalConfiguration.current.screenHeightDp >= 360 * LocalDensity.current.fontScale && idle
        if (pinActions) primaryActions()
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!pinActions) primaryActions()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${selected.size} selected",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { otherOperations = !otherOperations }) {
                    Text(if (otherOperations) "Hide other operations" else "Other operations")
                }
            }
            if (otherOperations) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = onSelectCurrent) { Text("Select current") }
                    OutlinedButton(onClick = onSelectRecordings) { Text("Select recordings") }
                    OutlinedButton(onClick = onSelectArchives) { Text("Select archives") }
                    OutlinedButton(onClick = onSelectAll, enabled = state.hasSelectableEntries) { Text(state.selectAllButtonLabel) }
                    OutlinedButton(onClick = onClearSelection) { Text("Clear") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = onReexportNmeaSelected, enabled = idle && canReexportNmea) { Text("Regenerate NMEA") }
                    if (offline.isNotEmpty()) {
                        Button(onClick = onRecoverExports, enabled = idle) {
                            Text(when {
                                offline.all { it.packedExports } -> "Restore exports"
                                offline.any { it.packedExports } -> "Restore / rebuild"
                                else -> "Rebuild JSON"
                            })
                        }
                    }
                    Button(onClick = onRegenerateRtklibSelected, enabled = idle && canRegenerateRtklib) { Text("Regenerate RTKLIB") }
                    Button(onClick = { confirmation = ConfirmationAction.ARCHIVE }, enabled = idle && canArchive) { Text("Archive") }
                    Button(onClick = { confirmation = ConfirmationAction.RESTORE }, enabled = idle && canRestore) { Text("Restore") }
                }
            }
            if (state.groups.isEmpty()) {
                Text(
                    text = "No recordings found in the configured storage yet.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            state.groups.forEach { group ->
                Text(group.title, style = MaterialTheme.typography.titleMedium)
                group.entries.forEach { entry ->
                    SessionRow(
                        entry = entry,
                        selected = entry.id in state.selectedIds,
                        selectionMode = selectionMode,
                        onToggle = { onToggle(entry.id) },
                        onCopyPath = { path -> onCopyPath(path) },
                    )
                }
            }
        }
    }

    confirmation?.let { action ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(action.title) },
            text = { Text(action.message(selected.count(action.predicate))) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmation = null
                        when (action) {
                            ConfirmationAction.ARCHIVE -> onArchiveSelected()
                            ConfirmationAction.RESTORE -> onRestoreSelected()
                            ConfirmationAction.DELETE -> onDeleteSelected()
                        }
                    },
                ) {
                    Text(action.confirmLabel)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmation = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun SessionRow(
    entry: SessionBrowserEntry,
    selected: Boolean,
    selectionMode: Boolean,
    onToggle: () -> Unit,
    onCopyPath: (String) -> Unit,
) {
    val pathToCopy = sessionPathCopyText(entry, selectionMode)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = pathToCopy != null) {
                pathToCopy?.let(onCopyPath)
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
                enabled = entry.canDelete,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = entry.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(entry.sizeBytes?.let(::formatBytes),
                        "Packed exports".takeIf { entry.packedExports }).joinToString(" | "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = entry.statusLabel,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

private enum class ConfirmationAction(
    val title: String,
    val confirmLabel: String,
    val predicate: (SessionBrowserEntry) -> Boolean,
) {
    ARCHIVE("Archive recordings?", "Archive", SessionBrowserEntry::canArchive),
    RESTORE("Restore archives?", "Restore", SessionBrowserEntry::canRestore),
    DELETE("Delete selected?", "Delete", SessionBrowserEntry::canDelete);

    fun message(count: Int): String =
        when (this) {
            ARCHIVE -> "Archive $count recording(s) into permanent ZIP files and remove the original folders after verification?"
            RESTORE -> "Restore $count archive(s) back into session folders and remove the ZIP files after verification?"
            DELETE -> "Delete $count selected item(s)? This cannot be undone."
        }
}

private fun formatBytes(bytes: Long): String =
    when {
        bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
        bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
        bytes >= 1_000 -> "%.1f kB".format(bytes / 1_000.0)
        else -> "$bytes B"
    }
