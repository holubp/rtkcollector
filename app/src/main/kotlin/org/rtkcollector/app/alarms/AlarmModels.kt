package org.rtkcollector.app.alarms

import org.rtkcollector.core.session.SessionMode

enum class AlarmCategory(val title: String, val priority: Int) {
    CONNECTION_LOST("Receiver disconnected", 2),
    POSITION_LOST("Position lost", 1),
    RECORDING_INTERRUPTED("Recording interrupted", 3),
    RTKLIB_FAILED("RTKLIB processing failed", 0),
    DOWNLOAD_START_FAILED("NTRIP download failed to start", -1),
    DOWNLOAD_INTERRUPTED("NTRIP download interrupted", -2),
    UPLOAD_START_FAILED("NTRIP upload failed to start", -3),
    UPLOAD_INTERRUPTED("NTRIP upload interrupted", -4),
}
enum class BuiltInAlarmSound(val label: String) {
    SINGLE_LOW("Low single beep"), TRIPLE_HIGH("High triple beep"),
    DOUBLE_LOW("Low double beep"), DOUBLE_MEDIUM("Medium double beep")
}
sealed interface AlarmSoundChoice {
    data class BuiltIn(val pattern: BuiltInAlarmSound) : AlarmSoundChoice
    data class SystemNotification(val uri: String) : AlarmSoundChoice
}
data class AlarmCategorySettings(val visual: Boolean, val acoustic: Boolean, val sound: AlarmSoundChoice,
    val repeat: Boolean = false, val speech: Boolean = false, val speakOnRecovery: Boolean = false,
    val warningText: String = "", val recoveryText: String = "", val delaySeconds: Int? = null,
    val communicationFailureText: String = "", val waitingForPositionText: String = "")
data class AlarmSettingsSnapshot(val categories: Map<AlarmCategory, AlarmCategorySettings>, val positionLossDelayMillis: Long = 5_000,
    val preferBluetoothAudio: Boolean = false, val voiceRate: Float = 1f,
    val ntripRecoverySeconds: Int = 10, val disableTtsInBaseMode: Boolean = true,
    val disableBeepingInBaseMode: Boolean = false, val voiceId: String? = null) {
    init {
        require(positionLossDelayMillis in 1_000..MAX_POSITION_LOSS_DELAY_MILLIS)
        require(categories.keys.containsAll(AlarmCategory.entries))
        require(isValidAlarmVoiceRate(voiceRate))
        require(ntripRecoverySeconds in 1..120)
    }
    fun effective(mode: SessionMode): AlarmSettingsSnapshot {
        val base = mode == SessionMode.TEMPORARY_BASE_PREPARATION || mode == SessionMode.FIXED_BASE
        return copy(categories = categories.mapValues { (_, value) ->
            value.copy(acoustic = value.acoustic && !(base && disableBeepingInBaseMode),
                speech = value.speech && !(base && disableTtsInBaseMode),
                speakOnRecovery = value.speakOnRecovery && value.speech && !(base && disableTtsInBaseMode))
        })
    }
    companion object {
        internal const val MAX_POSITION_LOSS_DELAY_MILLIS = 60_000L
        fun defaultSound(category: AlarmCategory) = AlarmDefaults.category(category).sound
        fun defaults() = AlarmSettingsSnapshot(AlarmCategory.entries.associateWith(AlarmDefaults::category))
    }
}
fun isValidAlarmVoiceRate(rate: Float): Boolean = rate.isFinite() && rate in 0.5f..2f &&
    kotlin.math.abs(rate * 10 - kotlin.math.round(rate * 10)) < 0.0001f
data class AlarmCauseKey(val category: AlarmCategory, val component: String, val code: String)
data class AlarmEpisodeId(val generation: Long, val cause: AlarmCauseKey, val revision: Long)
data class AlarmPositionEvidence(val sourceId: String, val sequence: Long, val receivedElapsedMillis: Long, val valid: Boolean)
enum class ReceiverFault(val safeDetail: String) {
    DISCONNECTED("Receiver disconnected. Attempting recovery."),
    UNDECODABLE("Receiver communication failed. Attempting recovery."),
}
data class AlarmEpisode(val id: AlarmEpisodeId, val detail: String, val terminal: Boolean,
    val acknowledged: Boolean = false, val waiting: Boolean = false, val failureIncident: TransferIncident? = null,
    val receiverFault: ReceiverFault? = null)
data class AlarmRow(val token: String, val category: AlarmCategory, val detail: String,
    val acknowledged: Boolean, val waiting: Boolean, val terminal: Boolean, val solutionSaving: Boolean = false,
    val failureIncident: TransferIncident? = null, val receiverFault: ReceiverFault? = null) {
    internal fun exactTransferIncident(generation: Long): TransferIncident? = failureIncident?.takeIf {
        !terminal && generation >= 0 && it.generation == generation && it.direction == category.transferDirection() &&
            it.physicalAttempt > 0
    }

    companion object {
        fun fromEpisode(episode: AlarmEpisode) = AlarmRow(AlarmActions.token(episode.id),
            episode.id.cause.category, episode.id.cause.category.title,
            episode.acknowledged, episode.waiting, episode.terminal,
            solutionSaving = episode.id.cause == RecordingAlarmEvidence.SOLUTION_SAVING,
            failureIncident = episode.failureIncident, receiverFault = episode.receiverFault)
    }
}
data class AlarmEpisodeEvidence(val firstElapsedMillis: Long, val lastElapsedMillis: Long, val detail: String)
data class AlarmAudioSelection(val episodeId: AlarmEpisodeId, val sound: AlarmSoundChoice)
data class ReceiverCueValidity(val cue: AlarmCueId, val dueAt: Long, val expiresAt: Long)
data class AlarmDesiredState(val generation: Long, val revision: Long, val visibleEpisodes: List<AlarmEpisode>,
    val audio: AlarmAudioSelection?, val terminalAlertPending: Boolean,
    val activeEpisodes: List<AlarmEpisode> = visibleEpisodes, val settingsRevision: Long = 0,
    val cues: List<AlarmCue> = emptyList(), val audibleEnabled: Boolean = false, val managedPlayback: Boolean = false,
    val retiredTransferIncidents: List<TransferIncident> = emptyList(),
    val receiverCueValidity: ReceiverCueValidity? = null) {
    internal val isCancelOnly: Boolean
        get() = visibleEpisodes.isEmpty() && activeEpisodes.isEmpty() && audio == null && cues.isEmpty() && !terminalAlertPending

    internal fun transferIncidentsEndedByStop(): List<TransferIncident> =
        retiredTransferIncidents + activeEpisodes.mapNotNull { it.failureIncident }

    internal fun admitsReceiverCue(cue: AlarmCueId, dueAt: Long, now: Long): Boolean =
        receiverCueValidity?.takeIf { it.cue == cue && it.dueAt == dueAt }?.let { now < it.expiresAt } ?: true

    internal fun sameEffectsStateAs(other: AlarmDesiredState): Boolean {
        if (this == other) return true
        val here = receiverCueValidity ?: return false
        val there = other.receiverCueValidity ?: return false
        return here.cue == there.cue && here.dueAt == there.dueAt && copy(receiverCueValidity = there) == other
    }

    companion object { val EMPTY = AlarmDesiredState(-1, 0, emptyList(), null, false) }
}
enum class AlarmEffectStatus { IDLE, PENDING, ACTIVE, BLOCKED, FAILED }
data class AlarmDeliveryStatus(val desiredRevision: Long, val visual: AlarmEffectStatus, val audio: AlarmEffectStatus, val detail: String?)

sealed interface AlarmCommand {
    val generation: Long
    data class Begin(override val generation: Long, val settings: AlarmSettingsSnapshot, val nowElapsedMillis: Long,
        val settingsRevision: Long = 0, val mode: SessionMode = SessionMode.ROVER,
        val managedPlayback: Boolean = false) : AlarmCommand
    data class Position(override val generation: Long, val evidence: AlarmPositionEvidence,
        val orderedAfterReceiverFault: Boolean = false) : AlarmCommand
    data class Transfer(override val generation: Long, val direction: TransferDirection,
        val evidence: TransferEvidence, val continuityLost: Boolean = false) : AlarmCommand
    data class CauseRaised(override val generation: Long, val key: AlarmCauseKey, val detail: String,
        val nowElapsedMillis: Long, val newEpisode: Boolean = false, val receiverFault: ReceiverFault? = null) : AlarmCommand
    data class CauseRecovered(override val generation: Long, val key: AlarmCauseKey, val nowElapsedMillis: Long,
        val announceRecovery: Boolean = true, val positionExpected: Boolean = false,
        val streamProofPosition: AlarmPositionEvidence? = null, val streamVerifiedAt: Long? = null,
        val streamProofAfterLossBoundary: Boolean = false) : AlarmCommand
    data class Tick(override val generation: Long, val nowElapsedMillis: Long) : AlarmCommand
    data class ReceiverCueExpired(override val generation: Long, val cue: AlarmCueId, val dueAt: Long,
        val nowElapsedMillis: Long) : AlarmCommand
    data class Acknowledge(override val generation: Long, val episodes: Set<AlarmEpisodeId>, val nowElapsedMillis: Long) : AlarmCommand
    data class SettingsChanged(override val generation: Long, val settings: AlarmSettingsSnapshot, val nowElapsedMillis: Long,
        val settingsRevision: Long = 0) : AlarmCommand
    data class UserStop(override val generation: Long, val nowElapsedMillis: Long) : AlarmCommand
    data class TerminalStop(override val generation: Long, val key: AlarmCauseKey, val detail: String, val nowElapsedMillis: Long) : AlarmCommand
    data class DeliveryChanged(override val generation: Long, val status: AlarmDeliveryStatus, val nowElapsedMillis: Long) : AlarmCommand
    data class CueStarted(val ticket: AlarmCueAttempt, val nowElapsedMillis: Long) : AlarmCommand {
        override val generation get() = ticket.generation
    }
    /** After a lease expires, a cancelled result can only settle the exact already-started wait. */
    data class CueFinished(override val generation: Long, val cue: AlarmCueId, val attempt: Long,
        val played: Boolean, val nowElapsedMillis: Long, val dueAt: Long? = null,
        val repeatOnFailure: Boolean = true, val cancelled: Boolean = false) : AlarmCommand
}
