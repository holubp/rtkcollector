package org.rtkcollector.app.ui.dashboard

import org.rtkcollector.app.alarms.TransferIncident
import org.rtkcollector.app.diagnostics.DiagnosticCode

import org.rtkcollector.app.profile.NtripCasterUploadProfile
import org.rtkcollector.app.profile.ActiveSetupOptionKey
import org.rtkcollector.app.profile.RecordingSettingsSet
import org.rtkcollector.app.profile.StorageProfile
import org.rtkcollector.app.profile.StorageProfileOverride
import org.rtkcollector.app.profile.RecordingPolicyProfile
import org.rtkcollector.app.recording.SetupBridgeState
import org.rtkcollector.app.recording.SetupBridgeReceipt
import org.rtkcollector.app.recording.SetupPatchRequest
import org.rtkcollector.app.recording.CorrectionHandoverPhase
import org.rtkcollector.app.mocklocation.MockGpsStatus
import org.rtkcollector.app.mocklocation.MockGpsRecoveryAction
import org.rtkcollector.app.profile.effectiveBaseCasterUploadEnabled
import org.rtkcollector.app.profile.effectiveNtripCasterUploadProfileRef
import org.rtkcollector.app.profile.isOptionLocked
import org.rtkcollector.app.ui.profiles.ProfileListRow
import org.rtkcollector.core.correction.NtripTransportMode

data class DashboardState(
    val isRecording: Boolean,
    val status: DashboardStatus,
    val position: PositionCardState,
    val fix: FixCardState,
    val ntrip: NtripCardState,
    val casterUpload: CasterUploadCardState = CasterUploadCardState(),
    val rtklib: RtklibCardState? = null,
    val files: FilesCardState,
    val profiles: ProfilesCardState,
    val mockGps: MockGpsDashboardState = MockGpsDashboardState(),
    val satelliteMonitor: SatelliteMonitorDashboardState = SatelliteMonitorDashboardState.unavailable(),
    val primaryAction: DashboardAction,
    val secondaryActions: List<DashboardAction>,
    val lastError: String? = null,
    val errorCategory: String = "NONE",
    val errorSeverity: String = "NONE",
    val correctionTransport: NtripTransportMode? = null,
    val uploadTransport: NtripTransportMode? = null,
    val receiverBusy: Boolean = isRecording,
    val solutionSavingFailed: Boolean = false,
    val solutionSavingGeneration: Long = -1,
    val failedSolutionFiles: List<String> = emptyList(),
    val solutionOnlyStorage: Boolean = false,
    val discoveryRoverSession: String? = null,
    val discoveryRoverLat: Double? = null,
    val discoveryRoverLon: Double? = null,
    val discoveryRoverReceiptMs: Long? = null,
    val errorTransferIncident: TransferIncident? = null,
    val stopSessionId: String? = null,
) {
    fun withCurrentMockStatus(status: MockGpsStatus, setup: SetupBridgeState?): DashboardState {
        val running = setup
        val pendingCleanup = status.phase.name in setOf("CLEANUP_PENDING", "RESET_REQUIRED")
        val currentSetup = isRecording && mockGps.sessionId != null &&
            running?.sessionId == mockGps.sessionId && running.mockEnabled == mockGps.enabled &&
            running.mockRateHz == mockGps.rateHz
        val currentStatus = currentSetup && mockGps.revision != null &&
            status.sessionId == mockGps.sessionId && status.revision == mockGps.revision &&
            status.receiverGeneration == mockGps.receiverGeneration
        val useRecovery = !isRecording || currentStatus || pendingCleanup
        return copy(
            mockGps = mockGps.copy(
                enabled = running?.mockEnabled ?: mockGps.enabled,
                rateHz = running?.mockRateHz ?: mockGps.rateHz,
                recoveryToken = if (useRecovery) status.recoveryToken else mockGps.recoveryToken,
                recoveryAction = if (useRecovery) status.recoveryAction?.name else mockGps.recoveryAction,
                cleanupPending = if (useRecovery) pendingCleanup else mockGps.cleanupPending,
                permissionRequired = if (useRecovery) status.issue?.name == "PERMISSION" else mockGps.permissionRequired,
            ),
            status = this.status.copy(fixedMockGps = running?.lockedOptions?.contains(
                ActiveSetupOptionKey.RECORDING_OUTPUT) ?: this.status.fixedMockGps),
            fix = when {
                !isRecording -> fix.copy(mockLocation = displayMockLocationMonitor(
                    status.phase.name, null, null, issue = status.issue?.name,
                ))
                currentStatus -> fix.copy(mockLocation = displayMockLocationMonitor(status.phase.name,
                    status.intervalMs, status.ageMs, issue = status.issue?.name, sourceEngine = status.sourceEngine?.name))
                running?.mockEnabled == false -> fix.copy(mockLocation = "Off")
                currentSetup && mockGps.receiverGeneration != null -> fix
                mockGps.enabled || running?.mockEnabled == true -> fix.copy(mockLocation = "Pending")
                else -> fix
            },
        )
    }

    fun withRecordingLocks(previous: DashboardState, planned: DashboardState): DashboardState =
        if (!isRecording) this else {
            val source = if (previous.isRecording) previous.status else planned.status
            copy(status = status.copy(
                device = planned.status.device,
                fixedSetupItems = source.fixedSetupItems,
                fixedMockGps = source.fixedMockGps,
            ))
        }

    fun withPlannedConfiguration(planned: DashboardState): DashboardState =
        if (isRecording) {
            this
        } else {
            copy(
                status = planned.status,
                fix = fix.copy(receiverFrequency = planned.fix.receiverFrequency),
                rtklib = planned.rtklib,
                profiles = planned.profiles,
                mockGps = planned.mockGps,
                casterUpload = planned.casterUpload,
                satelliteMonitor = planned.satelliteMonitor,
                correctionTransport = planned.correctionTransport,
                uploadTransport = planned.uploadTransport,
                solutionOnlyStorage = planned.solutionOnlyStorage,
            )
        }

    companion object {
        fun planned(
            workflow: String,
            device: String = "Any",
            mountpoint: String,
            initProfile: String,
            upload: String = "Off",
            uploadAvailable: Boolean = true,
            mountpointRequired: Boolean = false,
            uploadEnabled: Boolean = false,
            fixedSetupItems: Set<DashboardSetupItem> = emptySet(),
            fixedMockGps: Boolean = false,
            settingsSetResolved: Boolean = true,
            workflowResolved: Boolean = true,
            workflowOutsideDeviceFilter: Boolean = false,
            mountpointConfigurationResolved: Boolean = true,
            initProfileResolved: Boolean = true,
            uploadConfigurationResolved: Boolean = true,
            storageProfileResolved: Boolean = true,
            storageConfigurationResolved: Boolean = true,
            configurationProblems: List<String> = emptyList(),
            settingsSetOutsideDeviceFilter: Boolean = false,
            initProfileOutsideDeviceFilter: Boolean = false,
            storage: String,
            position: PositionCardState = PositionCardState(),
            fix: FixCardState = FixCardState(),
            ntrip: NtripCardState = NtripCardState(),
            casterUpload: CasterUploadCardState = CasterUploadCardState(),
            rtklib: RtklibCardState? = null,
            files: FilesCardState = FilesCardState(),
            profiles: ProfilesCardState = ProfilesCardState(),
            mockGps: MockGpsDashboardState = MockGpsDashboardState(),
            satelliteMonitor: SatelliteMonitorDashboardState = SatelliteMonitorDashboardState.unavailable(
                message = "Satellite monitor starts when recording",
            ),
            lastError: String? = null,
            errorCategory: String = "NONE",
            errorSeverity: String = "NONE",
            correctionTransport: NtripTransportMode? = null,
            uploadTransport: NtripTransportMode? = null,
            migrationReviewRequired: Boolean = false,
            unresolvedGraphConfiguration: Boolean = configurationProblems.isNotEmpty() && !migrationReviewRequired,
        ): DashboardState =
            DashboardState(
                isRecording = false,
                status = DashboardStatus(
                    workflow = workflow,
                    device = device,
                    mountpoint = mountpoint,
                    initProfile = initProfile,
                    upload = upload,
                    uploadAvailable = uploadAvailable,
                    mountpointRequired = mountpointRequired,
                    uploadEnabled = uploadEnabled,
                    fixedSetupItems = fixedSetupItems,
                    fixedMockGps = fixedMockGps,
                    settingsSetResolved = settingsSetResolved,
                    workflowResolved = workflowResolved,
                    workflowOutsideDeviceFilter = workflowOutsideDeviceFilter,
                    mountpointConfigurationResolved = mountpointConfigurationResolved,
                    initProfileResolved = initProfileResolved,
                    uploadConfigurationResolved = uploadConfigurationResolved,
                    storageProfileResolved = storageProfileResolved,
                    storageConfigurationResolved = storageConfigurationResolved,
                    configurationProblems = configurationProblems,
                    migrationReviewRequired = migrationReviewRequired,
                    unresolvedGraphConfiguration = unresolvedGraphConfiguration,
                    settingsSetOutsideDeviceFilter = settingsSetOutsideDeviceFilter,
                    initProfileOutsideDeviceFilter = initProfileOutsideDeviceFilter,
                    storage = storage,
                    settingsSet = profiles.settingsSet,
                ),
                position = position,
                fix = fix,
                ntrip = ntrip,
                casterUpload = casterUpload,
                rtklib = rtklib,
                files = files,
                profiles = profiles,
                mockGps = mockGps,
                satelliteMonitor = satelliteMonitor,
                primaryAction = DashboardAction("Start", DashboardActionKind.START),
                secondaryActions = listOf(DashboardAction("USB access", DashboardActionKind.USB_PERMISSION)),
                lastError = lastError,
                errorCategory = errorCategory,
                errorSeverity = errorSeverity,
                correctionTransport = correctionTransport,
                uploadTransport = uploadTransport,
            )

        fun running(
            status: DashboardStatus,
            position: PositionCardState,
            fix: FixCardState,
            ntrip: NtripCardState,
            casterUpload: CasterUploadCardState = CasterUploadCardState(),
            rtklib: RtklibCardState? = null,
            files: FilesCardState,
            profiles: ProfilesCardState = ProfilesCardState(),
            mockGps: MockGpsDashboardState = MockGpsDashboardState(),
            satelliteMonitor: SatelliteMonitorDashboardState = SatelliteMonitorDashboardState.unavailable(),
            lastError: String? = null,
            errorCategory: String = "NONE",
            errorSeverity: String = "NONE",
        ): DashboardState =
            DashboardState(
                isRecording = true,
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
                primaryAction = DashboardAction("Stop", DashboardActionKind.STOP),
                secondaryActions = listOf(
                    DashboardAction("NTRIP", DashboardActionKind.NTRIP),
                ),
                lastError = lastError,
                errorCategory = errorCategory,
                errorSeverity = errorSeverity,
            )
    }
}

internal fun matchesPendingMockSnapshot(
    request: SetupPatchRequest,
    settingsSetId: String,
    expected: RecordingPolicyProfile,
    current: SetupBridgeState?,
): Boolean = current != null && current.sessionId == request.sessionId &&
    current.settingsSetId == settingsSetId && request.expectedRevision != Long.MAX_VALUE &&
    current.revision == request.expectedRevision + 1 &&
    current.recordingOutputProfile == expected &&
    current.profileIds[ActiveSetupOptionKey.RECORDING_OUTPUT] == expected.id

internal fun isCurrentMockRecovery(status: MockGpsStatus, token: Long, confirmed: Boolean): Boolean =
    status.recoveryToken == token && when (status.recoveryAction) {
        MockGpsRecoveryAction.RETRY_CLEANUP -> !confirmed
        MockGpsRecoveryAction.RESET -> confirmed
        null -> false
    }

internal fun matchesPendingMockReceipt(
    request: SetupPatchRequest,
    settingsSetId: String,
    expected: RecordingPolicyProfile,
    current: SetupBridgeState?,
    receipt: SetupBridgeReceipt,
): Boolean = receipt.accepted && receipt.requestId == request.requestId &&
    receipt.sessionId == request.sessionId && receipt.settingsSetId == settingsSetId &&
    receipt.selectionRevision == request.selectionRevision && request.expectedRevision != Long.MAX_VALUE &&
    receipt.revision == request.expectedRevision + 1 && current != null &&
    current.sessionId == request.sessionId && current.settingsSetId == settingsSetId &&
    current.revision >= receipt.revision && current.recordingOutputProfile == expected &&
    current.profileIds[ActiveSetupOptionKey.RECORDING_OUTPUT] == expected.id &&
    receipt.profileIds[ActiveSetupOptionKey.RECORDING_OUTPUT] == expected.id

fun DashboardState.errorClipboardText(): String? {
    val message = lastError?.takeIf { it.isNotBlank() } ?: return null
    return "$errorCategory: $message"
}

data class DashboardStatus(
    val settingsSet: String = "n/a",
    val workflow: String = "n/a",
    val device: String = "Any",
    val mountpoint: String = "n/a",
    val initProfile: String = "n/a",
    val upload: String = "Off",
    val uploadAvailable: Boolean = true,
    val mountpointRequired: Boolean = false,
    val uploadEnabled: Boolean = false,
    val fixedSetupItems: Set<DashboardSetupItem> = emptySet(),
    val fixedMockGps: Boolean = false,
    val settingsSetResolved: Boolean = true,
    val workflowResolved: Boolean = true,
    val workflowOutsideDeviceFilter: Boolean = false,
    val mountpointConfigurationResolved: Boolean = true,
    val initProfileResolved: Boolean = true,
    val uploadConfigurationResolved: Boolean = true,
    val storageProfileResolved: Boolean = true,
    val storageConfigurationResolved: Boolean = true,
    val configurationProblems: List<String> = emptyList(),
    val settingsSetOutsideDeviceFilter: Boolean = false,
    val initProfileOutsideDeviceFilter: Boolean = false,
    val storage: String = "n/a",
    val migrationReviewRequired: Boolean = false,
    val unresolvedGraphConfiguration: Boolean = configurationProblems.isNotEmpty() && !migrationReviewRequired,
)

internal const val CompactDashboardTwoColumnMinWidthDp = 340
internal const val DefaultDashboardSetupExpanded = true
internal const val UploadSelectorOffProfileId = "__rtkcollector_upload_off__"
internal const val DefaultUm980ReceiverFrequency =
    "Frequency BESTNAV/GGA/PPPNAV/ADRNAV/RTKSTATUS/OBSVM -/-/-/-/-/- Hz"
internal const val DefaultUbloxReceiverFrequency =
    "Frequency RAWX/SFRBX/TM2/NAV-PVT/NAV-SAT/NAV-DOP/GGA -/-/-/-/-/-/- Hz"

internal fun compactDashboardCardColumnCount(
    availableWidthDp: Int,
    availableHeightDp: Int? = null,
): Int =
    if (availableHeightDp != null && availableHeightDp >= availableWidthDp) {
        1
    } else if (availableWidthDp >= CompactDashboardTwoColumnMinWidthDp) {
        2
    } else {
        1
    }

internal fun shouldUseRailDashboard(
    layoutPreference: DashboardLayoutPreference,
    availableWidthDp: Int,
    availableHeightDp: Int,
): Boolean =
    layoutPreference == DashboardLayoutPreference.RAIL &&
        availableWidthDp >= 640 &&
        availableWidthDp > availableHeightDp

enum class DashboardSetupItem(val label: String) {
    DEVICE("Device"),
    SETTINGS("Settings"),
    WORKFLOW("Workflow"),
    MOUNTPOINT("Mountpoint"),
    INIT_PROFILES("Profiles"),
    UPLOAD("Upload"),
    STORAGE("Storage"),
    SESSIONS("Sessions"),
}

internal fun factoryDashboardTiles(
    graph: org.rtkcollector.app.profile.ActiveSetupProfileGraph,
    ids: Map<ActiveSetupOptionKey, String?>,
    settingsSetFactory: Boolean,
    uploadShown: Boolean,
): Set<DashboardSetupItem> = buildSet {
    if (settingsSetFactory) add(DashboardSetupItem.SETTINGS)
    if (graph.isFactoryProfile(ActiveSetupOptionKey.NTRIP_MOUNTPOINT, ids[ActiveSetupOptionKey.NTRIP_MOUNTPOINT])) {
        add(DashboardSetupItem.MOUNTPOINT)
    }
    if (graph.isFactoryProfile(ActiveSetupOptionKey.RECEIVER_COMMAND, ids[ActiveSetupOptionKey.RECEIVER_COMMAND])) {
        add(DashboardSetupItem.INIT_PROFILES)
    }
    if (uploadShown && graph.isFactoryProfile(
            ActiveSetupOptionKey.NTRIP_CASTER_UPLOAD, ids[ActiveSetupOptionKey.NTRIP_CASTER_UPLOAD],
        )
    ) add(DashboardSetupItem.UPLOAD)
    if (graph.isFactoryProfile(ActiveSetupOptionKey.STORAGE, ids[ActiveSetupOptionKey.STORAGE])) {
        add(DashboardSetupItem.STORAGE)
    }
}

internal val defaultDashboardSetupItems: List<DashboardSetupItem> = listOf(
    DashboardSetupItem.DEVICE,
    DashboardSetupItem.SETTINGS,
    DashboardSetupItem.WORKFLOW,
    DashboardSetupItem.MOUNTPOINT,
    DashboardSetupItem.INIT_PROFILES,
    DashboardSetupItem.UPLOAD,
    DashboardSetupItem.STORAGE,
    DashboardSetupItem.SESSIONS,
)

internal fun effectiveDashboardSetupExpanded(
    preferredExpanded: Boolean,
    status: DashboardStatus,
): Boolean = preferredExpanded || status.requiresSetupAttention()

internal fun DashboardStatus.requiresSetupAttention(): Boolean =
    defaultDashboardSetupItems.any { setupWarningReason(it) != null }

internal fun DashboardStatus.setupDiagnosticCodes(): Set<DiagnosticCode> = buildSet {
    if (migrationReviewRequired) add(DiagnosticCode.SETUP_MIGRATION_REVIEW)
    if (settingsSetOutsideDeviceFilter || workflowOutsideDeviceFilter || initProfileOutsideDeviceFilter) {
        add(DiagnosticCode.PROFILE_OUTSIDE_DEVICE_FILTER)
    }
    if (!settingsSetResolved || settingsSet.isMissingDashboardValue() ||
        !workflowResolved || workflow.isMissingDashboardValue() ||
        !initProfileResolved || initProfile.isMissingDashboardValue() ||
        !storageProfileResolved || !storageConfigurationResolved || storage.isMissingDashboardValue() ||
        mountpointRequired && (!mountpointConfigurationResolved || mountpoint.isMissingMountpointValue()) ||
        uploadEnabled && (!uploadAvailable || !uploadConfigurationResolved) ||
        unresolvedGraphConfiguration) {
        add(DiagnosticCode.SETUP_UNRESOLVED)
    }
}

internal fun DashboardStatus.isSetupItemEnabled(item: DashboardSetupItem): Boolean =
    item !in fixedSetupItems &&
        (item != DashboardSetupItem.UPLOAD || uploadAvailable || uploadEnabled)

internal fun DashboardStatus.setupItemLabel(item: DashboardSetupItem): String =
    if (item in fixedSetupItems) "${item.label} · Fixed" else item.label

internal fun RecordingSettingsSet.fixedDashboardSetupItems(): Set<DashboardSetupItem> = buildSet {
    if (isOptionLocked(ActiveSetupOptionKey.WORKFLOW)) add(DashboardSetupItem.WORKFLOW)
    if (isOptionLocked(ActiveSetupOptionKey.NTRIP_MOUNTPOINT)) add(DashboardSetupItem.MOUNTPOINT)
    if (isOptionLocked(ActiveSetupOptionKey.RECEIVER_COMMAND)) add(DashboardSetupItem.INIT_PROFILES)
    if (isOptionLocked(ActiveSetupOptionKey.NTRIP_CASTER_UPLOAD)) add(DashboardSetupItem.UPLOAD)
    if (isOptionLocked(ActiveSetupOptionKey.STORAGE)) add(DashboardSetupItem.STORAGE)
}

internal fun DashboardStatus.setupWarningReason(item: DashboardSetupItem): String? =
    when (item) {
        DashboardSetupItem.DEVICE -> null
        DashboardSetupItem.SETTINGS -> when {
            !settingsSetResolved -> "Settings set is unavailable"
            configurationProblems.isNotEmpty() -> configurationProblems.first()
            settingsSetOutsideDeviceFilter -> "Settings set is outside active Device filter"
            settingsSet.isMissingDashboardValue() -> "Settings set is missing"
            else -> null
        }
        DashboardSetupItem.WORKFLOW -> when {
            !workflowResolved -> "Workflow is unavailable"
            workflowOutsideDeviceFilter -> "Workflow is outside active Device filter"
            workflow.isMissingDashboardValue() -> "Workflow is missing"
            else -> null
        }
        DashboardSetupItem.MOUNTPOINT ->
            "Required NTRIP configuration is incomplete".takeIf {
                mountpointRequired &&
                    (mountpoint.isMissingMountpointValue() || !mountpointConfigurationResolved)
            }
        DashboardSetupItem.INIT_PROFILES -> when {
            !initProfileResolved -> "Init/shutdown profile is unavailable"
            initProfileOutsideDeviceFilter -> "Init/shutdown profile is outside active Device filter"
            initProfile.isMissingDashboardValue() -> "Init/shutdown profile is missing"
            else -> null
        }
        DashboardSetupItem.UPLOAD ->
            when {
                uploadEnabled && !uploadAvailable -> "NTRIP upload is enabled outside a base workflow"
                uploadEnabled && !uploadConfigurationResolved -> "Enabled NTRIP upload configuration is incomplete"
                else -> null
            }
        DashboardSetupItem.STORAGE -> when {
            !storageProfileResolved -> "Storage profile is unavailable"
            !storageConfigurationResolved -> "Storage configuration is incomplete"
            storage.isMissingDashboardValue() -> "Storage profile is missing"
            else -> null
        }
        DashboardSetupItem.SESSIONS -> null
    }

internal fun String.isMissingDashboardValue(): Boolean {
    val normalized = trim()
    return normalized.isBlank() ||
        normalized.equals("n/a", ignoreCase = true) ||
        normalized.startsWith("Select ", ignoreCase = true) ||
        normalized.equals("Not selected", ignoreCase = true)
}

private fun String.isMissingMountpointValue(): Boolean =
    isMissingDashboardValue() || trim().equals("a", ignoreCase = true)

internal fun dashboardStorageConfigurationResolved(
    profile: StorageProfile?,
    override: StorageProfileOverride?,
): Boolean {
    if (profile == null) return false
    val kind = override?.kind ?: profile.kind
    val treeUri = override?.treeUri ?: profile.treeUri
    val requiresTreeReselection = override?.requiresTreeReselection == true ||
        (override == null && profile.requiresTreeReselection)
    return !requiresTreeReselection && (kind != "SAF_TREE" || !treeUri.isNullOrBlank())
}

internal fun dashboardUploadSelectorRows(
    profiles: List<NtripCasterUploadProfile>,
    selectedSettingsSet: RecordingSettingsSet?,
): List<ProfileListRow> {
    val selectedProfileId = selectedSettingsSet?.effectiveNtripCasterUploadProfileRef()?.id
    val uploadEnabled = selectedSettingsSet?.effectiveBaseCasterUploadEnabled() == true &&
        profiles.any { profile -> isNtripCasterUploadProfileSelected(selectedSettingsSet, profile) }
    return buildList {
        add(
            ProfileListRow(
                id = UploadSelectorOffProfileId,
                name = "Off",
                isProtected = false,
                hasLocalOverrides = false,
                isSelected = !uploadEnabled,
            ),
        )
        profiles.forEach { profile ->
            add(
                ProfileListRow(
                    id = profile.id,
                    name = profile.name,
                    isProtected = profile.isProtected,
                    hasLocalOverrides = false,
                    isSelected = uploadEnabled && profile.id == selectedProfileId,
                    summary = if (profile.enabledByDefault) "Enabled by default" else "",
                ),
            )
        }
    }
}

internal fun isNtripCasterUploadProfileSelected(
    settingsSet: RecordingSettingsSet?,
    profile: NtripCasterUploadProfile,
): Boolean =
    settingsSet?.effectiveBaseCasterUploadEnabled() == true &&
        settingsSet.effectiveNtripCasterUploadProfileRef()?.id == profile.id

data class PositionCardState(
    val latLon: String = "n/a",
    val ellipsoidalHeight: String = "n/a",
    val altitude: String = "n/a",
    val baseCandidateLatDeg: Double? = null,
    val baseCandidateLonDeg: Double? = null,
    val baseCandidateEllipsoidalHeightM: Double? = null,
    val baseCandidateMslAltitudeM: Double? = null,
    val utcTime: String = "n/a",
    val latError: String = "n/a",
    val lonError: String = "n/a",
    val baseAverageSummary: String? = null,
    val baseAverageWarning: String? = null,
    val baseAverageActive: Boolean = false,
    val baseAverageLatDeg: Double? = null,
    val baseAverageLonDeg: Double? = null,
    val baseAverageHeightM: Double? = null,
    val baseAverageMslAltitudeM: Double? = null,
    val baseAverageSampleCount: Int = 0,
)

data class CoordinatePair(
    val lat: String,
    val lon: String,
) {
    val latDouble: Double?
        get() = lat.toDoubleOrNull()

    val lonDouble: Double?
        get() = lon.toDoubleOrNull()

    fun displayLabel(): String = "$lat, $lon"
}

data class BaseCoordinateCandidate(
    val coordinates: CoordinatePair,
    val ellipsoidalHeightM: Double,
    val mslAltitudeM: Double? = null,
    val geoidSeparationM: Double? = null,
    val source: String = "MANUAL",
    val sampleCount: Int = 0,
) {
    fun displayLabel(): String =
        "${coordinates.displayLabel()}, h %.3f m".format(java.util.Locale.US, ellipsoidalHeightM)

    fun toManualBasePositionJsonOrNull(): String? {
        val lat = coordinates.latDouble ?: return null
        val lon = coordinates.lonDouble ?: return null
        return "{" +
            "\"latDeg\":$lat," +
            "\"lonDeg\":$lon," +
            "\"heightM\":$ellipsoidalHeightM," +
            "\"mslAltitudeM\":${mslAltitudeM ?: "null"}," +
            "\"geoidSeparationM\":${geoidSeparationM ?: "null"}," +
            "\"frame\":\"UNKNOWN\"," +
            "\"method\":\"MANUAL_KNOWN_POINT\"," +
            "\"source\":\"$source\"," +
            "\"sampleCount\":$sampleCount" +
            "}"
    }

}

enum class CoordinateCopyFormat(
    val label: String,
) {
    GEO_URI("geo:lat,lon"),
    LAT_LON("lat,lon"),
    LAT("lat"),
    LON("lon"),
    ;

    fun format(coordinates: CoordinatePair): String =
        when (this) {
            GEO_URI -> "geo:${coordinates.lat},${coordinates.lon}"
            LAT_LON -> "${coordinates.lat},${coordinates.lon}"
            LAT -> coordinates.lat
            LON -> coordinates.lon
    }
}

fun coordinatePairOf(lat: Double, lon: Double): CoordinatePair =
    CoordinatePair(
        lat = "%.10f".format(java.util.Locale.US, lat),
        lon = "%.10f".format(java.util.Locale.US, lon),
    )

fun PositionCardState.coordinatePairOrNull(): CoordinatePair? {
    val parts = latLon.split(",", limit = 2).map { it.trim() }
    if (parts.size != 2 || parts.any { it.isBlank() || it.equals("n/a", ignoreCase = true) }) {
        return null
    }
    return CoordinatePair(lat = parts[0], lon = parts[1])
}

fun PositionCardState.baseCoordinateCandidateOrNull(
    coordinateOverride: CoordinatePair? = null,
    source: String = "MANUAL",
    sampleCount: Int = 0,
    ellipsoidalHeightOverrideM: Double? = null,
): BaseCoordinateCandidate? {
    val hasBaseCandidateSnapshot =
        baseCandidateLatDeg != null ||
            baseCandidateLonDeg != null ||
            baseCandidateEllipsoidalHeightM != null ||
            baseCandidateMslAltitudeM != null
    val coordinates = coordinateOverride ?: if (hasBaseCandidateSnapshot) {
        baseCandidateCoordinatePairOrNull() ?: return null
    } else {
        coordinatePairOrNull() ?: return null
    }
    val ellipsoidalHeightM = ellipsoidalHeightOverrideM ?: if (hasBaseCandidateSnapshot) {
        baseCandidateEllipsoidalHeightM ?: return null
    } else {
        ellipsoidalHeightMetersOrNull() ?: return null
    }
    val mslAltitudeM = if (hasBaseCandidateSnapshot) {
        baseCandidateMslAltitudeM
    } else {
        altitudeMetersOrNull()
    }
    return BaseCoordinateCandidate(
        coordinates = coordinates,
        ellipsoidalHeightM = ellipsoidalHeightM,
        mslAltitudeM = mslAltitudeM,
        geoidSeparationM = mslAltitudeM?.let { ellipsoidalHeightM - it },
        source = source,
        sampleCount = sampleCount,
    )
}

fun PositionCardState.ellipsoidalHeightMetersOrNull(): Double? =
    ellipsoidalHeight.measurementMetersOrNull()

fun PositionCardState.altitudeMetersOrNull(): Double? =
    altitude.measurementMetersOrNull()

private fun PositionCardState.baseCandidateCoordinatePairOrNull(): CoordinatePair? {
    val lat = baseCandidateLatDeg ?: return null
    val lon = baseCandidateLonDeg ?: return null
    return coordinatePairOf(lat, lon)
}

private fun String.measurementMetersOrNull(): Double? =
    trim()
        .takeUnless { it.isBlank() || it.equals("n/a", ignoreCase = true) }
        ?.substringBefore(' ')
        ?.toDoubleOrNull()

fun PositionCardState.latLonLinesForNarrowLayout(): List<String> {
    val coordinates = coordinatePairOrNull()
    return if (coordinates != null) {
        listOf("Lat ${coordinates.lat}", "Lon ${coordinates.lon}")
    } else {
        listOf(latLon)
    }
}

data class CoordinateAveragingState(
    val active: Boolean = false,
    val sessionLocation: String? = null,
    val fixType: String = "",
    val sampleCount: Int = 0,
    val meanLat: Double? = null,
    val meanLon: Double? = null,
    val meanEllipsoidalHeightM: Double? = null,
    val meanMslAltitudeM: Double? = null,
    val stoppedReason: String? = null,
) {
    fun averageCoordinateOrNull(): CoordinatePair? {
        val lat = meanLat ?: return null
        val lon = meanLon ?: return null
        return coordinatePairOf(lat, lon)
    }

    fun averageBaseCandidateOrNull(): BaseCoordinateCandidate? {
        val coordinates = averageCoordinateOrNull() ?: return null
        val height = meanEllipsoidalHeightM ?: return null
        return BaseCoordinateCandidate(
            coordinates = coordinates,
            ellipsoidalHeightM = height,
            mslAltitudeM = meanMslAltitudeM,
            geoidSeparationM = meanMslAltitudeM?.let { height - it },
            source = "AVERAGE",
            sampleCount = sampleCount,
        )
    }

    val statusLabel: String
        get() = when {
            active && sampleCount > 0 -> "Avg ${sampleCount}x ${averageBaseCandidateOrNull()?.displayLabel().orEmpty()}".trim()
            active -> "Avg active"
            stoppedReason != null && sampleCount > 0 -> "$stoppedReason · Avg ${sampleCount}x ${averageBaseCandidateOrNull()?.displayLabel().orEmpty()}".trim()
            sampleCount > 0 -> "Avg ${sampleCount}x ${averageBaseCandidateOrNull()?.displayLabel().orEmpty()}".trim()
            stoppedReason != null -> stoppedReason
            else -> "Avg off"
        }
}

fun PositionCardState.serviceCoordinateAveragingState(): CoordinateAveragingState =
    CoordinateAveragingState(
        active = baseAverageActive,
        sampleCount = baseAverageSampleCount,
        meanLat = baseAverageLatDeg,
        meanLon = baseAverageLonDeg,
        meanEllipsoidalHeightM = baseAverageHeightM,
        meanMslAltitudeM = baseAverageMslAltitudeM,
        stoppedReason = baseAverageWarning,
    )

fun startCoordinateAveraging(
    sessionLocation: String?,
    fixType: String,
    coordinates: CoordinatePair?,
    ellipsoidalHeightM: Double?,
): CoordinateAveragingState {
    val activeSessionLocation = sessionLocation.activeSessionLocationOrNull()
        ?: return CoordinateAveragingState(stoppedReason = "No active session")
    if (fixType.isMissingFixType()) {
        return CoordinateAveragingState(stoppedReason = "No fix")
    }
    val lat = coordinates?.latDouble
    val lon = coordinates?.lonDouble
    if (ellipsoidalHeightM == null) {
        return CoordinateAveragingState(stoppedReason = "No ellipsoidal height")
    }
    return if (lat != null && lon != null) {
        CoordinateAveragingState(
            active = true,
            sessionLocation = activeSessionLocation,
            fixType = fixType,
            sampleCount = 1,
            meanLat = lat,
            meanLon = lon,
            meanEllipsoidalHeightM = ellipsoidalHeightM,
        )
    } else {
        CoordinateAveragingState(stoppedReason = "No coordinate")
    }
}

fun CoordinateAveragingState.addSample(
    sessionLocation: String?,
    fixType: String,
    coordinates: CoordinatePair?,
    ellipsoidalHeightM: Double?,
): CoordinateAveragingState {
    if (!active) return this
    val activeSessionLocation = sessionLocation.activeSessionLocationOrNull()
    if (activeSessionLocation == null || activeSessionLocation != this.sessionLocation) {
        return copy(
            active = false,
            stoppedReason = "Session changed",
        )
    }
    if (fixType.isMissingFixType()) {
        return copy(
            active = false,
            stoppedReason = "No fix",
        )
    }
    if (fixType != this.fixType) {
        return copy(
            active = false,
            stoppedReason = "Fix changed",
        )
    }
    val lat = coordinates?.latDouble
    val lon = coordinates?.lonDouble
    if (ellipsoidalHeightM == null) {
        return copy(
            active = false,
            stoppedReason = "No ellipsoidal height",
        )
    }
    if (lat == null || lon == null || meanLat == null || meanLon == null || meanEllipsoidalHeightM == null) {
        return copy(
            active = false,
            stoppedReason = "No coordinate",
        )
    }
    val nextCount = sampleCount + 1
    return copy(
        sampleCount = nextCount,
        meanLat = meanLat + (lat - meanLat) / nextCount,
        meanLon = meanLon + (lon - meanLon) / nextCount,
        meanEllipsoidalHeightM = meanEllipsoidalHeightM + (ellipsoidalHeightM - meanEllipsoidalHeightM) / nextCount,
        stoppedReason = null,
    )
}

private fun String.isMissingFixType(): Boolean {
    val normalized = trim()
    return normalized.isBlank() || normalized.equals("n/a", ignoreCase = true) || normalized.equals("none", ignoreCase = true)
}

internal fun String?.activeSessionLocationOrNull(): String? =
    this
        ?.trim()
        ?.takeUnless { it.isBlank() || it.equals("n/a", ignoreCase = true) }

data class FixCardState(
    val fixType: String = "n/a",
    val satellites: String = "n/a",
    val pdop: String = "n/a",
    val hdopVdop: String = "n/a",
    val horizontalAccuracy: String = "n/a",
    val verticalAccuracy: String = "n/a",
    val differentialAge: String = "n/a",
    val baseline: String = "n/a",
    val pppStatus: String = "n/a",
    val rtkStatus: String = "n/a",
    val rtklibStatus: String = "Not configured",
    val receiverFrequency: String = DefaultUm980ReceiverFrequency,
    val receiverMode: String = "n/a",
    val bestSolution: String = "n/a",
    val mockLocation: String = "Disabled",
)

data class NtripCardState(
    val url: String = "n/a",
    val status: String = "n/a",
    val lastUpdated: String = "n/a",
    val transferred: String = "n/a",
    val stationId: String = "n/a",
    val baseLatLon: String = "n/a",
    val rates: String = "n/a",
    val uploadStatus: String = "Disabled",
    val uploadUrl: String = "n/a",
    val uploadBytes: String = "0 B",
    val uploadDroppedBytes: String = "0 B",
    val uploadLastError: String? = null,
    val switchMessage: String? = null,
    val switchPending: Boolean = false,
    val handoverPhase: CorrectionHandoverPhase? = null,
)

data class CasterUploadCardState(
    val enabled: Boolean = false,
    val statusLabel: String = "Not configured",
    val mountpointLabel: String = "",
    val uploadedLabel: String = "0 B",
    val bitrateLabel: String = "0.0 kbps",
    val totalRtcmHzLabel: String = "0.0 Hz",
    val messageRateLabels: List<String> = emptyList(),
    val droppedLabel: String = "0 B",
    val lastErrorLabel: String? = null,
    val stopReasonLabel: String? = null,
    val retryLabel: String? = null,
    val safetyLabel: String? = null,
    val safetyThresholdLabels: List<String> = emptyList(),
    val retryPolicyLabel: String? = null,
)

data class RtklibCardState(
    val state: String = "Disabled",
    val routePlan: String = "n/a",
    val snapshotId: String = "n/a",
    val lastError: String = "n/a",
    val fixClass: String = "n/a",
    val age: String = "n/a",
    val latLon: String = "n/a",
    val ellipsoidalHeight: String = "n/a",
    val accuracyHv: String = "n/a",
    val roverQueue: String = "0 B",
    val correctionQueue: String = "0 B",
    val dropped: String = "0 B / 0 B",
    val decoded: String = "0 rover / 0 corr",
    val outputs: String = "0 NMEA / 0 POS",
)

data class FilesCardState(
    val sessionLocation: String = "n/a",
    val sessionTotalBytes: String = "0 B",
    val receiverRxBytes: String = "0 B",
    val txToReceiverBytes: String = "0 B",
    val ntripBytes: String = "0 B",
    val nmeaBytes: String = "0 B",
    val zipShareEnabled: Boolean = false,
    val receiverBytesReceived: String? = null,
) {
    val hasRecording: Boolean
        get() = sessionLocation.isNotBlank() && !sessionLocation.equals("n/a", ignoreCase = true)

    val zipShareLabel: String
        get() = when {
            !hasRecording -> "No recording available yet"
            zipShareEnabled -> "Available"
            else -> "After stop"
        }
}

data class ProfilesCardState(
    val settingsSet: String = "n/a",
    val commandProfile: String = "n/a",
    val baudProfile: String = "n/a",
    val ntripCasterProfile: String = "n/a",
    val recordingOutputProfile: String = "n/a",
    val storageLocationProfile: String = "n/a",
)

data class MockGpsDashboardState(
    val enabled: Boolean = false,
    val rateHz: Int = 1,
    val changePending: Boolean = false,
    val recoveryToken: Long? = null,
    val recoveryAction: String? = null,
    val cleanupPending: Boolean = false,
    val permissionRequired: Boolean = false,
    val sessionId: String? = null,
    val revision: Long? = null,
    val receiverGeneration: Long? = null,
) {
    val label: String
        get() = (if (enabled) "Mock GPS ${rateHz} Hz" else "Mock GPS off") +
            if (changePending) " · Pending" else ""
}

data class DashboardAction(
    val label: String,
    val kind: DashboardActionKind,
)

internal sealed interface HomeRecordingCommand {
    data class Stop(val sessionId: String) : HomeRecordingCommand
    data object Start : HomeRecordingCommand
    data object Unavailable : HomeRecordingCommand
}

internal fun DashboardState.homeRecordingCommand(startInProgress: Boolean): HomeRecordingCommand =
    stopSessionId?.let { HomeRecordingCommand.Stop(it) }
        ?: if (receiverBusy || startInProgress) HomeRecordingCommand.Unavailable else HomeRecordingCommand.Start

internal fun resolveHomeRecordingClick(
    displayed: HomeRecordingCommand,
    current: HomeRecordingCommand,
): HomeRecordingCommand = if (displayed == current) displayed else HomeRecordingCommand.Unavailable

enum class DashboardActionKind {
    START,
    STOP,
    NTRIP,
    USB_PERMISSION,
    MENU,
    SHARE_ZIP,
    NEW_SESSION,
}
