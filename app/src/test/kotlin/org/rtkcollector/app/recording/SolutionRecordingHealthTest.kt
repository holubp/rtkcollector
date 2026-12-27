package org.rtkcollector.app.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.rtkcollector.core.session.SessionArtifactFile

class SolutionRecordingHealthTest {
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

    private companion object {
        val POS = SessionArtifactFile.RTKLIB_SOLUTION_POS
        val NMEA = SessionArtifactFile.RECEIVER_SOLUTION_NMEA
    }
}
