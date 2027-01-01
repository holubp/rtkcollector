package org.rtkcollector.app.recording

import org.rtkcollector.app.receiver.FirmwareProtocol
import org.rtkcollector.core.capture.RxAdmission
import org.rtkcollector.core.solution.SolutionCandidate
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal enum class RateProof { VERIFIED, ABSENT, INCONCLUSIVE }

/** Single RX producer, with decoding confined to a serial, non-inline executor. */
internal class ReceiverVerificationTap(
    private val family: String,
    private val worker: Executor,
    private val continuous: Boolean = false,
) : AutoCloseable {
    data class Progress(val end: Long, val receivedMs: Long, val validStart: Long, val validEnd: Long,
        val validMs: Long, val gap: Long, val invalidStart: Long, val invalidSinceMs: Long?,
        val recoveryFix: RecoveryFix?)
    data class Proof(val receivedMs: Long, val fix: SolutionCandidate?)
    data class RecoveryFix(val afterOffset: Long, val receivedMs: Long, val candidate: SolutionCandidate)

    private class Attempt(val generation: Long, val id: Long, val firstOffset: Long,
        val streamPolicy: ReceiverStreamPolicy?) {
        val overflow = AtomicBoolean()
        val proof = AtomicReference<Proof?>()
        val progress = AtomicReference<Progress?>()
        // These fields are confined to the drain task.
        var nextOffset = firstOffset
        var lastReceipt = Long.MIN_VALUE
        var decoder: FirmwareProtocol? = null
        var stream: ExpectedReceiverStream? = null
        var firstOpaqueReceipt: Long? = null
        var validStart = Long.MIN_VALUE
        var validEnd = firstOffset
        var validMs = Long.MIN_VALUE
        var gap = 0L
        var pendingFix: SolutionCandidate? = null
        var recoveryFix: RecoveryFix? = null
        var invalidStart = firstOffset
        var invalidSinceMs: Long? = null
    }

    private data class Chunk(val owner: Attempt, val admission: RxAdmission, val receivedMs: Long, val bytes: ByteArray)

    private val current = AtomicReference<Attempt?>()
    private val closed = AtomicBoolean()
    private val pending = AtomicInteger()
    private val draining = AtomicBoolean()
    private val queue = ConcurrentLinkedQueue<Chunk>()
    private val capacity = if (continuous) 128 else 16
    @Volatile private var recoveryPositionAfter: Long? = null

    fun captureRecoveryPosition(afterOffset: Long?) { recoveryPositionAfter = afterOffset }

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
            admission.rxStart < owner.firstOffset ||
            (!continuous && (owner.overflow.get() || owner.proof.get() != null))) return
        if (bytes.size !in 1..MAX_CHUNK_BYTES || admission.rxEnd - admission.rxStart != bytes.size.toLong()) {
            owner.overflow.set(true)
            return
        }
        if (pending.incrementAndGet() > capacity) {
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

    fun proofAt(attempt: Long): Long? = witness(attempt)?.receivedMs

    fun witness(attempt: Long): Proof? {
        val owner = current.get() ?: return null
        if (owner.id != attempt || owner.overflow.get()) return null
        return owner.proof.get()?.takeIf { current.get() === owner && !owner.overflow.get() }
    }

    fun hasVerificationGap(attempt: Long): Boolean =
        pending.get() != 0 || draining.get() ||
            (current.get()?.let { it.id != attempt || it.overflow.get() } ?: true)

    fun attemptFailed(attempt: Long): Boolean =
        current.get()?.let { it.id != attempt || it.overflow.get() } ?: true

    fun progress(): Progress? = current.get()?.takeUnless { it.overflow.get() }?.progress?.get()
    fun droppedInput(): Boolean = current.get()?.overflow?.get() == true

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
            repeat(capacity) {
                val chunk = queue.poll() ?: return
                pending.decrementAndGet()
                val owner = chunk.owner
                if (current.get() !== owner ||
                    (!continuous && (owner.overflow.get() || owner.proof.get() != null))) return@repeat
                // A read already in flight at arm time is deliberately excluded.
                // Start with an empty framer at the first read tagged by this attempt.
                if (!continuous && owner.lastReceipt == Long.MIN_VALUE) owner.nextOffset = chunk.admission.rxStart
                if (chunk.admission.rxStart != owner.nextOffset || chunk.receivedMs < owner.lastReceipt) {
                    if (!continuous || chunk.receivedMs < owner.lastReceipt) {
                        owner.overflow.set(true)
                        return@repeat
                    }
                    owner.stream = null
                    owner.validStart = Long.MIN_VALUE
                    owner.validEnd = chunk.admission.rxStart
                    owner.validMs = Long.MIN_VALUE
                    owner.invalidSinceMs = null
                    owner.recoveryFix = null
                    owner.gap++
                    owner.overflow.set(false)
                }
                owner.nextOffset = chunk.admission.rxEnd
                val match = runCatching {
                    if (owner.streamPolicy?.opaque == true) {
                        val window = org.rtkcollector.core.capture.RecordingHealthMonitor.DEFAULT_RECEIVER_STALL_MILLIS
                        if (owner.firstOpaqueReceipt == null || chunk.receivedMs - owner.lastReceipt >= window) {
                            owner.firstOpaqueReceipt = chunk.receivedMs
                        }
                        0.takeIf { chunk.receivedMs - checkNotNull(owner.firstOpaqueReceipt) >= window }
                    } else if (owner.streamPolicy != null) {
                        val stream = owner.stream ?: ExpectedReceiverStream(family, owner.streamPolicy).also { owner.stream = it }
                        if (!continuous) stream.lastMatchStart(chunk.bytes, chunk.receivedMs) { owner.pendingFix = it }
                        else {
                            val afterOffset = recoveryPositionAfter
                            if (afterOffset == null || chunk.admission.rxEnd <= afterOffset) {
                                stream.lastMatchStart(chunk.bytes)
                            } else {
                                val startsAt = (afterOffset - chunk.admission.rxStart)
                                    .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                                stream.lastMatchStart(chunk.bytes, chunk.receivedMs, startsAt) { fix ->
                                    owner.recoveryFix = fix?.let { RecoveryFix(afterOffset, chunk.receivedMs, it) }
                                }
                            }
                        }
                    } else {
                        val decoder = owner.decoder ?: FirmwareProtocol.forFamily(family)?.takeIf { it.unicore }
                            ?.also { owner.decoder = it }
                        0.takeIf { decoder?.accept(chunk.bytes)?.model.equals("UM980", ignoreCase = true) }
                    }
                }.getOrElse {
                    owner.overflow.set(true)
                    if (continuous) {
                        owner.stream = null
                        owner.validStart = Long.MIN_VALUE
                        owner.validEnd = owner.nextOffset
                        owner.validMs = Long.MIN_VALUE
                        owner.invalidSinceMs = null
                        owner.recoveryFix = null
                        owner.gap++
                        // Force a new framing interval at the next admitted chunk.
                        owner.nextOffset = -1
                    }
                    null
                }
                if (match != null && current.get() === owner) {
                    if (!continuous) owner.proof.set(Proof(chunk.receivedMs, owner.pendingFix))
                    owner.validStart = chunk.admission.rxStart + match
                    owner.validEnd = owner.nextOffset
                    owner.validMs = chunk.receivedMs
                }
                if (continuous && !owner.overflow.get()) {
                    if (match != null) {
                        owner.invalidSinceMs = null
                        owner.invalidStart = owner.nextOffset
                    } else if (owner.invalidSinceMs == null ||
                        chunk.receivedMs - owner.lastReceipt >= DEFAULT_RECEIVER_STALL_MILLIS) {
                        owner.invalidSinceMs = chunk.receivedMs
                        owner.invalidStart = chunk.admission.rxStart
                    }
                    owner.progress.set(Progress(owner.nextOffset, chunk.receivedMs, owner.validStart, owner.validEnd,
                        owner.validMs, owner.gap, owner.invalidStart, owner.invalidSinceMs,
                        owner.recoveryFix?.takeIf { it.afterOffset == recoveryPositionAfter }))
                }
                owner.lastReceipt = chunk.receivedMs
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
        const val MAX_CHUNK_BYTES = 16 * 1024
        const val DEFAULT_RECEIVER_STALL_MILLIS =
            org.rtkcollector.core.capture.RecordingHealthMonitor.DEFAULT_RECEIVER_STALL_MILLIS
    }
}
