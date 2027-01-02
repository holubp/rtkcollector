package org.rtkcollector.app.recording

import org.rtkcollector.app.receiver.FirmwareProtocol
import org.rtkcollector.core.capture.RecordingHealthMonitor.Companion.DEFAULT_RECEIVER_PROTOCOL_STALL_MILLIS
import org.rtkcollector.core.capture.RecordingHealthMonitor.Companion.DEFAULT_RECEIVER_STALL_MILLIS
import org.rtkcollector.core.capture.RxAdmission
import org.rtkcollector.core.capture.RxRecoveryBoundary
import org.rtkcollector.core.solution.SolutionCandidate
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal enum class RateProof { VERIFIED, ABSENT, INCONCLUSIVE }

internal data class ReceiverFrameReadStamp(val start: Long, val elapsedMs: Long, val generationTag: Long,
    val origin: Any?, val proofToken: Long)

internal data class CheckedReceiverFrame(val record: ReceiverFramedRecord, val start: Long,
    val firstRead: ReceiverFrameReadStamp?) {
    val end: Long get() = start + record.bytes.size
}

internal data class CheckedReceiverRead(val admission: RxAdmission, val lastRead: ReceiverFrameReadStamp,
    val decidedThrough: Long, val pendingStart: Long?, val gap: Long, val frames: List<CheckedReceiverFrame>)

/** Only advisory workers update the exclusion; a fresh decoder inherits it on this handle. */
internal class ReceiverFramingFence {
    private data class Boundary(val generation: Long, val end: Long)
    private data class Navigation(val generation: Long, val source: String, val start: Long, val end: Long)
    private val latest = AtomicReference<Boundary?>()
    private val navigation = ArrayDeque<Navigation>()

    fun excludeThrough(generation: Long, end: Long) {
        latest.updateAndGet { previous ->
            if (previous != null && (previous.generation > generation ||
                    previous.generation == generation && previous.end >= end)) previous
            else Boundary(generation, end)
        }
    }

    fun excludedPrefix(generation: Long, start: Long): Long =
        latest.get()?.takeIf { it.generation == generation }?.let { (it.end - start).coerceAtLeast(0) } ?: 0

    fun navigationVerified(generation: Long, source: String, start: Long, end: Long) = synchronized(navigation) {
        if (navigation.size == NAVIGATION_HISTORY) navigation.removeFirst()
        navigation.addLast(Navigation(generation, source, start, end))
    }

    fun confirms(generation: Long, source: String, start: Long, end: Long): Boolean =
        synchronized(navigation) {
            navigation.any { it.generation == generation && it.start == start && it.end == end && it.source == source }
        }

    private companion object {
        const val NAVIGATION_HISTORY = 128
    }
}

/** Only used until a fresh live framer and the continuous verifier agree on a navigation boundary. */
internal class ReceiverLivePositionGate(private val fence: ReceiverFramingFence, private val generation: Long) {
    private data class Candidate(
        val source: String, val start: Long, val end: Long, val receiptMs: Long, val publish: () -> Unit,
    )
    private val pending = ArrayDeque<Candidate>()
    @Volatile private var synchronized = false

    fun isSynchronized(): Boolean = synchronized

    @Synchronized fun reset() {
        synchronized = false
        pending.clear()
    }

    @Synchronized fun offer(source: String, start: Long, end: Long, now: Long, receipt: Long, publish: () -> Unit) {
        if (synchronized) {
            publish()
            return
        }
        if (pending.size == CAPACITY) pending.removeFirst()
        pending.addLast(Candidate(source, start, end, receipt, publish))
        drain(now)
    }

    @Synchronized fun drain(now: Long) {
        if (synchronized || pending.isEmpty()) return
        pending.removeAll { now - it.receiptMs !in 0L..MAX_PENDING_AGE_MS }
        val confirmed = pending.filter { fence.confirms(generation, it.source, it.start, it.end) }
        if (confirmed.isEmpty()) return
        pending.clear()
        synchronized = true
        confirmed.forEach { it.publish() }
    }

    private companion object {
        const val CAPACITY = 16
        const val MAX_PENDING_AGE_MS = 2_000L
    }
}

/** Single RX producer, with decoding confined to a serial, non-inline executor. */
internal class ReceiverVerificationTap(
    private val family: String,
    private val worker: Executor,
    private val continuous: Boolean = false,
    private val framingFence: ReceiverFramingFence = ReceiverFramingFence(),
    private val onFramedRead: ((CheckedReceiverRead) -> Unit)? = null,
) : AutoCloseable {
    data class Progress(val end: Long, val checkedProtocolEnd: Long, val receivedMs: Long, val validStart: Long, val validEnd: Long,
        val validMs: Long, val gap: Long, val invalidStart: Long, val invalidSinceMs: Long?, val invalidReceivedMs: Long?,
        val recoveryPositions: List<Position>, val firstRecoveryStream: RecoveryStream?)
    data class RecoveryStream(val afterOffset: Long, val receivedMs: Long)
    data class StreamReceipt(val frameStart: Long, val receivedMs: Long)
    data class RetryProgress(
        val proof: Proof?,
        val checkedThrough: Long,
        val checkedFaultAfter: Long,
        val pendingFrameStart: Long?,
        val retryBoundary: Long? = null,
    )
    data class Proof(
        val receivedMs: Long,
        val firstFrameStart: Long,
        val latestReceivedMs: Long,
        val latestFrameStart: Long,
        val checkedThrough: Long,
        val positions: List<Position>,
        val checkedFaultAfter: Long,
        val firstAfterFault: StreamReceipt?,
        val pendingFrameStart: Long?,
        val firstAfterRetryBoundary: StreamReceipt? = null,
    ) {
        fun firstReceiptAtOrAfter(afterFaultOffset: Long): StreamReceipt? {
            val boundary = maxOf(afterFaultOffset, checkedFaultAfter)
            return when {
                firstFrameStart >= boundary -> StreamReceipt(firstFrameStart, receivedMs)
                firstAfterFault != null && firstAfterFault.frameStart >= boundary -> firstAfterFault
                firstAfterRetryBoundary != null && firstAfterRetryBoundary.frameStart >= boundary -> firstAfterRetryBoundary
                latestFrameStart >= boundary -> StreamReceipt(latestFrameStart, latestReceivedMs)
                else -> null
            }
        }

        fun recoveryReceivedMs(afterFaultOffset: Long): Long =
            firstReceiptAtOrAfter(afterFaultOffset)?.receivedMs ?: latestReceivedMs
    }
    data class Position(
        val source: String, val afterOffset: Long, val frameStart: Long,
        val receivedMs: Long?, val candidate: SolutionCandidate?, val completedReadEnd: Long,
    )
    private data class InputReceipt(val start: Long, val receivedMs: Long)

    private class Attempt(val generation: Long, val id: Long, val firstOffset: Long,
        val streamPolicy: ReceiverStreamPolicy?) {
        val overflow = AtomicBoolean()
        val retry = AtomicReference(RetryProgress(null, firstOffset, -1, null))
        val progress = AtomicReference<Progress?>()
        // These fields are confined to the drain task.
        var nextOffset = firstOffset
        var checkedProtocolEnd = firstOffset
        var lastReceipt = Long.MIN_VALUE
        var decoder: FirmwareProtocol? = null
        var stream: ExpectedReceiverStream? = null
        var firstOpaqueReceipt: Long? = null
        var validStart = Long.MIN_VALUE
        var validEnd = firstOffset
        var validMs = Long.MIN_VALUE
        var gap = 0L
        var positionBoundary: Long? = null
        var recovery: RxRecoveryBoundary? = null
        var firstRecoveryStream: RecoveryStream? = null
        val inputReceipts = ArrayDeque<InputReceipt>()
        val frameReceipts = ArrayDeque<ReceiverFrameReadStamp>()
        val positions = mutableMapOf<String, Position>()
        var invalidStart = firstOffset
        var invalidSinceMs: Long? = null
        var invalidReceivedMs: Long? = null
        var checkedFaultAfter = -1L
        var firstAfterFault: StreamReceipt? = null
    }

    private data class Chunk(
        val owner: Attempt, val admission: RxAdmission, val receivedMs: Long, val bytes: ByteArray,
        val readStamp: Long, val origin: Any?, val proofToken: Long,
        val checked: CheckedReceiverRead? = null,
    )

    private val current = AtomicReference<Attempt?>()
    private val closed = AtomicBoolean()
    private val pending = AtomicInteger()
    private val draining = AtomicBoolean()
    private val queue = ConcurrentLinkedQueue<Chunk>()
    private val capacity = if (continuous) 128 else 16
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

    fun offer(
        attempt: Long, admission: RxAdmission, receivedMs: Long, bytes: ByteArray,
        readStamp: Long = 0, origin: Any? = null, proofToken: Long = attempt,
    ) {
        val owner = current.get() ?: return
        if (owner.id != attempt || owner.generation != admission.usbGeneration ||
            admission.rxStart < owner.firstOffset ||
            (!continuous && (owner.overflow.get() || owner.streamPolicy == null && owner.retry.get().proof != null))) return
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
        queue.offer(Chunk(owner, admission, receivedMs, bytes.copyOf(), readStamp, origin, proofToken))
        dispatch()
    }

    /** A provisional attempt consumes decisions of the physical handle's framer, not raw input. */
    fun offerChecked(attempt: Long, read: CheckedReceiverRead) {
        val owner = current.get() ?: return
        if (owner.id != attempt || owner.generation != read.admission.usbGeneration ||
            read.admission.rxStart < owner.firstOffset || owner.overflow.get()) return
        // The authority already has the serial verifier worker and input bound.
        // Do not feed a second mailbox while that worker is draining.
        process(Chunk(owner, read.admission, read.lastRead.elapsedMs, byteArrayOf(),
            read.lastRead.generationTag, read.lastRead.origin, attempt, checked = read))
    }

    fun proofFor(attempt: Long): RateProof =
        if (proofAt(attempt) != null) RateProof.VERIFIED else RateProof.INCONCLUSIVE

    fun proofAt(attempt: Long): Long? = witness(attempt)?.receivedMs

    fun witness(attempt: Long): Proof? = retryProgress(attempt)?.proof

    fun retryProgress(attempt: Long, retryBoundary: Long? = null): RetryProgress? {
        val owner = current.get() ?: return null
        if (owner.id != attempt || owner.overflow.get()) return null
        val snapshot = owner.retry.get()
        val progress = if (retryBoundary != null && retryBoundary > (snapshot.retryBoundary ?: Long.MIN_VALUE)) {
            owner.retry.updateAndGet { previous ->
                if (retryBoundary <= (previous.retryBoundary ?: Long.MIN_VALUE)) previous
                else previous.copy(retryBoundary = retryBoundary, proof = previous.proof?.let {
                    it.copy(firstAfterRetryBoundary = it.firstReceiptAtOrAfter(retryBoundary))
                })
            }
        } else snapshot
        return progress.takeIf { current.get() === owner && !owner.overflow.get() }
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
                process(chunk)
            }
        } finally {
            draining.set(false)
            if (queue.isNotEmpty()) dispatch()
        }
    }

    private fun process(chunk: Chunk) {
        val owner = chunk.owner
        if (current.get() !== owner ||
            (!continuous && (owner.overflow.get() || owner.streamPolicy == null && owner.retry.get().proof != null))) return
        // A read already in flight at arm time is excluded from proof. The
        // authority still frames those bytes for the same physical receiver.
        if (!continuous && owner.lastReceipt == Long.MIN_VALUE) {
            owner.nextOffset = chunk.admission.rxStart
            owner.checkedProtocolEnd = chunk.admission.rxStart
        }
        if (chunk.admission.rxStart != owner.nextOffset || chunk.receivedMs < owner.lastReceipt) {
            if (!continuous || chunk.receivedMs < owner.lastReceipt) {
                owner.overflow.set(true)
                return
            }
            if (chunk.admission.rxStart < owner.nextOffset ||
                owner.stream?.discardPartialAfterGap(
                    chunk.admission.rxStart - owner.nextOffset,
                    framingFence.excludedPrefix(owner.generation, chunk.admission.rxStart),
                ) != true) {
                owner.stream = null
            }
            owner.validStart = Long.MIN_VALUE
            owner.validEnd = chunk.admission.rxStart
            owner.validMs = Long.MIN_VALUE
            owner.invalidSinceMs = null
            owner.invalidReceivedMs = null
            owner.checkedProtocolEnd = chunk.admission.rxStart
            owner.positions.clear()
            owner.inputReceipts.clear()
            owner.frameReceipts.clear()
            owner.gap++
            owner.overflow.set(false)
        }
        owner.nextOffset = chunk.admission.rxEnd
        val frameStamp = if (onFramedRead != null) ReceiverFrameReadStamp(chunk.admission.rxStart,
            chunk.receivedMs, chunk.readStamp, chunk.origin, chunk.proofToken) else null
        if (frameStamp != null) {
            if (owner.frameReceipts.size == MAX_POSITION_RECEIPTS) owner.frameReceipts.removeFirst()
            owner.frameReceipts.addLast(frameStamp)
        }
        var framed = emptyList<ReceiverFramedRecord>()
        val match = runCatching {
            if (owner.streamPolicy?.opaque == true) {
                val window = DEFAULT_RECEIVER_STALL_MILLIS
                if (owner.firstOpaqueReceipt == null || chunk.receivedMs - owner.lastReceipt >= window) {
                    owner.firstOpaqueReceipt = chunk.receivedMs
                }
                0.takeIf { chunk.receivedMs - checkNotNull(owner.firstOpaqueReceipt) >= window }
            } else if (owner.streamPolicy != null) {
                val inputStart = chunk.admission.rxStart
                val stream = owner.stream ?: ExpectedReceiverStream(family, owner.streamPolicy).also {
                    it.discardPartialAfterGap(0, framingFence.excludedPrefix(owner.generation, inputStart))
                    owner.stream = it
                }
                val quarantine: (Int) -> Unit = { framingFence.excludeThrough(owner.generation, inputStart + it) }
                val authority = chunk.checked
                val candidateReads = if (authority == null) emptyMap() else authority.frames.asSequence()
                    .filter { it.start >= owner.firstOffset && it.firstRead?.proofToken == owner.id }
                    .associateBy { it.record.startInInput }
                framed = if (authority == null) stream.frameRead(chunk.bytes, quarantine)
                    else authority.frames.asSequence().filter { candidateReads.containsKey(it.record.startInInput) }
                        .map { it.record }.toList()
                val navigation: ((String, Int, Int) -> Unit)? = if (continuous) { source, start, end ->
                    framingFence.navigationVerified(owner.generation, source, inputStart + start, inputStart + end)
                } else null
                val recovery = chunk.admission.recovery?.takeIf { chunk.receivedMs >= it.armedAtMillis }
                val boundary = if (continuous) recovery?.afterOffset else owner.firstOffset
                if (boundary != owner.positionBoundary || continuous && owner.recovery !== recovery) {
                    owner.positionBoundary = boundary
                    owner.recovery = recovery
                    owner.firstRecoveryStream = null
                    owner.positions.clear()
                    owner.inputReceipts.clear()
                }
                if (boundary == null || chunk.admission.rxEnd <= boundary) {
                    stream.lastMatchStart(framed, onNavigationRange = navigation)
                }
                else {
                    if (owner.inputReceipts.size == MAX_POSITION_RECEIPTS) owner.inputReceipts.removeFirst()
                    owner.inputReceipts.addLast(InputReceipt(inputStart, chunk.receivedMs))
                    val startsAt = (boundary - inputStart)
                        .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                    stream.lastMatchStart(framed, startsAt, receiptAt = { offset ->
                        if (authority != null) candidateReads[offset]?.firstRead?.elapsedMs
                        else if (offset >= 0) chunk.receivedMs
                        else owner.inputReceipts.lastOrNull { it.start <= inputStart + offset }?.receivedMs
                    }, onNavigationRange = navigation) { source, offset, receivedMs, candidate ->
                        val frameStart = inputStart + offset
                        if (frameStart > (owner.positions[source]?.frameStart ?: Long.MIN_VALUE)) {
                            owner.positions[source] = Position(source, boundary, frameStart, receivedMs,
                                candidate, owner.nextOffset)
                        }
                    }
                }
            } else {
                val decoder = owner.decoder ?: FirmwareProtocol.forFamily(family)?.takeIf { it.unicore }
                    ?.also { owner.decoder = it }
                val authority = chunk.checked
                if (authority == null) {
                    0.takeIf { decoder?.accept(chunk.bytes)?.model.equals("UM980", ignoreCase = true) }
                } else {
                    authority.frames.firstOrNull {
                        it.record.kind == "unicore_ascii" && it.start >= owner.firstOffset &&
                            it.firstRead?.proofToken == owner.id &&
                            decoder?.checkedUnicoreVersion(it.record.text.orEmpty())?.model.equals("UM980", ignoreCase = true)
                    }?.record?.startInInput
                }
            }
        }.getOrElse {
            owner.overflow.set(true)
            if (continuous) {
                owner.stream = null
                owner.validStart = Long.MIN_VALUE
                owner.validEnd = owner.nextOffset
                owner.validMs = Long.MIN_VALUE
                owner.invalidSinceMs = null
                owner.invalidReceivedMs = null
                owner.positions.clear()
                owner.inputReceipts.clear()
                owner.frameReceipts.clear()
                owner.gap++
                // Force a new framing interval at the next admitted chunk.
                owner.nextOffset = -1
            }
            null
        }
        val retained = owner.stream?.retainedByteCount ?: 0
        val pendingStart = chunk.checked?.pendingStart ?: (if (retained > 0) owner.nextOffset - retained else null)
        val priorCheckedEnd = owner.checkedProtocolEnd
        owner.checkedProtocolEnd = maxOf(owner.firstOffset, chunk.checked?.decidedThrough ?: pendingStart ?: owner.nextOffset)
        if (match != null && current.get() === owner) {
            val boundary = owner.positionBoundary
            if (continuous && boundary != null && owner.firstRecoveryStream == null &&
                chunk.admission.rxStart + match >= boundary) {
                owner.firstRecoveryStream = RecoveryStream(boundary, chunk.receivedMs)
            }
            owner.validStart = chunk.admission.rxStart + match
            owner.validEnd = owner.stream?.matchEnd?.let { chunk.admission.rxStart + it } ?: owner.checkedProtocolEnd
            owner.validMs = chunk.receivedMs
        }
        if (owner.streamPolicy?.opaque == false && !owner.overflow.get()) {
            if (match != null) {
                owner.invalidSinceMs = null
                owner.invalidReceivedMs = null
                owner.invalidStart = owner.validEnd
            }
            val suffixStart = if (match == null) priorCheckedEnd else owner.validEnd
            if (owner.checkedProtocolEnd > suffixStart) {
                if (owner.invalidReceivedMs?.let { chunk.receivedMs - it < DEFAULT_RECEIVER_STALL_MILLIS } != true) {
                    owner.invalidSinceMs = chunk.receivedMs
                    owner.invalidStart = suffixStart
                }
                owner.invalidReceivedMs = chunk.receivedMs
                // This proof can reach the initializer before the watchdog.
                // Only decided bytes qualify, not retained frame prefixes.
                if (!continuous && owner.invalidSinceMs?.let {
                        chunk.receivedMs - it >= DEFAULT_RECEIVER_PROTOCOL_STALL_MILLIS
                    } == true) {
                    owner.checkedFaultAfter = owner.checkedProtocolEnd
                    owner.firstAfterFault = null
                }
            }
        }
        if (!continuous && !owner.overflow.get() && current.get() === owner) {
            val frameStart = match?.let { chunk.admission.rxStart + it }
            if (frameStart != null && owner.checkedFaultAfter >= 0 &&
                frameStart >= owner.checkedFaultAfter && owner.firstAfterFault == null) {
                owner.firstAfterFault = StreamReceipt(frameStart, chunk.receivedMs)
            }
            val positions = if (frameStart == null) emptyList() else owner.positions.values.toList()
            owner.retry.updateAndGet { previous ->
                val firstAfterRetry = previous.retryBoundary?.let { offset ->
                    val boundary = maxOf(offset, owner.checkedFaultAfter)
                    previous.proof?.firstReceiptAtOrAfter(boundary) ?:
                        frameStart?.takeIf { it >= boundary }?.let { StreamReceipt(it, chunk.receivedMs) }
                }
                val proof = if (frameStart != null) {
                    Proof(previous.proof?.receivedMs ?: chunk.receivedMs, previous.proof?.firstFrameStart ?: frameStart,
                        chunk.receivedMs, frameStart, owner.nextOffset, positions, owner.checkedFaultAfter,
                        owner.firstAfterFault, pendingStart, firstAfterRetry)
                } else previous.proof?.copy(checkedThrough = owner.nextOffset,
                    checkedFaultAfter = owner.checkedFaultAfter, firstAfterFault = owner.firstAfterFault,
                    pendingFrameStart = pendingStart, firstAfterRetryBoundary = firstAfterRetry)
                RetryProgress(proof, owner.nextOffset, owner.checkedFaultAfter, pendingStart, previous.retryBoundary)
            }
        }
        if (continuous && !owner.overflow.get()) {
            val positions = if (owner.recovery != null && owner.positions.isNotEmpty())
                owner.positions.values.toList() else emptyList()
            owner.progress.set(Progress(owner.nextOffset, owner.checkedProtocolEnd, chunk.receivedMs,
                owner.validStart, owner.validEnd, owner.validMs, owner.gap, owner.invalidStart,
                owner.invalidSinceMs, owner.invalidReceivedMs, positions,
                owner.firstRecoveryStream))
            if (frameStamp != null && current.get() === owner) {
                val checked = framed.map { frame ->
                    val start = frameStamp.start + frame.startInInput
                    CheckedReceiverFrame(frame, start, owner.frameReceipts.lastOrNull { it.start <= start })
                }
                onFramedRead?.invoke(CheckedReceiverRead(chunk.admission, frameStamp, owner.checkedProtocolEnd,
                    pendingStart, owner.gap, checked))
            }
        }
        owner.lastReceipt = chunk.receivedMs
    }

    override fun close() {
        closed.set(true)
        current.set(null)
        while (queue.poll() != null) pending.decrementAndGet()
    }

    private companion object {
        const val MAX_CHUNK_BYTES = 16 * 1024
        const val MAX_POSITION_RECEIPTS = 128
    }
}
