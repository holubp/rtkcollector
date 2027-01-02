package org.rtkcollector.app.alarms

import org.rtkcollector.core.session.SessionMode

/** Pure, single-owner policy. All deadlines use supplied monotonic receipt time. */
class RecordingAlarmPolicy {
    private var generation = -1L
    private var settings = AlarmSettingsSnapshot.defaults()
    private var mode = SessionMode.ROVER
    private var settingsRevision = 0L
    private var stopped = true
    private var terminal = false
    private var now = 0L
    private var lastValid: Long? = null
    private var positionGraceAfterRx: Long? = null
    private var receiverFaultSince: Long? = null
    private var lastValidAfterSameTickFault = false
    private var episodeRevision = 0L
    private val sequences = mutableMapOf<String, Long>()
    private val causes = linkedMapOf<AlarmCauseKey, AlarmEpisode>()
    private val evidence = mutableMapOf<AlarmEpisodeId, AlarmEpisodeEvidence>()
    private val acknowledged = mutableSetOf<AlarmEpisodeId>()
    private var desired = AlarmDesiredState.EMPTY
    private val positionKey = RecordingAlarmEvidence.POSITION
    private var transfers = TransferDirection.entries.associateWith(::NtripAlarmTracker)
    private val transferPaused = mutableSetOf<AlarmCauseKey>()
    private val transferRepeatHeld = mutableSetOf<AlarmCauseKey>()
    private var retiredTransferIncidents = emptyList<TransferIncident>()
    private val cuePolicy = AlarmCuePolicy()
    private var lastCueAttempt = 0L
    private var managedPlayback = false

    fun noteTransferGap(generation: Long, direction: TransferDirection) {
        if (generation == this.generation && !stopped && !terminal) transfers.getValue(direction).noteEvidenceGap()
    }

    fun accept(command: AlarmCommand): AlarmDesiredState {
        if (command is AlarmCommand.Begin) {
            if (command.generation <= generation) return desired
            generation = command.generation
            managedPlayback = command.managedPlayback
            mode = command.mode
            settings = command.settings.effective(mode)
            settingsRevision = command.settingsRevision
            now = command.nowElapsedMillis; stopped = false; terminal = false; lastValid = null
            positionGraceAfterRx = null
            receiverFaultSince = null
            lastValidAfterSameTickFault = false
            causes.clear(); evidence.clear(); acknowledged.clear(); sequences.clear()
            transfers = TransferDirection.entries.associateWith(::NtripAlarmTracker)
            transferPaused.clear()
            transferRepeatHeld.clear()
            retiredTransferIncidents = emptyList()
            cuePolicy.clear()
            lastCueAttempt = 0
            return render()
        }
        if (command.generation != generation || stopped) return desired
        when (command) {
            is AlarmCommand.UserStop -> {
                retireActiveTransfers()
                stopped = true; terminal = false; causes.clear(); evidence.clear(); acknowledged.clear()
                cuePolicy.clear()
            }
            is AlarmCommand.TerminalStop -> {
                now = maxOf(now, command.nowElapsedMillis)
                if (!terminal) {
                    retireActiveTransfers()
                    causes.clear(); evidence.clear(); acknowledged.clear()
                    cuePolicy.clear()
                    terminal = true; raise(command.key, command.detail, true)
                } else causes.keys.firstOrNull()?.let { raise(it, command.detail, true) }
            }
            is AlarmCommand.Position -> if (!terminal) acceptPosition(command.evidence, command.orderedAfterReceiverFault)
            is AlarmCommand.CauseRaised -> if (!terminal &&
                (command.key != RecordingAlarmEvidence.RTKLIB || RecordingAlarmEvidence.SOLUTION_SAVING !in causes)) {
                if (command.key == RecordingAlarmEvidence.SOLUTION_SAVING) {
                    remove(RecordingAlarmEvidence.RTKLIB)
                    cuePolicy.retirement(RecordingAlarmEvidence.RTKLIB)
                }
                val receiverFault = command.receiverFault.takeIf { command.key == RecordingAlarmEvidence.CONNECTION }
                if (command.newEpisode && receiverFault == null) remove(command.key)
                now = maxOf(now, command.nowElapsedMillis)
                if (command.key == RecordingAlarmEvidence.CONNECTION &&
                    (command.key !in causes || command.newEpisode ||
                        receiverFault == ReceiverFault.DISCONNECTED && causes[command.key]?.receiverFault != receiverFault)) {
                    receiverFaultSince = maxOf(receiverFaultSince ?: 0, command.nowElapsedMillis)
                    lastValidAfterSameTickFault = false
                }
                raise(command.key, command.detail, false, receiverFault = receiverFault)
                // This uploader's eligible RTCM is audited from the USB receiver only.
                // A fresh admitted frame, not USB enumeration, ends its prerequisite wait.
                if (command.key == RecordingAlarmEvidence.CONNECTION) {
                    val tracker = transfers.getValue(TransferDirection.UPLOAD)
                    transferChanges(TransferDirection.UPLOAD, tracker.waitForOwnerPrerequisite(command.nowElapsedMillis, settings))
                }
            }
            is AlarmCommand.CauseRecovered -> if (!terminal && command.key != RecordingAlarmEvidence.SOLUTION_SAVING) {
                now = maxOf(now, command.nowElapsedMillis)
                val receiverWasLost = causes.containsKey(command.key) && command.key.category == AlarmCategory.CONNECTION_LOST
                if (receiverWasLost && command.key == RecordingAlarmEvidence.CONNECTION && command.positionExpected) {
                    command.streamProofPosition?.takeIf { it.receivedElapsedMillis <= command.nowElapsedMillis }
                        ?.let { acceptPosition(it, orderedAfterFault = command.streamProofAfterLossBoundary) }
                }
                val wait = command.key == RecordingAlarmEvidence.CONNECTION && command.positionExpected &&
                    !freshPositionAfterReceiverFault()
                remove(command.key, announceRecovery = command.announceRecovery, waitForPosition = wait,
                    positionArmed = lastValid != null,
                    positionExpected = command.key == RecordingAlarmEvidence.CONNECTION && command.positionExpected)
                if (receiverWasLost && !receiverLost() && lastValid != null) {
                    positionGraceAfterRx = command.streamVerifiedAt ?: command.nowElapsedMillis
                }
            }
            is AlarmCommand.Transfer -> if (!terminal) {
                now = maxOf(now, command.evidence.elapsedMs)
                val tracker = transfers.getValue(command.direction)
                val previousSource = tracker.logicalGeneration()
                val changes = tracker.accept(command.evidence, settings, command.continuityLost)
                if (previousSource != tracker.logicalGeneration()) cuePolicy.retirement(command.direction)
                transferChanges(command.direction, changes)
            }
            is AlarmCommand.Tick -> {
                now = maxOf(now, command.nowElapsedMillis)
                if (!terminal) transfers.forEach { (direction, tracker) ->
                    transferChanges(direction, tracker.tick(command.nowElapsedMillis, settings))
                }
            }
            is AlarmCommand.ReceiverCueExpired -> if (!terminal) {
                now = maxOf(now, command.nowElapsedMillis)
                if (!freshPositionAfterReceiverFault()) cuePolicy.expireReceiverCue(command.cue, command.dueAt)
            }
            is AlarmCommand.Acknowledge -> acknowledged.addAll(command.episodes.intersect(causes.values.map { it.id }.toSet()))
            is AlarmCommand.SettingsChanged -> if (command.settingsRevision >= settingsRevision) {
                settings = command.settings.effective(mode); settingsRevision = command.settingsRevision
                cuePolicy.settingsChanged(settings)
            }
            is AlarmCommand.DeliveryChanged -> Unit
            is AlarmCommand.CueStarted -> {
                val ticket = command.ticket
                if (ticket.attempt > lastCueAttempt && desired.cues.any {
                        it.id == ticket.cue && it.dueAt == ticket.dueAt && it.ready
                    }) cuePolicy.started(ticket)
            }
            is AlarmCommand.CueFinished -> {
                val cue = command.cue
                if (command.attempt > lastCueAttempt && (!command.cancelled || cue.receiverWaiting) && desired.cues.any {
                        it.id == cue && (command.dueAt == null || it.dueAt == command.dueAt)
                    }) {
                    val finishedAt = maxOf(now, command.nowElapsedMillis)
                    if (!cue.receiverWaiting || cuePolicy.finishWaiting(command, finishedAt,
                            settings.categories.getValue(AlarmCategory.POSITION_LOST))) {
                        lastCueAttempt = command.attempt
                        now = finishedAt
                        if (!cue.receiverWaiting) cuePolicy.finished(cue, command.played, now,
                            settings.categories.getValue(cue.episode.cause.category), command.repeatOnFailure)
                    }
                }
            }
            is AlarmCommand.Begin -> Unit
        }
        if (!stopped && !terminal && !receiverLost() && lastValid?.let {
                now - maxOf(it, positionGraceAfterRx ?: it) >= settings.positionLossDelayMillis
            } == true) {
            raise(positionKey, "No fresh valid position. Receiver recording may still be continuing.", false)
        }
        return render()
    }

    private fun transferChanges(direction: TransferDirection, changes: List<TransferChange>) {
        for (change in changes) {
            val key = AlarmCauseKey(change.category, "NTRIP ${direction.name}", change.sourceGeneration.toString())
            when (change.kind) {
                TransferChangeKind.RAISE -> {
                    val detail = when (change.reason) {
                        TransferReason.AUTHENTICATION -> "Caster authentication failed."
                        TransferReason.AUTHORIZATION -> "Caster access was denied."
                        TransferReason.TLS_VALIDATION -> "Caster TLS validation failed."
                        TransferReason.NONRETRYABLE_DENIAL -> "Caster rejected the connection."
                        TransferReason.NETWORK_FAILURE -> "Caster connection interrupted."
                        else -> if (direction == TransferDirection.DOWNLOAD) "No corrections received." else "No corrections sent."
                    }
                    raise(key, detail, false, change.failureIncident?.takeIf {
                        it.generation == generation && it.direction == direction && it.physicalAttempt > 0
                    })
                    if (change.waiting) {
                        transferRepeatHeld.add(key)
                        causes[key]?.let { causes[key] = it.copy(waiting = true) }
                    }
                }
                TransferChangeKind.PAUSE -> {
                    transferPaused.add(key)
                    transferRepeatHeld.add(key)
                    causes[key]?.let {
                        cuePolicy.pause(it.id)
                        causes[key] = it.copy(waiting = true)
                    }
                }
                TransferChangeKind.WAIT_CLEARED -> causes[key]?.let { causes[key] = it.copy(waiting = false) }
                TransferChangeKind.RESUME_REPEATS -> {
                    transferPaused.remove(key)
                    transferRepeatHeld.remove(key)
                }
                TransferChangeKind.RECOVER, TransferChangeKind.RETIRE -> {
                    transferPaused.remove(key)
                    transferRepeatHeld.remove(key)
                    remove(key, announceRecovery = change.kind == TransferChangeKind.RECOVER)
                }
            }
        }
    }

    private fun raise(key: AlarmCauseKey, detail: String, fatal: Boolean, failureIncident: TransferIncident? = null,
        receiverFault: ReceiverFault? = null) {
        val previous = causes[key]
        if (previous == null && causes.size >= 32) return
        val episode = previous?.copy(detail = detail.take(240), receiverFault = receiverFault ?: previous.receiverFault)
            ?: AlarmEpisode(AlarmEpisodeId(generation, key, ++episodeRevision), detail.take(240), fatal,
                failureIncident = failureIncident, receiverFault = receiverFault)
        causes[key] = episode
        if (previous == null) cuePolicy.raise(episode.id, settings.categories.getValue(key.category), now)
        val first = evidence[episode.id]?.firstElapsedMillis ?: now
        evidence[episode.id] = AlarmEpisodeEvidence(first, now, detail.take(240))
    }
    fun evidence(id: AlarmEpisodeId): AlarmEpisodeEvidence? = evidence[id]

    private fun retireActiveTransfers() {
        retiredTransferIncidents = retiredTransferIncidents.rememberRetirements(
            causes.values.mapNotNull { it.failureIncident })
    }

    private fun remove(key: AlarmCauseKey, announceRecovery: Boolean = false, waitForPosition: Boolean = false,
        positionArmed: Boolean = false, positionExpected: Boolean = false) {
        causes.remove(key)?.let {
            // Record removal here: a batch may create and remove an episode
            // without publishing an intermediate desired state.
            it.failureIncident?.let { proof ->
                retiredTransferIncidents = retiredTransferIncidents.rememberRetirements(listOf(proof))
            }
            val wasAcknowledged = acknowledged.remove(it.id)
            evidence.remove(it.id)
            cuePolicy.remove(it.id, settings.categories.getValue(key.category), now, wasAcknowledged, announceRecovery,
                waitForPosition, positionArmed, positionExpected)
        }
    }
    private fun acceptPosition(e: AlarmPositionEvidence, orderedAfterFault: Boolean = false) {
        if (e.sequence <= (sequences[e.sourceId] ?: -1L) || e.receivedElapsedMillis < (lastValid ?: 0)) return
        if (sequences.size < 16 || sequences.containsKey(e.sourceId)) sequences[e.sourceId] = e.sequence
        now = maxOf(now, e.receivedElapsedMillis)
        val fault = receiverFaultSince
        val sameTickProof = orderedAfterFault && e.receivedElapsedMillis == fault
        if (!e.valid || now - e.receivedElapsedMillis >= settings.positionLossDelayMillis ||
            fault != null && e.receivedElapsedMillis <= fault && !sameTickProof) return
        lastValid = e.receivedElapsedMillis
        lastValidAfterSameTickFault = sameTickProof
        val position = causes[positionKey]?.id
        val closedWait = !receiverLost() && freshPositionAfterReceiverFault() &&
            cuePolicy.positionReturned(position, position != null && position in acknowledged, now,
                settings.categories.getValue(AlarmCategory.POSITION_LOST))
        remove(positionKey, announceRecovery = !closedWait)
    }

    private fun freshPositionAfterReceiverFault() = lastValid?.let {
        (lastValidAfterSameTickFault || it > (receiverFaultSince ?: Long.MAX_VALUE)) &&
            now - it < settings.positionLossDelayMillis
    } == true

    private fun receiverLost(): Boolean = causes.keys.any { it.category == AlarmCategory.CONNECTION_LOST }
    private fun render(): AlarmDesiredState {
        val receiverValidity = cuePolicy.receiverOrdinaryCue()?.let { (cue, dueAt) ->
            lastValid?.let { valid ->
                val delay = settings.positionLossDelayMillis
                ReceiverCueValidity(cue, dueAt, if (valid > Long.MAX_VALUE - delay) Long.MAX_VALUE else valid + delay)
            }
        }
        val operational = causes.values.filterNot { it.terminal && it.id in acknowledged }
            .map { it.copy(acknowledged = it.id in acknowledged) }
            .sortedByDescending { it.id.cause.category.priority }
        val eligible = if (receiverLost()) operational.filterNot { it.id.cause.category == AlarmCategory.POSITION_LOST } else operational
        val audio = eligible.takeUnless { managedPlayback }?.firstOrNull {
            it.id !in acknowledged && it.id.cause !in transferPaused && settings.categories.getValue(it.id.cause.category).acoustic
        }
        val next = AlarmDesiredState(generation, desired.revision,
            eligible.filter {
                settings.categories.getValue(it.id.cause.category).visual &&
                    !(it.id.cause.category == AlarmCategory.CONNECTION_LOST && it.id in acknowledged)
            },
            audio?.let { AlarmAudioSelection(it.id, settings.categories.getValue(it.id.cause.category).sound) },
            terminal && causes.values.any { it.id !in acknowledged }, activeEpisodes = operational,
            settingsRevision = settingsRevision,
            cues = cuePolicy.cues(eligible, settings, transferPaused, transferRepeatHeld, terminal),
            audibleEnabled = !stopped && settings.categories.values.any { it.acoustic || it.speech },
            managedPlayback = managedPlayback, retiredTransferIncidents = retiredTransferIncidents,
            receiverCueValidity = receiverValidity)
        if (next != desired) {
            desired = next.copy(revision = if (next.sameEffectsStateAs(desired)) desired.revision else desired.revision + 1)
        }
        return desired
    }
}
