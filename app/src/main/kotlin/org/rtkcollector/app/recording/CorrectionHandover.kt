package org.rtkcollector.app.recording

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.rtkcollector.core.correction.CorrectionDialLifecycle
import org.rtkcollector.core.correction.CorrectionProbe
import org.rtkcollector.core.correction.CorrectionStatus
import org.rtkcollector.core.correction.NtripConnectionState
import org.rtkcollector.core.correction.NtripFailureKind
import org.rtkcollector.core.correction.NtripRuntimeSnapshot
import org.rtkcollector.core.correction.NtripRuntimeState
import org.rtkcollector.core.correction.ProbeResult
import org.rtkcollector.core.correction.RoverEpoch
import org.rtkcollector.core.session.FrameRange
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.core.session.LiveCorrectionExtent

/** Bridges a tentative socket worker and the service coordinator waiting for one answer. */
internal class LiveCorrectionAttempt(
    private val publishProof: (Long, ProbeResult.Verified) -> Boolean,
) {
    private val completed = CountDownLatch(1)
    @Volatile private var succeeded = false
    @Volatile private var finished = false
    @Volatile private var recoveryRefused = false

    fun needsProof() = !succeeded
    fun accepted() = succeeded
    fun permitsOrdinaryRecovery() = !recoveryRefused

    @Synchronized
    fun accept(generation: Long, proof: ProbeResult.Verified): Boolean {
        if (finished) return false
        succeeded = publishProof(generation, proof)
        finished = true
        completed.countDown()
        return succeeded
    }

    fun observe(snapshot: NtripRuntimeSnapshot) {
        if (snapshot.state == NtripRuntimeState.AUTH_ERROR || snapshot.state == NtripRuntimeState.TLS_ERROR)
            recoveryRefused = true
        if (snapshot.state in setOf(NtripRuntimeState.STOPPED, NtripRuntimeState.AUTH_ERROR,
                NtripRuntimeState.TLS_ERROR, NtripRuntimeState.NETWORK_ERROR)) cancel()
    }

    @Synchronized
    fun cancel() {
        finished = true
        completed.countDown()
    }

    @Synchronized
    fun cancelAndCheckAccepted(): Boolean {
        cancel()
        return succeeded
    }

    fun await(timeoutMs: Long): Boolean =
        completed.await(timeoutMs, TimeUnit.MILLISECONDS) && succeeded
}

/** One synchronous socket worker. The session owns the ingress across replacement workers. */
internal class CorrectionHandoverDial(
    private val sourceRef: String,
    private val ingress: IndexedCorrectionIngress,
    private val elapsed: () -> Long,
    private val utc: () -> Long,
    private val roverEpoch: () -> RoverEpoch?,
    private val mayDial: () -> Boolean,
    private val sessionCurrent: () -> Boolean,
    private val probeRequired: () -> Boolean,
    private val maxCorrectionAgeMs: Long,
    private val commit: (Long, ProbeResult.Verified?) -> Boolean,
    private val retire: (Long) -> Unit,
    private val deliver: (Long, ByteArray) -> Boolean,
    private val onState: (Long, CorrectionStatus) -> Unit,
    private val expectedStationId: Int? = null,
    private val withDialAuthority: ((() -> Boolean) -> Boolean)? = null,
    private val onAcceptedPayload: (generation: Long, elapsedMillis: Long) -> Unit = { _, _ -> },
    private val onPhysicalOutcome: (generation: Long, failure: NtripFailureKind?, elapsedMillis: Long) -> Unit = { _, _, _ -> },
    private val onCommitted: (generation: Long) -> Unit = {},
) : CorrectionDialLifecycle {
    private class Dial(val generation: Long, val probe: CorrectionProbe?, var live: LiveCorrectionExtent? = null)

    @Volatile private var current: Dial? = null

    override fun beginDial(): Long {
        check(current == null && sessionCurrent() && mayDial()) { "Correction connection is no longer authorized." }
        val startedAt = if (probeRequired()) elapsed().also {
            require(it >= 0L && maxCorrectionAgeMs >= 0L) { "Correction proof clock is unavailable." }
        } else null
        val generation = ingress.begin(sourceRef)
        val probe = startedAt?.let {
            CorrectionProbe(generation, it, maxCorrectionAgeMs, expectedStationId,
                lastAcceptedEpochUtcMs = ingress.lastObservationEpoch(sourceRef))
        }
        current = Dial(generation, probe)
        return generation
    }

    override fun onStatus(generation: Long, status: CorrectionStatus) {
        val dial = current?.takeIf { it.generation == generation } ?: return
        if (!sessionCurrent()) return
        if (status.state == NtripConnectionState.STREAMING && dial.live == null) {
            if (dial.probe != null) return // Accepted headers are not sufficient for a switch.
            admit(dial, null)
        }
        onState(generation, status)
    }

    override fun onPayload(generation: Long, bytes: ByteArray) {
        val dial = current?.takeIf { it.generation == generation } ?: return
        val range = ingress.payload(generation, bytes) ?: return
        if (!sessionCurrent()) return
        if (dial.live != null) {
            emitSuffix(dial, range.start, range.endExclusive, bytes)
            return
        }
        val probe = checkNotNull(dial.probe)
        when (val result = probe.accept(generation, range.start, bytes, elapsed(), utc(), roverEpoch())) {
            ProbeResult.Waiting -> Unit
            is ProbeResult.Failed -> throw ProbeFailed(result.reason)
            is ProbeResult.Verified -> {
                if (!probe.stillEligible(result, elapsed(), utc(), roverEpoch())) {
                    throw ProbeFailed(ProbeResult.Reason.INVALID_CLOCK)
                }
                admit(dial, result)
                if (sessionCurrent()) onState(generation, CorrectionStatus(NtripConnectionState.STREAMING))
                for (frame in result.admittedFrames) {
                    if (!emit(dial, frame.bytes, countsAsProgress = false)) return
                    val live = checkNotNull(dial.live)
                    dial.live = live.copy(probeFrames = live.probeFrames + 1)
                }
                // The proof completed in this chunk; earlier excluded raw bytes never enter the router.
                val suffix = result.resumeAt - range.start
                check(suffix in 0..bytes.size.toLong()) { "Correction proof resumed outside its owning chunk." }
                if (suffix < bytes.size) emitSuffix(dial, result.resumeAt, range.endExclusive,
                    bytes.copyOfRange(suffix.toInt(), bytes.size))
            }
        }
    }

    override fun onOutcome(generation: Long, failure: NtripFailureKind?) {
        if (current?.generation == generation && sessionCurrent()) onPhysicalOutcome(generation, failure, elapsed())
    }

    private fun admit(dial: Dial, proof: ProbeResult.Verified?) {
        check(sessionCurrent() && mayDial()) { "Correction admission is no longer authorized." }
        val resume = proof?.resumeAt ?: ingress.correctionOffset()
        ingress.decide(dial.generation, SegmentDecision.Admit(
            proof?.admittedFrames?.map { FrameRange(it.start, it.endExclusive) }.orEmpty(),
            resume,
        ), publish = false)
        val release = {
            if (!sessionCurrent() ||
                (proof != null && !checkNotNull(dial.probe).stillEligible(proof, elapsed(), utc(), roverEpoch())) ||
                !commit(dial.generation, proof)
            ) false else {
                ingress.publish(dial.generation)
                true
            }
        }
        check(withDialAuthority?.invoke(release) ?: (mayDial() && release())) {
            "Correction admission expired or was cancelled."
        }
        if (proof != null) ingress.rememberObservation(sourceRef, dial.generation, proof.epochUtcMs)
        dial.live = LiveCorrectionExtent(0, resume)
        if (sessionCurrent() && ingress.acceptedGeneration() == dial.generation) {
            runCatching { onCommitted(dial.generation) }
        }
    }

    private fun emit(dial: Dial, bytes: ByteArray, countsAsProgress: Boolean = true): Boolean {
        fun accepted() = sessionCurrent() && current === dial && ingress.acceptedGeneration() == dial.generation
        if (!accepted()) return false
        // The ingress has accepted these bytes; USB transmit and solver delivery can fail independently.
        if (countsAsProgress && bytes.isNotEmpty()) runCatching { onAcceptedPayload(dial.generation, elapsed()) }
        return accepted() && deliver(dial.generation, bytes)
    }

    private fun emitSuffix(dial: Dial, start: Long, end: Long, bytes: ByteArray) {
        val live = checkNotNull(dial.live)
        if (live.suffixEnd == start && emit(dial, bytes)) dial.live = live.copy(suffixEnd = end)
    }

    override fun endDial(generation: Long) {
        val dial = current?.takeIf { it.generation == generation } ?: return
        current = null
        try {
            ingress.end(generation, cancelled = !sessionCurrent(), liveExtent = dial.live)
        } finally {
            // End must not complete if a journal or previous receiver/solver dispatch still owns input.
            retire(dial.generation)
        }
    }

    class ProbeFailed(val reason: ProbeResult.Reason) : IllegalStateException("Correction stream proof failed: ${reason.name}.")
}
