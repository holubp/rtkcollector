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

    fun attemptFailed(attempt: Long): Boolean = tap.attemptFailed(attempt)

    fun offer(attempt: Long, admitted: RxAdmission, receivedMs: Long, bytes: ByteArray) {
        tap.offer(attempt, admitted, receivedMs, bytes)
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
        const val MAX_WAIT_MS = 300_000L
    }
}
