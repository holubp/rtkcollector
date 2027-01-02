package org.rtkcollector.core.capture

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertArrayEquals as assertContentEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.core.transport.SerialTransport
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class CaptureRuntimeTest {
    @Test
    fun provisionalReadOnlyReachesVerificationAfterAppend() = verifyProvisionalRead(recordRaw = true)

    @Test
    fun provisionalReadWithRawDisabledStillOffersProofAndAdvancesAdmission() =
        verifyProvisionalRead(recordRaw = false)

    @Test
    fun failedRawAppendCannotSupplyVerificationEvidence() {
        val input = byteArrayOf(1, 0, 3)
        val failure = IllegalStateException("raw sink failed")
        val recorder = object : RawRecorder by MemoryRecorder() {
            override fun appendReceiverBytes(bytes: ByteArray) { throw failure }
        }
        var offers = 0
        val runtime = CaptureRuntime(FakeSerialTransport(reads = queueOf(input)), recorder, MemoryEvents(),
            rxAdmission = RoverAdmission(), verificationAttemptBeforeRead = { 1L },
            verificationAfterAppend = { _, _, _, _, _, _, _ -> offers++ })
        runtime.open()
        try {
            val thrown = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) {
                runtime.readProvisionalOnce(64)
            }
            assertEquals(failure, thrown)
            assertEquals(0, offers)
        } finally {
            runtime.close()
        }
    }

    @Test
    fun verificationFailureCannotStopReceiverReadsOrInvokeEventIo() {
        val input = byteArrayOf(0x43, 0, 0xff.toByte())
        val next = byteArrayOf(0x11)
        val recorder = MemoryRecorder()
        val events = MemoryEvents()
        var attempted = 0
        val runtime = CaptureRuntime(FakeSerialTransport(reads = queueOf(input, next)), recorder, events,
            rxAdmission = RoverAdmission(), verificationAttemptBeforeRead = { 1L },
            verificationAfterAppend = { _, _, _, _, _, _, _ -> attempted++; error("optional verifier failed") })
        runtime.open()
        try {
            assertEquals(input.size, runtime.readProvisionalOnce(64))
            assertEquals(next.size, runtime.readOnce(64))
            assertEquals(2, attempted)
            assertContentEquals(input + next, recorder.receiverBytes())
            assertTrue(events.types().isEmpty())
        } finally {
            runtime.close()
        }
    }

    private fun verifyProvisionalRead(recordRaw: Boolean) {
        val input = byteArrayOf(0x61, 0x00, 0xff.toByte())
        val live = byteArrayOf(0x42)
        val expectedFirstRaw = if (recordRaw) input else byteArrayOf()
        val expectedAllRaw = if (recordRaw) input + live else byteArrayOf()
        val cursor = RoverAdmission()
        val recorder = MemoryRecorder()
        val verification = mutableListOf<VerificationRead>()
        val ordinary = mutableListOf<String>()
        val liveOrigin = Any()
        val liveLease = Any()
        val verificationOrigins = mutableListOf<Pair<Long, Any?>>()
        val verificationLeases = mutableListOf<Any?>()
        val runtime = CaptureRuntime(
            FakeSerialTransport(reads = queueOf(input, live)), recorder, MemoryEvents(),
            rxAdmission = cursor,
            physicalReadGeneration = 3L,
            recordObservations = recordRaw,
            elapsedMillis = { 123L },
            advisoryReadStamp = { 77L },
            advisoryOriginBeforeRead = { liveOrigin },
            advisoryLeaseBeforeRead = { liveLease },
            admittedAdvisoryFanout = { _, _, _, _, _ -> ordinary += "admitted" },
            advisoryReceiverBytes = { ordinary += "receiver" },
            verificationAttemptBeforeRead = { 8L },
            verificationAfterAppend = { attempt, admission, receivedMs, bytes, stamp, origin, lease ->
                verification += VerificationRead(attempt, admission, receivedMs, bytes.copyOf(), recorder.receiverBytes())
                verificationOrigins += stamp to origin
                verificationLeases += lease
            },
        )
        runtime.open()
        try {
            assertEquals(input.size, runtime.readProvisionalOnce(64))
            assertEquals(3L, cursor.observedEnd())
            assertContentEquals(expectedFirstRaw, recorder.receiverBytes())
            assertTrue(ordinary.isEmpty(), "Provisional RX must not reach normal consumers")
            assertEquals(live.size, runtime.readOnce(64))
            assertEquals(4L, cursor.observedEnd())
            assertContentEquals(expectedAllRaw, recorder.receiverBytes())
            assertEquals(listOf("admitted", "receiver"), ordinary)
            assertEquals(2, verification.size, "Both reads must reach the proof tap")
            assertEquals(listOf(0L to null, 77L to liveOrigin), verificationOrigins)
            assertEquals(listOf(null, liveLease), verificationLeases)
            assertVerificationRead(verification[0], 8L, RxAdmission(0, 3, 3, null), input, expectedFirstRaw)
            assertVerificationRead(verification[1], 8L, RxAdmission(3, 4, 3, null), live, expectedAllRaw)
        } finally {
            runtime.close()
        }
    }

    @Test
    fun lateReadKeepsTheAttemptThatWasCurrentBeforeTransportRead() {
        val input = byteArrayOf(0x23, 0x56)
        val recorder = MemoryRecorder()
        val verification = mutableListOf<VerificationRead>()
        var armedAttempt = 8L
        val runtime = CaptureRuntime(
            FakeSerialTransport(reads = queueOf(input), beforeReadReturns = { armedAttempt = 9L }),
            recorder, MemoryEvents(),
            rxAdmission = RoverAdmission(),
            physicalReadGeneration = 3L,
            elapsedMillis = { 123L },
            verificationAttemptBeforeRead = { armedAttempt },
            verificationAfterAppend = { attempt, admission, receivedMs, bytes, _, _, _ ->
                verification += VerificationRead(attempt, admission, receivedMs, bytes.copyOf(), recorder.receiverBytes())
            },
        )
        runtime.open()
        try {
            assertEquals(input.size, runtime.readProvisionalOnce(64))
            assertEquals(9L, armedAttempt)
            assertContentEquals(input, recorder.receiverBytes())
            assertEquals(1, verification.size, "The late read must reach the tap with its original attempt")
            assertVerificationRead(verification.single(), 8L, RxAdmission(0, 2, 3, null), input, input)
        } finally {
            runtime.close()
        }
    }

    private data class VerificationRead(
        val attempt: Long,
        val admission: RxAdmission,
        val receivedMs: Long,
        val bytes: ByteArray,
        val savedRx: ByteArray,
    )

    private fun assertVerificationRead(
        read: VerificationRead,
        attempt: Long,
        admission: RxAdmission,
        input: ByteArray,
        savedRx: ByteArray,
    ) {
        assertEquals(attempt, read.attempt)
        assertEquals(admission, read.admission)
        assertEquals(123L, read.receivedMs)
        assertContentEquals(input, read.bytes)
        assertContentEquals(savedRx, read.savedRx, "Raw present when proof tap ran")
    }

    @Test
    fun `replacement RX is retained while its initialization audit is blocked`() {
        val first = byteArrayOf(1, 2, 3)
        val second = byteArrayOf(4, 5)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        val serial = FakeSerialTransport(reads = queueOf(first, second))
        val recorder = MemoryRecorder()
        val admitted = mutableListOf<RxAdmission>()
        val runtime = CaptureRuntime(serial, recorder, MemoryEvents(),
            rxAdmission = RoverAdmission(), physicalReadGeneration = 3,
            admittedAdvisoryFanout = { _, span, _, _, _ -> admitted.add(span) },
            appendTxAudit = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) })
        runtime.open()
        val writer = Thread {
            runCatching { runtime.sendToReceiver(byteArrayOf(9)) }.onFailure(failure::set)
        }.apply { isDaemon = true; start() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(first.size, runtime.readProvisionalOnce(64))
            assertArrayEquals(first, recorder.receiverBytes())
            assertTrue(admitted.isEmpty())
        } finally {
            release.countDown()
            writer.join(5_000)
        }
        failure.get()?.let { throw it }
        assertFalse(writer.isAlive)
        assertEquals(second.size, runtime.readOnce(64))
        assertEquals(first.size.toLong(), admitted.single().rxStart)
        assertArrayEquals(first + second, recorder.receiverBytes())
    }

    @Test
    fun `retired transmit owner keeps the attempt audit but does not touch the wire`() {
        val serial = FakeSerialTransport()
        val attempted = ByteArray(3) { (it + 1).toByte() }
        var current = true
        val audit = mutableListOf<ByteArray>()
        val runtime = CaptureRuntime(serial, object : RawRecorder {
            override fun appendReceiverBytes(bytes: ByteArray) = Unit
            override fun appendCorrectionInputBytes(bytes: ByteArray) = Unit
            override fun appendTransmittedBytes(bytes: ByteArray): Unit = error("wrong TX audit owner")
            override fun close() = Unit
        }, MemoryEvents(), appendTxAudit = { bytes -> audit.add(bytes); current = false })
        runtime.open()
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) {
            runtime.sendToReceiver(attempted, current = { current })
        }
        assertArrayEquals(attempted, audit.single())
        assertTrue(serial.writtenBytes().isEmpty())
    }

    @Test
    fun `solution-only capture still delivers admissions and audits outgoing bytes`() {
        val receiver = byteArrayOf(11, 12, 13)
        val command = byteArrayOf(21, 22)
        val transport = FakeSerialTransport(reads = queueOf(receiver))
        val transmitted = mutableListOf<Byte>()
        val recorder = object : RawRecorder {
            override fun appendReceiverBytes(bytes: ByteArray) = error("Observation RX must not be written")
            override fun appendCorrectionInputBytes(bytes: ByteArray) = error("Corrections must not be persisted")
            override fun appendTransmittedBytes(bytes: ByteArray) { transmitted.addAll(bytes.asList()) }
            override fun close() = Unit
        }
        val observed = mutableListOf<Pair<RxAdmission, ByteArray>>()
        val advisoryTags = mutableListOf<Long>()
        val runtime = CaptureRuntime(transport, recorder, MemoryEvents(), rxAdmission = RoverAdmission(),
            recordObservations = false, physicalReadGeneration = 11L, admittedAdvisoryFanout = { bytes, stamp, tag, _, _ ->
                observed += stamp to bytes
                advisoryTags += tag
            })
        runtime.open()
        assertEquals(receiver.size, runtime.readOnce(32, 7L))
        assertEquals(RxAdmission(0, 3, 11, null), observed.single().first)
        assertEquals(listOf(7L), advisoryTags)
        assertArrayEquals(receiver, observed.single().second)
        runtime.sendToReceiver(command)
        assertArrayEquals(command, transmitted.toByteArray())
    }

    @Test
    fun `read admitted before a slow raw append keeps its original generation and offsets`() {
        val admission = RoverAdmission()
        assertEquals(0L, admission.transition(null, 20L))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val observed = mutableListOf<RxAdmission>()
        val origins = mutableListOf<Any?>()
        val startingOrigin = Any()
        val liveOrigin = Any()
        val currentOrigin = AtomicReference(startingOrigin)
        val raw = mutableListOf<Byte>()
        val failure = AtomicReference<Throwable?>()
        val blocking = object : RawRecorder {
            override fun appendReceiverBytes(bytes: ByteArray) {
                if (raw.isEmpty()) {
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
                raw.addAll(bytes.asList())
            }
            override fun appendTransmittedBytes(bytes: ByteArray) = Unit
            override fun appendCorrectionInputBytes(bytes: ByteArray) = Unit
            override fun close() = Unit
        }
        val first = byteArrayOf(1, 2, 3)
        val gap = byteArrayOf(4, 5)
        val second = byteArrayOf(6, 7, 8)
        val runtime = CaptureRuntime(FakeSerialTransport(reads = queueOf(first, gap, second)),
            blocking, MemoryEvents(), rxAdmission = admission, advisoryOriginBeforeRead = currentOrigin::get,
            admittedAdvisoryFanout = { bytes, stamp, _, _, origin ->
                assertArrayEquals(bytes, raw.takeLast(bytes.size).toByteArray(), "append runs before delivery")
                observed += stamp
                origins += origin
            })
        runtime.open()
        val reader = Thread {
            runCatching { runtime.readOnce(32, 7L) }.onFailure(failure::set)
        }.apply { start() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(3L, admission.transition(20L, null))
            currentOrigin.set(liveOrigin)
        } finally {
            release.countDown()
            reader.join(5_000)
        }
        assertFalse(reader.isAlive)
        failure.get()?.let { throw it }
        runtime.readOnce(32, 7L)
        assertEquals(5L, admission.transition(null, 21L))
        runtime.readOnce(32, 8L)
        assertEquals(listOf(RxAdmission(0, 3, 7, 20), RxAdmission(3, 5, 7, null), RxAdmission(5, 8, 8, 21)), observed)
        assertEquals(listOf(startingOrigin, liveOrigin, liveOrigin), origins)
        assertArrayEquals(first + gap + second, raw.toByteArray())
    }

    @Test
    fun `receiver recovery follows admission order independently of correction generation`() {
        val admission = RoverAdmission()
        admission.transition(null, 20)
        val alreadyAdmitted = admission.admit(3, 7)
        val first = admission.beginRecovery(7, 120)
        assertEquals(alreadyAdmitted.rxEnd, first.afterOffset)
        assertEquals(null, alreadyAdmitted.recovery)
        admission.transition(20, 21)
        val returning = admission.admit(2, 7)
        assertEquals(first.afterOffset, returning.rxStart)
        assertEquals(21L, returning.correctionGeneration)
        assertTrue(returning.recovery === first)
        assertEquals(null, admission.admit(4, 8).recovery)
        val replacement = admission.beginRecovery(8, 121)
        admission.finishRecovery(first)
        assertTrue(admission.admit(2, 8).recovery === replacement)
        admission.finishRecovery(replacement)
        assertEquals(null, admission.admit(1, 8).recovery)
    }

    @Test
    fun `close failures retain throwable identity and still close transport`() {
        val failure = java.nio.channels.ClosedChannelException()
        val received = mutableListOf<CaptureEvent>()
        val transport = FakeSerialTransport()
        val runtime = CaptureRuntime(transport, object : RawRecorder {
            override fun appendReceiverBytes(bytes: ByteArray) = Unit
            override fun appendTransmittedBytes(bytes: ByteArray) = Unit
            override fun appendCorrectionInputBytes(bytes: ByteArray) = Unit
            override fun close() { throw failure }
        }, object : CaptureEventSink {
            override fun recordEvent(event: CaptureEvent) { received += event }
        })
        runtime.open()
        runtime.close()
        assertEquals(false, transport.isOpen)
        assertEquals("recorder-close-error", received.single().type)
        org.junit.jupiter.api.Assertions.assertSame(failure, received.single().failure)
    }

    @Test
    fun `receiver bytes are recorded byte exact before advisory callbacks`() {
        val recorder = MemoryRecorder()
        val events = MemoryEvents()
        val transport = FakeSerialTransport(reads = queueOf(byteArrayOf(0x01, 0x02, 0x03), byteArrayOf()))
        val runtime = CaptureRuntime(
            transport = transport,
            recorder = recorder,
            eventSink = events,
            advisoryReceiverBytes = { error("parser failed") },
        )

        runtime.open()
        val bytesRead = runtime.readOnce(maxBytes = 1024)

        assertEquals(3, bytesRead)
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03), recorder.receiverBytes())
        assertEquals(listOf("advisory-error"), events.types())
        assertEquals(true, transport.isOpen)
    }

    @Test
    fun `failed advisory clocks cannot prevent byte exact reads`() {
        val recorder = MemoryRecorder()
        val events = MemoryEvents()
        val bytes = byteArrayOf(1, 2, 3)
        var delivered = false
        val runtime = CaptureRuntime(FakeSerialTransport(reads = queueOf(bytes)), recorder, events,
            rxAdmission = RoverAdmission(),
            advisoryReadStamp = { error("generation unavailable") },
            elapsedMillis = { error("clock unavailable") },
            advisoryOriginBeforeRead = { error("receiver origin unavailable") },
            admittedAdvisoryFanout = { received, _, stamp, time, origin ->
                assertArrayEquals(bytes, received)
                assertEquals(0L, stamp)
                assertEquals(0L, time)
                assertEquals(null, origin)
                delivered = true
            })
        runtime.open()
        assertArrayEquals(bytes, runtime.readReceiverBytesOnce(8))
        assertArrayEquals(bytes, recorder.receiverBytes())
        assertTrue(delivered)
        assertEquals(listOf("advisory-origin-error", "advisory-clock-error"), events.types())
    }

    @Test
    fun `read receiver bytes returns recorded bytes before advisory callbacks`() {
        val recorder = MemoryRecorder()
        val transport = FakeSerialTransport(reads = queueOf(byteArrayOf(0x41, 0x42, 0x43)))
        val runtime = CaptureRuntime(
            transport = transport,
            recorder = recorder,
            eventSink = MemoryEvents(),
            advisoryReceiverBytes = {
                assertArrayEquals(byteArrayOf(0x41, 0x42, 0x43), recorder.receiverBytes())
            },
        )

        runtime.open()
        val bytes = runtime.readReceiverBytesOnce(maxBytes = 1024)

        assertArrayEquals(byteArrayOf(0x41, 0x42, 0x43), bytes)
        assertArrayEquals(byteArrayOf(0x41, 0x42, 0x43), recorder.receiverBytes())
    }

    @Test
    fun `tx bytes are recorded before they are written to transport`() {
        val recorder = MemoryRecorder()
        val transport = FakeSerialTransport()
        val runtime = CaptureRuntime(transport = transport, recorder = recorder, eventSink = MemoryEvents())

        runtime.open()
        runtime.sendToReceiver(byteArrayOf(0x10, 0x11))

        assertArrayEquals(byteArrayOf(0x10, 0x11), recorder.transmittedBytes())
        assertArrayEquals(byteArrayOf(0x10, 0x11), transport.writtenBytes())
    }

    @Test
    fun `correction bytes are recorded separately before receiver injection`() {
        val recorder = MemoryRecorder()
        val transport = FakeSerialTransport()
        val runtime = CaptureRuntime(transport = transport, recorder = recorder, eventSink = MemoryEvents())

        runtime.open()
        runtime.injectCorrectionBytes(byteArrayOf(0x20, 0x21, 0x22))

        assertArrayEquals(byteArrayOf(0x20, 0x21, 0x22), recorder.correctionBytes())
        assertArrayEquals(byteArrayOf(0x20, 0x21, 0x22), recorder.transmittedBytes())
        assertArrayEquals(byteArrayOf(0x20, 0x21, 0x22), transport.writtenBytes())
    }

    @Test
    fun `correction callback failure does not close receiver transport`() {
        val recorder = MemoryRecorder()
        val events = MemoryEvents()
        val transport = FakeSerialTransport(reads = queueOf(byteArrayOf(0x31)))
        val runtime = CaptureRuntime(
            transport = transport,
            recorder = recorder,
            eventSink = events,
            advisoryReceiverBytes = { error("quality parser failed") },
        )

        runtime.open()
        runtime.injectCorrectionBytes(byteArrayOf(0x40))
        runtime.readOnce(maxBytes = 1024)

        assertEquals(true, transport.isOpen)
        assertArrayEquals(byteArrayOf(0x31), recorder.receiverBytes())
    }

    @Test
    fun `advisory failure plus event sink failure does not hide recorded rx bytes`() {
        val recorder = MemoryRecorder()
        val transport = FakeSerialTransport(reads = queueOf(byteArrayOf(0x51, 0x52)))
        val runtime = CaptureRuntime(
            transport = transport,
            recorder = recorder,
            eventSink = ThrowingEvents(),
            advisoryReceiverBytes = { error("parser failed after raw write") },
        )

        runtime.open()
        val bytesRead = runtime.readOnce(maxBytes = 1024)

        assertEquals(2, bytesRead)
        assertArrayEquals(byteArrayOf(0x51, 0x52), recorder.receiverBytes())
        assertEquals(true, transport.isOpen)
    }

    @Test
    fun `advisory fanout consumer failure plus event sink failure does not throw`() {
        val fanout = AdvisoryFanout(
            eventSink = ThrowingEvents(),
            consumers = listOf(AdvisoryConsumer("bad-sidecar") { error("sidecar failed") }),
        )

        fanout.accept(byteArrayOf(0x61))
    }

    private class FakeSerialTransport(
        private val reads: ArrayDeque<ByteArray> = ArrayDeque(),
        private val beforeReadReturns: () -> Unit = {},
    ) : SerialTransport {
        private val written = mutableListOf<Byte>()

        override var isOpen: Boolean = false
            private set

        override fun open() {
            isOpen = true
        }

        override fun close() {
            isOpen = false
        }

        override fun readAvailable(maxBytes: Int): ByteArray =
            (if (reads.isEmpty()) byteArrayOf() else reads.removeFirst()).also { beforeReadReturns() }

        override fun write(bytes: ByteArray) {
            written += bytes.toList()
        }

        fun writtenBytes(): ByteArray = written.toByteArray()
    }

    private class MemoryRecorder : RawRecorder {
        private val receiver = mutableListOf<Byte>()
        private val transmitted = mutableListOf<Byte>()
        private val corrections = mutableListOf<Byte>()

        override fun appendReceiverBytes(bytes: ByteArray) {
            receiver += bytes.toList()
        }

        override fun appendTransmittedBytes(bytes: ByteArray) {
            transmitted += bytes.toList()
        }

        override fun appendCorrectionInputBytes(bytes: ByteArray) {
            corrections += bytes.toList()
        }

        override fun close() = Unit

        fun receiverBytes(): ByteArray = receiver.toByteArray()
        fun transmittedBytes(): ByteArray = transmitted.toByteArray()
        fun correctionBytes(): ByteArray = corrections.toByteArray()
    }

    private class MemoryEvents : CaptureEventSink {
        private val events = mutableListOf<CaptureEvent>()

        override fun recordEvent(event: CaptureEvent) {
            events += event
        }

        fun types(): List<String> = events.map { it.type }
    }

    private class ThrowingEvents : CaptureEventSink {
        override fun recordEvent(event: CaptureEvent) {
            error("event sidecar failed")
        }
    }

    private fun queueOf(vararg chunks: ByteArray): ArrayDeque<ByteArray> =
        ArrayDeque<ByteArray>().apply { chunks.forEach(::add) }
}
