package org.rtkcollector.app.alarms

import org.rtkcollector.core.rtklib.RtklibEngineSnapshot

enum class SolverTransition { NONE, FAILED, RESUMED, SUBSUMED }

/** API shell for Task 6 behavioral tests; the implementation belongs to GREEN. */
class SolverAlarmEvidence {
    @Suppress("UNUSED_PARAMETER")
    fun observe(workerId: Long, snapshot: RtklibEngineSnapshot, lastPathLost: Boolean): SolverTransition =
        SolverTransition.NONE
}
