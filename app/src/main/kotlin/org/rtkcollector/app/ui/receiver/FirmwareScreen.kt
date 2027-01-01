package org.rtkcollector.app.ui.receiver

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rtkcollector.app.console.consoleBaudRates
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.operatorFailureCause
import org.rtkcollector.app.diagnostics.reportOperatorDecision
import org.rtkcollector.app.profile.UsbBaudProfile
import org.rtkcollector.app.receiver.FirmwareArchive
import org.rtkcollector.app.receiver.FirmwareArchiveOutcome
import org.rtkcollector.app.receiver.FirmwareProtocol
import org.rtkcollector.app.receiver.FirmwareVersion
import org.rtkcollector.app.receiver.Um980ListedFirmware
import org.rtkcollector.app.receiver.queryFirmware
import org.rtkcollector.app.ui.usb.FirmwarePort
import org.rtkcollector.core.transport.SerialTransport

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FirmwareScreen(
    family: String,
    profile: UsbBaudProfile?,
    deviceName: String?,
    port: FirmwarePort?,
    multiple: Boolean,
    busy: Boolean,
    current: () -> Boolean,
    ensurePermission: () -> Boolean,
    createPort: (Int) -> SerialTransport,
    onArchiveUpdate: (Um980ListedFirmware?) -> Unit,
    onBack: () -> Unit,
    report: (OperatorDiagnostic) -> Boolean = { false },
) {
    val scope = rememberCoroutineScope()
    val browser = LocalUriHandler.current
    val rates = profile?.let { consoleBaudRates(it.profileBaud, it.serialBaud) }.orEmpty()
    var baud by remember(profile) { mutableStateOf(rates.firstOrNull()) }
    val protocol = remember(family) { FirmwareProtocol.forFamily(family) }
    var confirmed by remember { mutableStateOf(false) }
    val bridge = port == FirmwarePort.FTDI || port == FirmwarePort.BRIDGE
    val unavailable = when {
        busy -> "Stop recording before querying the receiver."
        profile == null || family.isBlank() -> "Select USB/baud and init/shutdown profiles first."
        protocol == null -> "Firmware queries are not supported for this receiver profile."
        multiple -> "Multiple receivers match. Connect just one or select a specific USB profile."
        deviceName == null -> "Selected USB receiver is disconnected."
        port == null -> "Unrecognized USB device. No firmware query sent."
        port == FirmwarePort.NATIVE_UBLOX && !family.contains("blox", true) && !family.contains("f9p", true) ->
            "This USB receiver requires a u-blox profile."
        else -> null
    }
    var reading by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var failure by remember(baud) { mutableStateOf<String?>(null) }
    var result by remember(baud) { mutableStateOf<FirmwareVersion?>(null) }
    var comparison by remember(baud) { mutableStateOf<String?>(null) }
    // A native open can itself block in cleanup before the normal close callback.
    LaunchedEffect(reading, closing) {
        if (reading) {
            kotlinx.coroutines.delay(if (closing) 1_000L else 5_000L)
            if (reading && current()) {
                reportOperatorDecision(report, DiagnosticCode.FIRMWARE_QUERY_UNAVAILABLE,
                    DiagnosticSeverity.WARNING, DiagnosticCause.TIMEOUT)
                failure = if (closing) "Waiting for USB close. Reconnect the adapter if this persists."
                else "Waiting for USB. Reconnect the adapter if this persists."
            }
        }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Firmware") }, navigationIcon = {
            TextButton(onClick = onBack) { Text("Back") }
        })
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (family.isNotBlank()) Text(family, style = MaterialTheme.typography.titleMedium)
            deviceName?.let { Text(it) }
            if (profile != null && port == FirmwarePort.FTDI) {
                Text("Host baud · ${profile.name}", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rates.forEach { rate ->
                        FilterChip(selected = baud == rate, enabled = !reading && !checking && !busy,
                            onClick = { baud = rate }, label = { Text(rate.toString()) })
                    }
                }
            }
            if (port == FirmwarePort.BRIDGE) Text("This adapter uses its existing speed. Host baud is not configured.")
            if (bridge && unavailable == null) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = confirmed, onCheckedChange = { confirmed = it }, enabled = !reading && !checking)
                    Text("This USB adapter is connected to my $family receiver.")
                }
            }
            unavailable?.let { Text(it) }
            Button(enabled = unavailable == null && (!bridge || confirmed) && !reading && !checking, onClick = {
                val rate = baud ?: return@Button
                reading = true
                result = null
                comparison = null
                failure = null
                scope.launch {
                    try {
                        if (!current() || !ensurePermission()) return@launch
                        val version = withContext(Dispatchers.IO) {
                            queryFirmware(family, { isActive && current() }, { createPort(rate) },
                                onClosing = { closing = true })
                        }
                        if (current()) {
                            result = version
                            failure = null
                            onArchiveUpdate(null)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        reportOperatorDecision(report, DiagnosticCode.FIRMWARE_QUERY_FAILED, DiagnosticSeverity.ERROR,
                            operatorFailureCause(error))
                        if (current()) failure = error.message ?: "Could not read the firmware version."
                    } finally {
                        closing = false
                        reading = false
                    }
                }
            }) { Text(if (reading) "Reading version..." else "Get firmware version") }
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            result?.let { installed ->
                Text("${installed.model} · ${installed.version}", style = MaterialTheme.typography.titleMedium)
                if (protocol?.unicore == true && installed.model == "UM980") {
                    OutlinedButton(enabled = !checking, onClick = {
                        checking = true
                        comparison = null
                        scope.launch {
                            try {
                                if (!current()) return@launch
                                val listing = withContext(Dispatchers.IO) {
                                    FirmwareArchive.check(installed.version).also { result ->
                                        when (result.outcome) {
                                            FirmwareArchiveOutcome.LOOKUP_FAILED -> reportOperatorDecision(report,
                                                DiagnosticCode.FIRMWARE_ARCHIVE_LOOKUP_FAILED, DiagnosticSeverity.ERROR,
                                                DiagnosticCause.UNAVAILABLE)
                                            FirmwareArchiveOutcome.COMPARISON_UNAVAILABLE -> reportOperatorDecision(report,
                                                DiagnosticCode.FIRMWARE_ARCHIVE_COMPARISON_UNAVAILABLE, DiagnosticSeverity.WARNING,
                                                DiagnosticCause.INVALID)
                                            FirmwareArchiveOutcome.COMPARED -> Unit
                                        }
                                    }
                                }
                                if (current()) {
                                    comparison = listing.message
                                    onArchiveUpdate(listing.update)
                                }
                            } finally {
                                checking = false
                            }
                        }
                    }) { Text(if (checking) "Checking..." else "Check firmware archive") }
                    comparison?.let { Text(it) }
                    Text("Third-party archive on GitHub. Verify compatibility with your supplier before using UPrecise to upgrade.")
                    TextButton(onClick = {
                        runCatching { browser.openUri(FirmwareArchive.LINK) }.onFailure {
                            reportOperatorDecision(report, DiagnosticCode.FIRMWARE_LINK_FAILED, DiagnosticSeverity.ERROR,
                                operatorFailureCause(it))
                            failure = "No browser available to open the archive."
                        }
                    }) { Text("Open UM980 archive") }
                }
            }
        }
    }
}
