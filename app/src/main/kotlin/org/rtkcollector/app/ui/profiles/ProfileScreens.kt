package org.rtkcollector.app.ui.profiles

import android.content.ContextWrapper
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent as AndroidKeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.rtkcollector.app.secrets.StoredNtripPassword
import org.rtkcollector.app.R
import org.rtkcollector.app.ui.common.ProfileSingleLineTextField

private val ActiveProfileBackground = Color(0xFFE8F5E9)
private val ActiveProfileText = Color(0xFF145A18)
private val WarningOrange = Color(0xFFB26A00)
private val ReceiverFamilyOptions = listOf(
    EditableProfileOption("um980-n4", "Unicore UM980 / N4"),
    EditableProfileOption("ublox-m8p0", "u-blox M8P-0"),
    EditableProfileOption("ublox-m8p2", "u-blox M8P-2"),
    EditableProfileOption("ublox-m8t", "u-blox M8T"),
    EditableProfileOption("generic-nmea-rtcm", "Generic NMEA + RTCM"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSetListScreen(
    title: String,
    state: SettingsSetListState,
    onSelect: (String) -> Unit,
    onEdit: (String) -> Unit,
    onCopy: (String) -> Unit,
    onRename: (String, String) -> Boolean,
    onDelete: (String) -> Unit,
    onAdd: () -> Unit,
    onBack: () -> Unit,
    showManagementActions: Boolean = true,
    reorder: ProfileReorderBinding? = null,
) {
    ProfileListScreen(
        title = title,
        rows = state.rows,
        onSelect = onSelect,
        onEdit = onEdit,
        onCopy = onCopy,
        onRename = onRename,
        onDelete = onDelete,
        onAdd = onAdd,
        onBack = onBack,
        supportsSelection = true,
        showManagementActions = showManagementActions,
        reorder = reorder,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileListScreen(
    title: String,
    rows: List<ProfileListRow>,
    onSelect: (String) -> Unit,
    onEdit: (String) -> Unit,
    onCopy: (String) -> Unit,
    onRename: (String, String) -> Boolean,
    onDelete: (String) -> Unit,
    onAdd: () -> Unit,
    onBack: () -> Unit,
    supportsSelection: Boolean,
    showManagementActions: Boolean = true,
    reorder: ProfileReorderBinding? = null,
) {
    var orderDraft by remember { mutableStateOf<org.rtkcollector.app.profile.OrderDraft?>(null) }
    var renameTarget by remember { mutableStateOf<ProfileListRow?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ProfileListRow?>(null) }

    renameTarget?.let { row ->
        ProfileRenameDialog(
            row = row,
            value = renameText,
            onValueChange = { renameText = it },
            onSave = {
                if (onRename(row.id, profileRenameSaveName(renameText))) {
                    renameTarget = null
                    renameText = ""
                }
            },
            onDiscard = {
                renameTarget = null
                renameText = ""
            },
            onCancel = {
                renameTarget = null
            },
        )
    }

    deleteTarget?.let { row ->
        ProfileDeleteDialog(
            row = row,
            onConfirm = {
                onDelete(row.id)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                actions = {
                    if (reorder != null) {
                        ReorderButton(enabled = rows.count { !it.outsideFilter } > 1, onClick = { orderDraft = reorder.open() })
                    }
                    if (showManagementActions) {
                        TextButton(onClick = onAdd) {
                            Text("Add")
                        }
                    }
                },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("Back")
                    }
                },
            )
        },
    ) { padding ->
        if (rows.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text("No profiles yet.")
                if (showManagementActions) {
                    Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
                        Text("Add")
                    }
                }
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(rows.inPresentationOrder(reorder?.order.orEmpty()), key = { it.id }) { row ->
                ProfileListItem(
                    row = row,
                    supportsSelection = supportsSelection,
                    onSelect = onSelect,
                    onEdit = onEdit,
                    onCopy = onCopy,
                    onRename = {
                        renameTarget = row
                        renameText = row.name
                    },
                    onDelete = { deleteTarget = row },
                    showManagementActions = showManagementActions,
                )
            }
        }
    }
    val draft = orderDraft
    if (reorder != null && draft != null) {
        ReorderControls(draft, rows,
            onSave = { ids -> reorder.save(draft, ids).also { if (it) orderDraft = null } },
            onReload = { orderDraft = reorder.open() },
            onCancel = { orderDraft = null },
        )
    }
}

@Composable
private fun ProfileListItem(
    row: ProfileListRow,
    supportsSelection: Boolean,
    onSelect: (String) -> Unit,
    onEdit: (String) -> Unit,
    onCopy: (String) -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    showManagementActions: Boolean,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = when (row.tone) {
                ProfileRowTone.WARNING -> MaterialTheme.colorScheme.errorContainer
                ProfileRowTone.APPLIED -> ActiveProfileBackground
                ProfileRowTone.MODIFIED,
                ProfileRowTone.DEFAULT -> MaterialTheme.colorScheme.surface
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(row.displayName, style = MaterialTheme.typography.titleSmall)
                    if (row.showFactoryBadge) {
                        BuiltInLabel()
                    }
                }
                row.distanceLabel?.let { Text(it, Modifier.padding(end = 8.dp),
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium) }
                if (supportsSelection && row.isSelected) {
                    ActiveLabel()
                }
            }

            val showUse = supportsSelection && !row.isSelected
            val showEdit = showManagementActions
            val showCopy = showManagementActions && row.canCopy
            val showRename = showManagementActions && row.canRename
            val showDelete = showManagementActions && row.canDelete
            if (row.displaySummary.isNotBlank()) {
                Text(
                    text = row.displaySummary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (row.hasWarning) {
                Text(
                    text = row.warningText ?: "Selection is outside the active device filter.",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (row.outsideFilter) MaterialTheme.colorScheme.onErrorContainer else WarningOrange,
                )
            }

            if (showUse || showEdit || showCopy || showRename || showDelete) {
                CompactProfileActions(
                    showUse = showUse,
                    showEdit = showEdit,
                    editEnabled = row.canViewDetails,
                    editLabel = row.editActionLabel,
                    showCopy = showCopy,
                    showRename = showRename,
                    showDelete = showDelete,
                    deleteLabel = profileDeleteActionLabel(row),
                    onUse = { onSelect(row.id) },
                    onEdit = { onEdit(row.id) },
                    onCopy = { onCopy(row.id) },
                    onRename = onRename,
                    onDelete = onDelete,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactProfileActions(
    showUse: Boolean,
    showEdit: Boolean,
    editEnabled: Boolean,
    editLabel: String,
    showCopy: Boolean,
    showRename: Boolean,
    showDelete: Boolean,
    deleteLabel: String,
    onUse: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (showUse) {
            Button(onClick = onUse) {
                Text("Use")
            }
        }
        if (showEdit) {
            OutlinedButton(onClick = onEdit, enabled = editEnabled) {
                Text(editLabel)
            }
        }
        if (showCopy) {
            OutlinedButton(onClick = onCopy) {
                Text("Copy")
            }
        }
        if (showRename) {
            OutlinedButton(onClick = onRename) {
                Text("Rename")
            }
        }
        if (showDelete) {
            OutlinedButton(onClick = onDelete) {
                Text(deleteLabel)
            }
        }
    }
}

@Composable
private fun ProfileRenameDialog(
    row: ProfileListRow,
    value: String,
    onValueChange: (String) -> Unit,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDiscard,
        title = { Text("Rename profile") },
        text = {
            ProfileSingleLineTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                label = "Profile name",
            )
        },
        confirmButton = {
            Button(
                onClick = onSave,
                enabled = canSaveProfileRename(row.name, value),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onDiscard,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text("Discard")
                }
                TextButton(onClick = onCancel) {
                    Text("Cancel")
                }
            }
        },
    )
}

@Composable
private fun ProfileDeleteDialog(
    row: ProfileListRow,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val action = profileDeleteActionLabel(row)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (row.isProtected) "Reset profile overrides" else "Delete profile") },
        text = {
            Text(
                if (row.isProtected) {
                    "Reset local overrides for ${row.displayName}?"
                } else {
                    "Delete ${row.displayName}? This cannot be undone."
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text(action)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

internal fun profileRenameSaveName(value: String): String = value.trim()

internal fun canSaveProfileRename(currentName: String, value: String): Boolean {
    val saveName = profileRenameSaveName(value)
    return saveName.isNotBlank() && saveName != currentName
}

internal fun profileDeleteActionLabel(row: ProfileListRow): String =
    if (row.isProtected && row.hasLocalOverrides) "Reset local overrides" else "Delete"

@Composable
private fun BuiltInLabel() {
    FactoryProfileBadge()
}

@Composable
internal fun FactoryProfileBadge(modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
        modifier = modifier,
    ) {
        Icon(painterResource(R.drawable.ic_factory_profile), contentDescription = "Built-in profile",
            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp).padding(1.dp))
    }
}

@Composable
internal fun ProfileSelectorDialog(
    title: String,
    rows: List<ProfileListRow>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    subtitle: String = "",
    emptyText: String = "No selectable profiles.",
    reorder: ProfileReorderBinding? = null,
    onNearbyStations: (() -> Unit)? = null,
    onResetSettings: ((String) -> Unit)? = null,
) {
    var orderDraft by remember { mutableStateOf<org.rtkcollector.app.profile.OrderDraft?>(null) }
    var resetTarget by remember { mutableStateOf<ProfileListRow?>(null) }
    val draft = orderDraft
    if (reorder != null && draft != null) {
        ReorderControls(draft, rows,
            onSave = { ids -> reorder.save(draft, ids).also { if (it) orderDraft = null } },
            onReload = { orderDraft = reorder.open() },
            onCancel = { orderDraft = null },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        dismissButton = { onNearbyStations?.let { TextButton(onClick = it) { Text("NTRIP switching") } } },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
        title = {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f))
                if (reorder != null) ReorderButton(enabled = rows.count { !it.outsideFilter && it.id != "__rtkcollector_upload_off__" } > 1,
                    onClick = { orderDraft = reorder.open() })
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (rows.isEmpty()) {
                    Text(emptyText)
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(rows.inPresentationOrder(reorder?.order.orEmpty()), key = { it.id }) { row ->
                            ProfileSelectorRow(row = row, onSelect = onSelect,
                                onReset = if (onResetSettings != null && row.canResetFactorySettings)
                                    ({ resetTarget = row }) else null)
                        }
                    }
                }
            }
        },
    )
    resetTarget?.let { row ->
        AlertDialog(
            onDismissRequest = { resetTarget = null },
            title = { Text("Reset settings set?") },
            text = { Text("Reset all local overrides for settings set ${row.name}?") },
            confirmButton = { TextButton(onClick = {
                resetTarget = null
                if (rows.singleOrNull { it.id == row.id }?.canResetFactorySettings == true) {
                    onResetSettings?.invoke(row.id)
                }
            }) { Text("Reset settings set") } },
            dismissButton = { TextButton(onClick = { resetTarget = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ProfileSelectorRow(
    row: ProfileListRow,
    onSelect: (String) -> Unit,
    onReset: (() -> Unit)?,
) {
    val background = if (row.isSelected) ActiveProfileBackground else MaterialTheme.colorScheme.surface
    val foreground = if (row.isSelected) ActiveProfileText else MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect(row.id) },
        color = background,
        shape = MaterialTheme.shapes.small,
        tonalElevation = if (row.isSelected) 0.dp else 1.dp,
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = row.displayName,
                    color = if (row.hasWarning && !row.isSelected) WarningOrange else foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                row.warningText?.let { warning ->
                    Text(warning, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall)
                }
                row.appliedChoicesLabel?.let { label ->
                    Text(label, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            row.distanceLabel?.let { Text(it, Modifier.padding(end = 8.dp),
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium) }
            if (row.isSelected) {
                ActiveLabel()
            }
            if (row.showFactoryBadge) BuiltInLabel()
            if (onReset != null) ResetLocalOverridesButton(row.name, onReset)
        }
    }
}

@Composable
internal fun ResetLocalOverridesButton(name: String, onReset: () -> Unit, modifier: Modifier = Modifier,
    glyphModifier: Modifier = Modifier) {
    IconButton(onClick = onReset, modifier = modifier.semantics {
        contentDescription = "Reset local overrides for $name"
    }) {
        Icon(painterResource(R.drawable.ic_rc23_reset), contentDescription = null,
            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp).then(glyphModifier))
    }
}

@Composable
private fun ActiveLabel() {
    Surface(
        color = ActiveProfileText,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = "Active",
            color = Color.White,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileDetailScreen(
    title: String,
    values: Map<String, String>,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            values.forEach { (key, value) ->
                OutlinedTextField(
                    value = "$key: $value",
                    onValueChange = {},
                    readOnly = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(key) },
                )
            }
            if (values.isEmpty()) {
                Text("No fields to display.")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProfileEditorScreen(
    data: ProfileEditorData,
    onBack: () -> Unit,
    onSave: (Map<String, String>) -> Unit,
    actions: List<ProfileEditorAction> = emptyList(),
    readSavedPassword: (() -> StoredNtripPassword)? = null,
    onValidationFinding: (ProfileEditorFinding) -> Unit = {},
    onSavedPasswordUnavailable: () -> Unit = {},
) {
    val activeActions = if (data.readOnly) emptyList() else actions
    val destructiveActions = activeActions.filter { it.destructive }
    val utilityActions = activeActions.filterNot { it.destructive }
    var values by remember {
        mutableStateOf(data.fields.associate { it.key to it.value })
    }
    var visibleSecrets by remember { mutableStateOf(emptySet<String>()) }
    var revealingSavedPassword by remember(data) { mutableStateOf(false) }
    var expandedOptions by remember { mutableStateOf(emptySet<String>()) }
    var manualMountpoint by remember { mutableStateOf(false) }
    var showUnsavedPrompt by remember { mutableStateOf(false) }
    var pendingDestructiveAction by remember { mutableStateOf<ProfileEditorAction?>(null) }
    val runtimeFields = data.fields
        .map { field -> field.withRuntimeProfileValidation(values) }
        .filterNot { it.hidden }
        .map { field -> if (data.readOnly) field.copy(readOnly = true) else field }
    val findings = runtimeFields.mapNotNullTo(mutableSetOf()) { it.validationFinding }
    val transitions = remember { ProfileEditorFindingTransitions() }
    val reportFinding by rememberUpdatedState(onValidationFinding)
    LaunchedEffect(findings) {
        if (findings.isNotEmpty()) delay(400L)
        transitions.accept(findings, reportFinding)
    }
    val offerExample = data.offerEurefExample && !data.readOnly
    val example = if (offerExample) eurefExample(values) else null
    val needsAccount = offerExample && needsEurefCredentials(values)
    val editorCanSave = !data.readOnly && !needsAccount && canSaveProfileEditor(runtimeFields)
    val savedFingerprint = remember(data.fields) {
        profileEditorFingerprint(data.fields.associate { it.key to it.value })
    }
    val unsavedState = UnsavedEditorState(
        savedFingerprint = savedFingerprint,
        currentFingerprint = profileEditorFingerprint(values),
    )
    val saveValues = {
        if (editorCanSave) {
            onSave(profileEditorSubmissionValues(data.fields, values))
        }
    }
    val leaveEditor = {
        transitions.accept(findings, reportFinding)
        if (data.readOnly || unsavedState.canLeaveWithoutPrompt) {
            onBack()
        } else {
            showUnsavedPrompt = true
        }
    }
    fun runAction(action: ProfileEditorAction) {
        transitions.accept(findings, reportFinding)
        action.onClickWithValues?.invoke(profileEditorSubmissionValues(data.fields, values)) ?: action.onClick()
    }
    BackHandler(onBack = leaveEditor)
    if (revealingSavedPassword && readSavedPassword != null) {
        SavedPasswordDialog(readSavedPassword, onSavedPasswordUnavailable) { revealingSavedPassword = false }
    }
    if (showUnsavedPrompt) {
        AlertDialog(
            onDismissRequest = { showUnsavedPrompt = false },
            title = { Text("Unsaved changes") },
            text = { Text("Save changes before leaving this profile editor?") },
            confirmButton = {
                TextButton(
                    enabled = editorCanSave,
                    onClick = {
                        showUnsavedPrompt = false
                        saveValues()
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            showUnsavedPrompt = false
                            onBack()
                        },
                    ) {
                        Text("Discard")
                    }
                    TextButton(onClick = { showUnsavedPrompt = false }) {
                        Text("Cancel")
                    }
                }
            },
        )
    }
    pendingDestructiveAction?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingDestructiveAction = null },
            title = { Text(action.warningTitle ?: action.label) },
            text = {
                Text(action.warningBody ?: "Confirm ${action.label.lowercase()} for this profile?")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDestructiveAction = null
                        runAction(action)
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = if (action.destructive) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    ),
                ) {
                    Text(action.confirmLabel)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDestructiveAction = null }) {
                    Text("Cancel")
                }
            },
        )
    }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(data.title) },
                    navigationIcon = {
                        TextButton(onClick = leaveEditor) {
                            Text("Back")
                        }
                    },
                    actions = {
                        if (!data.readOnly) {
                            Button(
                                onClick = saveValues,
                                enabled = editorCanSave,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF2E7D32),
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Save")
                            }
                            TextButton(
                                onClick = onBack,
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error,
                                ),
                            ) {
                                Text("Discard")
                            }
                        }
                        destructiveActions.forEach { action ->
                            TextButton(
                                onClick = {
                                    pendingDestructiveAction = action
                                },
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error,
                                ),
                            ) {
                                Text(action.label)
                            }
                        }
                    },
                )
                if (utilityActions.isNotEmpty()) {
                    Surface(
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            utilityActions.forEach { action ->
                                TextButton(
                                    onClick = {
                                        if (action.warningTitle != null || action.warningBody != null) {
                                            pendingDestructiveAction = action
                                        } else {
                                            runAction(action)
                                        }
                                    },
                                ) {
                                    Text(action.label)
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (example != null) {
                item(key = "euref-example") {
                    OutlinedButton(onClick = { values = example }) { Text("Use EUREF-IP example") }
                }
            }
            if (needsAccount) {
                item(key = "euref-account") {
                    Text("Enter your own EUREF-IP username and password. Register at register.rtcm-ntrip.org, then save before refreshing mountpoints.",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            data.warningText?.takeIf(String::isNotBlank)?.let { warning ->
                item(key = "profile-warning") {
                    Text(
                        text = warning,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            items(runtimeFields, key = { it.key }) { field ->
                if (field.boolean) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Checkbox(
                            checked = field.value.equals("true", ignoreCase = true),
                            onCheckedChange = { checked ->
                                values = updatedNtripSecurityEditorValues(values, field.key, checked.toString())
                            },
                            enabled = !field.readOnly,
                        )
                        Text(
                            field.label,
                            modifier = Modifier.weight(1f),
                            color = if (field.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    ProfileFieldError(field)
                } else if (field.readOnlyList.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(field.label, style = MaterialTheme.typography.labelLarge)
                        field.readOnlyList.forEach { item ->
                            Text(item, style = MaterialTheme.typography.bodyMedium)
                        }
                        ProfileFieldError(field)
                    }
                } else if (field.editorOptions().isNotEmpty() && (field.key != "mountpoint" || !manualMountpoint)) {
                    val optionItems = field.editorOptions()
                    val expanded = field.key in expandedOptions && !field.readOnly
                    val selected = optionItems.firstOrNull { it.value == field.value }
                    val selectedLabel = selected?.label ?: field.value
                    ExposedDropdownMenuBox(
                        expanded = expanded,
                        onExpandedChange = {
                            if (!field.readOnly) {
                                expandedOptions = if (expanded) {
                                    expandedOptions - field.key
                                } else {
                                    expandedOptions + field.key
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedTextField(
                            value = selectedLabel,
                            onValueChange = {},
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !field.readOnly),
                            label = { Text(field.label) },
                            readOnly = true,
                            singleLine = true,
                            trailingIcon = {
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    if (selected?.factoryProfile == true) FactoryProfileBadge()
                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                                }
                            },
                            isError = field.hasError,
                        )
                        ExposedDropdownMenu(
                            expanded = expanded,
                            onDismissRequest = { expandedOptions = expandedOptions - field.key },
                        ) {
                            if (field.key == "mountpoint") DropdownMenuItem(
                                text = { Text("Enter mountpoint manually") },
                                onClick = {
                                    manualMountpoint = true
                                    expandedOptions = expandedOptions - field.key
                                },
                            )
                            optionItems.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                Text(option.label, Modifier.weight(1f, fill = false))
                                                if (option.factoryProfile) FactoryProfileBadge()
                                            }
                                            option.disabledExplanation?.takeIf { !option.enabled }?.let { explanation ->
                                                Text(explanation, style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    },
                                    onClick = {
                                        values = updatedNtripSecurityEditorValues(values, field.key, option.value)
                                        expandedOptions = expandedOptions - field.key
                                    },
                                    enabled = option.enabled,
                                )
                            }
                        }
                    }
                    ProfileFieldError(field)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(field.label, style = MaterialTheme.typography.labelLarge)
                        if (field.key == "mountpoint" && field.optionItems.isNotEmpty() && !field.readOnly) {
                            TextButton(onClick = { manualMountpoint = false }) { Text("Choose from sourcetable") }
                        }
                        if (field.hasSavedCredential) {
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text("Password saved", style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.weight(1f))
                                if (readSavedPassword != null) {
                                    TextButton(onClick = { revealingSavedPassword = true }) { Text("Show saved password") }
                                }
                            }
                        }
                        if (field.multiline) {
                            ScriptTextField(
                                value = field.value,
                                onValueChange = { value ->
                                    values = updatedNtripSecurityEditorValues(values, field.key, value)
                                },
                                readOnly = field.readOnly,
                                isError = field.hasError,
                            )
                        } else {
                            ProfileSingleLineTextField(
                                value = field.value,
                                onValueChange = { value ->
                                    if (field.secret && value.isEmpty()) visibleSecrets = visibleSecrets - field.key
                                    values = updatedNtripSecurityEditorValues(values, field.key, value)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                readOnly = field.readOnly,
                                isError = field.hasError,
                                secretHidden = field.secret && field.key !in visibleSecrets,
                                secret = field.secret,
                            )
                            if (field.secret && field.value.isNotEmpty()) {
                                TextButton(
                                    onClick = {
                                        visibleSecrets = if (field.key in visibleSecrets) {
                                            visibleSecrets - field.key
                                        } else {
                                            visibleSecrets + field.key
                                        }
                                    },
                                ) {
                                    Text(if (field.key in visibleSecrets) "Hide typed password" else "Show typed password")
                                }
                            }
                        }
                        ProfileFieldError(field)
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedPasswordDialog(read: () -> StoredNtripPassword, onUnavailable: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<LifecycleOwner>().firstOrNull()?.lifecycle
    }
    val dismiss by rememberUpdatedState(onDismiss)
    val reportUnavailable by rememberUpdatedState(onUnavailable)
    var result by remember { mutableStateOf<StoredNtripPassword?>(null) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                result = null
                dismiss()
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(lifecycle) {
        if (lifecycle == null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            dismiss()
            return@LaunchedEffect
        }
        val password = withContext(Dispatchers.IO) { runCatching(read).getOrDefault(StoredNtripPassword.Unreadable) }
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            dismiss()
            return@LaunchedEffect
        }
        result = password
        if (password == StoredNtripPassword.Unreadable || password == StoredNtripPassword.Missing) {
            runCatching { reportUnavailable() }
        }
        delay(30_000L)
        result = null
        dismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Saved password") },
        text = {
            Text(when (val password = result) {
                null -> "Reading saved password..."
                StoredNtripPassword.Missing -> "No saved password for this profile."
                StoredNtripPassword.Unreadable -> "The saved password cannot be read. Enter a replacement to repair it."
                is StoredNtripPassword.Available -> password.value
            }, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Hide") } },
    )
}

@Composable
private fun ScriptTextField(
    value: String,
    onValueChange: (String) -> Unit,
    readOnly: Boolean,
    isError: Boolean = false,
) {
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val focusManager = LocalFocusManager.current
    var savedSelection by remember { mutableStateOf(value.length to value.length) }
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val backgroundColor = MaterialTheme.colorScheme.surface.toArgb()
    val borderColor = if (isError) {
        MaterialTheme.colorScheme.error.toArgb()
    } else {
        MaterialTheme.colorScheme.outline.toArgb()
    }
    AndroidView(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 112.dp),
        factory = { context ->
            EditText(context).apply {
                val density = context.resources.displayMetrics.density
                setPadding(
                    (12 * density).toInt(),
                    (10 * density).toInt(),
                    (12 * density).toInt(),
                    (10 * density).toInt(),
                )
                setText(value)
                setSingleLine(false)
                minLines = 4
                gravity = Gravity.TOP or Gravity.START
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                imeOptions = EditorInfo.IME_ACTION_NONE
                typeface = Typeface.MONOSPACE
                textSize = 14f
                setHorizontallyScrolling(false)
                isHorizontalScrollBarEnabled = false
                fun saveSelection() {
                    savedSelection = selectionStart.coerceAtLeast(0) to selectionEnd.coerceAtLeast(0)
                }
                fun restoreSelection() {
                    val start = savedSelection.first.coerceIn(0, text.length)
                    val end = savedSelection.second.coerceIn(0, text.length)
                    setSelection(start, end)
                }
                setOnKeyListener { _, keyCode, event ->
                    if (keyCode == AndroidKeyEvent.KEYCODE_TAB && event.action == AndroidKeyEvent.ACTION_DOWN) {
                        saveSelection()
                        focusManager.moveFocus(
                            if (event.isShiftPressed) {
                                FocusDirection.Previous
                            } else {
                                FocusDirection.Next
                            },
                        )
                        true
                    } else {
                        false
                    }
                }
                setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) {
                        restoreSelection()
                    } else {
                        saveSelection()
                    }
                }
                addTextChangedListener(
                    object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                        override fun afterTextChanged(s: Editable?) {
                            val next = s?.toString().orEmpty()
                            if (next != value) {
                                latestOnValueChange(next)
                            }
                        }
                    },
                )
            }
        },
        update = { view ->
            view.setTextColor(textColor)
            view.backgroundTintList = null
            view.background = GradientDrawable().apply {
                val density = view.resources.displayMetrics.density
                setColor(backgroundColor)
                cornerRadius = 4 * density
                setStroke((1 * density).toInt().coerceAtLeast(1), borderColor)
            }
            view.isEnabled = true
            view.isFocusable = !readOnly
            view.isFocusableInTouchMode = !readOnly
            view.isCursorVisible = !readOnly
            view.setTextIsSelectable(readOnly)
            if (view.text.toString() != value) {
                savedSelection = savedSelection.first.coerceIn(0, value.length) to
                    savedSelection.second.coerceIn(0, value.length)
                view.setText(value)
                view.setSelection(savedSelection.first, savedSelection.second)
            }
        },
    )
}

@Composable
private fun ProfileFieldError(field: EditableProfileField) {
    if (field.hasError) {
        Text(
            text = "! ${field.errorText}",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelSmall,
        )
    } else if (field.hasHelper) {
        Text(
            text = field.helperText.orEmpty(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

private fun EditableProfileField.editorOptions(): List<EditableProfileOption> =
    optionItems.ifEmpty {
        if (key == "receiverFamily") {
            ReceiverFamilyOptions
        } else {
            emptyList()
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NtripMountpointScreen(
    initialState: NtripMountpointEditorState,
    onBack: () -> Unit,
    onSave: (String) -> Unit,
) {
    var state by remember { mutableStateOf(initialState) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("NTRIP mountpoint") },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ProfileSingleLineTextField(
                value = state.mountpointText,
                onValueChange = { state = state.copy(mountpointText = it) },
                modifier = Modifier.fillMaxWidth(),
                label = "Mountpoint",
            )
            Button(
                onClick = { onSave(state.mountpointText.trim()) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Save mountpoint")
            }
            state.availableMountpoints.forEach { mountpoint ->
                OutlinedButton(
                    onClick = { state = state.selectMountpoint(mountpoint) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(mountpoint)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SimpleSettingsScreen(
    title: String,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text("$title settings are managed through native profile configuration.")
        }
    }
}
