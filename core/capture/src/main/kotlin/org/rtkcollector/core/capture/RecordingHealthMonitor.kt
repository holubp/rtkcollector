package org.rtkcollector.core.capture

sealed class RecordingHealthEvent {
    data class ReceiverRxStalled(val staleForMillis: Long) : RecordingHealthEvent()
    data object ReceiverRxRecovered : RecordingHealthEvent()
    data class ReceiverProtocolStalled(
        val receiverFamily: String,
        val staleForMillis: Long,
        val bytesSinceLastValidFrame: Long,
    ) : RecordingHealthEvent()
    data class ReceiverProtocolRecovered(val receiverFamily: String) : RecordingHealthEvent()
    data class CorrectionsStalled(val staleForMillis: Long) : RecordingHealthEvent()
    data object CorrectionsRecovered : RecordingHealthEvent()
}

class RecordingHealthMonitor(
    private val receiverStallMillis: Long = DEFAULT_RECEIVER_STALL_MILLIS,
    private val receiverProtocolStallMillis: Long = DEFAULT_RECEIVER_PROTOCOL_STALL_MILLIS,
    private val correctionStallMillis: Long = DEFAULT_CORRECTION_STALL_MILLIS,
    private val repeatMillis: Long = DEFAULT_REPEAT_MILLIS,
) {
    private var lastReceiverBytesAtMillis: Long = 0L
    private var lastReceiverProtocolFrameAtMillis: Long = 0L
    private var receiverBytesSinceLastProtocolFrame: Long = 0L
    private var protocolBytesBeforeReopen: Long = 0L
    private var unresolvedProtocolSinceMillis: Long? = null
    private var lastConfirmedInvalidAtMillis: Long? = null
    private var lastCorrectionBytesAtMillis: Long = 0L
    private var lastReceiverStallEventAtMillis: Long? = null
    private var lastReceiverProtocolStallEventAtMillis: Long? = null
    private var lastCorrectionStallEventAtMillis: Long? = null
    private var receiverStalled: Boolean = false
    private var receiverProtocolStalled: Boolean = false
    private var correctionsStalled: Boolean = false

    /** A recovery on another producer can supersede a queued health event. */
    @Synchronized
    fun isCurrent(event: RecordingHealthEvent): Boolean = when (event) {
        is RecordingHealthEvent.ReceiverRxStalled -> receiverStalled
        RecordingHealthEvent.ReceiverRxRecovered -> !receiverStalled
        is RecordingHealthEvent.ReceiverProtocolStalled -> receiverProtocolStalled
        is RecordingHealthEvent.ReceiverProtocolRecovered -> !receiverProtocolStalled
        is RecordingHealthEvent.CorrectionsStalled -> correctionsStalled
        RecordingHealthEvent.CorrectionsRecovered -> !correctionsStalled
    }

    @Synchronized
    fun reset(nowMillis: Long) {
        lastReceiverBytesAtMillis = nowMillis
        lastReceiverProtocolFrameAtMillis = nowMillis
        receiverBytesSinceLastProtocolFrame = 0L
        protocolBytesBeforeReopen = 0L
        unresolvedProtocolSinceMillis = null
        lastConfirmedInvalidAtMillis = null
        lastCorrectionBytesAtMillis = nowMillis
        lastReceiverStallEventAtMillis = null
        lastReceiverProtocolStallEventAtMillis = null
        lastCorrectionStallEventAtMillis = null
        receiverStalled = false
        receiverProtocolStalled = false
        correctionsStalled = false
    }

    @Synchronized
    fun recordReceiverRead(byteCount: Int, nowMillis: Long,
        silenceMillis: Long = receiverStallMillis): List<RecordingHealthEvent> {
        if (byteCount > 0) {
            lastReceiverBytesAtMillis = nowMillis
            lastReceiverStallEventAtMillis = null
            return if (receiverStalled) {
                receiverStalled = false
                listOf(RecordingHealthEvent.ReceiverRxRecovered)
            } else {
                emptyList()
            }
        }
        val staleForMillis = (nowMillis - lastReceiverBytesAtMillis).coerceAtLeast(0L)
        if (staleForMillis < silenceMillis || !shouldRepeat(lastReceiverStallEventAtMillis, nowMillis)) {
            return emptyList()
        }
        receiverStalled = true
        lastReceiverStallEventAtMillis = nowMillis
        return listOf(RecordingHealthEvent.ReceiverRxStalled(staleForMillis))
    }

    @Synchronized
    fun breakProtocolContinuity(nowMillis: Long) {
        // No recovery event: only a valid frame can clear an existing alarm.
        lastReceiverProtocolFrameAtMillis = nowMillis
        receiverBytesSinceLastProtocolFrame = 0L
        if (!receiverProtocolStalled && protocolBytesBeforeReopen == 0L) unresolvedProtocolSinceMillis = null
        if (unresolvedProtocolSinceMillis == null) lastConfirmedInvalidAtMillis = null
    }

    @Synchronized
    fun resetReceiverSilence(nowMillis: Long) {
        lastReceiverBytesAtMillis = nowMillis
        lastReceiverStallEventAtMillis = null
    }

    @Synchronized
    fun confirmReceiverRead(): List<RecordingHealthEvent> {
        if (!receiverStalled) return emptyList()
        receiverStalled = false
        lastReceiverStallEventAtMillis = null
        return listOf(RecordingHealthEvent.ReceiverRxRecovered)
    }

    @Synchronized
    fun noteReceiverBytes(receivedMs: Long) {
        lastReceiverBytesAtMillis = maxOf(lastReceiverBytesAtMillis, receivedMs)
    }

    @Synchronized
    fun beginCorrectionWindow(nowMillis: Long) {
        lastCorrectionBytesAtMillis = nowMillis
    }

    @Synchronized
    fun receiverReopened(nowMillis: Long) {
        // A new handle gets an RX silence window; unresolved protocol loss is
        // carried across attempts and only fresh checked evidence can end it.
        lastReceiverBytesAtMillis = nowMillis
        lastReceiverStallEventAtMillis = null
        protocolBytesBeforeReopen += receiverBytesSinceLastProtocolFrame
        receiverBytesSinceLastProtocolFrame = 0L
        lastReceiverProtocolFrameAtMillis = nowMillis
    }

    @Synchronized
    fun recordReceiverProtocolBytes(byteCount: Int, nowMillis: Long) {
        if (byteCount > 0) {
            if (unresolvedProtocolSinceMillis == null) unresolvedProtocolSinceMillis = lastReceiverProtocolFrameAtMillis
            receiverBytesSinceLastProtocolFrame += byteCount.toLong()
        }
    }

    /**
     * The decoder may be behind USB and an incomplete frame may precede scheduled
     * silence. Evaluate only when new checked bytes continue an invalid interval.
     */
    @Synchronized
    fun observeConfirmedReceiverProtocolBytes(byteCount: Int, receivedMs: Long, caughtUp: Boolean,
        receiverFamily: String, firstInvalidMs: Long = receivedMs): List<RecordingHealthEvent> {
        if (byteCount <= 0 || firstInvalidMs > receivedMs) return emptyList()
        val previous = lastConfirmedInvalidAtMillis
        if (previous != null && receivedMs < previous) return emptyList()
        if (!receiverProtocolStalled && previous != null &&
            firstInvalidMs - previous >= DEFAULT_RECEIVER_STALL_MILLIS) {
            unresolvedProtocolSinceMillis = null
            receiverBytesSinceLastProtocolFrame = 0L
            protocolBytesBeforeReopen = 0L
        }
        if (unresolvedProtocolSinceMillis == null) unresolvedProtocolSinceMillis = firstInvalidMs
        lastConfirmedInvalidAtMillis = receivedMs
        receiverBytesSinceLastProtocolFrame += byteCount.toLong()
        return if (caughtUp) checkReceiverProtocol(receivedMs, true, receiverFamily) else emptyList()
    }

    @Synchronized
    fun recordCheckedReceiverProtocolBreak(nowMillis: Long) {
        // A frame can disprove continuous corruption without being recent
        // enough to clear an already raised receiver alarm.
        lastReceiverProtocolFrameAtMillis = nowMillis
        receiverBytesSinceLastProtocolFrame = 0L
        protocolBytesBeforeReopen = 0L
        unresolvedProtocolSinceMillis = null
        lastConfirmedInvalidAtMillis = null
    }

    @Synchronized
    fun recordValidReceiverProtocolFrame(
        nowMillis: Long,
        receiverFamily: String,
    ): List<RecordingHealthEvent> {
        recordCheckedReceiverProtocolBreak(nowMillis)
        lastReceiverProtocolStallEventAtMillis = null
        return if (receiverProtocolStalled) {
            receiverProtocolStalled = false
            listOf(RecordingHealthEvent.ReceiverProtocolRecovered(receiverFamily))
        } else {
            emptyList()
        }
    }

    @Synchronized
    fun checkReceiverProtocol(
        nowMillis: Long,
        protocolFramesExpected: Boolean,
        receiverFamily: String,
    ): List<RecordingHealthEvent> {
        if (!protocolFramesExpected) return emptyList()
        val sinceMillis = unresolvedProtocolSinceMillis ?: return emptyList()
        val staleForMillis = (nowMillis - sinceMillis).coerceAtLeast(0L)
        if (staleForMillis < receiverProtocolStallMillis ||
            !shouldRepeat(lastReceiverProtocolStallEventAtMillis, nowMillis)
        ) {
            return emptyList()
        }
        receiverProtocolStalled = true
        lastReceiverProtocolStallEventAtMillis = nowMillis
        return listOf(
            RecordingHealthEvent.ReceiverProtocolStalled(
                receiverFamily = receiverFamily,
                staleForMillis = staleForMillis,
                bytesSinceLastValidFrame = protocolBytesBeforeReopen + receiverBytesSinceLastProtocolFrame,
            ),
        )
    }

    @Synchronized
    fun recordCorrectionBytes(byteCount: Int, nowMillis: Long): List<RecordingHealthEvent> {
        if (byteCount <= 0) return emptyList()
        lastCorrectionBytesAtMillis = nowMillis
        lastCorrectionStallEventAtMillis = null
        return if (correctionsStalled) {
            correctionsStalled = false
            listOf(RecordingHealthEvent.CorrectionsRecovered)
        } else {
            emptyList()
        }
    }

    @Synchronized
    fun checkCorrections(nowMillis: Long, correctionsExpected: Boolean): List<RecordingHealthEvent> {
        if (!correctionsExpected) {
            return emptyList()
        }
        val staleForMillis = (nowMillis - lastCorrectionBytesAtMillis).coerceAtLeast(0L)
        if (staleForMillis < correctionStallMillis || !shouldRepeat(lastCorrectionStallEventAtMillis, nowMillis)) {
            return emptyList()
        }
        correctionsStalled = true
        lastCorrectionStallEventAtMillis = nowMillis
        return listOf(RecordingHealthEvent.CorrectionsStalled(staleForMillis))
    }

    private fun shouldRepeat(lastEventAtMillis: Long?, nowMillis: Long): Boolean =
        lastEventAtMillis == null || nowMillis - lastEventAtMillis >= repeatMillis

    companion object {
        const val DEFAULT_RECEIVER_STALL_MILLIS: Long = 10_000L
        const val DEFAULT_RECEIVER_PROTOCOL_STALL_MILLIS: Long = 15_000L
        const val DEFAULT_CORRECTION_STALL_MILLIS: Long = 15_000L
        const val DEFAULT_REPEAT_MILLIS: Long = 10_000L
    }
}
