package org.rtkcollector.core.capture

import org.rtkcollector.core.transport.SerialTransport
import java.time.Instant

class CaptureRuntime(
    private val transport: SerialTransport,
    private val recorder: RawRecorder,
    private val eventSink: CaptureEventSink,
    private val advisoryFanout: ReceiverBytesConsumer? = null,
    private val advisoryReceiverBytes: (ByteArray) -> Unit = {},
    private val advisoryReadStamp: () -> Long = { 0L },
    private val stampedAdvisoryFanout: ((ByteArray, Long, Long) -> Unit)? = null,
    private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val rxAdmission: RoverAdmission? = null,
    private val admittedAdvisoryFanout: ((ByteArray, RxAdmission, Long, Long, Any?) -> Unit)? = null,
    private val recordObservations: Boolean = true,
    private val physicalReadGeneration: Long? = null,
    private val appendTxAudit: ((ByteArray) -> Unit)? = null,
    private val advisoryOriginBeforeRead: () -> Any? = { null },
    private val advisoryLeaseBeforeRead: () -> Any? = { null },
    private val verificationAttemptBeforeRead: () -> Long = { 0L },
    private val verificationAfterAppend: ((Long, RxAdmission, Long, ByteArray, Long, Any?, Any?) -> Unit)? = null,
) {
    init {
        require(admittedAdvisoryFanout == null || rxAdmission != null)
        require(verificationAfterAppend == null || rxAdmission != null)
    }

    fun open() {
        if (!transport.isOpen) {
            transport.open()
        }
    }

    fun readOnce(maxBytes: Int): Int {
        return readReceiverBytesOnce(maxBytes).size
    }

    /** Use the caller's pre-read stamp when it also attributes health events to this read. */
    fun readOnce(maxBytes: Int, stamp: Long): Int = readReceiverBytesOnce(maxBytes, stamp).size

    /** Retain bytes while the new connection is not yet eligible for live outputs. */
    fun readProvisionalOnce(maxBytes: Int): Int = readReceiverBytesOnce(maxBytes, 0L, publishAdvisory = false).size

    fun readReceiverBytesOnce(maxBytes: Int): ByteArray =
        readReceiverBytesOnce(maxBytes, if (stampedAdvisoryFanout != null || rxAdmission != null) {
            runCatching(advisoryReadStamp).getOrDefault(0L)
        } else 0L)

    private fun readReceiverBytesOnce(maxBytes: Int, stamp: Long, publishAdvisory: Boolean = true): ByteArray {
        require(maxBytes > 0) { "maxBytes must be positive" }
        val origin = if (publishAdvisory && admittedAdvisoryFanout != null) {
            runCatching(advisoryOriginBeforeRead)
        } else null
        val attempt = verificationAfterAppend?.let {
            runCatching(verificationAttemptBeforeRead).getOrNull()?.takeIf { it > 0L }
        }
        val lease = if (publishAdvisory && attempt != null) runCatching(advisoryLeaseBeforeRead).getOrNull() else null
        val bytes = transport.readAvailable(maxBytes)
        if (bytes.isEmpty()) {
            return bytes
        }

        val admission = rxAdmission?.admit(bytes.size, physicalReadGeneration ?: stamp)
        val received = if (attempt != null ||
            (publishAdvisory && (stampedAdvisoryFanout != null || admittedAdvisoryFanout != null))) {
            runCatching(elapsedMillis)
        } else null
        if (recordObservations) recorder.appendReceiverBytes(bytes)
        if (attempt != null && admission != null) {
            received?.getOrNull()?.let { receivedMillis ->
                // This hook admits to a bounded tap. It must not decode or await proof.
                runCatching {
                    verificationAfterAppend?.invoke(attempt, admission, receivedMillis, bytes, stamp, origin?.getOrNull(), lease)
                }
            }
        }
        if (!publishAdvisory) return bytes
        origin?.exceptionOrNull()?.let { recordEvent("advisory-origin-error", "Could not attribute receiver advisory input.", it) }
        val receivedMillis = received?.getOrDefault(0L) ?: 0L
        received?.exceptionOrNull()?.let { recordEvent("advisory-clock-error", "Could not timestamp receiver advisory input.", it) }
        runAdvisory("advisory-fanout-error") {
            when {
                admittedAdvisoryFanout != null ->
                    admittedAdvisoryFanout.invoke(bytes, checkNotNull(admission), stamp, receivedMillis,
                        origin?.getOrNull().takeUnless { received?.isFailure == true })
                stampedAdvisoryFanout != null -> stampedAdvisoryFanout.invoke(bytes, stamp, receivedMillis)
                else -> advisoryFanout?.accept(bytes)
            }
        }
        runAdvisory("advisory-error") {
            advisoryReceiverBytes(bytes)
        }
        return bytes
    }

    fun sendToReceiver(bytes: ByteArray, current: () -> Boolean = { true }, beforeWire: (() -> Unit)? = null) {
        if (bytes.isEmpty()) {
            return
        }
        check(current()) { "Receiver TX no longer owns its connection." }
        if (appendTxAudit == null) recorder.appendTransmittedBytes(bytes) else appendTxAudit.invoke(bytes)
        check(current()) { "Receiver TX ownership changed while recording the attempted bytes." }
        beforeWire?.invoke()
        transport.write(bytes)
    }

    fun injectCorrectionBytes(bytes: ByteArray) {
        if (bytes.isEmpty()) {
            return
        }
        if (recordObservations) recorder.appendCorrectionInputBytes(bytes)
        sendToReceiver(bytes)
    }

    fun close() {
        runCatching { recorder.close() }
            .onFailure { recordEvent("recorder-close-error", it.message ?: "Recorder close failed.", it) }
        runCatching { transport.close() }
            .onFailure { recordEvent("transport-close-error", it.message ?: "Transport close failed.", it) }
    }

    private fun runAdvisory(type: String, block: () -> Unit) {
        runCatching(block).onFailure { error ->
            recordEvent(type, error.message ?: "Advisory capture consumer failed.")
        }
    }

    private fun recordEvent(type: String, message: String, failure: Throwable? = null) {
        runCatching {
            eventSink.recordEvent(
                CaptureEvent(
                    timestamp = Instant.now().toString(),
                    type = type,
                    message = message,
                    failure = failure,
                ),
            )
        }
    }
}
