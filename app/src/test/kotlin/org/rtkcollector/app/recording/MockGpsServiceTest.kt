package org.rtkcollector.app.recording

import android.content.Intent
import android.hardware.usb.UsbManager
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers
import org.rtkcollector.app.mocklocation.MockGpsPhase
import org.rtkcollector.app.mocklocation.ProcessMockGps
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
                profileBaud = 230400, serialBaud = 230400))
        val state get() = ReflectionHelpers.getField<RecordingServiceState>(service, "state")
        val status get() = ReflectionHelpers.getField<ScopedMockGpsStatus>(service, "cachedMockStatus")
        val runtime get() = ReflectionHelpers.getField<org.rtkcollector.core.capture.CaptureRuntime?>(service, "runtime")
        private val expected = java.io.ByteArrayOutputStream()
        private lateinit var raw: java.io.File

        init { RecordingAlarmServiceTest.setMockAppOp(service, allowed) }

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

        fun send(input: ByteArray) {
            expected.write(input)
            input.asList().chunked(64).forEach { io.incoming.add(it.toByteArray()) }
            await("raw RX appended") { state.receiverRxBytes == expected.size().toLong() }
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
