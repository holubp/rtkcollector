package org.rtkcollector.core.rtklib

enum class RtklibEngineState {
    STOPPED,
    STARTING,
    RUNNING,
    LAGGING,
    FAILED,
}

enum class RtklibFixClass {
    NONE,
    SINGLE,
    DGPS,
    RTK_FLOAT,
    RTK_FIXED,
    PPP,
    INVALID,
}

data class RtklibSolutionSnapshot(
    val fixClass: RtklibFixClass,
    /** UTC Unix milliseconds. GPST is retained separately for POS output. */
    val timestampMillis: Long,
    val latDeg: Double? = null,
    val lonDeg: Double? = null,
    val ellipsoidalHeightM: Double? = null,
    val horizontalAccuracyM: Double? = null,
    val verticalAccuracyM: Double? = null,
    val satellitesUsed: Int? = null,
    val satelliteUsages: List<RtklibSatelliteUsage> = emptyList(),
    val mockProvenance: RtklibMockProvenance? = null,
    val gpstMillis: Long? = null,
    val mslAltitudeM: Double? = null,
    val northStdM: Double? = null,
    val eastStdM: Double? = null,
)

/** Advisory only: full rover input provenance and UTC paired with this native solution. */
data class RtklibMockProvenance(val generation: Long, val roverEpochMillis: Long, val solutionUtcMillis: Long)

/** First worker receipt of a new solver epoch, on the injected monotonic clock. */
data class RtklibSolutionReceipt(val solution: RtklibSolutionSnapshot, val receivedElapsedMillis: Long)

data class RtklibSatelliteUsage(
    val satelliteId: String,
    val observationCode: String,
    val roverCn0DbHz: Double? = null,
)

data class RtklibNativeOutputBatch(
    val nmeaLines: List<String> = emptyList(),
    val posLines: List<String> = emptyList(),
    val solution: RtklibSolutionSnapshot? = null,
    val warning: String? = null,
)

data class RtklibEngineSnapshot(
    val state: RtklibEngineState = RtklibEngineState.STOPPED,
    val latestSolution: RtklibSolutionSnapshot? = null,
    val lastWarning: String? = null,
    val lastError: String? = null,
    val roverQueueBytes: Int = 0,
    val correctionQueueBytes: Int = 0,
    val droppedRoverBytes: Long = 0,
    val droppedCorrectionBytes: Long = 0,
    val decodedRoverEpochs: Long = 0,
    val decodedCorrectionMessages: Long = 0,
    val serverCpuTimeMillis: Int? = null,
    val serverRoverObservationMessages: Long = 0L,
    val serverBaseObservationMessages: Long = 0L,
    val serverMissingObservationCount: Long? = null,
    val outputNmeaLines: Long = 0,
    val outputPosLines: Long = 0,
    val updatedAtMillis: Long = 0,
    /** Latest native result in feed/poll order, for mock only. Null invalidates it; never fall back to latestSolution. */
    val latestMockSolution: RtklibSolutionSnapshot? = null,
) {
    val running: Boolean
        get() = state == RtklibEngineState.RUNNING || state == RtklibEngineState.LAGGING
}
