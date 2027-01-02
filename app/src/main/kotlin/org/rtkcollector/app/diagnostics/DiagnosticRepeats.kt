package org.rtkcollector.app.diagnostics

internal data class DiagnosticBatch(
    val first: OperatorDiagnostic,
    val additional: Long,
    val firstRepeatMs: Long?,
    val lastRepeatMs: Long?,
)

internal const val DIAGNOSTIC_REPEAT_WINDOW_MS = 10_000L

/** Only this bounded in-memory state is shared with producers, never the sink. */
internal class DiagnosticRepeats(
    private val firstCapacity: Int = 16,
    private val keyCapacity: Int = 256,
) {
    private data class Key(val owner: Long, val incident: Long, val code: DiagnosticCode)

    private class Run(val first: OperatorDiagnostic, nowMs: Long) {
        var due = nowMs + DIAGNOSTIC_REPEAT_WINDOW_MS
        var lastSeen = nowMs
        var firstRepeat = 0L
        var lastRepeat = 0L
        var additional = 0L

        fun add(time: Long, nowMs: Long) {
            firstRepeat = if (additional == 0L) time else minOf(firstRepeat, time)
            lastRepeat = if (additional == 0L) time else maxOf(lastRepeat, time)
            lastSeen = maxOf(lastSeen, nowMs)
            additional++
        }

        fun summarize(): DiagnosticBatch? {
            if (additional == 0L) return null
            return DiagnosticBatch(first, additional, firstRepeat, lastRepeat).also { additional = 0 }
        }
    }

    private val runs = LinkedHashMap<Key, Run>()
    private val ready = ArrayDeque<DiagnosticBatch>()
    private var readyFirsts = 0

    init {
        require(firstCapacity >= 2 && keyCapacity > 0)
    }

    fun offer(event: OperatorDiagnostic): Boolean = offer(event, event.elapsedMs)

    @Synchronized
    internal fun offer(event: OperatorDiagnostic, nowMs: Long): Boolean {
        val stop = event.code == DiagnosticCode.RECORDING_STOP_REQUESTED || event.code == DiagnosticCode.RECORDING_STOPPED
        val recovery = event.cause == DiagnosticCause.RECOVERED || event.code in RECOVERY_CODES
        val transition = stop || recovery || event.severity == DiagnosticSeverity.INFO ||
            event.severity == DiagnosticSeverity.FATAL || event.code == DiagnosticCode.RAW_STORAGE_FAILED
        val key = Key(event.owner, event.incident, event.code)
        val previous = runs[key]
        if (!transition && previous != null &&
            previous.first.cause == event.cause && previous.first.severity == event.severity
        ) {
            previous.add(event.elapsedMs, nowMs)
            return true
        }

        // A terminal transition releases live keys even when its own first-record
        // slot is unavailable. Already-admitted repeats still go to the sink.
        if (stop || recovery) {
            val entries = runs.entries.iterator()
            while (entries.hasNext()) {
                val (active, run) = entries.next()
                // A disconnect can supersede an unresolved startup attempt before stream proof.
                val resolvedIncident = if (event.code == DiagnosticCode.RECEIVER_STREAM_VERIFIED)
                    active.incident <= event.incident else active.incident == event.incident
                if (active.owner == event.owner && (stop || resolvedIncident && resolves(event.code, active.code))) {
                    run.summarize()?.let(ready::addLast)
                    entries.remove()
                }
            }
        }
        val ordinaryLimit = firstCapacity - (firstCapacity / 4).coerceAtLeast(1)
        if (readyFirsts >= if (transition) firstCapacity else ordinaryLimit) return false
        if (!transition && previous == null && runs.size >= keyCapacity) return false
        if (!stop && !recovery) {
            runs.remove(key)?.summarize()?.let(ready::addLast)
        }
        if (!transition) runs[key] = Run(event, nowMs)
        ready.addLast(DiagnosticBatch(event, 0, null, null))
        readyFirsts++
        return true
    }

    @Synchronized
    fun hasReady(): Boolean = ready.isNotEmpty()

    // Called under the journal's admission lock to observe the actual reservation.
    @Synchronized
    internal fun pendingFirsts(): Pair<Int, Int> = readyFirsts to firstCapacity

    @Synchronized
    fun nextDueMs(): Long? = runs.values.minOfOrNull { it.due }

    @Synchronized
    fun drain(nowMs: Long, force: Boolean): List<DiagnosticBatch> {
        val result = ready.toMutableList()
        ready.clear()
        readyFirsts = 0
        val entries = runs.values.iterator()
        while (entries.hasNext()) {
            val run = entries.next()
            if (force || nowMs >= run.due) {
                run.summarize()?.let(result::add)
                if (run.first.code !in ACTIVE_USB_FAILURES &&
                    nowMs - run.lastSeen >= DIAGNOSTIC_REPEAT_WINDOW_MS) entries.remove()
                else run.due = nowMs + DIAGNOSTIC_REPEAT_WINDOW_MS
            }
        }
        return result
    }

    @Synchronized
    fun discard(): Long {
        val lost = ready.sumOf { maxOf(1L, it.additional) } + runs.values.sumOf { it.additional }
        ready.clear()
        runs.clear()
        readyFirsts = 0
        return lost
    }

    private companion object {
        val ACTIVE_USB_FAILURES = setOf(DiagnosticCode.USB_RX_STALLED, DiagnosticCode.USB_PROTOCOL_STALLED,
            DiagnosticCode.USB_RX_READ_FAILED,
            DiagnosticCode.USB_RECONNECT_ATTEMPT_FAILED, DiagnosticCode.USB_RECONNECT_WORKER_FAILED,
            DiagnosticCode.USB_RATE_VERIFICATION_FAILED)
        val RECOVERY_CODES = setOf(DiagnosticCode.RECEIVER_STREAM_VERIFIED, DiagnosticCode.POSITION_RECOVERED,
            DiagnosticCode.DOWNLOAD_RECOVERED, DiagnosticCode.UPLOAD_RECOVERED)

        fun resolves(recovery: DiagnosticCode, failure: DiagnosticCode): Boolean = when (recovery) {
            DiagnosticCode.RECEIVER_STREAM_VERIFIED ->
                failure.wireCode.startsWith("usb-") || failure == DiagnosticCode.ALARM_CONNECTION_LOST
            DiagnosticCode.POSITION_RECOVERED -> failure == DiagnosticCode.ALARM_POSITION_LOST
            DiagnosticCode.DOWNLOAD_RECOVERED ->
                failure.wireCode.startsWith("download-") || failure == DiagnosticCode.ALARM_DOWNLOAD_INTERRUPTED
            DiagnosticCode.UPLOAD_RECOVERED ->
                failure.wireCode.startsWith("upload-") || failure == DiagnosticCode.ALARM_UPLOAD_INTERRUPTED
            else -> recovery == failure
        }
    }
}
