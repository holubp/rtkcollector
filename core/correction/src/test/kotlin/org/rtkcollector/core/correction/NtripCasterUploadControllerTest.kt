package org.rtkcollector.core.correction

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean

class NtripCasterUploadControllerTest {
    @Test
    fun `http 405 and 503 retain retry behavior but have distinct evidence`() {
        val cases = listOf(
            Triple("HTTP/1.1 405 Method Not Allowed", UploadProgressKind.REJECTION, NtripCasterUploadAlarmHint.SOURCE_METHOD_NOT_ALLOWED),
            Triple("HTTP/1.1 503 Service Unavailable", UploadProgressKind.OUTAGE, null),
            Triple("HTTP/1.1 503 405 Method Not Allowed", UploadProgressKind.OUTAGE, null),
            Triple("HTTP/1.1 4050 Method Not Allowed", UploadProgressKind.OUTAGE, null),
        )
        for ((status, expected, hint) in cases) {
            val events = Collections.synchronizedList(mutableListOf<UploadProgress>())
            val done = CountDownLatch(1)
            val attempts = AtomicInteger()
            val connector = object : NtripSocketConnector {
                override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket = object : NtripSocket {
                    override val input = ByteArrayInputStream("$status\r\n\r\n".toByteArray())
                    override val output = ByteArrayOutputStream()
                    override fun close() = Unit
                }
            }
            val controller = NtripCasterUploadController(
                sessionFactory = { config ->
                    attempts.incrementAndGet()
                    val client = NtripCasterUploadClient(config.request, connector)
                    object : CasterUploadSession {
                        override fun connectOnce(onState: (NtripConnectionState) -> Unit, writeRtcmBytes: (OutputStream) -> Unit) =
                            client.connectOnce(onState, writeRtcmBytes)
                        override fun cancel() = client.cancel()
                    }
                },
                eventSink = { if (it.kind == "final_summary") done.countDown() },
                progressObserver = { events += it },
                delay = {},
            )
            try {
                controller.start(runtimeConfig(policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(stopAfterConsecutiveFailures = 2),
                )))
                assertTrue(done.await(2, TimeUnit.SECONDS))
                val frozen = synchronized(events) { events.toList() }
                val outcomes = frozen.filter { it.kind == expected }
                assertEquals(2, attempts.get(), status)
                assertEquals(2, outcomes.size, status)
                assertTrue(outcomes.first().attempt != outcomes.last().attempt, status)
                assertEquals(outcomes.last().attempt, controller.snapshot().failureAttempt, status)
                assertTrue(outcomes.all { it.failureKind == NtripCasterUploadFailureKind.UNSUPPORTED_RESPONSE && it.alarmHint == hint }, status)
                assertTrue(frozen.none { it.kind == UploadProgressKind.WAITING || (it.kind == UploadProgressKind.REJECTION && expected != UploadProgressKind.REJECTION) }, status)
                assertEquals(NtripCasterUploadStopReason.RETRY_LIMIT.name, controller.snapshot().stopReason)
                assertEquals(2, controller.snapshot().consecutiveFailures)
            } finally { controller.stop(2_000) }
        }
    }

    @Test
    fun `failed write produces stream outage without payload proof`() {
        val entered = CountDownLatch(1)
        val done = CountDownLatch(1)
        val events = Collections.synchronizedList(mutableListOf<UploadProgress>())
        val controller = NtripCasterUploadController(
            sessionFactory = { object : CasterUploadSession {
                override fun connectOnce(onState: (NtripConnectionState) -> Unit, writeRtcmBytes: (OutputStream) -> Unit): NtripCasterUploadResult {
                    onState(NtripConnectionState.STREAMING)
                    entered.countDown()
                    writeRtcmBytes(object : OutputStream() {
                        override fun write(b: Int) { throw IOException("write failed") }
                    })
                    return NtripCasterUploadResult.Completed(0)
                }
                override fun cancel() = Unit
            } },
            eventSink = { if (it.kind == "final_summary") done.countDown() },
            progressObserver = { events += it },
        )
        try {
            controller.start(runtimeConfig(policy = NtripCasterUploadPolicy(
                retry = NtripCasterUploadRetryPolicy(stopAfterConsecutiveFailures = 1),
            )))
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertTrue(controller.offer(validRtcmFrame(), 1005))
            assertTrue(done.await(2, TimeUnit.SECONDS))
            val frozen = synchronized(events) { events.toList() }
            val failure = frozen.single { it.kind == UploadProgressKind.OUTAGE }
            assertEquals(NtripCasterUploadFailureKind.STREAM_FAILED, failure.failureKind)
            assertTrue(frozen.none { it.kind == UploadProgressKind.PAYLOAD_FLUSHED })
            assertEquals(0L, controller.snapshot().bytesUploaded)
        } finally { controller.stop(2_000) }
    }

    @Test
    fun `already admitted callback requires consumer session fence and cannot block stop`() {
        val entered = CountDownLatch(1)
        val callbackEntered = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val stopReturned = CountDownLatch(1)
        val active = AtomicBoolean(true)
        val applied = AtomicInteger()
        val flushedReceipt = AtomicLong(-1)
        val controller = NtripCasterUploadController(
            sessionFactory = { object : CasterUploadSession {
                override fun connectOnce(onState: (NtripConnectionState) -> Unit, writeRtcmBytes: (OutputStream) -> Unit): NtripCasterUploadResult {
                    onState(NtripConnectionState.STREAMING)
                    entered.countDown()
                    writeRtcmBytes(ByteArrayOutputStream())
                    return NtripCasterUploadResult.Completed(0)
                }
                override fun cancel() = Unit
            } },
            progressObserver = {
                if (it.kind == UploadProgressKind.PAYLOAD_FLUSHED) {
                    flushedReceipt.set(it.admittedNanos ?: -1)
                    // Deliberately pause an admitted callback to model the race, not a valid production observer.
                    callbackEntered.countDown()
                    releaseCallback.await()
                    if (active.get()) applied.incrementAndGet()
                }
            },
        )
        val stopper = Thread { controller.stop(0); stopReturned.countDown() }
        try {
            controller.start(runtimeConfig())
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertTrue(controller.offer(validRtcmFrame(), 1005, admittedNanos = 1234L))
            assertTrue(callbackEntered.await(2, TimeUnit.SECONDS))
            assertEquals(1234L, flushedReceipt.get())
            active.set(false)
            stopper.start()
            assertTrue(stopReturned.await(2, TimeUnit.SECONDS))
            releaseCallback.countDown()
            assertTrue(controller.stop(2_000))
            assertEquals(0, applied.get())
        } finally {
            releaseCallback.countDown()
            stopper.join(2_000)
            controller.stop(2_000)
        }
    }

    @Test
    fun `stop during flush does not admit payload proof after retirement`() {
        val entered = CountDownLatch(1)
        val flushEntered = CountDownLatch(1)
        val releaseFlush = CountDownLatch(1)
        val events = Collections.synchronizedList(mutableListOf<UploadProgress>())
        val controller = NtripCasterUploadController(
            sessionFactory = { object : CasterUploadSession {
                override fun connectOnce(onState: (NtripConnectionState) -> Unit, writeRtcmBytes: (OutputStream) -> Unit): NtripCasterUploadResult {
                    onState(NtripConnectionState.STREAMING)
                    entered.countDown()
                    writeRtcmBytes(object : OutputStream() {
                        override fun write(b: Int) = Unit
                        override fun flush() { flushEntered.countDown(); releaseFlush.await() }
                    })
                    return NtripCasterUploadResult.Completed(0)
                }
                override fun cancel() = Unit
            } },
            progressObserver = { events += it },
        )
        try {
            controller.start(runtimeConfig())
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertTrue(controller.offer(validRtcmFrame(), 1005))
            assertTrue(flushEntered.await(2, TimeUnit.SECONDS))
            assertFalse(controller.stop(0))
            releaseFlush.countDown()
            assertTrue(controller.stop(2_000))
            val frozen = synchronized(events) { events.toList() }
            assertEquals(1, frozen.count { it.kind == UploadProgressKind.RETIRED })
            assertTrue(frozen.none { it.kind == UploadProgressKind.PAYLOAD_FLUSHED })
            assertEquals(UploadProgressKind.RETIRED, frozen.last().kind)
            assertEquals(validRtcmFrame().size.toLong(), controller.snapshot().bytesUploaded)
        } finally {
            releaseFlush.countDown()
            controller.stop(2_000)
        }
    }

    @Test
    fun `first eligibility during backoff is route scoped in snapshot and callback`() {
        val delayEntered = CountDownLatch(1)
        val releaseDelay = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val attempts = AtomicInteger()
        val events = Collections.synchronizedList(mutableListOf<UploadProgress>())
        val controller = NtripCasterUploadController(
            sessionFactory = {
                val index = attempts.incrementAndGet()
                object : CasterUploadSession {
                    override fun connectOnce(onState: (NtripConnectionState) -> Unit, writeRtcmBytes: (OutputStream) -> Unit): NtripCasterUploadResult {
                        if (index == 2) { secondEntered.countDown(); releaseSecond.await() }
                        return retryableFailure()
                    }
                    override fun cancel() = Unit
                }
            },
            delay = { delayEntered.countDown(); releaseDelay.await() },
            progressObserver = { events += it },
        )
        try {
            controller.start(runtimeConfig())
            assertTrue(delayEntered.await(2, TimeUnit.SECONDS))
            assertTrue(controller.offer(validRtcmFrame(), 1005))
            val receipt = controller.firstEligibleFrame()!!
            assertEquals(UPLOAD_ROUTE_ATTEMPT, receipt.attempt)
            assertTrue(synchronized(events) { events.none { it.kind == UploadProgressKind.ELIGIBLE } })
            releaseDelay.countDown()
            assertTrue(secondEntered.await(2, TimeUnit.SECONDS))
            val frozen = synchronized(events) { events.toList() }
            assertEquals(receipt, frozen.single { it.kind == UploadProgressKind.ELIGIBLE })
            assertEquals(listOf(UploadProgressKind.DIALING, UploadProgressKind.OUTAGE, UploadProgressKind.ELIGIBLE, UploadProgressKind.DIALING), frozen.map { it.kind })
            assertEquals(receipt, controller.firstEligibleFrame())
        } finally {
            releaseDelay.countDown()
            releaseSecond.countDown()
            controller.stop(2_000)
        }
    }

    @Test
    fun `first eligible receipt is visible during blocked handshake and fenced by stop and restart`() {
        val now = AtomicLong(100)
        val entered = listOf(CountDownLatch(1), CountDownLatch(1))
        val release = listOf(CountDownLatch(1), CountDownLatch(1))
        val sessions = AtomicInteger()
        val events = Collections.synchronizedList(mutableListOf<UploadProgress>())
        val controller = NtripCasterUploadController(
            sessionFactory = {
                val index = sessions.getAndIncrement()
                object : CasterUploadSession {
                    override fun connectOnce(onState: (NtripConnectionState) -> Unit, writeRtcmBytes: (OutputStream) -> Unit): NtripCasterUploadResult {
                        entered[index].countDown()
                        release[index].await()
                        return NtripCasterUploadResult.Completed(0)
                    }
                    override fun cancel() = Unit
                }
            },
            progressObserver = { events += it },
            monotonicNanos = { now.get() },
        )
        try {
            controller.start(runtimeConfig())
            assertTrue(entered[0].await(2, TimeUnit.SECONDS))
            assertNull(controller.firstEligibleFrame())
            assertTrue(controller.offer(byteArrayOf()))
            assertNull(controller.firstEligibleFrame())
            val receiptBeforeOwnershipChange = 200L
            now.set(225)
            assertTrue(controller.offer(validRtcmFrame(), 1005, receiptBeforeOwnershipChange))
            val first = controller.firstEligibleFrame()!!
            assertEquals(UploadProgressKind.ELIGIBLE, first.kind)
            assertEquals(receiptBeforeOwnershipChange, first.monotonicNanos)
            now.set(250)
            assertTrue(controller.offer(validRtcmFrame(), 1005))
            assertEquals(first, controller.firstEligibleFrame())
            assertTrue(synchronized(events) { events.none { it.kind == UploadProgressKind.ELIGIBLE } })
            assertFalse(controller.stop(0))
            assertNull(controller.firstEligibleFrame())
            release[0].countDown()
            assertTrue(controller.stop(2_000))
            assertFalse(synchronized(events) { events.contains(first) })
            assertEquals(250L, synchronized(events) { events.single { it.kind == UploadProgressKind.RETIRED }.monotonicNanos })

            now.set(300)
            controller.start(runtimeConfig())
            assertTrue(entered[1].await(2, TimeUnit.SECONDS))
            assertNull(controller.firstEligibleFrame())
            now.set(400)
            assertTrue(controller.offer(validRtcmFrame(), 1005))
            val second = controller.firstEligibleFrame()!!
            assertEquals(400L, second.monotonicNanos)
            assertEquals(UPLOAD_ROUTE_ATTEMPT, first.attempt)
            assertEquals(UPLOAD_ROUTE_ATTEMPT, second.attempt)
            val dials = synchronized(events) { events.filter { it.kind == UploadProgressKind.DIALING } }
            assertEquals(listOf(100L, 300L), dials.map { it.monotonicNanos })
        } finally {
            release.forEach { it.countDown() }
            controller.stop(2_000)
        }
        assertNull(controller.firstEligibleFrame())
    }

    @Test
    fun `intentional stop retires once without an outage`() {
        val events = Collections.synchronizedList(mutableListOf<UploadProgress>())
        val entered = CountDownLatch(1)
        val controller = NtripCasterUploadController(
            sessionFactory = { object : CasterUploadSession {
                override fun connectOnce(onState: (NtripConnectionState) -> Unit, writeRtcmBytes: (OutputStream) -> Unit): NtripCasterUploadResult {
                    onState(NtripConnectionState.STREAMING)
                    entered.countDown()
                    writeRtcmBytes(ByteArrayOutputStream())
                    return NtripCasterUploadResult.Completed(0)
                }
                override fun cancel() = Unit
            } },
            progressObserver = { events += it },
        )
        try {
            controller.start(runtimeConfig())
            assertTrue(entered.await(2, TimeUnit.SECONDS))
        } finally { assertTrue(controller.stop(2_000)) }
        val frozen = synchronized(events) { events.toList() }
        assertEquals(listOf(UploadProgressKind.DIALING, UploadProgressKind.RETIRED), frozen.map { it.kind })
        assertEquals(frozen[0].attempt, frozen[1].attempt)
    }

    @Test
    fun `retry preserves logical route and exact ordered attempt failures`() {
        val events = Collections.synchronizedList(mutableListOf<UploadProgress>())
        val attempts = AtomicInteger()
        val secondEntered = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val controller = NtripCasterUploadController(
            sessionFactory = {
                val number = attempts.incrementAndGet()
                object : CasterUploadSession {
                    override fun connectOnce(onState: (NtripConnectionState) -> Unit, writeRtcmBytes: (OutputStream) -> Unit): NtripCasterUploadResult {
                        if (number == 2) {
                            secondEntered.countDown()
                            releaseSecond.await()
                        }
                        return retryableFailure()
                    }
                    override fun cancel() = Unit
                }
            },
            delay = {},
            progressObserver = { events += it },
        )
        try {
            controller.start(runtimeConfig())
            assertTrue(secondEntered.await(2, TimeUnit.SECONDS))
            val frozen = synchronized(events) { events.toList() }
            assertEquals(listOf(UploadProgressKind.DIALING, UploadProgressKind.OUTAGE, UploadProgressKind.DIALING), frozen.map { it.kind })
            assertEquals(NtripCasterUploadFailureKind.CONNECT_FAILED, frozen[1].failureKind)
            assertEquals(frozen[0].attempt, frozen[1].attempt)
            assertTrue(frozen[2].attempt > frozen[0].attempt)
            assertTrue(frozen.zipWithNext().all { (a, b) -> a.monotonicNanos <= b.monotonicNanos })
        } finally {
            releaseSecond.countDown()
            controller.stop(2_000)
        }
    }

    @Test
    fun `upload proof follows successful flush and attempts are distinct`() {
        val events = Collections.synchronizedList(mutableListOf<UploadProgress>())
        val observerThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val attempts = AtomicInteger()
        val firstEntered = CountDownLatch(1)
        val releaseHandshake = CountDownLatch(1)
        val flushEntered = CountDownLatch(1)
        val releaseFlush = CountDownLatch(1)
        val failedFlush = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val writes = AtomicInteger()
        val frame = validRtcmFrame()
        val controller = NtripCasterUploadController(
            sessionFactory = {
                val attempt = attempts.incrementAndGet()
                object : CasterUploadSession {
                    override fun connectOnce(
                        onState: (NtripConnectionState) -> Unit,
                        writeRtcmBytes: (OutputStream) -> Unit,
                    ): NtripCasterUploadResult {
                        if (attempt == 1) {
                            firstEntered.countDown()
                            releaseHandshake.await()
                        } else {
                            secondEntered.countDown()
                            releaseSecond.await()
                        }
                        onState(NtripConnectionState.STREAMING)
                        return try {
                            writeRtcmBytes(object : OutputStream() {
                                override fun write(b: Int) = Unit
                                override fun write(b: ByteArray, off: Int, len: Int) { writes.incrementAndGet() }
                                override fun flush() {
                                    if (attempt == 1) {
                                        flushEntered.countDown()
                                        releaseFlush.await()
                                        throw IOException("flush failed")
                                    }
                                }
                            })
                            NtripCasterUploadResult.Completed(0)
                        } catch (e: IOException) {
                            failedFlush.countDown()
                            retryableFailure(e)
                        }
                    }
                    override fun cancel() = Unit
                }
            },
            delay = {},
            progressObserver = { observerThreads += Thread.currentThread(); events += it },
        )
        try {
            controller.start(runtimeConfig())
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
            assertTrue(controller.offer(frame, messageType = 1005))
            val firstReceipt = controller.firstEligibleFrame()
            assertTrue(synchronized(events) { events.none { it.kind == UploadProgressKind.PAYLOAD_FLUSHED } })
            assertTrue(synchronized(observerThreads) { observerThreads.none { it === Thread.currentThread() } })
            releaseHandshake.countDown()
            assertTrue(flushEntered.await(2, TimeUnit.SECONDS))
            assertEquals(1, writes.get())
            assertTrue(synchronized(events) { events.none { it.kind == UploadProgressKind.PAYLOAD_FLUSHED } })
            assertTrue(synchronized(events) { events.any { it.kind == UploadProgressKind.ELIGIBLE } })
            releaseFlush.countDown()
            assertTrue(failedFlush.await(2, TimeUnit.SECONDS))
            assertTrue(secondEntered.await(2, TimeUnit.SECONDS))
            assertEquals(firstReceipt, controller.firstEligibleFrame())
            assertEquals(
                listOf(UploadProgressKind.DIALING, UploadProgressKind.ELIGIBLE, UploadProgressKind.OUTAGE, UploadProgressKind.DIALING),
                synchronized(events) { events.map { it.kind } },
            )
            assertEquals(1, writes.get())
            assertEquals(0L, controller.snapshot().bytesUploaded)
            assertTrue(synchronized(events) { events.none { it.kind == UploadProgressKind.PAYLOAD_FLUSHED } })
            assertTrue(controller.offer(frame, messageType = 1005))
            assertEquals(firstReceipt, controller.firstEligibleFrame())
            releaseSecond.countDown()
            waitUntil { controller.snapshot().bytesUploaded == frame.size.toLong() }
        } finally {
            releaseHandshake.countDown()
            releaseFlush.countDown()
            releaseSecond.countDown()
            controller.stop(2_000)
        }
        val captured = synchronized(events) { events.toList() }
        val dials = captured.filter { it.kind == UploadProgressKind.DIALING }
        assertEquals(2, dials.size)
        assertTrue(dials[0].attempt != dials[1].attempt)
        assertEquals(listOf(dials[1].attempt), captured.filter { it.kind == UploadProgressKind.PAYLOAD_FLUSHED }.map { it.attempt })
    }

    @Test
    fun `typed rejection is distinct from no data safety and cancellation`() {
        val cases = listOf(
            NtripCasterUploadFailureKind.AUTHENTICATION_FAILED to UploadProgressKind.REJECTION,
            NtripCasterUploadFailureKind.AUTHORIZATION_FAILED to UploadProgressKind.REJECTION,
            NtripCasterUploadFailureKind.TLS_FAILED to UploadProgressKind.REJECTION,
            NtripCasterUploadFailureKind.UNSUPPORTED_RESPONSE to UploadProgressKind.OUTAGE,
            NtripCasterUploadFailureKind.NO_RTCM_DATA to UploadProgressKind.NO_DATA_WATCHDOG,
            NtripCasterUploadFailureKind.SAFETY_STOP to UploadProgressKind.WAITING,
            NtripCasterUploadFailureKind.CANCELLED to UploadProgressKind.RETIRED,
            NtripCasterUploadFailureKind.CONNECT_FAILED to UploadProgressKind.OUTAGE,
            NtripCasterUploadFailureKind.EMPTY_RESPONSE to UploadProgressKind.OUTAGE,
            NtripCasterUploadFailureKind.STREAM_FAILED to UploadProgressKind.OUTAGE,
        )
        for ((failureKind, expected) in cases) {
            val events = Collections.synchronizedList(mutableListOf<UploadProgress>())
            val done = CountDownLatch(1)
            val controller = NtripCasterUploadController(
                sessionFactory = { object : CasterUploadSession {
                    override fun connectOnce(onState: (NtripConnectionState) -> Unit, writeRtcmBytes: (OutputStream) -> Unit) =
                        NtripCasterUploadResult.Failure(NtripCasterUploadFailure(failureKind, "redacted", NtripConnectionState.CONNECTING))
                    override fun cancel() = Unit
                } },
                eventSink = { if (it.kind == "final_summary") done.countDown() },
                progressObserver = { events += it },
            )
            try {
                controller.start(runtimeConfig(policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(stopAfterConsecutiveFailures = 1),
                )))
                assertTrue(done.await(2, TimeUnit.SECONDS), failureKind.name)
            } finally { controller.stop(2_000) }
            val captured = synchronized(events) { events.toList() }
            val kinds = captured.map { it.kind }
            assertTrue(kinds.contains(expected), failureKind.name)
            assertEquals(failureKind, captured.single { it.kind == expected }.failureKind, failureKind.name)
            if (expected != UploadProgressKind.REJECTION) assertFalse(kinds.contains(UploadProgressKind.REJECTION), failureKind.name)
            assertFalse(kinds.contains(UploadProgressKind.PAYLOAD_FLUSHED), failureKind.name)
        }
    }

    @Test
    fun `observer exception does not change successful upload report or close`() {
        val entered = CountDownLatch(1)
        val observerCalls = AtomicInteger()
        val cancelled = AtomicBoolean()
        val frame = validRtcmFrame()
        val controller = NtripCasterUploadController(
            sessionFactory = { object : CasterUploadSession {
                override fun connectOnce(onState: (NtripConnectionState) -> Unit, writeRtcmBytes: (OutputStream) -> Unit): NtripCasterUploadResult {
                    onState(NtripConnectionState.STREAMING)
                    entered.countDown()
                    writeRtcmBytes(ByteArrayOutputStream())
                    return NtripCasterUploadResult.Completed(frame.size.toLong())
                }
                override fun cancel() { cancelled.set(true) }
            } },
            progressObserver = { observerCalls.incrementAndGet(); throw IllegalStateException("observer") },
        )
        try {
            controller.start(runtimeConfig())
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertTrue(controller.offer(frame, 1005))
            waitUntil { controller.snapshot().bytesUploaded == frame.size.toLong() }
        } finally { assertTrue(controller.stop(2_000)) }
        assertTrue(cancelled.get())
        assertEquals(frame.size.toLong(), controller.snapshot().bytesUploaded)
        assertNull(controller.snapshot().lastError)
        assertTrue(observerCalls.get() > 0)
    }

    private fun validRtcmFrame(): ByteArray {
        val frame = byteArrayOf(0xd3.toByte(), 0, 2, 0x3e, 0xd0.toByte(), 0, 0, 0)
        val crc = Rtcm3Extractor.crc24q(frame, frame.size - 3)
        frame[5] = (crc shr 16).toByte()
        frame[6] = (crc shr 8).toByte()
        frame[7] = crc.toByte()
        return frame
    }

    @Test fun `unexpected retry-wait interruption does not bypass minimum reconnect delay`() {
        val retry = CountDownLatch(1)
        val secondAttempt = CountDownLatch(1)
        val attempts = AtomicInteger()
        val controller = NtripCasterUploadController(uploadOnce = { _, _, _ ->
            if (attempts.incrementAndGet() > 1) secondAttempt.countDown()
            retryableFailure()
        }, eventSink = { if (it.kind == "retry_scheduled") retry.countDown() })
        try {
            controller.start(runtimeConfig())
            assertTrue(retry.await(2, TimeUnit.SECONDS))
            val field = controller.javaClass.getDeclaredField("worker").apply { isAccessible = true }
            val worker = field.get(controller) as Thread
            waitUntil { worker.state == Thread.State.TIMED_WAITING }
            worker.interrupt()
            assertFalse(secondAttempt.await(100, TimeUnit.MILLISECONDS))
        } finally { controller.stop(2_000) }
    }

    @Test fun `Stop cannot deliver a stale injected-delay interrupt to a later event writer`() {
        val delayEntered = CountDownLatch(1); val releaseDelay = CountDownLatch(1)
        val summaryEntered = CountDownLatch(1); val releaseSummary = CountDownLatch(1)
        val interrupted = AtomicBoolean()
        val controller = NtripCasterUploadController(uploadOnce = { _, _, _ -> retryableFailure() },
            delay = { delayEntered.countDown(); releaseDelay.await() }, eventSink = {
                if (it.kind == "final_summary") {
                    summaryEntered.countDown()
                    try { releaseSummary.await() } catch (_: InterruptedException) { interrupted.set(true) }
                }
            })
        val stopper = Thread { controller.stop(0) }
        try {
            controller.start(runtimeConfig())
            assertTrue(delayEntered.await(2, TimeUnit.SECONDS))
            val wake = controller.javaClass.getDeclaredField("retryWaitLock").apply { isAccessible = true }.get(controller)
            val running = controller.javaClass.getDeclaredField("running").apply { isAccessible = true }
            synchronized(wake) {
                stopper.start()
                waitUntil { !running.getBoolean(controller) }
                releaseDelay.countDown()
                assertTrue(summaryEntered.await(2, TimeUnit.SECONDS))
            }
            stopper.join(2_000)
            releaseSummary.countDown()
            assertTrue(controller.stop(2_000))
            assertFalse(interrupted.get())
        } finally {
            releaseDelay.countDown(); releaseSummary.countDown()
            stopper.join(2_000); controller.stop(2_000)
        }
    }

    @Test
    fun `stop does not interrupt event writer callback and emits final summary once`() {
        val callbackStarted = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val callbackInterrupted = AtomicBoolean(false)
        val finalSummaries = AtomicInteger()
        val controller = NtripCasterUploadController(
            uploadOnce = { _, _, _ -> retryableFailure() },
            eventSink = { event ->
                if (event.kind == "connect_attempt") {
                    callbackStarted.countDown()
                    try {
                        releaseCallback.await()
                    } catch (_: InterruptedException) {
                        callbackInterrupted.set(true)
                    }
                }
                if (event.kind == "final_summary") finalSummaries.incrementAndGet()
            },
        )

        try {
            controller.start(runtimeConfig())
            assertTrue(callbackStarted.await(2, TimeUnit.SECONDS))
            assertFalse(controller.stop(timeoutMillis = 0))
            assertFalse(controller.stop(timeoutMillis = 20))
            assertFalse(callbackInterrupted.get())
            assertEquals(0, finalSummaries.get())

            releaseCallback.countDown()
            waitUntil { finalSummaries.get() == 1 }
            assertTrue(controller.stop(timeoutMillis = 2_000))
            assertTrue(controller.stop(timeoutMillis = 2_000))
            assertEquals(1, finalSummaries.get())
            assertFalse(callbackInterrupted.get())
        } finally {
            releaseCallback.countDown()
            controller.stop(timeoutMillis = 2_000)
        }
    }

    @Test
    fun `stop wakes production retry wait without worker interruption`() {
        val retryScheduled = CountDownLatch(1)
        val attempts = AtomicInteger()
        val controller = NtripCasterUploadController(
            uploadOnce = { _, _, _ ->
                attempts.incrementAndGet()
                retryableFailure()
            },
            eventSink = { if (it.kind == "retry_scheduled") retryScheduled.countDown() },
        )

        controller.start(
            runtimeConfig(
                policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(
                        mode = NtripCasterUploadRetryMode.FIXED,
                        fixedReconnectDelayMillis = 60_000,
                        stopAfterFailuresEnabled = false,
                    ),
                ),
            ),
        )
        assertTrue(retryScheduled.await(2, TimeUnit.SECONDS))

        val stoppedAt = System.nanoTime()
        assertTrue(controller.stop(timeoutMillis = 500))
        val stopMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - stoppedAt)

        assertTrue(stopMillis < 500)
        assertEquals(1, attempts.get())
    }

    @Test
    fun `stop preserves final accepted upload bytes while output callback is blocked`() {
        val callbackStarted = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val callbackInterrupted = AtomicBoolean(false)
        val written = Collections.synchronizedList(mutableListOf<Byte>())
        val controller = NtripCasterUploadController(
            uploadOnce = { _, onState, writeRtcmBytes ->
                onState(NtripConnectionState.STREAMING)
                writeRtcmBytes(object : OutputStream() {
                    override fun write(value: Int) {
                        callbackStarted.countDown()
                        try {
                            releaseCallback.await()
                        } catch (_: InterruptedException) {
                            callbackInterrupted.set(true)
                        }
                        written += value.toByte()
                    }
                })
                NtripCasterUploadResult.Completed(written.size.toLong())
            },
        )

        try {
            controller.start(runtimeConfig())
            waitUntil { controller.snapshot().state == "STREAMING" }
            assertTrue(controller.offer(byteArrayOf(0x41, 0x42)))
            assertTrue(callbackStarted.await(2, TimeUnit.SECONDS))
            assertFalse(controller.stop(timeoutMillis = 20))
            assertFalse(callbackInterrupted.get())
            assertTrue(written.isEmpty())

            releaseCallback.countDown()
            waitUntil { controller.snapshot().bytesUploaded == 2L }
            assertTrue(controller.stop(timeoutMillis = 2_000))
            assertEquals(listOf(0x41.toByte(), 0x42.toByte()), written)
            assertFalse(callbackInterrupted.get())
        } finally {
            releaseCallback.countDown()
            controller.stop(timeoutMillis = 2_000)
        }
    }

    @Test
    fun `offer returns false and records dropped bytes when queue is full`() {
        val enteredUpload = CountDownLatch(1)
        val eventKinds = Collections.synchronizedList(mutableListOf<String>())
        val controller = NtripCasterUploadController(
            capacityChunks = 1,
            uploadOnce = { _, onState, _ ->
                onState(NtripConnectionState.STREAMING)
                enteredUpload.countDown()
                Thread.sleep(300)
                retryableFailure()
            },
            delay = {},
            eventSink = { eventKinds += it.kind },
        )

        controller.start(runtimeConfig())
        assertTrue(enteredUpload.await(2, TimeUnit.SECONDS))

        val first = controller.offer(byteArrayOf(1), messageType = 1005)
        val second = controller.offer(byteArrayOf(2, 3), messageType = 1077)

        controller.stop()
        assertTrue(first)
        assertFalse(second)
        assertEquals(2, controller.snapshot().bytesDropped)
        assertTrue(eventKinds.contains("queue_drop"))
    }

    @Test
    fun `fixed retry uses configured delay of at least ten seconds`() {
        val delays = Collections.synchronizedList(mutableListOf<Long>())
        val expectedRetriesScheduled = CountDownLatch(1)
        val holdRetryWorker = CountDownLatch(1)
        val controller = NtripCasterUploadController(
            uploadOnce = { _, _, _ -> retryableFailure() },
            delay = { retryDelayMillis ->
                delays += retryDelayMillis
                if (delays.size == 3) {
                    expectedRetriesScheduled.countDown()
                    holdRetryWorker.await()
                }
            },
        )

        controller.start(
            runtimeConfig(
                policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(
                        mode = NtripCasterUploadRetryMode.FIXED,
                        fixedReconnectDelayMillis = 10_000,
                        stopAfterFailuresEnabled = false,
                    ),
                ),
            ),
        )
        assertTrue(expectedRetriesScheduled.await(2, TimeUnit.SECONDS))
        assertTrue(controller.stop())

        assertEquals(listOf(10_000L, 10_000L, 10_000L), delays.take(3))
        assertEquals(10_000L, controller.snapshot().currentRetryDelayMillis)
    }

    @Test
    fun `adaptive retry backs off to configured maximum`() {
        val delays = Collections.synchronizedList(mutableListOf<Long>())
        val expectedRetriesScheduled = CountDownLatch(1)
        val holdRetryWorker = CountDownLatch(1)
        val controller = NtripCasterUploadController(
            uploadOnce = { _, _, _ -> retryableFailure() },
            delay = { retryDelayMillis ->
                delays += retryDelayMillis
                if (delays.size == 4) {
                    expectedRetriesScheduled.countDown()
                    holdRetryWorker.await()
                }
            },
        )

        controller.start(
            runtimeConfig(
                policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(
                        mode = NtripCasterUploadRetryMode.ADAPTIVE,
                        adaptiveInitialDelayMillis = 10_000,
                        adaptiveMaxDelayMillis = 25_000,
                        stopAfterFailuresEnabled = false,
                    ),
                ),
            ),
        )
        assertTrue(expectedRetriesScheduled.await(2, TimeUnit.SECONDS))
        assertTrue(controller.stop())

        assertEquals(listOf(10_000L, 20_000L, 25_000L, 25_000L), delays.take(4))
    }

    @Test
    fun `auth failure stops immediately without retry`() {
        val attempts = AtomicInteger()
        val eventKinds = Collections.synchronizedList(mutableListOf<String>())
        val eventMessages = Collections.synchronizedList(mutableListOf<String>())
        val hostileMessage = "Authorization: Basic secret POST /PRIVATE HTTP/1.1 certificate-marker private-key-marker"
        val controller = NtripCasterUploadController(
            uploadOnce = { _, _, _ ->
                attempts.incrementAndGet()
                NtripCasterUploadResult.Failure(
                    NtripCasterUploadFailure(
                        kind = NtripCasterUploadFailureKind.AUTHORIZATION_FAILED,
                        message = hostileMessage,
                        state = NtripConnectionState.AUTHENTICATING,
                    ),
                )
            },
            delay = {},
            eventSink = {
                eventKinds += it.kind
                eventMessages += it.message
            },
        )

        controller.start(runtimeConfig())
        waitUntil { controller.snapshot().state == "AUTH_ERROR" }

        assertEquals(1, attempts.get())
        assertEquals("NTRIP caster upload authorization failed.", controller.snapshot().lastError)
        assertFalse(eventMessages.joinToString().contains(hostileMessage))
        assertFalse(eventKinds.contains("retry_scheduled"))
        assertTrue(eventKinds.contains("connect_attempt"))
        assertTrue(eventKinds.contains("auth_stop"))
        assertTrue(eventKinds.contains("final_summary"))
    }

    @Test
    fun `unexpected upload exception text cannot reach controller status or events`() {
        val markers = listOf("password-marker", "POST /PRIVATE HTTP/1.1", "certificate-marker", "private-key-marker")
        val events = Collections.synchronizedList(mutableListOf<NtripCasterUploadEvent>())
        val controller = NtripCasterUploadController(
            uploadOnce = { _, _, _ -> throw IOException(markers.joinToString(" ")) },
            delay = {},
            eventSink = { events += it },
        )
        controller.start(runtimeConfig(policy = NtripCasterUploadPolicy(
            retry = NtripCasterUploadRetryPolicy(stopAfterConsecutiveFailures = 1),
        )))
        waitUntil { controller.snapshot().stopReason == NtripCasterUploadStopReason.RETRY_LIMIT.name }
        controller.stop()

        val exposed = controller.snapshot().lastError.orEmpty() + events.joinToString { it.message }
        markers.forEach { assertFalse(exposed.contains(it)) }
        assertTrue(controller.snapshot().lastError.orEmpty().contains("stream failed"))
    }

    @Test
    fun `stop after consecutive retryable failures`() {
        val attempts = AtomicInteger()
        val controller = NtripCasterUploadController(
            uploadOnce = { _, _, _ ->
                attempts.incrementAndGet()
                retryableFailure()
            },
            delay = {},
        )

        controller.start(
            runtimeConfig(
                policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(
                        mode = NtripCasterUploadRetryMode.FIXED,
                        fixedReconnectDelayMillis = 10_000,
                        stopAfterFailuresEnabled = true,
                        stopAfterConsecutiveFailures = 2,
                    ),
                ),
            ),
        )
        waitUntil { controller.snapshot().stopReason == NtripCasterUploadStopReason.RETRY_LIMIT.name }

        assertEquals(2, attempts.get())
        assertEquals("STOPPED", controller.snapshot().state)
        assertEquals(2, controller.snapshot().consecutiveFailures)
    }

    @Test
    fun `connected upload with no RTCM for watchdog interval stops upload`() {
        val attempts = AtomicInteger()
        val eventKinds = Collections.synchronizedList(mutableListOf<String>())
        val progress = Collections.synchronizedList(mutableListOf<UploadProgress>())
        val clockStartedAtNanos = System.nanoTime()
        val enteredStreaming = CountDownLatch(1)
        val controller = NtripCasterUploadController(
            uploadOnce = { _, onState, writeRtcmBytes ->
                attempts.incrementAndGet()
                onState(NtripConnectionState.STREAMING)
                enteredStreaming.countDown()
                writeRtcmBytes(ByteArrayOutputStream())
                NtripCasterUploadResult.Completed(0)
            },
            delay = {},
            clockMillis = {
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - clockStartedAtNanos) * 100L
            },
            eventSink = { eventKinds += it.kind },
            progressObserver = { progress += it },
        )

        controller.start(
            runtimeConfig(
                policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(
                        mode = NtripCasterUploadRetryMode.FIXED,
                        fixedReconnectDelayMillis = 10_000,
                        stopAfterFailuresEnabled = false,
                    ),
                    safety = NtripCasterUploadSafetyPolicy(noDataTimeoutMillis = 12_000),
                ),
            ),
        )
        assertTrue(enteredStreaming.await(2, TimeUnit.SECONDS))
        waitUntil { controller.snapshot().state == "STOPPED" }

        assertEquals(1, attempts.get())
        assertEquals(NtripCasterUploadStopReason.NO_RTCM_DATA.name, controller.snapshot().stopReason)
        assertNull(controller.snapshot().lastError)
        assertTrue(eventKinds.contains("no_data"))
        assertTrue(eventKinds.contains("safety_stop"))
        assertFalse(eventKinds.contains("retry_scheduled"))
        val evidence = synchronized(progress) { progress.toList() }
        assertEquals(NtripCasterUploadFailureKind.NO_RTCM_DATA, evidence.single { it.kind == UploadProgressKind.NO_DATA_WATCHDOG }.failureKind)
        assertTrue(evidence.none { it.kind == UploadProgressKind.WAITING || it.kind == UploadProgressKind.PAYLOAD_FLUSHED })
        controller.stop()
    }

    @Test
    fun `successful uploaded RTCM resets consecutive failure count`() {
        val attempts = AtomicInteger()
        val enteredStreaming = CountDownLatch(1)
        val controller = NtripCasterUploadController(
            uploadOnce = { _, onState, writeRtcmBytes ->
                when (attempts.incrementAndGet()) {
                    1 -> retryableFailure()
                    else -> {
                        onState(NtripConnectionState.STREAMING)
                        enteredStreaming.countDown()
                        writeRtcmBytes(ByteArrayOutputStream())
                        NtripCasterUploadResult.Completed(0)
                    }
                }
            },
            delay = {},
        )

        controller.start(
            runtimeConfig(
                policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(
                        mode = NtripCasterUploadRetryMode.ADAPTIVE,
                        adaptiveInitialDelayMillis = 10_000,
                        adaptiveMaxDelayMillis = 20_000,
                        stopAfterFailuresEnabled = false,
                    ),
                ),
            ),
        )
        assertTrue(enteredStreaming.await(2, TimeUnit.SECONDS))
        waitUntil { controller.snapshot().consecutiveFailures == 1 }
        assertTrue(controller.offer(byteArrayOf(1, 2, 3), messageType = 1005))
        waitUntil { controller.snapshot().bytesUploaded >= 3 }

        assertEquals(0, controller.snapshot().consecutiveFailures)
        controller.stop()
    }

    @Test
    fun `statistics count only actually written uploaded chunks by message type`() {
        val enteredStreaming = CountDownLatch(1)
        val thirdWriteFailed = CountDownLatch(1)
        val output = FailOnWriteNumberOutputStream(failOnWriteNumber = 3)
        val controller = NtripCasterUploadController(
            uploadOnce = { _, onState, writeRtcmBytes ->
                onState(NtripConnectionState.STREAMING)
                enteredStreaming.countDown()
                runCatching { writeRtcmBytes(output) }
                    .fold(
                        onSuccess = { NtripCasterUploadResult.Completed(output.totalBytesWritten.toLong()) },
                        onFailure = {
                            thirdWriteFailed.countDown()
                            retryableFailure(it)
                        },
                    )
            },
            delay = {},
        )

        controller.start(
            runtimeConfig(
                policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(
                        mode = NtripCasterUploadRetryMode.FIXED,
                        fixedReconnectDelayMillis = 10_000,
                        stopAfterFailuresEnabled = false,
                    ),
                ),
            ),
        )
        assertTrue(enteredStreaming.await(2, TimeUnit.SECONDS))

        val first = byteArrayOf(1, 2, 3, 4)
        val second = byteArrayOf(5, 6, 7, 8, 9)
        val third = byteArrayOf(10, 11, 12, 13, 14, 15)
        assertTrue(controller.offer(first, messageType = 1005))
        assertTrue(controller.offer(second, messageType = 1077))
        assertTrue(controller.offer(third, messageType = 1077))
        try {
            // The totals and per-type samples are independent reads while a write is completing.
            assertTrue(thirdWriteFailed.await(2, TimeUnit.SECONDS))
            val snapshot = controller.snapshot()
            assertEquals((first.size + second.size).toLong(), snapshot.bytesUploaded)
            assertTrue(snapshot.totalRtcmHz > 0.0)
            val rates = snapshot.messageRates.associate { it.messageType to it.hz }
            assertEquals(setOf(1005, 1077), rates.keys)
            assertTrue(rates.values.all { it > 0.0 })
            assertEquals(rates[1005], rates[1077])
            assertEquals(rates.values.sum(), snapshot.totalRtcmHz, 0.000001)
        } finally {
            controller.stop()
        }
    }

    @Test
    fun `bitrate safety stop stops upload and reports safety reason`() {
        val enteredStreaming = CountDownLatch(1)
        val eventKinds = Collections.synchronizedList(mutableListOf<String>())
        val clock = AtomicLong(0L)
        val controller = NtripCasterUploadController(
            uploadOnce = { _, onState, writeRtcmBytes ->
                onState(NtripConnectionState.STREAMING)
                enteredStreaming.countDown()
                writeRtcmBytes(ByteArrayOutputStream())
                NtripCasterUploadResult.Completed(0)
            },
            delay = {},
            clockMillis = { clock.get() },
            eventSink = { eventKinds += it.kind },
        )

        controller.start(
            runtimeConfig(
                policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(stopAfterFailuresEnabled = false),
                    safety = NtripCasterUploadSafetyPolicy(
                        enabled = true,
                        maxBitrateKbps = 1.0,
                        bitrateWindowMillis = 1_000,
                        maxSessionUploadBytes = 1024 * 1024,
                    ),
                ),
            ),
        )
        assertTrue(enteredStreaming.await(2, TimeUnit.SECONDS))
        assertTrue(controller.offer(ByteArray(1_000) { 0x55 }, messageType = 1077))
        waitUntil { controller.snapshot().stopReason == NtripCasterUploadStopReason.BITRATE_LIMIT.name }

        assertEquals(NtripCasterUploadStopReason.BITRATE_LIMIT.name, controller.snapshot().stopReason)
        assertTrue(eventKinds.contains("safety_stop"))
    }

    @Test
    fun `session volume safety stop stops upload and reports safety reason`() {
        val enteredStreaming = CountDownLatch(1)
        val controller = NtripCasterUploadController(
            uploadOnce = { _, onState, writeRtcmBytes ->
                onState(NtripConnectionState.STREAMING)
                enteredStreaming.countDown()
                writeRtcmBytes(ByteArrayOutputStream())
                NtripCasterUploadResult.Completed(0)
            },
            delay = {},
        )

        controller.start(
            runtimeConfig(
                policy = NtripCasterUploadPolicy(
                    retry = NtripCasterUploadRetryPolicy(stopAfterFailuresEnabled = false),
                    safety = NtripCasterUploadSafetyPolicy(
                        enabled = true,
                        maxBitrateKbps = 10_000.0,
                        bitrateWindowMillis = 1_000,
                        maxSessionUploadBytes = 3,
                    ),
                ),
            ),
        )
        assertTrue(enteredStreaming.await(2, TimeUnit.SECONDS))
        assertTrue(controller.offer(byteArrayOf(1, 2, 3, 4), messageType = 1006))
        waitUntil { controller.snapshot().stopReason == NtripCasterUploadStopReason.SESSION_VOLUME_LIMIT.name }

        assertEquals(NtripCasterUploadStopReason.SESSION_VOLUME_LIMIT.name, controller.snapshot().stopReason)
    }

    @Test
    fun `stop reports false until an uncooperative upload worker has terminated`() {
        val enteredSession = CountDownLatch(1)
        val releaseSession = CountDownLatch(1)
        val eventKinds = Collections.synchronizedList(mutableListOf<String>())
        val controller = NtripCasterUploadController(
            sessionFactory = {
                object : CasterUploadSession {
                    override fun connectOnce(
                        onState: (NtripConnectionState) -> Unit,
                        writeRtcmBytes: (OutputStream) -> Unit,
                    ): NtripCasterUploadResult {
                        onState(NtripConnectionState.STREAMING)
                        enteredSession.countDown()
                        while (releaseSession.count > 0L) {
                            runCatching { releaseSession.await(50, TimeUnit.MILLISECONDS) }
                        }
                        return NtripCasterUploadResult.Completed(0)
                    }

                    override fun cancel() = Unit
                }
            },
            eventSink = { eventKinds += it.kind },
        )

        controller.start(runtimeConfig())
        assertTrue(enteredSession.await(2, TimeUnit.SECONDS))

        assertFalse(controller.stop(timeoutMillis = 20))
        assertFalse(eventKinds.contains("final_summary"))

        releaseSession.countDown()
        assertTrue(controller.stop(timeoutMillis = 2_000))
        assertTrue(eventKinds.contains("final_summary"))
        val eventCountAfterConfirmedStop = eventKinds.size
        Thread.sleep(50)
        assertEquals(eventCountAfterConfirmedStop, eventKinds.size)
    }

    private fun runtimeConfig(
        policy: NtripCasterUploadPolicy = NtripCasterUploadPolicy(
            retry = NtripCasterUploadRetryPolicy(
                mode = NtripCasterUploadRetryMode.FIXED,
                fixedReconnectDelayMillis = 10_000,
                stopAfterFailuresEnabled = false,
            ),
        ),
    ): NtripCasterUploadRuntimeConfig =
        NtripCasterUploadRuntimeConfig(
            request = NtripCasterUploadRequest(
                host = "caster.example",
                port = 2101,
                mountpoint = "BASE",
                credentials = null,
            ),
            policy = policy,
        )

    private fun retryableFailure(cause: Throwable? = null): NtripCasterUploadResult.Failure =
        NtripCasterUploadResult.Failure(
            NtripCasterUploadFailure(
                kind = NtripCasterUploadFailureKind.CONNECT_FAILED,
                message = "network down",
                state = NtripConnectionState.CONNECTING,
                cause = cause,
            ),
        )

    private fun waitUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10)
        }
        error("Condition was not met before timeout.")
    }
}

private class FailOnWriteNumberOutputStream(
    private val failOnWriteNumber: Int,
) : OutputStream() {
    private var writeCount: Int = 0
    var totalBytesWritten: Int = 0
        private set

    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()))
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        writeCount += 1
        if (writeCount == failOnWriteNumber) {
            throw IOException("Simulated write failure")
        }
        totalBytesWritten += length
    }
}
