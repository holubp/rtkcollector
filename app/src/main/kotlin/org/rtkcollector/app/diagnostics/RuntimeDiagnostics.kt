package org.rtkcollector.app.diagnostics

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class RuntimeDiagnostics(
    private val store: DiagnosticsStore,
    private val directWrites: Boolean = false,
    private val level: (() -> DiagnosticLevel)? = null,
    private val submit: ((Boolean, Runnable) -> Unit)? = null,
    private val enabled: () -> Boolean,
) {
    private val submitWork: (Boolean, Runnable) -> Unit = ::dispatch

    val isEnabled: Boolean
        get() = true // Minimal errors remain enabled independently of optional detail.

    internal fun report(event: OperatorDiagnostic, minimumLevel: DiagnosticLevel = DiagnosticLevel.MINIMAL): Boolean {
        val selected = level?.invoke() ?: if (enabled()) DiagnosticLevel.VERBOSE else DiagnosticLevel.MINIMAL
        if (!selected.includes(minimumLevel)) return false
        val work = if (minimumLevel == DiagnosticLevel.MINIMAL) store.diagnosticWork else store.optionalDiagnosticWork
        return work.offer(event, store, submitWork)
    }

    /** Non-waiting signal for an owner that cannot wait for the journal. */
    internal fun requestRepeatFlush() {
        store.diagnosticWork.requestFlush(store, submitWork)
        store.optionalDiagnosticWork.requestFlush(store, submitWork)
    }

    /**
     * Worker only. Both FIFO journal lanes acknowledge prior work. Task 07
     * owns copying the files and reading their counters under one store lock.
     */
    internal fun flushForSnapshot(timeoutMillis: Long = 2_000): Boolean {
        store.observeJournal?.waitingForSnapshot()
        val work = store.diagnosticWork
        if (!work.snapshotPending.compareAndSet(false, true)) return false
        val before = store.writeFailureCount()
        val done = CountDownLatch(1)
        val remaining = AtomicInteger(2)
        fun acknowledge() {
            if (remaining.decrementAndGet() == 0) {
                work.snapshotPending.set(false)
                done.countDown()
            }
        }
        for (essential in listOf(true, false)) {
            runCatching {
                dispatch(essential, Runnable {
                    try {
                        (if (essential) work else store.optionalDiagnosticWork).flushNow(store)
                    } finally {
                        acknowledge()
                    }
                })
            }.onFailure { store.noteWriteFailure(); acknowledge() }
        }
        return try {
            done.await(timeoutMillis, TimeUnit.MILLISECONDS) && before == store.writeFailureCount()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    fun record(record: RuntimeDiagnosticRecord, minimumLevel: DiagnosticLevel =
        when (record.severity) { "DEBUG" -> DiagnosticLevel.DEBUG; "INFO" -> DiagnosticLevel.VERBOSE; else -> DiagnosticLevel.MINIMAL }) {
        val selected = level?.invoke() ?: if (enabled()) DiagnosticLevel.VERBOSE else DiagnosticLevel.MINIMAL
        if (!selected.includes(minimumLevel)) return
        val essential = minimumLevel == DiagnosticLevel.MINIMAL
        val generation = store.generation()
        val write = {
            if (essential) store.appendEssential(record, generation) else store.appendRuntime(true, record, generation)
        }
        if (directWrites) {
            runCatching(write).onFailure { store.noteWriteFailure() }
            return
        }
        enqueue(essential, write)
    }

    private fun enqueue(essential: Boolean, write: () -> Unit) {
        val count = if (essential) essentialPending else pendingWrites
        if (count.incrementAndGet() > MAX_PENDING_WRITES) {
            count.decrementAndGet()
            store.noteDropped()
            return
        }
        val task = Runnable {
            try {
                runCatching(write).onFailure { store.noteWriteFailure() }
            } finally {
                count.decrementAndGet()
            }
        }
        runCatching { dispatch(essential, task) }
            .onFailure { count.decrementAndGet(); store.noteWriteFailure() }
    }

    // Injected submitters follow the production FIFO, asynchronous lane contract.
    private fun dispatch(essential: Boolean, task: Runnable) {
        if (submit != null) submit.invoke(essential, task)
        else (if (essential) essentialExecutor else executor).execute(task)
    }

    private companion object {
        const val MAX_PENDING_WRITES = 16
        val pendingWrites = AtomicInteger(0)
        val essentialPending = AtomicInteger(0)
        val essentialExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "rtkcollector-essential-journal").apply { isDaemon = true }
        }
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "rtkcollector-diagnostics").apply { isDaemon = true }
        }
    }
}

/** Per-store typed admission; legacy essential and optional reservations stay independent. */
internal class RuntimeDiagnosticWork(private val essential: Boolean = true) {
    val snapshotPending = AtomicBoolean()
    private val lock = Any()
    private val repeats = DiagnosticRepeats()
    private var pumpPending = false
    private var flushSignalPending = false
    private var timer: ScheduledFuture<*>? = null
    private var timerDue: Long? = null
    private var timerRevision = 0L
    private var generation = -1L

    // Called only under the admission lock; a reserved pump may serve the new generation.
    private fun retireOldState(store: DiagnosticsStore) {
        val current = store.generation()
        if (generation != current) {
            repeats.discard()
            cancelTimer()
            generation = current
        }
    }

    fun offer(event: OperatorDiagnostic, store: DiagnosticsStore, submit: (Boolean, Runnable) -> Unit): Boolean {
        val admittedGeneration = store.generation()
        val launch = synchronized(lock) {
            retireOldState(store)
            if (admittedGeneration != generation) return false
            if (!repeats.offer(event, monotonicMs())) {
                store.noteDropped()
                return false
            }
            store.observeJournal?.let { observer ->
                val (occupancy, capacity) = repeats.pendingFirsts()
                observer.admitted(occupancy, capacity)
            }
            reservePump(repeats.hasReady())
        }
        return !launch || submitPump(store, submit)
    }

    fun requestFlush(store: DiagnosticsStore, submit: (Boolean, Runnable) -> Unit) {
        synchronized(lock) {
            retireOldState(store)
            if (flushSignalPending || (!repeats.hasReady() && repeats.nextDueMs() == null)) return
            flushSignalPending = true
        }
        runCatching {
            submit(essential, Runnable {
                val (batches, capturedGeneration) = synchronized(lock) {
                    retireOldState(store)
                    flushSignalPending = false
                    repeats.drain(monotonicMs(), force = true) to generation
                }
                write(batches, store, capturedGeneration)
            })
        }.onFailure {
            synchronized(lock) { flushSignalPending = false }
            store.noteWriteFailure()
        }
    }

    // Called on the essential lane. I/O is never under the admission lock.
    fun flushNow(store: DiagnosticsStore) {
        val (batches, capturedGeneration) = synchronized(lock) {
            retireOldState(store)
            repeats.drain(monotonicMs(), force = true) to generation
        }
        write(batches, store, capturedGeneration)
    }

    private fun reservePump(needed: Boolean): Boolean {
        if (!needed || pumpPending) return false
        pumpPending = true
        return true
    }

    private fun submitPump(store: DiagnosticsStore, submit: (Boolean, Runnable) -> Unit): Boolean =
        runCatching { submit(essential, Runnable { pump(store, submit) }) }.onFailure {
            synchronized(lock) {
                store.noteWriteFailures(maxOf(1L, repeats.discard()))
                pumpPending = false
                cancelTimer()
            }
        }.isSuccess

    private fun pump(store: DiagnosticsStore, submit: (Boolean, Runnable) -> Unit) {
        val (batches, capturedGeneration) = synchronized(lock) {
            retireOldState(store)
            repeats.drain(monotonicMs(), force = false) to generation
        }
        write(batches, store, capturedGeneration)
        val launch = synchronized(lock) {
            retireOldState(store)
            pumpPending = false
            reservePump(repeats.hasReady()).also { reserved ->
                if (!reserved) armTimer(store, submit)
            }
        }
        if (launch) submitPump(store, submit)
    }

    private fun write(batches: List<DiagnosticBatch>, store: DiagnosticsStore, generation: Long) {
        batches.forEach { batch ->
            val stored = runCatching { store.appendDiagnosticBatch(batch, essential, generation) }
                .onFailure { store.noteWriteFailures(maxOf(1L, batch.additional)) }
                .getOrDefault(false)
            store.observeJournal?.written(batch, stored)
        }
    }

    // One deadline per active store. Timer threads only ask the journal lane to run.
    private fun armTimer(store: DiagnosticsStore, submit: (Boolean, Runnable) -> Unit) {
        val due = repeats.nextDueMs()
        if (timerDue == due) return
        cancelTimer()
        if (due == null) return
        timerDue = due
        val revision = timerRevision
        timer = deadlines.schedule(Runnable {
            val launch = synchronized(lock) {
                retireOldState(store)
                if (revision != timerRevision) return@Runnable
                timer = null
                timerDue = null
                reservePump(true)
            }
            if (launch) submitPump(store, submit)
        }, (due - monotonicMs()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
    }

    private fun cancelTimer() {
        timerRevision++
        timer?.cancel(false)
        timer = null
        timerDue = null
    }

    private companion object {
        fun monotonicMs(): Long = System.nanoTime() / 1_000_000L
        val deadlines = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "rtkcollector-diagnostic-deadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
