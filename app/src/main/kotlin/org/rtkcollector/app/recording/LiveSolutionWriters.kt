package org.rtkcollector.app.recording

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.session.SessionWriterCloseReport
import org.rtkcollector.core.session.SessionWriterIssue
import org.rtkcollector.core.session.SessionWriterIssueCategory
import org.rtkcollector.core.session.SessionWriterIssueSeverity
import org.rtkcollector.core.session.independentlyOwnedBinaryFiles

internal interface SolutionOwnerScheduler : AutoCloseable {
    /** Enqueue only: never invoke the callback on the scheduling thread. */
    fun schedule(delayMillis: Long, run: () -> Unit): AutoCloseable
}

internal data class SolutionCloseState(
    val pending: Set<SessionArtifactFile>,
    val report: SessionWriterCloseReport,
)

internal data class SolutionWriterHealth(
    val usable: Boolean,
    val accepted: Long,
    val written: Long,
    val dropped: Long,
)

internal class LiveSolutionWriters(
    files: Set<SessionArtifactFile>,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    schedulerFor: (SessionArtifactFile) -> SolutionOwnerScheduler = ::executorFor,
    private val append: (SessionArtifactFile, String) -> Unit,
    private val flush: (SessionArtifactFile) -> Unit,
    private val close: (SessionArtifactFile) -> SessionWriterCloseReport,
    private val onAllClosed: () -> Unit = {},
    private val prepare: ((SessionArtifactFile) -> Unit)? = null,
    private val appendBytes: ((SessionArtifactFile, ByteArray) -> Unit)? = null,
) {
    private val remainingOwners = AtomicInteger(files.size)
    private val owners = files.associateWith { Owner(it, schedulerFor(it)) }

    init {
        if (files.isEmpty()) onAllClosed()
    }

    fun offer(file: SessionArtifactFile, line: String): Boolean = owners[file]?.offer(line) == true
    fun offerBytes(file: SessionArtifactFile, bytes: ByteArray, afterAppend: ((ByteArray) -> Unit)? = null): Boolean =
        file in independentlyOwnedBinaryFiles && owners[file]?.offer(bytes, afterAppend) == true

    fun start() { owners.values.forEach(Owner::start) }
    fun health(): Map<SessionArtifactFile, SolutionWriterHealth> = owners.mapValues { it.value.health() }

    fun beginFinish() {
        owners.values.forEach(Owner::seal)
    }

    fun awaitFinish(timeoutMillis: Long): SolutionCloseState {
        require(timeoutMillis >= 0)
        val started = System.nanoTime()
        val budgetNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        for (owner in owners.values) {
            val remaining = (budgetNanos - (System.nanoTime() - started)).coerceAtLeast(0)
            if (remaining == 0L) break
            try {
                owner.closed.await(remaining, TimeUnit.NANOSECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        return SolutionCloseState(
            owners.filterValues { it.closed.count != 0L }.keys.toSet(),
            SessionWriterCloseReport(owners.values.flatMap { it.issues() }),
        )
    }

    private data class Record(val size: Int, val write: () -> Unit)

    private inner class Owner(val file: SessionArtifactFile, val scheduler: SolutionOwnerScheduler) {
        val closed = CountDownLatch(1)
        private val monitor = Any()
        private val queue = ArrayDeque<Record>()
        private val failures = mutableListOf<SessionWriterIssue>()
        private var pendingBytes = 0
        private var accepted = 0L
        private var written = 0L
        private var dropped = 0L
        private var sealed = false
        private var closing = false
        private var busy = false
        private var prepared = false
        private var serial = 0L
        private var scheduled: AutoCloseable? = null
        private var wakeAt: Long? = null
        private var wakeImmediate = false
        // Only the file owner thread changes the dirty state.
        private var dirtyBytes = 0
        private var deadline = 0L

        fun health(): SolutionWriterHealth = synchronized(monitor) {
            SolutionWriterHealth(failures.isEmpty() && !closing, accepted, written, dropped)
        }

        fun issues(): List<SessionWriterIssue> = synchronized(monitor) { failures.toList() }

        fun offer(line: String): Boolean {
            if (line.length >= MAX_BYTES && (line.length > MAX_BYTES || !line.endsWith('\n'))) {
                synchronized(monitor) { dropped++ }
                return false
            }
            val record = if (line.endsWith('\n')) line else line + "\n"
            val charset = if (file.fileName.endsWith(".jsonl")) Charsets.UTF_8 else Charsets.US_ASCII
            val bytes = record.toByteArray(charset).size
            return enqueue(bytes) { Record(bytes) { append(file, record) } }
        }

        fun offer(bytes: ByteArray, afterAppend: ((ByteArray) -> Unit)?): Boolean = enqueue(bytes.size) {
            val copy = bytes.copyOf()
            Record(copy.size) {
                checkNotNull(appendBytes)(file, copy)
                afterAppend?.invoke(copy)
            }
        }

        private fun enqueue(size: Int, record: () -> Record): Boolean = synchronized(monitor) {
            if (sealed || size <= 0 || size > MAX_BYTES - pendingBytes || queue.size >= MAX_LINES) {
                dropped++
                return@synchronized false
            }
            queue.addLast(record())
            pendingBytes += size
            accepted++
            if (!wakeLocked(nowMs())) {
                accepted--
                return@synchronized false
            }
            true
        }

        fun start() = synchronized(monitor) { if (!sealed) wakeLocked(nowMs()); Unit }

        fun seal() = synchronized(monitor) {
            sealed = true
            wakeLocked(nowMs())
            Unit
        }

        private fun wakeLocked(at: Long): Boolean {
            val now = nowMs()
            val immediate = at <= now
            // An elapsed deadline can pass while the scheduler's delayed wake is still pending.
            if (closing || busy || wakeAt?.let { it <= at && (!immediate || wakeImmediate) } == true) return true
            val token = ++serial
            runCatching { scheduled?.close() }
            wakeAt = at
            wakeImmediate = immediate
            try {
                scheduled = scheduler.schedule((at - now).coerceAtLeast(0)) { runOwner(token) }
            } catch (failure: Exception) {
                failLocked("schedule", failure)
                // A failed executor cannot be allowed to transfer file ownership to the producer.
                try {
                    Thread({ runOwner(token) }, "rtkcollector-solution-close").apply { isDaemon = true; start() }
                } catch (_: Exception) {
                    wakeAt = null
                }
                return false
            }
            return true
        }

        private fun runOwner(token: Long) {
            synchronized(monitor) {
                if (token != serial || busy || closing) return
                scheduled = null
                wakeAt = null
                wakeImmediate = false
                busy = true
            }
            var operation = "open"
            try {
                if (!prepared) {
                    prepare?.invoke(file)
                    prepared = true
                }
                while (true) {
                    val next = synchronized(monitor) { queue.removeFirstOrNull() }
                    if (next != null) {
                        operation = "flush"
                        if (dirtyBytes != 0 && (nowMs() >= deadline || dirtyBytes + next.size > MAX_BYTES)) flushDirty()
                        if (dirtyBytes == 0) deadline = nowMs() + FLUSH_MILLIS
                        operation = "append"
                        next.write()
                        synchronized(monitor) {
                            pendingBytes -= next.size
                            written++
                        }
                        dirtyBytes += next.size
                        operation = "flush"
                        if (dirtyBytes >= MAX_BYTES) flushDirty()
                        continue
                    }
                    val stopping = synchronized(monitor) {
                        if (queue.isNotEmpty()) null else sealed
                    } ?: continue
                    operation = "flush"
                    if (dirtyBytes != 0 && (stopping || nowMs() >= deadline)) flushDirty()
                    if (stopping) {
                        finishFile()
                        return
                    }
                    synchronized(monitor) {
                        busy = false
                        when {
                            queue.isNotEmpty() || sealed -> wakeLocked(nowMs())
                            dirtyBytes != 0 -> wakeLocked(deadline)
                            else -> Unit
                        }
                    }
                    return
                }
            } catch (failure: Exception) {
                synchronized(monitor) { failLocked(operation, failure) }
                finishFile()
            }
        }

        private fun flushDirty() {
            flush(file)
            dirtyBytes = 0
        }

        private fun failLocked(operation: String, failure: Throwable) {
            val inFlight = pendingBytes > queue.sumOf(Record::size)
            dropped += queue.size + if (inFlight) 1 else 0
            queue.clear()
            pendingBytes = 0
            sealed = true
            failures += issue(operation, failure)
        }

        private fun finishFile() {
            synchronized(monitor) {
                if (closing) return
                closing = true
            }
            try {
                val report = close(file)
                synchronized(monitor) { failures.addAll(report.issues) }
            } catch (failure: Exception) {
                synchronized(monitor) { failures += issue("close", failure) }
            } finally {
                runCatching { scheduler.close() }
                try {
                    if (remainingOwners.decrementAndGet() == 0) onAllClosed()
                } finally {
                    closed.countDown()
                }
            }
        }

        private fun issue(operation: String, error: Throwable) = SessionWriterIssue.fromFailure(
            file.fileName, if (file in independentlyOwnedBinaryFiles) SessionWriterIssueCategory.BINARY_SIDECAR
                else SessionWriterIssueCategory.LINE_SIDECAR, SessionWriterIssueSeverity.DEGRADED, operation, error,
        )
    }

    private companion object {
        const val MAX_BYTES = 256 * 1024
        const val MAX_LINES = 4_096
        const val FLUSH_MILLIS = 2_000L

        fun executorFor(file: SessionArtifactFile): SolutionOwnerScheduler = object : SolutionOwnerScheduler {
            private val executor = ScheduledThreadPoolExecutor(1) { action ->
                Thread(action, "rtkcollector-${file.fileName}").apply { isDaemon = true }
            }.also { it.removeOnCancelPolicy = true }

            override fun schedule(delayMillis: Long, run: () -> Unit): AutoCloseable {
                val work = executor.schedule({ run() }, delayMillis, TimeUnit.MILLISECONDS)
                return AutoCloseable { work.cancel(false) }
            }

            override fun close() { executor.shutdown() }
        }
    }
}
