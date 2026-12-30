package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AlarmCueQueueTest {
    private fun cue(category: AlarmCategory, phase: CuePhase, version: Long, ready: Boolean = true) =
        AlarmCue(AlarmCueId(AlarmEpisodeId(1, AlarmCauseKey(category, "source", "cause"), version), phase),
            dueAt = 0L, ready = ready)

    private fun desired(revision: Long, vararg cues: AlarmCue) =
        AlarmDesiredState(1, revision, emptyList(), null, false, cues = cues.toList())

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
