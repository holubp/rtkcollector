package org.rtkcollector.app.ui.console

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rtkcollector.app.console.DeviceConsoleConnectionStatus
import org.rtkcollector.app.console.DeviceConsoleController
import org.rtkcollector.app.console.DeviceConsoleLineEnding
import org.rtkcollector.app.console.DeviceConsoleState
import org.rtkcollector.app.console.consoleBaudRates
import org.rtkcollector.app.profile.CommandProfile
import org.rtkcollector.app.profile.UsbBaudProfile

private data class DeviceConsoleOption(val id: String, val label: String)

private fun List<DeviceConsoleOption>.orderedForDisplay(order: List<String>): List<DeviceConsoleOption> {
    val byId = associateBy { it.id }
    return org.rtkcollector.app.profile.reconcileDisplayOrder(order, map { it.id }).map(byId::getValue)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceConsoleScreen(
    recordingActive: Boolean,
    deviceFilterLabel: String,
    usbProfiles: List<UsbBaudProfile>,
    commandProfiles: List<CommandProfile>,
    usbDisplayOrder: List<String> = emptyList(),
    commandDisplayOrder: List<String> = emptyList(),
    defaultUsbId: String?,
    defaultCommandId: String?,
    inputText: String,
    onInputChange: (String) -> Unit,
    createController: (UsbBaudProfile, Int, (DeviceConsoleState) -> Unit) -> DeviceConsoleController,
    onConnectFailure: (UsbBaudProfile, Throwable) -> Unit,
    onBack: () -> Unit,
    onCopyFailure: (Throwable) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var usbId by rememberSaveable(defaultUsbId) { mutableStateOf(defaultUsbId) }
    var commandId by rememberSaveable(defaultCommandId) { mutableStateOf(defaultCommandId) }
    var ending by rememberSaveable { mutableStateOf(DeviceConsoleLineEnding.CRLF) }
    val usb = usbProfiles.singleOrNull { it.id == usbId }
    val command = commandProfiles.singleOrNull { it.id == commandId }
    val rates = usb?.let { consoleBaudRates(it.profileBaud, it.serialBaud) }.orEmpty()
    var baud by remember(usb) { mutableStateOf(rates.firstOrNull()) }
    var state by remember(usb, baud) { mutableStateOf(DeviceConsoleState()) }
    val controller = remember(usb, baud) {
        usb?.let { createController(it, checkNotNull(baud)) { next -> state = next } }
    }
    DisposableEffect(controller) { onDispose { controller?.dispose() } }
    var busy by remember { mutableStateOf(false) }
    val idle = state.status == DeviceConsoleConnectionStatus.DISCONNECTED && !busy
    val canSend = !busy && !recordingActive && state.connected && controller != null
    fun runIo(action: () -> Result<Unit>, failed: (Throwable) -> Unit = {}) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action() }.onFailure(failed)
            } finally { busy = false }
        }
    }
    LaunchedEffect(controller, recordingActive, state.connected, state.paused) {
        if (controller == null || !state.connected) return@LaunchedEffect
        if (recordingActive) {
            withContext(Dispatchers.IO) { controller.disconnect() }
        } else if (!state.paused) {
            while (true) {
                delay(250)
                controller.refreshOutput()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Device console") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
                actions = {
                    TextButton(onClick = {
                        if (controller != null && usb != null) {
                            runIo(controller::connect) { error -> onConnectFailure(usb, error) }
                        }
                    }, enabled = !recordingActive && idle && controller != null) { Text("Connect") }
                    TextButton(onClick = {
                        runIo({ controller?.disconnect(); Result.success(Unit) })
                    }, enabled = state.connected && !busy) { Text("Disconnect") }
                },
            )
        },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .heightIn(min = maxOf(480.dp, maxHeight)).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (recordingActive) {
                    Text("Stop recording before opening the device console.", color = MaterialTheme.colorScheme.error)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ConsoleDropdown(
                        label = "USB/baud",
                        value = usb?.name ?: "Select",
                        options = usbProfiles.map { DeviceConsoleOption(it.id, it.name) }.orderedForDisplay(usbDisplayOrder),
                        onSelect = { usbId = it },
                        enabled = idle,
                        modifier = Modifier.weight(1f),
                    )
                    ConsoleDropdown(
                        label = "Host baud",
                        value = baud?.toString() ?: "n/a",
                        options = rates.map { DeviceConsoleOption(it.toString(), it.toString()) },
                        onSelect = { baud = it.toInt() },
                        enabled = idle && rates.size > 1,
                        modifier = Modifier.weight(1f),
                    )
                    ConsoleDropdown(
                        label = "Line ending",
                        value = ending.label,
                        options = DeviceConsoleLineEnding.entries.map { DeviceConsoleOption(it.name, it.label) },
                        onSelect = { ending = DeviceConsoleLineEnding.valueOf(it) },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ConsoleDropdown(
                        label = "Init profile ($deviceFilterLabel)",
                        value = command?.name ?: "Select",
                        options = commandProfiles.map { DeviceConsoleOption(it.id, it.name) }.orderedForDisplay(commandDisplayOrder),
                        onSelect = { commandId = it },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    )
                    ConsoleDropdown(
                        label = "Buffer",
                        value = bufferLabel(state.bufferLimitBytes),
                        options = listOf(
                            DeviceConsoleOption("262144", "256 KB"),
                            DeviceConsoleOption("1048576", "1 MB"),
                            DeviceConsoleOption("4194304", "4 MB"),
                        ),
                        onSelect = { controller?.setBufferLimit(it.toInt()) },
                        enabled = controller != null,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = {
                        if (command != null && controller != null) {
                            val selectedEnding = ending
                            runIo({ controller.sendInit(command.receiverFamily, command.initScript,
                                command.runtimeScript, selectedEnding) })
                        }
                    }, enabled = canSend && command != null) { Text("Send init") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    Text("${baud ?: "-"} baud  RX ${state.receivedBytes} B  TX ${state.sentBytes} B",
                        style = MaterialTheme.typography.bodySmall)
                    if (state.paused) {
                        TextButton(onClick = { controller?.page(state.pageIndex + 1) },
                            enabled = state.pageIndex + 1 < state.pageCount) { Text("Older") }
                        Text("${state.pageIndex + 1}/${state.pageCount}")
                        TextButton(onClick = { controller?.page(state.pageIndex - 1) },
                            enabled = state.pageIndex > 0) { Text("Newer") }
                    }
                }
                val scroll = rememberScrollState()
                LaunchedEffect(state.receivedBytes, state.pageIndex, state.paused) {
                    scroll.scrollTo(if (state.paused) 0 else scroll.maxValue)
                }
                SelectionContainer(modifier = Modifier.weight(1f).heightIn(min = 100.dp).fillMaxWidth()) {
                    Text(
                        text = state.output,
                        modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(8.dp),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedTextField(
                    value = inputText,
                    onValueChange = onInputChange,
                    label = { Text("Command input") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
                    minLines = 2,
                    maxLines = 5,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    Button(onClick = {
                        val selectedEnding = ending
                        if (controller != null) runIo({ controller.send(inputText, selectedEnding) })
                    }, enabled = canSend && inputText.isNotBlank()) { Text("Send") }
                    TextButton(onClick = { onInputChange("") }) { Text("Clear input") }
                    TextButton(onClick = { controller?.setPaused(!state.paused) }) {
                        Text(if (state.paused) "Resume output" else "Pause output")
                    }
                    TextButton(onClick = {
                        val output = state.output
                        runIo({
                            runCatching {
                                context.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText("RtkCollector device console output", output))
                            }
                        }) { failure ->
                            onCopyFailure(failure)
                            Toast.makeText(context, "Copy failed. Select a smaller section.", Toast.LENGTH_LONG).show()
                        }
                    }, enabled = !busy && state.output.isNotBlank()) { Text("Copy page") }
                    TextButton(onClick = { controller?.clearOutput() }, enabled = state.output.isNotBlank()) {
                        Text("Clear output")
                    }
                }
                state.lastError?.let { Text(text = it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConsoleDropdown(
    label: String,
    value: String,
    options: List<DeviceConsoleOption>,
    onSelect: (String) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = enabled && it }, modifier = modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = enabled)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        onSelect(option.id)
                        expanded = false
                    },
                )
            }
        }
    }
}

private fun bufferLabel(bytes: Int): String =
    when (bytes) {
        262_144 -> "256 KB"
        1_048_576 -> "1 MB"
        4_194_304 -> "4 MB"
        else -> "$bytes B"
    }
