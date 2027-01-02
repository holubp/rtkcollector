package org.rtkcollector.app.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.rtkcollector.core.rtklib.RtklibEngineState
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.rtklib.RtklibEngineSnapshot
import org.rtkcollector.app.alarms.*

class SolutionRecordingHealthTest {
    @Test
    fun `solverAndLastWriterFailOnce`() {
        val health = SolutionRecordingHealth(solutionOnly = true)
        val solver = SolverAlarmEvidence()
        val policy = RecordingAlarmPolicy()
        policy.accept(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0))
        val path = SolutionPath(POS, writerUsable = true, producerRecoverable = true)
        val running = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING, decodedRoverEpochs = 5)
        assertFalse(health.observe(listOf(path)).recordingFailed)
        assertEquals(SolverTransition.NONE, solver.observe(1, running, false))
        val loss = health.observe(listOf(path.copy(writerUsable = false, producerRecoverable = false)))
        assertTrue(loss.newFailure)
        assertEquals(SolverTransition.SUBSUMED, solver.observe(1, running.copy(state = RtklibEngineState.FAILED), loss.recordingFailed))
        val interrupted = policy.accept(AlarmCommand.CauseRaised(1, RecordingAlarmEvidence.SOLUTION_SAVING,
            "Recording failed: no positions are being saved", 1))
        assertEquals(listOf(RecordingAlarmEvidence.SOLUTION_SAVING), interrupted.activeEpisodes.map { it.id.cause })
        val id = requireNotNull(interrupted.audio).episodeId
        assertFalse(health.observe(listOf(path)).newFailure)
        assertTrue(health.hasFailed())
        assertEquals(SolverTransition.NONE, solver.observe(1, running.copy(state = RtklibEngineState.FAILED), true))
        val later = policy.accept(AlarmCommand.Tick(1, 2))
        assertEquals(listOf(id), later.activeEpisodes.map { it.id })
        assertEquals(id, later.audio?.episodeId)
    }
    @Test
    fun `waiting for a correction owner cannot falsely latch failure in solution only mode`() {
        val health = SolutionRecordingHealth(solutionOnly = true)
        fun observe(state: RtklibEngineState?, waiting: Boolean) = health.observe(
            listOf(SolutionPath(POS, writerUsable = true, producerRecoverable = rtklibProducerCanRecover(state, waiting))),
        )
        assertEquals(SavingState.AVAILABLE, observe(null, waiting = true).state)
        assertFalse(observe(RtklibEngineState.STARTING, waiting = true).recordingFailed)
        assertFalse(observe(RtklibEngineState.LAGGING, waiting = true).recordingFailed)
        assertFalse(observe(null, waiting = true).recordingFailed)
        assertTrue(observe(RtklibEngineState.FAILED, waiting = true).newFailure)
        assertTrue(observe(null, waiting = true).recordingFailed)
        assertFalse(rtklibProducerCanRecover(null, waitingForCorrectionOwner = false))
    }

    @Test
    fun `an open POS file does not keep a recording viable after its producer dies`() {
        val deadPos = SolutionPath(POS, writerUsable = true, producerRecoverable = false)
        val healthyNmea = SolutionPath(NMEA, writerUsable = true, producerRecoverable = true)
        val failedNmea = healthyNmea.copy(writerUsable = false)
        assertEquals(SavingState.FAILED, savingState(listOf(deadPos)))
        assertEquals(SavingState.DEGRADED, savingState(listOf(deadPos, healthyNmea)))
        assertEquals(SavingState.FAILED, savingState(listOf(deadPos, failedNmea)))
        assertEquals(SavingState.AVAILABLE, savingState(listOf(healthyNmea)))
    }

    @Test
    fun `losing every requested solution latches exactly one episode until Stop`() {
        val health = SolutionRecordingHealth(solutionOnly = true)
        val pos = SolutionPath(POS, writerUsable = true, producerRecoverable = true)
        val nmea = SolutionPath(NMEA, writerUsable = true, producerRecoverable = true)
        assertFalse(health.observe(listOf(pos, nmea)).newFailure)
        assertFalse(health.observe(listOf(pos.copy(producerRecoverable = false), nmea)).newFailure)
        val failure = health.observe(listOf(pos.copy(producerRecoverable = false), nmea.copy(writerUsable = false)))
        assertTrue(failure.newFailure)
        assertTrue(failure.recordingFailed)
        assertEquals(setOf(POS, NMEA), failure.failedFiles)
        val reconnect = health.observe(listOf(pos, nmea))
        assertFalse(reconnect.newFailure)
        assertTrue(reconnect.recordingFailed)
    }

    @Test
    fun `raw mode reports output failures without declaring raw recording failed`() {
        val health = SolutionRecordingHealth(solutionOnly = false)
        val assessment = health.observe(listOf(SolutionPath(POS, writerUsable = false, producerRecoverable = false)))
        assertEquals(setOf(POS), assessment.failedFiles)
        assertFalse(assessment.recordingFailed)
        assertFalse(assessment.newFailure)
    }

    @Test
    fun `a receiver framing gap is reported but does not latch a permanent loss while reopen can recover`() {
        val health = SolutionRecordingHealth(solutionOnly = true)
        val pending = SolutionPath(NMEA, writerUsable = true, producerRecoverable = false,
            producerTemporarilyUnavailable = true)
        val interrupted = health.observe(listOf(pending))
        assertEquals(setOf(NMEA), interrupted.failedFiles)
        assertFalse(interrupted.recordingFailed)
        val recovered = health.observe(listOf(pending.copy(producerRecoverable = true,
            producerTemporarilyUnavailable = false)))
        assertTrue(recovered.failedFiles.isEmpty())
        assertFalse(recovered.recordingFailed)
        assertTrue(health.observe(listOf(pending.copy(writerUsable = false))).newFailure)
    }

    @Test
    fun `finalization sees producer failure without a dashboard tick`() {
        val health = SolutionRecordingHealth(solutionOnly = true)
        val path = SolutionPath(POS, writerUsable = true, producerRecoverable = true)
        assertFalse(health.hasFailed())
        health.observe(listOf(path.copy(producerRecoverable = false)))
        assertTrue(health.hasFailed())
        health.observe(listOf(path))
        assertTrue(health.hasFailed())
    }

    @Test
    fun `solver generation loss is temporary until the writer or the whole route fails`() {
        val health = SolutionRecordingHealth(solutionOnly = true)
        val dead = SolutionPath(POS, writerUsable = true, producerRecoverable = false)
        val interrupted = health.observe(listOf(dead), replacementSolverPossible = true)
        assertEquals(SavingState.FAILED, interrupted.state)
        assertFalse(interrupted.recordingFailed)
        assertFalse(health.observe(listOf(dead.copy(producerRecoverable = true))).recordingFailed)
        assertTrue(health.observe(listOf(dead.copy(writerUsable = false)), replacementSolverPossible = true).recordingFailed)
    }

    private companion object {
        val POS = SessionArtifactFile.RTKLIB_SOLUTION_POS
        val NMEA = SessionArtifactFile.RECEIVER_SOLUTION_NMEA
    }
}
