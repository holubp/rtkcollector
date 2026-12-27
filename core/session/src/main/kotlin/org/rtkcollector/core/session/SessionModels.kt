package org.rtkcollector.core.session

enum class ObservationStorage { RAW, SOLUTION_ONLY }

data class SessionMetadata(
    val appVersion: String,
    val androidDeviceModel: String,
    val androidVersion: String,
    val receiverDriverId: String,
    val receiverIdentification: ReceiverIdentificationMetadata?,
    val usbVid: Int?,
    val usbPid: Int?,
    val baudRate: Int,
    val serialParameters: SerialParameters,
    val mode: SessionMode,
    val startedAt: String,
    val stoppedAt: String?,
    val ntrip: NtripSessionMetadata?,
    val antenna: AntennaMetadata,
    val sessionUuid: String,
    val linkedBaseSessionUuid: String?,
    val workflowId: String? = null,
    val workflowName: String? = null,
    val receiverRole: String? = null,
    val um980ProfileId: String? = null,
    val commandProfileId: String? = null,
    val usbBaudProfileId: String? = null,
    val ntripCasterProfileId: String? = null,
    val ntripMountpointProfileId: String? = null,
    val recordingPolicyId: String? = null,
    val rtklibProfileId: String? = null,
    val rtklibEnabled: Boolean = false,
    val rtklibPreset: String? = null,
    val rtklibSnapshotId: String? = null,
    val rtklibRoutePlan: String? = null,
    val rtklibValidationSummary: String? = null,
    val rtklibOutputNmea: Boolean = false,
    val rtklibOutputPos: Boolean = false,
    val rtklibFrequencyCount: Int? = null,
    val rtklibServerCycleMillis: Int? = null,
    val rtklibServerBufferBytes: Int? = null,
    val rtklibSolutionBufferBytes: Int? = null,
    val solutionPolicyProfileId: String? = null,
    val solutionScreenPolicy: String? = null,
    val solutionMockPolicy: String? = null,
    val storageProfileId: String? = null,
    val storageKind: String? = null,
    val coordinateSource: String? = null,
    val baseCoordinateId: String? = null,
    val baseCoordinateName: String? = null,
    val baseCoordinateMethod: String? = null,
    val baseCasterUploadEnabled: Boolean = false,
    val baseCasterUploadHost: String? = null,
    val baseCasterUploadPort: Int? = null,
    val baseCasterUploadMountpoint: String? = null,
    val baseCasterUploadUsernamePresent: Boolean = false,
    val baseCasterUploadSecretRef: String? = null,
    val baseCasterUploadFinalStatus: String? = null,
    val validationSummary: String? = null,
    val expectedArtifacts: List<String> = emptyList(),
    val stopReason: String? = null,
    val stopOutcome: String? = null,
    val stopCorrelationId: String? = null,
    val stopContributingReasons: String? = null,
    val diagnosticDroppedRecords: Long? = null,
    val diagnosticWriteFailures: Long? = null,
    val exportStorage: String? = null,
    val pppNmeaGgaQuality: Int? = null,
    val observationStorage: ObservationStorage = ObservationStorage.RAW,
    val receiverBytesReceived: Long? = null,
    val receiverBytesSaved: Long? = null,
    val correctionBytesReceived: Long? = null,
    val correctionBytesSaved: Long? = null,
)

data class ReceiverIdentificationMetadata(
    val manufacturer: String,
    val model: String,
    val firmwareVersion: String? = null,
    val serialNumber: String? = null,
)

data class SerialParameters(
    val dataBits: Int = 8,
    val stopBits: Int = 1,
    val parity: String = "none",
)

enum class SessionMode {
    ROVER,
    FIXED_BASE,
    TEMPORARY_BASE_PREPARATION,
    REPLAY_TEST,
}

data class NtripSessionMetadata(
    val casterHost: String,
    val casterPort: Int = 2101,
    val mountpoint: String,
    val usernamePresent: Boolean = false,
    val ggaUploadEnabled: Boolean = false,
    val secretRef: String? = null,
    val protocol: String? = null,
    val finalStatus: String? = null,
)

data class AntennaMetadata(
    val antennaType: String? = null,
    val antennaSerialNumber: String? = null,
    val antennaHeightMeters: Double? = null,
    val antennaReferencePoint: String? = null,
)

data class BasePositionMetadata(
    val latitudeDegrees: Double,
    val longitudeDegrees: Double,
    val heightMeters: Double,
    val ecefXMeters: Double,
    val ecefYMeters: Double,
    val ecefZMeters: Double,
    val frame: String,
    val epoch: String?,
    val method: BasePositionMethod,
    val durationSeconds: Long?,
    val uncertaintyMeters: Double?,
    val antennaHeightMeters: Double?,
    val antennaReferencePoint: String?,
    val sourceSessionReference: String?,
)

enum class BasePositionMethod {
    MANUAL_KNOWN_POINT,
    LONG_AVERAGE,
    STATIC_RTK,
    PPP_STATIC,
    RECEIVER_PPP,
    RECEIVER_SURVEY_IN,
    EXTERNAL_BASE_POSITION_JSON,
}
