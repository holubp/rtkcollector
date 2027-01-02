package org.rtkcollector.app.recording

import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.capture.RxAdmission
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal enum class ProvisionalRetryEvidence {
    FRESH, PENDING, NONE;

    fun keepsHandle(now: Long, deadline: Long): Boolean =
        this == FRESH || this == PENDING && now < deadline
}

/** One physical handle; wait runs on its initialization owner, not its reader. */
internal class ProvisionalReceiverProof(
    family: String,
    private val generation: Long,
    private val admission: RoverAdmission,
    executor: Executor,
    private val elapsedMs: () -> Long,
    private val delay: (Long) -> Boolean,
    framingFence: ReceiverFramingFence = ReceiverFramingFence(),
    private val authorityHasGap: () -> Boolean = { false },
) : AutoCloseable {
    private val tap = ReceiverVerificationTap(family, executor, framingFence = framingFence)
    private val token = AtomicLong(0)
    private data class Handoff(val appliedThrough: Long, val expiresAt: Long, val sealedThrough: Long? = null)
    private val handoff = AtomicReference<Handoff?>()
    private var sequence = 0L // Initialization owner only.

    fun readToken(): Long = token.get().let {
        when {
            it > 0 -> it
            it == CLOSED || it == 0L -> 0L
            else -> -it
        }
    }

    fun proofAt(attempt: Long): Long? =
        tap.proofAt(attempt).takeIf { attempt > 0 && token.get() == attempt }

    fun witness(attempt: Long): ReceiverVerificationTap.Proof? =
        tap.witness(attempt).takeIf { attempt > 0 && token.get() == attempt }

    fun retryEvidence(maxAgeMs: Long, afterFaultOffset: Long, receivedBefore: Long? = null): ProvisionalRetryEvidence {
        val attempt = token.get()
        if (attempt <= 0) return ProvisionalRetryEvidence.NONE
        val through = admission.observedEnd()
        val progress = tap.retryProgress(attempt, afterFaultOffset.takeIf { receivedBefore != null })
            ?.takeIf { token.get() == attempt }
            ?: return ProvisionalRetryEvidence.NONE
        // Admission can advance while initialization waits. An unchecked later
        // read does not invalidate a timely, already checked prefix.
        val requiredThrough = if (receivedBefore == null) through else minOf(through, progress.checkedThrough)
        if (progress.proof?.eligible(requiredThrough, maxAgeMs, afterFaultOffset, receivedBefore) == true)
            return ProvisionalRetryEvidence.FRESH
        val fault = maxOf(afterFaultOffset, progress.checkedFaultAfter)
        return if (progress.checkedThrough < through || progress.pendingFrameStart?.let { it >= fault } == true)
            ProvisionalRetryEvidence.PENDING else ProvisionalRetryEvidence.NONE
    }

    fun awaitPromotion(initialAttempt: Long, policy: ReceiverStreamPolicy, faultOffset: () -> Long,
        current: () -> Boolean, hasRetryWindow: () -> Boolean = { false },
        onContinuityLost: () -> Unit): Pair<Long, Long>? {
        var attempt = initialAttempt
        while (current() && attempt > 0 && token.get() == attempt) {
            if (await(attempt, PROMOTION_WAIT_MS, current) == RateProof.VERIFIED) {
                val through = preparePromotion(attempt, policy.silenceMs, faultOffset(), hasRetryWindow(), current)
                if (through != null) return attempt to through
            }
            if (current() && token.get() == attempt && attemptFailed(attempt)) {
                onContinuityLost()
                attempt = arm(policy)
            }
            // The watchdog bounds how long the same handle can wait on an intact
            // decoder; do not throw away a partial frame on each initializer poll.
        }
        return null
    }

    /** Wait on the initializer, against a fixed prefix, without delaying USB input. */
    fun preparePromotion(attempt: Long, maxAgeMs: Long, afterFaultOffset: Long = -1L,
        retryWindow: Boolean = false, current: () -> Boolean): Long? {
        val through = admission.observedEnd()
        val started = elapsedMs()
        while (current() && token.get() == attempt && !tap.attemptFailed(attempt)) {
            val witness = tap.retryProgress(attempt, afterFaultOffset.takeIf { retryWindow })?.proof
            val requiredThrough = if (retryWindow && witness != null) minOf(through, witness.checkedThrough) else through
            if (witness?.eligible(requiredThrough, maxAgeMs, afterFaultOffset) == true) return requiredThrough
            val remaining = PROMOTION_WAIT_MS - (elapsedMs() - started)
            if (remaining <= 0 || !delay(minOf(POLL_MS, remaining))) break
        }
        return null
    }

    /** Claim once while the service still owns the handle promotion fence. Never wait here. */
    fun claim(attempt: Long, maxAgeMs: Long, through: Long = admission.observedEnd(),
        afterFaultOffset: Long = -1L, keepPositionHandoff: Boolean = false,
        receivedBefore: Long? = null): ReceiverVerificationTap.Proof? {
        if (attempt <= 0 || token.get() != attempt) return null
        val witness = tap.retryProgress(attempt, afterFaultOffset.takeIf { receivedBefore != null })?.proof
            ?.takeIf { it.eligible(through, maxAgeMs, afterFaultOffset, receivedBefore) } ?: return null
        if (!token.compareAndSet(attempt, -attempt)) return null
        // Stream proof may be earlier than this claim. Position proof must cover
        // the cursor at the claim's handoff, including a concurrent admission.
        val positionThrough = admission.observedEnd()
        val positionsReady = witness.checkedThrough >= positionThrough &&
            witness.pendingFrameStart?.let { it < positionThrough } != true
        if (keepPositionHandoff) {
            val applied = if (positionsReady) witness.checkedThrough else -1L
            handoff.set(Handoff(applied, elapsedMs() + POSITION_HANDOFF_MS))
        } else {
            close()
        }
        return if (positionsReady) witness else witness.copy(positions = emptyList())
    }

    private fun ReceiverVerificationTap.Proof.eligible(through: Long, maxAgeMs: Long, afterFaultOffset: Long,
        receivedBefore: Long? = null): Boolean =
        checkedThrough >= through && latestFrameStart >= maxOf(afterFaultOffset, checkedFaultAfter) &&
            elapsedMs() - latestReceivedMs in 0 until maxAgeMs &&
            (receivedBefore == null || recoveryReceivedMs(afterFaultOffset) < receivedBefore)

    fun attemptFailed(attempt: Long): Boolean = tap.attemptFailed(attempt)

    fun hasPositionHandoff(): Boolean = handoff.get() != null

    fun offer(attempt: Long, admitted: RxAdmission, receivedMs: Long, bytes: ByteArray) {
        if (acceptsRead(attempt, admitted, receivedMs)) tap.offer(attempt, admitted, receivedMs, bytes)
    }

    fun offerChecked(read: CheckedReceiverRead) {
        val last = read.lastRead
        if (acceptsRead(last.proofToken, read.admission, last.elapsedMs)) tap.offerChecked(last.proofToken, read)
    }

    private fun acceptsRead(attempt: Long, admitted: RxAdmission, receivedMs: Long): Boolean {
        if (attempt <= 0 || readToken() != attempt) return false
        val activeHandoff = handoff.get()
        if (activeHandoff != null && receivedMs >= activeHandoff.expiresAt) return false
        val sealed = activeHandoff?.sealedThrough
        return sealed == null || admitted.rxStart - sealed < MAX_POSITION_TAIL_BYTES
    }

    /** Called by the reader before its first ordinary read. No verifier work or wait here. */
    fun sealPositionHandoff() {
        val current = handoff.get() ?: return
        if (current.sealedThrough == null) {
            handoff.compareAndSet(current, current.copy(sealedThrough = admission.observedEnd()))
        }
    }

    /** Consumed by the health owner, never by the raw reader. */
    fun takePositionHandoff(): List<ReceiverVerificationTap.Position> {
        val current = handoff.get() ?: return emptyList()
        val attempt = -token.get()
        if (attempt <= 0 || tap.attemptFailed(attempt)) {
            close()
            return emptyList()
        }
        val expired = elapsedMs() >= current.expiresAt
        val through = current.sealedThrough
        val proof = through?.let { end -> tap.witness(attempt)?.takeIf { it.checkedThrough >= end } }
        if (proof == null || through == null) {
            if (expired) close()
            return emptyList()
        }
        // Continue only to finish a candidate already started on the provisional
        // side. Newly started live frames belong to the normal advisory parser.
        if (proof.pendingFrameStart?.let { it < through } == true) {
            // A pre-seal partial frame may invalidate a deferred fix. Exhausting
            // the handoff budget ends this advisory, not the live receiver stream.
            if (expired || proof.checkedThrough - through >= MAX_POSITION_TAIL_BYTES) close()
            return emptyList()
        }
        if (!handoff.compareAndSet(current, null)) return emptyList()
        close()
        return proof.positions.filter { it.completedReadEnd > current.appliedThrough && it.frameStart < through }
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
        return awaitProof(attempt, elapsedMs() + timeoutMs, null, current)
    }

    /** A probe's reply must be complete within its budget, even if polling or decoding runs late. */
    fun awaitProbe(attempt: Long, receivedBefore: Long, current: () -> Boolean): RateProof =
        awaitProof(attempt, receivedBefore, receivedBefore, current)

    private fun awaitProof(attempt: Long, deadline: Long, receivedBefore: Long?, current: () -> Boolean): RateProof {
        if (attempt <= 0) return RateProof.INCONCLUSIVE
        while (current() && token.get() == attempt) {
            val receipt = tap.proofAt(attempt)
            if (receipt != null && (receivedBefore == null || receipt < receivedBefore)) {
                return if (current() && token.get() == attempt) RateProof.VERIFIED else RateProof.INCONCLUSIVE
            }
            val remaining = deadline - elapsedMs()
            if (remaining <= 0) {
                return if (tap.hasVerificationGap(attempt) || authorityHasGap()) RateProof.INCONCLUSIVE else RateProof.ABSENT
            }
            if (!delay(minOf(POLL_MS, remaining))) break
        }
        return RateProof.INCONCLUSIVE
    }

    override fun close() {
        token.set(CLOSED)
        handoff.set(null)
        tap.close()
    }

    private companion object {
        const val POLL_MS = 20L
        const val PROMOTION_WAIT_MS = 500L
        const val POSITION_HANDOFF_MS = 2_000L
        const val MAX_POSITION_TAIL_BYTES = 65_535L + 8L // Largest framed UBX message.
        const val CLOSED = Long.MIN_VALUE
        const val MAX_WAIT_MS = 300_000L
    }
}

/** Advisory consumer state, confined to the current receiver's read fence. */
internal class LiveReceiverPositionOrder {
    private val latest = mutableMapOf<String, Long>()

    fun observe(source: String, completedReadEnd: Long) {
        if (source !in SOURCES) return
        if (completedReadEnd > (latest[source] ?: -1L)) latest[source] = completedReadEnd
    }

    fun observedSources(): Set<String> = latest.keys

    fun supersedes(report: ReceiverVerificationTap.Position): Boolean =
        (latest[report.source] ?: -1L) >= report.completedReadEnd

    private companion object {
        val SOURCES = setOf("UM980-BESTNAV", "UBX-NAV-PVT", "NMEA-GGA")
    }
}
