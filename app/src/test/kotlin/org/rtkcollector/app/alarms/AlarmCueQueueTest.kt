package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AlarmCueQueueTest {
    private fun cue(category: AlarmCategory, phase: CuePhase, version: Long, ready: Boolean = true) =
        AlarmCue(AlarmCueId(AlarmEpisodeId(1, AlarmCauseKey(category, "source", "cause"), version), phase),
            dueAt = 0L, ready = ready)

    private fun desired(revision: Long, vararg cues: AlarmCue) =
        AlarmDesiredState(1, revision, emptyList(), null, false, cues = cues.toList())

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
