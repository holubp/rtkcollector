package org.rtkcollector.app.alarms

import android.content.Context
import android.content.Intent
import org.rtkcollector.app.recording.RecordingForegroundService
import java.io.Closeable
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class AlarmBroadcastSnapshot(val generation: Long = -1, val message: String? = null,
    val terminalPending: Boolean = false, val tokens: List<String> = emptyList(), val delivery: String? = null,
    val presentationRevision: Long = 0, val rows: List<AlarmRow> = emptyList(), val audibleEnabled: Boolean = false,
    val retiredTransferIncidents: List<TransferIncident> = emptyList())

/** Snapshot revisions and confirmed Stop share a fence for both live and replay delivery. */
internal class AlarmPresentationStore {
    private data class State(val snapshot: AlarmBroadcastSnapshot = AlarmBroadcastSnapshot(), val retiredThrough: Long = -2)
    private val current = AtomicReference(State())

    fun snapshot(): AlarmBroadcastSnapshot = current.get().snapshot

    fun publish(next: AlarmBroadcastSnapshot): AlarmBroadcastSnapshot? =
        revise(next.generation, allowReplacement = true) { next }

    fun update(generation: Long, transform: (AlarmBroadcastSnapshot) -> AlarmBroadcastSnapshot): AlarmBroadcastSnapshot? =
        revise(generation, allowReplacement = false, transform = transform)

    fun retire(generation: Long) {
        current.updateAndGet {
            if (generation <= it.retiredThrough) it else State(
                if (generation < it.snapshot.generation) it.snapshot else
                    AlarmBroadcastSnapshot(generation = generation).after(it.snapshot),
                retiredThrough = generation,
            )
        }
    }

    /** A final reduced batch may arrive after Stop. Admit only its retirement proofs. */
    fun rememberStoppedRetirements(generation: Long, proofs: List<TransferIncident>): AlarmBroadcastSnapshot? {
        if (proofs.isEmpty()) return null
        while (true) {
            val old = current.get()
            val previous = old.snapshot
            if (previous.generation != generation || old.retiredThrough != generation) return null
            val retired = previous.retiredTransferIncidents.rememberRetirements(proofs.filter { it.generation == generation })
            if (retired == previous.retiredTransferIncidents) return null
            val next = previous.copy(retiredTransferIncidents = retired, presentationRevision = previous.presentationRevision + 1)
            if (current.compareAndSet(old, old.copy(snapshot = next))) return next
        }
    }

    private fun revise(generation: Long, allowReplacement: Boolean,
        transform: (AlarmBroadcastSnapshot) -> AlarmBroadcastSnapshot): AlarmBroadcastSnapshot? {
        while (true) {
            val old = current.get()
            val previous = old.snapshot
            if (generation <= old.retiredThrough || generation < previous.generation ||
                !allowReplacement && generation != previous.generation
            ) return null
            val next = transform(previous).copy(generation = generation).after(previous)
            if (current.compareAndSet(old, old.copy(snapshot = next))) return next
        }
    }

    private fun AlarmBroadcastSnapshot.after(previous: AlarmBroadcastSnapshot): AlarmBroadcastSnapshot {
        val active = rows.mapNotNull { it.exactTransferIncident(generation) }.toSet()
        val retired = previous.rows.mapNotNull { it.exactTransferIncident(previous.generation) }.filterNot { it in active }
        // Policy proofs include alarms cleared inside a batch; the row delta
        // also covers a presentation fence such as confirmed Stop.
        return copy(presentationRevision = previous.presentationRevision + 1,
            retiredTransferIncidents = previous.retiredTransferIncidents.rememberRetirements(
                retired + retiredTransferIncidents.filter { it.generation == generation }))
    }
}

private const val REVISION = "alarmPresentationRevision"
private const val ROW_TOKENS = "alarmRowTokens"
private const val ROW_FLAGS = "alarmRowFlags"
private const val ROW_FAILURE_ATTEMPTS = "alarmRowFailureAttempts"
private const val RETIRED_TRANSFER_INCIDENTS = "alarmRetiredTransferIncidents"
private const val AUDIBLE_ENABLED = "alarmAudibleEnabled"
private const val RECEIVER_DISCONNECTED = 16
private const val RECEIVER_UNDECODABLE = 32

private val ReceiverFault?.rowFlags get() = when (this) {
    ReceiverFault.DISCONNECTED -> RECEIVER_DISCONNECTED
    ReceiverFault.UNDECODABLE -> RECEIVER_UNDECODABLE
    null -> 0
}

fun Intent.putAlarmSnapshot(snapshot: AlarmBroadcastSnapshot): Intent {
    val rows = snapshot.rows.take(32)
    return putExtra(AlarmActions.GENERATION, snapshot.generation)
        .putExtra(REVISION, snapshot.presentationRevision)
        .putExtra(AUDIBLE_ENABLED, snapshot.audibleEnabled)
        .putExtra(RecordingForegroundService.EXTRA_STATE_ALARM_TERMINAL_PENDING, snapshot.terminalPending)
        .putExtra(RecordingForegroundService.EXTRA_STATE_ALARM_DELIVERY, snapshot.delivery)
        .putStringArrayListExtra(ROW_TOKENS, ArrayList(rows.map { it.token }))
        .putExtra(ROW_FAILURE_ATTEMPTS, rows.map { it.exactTransferIncident(snapshot.generation)?.physicalAttempt ?: 0L }
            .toLongArray())
        .putExtra(RETIRED_TRANSFER_INCIDENTS, snapshot.retiredTransferIncidents.takeLast(RETIRED_TRANSFER_LIMIT)
            .flatMap { it.toWire().asIterable() }.toLongArray())
        .putExtra(ROW_FLAGS, rows.map { row -> (if (row.acknowledged) 1 else 0) or
            (if (row.waiting) 2 else 0) or (if (row.terminal) 4 else 0) or (if (row.solutionSaving) 8 else 0) or
            row.receiverFault.takeIf { row.category == AlarmCategory.CONNECTION_LOST }.rowFlags }.toIntArray())
}

fun Intent.readAlarmSnapshot(): AlarmBroadcastSnapshot {
    val tokens = getStringArrayListExtra(ROW_TOKENS).orEmpty().take(32)
    val flags = getIntArrayExtra(ROW_FLAGS) ?: intArrayOf()
    val generation = getLongExtra(AlarmActions.GENERATION, -1)
    val failureAttempts = getLongArrayExtra(ROW_FAILURE_ATTEMPTS)
    val retired = getLongArrayExtra(RETIRED_TRANSFER_INCIDENTS)?.take(RETIRED_TRANSFER_LIMIT * 3)?.chunked(3)
        ?.mapNotNull { TransferIncident.fromWire(it.toLongArray())?.takeIf { incident -> incident.generation <= generation } }
        .orEmpty()
    val rows = tokens.mapIndexedNotNull { index, token ->
        val parts = token.split('|')
        val category = parts.firstOrNull()?.let { name -> AlarmCategory.entries.firstOrNull { it.name == name } }
        if (parts.size != 2 || category == null || parts[1].toLongOrNull()?.let { it > 0 } != true || index >= flags.size) null
        else AlarmRow(token, category, category.title, flags[index] and 1 != 0, flags[index] and 2 != 0, flags[index] and 4 != 0,
            solutionSaving = category == AlarmCategory.RECORDING_INTERRUPTED && flags[index] and 12 == 8,
            failureIncident = failureAttempts?.getOrNull(index)?.takeIf {
                generation >= 0 && flags[index] and 4 == 0 && it > 0
            }?.let { attempt -> category.transferDirection()?.let { TransferIncident(generation, it, attempt) } },
            receiverFault = if (category != AlarmCategory.CONNECTION_LOST) null
                else when (flags[index] and (RECEIVER_DISCONNECTED or RECEIVER_UNDECODABLE)) {
                    RECEIVER_DISCONNECTED -> ReceiverFault.DISCONNECTED
                    RECEIVER_UNDECODABLE -> ReceiverFault.UNDECODABLE
                    else -> null
                })
    }
    return AlarmBroadcastSnapshot(generation = generation,
        message = rows.map { it.detail }.distinct().joinToString("; ").ifBlank { null },
        terminalPending = getBooleanExtra(RecordingForegroundService.EXTRA_STATE_ALARM_TERMINAL_PENDING, false),
        tokens = rows.filterNot { it.acknowledged }.map { it.token },
        delivery = getStringExtra(RecordingForegroundService.EXTRA_STATE_ALARM_DELIVERY),
        presentationRevision = getLongExtra(REVISION, 0), rows = rows,
        audibleEnabled = getBooleanExtra(AUDIBLE_ENABLED, false), retiredTransferIncidents = retired)
}

/** One process-owned, conflated broadcast lane. Producers never call Binder or join it. */
class AlarmStateBroadcaster(private val deliver: (AlarmBroadcastSnapshot) -> Unit) : Closeable {
    private val latest = AtomicReference(AlarmBroadcastSnapshot())
    private val pending = AtomicReference<AlarmBroadcastSnapshot?>(null)
    private val ready = Semaphore(0)
    private val closed = AtomicBoolean(false)
    private val worker = Thread({
        while (!closed.get()) {
            try { ready.acquire() } catch (_: InterruptedException) { break }
            val snapshot = pending.getAndSet(null) ?: continue
            if (snapshot == latest.get()) runCatching { deliver(snapshot) }
        }
    }, "rtkcollector-alarm-broadcast").apply { isDaemon = true }
    init { runCatching { worker.start() }.onFailure { closed.set(true) } }
    fun offer(snapshot: AlarmBroadcastSnapshot) {
        if (closed.get()) return
        while (true) {
            val old = latest.get()
            if (snapshot.generation < old.generation ||
                snapshot.generation == old.generation && snapshot.presentationRevision < old.presentationRevision) return
            if (latest.compareAndSet(old, snapshot)) break
        }
        if (pending.getAndUpdate { if (snapshot == latest.get()) snapshot else it } == null) ready.release()
    }
    override fun close() { closed.set(true); worker.interrupt() }
    companion object {
        private var instance: Pair<Context, AlarmStateBroadcaster>? = null
        @Synchronized fun get(context: Context): AlarmStateBroadcaster {
            val app = context.applicationContext
            instance?.takeIf { it.first === app }?.let { return it.second }
            instance?.second?.close()
            return AlarmStateBroadcaster { snapshot ->
                app.sendBroadcast(Intent(RecordingForegroundService.ACTION_ALARM_STATE).setPackage(app.packageName)
                    .putAlarmSnapshot(snapshot))
            }.also { instance = app to it }
        }
    }
}
