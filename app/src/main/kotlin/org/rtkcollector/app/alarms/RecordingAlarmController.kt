package org.rtkcollector.app.alarms

import java.io.Closeable
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Bounded advisory mailbox. Capture producers never call effects or wait for this owner. */
class RecordingAlarmController(private val clock: () -> Long, private val onChange: (AlarmDesiredState) -> Unit,
    private val onInvalidate: (Long) -> Unit = {}, private val onTick: (Long) -> Unit = {}) : Closeable {
    private data class Entry(val command: AlarmCommand, val sequence: Long)
    private data class Mailbox(val generation: Long = -1, val commands: Map<String, Entry> = emptyMap(),
        val sequence: Long = 0, val terminalPendingUntil: Long? = null, val terminalReduced: Boolean = false)
    private val mailbox = AtomicReference(Mailbox())
    private val stopped = AtomicLong(-1)
    private val closed = AtomicBoolean(false)
    private val ready = Semaphore(0)
    private val policy = RecordingAlarmPolicy()
    @Volatile private var latest = AlarmDesiredState.EMPTY
    private val worker = Thread({
        while (!closed.get()) {
            try { ready.tryAcquire(250, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { break }
            val batch = mailbox.getAndUpdate { it.copy(commands = emptyMap()) }
            if (batch.generation < 0 || mailbox.get().generation != batch.generation) continue
            val commands = batch.commands.values.distinct().sortedWith(compareBy<Entry>(
                { if (it.command is AlarmCommand.Begin) 0 else 1 }, { elapsed(it.command) }, { it.sequence })).map { it.command }
            var result = latest
            commands.forEach { result = policy.accept(it) }
            result = policy.accept(if (stopped.get() == batch.generation)
                AlarmCommand.UserStop(batch.generation, clock()) else AlarmCommand.Tick(batch.generation, clock()))
            if (result != latest) { latest = result; runCatching { onChange(result) } }
            if (!batch.terminalReduced && commands.any { it is AlarmCommand.TerminalStop }) mailbox.updateAndGet {
                if (it.generation == batch.generation) it.copy(terminalReduced = true) else it
            }
            runCatching { onTick(clock()) }
        }
    }, "rtkcollector-alarm-policy").apply { isDaemon = true }
    init { runCatching { worker.start() }.onFailure { closed.set(true) } }

    fun post(command: AlarmCommand): Boolean {
        if (closed.get()) return false
        if (command is AlarmCommand.UserStop) { userStop(command.generation); return true }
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
                    else -> command.javaClass.simpleName
                }
                val control = command is AlarmCommand.SettingsChanged || command is AlarmCommand.Acknowledge ||
                    command is AlarmCommand.TerminalStop
                if (old.commands.size >= 128 && key !in old.commands && !control) old else {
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
        mailbox.get().generation == state.generation && stopped.get() != state.generation && latest == state
    override fun close() { closed.set(true); worker.interrupt() }

    private fun elapsed(command: AlarmCommand): Long = when (command) {
        is AlarmCommand.Begin -> command.nowElapsedMillis
        is AlarmCommand.Position -> command.evidence.receivedElapsedMillis
        is AlarmCommand.CauseRaised -> command.nowElapsedMillis
        is AlarmCommand.CauseRecovered -> command.nowElapsedMillis
        is AlarmCommand.Tick -> command.nowElapsedMillis
        is AlarmCommand.Acknowledge -> command.nowElapsedMillis
        is AlarmCommand.SettingsChanged -> command.nowElapsedMillis
        is AlarmCommand.UserStop -> command.nowElapsedMillis
        is AlarmCommand.TerminalStop -> command.nowElapsedMillis
        is AlarmCommand.DeliveryChanged -> command.nowElapsedMillis
    }
}
