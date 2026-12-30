package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.core.solution.SolutionSourcePolicy
import org.rtkcollector.core.solution.SolutionCandidate
import org.rtkcollector.core.solution.SolutionEngine
import org.rtkcollector.core.solution.FixClass
import org.rtkcollector.core.rtklib.RtklibEngineSnapshot
import org.rtkcollector.core.rtklib.RtklibEngineState
import org.rtkcollector.core.rtklib.RtklibFixClass
import org.rtkcollector.core.rtklib.RtklibSolutionSnapshot

class RecordingAlarmEvidenceTest {
    @Test fun `noPositionAtStart and valid downgrade`() {
        val policy = RecordingAlarmPolicy()
        val selector = AlarmSolutionEvidence()
        policy.accept(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0))
        assertTrue(policy.accept(AlarmCommand.Tick(1, 60_000)).activeEpisodes.isEmpty())
        val fixed = SolutionCandidate("RTKLIB", "ublox-m8t", SolutionEngine.RTKLIB_REALTIME,
            FixClass.RTK_FIXED, 60_001, latDeg = 49.0, lonDeg = 15.0)
        for ((sequence, fix) in listOf(FixClass.RTK_FIXED, FixClass.RTK_FLOAT, FixClass.SINGLE).withIndex()) {
            val at = 60_001L + sequence * 4_000L
            val fresh = requireNotNull(selector.accept(fixed.copy(fixClass = fix), sequence.toLong() + 1, at,
                SolutionSourcePolicy.RTKLIB_ONLY))
            assertNull(policy.accept(AlarmCommand.Position(1, fresh)).audio)
            assertNull(policy.accept(AlarmCommand.Tick(1, at + 3_999)).audio)
        }
    }

    @Test fun `workerRunningIsNotProgress`() {
        val evidence = SolverAlarmEvidence()
        val running = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING, decodedRoverEpochs = 10,
            latestSolution = RtklibSolutionSnapshot(RtklibFixClass.SINGLE, 1_000))
        assertEquals(SolverTransition.NONE, evidence.observe(1, running, false))
        assertEquals(SolverTransition.FAILED, evidence.observe(1, running.copy(state = RtklibEngineState.FAILED), false))
        assertEquals(SolverTransition.NONE, evidence.observe(1, running.copy(updatedAtMillis = 2_000), false))
        assertEquals(SolverTransition.NONE, evidence.observe(1, running.copy(updatedAtMillis = 3_000), false))
        assertEquals(SolverTransition.RESUMED, evidence.observe(1, running.copy(decodedRoverEpochs = 11), false))

        assertEquals(SolverTransition.FAILED, evidence.observe(1, running.copy(state = RtklibEngineState.FAILED, decodedRoverEpochs = 11), false))
        val replacement = running.copy(decodedRoverEpochs = 50)
        assertEquals(SolverTransition.NONE, evidence.observe(2, replacement, false))
        assertEquals(SolverTransition.NONE, evidence.observe(1, running.copy(decodedRoverEpochs = 12), false))
        assertEquals(SolverTransition.RESUMED, evidence.observe(2, replacement.copy(
            latestSolution = RtklibSolutionSnapshot(RtklibFixClass.SINGLE, 1_001)), false))
    }
    @Test fun `AUTO BEST RTKLIB arming and loss do not require a mock or display ticker`() {
        val selector = AlarmSolutionEvidence()
        val candidate = SolutionCandidate("RTKLIB", "ublox-m8t", SolutionEngine.RTKLIB_REALTIME,
            FixClass.RTK_FIXED, 1_000, latDeg = 49.0, lonDeg = 15.0)
        val policy = RecordingAlarmPolicy()
        policy.accept(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0))
        val fresh = selector.accept(candidate, 1, 0, SolutionSourcePolicy.AUTO_BEST)!!
        policy.accept(AlarmCommand.Position(1, fresh))
        assertNull(selector.accept(candidate, 1, 4_999, SolutionSourcePolicy.AUTO_BEST))
        assertNotNull(policy.accept(AlarmCommand.Tick(1, 5_000)).audio)
        val recovered = selector.accept(candidate, 2, 5_001, SolutionSourcePolicy.AUTO_BEST)!!
        assertNull(policy.accept(AlarmCommand.Position(1, recovered)).audio)
        assertNull(selector.accept(candidate, 3, 5_002, SolutionSourcePolicy.DEVICE_INTERNAL_ONLY))
    }
    @Test fun `configured BESTNAV cannot be kept alive by unrelated GGA`() {
        val source = AlarmSourceSelector("um980", expectsBestnav = true)
        assertFalse(source.accept("NMEA-GGA"))
        assertTrue(source.accept("UM980-BESTNAV"))
        assertFalse(source.accept("NMEA-GGA"))
    }
    @Test fun `NMEA only and ublox receivers keep their actual selected source`() {
        val generic = AlarmSourceSelector("generic", false)
        assertTrue(generic.accept("NMEA-GGA"))
        val ublox = AlarmSourceSelector("ublox-m8t", false)
        assertTrue(ublox.accept("NMEA-GGA"))
        assertTrue(ublox.accept("UBX-NAV-PVT"))
        assertFalse(ublox.accept("NMEA-GGA"))
    }
    @Test fun `cached RTKLIB snapshots do not manufacture fresh observations`() {
        val tracker = AlarmRtklibEpochTracker()
        assertEquals(1L, tracker.accept(1_000))
        assertNull(tracker.accept(1_000))
        assertNull(tracker.accept(900))
        assertNull(tracker.accept(1_000))
        assertEquals(2L, tracker.accept(1_100))
        assertNull(tracker.accept(0))
    }
    @Test fun `selected engine is respected independently of mock publishing`() {
        assertTrue(RecordingAlarmEvidence.matchesMainEngine(true, SolutionSourcePolicy.RTKLIB_ONLY, false))
        assertFalse(RecordingAlarmEvidence.matchesMainEngine(false, SolutionSourcePolicy.RTKLIB_ONLY, false))
        assertTrue(RecordingAlarmEvidence.matchesMainEngine(false, SolutionSourcePolicy.DEVICE_INTERNAL_ONLY, true))
        assertFalse(RecordingAlarmEvidence.matchesMainEngine(true, SolutionSourcePolicy.AUTO_BEST, false))
        assertFalse(RecordingAlarmEvidence.matchesMainEngine(false, SolutionSourcePolicy.OFF, false))
    }

    @Test fun `a future solver epoch cannot poison the alarm freshness cursor`() {
        val tracker = AlarmRtklibEpochTracker()
        assertNull(tracker.acceptFresh(2_000, nowMillis = 1_000, maxAgeMillis = 500))
        assertEquals(1L, tracker.acceptFresh(1_000, nowMillis = 1_000, maxAgeMillis = 500))
        assertNull(tracker.acceptFresh(1_100, nowMillis = 2_000, maxAgeMillis = 500))
        assertEquals(2L, tracker.acceptFresh(1_800, nowMillis = 2_000, maxAgeMillis = 500))
    }
}
