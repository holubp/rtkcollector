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
    private class Attempt(val generation: Long, val id: Long, val firstOffset: Long,
        val streamPolicy: ReceiverStreamPolicy?) {
        val overflow = AtomicBoolean()
        val verifiedAt = AtomicReference<Long?>()
        // These fields are confined to the drain task.
        var nextOffset = firstOffset
        var lastReceipt = Long.MIN_VALUE
        var decoder: FirmwareProtocol? = null
        var stream: ExpectedReceiverStream? = null
    }

    private data class Chunk(val owner: Attempt, val admission: RxAdmission, val receivedMs: Long, val bytes: ByteArray)

    private val current = AtomicReference<Attempt?>()
    private val closed = AtomicBoolean()
    private val pending = AtomicInteger()
    private val draining = AtomicBoolean()
    private val queue = ConcurrentLinkedQueue<Chunk>()

    fun arm(generation: Long, attempt: Long, firstOffset: Long, streamPolicy: ReceiverStreamPolicy? = null) {
        if (closed.get() || firstOffset < 0 || attempt <= 0) return
        val next = Attempt(generation, attempt, firstOffset, streamPolicy)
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
            admission.rxStart < owner.firstOffset || owner.overflow.get() || owner.verifiedAt.get() != null) return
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

    fun proofFor(attempt: Long): RateProof =
        if (proofAt(attempt) != null) RateProof.VERIFIED else RateProof.INCONCLUSIVE

    fun proofAt(attempt: Long): Long? {
        val owner = current.get() ?: return null
        if (owner.id != attempt || owner.overflow.get()) return null
        return owner.verifiedAt.get()?.takeIf { current.get() === owner && !owner.overflow.get() }
    }

    fun hasVerificationGap(attempt: Long): Boolean =
        pending.get() != 0 || draining.get() ||
            (current.get()?.let { it.id != attempt || it.overflow.get() } ?: true)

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
                if (current.get() !== owner || owner.overflow.get() || owner.verifiedAt.get() != null) return@repeat
                if (chunk.admission.rxStart != owner.nextOffset || chunk.receivedMs < owner.lastReceipt) {
                    owner.overflow.set(true)
                    return@repeat
                }
                owner.nextOffset = chunk.admission.rxEnd
                owner.lastReceipt = chunk.receivedMs
                val verified = runCatching {
                    if (owner.streamPolicy != null) {
                        val stream = owner.stream ?: ExpectedReceiverStream(family, owner.streamPolicy).also { owner.stream = it }
                        stream.accept(chunk.bytes)
                    } else {
                        val decoder = owner.decoder ?: FirmwareProtocol.forFamily(family)?.takeIf { it.unicore }
                            ?.also { owner.decoder = it }
                        decoder?.accept(chunk.bytes)?.model.equals("UM980", ignoreCase = true)
                    }
                }.getOrElse {
                    owner.overflow.set(true)
                    false
                }
                if (verified && current.get() === owner) owner.verifiedAt.set(chunk.receivedMs)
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
