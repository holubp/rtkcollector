package org.rtkcollector.app.recording

import org.rtkcollector.app.receiver.FirmwareProtocol
import org.rtkcollector.core.capture.RxAdmission
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal enum class RateProof { VERIFIED, ABSENT, INCONCLUSIVE }

/** Single RX producer, with decoding confined to a serial, non-inline executor. */
internal class ReceiverVerificationTap(private val family: String, private val worker: Executor) : AutoCloseable {
    private class Attempt(val generation: Long, val id: Long, val firstOffset: Long) {
        val overflow = AtomicBoolean()
        val verified = AtomicBoolean()
        // These fields are confined to the drain task.
        var nextOffset = firstOffset
        var lastReceipt = Long.MIN_VALUE
        var decoder: FirmwareProtocol? = null
    }

    private data class Chunk(val owner: Attempt, val admission: RxAdmission, val receivedMs: Long, val bytes: ByteArray)

    private val current = AtomicReference<Attempt?>()
    private val closed = AtomicBoolean()
    private val pending = AtomicInteger()
    private val draining = AtomicBoolean()
    private val queue = ConcurrentLinkedQueue<Chunk>()

    fun arm(generation: Long, attempt: Long, firstOffset: Long) {
        if (closed.get() || firstOffset < 0 || attempt <= 0) return
        val next = Attempt(generation, attempt, firstOffset)
        while (!closed.get()) {
            val previous = current.get()
            if (previous != null && previous.id >= attempt) return
            if (!current.compareAndSet(previous, next)) continue
            if (closed.get()) current.compareAndSet(next, null)
            return
        }
    }

    fun offer(attempt: Long, admission: RxAdmission, receivedMs: Long, bytes: ByteArray) {
        val owner = current.get() ?: return
        if (owner.id != attempt || owner.generation != admission.usbGeneration ||
            admission.rxStart < owner.firstOffset || owner.overflow.get() || owner.verified.get()) return
        if (bytes.size !in 1..MAX_CHUNK_BYTES || admission.rxEnd - admission.rxStart != bytes.size.toLong()) {
            owner.overflow.set(true)
            return
        }
        if (pending.incrementAndGet() > MAX_PENDING) {
            pending.decrementAndGet()
            owner.overflow.set(true)
            return
        }
        if (current.get() !== owner) {
            pending.decrementAndGet()
            return
        }
        queue.offer(Chunk(owner, admission, receivedMs, bytes.copyOf()))
        dispatch()
    }

    fun proofFor(attempt: Long): RateProof {
        val owner = current.get() ?: return RateProof.INCONCLUSIVE
        return if (owner.id == attempt && owner.verified.get() && !owner.overflow.get() && current.get() === owner)
            RateProof.VERIFIED else RateProof.INCONCLUSIVE
    }

    private fun dispatch() {
        if (!draining.compareAndSet(false, true)) return
        try {
            worker.execute(::drain)
        } catch (_: RuntimeException) {
            while (true) {
                val chunk = queue.poll() ?: break
                chunk.owner.overflow.set(true)
                pending.decrementAndGet()
            }
            draining.set(false)
        }
    }

    private fun drain() {
        try {
            repeat(MAX_PENDING) {
                val chunk = queue.poll() ?: return
                pending.decrementAndGet()
                val owner = chunk.owner
                if (current.get() !== owner || owner.overflow.get() || owner.verified.get()) return@repeat
                if (chunk.admission.rxStart != owner.nextOffset || chunk.receivedMs < owner.lastReceipt) {
                    owner.overflow.set(true)
                    return@repeat
                }
                owner.nextOffset = chunk.admission.rxEnd
                owner.lastReceipt = chunk.receivedMs
                val verified = runCatching {
                    val decoder = owner.decoder ?: FirmwareProtocol.forFamily(family)?.takeIf { it.unicore }
                        ?.also { owner.decoder = it }
                    decoder?.accept(chunk.bytes)?.model.equals("UM980", ignoreCase = true)
                }.getOrElse {
                    owner.overflow.set(true)
                    false
                }
                if (verified && current.get() === owner) owner.verified.set(true)
            }
        } finally {
            draining.set(false)
            if (queue.isNotEmpty()) dispatch()
        }
    }

    override fun close() {
        closed.set(true)
        current.set(null)
        while (queue.poll() != null) pending.decrementAndGet()
    }

    private companion object {
        const val MAX_PENDING = 16
        const val MAX_CHUNK_BYTES = 16 * 1024
    }
}
