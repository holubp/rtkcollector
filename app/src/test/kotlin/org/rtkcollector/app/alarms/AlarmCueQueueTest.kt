package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AlarmCueQueueTest {
    private fun cue(category: AlarmCategory, phase: CuePhase, version: Long, ready: Boolean = true) =
        AlarmCue(AlarmCueId(AlarmEpisodeId(1, AlarmCauseKey(category, "source", "cause"), version), phase),
            dueAt = 0L, ready = ready)

    private fun desired(revision: Long, vararg cues: AlarmCue) =
        AlarmDesiredState(1, revision, emptyList(), null, false, cues = cues.toList())

    private class ReceiverRecovery(previousFix: Boolean = true, positionExpected: Boolean = true) {
        private val policy = RecordingAlarmPolicy()
        val queue = AlarmCueQueue()
        val key = RecordingAlarmEvidence.CONNECTION
        val returned: AlarmDesiredState

        init {
            transition(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0, managedPlayback = true))
            if (previousFix) fix(10, sequence = 1)
            val lost = transition(AlarmCommand.CauseRaised(1, key, "Detached", 100,
                receiverFault = ReceiverFault.DISCONNECTED))
            transition(AlarmCommand.Acknowledge(1, setOf(lost.activeEpisodes.single().id), 110))
            returned = transition(AlarmCommand.CauseRecovered(1, key, 10_000, positionExpected = positionExpected))
        }

        fun transition(command: AlarmCommand) = policy.accept(command).also(queue::reconcile)

        fun fix(at: Long, sequence: Long = 2) =
            transition(AlarmCommand.Position(1, AlarmPositionEvidence("main", sequence, at, true)))

        fun finish(cue: AlarmCue, attempt: Long, at: Long, played: Boolean = true) =
            transition(AlarmCommand.CueFinished(1, cue.id, attempt, played, at, cue.dueAt))
    }

    private fun phrase(cue: AlarmCue?) = (cue?.material as? AlarmCueMaterial.Phrase)?.text

    @Test fun noPositionExpectedUsesOrdinaryReceiverRecovery() {
        val run = ReceiverRecovery(previousFix = false, positionExpected = false)
        assertTrue(run.returned.activeEpisodes.isEmpty())
        assertEquals(listOf("GPS receiver reconnected."), run.returned.cues.map(::phrase))
    }

    @Test fun fixDuringSynthesisReplacesWaitingBeforeDispatch() {
        val run = ReceiverRecovery()
        val waiting = requireNotNull(run.queue.nextPhrase(10_000) { true })
        assertEquals("GPS receiver reconnected. Waiting for position.", phrase(waiting))
        val fixed = run.fix(10_010)
        assertTrue(fixed.activeEpisodes.isEmpty())
        assertEquals(listOf("GPS receiver reconnected."), fixed.cues.map(::phrase))
        assertNull(run.queue.nextManagedReady(10_010, waiting, preparingSpeech = false) { true })

        val ordinary = requireNotNull(run.queue.nextPhrase(10_010) { true })
        assertEquals(ordinary, run.queue.nextManagedReady(10_010, ordinary, preparingSpeech = false) { true })
        val attempt = requireNotNull(run.queue.claim(ordinary.id))
        assertTrue(run.queue.complete(ordinary.id, attempt, played = true))
        assertTrue(run.finish(ordinary, attempt, 10_020).cues.isEmpty())
    }

    @Test fun fixDuringPlaybackFollowsOnlyDeliveredWaiting() {
        for (played in listOf(true, false)) {
            val run = ReceiverRecovery()
            val waiting = requireNotNull(run.queue.nextPhrase(10_000) { true })
            assertEquals("GPS receiver reconnected. Waiting for position.", phrase(waiting))
            assertEquals(waiting, run.queue.nextManagedReady(10_000, waiting, preparingSpeech = false) { true })
            val attempt = requireNotNull(run.queue.claim(waiting.id))

            val fixed = run.fix(10_010)
            assertTrue(fixed.activeEpisodes.isEmpty())
            assertTrue(fixed.cues.none { phrase(it) == "Position acquired again." })
            assertTrue(run.queue.owns(waiting.id, attempt))
            assertNull(run.queue.nextReady(10_010) { true })
            assertTrue(run.queue.complete(waiting.id, attempt, played))
            val settled = run.finish(waiting, attempt, 10_020, played)
            assertTrue(settled.activeEpisodes.isEmpty())
            val expected = if (played) listOf("Position acquired again.") else emptyList()
            assertEquals(expected, settled.cues.map(::phrase))
            assertEquals(settled, run.finish(waiting, attempt, 10_021, played))
            if (played) {
                val followUp = requireNotNull(run.queue.nextReady(10_021) { true })
                val followUpAttempt = requireNotNull(run.queue.claim(followUp.id))
                assertTrue(run.queue.complete(followUp.id, followUpAttempt, played = true))
                assertTrue(run.finish(followUp, followUpAttempt, 10_030).cues.isEmpty())
            }
        }
    }

    @Test fun renewedFailureOrStopRevokesWaitingAndRejectsLateDelivery() {
        for (stop in listOf(false, true)) {
            val run = ReceiverRecovery()
            val waiting = requireNotNull(run.queue.nextPhrase(10_000) { true })
            assertEquals("GPS receiver reconnected. Waiting for position.", phrase(waiting))
            assertEquals(waiting, run.queue.nextManagedReady(10_000, waiting, preparingSpeech = false) { true })
            val attempt = requireNotNull(run.queue.claim(waiting.id))
            val retired = run.transition(if (stop) AlarmCommand.UserStop(1, 10_010)
                else AlarmCommand.CauseRaised(1, run.key, "Detached again", 10_010,
                    receiverFault = ReceiverFault.DISCONNECTED))
            assertEquals(if (stop) emptyList() else listOf("GPS receiver disconnected."),
                retired.cues.mapNotNull(::phrase))
            assertFalse(run.queue.owns(waiting.id, attempt))
            assertFalse(run.queue.complete(waiting.id, attempt, played = true))
            assertEquals(retired, run.finish(waiting, attempt, 10_020))
            assertTrue(run.fix(10_030).cues.none { it.id.phase == CuePhase.RECOVERY })
        }
    }

    @Test fun managedTracePlaysBothOpeningsAndWarningsBeforeThePreferredRepeat() {
        val queue = AlarmCueQueue()
        val policy = RecordingAlarmPolicy()
        val network = AlarmCauseKey(AlarmCategory.DOWNLOAD_INTERRUPTED, "NTRIP DOWNLOAD", "1")
        val defaults = AlarmSettingsSnapshot.defaults()
        policy.accept(AlarmCommand.Begin(1, defaults, 0, 1, managedPlayback = true))
        policy.accept(AlarmCommand.CauseRaised(1, network, "network", 0))
        var state = policy.accept(AlarmCommand.CauseRaised(1, RecordingAlarmEvidence.CONNECTION, "receiver", 0))
        val played = mutableListOf<String>()
        var now = 0L
        repeat(5) {
            assertTrue(state.managedPlayback)
            assertNull(state.audio)
            queue.reconcile(state)
            val cue = requireNotNull(queue.nextReady(now) { true })
            played += when (val material = cue.material) {
                AlarmCueMaterial.Pattern(AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.TRIPLE_HIGH)) -> "triple"
                AlarmCueMaterial.Pattern(AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.DOUBLE_LOW)) -> "network double"
                is AlarmCueMaterial.Phrase -> when (material.text) {
                    "GPS receiver disconnected." -> "disconnect speech"
                    "NTRIP corrections lost." -> "network speech"
                    else -> error("Unexpected phrase")
                }
                else -> error("Unexpected clip")
            }
            val attempt = requireNotNull(queue.claim(cue.id))
            assertTrue(queue.complete(cue.id, attempt, true))
            state = policy.accept(AlarmCommand.CueFinished(1, cue.id, attempt, true, ++now, cue.dueAt))
        }
        assertEquals(listOf("triple", "disconnect speech", "network double", "network speech", "triple"), played)
    }

    @Test fun failedPatternDoesNotSuppressWarningAndLateCompletionDoesNotResurrectStoppedWork() {
        val policy = RecordingAlarmPolicy()
        val key = RecordingAlarmEvidence.CONNECTION
        policy.accept(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0, 1, managedPlayback = true))
        val opening = policy.accept(AlarmCommand.CauseRaised(1, key, "receiver", 0))
            .cues.single { it.id.phase == CuePhase.FIRST_SOUND }
        val warning = policy.accept(AlarmCommand.CueFinished(1, opening.id, 1, false, 1, opening.dueAt,
            repeatOnFailure = false)).cues.single()
        assertEquals(CuePhase.WARNING, warning.id.phase)
        val stopped = policy.accept(AlarmCommand.UserStop(1, 2))
        assertTrue(stopped.managedPlayback)
        assertTrue(stopped.cues.isEmpty())
        assertNull(stopped.audio)
        assertEquals(stopped, policy.accept(AlarmCommand.CueFinished(1, warning.id, 2, true, 3, warning.dueAt)))
    }

    @Test fun speechFailureLeavesOnlyPreferredRepeatAndTerminalPreemptsIt() {
        val policy = RecordingAlarmPolicy()
        val key = RecordingAlarmEvidence.CONNECTION
        policy.accept(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0, 1, managedPlayback = true))
        val opening = policy.accept(AlarmCommand.CauseRaised(1, key, "receiver", 0))
            .cues.single { it.id.phase == CuePhase.FIRST_SOUND }
        val warning = policy.accept(AlarmCommand.CueFinished(1, opening.id, 1, true, 1, opening.dueAt))
            .cues.single { it.id.phase == CuePhase.WARNING }
        val repeat = policy.accept(AlarmCommand.CueFinished(1, warning.id, 2, false, 2, warning.dueAt)).cues.single()
        assertEquals(CuePhase.REPEAT, repeat.id.phase)
        val terminal = policy.accept(AlarmCommand.TerminalStop(1, RecordingAlarmEvidence.STORAGE, "storage", 3))
        assertTrue(terminal.cues.isNotEmpty())
        assertTrue(terminal.cues.all { it.id.episode.cause == RecordingAlarmEvidence.STORAGE })
        assertEquals(terminal, policy.accept(AlarmCommand.CueFinished(1, repeat.id, 3, true, 4, repeat.dueAt)))
    }

    @Test fun blockedNotificationKeepsBothOneShots() {
        val queue = AlarmCueQueue()
        val high = cue(AlarmCategory.CONNECTION_LOST, CuePhase.FIRST_SOUND, 1)
        val lower = cue(AlarmCategory.DOWNLOAD_INTERRUPTED, CuePhase.FIRST_SOUND, 2)
        queue.reconcile(desired(1, lower, high))
        assertEquals(high.id, queue.next(1))
        val attempt = requireNotNull(queue.claim(high.id))
        assertNull(queue.next(1))
        assertTrue(queue.complete(high.id, attempt, played = false))
        assertEquals(lower.id, queue.next(1))
        assertTrue(queue.complete(lower.id, requireNotNull(queue.claim(lower.id)), played = true))
        queue.reconcile(desired(2, high, lower))
        assertNull(queue.next(2))
    }

    @Test fun stalePlaybackCompletionCannotConsumeReplacementCue() {
        val queue = AlarmCueQueue()
        val old = cue(AlarmCategory.DOWNLOAD_INTERRUPTED, CuePhase.RECOVERY, 1)
        val replacement = cue(AlarmCategory.DOWNLOAD_INTERRUPTED, CuePhase.FIRST_SOUND, 2)
        queue.reconcile(desired(1, old))
        assertEquals(old.id, queue.next(0))
        val oldAttempt = requireNotNull(queue.claim(old.id))
        assertTrue(queue.owns(old.id, oldAttempt))
        queue.reconcile(desired(2, replacement))
        assertFalse(queue.owns(old.id, oldAttempt))
        assertEquals(replacement.id, queue.next(1))
        val newAttempt = requireNotNull(queue.claim(replacement.id))
        assertNotEquals(oldAttempt, newAttempt)
        assertFalse(queue.complete(old.id, oldAttempt, played = true))
        assertFalse(queue.complete(replacement.id, oldAttempt, played = true))
        assertTrue(queue.complete(replacement.id, newAttempt, played = true))
        queue.reconcile(desired(1, old))
        assertNull(queue.next(3))
    }

    @Test fun anUnreadyVoiceDoesNotBlockAnotherIncidentsFirstPattern() {
        val queue = AlarmCueQueue()
        val voice = cue(AlarmCategory.CONNECTION_LOST, CuePhase.WARNING, 1, ready = false)
        val pattern = cue(AlarmCategory.DOWNLOAD_INTERRUPTED, CuePhase.FIRST_SOUND, 2)
        queue.reconcile(desired(1, voice, pattern))
        assertEquals(pattern.id, queue.next(0))
        assertTrue(queue.complete(pattern.id, requireNotNull(queue.claim(pattern.id)), played = true))
        assertNull(queue.next(1))
        queue.reconcile(desired(2, voice.copy(ready = true), pattern))
        assertEquals(voice.id, queue.next(2))
    }

    @Test fun warningWaitsForItsFinitePatternAndCueOnlyStateIsNotCancellation() {
        val queue = AlarmCueQueue()
        val warning = cue(AlarmCategory.CONNECTION_LOST, CuePhase.WARNING, 1)
        val pattern = cue(AlarmCategory.CONNECTION_LOST, CuePhase.FIRST_SOUND, 1)
        val snapshot = desired(1, warning, pattern)
        assertFalse(snapshot.isCancelOnly)
        queue.reconcile(snapshot)
        assertEquals(pattern.id, queue.next(0))
        assertNull(queue.claim(warning.id))
        assertTrue(queue.complete(pattern.id, requireNotNull(queue.claim(pattern.id)), played = false))
        assertEquals(warning.id, queue.next(1))
    }
}
