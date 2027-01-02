package org.rtkcollector.app.alarms

/** Recovery intent and one-shot delivery state belong to an episode, not to an Android notification. */
internal class AlarmCuePolicy {
    private data class Active(val at: Long, var opening: Boolean, var warning: Boolean,
        var warningWasSpoken: Boolean = false, var repeatAt: Long? = null)
    private data class PositionReturn(val episode: AlarmEpisodeId?, val ordinaryRecovery: Boolean, val at: Long,
        var recoveryAllowed: Boolean)
    private data class ReceiverWait(val episode: AlarmEpisodeId, val at: Long, var armed: Boolean,
        var ordinary: Boolean = false, var started: AlarmCueAttempt? = null,
        var played: Boolean = false, var fix: PositionReturn? = null) {
        val cue get() = AlarmCueId(episode, CuePhase.RECOVERY, receiverWaiting = true)
        val ordinaryCue get() = AlarmCueId(episode, CuePhase.RECOVERY)
    }

    private val active = mutableMapOf<AlarmEpisodeId, Active>()
    private val recoveries = linkedMapOf<AlarmEpisodeId, Long>()
    private var receiverWait: ReceiverWait? = null
    private var receiverFollowUp: AlarmEpisodeId? = null

    fun clear() { active.clear(); recoveries.clear(); receiverWait = null; receiverFollowUp = null }

    fun raise(episode: AlarmEpisodeId, settings: AlarmCategorySettings, at: Long) {
        recoveries.keys.removeAll { it.cause == episode.cause || sameTransferLane(it.cause, episode.cause) }
        when (episode.cause) {
            RecordingAlarmEvidence.CONNECTION -> {
                receiverWait = null
                receiverFollowUp?.let(recoveries::remove)
                receiverFollowUp = null
            }
            RecordingAlarmEvidence.POSITION -> receiverWait?.fix?.recoveryAllowed = false
        }
        active[episode] = Active(at, settings.acoustic, settings.speech)
    }

    fun pause(episode: AlarmEpisodeId) {
        active[episode]?.let {
            if (it.opening) it.repeatAt = it.at
            it.opening = false
            it.warning = false
        }
    }

    fun retirement(direction: TransferDirection) {
        recoveries.keys.removeAll { it.cause.component == "NTRIP ${direction.name}" }
    }

    fun retirement(cause: AlarmCauseKey) {
        recoveries.keys.removeAll { it.cause == cause }
    }

    fun remove(episode: AlarmEpisodeId, settings: AlarmCategorySettings, at: Long, acked: Boolean, announce: Boolean,
        waitForPosition: Boolean = false, positionArmed: Boolean = false, positionExpected: Boolean = false) {
        val previous = active.remove(episode)
        if (announce && settings.allowsRecovery() && (acked || previous?.warningWasSpoken == true)) {
            if (positionExpected) receiverWait = ReceiverWait(episode, at, positionArmed, ordinary = !waitForPosition)
            else recover(episode, at)
        }
    }

    private fun recover(episode: AlarmEpisodeId, at: Long) {
        if (recoveries.size >= MAX_EPISODES) recoveries.remove(recoveries.keys.first())
        recoveries[episode] = at
    }

    fun started(ticket: AlarmCueAttempt) {
        receiverWait?.takeIf { it.cue == ticket.cue && it.at == ticket.dueAt && it.started == null }
            ?.started = ticket
    }

    /** Returns true if this wait owns the position episode's recovery speech. */
    fun positionReturned(episode: AlarmEpisodeId?, acked: Boolean, at: Long, settings: AlarmCategorySettings): Boolean {
        val wait = receiverWait ?: return false
        if (wait.started == null) {
            wait.ordinary = true
            wait.armed = true
            return false
        }
        if (!wait.armed) return false
        if (wait.fix == null) {
            wait.fix = PositionReturn(episode, acked || episode?.let { active[it]?.warningWasSpoken } == true,
                at, recoveryAllowed = settings.allowsRecovery())
        }
        if (wait.played) settlePositionReturn(wait, settings, at)
        return true
    }

    private fun settlePositionReturn(wait: ReceiverWait, settings: AlarmCategorySettings, at: Long) {
        val fix = wait.fix ?: return
        receiverWait = null
        if (!fix.recoveryAllowed || !settings.allowsRecovery()) return
        if (wait.played) {
            // Correlate with the real position incident if raised; otherwise use a cue-only ID.
            val id = fix.episode ?: wait.episode.copy(cause = RecordingAlarmEvidence.POSITION)
            recover(id, maxOf(fix.at, at))
            receiverFollowUp = id
        } else if (fix.ordinaryRecovery && fix.episode != null) {
            recover(fix.episode, maxOf(fix.at, at))
        }
    }

    fun settingsChanged(settings: AlarmSettingsSnapshot) {
        for ((episode, cues) in active) {
            val row = settings.categories.getValue(episode.cause.category)
            cues.opening = cues.opening && row.acoustic
            cues.warning = cues.warning && row.speech
        }
        recoveries.keys.removeAll {
            val row = settings.categories.getValue(it.cause.category)
            !row.allowsRecovery()
        }
        receiverWait?.let { wait ->
            if (!settings.categories.getValue(AlarmCategory.POSITION_LOST).allowsRecovery()) {
                wait.fix?.recoveryAllowed = false
            }
            if (!wait.played && !settings.categories.getValue(AlarmCategory.CONNECTION_LOST).allowsRecovery()) {
                receiverWait = null
            }
        }
    }

    fun finishWaiting(command: AlarmCommand.CueFinished, at: Long, positionSettings: AlarmCategorySettings): Boolean {
        val wait = receiverWait?.takeIf { it.cue == command.cue && it.at == command.dueAt && !it.played } ?: return false
        if (wait.started?.attempt?.let { it != command.attempt } == true || command.cancelled && wait.started == null) return false
        wait.played = command.played && !command.cancelled && wait.started != null && wait.armed
        if (wait.fix != null) settlePositionReturn(wait, positionSettings, at)
        else if (!wait.played) receiverWait = null
        return true
    }

    fun finished(cue: AlarmCueId, played: Boolean, at: Long, settings: AlarmCategorySettings, repeatOnFailure: Boolean) {
        if (cue.phase == CuePhase.RECOVERY) {
            receiverWait?.takeIf { it.ordinaryCue == cue && it.ordinary }?.let { receiverWait = null }
            recoveries.remove(cue.episode)
            return
        }
        val item = active[cue.episode] ?: return
        when (cue.phase) {
            CuePhase.FIRST_SOUND, CuePhase.REPEAT -> {
                item.opening = false
                // Bundled patterns already contain their pause. Explicitly schedule
                // only the gap after a system sound and keep repeated tickets distinct.
                item.repeatAt = if (!played && !repeatOnFailure) null else maxOf(at, item.repeatAt ?: at) +
                    if (!played || settings.sound is AlarmSoundChoice.SystemNotification) 1_600 else 1
            }
            CuePhase.WARNING -> { item.warning = false; item.warningWasSpoken = played }
            CuePhase.RECOVERY -> Unit
        }
    }

    fun expireReceiverCue(cue: AlarmCueId, dueAt: Long) {
        receiverWait?.takeIf { it.ordinary && it.started == null && it.ordinaryCue == cue && it.at == dueAt }
            ?.ordinary = false
    }

    fun receiverOrdinaryCue(): Pair<AlarmCueId, Long>? = receiverWait?.takeIf { it.ordinary && !it.played }
        ?.let { it.ordinaryCue to it.at }

    fun cues(episodes: List<AlarmEpisode>, settings: AlarmSettingsSnapshot, paused: Set<AlarmCauseKey>,
        repeatHeld: Set<AlarmCauseKey>, terminal: Boolean): List<AlarmCue> = buildList {
        var bestRepeat: AlarmCue? = null
        for (episode in episodes) {
            if (episode.acknowledged || episode.id.cause in paused) continue
            val entry = active[episode.id] ?: continue
            val row = settings.categories.getValue(episode.id.cause.category)
            val sound = AlarmCueMaterial.Pattern(row.sound)
            if (entry.opening && row.acoustic) {
                add(AlarmCue(AlarmCueId(episode.id, CuePhase.FIRST_SOUND), entry.at, material = sound))
            }
            // Temporarily hold position speech while waiting is actually playing. A failed
            // clip releases the hold; a completed wait owns the same position gap.
            val heldPositionSpeech = episode.id.cause == RecordingAlarmEvidence.POSITION &&
                receiverWait?.let { it.armed && it.started != null && it.fix == null } == true
            if (entry.warning && row.speech && !heldPositionSpeech) {
                val text = if (episode.receiverFault == ReceiverFault.UNDECODABLE)
                    row.communicationFailureText.ifBlank { AlarmDefaults.COMMUNICATION_FAILURE_TEXT } else row.warningText
                add(phrase(episode.id, CuePhase.WARNING, entry.at, text, settings))
            }
            if (bestRepeat == null && !episode.waiting && episode.id.cause !in repeatHeld &&
                row.acoustic && row.repeat && !entry.opening) {
                entry.repeatAt?.let { due ->
                    bestRepeat = AlarmCue(AlarmCueId(episode.id, CuePhase.REPEAT), due, material = sound)
                }
            }
        }
        if (!terminal) for ((episode, at) in recoveries) {
            val row = settings.categories.getValue(episode.cause.category)
            if (row.allowsRecovery()) add(phrase(episode, CuePhase.RECOVERY, at, row.recoveryText, settings))
        }
        if (!terminal) receiverWait?.takeUnless { it.played }?.let {
            val row = settings.categories.getValue(AlarmCategory.CONNECTION_LOST)
            if (row.allowsRecovery()) {
                val text = if (it.ordinary) row.recoveryText else
                    row.waitingForPositionText.ifBlank { AlarmDefaults.WAITING_FOR_POSITION_TEXT }
                add(AlarmCue(if (it.ordinary) it.ordinaryCue else it.cue, it.at,
                    material = AlarmCueMaterial.Phrase(text, settings.voiceId, settings.voiceRate)))
            }
        }
        bestRepeat?.let(::add)
    }

    private fun phrase(id: AlarmEpisodeId, phase: CuePhase, at: Long, text: String, settings: AlarmSettingsSnapshot) =
        AlarmCue(AlarmCueId(id, phase), at, material = AlarmCueMaterial.Phrase(text, settings.voiceId, settings.voiceRate))

    private fun sameTransferLane(left: AlarmCauseKey, right: AlarmCauseKey) =
        left.component.startsWith("NTRIP ") && left.component == right.component

    private fun AlarmCategorySettings.allowsRecovery() = speech && speakOnRecovery

    private companion object { const val MAX_EPISODES = 32 }
}
