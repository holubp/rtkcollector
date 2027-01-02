package org.rtkcollector.app.diagnostics

import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** One owner for essential event serialization and session-writer access. */
internal class SessionDiagnostics(
    private val sessionId: String,
    private val capacity: Int = 64,
    private val fallback: (String) -> Unit = {},
    private val fallbackGeneration: () -> Long = { 0L },
    private val generationFallback: ((String, Long) -> Unit)? = null,
    private val closeEventStream: () -> Boolean = { true },
    private val scheduleFailedWorkerCleanup: (Runnable) -> Unit = { it.run() },
    private val startWorker: ((Runnable) -> Unit)? = null,
    private val requestAppRepeatFlush: () -> Unit = {},
    private val write: (String) -> Unit,
) {
    private data class Event(val code: String, val message: String, val severity: String,
        val correlation: String?, val wall: Long, val elapsed: Long, val critical: Boolean,
        val fields: Map<String, Any?>, val admissionTruncated: Boolean, val generation: Long)
    private data class RepeatKey(val code: String, val correlation: String)
    private data class Summary(val first: Event, val additional: Long, val firstMs: Long, val lastMs: Long,
        val fallbackGeneration: Long, val fallbackCount: Long, val fallbackFirstMs: Long,
        val fallbackLastMs: Long, val fallbackWall: Long)
    private data class Pending(val event: Event?, val before: List<Summary> = emptyList())

    private class RepeatRun(val first: Event) {
        var firstTaken = false
        var due = first.elapsed + DIAGNOSTIC_REPEAT_WINDOW_MS
        var firstMs = 0L
        var lastMs = first.elapsed
        var count = 0L
        var fallbackGeneration = first.generation
        var fallbackCount = 0L
        var fallbackFirstMs = 0L
        var fallbackLastMs = 0L
        var fallbackWall = first.wall

        fun add(now: Long, wall: Long, generation: Long) {
            if (count++ == 0L) firstMs = now
            lastMs = now
            if (fallbackGeneration != generation) {
                fallbackGeneration = generation
                fallbackCount = 0L
            }
            if (fallbackCount++ == 0L) {
                fallbackFirstMs = now
                fallbackWall = wall
            }
            fallbackLastMs = now
        }

        fun summarize(): Summary? =
            if (count == 0L) null else Summary(first, count, firstMs, lastMs, fallbackGeneration,
                fallbackCount, fallbackFirstMs, fallbackLastMs, fallbackWall).also {
                count = 0
                fallbackCount = 0
            }
    }

    private val lock = Object()
    private val pending = ArrayDeque<Pending>()
    private val closed = CountDownLatch(1)
    private var accepting = true
    private var workerStartFailed = false
    private var failedCleanupScheduled = false
    private val repeats = LinkedHashMap<RepeatKey, RepeatRun>()
    private val dropped = AtomicLong()
    private val failures = AtomicLong()
    private val criticalDrops = AtomicLong()
    private val truncated = AtomicLong()
    private val summarized = AtomicLong()
    val droppedRecords: Long get() = dropped.get()
    val writeFailures: Long get() = failures.get()
    val truncatedRecords: Long get() = truncated.get()
    val summarizedRepeats: Long get() = summarized.get()
    val hasCriticalLoss: Boolean get() = criticalDrops.get() > 0

    init {
        require(capacity >= 4)
        runCatching {
            val task = Runnable { consume() }
            if (startWorker != null) startWorker.invoke(task)
            else Thread(task, "rtkcollector-session-events").apply { isDaemon = true; start() }
        }.onFailure {
            accepting = false; failures.incrementAndGet()
            workerStartFailed = true
        }
    }

    fun record(code: String, message: String, severity: String = "INFO", correlationId: String? = null,
        critical: Boolean = false, fields: Map<String, Any?> = emptyMap()): Boolean {
        val admitted = synchronized(lock) { admit(code, message, severity, correlationId, critical, fields) }
        // The app journal is independent: a full/failed session sink must not suppress its flush.
        if (critical && code in APP_FLUSH_BOUNDARIES) runCatching(requestAppRepeatFlush)
        return admitted
    }

    internal fun recordRecovery(milestone: RecoveryMilestone): Boolean = synchronized(lock) {
        if (milestone.stage.diagnosticLevel != DiagnosticLevel.MINIMAL) return@synchronized false
        admit(milestone.code, milestone.code, "NOTICE", null, false, milestone.fields(),
            milestone.wallMs, milestone.elapsedMs)
    }

    private fun admit(code: String, message: String, severity: String, correlationId: String?,
        critical: Boolean, fields: Map<String, Any?>, wallMs: Long = System.currentTimeMillis(),
        elapsedMs: Long = System.nanoTime() / 1_000_000L): Boolean {
        if (!accepting) {
            if (workerStartFailed && !failedCleanupScheduled) {
                dropped.incrementAndGet()
                if (critical) criticalDrops.incrementAndGet()
            }
            return false
        }
        val generation = fallbackGeneration()
        val now = elapsedMs
        // Legacy messages without an explicit incident are independent, as are
        // lifecycle records and records carrying diagnostic context we cannot normalize.
        val key = if (!critical && code in REPEATABLE_CODES && severity == "WARNING" &&
            !correlationId.isNullOrEmpty() && correlationId.length <= 128 &&
            message.length <= 2048 && fields.isEmpty()
        ) RepeatKey(code, correlationId) else null
        val active = key?.let(repeats::get)
        if (active != null && active.first.message == message) {
            active.add(now, wallMs, generation)
            return true
        }
        val ordinaryLimit = capacity - minOf(8, capacity / 2)
        if (pending.size >= if (critical) capacity else ordinaryLimit) {
            val replaceable = if (critical) pending.firstOrNull { it.event?.critical == false } else null
            if (replaceable == null) {
                // Recovery is the lifetime boundary even if its own record
                // cannot enter a full queue. Do not retain a stale repeat key.
                val lostRepeats = retireRecoveryRepeats(code, correlationId).sumOf { it.additional }
                dropped.addAndGet(1L + lostRepeats)
                if (critical) criticalDrops.incrementAndGet()
                return false
            }
            pending.remove(replaceable)
            dropped.addAndGet(1L + replaceable.before.sumOf { it.additional })
            val entries = repeats.values.iterator()
            while (entries.hasNext()) {
                val run = entries.next()
                if (replaceable.event === run.first) {
                    dropped.addAndGet(run.count)
                    entries.remove()
                    break
                }
            }
        }
        var clipped = code.length > 80 || severity.length > 16 || (correlationId?.length ?: 0) > 128
        val boundedMessage = if (message.length > 2048) {
            clipped = true
            "<oversized diagnostic message omitted>"
        } else message
        val safeFields = if (fields.isEmpty()) emptyMap() else buildMap {
            for (key in SAFE_EVENT_FIELDS) if (fields.containsKey(key)) {
                val value = fields[key]
                if (key == "rxOffsetBytes" && (code != "base-caster-upload-frame-dropped" ||
                        value != null && (value !is Long || value < 0))) continue
                put(key, when {
                    value is String && value.length > 2048 -> {
                        clipped = true
                        "<oversized diagnostic field omitted>"
                    }
                    value == null || value is String || value is Number || value is Boolean -> value
                    else -> "<unsupported>"
                })
            }
        }
        if (clipped) truncated.incrementAndGet()
        val event = Event(code.take(80), boundedMessage, severity.take(16), correlationId?.takeIf { it.length <= 128 },
            wallMs, now, critical, safeFields, clipped, generation)
        val before = when {
            code in APP_FLUSH_BOUNDARIES -> closeRepeats { true }
            code in RECOVERY_CODES -> retireRecoveryRepeats(code, correlationId)
            key != null && active != null -> listOfNotNull(repeats.remove(key)?.summarize())
            else -> emptyList()
        }
        pending.addLast(Pending(event, before))
        // Even when the key table is full, an available first-write slot is useful.
        if (key != null && repeats.size < capacity) repeats[key] = RepeatRun(event)
        lock.notifyAll()
        return true
    }

    fun seal() {
        val cleanupNeeded = synchronized(lock) {
            accepting = false
            lock.notifyAll()
            (workerStartFailed && !failedCleanupScheduled).also {
                if (it) failedCleanupScheduled = true
            }
        }
        // Only sealing confirms that producers have relinquished the event stream.
        if (cleanupNeeded) runCatching {
            scheduleFailedWorkerCleanup(Runnable { finishClose() })
        }.onFailure {
            failures.incrementAndGet()
            runCatching {
                Thread({ finishClose() }, "rtkcollector-event-cleanup").apply { isDaemon = true; start() }
            }.onFailure {
                failures.incrementAndGet()
                synchronized(lock) { failedCleanupScheduled = false }
            }
        }
    }
    fun awaitClosed(timeoutMillis: Long): Boolean {
        if (closed.count == 0L) return true
        return try { closed.await(timeoutMillis, TimeUnit.MILLISECONDS) }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); false }
    }

    private fun consume() {
        try {
            while (true) {
                val item = next() ?: return
                item.before.forEach { persist(it.first, it) }
                item.event?.let { persist(it, null) }
            }
        } finally {
            finishClose()
        }
    }

    private fun next(): Pending? = synchronized(lock) {
        while (true) {
            val now = System.nanoTime() / 1_000_000
            val entries = repeats.values.iterator()
            while (entries.hasNext()) {
                val run = entries.next()
                // A due summary may pass unrelated traffic, but not its own first
                // record or already-admitted terminal evidence on a sealed stream.
                if (run.firstTaken && (if (accepting) now >= run.due else pending.isEmpty())) {
                    val summary = run.summarize()
                    if (!accepting || run.first.code !in ACTIVE_USB_STALLS &&
                        now - run.lastMs >= DIAGNOSTIC_REPEAT_WINDOW_MS) entries.remove()
                    else run.due = now + DIAGNOSTIC_REPEAT_WINDOW_MS
                    if (summary != null) return Pending(null, listOf(summary))
                }
            }
            pending.removeFirstOrNull()?.let { item ->
                val event = item.event
                if (event != null && event.correlation != null) {
                    val run = repeats[RepeatKey(event.code, event.correlation)]
                    if (run != null && run.first === event) run.firstTaken = true
                }
                return item
            }
            if (!accepting) break
            val due = repeats.values.minOfOrNull { it.due }
            try {
                if (due == null) lock.wait() else lock.wait((due - now).coerceAtLeast(1))
            } catch (_: InterruptedException) {
                // Interruption does not relinquish the stream while producers own it.
                failures.incrementAndGet()
            }
        }
        null
    }

    private fun closeRepeats(matches: (RepeatKey) -> Boolean): List<Summary> {
        val summaries = mutableListOf<Summary>()
        val entries = repeats.entries.iterator()
        while (entries.hasNext()) {
            val (key, run) = entries.next()
            if (matches(key)) {
                run.summarize()?.let(summaries::add)
                entries.remove()
            }
        }
        return summaries
    }

    private fun retireRecoveryRepeats(code: String, correlationId: String?): List<Summary> {
        val failureCode = RECOVERY_CODES[code] ?: return emptyList()
        return closeRepeats { it.code == failureCode && (correlationId == null || it.correlation == correlationId) }
    }

    private fun persist(event: Event, summary: Summary?) {
        runCatching {
            val json = JSONObject().put("schemaVersion", 1).put("sessionId", sessionId)
                .put("type", if (summary == null) event.code else "diagnostic-repeat-summary")
                .put("severity", event.severity)
                .put("timestamp", Instant.ofEpochMilli(event.wall).toString())
                .put("timestampMillis", event.wall).put("elapsedRealtimeMillis", event.elapsed)
                .put("message", redactDiagnosticText(event.message))
                .put("droppedRecords", droppedRecords).put("writeFailures", writeFailures)
            event.correlation?.let { json.put("correlationId", it) }
            if (summary != null) {
                json.put("repeatedCode", event.code).put("additional", summary.additional)
                    .put("firstRepeatMs", summary.firstMs).put("lastRepeatMs", summary.lastMs)
            }
            var clipped = false
            event.fields.forEach { (key, value) ->
                json.put(key, when (value) {
                    null -> JSONObject.NULL
                    is String -> redactDiagnosticText(value).also { if (it.length > 1024) clipped = true }.take(1024)
                    is Number, is Boolean -> value
                    else -> "<unsupported>"
                })
            }
            if (clipped && !event.admissionTruncated) truncated.incrementAndGet()
            json.put("truncatedRecords", truncatedRecords)
                .put("summarizedRepeats", summarizedRepeats + (summary?.additional ?: 0L))
            val line = json.toString()
            try {
                write(line)
                if (summary != null) summarized.addAndGet(summary.additional)
            } catch (_: Exception) {
                failures.incrementAndGet()
                runCatching {
                    if (generationFallback == null) fallback(line)
                    else if (summary == null) generationFallback.invoke(line, event.generation)
                    else {
                        // The session summary remains unchanged; only the fallback is scoped
                        // to repeats admitted since the last deletion.
                        json.put("timestamp", Instant.ofEpochMilli(summary.fallbackWall).toString())
                            .put("timestampMillis", summary.fallbackWall)
                            .put("elapsedRealtimeMillis", summary.fallbackFirstMs)
                            .put("additional", summary.fallbackCount)
                            .put("firstRepeatMs", summary.fallbackFirstMs)
                            .put("lastRepeatMs", summary.fallbackLastMs)
                            .put("summarizedRepeats", summarizedRepeats + summary.fallbackCount)
                        generationFallback.invoke(json.toString(), summary.fallbackGeneration)
                    }
                }
            }
        }.onFailure { failures.incrementAndGet() }
    }

    private fun finishClose() {
        try {
            runCatching { if (!closeEventStream()) failures.incrementAndGet() }
                .onFailure { failures.incrementAndGet() }
        } finally { closed.countDown() }
    }

    companion object {
        private val APP_FLUSH_BOUNDARIES = setOf("stop-source", "stop-requested", "logging-level-changed")
        private val ACTIVE_USB_STALLS = setOf("receiver-rx-stalled", "receiver-protocol-stalled")
        private val REPEATABLE_CODES = ACTIVE_USB_STALLS + setOf("usb-rx-stalled", "ntrip-corrections-stalled")
        private val RECOVERY_CODES = mapOf("receiver-rx-recovered" to "receiver-rx-stalled",
            "receiver-stream-verified" to "usb-rx-stalled", "receiver-protocol-recovered" to "receiver-protocol-stalled",
            "ntrip-corrections-recovered" to "ntrip-corrections-stalled")
        private val SAFE_EVENT_FIELDS = setOf("state", "uploadedBytes", "droppedBytes", "bitrateKbps",
            "rtcmHz", "stopReason", "controlId", "ownerId", "incidentId", "requestId", "playbackAttempt",
            "cuePhase", "cueDueElapsedMs", "alarmEpisodeRevision", "speechPreparation",
            "kind", "sourceTimestampMillis", "configurationRevision", "usernamePresent", "commandCount", "rxOffsetBytes",
            "frameBytes", "messageType", "reason", "generation", "phase", "rxEnd", "correctionEnd") + FAILURE_DIAGNOSTIC_KEYS
    }
}
