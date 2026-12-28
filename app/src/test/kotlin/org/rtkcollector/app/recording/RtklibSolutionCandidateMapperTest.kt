package org.rtkcollector.app.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.rtkcollector.core.rtklib.RtklibFixClass
import org.rtkcollector.core.rtklib.RtklibSolutionSnapshot
import org.rtkcollector.core.solution.FixClass
import org.rtkcollector.core.solution.SolutionEngine

class RtklibSolutionCandidateMapperTest {
    @Test
    fun `rtklib display preserves the UTC epoch and leaves missing uncertainty missing`() {
        val timestamp = 1_798_329_600_125L
        val candidate = requireNotNull(
            RtklibSolutionCandidateMapper.toCandidate(
                RtklibSolutionSnapshot(RtklibFixClass.RTK_FLOAT, timestamp, 50.0, 14.0),
                receiverFamily = "ublox-m8t",
            ),
        )
        assertEquals(timestamp, candidate.updatedAtMillis)
        assertNull(candidate.horizontalAccuracyM)
        assertNull(candidate.verticalAccuracyM)
    }

    @Test
    fun `rtklib fixed solution becomes realtime solution candidate`() {
        val candidate = requireNotNull(
            RtklibSolutionCandidateMapper.toCandidate(
                snapshot = RtklibSolutionSnapshot(
                    fixClass = RtklibFixClass.RTK_FIXED,
                    timestampMillis = 1_000L,
                    latDeg = 50.123456,
                    lonDeg = 14.654321,
                    ellipsoidalHeightM = 321.5,
                    mslAltitudeM = 276.5,
                    northStdM = 0.006,
                    eastStdM = 0.010,
                    horizontalAccuracyM = 0.012,
                    verticalAccuracyM = 0.034,
                    satellitesUsed = 15,
                ),
                receiverFamily = "ublox-m8t",
            ),
        )

        assertEquals("RTKLIB", candidate.sourceId)
        assertEquals("ublox-m8t", candidate.receiverFamily)
        assertEquals(SolutionEngine.RTKLIB_REALTIME, candidate.engine)
        assertEquals(FixClass.RTK_FIXED, candidate.fixClass)
        assertEquals(1_000L, candidate.updatedAtMillis)
        assertEquals(50.123456, candidate.latDeg)
        assertEquals(14.654321, candidate.lonDeg)
        assertEquals(321.5, candidate.ellipsoidalHeightM)
        val delta = BestSolutionTickLogic.compute(listOf(candidate), 1_001L,
            org.rtkcollector.core.solution.SolutionSourcePolicy.RTKLIB_ONLY)
        val state = RecordingServiceState(latError = "receiver lat", lonError = "receiver lon")
            .applyBestSolutionDisplayDelta(delta, "n/a", { _, _ -> "" }, { "$it m" }, { _, _ -> "" })
        assertEquals("276.5 m", state.altitude)
        assertEquals("321.5 m", state.ellipsoidalHeight)
        assertEquals("0.006 m", state.selectedRtklibLatError)
        assertEquals("0.01 m", state.selectedRtklibLonError)
        assertEquals("receiver lat", state.latError)
        assertEquals("receiver lon", state.lonError)
        val missing = state.applyBestSolutionDisplayDelta(delta.copy(northStdM = null, eastStdM = null),
            "n/a", { _, _ -> "" }, { "$it m" }, { _, _ -> "" })
        assertEquals("n/a", missing.selectedRtklibLatError)
        assertEquals("n/a", missing.selectedRtklibLonError)
        assertEquals("0.006 m", state.positionLatError)
        assertEquals("0.01 m", state.positionLonError)
        val expired = state.applyBestSolutionDisplayDelta(
            BestSolutionTickLogic.compute(emptyList(), 7_000L,
                org.rtkcollector.core.solution.SolutionSourcePolicy.RTKLIB_ONLY),
            "n/a", { _, _ -> "" }, { "$it m" }, { _, _ -> "" })
        assertEquals("n/a", expired.positionLatError)
        assertEquals("n/a", expired.positionLonError)
        assertEquals(0.012, candidate.horizontalAccuracyM)
        assertEquals(0.034, candidate.verticalAccuracyM)
        assertEquals(15, candidate.satellitesUsed)
    }

    @Test
    fun `rtklib float and dgps map to common fix classes`() {
        assertEquals(
            FixClass.RTK_FLOAT,
            candidateFor(RtklibFixClass.RTK_FLOAT)?.fixClass,
        )
        assertEquals(
            FixClass.DGPS,
            candidateFor(RtklibFixClass.DGPS)?.fixClass,
        )
        assertEquals(
            FixClass.SINGLE,
            candidateFor(RtklibFixClass.SINGLE)?.fixClass,
        )
        assertEquals(
            FixClass.PPP_CONVERGED,
            candidateFor(RtklibFixClass.PPP)?.fixClass,
        )
    }

    @Test
    fun `invalid or coordinate-less rtklib snapshots are not candidates`() {
        assertNull(candidateFor(RtklibFixClass.NONE))
        assertNull(candidateFor(RtklibFixClass.INVALID))
        assertNull(
            RtklibSolutionCandidateMapper.toCandidate(
                snapshot = RtklibSolutionSnapshot(
                    fixClass = RtklibFixClass.RTK_FIXED,
                    timestampMillis = 1_000L,
                    latDeg = null,
                    lonDeg = 14.0,
                ),
                receiverFamily = "ublox-m8t",
            ),
        )
    }

    private fun candidateFor(fix: RtklibFixClass) =
        RtklibSolutionCandidateMapper.toCandidate(
            snapshot = RtklibSolutionSnapshot(
                fixClass = fix,
                timestampMillis = 1_000L,
                latDeg = 50.0,
                lonDeg = 14.0,
            ),
            receiverFamily = "ublox-m8t",
        )
}
