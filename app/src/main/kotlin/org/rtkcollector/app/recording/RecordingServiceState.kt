package org.rtkcollector.app.recording

import org.rtkcollector.app.mocklocation.MockGpsPhase
import org.rtkcollector.app.mocklocation.MockGpsRequest
import org.rtkcollector.app.mocklocation.MockGpsStatus
import org.rtkcollector.app.alarms.TransferDirection
import org.rtkcollector.app.alarms.TransferIncident
import org.rtkcollector.core.correction.Rtcm3Frame

enum class CorrectionHandoverPhase { PREVIOUS, CHECKING, RESTORING, DISCONNECTED }

internal data class CorrectionHandoverPresentation(
    val message: String? = null,
    val pending: Boolean = false,
    val phase: CorrectionHandoverPhase? = null,
)

/** Separate from receiver state, which has multiple capture and solver producers. */
internal data class ScopedMockGpsStatus(
    val request: MockGpsRequest? = null,
    val generation: Long? = null,
    val status: MockGpsStatus? = null,
) {
    val phase: MockGpsPhase
        get() = status?.phase ?: if (request?.enabled == true) MockGpsPhase.PENDING else MockGpsPhase.OFF

    fun transition() = copy(status = status?.copy(ageMs = null, intervalMs = status.intervalMs?.let { 0L }))

    fun forScope(current: MockGpsRequest?, currentGeneration: Long?): ScopedMockGpsStatus {
        if (request != current) return ScopedMockGpsStatus(current, currentGeneration)
        val scopedStatus = if (status?.phase == MockGpsPhase.PUBLISHED &&
            (generation != currentGeneration || status.receiverGeneration != currentGeneration)
        ) status.copy(phase = MockGpsPhase.WAITING_FOR_FIX, intervalMs = null, ageMs = null)
        else status
        return ScopedMockGpsStatus(current, currentGeneration, scopedStatus)
    }
}

internal val MockGpsPhase.isIdleMockStatus: Boolean
    get() = this == MockGpsPhase.OFF || this == MockGpsPhase.PENDING ||
        this == MockGpsPhase.CLEANUP_PENDING || this == MockGpsPhase.RESET_REQUIRED

enum class RecordingLifecycleState {
    IDLE,
    STARTING,
    RECORDING,
    STOPPING,
    STOPPED,
    FAILED,
}

enum class RecordingErrorCategory {
    NONE,
    USB,
    STORAGE,
    NTRIP,
    RECEIVER_COMMAND,
    PARSER_EXPORT,
    SERVICE_LIFECYCLE,
}

enum class RecordingErrorSeverity {
    NONE,
    INFO,
    DEGRADED,
    FATAL,
}

internal data class RecordingErrorSnapshot(
    val message: String?,
    val category: RecordingErrorCategory,
    val severity: RecordingErrorSeverity,
    val transferDirection: TransferDirection? = null,
    val correctionStallError: Boolean = false,
    val failureIncident: TransferIncident? = null,
)

data class RecordingServiceState(
    val running: Boolean = false,
    val lifecycle: RecordingLifecycleState = RecordingLifecycleState.IDLE,
    val workflowLabel: String = "n/a",
    val receiverLabel: String = "n/a",
    val storageLabel: String = "n/a",
    val settingsSetLabel: String = "n/a",
    val settingsCommandProfileLabel: String = "n/a",
    val settingsBaudProfileLabel: String = "n/a",
    val settingsNtripCasterProfileLabel: String = "n/a",
    val settingsRecordingOutputProfileLabel: String = "n/a",
    val settingsStorageProfileLabel: String = "n/a",
    val sessionPath: String? = null,
    val receiverRxBytes: Long = 0,
    val receiverBytesReceived: Long = 0,
    val txToReceiverBytes: Long = 0,
    val correctionInputBytes: Long = 0,
    val nmeaBytes: Long = 0,
    val sessionTotalBytes: Long = 0,
    val ntripState: String = "Not configured",
    val ntripUrl: String = "n/a",
    val ntripTransferred: String = "0 B",
    val ntripRates: String = "n/a",
    val ntripStationId: String = "",
    val ntripBaseLatLon: String = "n/a",
    val baseCasterUploadState: String = "Disabled",
    val baseCasterUploadUrl: String = "n/a",
    val baseCasterUploadBytes: Long = 0,
    val baseCasterUploadDroppedBytes: Long = 0,
    val baseCasterUploadLastError: String? = null,
    val baseCasterUploadBitrateKbps: Double = 0.0,
    val baseCasterUploadRtcmHz: Double = 0.0,
    val baseCasterUploadMessageRates: String = "",
    val baseCasterUploadRetryMode: String = "",
    val baseCasterUploadRetryDelaySeconds: Int = 0,
    val baseCasterUploadConsecutiveFailures: Int = 0,
    val baseCasterUploadSafetyEnabled: Boolean = false,
    val baseCasterUploadSafetyForced: Boolean = false,
    val baseCasterUploadSafetyMaxBitrateKbps: Int = 35,
    val baseCasterUploadSafetyBitrateWindowSeconds: Int = 60,
    val baseCasterUploadSafetyMaxSessionUploadMb: Int = 500,
    val baseCasterUploadNoDataTimeoutSeconds: Int = 12,
    val baseCasterUploadStopAfterConsecutiveFailures: Int = 5,
    val baseCasterUploadStopReason: String? = null,
    val rtklibState: String = "Disabled",
    val rtklibRoutePlan: String = "n/a",
    val rtklibSnapshotId: String = "n/a",
    val rtklibLastError: String? = null,
    val rtklibFixClass: String = "n/a",
    val rtklibSolutionAgeMs: Long? = null,
    val rtklibLatLon: String = "n/a",
    val rtklibEllipsoidalHeight: String = "n/a",
    val rtklibAccuracyHv: String = "n/a",
    val rtklibRoverQueueBytes: Int = 0,
    val rtklibCorrectionQueueBytes: Int = 0,
    val rtklibDroppedRoverBytes: Long = 0,
    val rtklibDroppedCorrectionBytes: Long = 0,
    val rtklibDecodedRoverEpochs: Long = 0,
    val rtklibDecodedCorrectionMessages: Long = 0,
    val rtklibOutputNmeaLines: Long = 0,
    val rtklibOutputPosLines: Long = 0,
    val solutionSavingFailed: Boolean = false,
    val solutionSavingGeneration: Long = -1,
    val failedSolutionFiles: List<String> = emptyList(),
    val ggaFixQuality: Int? = null,
    val bestnavPositionType: String? = null,
    val pppStatus: String? = null,
    val receiverRtkStatus: String = "n/a",
    val rtkPositionType: String? = null,
    val rtkCalculateStatus: Int? = null,
    val rtkCalculateStatusDescription: String? = null,
    val receiverRtkEvidenceAtMillis: Long? = null,
    val correctionInputRtcmAtMillis: Long? = null,
    val rtcmDecodedAtMillis: Long? = null,
    val correctionLastUpdatedAtMillis: Long? = null,
    val rtcmLastMessageId: Int? = null,
    val rtcmLastBaseId: Int? = null,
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
    val selectedRtklibLatError: String? = null,
    val selectedRtklibLonError: String? = null,
    val satellites: String = "n/a",
    val satellitesUsed: Int? = null,
    val satellitesInView: Int? = null,
    val pdop: String = "n/a",
    val vdop: Double? = null,
    val hdopVdop: String = "n/a",
    val horizontalAccuracy: String = "n/a",
    val verticalAccuracy: String = "n/a",
    val differentialAge: String = "n/a",
    val baseline: String = "n/a",
    val rtcmFrames: Long = 0,
    val lastError: String? = null,
    val errorCategory: RecordingErrorCategory = RecordingErrorCategory.NONE,
    val errorSeverity: RecordingErrorSeverity = RecordingErrorSeverity.NONE,
    val rawRecordingActive: Boolean = false,
    val observationStorage: org.rtkcollector.core.session.ObservationStorage =
        org.rtkcollector.core.session.ObservationStorage.RAW,
    val correctionsActive: Boolean = false,
    val um980Frequency: String = "Frequency BESTNAV/GGA/PPPNAV/ADRNAV/RTKSTATUS/OBSVM -/-/-/-/-/- Hz",
    val um980Mode: String = "n/a",
    val bestSolutionSource: String = "n/a",
    val bestSolutionFix: String = "n/a",
    val bestSolutionAgeMs: Long? = null,
    val baseAverageSummary: String? = null,
    val baseAverageWarning: String? = null,
    val baseAverageActive: Boolean = false,
    val baseAverageLatDeg: Double? = null,
    val baseAverageLonDeg: Double? = null,
    val baseAverageHeightM: Double? = null,
    val baseAverageMslAltitudeM: Double? = null,
    val baseAverageSampleCount: Int = 0,
    val mockLocationState: String = "Disabled",
    val mockLocationLastIntervalMs: Long? = null,
    val mockLocationSolutionAgeMs: Long? = null,
    val mockLocationRateHz: Int = 1,
    val ubloxFrequency: String = "Frequency RAWX/SFRBX/TM2/NAV-PVT/NAV-SAT/NAV-DOP/GGA -/-/-/-/-/-/- Hz",
    val latDeg: Double? = null,
    val lonDeg: Double? = null,
    val ntripBaseLatDeg: Double? = null,
    val ntripBaseLonDeg: Double? = null,
    val errorTransferDirection: TransferDirection? = null,
    val correctionStallError: Boolean = false,
    val errorTransferIncident: TransferIncident? = null,
) {
    val positionLatError: String get() = if (latDeg == null || lonDeg == null) "n/a" else selectedRtklibLatError ?: latError
    val positionLonError: String get() = if (latDeg == null || lonDeg == null) "n/a" else selectedRtklibLonError ?: lonError
}

internal fun RecordingServiceState.withCorrectionRtcmFrames(
    frames: List<Rtcm3Frame>,
    elapsedMillis: Long,
    epochMillis: Long,
): RecordingServiceState {
    val valid = frames.count { it.crcValid == true }
    return if (valid == 0) this else copy(
        rtcmFrames = rtcmFrames + valid,
        correctionInputRtcmAtMillis = elapsedMillis,
        correctionLastUpdatedAtMillis = epochMillis,
    )
}

internal fun RecordingServiceState.clearBestSolutionFields(
    mockLocationState: String = this.mockLocationState,
    ubloxFrequency: String = this.ubloxFrequency,
): RecordingServiceState = copy(
    latDeg = null,
    lonDeg = null,
    latLon = "n/a",
    ellipsoidalHeight = "n/a",
    altitude = "n/a",
    latError = "n/a",
    lonError = "n/a",
    selectedRtklibLatError = null,
    selectedRtklibLonError = null,
    baseCandidateLatDeg = null,
    baseCandidateLonDeg = null,
    baseCandidateEllipsoidalHeightM = null,
    baseCandidateMslAltitudeM = null,
    horizontalAccuracy = "n/a",
    verticalAccuracy = "n/a",
    satellites = "n/a",
    satellitesUsed = null,
    satellitesInView = null,
    bestSolutionSource = "n/a",
    bestSolutionFix = "n/a",
    bestSolutionAgeMs = null,
    mockLocationState = mockLocationState,
    mockLocationLastIntervalMs = null,
    mockLocationSolutionAgeMs = null,
    ubloxFrequency = ubloxFrequency,
)

internal fun RecordingServiceState.applyBestSolutionDisplayDelta(
    delta: BestSolutionStateDelta,
    ubloxFrequency: String,
    formatLatLon: (Double, Double) -> String,
    formatMeters: (Double) -> String,
    formatSatellites: (Int?, Int?) -> String,
): RecordingServiceState {
    val nextLatDeg = delta.latDeg
    val nextLonDeg = delta.lonDeg
    val nextSatellitesUsed = delta.satellitesUsed
    val nextSatellitesInView = delta.satellitesInView
    val rtklibSelected = delta.engine == org.rtkcollector.core.solution.SolutionEngine.RTKLIB_REALTIME
    return copy(
        bestSolutionSource = delta.bestSolutionSource,
        bestSolutionFix = delta.bestSolutionFix,
        bestSolutionAgeMs = delta.bestSolutionAgeMs,
        latDeg = nextLatDeg,
        lonDeg = nextLonDeg,
        latLon = if (nextLatDeg != null && nextLonDeg != null) {
            formatLatLon(nextLatDeg, nextLonDeg)
        } else {
            "n/a"
        },
        ellipsoidalHeight = delta.ellipsoidalHeightM?.let(formatMeters) ?: "n/a",
        altitude = delta.mslAltitudeM?.let(formatMeters) ?: "n/a",
        selectedRtklibLatError = if (rtklibSelected) delta.northStdM?.let(formatMeters) ?: "n/a" else null,
        selectedRtklibLonError = if (rtklibSelected) delta.eastStdM?.let(formatMeters) ?: "n/a" else null,
        baseCandidateLatDeg = delta.latDeg,
        baseCandidateLonDeg = delta.lonDeg,
        baseCandidateEllipsoidalHeightM = delta.ellipsoidalHeightM,
        baseCandidateMslAltitudeM = delta.mslAltitudeM,
        horizontalAccuracy = delta.horizontalAccuracyM?.let(formatMeters) ?: "n/a",
        verticalAccuracy = delta.verticalAccuracyM?.let(formatMeters) ?: "n/a",
        utcTime = delta.utcTime ?: "n/a",
        satellitesUsed = nextSatellitesUsed,
        satellitesInView = nextSatellitesInView,
        satellites = formatSatellites(nextSatellitesUsed, nextSatellitesInView),
        ubloxFrequency = ubloxFrequency,
    )
}

internal fun RecordingServiceState.withSelectedSolution(
    candidate: org.rtkcollector.core.solution.SolutionCandidate,
    nowMillis: Long,
): RecordingServiceState =
    copy(
        bestSolutionSource = candidate.sourceId,
        bestSolutionFix = candidate.fixClass.name,
        bestSolutionAgeMs = (nowMillis - candidate.updatedAtMillis).coerceAtLeast(0L),
        baseCandidateLatDeg = candidate.latDeg,
        baseCandidateLonDeg = candidate.lonDeg,
        baseCandidateEllipsoidalHeightM = candidate.ellipsoidalHeightM,
        baseCandidateMslAltitudeM = candidate.mslAltitudeM,
    )

internal fun recordingNotificationText(state: RecordingServiceState): String = when {
    state.running && state.solutionSavingFailed -> NO_POSITIONS_SAVING_MESSAGE
    state.running && state.observationStorage == org.rtkcollector.core.session.ObservationStorage.SOLUTION_ONLY ->
        "Recording positions only · RX ${recordingNotificationBytes(state.receiverBytesReceived)}"
    else -> recordingNotificationText(
        running = state.running,
        receiverRxBytes = state.receiverRxBytes,
        correctionInputBytes = state.correctionInputBytes,
    )
}

internal fun recordingNotificationText(
    running: Boolean,
    receiverRxBytes: Long,
    correctionInputBytes: Long,
): String =
    if (!running) {
        "Recording inactive"
    } else if (receiverRxBytes == 0L && correctionInputBytes == 0L) {
        "Starting recording"
    } else {
        "Recording in progress · RAW ${recordingNotificationBytes(receiverRxBytes)} · " +
            "NTRIP ${recordingNotificationBytes(correctionInputBytes)}"
    }

private fun recordingNotificationBytes(bytes: Long): String =
    when {
        bytes < 1000 -> "$bytes B"
        bytes < 1_000_000 -> "%.1f kB".format(java.util.Locale.US, bytes / 1000.0)
        bytes < 1_000_000_000 -> "%.1f MB".format(java.util.Locale.US, bytes / 1_000_000.0)
        else -> "%.1f GB".format(java.util.Locale.US, bytes / 1_000_000_000.0)
    }

internal fun RecordingServiceState.clearRecoverableUsbError(): RecordingServiceState =
    if (errorCategory == RecordingErrorCategory.USB && errorSeverity == RecordingErrorSeverity.DEGRADED) {
        copy(
            lastError = null,
            errorCategory = RecordingErrorCategory.NONE,
            errorSeverity = RecordingErrorSeverity.NONE,
        )
    } else {
        this
    }

internal fun RecordingServiceState.awaitReceiverBytesAfterReconnect(protocolMissing: Boolean = false): RecordingServiceState =
    copy(rawRecordingActive = false).let { waiting ->
        if (!protocolMissing && errorCategory == RecordingErrorCategory.USB && errorSeverity == RecordingErrorSeverity.DEGRADED)
            waiting.copy(lastError = "USB receiver reopened; waiting for receiver bytes.")
        else waiting
    }

internal fun RecordingServiceState.recordingErrorSnapshot(): RecordingErrorSnapshot =
    RecordingErrorSnapshot(
        message = lastError,
        category = errorCategory,
        severity = errorSeverity,
        transferDirection = errorTransferDirection.takeIf { errorCategory == RecordingErrorCategory.NTRIP },
        correctionStallError = errorCategory == RecordingErrorCategory.NTRIP && correctionStallError,
        failureIncident = correlatedTransferError(),
    )

internal fun RecordingServiceState.correlatedTransferError(): TransferIncident? =
    errorTransferIncident?.takeIf {
        errorCategory == RecordingErrorCategory.NTRIP && errorSeverity == RecordingErrorSeverity.DEGRADED &&
            !lastError.isNullOrBlank() && !correctionStallError && it.direction == errorTransferDirection
    }

internal fun RecordingServiceState.preservingFatalError(previous: RecordingServiceState): RecordingServiceState =
    if (previous.errorSeverity == RecordingErrorSeverity.FATAL && errorSeverity != RecordingErrorSeverity.FATAL)
        copy(lastError = previous.lastError, errorCategory = previous.errorCategory, errorSeverity = previous.errorSeverity,
            errorTransferDirection = previous.errorTransferDirection, correctionStallError = previous.correctionStallError,
            errorTransferIncident = previous.errorTransferIncident)
    else this

internal fun RecordingServiceState.restoreErrorAfterCompletedFinalization(
    beforeWait: RecordingErrorSnapshot,
): RecordingServiceState =
    if (
        lifecycle == RecordingLifecycleState.STOPPING &&
        errorCategory == RecordingErrorCategory.SERVICE_LIFECYCLE &&
        errorSeverity == RecordingErrorSeverity.DEGRADED &&
        lastError?.startsWith(WRITER_FINALIZATION_WAIT_PREFIX) == true &&
        lastError.endsWith(WRITER_FINALIZATION_WAIT_SUFFIX)
    ) {
        copy(
            lastError = beforeWait.message,
            errorCategory = beforeWait.category,
            errorSeverity = beforeWait.severity,
            errorTransferDirection = beforeWait.transferDirection,
            correctionStallError = beforeWait.correctionStallError,
            errorTransferIncident = beforeWait.failureIncident,
        )
    } else {
        this
    }

internal fun RecordingServiceState.afterCorrectionsRecovered(): RecordingServiceState =
    if (errorCategory == RecordingErrorCategory.NTRIP && errorSeverity == RecordingErrorSeverity.DEGRADED &&
        errorTransferDirection == TransferDirection.DOWNLOAD && correctionStallError) {
        copy(lastError = null, errorCategory = RecordingErrorCategory.NONE, errorSeverity = RecordingErrorSeverity.NONE,
            errorTransferDirection = null, correctionStallError = false, correctionsActive = true,
            errorTransferIncident = null)
    } else copy(correctionsActive = true)

private const val WRITER_FINALIZATION_WAIT_PREFIX = "Stopping: waiting for "
private const val WRITER_FINALIZATION_WAIT_SUFFIX = " to release session writers."
