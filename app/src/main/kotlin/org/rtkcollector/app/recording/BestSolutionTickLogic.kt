package org.rtkcollector.app.recording

import org.rtkcollector.core.solution.BestSolutionSelector
import org.rtkcollector.core.solution.BestSolutionSnapshot
import org.rtkcollector.core.solution.SolutionCandidate
import org.rtkcollector.core.solution.SolutionEngine
import org.rtkcollector.core.solution.SolutionSourcePolicy

data class BestSolutionStateDelta(
    val bestSolutionSource: String,
    val bestSolutionFix: String,
    val bestSolutionAgeMs: Long?,
    val latDeg: Double?,
    val lonDeg: Double?,
    val ellipsoidalHeightM: Double?,
    val mslAltitudeM: Double?,
    val horizontalAccuracyM: Double?,
    val verticalAccuracyM: Double?,
    val satellitesUsed: Int?,
    val satellitesInView: Int?,
    val utcTime: String? = null,
    val engine: SolutionEngine? = null,
    val northStdM: Double? = null,
    val eastStdM: Double? = null,
)

object BestSolutionTickLogic {
    fun compute(
        candidates: Collection<SolutionCandidate>,
        nowMillis: Long,
        screenPolicy: SolutionSourcePolicy,
    ): BestSolutionStateDelta = stateDeltaForSnapshot(
        BestSolutionSelector.select(candidates, nowMillis, policy = screenPolicy),
    )

    fun stateDeltaForCandidate(
        candidate: SolutionCandidate,
        nowMillis: Long,
    ): BestSolutionStateDelta =
        BestSolutionStateDelta(
            bestSolutionSource = candidate.sourceId,
            bestSolutionFix = candidate.fixClass.name,
            bestSolutionAgeMs = (nowMillis - candidate.updatedAtMillis).coerceAtLeast(0L),
            latDeg = candidate.latDeg,
            lonDeg = candidate.lonDeg,
            ellipsoidalHeightM = candidate.ellipsoidalHeightM,
            mslAltitudeM = candidate.mslAltitudeM,
            horizontalAccuracyM = candidate.horizontalAccuracyM,
            verticalAccuracyM = candidate.verticalAccuracyM,
            satellitesUsed = candidate.satellitesUsed,
            satellitesInView = candidate.satellitesInView,
            utcTime = candidate.utcTime,
            engine = candidate.engine,
            northStdM = candidate.northStdM,
            eastStdM = candidate.eastStdM,
        )

    private fun stateDeltaForSnapshot(
        snapshot: BestSolutionSnapshot?,
    ): BestSolutionStateDelta =
        BestSolutionStateDelta(
            bestSolutionSource = snapshot?.sourceId ?: "n/a",
            bestSolutionFix = snapshot?.fixClass?.name ?: "n/a",
            bestSolutionAgeMs = snapshot?.ageMillis,
            latDeg = snapshot?.latDeg,
            lonDeg = snapshot?.lonDeg,
            ellipsoidalHeightM = snapshot?.ellipsoidalHeightM,
            mslAltitudeM = snapshot?.mslAltitudeM,
            horizontalAccuracyM = snapshot?.horizontalAccuracyM,
            verticalAccuracyM = snapshot?.verticalAccuracyM,
            satellitesUsed = snapshot?.satellitesUsed,
            satellitesInView = snapshot?.satellitesInView,
            utcTime = snapshot?.utcTime,
            engine = snapshot?.engine,
            northStdM = snapshot?.northStdM,
            eastStdM = snapshot?.eastStdM,
        )
}
