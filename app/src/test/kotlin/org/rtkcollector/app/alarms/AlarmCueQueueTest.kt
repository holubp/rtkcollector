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

        fun start(cue: AlarmCue, attempt: Long, at: Long) =
            transition(AlarmCommand.CueStarted(AlarmCueAttempt(cue.id, cue.dueAt, attempt), at))
    }

    private fun phrase(cue: AlarmCue?) = (cue?.material as? AlarmCueMaterial.Phrase)?.text

    @Test fun expiredOrdinaryReceiverRecoveryIsRejectedAtAdmissionAndRestoresWaiting() {
        val run = ReceiverRecovery()
        val waiting = run.returned.cues.single()
        val ordinaryState = run.fix(10_010)
        val ordinary = ordinaryState.cues.single()
        assertEquals("GPS receiver reconnected.", phrase(ordinary))
        assertEquals(waiting.id.episode, ordinary.id.episode)
        assertTrue(ordinaryState.admitsReceiverCue(ordinary.id, ordinary.dueAt, 15_009))
        assertFalse(ordinaryState.admitsReceiverCue(ordinary.id, ordinary.dueAt, 15_010))
        val expired = run.transition(AlarmCommand.ReceiverCueExpired(
            ordinary.id.episode.generation, ordinary.id, ordinary.dueAt, 15_010))
        val renewedWaiting = expired.cues.single { it.id.receiverWaiting }
        assertEquals(waiting.id.episode, renewedWaiting.id.episode)
        assertEquals("GPS receiver reconnected. Waiting for position.", phrase(renewedWaiting))
        val fresh = run.fix(15_011, sequence = 3)
        assertEquals(listOf("GPS receiver reconnected."), fresh.cues.filter {
            it.id.episode == waiting.id.episode
        }.map(::phrase))
        val freshCue = fresh.cues.single { it.id.episode == waiting.id.episode }
        assertTrue(fresh.admitsReceiverCue(freshCue.id, freshCue.dueAt, 20_010))
        assertFalse(fresh.admitsReceiverCue(freshCue.id, freshCue.dueAt, 20_011))
    }

    @Test fun delayedExpiryCannotReplaceARecoveryWithNewerFreshPosition() {
        val run = ReceiverRecovery()
        val ordinary = run.fix(10_010).cues.single()
        val fresh = run.fix(15_009, sequence = 3)
        assertEquals(ordinary, fresh.cues.single())
        assertEquals(ordinary, run.queue.nextManagedReady(15_009, ordinary, preparingSpeech = false) { true })
        val after = run.transition(AlarmCommand.ReceiverCueExpired(
            ordinary.id.episode.generation, ordinary.id, ordinary.dueAt, 15_010))
        assertEquals(fresh.cues, after.cues)
        assertEquals("GPS receiver reconnected.", phrase(after.cues.single()))
    }

    @Test fun freshnessProjectionRetainsCueIdentitySettingsAndMaterial() {
        val run = ReceiverRecovery()
        val state = run.fix(10_010)
        val validity = requireNotNull(state.receiverCueValidity)
        assertTrue(state.sameEffectsStateAs(state.copy(receiverCueValidity = validity.copy(expiresAt = validity.expiresAt + 1))))
        assertFalse(state.sameEffectsStateAs(state.copy(receiverCueValidity = null)))
        assertFalse(state.sameEffectsStateAs(state.copy(receiverCueValidity = validity.copy(dueAt = validity.dueAt + 1))))
        assertFalse(state.sameEffectsStateAs(state.copy(generation = state.generation + 1)))
        assertFalse(state.sameEffectsStateAs(state.copy(settingsRevision = state.settingsRevision + 1)))
        assertFalse(state.sameEffectsStateAs(state.copy(cues = emptyList())))
        val cue = state.cues.single()
        val phrase = cue.material as AlarmCueMaterial.Phrase
        assertFalse(state.sameEffectsStateAs(state.copy(cues = listOf(cue.copy(material = phrase.copy(text = "different"))))))
    }

    @Test fun receiverRecoveryWithPositionAtStreamProofAlsoExpiresAtAdmission() {
        val policy = RecordingAlarmPolicy()
        policy.accept(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0, managedPlayback = true))
        val key = RecordingAlarmEvidence.CONNECTION
        val loss = policy.accept(AlarmCommand.CauseRaised(1, key, "Detached", 100,
            receiverFault = ReceiverFault.DISCONNECTED))
        val episode = loss.activeEpisodes.single().id
        policy.accept(AlarmCommand.Acknowledge(1, setOf(episode), 101))
        val returned = policy.accept(AlarmCommand.CauseRecovered(1, key, 10_000, positionExpected = true,
            streamProofPosition = AlarmPositionEvidence("receiver", 1, 10_000, true)))
        val ordinary = returned.cues.single()
        assertEquals("GPS receiver reconnected.", phrase(ordinary))
        assertFalse(returned.admitsReceiverCue(ordinary.id, ordinary.dueAt, 15_000))
        val expired = policy.accept(AlarmCommand.ReceiverCueExpired(1, ordinary.id, ordinary.dueAt, 15_000))
        assertEquals(episode, expired.cues.single { it.id.receiverWaiting }.id.episode)
    }

    @Test fun noPositionExpectedUsesOrdinaryReceiverRecovery() {
        val run = ReceiverRecovery(previousFix = false, positionExpected = false)
        assertTrue(run.returned.activeEpisodes.isEmpty())
        assertEquals(listOf("GPS receiver reconnected."), run.returned.cues.map(::phrase))
        val cue = run.returned.cues.single()
        assertTrue(run.returned.admitsReceiverCue(cue.id, cue.dueAt, Long.MAX_VALUE))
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
            run.start(waiting, attempt, 10_001)

            val fixed = run.fix(10_010)
            assertTrue(fixed.activeEpisodes.isEmpty())
            assertTrue(fixed.cues.none { phrase(it) == "Position acquired again." })
            assertTrue(run.queue.owns(waiting.id, attempt))
            assertNull(run.queue.nextReady(10_010) { true })
            assertEquals(fixed, run.finish(waiting, attempt + 1, 10_011))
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

    @Test fun queueClaimIsNotPlaybackStartAndCannotKeepStaleWaitingWords() {
        val run = ReceiverRecovery()
        val waiting = requireNotNull(run.queue.nextPhrase(10_000) { true })
        assertEquals(waiting, run.queue.nextManagedReady(10_000, waiting, preparingSpeech = false) { true })
        val attempt = requireNotNull(run.queue.claim(waiting.id))
        val replaced = run.fix(10_010)
        assertEquals(listOf("GPS receiver reconnected."), replaced.cues.map(::phrase))
        assertFalse(run.queue.owns(waiting.id, attempt))
        assertEquals(replaced, run.start(waiting, attempt, 10_011))
        assertEquals(replaced, run.finish(waiting, attempt, 10_012))
    }

    @Test fun delayedPositionFromBeforeDetachDoesNotReplaceWaiting() {
        val run = ReceiverRecovery()
        assertEquals(run.returned, run.fix(90))
        assertEquals(listOf("GPS receiver reconnected."), run.fix(10_001, sequence = 3).cues.map(::phrase))
    }

    @Test fun completionWithoutPlayerStartDoesNotArmAWaitingFollowUp() {
        val run = ReceiverRecovery()
        val waiting = run.returned.cues.single()
        assertTrue(run.finish(waiting, 1, 10_001).cues.isEmpty())
        assertTrue(run.fix(10_010).cues.isEmpty())
        assertTrue(run.transition(AlarmCommand.Tick(1, 15_010)).cues.any { phrase(it) == "Position lost." })
    }

    @Test fun playingWaitingDoesNotArmPositionOnFirstAcquisition() {
        val run = ReceiverRecovery(previousFix = false)
        val waiting = run.returned.cues.single()
        run.start(waiting, 1, 10_001)
        assertEquals(listOf(waiting), run.fix(10_010).cues)
        assertTrue(run.finish(waiting, 1, 10_020).cues.isEmpty())
    }

    @Test fun retiringStartedWaitReleasesPositionSpeechAndCannotBeOverruledByLateSuccess() {
        val run = ReceiverRecovery()
        val waiting = run.returned.cues.single()
        run.start(waiting, 1, 10_001)
        val graceExpired = run.transition(AlarmCommand.Tick(1, 15_000))
        assertTrue(graceExpired.cues.any { it.id.phase == CuePhase.FIRST_SOUND })
        assertTrue(graceExpired.cues.none { phrase(it) == "Position lost." })
        val cancelled = run.transition(AlarmCommand.CueFinished(1, waiting.id, 1, played = false,
            nowElapsedMillis = 15_001, dueAt = waiting.dueAt, cancelled = true))
        assertEquals(graceExpired.visibleEpisodes, cancelled.visibleEpisodes)
        assertTrue(cancelled.cues.any { phrase(it) == "Position lost." })
        assertEquals(cancelled, run.finish(waiting, 1, 15_002))
        assertTrue(run.fix(15_003).cues.isEmpty())
    }

    @Test fun positionRecoverySettingRevokesFollowUpWhileWaitingIsPlaying() {
        val run = ReceiverRecovery()
        val waiting = run.returned.cues.single()
        run.start(waiting, 1, 10_001)
        run.fix(10_002)
        val defaults = AlarmSettingsSnapshot.defaults()
        val position = AlarmCategory.POSITION_LOST
        val disabled = defaults.copy(categories = defaults.categories +
            (position to defaults.categories.getValue(position).copy(speakOnRecovery = false)))
        run.transition(AlarmCommand.SettingsChanged(1, disabled, 10_003, 1))
        run.transition(AlarmCommand.SettingsChanged(1, defaults, 10_004, 2))
        assertTrue(run.finish(waiting, 1, 10_005).cues.isEmpty())
    }

    @Test fun renewedFailureOrStopRevokesWaitingAndRejectsLateDelivery() {
        for (stop in listOf(false, true)) {
            val run = ReceiverRecovery()
            val waiting = requireNotNull(run.queue.nextPhrase(10_000) { true })
            assertEquals("GPS receiver reconnected. Waiting for position.", phrase(waiting))
            assertEquals(waiting, run.queue.nextManagedReady(10_000, waiting, preparingSpeech = false) { true })
            val attempt = requireNotNull(run.queue.claim(waiting.id))
            run.start(waiting, attempt, 10_001)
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
