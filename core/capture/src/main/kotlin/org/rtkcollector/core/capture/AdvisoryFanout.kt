package org.rtkcollector.core.capture

import java.io.Closeable
import java.time.Instant
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

fun interface ReceiverBytesConsumer {
    fun accept(bytes: ByteArray)
}

data class AdvisoryConsumer(
    val id: String,
    val accept: (ByteArray) -> Unit,
)

class AdvisoryFanout(
    private val eventSink: CaptureEventSink,
    private val consumers: List<AdvisoryConsumer>,
    val discardPartialFrames: () -> Unit = {},
) : ReceiverBytesConsumer {
    override fun accept(bytes: ByteArray) {
        consumers.forEach { consumer ->
            runCatching { consumer.accept(bytes) }
                .onFailure { error ->
                    eventSink.recordBestEffort(
                        CaptureEvent(
                            timestamp = Instant.now().toString(),
                            type = "advisory-consumer-error",
                            message = "${consumer.id}: ${error.message ?: error.javaClass.simpleName}",
                        ),
                    )
                }
        }
    }
}

data class AdvisoryReadContext(
    val origin: Any?,
    val generation: Long,
    val receivedMillis: Long,
    val byteCount: Int,
    val gapBefore: Boolean,
    val admission: RxAdmission? = null,
)

class AsyncAdvisoryFanout(
    private val delegate: ReceiverBytesConsumer,
    private val eventSink: CaptureEventSink,
    queueCapacity: Int = 64,
    private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    // Reset partial frames here on a drop or a physical origin change.
    private val onGap: (Long) -> Unit = {},
    private val onProcessing: (Int, Long) -> Unit = { _, _ -> },
    // The supplier runs on the producer: it must be a cheap atomic/volatile read.
    private val generation: () -> Long = { 0L },
    // Runs only on the advisory worker, before the delegate sees these bytes.
    private val onChunk: (AdvisoryReadContext) -> Unit = {},
    private val onChunkProcessed: (AdvisoryReadContext) -> Unit = {},
) : ReceiverBytesConsumer, Closeable {
    init {
        require(queueCapacity > 0) { "queueCapacity must be positive" }
    }

    private class Chunk(
        val bytes: ByteArray, val receivedMillis: Long, val dropsBefore: Long, val generation: Long,
        val origin: Any?, val continuityOrigin: Any?, val admission: RxAdmission?,
    )
    private class DecodedWork(val frames: Int, val bytes: Int, val run: () -> Unit)
    private val queue = ArrayBlockingQueue<Chunk>(queueCapacity)
    private val decoded = ArrayDeque<DecodedWork>()
    private var decodedFrames = 0
    private var decodedBytes = 0
    private var decodedOverflow = false
    @Volatile private var decodedPending = false
    private val droppedChunks = AtomicLong(0)
    // Measure protocol silence on the input timeline, not time spent queued for parsing.
    @Volatile var processedThroughMillis = 0L
        private set
    @Volatile var processingMillis = 0L
        private set
    private val dropEventRecorded = AtomicBoolean(false)
    private val shutdownSummaryRecorded = AtomicBoolean(false)
    private val shutdownLock = Any()
    private val workerWakeLock = Object()
    @Volatile
    private var accepting = true

    private val worker = Thread(
        {
            var previousDrops = 0L
            var processedChunk = false
            var previousOrigin: Any? = null
            while (true) {
                if (decodedPending) drainDecoded()
                val chunk = queue.poll()
                if (chunk == null) {
                    if (!accepting) break
                    synchronized(workerWakeLock) {
                        if (queue.isEmpty() && accepting && !decodedPending) {
                            try {
                                workerWakeLock.wait(WORKER_IDLE_WAIT_MILLIS)
                            } catch (_: InterruptedException) {
                                // Preserve callback ownership; shutdown wakes this wait directly.
                            }
                        }
                    }
                    continue
                }
                processingMillis = chunk.receivedMillis
                val changed = processedChunk && previousOrigin !== chunk.continuityOrigin
                val gap = chunk.dropsBefore != previousDrops || changed
                if (gap) {
                    val reset = runCatching { onGap(chunk.receivedMillis) }
                    if (reset.isFailure) {
                        // Keep the gap pending rather than joining bytes across a failed reset.
                        processedThroughMillis = chunk.receivedMillis
                        recordOverflow()
                        continue
                    }
                    previousDrops = chunk.dropsBefore
                }
                processedChunk = true
                previousOrigin = chunk.continuityOrigin
                val context = AdvisoryReadContext(chunk.origin, chunk.generation, chunk.receivedMillis, chunk.bytes.size, gap,
                    chunk.admission)
                runCatching { onProcessing(chunk.bytes.size, chunk.receivedMillis) }
                runCatching {
                    onChunk(context)
                    delegate.accept(chunk.bytes)
                }
                    .onFailure { error ->
                        eventSink.recordBestEffort(
                            CaptureEvent(
                                timestamp = Instant.now().toString(),
                                type = "advisory-async-error",
                                message = error.message ?: error.javaClass.simpleName,
                            ),
                        )
                    }
                runCatching { onChunkProcessed(context) }
                processedThroughMillis = chunk.receivedMillis
                recordOverflow()
            }
        },
        "rtkcollector-advisory",
    ).apply {
        isDaemon = true
        start()
    }

    override fun accept(bytes: ByteArray) = accept(bytes, generation())

    /** Checked receiver work shares the advisory owner, but not the raw-byte input queue. */
    fun postDecoded(frames: Int, bytes: Int, run: () -> Unit) {
        synchronized(decoded) {
            if (!accepting) return
            if (frames !in 1..(MAX_DECODED_FRAMES - decodedFrames) || bytes !in 1..(MAX_DECODED_BYTES - decodedBytes)) {
                decodedOverflow = true
            } else {
                decodedFrames += frames
                decodedBytes += bytes
                decoded.addLast(DecodedWork(frames, bytes, run))
            }
            decodedPending = true
        }
        synchronized(workerWakeLock) { workerWakeLock.notifyAll() }
    }

    private fun drainDecoded() {
        var lost = false
        val work = synchronized(decoded) {
            lost = decodedOverflow
            decodedOverflow = false
            val next = decoded.removeFirstOrNull()
            next?.let {
                decodedFrames -= it.frames
                decodedBytes -= it.bytes
            }
            decodedPending = decoded.isNotEmpty()
            next
        }
        if (lost) eventSink.recordBestEffort(CaptureEvent(
            timestamp = Instant.now().toString(),
            type = "advisory-decoded-overflow",
            message = "Decoded receiver advisory queue exceeded its configured bound.",
        ))
        if (accepting && work != null) {
            runCatching(work.run).onFailure {
                eventSink.recordBestEffort(CaptureEvent(
                    timestamp = Instant.now().toString(),
                    type = "advisory-decoded-error",
                    message = "Checked receiver advisory processing failed.",
                ))
            }
        }
    }

    /** The caller can bind the stamp to the particular runtime that performed the read. */
    fun accept(
        bytes: ByteArray, generation: Long, origin: Any? = null,
        receivedMillis: Long = elapsedMillis(), continuityOrigin: Any? = origin,
        admission: RxAdmission? = null,
    ) {
        val accepted = synchronized(shutdownLock) {
            if (!accepting) {
                return
            }
            queue.offer(Chunk(bytes.copyOf(), receivedMillis, droppedChunks.get(), generation, origin, continuityOrigin, admission)).also {
                if (!it) droppedChunks.incrementAndGet()
            }
        }
        if (accepted) {
            synchronized(workerWakeLock) {
                workerWakeLock.notifyAll()
            }
        }
    }

    /**
     * Stops accepting work, discards queued advisory chunks, and waits at most [timeoutMillis]
     * for an in-flight delegate call to finish.
     *
     * A `false` result means the delegate can still access its dependencies. Callers must not
     * close those dependencies until a later call returns `true`.
     */
    fun shutdown(timeoutMillis: Long): Boolean {
        require(timeoutMillis >= 0) { "timeoutMillis must not be negative" }

        synchronized(shutdownLock) {
            accepting = false
            queue.clear()
            synchronized(decoded) {
                decoded.clear()
                decodedOverflow = false
                decodedPending = false
                decodedFrames = 0
                decodedBytes = 0
            }
            synchronized(workerWakeLock) {
                workerWakeLock.notifyAll()
            }
            if (timeoutMillis > 0 && worker !== Thread.currentThread()) {
                worker.join(timeoutMillis)
            }

            if (worker.isAlive) {
                return false
            }

            recordDropSummary()
            return true
        }
    }

    override fun close() {
        check(shutdown(DEFAULT_SHUTDOWN_TIMEOUT_MILLIS)) {
            "Async advisory fanout did not stop within $DEFAULT_SHUTDOWN_TIMEOUT_MILLIS ms. " +
                "Dependent writers must remain open until shutdown succeeds."
        }
    }

    private fun recordOverflow() {
        if (droppedChunks.get() > 0 && dropEventRecorded.compareAndSet(false, true)) {
            eventSink.recordBestEffort(CaptureEvent(
                timestamp = Instant.now().toString(),
                type = "advisory-queue-dropped",
                message = "Advisory parser queue is full; raw recording continues.",
            ))
        }
    }

    private fun recordDropSummary() {
        recordOverflow()
        if (!shutdownSummaryRecorded.compareAndSet(false, true)) {
            return
        }
        val dropped = droppedChunks.get()
        if (dropped > 1) {
            eventSink.recordBestEffort(
                CaptureEvent(
                    timestamp = Instant.now().toString(),
                    type = "advisory-queue-drop-summary",
                    message = "$dropped advisory byte chunks were dropped; raw recording continued.",
                ),
            )
        }
    }

    private companion object {
        const val WORKER_IDLE_WAIT_MILLIS = 100L
        const val DEFAULT_SHUTDOWN_TIMEOUT_MILLIS = 1_000L
        const val MAX_DECODED_FRAMES = 256
        const val MAX_DECODED_BYTES = 2 * 1024 * 1024
    }
}

private fun CaptureEventSink.recordBestEffort(event: CaptureEvent) {
    runCatching { recordEvent(event) }
}
