package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.core.capture.RecordingHealthEvent
import org.rtkcollector.core.capture.RecordingHealthMonitor
import org.rtkcollector.core.session.SessionMode

class RecordingAlarmPolicyTest {
    private val connection = AlarmCauseKey(AlarmCategory.CONNECTION_LOST, "receiver", "disconnected")
    private val corrections = AlarmCauseKey(AlarmCategory.RECORDING_INTERRUPTED, "corrections", "unavailable")
    private val storage = AlarmCauseKey(AlarmCategory.RECORDING_INTERRUPTED, "storage", "write-failed")
    private fun started(settings: AlarmSettingsSnapshot = AlarmSettingsSnapshot.defaults()) =
        RecordingAlarmPolicy().apply { accept(AlarmCommand.Begin(1, settings, 0)) }
    private fun valid(policy: RecordingAlarmPolicy, time: Long = 0, sequence: Long = 1) =
        policy.accept(AlarmCommand.Position(1, AlarmPositionEvidence("main", sequence, time, true)))

    @Test fun oneIncidentAcrossRetryAndCauseChanges() {
        val p = started()
        val key = RecordingAlarmEvidence.CONNECTION
        val raised = p.accept(AlarmCommand.CauseRaised(1, key, "Invalid stream", 10,
            receiverFault = ReceiverFault.UNDECODABLE))
        val original = raised.activeEpisodes.single().id
        val token = AlarmActions.token(original)
        assertEquals(listOf(CuePhase.FIRST_SOUND, CuePhase.WARNING), raised.cues.map { it.id.phase })
        assertEquals(listOf("GPS receiver communication failed. Attempting recovery."),
            raised.cues.mapNotNull { (it.material as? AlarmCueMaterial.Phrase)?.text })
        val opening = raised.cues.first()
        p.accept(AlarmCommand.CueFinished(1, opening.id, 1, true, 11, opening.dueAt))
        val warning = raised.cues.last()
        p.accept(AlarmCommand.CueFinished(1, warning.id, 2, true, 12, warning.dueAt))

        val detached = p.accept(AlarmCommand.CauseRaised(1, key, "Detached during retry", 20,
            newEpisode = true, receiverFault = ReceiverFault.DISCONNECTED))
        assertEquals(token, AlarmActions.token(detached.activeEpisodes.single().id))
        assertEquals(ReceiverFault.DISCONNECTED, detached.activeEpisodes.single().receiverFault)
        assertEquals(listOf(CuePhase.REPEAT), detached.cues.map { it.id.phase })
        val acked = p.accept(AlarmCommand.Acknowledge(1, setOf(original), 21))
        assertTrue(acked.activeEpisodes.single().acknowledged)
        assertTrue(acked.cues.isEmpty())

        val retry = p.accept(AlarmCommand.CauseRaised(1, key, "Retry still undecodable", 30,
            receiverFault = ReceiverFault.UNDECODABLE))
        val current = retry.activeEpisodes.single()
        assertEquals(original, current.id)
        assertEquals(token, AlarmActions.token(current.id))
        assertEquals(ReceiverFault.UNDECODABLE, current.receiverFault)
        assertTrue(current.acknowledged)
        assertTrue(retry.cues.isEmpty())
    }

    @Test fun streamProofWithFixAnnouncesConnectionWithoutWaiting() {
        val p = started()
        val key = RecordingAlarmEvidence.CONNECTION
        val loss = p.accept(AlarmCommand.CauseRaised(1, key, "Detached", 100,
            receiverFault = ReceiverFault.DISCONNECTED))
        p.accept(AlarmCommand.Acknowledge(1, setOf(loss.activeEpisodes.single().id), 110))
        val received = 10_000L
        val recovered = p.accept(AlarmCommand.CauseRecovered(1, key, received, positionExpected = true,
            streamProofPosition = AlarmPositionEvidence("NMEA-GGA", 1, received, true)))
        val phrase = recovered.cues.single().material as AlarmCueMaterial.Phrase
        assertEquals("GPS receiver reconnected.", phrase.text)
        assertTrue(recovered.activeEpisodes.isEmpty())
        assertTrue(p.accept(AlarmCommand.Tick(1, received + 4_999)).activeEpisodes.isEmpty())
        assertTrue(p.accept(AlarmCommand.Tick(1, received + 5_000)).activeEpisodes
            .any { it.id.cause.category == AlarmCategory.POSITION_LOST })
    }

    @Test fun equalClockPositionNeedsTheCurrentReceiverByteBoundary() {
        for (byteBoundaryProved in listOf(false, true)) {
            val p = started()
            val key = RecordingAlarmEvidence.CONNECTION
            val lossAt = 100L
            val loss = p.accept(AlarmCommand.CauseRaised(1, key, "Detached", lossAt,
                receiverFault = ReceiverFault.DISCONNECTED))
            p.accept(AlarmCommand.Acknowledge(1, setOf(loss.activeEpisodes.single().id), lossAt))
            // An ordinary advisory update from the same clock tick cannot establish ordering.
            valid(p, time = lossAt)
            val recovered = p.accept(AlarmCommand.CauseRecovered(1, key, lossAt, positionExpected = true,
                streamProofPosition = AlarmPositionEvidence("NMEA-GGA", 2, lossAt, true),
                streamProofAfterLossBoundary = byteBoundaryProved))
            assertEquals(!byteBoundaryProved, recovered.cues.single().id.receiverWaiting)
        }
    }

    @Test fun lateButOrderedPromotionPositionUpdatesTheUnspokenRecoveryPhrase() {
        for (ordered in listOf(false, true)) {
            val p = started()
            val key = RecordingAlarmEvidence.CONNECTION
            val lossAt = 100L
            val loss = p.accept(AlarmCommand.CauseRaised(1, key, "Detached", lossAt,
                receiverFault = ReceiverFault.DISCONNECTED))
            p.accept(AlarmCommand.Acknowledge(1, setOf(loss.activeEpisodes.single().id), lossAt))
            val waiting = p.accept(AlarmCommand.CauseRecovered(1, key, lossAt, positionExpected = true))
            assertTrue(waiting.cues.single().id.receiverWaiting)
            val position = AlarmPositionEvidence("NMEA-GGA", 1, lossAt, true)
            val updated = p.accept(AlarmCommand.Position(1, position, orderedAfterReceiverFault = ordered))
            assertEquals(!ordered, updated.cues.single().id.receiverWaiting)
        }
    }

    @Test fun fixAt4999And5000() {
        for (elapsed in listOf(4_999L, 5_000L)) {
            val p = started()
            val key = RecordingAlarmEvidence.CONNECTION
            valid(p, time = 10)
            val loss = p.accept(AlarmCommand.CauseRaised(1, key, "Detached", 100,
                receiverFault = ReceiverFault.DISCONNECTED))
            p.accept(AlarmCommand.Acknowledge(1, setOf(loss.activeEpisodes.single().id), 110))
            val returnedAt = 10_000L
            val returned = p.accept(AlarmCommand.CauseRecovered(1, key, returnedAt, positionExpected = true))
            assertTrue(returned.activeEpisodes.isEmpty())
            assertTrue(returned.visibleEpisodes.isEmpty())
            assertNull(returned.audio)
            val waiting = returned.cues.single()
            assertEquals(CuePhase.RECOVERY, waiting.id.phase)
            assertEquals("GPS receiver reconnected. Waiting for position.",
                (waiting.material as? AlarmCueMaterial.Phrase)?.text)
            p.accept(AlarmCommand.CueStarted(AlarmCueAttempt(waiting.id, waiting.dueAt, 1), returnedAt))
            p.accept(AlarmCommand.CueFinished(1, waiting.id, 1, true, returnedAt + 1, waiting.dueAt))

            val beforeExpiry = p.accept(AlarmCommand.Tick(1, returnedAt + 4_999))
            assertTrue(beforeExpiry.activeEpisodes.isEmpty())
            assertTrue(beforeExpiry.cues.isEmpty())
            if (elapsed == 5_000L) {
                val expired = p.accept(AlarmCommand.Tick(1, returnedAt + elapsed))
                val position = expired.visibleEpisodes.single()
                assertEquals(AlarmCategory.POSITION_LOST, position.id.cause.category)
                assertFalse(position.acknowledged)
                val beep = expired.cues.single()
                assertEquals(AlarmCueId(position.id, CuePhase.FIRST_SOUND), beep.id)
                assertEquals(AlarmCueMaterial.Pattern(AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.SINGLE_LOW)),
                    beep.material)
            }
            val fixed = valid(p, time = returnedAt + elapsed, sequence = 2)
            assertTrue(fixed.activeEpisodes.isEmpty())
            assertEquals(listOf(CuePhase.RECOVERY), fixed.cues.map { it.id.phase })
            assertEquals(listOf("Position acquired again."),
                fixed.cues.mapNotNull { (it.material as? AlarmCueMaterial.Phrase)?.text })
            val followUp = fixed.cues.single()
            p.accept(AlarmCommand.CueFinished(1, followUp.id, 2, true, returnedAt + elapsed + 1, followUp.dueAt))
            assertTrue(valid(p, time = returnedAt + elapsed + 2, sequence = 3).cues.isEmpty())
        }
    }

    @Test fun onlyFreshSelectedEvidenceFromAfterTheFaultCanAvoidWaitingAtStreamReturn() {
        for ((fixAt, expected) in listOf(
            90L to AlarmDefaults.WAITING_FOR_POSITION_TEXT,
            101L to AlarmDefaults.WAITING_FOR_POSITION_TEXT,
            9_999L to "GPS receiver reconnected.",
        )) {
            val p = started()
            val key = RecordingAlarmEvidence.CONNECTION
            valid(p, time = fixAt.coerceAtMost(90L))
            val loss = p.accept(AlarmCommand.CauseRaised(1, key, "Detached", 100,
                receiverFault = ReceiverFault.DISCONNECTED))
            p.accept(AlarmCommand.Acknowledge(1, setOf(loss.activeEpisodes.single().id), 100))
            if (fixAt > 100) valid(p, time = fixAt, sequence = 2)
            val returned = p.accept(AlarmCommand.CauseRecovered(1, key, 10_000, positionExpected = true))
            assertEquals(expected, (returned.cues.single().material as AlarmCueMaterial.Phrase).text)
        }
    }

    @Test fun independentUploadRejectionDuringUsbWaitOpensOnceAndRepeatsOnlyAfterRenewedGrace() {
        val category = AlarmCategory.UPLOAD_START_FAILED
        val defaults = AlarmSettingsSnapshot.defaults()
        val settings = defaults.copy(categories = defaults.categories +
            (category to defaults.categories.getValue(category).copy(repeat = true)))
        val policy = RecordingAlarmPolicy()
        policy.accept(AlarmCommand.Begin(1, settings, 0, managedPlayback = true))
        fun evidence(at: Long, kind: TransferEvidenceKind, reason: TransferReason = TransferReason.NONE) =
            policy.accept(AlarmCommand.Transfer(1, TransferDirection.UPLOAD, TransferEvidence(1, 1, at, kind, reason)))
        evidence(0, TransferEvidenceKind.ENABLE)
        evidence(1_000, TransferEvidenceKind.WAIT, TransferReason.MISSING_PREREQUISITE)
        val warning = evidence(2_000, TransferEvidenceKind.REJECTION, TransferReason.AUTHENTICATION)
        val first = warning.cues.single { it.id.phase == CuePhase.FIRST_SOUND }
        assertTrue(warning.cues.any { it.id.phase == CuePhase.WARNING })
        policy.accept(AlarmCommand.CueFinished(1, first.id, 1, true, 2_500, first.dueAt))
        assertTrue(evidence(3_000, TransferEvidenceKind.ELIGIBLE).cues.none { it.id.phase == CuePhase.REPEAT })
        assertTrue(policy.accept(AlarmCommand.Tick(1, 32_999)).cues.none { it.id.phase == CuePhase.REPEAT })
        val repeated = policy.accept(AlarmCommand.Tick(1, 33_000)).cues.single { it.id.phase == CuePhase.REPEAT }
        assertEquals(first.id.episode, repeated.id.episode)
    }

    @Test fun independentIncidentsKeepBothOpeningPatternsAndPhrases() {
        val p = started()
        val download = AlarmCauseKey(AlarmCategory.DOWNLOAD_INTERRUPTED, "NTRIP DOWNLOAD", "1")
        val first = p.accept(AlarmCommand.CauseRaised(1, connection, "Receiver disconnected", 1))
        val second = p.accept(AlarmCommand.CauseRaised(1, download, "Corrections disconnected", 2))
        val receiver = first.activeEpisodes.single().id
        val ntrip = second.activeEpisodes.single { it.id.cause == download }.id
        assertEquals(setOf(
            AlarmCueId(receiver, CuePhase.FIRST_SOUND), AlarmCueId(receiver, CuePhase.WARNING),
            AlarmCueId(ntrip, CuePhase.FIRST_SOUND), AlarmCueId(ntrip, CuePhase.WARNING),
        ), second.cues.map { it.id }.toSet())
        val queue = AlarmCueQueue()
        queue.reconcile(second)
        val opening = AlarmCueId(receiver, CuePhase.FIRST_SOUND)
        assertEquals(opening, queue.next(2))
        val attempt = requireNotNull(queue.claim(opening))
        assertTrue(queue.complete(opening, attempt, played = true))
        queue.reconcile(p.accept(AlarmCommand.CueFinished(1, opening, attempt, true, 3)))
        assertEquals(AlarmCueId(receiver, CuePhase.WARNING), queue.next(3))
    }

    @Test fun ackEnablesRecoveryAndReplacementRevokesItBeforePlayback() {
        val p = started()
        val raised = p.accept(AlarmCommand.CauseRaised(1, connection, "Receiver disconnected", 1))
        val episode = raised.activeEpisodes.single().id
        val quiet = p.accept(AlarmCommand.Acknowledge(1, setOf(episode), 2))
        assertTrue(quiet.cues.isEmpty())
        val recovery = p.accept(AlarmCommand.CauseRecovered(1, connection, 3))
        assertEquals(AlarmCueId(episode, CuePhase.RECOVERY), recovery.cues.single().id)
        val replacement = p.accept(AlarmCommand.CauseRaised(1, connection, "Receiver disconnected again", 4))
        assertTrue(replacement.cues.isNotEmpty())
        assertTrue(replacement.cues.all { it.id.episode != episode && it.id.phase != CuePhase.RECOVERY })
    }

    @Test fun mutedOpeningDoesNotReappearWithPreferenceChanges() {
        val defaults = AlarmSettingsSnapshot.defaults()
        val p = started(defaults.copy(categories = defaults.categories.mapValues {
            if (it.key == AlarmCategory.RTKLIB_FAILED) it.value.copy(acoustic = false, speech = false) else it.value
        }))
        val muted = p.accept(AlarmCommand.CauseRaised(1, RecordingAlarmEvidence.RTKLIB, "Solver failed", 1))
        assertTrue(muted.cues.isEmpty())
        val enabled = p.accept(AlarmCommand.SettingsChanged(1, defaults, 2, 1))
        assertTrue(enabled.cues.isEmpty())
    }

    @Test fun staleTransferOwnerCannotRevokeCurrentRecoveryCue() {
        val p = started()
        val direction = TransferDirection.DOWNLOAD
        fun event(source: Long, attempt: Long, at: Long, kind: TransferEvidenceKind,
            reason: TransferReason = TransferReason.NONE) =
            p.accept(AlarmCommand.Transfer(1, direction, TransferEvidence(source, attempt, at, kind, reason)))
        event(2, 1, 0, TransferEvidenceKind.ENABLE)
        val raised = event(2, 1, 1, TransferEvidenceKind.REJECTION, TransferReason.AUTHENTICATION)
        val id = raised.activeEpisodes.single().id
        p.accept(AlarmCommand.Acknowledge(1, setOf(id), 2))
        event(2, 2, 3, TransferEvidenceKind.RETRY)
        event(2, 2, 4, TransferEvidenceKind.PAYLOAD)
        val recovered = event(2, 2, 10_004, TransferEvidenceKind.PAYLOAD)
        val cue = AlarmCueId(id, CuePhase.RECOVERY)
        assertEquals(cue, recovered.cues.single().id)
        assertEquals(cue, event(1, 9, 10_005, TransferEvidenceKind.ENABLE).cues.single().id)
        assertTrue(event(3, 1, 10_006, TransferEvidenceKind.ENABLE).cues.isEmpty())
    }

    @Test fun speechOnlyDndUsesTheValidatedRunningMode() {
        val defaults = AlarmSettingsSnapshot.defaults()
        val speechOnly = defaults.copy(categories = defaults.categories.mapValues { it.value.copy(acoustic = false) })
        val cases = listOf(SessionMode.ROVER, SessionMode.TEMPORARY_BASE_PREPARATION, SessionMode.FIXED_BASE)
        for (mode in cases) {
            val p = RecordingAlarmPolicy()
            val begun = p.accept(AlarmCommand.Begin(1, speechOnly, 0, mode = mode))
            val caution = alarmAudibilityWarning(true, begun.audibleEnabled,
                AlarmAudioEnvironment(alarmVolume = 0, interruptionFilter = android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY))
            assertEquals(mode == SessionMode.ROVER, caution?.contains("No audible alarm") == true)
            val effective = p.accept(AlarmCommand.SettingsChanged(1, speechOnly.copy(disableTtsInBaseMode = false), 1, 1))
            assertTrue(effective.audibleEnabled)
            assertFalse(p.accept(AlarmCommand.UserStop(1, 2)).audibleEnabled)
        }
    }

    @Test fun `all operational causes remain available to Home with visual notifications disabled`() {
        val defaults = AlarmSettingsSnapshot.defaults()
        val policy = started(defaults.copy(categories = defaults.categories.mapValues { it.value.copy(visual = false) }))
        policy.accept(AlarmCommand.CauseRaised(1, corrections, "corrections", 1))
        val state = policy.accept(AlarmCommand.CauseRaised(1, RecordingAlarmEvidence.RTKLIB, "processing", 2))
        assertTrue(state.visibleEpisodes.isEmpty())
        assertNotNull(state.audio)
        assertEquals(setOf(corrections, RecordingAlarmEvidence.RTKLIB), state.activeEpisodes.map { it.id.cause }.toSet())
    }

    @Test fun `initial acquisition never raises a position alarm`() {
        assertNull(started().accept(AlarmCommand.Tick(1, 600_000)).audio)
    }

    @Test fun `base overrides are applied on validated start and after settings updates`() {
        val saved = AlarmSettingsSnapshot.defaults().copy(disableBeepingInBaseMode = true)
        for (mode in listOf(SessionMode.FIXED_BASE, SessionMode.TEMPORARY_BASE_PREPARATION, SessionMode.ROVER)) {
            val p = RecordingAlarmPolicy()
            p.accept(AlarmCommand.Begin(1, saved, 0, mode = mode))
            val incident = p.accept(AlarmCommand.CauseRaised(1, connection, "Receiver disconnected", 1))
            assertEquals(mode == SessionMode.ROVER, incident.audio != null)
            assertEquals(1, incident.visibleEpisodes.size)
            assertNotNull(p.accept(AlarmCommand.SettingsChanged(1,
                saved.copy(disableBeepingInBaseMode = false), 2, 1)).audio)
        }
        assertTrue(saved.categories.getValue(AlarmCategory.CONNECTION_LOST).acoustic)
    }
    @Test fun `five second boundary raises and recovery automatically clears both outputs`() {
        val p = started(); valid(p)
        assertTrue(p.accept(AlarmCommand.Tick(1, 4_999)).visibleEpisodes.isEmpty())
        val lost = p.accept(AlarmCommand.Tick(1, 5_000))
        assertEquals(AlarmCategory.POSITION_LOST, lost.audio?.episodeId?.cause?.category)
        assertEquals(AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.SINGLE_LOW), lost.audio?.sound)
        val recovered = valid(p, 5_001, 2)
        assertNull(recovered.audio); assertTrue(recovered.visibleEpisodes.isEmpty())
    }
    @Test fun `invalid and duplicate solutions do not keep old coordinates fresh`() {
        val p = started(); valid(p)
        p.accept(AlarmCommand.Position(1, AlarmPositionEvidence("main", 2, 4_000, false)))
        valid(p, 4_500, 1)
        assertNotNull(p.accept(AlarmCommand.Tick(1, 5_000)).audio)
    }
    @Test fun `receiverRecoveryStartsFreshGrace`() {
        val p = started(); valid(p)
        val recovery = ReceiverAlarmRecovery(10_000)
        recovery.lost()
        p.accept(AlarmCommand.CauseRaised(1, connection, "Receiver disconnected", 1_000))
        val lost = p.accept(AlarmCommand.Tick(1, 6_000))
        assertEquals(listOf(AlarmCategory.CONNECTION_LOST), lost.visibleEpisodes.map { it.id.cause.category })
        assertEquals(AlarmCategory.CONNECTION_LOST, lost.audio?.episodeId?.cause?.category)
        recovery.reopened(replayedCommands = true, now = 6_000)
        assertFalse(recovery.receiverBytes(6_001))
        assertFalse(recovery.receiverBytes(11_001))
        assertTrue(recovery.receiverBytes(16_001))
        val resumed = p.accept(AlarmCommand.CauseRecovered(1, connection, 16_001))
        assertTrue(resumed.activeEpisodes.none { it.id.cause.category == AlarmCategory.POSITION_LOST })
        assertNull(p.accept(AlarmCommand.Tick(1, 21_000)).audio)
        assertEquals(AlarmCategory.POSITION_LOST, p.accept(AlarmCommand.Tick(1, 21_001)).audio?.episodeId?.cause?.category)
        assertNull(valid(p, 21_002, 2).audio)
    }
    @Test fun `connection recovery clears its sound without acknowledgement`() {
        val p = started()
        p.accept(AlarmCommand.CauseRaised(1, connection, "Receiver disconnected", 10))
        val recovered = p.accept(AlarmCommand.CauseRecovered(1, connection, 20))
        assertNull(recovered.audio); assertTrue(recovered.visibleEpisodes.isEmpty())
    }

    @Test fun `qualified RX return does not clear an already raised position alarm or arm acquisition`() {
        val previouslyLost = started()
        valid(previouslyLost)
        val position = requireNotNull(previouslyLost.accept(AlarmCommand.Tick(1, 5_000)).audio)
        previouslyLost.accept(AlarmCommand.CauseRaised(1, connection, "Receiver disconnected", 6_000))
        assertEquals(position, previouslyLost.accept(AlarmCommand.CauseRecovered(1, connection, 8_000)).audio)
        val acquiring = started()
        acquiring.accept(AlarmCommand.CauseRaised(1, connection, "Receiver disconnected", 6_000))
        acquiring.accept(AlarmCommand.CauseRecovered(1, connection, 8_000))
        assertTrue(acquiring.accept(AlarmCommand.Tick(1, 100_000)).activeEpisodes.isEmpty())
    }
    @Test fun `old acknowledgement cannot silence a new terminal storage failure`() {
        val p = started(); valid(p)
        val a = p.accept(AlarmCommand.CauseRaised(1, corrections, "Corrections unavailable", 10))
        p.accept(AlarmCommand.Acknowledge(1, a.visibleEpisodes.map { it.id }.toSet(), 11))
        val terminal = p.accept(AlarmCommand.TerminalStop(1, storage, "Recording stopped", 12))
        assertTrue(terminal.terminalAlertPending); assertNotNull(terminal.audio)
        val staleAck = p.accept(AlarmCommand.Acknowledge(1, a.visibleEpisodes.map { it.id }.toSet(), 13))
        assertNotNull(staleAck.audio)
        val acked = p.accept(AlarmCommand.Acknowledge(1, terminal.visibleEpisodes.map { it.id }.toSet(), 14))
        assertNull(acked.audio); assertFalse(acked.terminalAlertPending)
        assertTrue(acked.visibleEpisodes.isEmpty())
        assertNull(p.accept(AlarmCommand.Tick(1, 100_000)).audio)
    }
    @Test fun `deliberate stop fences subsequent failure and position callbacks`() {
        val p = started(); valid(p)
        p.accept(AlarmCommand.UserStop(1, 1))
        assertNull(p.accept(AlarmCommand.TerminalStop(1, storage, "late failure", 2)).audio)
        valid(p, 3, 3)
        assertTrue(p.accept(AlarmCommand.Tick(1, 10_000)).visibleEpisodes.isEmpty())
    }
    @Test fun `saving loss cancels solver alarms and queued solver recovery`() {
        for (recovered in listOf(false, true)) {
            val p = started()
            val solver = RecordingAlarmEvidence.RTKLIB
            val saving = RecordingAlarmEvidence.SOLUTION_SAVING
            val failed = p.accept(AlarmCommand.CauseRaised(1, solver, "Solver failed", 1))
            if (recovered) {
                p.accept(AlarmCommand.Acknowledge(1, setOf(failed.activeEpisodes.single().id), 1))
                val resumed = p.accept(AlarmCommand.CauseRecovered(1, solver, 2, announceRecovery = true))
                assertTrue(resumed.cues.any { it.id.episode.cause == solver && it.id.phase == CuePhase.RECOVERY })
            }
            val escalated = p.accept(AlarmCommand.CauseRaised(1, saving, "No positions saved", 3))
            assertEquals(listOf(saving), escalated.activeEpisodes.map { it.id.cause })
            assertTrue(escalated.cues.none { it.id.episode.cause == solver })
            val late = p.accept(AlarmCommand.CauseRaised(1, solver, "Late failure", 4))
            assertEquals(listOf(saving), late.activeEpisodes.map { it.id.cause })
        }
    }

    @Test fun `manual Stop late finalization never makes second audio`() {
        val p = started()
        val first = p.accept(AlarmCommand.CauseRaised(1, RecordingAlarmEvidence.SOLUTION_SAVING,
            "Recording failed: no positions are being saved", 1))
        assertNotNull(first.audio)
        val stopped = p.accept(AlarmCommand.UserStop(1, 2))
        assertNull(stopped.audio)
        val closeFailure = p.accept(AlarmCommand.TerminalStop(1, RecordingAlarmEvidence.STORAGE, "close failed", 3))
        assertNull(closeFailure.audio)
        assertTrue(closeFailure.activeEpisodes.isEmpty())
        assertNull(p.accept(AlarmCommand.Tick(1, 100_000)).audio)
    }
    @Test fun `fresh start resets arming and ignores old generation events`() {
        val p = started(); valid(p)
        p.accept(AlarmCommand.Begin(2, AlarmSettingsSnapshot.defaults(), 6_000))
        p.accept(AlarmCommand.CauseRaised(1, connection, "old", 6_001))
        assertNull(p.accept(AlarmCommand.Tick(2, 100_000)).audio)
    }
    @Test fun `visual and acoustic toggles and priority are independent`() {
        val s = AlarmSettingsSnapshot.defaults()
        val p = started(s.copy(categories = s.categories + (AlarmCategory.RECORDING_INTERRUPTED to
            s.categories.getValue(AlarmCategory.RECORDING_INTERRUPTED).copy(acoustic = false))))
        valid(p)
        p.accept(AlarmCommand.CauseRaised(1, corrections, "Unavailable", 1))
        val lost = p.accept(AlarmCommand.Tick(1, 5_000))
        assertEquals(AlarmCategory.POSITION_LOST, lost.audio?.episodeId?.cause?.category)
        assertEquals(2, lost.visibleEpisodes.size)
        val silentVisual = s.copy(categories = s.categories.mapValues { (_, v) -> v.copy(visual = false) })
        val result = p.accept(AlarmCommand.SettingsChanged(1, silentVisual, 5_001))
        assertTrue(result.visibleEpisodes.isEmpty()); assertNotNull(result.audio)
    }
    @Test fun `recovered cause creates a fresh unacknowledged episode on next loss`() {
        val p = started()
        val first = p.accept(AlarmCommand.CauseRaised(1, connection, "lost", 1))
        p.accept(AlarmCommand.Acknowledge(1, first.visibleEpisodes.map { it.id }.toSet(), 2))
        p.accept(AlarmCommand.CauseRecovered(1, connection, 3))
        val next = p.accept(AlarmCommand.CauseRaised(1, connection, "lost", 4))
        assertNotEquals(first.audio?.episodeId, next.audio?.episodeId)
        assertNotNull(next.audio)
    }

    @Test fun `replayed init replies do not rearm an acknowledged receiver alarm`() {
        val p = started()
        val health = RecordingHealthMonitor().apply { reset(0) }
        val recovery = ReceiverAlarmRecovery(10_000)
        val key = RecordingAlarmEvidence.CONNECTION
        fun lost(at: Long): AlarmDesiredState {
            assertInstanceOf(RecordingHealthEvent.ReceiverRxStalled::class.java, health.recordReceiverRead(0, at).single())
            recovery.lost()
            return p.accept(AlarmCommand.CauseRaised(1, key, "No receiver bytes; reconnecting.", at))
        }
        fun received(at: Long, firstAfterStall: Boolean = false): AlarmDesiredState {
            val healthEvents = health.recordReceiverRead(1, at)
            assertEquals(if (firstAfterStall) listOf(RecordingHealthEvent.ReceiverRxRecovered) else emptyList(), healthEvents)
            return p.accept(
                if (recovery.receiverBytes(at)) AlarmCommand.CauseRecovered(1, key, at) else AlarmCommand.Tick(1, at),
            )
        }

        val first = requireNotNull(lost(10_000).audio).episodeId
        val ack = AlarmCommand.Acknowledge(1, setOf(first), 10_001)
        val acknowledged = p.accept(ack)
        assertNull(acknowledged.audio)
        assertTrue(acknowledged.visibleEpisodes.isEmpty())
        assertEquals(first, acknowledged.activeEpisodes.single().id)

        for (retryAt in listOf(10_010L, 20_130L)) {
            recovery.reopened(replayedCommands = true, now = retryAt)
            // Separate USB reads can carry the UNLOG acknowledgement and fragmented VERSIONA reply.
            assertEquals(acknowledged, received(retryAt + 10, firstAfterStall = true))
            assertEquals(acknowledged, received(retryAt + 70))
            assertEquals(acknowledged, received(retryAt + 110))
            assertEquals(acknowledged, lost(retryAt + 10_110))
        }

        recovery.reopened(replayedCommands = true, now = 30_299)
        assertEquals(acknowledged, received(30_300, firstAfterStall = true))
        assertEquals(acknowledged, received(35_300))
        assertEquals(acknowledged, received(40_299))
        val resumed = received(40_300)
        assertTrue(resumed.visibleEpisodes.isEmpty())
        assertNull(resumed.audio)
        val again = lost(50_300)
        assertNotEquals(first, again.visibleEpisodes.single().id)
        assertEquals(again.audio, p.accept(ack.copy(nowElapsedMillis = 50_301)).audio)
        assertNotNull(again.audio)
    }

    @Test fun `fresh navigation verifies a short recovery but stale queued navigation cannot clear a new detach`() {
        val recovery = ReceiverAlarmRecovery(10_000)
        recovery.lost()
        recovery.reopened(replayedCommands = true, now = 100)
        assertFalse(recovery.navigationFrame(99))
        assertFalse(recovery.navigationFrame(100))
        assertTrue(recovery.navigationFrame(150))
        recovery.lost()
        assertFalse(recovery.navigationFrame(200))
        recovery.reopened(replayedCommands = true, now = 220)
        assertFalse(recovery.navigationFrame(200))
        assertTrue(recovery.navigationFrame(250))
    }

    @Test fun `silence and read errors do not consume the one detach boundary per promoted handle`() {
        val recovery = ReceiverAlarmRecovery(10_000)
        assertFalse(recovery.lost(detached = true))
        repeat(2) {
            recovery.reopened(replayedCommands = true, now = 100L + it)
            assertFalse(recovery.lost())
            assertTrue(recovery.lost(detached = true))
            assertFalse(recovery.lost(detached = true))
        }
    }

    @Test fun `initializing an unverified replacement does not split the current incident`() {
        val recovery = ReceiverAlarmRecovery(10_000)
        assertFalse(recovery.lost(detached = true))
        repeat(3) { retry ->
            val now = 100L + retry * 100
            recovery.reopened(replayedCommands = true, now = now, promoted = false)
            assertFalse(recovery.lost(detached = true))
        }
        recovery.reopened(replayedCommands = true, now = 500, promoted = false)
        assertTrue(recovery.streamVerified(501))
    }

    @Test fun `sparse reply reads separated by a complete silence do not verify recovery`() {
        val recovery = ReceiverAlarmRecovery(10_000)
        recovery.lost()
        recovery.reopened(replayedCommands = true, now = 0)
        assertFalse(recovery.receiverBytes(0))
        assertFalse(recovery.receiverBytes(10_000))
        assertFalse(recovery.receiverBytes(10_001))
        assertFalse(recovery.receiverBytes(15_001))
        assertTrue(recovery.receiverBytes(20_001))
    }

    @Test fun `another reopen discards in-progress proof but commandless reopen recovers on actual bytes`() {
        val recovery = ReceiverAlarmRecovery(10_000)
        recovery.lost()
        recovery.reopened(replayedCommands = true, now = 0)
        assertFalse(recovery.receiverBytes(0))
        assertFalse(recovery.receiverBytes(5_000))
        recovery.reopened(replayedCommands = true, now = 9_999)
        assertFalse(recovery.receiverBytes(10_000))
        recovery.reopened(replayedCommands = false, now = 10_000)
        assertTrue(recovery.receiverBytes(10_001))
        assertFalse(recovery.receiverBytes(10_002))
    }

    @Test fun `fatal storage failure replaces an acknowledged receiver alarm during reinitialization`() {
        val p = started()
        val recovery = ReceiverAlarmRecovery(10_000)
        val key = RecordingAlarmEvidence.CONNECTION
        recovery.lost()
        val first = p.accept(AlarmCommand.CauseRaised(1, key, "No receiver bytes", 10_000)).visibleEpisodes.single().id
        p.accept(AlarmCommand.Acknowledge(1, setOf(first), 10_001))
        recovery.reopened(replayedCommands = true, now = 10_000)
        assertFalse(recovery.receiverBytes(10_002))

        val terminal = p.accept(AlarmCommand.TerminalStop(1, storage, "Recording stopped", 10_003))
        assertTrue(terminal.terminalAlertPending)
        assertEquals(storage, terminal.audio?.episodeId?.cause)
        assertEquals(terminal, p.accept(AlarmCommand.Acknowledge(1, setOf(first), 10_004)))
    }

    @Test fun `invalid delay is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            AlarmSettingsSnapshot.defaults().copy(positionLossDelayMillis = 0)
        }
    }
}
