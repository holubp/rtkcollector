package org.rtkcollector.app.diagnostics

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.app.alarms.CuePhase

class RecoveryTimelineTest {
    @Test fun optionalRecoveryStagesKeepTypedMetadataAndIndependentLoggingFloors() {
        val essential = RecoveryMilestone(RecoveryStage.FIRST_RX, 3, 5, 1200, 100)
        val retry = RecoveryMilestone(RecoveryStage.PROVISIONAL_RETRY, 3, 5, 1205, 105,
            failureCode = DiagnosticCode.USB_RATE_VERIFICATION_FAILED, reason = DiagnosticCause.TIMEOUT)
        val phase = RecoveryMilestone(RecoveryStage.PROVISIONAL_AWAITING_STREAM, 3, 6, 1210, 110)
        assertEquals(listOf(DiagnosticLevel.MINIMAL, DiagnosticLevel.VERBOSE, DiagnosticLevel.DEBUG),
            listOf(essential, retry, phase).map { it.stage.diagnosticLevel })
        val record = JSONObject(retry.toRecord().toJsonLine())
        assertEquals("usb-rate-verification-failed", record.getString("type"))
        assertEquals(105L, record.getLong("elapsedRealtimeMillis"))
        assertEquals("TIMEOUT", record.getJSONObject("attributes").getString("causeCode"))
        assertEquals("5", record.getJSONObject("attributes").getString("incidentId"))
        assertEquals("DEBUG", phase.toRecord().severity)
    }

    @Test fun queuedAndSynthesizedSpeechDoesNotClaimPlayerStart() {
        val saved = mutableListOf<RecoveryMilestone>()
        val timeline = RecoveryTimeline({ 900L }) { saved.add(it) }
        val queued = RecoveryCueEvidence(CuePhase.RECOVERY, dueAt = 110, episodeRevision = 3)
        val preparation = queued.copy(preparation = 20)
        assertTrue(timeline.mark(RecoveryStage.SPEECH_QUEUED, 1, 2, 100, cue = queued))
        assertTrue(timeline.mark(RecoveryStage.SPEECH_REQUESTED, 1, 2, 110, cue = preparation))
        assertTrue(timeline.mark(RecoveryStage.SPEECH_READY, 1, 2, 120, cue = preparation))
        assertTrue(timeline.mark(RecoveryStage.PLAYER_CLAIMED, 1, 2, 121, 6, preparation))
        assertTrue(timeline.mark(RecoveryStage.PLAYER_CANCELLED, 1, 2, 122, 6, preparation))
        val records = saved.map { JSONObject(it.toRecord().toJsonLine()) }
        assertEquals(listOf("recovery-speech-queued", "recovery-speech-requested", "recovery-speech-ready",
            "recovery-player-claimed", "recovery-player-cancelled"), records.map { it.getString("type") })
        val fields = records.map { it.getJSONObject("attributes") }
        assertEquals(listOf("110"), fields.map { it.getString("cueDueElapsedMs") }.distinct())
        assertEquals(listOf("3"), fields.map { it.getString("alarmEpisodeRevision") }.distinct())
        assertFalse(fields.first().has("speechPreparation"))
        assertEquals(listOf("20"), fields.drop(1).map { it.getString("speechPreparation") }.distinct())
        assertTrue(fields.take(3).none { it.has("playbackAttempt") })
        assertEquals(listOf("6"), fields.takeLast(2).map { it.getString("playbackAttempt") }.distinct())
    }

    @Test fun sessionEventsKeepReceiptTimeAndCorrelationWithoutReopeningSealedWriter() {
        val lines = mutableListOf<String>()
        val session = SessionDiagnostics("generated-session", write = { lines.add(it) })
        val owner = RecoveryEvidenceOwner()
        owner.begin(12L)
        val episode = requireNotNull(owner.retryEpisode(100L))
        assertTrue(episode.first(RecoveryStage.FIRST_RX))
        assertFalse(episode.first(RecoveryStage.FIRST_RX))
        val timeline = RecoveryTimeline({ 83_000L }, session::recordRecovery)
        assertTrue(timeline.mark(RecoveryStage.FIRST_RX, episode.generation, episode.number, 125L))
        assertTrue(timeline.mark(RecoveryStage.PLAYER_CLAIMED, episode.generation, episode.number, 148L, 7L))
        assertTrue(timeline.mark(RecoveryStage.PLAYER_CANCELLED, episode.generation, episode.number, 155L, 7L))
        session.seal()
        assertTrue(session.awaitClosed(5_000))
        assertFalse(timeline.mark(RecoveryStage.FIRST_SELECTED_FIX, episode.generation, episode.number, 180L))
        val saved = lines.map(::JSONObject)
        val record = saved.first()
        assertEquals("recovery-first-rx", record.getString("type"))
        assertEquals("12", record.getString("ownerId"))
        assertEquals("1", record.getString("incidentId"))
        assertEquals(125L, record.getLong("elapsedRealtimeMillis"))
        assertEquals(83_000L, record.getLong("timestampMillis"))
        assertEquals(listOf("recovery-player-claimed", "recovery-player-cancelled"), saved.drop(1).map { it.getString("type") })
        assertEquals(listOf("7", "7"), saved.drop(1).map { it.getString("playbackAttempt") })
        val second = requireNotNull(owner.retryEpisode(200L))
        assertEquals(2L, second.number)
        assertTrue(second.first(RecoveryStage.FIRST_RX))
        assertEquals(episode, owner.at(12L, 199L))
        assertEquals(second, owner.at(12L, 200L))
        assertNull(owner.at(13L, 220L))
    }

    @Test fun minimalCanExplainBothInterruptions() {
        var wall = 100_000L
        val saved = mutableListOf<RecoveryMilestone>()
        val timeline = RecoveryTimeline({ wall }) { saved.add(it) }
        fun mark(attempt: Long, stage: RecoveryStage, elapsed: Long) {
            assertTrue(timeline.mark(stage, 7L, attempt, elapsed))
        }
        fun throughStream(attempt: Long, offset: Long) {
            mark(attempt, RecoveryStage.DISCONNECTED, offset)
            mark(attempt, RecoveryStage.ALARM_RAISED, offset + 10)
            if (attempt == 1L) mark(attempt, RecoveryStage.ALARM_ACKNOWLEDGED, offset + 50)
            mark(attempt, RecoveryStage.ACCESS_GRANTED, offset + 200)
            mark(attempt, RecoveryStage.RATE_ATTEMPT, offset + 210)
            mark(attempt, RecoveryStage.RATE_VERIFIED, offset + 250)
            mark(attempt, RecoveryStage.COMMANDS_COMPLETE, offset + 700)
            mark(attempt, RecoveryStage.FIRST_RX, offset + 720)
            wall = 90_000L
            mark(attempt, RecoveryStage.FIRST_VALID_STREAM, offset + 750)
            mark(attempt, RecoveryStage.ALARM_CLEARED, offset + 755)
            mark(attempt, RecoveryStage.PLAYER_STARTED, offset + 800)
        }
        throughStream(1, 0)
        mark(1, RecoveryStage.PLAYER_FINISHED, 1500)
        mark(1, RecoveryStage.FIRST_SELECTED_FIX, 3200)
        throughStream(2, 4000)
        mark(2, RecoveryStage.STOP_CONFIRMED, 4900)
        mark(2, RecoveryStage.PLAYER_CANCELLED, 4910)
        assertEquals(setOf(7L), saved.map { it.generation }.toSet())
        val attempts = saved.groupBy { it.attempt }
        for (events in attempts.values) {
            val access = events.single { it.stage == RecoveryStage.ACCESS_GRANTED }
            val stream = events.single { it.stage == RecoveryStage.FIRST_VALID_STREAM }
            val played = events.single { it.stage == RecoveryStage.PLAYER_STARTED }
            assertEquals(550L, stream.elapsedMs - access.elapsedMs)
            assertEquals(50L, played.elapsedMs - stream.elapsedMs)
        }
        assertTrue(saved.zipWithNext().any { (a, b) -> b.wallMs < a.wallMs && b.elapsedMs > a.elapsedMs })
        assertEquals(3200L, attempts.getValue(1).single { it.stage == RecoveryStage.FIRST_SELECTED_FIX }.elapsedMs)
        assertNull(attempts.getValue(2).firstOrNull { it.stage == RecoveryStage.FIRST_SELECTED_FIX })
    }

    @Test fun rejectionOrThrowRemainsAdvisoryAndDoesNotSynthesizeAStage() {
        var called = 0
        val timeline = RecoveryTimeline({ 5L }) {
            called++
            if (called == 1) error("test failure")
            false
        }
        assertFalse(timeline.mark(RecoveryStage.FIRST_RX, 1L, 1L, 0L))
        assertFalse(timeline.mark(RecoveryStage.PLAYER_FAILED, 1L, 1L, 1L))
        assertEquals(2, called)
    }
}
