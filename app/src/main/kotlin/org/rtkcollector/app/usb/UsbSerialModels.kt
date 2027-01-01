package org.rtkcollector.app.usb

import android.hardware.usb.UsbDevice
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock

data class UsbDeviceSummary(
    val deviceName: String,
    val vendorId: Int,
    val productId: Int,
    val interfaceCount: Int,
) {
    val label: String =
        "$deviceName VID=%04x PID=%04x interfaces=$interfaceCount".format(vendorId, productId)

    companion object {
        fun from(device: UsbDevice): UsbDeviceSummary =
            UsbDeviceSummary(
                deviceName = device.deviceName,
                vendorId = device.vendorId,
                productId = device.productId,
                interfaceCount = device.interfaceCount,
            )
    }
}

data class UsbSerialOpenOptions(
    val baudRate: Int,
    val readTimeoutMillis: Int = 1000,
    val writeTimeoutMillis: Int = 2000,
) {
    init { require(readTimeoutMillis > 0 && writeTimeoutMillis > 0) }
}

/** IN and OUT may proceed together. A queued close must not be starved by the next transfer. */
internal class UsbIoGate {
    private val lock = ReentrantReadWriteLock(true)
    fun <T> transfer(block: () -> T): T = lock.readLock().withLock(block)
    fun <T> exclusive(block: () -> T): T = lock.writeLock().withLock(block)

    fun retire(timeoutMillis: Long, close: () -> Unit) {
        val exclusive = lock.writeLock()
        check(exclusive.tryLock(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            "USB operation is still in progress; handle retirement must be retried."
        }
        try { close() } finally { exclusive.unlock() }
    }
}

/**
 * Android has one completion queue for both directions. Either waiter can reap the
 * other request. Never hold the submission/cancellation monitor in requestWait.
 */
internal const val USB_RETIRE_DRAIN_MILLIS = 1_000L

internal class UsbCompletionQueue<T : Any>(
    private val waitNext: (Long) -> T?,
    private val cancel: (T) -> Boolean,
    private val retireConnection: () -> Unit,
) {
    private class Ticket {
        var submitted = false
        var cancelling = false
        var cancelAccepted: Boolean? = null
        var readyToRetire = false
        @Volatile var done = false
    }

    private val pending = mutableMapOf<T, Ticket>()
    private val cancelling = mutableMapOf<T, java.util.concurrent.CountDownLatch>()
    private val reaper = java.util.concurrent.locks.ReentrantLock(true)
    private var stopped = false
    // Accessed only by the reaper owner.
    private var retired = false
    private var lastRetireAttempt: Long? = null

    fun cancelAll() = synchronized(pending) {
        stopped = true
        pending.forEach { (request, ticket) -> cancelOnce(request, ticket) }
    }

    private fun cancelOnce(request: T, ticket: Ticket) {
        if (ticket.submitted && !ticket.cancelling && !ticket.done) {
            ticket.cancelling = true
            val finished = java.util.concurrent.CountDownLatch(1)
            cancelling[request] = finished
            // A driver can wait for URB termination in cancel. Keep both the waiter and Stop free.
            Thread({
                val accepted = runCatching { cancel(request) }.getOrDefault(false)
                synchronized(pending) {
                    ticket.cancelAccepted = accepted
                    cancelling.remove(request)
                    finished.countDown()
                }
            }, "rtkcollector-usb-cancel").apply { isDaemon = true; start() }
        }
    }

    fun awaitCancellation(request: T, timeoutMillis: Long): Boolean {
        val finished = synchronized(pending) { cancelling[request] } ?: return true
        return finished.await(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    fun requireRetirable(cancellationWaitMillis: Long = 0) {
        require(cancellationWaitMillis >= 0)
        val message = "USB cancellation is still active; retry retirement."
        val outstanding = synchronized(pending) {
            check(pending.isEmpty()) { message }
            cancelling.values.toList()
        }
        val started = System.nanoTime()
        val budget = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(cancellationWaitMillis)
        for (finished in outstanding) {
            val remaining = (budget - (System.nanoTime() - started)).coerceAtLeast(0)
            check(finished.await(remaining, java.util.concurrent.TimeUnit.NANOSECONDS)) { message }
        }
        synchronized(pending) { check(pending.isEmpty() && cancelling.isEmpty()) { message } }
    }

    private fun deliver(request: T) = synchronized(pending) {
        checkNotNull(pending[request]) { "Unknown USB completion." }.done = true
    }

    // A disconnect can signal hangup and readiness together. Reap any already completed
    // requests for either direction before declaring the remaining tickets lost.
    private fun drainReady() {
        repeat(synchronized(pending) { pending.size }) {
            val completed = runCatching { waitNext(0L) }.getOrNull() ?: return
            deliver(completed)
        }
    }

    private fun cancelAndDrain(ticket: Ticket) {
        cancelAll()
        // Keep the transfer's read lock, ticket and buffer until the final
        // retirement probe, even if Android cancel() has already returned.
        // Neither the opposite endpoint nor close may take its bytes.
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(USB_RETIRE_DRAIN_MILLIS)
        var interrupted = false
        try {
            do {
                if (reaper.withLock { drainedOrRetired(ticket, deadline) }) return
                val remaining = deadline - System.nanoTime()
                interrupted = Thread.interrupted() || interrupted
                java.util.concurrent.locks.LockSupport.parkNanos(
                    if (remaining > 0) minOf(remaining, 10_000_000L) else 10_000_000L,
                )
            } while (true)
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun drainedOrRetired(ticket: Ticket, deadline: Long): Boolean {
        if (retired || ticket.done) return true
        drainReady()
        if (ticket.done) return true
        val now = System.nanoTime()
        if (now < deadline) return false
        val accepted = synchronized(pending) { ticket.cancelAccepted } ?: return false
        // Check the completion queue again after observing the settled native cancel.
        drainReady()
        if (ticket.done || accepted) return true
        // A refused or failed cancel does not relinquish the request or its buffer.
        // Stop submissions and wait for every other endpoint and cancel call to
        // leave its native operation before closing under the completion lock.
        val canRetire = synchronized(pending) {
            ticket.readyToRetire = true
            cancelling.isEmpty() && pending.values.all { it.done || it.readyToRetire }
        }
        if (!canRetire || lastRetireAttempt?.let { now - it < 250_000_000L } == true) return false
        lastRetireAttempt = now
        retired = runCatching { retireConnection() }.isSuccess
        return retired
    }

    fun transfer(request: T, timeoutMillis: Int, submit: () -> Boolean) {
        check(awaitCancellation(request, 250)) { "Previous USB cancellation is still active." }
        val ticket = Ticket()
        synchronized(pending) {
            check(!stopped && request !in pending) { "USB request is unavailable." }
            pending[request] = ticket
        }
        try {
            check(submit()) { "USB request submission failed." }
            synchronized(pending) {
                ticket.submitted = true
                if (stopped) cancelOnce(request, ticket)
            }
            val started = System.nanoTime()
            while (!ticket.done) {
                reaper.withLock {
                    if (ticket.done) return@withLock
                    val remaining = timeoutMillis - (System.nanoTime() - started) / 1_000_000L
                    if (remaining <= 0) {
                        synchronized(pending) { cancelOnce(request, ticket) }
                        check(remaining > -250) { "USB cancellation did not complete." }
                    }
                    val completed = try {
                        waitNext(if (remaining > 0) minOf(remaining, 25L) else 25L)
                    } catch (_: java.util.concurrent.TimeoutException) {
                        return@withLock
                    }
                    deliver(checkNotNull(completed) { "USB completion failed." })
                }
            }
        } catch (failure: Throwable) {
            // Never reuse a buffer if the corresponding request was not returned.
            if (!ticket.submitted) throw failure
            cancelAndDrain(ticket)
            if (!ticket.done) throw failure
        } finally {
            synchronized(pending) { pending.remove(request) }
        }
    }
}
