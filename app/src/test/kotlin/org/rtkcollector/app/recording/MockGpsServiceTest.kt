package org.rtkcollector.app.recording

import android.content.Intent
import android.content.ContextWrapper
import android.hardware.usb.UsbManager
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import org.rtkcollector.app.mocklocation.MockGpsController
import org.rtkcollector.app.mocklocation.MockGpsPhase
import org.rtkcollector.app.mocklocation.MockGpsRecoveryStore
import org.rtkcollector.app.mocklocation.MockRoverEpochsTest
import org.rtkcollector.app.mocklocation.ProcessMockGps
import org.rtkcollector.core.capture.ReceiverBytesConsumer
import org.rtkcollector.core.capture.RecordingHealthEvent
import org.rtkcollector.core.capture.RecordingHealthMonitor
import org.rtkcollector.core.rtklib.*
import org.rtkcollector.core.solution.SolutionSourcePolicy
import org.rtkcollector.core.workflow.RtklibRoverInputFormat
import org.rtkcollector.receiver.ublox.UbloxStreamParser
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 33], shadows = [RecordingAlarmServiceTest.StartupUsbManagerShadow::class,
    RecordingAlarmServiceTest.StartupUsbConnectionShadow::class,
    RecordingAlarmServiceTest.StartupUsbRequestShadow::class, MockGpsServiceTest.StrictGps::class])
class MockGpsServiceTest {
    @Implements(LocationManager::class)
    class StrictGps : org.robolectric.shadows.ShadowLocationManager() {
        @Volatile var registered = false
        @Volatile var addCalls = 0
        @Volatile var successfulRemovals = 0
        @Volatile var rejectedDuplicates = 0
        @Volatile var publishGate: Barrier? = null
        val published = java.util.concurrent.CopyOnWriteArrayList<Pair<Double, Double>>()

        @Implementation fun addTestProvider(provider: String, requiresNetwork: Boolean, requiresSatellite: Boolean,
            requiresCell: Boolean, monetaryCost: Boolean, altitude: Boolean, speed: Boolean, bearing: Boolean,
            power: Int, accuracy: Int) {
            assertEquals(LocationManager.GPS_PROVIDER, provider)
            addCalls++
            if (registered) {
                rejectedDuplicates++
                throw IllegalArgumentException("GPS already registered")
            }
            registered = true
        }
        @Implementation fun setTestProviderEnabled(provider: String, enabled: Boolean) {
            check(registered)
        }
        @Implementation fun setTestProviderLocation(provider: String, location: Location) {
            check(registered)
            publishGate?.block()
            published.add(location.latitude to location.longitude)
        }
        @Implementation fun removeTestProvider(provider: String) {
            check(registered)
            registered = false
            successfulRemovals++
        }
    }

    @Test fun rateChangeRetainsGpsUntilStop() = Fixture().use { f ->
        f.start()
        f.await("initial registered GPS") { f.gps.registered }
        val acceptedRates = mutableListOf(1)
        for ((index, rate) in listOf(1, 5, 1).withIndex()) {
            if (index > 0) {
                val receipt = f.patch(true, rate)
                assertTrue("rate $rate must be accepted", receipt.accepted)
                acceptedRates += requireNotNull(RecordingSetupBridge.currentOutputProfile()).mockLocationRateHz
            }
            f.sendFixAndAwait(19 + index, listOf("07.038", "07.138", "07.238")[index], "after rate $rate")
        }
        // Coalescing supported rate changes must not take another registration.
        for (rate in listOf(10, 2, 5, 1)) assertTrue(f.patch(true, rate).accepted)
        f.sendFixAndAwait(22, "07.338", "after rapid changes")
        f.stop()
        f.assertRaw()
        f.await("independent GPS retirement") { f.gps.successfulRemovals == 1 }
        assertEquals(1, f.gps.addCalls)
        assertEquals(0, f.gps.rejectedDuplicates)
        assertEquals(listOf(1, 5, 1), acceptedRates)
        assertFalse(f.gps.registered)
    }

    @Test fun deniedAfterAcceptanceDoesNotStopCapture() = Fixture(enabled = false, allowed = false).use { f ->
        f.start()
        val receipt = f.patch(true, 5)
        assertTrue(receipt.accepted)
        f.await("Android denied after acceptance") { f.status.phase == MockGpsPhase.NOT_PERMITTED }
        assertTrue(requireNotNull(RecordingSetupBridge.current()).mockEnabled)
        assertEquals(0, f.gps.addCalls)
        assertNull(f.state.lastError)
        f.send(fix(19, "07.038"))
        f.stop()
        f.assertRaw()
    }

    @Test fun blockedPublishDoesNotBlockRxOrConfirmedStop() = Fixture().use { f ->
        val gate = Barrier()
        f.gps.publishGate = gate
        try {
            f.start()
            f.send(fix(19, "07.038"))
            f.await("provider call entered") { gate.entered.count == 0L }
            val request = requireNotNull(RecordingStopConfirmation.open(
                "test", android.os.SystemClock.elapsedRealtime(), StopConfirmationTiming(1, 10),
            ))
            f.send(fix(20, "07.138"))
            assertEquals(request, RecordingStopConfirmation.pending())
            assertTrue(f.state.running)
            assertTrue(f.gps.registered)
            assertEquals(0, f.gps.successfulRemovals)

            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            f.service.onStartCommand(RecordingForegroundService.confirmedStopIntent(f.service, request.requestId), 0, 5)
            f.helpers.awaitStop(f.service)
            assertNull(RecordingSetupBridge.current())
            assertEquals(1L, gate.release.count)
            assertEquals(0, f.gps.successfulRemovals)
            f.assertRaw()

            gate.release.countDown()
            f.await("retirement after blocked call returned") { f.gps.successfulRemovals == 1 }
            f.assertRaw()
            assertEquals("only the call already inside Android may complete", 1, f.gps.published.size)
        } finally {
            gate.release.countDown()
        }
    }

    @Test fun usbReadLossAndReopenRequireFreshFix() = Fixture().use { f ->
        f.start()
        f.sendFixAndAwait(19, "07.038", "before loss")
        val opens = f.io.successfulOpens.get()
        val oldRuntime = f.runtime
        val published = f.gps.published.size
        f.io.disconnected = true
        f.await("read failure and failed reopen") { f.io.readFailures.get() > 0 && f.io.openFailures.get() > 0 }
        f.await("mock suspended") { f.status.phase == MockGpsPhase.WAITING_FOR_FIX }
        f.io.disconnected = false
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        f.await("USB reopened and promoted") { f.io.successfulOpens.get() > opens && f.runtime !== oldRuntime }
        assertEquals(published, f.gps.published.size)
        f.sendFixAndAwait(20, "07.138", "from reopened USB")
        assertEquals(1, f.gps.addCalls)
        f.stop()
        f.assertRaw()
    }

    @Test fun detachFencesMockEvenWithoutAReadException() = Fixture().use { f ->
        f.start()
        f.sendFixAndAwait(19, "07.038", "before detach")
        val oldRuntime = f.runtime
        val published = f.gps.published.size
        val device = f.service.getSystemService(UsbManager::class.java).deviceList.values.single()
        f.service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
        f.await("detached runtime replaced") { f.runtime !== oldRuntime && f.status.phase == MockGpsPhase.WAITING_FOR_FIX }
        assertEquals(0, f.io.readFailures.get())
        assertEquals(published, f.gps.published.size)
        f.sendFixAndAwait(20, "07.138", "after detach")
        f.stop()
        f.assertRaw()
    }

    @Test fun retiredServiceCannotRemoveTheNextServiceRegistration() = Fixture().use { first ->
        val gate = Barrier()
        first.gps.publishGate = gate
        try {
            first.start()
            first.send(fix(19, "07.038"))
            first.await("old service entered GPS publish") { gate.entered.count == 0L }
            first.stop()
            first.assertRaw()
            Fixture(resetProcess = false).use { next ->
                next.start()
                next.send(fix(20, "07.138"))
                assertSame(first.gps, next.gps)
                assertEquals(1, next.gps.addCalls)
                assertEquals(0, next.gps.successfulRemovals)
                gate.release.countDown()
                next.await("old retirement before new registration") {
                    next.gps.addCalls == 2 && next.gps.successfulRemovals == 1 && next.gps.registered
                }
                next.sendFixAndAwait(21, "07.238", "from new service")
                assertEquals(0, next.gps.rejectedDuplicates)
                next.stop()
                next.assertRaw()
                next.await("new lease retired on its own Stop") { next.gps.successfulRemovals == 2 }
            }
        } finally {
            gate.release.countDown()
        }
    }

    @Test fun startupRollbackRetiresAnAcquiredProvider() = Fixture(usbPhase = "usb-open").use { f ->
        f.io.failClaim = true
        f.helpers.startWithUsb(f.service, f.snapshot)
        f.await("USB open blocked with acquired GPS") { f.io.entered.count == 0L && f.gps.registered }
        f.io.release.countDown()
        f.await("startup failed") { f.state.lifecycle == RecordingLifecycleState.FAILED }
        f.helpers.awaitStop(f.service)
        f.await("GPS retired after startup failure") { f.gps.successfulRemovals == 1 }
        assertNull(RecordingSetupBridge.current())
        assertFalse(f.gps.registered)
    }

    @Test fun rxAndProtocolStallsInvalidateBeforeFreshInput() {
        for (protocolStall in listOf(false, true)) Fixture().use { f ->
            f.start()
            f.sendFixAndAwait(19, "07.038", "before stall")
            val opens = f.io.successfulOpens.get()
            val oldRuntime = f.runtime
            val published = f.gps.published.size
            if (protocolStall) {
                // Advance the input timeline without giving the RX stall threshold a chance to fire.
                repeat(3) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
                    f.send(byteArrayOf(1, 2, 3))
                }
            } else {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
            }
            f.await("reopened after ${if (protocolStall) "protocol" else "RX"} stall") {
                f.io.successfulOpens.get() > opens && f.runtime !== oldRuntime && f.status.phase == MockGpsPhase.WAITING_FOR_FIX
            }
            assertEquals(0, f.io.readFailures.get())
            assertEquals(published, f.gps.published.size)
            f.sendFixAndAwait(20, "07.138", "after stall")
            f.stop()
            f.assertRaw()
        }
    }

    @Test fun stallDuringReopenCooldownCanRecoverOnSameTransport() = Fixture().use { f ->
        f.start()
        f.sendFixAndAwait(19, "07.038", "before cooldown stall")
        val transport = f.runtime
        val identity = ReflectionHelpers.getField<UsbReconnectIdentity>(f.service, "usbIdentity")
        val lease = requireNotNull(identity.current())
        val now = android.os.SystemClock.elapsedRealtime()
        assertTrue(identity.claimAttempt(lease, now))
        identity.finishAttempt(lease, now + 30_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        f.await("RX stall processed") { f.state.lastError.orEmpty().contains("produced no bytes") }
        val published = f.gps.published.size
        f.send(fix(20, "07.138"))
        val stamp = f.mockStamp()
        f.await("recovery frame consumed") { f.state.rawRecordingActive && stamp.stamp() > 0L }
        assertEquals("proof read must not be restamped", published, f.gps.published.size)
        f.sendFixAndAwait(21, "07.238", "after same-transport proof")
        assertSame(transport, f.runtime)
        assertEquals(1, f.io.successfulOpens.get())
        f.stop()
        f.assertRaw()
    }

    @Test fun stalledCaptureAndAdvisoryDoNotWaitForMockAdmissionOrMailbox() = Fixture().use { f ->
        f.start()
        f.sendFixAndAwait(19, "07.038", "before lock contention")
        val transport = f.runtime
        val identity = ReflectionHelpers.getField<UsbReconnectIdentity>(f.service, "usbIdentity")
        val lease = requireNotNull(identity.current())
        val now = android.os.SystemClock.elapsedRealtime()
        assertTrue(identity.claimAttempt(lease, now))
        identity.finishAttempt(lease, now + 30_000)
        val admission = ReflectionHelpers.getField<Any>(f.service, "mockAdmissionLock")
        val controller = ReflectionHelpers.getField<MockGpsController>(f.service, "mockGps")
        val mailbox = ReflectionHelpers.getField<Any>(controller, "lock")
        val held = Barrier()
        val holder = Thread { synchronized(admission) { synchronized(mailbox) { held.block() } } }.apply { start() }
        try {
            assertTrue(held.entered.await(3, TimeUnit.SECONDS))
            ShadowSystemClock.advanceBy(Duration.ofSeconds(11))
            // Do not idle the main looper: its independent mock observer may wait for the mailbox.
            f.awaitWorker("stall processed while both mock locks are held") {
                f.state.lastError.orEmpty().contains("produced no bytes")
            }
            val before = f.advisory.processedThroughMillis
            val proof = f.enqueue(fix(20, "07.138"))
            f.awaitWorker("raw and advisory recovery made progress while both locks are held") {
                f.state.receiverRxBytes == proof && f.advisory.processedThroughMillis > before && f.mockStamp().stamp() > 0L
            }
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            val following = f.enqueue(fix(21, "07.238"))
            f.awaitWorker("eligible read finished advisory work while the mailbox is held") {
                f.state.receiverRxBytes == following && f.hasCandidate("07.238")
            }
            assertSame(transport, f.runtime)
        } finally {
            held.release.countDown()
            holder.join(3_000)
        }
        f.sendFixAndAwait(22, "07.338", "after lock contention")
        assertEquals(1, f.io.successfulOpens.get())
        f.stop()
        f.assertRaw()
    }

    @Test fun queuedOldFramesAndGapCannotChangeReplacementProtocolHealth() = Fixture().use { f ->
        f.start()
        f.sendFixAndAwait(19, "07.038", "before queue backlog")
        val prior = f.runtime
        val fanout = f.advisory
        val delegate = ReflectionHelpers.getField<ReceiverBytesConsumer>(fanout, "delegate")
        val pause = Barrier()
        val first = AtomicBoolean(true)
        ReflectionHelpers.setField(fanout, "delegate", ReceiverBytesConsumer { bytes ->
            if (first.getAndSet(false)) pause.block()
            delegate.accept(bytes)
        })
        val health = ReflectionHelpers.getField<RecordingHealthMonitor>(f.service, "recordingHealthMonitor")
        val protocolLost = ReflectionHelpers.getField<AtomicBoolean>(f.service, "alarmProtocolLost")
        val oldValid = fix(20, "07.138")
        val noise = byteArrayOf(1, 2, 3)
        try {
            f.send(oldValid)
            f.await("old valid frame held before parsing") { pause.entered.count == 0L }
            // Simulate the gap marker that accompanies the next admitted chunk after a queue drop.
            ReflectionHelpers.getField<AtomicLong>(fanout, "droppedChunks").incrementAndGet()
            val oldThrough = android.os.SystemClock.elapsedRealtime()
            f.send(noise)
            val stalled = health.checkReceiverProtocol(oldThrough + 16_000, true, "um980").single()
            protocolLost.set(true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8))
            val device = f.service.getSystemService(UsbManager::class.java).deviceList.values.single()
            f.service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            f.await("physical replacement promoted while advisory still held") { f.runtime !== prior }
            val reopenedAt = ReflectionHelpers.getField<Long>(health, "lastReceiverProtocolFrameAtMillis")
            assertTrue(reopenedAt > oldThrough)
            pause.release.countDown()
            f.await("pre-reopen frames and gap finished advisory processing") {
                f.hasCandidate("07.138") && fanout.processedThroughMillis >= oldThrough
            }
            assertTrue("old valid frame must not recover protocol", protocolLost.get() && health.isCurrent(stalled))
            assertEquals("old frames and gap must not reset the clock", reopenedAt,
                ReflectionHelpers.getField<Long>(health, "lastReceiverProtocolFrameAtMillis"))
            assertEquals("old noise must not count against the replacement", 0L,
                ReflectionHelpers.getField<Long>(health, "receiverBytesSinceLastProtocolFrame"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8))
            f.send(noise)
            f.await("new noise processed inside the replacement observation window") {
                fanout.processedThroughMillis >= reopenedAt + 8_000
            }
            assertEquals("old input must not force another reopen", 2, f.io.successfulOpens.get())

            // The transport can supply protocol proof even if mock admission currently yields no stamp.
            ReflectionHelpers.getField<RecordingMockSession>(f.service, "mockSession").disconnect()
            assertEquals(0L, f.mockStamp().readTag())
            f.send(fix(21, "07.238"))
            f.await("fresh unstamped frame recovered protocol") { !protocolLost.get() && !health.isCurrent(stalled) }
            assertEquals(2, f.io.successfulOpens.get())
        } finally {
            pause.release.countDown()
        }
        f.stop()
        f.assertRaw()
    }

    @Test fun simultaneousStallsDoNotFenceTheReopenedTransport() = Fixture().use { f ->
        f.start()
        f.sendFixAndAwait(19, "07.038", "before joint stall")
        val prior = f.runtime
        val gate = Barrier()
        val health = ReflectionHelpers.getField<org.rtkcollector.core.capture.RecordingHealthMonitor>(
            f.service, "recordingHealthMonitor",
        )
        try {
            f.io.beforeRead = gate::block
            f.await("capture read in flight") { gate.entered.count == 0L }
            val clock = android.os.SystemClock.elapsedRealtime()
            health.recordReceiverProtocolBytes(3, clock)
            ReflectionHelpers.setField(f.readOrigin(), "processedThroughMillis", clock + 16_000)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16))
        } finally {
            f.io.beforeRead = null
            gate.release.countDown()
        }
        f.await("joint stall reopened the receiver") { f.runtime !== prior }
        assertTrue(health.isCurrent(org.rtkcollector.core.capture.RecordingHealthEvent.ReceiverRxStalled(0)))
        assertTrue(health.isCurrent(org.rtkcollector.core.capture.RecordingHealthEvent.ReceiverProtocolStalled("um980", 0, 3)))
        f.sendFixAndAwait(20, "07.138", "after joint stall")
        assertEquals(2, f.io.successfulOpens.get())
        f.stop()
        f.assertRaw()
    }

    @Test fun queuedStateCannotSurvivePatchOrStop() = Fixture().use { f ->
        f.start()
        val initial = f.queryDashboard()
        assertTrue(RecordingForegroundService.isCurrentDashboardPublication(initial))
        assertTrue(initial.getBooleanExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_ENABLED, false))

        assertTrue(f.patch(true, 5).accepted)
        assertFalse("a queued broadcast from before the patch", RecordingForegroundService.isCurrentDashboardPublication(initial))
        val changed = f.queryDashboard()
        assertTrue(RecordingForegroundService.isCurrentDashboardPublication(changed))
        assertEquals(5, changed.getIntExtra(RecordingForegroundService.EXTRA_STATE_MOCK_LOCATION_RATE_HZ, -1))
        assertFalse(RecordingForegroundService.isCurrentDashboardPublication(changed,
            changed.getLongExtra(RecordingForegroundService.EXTRA_STATE_PUBLICATION_SEQUENCE, -1)))

        f.stop()
        assertFalse("a queued broadcast from the retired lease", RecordingForegroundService.isCurrentDashboardPublication(changed))
        val idle = f.queryDashboard()
        assertTrue(RecordingForegroundService.isCurrentDashboardPublication(idle))
        assertNull(idle.getStringExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_SESSION_ID))
        assertFalse(idle.getBooleanExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_ENABLED, true))
    }

    @Test fun missingSetupCannotPublishActiveMockLease() = Fixture().use { f ->
        f.start()
        f.queryDashboard()
        RecordingSetupBridge.stop(f.snapshot.sessionId)
        val before = f.dashboardIntents.size
        f.service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 25)
        val newStates = f.dashboardIntents.drop(before)
        assertTrue("Null setup must never carry an active mock lease", newStates.none {
            it.getStringExtra(RecordingForegroundService.EXTRA_STATE_SETUP_SESSION_ID) == null &&
                it.getBooleanExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_ENABLED, false)
        })
    }

    @Test fun idleRecoverySignalCannotBlockPlatformActorOrMain() {
        val app = RuntimeEnvironment.getApplication()
        ReflectionHelpers.setStaticField(ProcessMockGps::class.java, "owner", null)
        val gps = org.robolectric.shadow.api.Shadow.extract<StrictGps>(app.getSystemService(LocationManager::class.java))
        RecordingAlarmServiceTest.setMockAppOp(app, true)
        MockGpsRecoveryStore { app.noBackupFilesDir }.markPending()
        gps.registered = true
        val gate = Barrier()
        val sent = AtomicInteger()
        val offMain = AtomicBoolean()
        val wrapper = object : ContextWrapper(app) {
            override fun getApplicationContext() = this
            override fun sendBroadcast(intent: Intent) {
                if (intent.action == ProcessMockGps.ACTION_STATUS_CHANGED && sent.incrementAndGet() == 1) {
                    offMain.set(Looper.myLooper() != Looper.getMainLooper())
                    if (offMain.get()) gate.block() else gate.entered.countDown()
                }
                super.sendBroadcast(intent)
            }
        }
        fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!condition() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue(condition())
        }
        try {
            val controller = ProcessMockGps.controller(wrapper)
            await { gate.entered.count == 0L }
            assertTrue("idle recovery broadcast must not use the main looper", offMain.get())
            assertNull(RecordingSetupBridge.current())
            val pending = controller.status()
            assertEquals(MockGpsPhase.RESET_REQUIRED, pending.phase)
            controller.recover(requireNotNull(pending.recoveryToken), confirmedReset = true)
            await { controller.status().phase == MockGpsPhase.OFF && gps.successfulRemovals == 1 }
            assertEquals(1L, gate.release.count)
            assertEquals(1, sent.get())
            assertEquals(0, gps.addCalls)
            gate.release.countDown()
            await { sent.get() == 2 }
        } finally {
            gate.release.countDown()
            MockGpsRecoveryStore { app.noBackupFilesDir }.clearPending()
        }
    }

    @Test fun rtklibOnlyAndAutoPublishWithoutDeviceFixAcrossReconnect() {
        for (policy in listOf(SolutionSourcePolicy.RTKLIB_ONLY, SolutionSourcePolicy.AUTO_BEST)) {
            val playback = Playback()
            Fixture(playback = playback, policy = policy).use { f ->
                val gate = Barrier()
                val publishedBefore = f.gps.published.size
                f.gps.publishGate = gate
                try {
                    f.start()
                    f.sendRover(1)
                    f.await("RTKLIB-only position reached GPS under $policy") { gate.entered.count == 0L }
                    f.sendRover(2)
                    f.await("both real sidecar sinks ran while GPS blocked") {
                        f.worker.snapshot().let { it.outputPosLines >= 2 && it.outputNmeaLines >= 2 }
                    }
                    assertEquals(1L, gate.release.count)
                    assertNull(f.state.latDeg)
                    val prior = f.runtime
                    val oldProof = requireNotNull(playback.latest?.mockProvenance)
                    playback.retainOldSolution = true
                    val device = f.service.getSystemService(UsbManager::class.java).deviceList.values.single()
                    f.service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
                    f.await("receiver promoted after detach") { f.runtime !== prior }
                    f.sendRover(3)
                    f.await("new input reached solver with a different stamp") { playback.generations.any { it > oldProof.generation } }
                    assertEquals(oldProof, playback.latest?.mockProvenance)
                    gate.release.countDown()
                    f.await("only the call already inside GPS may complete") {
                        f.gps.published.size == publishedBefore + 1 && f.status.phase == MockGpsPhase.WAITING_FOR_FIX
                    }
                    playback.retainOldSolution = false
                    f.sendRover(4)
                    f.await("new proof published; neither old solve replayed") { f.gps.published.size >= publishedBefore + 2 }
                    assertEquals(listOf(51.0, 54.0), f.gps.published.drop(publishedBefore).map { it.first })
                    f.stop()
                    f.assertRaw()
                    assertTrue(f.artifact("rtklib-solution.pos").contains("playback 2000"))
                    assertTrue(f.artifact("rtklib-solution.nmea").contains("playback 2000"))
                } finally {
                    gate.release.countDown()
                }
            }
        }
    }

    @Test fun rtklibDoesNotPublishForDeviceOnlyOrOffAndFrequencyStillUpdates() {
        for ((enabled, policy) in listOf(
            true to SolutionSourcePolicy.DEVICE_INTERNAL_ONLY,
            true to SolutionSourcePolicy.OFF,
            false to SolutionSourcePolicy.AUTO_BEST,
        )) Fixture(enabled = enabled, playback = Playback(), policy = policy).use { f ->
            val addBefore = f.gps.addCalls
            val publishedBefore = f.gps.published.size
            f.start()
            f.sendRover(1)
            f.await("first RAWX parsed") { f.advisory.processedThroughMillis > 0 }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            f.sendRover(2)
            f.await("solver still produces output with mock disabled by selection") { f.worker.snapshot().outputPosLines >= 2 }
            f.await("u-blox frequency snapshot reached dashboard") {
                f.queryDashboard().getStringExtra(RecordingForegroundService.EXTRA_STATE_UBLOX_FREQUENCY)
                    ?.substringAfter(' ')?.substringAfter(' ')?.substringBefore('/')?.toDoubleOrNull() != null
            }
            assertEquals(publishedBefore, f.gps.published.size)
            if (!enabled) assertEquals(addBefore, f.gps.addCalls)
            f.stop()
            f.assertRaw()
        }
    }

    private class Playback : RtklibBackend, RtklibBackendFactory {
        private val parser = UbloxStreamParser()
        @Volatile var latest: RtklibSolutionSnapshot? = null
        @Volatile var retainOldSolution = false
        val generations = java.util.concurrent.CopyOnWriteArrayList<Long>()

        override fun create() = this
        override fun start(config: RtklibConfig): RtklibStartResult {
            assertEquals(RtklibRoverInputFormat.UBX_RXM_RAWX_SFRBX, config.routePlan.roverInput.format)
            return RtklibStartResult.started()
        }
        override fun stop() = Unit
        override fun snapshot() = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING, latestSolution = latest)
        override fun feed(chunk: RtklibInputChunk): RtklibNativeOutputBatch {
            assertEquals(RtklibInputStreamKind.ROVER, chunk.streamKind)
            val frame = parser.accept(chunk.bytes).singleOrNull() ?: return RtklibNativeOutputBatch(solution = latest)
            val data = ByteBuffer.wrap(frame.bytes).order(ByteOrder.LITTLE_ENDIAN)
            val tow = (data.getDouble(6) * 1_000).toLong()
            val epoch = MockRoverEpochsTest.gpst(data.getShort(14).toInt(), tow)
            val generation = requireNotNull(chunk.mockGeneration)
            if (!retainOldSolution) {
                latest = RtklibSolutionSnapshot(RtklibFixClass.RTK_FIXED, epoch, 50.0 + tow / 1_000, 14.0, 300.0,
                    mockProvenance = RtklibMockProvenance(generation, epoch, epoch - 18_000))
            }
            generations.add(generation)
            return RtklibNativeOutputBatch(nmeaLines = listOf("playback $tow"), posLines = listOf("playback $tow"), solution = latest)
        }
    }

    class Barrier {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun block() {
            entered.countDown()
            check(release.await(20, TimeUnit.SECONDS)) { "mock provider test gate timed out" }
        }
    }

    private class Fixture(
        enabled: Boolean = true,
        allowed: Boolean = true,
        usbPhase: String = "mock-lifecycle",
        resetProcess: Boolean = true,
        playback: Playback? = null,
        policy: SolutionSourcePolicy = SolutionSourcePolicy.AUTO_BEST,
    ) : java.io.Closeable {
        val io = RecordingAlarmServiceTest.StartupIo(usbPhase).also { RecordingAlarmServiceTest.startupIo = it }
        val helpers = RecordingAlarmServiceTest()
        private val owner = run {
            // Robolectric can reuse a sandbox with a new Application between methods.
            if (resetProcess) ReflectionHelpers.setStaticField(ProcessMockGps::class.java, "owner", null)
            Robolectric.buildService(RecordingForegroundService::class.java).create()
        }
        val service: RecordingForegroundService = owner.get()
        val gps = org.robolectric.shadow.api.Shadow.extract<StrictGps>(
            service.applicationContext.getSystemService(LocationManager::class.java),
        )
        private val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot: RunningSetupSnapshot = base.copy(sessionId = UUID.randomUUID().toString(),
            recordingOutputProfile = base.recordingOutputProfile.copy(enableMockLocation = enabled, mockLocationRateHz = 1),
            config = base.config.copy(recording = base.config.recording.copy(enableMockLocation = enabled, mockLocationRateHz = 1),
                initCommands = emptyList(), baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList(),
                commandReceiverFamily = if (playback == null) base.config.commandReceiverFamily else "ublox",
                solutionPolicy = base.config.solutionPolicy.copy(mockPolicy = policy, screenPolicy = SolutionSourcePolicy.DEVICE_INTERNAL_ONLY),
                rtklib = if (playback == null) base.config.rtklib else base.config.rtklib.copy(
                    enabled = true, routePlan = "input_ubx", validationErrors = emptyList(),
                    outputPos = true, outputNmea = true, frequencyCount = 1,
                ),
                profileBaud = 230400, serialBaud = 230400))
        val state get() = ReflectionHelpers.getField<RecordingServiceState>(service, "state")
        val status get() = ReflectionHelpers.getField<ScopedMockGpsStatus>(service, "cachedMockStatus")
        val runtime get() = ReflectionHelpers.getField<org.rtkcollector.core.capture.CaptureRuntime?>(service, "runtime")
        val advisory get() = ReflectionHelpers.getField<org.rtkcollector.core.capture.AsyncAdvisoryFanout>(service, "advisoryFanout")
        fun readOrigin(): Any = ReflectionHelpers.getField(service, "receiverRead")
        fun mockStamp(): MockReceiverReadStamp = ReflectionHelpers.getField(readOrigin(), "mockStamp")
        fun hasCandidate(latitudeMinutes: String): Boolean {
            val candidates = ReflectionHelpers.getField<Map<String, org.rtkcollector.core.solution.SolutionCandidate>>(
                service, "solutionCandidates",
            )
            val lat = 48.0 + latitudeMinutes.toDouble() / 60.0
            return candidates.values.any { kotlin.math.abs(it.latDeg - lat) < 1e-7 }
        }
        val worker get() = ReflectionHelpers.getField<RtklibWorker>(service, "rtklibWorker")
        val dashboardIntents get() = shadowOf(service.application).broadcastIntents.filter {
            it.action == RecordingForegroundService.ACTION_STATE
        }
        private val expected = java.io.ByteArrayOutputStream()
        private lateinit var raw: java.io.File

        init {
            RecordingAlarmServiceTest.setMockAppOp(service, allowed)
            if (playback != null) ReflectionHelpers.setField(service, "rtklibBackendFactory", { playback })
        }

        fun queryDashboard(): Intent {
            service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 16)
            return dashboardIntents.last()
        }

        fun sendRover(second: Int) = send(MockRoverEpochsTest.rawx(2300, second.toDouble()))
        fun artifact(name: String) = java.io.File(raw.parentFile, name).readText()

        fun await(label: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!condition() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
                Thread.sleep(10)
            }
            assertTrue("$label; GPS adds=${gps.addCalls}, rejectedDuplicates=${gps.rejectedDuplicates}, " +
                "registered=${gps.registered}, published=${gps.published}, USB opens=${io.successfulOpens.get()}, " +
                "recording=${state.lifecycle}, raw=${state.receiverRxBytes}, error=${state.lastError}", condition())
        }

        fun awaitWorker(label: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!condition() && System.nanoTime() < deadline) Thread.sleep(10)
            assertTrue("$label; raw=${state.receiverRxBytes}, error=${state.lastError}", condition())
        }

        fun start() {
            helpers.startWithUsb(service, snapshot)
            await("capture worker ready") {
                state.lifecycle != RecordingLifecycleState.STARTING
            }
            assertEquals(state.lastError, RecordingLifecycleState.RECORDING, state.lifecycle)
            raw = java.io.File(requireNotNull(state.sessionPath), "receiver-rx.raw")
        }

        fun patch(enabled: Boolean, rate: Int): SetupBridgeReceipt {
            val current = requireNotNull(RecordingSetupBridge.current())
            val request = SetupPatchRequest(UUID.randomUUID().toString(), snapshot.sessionId, current.revision, current.revision + 1)
            val token = RecordingSetupBridge.stageMockUpdate(request, snapshot.settingsSetId,
                snapshot.recordingOutputProfile.copy(enableMockLocation = enabled, mockLocationRateHz = rate))
            service.onStartCommand(RecordingForegroundService.mockLocationUpdateIntent(service, enabled, rate)
                .putExtra(RecordingForegroundService.EXTRA_SETUP_TOKEN, token), 0, 3)
            return requireNotNull(RecordingSetupBridge.result(request.requestId))
        }

        fun enqueue(input: ByteArray): Long {
            expected.write(input)
            input.asList().chunked(64).forEach { io.incoming.add(it.toByteArray()) }
            return expected.size().toLong()
        }

        fun send(input: ByteArray) {
            val total = enqueue(input)
            await("raw RX appended") { state.receiverRxBytes == total }
        }

        fun sendFixAndAwait(second: Int, latitudeMinutes: String, label: String) {
            val latitude = 48.0 + latitudeMinutes.toDouble() / 60.0
            val longitude = 11.0 + 31.0 / 60.0
            val before = gps.published.size
            send(fix(second, latitudeMinutes))
            await("matching new fix $label") {
                gps.published.drop(before).any {
                    kotlin.math.abs(it.first - latitude) < 1e-7 && kotlin.math.abs(it.second - longitude) < 1e-7
                }
            }
        }

        fun assertRaw() = assertArrayEquals(expected.toByteArray(), raw.readBytes())

        fun stop() {
            service.onStartCommand(RecordingForegroundService.fixedBaseStopIntent(service, snapshot.sessionId), 0, 9)
            helpers.awaitStop(service)
        }

        override fun close() {
            io.release.countDown()
            gps.publishGate?.release?.countDown()
            owner.destroy()
            helpers.awaitStop(service)
            if (gps.registered) await("GPS cleaned up") { !gps.registered }
            RecordingSetupBridge.stop(snapshot.sessionId)
            RecordingAlarmServiceTest.startupIo = null
        }
    }

    companion object {
        private fun fix(second: Int, latitudeMinutes: String): ByteArray {
            val body = "GPGGA,1235${second.toString().padStart(2, '0')},48$latitudeMinutes,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,"
            val checksum = body.fold(0) { value, char -> value xor char.code }
            return "\$$body*${checksum.toString(16).uppercase().padStart(2, '0')}\r\n".toByteArray(Charsets.US_ASCII)
        }
    }
}
