package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@org.junit.jupiter.api.Timeout(20)
class ReceiverRecoveryOwnershipTest {
    @Test fun `an ambiguous sibling does not undo a denial on a still attached receiver`() {
        val consent = UsbRecoveryConsent()
        consent.begin(1)
        consent.observe(3)
        assertTrue(consent.complete(requireNotNull(consent.request()), false))
        consent.observeCandidates(null, listOf(3, 4))
        consent.observeCandidates(3, listOf(3))
        assertTrue(consent.denied)
        assertNull(consent.request())
        consent.observeCandidates(null, emptyList())
        consent.observeCandidates(3, listOf(3))
        assertNotNull(consent.request())
    }

    @Test fun `shutdown timeout fences subsequent commands but waits for native TX before cleanup`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val continued = AtomicBoolean()
        val producer = ShutdownCommandProducer { allowed ->
            entered.countDown()
            release.await()
            if (allowed()) continued.set(true)
        }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertFalse(producer.await(10))
            assertFalse(producer.await(10))
        } finally { release.countDown() }
        assertTrue(producer.await(2_000))
        assertFalse(continued.get())
    }

    @Test fun `recovery never claims a sibling or arbitrarily picks a new receiver`() {
        val siblings = setOf(2)
        assertEquals(1, reconnectDeviceId(1, siblings, listOf(2, 1)))
        assertNull(reconnectDeviceId(1, siblings, listOf(2)))
        assertNull(reconnectDeviceId(1, siblings, listOf(2, 3, 4)))
        assertEquals(3, reconnectDeviceId(1, siblings, listOf(2, 3)))
        assertEquals(4, reconnectDeviceId(1, siblings, listOf(1, 3, 4), "original",
            mapOf(1 to "different", 3 to "other", 4 to "original")))
        assertNull(reconnectDeviceId(1, siblings, listOf(3, 4), "original",
            mapOf(3 to "original", 4 to "original")))
        assertNull(reconnectDeviceId(1, siblings, listOf(3), "original", mapOf(3 to "other")))
    }

    @Test fun `shutdown cannot start more commands forever after stop`() {
        val budget = ShutdownCommandBudget(1000)
        budget.requireTime(10999)
        assertThrows(IllegalStateException::class.java) { budget.requireTime(11000) }
    }

    @Test fun `USB retirement waits for both IN and OUT without serializing them`() {
        val gate = org.rtkcollector.app.usb.UsbIoGate()
        val pool = Executors.newFixedThreadPool(3)
        val active = CountDownLatch(2)
        val release = CountDownLatch(1)
        try {
            val transfers = List(2) { pool.submit { gate.transfer { active.countDown(); release.await() } } }
            assertTrue(active.await(3, TimeUnit.SECONDS))
            assertThrows(IllegalStateException::class.java) {
                gate.retire(10) { fail<Unit>("Never retire an in-flight handle") }
            }
            val attempt = CountDownLatch(1)
            val close = pool.submit { attempt.countDown(); gate.retire(3000) { assertEquals(0L, release.count) } }
            assertTrue(attempt.await(3, TimeUnit.SECONDS))
            assertThrows(java.util.concurrent.TimeoutException::class.java) { close.get(100, TimeUnit.MILLISECONDS) }
            release.countDown()
            transfers.forEach { it.get(3, TimeUnit.SECONDS) }
            close.get(3, TimeUnit.SECONDS)
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun `FTDI prefixes are removed per packet`() {
        val bytes = ByteArray(140) { it.toByte() }
        assertArrayEquals(bytes.copyOfRange(2, 64) + bytes.copyOfRange(66, 128) + bytes.copyOfRange(130, 133),
            org.rtkcollector.app.usb.AndroidUsbSerialTransport.stripFtdiStatus(bytes, 133, 64))
    }

    @Test fun `either USB direction can reap the other completion and Stop cancels outstanding requests`() {
        val completions = java.util.concurrent.LinkedBlockingQueue<String>()
        val cancelled = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val queue = org.rtkcollector.app.usb.UsbCompletionQueue<String>(
            waitNext = { completions.poll(it, TimeUnit.MILLISECONDS) ?: throw java.util.concurrent.TimeoutException() },
            cancel = { cancelled.add(it); completions.add(it) },
            retireConnection = { error("Successful cancel should not force-close the connection") },
        )
        val pool = Executors.newFixedThreadPool(2)
        val reading = CountDownLatch(1)
        try {
            val input = pool.submit { queue.transfer("in", 5000) { reading.countDown(); true } }
            assertTrue(reading.await(2, TimeUnit.SECONDS))
            val output = pool.submit { queue.transfer("out", 5000) { completions.add("out") } }
            output.get(2, TimeUnit.SECONDS)
            assertFalse(input.isDone)
            queue.cancelAll()
            input.get(2, TimeUnit.SECONDS)
            assertEquals(listOf("in"), cancelled.toList())
            assertThrows(IllegalStateException::class.java) { queue.transfer("in", 100) { true } }
        } finally { queue.cancelAll(); pool.shutdownNow() }
    }

    @Test fun `idle USB timeout cancels and drains once before reuse while device error fails immediately`() {
        val completion = java.util.concurrent.atomic.AtomicReference<Int?>()
        val queue = org.rtkcollector.app.usb.UsbCompletionQueue<Int>(
            waitNext = { completion.get() ?: throw java.util.concurrent.TimeoutException() },
            cancel = { completion.set(it); true }, retireConnection = {})
        queue.transfer(1, 5) { true }
        assertEquals(1, completion.get())
        queue.transfer(1, 10) { true }
        val absent = org.rtkcollector.app.usb.UsbCompletionQueue<Int>({ null }, { true }, {})
        assertThrows(IllegalStateException::class.java) { absent.transfer(2, 5000) { true } }
    }

    @Test fun `cancellation racing a USB submission fences the next transfer and drains the late one`() {
        val submitted = AtomicBoolean()
        val queue = org.rtkcollector.app.usb.UsbCompletionQueue<Int>({ 1 }, { submitted.set(true); true }, {})
        queue.transfer(1, 500) { queue.cancelAll(); true }
        assertTrue(queue.awaitCancellation(1, 2_000))
        assertTrue(submitted.get())
        assertThrows(IllegalStateException::class.java) { queue.transfer(2, 500) { true } }
    }

    @Test fun `failed timed wait drains partial input exactly once even when output completes first`() {
        val submitted = CountDownLatch(2)
        val ready = java.util.concurrent.LinkedBlockingQueue<Int>().apply { add(2); add(1) }
        val queue = org.rtkcollector.app.usb.UsbCompletionQueue<Int>(
            waitNext = { timeout ->
                check(submitted.await(2, TimeUnit.SECONDS))
                if (timeout > 0) null else ready.poll()
            }, cancel = { true }, retireConnection = {},
        )
        val pool = Executors.newFixedThreadPool(2)
        val raw = java.io.ByteArrayOutputStream()
        try {
            val input = pool.submit {
                queue.transfer(1, 500) { submitted.countDown(); true }
                raw.write(byteArrayOf(3, 5, 7))
            }
            val output = pool.submit { queue.transfer(2, 500) { submitted.countDown(); true } }
            input.get(3, TimeUnit.SECONDS)
            output.get(3, TimeUnit.SECONDS)
            assertArrayEquals(byteArrayOf(3, 5, 7), raw.toByteArray())
            assertTrue(ready.isEmpty())
        } finally { pool.shutdownNow() }
    }

    @Test fun `stuck native cancel does not own bookkeeping or allow handle retirement`() {
        val ready = java.util.concurrent.LinkedBlockingQueue<Int>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val submitted = CountDownLatch(1)
        val queue = org.rtkcollector.app.usb.UsbCompletionQueue<Int>(
            waitNext = { ready.poll(it, TimeUnit.MILLISECONDS) ?: throw java.util.concurrent.TimeoutException() },
            cancel = { entered.countDown(); release.await(5, TimeUnit.SECONDS) },
            retireConnection = { error("Retirement requires the native cancel to settle") },
        )
        val pool = Executors.newFixedThreadPool(2)
        try {
            val reader = pool.submit { queue.transfer(1, 3_000) { submitted.countDown(); true } }
            assertTrue(submitted.await(2, TimeUnit.SECONDS))
            pool.submit { queue.cancelAll() }.get(1, TimeUnit.SECONDS)
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            ready.add(1)
            reader.get(1, TimeUnit.SECONDS)
            assertThrows(IllegalStateException::class.java) { queue.requireRetirable() }
            assertThrows(IllegalStateException::class.java) { queue.requireRetirable(20) }
            val retiring = CountDownLatch(1)
            val boundedRetirement = pool.submit {
                retiring.countDown()
                queue.requireRetirable(2_000)
            }
            assertTrue(retiring.await(1, TimeUnit.SECONDS))
            assertFalse(boundedRetirement.isDone)
            release.countDown()
            boundedRetirement.get(2, TimeUnit.SECONDS)
            assertTrue(queue.awaitCancellation(1, 2_000))
            queue.requireRetirable()
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun `failed wait keeps the RX ticket for partial data published by late cancellation`() {
        val drained = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = java.util.concurrent.LinkedBlockingQueue<Int>()
        val queue = org.rtkcollector.app.usb.UsbCompletionQueue<Int>(
            waitNext = { timeout ->
                if (timeout != 0L) null else completed.poll().also { drained.countDown() }
            },
            cancel = { request -> release.await(5, TimeUnit.SECONDS); completed.add(request) },
            retireConnection = { error("The IN completion should be reaped without force-closing") },
        )
        val pool = Executors.newSingleThreadExecutor()
        val raw = java.io.ByteArrayOutputStream()
        try {
            val input = pool.submit {
                queue.transfer(1, 100) { true }
                raw.write(byteArrayOf(9, 8, 7))
            }
            assertTrue(drained.await(2, TimeUnit.SECONDS))
            assertThrows(IllegalStateException::class.java) { queue.requireRetirable() }
            release.countDown()
            input.get(2, TimeUnit.SECONDS)
            assertArrayEquals(byteArrayOf(9, 8, 7), raw.toByteArray())
            assertTrue(completed.isEmpty())
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun `cancel return alone is not proof the last partial IN completion was drained`() {
        val cancelled = AtomicBoolean()
        val afterCancel = java.util.concurrent.atomic.AtomicInteger()
        val queue = org.rtkcollector.app.usb.UsbCompletionQueue<Int>(
            waitNext = { timeout ->
                if (timeout == 0L && cancelled.get() && afterCancel.incrementAndGet() == 3) 1 else null
            },
            cancel = { cancelled.set(true); true }, retireConnection = {},
        )
        queue.transfer(1, 200) { true }
        assertEquals(3, afterCancel.get())
    }

    @Test fun `retired input retains a completion released after the short cancellation drain`() {
        val firstDrain = CountDownLatch(1)
        val cancelReturned = CountDownLatch(1)
        val completed = java.util.concurrent.LinkedBlockingQueue<Int>()
        val queue = org.rtkcollector.app.usb.UsbCompletionQueue<Int>(
            waitNext = { timeout ->
                if (timeout != 0L) null else completed.poll().also { firstDrain.countDown() }
            },
            cancel = { cancelReturned.countDown(); true }, retireConnection = {},
        )
        val worker = Executors.newSingleThreadExecutor()
        val raw = java.io.ByteArrayOutputStream()
        try {
            val input = worker.submit {
                queue.transfer(1, 100) { true }
                raw.write(byteArrayOf(9, 8, 7))
            }
            assertTrue(firstDrain.await(2, TimeUnit.SECONDS))
            assertTrue(cancelReturned.await(2, TimeUnit.SECONDS))
            // Return from cancel is not a completion, including after the first short drain.
            Thread.sleep(400)
            assertThrows(IllegalStateException::class.java) { queue.requireRetirable() }
            completed.add(1)
            input.get(2, TimeUnit.SECONDS)
            assertArrayEquals(byteArrayOf(9, 8, 7), raw.toByteArray())
            assertTrue(completed.isEmpty())
            queue.requireRetirable()
        } finally {
            completed.offer(1)
            worker.shutdownNow()
        }
    }

    @Test fun `capture self-cleared before barrier lookup still requires fresh USB retirement`() {
        var retireCalls = 0
        var lateHandle = false
        assertFalse(retireAfterCaptureBarrier(
            retire = { retireCalls++; !lateHandle },
            awaitProducer = { lateHandle = true; true }, // Producer acquired a handle, then self-cleared.
        ))
        assertEquals(2, retireCalls)
    }

    @Test fun `failed cancel without completion terminates the native handle before releasing ticket`() {
        val retireCalls = java.util.concurrent.atomic.AtomicInteger()
        val closed = AtomicBoolean()
        val queue = org.rtkcollector.app.usb.UsbCompletionQueue<Int>(
            waitNext = { check(!closed.get()); null },
            cancel = { throw java.io.IOException("native cancel failed") },
            retireConnection = {
                if (retireCalls.incrementAndGet() == 1) throw java.io.IOException("native close failed")
                closed.set(true)
            },
        )
        val worker = Executors.newSingleThreadExecutor()
        try {
            val transfer = worker.submit {
                assertThrows(IllegalStateException::class.java) { queue.transfer(1, 200) { true } }
                assertTrue(closed.get(), "the request must remain registered until native close succeeds")
            }
            transfer.get(4, TimeUnit.SECONDS)
            assertEquals(2, retireCalls.get())
            queue.requireRetirable()
            assertThrows(IllegalStateException::class.java) { queue.transfer(2, 200) { true } }
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun `initial handle retirement does not waive a still-running capture producer`() {
        var retireCalls = 0
        assertFalse(retireAfterCaptureBarrier(retire = { retireCalls++; true }, awaitProducer = { false }))
        assertEquals(1, retireCalls)
    }

    @Test fun `failed connection close retains ownership until retry succeeds`() {
        val owner = ReceiverConnectionOwnership()
        val lease = requireNotNull(owner.tryAcquire())
        var attempts = 0
        var reports = 0
        retireReceiverConnection(
            close = { if (++attempts == 1) throw java.io.IOException() },
            failed = { reports++; assertTrue(owner.isOwned) },
            pause = { assertTrue(owner.isOwned) },
        )
        lease.close()
        assertEquals(2, attempts)
        assertEquals(1, reports)
        assertFalse(owner.isOwned)
    }

    @Test fun `recording and idle maintenance admission are exclusive through cleanup`() {
        val ownership = ReceiverConnectionOwnership()
        val recording = requireNotNull(ownership.tryAcquire())
        assertNull(ownership.tryAcquire())
        recording.close()
        val maintenance = requireNotNull(ownership.tryAcquire())
        recording.close()
        assertNull(ownership.tryAcquire(), "a stale release must not release the new owner")
        maintenance.close()
        requireNotNull(ownership.tryAcquire()).close()
    }

    @Test fun `read begun before detach cannot clear the new outage`() {
        val fence = ReceiverReadRecoveryFence()
        val oldRead = fence.beforeRead()
        var alarm = false
        fence.detached { alarm = true }
        assertFalse(fence.publish(oldRead) { alarm = false })
        assertTrue(alarm)
        val newRead = fence.beforeRead()
        assertTrue(fence.publish(newRead) { alarm = false })
        assertFalse(alarm)
    }

    @Test fun `detach publication follows an admitted recovery without being lost`() {
        val fence = ReceiverReadRecoveryFence()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val detachThread = java.util.concurrent.atomic.AtomicReference<Thread>()
        val attemptingDetach = CountDownLatch(1)
        val read = fence.beforeRead()
        try {
            val recovery = workers.submit { fence.publish(read) { entered.countDown(); release.await(); events.add("recovered") } }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            val detach = workers.submit {
                detachThread.set(Thread.currentThread()); attemptingDetach.countDown()
                fence.detached { events.add("lost") }
            }
            assertTrue(attemptingDetach.await(10, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (detachThread.get().state != Thread.State.BLOCKED && !detach.isDone && System.nanoTime() < deadline) Thread.yield()
            assertEquals(Thread.State.BLOCKED, detachThread.get().state)
            assertTrue(events.isEmpty())
            release.countDown()
            recovery.get(10, TimeUnit.SECONDS); detach.get(10, TimeUnit.SECONDS)
            assertEquals(listOf("recovered", "lost"), events.toList())
        } finally { release.countDown(); workers.shutdownNow() }
    }
    @Test fun `Stop during a USB retry sleep is normal cancellation not an uncaught process crash`() {
        val active = AtomicBoolean(true)
        val sleeping = CountDownLatch(1)
        val uncaught = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val worker = Thread {
            runCaptureLoopWhileActive(active::get) {
                sleeping.countDown()
                Thread.sleep(60_000)
            }
        }.apply { uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, error -> uncaught.set(error) } }
        try {
            worker.start()
            assertTrue(sleeping.await(10, TimeUnit.SECONDS))
            active.set(false)
            worker.interrupt()
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertNull(uncaught.get(), "InterruptedException must not reach Android's process-killing handler")
        } finally { active.set(false); worker.interrupt(); worker.join(10_000) }
    }
    @Test fun `unexpected active interruption resumes capture instead of leaving a dead running worker`() {
        val active = AtomicBoolean(true)
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val uncaught = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val worker = Thread {
            runCaptureLoopWhileActive(active::get) {
                if (attempts.incrementAndGet() == 1) {
                    Thread.currentThread().interrupt()
                    throw InterruptedException("transient")
                }
                assertFalse(Thread.currentThread().isInterrupted)
                active.set(false)
            }
        }.apply { uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, error -> uncaught.set(error) } }
        worker.start(); worker.join(10_000)
        assertFalse(worker.isAlive)
        assertNull(uncaught.get())
        assertEquals(2, attempts.get())
    }
    @Test fun `stopped worker never enters capture`() {
        var entered = false
        runCaptureLoopWhileActive({ false }) { entered = true }
        assertFalse(entered)
    }
    @Test fun `cleanup failures retry without reopening admission or repeating the Stop fence`() {
        val dispatcher = RecordingStopDispatcher(retryDelayMillis = 1)
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val fences = java.util.concurrent.atomic.AtomicInteger()
        val done = CountDownLatch(1)
        dispatcher.request({ fences.incrementAndGet() }, {
            if (attempts.incrementAndGet() == 1) error("transient cleanup failure")
            done.countDown()
        }, { failures.incrementAndGet() })
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals(2, attempts.get())
        assertEquals(1, failures.get())
        assertEquals(1, fences.get())
    }
    @Test fun `reconnect retries are paced after completion but remain unlimited while active`() {
        val identity = UsbReconnectIdentity()
        val lease = identity.begin(10)
        for (attempt in 0 until 10) {
            val now = attempt * 2_000L
            assertTrue(identity.claimAttempt(lease, now))
            assertFalse(identity.claimAttempt(lease, now + 1))
            identity.finishAttempt(lease, now + 100)
            assertFalse(identity.claimAttempt(lease, now + 1_099))
        }
        identity.stop()
        assertFalse(identity.claimAttempt(lease, 99_000))
    }
    @Test fun `enumeration permission and reporting exceptions remain recoverable across retries`() {
        var failures = 0
        var attempts = 0
        for (phase in listOf("enumeration", "permission", "reporting")) {
            assertFalse(runUsbReconnectAttempt({ true }, { failures++ }) { attempts++; error(phase) })
        }
        assertTrue(runUsbReconnectAttempt({ true }, { failures++ }) { attempts++; true })
        assertEquals(4, attempts)
        assertEquals(3, failures)
    }
    @Test fun `stopped session does not attempt reconnect and rejects a late result`() {
        var active = false
        assertFalse(runUsbReconnectAttempt({ active }, { fail("must not report") }) { fail("must not open") })
        active = true
        assertFalse(runUsbReconnectAttempt({ active }, { fail("must not report") }) { active = false; true })
    }
    @Test fun `promoted USB identity detects new detach and Stop fences stale promotion`() {
        val identity = UsbReconnectIdentity()
        val old = identity.begin(10)
        var installed = 0
        assertTrue(identity.promote(old, 20) { installed++ })
        assertTrue(identity.matches(20))
        assertFalse(identity.matches(10))
        identity.stop()
        assertFalse(identity.promote(old, 30) { installed++ })
        identity.begin(40)
        assertFalse(identity.promote(old, 30) { installed++ })
        assertTrue(identity.matches(40))
        assertEquals(1, installed)
    }
    @Test fun `queued correction cannot transmit after Stop even if admission was requested earlier`() {
        val gate = ReceiverTxGate()
        val active = AtomicBoolean(true)
        val held = CountDownLatch(1); val release = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        val sent = AtomicBoolean(false)
        try {
            val first = workers.submit { gate.run({ true }) { held.countDown(); release.await() } }
            assertTrue(held.await(10, TimeUnit.SECONDS))
            val queued = workers.submit { runCatching { gate.run(active::get) { sent.set(true) } } }
            active.set(false)
            release.countDown()
            first.get(10, TimeUnit.SECONDS); queued.get(10, TimeUnit.SECONDS)
            assertFalse(sent.get())
        } finally { release.countDown(); workers.shutdownNow() }
    }
    @Test fun `reply audit ignores already admitted bytes and retired ports`() {
        val tap = ReceiverReplyTap(7L, 10L)
        val data = byteArrayOf(1, 2, 3)
        tap.observe(org.rtkcollector.core.capture.RxAdmission(9, 12, 7, null), data)
        tap.observe(org.rtkcollector.core.capture.RxAdmission(10, 13, 6, null), data)
        assertTrue(tap.read().isEmpty())
        tap.observe(org.rtkcollector.core.capture.RxAdmission(10, 13, 7, null), data)
        assertTrue(data.contentEquals(tap.read()))
    }

    @Test fun `upload boundary survives fragmented promoted frames and resets on physical gaps`() {
        val boundary = ReceiverUploadBoundary()
        boundary.observe(10, live = false)
        repeat(200) { boundary.observe(12L + it, live = true) }
        assertFalse(boundary.ownsFrame(10))
        assertTrue(boundary.ownsFrame(12))
        boundary.observe(212, live = false)
        boundary.observe(216, live = true)
        assertFalse(boundary.ownsFrame(212))
        assertTrue(boundary.ownsFrame(216))
        boundary.reset()
        assertFalse(boundary.ownsFrame(12))
        boundary.observe(220, live = true)
        assertFalse(boundary.ownsFrame(219))
        assertTrue(boundary.ownsFrame(220))
    }

    @Test fun `save reply must be framed entirely after the fence on the current port`() {
        val tap = ReceiverReplyTap(7L, 10L, framedOnly = true)
        val data = byteArrayOf(1, 2, 3)
        tap.observe(org.rtkcollector.core.capture.RxAdmission(10, 13, 7, null), data)
        tap.observeFrame(7L, 9L, data)
        tap.observeFrame(6L, 10L, data)
        assertTrue(tap.read().isEmpty())
        tap.observeFrame(7L, 10L, data)
        assertTrue(data.contentEquals(tap.read()))
        tap.framingLost()
        tap.observeFrame(7L, 13L, data)
        assertTrue(runCatching { tap.read() }.isFailure)
    }

    @Test fun `whole baud transition excludes correction and normal retirement waits for TX`() {
        val gate = ReceiverTxGate()
        val between = CountDownLatch(1); val resume = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        val order = java.util.concurrent.CopyOnWriteArrayList<String>()
        try {
            val transition = workers.submit {
                gate.run({ true }) {
                    order.add("receiver baud")
                    between.countDown(); resume.await()
                    gate.run({ true }) { order.add("probe") }
                    order.add("host ready")
                }
            }
            assertTrue(between.await(10, TimeUnit.SECONDS))
            val correction = workers.submit { gate.run({ true }) { order.add("correction or retirement") } }
            assertEquals(listOf("receiver baud"), order.toList())
            resume.countDown()
            transition.get(10, TimeUnit.SECONDS); correction.get(10, TimeUnit.SECONDS)
            assertEquals(listOf("receiver baud", "probe", "host ready", "correction or retirement"), order.toList())
        } finally { resume.countDown(); workers.shutdownNow() }
    }
    @Test fun `Stop callback fences immediately while cleanup waits for blocked TX off caller`() {
        val active = AtomicBoolean(true)
        val cleanupEntered = CountDownLatch(1); val release = CountDownLatch(1); val done = CountDownLatch(1)
        val dispatcher = RecordingStopDispatcher()
        try {
            assertTrue(dispatcher.request({ active.set(false) }, {
                cleanupEntered.countDown(); release.await(); done.countDown()
            }, { fail("cleanup failed") }))
            assertFalse(active.get())
            assertTrue(cleanupEntered.await(10, TimeUnit.SECONDS))
            assertFalse(dispatcher.request({ fail("duplicate fence") }, { fail("duplicate shutdown") }, {}))
            release.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
        } finally { release.countDown() }
    }
}
