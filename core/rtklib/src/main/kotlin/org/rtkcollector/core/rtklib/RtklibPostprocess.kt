package org.rtkcollector.core.rtklib

import java.nio.file.Path

enum class RtklibPostprocessMode {
    FORWARD,
    FORWARD_BACKWARD,
    UM980_SCREENED,
}

/** Synchronous JNI callback. Stages 0/1 convert rover/base, 2/3 are POS
 * forward/backward, 4/5 NMEA forward/backward. Negative percent is unknown. */
fun interface RtklibProgressListener {
    fun update(stage: Int, percent: Int)
}

data class RtklibPostprocessRequest(
    val preset: RtklibPreset,
    val roverFormat: String,
    val frequencyCount: Int,
    val mode: RtklibPostprocessMode,
    val receiverRxRaw: Path,
    val correctionRtcm3: Path,
    val outputNmea: Path,
    val outputPos: Path,
    val progress: RtklibProgressListener? = null,
    val writeNmea: Boolean = true,
    val writePos: Boolean = true,
    val segmentGeneration: Long? = null,
) {
    init {
        require(roverFormat.isNotBlank()) { "RTKLIB postprocess rover format is required." }
        require(frequencyCount in 1..3) { "RTKLIB postprocess frequency count must be 1, 2 or 3." }
        require(writeNmea || writePos) { "At least one RTKLIB output must be requested." }
        require(segmentGeneration == null || segmentGeneration > 0) { "Invalid replay segment generation." }
        if (mode == RtklibPostprocessMode.UM980_SCREENED) {
            require(writePos && preset == RtklibPreset.ROVER_KINEMATIC_RTK && frequencyCount == 3 &&
                roverFormat in setOf("UNICORE_OBSVMB", "UNICORE_OBSVMCMPB")) {
                "Screened replay requires UM980 kinematic rover observations."
            }
        }
    }
}

data class RtklibPostprocessResult(
    val success: Boolean,
    val message: String? = null,
    val screenedPoints: Long? = null,
    val publishedFiles: List<String> = emptyList(),
    val processedSegments: Int? = null,
    val segmentGaps: List<RtklibSegmentGap> = emptyList(),
    val insufficientData: Boolean = false,
) {
    companion object {
        fun success(): RtklibPostprocessResult = RtklibPostprocessResult(success = true)
        fun failed(message: String): RtklibPostprocessResult = RtklibPostprocessResult(success = false, message = message)
    }
}

data class RtklibSegmentGap(val generation: Long?, val reason: String)

interface RtklibPostprocessBackend {
    fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult
}
