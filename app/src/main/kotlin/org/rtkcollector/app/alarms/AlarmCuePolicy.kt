package org.rtkcollector.app.alarms

/** Recovery intent and one-shot delivery state belong to an episode, not to an Android notification. */
internal class AlarmCuePolicy {
    private data class Active(val at: Long, var opening: Boolean, var warning: Boolean,
        var warningWasSpoken: Boolean = false, var repeatAt: Long? = null)

    private val active = mutableMapOf<AlarmEpisodeId, Active>()
    private val recoveries = linkedMapOf<AlarmEpisodeId, Long>()

    fun clear() { active.clear(); recoveries.clear() }

    fun raise(episode: AlarmEpisodeId, settings: AlarmCategorySettings, at: Long) {
        recoveries.keys.removeAll { it.cause == episode.cause || sameTransferLane(it.cause, episode.cause) }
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

    fun remove(episode: AlarmEpisodeId, settings: AlarmCategorySettings, at: Long, acked: Boolean, announce: Boolean) {
        val previous = active.remove(episode)
        if (announce && settings.speech && settings.speakOnRecovery && (acked || previous?.warningWasSpoken == true)) {
            if (recoveries.size >= MAX_EPISODES) recoveries.remove(recoveries.keys.first())
            recoveries[episode] = at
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
            !row.speech || !row.speakOnRecovery
        }
    }

    fun finished(cue: AlarmCueId, played: Boolean, at: Long, settings: AlarmCategorySettings, repeatOnFailure: Boolean) {
        if (cue.phase == CuePhase.RECOVERY) {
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
            if (entry.warning && row.speech) {
                val text = if (episode.receiverFault == ReceiverFault.UNDECODABLE)
                    row.communicationFailureText.ifBlank { row.warningText } else row.warningText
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
            if (row.speech && row.speakOnRecovery) add(phrase(episode, CuePhase.RECOVERY, at, row.recoveryText, settings))
        }
        bestRepeat?.let(::add)
    }

    private fun phrase(id: AlarmEpisodeId, phase: CuePhase, at: Long, text: String, settings: AlarmSettingsSnapshot) =
        AlarmCue(AlarmCueId(id, phase), at, material = AlarmCueMaterial.Phrase(text, settings.voiceId, settings.voiceRate))

    private fun sameTransferLane(left: AlarmCauseKey, right: AlarmCauseKey) =
        left.component.startsWith("NTRIP ") && left.component == right.component

    private companion object { const val MAX_EPISODES = 32 }
}
