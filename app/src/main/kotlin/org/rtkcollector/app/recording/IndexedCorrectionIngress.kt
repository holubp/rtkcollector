package org.rtkcollector.app.recording

import java.util.concurrent.atomic.AtomicLong
import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.capture.RxAdmission
import org.rtkcollector.core.rtklib.RtklibInputChunk
import org.rtkcollector.core.session.CorrectionInputIntegrity
import org.rtkcollector.core.session.CorrectionSegmentIndex
import org.rtkcollector.core.session.FrameRange
import org.rtkcollector.core.session.InputCursor
import org.rtkcollector.core.session.LiveCorrectionExtent
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.core.session.StreamFingerprint
import org.rtkcollector.core.session.StreamFingerprintAccumulator

internal data class OmittedCorrectionTransition(
    val generation: Long,
    val sourceRef: String,
    val phase: String,
    val cursor: InputCursor,
)

/** Owned by correction intake. The USB reader never acquires this monitor or calls a writer here. */
internal class IndexedCorrectionIngress(
    private val rover: RoverAdmission,
    private val retainInputs: Boolean,
    private val appendCorrection: (ByteArray) -> Unit,
    private val appendBoundary: (String) -> Unit,
    private val observeCorrection: (Int) -> Unit = {},
    private val observeOmittedTransition: (OmittedCorrectionTransition) -> Unit = {},
) {
    private data class Dial(val generation: Long, val sourceRef: String, val decisionAt: InputCursor? = null)
    private class RoverDispatch(val generation: Long) {
        val pending = ArrayDeque<RtklibInputChunk>()
        var bytes = 0
        var gapBeforeNext = false
        var ready = false
    }

    // Not the journal monitor. An advisory callback may park data while a disk write is blocked.
    private val roverDispatchLock = Any()
    private var roverDispatch: RoverDispatch? = null
    private val roverDrops = AtomicLong()

    private val correctionHash = StreamFingerprintAccumulator()
    private val indexHash = StreamFingerprintAccumulator()
    private val index = if (!retainInputs) null else CorrectionSegmentIndex { record ->
        appendBoundary(record)
        indexHash.appended(record.toByteArray(Charsets.US_ASCII))
    }
    private var dial: Dial? = null
    private var nextGeneration = 0L
    private var correctionEnd = 0L
    private var poisoned = false
    private var sealed = false
    private var attached: Long? = null
    @Volatile private var admitted: Long? = null
    private val sourceEpochs = mutableMapOf<String, Long>()

    @Synchronized
    fun lastObservationEpoch(sourceRef: String): Long? = sourceEpochs[sourceRef]

    @Synchronized
    fun rememberObservation(sourceRef: String, generation: Long, epochUtcMs: Long) {
        if (admitted != generation || sealed || poisoned) return
        val previous = sourceEpochs[sourceRef]
        if (previous == null || epochUtcMs > previous) sourceEpochs[sourceRef] = epochUtcMs
    }

    @Synchronized
    fun begin(sourceRef: String): Long {
        check(dial == null && !poisoned && !sealed) { "Correction intake cannot begin a connection." }
        val generation = Math.addExact(nextGeneration, 1)
        nextGeneration = generation
        protect { index?.begin(generation, sourceRef, cursor()) }
        dial = Dial(generation, sourceRef).also { reportOmission(it, "begin", cursor()) }
        return generation
    }

    @Synchronized
    fun payload(generation: Long, bytes: ByteArray): FrameRange? {
        if (poisoned || sealed || bytes.isEmpty() || dial?.generation != generation) return null
        val start = correctionEnd
        correctionEnd = Math.addExact(start, bytes.size.toLong())
        observeCorrection(bytes.size)
        if (retainInputs) protect {
            appendCorrection(bytes)
            correctionHash.appended(bytes)
        }
        return FrameRange(start, correctionEnd)
    }

    @Synchronized
    fun decide(generation: Long, decision: SegmentDecision, publish: Boolean = true) {
        val active = dial?.takeIf { it.generation == generation && it.decisionAt == null }
        check(!poisoned && !sealed && active != null) { "Correction decision no longer owns the connection." }
        val attaches = decision is SegmentDecision.Admit
        if (attaches) synchronized(roverDispatchLock) { roverDispatch = RoverDispatch(generation) }
        val rx = if (attaches) rover.transition(null, generation) else rover.observedEnd()
        try {
            val at = InputCursor(rx, correctionEnd)
            protect { index?.decide(generation, decision, at) }
            dial = active.copy(decisionAt = at)
            if (!attaches || publish) reportOmission(active, when (decision) {
                is SegmentDecision.Admit -> "admit"
                SegmentDecision.Reject -> "reject"
                SegmentDecision.Cancel -> "cancel"
            }, at)
            if (attaches) {
                attached = generation
                if (publish) admitted = generation
            }
        } catch (failure: Exception) {
            if (attaches) {
                synchronized(roverDispatchLock) { roverDispatch = null }
                rover.transition(generation, null)
            }
            throw failure
        }
    }

    @Synchronized
    fun publish(generation: Long) {
        check(attached == generation && !poisoned && !sealed) { "Correction connection no longer owns admission." }
        if (admitted == generation) return
        admitted = generation
        dial?.takeIf { it.generation == generation }?.let { active ->
            active.decisionAt?.let { reportOmission(active, "admit", it) }
        }
    }

    @Synchronized
    fun end(generation: Long, cancelled: Boolean = false, liveExtent: LiveCorrectionExtent? = null) {
        val current = dial?.takeIf { it.generation == generation } ?: return
        val abandonedAdmission = attached == generation && admitted != generation
        val detached = if (attached == generation) {
            admitted = null
            synchronized(roverDispatchLock) { roverDispatch = null }
            attached = null
            rover.transition(generation, null)
        } else rover.observedEnd()
        try {
            if (!poisoned) protect {
                val at = InputCursor(detached, correctionEnd)
                if (abandonedAdmission) index?.cancelUnpublishedAdmission(generation, at)
                else if (current.decisionAt == null) index?.decide(generation,
                    if (cancelled) SegmentDecision.Cancel else SegmentDecision.Reject, at)
                index?.end(generation, at, liveExtent)
                if (abandonedAdmission || current.decisionAt == null)
                    reportOmission(current, if (abandonedAdmission || cancelled) "cancel" else "reject", at)
                reportOmission(current, "end", at)
            }
        } finally {
            dial = null
        }
    }

    fun permits(admission: RxAdmission): Boolean =
        admission.correctionGeneration?.let { it == admitted } == true

    fun acceptedGeneration(): Long? = admitted

    fun droppedRoverBytes(): Long = roverDrops.get()

    fun offerRover(admission: RxAdmission, chunk: RtklibInputChunk, dispatch: (Long, RtklibInputChunk) -> Unit): Unit =
        synchronized(roverDispatchLock) {
            val owner = roverDispatch?.takeIf { it.generation == admission.correctionGeneration } ?: return@synchronized
            if (!owner.ready) {
                if (owner.gapBeforeNext || owner.pending.size == MAX_PENDING_ROVER_READS ||
                    chunk.bytes.size > MAX_PENDING_ROVER_BYTES - owner.bytes) {
                    owner.gapBeforeNext = true
                    roverDrops.addAndGet(chunk.bytes.size.toLong())
                } else {
                    owner.pending.addLast(chunk)
                    owner.bytes += chunk.bytes.size
                }
            } else if (admitted == owner.generation) {
                val next = if (owner.gapBeforeNext) chunk.copy(mockGapBefore = true) else chunk
                owner.gapBeforeNext = false
                dispatch(owner.generation, next)
            }
        }

    /** Called after the accepted owner's first correction bytes are queued at the solver. */
    fun primeRover(generation: Long, dispatch: (Long, RtklibInputChunk) -> Unit) =
        synchronized(roverDispatchLock) {
            val owner = roverDispatch?.takeIf { it.generation == generation } ?: return@synchronized
            if (admitted != generation || owner.ready) return@synchronized
            while (owner.pending.isNotEmpty()) dispatch(generation, owner.pending.removeFirst())
            owner.bytes = 0
            owner.ready = true
        }

    @Synchronized
    fun correctionOffset(): Long = correctionEnd

    @Synchronized
    fun readyForConnection(): Boolean = dial == null && !poisoned && !sealed

    @Synchronized
    fun finish(roverFingerprint: StreamFingerprint): CorrectionInputIntegrity? {
        check(dial == null && admitted == null) { "Correction connection still owns recording inputs." }
        sealed = true
        if (!retainInputs || poisoned) return null
        return CorrectionInputIntegrity(roverFingerprint, correctionHash.finish(), indexHash.finish())
    }

    private fun cursor(): InputCursor = InputCursor(rover.observedEnd(), correctionEnd)

    private fun reportOmission(dial: Dial, phase: String, at: InputCursor) {
        if (!retainInputs) observeOmittedTransition(OmittedCorrectionTransition(dial.generation, dial.sourceRef, phase, at))
    }

    private inline fun <T> protect(action: () -> T): T = try {
        action()
    } catch (failure: Exception) {
        poisoned = true
        throw failure
    }

    private companion object {
        const val MAX_PENDING_ROVER_READS = 64
        const val MAX_PENDING_ROVER_BYTES = 128 * 1024
    }
}
