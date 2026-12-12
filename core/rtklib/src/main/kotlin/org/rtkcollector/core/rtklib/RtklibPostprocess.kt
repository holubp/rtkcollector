package org.rtkcollector.core.rtklib

import java.nio.file.Path

enum class RtklibPostprocessMode {
    FORWARD,
    FORWARD_BACKWARD,
    UM980_SCREENED,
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
) {
    init {
        require(roverFormat.isNotBlank()) { "RTKLIB postprocess rover format is required." }
        require(frequencyCount in 1..3) { "RTKLIB postprocess frequency count must be 1, 2 or 3." }
        if (mode == RtklibPostprocessMode.UM980_SCREENED) {
            require(preset == RtklibPreset.ROVER_KINEMATIC_RTK && frequencyCount == 3 &&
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
) {
    companion object {
        fun success(): RtklibPostprocessResult = RtklibPostprocessResult(success = true)
        fun failed(message: String): RtklibPostprocessResult = RtklibPostprocessResult(success = false, message = message)
    }
}

interface RtklibPostprocessBackend {
    fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult
}
