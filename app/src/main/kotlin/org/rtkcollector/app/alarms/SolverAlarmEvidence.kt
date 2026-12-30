package org.rtkcollector.app.alarms

import org.rtkcollector.core.rtklib.RtklibEngineSnapshot
import org.rtkcollector.core.rtklib.RtklibEngineState
import org.rtkcollector.core.rtklib.RtklibFixClass

enum class SolverTransition { NONE, FAILED, RESUMED, SUBSUMED }

/** Advisory state, confined to the owner of the current live solver. */
class SolverAlarmEvidence {
    private var worker: Long? = null
    private var seenActive = false
    private var failed = false
    private var subsumed = false
    private var roverEpochs = 0L
    private var solutionEpoch = 0L

    @Synchronized
    fun observe(workerId: Long, snapshot: RtklibEngineSnapshot, lastPathLost: Boolean): SolverTransition {
        val previousWorker = worker
        if (previousWorker != null && workerId < previousWorker || subsumed) return SolverTransition.NONE
        if (lastPathLost) {
            subsumed = true
            return SolverTransition.SUBSUMED
        }
        val epoch = snapshot.latestSolution?.takeUnless {
            it.fixClass == RtklibFixClass.NONE || it.fixClass == RtklibFixClass.INVALID
        }?.timestampMillis ?: 0L
        val replacement = workerId != previousWorker
        if (replacement) {
            worker = workerId
            seenActive = false
            roverEpochs = snapshot.decodedRoverEpochs
            solutionEpoch = epoch
        }
        val progress = snapshot.decodedRoverEpochs > roverEpochs || epoch > solutionEpoch
        roverEpochs = maxOf(roverEpochs, snapshot.decodedRoverEpochs)
        solutionEpoch = maxOf(solutionEpoch, epoch)
        val interrupted = snapshot.state == RtklibEngineState.FAILED ||
            snapshot.state == RtklibEngineState.STOPPED && seenActive
        if (snapshot.running || snapshot.state == RtklibEngineState.STARTING) seenActive = true
        if (interrupted && !failed) {
            failed = true
            return SolverTransition.FAILED
        }
        if (failed && snapshot.running && progress) {
            failed = false
            return SolverTransition.RESUMED
        }
        return SolverTransition.NONE
    }
}
