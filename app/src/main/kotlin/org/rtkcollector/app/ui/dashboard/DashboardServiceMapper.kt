package org.rtkcollector.app.ui.dashboard

import android.content.Intent
import org.rtkcollector.app.alarms.TransferIncident
import org.rtkcollector.app.recording.CorrectionHandoverPhase
import org.rtkcollector.app.recording.RecordingForegroundService
import org.rtkcollector.core.correction.NtripTransportMode

fun dashboardStateFromRecordingIntent(intent: Intent): DashboardState {
    val running = intent.getBooleanExtra(RecordingForegroundService.EXTRA_STATE_RUNNING, false)
    val lifecycle = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_LIFECYCLE)
    val receiverBusy = running || lifecycle in setOf("STARTING", "RECORDING", "STOPPING")
    val stopSessionId = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SETUP_SESSION_ID)
        ?.takeIf { it.isNotBlank() && (lifecycle == "STARTING" || lifecycle == "RECORDING" && running) }
    val lastError = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_ERROR)
    val errorCategory = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_ERROR_CATEGORY) ?: "NONE"
    val errorSeverity = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_ERROR_SEVERITY) ?: "NONE"
    val errorTransferIncident = TransferIncident.fromWire(
        intent.getLongArrayExtra(RecordingForegroundService.EXTRA_STATE_ERROR_TRANSFER_INCIDENT))
    val uploadLabel = dashboardUploadStatusLabel(
        uploadState = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_STATE),
        uploadUrl = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_URL),
    )
    val status = DashboardStatus(
        settingsSet = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SETTINGS_SET_LABEL) ?: "n/a",
        workflow = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_WORKFLOW_LABEL) ?: "n/a",
        mountpoint = mountpointFromUrl(intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_NTRIP_URL)),
        initProfile = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RECEIVER_LABEL) ?: "n/a",
        upload = uploadLabel,
        storage = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_STORAGE_LABEL) ?: "n/a",
    )
    val receiverFamily = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RECEIVER_FAMILY)
        ?: status.initProfile
    val position = PositionCardState(
        latLon = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_LAT_LON) ?: "n/a",
        ellipsoidalHeight = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_ELLIPSOIDAL_HEIGHT) ?: "n/a",
        altitude = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_ALTITUDE) ?: "n/a",
        baseCandidateLatDeg = finiteDoubleExtra(intent, RecordingForegroundService.EXTRA_STATE_BASE_CANDIDATE_LAT),
        baseCandidateLonDeg = finiteDoubleExtra(intent, RecordingForegroundService.EXTRA_STATE_BASE_CANDIDATE_LON),
        baseCandidateEllipsoidalHeightM = finiteDoubleExtra(
            intent,
            RecordingForegroundService.EXTRA_STATE_BASE_CANDIDATE_ELLIPSOIDAL_HEIGHT,
        ),
        baseCandidateMslAltitudeM = finiteDoubleExtra(
            intent,
            RecordingForegroundService.EXTRA_STATE_BASE_CANDIDATE_MSL_ALTITUDE,
        ),
        utcTime = displayUtcTime(intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_UTC_TIME)),
        latError = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_LAT_ERROR) ?: "n/a",
        lonError = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_LON_ERROR) ?: "n/a",
        baseAverageSummary = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_AVERAGE_SUMMARY),
        baseAverageWarning = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_AVERAGE_WARNING),
        baseAverageActive = intent.getBooleanExtra(RecordingForegroundService.EXTRA_STATE_BASE_AVERAGE_ACTIVE, false),
        baseAverageLatDeg = finiteDoubleExtra(intent, RecordingForegroundService.EXTRA_STATE_BASE_AVERAGE_LAT),
        baseAverageLonDeg = finiteDoubleExtra(intent, RecordingForegroundService.EXTRA_STATE_BASE_AVERAGE_LON),
        baseAverageHeightM = finiteDoubleExtra(intent, RecordingForegroundService.EXTRA_STATE_BASE_AVERAGE_HEIGHT),
        baseAverageMslAltitudeM = finiteDoubleExtra(
            intent,
            RecordingForegroundService.EXTRA_STATE_BASE_AVERAGE_MSL_ALTITUDE,
        ),
        baseAverageSampleCount = intent.getIntExtra(
            RecordingForegroundService.EXTRA_STATE_BASE_AVERAGE_SAMPLE_COUNT,
            0,
        ),
    )
    val ggaFixQuality = intent.getIntExtra(RecordingForegroundService.EXTRA_STATE_GGA_FIX_QUALITY, -1).takeIf { it >= 0 }
    val bestnavPositionType = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BESTNAV_POSITION_TYPE)
    val pppStatus = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_PPP_STATUS)
    val bestSolutionSource = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BEST_SOLUTION_SOURCE) ?: "n/a"
    val bestSolutionFix = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BEST_SOLUTION_FIX) ?: "n/a"
    val fix = FixCardState(
        fixType = if (intent.hasExtra(RecordingForegroundService.EXTRA_STATE_BEST_SOLUTION_FIX)) {
            displayFixClass(bestSolutionFix)
        } else {
            displayFixType(bestnavPositionType, ggaFixQuality, bestSolutionFix)
        },
        satellites = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SATELLITES) ?: "n/a",
        pdop = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_PDOP) ?: "n/a",
        hdopVdop = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_HDOP_VDOP) ?: "n/a",
        horizontalAccuracy = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_HORIZONTAL_ACCURACY) ?: "n/a",
        verticalAccuracy = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_VERTICAL_ACCURACY) ?: "n/a",
        differentialAge = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_DIFFERENTIAL_AGE) ?: "n/a",
        baseline = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASELINE) ?: "n/a",
        pppStatus = displayPppStatus(pppStatus),
        rtkStatus = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RECEIVER_RTK_STATUS) ?: "n/a",
        receiverFrequency = run {
            val um980 = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_UM980_FREQUENCY)
                ?: DefaultUm980ReceiverFrequency
            val ublox = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_UBLOX_FREQUENCY)
                ?: DefaultUbloxReceiverFrequency
            when {
                receiverFamily.startsWith("ublox", ignoreCase = true) -> ublox
                receiverFamily.startsWith("um980", ignoreCase = true) ||
                    receiverFamily.startsWith("unicore", ignoreCase = true) -> um980
                frequencyLineHasMeasuredValues(ublox) -> ublox
                else -> um980
            }
        },
        receiverMode = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_UM980_MODE) ?: "n/a",
        bestSolution = "$bestSolutionFix from $bestSolutionSource",
        mockLocation = displayMockLocationMonitor(
            state = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_PHASE) ?: "OFF",
            lastIntervalMs = positiveLongExtra(intent, RecordingForegroundService.EXTRA_STATE_MOCK_LOCATION_INTERVAL_MS),
            solutionAgeMs = positiveLongExtra(
                intent,
                RecordingForegroundService.EXTRA_STATE_MOCK_LOCATION_SOLUTION_AGE_MS,
            ),
            issue = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_ISSUE),
            sourceEngine = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_MOCK_LOCATION_SOURCE_ENGINE),
        ),
    )
    val handoverPhase = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_NTRIP_HANDOVER_PHASE)
        ?.let { name -> CorrectionHandoverPhase.entries.firstOrNull { it.name == name } }
    val ntrip = NtripCardState(
        url = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_NTRIP_URL) ?: "n/a",
        status = when (handoverPhase) {
            CorrectionHandoverPhase.PREVIOUS -> "Previous source"
            CorrectionHandoverPhase.CHECKING -> "Checking new source"
            CorrectionHandoverPhase.RESTORING -> "Restoring previous source"
            CorrectionHandoverPhase.DISCONNECTED -> "Disconnected"
            null -> displayCorrectionNtripStatus(intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_NTRIP))
        },
        switchMessage = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_NTRIP_SWITCH_MESSAGE),
        switchPending = intent.getBooleanExtra(RecordingForegroundService.EXTRA_STATE_NTRIP_SWITCH_PENDING, false),
        handoverPhase = handoverPhase,
        lastUpdated = displayCorrectionLastUpdatedAt(
            positiveLongExtra(intent, RecordingForegroundService.EXTRA_STATE_CORRECTION_LAST_UPDATED_AT),
        ),
        transferred = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_NTRIP_TRANSFERRED) ?: "0 B",
        stationId = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_NTRIP_STATION_ID) ?: "n/a",
        baseLatLon = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_NTRIP_BASE_LAT_LON) ?: "n/a",
        rates = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_NTRIP_RATES) ?: "n/a",
        uploadStatus = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_STATE)
            ?: "Disabled",
        uploadUrl = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_URL) ?: "n/a",
        uploadBytes = formatBytes(
            intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_BYTES, 0),
        ),
        uploadDroppedBytes = formatBytes(
            intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_DROPPED_BYTES, 0),
        ),
        uploadLastError = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_LAST_ERROR),
    )
    val casterUpload = casterUploadCardFrom(intent)
    val rtklib = rtklibCardFrom(intent)
    val satelliteMonitor = satelliteMonitorFrom(intent)
    val solutionOnly = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_OBSERVATION_STORAGE) == "SOLUTION_ONLY"
    val files = FilesCardState(
        sessionLocation = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SESSION_PATH) ?: "n/a",
        sessionTotalBytes = formatBytes(
            intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_SESSION_TOTAL_BYTES, 0),
        ),
        receiverRxBytes = formatBytes(intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_RX_BYTES, 0)),
        txToReceiverBytes = formatBytes(intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_TX_BYTES, 0)),
        ntripBytes = formatBytes(intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_CORRECTION_BYTES, 0)),
        nmeaBytes = formatBytes(intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_NMEA_BYTES, 0)),
        zipShareEnabled = !running,
        receiverBytesReceived = if (solutionOnly) formatBytes(
            intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_RECEIVER_BYTES_RECEIVED, 0)
        ) else null,
    )
    val mockGps = MockGpsDashboardState(
        enabled = running && intent.getBooleanExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_ENABLED, false),
        rateHz = intent.getIntExtra(RecordingForegroundService.EXTRA_STATE_MOCK_LOCATION_RATE_HZ, 1),
        recoveryToken = positiveLongExtra(intent, RecordingForegroundService.EXTRA_STATE_MOCK_GPS_RECOVERY_TOKEN),
        recoveryAction = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_RECOVERY_ACTION),
        cleanupPending = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_PHASE) in
            setOf("CLEANUP_PENDING", "RESET_REQUIRED"),
        permissionRequired = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_ISSUE) == "PERMISSION",
        sessionId = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_SESSION_ID),
        revision = positiveLongExtra(intent, RecordingForegroundService.EXTRA_STATE_MOCK_GPS_REVISION),
        receiverGeneration = positiveLongExtra(intent, RecordingForegroundService.EXTRA_STATE_MOCK_GPS_GENERATION),
    )
    val profiles = ProfilesCardState(
        settingsSet = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SETTINGS_SET_LABEL) ?: "n/a",
        commandProfile = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SETTINGS_COMMAND_PROFILE_LABEL) ?: "n/a",
        baudProfile = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SETTINGS_BAUD_PROFILE_LABEL) ?: "n/a",
        ntripCasterProfile = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SETTINGS_NTRIP_CASTER_PROFILE_LABEL)
            ?: "n/a",
        recordingOutputProfile = intent.getStringExtra(
            RecordingForegroundService.EXTRA_STATE_SETTINGS_RECORDING_OUTPUT_PROFILE_LABEL,
        ) ?: "n/a",
        storageLocationProfile = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SETTINGS_STORAGE_PROFILE_LABEL)
            ?: "n/a",
    )
    return if (running) {
        DashboardState.running(
            status = status,
            position = position,
            fix = fix,
            ntrip = ntrip,
            casterUpload = casterUpload,
            rtklib = rtklib,
            files = files,
            profiles = profiles,
            mockGps = mockGps,
            satelliteMonitor = satelliteMonitor,
            lastError = lastError,
            errorCategory = errorCategory,
            errorSeverity = errorSeverity,
        ).copy(
            receiverBusy = receiverBusy,
            stopSessionId = stopSessionId,
            errorTransferIncident = errorTransferIncident,
            discoveryRoverSession = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SETUP_SESSION_ID),
            discoveryRoverLat = finiteDoubleExtra(intent, RecordingForegroundService.EXTRA_STATE_DISCOVERY_ROVER_LAT),
            discoveryRoverLon = finiteDoubleExtra(intent, RecordingForegroundService.EXTRA_STATE_DISCOVERY_ROVER_LON),
            discoveryRoverReceiptMs = intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_DISCOVERY_ROVER_RECEIPT, -1L)
                .takeIf { it >= 0L },
            solutionOnlyStorage = solutionOnly,
            solutionSavingFailed = intent.getBooleanExtra(RecordingForegroundService.EXTRA_STATE_SOLUTION_SAVING_FAILED, false),
            solutionSavingGeneration = intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_SOLUTION_SAVING_GENERATION, -1),
            failedSolutionFiles = intent.getStringArrayExtra(RecordingForegroundService.EXTRA_STATE_FAILED_SOLUTION_FILES)
                .orEmpty().toList(),
            correctionTransport = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_NTRIP_TRANSPORT_MODE)
                ?.let { runCatching { NtripTransportMode.valueOf(it) }.getOrNull() },
            uploadTransport = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_UPLOAD_TRANSPORT_MODE)
                ?.let { runCatching { NtripTransportMode.valueOf(it) }.getOrNull() },
        )
    } else {
        DashboardState.planned(
            workflow = status.workflow,
            mountpoint = status.mountpoint,
            initProfile = status.initProfile,
            upload = status.upload,
            storage = status.storage,
            position = position,
            fix = fix,
            ntrip = ntrip,
            casterUpload = casterUpload,
            files = files,
            profiles = profiles,
            mockGps = mockGps,
            satelliteMonitor = satelliteMonitor.takeIf { it.hasFrequencyGroups }
                ?: SatelliteMonitorDashboardState.unavailable(message = "Satellite monitor starts when recording"),
            lastError = lastError,
            errorCategory = errorCategory,
            errorSeverity = errorSeverity,
        ).copy(receiverBusy = receiverBusy, errorTransferIncident = errorTransferIncident, stopSessionId = stopSessionId)
    }
}

private fun dashboardUploadStatusLabel(
    uploadState: String?,
    uploadUrl: String?,
): String {
    val state = uploadState?.takeIf { it.isNotBlank() } ?: "Disabled"
    val url = uploadUrl?.takeIf { it.isNotBlank() }
    return if (state.equals("Disabled", ignoreCase = true) && url == null) {
        "Off"
    } else {
        url ?: state
    }
}

private fun casterUploadCardFrom(intent: Intent): CasterUploadCardState {
    val url = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_URL)
        ?.takeIf { it.isNotBlank() }
        ?: "n/a"
    val state = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_STATE)
        ?.takeIf { it.isNotBlank() }
        ?: "Disabled"
    val enabled = !url.equals("n/a", ignoreCase = true) ||
        !state.equals("Disabled", ignoreCase = true)
    val droppedBytes = intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_DROPPED_BYTES, 0)
    val retryDelay = intent.getIntExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_RETRY_DELAY_SECONDS, 0)
    val failures = intent.getIntExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_CONSECUTIVE_FAILURES, 0)
    val retryMode = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_RETRY_MODE)
        ?.takeIf { it.isNotBlank() }
    val safetyEnabled = intent.getBooleanExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_ENABLED, false)
    val safetyForced = intent.getBooleanExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_FORCED, false)
    return CasterUploadCardState(
        enabled = enabled,
        statusLabel = displayCasterUploadStatus(state),
        mountpointLabel = url,
        uploadedLabel = formatBytes(intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_BYTES, 0)),
        bitrateLabel = "%.1f kbps".format(
            java.util.Locale.US,
            intent.getDoubleExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_BITRATE_KBPS, 0.0),
        ),
        totalRtcmHzLabel = "%.1f Hz".format(
            java.util.Locale.US,
            intent.getDoubleExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_RTCM_HZ, 0.0),
        ),
        messageRateLabels = casterUploadMessageRateLabels(
            intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_MESSAGE_RATES),
        ),
        droppedLabel = formatBytes(droppedBytes),
        lastErrorLabel = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_LAST_ERROR)
            ?.takeIf { it.isNotBlank() },
        stopReasonLabel = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_STOP_REASON)
            ?.takeIf { it.isNotBlank() }
            ?.let(::displayCasterUploadStopReason),
        retryLabel = buildString {
            retryMode?.let { append(it.lowercase().replaceFirstChar(Char::uppercaseChar)) }
            if (retryDelay > 0) {
                if (isNotEmpty()) append(", ")
                append("retry in ${retryDelay}s")
            }
            if (failures > 0) {
                if (isNotEmpty()) append(", ")
                append("$failures failure")
                if (failures != 1) append('s')
            }
        }.takeIf { it.isNotBlank() },
        safetyLabel = when {
            safetyForced -> "Safety forced"
            safetyEnabled -> "Safety on"
            else -> "Safety off"
        },
        safetyThresholdLabels = casterUploadSafetyThresholdLabels(intent),
        retryPolicyLabel = casterUploadRetryPolicyLabel(intent),
    )
}

private fun casterUploadSafetyThresholdLabels(intent: Intent): List<String> =
    listOf(
        "${intent.getIntExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_MAX_BITRATE_KBPS, 35)} kbps over " +
            "${intent.getIntExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_BITRATE_WINDOW_SECONDS, 60)} s",
        "${intent.getIntExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_SAFETY_MAX_SESSION_UPLOAD_MB, 500)} MB session cap",
        "${intent.getIntExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_NO_DATA_TIMEOUT_SECONDS, 12)} s no-data watchdog",
    )

private fun casterUploadRetryPolicyLabel(intent: Intent): String {
    val mode = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_RETRY_MODE)
        ?.takeIf { it.isNotBlank() }
        ?: "n/a"
    val limit = intent.getIntExtra(
        RecordingForegroundService.EXTRA_STATE_BASE_CASTER_UPLOAD_STOP_AFTER_CONSECUTIVE_FAILURES,
        5,
    )
    return "${mode.lowercase().replaceFirstChar(Char::uppercaseChar)}, stop after $limit failure" +
        (if (limit == 1) "" else "s")
}

private fun displayCorrectionNtripStatus(value: String?): String = when (value?.uppercase()) {
    "STREAMING" -> "Connected"
    "CONNECTING", "RESOLVING" -> "Connecting"
    "AUTHENTICATING" -> "Authenticating"
    "RECONNECT_WAIT" -> "Retrying"
    "PREVIOUS" -> "Previous source"
    "SWITCHING" -> "Checking new source"
    "RESTORING" -> "Restoring previous source"
    "DISCONNECTED" -> "Disconnected"
    "AUTH_ERROR" -> "Auth failure"
    "TLS_ERROR" -> "TLS failure"
    "NETWORK_ERROR" -> "Connection failed"
    "STOPPED" -> "Disconnected"
    "DISABLED" -> "Off"
    else -> value ?: "n/a"
}

private fun displayCasterUploadStatus(value: String): String =
    when (value.uppercase()) {
        "CONNECTING" -> "Connecting"
        "AUTHENTICATING" -> "Authenticating"
        "STREAMING" -> "Streaming"
        "RECONNECT_WAIT" -> "Retrying"
        "DEGRADED" -> "Degraded"
        "AUTH_ERROR" -> "Auth error"
        "TLS_ERROR" -> "TLS failure"
        "STOPPED" -> "Stopped"
        "IDLE" -> "Configured"
        else -> value.lowercase().replaceFirstChar(Char::uppercaseChar)
    }

private fun displayCasterUploadStopReason(value: String): String =
    when (value.uppercase()) {
        "NO_RTCM_DATA" -> "No RTCM data"
        "BITRATE_LIMIT" -> "Safety stop: bitrate"
        "SESSION_VOLUME_LIMIT" -> "Safety stop: volume"
        "RETRY_LIMIT" -> "Retry limit reached"
        else -> value.replace('_', ' ').lowercase().replaceFirstChar(Char::uppercaseChar)
    }

private fun casterUploadMessageRateLabels(value: String?): List<String> =
    value
        ?.split(',')
        ?.mapNotNull { item ->
            val parts = item.split('=', limit = 2)
            if (parts.size != 2) return@mapNotNull null
            val type = parts[0].trim().toIntOrNull() ?: return@mapNotNull null
            val hz = parts[1].trim().toDoubleOrNull() ?: return@mapNotNull null
            "$type ${"%.1f".format(java.util.Locale.US, hz)} Hz"
        }
        .orEmpty()

private fun satelliteMonitorFrom(intent: Intent): SatelliteMonitorDashboardState {
    val engineLabel = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SATELLITE_MONITOR_ENGINE)
        ?.takeIf { it.isNotBlank() }
        ?: "In-device RTK"
    val sources = satelliteMonitorSourcesFrom(
        intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SATELLITE_MONITOR_SOURCES),
    )
    val message = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SATELLITE_MONITOR_MESSAGE)
        ?.takeIf { it.isNotBlank() }
        ?: "Satellite monitor unavailable"
    val groupText = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_SATELLITE_MONITOR_GROUPS)
        ?.takeIf { it.isNotBlank() }
        ?: return SatelliteMonitorDashboardState.unavailable(
            engineLabel = engineLabel,
            sources = sources,
            message = message,
        )
    val groups = groupText
        .split(';')
        .mapNotNull(::satelliteMonitorFrequencyFrom)
        .groupBy { it.first }
        .map { (constellation, rows) ->
            SatelliteMonitorConstellationGroup(
                label = constellation,
                frequencies = rows
                    .map { it.second }
                    .sortedBy { it.bandLabel },
            )
        }
        .sortedWith(compareBy<SatelliteMonitorConstellationGroup> { it.label.constellationSortRank() }.thenBy { it.label })
    if (groups.isEmpty()) {
        return SatelliteMonitorDashboardState.unavailable(
            engineLabel = engineLabel,
            sources = sources,
            message = message,
        )
    }
    return SatelliteMonitorDashboardState(
        engineLabel = engineLabel,
        sources = sources,
        constellations = groups,
        message = message,
    )
}

private fun satelliteMonitorFrequencyFrom(value: String): Pair<String, SatelliteMonitorFrequencyRow>? {
    val parts = value.split('|')
    if (parts.size != 6) return null
    val constellation = parts[0].trim().takeIf { it.isNotBlank() } ?: return null
    val band = parts[1].trim().takeIf { it.isNotBlank() } ?: return null
    return Pair(
        constellation,
        SatelliteMonitorFrequencyRow(
            bandLabel = band,
            rover = SatelliteMonitorSignalCount(
                used = parts[2].toIntOrNull() ?: return null,
                visible = parts[3].toIntOrNull() ?: return null,
            ),
            base = SatelliteMonitorSignalCount(
                used = parts[4].toIntOrNull() ?: return null,
                visible = parts[5].toIntOrNull() ?: return null,
            ),
        ),
    )
}

private fun String.constellationSortRank(): Int =
    when (trim().uppercase()) {
        "GPS" -> 0
        "GALILEO", "GAL" -> 1
        "GLONASS", "GLO" -> 2
        else -> 3
    }

private fun satelliteMonitorSourcesFrom(value: String?): SatelliteMonitorSourceStatuses {
    val parsed = value
        ?.split(';')
        ?.mapNotNull { item ->
            val parts = item.split(':', limit = 2)
            if (parts.size != 2) return@mapNotNull null
            parts[0].trim().uppercase() to sourceFreshnessFrom(parts[1])
        }
        ?.toMap()
        .orEmpty()
    return SatelliteMonitorSourceStatuses(
        rover = SatelliteMonitorSourceStatus("R", parsed["R"] ?: SatelliteMonitorSourceFreshness.UNAVAILABLE),
        base = SatelliteMonitorSourceStatus("B", parsed["B"] ?: SatelliteMonitorSourceFreshness.UNAVAILABLE),
        solution = SatelliteMonitorSourceStatus("S", parsed["S"] ?: SatelliteMonitorSourceFreshness.UNAVAILABLE),
    )
}

private fun sourceFreshnessFrom(value: String): SatelliteMonitorSourceFreshness =
    runCatching { SatelliteMonitorSourceFreshness.valueOf(value.trim().uppercase()) }
        .getOrDefault(SatelliteMonitorSourceFreshness.UNAVAILABLE)

private fun rtklibCardFrom(intent: Intent): RtklibCardState? {
    val state = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_STATE)
        ?: "Disabled"
    if (state.equals("Disabled", ignoreCase = true)) {
        return null
    }
    return RtklibCardState(
        state = state,
        routePlan = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_ROUTE_PLAN) ?: "n/a",
        snapshotId = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_SNAPSHOT_ID) ?: "n/a",
        lastError = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_LAST_ERROR) ?: "n/a",
        fixClass = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_FIX_CLASS) ?: "n/a",
        age = positiveLongExtra(intent, RecordingForegroundService.EXTRA_STATE_RTKLIB_SOLUTION_AGE_MS)
            ?.let { "${it} ms" }
            ?: "n/a",
        latLon = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_LAT_LON) ?: "n/a",
        ellipsoidalHeight = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_ELLIPSOIDAL_HEIGHT)
            ?: "n/a",
        accuracyHv = intent.getStringExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_ACCURACY_HV) ?: "n/a",
        roverQueue = formatBytes(intent.getIntExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_ROVER_QUEUE_BYTES, 0).toLong()),
        correctionQueue = formatBytes(
            intent.getIntExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_CORRECTION_QUEUE_BYTES, 0).toLong(),
        ),
        dropped = formatBytes(
            intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_DROPPED_ROVER_BYTES, 0),
        ) + " / " + formatBytes(
            intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_DROPPED_CORRECTION_BYTES, 0),
        ),
        decoded = "${intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_DECODED_ROVER_EPOCHS, 0)} rover / " +
            "${intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_DECODED_CORRECTION_MESSAGES, 0)} corr",
        outputs = "${intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_OUTPUT_NMEA_LINES, 0)} NMEA / " +
            "${intent.getLongExtra(RecordingForegroundService.EXTRA_STATE_RTKLIB_OUTPUT_POS_LINES, 0)} POS",
    )
}

internal fun frequencyLineHasMeasuredValues(line: String): Boolean =
    line
        .removeSuffix(" Hz")
        .substringAfterLast(' ', missingDelimiterValue = "")
        .any(Char::isDigit)

private fun mountpointFromUrl(url: String?): String =
    url
        ?.takeUnless { it.equals("n/a", ignoreCase = true) }
        ?.substringAfterLast('/')
        ?.takeIf { it.isNotBlank() && it != url }
        ?: "n/a"

private fun finiteDoubleExtra(intent: Intent, key: String): Double? =
    intent.getDoubleExtra(key, Double.NaN).takeIf { it.isFinite() }

private fun positiveLongExtra(intent: Intent, key: String): Long? =
    intent.getLongExtra(key, -1L).takeIf { it >= 0L }

private fun displayCorrectionLastUpdatedAt(epochMillis: Long?): String =
    displayEpochMillisUtc(epochMillis?.takeIf { it >= MinimumCorrectionDisplayEpochMillis })

private const val MinimumCorrectionDisplayEpochMillis = 1_577_836_800_000L

internal fun displayMockLocationMonitor(
    state: String,
    lastIntervalMs: Long?,
    solutionAgeMs: Long?,
    issue: String? = null,
    sourceEngine: String? = null,
): String {
    val status = when (state) {
        "PUBLISHED" -> "Published"
        "PENDING" -> "Pending"
        "WAITING_FOR_FIX" -> "Waiting for fresh fix"
        "NOT_PERMITTED" -> "Select mock location app in Developer options"
        "FAILED" -> if (issue == "UNAVAILABLE") "Mock GPS unavailable" else "Provider failure"
        "CLEANUP_PENDING" -> "Cleanup pending"
        "RESET_REQUIRED" -> "Reset required"
        else -> "Off"
    }
    if (state != "PUBLISHED") return status
    val parts = mutableListOf(status)
    lastIntervalMs?.takeIf { it > 0L }?.let {
        parts[0] += " %.1f Hz".format(java.util.Locale.US, 1000.0 / it.toDouble())
        parts += "last ${it} ms"
    }
    when (sourceEngine) {
        "RTKLIB_REALTIME" -> parts += "RTKLIB"
        "DEVICE_INTERNAL", "RECEIVER_PPP", "GENERIC_NMEA" -> parts += "Receiver"
    }
    solutionAgeMs?.let { parts += "age ${it} ms" }
    return parts.joinToString(" | ")
}

private fun displayFixType(
    bestnavPositionType: String?,
    ggaFixQuality: Int?,
    bestSolutionFix: String?,
): String {
    if (bestnavPositionType.equals("PPP_CONVERGING", ignoreCase = true)) {
        interpretGgaFixQuality(ggaFixQuality)
            .takeIf(::isMeaningfulSolutionStatus)
            ?.let { return it }
    }
    val bestnav = bestnavPositionType
        ?.takeIf(::isMeaningfulSolutionStatus)
        ?.let(::displayBestnavPositionType)
        ?.takeIf(::isMeaningfulSolutionStatus)
    return bestnav
        ?: interpretGgaFixQuality(ggaFixQuality)
            .takeIf(::isMeaningfulSolutionStatus)
        ?: displayFixClass(bestSolutionFix)
}

private fun displayPppStatus(pppStatus: String?): String =
    when (pppStatus?.trim()?.uppercase()) {
        null, "", "N/A" -> "n/a"
        "NONE" -> "PPP not started"
        "INSUFFICIENT_OBS" -> "PPP not started"
        "NO_CONVERGENCE" -> "PPP no convergence"
        "PPP_CONVERGING" -> "PPP converging"
        "PPP" -> "PPP converged"
        else -> pppStatus.orEmpty()
    }

private fun isMeaningfulSolutionStatus(status: String): Boolean =
    status.isNotBlank() &&
        !status.equals("n/a", ignoreCase = true) &&
        !status.equals("NONE", ignoreCase = true)

private fun displayBestnavPositionType(positionType: String): String =
    when (positionType.uppercase()) {
        "PSRDIFF", "SBAS", "INS_PSRDIFF" -> "DGPS"
        "NARROW_FLOAT", "IONOFREE_FLOAT", "L1_FLOAT", "INS_RTKFLOAT" -> "RTK float"
        "NARROW_INT", "WIDE_INT", "L1_INT", "INS_RTKFIXED" -> "RTK fix"
        "SINGLE", "INS_PSRSP" -> "Single"
        "PPP" -> "PPP"
        "PPP_CONVERGING" -> "PPP converging"
        else -> positionType
    }

private fun displayFixClass(fixClass: String?): String =
    when (fixClass?.trim()?.uppercase()) {
        "SINGLE" -> "Single"
        "DGPS", "SBAS" -> "DGPS"
        "RTK_FLOAT" -> "RTK float"
        "RTK_FIXED" -> "RTK fix"
        "PPP_CONVERGED" -> "PPP"
        "PPP_CONVERGING" -> "PPP converging"
        else -> "n/a"
    }
