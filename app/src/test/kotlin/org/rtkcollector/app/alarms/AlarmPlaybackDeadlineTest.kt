package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AlarmPlaybackDeadlineTest {
    @Test fun managedPendingWindowIsNotRearmedByReplacingTheCue() {
        val id = AlarmEpisodeId(7, RecordingAlarmEvidence.CONNECTION, 1)
        val first = AlarmCue(AlarmCueId(id, CuePhase.FIRST_SOUND), 20)
        val warning = AlarmCue(AlarmCueId(id, CuePhase.WARNING), 20)
        val desired = AlarmDesiredState(7, 1, emptyList(), null, true, cues = listOf(first, warning), managedPlayback = true)
        val deadline = ManagedAlarmDeadline()
        deadline.reconcile(desired, 100, mayStartTerminal = true)
        val a = AlarmCueAttempt(first.id, first.dueAt, 1)
        assertTrue(deadline.begin(a, 100))
        deadline.progress(a, AlarmEffectStatus.PENDING, 20_000)
        deadline.release(a)
        deadline.reconcile(desired.copy(revision = 2, cues = listOf(warning)), 20_001, mayStartTerminal = false)
        val b = AlarmCueAttempt(warning.id, warning.dueAt, 2)
        assertTrue(deadline.begin(b, 20_001))
        assertFalse(deadline.owns(a, 20_002))
        assertFalse(deadline.fail(a))
        deadline.progress(a, AlarmEffectStatus.ACTIVE, 30_099)
        assertTrue(deadline.owns(b, 30_099))
        val expired = mutableListOf<AlarmCueAttempt>()
        assertTrue(deadline.expire(7, 30_100) { expired.add(it) })
        assertFalse(deadline.expire(7, 30_101) { expired.add(it) })
        assertEquals(listOf(b), expired)
        assertFalse(deadline.allowed(7, 30_100))
        assertFalse(deadline.owns(b, 30_100))
    }
    private val selection = AlarmAudioSelection(AlarmEpisodeId(1, RecordingAlarmEvidence.CONNECTION, 1),
        AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.TRIPLE_HIGH))
    @Test fun `provider or foreground hang expires independently of player callbacks`() {
        val deadline = AlarmPlaybackDeadline()
        deadline.select(selection, 0)
        assertNull(deadline.expire(29_999))
        assertEquals(selection, deadline.expire(30_000))
        assertFalse(deadline.allowed(selection))
        deadline.report(selection, AlarmEffectStatus.ACTIVE, 30_001)
        assertFalse(deadline.allowed(selection))
        assertNull(deadline.expire(100_000))
    }
    @Test fun `long healthy playback gets a new deadline when focus is lost`() {
        val deadline = AlarmPlaybackDeadline()
        deadline.select(selection, 0); deadline.report(selection, AlarmEffectStatus.ACTIVE, 1)
        assertNull(deadline.expire(1_000_000))
        deadline.report(selection, AlarmEffectStatus.PENDING, 1_000_000)
        assertNull(deadline.expire(1_029_999))
        assertEquals(selection, deadline.expire(1_030_000))
    }
    @Test fun `a stalled active player is detected without timing out healthy long audio`() {
        val deadline = AlarmPlaybackDeadline()
        deadline.select(selection, 0); deadline.report(selection, AlarmEffectStatus.ACTIVE, 1)
        assertNull(deadline.expire(1_000_000, 999_999))
        assertEquals(selection, deadline.expire(1_030_000, 1_000_000))
    }
}
