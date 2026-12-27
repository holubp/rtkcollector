package org.rtkcollector.app.recording

import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.capture.RxAdmission
import org.rtkcollector.core.session.CorrectionInputIntegrity
import org.rtkcollector.core.session.CorrectionSegmentIndex
import org.rtkcollector.core.session.FrameRange
import org.rtkcollector.core.session.InputCursor
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.core.session.StreamFingerprint
import org.rtkcollector.core.session.StreamFingerprintAccumulator

/** Owned by correction intake. The USB reader never acquires this monitor or calls a writer here. */
internal class IndexedCorrectionIngress(
    private val rover: RoverAdmission,
    private val retainInputs: Boolean,
    private val appendCorrection: (ByteArray) -> Unit,
    private val appendBoundary: (String) -> Unit,
    private val observeCorrection: (Int) -> Unit = {},
) {
    private data class Dial(val generation: Long, val decided: Boolean = false)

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

    @Synchronized
    fun begin(sourceRef: String): Long {
        check(dial == null && !poisoned && !sealed) { "Correction intake cannot begin a connection." }
        val generation = Math.addExact(nextGeneration, 1)
        nextGeneration = generation
        protect { index?.begin(generation, sourceRef, cursor()) }
        dial = Dial(generation)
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
        check(!poisoned && !sealed && dial == Dial(generation)) { "Correction decision no longer owns the connection." }
        val attaches = decision is SegmentDecision.Admit
        val rx = if (attaches) rover.transition(null, generation) else rover.observedEnd()
        try {
            protect { index?.decide(generation, decision, InputCursor(rx, correctionEnd)) }
            dial = Dial(generation, decided = true)
            if (attaches) {
                attached = generation
                if (publish) admitted = generation
            }
        } catch (failure: Exception) {
            if (attaches) rover.transition(generation, null)
            throw failure
        }
    }

    @Synchronized
    fun publish(generation: Long) {
        check(attached == generation && !poisoned && !sealed) { "Correction connection no longer owns admission." }
        admitted = generation
    }

    @Synchronized
    fun end(generation: Long, cancelled: Boolean = false) {
        val current = dial?.takeIf { it.generation == generation } ?: return
        val abandonedAdmission = attached == generation && admitted != generation
        val detached = if (attached == generation) {
            admitted = null
            attached = null
            rover.transition(generation, null)
        } else rover.observedEnd()
        try {
            if (!poisoned) protect {
                val at = InputCursor(detached, correctionEnd)
                if (!current.decided) index?.decide(generation,
                    if (cancelled) SegmentDecision.Cancel else SegmentDecision.Reject, at)
                index?.end(generation, at)
            }
        } finally {
            dial = null
            if (abandonedAdmission) indexInvalid = true
        }
    }

    fun permits(admission: RxAdmission): Boolean =
        admission.correctionGeneration?.let { it == admitted } == true

    fun acceptedGeneration(): Long? = admitted

    @Synchronized
    fun correctionOffset(): Long = correctionEnd

    @Synchronized
    fun readyForConnection(): Boolean = dial == null && !poisoned && !sealed

    private var indexInvalid = false

    @Synchronized
    fun finish(roverFingerprint: StreamFingerprint): CorrectionInputIntegrity? {
        check(dial == null && admitted == null) { "Correction connection still owns recording inputs." }
        sealed = true
        if (!retainInputs || poisoned || indexInvalid) return null
        return CorrectionInputIntegrity(roverFingerprint, correctionHash.finish(), indexHash.finish())
    }

    private fun cursor(): InputCursor = InputCursor(rover.observedEnd(), correctionEnd)

    private inline fun <T> protect(action: () -> T): T = try {
        action()
    } catch (failure: Exception) {
        poisoned = true
        throw failure
    }
}
