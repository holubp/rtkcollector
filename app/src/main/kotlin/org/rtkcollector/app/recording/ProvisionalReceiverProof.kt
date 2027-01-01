package org.rtkcollector.app.recording

import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.capture.RxAdmission
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

/** One physical handle; wait runs on its initialization owner, not its reader. */
internal class ProvisionalReceiverProof(
    family: String,
    private val generation: Long,
    private val admission: RoverAdmission,
    executor: Executor,
    private val elapsedMs: () -> Long,
    private val delay: (Long) -> Boolean,
) : AutoCloseable {
    private val tap = ReceiverVerificationTap(family, executor)
    private val token = AtomicLong(0)
    private var sequence = 0L // Initialization owner only.

    fun readToken(): Long = token.get().coerceAtLeast(0)

    fun proofAt(attempt: Long): Long? =
        tap.proofAt(attempt).takeIf { attempt > 0 && token.get() == attempt }

    fun witness(attempt: Long): ReceiverVerificationTap.Proof? =
        tap.witness(attempt).takeIf { attempt > 0 && token.get() == attempt }

    /** Wait on the initializer, against a fixed prefix, without delaying USB input. */
    fun preparePromotion(attempt: Long, maxAgeMs: Long, afterFaultOffset: Long = -1L,
        current: () -> Boolean): Long? {
        val through = admission.observedEnd()
        val started = elapsedMs()
        while (current() && token.get() == attempt && !tap.attemptFailed(attempt)) {
            val witness = tap.witness(attempt)
            if (witness != null && witness.checkedThrough >= through) {
                return through.takeIf { witness.eligible(through, maxAgeMs, afterFaultOffset) }
            }
            val remaining = PROMOTION_WAIT_MS - (elapsedMs() - started)
            if (remaining <= 0 || !delay(minOf(POLL_MS, remaining))) break
        }
        return null
    }

    /** Claim once while the service still owns the handle promotion fence. Never wait here. */
    fun claim(attempt: Long, maxAgeMs: Long, through: Long = admission.observedEnd(),
        afterFaultOffset: Long = -1L): ReceiverVerificationTap.Proof? {
        if (attempt <= 0 || !token.compareAndSet(attempt, -1)) return null
        return try {
            tap.witness(attempt)?.takeIf { it.eligible(through, maxAgeMs, afterFaultOffset) }
        } finally {
            tap.close()
        }
    }

    private fun ReceiverVerificationTap.Proof.eligible(through: Long, maxAgeMs: Long, afterFaultOffset: Long): Boolean =
        checkedThrough >= through && latestFrameStart >= afterFaultOffset &&
            elapsedMs() - latestReceivedMs in 0 until maxAgeMs

    fun attemptFailed(attempt: Long): Boolean = tap.attemptFailed(attempt)

    fun offer(attempt: Long, admitted: RxAdmission, receivedMs: Long, bytes: ByteArray) {
        if (token.get() == attempt) tap.offer(attempt, admitted, receivedMs, bytes)
    }

    fun arm(policy: ReceiverStreamPolicy? = null): Long {
        val previous = token.get()
        if (previous < 0 || !token.compareAndSet(previous, 0)) return 0
        val next = ++sequence
        tap.arm(generation, next, admission.observedEnd(), policy)
        return if (token.compareAndSet(0, next)) next else 0
    }

    fun await(attempt: Long, timeoutMs: Long, current: () -> Boolean): RateProof {
        require(timeoutMs in 0..MAX_WAIT_MS)
        if (attempt <= 0) return RateProof.INCONCLUSIVE
        val started = elapsedMs()
        while (current() && token.get() == attempt) {
            if (tap.proofAt(attempt) != null) {
                return if (current() && token.get() == attempt) RateProof.VERIFIED else RateProof.INCONCLUSIVE
            }
            val remaining = timeoutMs - (elapsedMs() - started)
            if (remaining <= 0) return if (tap.hasVerificationGap(attempt)) RateProof.INCONCLUSIVE else RateProof.ABSENT
            if (!delay(minOf(POLL_MS, remaining))) break
        }
        return RateProof.INCONCLUSIVE
    }

    override fun close() {
        token.set(-1)
        tap.close()
    }

    private companion object {
        const val POLL_MS = 20L
        const val PROMOTION_WAIT_MS = 500L
        const val MAX_WAIT_MS = 300_000L
    }
}
