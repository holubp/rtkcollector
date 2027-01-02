package org.rtkcollector.app.ui.dashboard

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalView
import android.os.Build
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.rtkcollector.app.R
import org.rtkcollector.app.alarms.TransferIncident
import org.rtkcollector.app.settings.WarningAreaSettings
import org.rtkcollector.app.ui.common.HelpOverlay
import org.rtkcollector.app.ui.common.HelpTopic
import org.rtkcollector.app.ui.common.TidyColors
import org.rtkcollector.app.ui.common.TidyMetricRow
import org.rtkcollector.app.ui.usb.homeStatus
import org.rtkcollector.core.correction.NtripTransportMode
import kotlinx.coroutines.delay
import kotlin.math.ceil

private val CompactSetupTileHeight = 46.dp
private val RailSetupItemHeight = 50.dp
private val DashboardCardHeaderHeight = 22.dp
private val DashboardMajorValueHeight = 36.dp
private val PositionMajorValueHeight = 42.dp
private val DashboardMetricRowHeight = 16.dp
private val DashboardSeparatorHeight = 4.dp
private val PositionDashboardCardHeight = 180.dp
private val FixDashboardCardHeight = 298.dp
private val RtklibDashboardCardHeight = 206.dp
private val SatelliteDashboardCardHeight = 150.dp
private val SatelliteMonitorFrequencyGap = 5.dp
private val SatelliteMonitorCellPadding = 5.dp
private val SatelliteMonitorCountGap = 4.dp
private val SatelliteMonitorBoxGap = 2.dp
private val SatelliteMonitorBoxBorder = 1.dp
private val SatelliteMonitorMinimumFill = 2.dp
private val CorrectionsDashboardCardHeight = 292.dp
private val CasterUploadDashboardCardHeight = 208.dp
private val RecordingDashboardCardHeight = 162.dp
private val SetupProfilesDashboardCardHeight = 160.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeDashboard(
    state: DashboardState,
    layoutPreference: DashboardLayoutPreference = DashboardLayoutPreference.default,
    distanceUnitPreference: DashboardDistanceUnitPreference = DashboardDistanceUnitPreference.default,
    satelliteMonitorThemePreference: SatelliteMonitorCardThemePreference = SatelliteMonitorCardThemePreference.default,
    setupExpandedPreference: Boolean = DefaultDashboardSetupExpanded,
    startInProgress: Boolean = false,
    receiverPresent: Boolean = false,
    factorySetupItems: Set<DashboardSetupItem> = emptySet(),
    usbCompatibilityWarning: String? = null,
    recordingReliabilityWarning: String? = null,
    loggingAdvisory: String? = null,
    externalWarnings: List<DashboardWarning> = emptyList(),
    retiredTransferIncidents: List<TransferIncident> = emptyList(),
    onExternalWarningAction: (DashboardWarning, WarningAction) -> Unit = { _, _ -> },
    onOpenLoggingSettings: () -> Unit = {},
    onOpenBatterySettings: () -> Unit = {},
    onSetupExpandedPreferenceChange: (Boolean) -> Unit = {},
    onPrimaryAction: () -> Unit,
    onMenu: () -> Unit,
    onNtrip: () -> Unit,
    onUsbPermission: () -> Unit,
    onMockGps: () -> Unit,
    onMockRecovery: (Long, Boolean) -> Unit = { _, _ -> },
    onWorkflow: () -> Unit,
    onSettingsSet: () -> Unit,
    onDevice: () -> Unit,
    onInitProfiles: () -> Unit,
    onUpload: () -> Unit,
    onStorage: () -> Unit,
    onSessions: () -> Unit,
    coordinateAveraging: CoordinateAveragingState = CoordinateAveragingState(),
    onStartCoordinateAveraging: (CoordinatePair, Double?) -> Unit = { _, _ -> },
    onStopCoordinateAveraging: () -> Unit = {},
    onUseCurrentCoordinateAsManualBase: (BaseCoordinateCandidate) -> Unit = {},
    onSatelliteMonitorDetails: () -> Unit = {},
    onCasterUploadDetails: () -> Unit = {},
) {
    var helpTopic by remember { mutableStateOf<HelpTopic?>(null) }
    var resetToken by remember { mutableStateOf<Long?>(null) }
    val context = LocalContext.current
    val graphicsContext = LocalGraphicsContext.current
    val view = LocalView.current
    val backdropLayer = remember(graphicsContext) { graphicsContext.createGraphicsLayer() }
    DisposableEffect(graphicsContext, backdropLayer) { onDispose { graphicsContext.releaseGraphicsLayer(backdropLayer) } }
    var hardwareAccelerated by remember(view) { mutableStateOf(view.isHardwareAccelerated) }
    DisposableEffect(view) {
        val refresh = Runnable { hardwareAccelerated = view.isHardwareAccelerated }
        val listener = object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) { v.post(refresh) }
            override fun onViewDetachedFromWindow(v: android.view.View) { hardwareAccelerated = false }
        }
        view.addOnAttachStateChangeListener(listener)
        view.post(refresh)
        onDispose { view.removeCallbacks(refresh); view.removeOnAttachStateChangeListener(listener) }
    }
    var dashboardOrigin by remember { mutableStateOf(Offset.Zero) }
    val blurAvailable = Build.VERSION.SDK_INT >= 31 && hardwareAccelerated
    val warningHeightPercent = remember(context) { WarningAreaSettings(context).heightPercent }
    val warnings = remember { DashboardWarnings() }
    val homeAdvisories = remember { HomeAdvisoryWarnings() }
    var restoredWarning by remember { mutableStateOf<WarningKey?>(null) }
    var warningsRevision by remember { mutableStateOf(0) }
    val copyErrorToClipboard = {
        state.errorClipboardText()?.let { text ->
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("RtkCollector error", text))
            Toast.makeText(context, "Error copied to clipboard", Toast.LENGTH_SHORT).show()
        }
        Unit
    }
    val errorSnapshot = DashboardErrorSnapshot(
        category = state.errorCategory,
        severity = state.errorSeverity,
        message = state.lastError,
    )
    var displayedErrorFingerprint by remember { mutableStateOf<String?>(null) }
    var errorFirstSeenAtMillis by remember { mutableStateOf(0L) }
    var errorNowMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    val currentErrorFingerprint = errorSnapshot.message?.takeIf { it.isNotBlank() }?.let {
        "${errorSnapshot.category}|${errorSnapshot.severity}|${state.errorTransferIncident}"
    }
    val setupNeedsAttention = state.status.requiresSetupAttention()
    val setupExpanded = effectiveDashboardSetupExpanded(setupExpandedPreference, state.status)
    val toggleSetupExpanded = {
        if (!setupNeedsAttention) {
            onSetupExpandedPreferenceChange(!setupExpandedPreference)
        }
    }

    LaunchedEffect(currentErrorFingerprint) {
        displayedErrorFingerprint = currentErrorFingerprint
        errorFirstSeenAtMillis = System.currentTimeMillis()
        errorNowMillis = errorFirstSeenAtMillis
    }
    LaunchedEffect(currentErrorFingerprint, errorFirstSeenAtMillis) {
        while (true) {
            delay(1_000)
            errorNowMillis = System.currentTimeMillis()
        }
    }
    val displayedError = if (
        displayedErrorFingerprint == currentErrorFingerprint &&
        errorSnapshot.shouldDisplay(errorNowMillis - errorFirstSeenAtMillis)
    ) {
        errorSnapshot
    } else {
        null
    }

    val warningInput = buildList {
        addAll(homeAdvisories.rows(usbCompatibilityWarning?.takeUnless { it == displayedError?.message },
            state.solutionOnlyStorage, recordingReliabilityWarning, loggingAdvisory))
        val recovery = state.mockGps.recoveryAction
        val recoveryToken = state.mockGps.recoveryToken
        if (state.mockGps.cleanupPending || recoveryToken != null && recovery in setOf("RETRY_CLEANUP", "RESET")) {
            add(DashboardWarning(WarningKey(0, "mock", recoveryToken ?: 0),
                if (state.mockGps.permissionRequired) "Select mock location app in Developer options to finish cleanup"
                else "Mock GPS cleanup pending",
                actions = buildList {
                    if (recoveryToken != null && recovery in setOf("RETRY_CLEANUP", "RESET"))
                        add(WarningAction.Firmware(if (recovery == "RESET") "Reset mock GPS" else "Retry cleanup"))
                    add(WarningAction.Hide)
                }))
        }
        addAll(mergeSolutionSavingWarning(externalWarnings, state.solutionSavingGeneration,
            state.solutionSavingFailed, state.failedSolutionFiles))
    }.let {
        mergeTransferErrorWarning(it, errorSnapshot, displayedError != null, state.errorTransferIncident, retiredTransferIncidents)
    }
    val visibleWarnings = remember(warningsRevision, warningInput) {
        warnings.update(warningInput)
        warnings.visible
    }

    val warningBulk = remember(warningsRevision, warningInput) { warnings.bulk() }

    Scaffold(
        topBar = {
            HomeHeader(state, startInProgress, receiverPresent, onMockGps, onMenu)
        },
        bottomBar = {
            BottomActionBar(
                state = state,
                startInProgress = startInProgress,
                onPrimaryAction = onPrimaryAction,
                onNtrip = onNtrip,
                onUsbPermission = onUsbPermission,
                bulk = warningBulk,
                sounding = visibleWarnings.any { it.ackToken != null && WarningAction.Ack in it.actions } ||
                    warningInput.any { it.ackToken != null && WarningAction.Ack in it.actions },
                onMinimize = { keys -> warnings.minimize(keys); warningsRevision++ },
                onRestore = { keys -> restoredWarning = warnings.restore(keys); warningsRevision++ },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val availableWidthDp = maxWidth.value.toInt()
                val availableHeightDp = maxHeight.value.toInt()
                val useRailLayout = shouldUseRailDashboard(
                    layoutPreference = layoutPreference,
                    availableWidthDp = availableWidthDp,
                    availableHeightDp = availableHeightDp,
                )
                val density = LocalDensity.current
                val warningClearance = with(density) {
                    val contentHeight = maxHeight.roundToPx()
                    val usableHeight = (maxHeight + padding.calculateTopPadding() + padding.calculateBottomPadding()).roundToPx()
                    warningCapPx(usableHeight, (contentHeight - 3.dp.roundToPx()).coerceAtLeast(0),
                        50.dp.roundToPx(), 50).toDp() + 3.dp
                }
                Box(Modifier.fillMaxSize().onGloballyPositioned { dashboardOrigin = it.positionInRoot() }
                    .drawWithContent {
                        if (blurAvailable) {
                            backdropLayer.record { this@drawWithContent.drawContent() }
                            drawLayer(backdropLayer)
                        } else drawContent()
                    }) {
                if (useRailLayout) {
                    RailDashboard(
                        state = state,
                        status = state.status,
                        factorySetupItems = factorySetupItems,
                        distanceUnitPreference = distanceUnitPreference,
                        satelliteMonitorThemePreference = satelliteMonitorThemePreference,
                        setupExpanded = setupExpanded,
                        setupNeedsAttention = setupNeedsAttention,
                        warningClearance = warningClearance,
                        onToggleSetupExpanded = toggleSetupExpanded,
                        onWorkflow = onWorkflow,
                        onSettingsSet = onSettingsSet,
                        onDevice = onDevice,
                        onMountpoint = onNtrip,
                        onInitProfiles = onInitProfiles,
                        onUpload = onUpload,
                        onStorage = onStorage,
                        onSessions = onSessions,
                        onHelp = { helpTopic = it },
                        onCopyError = copyErrorToClipboard,
                        displayedError = displayedError,
                        usbCompatibilityWarning = usbCompatibilityWarning,
                        recordingReliabilityWarning = recordingReliabilityWarning,
                        loggingAdvisory = loggingAdvisory,
                        onOpenLoggingSettings = onOpenLoggingSettings,
                        onOpenBatterySettings = onOpenBatterySettings,
                        coordinateAveraging = coordinateAveraging,
                        onStartCoordinateAveraging = onStartCoordinateAveraging,
                        onStopCoordinateAveraging = onStopCoordinateAveraging,
                        onUseCurrentCoordinateAsManualBase = onUseCurrentCoordinateAsManualBase,
                        onSatelliteMonitorDetails = onSatelliteMonitorDetails,
                        onCasterUploadDetails = onCasterUploadDetails,
                    )
                } else {
                    CompactDashboard(
                        state = state,
                        status = state.status,
                        factorySetupItems = factorySetupItems,
                        distanceUnitPreference = distanceUnitPreference,
                        satelliteMonitorThemePreference = satelliteMonitorThemePreference,
                        setupExpanded = setupExpanded,
                        setupNeedsAttention = setupNeedsAttention,
                        warningClearance = warningClearance,
                        onToggleSetupExpanded = toggleSetupExpanded,
                        availableWidthDp = availableWidthDp,
                        availableHeightDp = availableHeightDp,
                        onWorkflow = onWorkflow,
                        onSettingsSet = onSettingsSet,
                        onDevice = onDevice,
                        onMountpoint = onNtrip,
                        onInitProfiles = onInitProfiles,
                        onUpload = onUpload,
                        onStorage = onStorage,
                        onSessions = onSessions,
                        onHelp = { helpTopic = it },
                        onCopyError = copyErrorToClipboard,
                        displayedError = displayedError,
                        usbCompatibilityWarning = usbCompatibilityWarning,
                        recordingReliabilityWarning = recordingReliabilityWarning,
                        loggingAdvisory = loggingAdvisory,
                        onOpenLoggingSettings = onOpenLoggingSettings,
                        onOpenBatterySettings = onOpenBatterySettings,
                        coordinateAveraging = coordinateAveraging,
                        onStartCoordinateAveraging = onStartCoordinateAveraging,
                        onStopCoordinateAveraging = onStopCoordinateAveraging,
                        onUseCurrentCoordinateAsManualBase = onUseCurrentCoordinateAsManualBase,
                        onSatelliteMonitorDetails = onSatelliteMonitorDetails,
                        onCasterUploadDetails = onCasterUploadDetails,
                    )
                }
                }
                if (visibleWarnings.isNotEmpty() || warnings.hiddenCount > 0) {
                    val cap = with(density) {
                        val contentHeight = maxHeight.roundToPx()
                        val usableHeight = (maxHeight + padding.calculateTopPadding() + padding.calculateBottomPadding()).roundToPx()
                        warningCapPx(usableHeight, (contentHeight - 3.dp.roundToPx()).coerceAtLeast(0),
                            50.dp.roundToPx(), warningHeightPercent)
                    }
                    DashboardWarningOverlay(
                        rows = visibleWarnings,
                        activeCount = warnings.activeCount,
                        hiddenCount = warnings.hiddenCount,
                        onRecall = { warnings.restoreHidden(); warningsRevision++ },
                        capPx = cap,
                        onAction = { key, action ->
                            when (action) {
                                WarningAction.Hide -> { warnings.hide(key); warningsRevision++ }
                                WarningAction.Copy -> copyErrorToClipboard()
                                WarningAction.FixIt -> if (key.source == "battery") onOpenBatterySettings() else onOpenLoggingSettings()
                                is WarningAction.Firmware -> if (key.source == "mock") {
                                    state.mockGps.recoveryToken?.let { token ->
                                        if (state.mockGps.recoveryAction == "RESET") resetToken = token
                                        else if (state.mockGps.recoveryAction == "RETRY_CLEANUP") onMockRecovery(token, false)
                                    }
                                } else externalWarnings.firstOrNull { it.key == key }?.let { onExternalWarningAction(it, action) }
                                else -> externalWarnings.firstOrNull { it.key == key }?.let { onExternalWarningAction(it, action) }
                            }
                        },
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 3.dp),
                        backdropLayer = backdropLayer.takeIf { blurAvailable },
                        backdropOrigin = dashboardOrigin,
                        restoredKey = restoredWarning,
                        onRestoreHandled = { restoredWarning = null },
                        recallInFooter = true,
                        onExpand = { key -> warnings.setDetailsExpanded(key, true); warningsRevision++ },
                    )
                }
            }
            HelpOverlay(
                topic = helpTopic,
                onDismiss = { helpTopic = null },
            )
        }
    }
    resetToken?.let { token ->
        AlertDialog(
            onDismissRequest = { resetToken = null },
            title = { Text("Reset mock GPS?") },
            text = { Text("This may remove another app's test GPS provider. Recording continues.") },
            confirmButton = {
                TextButton(onClick = {
                    resetToken = null
                    if (state.mockGps.recoveryToken == token && state.mockGps.recoveryAction == "RESET") {
                        onMockRecovery(token, true)
                    }
                }) { Text("Reset mock GPS") }
            },
            dismissButton = { TextButton(onClick = { resetToken = null }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeHeader(
    state: DashboardState,
    startInProgress: Boolean,
    receiverPresent: Boolean,
    onMockGps: () -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = homeStatus(state.isRecording, startInProgress, receiverPresent)
    Surface(color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(modifier.fillMaxWidth().windowInsetsPadding(TopAppBarDefaults.windowInsets)
            .padding(horizontal = 10.dp, vertical = 4.dp)) {
            val density = LocalDensity.current
            val measurer = rememberTextMeasurer()
            val titleStyle = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.Medium)
            val menuStyle = MaterialTheme.typography.labelLarge
            val fixed = state.status.fixedMockGps
            fun labelWidth(text: String, style: androidx.compose.ui.text.TextStyle): Int =
                measurer.measure(AnnotatedString(text), style = style, softWrap = false, maxLines = 1).size.width
            val fit = with(density) {
                fitHomeHeader(
                    maxWidth.roundToPx(),
                    brand = 48.dp.roundToPx() + labelWidth("RtkCollector", titleStyle),
                    mock = 52.dp.roundToPx(),
                    fullMenu = maxOf(64.dp.roundToPx(), labelWidth("Menu", menuStyle) + 24.dp.roundToPx()),
                    iconMenu = 48.dp.roundToPx(), status = 42.dp.roundToPx(),
                )
            }
            val brand: @Composable (Modifier) -> Unit = { brandModifier ->
                Row(
                    modifier = brandModifier.testTag("home-brand"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(painterResource(R.mipmap.ic_launcher_foreground), null, Modifier.size(32.dp))
                    Column {
                        Text("RtkCollector", style = titleStyle, maxLines = 1, softWrap = false)
                        Text(dashboardContextLine(state.status), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            val controls: @Composable () -> Unit = {
                Row(Modifier.testTag("home-controls"), horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    MockGpsStatusChip(state.mockGps, fixed, onMockGps)
                    HomeStatusIcon(status)
                    if (fit.iconMenu) {
                        IconButton(onClick = onMenu, modifier = Modifier.size(48.dp).testTag("home-menu")
                            .semantics { contentDescription = "Menu" }) {
                            val color = MaterialTheme.colorScheme.onSurface
                            Canvas(Modifier.size(22.dp)) {
                                for (row in 1..3) drawLine(color, Offset(size.width / 6, size.height * row / 4),
                                    Offset(size.width * 5 / 6, size.height * row / 4), 2.dp.toPx(), StrokeCap.Round)
                            }
                        }
                    } else {
                        Button(onClick = onMenu, colors = dashboardSecondaryButtonColors(),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.widthIn(min = 64.dp).heightIn(min = 48.dp).testTag("home-menu")) {
                            Text("Menu", style = menuStyle)
                        }
                    }
                }
            }
            if (fit.secondLine) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                    brand(Modifier.fillMaxWidth())
                    controls()
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    brand(Modifier.weight(1f))
                    controls()
                }
            }
        }
    }
}

private fun dashboardContextLine(status: DashboardStatus): String =
    listOf(status.workflow, status.initProfile)
        .filterNot { it.isMissingDashboardValue() }
        .joinToString(" · ")
        .ifBlank { "Setup required" }

@Composable
private fun MockGpsStatusChip(
    state: MockGpsDashboardState,
    fixed: Boolean,
    onClick: () -> Unit,
) {
    val background = if (fixed) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else if (state.enabled) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val foreground = if (fixed) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else if (state.enabled) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .size(width = 52.dp, height = 48.dp)
            .semantics {
                if (!fixed) role = Role.Button
                contentDescription = if (fixed) "${state.label}, fixed" else state.label
            }
            .clickable(enabled = !fixed, onClick = onClick),
    ) {
        Box(Modifier.fillMaxSize().padding(4.dp)) {
            val badgeBackground = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)
            val badgeForeground = MaterialTheme.colorScheme.onSurface
            Canvas(Modifier.align(Alignment.Center).size(20.dp)) {
                val center = Offset(size.width / 2, size.height / 2)
                val stroke = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx())
                drawCircle(foreground, radius = size.width * .32f, style = stroke)
                drawCircle(foreground, radius = 2.dp.toPx())
                for (offset in listOf(Offset(center.x, 0f), Offset(-center.x, 0f),
                    Offset(0f, center.y), Offset(0f, -center.y))) {
                    drawLine(foreground, center + offset * .65f, center + offset, 1.5.dp.toPx())
                }
            }
            Text("MOCK", modifier = Modifier.align(Alignment.TopStart)
                .background(badgeBackground, MaterialTheme.shapes.extraSmall),
                color = badgeForeground,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 7.sp, lineHeight = 8.sp),
                fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            Text(if (state.enabled) "${state.rateHz} Hz" else "OFF",
                modifier = Modifier.align(Alignment.BottomEnd)
                    .background(badgeBackground, MaterialTheme.shapes.extraSmall).padding(horizontal = 2.dp),
                color = badgeForeground,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            if (state.changePending && !fixed) {
                Canvas(Modifier.align(Alignment.TopEnd).padding(3.dp).size(5.dp)) { drawCircle(foreground) }
            }
            if (fixed) Canvas(Modifier.align(Alignment.TopEnd).size(12.dp)
                .background(badgeBackground, MaterialTheme.shapes.extraSmall)) {
                val stroke = androidx.compose.ui.graphics.drawscope.Stroke(1.3.dp.toPx())
                drawRoundRect(badgeForeground, topLeft = Offset(size.width * .15f, size.height * .45f),
                    size = androidx.compose.ui.geometry.Size(size.width * .7f, size.height * .48f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()), style = stroke)
                drawArc(badgeForeground, 180f, 180f, false, topLeft = Offset(size.width * .29f, size.height * .15f),
                    size = androidx.compose.ui.geometry.Size(size.width * .42f, size.height * .6f), style = stroke)
            }
        }
    }
}

@Composable
private fun BottomActionBar(
    state: DashboardState,
    startInProgress: Boolean,
    onPrimaryAction: () -> Unit,
    onNtrip: () -> Unit,
    onUsbPermission: () -> Unit,
    bulk: WarningBulk,
    sounding: Boolean,
    onMinimize: (List<WarningKey>) -> Unit,
    onRestore: (List<WarningKey>) -> Unit,
) {
    val secondary = state.secondaryActions.filter {
        it.kind == DashboardActionKind.NTRIP || it.kind == DashboardActionKind.USB_PERMISSION
    }
    val canStop = state.stopSessionId != null || state.isRecording
    Surface(shadowElevation = 3.dp) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        val secondaryWidth = if (maxWidth < 380.dp && secondary.size > 1) 74.dp else 108.dp
        val recallWidth = if (maxWidth < 360.dp || (maxWidth < 380.dp && secondary.size > 1)) 100.dp else 132.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag("home-bottom-controls"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onPrimaryAction,
                enabled = canStop || !startInProgress && !state.receiverBusy,
                modifier = Modifier.weight(1f).testTag("home-primary-action"),
            ) {
                Text(
                    text = when {
                        canStop -> "Stop"
                        startInProgress -> "Starting..."
                        state.receiverBusy -> "Receiver busy"
                        else -> state.primaryAction.label
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            WarningRecallControl(bulk, sounding, onMinimize, onRestore, Modifier.width(recallWidth))
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            ) {
                secondary.forEach { action ->
                    val fixedNtrip = action.kind == DashboardActionKind.NTRIP &&
                        DashboardSetupItem.MOUNTPOINT in state.status.fixedSetupItems
                    Button(
                        onClick = when (action.kind) {
                            DashboardActionKind.NTRIP -> onNtrip
                            DashboardActionKind.USB_PERMISSION -> onUsbPermission
                            else -> onPrimaryAction
                        },
                        colors = dashboardSecondaryButtonColors(),
                        modifier = Modifier.widthIn(max = secondaryWidth).weight(1f, fill = false),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
                        enabled = !fixedNtrip,
                    ) {
                        Text(
                            text = if (fixedNtrip) "${action.label} 🔒" else action.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun dashboardSecondaryButtonColors() = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    contentColor = MaterialTheme.colorScheme.onSurface,
)

@Composable
private fun CompactDashboard(
    state: DashboardState,
    status: DashboardStatus,
    factorySetupItems: Set<DashboardSetupItem>,
    distanceUnitPreference: DashboardDistanceUnitPreference,
    satelliteMonitorThemePreference: SatelliteMonitorCardThemePreference,
    setupExpanded: Boolean,
    setupNeedsAttention: Boolean,
    warningClearance: Dp,
    onToggleSetupExpanded: () -> Unit,
    availableWidthDp: Int,
    availableHeightDp: Int,
    onWorkflow: () -> Unit,
    onSettingsSet: () -> Unit,
    onDevice: () -> Unit,
    onMountpoint: () -> Unit,
    onInitProfiles: () -> Unit,
    onUpload: () -> Unit,
    onStorage: () -> Unit,
    onSessions: () -> Unit,
    onHelp: (HelpTopic) -> Unit,
    onCopyError: () -> Unit,
    displayedError: DashboardErrorSnapshot?,
    usbCompatibilityWarning: String?,
    recordingReliabilityWarning: String?,
    loggingAdvisory: String?,
    onOpenLoggingSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    coordinateAveraging: CoordinateAveragingState,
    onStartCoordinateAveraging: (CoordinatePair, Double?) -> Unit,
    onStopCoordinateAveraging: () -> Unit,
    onUseCurrentCoordinateAsManualBase: (BaseCoordinateCandidate) -> Unit,
    onSatelliteMonitorDetails: () -> Unit,
    onCasterUploadDetails: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .testTag("home-dashboard-scroll")
            .padding(start = 10.dp, top = 10.dp, end = 10.dp, bottom = 10.dp + warningClearance),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SetupStrip(
            status = status,
            factorySetupItems = factorySetupItems,
            expanded = setupExpanded,
            needsAttention = setupNeedsAttention,
            onToggleExpanded = onToggleSetupExpanded,
            onSettingsSet = onSettingsSet,
            onWorkflow = onWorkflow,
            onDevice = onDevice,
            onMountpoint = onMountpoint,
            onInitProfiles = onInitProfiles,
            onUpload = onUpload,
            onStorage = onStorage,
            onSessions = onSessions,
        )
        DashboardCards(
            state = state,
            distanceUnitPreference = distanceUnitPreference,
            satelliteMonitorThemePreference = satelliteMonitorThemePreference,
            availableWidthDp = availableWidthDp,
            availableHeightDp = availableHeightDp,
            onSettingsSet = onSettingsSet,
            onHelp = onHelp,
            coordinateAveraging = coordinateAveraging,
            onStartCoordinateAveraging = onStartCoordinateAveraging,
            onStopCoordinateAveraging = onStopCoordinateAveraging,
            onUseCurrentCoordinateAsManualBase = onUseCurrentCoordinateAsManualBase,
            onSatelliteMonitorDetails = onSatelliteMonitorDetails,
            onCasterUploadDetails = onCasterUploadDetails,
        )
    }
}

@Composable
private fun RailDashboard(
    state: DashboardState,
    status: DashboardStatus,
    factorySetupItems: Set<DashboardSetupItem>,
    distanceUnitPreference: DashboardDistanceUnitPreference,
    satelliteMonitorThemePreference: SatelliteMonitorCardThemePreference,
    setupExpanded: Boolean,
    setupNeedsAttention: Boolean,
    warningClearance: Dp,
    onToggleSetupExpanded: () -> Unit,
    onWorkflow: () -> Unit,
    onSettingsSet: () -> Unit,
    onDevice: () -> Unit,
    onMountpoint: () -> Unit,
    onInitProfiles: () -> Unit,
    onUpload: () -> Unit,
    onStorage: () -> Unit,
    onSessions: () -> Unit,
    onHelp: (HelpTopic) -> Unit,
    onCopyError: () -> Unit,
    displayedError: DashboardErrorSnapshot?,
    usbCompatibilityWarning: String?,
    recordingReliabilityWarning: String?,
    loggingAdvisory: String?,
    onOpenLoggingSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    coordinateAveraging: CoordinateAveragingState,
    onStartCoordinateAveraging: (CoordinatePair, Double?) -> Unit,
    onStopCoordinateAveraging: () -> Unit,
    onUseCurrentCoordinateAsManualBase: (BaseCoordinateCandidate) -> Unit,
    onSatelliteMonitorDetails: () -> Unit,
    onCasterUploadDetails: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .testTag("home-dashboard-scroll")
            .padding(start = 10.dp, top = 10.dp, end = 10.dp, bottom = 10.dp + warningClearance),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            modifier = Modifier.widthIn(min = 138.dp, max = 168.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SetupSectionHeader(
                    expanded = setupExpanded,
                    needsAttention = setupNeedsAttention,
                    onToggle = onToggleSetupExpanded,
                )
                Text(
                    text = dashboardContextLine(status),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (setupExpanded) {
                    defaultDashboardSetupItems.forEach { item ->
                        val enabled = status.isSetupItemEnabled(item)
                        SetupRailItem(
                            label = item.label,
                            value = status.valueFor(item),
                            active = item == DashboardSetupItem.WORKFLOW,
                            enabled = enabled,
                            fixed = item in status.fixedSetupItems,
                            factory = item in factorySetupItems,
                            warningReason = status.setupWarningReason(item),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = when (item) {
                                DashboardSetupItem.WORKFLOW -> onWorkflow
                                DashboardSetupItem.SETTINGS -> onSettingsSet
                                DashboardSetupItem.DEVICE -> onDevice
                                DashboardSetupItem.MOUNTPOINT -> onMountpoint
                                DashboardSetupItem.INIT_PROFILES -> onInitProfiles
                                DashboardSetupItem.UPLOAD -> onUpload
                                DashboardSetupItem.STORAGE -> onStorage
                                DashboardSetupItem.SESSIONS -> onSessions
                            },
                        )
                    }
                }
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DashboardCards(
                state = state,
                distanceUnitPreference = distanceUnitPreference,
                satelliteMonitorThemePreference = satelliteMonitorThemePreference,
                onSettingsSet = onSettingsSet,
                onHelp = onHelp,
                modifier = Modifier.fillMaxWidth(),
                coordinateAveraging = coordinateAveraging,
                onStartCoordinateAveraging = onStartCoordinateAveraging,
                onStopCoordinateAveraging = onStopCoordinateAveraging,
                onUseCurrentCoordinateAsManualBase = onUseCurrentCoordinateAsManualBase,
                onSatelliteMonitorDetails = onSatelliteMonitorDetails,
                onCasterUploadDetails = onCasterUploadDetails,
            )
        }
    }
}

@Composable
private fun DashboardAlerts(
    displayedError: DashboardErrorSnapshot?,
    usbCompatibilityWarning: String?,
    savingWarning: String?,
    solutionOnlyStorage: Boolean,
    recordingReliabilityWarning: String?,
    loggingAdvisory: String?,
    alarmContent: (@Composable () -> Unit)?,
    firmwareAdvisory: (@Composable () -> Unit)?,
    onOpenLoggingSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onCopyError: () -> Unit,
) {
    val warning = recordingReliabilityWarning?.takeIf { it.isNotBlank() }
    if (displayedError == null && usbCompatibilityWarning == null && savingWarning == null && !solutionOnlyStorage &&
        warning == null && loggingAdvisory == null && alarmContent == null && firmwareAdvisory == null) return

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        alarmContent?.invoke()
        ErrorStrip(snapshot = displayedError, onCopy = onCopyError)
        if (solutionOnlyStorage) {
            Text(
                org.rtkcollector.app.sessions.NO_RAW_REPLAY_LABEL,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        listOfNotNull(usbCompatibilityWarning?.takeUnless { it == displayedError?.message }, savingWarning).forEach { text ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Text(text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
        warning?.let { RecordingReliabilityWarningStrip(text = it, onOpenBatterySettings = onOpenBatterySettings) }
        firmwareAdvisory?.invoke()
        loggingAdvisory?.let { text ->
            Surface(color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenLoggingSettings).semantics {
                    contentDescription = "$text. Extra storage and processing cost. Open logging settings."
                }) {
                Text(text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun RecordingReliabilityWarningStrip(text: String, onOpenBatterySettings: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(
                onClick = onOpenBatterySettings,
                modifier = Modifier.semantics { contentDescription = "Fix it: open battery optimisation settings" },
            ) {
                Text("Fix it")
            }
        }
    }
}

@Composable
private fun ErrorStrip(
    snapshot: DashboardErrorSnapshot?,
    onCopy: () -> Unit,
) {
    val text = snapshot?.message?.takeIf { it.isNotBlank() }?.let { "${snapshot.category}: $it" } ?: return
    Surface(
        color = TidyColors.MissingBackground,
        contentColor = TidyColors.MissingText,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, TidyColors.MissingText),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onCopy),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SetupStrip(
    status: DashboardStatus,
    factorySetupItems: Set<DashboardSetupItem>,
    expanded: Boolean,
    needsAttention: Boolean,
    onToggleExpanded: () -> Unit,
    onSettingsSet: () -> Unit,
    onWorkflow: () -> Unit,
    onDevice: () -> Unit,
    onMountpoint: () -> Unit,
    onInitProfiles: () -> Unit,
    onUpload: () -> Unit,
    onStorage: () -> Unit,
    onSessions: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SetupSectionHeader(
            expanded = expanded,
            needsAttention = needsAttention,
            onToggle = onToggleExpanded,
        )
        if (expanded) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val columns = compactDashboardCardColumnCount(maxWidth.value.toInt())
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    defaultDashboardSetupItems.chunked(columns).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            rowItems.forEach { item ->
                                val enabled = status.isSetupItemEnabled(item)
                                SetupTile(
                                    label = item.label,
                                    value = status.valueFor(item),
                                    enabled = enabled,
                                    fixed = item in status.fixedSetupItems,
                                    factory = item in factorySetupItems,
                                    warningReason = status.setupWarningReason(item),
                                    modifier = Modifier.weight(1f),
                                    onClick = when (item) {
                                        DashboardSetupItem.SETTINGS -> onSettingsSet
                                        DashboardSetupItem.WORKFLOW -> onWorkflow
                                        DashboardSetupItem.DEVICE -> onDevice
                                        DashboardSetupItem.MOUNTPOINT -> onMountpoint
                                        DashboardSetupItem.INIT_PROFILES -> onInitProfiles
                                        DashboardSetupItem.UPLOAD -> onUpload
                                        DashboardSetupItem.STORAGE -> onStorage
                                        DashboardSetupItem.SESSIONS -> onSessions
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun DashboardStatus.valueFor(item: DashboardSetupItem): String =
    when (item) {
        DashboardSetupItem.SETTINGS -> settingsSet
        DashboardSetupItem.WORKFLOW -> workflow
        DashboardSetupItem.DEVICE -> device
        DashboardSetupItem.MOUNTPOINT -> mountpoint
        DashboardSetupItem.INIT_PROFILES -> initProfile
        DashboardSetupItem.UPLOAD -> if (uploadAvailable || uploadEnabled) upload else "Not needed"
        DashboardSetupItem.STORAGE -> storage
        DashboardSetupItem.SESSIONS -> "Recent & share"
    }

@Composable
private fun SetupSectionHeader(
    expanded: Boolean,
    needsAttention: Boolean,
    onToggle: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Active setup",
                style = MaterialTheme.typography.labelLarge,
                color = if (needsAttention) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onToggle,
                enabled = !needsAttention,
                modifier = Modifier
                    .size(36.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = when {
                            needsAttention -> "Active setup expanded while configuration needs attention"
                            expanded -> "Fold Active setup"
                            else -> "Expand Active setup"
                        }
                    },
            ) {
                Text(
                    text = if (expanded) "▴" else "▾",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        if (needsAttention) {
            Text(
                text = "Needs attention",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SetupTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fixed: Boolean = false,
    factory: Boolean = false,
    warningReason: String? = null,
    onClick: () -> Unit,
) {
    val warning = warningReason != null
    val missing = setupValueNeedsMissingAccent(label, value)
    val background = when {
        !enabled -> MaterialTheme.colorScheme.surfaceContainerLowest
        warning -> MaterialTheme.colorScheme.errorContainer
        missing -> TidyColors.MissingBackground
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    val foreground = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
        warning -> MaterialTheme.colorScheme.onErrorContainer
        missing -> TidyColors.MissingText
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        warning && enabled -> MaterialTheme.colorScheme.error
        missing && enabled -> TidyColors.MissingText
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    Surface(
        modifier = modifier
            .height(CompactSetupTileHeight)
            .semantics {
                if (enabled) role = Role.Button
                contentDescription = if (warning) {
                    "$label${if (fixed) ", fixed" else ""}: $value; $warningReason"
                } else {
                    "$label${if (fixed) ", fixed" else ""}: $value"
                }
            }
            .clickable(enabled = enabled, onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = background,
        border = BorderStroke(1.dp, border),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = label.uppercase(),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (factory) org.rtkcollector.app.ui.profiles.FactoryProfileBadge()
                if (fixed) Text("🔒", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = foreground,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = setupValueOverflow(label),
            )
        }
    }
}

// A user copy can differ from a long built-in profile name only at the end.
private fun setupValueOverflow(label: String) =
    if (label == DashboardSetupItem.INIT_PROFILES.label) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis

// Correction and upload warnings are driven by workflow applicability, not the displayed value.
internal fun setupValueNeedsMissingAccent(label: String, value: String): Boolean =
    label != DashboardSetupItem.MOUNTPOINT.label && label != DashboardSetupItem.UPLOAD.label &&
        value.isMissingDashboardValue()

@Composable
private fun SetupRailItem(
    label: String,
    value: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fixed: Boolean = false,
    factory: Boolean = false,
    warningReason: String? = null,
    onClick: () -> Unit,
) {
    val warning = warningReason != null
    val missing = setupValueNeedsMissingAccent(label, value)
    val background = when {
        !enabled -> MaterialTheme.colorScheme.surfaceContainerLowest
        warning -> MaterialTheme.colorScheme.errorContainer
        active -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    val foreground = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
        warning -> MaterialTheme.colorScheme.onErrorContainer
        missing -> TidyColors.MissingText
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        warning && enabled -> MaterialTheme.colorScheme.error
        active && enabled -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    Surface(
        modifier = modifier
            .height(RailSetupItemHeight)
            .semantics {
                if (enabled) role = Role.Button
                contentDescription = if (warning) {
                    "$label${if (fixed) ", fixed" else ""}: $value; $warningReason"
                } else {
                    "$label${if (fixed) ", fixed" else ""}: $value"
                }
            }
            .clickable(enabled = enabled, onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = background,
        border = BorderStroke(1.dp, border),
    ) {
        Row {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(
                        when {
                            warning && enabled -> MaterialTheme.colorScheme.error
                            active && enabled -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.outlineVariant
                        },
                    ),
            )
            Column(
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = label.uppercase(),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (factory) org.rtkcollector.app.ui.profiles.FactoryProfileBadge()
                    if (fixed) Text("🔒", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelMedium,
                    color = foreground,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = setupValueOverflow(label),
                )
            }
        }
    }
}

@Composable
private fun DashboardCards(
    state: DashboardState,
    distanceUnitPreference: DashboardDistanceUnitPreference,
    satelliteMonitorThemePreference: SatelliteMonitorCardThemePreference,
    modifier: Modifier = Modifier,
    availableWidthDp: Int? = null,
    availableHeightDp: Int? = null,
    onSettingsSet: () -> Unit,
    onHelp: (HelpTopic) -> Unit,
    coordinateAveraging: CoordinateAveragingState,
    onStartCoordinateAveraging: (CoordinatePair, Double?) -> Unit,
    onStopCoordinateAveraging: () -> Unit,
    onUseCurrentCoordinateAsManualBase: (BaseCoordinateCandidate) -> Unit,
    onSatelliteMonitorDetails: () -> Unit,
    onCasterUploadDetails: () -> Unit,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val useTwoColumns = compactDashboardCardColumnCount(
            availableWidthDp = availableWidthDp ?: maxWidth.value.toInt(),
            availableHeightDp = availableHeightDp,
        ) == 2
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (useTwoColumns) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PositionCard(
                            state = state,
                            distanceUnitPreference = distanceUnitPreference,
                            coordinateAveraging = coordinateAveraging,
                            onStartCoordinateAveraging = onStartCoordinateAveraging,
                            onStopCoordinateAveraging = onStopCoordinateAveraging,
                            onUseCurrentCoordinateAsManualBase = onUseCurrentCoordinateAsManualBase,
                            onHelp = onHelp,
                        )
                        CorrectionsCard(state = state, onHelp = onHelp)
                        if (state.casterUpload.enabled) {
                            CasterUploadCard(
                                state = state.casterUpload,
                                transport = state.uploadTransport,
                                onOpenDetails = onCasterUploadDetails,
                                onHelp = onHelp,
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FixCard(state = state, distanceUnitPreference = distanceUnitPreference, onHelp = onHelp)
                        if (state.isRecording) {
                            SatelliteMonitorCard(
                                state = state.satelliteMonitor,
                                themePreference = satelliteMonitorThemePreference,
                                onHelp = onHelp,
                                onOpenDetails = onSatelliteMonitorDetails,
                            )
                        }
                        state.rtklib?.let { RtklibCard(it, distanceUnitPreference) }
                        RecordingCard(state = state, onHelp = onHelp)
                    }
                }
            } else {
                PositionCard(
                    state = state,
                    distanceUnitPreference = distanceUnitPreference,
                    coordinateAveraging = coordinateAveraging,
                    onStartCoordinateAveraging = onStartCoordinateAveraging,
                    onStopCoordinateAveraging = onStopCoordinateAveraging,
                    onUseCurrentCoordinateAsManualBase = onUseCurrentCoordinateAsManualBase,
                    onHelp = onHelp,
                )
                FixCard(state = state, distanceUnitPreference = distanceUnitPreference, onHelp = onHelp)
                if (state.isRecording) {
                    SatelliteMonitorCard(
                        state = state.satelliteMonitor,
                        themePreference = satelliteMonitorThemePreference,
                        onHelp = onHelp,
                        onOpenDetails = onSatelliteMonitorDetails,
                    )
                }
                state.rtklib?.let { RtklibCard(it, distanceUnitPreference) }
                CorrectionsCard(state = state, onHelp = onHelp)
                if (state.casterUpload.enabled) {
                    CasterUploadCard(
                        state = state.casterUpload,
                        transport = state.uploadTransport,
                        onOpenDetails = onCasterUploadDetails,
                        onHelp = onHelp,
                    )
                }
                RecordingCard(state = state, onHelp = onHelp)
            }
            SetupProfilesCard(state = state, onSettingsSet = onSettingsSet)
        }
    }
}

@Composable
private fun PositionCard(
    state: DashboardState,
    distanceUnitPreference: DashboardDistanceUnitPreference,
    coordinateAveraging: CoordinateAveragingState,
    onStartCoordinateAveraging: (CoordinatePair, Double?) -> Unit,
    onStopCoordinateAveraging: () -> Unit,
    onUseCurrentCoordinateAsManualBase: (BaseCoordinateCandidate) -> Unit,
    onHelp: (HelpTopic) -> Unit,
) {
    val coordinates = state.position.coordinatePairOrNull()
    val serviceAveraging = state.position.serviceCoordinateAveragingState()
    val effectiveAveraging = if (
        serviceAveraging.active ||
        serviceAveraging.sampleCount > 0 ||
        serviceAveraging.stoppedReason != null
    ) {
        serviceAveraging
    } else {
        coordinateAveraging
    }
    val baseCandidate = effectiveAveraging.averageBaseCandidateOrNull()
        ?: state.position.baseCoordinateCandidateOrNull()
    val ellipsoidalHeightM = state.position.ellipsoidalHeightMetersOrNull()
    val context = LocalContext.current
    val diagnostics = remember(context) { lazy {
        val app = context.applicationContext
        val settings = org.rtkcollector.app.diagnostics.DiagnosticsSettings(app)
        val store = org.rtkcollector.app.diagnostics.DiagnosticsStore(app.filesDir, retentionProvider = { settings.retention })
        org.rtkcollector.app.diagnostics.RuntimeDiagnostics(store, level = { settings.level }) { settings.runtimeLoggingEnabled }
    } }
    var showCopyDialog by remember { mutableStateOf(false) }
    val baseControlsVisible = state.status.workflow.isBaseCoordinateWorkflow()
    DashboardCard(
        title = "Position",
        cardHeight = PositionDashboardCardHeight,
        helpTopic = HelpTopic.COORDINATE_ACTIONS,
        onHelp = onHelp,
    ) {
        PositionMajorValue(
            position = state.position,
            onClick = {
                if (coordinates != null) {
                    showCopyDialog = true
                } else {
                    org.rtkcollector.app.diagnostics.reportOperatorDecision(
                        { diagnostics.value.report(it, org.rtkcollector.app.diagnostics.DiagnosticLevel.VERBOSE) },
                        org.rtkcollector.app.diagnostics.DiagnosticCode.COORDINATE_COPY_UNAVAILABLE,
                        org.rtkcollector.app.diagnostics.DiagnosticSeverity.WARNING,
                        org.rtkcollector.app.diagnostics.DiagnosticCause.ABSENT,
                    )
                    Toast.makeText(context, "No coordinate available to copy.", Toast.LENGTH_SHORT).show()
                }
            },
        )
        if (baseControlsVisible) {
            CoordinateActionRow(
                coordinates = coordinates,
                baseCandidate = baseCandidate,
                ellipsoidalHeightM = ellipsoidalHeightM,
                averaging = effectiveAveraging,
                onStartCoordinateAveraging = onStartCoordinateAveraging,
                onStopCoordinateAveraging = onStopCoordinateAveraging,
                onUseCurrentCoordinateAsManualBase = onUseCurrentCoordinateAsManualBase,
            )
        }
        Metric("UTC", state.position.utcTime)
        Metric("Ellipsoidal height", state.position.ellipsoidalHeight)
        Metric("Altitude", state.position.altitude)
        DashedSeparator()
        Metric("Err lat", formatDashboardDistance(state.position.latError, distanceUnitPreference))
        Metric("Err lon", formatDashboardDistance(state.position.lonError, distanceUnitPreference))
    }
    if (showCopyDialog && coordinates != null) {
        CoordinateCopyDialog(
            coordinates = coordinates,
            onDismiss = { showCopyDialog = false },
        )
    }
}

@Composable
private fun PositionMajorValue(
    position: PositionCardState,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .height(PositionMajorValueHeight)
            .fillMaxWidth()
            .semantics {
                role = Role.Button
                contentDescription = "Position coordinates"
            }
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.Center,
    ) {
        position.latLonLinesForNarrowLayout().forEach { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CoordinateActionRow(
    coordinates: CoordinatePair?,
    baseCandidate: BaseCoordinateCandidate?,
    ellipsoidalHeightM: Double?,
    averaging: CoordinateAveragingState,
    onStartCoordinateAveraging: (CoordinatePair, Double?) -> Unit,
    onStopCoordinateAveraging: () -> Unit,
    onUseCurrentCoordinateAsManualBase: (BaseCoordinateCandidate) -> Unit,
) {
    val enabled = coordinates != null
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactCoordinateButton(
            label = "Base",
            enabled = baseCandidate != null,
            onClick = {
                baseCandidate?.let(onUseCurrentCoordinateAsManualBase)
            },
        )
        CompactCoordinateButton(
            label = if (averaging.active) "Stop" else "Avg",
            enabled = enabled || averaging.active,
            onClick = {
                if (averaging.active) {
                    onStopCoordinateAveraging()
                } else {
                    coordinates?.let { onStartCoordinateAveraging(it, ellipsoidalHeightM) }
                }
            },
        )
        Text(
            text = averaging.statusLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CompactCoordinateButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.height(28.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 9.dp, vertical = 0.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
    }
}

@Composable
private fun CoordinateCopyDialog(
    coordinates: CoordinatePair,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    fun copy(format: CoordinateCopyFormat) {
        val text = format.format(coordinates)
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("RtkCollector coordinate", text))
        Toast.makeText(context, "Coordinate copied.", Toast.LENGTH_SHORT).show()
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Copy coordinate") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CoordinateCopyFormat.entries.forEach { format ->
                    TextButton(onClick = { copy(format) }) {
                        Text(format.label)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

private fun String.isBaseCoordinateWorkflow(): Boolean {
    val normalized = lowercase()
    return normalized.contains("temporary base") || normalized.contains("fixed base")
}

@Composable
private fun FixCard(
    state: DashboardState,
    distanceUnitPreference: DashboardDistanceUnitPreference,
    onHelp: (HelpTopic) -> Unit,
) {
    DashboardCard(
        title = "Fix",
        cardHeight = FixDashboardCardHeight,
        helpTopic = HelpTopic.SATS_USED_VIEW,
        onHelp = onHelp,
    ) {
        MajorValue(state.fix.fixType)
        Metric("Sats used / in view", state.fix.satellites)
        Metric("PDOP", state.fix.pdop)
        Metric("HDOP / VDOP", state.fix.hdopVdop)
        DashedSeparator()
        Metric(
            "Acc H/V",
            "${formatDashboardDistance(state.fix.horizontalAccuracy, distanceUnitPreference)} / " +
                formatDashboardDistance(state.fix.verticalAccuracy, distanceUnitPreference),
        )
        Metric("Diff age", state.fix.differentialAge)
        Metric("Baseline", state.fix.baseline)
        DashedSeparator()
        Metric("PPP", state.fix.pppStatus)
        Metric("RTK", state.fix.rtkStatus)
        Metric("Best", state.fix.bestSolution)
        Text(
            "Mock loc",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = state.fix.mockLocation.replace(" | ", "\n"),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            minLines = 3,
        )
        DashedSeparator()
        Metric("Mode", state.fix.receiverMode)
        Text(
            text = state.fix.receiverFrequency,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RtklibCard(
    state: RtklibCardState,
    distanceUnitPreference: DashboardDistanceUnitPreference,
) {
    DashboardCard(
        title = "RTKLIB",
        cardHeight = RtklibDashboardCardHeight,
        helpTopic = null,
        onHelp = {},
    ) {
        MajorValue(state.state)
        Metric("Fix", state.fixClass)
        Metric("Solution age", state.age)
        Metric("Lat/Lon", state.latLon)
        Metric("Ell h", state.ellipsoidalHeight)
        Metric("Acc H/V", formatDashboardDistancePair(state.accuracyHv, distanceUnitPreference))
        Metric("Route", state.routePlan)
        Metric("Snapshot", state.snapshotId)
        if (!state.lastError.equals("n/a", ignoreCase = true)) {
            Metric("Error", state.lastError)
        }
        DashedSeparator()
        Metric("Queue rover/corr", "${state.roverQueue} / ${state.correctionQueue}")
        Metric("Dropped rover/corr", state.dropped)
        Metric("Decoded", state.decoded)
        Metric("Output", state.outputs)
    }
}

@Composable
private fun SatelliteMonitorCard(
    state: SatelliteMonitorDashboardState,
    themePreference: SatelliteMonitorCardThemePreference,
    onHelp: (HelpTopic) -> Unit,
    onOpenDetails: () -> Unit,
) {
    val colors = satelliteMonitorCardColors(themePreference)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = SatelliteDashboardCardHeight)
            .semantics {
                role = Role.Button
                contentDescription = "Open satellite monitor details"
            }
            .clickable(onClick = onOpenDetails),
        colors = CardDefaults.cardColors(containerColor = colors.background),
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(DashboardCardHeaderHeight),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Satellites",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.title,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = state.engineLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.mutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                SatelliteMonitorInfoIcon(
                    colors = colors,
                    onClick = { onHelp(HelpTopic.SATELLITE_MONITOR) },
                )
            }
            SatelliteMonitorSourceDots(state.sources, colors)
            state.statusMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.mutedText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (state.hasFrequencyGroups) {
                state.constellations.forEach { constellation ->
                    SatelliteConstellationGroupRow(
                        group = constellation,
                        colors = colors,
                    )
                }
            }
        }
    }
}

@Composable
private fun SatelliteMonitorInfoIcon(
    colors: SatelliteMonitorCardColors,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .width(24.dp)
            .height(18.dp)
            .semantics {
                role = Role.Button
                contentDescription = "Satellite monitor help"
            }
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = colors.infoBackground,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = "(i)",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = colors.mutedText,
            )
        }
    }
}

@Composable
private fun SatelliteMonitorSourceDots(
    sources: SatelliteMonitorSourceStatuses,
    colors: SatelliteMonitorCardColors,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SatelliteMonitorSourceDot(sources.rover, colors)
        SatelliteMonitorSourceDot(sources.base, colors)
        SatelliteMonitorSourceDot(sources.solution, colors)
    }
}

@Composable
private fun SatelliteMonitorSourceDot(
    source: SatelliteMonitorSourceStatus,
    colors: SatelliteMonitorCardColors,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = source.label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.mutedText,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Surface(
            modifier = Modifier.size(7.dp),
            shape = MaterialTheme.shapes.small,
            color = colors.dotColor(source.freshness),
            border = BorderStroke(1.dp, colors.border),
            content = {},
        )
    }
}

@Composable
private fun SatelliteConstellationGroupRow(
    group: SatelliteMonitorConstellationGroup,
    colors: SatelliteMonitorCardColors,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = group.label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.mutedText,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            val textMeasurer = rememberTextMeasurer()
            val labelStyle = MaterialTheme.typography.labelSmall
            val sourceWidthPx = listOf("R", "B").maxOf {
                textMeasurer.measure(AnnotatedString(it), labelStyle.copy(fontWeight = FontWeight.Bold)).size.width
            }
            val countWidthPx = maxOf(with(density) { 40.dp.roundToPx() },
                group.frequencies.maxOfOrNull { frequency ->
                    listOf(frequency.rover, frequency.base).maxOf {
                        textMeasurer.measure(AnnotatedString(it.displayValue),
                            labelStyle.copy(fontWeight = FontWeight.SemiBold)).size.width
                    }
                } ?: 0)
            val columns = with(density) {
                satelliteMonitorFrequencyColumns(
                    availableWidthPx = constraints.maxWidth,
                    frequencyGapPx = SatelliteMonitorFrequencyGap.roundToPx(),
                    reservedWidthPx = 2 * SatelliteMonitorCellPadding.roundToPx() + sourceWidthPx +
                        countWidthPx + 2 * SatelliteMonitorCountGap.roundToPx(),
                    boxGapPx = SatelliteMonitorBoxGap.roundToPx(),
                    minimumFillPx = ceil(SatelliteMonitorMinimumFill.toPx()).toInt(),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                group.frequencyRows(columns).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(SatelliteMonitorFrequencyGap),
                    ) {
                        row.forEach { frequency ->
                            SatelliteFrequencyBox(
                                frequency = frequency,
                                colors = colors,
                                sourceLabelWidth = with(density) { sourceWidthPx.toDp() },
                                countLabelWidth = with(density) { countWidthPx.toDp() },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(columns - row.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SatelliteFrequencyBox(
    frequency: SatelliteMonitorFrequencyRow,
    colors: SatelliteMonitorCardColors,
    sourceLabelWidth: Dp,
    countLabelWidth: Dp,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = colors.frequencyBackground,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = SatelliteMonitorCellPadding, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = frequency.bandLabel,
                style = MaterialTheme.typography.labelSmall,
                color = colors.title,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            SatelliteSignalCountRow(
                sourceLabel = "R",
                count = frequency.rover,
                visibleColor = colors.roverVisible,
                usedColor = colors.roverUsed,
                colors = colors,
                sourceLabelWidth = sourceLabelWidth,
                countLabelWidth = countLabelWidth,
            )
            SatelliteSignalCountRow(
                sourceLabel = "B",
                count = frequency.base,
                visibleColor = colors.baseVisible,
                usedColor = colors.baseUsed,
                colors = colors,
                sourceLabelWidth = sourceLabelWidth,
                countLabelWidth = countLabelWidth,
            )
        }
    }
}

@Composable
private fun SatelliteSignalCountRow(
    sourceLabel: String,
    count: SatelliteMonitorSignalCount,
    visibleColor: Color,
    usedColor: Color,
    colors: SatelliteMonitorCardColors,
    sourceLabelWidth: Dp,
    countLabelWidth: Dp,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(SatelliteMonitorCountGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = sourceLabel,
            modifier = Modifier.width(sourceLabelWidth),
            style = MaterialTheme.typography.labelSmall,
            color = colors.mutedText,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        SatelliteBoxedBar(
            count = count,
            visibleColor = visibleColor,
            usedColor = usedColor,
            emptyColor = colors.emptySegment,
            borderColor = colors.segmentBorder,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = count.displayValue,
            modifier = Modifier.width(countLabelWidth),
            style = MaterialTheme.typography.labelSmall,
            color = colors.bodyText,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            maxLines = 1,
        )
    }
}

@Composable
private fun SatelliteBoxedBar(
    count: SatelliteMonitorSignalCount,
    visibleColor: Color,
    usedColor: Color,
    emptyColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.height(8.dp)) {
        val showBorders = with(LocalDensity.current) {
            satelliteMonitorShowsBoxBorders(
                barWidthPx = constraints.maxWidth,
                gapPx = SatelliteMonitorBoxGap.roundToPx(),
                borderWidthPx = ceil(SatelliteMonitorBoxBorder.toPx()).toInt(),
                minimumFillPx = ceil(SatelliteMonitorMinimumFill.toPx()).toInt(),
            )
        }
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(SatelliteMonitorBoxGap),
        ) {
            count.boxedSegments(totalSegments = SatelliteMonitorBoxedBarSegments).forEach { segment ->
                Surface(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    shape = MaterialTheme.shapes.extraSmall,
                    color = when (segment) {
                        SatelliteMonitorBarSegment.USED -> usedColor
                        SatelliteMonitorBarSegment.VISIBLE -> visibleColor
                        SatelliteMonitorBarSegment.EMPTY -> emptyColor
                    },
                    border = if (showBorders) BorderStroke(SatelliteMonitorBoxBorder, borderColor) else null,
                    content = {},
                )
            }
        }
    }
}

@Composable
private fun CorrectionsCard(
    state: DashboardState,
    onHelp: (HelpTopic) -> Unit,
) {
    DashboardCard(
        title = "Corrections",
        cardHeight = CorrectionsDashboardCardHeight,
        helpTopic = HelpTopic.NTRIP_URL,
        onHelp = onHelp,
    ) {
        MajorValue(state.ntrip.status)
        state.ntrip.switchMessage?.let { Metric("Source change", it) }
        Metric("Caster / mountpoint", state.ntrip.url)
        Metric("Mountpoint", state.status.mountpoint)
        PlaintextNtripTag(state.correctionTransport)
        Metric("Station ID", state.ntrip.stationId)
        Metric("Base position", state.ntrip.baseLatLon)
        DashedSeparator()
        Metric("Last update", state.ntrip.lastUpdated)
        Metric("Inbound rate", state.ntrip.rates)
        Metric("NTRIP received", state.ntrip.transferred)
        Metric("Saved corrections", state.files.ntripBytes)
        Metric("Forwarded to receiver", state.files.txToReceiverBytes)
    }
}

@Composable
private fun CasterUploadCard(
    state: CasterUploadCardState,
    transport: NtripTransportMode?,
    onOpenDetails: () -> Unit,
    onHelp: (HelpTopic) -> Unit,
) {
    DashboardCard(
        title = "Caster upload",
        cardHeight = CasterUploadDashboardCardHeight,
        helpTopic = HelpTopic.NTRIP_URL,
        onHelp = onHelp,
        modifier = Modifier.clickable(onClick = onOpenDetails),
    ) {
        MajorValue(state.statusLabel)
        Metric("Mountpoint", state.mountpointLabel.ifBlank { "n/a" })
        PlaintextNtripTag(transport)
        Metric("Uploaded", state.uploadedLabel)
        Metric("Bitrate", state.bitrateLabel)
        Metric("RTCM", state.totalRtcmHzLabel)
        if (state.messageRateLabels.isNotEmpty()) {
            CasterUploadTypeGrid(state.messageRateLabels)
        }
        state.retryLabel?.let { Metric("Retry", it) }
        state.safetyLabel?.let { Metric("Safety", it) }
        Metric("Dropped", state.droppedLabel)
        state.stopReasonLabel?.let { Metric("Stop", it) }
        state.lastErrorLabel?.let { Metric("Error", it) }
    }
}

@Composable
private fun PlaintextNtripTag(transport: NtripTransportMode?) {
    if (transport != NtripTransportMode.PLAINTEXT) return
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.extraSmall,
        modifier = Modifier.semantics {
            contentDescription = "Plaintext NTRIP. Credentials are transmitted without encryption."
        },
    ) {
        Text(
            text = transport.plaintextTag().orEmpty(),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
    }
}

@Composable
private fun CasterUploadTypeGrid(labels: List<String>) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.take(3).forEach { label ->
            Surface(
                modifier = Modifier.weight(1f),
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    text = label,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CasterUploadMonitorScreen(
    state: CasterUploadCardState,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("NTRIP caster upload") },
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
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("State", style = MaterialTheme.typography.titleSmall)
            TidyMetricRow("Status", state.statusLabel)
            TidyMetricRow("Mountpoint", state.mountpointLabel.ifBlank { "n/a" })
            state.lastErrorLabel?.let { TidyMetricRow("Last error", it) }
            state.stopReasonLabel?.let { TidyMetricRow("Stop reason", it) }

            Text("Traffic", style = MaterialTheme.typography.titleSmall)
            TidyMetricRow("Uploaded", state.uploadedLabel)
            TidyMetricRow("Bitrate", state.bitrateLabel)
            TidyMetricRow("Total RTCM", state.totalRtcmHzLabel)
            TidyMetricRow("Dropped", state.droppedLabel)

            Text("RTCM message rates", style = MaterialTheme.typography.titleSmall)
            if (state.messageRateLabels.isEmpty()) {
                Text(
                    text = "No uploaded RTCM frames measured yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                state.messageRateLabels.forEach { label ->
                    TidyMetricRow(label.substringBefore(' '), label.substringAfter(' ', missingDelimiterValue = label))
                }
            }

            Text("Retry and safety", style = MaterialTheme.typography.titleSmall)
            TidyMetricRow("Retry", state.retryLabel ?: "n/a")
            TidyMetricRow("Retry policy", state.retryPolicyLabel ?: "n/a")
            TidyMetricRow("Safety", state.safetyLabel ?: "n/a")
            state.safetyThresholdLabels.forEachIndexed { index, label ->
                TidyMetricRow(
                    label = when (index) {
                        0 -> "Bitrate limit"
                        1 -> "Volume limit"
                        2 -> "Watchdog"
                        else -> "Safety"
                    },
                    value = label,
                )
            }
            Text(
                text = "The uploader sends only valid RTCM3 frames extracted from the receiver stream. Receiver telemetry such as OBSVM, OBSVMCMPB, BESTSAT and NMEA is not uploaded.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private data class SatelliteMonitorCardColors(
    val background: Color,
    val frequencyBackground: Color,
    val infoBackground: Color,
    val border: Color,
    val segmentBorder: Color,
    val emptySegment: Color,
    val title: Color,
    val bodyText: Color,
    val mutedText: Color,
    val roverVisible: Color,
    val roverUsed: Color,
    val baseVisible: Color,
    val baseUsed: Color,
    val freshDot: Color,
    val staleDot: Color,
    val unavailableDot: Color,
) {
    fun dotColor(freshness: SatelliteMonitorSourceFreshness): Color =
        when (freshness) {
            SatelliteMonitorSourceFreshness.FRESH -> freshDot
            SatelliteMonitorSourceFreshness.STALE -> staleDot
            SatelliteMonitorSourceFreshness.UNAVAILABLE -> unavailableDot
        }
}

@Composable
private fun satelliteMonitorCardColors(
    preference: SatelliteMonitorCardThemePreference,
): SatelliteMonitorCardColors {
    val rover = Color(0xFF2F7FD8)
    val base = Color(0xFFE6B73D)
    return when (preference) {
        SatelliteMonitorCardThemePreference.LIGHT -> SatelliteMonitorCardColors(
            background = MaterialTheme.colorScheme.surfaceContainerLow,
            frequencyBackground = MaterialTheme.colorScheme.surface,
            infoBackground = MaterialTheme.colorScheme.surface,
            border = MaterialTheme.colorScheme.outlineVariant,
            segmentBorder = MaterialTheme.colorScheme.outlineVariant,
            emptySegment = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.48f),
            title = MaterialTheme.colorScheme.primary,
            bodyText = MaterialTheme.colorScheme.onSurface,
            mutedText = MaterialTheme.colorScheme.onSurfaceVariant,
            roverVisible = rover.copy(alpha = 0.32f),
            roverUsed = rover,
            baseVisible = base.copy(alpha = 0.38f),
            baseUsed = base,
            freshDot = Color(0xFF2E7D32),
            staleDot = Color(0xFFE0A100),
            unavailableDot = MaterialTheme.colorScheme.outline,
        )
        SatelliteMonitorCardThemePreference.DARK -> SatelliteMonitorCardColors(
            background = Color(0xFF111827),
            frequencyBackground = Color(0xFF172235),
            infoBackground = Color(0xFF101827),
            border = Color(0xFF2C3B53),
            segmentBorder = Color(0xFF26344A),
            emptySegment = Color(0xFF202B3D),
            title = Color(0xFF9CC9FF),
            bodyText = Color(0xFFE5EDF8),
            mutedText = Color(0xFFAAB7C8),
            roverVisible = Color(0xFF2F7FD8).copy(alpha = 0.42f),
            roverUsed = Color(0xFF5AA9FF),
            baseVisible = Color(0xFFE6B73D).copy(alpha = 0.44f),
            baseUsed = Color(0xFFFFD45A),
            freshDot = Color(0xFF65D46E),
            staleDot = Color(0xFFFFC64D),
            unavailableDot = Color(0xFF64748B),
        )
    }
}

@Composable
private fun RecordingCard(
    state: DashboardState,
    onHelp: (HelpTopic) -> Unit,
) {
    DashboardCard(
        title = "Recording",
        cardHeight = RecordingDashboardCardHeight,
        helpTopic = HelpTopic.TX_TO_RECEIVER,
        onHelp = onHelp,
    ) {
        MajorValue(state.files.sessionLocation)
        Metric("Session total", state.files.sessionTotalBytes)
        val received = state.files.receiverBytesReceived
        if (received == null) Metric("receiver-rx.raw", state.files.receiverRxBytes)
        else Metric("Receiver RX (not saved)", received)
        Metric("TX to receiver", state.files.txToReceiverBytes)
        if (received == null) Metric("correction-input.raw", state.files.ntripBytes)
        Metric("NMEA export", state.files.nmeaBytes)
        Metric("ZIP share", state.files.zipShareLabel)
    }
}

@Composable
private fun SetupProfilesCard(
    state: DashboardState,
    onSettingsSet: () -> Unit,
) {
    DashboardCard(
        title = "Setup profiles",
        cardHeight = SetupProfilesDashboardCardHeight,
        helpTopic = null,
        onHelp = {},
    ) {
        ClickableMetric("Settings set", state.profiles.settingsSet, onClick = onSettingsSet)
        Metric("Command profile", state.profiles.commandProfile)
        Metric("Baud", state.profiles.baudProfile)
        Metric("NTRIP caster", state.profiles.ntripCasterProfile)
        Metric("Recording policy", state.profiles.recordingOutputProfile)
        Metric("Storage profile", state.profiles.storageLocationProfile)
    }
}

@Composable
private fun DashboardCard(
    title: String,
    cardHeight: Dp,
    helpTopic: HelpTopic?,
    onHelp: (HelpTopic) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth().heightIn(min = cardHeight),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(DashboardCardHeaderHeight),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (helpTopic != null) {
                    CompactHelpIcon(
                        contentDescription = "$title help",
                        onClick = { onHelp(helpTopic) },
                    )
                }
            }
            content()
        }
    }
}

@Composable
private fun CompactHelpIcon(
    contentDescription: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .width(18.dp)
            .height(18.dp)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = "i",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MajorValue(value: String) {
    Text(
        modifier = Modifier
            .fillMaxWidth()
            .height(DashboardMajorValueHeight),
        text = value,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Metric(label: String, value: String) {
    TidyMetricRow(
        label = label,
        value = value,
        modifier = Modifier.heightIn(min = DashboardMetricRowHeight),
    )
}

@Composable
private fun ClickableMetric(
    label: String,
    value: String,
    onClick: () -> Unit,
) {
    TidyMetricRow(
        label = label,
        value = value,
        modifier = Modifier
            .heightIn(min = DashboardMetricRowHeight)
            .semantics {
                role = Role.Button
                contentDescription = "$label: $value"
            }
            .clickable(onClick = onClick),
    )
}

@Composable
private fun DashedSeparator() {
    val color = TidyColors.Divider
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(DashboardSeparatorHeight),
    ) {
        drawLine(
            color = color,
            start = androidx.compose.ui.geometry.Offset(0f, size.height / 2f),
            end = androidx.compose.ui.geometry.Offset(size.width, size.height / 2f),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f),
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 780)
@Composable
private fun HomeDashboardPortraitPreview() {
    MaterialTheme {
        HomeDashboard(
            state = previewRunningState(),
            onPrimaryAction = {},
            onMenu = {},
            onNtrip = {},
            onUsbPermission = {},
            onMockGps = {},
            onWorkflow = {},
            onSettingsSet = {},
            onDevice = {},
            onInitProfiles = {},
            onUpload = {},
            onStorage = {},
            onSessions = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 780)
@Composable
private fun HomeDashboardReadyMissingPreview() {
    MaterialTheme {
        HomeDashboard(
            state = previewReadyMissingState(),
            onPrimaryAction = {},
            onMenu = {},
            onNtrip = {},
            onUsbPermission = {},
            onMockGps = {},
            onWorkflow = {},
            onSettingsSet = {},
            onDevice = {},
            onInitProfiles = {},
            onUpload = {},
            onStorage = {},
            onSessions = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 820, heightDp = 390)
@Composable
private fun HomeDashboardLandscapePreview() {
    MaterialTheme {
        HomeDashboard(
            state = previewRunningState(),
            onPrimaryAction = {},
            onMenu = {},
            onNtrip = {},
            onUsbPermission = {},
            onMockGps = {},
            onWorkflow = {},
            onSettingsSet = {},
            onDevice = {},
            onInitProfiles = {},
            onUpload = {},
            onStorage = {},
            onSessions = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 820, heightDp = 390)
@Composable
private fun HomeDashboardRailPreview() {
    MaterialTheme {
        HomeDashboard(
            state = previewRunningState(),
            layoutPreference = DashboardLayoutPreference.RAIL,
            onPrimaryAction = {},
            onMenu = {},
            onNtrip = {},
            onUsbPermission = {},
            onMockGps = {},
            onWorkflow = {},
            onSettingsSet = {},
            onDevice = {},
            onInitProfiles = {},
            onUpload = {},
            onStorage = {},
            onSessions = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 780)
@Composable
private fun HomeDashboardSatelliteDarkPreview() {
    MaterialTheme {
        HomeDashboard(
            state = previewRunningState(),
            satelliteMonitorThemePreference = SatelliteMonitorCardThemePreference.DARK,
            onPrimaryAction = {},
            onMenu = {},
            onNtrip = {},
            onUsbPermission = {},
            onMockGps = {},
            onWorkflow = {},
            onSettingsSet = {},
            onDevice = {},
            onInitProfiles = {},
            onUpload = {},
            onStorage = {},
            onSessions = {},
        )
    }
}

private fun previewRunningState(): DashboardState =
    DashboardState.running(
        status = DashboardStatus(
            workflow = "Rover + NTRIP",
            mountpoint = "TUBO00CZE0",
            initProfile = "UM980",
            storage = "SAF folder",
        ),
        position = PositionCardState(
            latLon = "50.087451234, 14.421253456",
            ellipsoidalHeight = "287.423 m",
            altitude = "243.812 m",
            utcTime = "2026-06-08 15:34:12",
            latError = "8 mm",
            lonError = "7 mm",
        ),
        fix = FixCardState(
            fixType = "RTK float",
            satellites = "18 / 31",
            pdop = "1.2",
            hdopVdop = "0.7 / 1.0",
            horizontalAccuracy = "3 cm",
            verticalAccuracy = "6 cm",
            differentialAge = "0.8 s",
            baseline = "42.8 km",
            pppStatus = "Converging",
            rtkStatus = "RTK float",
            rtklibStatus = "Not configured",
        ),
        ntrip = NtripCardState(
            url = "www.euref-ip.be:2101/TUBO00CZE0",
            status = "Streaming",
            transferred = "2.1 MB",
            stationId = "1234",
            baseLatLon = "49.123456, 14.987654",
            rates = "1.8 / 1.8 kB/s",
        ),
        files = FilesCardState(
            sessionLocation = ".../RtkCollector/2026-06-08",
            receiverRxBytes = "18.4 MB",
            txToReceiverBytes = "2.1 MB",
            ntripBytes = "2.1 MB",
            nmeaBytes = "431 kB",
            zipShareEnabled = false,
        ),
        satelliteMonitor = SatelliteMonitorDashboardState.preview(),
    )

private fun previewReadyMissingState(): DashboardState =
    DashboardState.planned(
        workflow = "n/a",
        mountpoint = "n/a",
        initProfile = "n/a",
        storage = "Storage location profile",
        position = PositionCardState(
            latLon = "n/a",
            ellipsoidalHeight = "n/a",
            altitude = "n/a",
            utcTime = "n/a",
            latError = "n/a",
            lonError = "n/a",
        ),
        fix = FixCardState(
            fixType = "Not recording",
            satellites = "0 / 0",
            pdop = "n/a",
            hdopVdop = "n/a",
            horizontalAccuracy = "n/a",
            verticalAccuracy = "n/a",
            differentialAge = "n/a",
            baseline = "n/a",
            pppStatus = "n/a",
            rtkStatus = "n/a",
            rtklibStatus = "Not configured",
        ),
        ntrip = NtripCardState(
            url = "n/a",
            status = "Disconnected",
            transferred = "0 B",
            stationId = "n/a",
            baseLatLon = "n/a",
            rates = "0 / 0 B/s",
        ),
        files = FilesCardState(
            sessionLocation = "n/a",
            receiverRxBytes = "0 B",
            txToReceiverBytes = "0 B",
            ntripBytes = "0 B",
            nmeaBytes = "0 B",
            zipShareEnabled = false,
        ),
    )
