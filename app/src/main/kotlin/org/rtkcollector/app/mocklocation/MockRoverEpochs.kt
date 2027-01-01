package org.rtkcollector.app.mocklocation

import org.rtkcollector.core.rtklib.RtklibMockProvenance
import org.rtkcollector.core.solution.BestSolutionSelector
import org.rtkcollector.core.solution.SolutionCandidate
import org.rtkcollector.core.solution.SolutionEngine
import org.rtkcollector.receiver.ublox.UbloxFrame
import org.rtkcollector.receiver.unicore.Um980BinaryParser
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/** Advisory receipt index. Epochs use Unix-origin GPST internally, never for Android Location.time. */
class MockRoverEpochs private constructor(
    private val nowMs: () -> Long,
    private val maxAgeMs: Long,
    private val maxEpochs: Int,
    private val pruneExpiredOnArrival: Boolean,
) {
    constructor(nowMs: () -> Long) : this(nowMs, MOCK_MAX_AGE_MS, 256, true)
    internal class Receipt(val generation: Long, val receivedMs: Long, val epochMs: Long) {
        @Volatile var valid = true
            private set

        fun revoke() { valid = false }
    }
    private val receipts = linkedMapOf<Long, Receipt>()
    private var newestGeneration = 0L
    private var frontier = Long.MIN_VALUE

    fun record(frame: ByteArray, generation: Long, receivedMs: Long) {
        recordReceipt(frame, generation, receivedMs)
    }

    internal fun recordReceipt(frame: ByteArray, generation: Long, receivedMs: Long): Receipt? {
        val epoch = when {
            frame.size >= 24 && frame[0] == 0xb5.toByte() -> rawxEpoch(frame)
            else -> unicoreEpoch(frame)
        } ?: return null
        synchronized(this) {
            if (generation > newestGeneration) {
                receipts.values.forEach(Receipt::revoke)
                receipts.clear()
                newestGeneration = generation
            }
            if (epoch <= frontier) {
                // A repeated bucket is ambiguous, including duplicates of a previous connection.
                receipts.remove(epoch)?.revoke()
                return null
            }
            frontier = epoch
            if (generation <= 0 || generation != newestGeneration || receivedMs < 0) return null
            if (pruneExpiredOnArrival) receipts.values.removeAll {
                (receivedMs - it.receivedMs > maxAgeMs).also { expired -> if (expired) it.revoke() }
            }
            if (receipts.size == maxEpochs) receipts.remove(receipts.keys.first())?.revoke()
            return Receipt(generation, receivedMs, epoch).also { receipts[epoch] = it }
        }
    }

    fun receipt(epochMs: Long, generation: Long): Long? =
        lookupReceipt(epochMs, generation)?.receivedMs

    @Synchronized
    internal fun lookupReceipt(epochMs: Long, generation: Long): Receipt? =
        receipts[epochMs]?.takeIf {
            it.generation == generation && nowMs() - it.receivedMs in 0..maxAgeMs
        }

    /** Use only the metadata carried by this native snapshot, never the callback's current connection. */
    fun offerNative(feed: MockFixFeed, candidate: SolutionCandidate, provenance: RtklibMockProvenance?) {
        if (provenance == null || candidate.engine != SolutionEngine.RTKLIB_REALTIME) return
        val receipt = lookupReceipt(provenance.roverEpochMillis, provenance.generation) ?: return
        feed.offerRover(candidate.copy(updatedAtMillis = provenance.solutionUtcMillis), receipt)
    }

    private fun rawxEpoch(frame: ByteArray): Long? {
        if (frame[2] != 2.toByte() || frame[3] != 0x15.toByte() || !UbloxFrame.isValid(frame)) return null
        val count = frame[17].toInt() and 0xff
        if (count == 0 || frame.size != 24 + count * 32) return null
        val data = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        val week = data.getShort(14).toInt() and 0xffff
        val tow = data.getDouble(6)
        if (week == 0 || !tow.isFinite() || tow < 0 || tow >= WEEK_SECONDS) return null
        val seconds = tow.toLong()
        val millis = seconds * 1000 + ((tow - seconds) * 1000).roundToLong()
        return unixGpst(week, millis)
    }

    private fun unicoreEpoch(frame: ByteArray): Long? {
        val stride = when (Um980BinaryParser.messageId(frame)) {
            12 -> 40
            138 -> 24
            else -> return null
        }
        if (frame.size < 32 + stride || !Um980BinaryParser.isValidFrame(frame)) return null
        val data = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        val count = data.getInt(24)
        if (count <= 0 || count.toLong() * stride != frame.size - 32L) return null
        val week = data.getShort(10).toInt() and 0xffff
        val millis = data.getInt(12).toLong() and 0xffff_ffffL
        if (week !in 1 until 65535 || millis >= WEEK_MILLIS || !MockDeviceTime.hasQualifiedUnicoreGpst(frame)) return null
        return unixGpst(week, millis)
    }

    private fun unixGpst(week: Int, towMillis: Long) = GPS_EPOCH_MILLIS + week * WEEK_MILLIS + towMillis

    companion object {
        private const val GPS_EPOCH_MILLIS = 315_964_800_000L
        private const val WEEK_SECONDS = 604_800L
        private const val WEEK_MILLIS = WEEK_SECONDS * 1000
        private const val MOCK_MAX_AGE_MS = BestSolutionSelector.DEFAULT_MAX_AGE_MILLIS

        // Bound memory even for a 50 Hz receiver. Lookup enforces age; insertion
        // does not scan thousands of receipts for each high-rate observation.
        internal fun forAlarm(maxAgeMs: Long, nowMs: () -> Long) =
            MockRoverEpochs(nowMs, maxAgeMs, 4096, false)
    }
}
