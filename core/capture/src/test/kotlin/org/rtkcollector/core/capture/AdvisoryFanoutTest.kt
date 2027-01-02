package org.rtkcollector.core.capture

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.core.transport.SerialTransport
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class AdvisoryFanoutTest {
    @Test fun `decoded receiver delivery is ordered and needs no further receiver read`() {
        val first = CountDownLatch(1)
        val release = CountDownLatch(1)
        val complete = CountDownLatch(2)
        val seen = mutableListOf<Int>()
        val events = java.util.concurrent.ConcurrentLinkedQueue<CaptureEvent>()
        val fanout = AsyncAdvisoryFanout(
            delegate = ReceiverBytesConsumer {},
            eventSink = object : CaptureEventSink { override fun recordEvent(event: CaptureEvent) { events.add(event) } },
        )
        try {
            fanout.postDecoded(1, 150) {
                first.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                seen += 1
                complete.countDown()
            }
            assertTrue(first.await(2, TimeUnit.SECONDS))
            fanout.postDecoded(257, 150) { error("overflow must not run") }
            fanout.postDecoded(1, 2 * 1024 * 1024 + 1) { error("oversize output must not run") }
            fanout.postDecoded(1, 150) { seen += 2; complete.countDown() }
            release.countDown()
            assertTrue(complete.await(2, TimeUnit.SECONDS))
            assertEquals(listOf(1, 2), seen)
            assertEquals(listOf("advisory-decoded-overflow"), events.map { it.type })
            assertEquals(0L, fanout.processedThroughMillis, "decoded output is not raw input evidence")
        } finally { release.countDown(); fanout.close() }
    }

    @Test fun `promotion during transport read cannot restamp that read`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val generation = java.util.concurrent.atomic.AtomicLong(-2)
        val transport = object : SerialTransport {
            override val isOpen = true
            override fun open() = Unit
            override fun close() = Unit
            override fun write(bytes: ByteArray) = Unit
            override fun readAvailable(maxBytes: Int): ByteArray {
                started.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                return byteArrayOf(1)
            }
        }
        val raw = OrderedRecorder()
        val stamps = mutableListOf<Long>()
        val runtime = CaptureRuntime(transport, raw, MemoryEvents(),
            advisoryReadStamp = generation::get,
            stampedAdvisoryFanout = { _, stamp, _ ->
                assertEquals(stamps.size + 1, raw.receiverBytes().size)
                stamps += stamp
            })
        val error = AtomicReference<Throwable?>()
        val reader = Thread { runCatching { runtime.readOnce(1) }.onFailure { error.set(it) } }.apply { start() }
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            generation.set(2)
        } finally {
            release.countDown()
            reader.join(3_000)
        }
        assertFalse(reader.isAlive)
        assertNull(error.get())
        runtime.readOnce(1)
        assertEquals(listOf(-2L, 2L), stamps)
        raw.assertReceiverBytes(byteArrayOf(1, 1))
    }

    @Test fun `queued chunks keep their enqueue generation and cannot complete a frame across reconnect`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val stamps = mutableListOf<Pair<Long, Long>>()
        val frames = mutableListOf<List<Byte>>()
        val partial = mutableListOf<Byte>()
        var generation = 1L
        val firstPort = Any()
        val secondPort = Any()
        var clock = 25L
        val fanout = AsyncAdvisoryFanout(
            delegate = ReceiverBytesConsumer { bytes ->
                if (bytes[0] == 1.toByte()) {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                for (byte in bytes) {
                    if (byte == 1.toByte()) partial.clear()
                    if (byte == 1.toByte() || partial.isNotEmpty()) partial += byte
                    if (byte == 2.toByte() && partial.isNotEmpty()) {
                        frames += partial.toList()
                        partial.clear()
                    }
                }
                if (stamps.size == 4) done.countDown()
            },
            eventSink = object : CaptureEventSink { override fun recordEvent(event: CaptureEvent) {} },
            elapsedMillis = { clock },
            onGap = { partial.clear() },
            generation = { generation },
            onChunk = { read -> stamps += read.generation to read.receivedMillis },
        )
        try {
            fanout.accept(byteArrayOf(1), generation, firstPort)
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            clock = 30
            fanout.accept(byteArrayOf(3), generation, firstPort)
            generation = 2
            clock = 40
            fanout.accept(byteArrayOf(2), generation, secondPort)
            clock = 45
            fanout.accept(byteArrayOf(1, 2), generation, secondPort)
            release.countDown()
            assertTrue(done.await(2, TimeUnit.SECONDS))
            assertEquals(listOf(1L to 25L, 1L to 30L, 2L to 40L, 2L to 45L), stamps)
            assertEquals(listOf(listOf<Byte>(1, 2)), frames)
        } finally { release.countDown(); fanout.close() }
    }

    @Test fun `eligibility and promotion do not reset contiguous bytes`() {
        val physical = Any()
        val prePromotion = Any()
        val chunks = mutableListOf<AdvisoryReadContext>()
        val done = CountDownLatch(3)
        var resets = 0
        val fanout = AsyncAdvisoryFanout(
            delegate = ReceiverBytesConsumer {},
            eventSink = MemoryEvents(),
            onGap = { resets++ },
            onChunkProcessed = { chunks += it; done.countDown() },
        )
        try {
            fanout.accept(byteArrayOf(1), 0, prePromotion, continuityOrigin = physical)
            fanout.accept(byteArrayOf(2), -2, physical)
            fanout.accept(byteArrayOf(3), 2, physical)
            assertTrue(done.await(2, TimeUnit.SECONDS))
            assertEquals(0, resets)
            assertEquals(listOf(0L, -2L, 2L), chunks.map { it.generation })
            assertEquals(listOf(prePromotion, physical, physical), chunks.map { it.origin })
        } finally { fanout.close() }
    }

    @Test fun `physical boundaries are reported even when both mock stamps are zero`() {
        val old = Any()
        val reopened = Any()
        val done = CountDownLatch(2)
        val received = mutableListOf<Byte>()
        val contexts = mutableListOf<AdvisoryReadContext>()
        var resets = 0
        val fanout = AsyncAdvisoryFanout(
            delegate = ReceiverBytesConsumer { received += it.single() },
            eventSink = MemoryEvents(),
            onGap = { resets++ },
            onChunkProcessed = { contexts += it; done.countDown() },
        )
        try {
            fanout.accept(byteArrayOf(1), 0, old)
            fanout.accept(byteArrayOf(2), 0, reopened)
            assertTrue(done.await(2, TimeUnit.SECONDS))
            assertSame(old, contexts[0].origin)
            assertSame(reopened, contexts[1].origin)
            assertEquals(listOf(false, true), contexts.map { it.gapBefore })
            assertEquals(1, resets)
            assertEquals(listOf<Byte>(1, 2), received)
        } finally { fanout.close() }
    }

    @Test fun `a dropped valid chunk breaks the evidence for a protocol stall`() {
        val release = CountDownLatch(1)
        val first = CountDownLatch(1)
        val caughtUp = CountDownLatch(1)
        val resumed = CountDownLatch(1)
        val partial = mutableListOf<Int>()
        val health = RecordingHealthMonitor(receiverProtocolStallMillis = 1_000)
        health.reset(0)
        var clock = 100L
        val fanout = AsyncAdvisoryFanout(
            delegate = ReceiverBytesConsumer {
                partial.add(it[0].toInt())
                when (it[0].toInt()) {
                    1 -> { first.countDown(); release.await(5, TimeUnit.SECONDS) }
                    2 -> caughtUp.countDown()
                    4 -> resumed.countDown()
                }
            },
            eventSink = object : CaptureEventSink { override fun recordEvent(event: CaptureEvent) {} },
            queueCapacity = 1, elapsedMillis = { clock },
            onGap = { health.breakProtocolContinuity(it); partial.clear() },
            onProcessing = health::recordReceiverProtocolBytes,
        )
        try {
            fanout.accept(byteArrayOf(1))
            assertTrue(first.await(2, TimeUnit.SECONDS))
            fanout.accept(byteArrayOf(2))
            fanout.accept(byteArrayOf(3))
            release.countDown()
            assertTrue(caughtUp.await(2, TimeUnit.SECONDS))
            clock = 5_000
            fanout.accept(byteArrayOf(4))
            assertTrue(resumed.await(2, TimeUnit.SECONDS))
            assertEquals(listOf(4), partial)
            assertTrue(health.checkReceiverProtocol(clock, true, "UM980").isEmpty())
            health.recordReceiverProtocolBytes(1, clock + 1_000)
            assertTrue(health.checkReceiverProtocol(clock + 1_000, true, "UM980").isNotEmpty())
        } finally { release.countDown(); fanout.close() }
    }

    @Test fun `protocol clock advances through processed invalid data even with permanent backlog`() {
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val health = RecordingHealthMonitor(receiverProtocolStallMillis = 1_000)
        health.reset(0)
        var clock = 500L
        val fanout = AsyncAdvisoryFanout(
            delegate = ReceiverBytesConsumer {
                if (it[0] == 3.toByte()) {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            },
            eventSink = object : CaptureEventSink { override fun recordEvent(event: CaptureEvent) {} },
            elapsedMillis = { clock },
            onProcessing = health::recordReceiverProtocolBytes,
        )
        try {
            fanout.accept(byteArrayOf(1))
            clock = 1_500
            fanout.accept(byteArrayOf(2))
            clock = 30_000
            fanout.accept(byteArrayOf(3))
            fanout.accept(byteArrayOf(4))
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertEquals(1_500L, fanout.processedThroughMillis)
            val event = health.checkReceiverProtocol(fanout.processedThroughMillis, true, "UM980").single()
            assertEquals(1_500L, (event as RecordingHealthEvent.ReceiverProtocolStalled).staleForMillis)
        } finally {
            release.countDown()
            fanout.close()
        }
    }

    @Test
    fun `fanout records warning when advisory consumer fails and continues`() {
        val events = mutableListOf<CaptureEvent>()
        var goodConsumerCalled = false
        val fanout = AdvisoryFanout(
            eventSink = object : CaptureEventSink {
                override fun recordEvent(event: CaptureEvent) {
                    events += event
                }
            },
            consumers = listOf(
                AdvisoryConsumer("bad") { error("parser failed") },
                AdvisoryConsumer("good") { goodConsumerCalled = true },
            ),
        )

        fanout.accept(byteArrayOf(1, 2, 3))

        assertEquals(1, events.size)
        assertEquals("advisory-consumer-error", events.single().type)
        assertEquals(true, goodConsumerCalled)
    }

    @Test
    fun `capture runtime records receiver bytes before advisory fanout`() {
        val recorder = OrderedRecorder()
        val fanout = AdvisoryFanout(
            eventSink = MemoryEvents(),
            consumers = listOf(
                AdvisoryConsumer("order-check") {
                    recorder.assertReceiverBytes(byteArrayOf(0x41, 0x42))
                },
            ),
        )
        val runtime = CaptureRuntime(
            transport = FakeSerialTransport(reads = queueOf(byteArrayOf(0x41, 0x42))),
            recorder = recorder,
            eventSink = MemoryEvents(),
            advisoryFanout = fanout,
        )

        runtime.open()
        runtime.readOnce(maxBytes = 1024)

        assertArrayEquals(byteArrayOf(0x41, 0x42), recorder.receiverBytes())
    }

    @Test
    fun `async fanout drops advisory bytes instead of blocking capture path`() {
        val events = mutableListOf<CaptureEvent>()
        val release = CountDownLatch(1)
        val delegateStarted = CountDownLatch(1)
        val fanout = AsyncAdvisoryFanout(
            delegate = ReceiverBytesConsumer {
                delegateStarted.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
            eventSink = object : CaptureEventSink {
                override fun recordEvent(event: CaptureEvent) {
                    events += event
                }
            },
            queueCapacity = 1,
        )

        try {
            fanout.accept(byteArrayOf(1))
            assertTrue(delegateStarted.await(2, TimeUnit.SECONDS))
            fanout.accept(byteArrayOf(2))
            fanout.accept(byteArrayOf(3))
            fanout.accept(byteArrayOf(4))

            assertTrue(events.isEmpty(), "Queue overflow must not write diagnostics on the receiver thread")
            assertEquals(0L, fanout.processedThroughMillis)
        } finally {
            release.countDown()
            fanout.close()
        }
        assertEquals(1, events.count { it.type == "advisory-queue-dropped" })
        assertEquals(1, events.count { it.type == "advisory-queue-drop-summary" })
        assertTrue(events.single { it.type == "advisory-queue-drop-summary" }.message.contains("2"))
    }

    @Test
    fun `async fanout shutdown leaves in-flight writer callback uninterrupted`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val interrupted = AtomicReference(false)
        val processed = mutableListOf<Byte>()
        val fanout = AsyncAdvisoryFanout(
            delegate = ReceiverBytesConsumer { bytes ->
                processed += bytes.single()
                started.countDown()
                try {
                    release.await()
                } catch (_: InterruptedException) {
                    interrupted.set(true)
                }
                processed += 9
                finished.countDown()
            },
            eventSink = MemoryEvents(),
            queueCapacity = 2,
        )

        fanout.accept(byteArrayOf(1))
        assertTrue(started.await(2, TimeUnit.SECONDS))
        fanout.accept(byteArrayOf(2))

        try {
            assertFalse(fanout.shutdown(0))
            assertFalse(fanout.shutdown(20))
            assertFalse(interrupted.get())
            assertTrue(processed.none { it == 9.toByte() })

            release.countDown()
            assertTrue(finished.await(2, TimeUnit.SECONDS))
            assertTrue(fanout.shutdown(1_000))
            assertTrue(fanout.shutdown(1_000))
            fanout.accept(byteArrayOf(3))

            assertEquals(listOf(1.toByte(), 9.toByte()), processed)
            assertFalse(interrupted.get())
        } finally {
            release.countDown()
            fanout.shutdown(1_000)
        }
    }

    @Test
    fun `async fanout idle shutdown does not escape interrupted exception`() {
        val processed = CountDownLatch(1)
        val uncaught = AtomicReference<Throwable?>()
        val fanout = AsyncAdvisoryFanout(
            delegate = ReceiverBytesConsumer { processed.countDown() },
            eventSink = MemoryEvents(),
        )

        fanout.accept(byteArrayOf(1))
        assertTrue(processed.await(2, TimeUnit.SECONDS))
        val worker = advisoryWorkerOf(fanout)
        worker.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, error ->
            uncaught.set(error)
        }
        assertTrue(waitUntil(2_000) { worker.state == Thread.State.TIMED_WAITING })

        assertTrue(fanout.shutdown(1_000))
        assertNull(uncaught.get())
    }

    @Test
    fun `async fanout close reports timeout while delegate can still write`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val fanout = AsyncAdvisoryFanout(
            delegate = ReceiverBytesConsumer {
                started.countDown()
                while (true) {
                    try {
                        if (release.await(10, TimeUnit.MILLISECONDS)) {
                            break
                        }
                    } catch (_: InterruptedException) {
                        // Simulate a delegate that cannot stop until its writer operation returns.
                    }
                }
                finished.countDown()
            },
            eventSink = MemoryEvents(),
        )

        try {
            fanout.accept(byteArrayOf(1))
            assertTrue(started.await(2, TimeUnit.SECONDS))

            assertFalse(fanout.shutdown(20))
            assertThrows(IllegalStateException::class.java) { fanout.close() }

            release.countDown()
            assertTrue(finished.await(2, TimeUnit.SECONDS))
            assertTrue(fanout.shutdown(1_000))
        } finally {
            release.countDown()
            fanout.shutdown(1_000)
        }
    }

    private class FakeSerialTransport(
        private val reads: ArrayDeque<ByteArray> = ArrayDeque(),
    ) : SerialTransport {
        override var isOpen: Boolean = false
            private set

        override fun open() {
            isOpen = true
        }

        override fun close() {
            isOpen = false
        }

        override fun readAvailable(maxBytes: Int): ByteArray =
            if (reads.isEmpty()) byteArrayOf() else reads.removeFirst()

        override fun write(bytes: ByteArray) = Unit
    }

    private class OrderedRecorder : RawRecorder {
        private val receiver = mutableListOf<Byte>()

        override fun appendReceiverBytes(bytes: ByteArray) {
            receiver += bytes.toList()
        }

        override fun appendTransmittedBytes(bytes: ByteArray) = Unit

        override fun appendCorrectionInputBytes(bytes: ByteArray) = Unit

        override fun close() = Unit

        fun receiverBytes(): ByteArray = receiver.toByteArray()

        fun assertReceiverBytes(expected: ByteArray) {
            assertArrayEquals(expected, receiverBytes())
        }
    }

    private class MemoryEvents : CaptureEventSink {
        override fun recordEvent(event: CaptureEvent) = Unit
    }

    private fun advisoryWorkerOf(fanout: AsyncAdvisoryFanout): Thread =
        AsyncAdvisoryFanout::class.java
            .getDeclaredField("worker")
            .apply { isAccessible = true }
            .get(fanout) as Thread

    private fun waitUntil(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (System.nanoTime() < deadlineNanos) {
            if (condition()) return true
            Thread.sleep(1)
        }
        return condition()
    }

    private fun queueOf(vararg chunks: ByteArray): ArrayDeque<ByteArray> =
        ArrayDeque<ByteArray>().apply { chunks.forEach(::add) }
}
