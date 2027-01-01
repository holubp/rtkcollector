package org.rtkcollector.app.recording

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

internal class ReceiverOperationCancelledException : IllegalStateException("Receiver operation canceled or connection replaced.")

/** Admission is shared by recording and idle maintenance; IO never runs under this lock. */
internal class ReceiverConnectionOwnership {
    private val lock = Any()
    private var owner: Any? = null
    val isOwned: Boolean get() = synchronized(lock) { owner != null }
    fun tryAcquire(): java.io.Closeable? = synchronized(lock) {
        if (owner != null) return null
        val lease = Any()
        owner = lease
        java.io.Closeable { synchronized(lock) { if (owner === lease) owner = null } }
    }
}

internal object ProcessReceiverConnectionOwnership {
    private val ownership = ReceiverConnectionOwnership()
    val isOwned: Boolean get() = ownership.isOwned
    fun tryAcquire(): java.io.Closeable? = ownership.tryAcquire()
}

/** Keep the caller's connection lease until the native handle is actually retired. Off-main only. */
internal fun retireReceiverConnection(close: () -> Unit, failed: (Throwable) -> Unit,
    pause: () -> Unit = { Thread.sleep(1_000) }) {
    while (true) {
        try { close(); return } catch (failure: Throwable) { runCatching { failed(failure) } }
        try { pause() } catch (_: InterruptedException) { Thread.interrupted() }
    }
}

/** Cancel IO to unblock the producer, then recheck handles after every successful barrier, including null-thread. */
internal fun retireAfterCaptureBarrier(retire: () -> Boolean, awaitProducer: () -> Boolean): Boolean {
    retire()
    return awaitProducer() && retire()
}

/** Stop cancellation must never reach Android's process-killing uncaught handler. */
internal fun runCaptureLoopWhileActive(active: () -> Boolean, capture: () -> Unit) {
    while (active()) {
        try {
            capture()
            return
        } catch (_: InterruptedException) {
            Thread.interrupted()
        }
    }
}

internal fun runUsbReconnectAttempt(active: () -> Boolean, failed: (Throwable) -> Unit, attempt: () -> Boolean): Boolean {
    if (!active()) return false
    return try { attempt() && active() } catch (failure: Throwable) {
        // Failure reporting is advisory; fatal-storage fencing is handled first by the caller.
        runCatching { failed(failure) }
        false
    }
}

/** Reinit TX may wait on storage. Keep one in-flight attempt and only the newest pending port. */
internal class UsbReinitializationOwner {
    private val lock = Any()
    private var worker: Thread? = null
    private var pending: (() -> Unit)? = null
    val isBusy: Boolean get() = synchronized(lock) { worker != null }

    fun submit(active: () -> Boolean, initialize: () -> Unit): Boolean = synchronized(lock) {
        if (!active()) return@synchronized false
        pending = initialize
        if (worker != null) return@synchronized true
        val started = Thread({
            while (true) {
                val next = synchronized(lock) {
                    pending.also {
                        pending = null
                        if (it == null) worker = null
                    }
                } ?: break
                runCatching(next)
            }
        }, "rtkcollector-usb-reinit").apply { isDaemon = true }
        worker = started
        try {
            started.start()
            true
        } catch (_: Throwable) {
            worker = null
            pending = null
            false
        }
    }

    fun awaitStopped(timeoutMillis: Long): Boolean {
        val active = synchronized(lock) {
            pending = null
            worker
        } ?: return true
        if (active === Thread.currentThread()) return false
        try { active.join(timeoutMillis) } catch (_: InterruptedException) {
            Thread.interrupted()
            return false
        }
        return !active.isAlive
    }
}

data class UsbConnectionLease(val generation: Long, val deviceId: Int)

internal fun reconnectDeviceId(current: Int, siblings: Set<Int>, matches: List<Int>,
    expectedSerial: String? = null, serials: Map<Int, String?> = emptyMap()): Int? {
    if (expectedSerial != null) {
        val verified = matches.filter { serials[it] == expectedSerial }
        if (verified.isNotEmpty()) return verified.singleOrNull()
    }
    val possible = matches.filter { expectedSerial == null || serials[it] == null }
    return if (current in possible) current else possible.filterNot(siblings::contains).singleOrNull()
}

/** Own TX until native IO returns, even if Stop already moved on to deferred cleanup. */
internal class ShutdownCommandProducer(operation: (() -> Boolean) -> Unit) {
    @Volatile private var allowed = true
    @Volatile var failure: Throwable? = null
        private set
    private val worker = Thread({
        runCatching { operation { allowed } }.onFailure { failure = it }
    }, "rtkcollector-shutdown-tx").apply { isDaemon = true; start() }

    fun await(timeoutMillis: Long): Boolean {
        try {
            if (timeoutMillis > 0) worker.join(timeoutMillis)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (!worker.isAlive) return true
        allowed = false
        return false
    }
}

/** Bound admission of shutdown commands, never interrupt a write already in progress. */
internal class ShutdownCommandBudget(private val startedMillis: Long) {
    fun requireTime(nowMillis: Long) {
        check(nowMillis - startedMillis < 10_000L) {
            "Receiver shutdown exceeded 10 seconds. Remaining commands skipped to finalize recording."
        }
    }
}

/** Only short in-memory publication belongs here, never USB IO or writer teardown. */
internal class ReceiverReadRecoveryFence {
    private var revision = 0L
    @Synchronized fun beforeRead(): Long = revision
    @Synchronized fun detached(publish: () -> Unit) { revision++; publish() }
    @Synchronized fun invalidate(readRevision: Long, allowed: () -> Boolean, publish: () -> Unit): Boolean {
        if (readRevision != revision || !allowed()) return false
        detached(publish)
        return true
    }
    @Synchronized fun publish(readRevision: Long, allowed: () -> Boolean = { true }, publish: () -> Unit): Boolean {
        if (readRevision != revision || !allowed()) return false
        publish()
        return true
    }
}

/** This lock protects only assignments, never USB IO, TX admission, or writer teardown. */
class UsbReconnectIdentity {
    private var generation = 0L
    private var active: UsbConnectionLease? = null
    private var attemptOwned = false
    private var retryAfter = 0L
    @Synchronized fun begin(deviceId: Int): UsbConnectionLease = UsbConnectionLease(++generation, deviceId).also {
        active = it; attemptOwned = false; retryAfter = 0
    }
    @Synchronized fun current(): UsbConnectionLease? = active
    @Synchronized fun isCurrent(lease: UsbConnectionLease): Boolean = active?.generation == lease.generation
    @Synchronized fun matches(deviceId: Int): Boolean = active?.deviceId == deviceId
    @Synchronized fun stop() { active = null; attemptOwned = false }
    @Synchronized fun claimAttempt(lease: UsbConnectionLease, now: Long): Boolean {
        if (!isCurrent(lease) || attemptOwned || now < retryAfter) return false
        attemptOwned = true
        return true
    }
    @Synchronized fun finishAttempt(lease: UsbConnectionLease, now: Long) {
        if (isCurrent(lease)) { attemptOwned = false; deferRetry(lease, now) }
    }
    @Synchronized fun deferRetry(lease: UsbConnectionLease, now: Long) {
        if (isCurrent(lease)) retryAfter = maxOf(retryAfter, now + 1_000)
    }
    @Synchronized fun promote(lease: UsbConnectionLease, deviceId: Int, install: () -> Unit): Boolean {
        if (!isCurrent(lease)) return false
        install()
        active = lease.copy(deviceId = deviceId)
        return true
    }
}

/** Reentrant for a whole transition containing individual command/probe writes. */
class ReceiverTxGate {
    private val lock = ReentrantLock()
    fun <T> run(current: () -> Boolean, operation: () -> T): T {
        lock.lockInterruptibly()
        try {
            if (!current()) throw ReceiverOperationCancelledException()
            return operation()
        } finally { lock.unlock() }
    }
    fun tryShutdown(timeoutMillis: Long, operation: () -> Unit): Boolean {
        if (!lock.tryLock(timeoutMillis, TimeUnit.MILLISECONDS)) return false
        try { operation(); return true } finally { lock.unlock() }
    }
}

/** Look up a gate without waiting for any physical receiver's TX, including its audit sink. */
internal class ReceiverTxOwners<T : Any> {
    private val gates = java.util.WeakHashMap<T, ReceiverTxGate>()
    fun forConnection(connection: T): ReceiverTxGate =
        synchronized(gates) { gates.getOrPut(connection, ::ReceiverTxGate) }
}

/** Only complete frames beginning in the current live interval may be uploaded. */
internal class ReceiverUploadBoundary {
    private var firstLiveOffset: Long? = null
    fun reset() { firstLiveOffset = null }
    fun observe(start: Long, live: Boolean) {
        if (!live) reset()
        else if (firstLiveOffset == null) firstLiveOffset = start
    }
    fun ownsFrame(start: Long): Boolean = firstLiveOffset?.let { start >= it } == true
}

/** Bounded tap for a single command's reply; only the normal RX owner reads the wire. */
internal class ReceiverReplyTap(val generation: Long, private val firstRxOffset: Long, private val framedOnly: Boolean = false) {
    private val chunks = java.util.concurrent.ArrayBlockingQueue<ByteArray>(32)
    private val lost = AtomicBoolean()

    fun observe(read: org.rtkcollector.core.capture.RxAdmission, bytes: ByteArray) {
        if (!framedOnly) offer(read.usbGeneration, read.rxStart, bytes)
    }

    fun observeFrame(usbGeneration: Long, frameStart: Long, bytes: ByteArray) {
        if (framedOnly) offer(usbGeneration, frameStart, bytes)
    }

    fun framingLost() { if (framedOnly) lost.set(true) }

    private fun offer(usbGeneration: Long, start: Long, bytes: ByteArray) {
        if (usbGeneration == generation && start >= firstRxOffset && !chunks.offer(bytes)) lost.set(true)
    }

    fun read(): ByteArray {
        check(!lost.get()) { "Receiver reply could not be verified after incoming data overflow." }
        return chunks.poll() ?: byteArrayOf()
    }
}

/** Accept/fence synchronously, but never execute blocking teardown on the service callback. */
class RecordingStopDispatcher(private val retryDelayMillis: Long = 1_000) {
    init { require(retryDelayMillis in 1..10_000) }
    private val busy = AtomicBoolean(false)
    val isBusy: Boolean get() = busy.get()
    fun request(fence: () -> Unit, cleanup: () -> Unit, failed: (Throwable) -> Unit): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        fence()
        return try {
            Thread({
                try {
                    var delay = retryDelayMillis
                    while (true) {
                        try { cleanup(); break } catch (failure: Throwable) {
                            runCatching { failed(failure) }
                            runCatching { Thread.sleep(delay) }
                            delay = (delay * 2).coerceAtMost(10_000)
                        }
                    }
                } finally { busy.set(false) }
            }, "rtkcollector-stop-coordinator").apply { isDaemon = true; start() }
            true
        } catch (failure: Throwable) {
            busy.set(false)
            runCatching { failed(failure) }
            false
        }
    }
}
