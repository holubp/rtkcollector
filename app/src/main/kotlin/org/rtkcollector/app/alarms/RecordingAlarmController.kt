package org.rtkcollector.app.alarms

import java.io.Closeable
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Bounded advisory mailbox. Capture producers never call effects or wait for this owner. */
class RecordingAlarmController(private val clock: () -> Long, private val onChange: (AlarmDesiredState) -> Unit,
    private val onInvalidate: (Long) -> Unit = {}, private val onTick: (Long) -> Unit = {},
    private val onStoppedTransferRetirements: (Long, List<TransferIncident>) -> Unit = { _, _ -> },
    private val onAlarmReduced: (AlarmCommand, AlarmDesiredState, AlarmDesiredState) -> Unit = { _, _, _ -> },
) : Closeable {
    private data class Entry(val command: AlarmCommand, val sequence: Long)
    private data class Mailbox(val generation: Long = -1, val commands: Map<String, Entry> = emptyMap(),
        val sequence: Long = 0, val terminalPendingUntil: Long? = null, val terminalReduced: Boolean = false,
        val transfers: Map<TransferDirection, List<Entry>> = emptyMap(),
        val transferGaps: Set<TransferDirection> = emptySet())
    private val mailbox = AtomicReference(Mailbox())
    private val stopped = AtomicLong(-1)
    private val closed = AtomicBoolean(false)
    private val ready = Semaphore(0)
    private val policy = RecordingAlarmPolicy()
    @Volatile private var latest = AlarmDesiredState.EMPTY
    @Volatile internal var beforeDesiredPublication: ((AlarmDesiredState) -> Unit)? = null
    private val worker = Thread({
        while (!closed.get()) {
            try { ready.tryAcquire(250, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { break }
            // Sample before draining: no tick may overtake evidence already queued at this cutoff.
            val cutoff = clock()
            val batch = mailbox.getAndUpdate { it.copy(commands = emptyMap(), transfers = emptyMap(), transferGaps = emptySet()) }
            if (batch.generation < 0 || mailbox.get().generation != batch.generation) continue
            val transferEntries = batch.transfers.flatMap { (direction, entries) ->
                if (direction in batch.transferGaps) entries.map {
                    it.copy(command = (it.command as AlarmCommand.Transfer).copy(continuityLost = true))
                } else entries
            }
            val commands = (batch.commands.values + transferEntries).distinct().sortedWith(compareBy<Entry>(
                { if (it.command is AlarmCommand.Begin) 0 else 1 }, { elapsed(it.command) }, { it.sequence })).map { it.command }
            var result = latest
            fun reduce(command: AlarmCommand) {
                val before = result
                result = policy.accept(command)
                if (before !== result) runCatching { onAlarmReduced(command, before, result) }
            }
            fun applyGaps() = batch.transferGaps.forEach { policy.noteTransferGap(batch.generation, it) }
            applyGaps()
            commands.forEach {
                reduce(it)
                if (it is AlarmCommand.Begin) applyGaps()
            }
            reduce(if (stopped.get() == batch.generation)
                AlarmCommand.UserStop(batch.generation, cutoff) else AlarmCommand.Tick(batch.generation, cutoff))
            val previous = latest
            if (result != previous) {
                val effectsChanged = !result.sameEffectsStateAs(previous)
                if (effectsChanged) beforeDesiredPublication?.invoke(result)
                latest = result
                // Close prevents the next batch; this completed reduction can
                // still hand off metadata without reviving the live callback.
                if (effectsChanged && stopped.get() == result.generation) {
                    val proofs = result.transferIncidentsEndedByStop()
                    if (proofs.isNotEmpty()) runCatching { onStoppedTransferRetirements(result.generation, proofs) }
                }
                if (effectsChanged && !closed.get()) runCatching { onChange(result) }
            }
            if (!batch.terminalReduced && commands.any { it is AlarmCommand.TerminalStop }) mailbox.updateAndGet {
                if (it.generation == batch.generation) it.copy(terminalReduced = true) else it
            }
            if (!closed.get()) runCatching { onTick(cutoff) }
        }
    }, "rtkcollector-alarm-policy").apply { isDaemon = true }
    init { runCatching { worker.start() }.onFailure { closed.set(true) } }

    fun post(command: AlarmCommand): Boolean {
        if (closed.get()) return false
        if (command is AlarmCommand.UserStop) { userStop(command.generation); return true }
        if (command is AlarmCommand.Transfer) return postTransfers(command.generation, command.direction, listOf(command.evidence))
        var accepted = false
        mailbox.updateAndGet { old ->
            accepted = false
            if (command is AlarmCommand.Begin) {
                if (command.generation <= old.generation) old else {
                    accepted = true; Mailbox(command.generation, mapOf("begin" to Entry(command, 0)))
                }
            } else if (command.generation != old.generation || stopped.get() == command.generation) old
            else {
                val key = when (command) {
                    is AlarmCommand.Position -> "position:${command.evidence.sourceId.take(80)}"
                    // A follow-up read error must not conflate away an explicit detach boundary.
                    is AlarmCommand.CauseRaised -> "cause:${command.key}:${command.newEpisode}"
                    is AlarmCommand.CauseRecovered -> "recovery:${command.key}"
                    is AlarmCommand.Acknowledge -> "ack"
                    is AlarmCommand.CueStarted -> "cue:start:${command.ticket.attempt}"
                    is AlarmCommand.CueFinished -> "cue:${command.attempt}"
                    else -> command.javaClass.simpleName
                }
                val control = command is AlarmCommand.SettingsChanged || command is AlarmCommand.Acknowledge ||
                    command is AlarmCommand.TerminalStop || command is AlarmCommand.CueFinished || command is AlarmCommand.CueStarted ||
                    command is AlarmCommand.ReceiverCueExpired
                if (old.commands.size >= 128 && key !in old.commands && !control ||
                    (command is AlarmCommand.CueFinished || command is AlarmCommand.CueStarted) && key !in old.commands &&
                    old.commands.keys.count { it.startsWith("cue:") } >= 128) old else {
                    accepted = true
                    val reduced = if (command is AlarmCommand.Acknowledge) {
                        val previous = old.commands[key]?.command as? AlarmCommand.Acknowledge
                        val currentIds = latest.activeEpisodes.mapTo(hashSetOf()) { it.id }
                        val valid = (previous?.episodes.orEmpty().asSequence() + command.episodes.asSequence())
                            .filter { it in currentIds }.toSet()
                        // All accepted IDs have already been published. Reduce them ahead of
                        // later recovery/replacement evidence without targeting any new episode.
                        command.copy(episodes = valid, nowElapsedMillis =
                            minOf(previous?.nowElapsedMillis ?: command.nowElapsedMillis, command.nowElapsedMillis))
                    } else command
                    val entry = Entry(reduced, old.sequence + 1)
                    val next = old.commands + (key to entry)
                    old.copy(sequence = entry.sequence,
                        terminalPendingUntil = if (command is AlarmCommand.TerminalStop)
                            old.terminalPendingUntil ?: command.nowElapsedMillis + 30_000 else old.terminalPendingUntil,
                        commands = if (command is AlarmCommand.Position && command.evidence.valid)
                            next + ("valid:${command.evidence.sourceId.take(80)}" to entry) else next)
                }
            }
        }
        if (accepted && ready.availablePermits() == 0) ready.release()
        return accepted
    }

    fun postTransfers(generation: Long, direction: TransferDirection, events: List<TransferEvidence>): Boolean {
        require(events.size <= 4)
        if (events.isEmpty() || closed.get()) return false
        var accepted = false
        mailbox.updateAndGet { old ->
            accepted = old.generation == generation && stopped.get() != generation
            if (!accepted) return@updateAndGet old
            val added = events.mapIndexed { index, event ->
                Entry(AlarmCommand.Transfer(generation, direction, event), old.sequence + index + 1)
            }
            val pending = old.transfers[direction].orEmpty() + added
            val overflow = pending.size > TRANSFER_CAPACITY
            old.copy(
                sequence = old.sequence + added.size,
                transfers = old.transfers + (direction to if (overflow) compactTransfers(pending) else pending),
                transferGaps = if (overflow) old.transferGaps + direction else old.transferGaps,
            )
        }
        if (accepted && ready.availablePermits() == 0) ready.release()
        return accepted
    }

    private fun Entry.transfer(): TransferEvidence = (command as AlarmCommand.Transfer).evidence

    private fun compactTransfers(pending: List<Entry>): List<Entry> {
        val source = pending.maxOf { it.transfer().sourceGeneration }
        val sameRoute = pending.filter { it.transfer().sourceGeneration == source }
        val payload = sameRoute.filter { it.transfer().kind == TransferEvidenceKind.PAYLOAD }
        val edges = listOfNotNull(payload.firstOrNull(), payload.lastOrNull()).distinct()
        val control = sameRoute.filter { it.transfer().kind != TransferEvidenceKind.PAYLOAD }
        if (control.size + edges.size <= TRANSFER_CAPACITY) return (control + edges).sortedBy { it.sequence }
        // Keep the new owner, the latest explicit prerequisite boundaries, and a
        // stamped failure even if an observer is stalled through many retries.
        val anchors = listOfNotNull(
            control.firstOrNull { it.transfer().kind == TransferEvidenceKind.ENABLE },
            control.lastOrNull { it.transfer().kind == TransferEvidenceKind.WAIT },
            control.lastOrNull { it.transfer().kind == TransferEvidenceKind.ELIGIBLE },
            control.firstOrNull { it.transfer().kind == TransferEvidenceKind.REJECTION },
            control.firstOrNull { it.transfer().kind == TransferEvidenceKind.DISCONNECT },
        ) + edges
        val ownerAttempts = anchors.mapNotNull { anchor ->
            control.firstOrNull { it.transfer().kind == TransferEvidenceKind.RETRY &&
                it.transfer().attempt == anchor.transfer().attempt }
        }
        val kept = (anchors + ownerAttempts + control.takeLast(TRANSFER_CAPACITY - 14)).distinct()
        return kept.sortedBy { it.sequence }
    }
    fun userStop(generation: Long) {
        if (mailbox.get().generation != generation) return
        stopped.set(generation)
        runCatching { onInvalidate(generation) }
        if (ready.availablePermits() == 0) ready.release()
    }
    fun snapshot(): AlarmDesiredState = latest
    fun acceptsGeneration(generation: Long): Boolean = !closed.get() &&
        mailbox.get().generation == generation && stopped.get() != generation
    // Keep the original deadline after policy reduction: settings and main dispatch may still be pending.
    fun hasPendingTerminal(generation: Long, now: Long): Boolean = mailbox.get().let {
        !closed.get() && it.generation == generation && stopped.get() != generation &&
            (!it.terminalReduced || latest.terminalAlertPending) &&
            it.terminalPendingUntil?.let { deadline -> now < deadline } == true
    }
    fun isCurrent(state: AlarmDesiredState): Boolean = !closed.get() &&
        mailbox.get().generation == state.generation && stopped.get() != state.generation && latest.sameEffectsStateAs(state)
    override fun close() { closed.set(true); worker.interrupt() }

    private fun elapsed(command: AlarmCommand): Long = when (command) {
        is AlarmCommand.Begin -> command.nowElapsedMillis
        is AlarmCommand.Position -> command.evidence.receivedElapsedMillis
        is AlarmCommand.Transfer -> command.evidence.elapsedMs
        is AlarmCommand.CauseRaised -> command.nowElapsedMillis
        is AlarmCommand.CauseRecovered -> command.nowElapsedMillis
        is AlarmCommand.Tick -> command.nowElapsedMillis
        is AlarmCommand.ReceiverCueExpired -> command.nowElapsedMillis
        is AlarmCommand.Acknowledge -> command.nowElapsedMillis
        is AlarmCommand.SettingsChanged -> command.nowElapsedMillis
        is AlarmCommand.UserStop -> command.nowElapsedMillis
        is AlarmCommand.TerminalStop -> command.nowElapsedMillis
        is AlarmCommand.DeliveryChanged -> command.nowElapsedMillis
        is AlarmCommand.CueStarted -> command.nowElapsedMillis
        is AlarmCommand.CueFinished -> command.nowElapsedMillis
    }

    private companion object {
        const val TRANSFER_CAPACITY = 128
    }
}
