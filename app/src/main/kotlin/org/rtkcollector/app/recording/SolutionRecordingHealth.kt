package org.rtkcollector.app.recording

import org.rtkcollector.core.rtklib.RtklibEngineState
import org.rtkcollector.core.session.SessionArtifactFile

internal const val NO_POSITIONS_SAVING_MESSAGE = "Recording failed: no positions are being saved"

internal data class SolutionPath(
    val file: SessionArtifactFile,
    val writerUsable: Boolean,
    val producerRecoverable: Boolean,
    val producerTemporarilyUnavailable: Boolean = false,
) {
    val usable: Boolean get() = writerUsable && producerRecoverable
}

internal enum class SavingState { AVAILABLE, DEGRADED, FAILED }

internal fun rtklibProducerCanRecover(state: RtklibEngineState?, waitingForCorrectionOwner: Boolean): Boolean =
    when (state) {
        null -> waitingForCorrectionOwner
        RtklibEngineState.FAILED, RtklibEngineState.STOPPED -> false
        RtklibEngineState.STARTING, RtklibEngineState.RUNNING, RtklibEngineState.LAGGING -> true
    }

internal fun savingState(paths: List<SolutionPath>): SavingState {
    val usableCount = paths.count(SolutionPath::usable)
    return when {
        usableCount == 0 -> SavingState.FAILED
        usableCount < paths.size -> SavingState.DEGRADED
        else -> SavingState.AVAILABLE
    }
}

internal data class SolutionSavingAssessment(
    val state: SavingState,
    val failedFiles: Set<SessionArtifactFile>,
    val recordingFailed: Boolean,
    val newFailure: Boolean,
)

/** One instance per recording. A recovered producer does not erase the saving gap. */
internal class SolutionRecordingHealth(private val solutionOnly: Boolean) {
    private var recordingFailed = false

    @Synchronized fun hasFailed(): Boolean = recordingFailed

    @Synchronized
    fun observe(paths: List<SolutionPath>, replacementSolverPossible: Boolean = false): SolutionSavingAssessment {
        val state = savingState(paths)
        val recoverablePath = paths.any {
            it.writerUsable && (it.producerTemporarilyUnavailable || replacementSolverPossible)
        }
        val newFailure = solutionOnly && state == SavingState.FAILED && !recoverablePath && !recordingFailed
        recordingFailed = recordingFailed || newFailure
        return SolutionSavingAssessment(
            state = state,
            failedFiles = paths.filterNot(SolutionPath::usable).mapTo(linkedSetOf(), SolutionPath::file),
            recordingFailed = recordingFailed,
            newFailure = newFailure,
        )
    }
}
