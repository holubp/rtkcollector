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
import org.rtkcollector.app.alarms.RecordingAlarmController
import org.rtkcollector.app.alarms.RecordingAlarmEvidence
import org.rtkcollector.app.alarms.AlarmCommand
import org.rtkcollector.app.alarms.AlarmCueAttempt
import org.rtkcollector.app.alarms.CuePhase
import org.rtkcollector.app.diagnostics.DiagnosticLevel
import org.rtkcollector.app.diagnostics.DiagnosticsSettings
import org.rtkcollector.app.diagnostics.DiagnosticsStore
import org.rtkcollector.app.diagnostics.DiagnosticsZipExporter
import org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner
import org.rtkcollector.app.diagnostics.RecoveryStage
import org.rtkcollector.app.diagnostics.RuntimeDiagnostics
import org.rtkcollector.app.mocklocation.MockGpsController
import org.rtkcollector.app.mocklocation.MockFixFeed
import org.rtkcollector.app.mocklocation.MockGpsPhase
import org.rtkcollector.app.mocklocation.MockGpsRecoveryStore
import org.rtkcollector.app.mocklocation.MockRoverEpochs
import org.rtkcollector.app.mocklocation.MockRoverEpochsTest
import org.rtkcollector.app.mocklocation.ProcessMockGps
import org.rtkcollector.core.capture.ReceiverBytesConsumer
import org.rtkcollector.core.capture.RawRecorder
import org.rtkcollector.core.capture.RecordingHealthEvent
import org.rtkcollector.core.capture.RecordingHealthMonitor
import org.rtkcollector.core.rtklib.*
import org.rtkcollector.core.session.SegmentDecision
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
import java.util.zip.ZipFile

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
        @Volatile var beforeDuplicateRejection: (() -> Unit)? = null
        @Volatile var incompleteCalls = 0
        val published = java.util.concurrent.CopyOnWriteArrayList<Pair<Double, Double>>()
        val publishedTimes = java.util.concurrent.CopyOnWriteArrayList<Long>()

        @Implementation fun addTestProvider(provider: String, requiresNetwork: Boolean, requiresSatellite: Boolean,
            requiresCell: Boolean, monetaryCost: Boolean, altitude: Boolean, speed: Boolean, bearing: Boolean,
            power: Int, accuracy: Int) {
            assertEquals(LocationManager.GPS_PROVIDER, provider)
            addCalls++
            if (registered) {
                rejectedDuplicates++
                beforeDuplicateRejection?.invoke()
                throw IllegalArgumentException("GPS already registered")
            }
            registered = true
        }
        @Implementation fun setTestProviderEnabled(provider: String, enabled: Boolean) {
            check(registered)
        }
        @Implementation fun setTestProviderLocation(provider: String, location: Location) {
            check(registered)
            if (!location.hasAccuracy() || !location.accuracy.isFinite() || location.accuracy < 0 ||
                location.time <= 0 || location.elapsedRealtimeNanos <= 0 || location.provider != provider
            ) {
                incompleteCalls++
                throw IllegalArgumentException("Incomplete test provider location")
            }
            publishGate?.block()
            publishedTimes.add(location.time)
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

    @Test
    @Config(sdk = [29])
    fun legacyAddRejectionDuringDenialIsNotAResetRequest() = Fixture().use { f ->
        f.gps.registered = true // Another app's registration, not this lease's.
        f.gps.beforeDuplicateRejection = { RecordingAlarmServiceTest.setMockAppOp(f.service, false) }
        try {
            f.start()
            f.await("rejected add reported definite permission denial") { f.status.phase == MockGpsPhase.NOT_PERMITTED }
            assertNull(f.status.status?.recoveryToken)
            assertTrue(f.gps.registered)
            assertFalse(MockGpsRecoveryStore { f.service.noBackupFilesDir }.isPending())
            f.send(fix(19, "07.038"))
            f.stop()
            f.assertRaw()
            assertEquals(0, f.gps.successfulRemovals)
        } finally {
            // Only the fixture clears the simulated external registration.
            f.gps.registered = false
        }
    }

    @Test fun optionalObserverCannotPreventRecordingOnOrOff() {
        for (enabled in listOf(false, true)) Fixture(enabled = enabled, failMockObserver = true).use { f ->
            val settings = DiagnosticsSettings(f.service)
            settings.level = DiagnosticLevel.VERBOSE
            f.start()
            f.send(fix(19, "07.038"))
            f.await("ordinary navigation remains available") { f.hasCandidate("07.038") }
            val dashboard = f.queryDashboard()
            assertEquals(if (enabled) "FAILED" else "OFF",
                dashboard.getStringExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_PHASE))
            assertEquals(if (enabled) "UNAVAILABLE" else null,
                dashboard.getStringExtra(RecordingForegroundService.EXTRA_STATE_MOCK_GPS_ISSUE))
            assertNull(f.state.lastError)
            assertEquals(0, f.gps.addCalls)
            f.stop()
            f.assertRaw()
            val journal = ReflectionHelpers.getField<Lazy<RuntimeDiagnostics>>(f.service, "runtimeDiagnostics\$delegate").value
            assertTrue(journal.flushForSnapshot())
            val store = DiagnosticsStore(f.service.filesDir)
            val archive = DiagnosticsZipExporter(f.service.cacheDir).exportRuntimeLogs(
                store, store.status(true, false, DiagnosticLevel.VERBOSE),
            )
            ZipFile(archive).use { zip ->
                val records = zip.entries().asSequence().filter { it.name.startsWith("runtime/") }.flatMap { entry ->
                    zip.getInputStream(entry).bufferedReader().use { it.readLines() }.asSequence()
                }.toList()
                assertFalse(records.any { "optional thread only" in it })
                val warning = records.map { org.json.JSONObject(it) }
                    .filter { it.optString("type") == "mock-provider-unavailable" }
                assertEquals(if (enabled) 1 else 0, warning.size)
                warning.singleOrNull()?.let {
                    assertEquals("WARNING", it.getString("severity"))
                    assertEquals("UNAVAILABLE", it.getJSONObject("attributes").getString("causeCode"))
                }
            }
        }
    }

    @Test fun verifiedStartupPublishesRecordingWithoutProvisionalReceiverStatus() {
        Fixture(failMockObserver = true).use { f ->
            f.beginStart()
            f.await("receiver is waiting for its first checked frame") {
                f.state.lifecycle == RecordingLifecycleState.STARTING &&
                    f.state.lastError == "Receiver profile applied; waiting for a fresh receiver stream."
            }
            val publish = ReflectionHelpers.getField<RecordingServiceState.() -> RecordingServiceState>(
                f.service, "startupPublication",
            )
            val beforePublication = java.util.concurrent.atomic.AtomicReference<RecordingServiceState>()
            val auditedPublish: RecordingServiceState.() -> RecordingServiceState = {
                beforePublication.set(this)
                publish(this)
            }
            ReflectionHelpers.setField(f.service, "startupPublication", auditedPublish)
            f.armProof()
            f.awaitStarted()
            val observed = requireNotNull(beforePublication.get())
            assertEquals(RecordingLifecycleState.STARTING, observed.lifecycle)
            assertNull("verified transition must clear provisional status before publishing RECORDING", observed.lastError)
            assertNull(f.state.lastError)
            f.stop()
            f.assertRaw()
        }
    }

    @Test fun replayedDeviceEpochAcrossRateAndReopenKeepsOriginalUtc() {
        for (ublox in listOf(false, true)) Fixture(ublox = ublox).use { f ->
            fun frame(second: Int) = if (ublox) navPvt(second, "07.038") else fix(second, "07.038")
            val before = f.gps.published.size
            val wallClock = AtomicLong(1_800_000_000_000L)
            ReflectionHelpers.setField(f.service, "deviceSolutionWallClock", wallClock::get)
            f.start()
            f.send(frame(19))
            f.await("first device fix") { f.gps.published.size == before + 1 }
            assertTrue(f.patch(true, 5).accepted)
            f.send(frame(19))
            f.elapse(1200)
            assertEquals(listOf(utc(19)), f.gps.publishedTimes.drop(before))
            val prior = f.runtime
            val device = f.service.getSystemService(UsbManager::class.java).deviceList.values.single()
            f.service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            f.armProof()
            f.await("replacement port") { f.runtime !== prior }
            f.send(frame(19))
            f.elapse(1200)
            assertEquals(listOf(utc(19)), f.gps.publishedTimes.drop(before))
            // Change the clock used to stamp the primary candidate, not the USB receipt clock.
            val resetWall = wallClock.addAndGet(-3_600_000L)
            f.send(frame(20))
            f.await("new epoch at the same coordinates") { f.gps.published.size == before + 2 }
            assertEquals(resetWall, f.deviceCandidateWallMillis())
            assertEquals(listOf(utc(19), utc(20)), f.gps.publishedTimes.drop(before))
            f.stop()
            f.assertRaw()
        }
    }

    @Test fun offRequestDoesNotRefreshBestnavbOnReplay() = offRequestDoesNotRefreshOnReplay(ublox = false)

    @Test fun offRequestDoesNotRefreshNavPvtOnReplay() = offRequestDoesNotRefreshOnReplay(ublox = true)

    @Test fun delayedDeviceFrameCannotBorrowTheEnabledMockLease() =
        verifyDeferredMockLease(expireBeforeDelivery = false)

    @Test fun staleDeviceFrameStillRetiresItsMockEpochBeforeReplay() =
        verifyDeferredMockLease(expireBeforeDelivery = true)

    private fun verifyDeferredMockLease(expireBeforeDelivery: Boolean) = Fixture(
        enabled = false, policy = SolutionSourcePolicy.DEVICE_INTERNAL_ONLY,
    ).use { f ->
        f.start()
        val blocker = Barrier()
        val delivered = CountDownLatch(1)
        val verifier = ReflectionHelpers.getField<java.util.concurrent.ExecutorService>(f.service, "receiverVerifier")
        f.advisory.postDecoded(1, 1, blocker::block)
        try {
            assertTrue(blocker.entered.await(2, TimeUnit.SECONDS))
            val before = f.gps.publishedTimes.size
            val offTimeFix = fix(20, "07.038")
            f.send(offTimeFix)
            val verification = ReflectionHelpers.getField<ReceiverHandleVerification>(f.readOrigin(), "verification")
            val target = requireNotNull(f.recorder).admission.observedEnd()
            f.await("verifier decides the Off-time fix while live delivery is held") { verification.progress()?.end == target }
            verifier.submit {}.get(2, TimeUnit.SECONDS)
            f.advisory.postDecoded(1, 1) { delivered.countDown() }
            assertTrue(f.patch(true, 1).accepted)
            f.await("provider enabled while checked delivery is held") { f.gps.registered }
            if (expireBeforeDelivery) f.elapse(5_250)
            blocker.release.countDown()
            assertTrue(delivered.await(2, TimeUnit.SECONDS))
            f.elapse(1_100)
            assertEquals("a checked Off-time fix must never acquire a newly enabled lease", before, f.gps.publishedTimes.size)
            f.send(offTimeFix)
            f.elapse(1_100)
            assertEquals("replaying the retired Off-time epoch must not publish it", before, f.gps.publishedTimes.size)
            f.send(fix(21, "07.048"))
            f.await("a new, eligible fix reaches Mock GPS") { f.gps.publishedTimes.drop(before) == listOf(utc(21)) }
            f.stop()
            f.assertRaw()
        } finally {
            blocker.release.countDown()
        }
    }

    private fun offRequestDoesNotRefreshOnReplay(ublox: Boolean) = Fixture(
        ublox = ublox, policy = SolutionSourcePolicy.DEVICE_INTERNAL_ONLY,
    ).use { f ->
        val wallClock = AtomicLong(1_800_000_000_000L)
        ReflectionHelpers.setField(f.service, "deviceSolutionWallClock", wallClock::get)
        fun frame(second: Int) = if (ublox) navPvt(second, "07.038") else fix(second, "07.038")
        fun sendAndCheckPrimary(bytes: ByteArray) {
            val now = wallClock.incrementAndGet()
            f.send(bytes)
            f.await("frame still updates the primary solution") { f.deviceCandidateWallMillis() == now }
        }

        f.start()
        val transport = f.runtime
        val stamp = f.mockStamp()
        val generation = stamp.readTag()
        assertTrue(generation > 0)
        val before = f.gps.publishedTimes.size
        sendAndCheckPrimary(frame(19))
        f.await("A published") { f.gps.publishedTimes.drop(before) == listOf(utc(19)) }
        assertTrue(f.patch(false, 1).accepted)
        f.await("request Off and provider removed") { f.status.phase == MockGpsPhase.OFF && !f.gps.registered }
        val adds = f.gps.addCalls

        val b = frame(20)
        sendAndCheckPrimary(b)
        val observedOffAt = android.os.SystemClock.elapsedRealtime()
        val keepalive = "\$GPGSV,1,1,00*79\r\n".toByteArray(Charsets.US_ASCII)
        repeat(6) {
            f.elapse(1000)
            f.send(keepalive)
            assertEquals(generation, stamp.readTag())
        }
        assertTrue(android.os.SystemClock.elapsedRealtime() - observedOffAt > 5000)
        assertEquals(adds, f.gps.addCalls)
        assertEquals(listOf(utc(19)), f.gps.publishedTimes.drop(before))

        assertTrue(f.patch(true, 1).accepted)
        f.await("provider registered again") { f.gps.registered }
        sendAndCheckPrimary(b)
        f.elapse(1500) // Allow at least one full GPS tick at 1 Hz.
        assertEquals("replaying B first observed Off must not publish it", listOf(utc(19)), f.gps.publishedTimes.drop(before))

        sendAndCheckPrimary(frame(21))
        f.await("new epoch C published") { f.gps.publishedTimes.drop(before) == listOf(utc(19), utc(21)) }
        assertSame(transport, f.runtime)
        assertSame(stamp, f.mockStamp())
        assertEquals(generation, stamp.readTag())
        f.stop()
        f.assertRaw()
        assertTrue(f.artifact("receiver-solution.nmea").contains("123520"))
    }

    @Test fun recoveryProofDoesNotRefreshBestnavbOnReplay() = recoveryProofDoesNotRefreshOnReplay(ublox = false)

    @Test fun recoveryProofDoesNotRefreshNavPvtOnReplay() = recoveryProofDoesNotRefreshOnReplay(ublox = true)

    private fun recoveryProofDoesNotRefreshOnReplay(ublox: Boolean) = Fixture(ublox = ublox).use { f ->
        val wallClock = AtomicLong(1_800_000_000_000L)
        ReflectionHelpers.setField(f.service, "deviceSolutionWallClock", wallClock::get)
        fun frame(second: Int) = if (ublox) navPvt(second, "07.038") else fix(second, "07.038")
        fun sendAndCheckPrimary(bytes: ByteArray) {
            val now = wallClock.incrementAndGet()
            f.send(bytes)
            f.await("frame still updates the primary solution") { f.deviceCandidateWallMillis() == now }
        }

        f.start()
        val transport = f.runtime
        val before = f.gps.published.size
        sendAndCheckPrimary(frame(19))
        f.await("A published") { f.gps.publishedTimes.drop(before) == listOf(utc(19)) }
        val identity = ReflectionHelpers.getField<UsbReconnectIdentity>(f.service, "usbIdentity")
        val lease = requireNotNull(identity.current())
        val now = android.os.SystemClock.elapsedRealtime()
        assertTrue(identity.claimAttempt(lease, now))
        identity.finishAttempt(lease, now + 30_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        f.await("same-port soft stall") { f.mockStamp().readTag() < 0 }

        val b = frame(20)
        sendAndCheckPrimary(b)
        f.await("B proved recovery without becoming eligible") { f.mockStamp().stamp() > 0L }
        f.elapse(1500) // Allow at least one full GPS tick at 1 Hz.
        assertEquals(listOf(utc(19)), f.gps.publishedTimes.drop(before))
        ShadowSystemClock.advanceBy(Duration.ofMillis(5001))
        sendAndCheckPrimary(b)
        f.elapse(1500)
        assertEquals("replaying B must not assign it a new receipt", listOf(utc(19)), f.gps.publishedTimes.drop(before))

        sendAndCheckPrimary(frame(21))
        f.await("new epoch C at the same coordinates published") {
            f.gps.publishedTimes.drop(before) == listOf(utc(19), utc(21))
        }
        assertSame(transport, f.runtime)
        f.stop()
        f.assertRaw()
        assertTrue(f.artifact("receiver-solution.nmea").contains("123520"))
    }

    @Test fun incompleteDeviceAndNativeSamplesDoNotSpendProviderRetries() {
        for (native in listOf(false, true)) {
            val playback = if (native) Playback().also { it.withAccuracy = false } else null
            Fixture(playback = playback, policy = if (native) SolutionSourcePolicy.RTKLIB_ONLY
                else SolutionSourcePolicy.DEVICE_INTERNAL_ONLY).use { f ->
                val before = f.gps.published.size
                val addsBefore = f.gps.addCalls
                f.start()
                f.await("provider ready") { f.gps.registered }
                for (second in 19..21) {
                    if (native) f.sendRover(second) else f.send(gga(second, "07.038"))
                    f.elapse(1200)
                }
                assertEquals(0, f.gps.incompleteCalls)
                assertEquals(before, f.gps.published.size)
                assertEquals(MockGpsPhase.WAITING_FOR_FIX, f.status.phase)
                if (playback == null) f.sendFixAndAwait(22, "07.138", "complete receiver fix")
                else {
                    assertTrue(f.worker.snapshot().outputPosLines >= 3)
                    playback.withAccuracy = true
                    f.sendRover(22)
                    f.await("complete native fix without reactivation") { f.gps.published.size == before + 1 }
                }
                assertEquals(addsBefore + 1, f.gps.addCalls)
                f.stop()
                f.assertRaw()
            }
        }
    }

    @Test fun incompleteTimeStaysInPrimaryOutputButNeverReachesMock() {
        for (ublox in listOf(false, true)) Fixture(ublox = ublox).use { f ->
            val before = f.gps.published.size
            f.start()
            f.await("provider ready") { f.gps.registered }
            f.send(if (ublox) navPvt(19, "07.038", validTime = 3) else fix(19, "07.038", timeStatus = 201))
            f.await("unqualified time did not suppress primary position") { f.hasCandidate("07.038") }
            f.elapse(500)
            assertEquals(before, f.gps.published.size)
            f.send(if (ublox) navPvt(20, "07.138") else fix(20, "07.138"))
            f.await("qualified device time") { f.gps.publishedTimes.drop(before) == listOf(utc(20)) }
            f.stop()
            f.assertRaw()
        }
    }

    @Test fun advisoryOverflowCarriesGapIntoRoverQueueWithoutDroppingRaw() {
        val playback = Playback()
        Fixture(playback = playback, policy = SolutionSourcePolicy.RTKLIB_ONLY).use { f ->
            f.start()
            val fanout = f.advisory
            val delegate = ReflectionHelpers.getField<ReceiverBytesConsumer>(fanout, "delegate")
            val gate = Barrier()
            val first = AtomicBoolean(true)
            ReflectionHelpers.setField(fanout, "delegate", ReceiverBytesConsumer { bytes ->
                if (first.getAndSet(false)) gate.block()
                delegate.accept(bytes)
            })
            try {
                f.send(byteArrayOf(0x55))
                f.await("advisory stopped before rover offer") { gate.entered.count == 0L }
                f.send(ByteArray(65 * 64) { 0x55 })
                val drops = ReflectionHelpers.getField<AtomicLong>(fanout, "droppedChunks")
                assertEquals(1L, drops.get())
                gate.release.countDown()
                f.await("all earlier accepted bytes reached solver unchanged") {
                    playback.receivedBytes.get() == 1L + 64 * 64
                }
                assertTrue(playback.gapChunks.isEmpty())
                val firstRover = MockRoverEpochsTest.rawx(2300, 1.0)
                f.send(firstRover)
                f.await("the chunk after the queue hole retains its bytes and marks the gap") {
                    playback.gapChunks.singleOrNull()?.contentEquals(firstRover) == true
                }
                f.sendRover(2)
                f.await("whole post-gap frames still publish") {
                    f.gps.publishedTimes.contains(MockRoverEpochsTest.gpst(2300, 2000) - 18_000)
                }
                f.stop()
                f.assertRaw()
            } finally { gate.release.countDown() }
        }
    }

    @Test fun delayedSuccessfulRawAppendDoesNotRefreshDeviceOrRoverInput() {
        for (native in listOf(false, true)) {
            val playback = if (native) Playback() else null
            Fixture(playback = playback).use { f ->
                val before = f.gps.published.size
                f.start()
                val retainedBefore = f.state.receiverRxBytes
                f.await("provider ready") { f.gps.registered }
                val runtime = requireNotNull(f.runtime)
                val raw = ReflectionHelpers.getField<RawRecorder>(runtime, "recorder")
                val gate = Barrier()
                val first = AtomicBoolean(true)
                ReflectionHelpers.setField(runtime, "recorder", object : RawRecorder by raw {
                    override fun appendReceiverBytes(bytes: ByteArray) {
                        if (first.getAndSet(false)) gate.block()
                        raw.appendReceiverBytes(bytes)
                    }
                })
                try {
                    val expected = f.enqueue(if (native) MockRoverEpochsTest.rawx(2300, 1.0) else fix(19, "07.038"))
                    f.await("raw append blocked") { gate.entered.count == 0L }
                    assertEquals(retainedBefore, f.state.receiverRxBytes)
                    ShadowSystemClock.advanceBy(Duration.ofMillis(5001))
                    gate.release.countDown()
                    f.await("raw and ordinary native outputs survived storage delay") {
                        f.state.receiverRxBytes == expected && if (native) f.worker.snapshot().outputPosLines == 1L
                        else true
                    }
                    f.elapse(500)
                    assertEquals("old input never reached GPS (native=$native)", before, f.gps.published.size)
                    if (!native) assertFalse("old receipt must not make a fresh primary candidate", f.hasCandidate("07.038"))
                    if (native) {
                        f.sendRover(2)
                        f.await("fresh rover input published") { f.gps.published.size == before + 1 }
                        assertEquals(listOf(MockRoverEpochsTest.gpst(2300, 2_000) - 18_000), f.gps.publishedTimes.drop(before))
                    } else f.sendFixAndAwait(20, "07.138", "fresh device input")
                    f.stop()
                    f.assertRaw()
                    if (!native) assertTrue(f.artifact("receiver-solution.nmea").contains("123519"))
                } finally { gate.release.countDown() }
            }
        }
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
        f.armProof()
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
        f.armProof()
        f.await("detached runtime replaced") { f.runtime !== oldRuntime && f.status.phase == MockGpsPhase.WAITING_FOR_FIX }
        assertEquals(0, f.io.readFailures.get())
        assertEquals(published, f.gps.published.size)
        f.sendFixAndAwait(20, "07.138", "after detach")
        f.stop()
        f.assertRaw()
    }

    @Test fun detachDuringAdmittedStartKeepsLease() = Fixture(
        enabled = false, usbPhase = BESTNAV_OUTPUT, logsBestnav = true,
    ).use { f ->
        val root = f.service.getExternalFilesDir("sessions") ?: f.service.filesDir.resolve("sessions")
        val existing = root.listFiles().orEmpty().toSet()
        val readers = java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()
        f.io.beforeRead = { readers.add(Thread.currentThread()) }
        f.beginStart()
        assertTrue("initial profile TX was not reached", f.io.entered.await(5, TimeUnit.SECONDS))
        assertEquals(RecordingLifecycleState.STARTING, f.state.lifecycle)
        assertEquals(1, f.io.successfulOpens.get())
        val recorder = requireNotNull(f.recorder)
        val writerSet = requireNotNull(ReflectionHelpers.getField<Any?>(f.service, "writers"))
        val reader = requireNotNull(ReflectionHelpers.getField<Thread?>(f.service, "captureThread"))
        val directory = (root.listFiles().orEmpty().toSet() - existing).single()

        repeat(2) { attempt ->
            val opens = f.io.successfulOpens.get()
            f.detachReceiver()
            assertTrue("detach ${attempt + 1} must leave the session active",
                f.state.lifecycle in setOf(RecordingLifecycleState.STARTING, RecordingLifecycleState.RECORDING))
            assertNotEquals(RecordingErrorSeverity.FATAL, f.state.errorSeverity)
            f.io.release.countDown()
            f.await("connection loss ${attempt + 1}") { f.connectionEpisode() != null }
            f.await("replacement USB open ${attempt + 1}") { f.io.successfulOpens.get() > opens }
            if (attempt == 0) {
                assertEquals("opening a replacement is not startup verification",
                    RecordingLifecycleState.STARTING, f.state.lifecycle)
            }
            f.feedUntil(fix(20 + attempt, "07.138"), "verified replacement ${attempt + 1}") {
                f.state.lifecycle == RecordingLifecycleState.RECORDING && f.connectionEpisode() == null
            }
            assertSame(recorder, f.recorder)
            assertSame(writerSet, ReflectionHelpers.getField<Any?>(f.service, "writers"))
            assertSame(reader, ReflectionHelpers.getField<Thread?>(f.service, "captureThread"))
            assertEquals(setOf(directory), root.listFiles().orEmpty().toSet() - existing)
            assertEquals(directory.absolutePath, f.state.sessionPath)
        }

        f.stop()
        assertEquals(setOf(reader), readers)
        assertEquals(1, directory.resolve("events.jsonl").readLines().count {
            org.json.JSONObject(it).optString("type") == "capture-started"
        })
        f.assertRaw(directory.resolve("receiver-rx.raw"))
    }

    @Test fun corruptionNeverClearsConnection() = Fixture(enabled = false, logsBestnav = true).use { f ->
        f.beginStart()
        f.await("initial BESTNAV output command") { f.io.serialTx.size() > 0 }
        f.feedUntil(fix(19, "07.038"), "initial startup publication") {
            f.state.lifecycle == RecordingLifecycleState.RECORDING
        }
        val directory = java.io.File(requireNotNull(f.state.sessionPath))

        val opens = f.io.successfulOpens.get()
        val initialTxBytes = f.io.serialTx.size()
        f.detachReceiver()
        f.await("connection loss before replay") { f.connectionEpisode() != null }
        val episode = requireNotNull(f.connectionEpisode())
        f.await("replacement USB opened and replayed the output command") {
            f.io.successfulOpens.get() > opens && f.io.serialTx.size() >= initialTxBytes * 2
        }

        for (total in listOf(66_470, 71_487)) {
            // Samples at both endpoints of the 15-second interval, including t=10 s.
            for (second in 0..15) {
                if (second > 0) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
                val count = total * (second + 1) / 16 - total * second / 16
                f.sendAdmitted(ByteArray(count) { 0x55 })
                assertEquals("invalid RX cleared/replaced the connection fault at ${second}s of $total bytes",
                    episode, f.connectionEpisode())
            }
        }

        val noFix = bestnavAtGps(2300, tow(20), "07.138", 160, hasFix = false)
        f.feedUntil(noFix, "valid BESTNAV without a position clears the connection fault") {
            f.state.lifecycle == RecordingLifecycleState.RECORDING && f.connectionEpisode() == null
        }
        assertEquals(directory.absolutePath, f.state.sessionPath)
        assertFalse(f.hasCandidate("07.138"))
        f.stop()
        f.assertRaw(directory.resolve("receiver-rx.raw"))
        assertTrue("provisional corruption did not reach the service watchdog",
            directory.resolve("events.jsonl").readLines().any {
                org.json.JSONObject(it).optString("type") == "receiver-protocol-stalled"
            })
    }

    @Test fun minimalJournalCorrelatesTwoReceiverInterruptionsAndConfirmedPlaybackCallbacks() =
        verifyReceiverRecoveryJournal(DiagnosticLevel.MINIMAL)

    @Test fun positionAlarmLossAckAndFreshFixExportOneIncidentWithoutHome() {
        Fixture(enabled = false, logsBestnav = true).use { f ->
            val service = f.service
            DiagnosticsSettings(service).level = DiagnosticLevel.VERBOSE
            f.start()
            val alarms = ReflectionHelpers.getField<RecordingAlarmController>(service, "alarmController")
            val policy = ReflectionHelpers.getField<org.rtkcollector.app.alarms.RecordingAlarmPolicy>(alarms, "policy")
            val delay = ReflectionHelpers.getField<org.rtkcollector.app.alarms.AlarmSettingsSnapshot>(
                service, "alarmSettingsSnapshot").positionLossDelayMillis
            ShadowSystemClock.advanceBy(Duration.ofMillis(1))
            val receivedAt = android.os.SystemClock.elapsedRealtime()
            f.enqueue(fix(19, "07.238"))
            f.awaitWorker("policy did not accept checked position") {
                ReflectionHelpers.getField<Long?>(policy, "lastValid")?.let { it >= receivedAt } == true
            }
            ShadowSystemClock.advanceBy(Duration.ofMillis(delay + 1))
            fun activePosition() = alarms.snapshot().activeEpisodes.singleOrNull {
                it.id.cause == RecordingAlarmEvidence.POSITION
            }
            f.awaitWorker("policy tick did not raise position loss") { activePosition() != null }
            val occurrence = requireNotNull(activePosition()).id
            fun acknowledge() = alarms.post(AlarmCommand.Acknowledge(
                occurrence.generation, setOf(occurrence), android.os.SystemClock.elapsedRealtime()))
            assertTrue(acknowledge())
            f.awaitWorker("position acknowledgement was not reduced") { activePosition()?.acknowledged == true }
            assertTrue(acknowledge())
            ShadowSystemClock.advanceBy(Duration.ofMillis(1))
            f.enqueue(fix(20, "07.338"))
            f.awaitWorker("fresh checked position did not clear the loss") { activePosition() == null }
            assertNull(f.connectionEpisode())
            f.stop()
            f.assertRaw()

            val diagnostics = ReflectionHelpers.getField<Lazy<RuntimeDiagnostics>>(service, "runtimeDiagnostics\$delegate").value
            assertTrue(diagnostics.flushForSnapshot())
            val store = org.rtkcollector.app.diagnostics.DiagnosticsStore(service.filesDir)
            val archive = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(service.cacheDir)
                .exportRuntimeLogs(store, store.status(true, false, DiagnosticLevel.VERBOSE))
            try {
                java.util.zip.ZipFile(archive).use { zip ->
                    val records = zip.entries().asSequence().filter {
                        it.name.startsWith("essential/") && it.name.endsWith(".jsonl")
                    }.flatMap { entry ->
                        zip.getInputStream(entry).bufferedReader().use { reader ->
                            reader.readLines().filter(String::isNotBlank).map { org.json.JSONObject(it) }
                        }.asSequence()
                    }.toList()
                    val types = listOf("alarm-position-lost", "alarm-position-acknowledged", "position-recovered")
                    val transitions = records.filter { it.optString("type") in types }
                    assertEquals(types, transitions.map { it.getString("type") })
                    assertEquals(listOf(occurrence.revision.toString()), transitions.map {
                        it.getJSONObject("attributes").getString("incidentId")
                    }.distinct())
                    assertEquals(1, transitions.map { it.getJSONObject("attributes").getString("ownerId") }.distinct().size)
                }
            } finally {
                archive.delete()
            }
        }
    }

    @Test fun checkedFixDuringStartedReceiverWaitingProducesOneFollowUpAfterCompletion() {
        Fixture(enabled = false, logsBestnav = true).use { f ->
            val service = f.service
            val effects = ReflectionHelpers.getField<Any?>(service, "alarmEffects")
            ReflectionHelpers.setField(service, "alarmEffects", null)
            try {
                f.start()
                val alarms = ReflectionHelpers.getField<RecordingAlarmController>(service, "alarmController")
                val policy = ReflectionHelpers.getField<org.rtkcollector.app.alarms.RecordingAlarmPolicy>(alarms, "policy")
                val cues = ReflectionHelpers.getField<Any>(policy, "cuePolicy")
                ShadowSystemClock.advanceBy(Duration.ofMillis(1))
                val initialReceipt = android.os.SystemClock.elapsedRealtime()
                f.enqueue(fix(19, "07.238"))
                f.awaitWorker("policy did not arm from the initial checked fix") {
                    ReflectionHelpers.getField<Long?>(policy, "lastValid")?.let { it >= initialReceipt } == true
                }
                ShadowSystemClock.advanceBy(Duration.ofMillis(1))
                val opens = f.io.successfulOpens.get()
                f.detachReceiver()
                f.await("receiver loss") { f.connectionEpisode() != null }
                val episode = requireNotNull(f.connectionEpisode())
                assertTrue(alarms.post(AlarmCommand.Acknowledge(episode.generation, setOf(episode),
                    android.os.SystemClock.elapsedRealtime())))
                f.await("receiver acknowledgement") {
                    alarms.snapshot().activeEpisodes.any { it.id == episode && it.acknowledged }
                }
                f.await("replacement receiver initialization") {
                    f.io.successfulOpens.get() > opens &&
                        ReflectionHelpers.getField<Any?>(service, "provisionalRead")?.let {
                            ReflectionHelpers.getField<Long?>(it, "configuredAt") != null
                        } == true
                }
                ShadowSystemClock.advanceBy(Duration.ofMillis(1))
                f.enqueue(bestnavAtGps(2300, tow(20), "07.138", 160, hasFix = false))
                f.await("verified receiver waiting cue") {
                    f.connectionEpisode() == null && f.state.rawRecordingActive && alarms.snapshot().cues.any {
                        it.id.episode == episode && it.id.receiverWaiting && service.ownsAlarmCue(it)
                    }
                }
                val receiver = f.readOrigin()
                val generation = ReflectionHelpers.getField<Long>(service, "alarmGeneration")
                assertEquals(episode.generation, generation)
                val waiting = alarms.snapshot().cues.single { it.id.episode == episode && it.id.receiverWaiting }
                ReflectionHelpers.setField(service, "alarmPlaybackForeground", true)
                val ticket = AlarmCueAttempt(waiting.id, waiting.dueAt, 101L)
                assertTrue(service.beginAlarmCue(ticket))
                service.alarmCueStarted(ticket, android.os.SystemClock.elapsedRealtime())
                f.awaitWorker("policy did not reduce the claimed waiting cue's playback start") {
                    ReflectionHelpers.getField<Any?>(cues, "receiverWait")?.let {
                        ReflectionHelpers.getField<AlarmCueAttempt?>(it, "started") == ticket
                    } == true
                }

                ShadowSystemClock.advanceBy(Duration.ofMillis(5_001))
                f.awaitWorker("position loss did not reach the grace boundary") {
                    alarms.snapshot().activeEpisodes.any { it.id.cause == RecordingAlarmEvidence.POSITION }
                }
                val lost = alarms.snapshot()
                assertTrue(lost.cues.any { it.id == waiting.id })
                assertTrue(lost.cues.any { it.id.episode.cause == RecordingAlarmEvidence.POSITION && it.id.phase == CuePhase.FIRST_SOUND })
                assertFalse(lost.cues.any { it.id.episode.cause == RecordingAlarmEvidence.POSITION && it.id.phase == CuePhase.WARNING })

                ShadowSystemClock.advanceBy(Duration.ofMillis(1))
                f.enqueue(fix(21, "07.338"))
                f.awaitWorker("fresh checked position did not clear the position incident") {
                    alarms.snapshot().activeEpisodes.none { it.id.cause == RecordingAlarmEvidence.POSITION }
                }
                val beforeFinish = alarms.snapshot()
                assertSame(receiver, f.readOrigin())
                assertTrue(service.ownsAlarmAttempt(ticket))
                assertTrue(beforeFinish.cues.any { it.id == waiting.id })
                assertFalse(beforeFinish.cues.any { it.id.episode.cause == RecordingAlarmEvidence.POSITION && it.id.phase == CuePhase.RECOVERY })
                service.endAlarmCue(ticket, played = true, repeatOnFailure = false)
                f.awaitWorker("position follow-up was not published") {
                    alarms.snapshot().cues.any { it.id.episode.cause == RecordingAlarmEvidence.POSITION && it.id.phase == CuePhase.RECOVERY }
                }
                val followUp = alarms.snapshot().cues.single {
                    it.id.episode.cause == RecordingAlarmEvidence.POSITION && it.id.phase == CuePhase.RECOVERY
                }
                assertEquals("Position acquired again.",
                    (followUp.material as org.rtkcollector.app.alarms.AlarmCueMaterial.Phrase).text)
                service.endAlarmCue(ticket, played = true, repeatOnFailure = false)
                ShadowSystemClock.advanceBy(Duration.ofMillis(1))
                val barrier = org.rtkcollector.app.alarms.AlarmCauseKey(
                    org.rtkcollector.app.alarms.AlarmCategory.RTKLIB_FAILED, "test", "late-callback-barrier")
                assertTrue(alarms.post(AlarmCommand.CauseRaised(generation, barrier, "test barrier",
                    android.os.SystemClock.elapsedRealtime())))
                f.awaitWorker("late completion barrier was not reduced") {
                    alarms.snapshot().activeEpisodes.any { it.id.cause == barrier }
                }
                assertEquals(listOf(followUp), alarms.snapshot().cues.filter {
                    it.id.episode.cause == RecordingAlarmEvidence.POSITION && it.id.phase == CuePhase.RECOVERY
                })
            } finally {
                ReflectionHelpers.setField(service, "alarmEffects", effects)
            }
        }
    }

    @Test fun firstVerifiedStartupFrameIsJournaledAgainstTheInterveningCommunicationIncident() {
        Fixture(enabled = false, logsBestnav = true).use { f ->
            val service = f.service
            f.beginStart()
            f.await("initial stream proof has not yet been supplied") {
                f.state.lastError == "Receiver profile applied; waiting for a fresh receiver stream."
            }
            val owner = ReflectionHelpers.getField<RecoveryEvidenceOwner>(service, "recoveryEvidence")
            val before = requireNotNull(owner.current()).number
            val fault = org.rtkcollector.app.alarms.ReceiverFault.UNDECODABLE
            ReflectionHelpers.getField<AtomicBoolean>(service, "alarmReceiverLost").set(true)
            RecordingForegroundService::class.java.getDeclaredMethod(
                "raiseReceiverLossAlarm", String::class.java, Boolean::class.javaPrimitiveType, fault.javaClass,
            ).apply { isAccessible = true }.invoke(service, "Checked invalid receiver stream.", false, fault)
            val incident = requireNotNull(owner.current())
            assertNotEquals(before, incident.number)
            f.armProof()
            f.awaitStarted()
            val directory = java.io.File(requireNotNull(f.state.sessionPath))
            f.stop()
            f.assertRaw()
            val journal = directory.resolve("events.jsonl").readLines().map { org.json.JSONObject(it) }
            val verified = journal.single { it.optString("type") == "recovery-first-valid-stream" }
            assertEquals(incident.number.toString(), verified.getString("incidentId"))
            assertTrue(verified.getLong("elapsedRealtimeMillis") >= incident.startedAt)
        }
    }

    @Test fun debugRecoveryStagesStayOutOfTheSessionJournalWithoutDroppingEssentialEvidence() =
        verifyReceiverRecoveryJournal(DiagnosticLevel.DEBUG)

    private fun verifyReceiverRecoveryJournal(level: DiagnosticLevel) =
        Fixture(enabled = false, logsBestnav = true).use { f ->
            val service = f.service
            DiagnosticsSettings(service).level = level
            val effects = ReflectionHelpers.getField<Any?>(service, "alarmEffects")
            val settings = ReflectionHelpers.getField<Lazy<DiagnosticsSettings>>(service, "diagnosticsSettings\$delegate").value
            val preferences = ReflectionHelpers.getField<android.content.SharedPreferences>(settings, "preferences")
            val producerReads = java.util.concurrent.ConcurrentLinkedQueue<String>()
            val observedPreferences = object : android.content.SharedPreferences by preferences {
                override fun getString(key: String?, defValue: String?): String? {
                    if (key == "level") producerReads.add(Thread.currentThread().name)
                    return preferences.getString(key, defValue)
                }

                override fun getBoolean(key: String?, defValue: Boolean): Boolean {
                    if (key == "runtimeLoggingEnabled" || key == "performanceMonitoringEnabled") {
                        producerReads.add(Thread.currentThread().name)
                    }
                    return preferences.getBoolean(key, defValue)
                }
            }
            ReflectionHelpers.setField(service, "alarmEffects", null)
            try {
                f.beginStart()
                f.feedUntil(fix(19, "07.038"), "initial startup publication") {
                    f.state.lifecycle == RecordingLifecycleState.RECORDING
                }
                ReflectionHelpers.setField(settings, "preferences", observedPreferences)
                val directory = java.io.File(requireNotNull(f.state.sessionPath))
                val alarms = ReflectionHelpers.getField<RecordingAlarmController>(service, "alarmController")
                val ownership = ReflectionHelpers.getField<RecoveryEvidenceOwner>(service, "recoveryEvidence")
                val incidents = mutableListOf<Long>()
                val expectedPlayback = listOf(101L, 102L)
                for (i in 0..1) {
                    val opens = f.io.successfulOpens.get()
                    val txSize = f.io.serialTx.size()
                    f.detachReceiver()
                    f.await("connection loss ${i + 1}") { f.connectionEpisode() != null }
                    val episode = requireNotNull(f.connectionEpisode())
                    val attempt = requireNotNull(ownership.current())
                    incidents.add(attempt.number)
                    assertTrue(alarms.post(AlarmCommand.Acknowledge(episode.generation, setOf(episode),
                        android.os.SystemClock.elapsedRealtime())))
                    f.await("connection acknowledgement ${i + 1}") {
                        alarms.snapshot().activeEpisodes.any { it.id == episode && it.acknowledged }
                    }
                    f.await("replacement initialization ${i + 1}") {
                        f.io.successfulOpens.get() > opens && f.io.serialTx.size() > txSize
                    }
                    val input = bestnavAtGps(2300, tow(20 + i), "07.138", 160, hasFix = i == 0)
                    f.feedUntil(input, "verified replacement ${i + 1}") {
                        f.connectionEpisode() == null && f.state.rawRecordingActive
                    }
                    f.await("connection recovery cue ${i + 1}") {
                        alarms.snapshot().cues.any { it.id.episode == episode && it.id.phase == CuePhase.RECOVERY &&
                            service.ownsAlarmCue(it) }
                    }
                    val cue = alarms.snapshot().cues.single { it.id.episode == episode && it.id.phase == CuePhase.RECOVERY }
                    assertEquals(i == 1, cue.id.receiverWaiting)
                    ReflectionHelpers.setField(service, "alarmPlaybackForeground", true)
                    val ticket = AlarmCueAttempt(cue.id, cue.dueAt, expectedPlayback[i])
                    assertTrue(service.beginAlarmCue(ticket))
                    if (i == 0) {
                        service.alarmCueStarted(ticket, android.os.SystemClock.elapsedRealtime())
                        service.endAlarmCue(ticket, played = true, repeatOnFailure = false)
                        f.await("first playback completed") { alarms.snapshot().cues.none { it.id == cue.id } }
                    } else {
                        service.onStartCommand(f.helpers.confirmedStopForTest(service), 0, 9)
                        f.helpers.awaitStop(service)
                        service.alarmCueStarted(ticket, android.os.SystemClock.elapsedRealtime())
                        service.endAlarmCue(ticket, played = true, repeatOnFailure = false)
                    }
                }
                assertEquals(2, incidents.toSet().size)
                f.assertRaw(directory.resolve("receiver-rx.raw"))
                assertTrue("Recording and recovery read logging preferences: $producerReads", producerReads.isEmpty())
                assertTrue(ReflectionHelpers.getField<Lazy<RuntimeDiagnostics>>(service, "runtimeDiagnostics\$delegate")
                    .value.flushForSnapshot())
                val session = directory.resolve("events.jsonl").readLines().map { org.json.JSONObject(it) }
                val essential = service.filesDir.resolve("diagnostics/essential").listFiles().orEmpty()
                    .filter { it.isFile }.flatMap { file -> file.readLines().map { org.json.JSONObject(it) } }
                val optional = service.filesDir.resolve("diagnostics/runtime").listFiles().orEmpty()
                    .filter { it.isFile }.flatMap { file -> file.readLines().map { org.json.JSONObject(it) } }
                fun org.json.JSONObject.isProvisionalDetail() = optString("type").startsWith("recovery-provisional-")
                assertFalse(session.any { it.isProvisionalDetail() })
                assertFalse(essential.any { it.isProvisionalDetail() })
                for ((i, incident) in incidents.withIndex()) {
                    val sessionEvents = session.filter { it.optString("incidentId") == incident.toString() }
                    fun recorded(stage: RecoveryStage) = sessionEvents.single {
                        it.getString("type") == "recovery-" + stage.name.lowercase(java.util.Locale.ROOT).replace('_', '-')
                    }.getLong("elapsedRealtimeMillis")
                    assertTrue(recorded(RecoveryStage.DISCONNECTED) <= recorded(RecoveryStage.ACCESS_GRANTED))
                    assertTrue(recorded(RecoveryStage.COMMANDS_COMPLETE) <= recorded(RecoveryStage.FIRST_VALID_STREAM))
                    assertTrue(recorded(RecoveryStage.FIRST_RX) <= recorded(RecoveryStage.FIRST_VALID_STREAM))
                    assertTrue(recorded(RecoveryStage.ALARM_RAISED) <= recorded(RecoveryStage.ALARM_ACKNOWLEDGED))
                    assertTrue(recorded(RecoveryStage.FIRST_VALID_STREAM) <= recorded(RecoveryStage.ALARM_CLEARED))
                    if (i == 1) assertTrue(recorded(RecoveryStage.ALARM_CLEARED) <= recorded(RecoveryStage.STOP_CONFIRMED))
                    val playback = essential.filter {
                        it.optJSONObject("attributes")?.optString("playbackAttempt") == expectedPlayback[i].toString()
                    }
                    assertTrue(playback.all { it.getJSONObject("attributes").getString("incidentId") == incident.toString() })
                    assertEquals(if (i == 0) listOf("recovery-player-claimed", "recovery-player-started", "recovery-player-finished")
                        else listOf("recovery-player-claimed", "recovery-player-cancelled"), playback.map { it.getString("type") })
                    val fixes = sessionEvents.count { it.optString("type") == "recovery-first-selected-fix" }
                    assertEquals(if (i == 0) 1 else 0, fixes)
                    val stages = optional.filter {
                        it.isProvisionalDetail() &&
                            it.optJSONObject("attributes")?.optString("incidentId") == incident.toString()
                    }
                    if (level == DiagnosticLevel.DEBUG) {
                        assertEquals(listOf("recovery-provisional-initializing", "recovery-provisional-awaiting-stream"),
                            stages.map { it.getString("type") })
                        assertTrue(stages.first().getLong("elapsedRealtimeMillis") <= stages.last().getLong("elapsedRealtimeMillis"))
                        assertTrue(stages.all { it.getString("severity") == "DEBUG" })
                    } else assertTrue(stages.isEmpty())
                }
            } finally {
                ReflectionHelpers.setField(settings, "preferences", preferences)
                ReflectionHelpers.setField(service, "alarmEffects", effects)
            }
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
            f.armProof()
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
        val straddlingNav = fix(21, "07.238")
        val straddlingRtcm = rtcmFrame()
        f.send(fix(20, "07.138") + straddlingRtcm.copyOfRange(0, 4))
        val stamp = f.mockStamp()
        f.await("recovery frame consumed") { f.state.rawRecordingActive && stamp.stamp() > 0L }
        assertEquals("proof read must not be restamped", published, f.gps.published.size)
        f.send(straddlingRtcm.copyOfRange(4, straddlingRtcm.size))
        f.await("RTCM straddling mock boundary extracted") { f.service.rtcmFrameCount() == 1L }

        // Establish a second soft stall on this same transport for a navigation boundary.
        sidecarRecoveryNav(f, straddlingNav, published)
        assertSame(transport, f.runtime)
        assertEquals(1, f.io.successfulOpens.get())
        f.stop()
        f.assertRaw()
        assertArrayEquals(straddlingRtcm, f.artifactBytes("rtcm-extracted.rtcm3"))
        assertTrue(f.artifact("receiver-solution.nmea").contains("123521"))
    }

    private fun sidecarRecoveryNav(f: Fixture, straddling: ByteArray, published: Int) {
        val identity = ReflectionHelpers.getField<UsbReconnectIdentity>(f.service, "usbIdentity")
        val lease = requireNotNull(identity.current())
        val now = android.os.SystemClock.elapsedRealtime()
        identity.finishAttempt(lease, now + 30_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        f.await("second soft stall") { f.mockStamp().readTag() < 0 }
        f.send(fix(20, "07.138") + straddling.copyOfRange(0, 12))
        f.await("proof and following prefix consumed") { f.mockStamp().stamp() > 0L }
        f.send(straddling.copyOfRange(12, straddling.size))
        f.await("navigation straddling mock boundary reached primary consumers") { f.hasCandidate("07.238") }
        f.elapse(1500)
        assertEquals("straddling navigation must not reach Android", published, f.gps.published.size)
        ShadowSystemClock.advanceBy(Duration.ofMillis(5001))
        f.send(straddling)
        f.elapse(1500)
        assertEquals("replaying an unreceipted frame must not reach Android", published, f.gps.published.size)
        f.sendFixAndAwait(22, "07.338", "first whole navigation after proof")
    }

    @Test fun navigationStartedBeforeProofCannotPromoteOrPublishWithMockOnOrOff() {
        for (enabled in listOf(false, true)) Fixture(enabled = enabled, usbPhase = BESTNAV_OUTPUT, logsBestnav = true).use { f ->
            val nav = fix(19, "07.038")
            f.beginStart()
            assertTrue(f.io.entered.await(5, TimeUnit.SECONDS))
            f.enqueue(nav.copyOfRange(0, 25))
            f.await("prefix admitted") { f.state.receiverRxBytes == 25L }
            f.io.release.countDown()
            f.await("stream boundary armed") { f.state.lastError.orEmpty().contains("fresh receiver stream") }
            f.sendAdmitted(nav.copyOfRange(25, nav.size))
            assertEquals(RecordingLifecycleState.STARTING, f.state.lifecycle)
            assertFalse(f.hasCandidate("07.038"))
            assertTrue(f.gps.published.isEmpty())
            f.armProof()
            f.awaitStarted()
            f.send(nav)
            f.await("whole live navigation reaches primary output") { f.hasCandidate("07.038") }
            if (enabled) f.sendFixAndAwait(20, "07.138", "whole navigation after promotion")
            f.stop()
            f.assertRaw()
            assertTrue(f.artifact("receiver-solution.nmea").contains("123519"))
        }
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

    @Test fun blockedTxAuditCannotHoldRawOrReplacementInitialization() = Fixture(enabled = false, baudTransition = true).use { f ->
        f.start()
        val original = requireNotNull(f.runtime)
        val recorder = ReflectionHelpers.getField<RawRecorder>(original, "recorder")
        val audit = Barrier()
        val command = "CONFIG COM2 230400"
        ReflectionHelpers.setField(original, "recorder", object : RawRecorder by recorder {
            override fun appendTransmittedBytes(bytes: ByteArray) {
                audit.block()
                recorder.appendTransmittedBytes(bytes)
            }
        })
        try {
            f.service.onStartCommand(Intent(RecordingForegroundService.ACTION_WRITE_PERSISTENT_RECEIVER_CONFIG)
                .putStringArrayListExtra(RecordingForegroundService.EXTRA_PERSISTENT_COMMANDS, arrayListOf(command)), 0, 15)
            f.awaitWorker("old TX audit is blocked") { audit.entered.count == 0L }
            val before = f.enqueue(fix(19, "07.038"))
            f.await("raw original connection advanced with TX audit blocked") { f.state.receiverRxBytes == before }
            val device = f.service.getSystemService(UsbManager::class.java).deviceList.values.single()
            f.service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            f.armProof()
            f.await("replacement reconfigured itself without the old audit") { f.runtime !== original }
            val after = f.enqueue(fix(20, "07.138"))
            f.await("new connection raw advances before old TX audit returns") { f.state.receiverRxBytes == after }
            assertTrue(f.reconnectedTx().contains("CONFIG COM1 921600"))
            assertFalse(f.reconnectedTx().contains(command))
            audit.release.countDown()
            f.stop()
            f.assertRaw()
            assertTrue(f.artifact("tx-to-receiver.raw").contains(command))
        } finally { audit.release.countDown() }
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
            f.await("independent health observer sees noise while advisory is blocked") {
                ReflectionHelpers.getField<Long>(health, "receiverBytesSinceLastProtocolFrame") > 0
            }
            val stalled = health.checkReceiverProtocol(oldThrough + 16_000, true, "um980").single()
            protocolLost.set(true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8))
            val device = f.service.getSystemService(UsbManager::class.java).deviceList.values.single()
            f.service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            f.await("physical replacement awaits proof while advisory still held") {
                f.io.successfulOpens.get() == 2 && f.io.streamReady?.invoke() == true
            }
            assertSame(prior, f.runtime)
            val reopenedAt = ReflectionHelpers.getField<Long>(health, "lastReceiverProtocolFrameAtMillis")
            assertTrue(reopenedAt > oldThrough)
            pause.release.countDown()
            f.await("pre-reopen frames and gap finished advisory processing") {
                fanout.processedThroughMillis >= oldThrough
            }
            assertFalse("retired frames must not become current again", f.hasCandidate("07.138"))
            assertTrue("old valid frame must not recover protocol", protocolLost.get() && health.isCurrent(stalled))
            assertEquals("old frames and gap must not reset the clock", reopenedAt,
                ReflectionHelpers.getField<Long>(health, "lastReceiverProtocolFrameAtMillis"))
            assertEquals("old noise must not count against the replacement", 0L,
                ReflectionHelpers.getField<Long>(health, "receiverBytesSinceLastProtocolFrame"))
            f.sendAdmitted(noise)
            assertEquals("old input must not force another reopen", 2, f.io.successfulOpens.get())

            // The transport can supply protocol proof even if mock admission currently yields no stamp.
            ReflectionHelpers.getField<RecordingMockSession>(f.service, "mockSession").disconnect()
            f.armProof()
            f.await("fresh unstamped frame recovered protocol") {
                f.runtime !== prior && !protocolLost.get() && !health.isCurrent(stalled)
            }
            assertEquals(0L, f.mockStamp().readTag())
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
            // Seed an already confirmed protocol failure. A stale byte alone
            // must not become a protocol failure on a later idle watchdog tick.
            health.observeConfirmedReceiverProtocolBytes(1, clock - 15_000, true, "um980")
            health.observeConfirmedReceiverProtocolBytes(1, clock - 7_500, true, "um980")
            health.observeConfirmedReceiverProtocolBytes(1, clock, true, "um980")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16))
            f.awaitWorker("joint stall recorded") {
                health.isCurrent(org.rtkcollector.core.capture.RecordingHealthEvent.ReceiverRxStalled(0)) &&
                    health.isCurrent(org.rtkcollector.core.capture.RecordingHealthEvent.ReceiverProtocolStalled("um980", 0, 3))
            }
        } finally {
            f.io.beforeRead = null
            gate.release.countDown()
        }
        f.await("joint stall reopened the receiver") { f.io.successfulOpens.get() == 2 }
        assertTrue(health.isCurrent(org.rtkcollector.core.capture.RecordingHealthEvent.ReceiverRxStalled(0)))
        assertTrue(health.isCurrent(org.rtkcollector.core.capture.RecordingHealthEvent.ReceiverProtocolStalled("um980", 0, 3)))
        f.armProof()
        f.await("joint stall verified the replacement") { f.runtime !== prior }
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
        for (policy in listOf(
            SolutionSourcePolicy.RTKLIB_ONLY,
            SolutionSourcePolicy.AUTO_BEST,
            SolutionSourcePolicy.RTKLIB_PREFERRED,
        )) {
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
                    f.armProof()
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
                    assertEquals(listOf(1_000L, 4_000L).map { MockRoverEpochsTest.gpst(2300, it) - 18_000 },
                        f.gps.publishedTimes.drop(publishedBefore))
                    assertEquals(0, f.gps.incompleteCalls)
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

    @Test fun retiringCorrectionSolverWithdrawsQueuedMockFixWithoutRetiringUsb() {
        Fixture(playback = Playback(), policy = SolutionSourcePolicy.RTKLIB_PREFERRED).use { f ->
            val gate = Barrier()
            f.gps.publishGate = gate
            val nativeScope = Class.forName(RecordingForegroundService::class.java.name + "\$CorrectionSolver")
                .declaredConstructors.single().apply { isAccessible = true }
            val initialPublishes = f.gps.published.size
            try {
                f.start()
                // Attach and publish a transient correction owner without changing the fixture's file plan.
                val recorder = ReflectionHelpers.getField<RecordingForegroundService.SessionRawRecorder>(
                    f.service, "activeRecorder")
                val ingress = IndexedCorrectionIngress(recorder.admission, false, {}, {})
                ReflectionHelpers.setField(recorder, "correctionIngress", ingress)
                val generation = ingress.begin("test-correction-source")
                ReflectionHelpers.setField(f.service, "correctionSolver",
                    nativeScope.newInstance(generation, f.worker, {}, { _: MockRoverEpochs.Receipt -> }))
                ReflectionHelpers.setField(f.service, "correctionSolverStart", { _: Long -> false })
                ingress.decide(generation, SegmentDecision.Admit(emptyList(), 0))
                ingress.primeRover(generation) { _, _ -> error("No rover data queued before the test starts") }
                val session = ReflectionHelpers.getField<Any>(f.service, "mockSession")
                val feed = ReflectionHelpers.getField<MockFixFeed>(session, "feed")
                val usbGeneration = feed.generation()
                val runtime = f.runtime
                f.sendRover(1)
                f.await("first mock write is in flight") { gate.entered.count == 0L }
                f.sendRover(2)
                f.await("second old-base fix is eligible but GPS is still blocked") {
                    feed.select(android.os.SystemClock.elapsedRealtime())?.latDeg == 52.0
                }
                ingress.end(generation)
                ReflectionHelpers.callInstanceMethod<Unit>(f.service, "retireCorrectionGeneration",
                    ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType!!, generation))
                assertNull(feed.select(android.os.SystemClock.elapsedRealtime()))
                assertEquals(usbGeneration, feed.generation())
                assertSame(runtime, f.runtime)
                assertEquals("n/a", f.state.rtklibFixClass)
                gate.release.countDown()
                f.sendRover(3)
                f.await("in-flight mock write returned") { f.gps.published.size == initialPublishes + 1 }
                assertEquals(51.0, f.gps.published.last().first, 0.00001)
                f.stop()
                f.assertRaw()
            } finally {
                gate.release.countDown()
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
        @Volatile var withAccuracy = true
        val generations = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val gapChunks = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
        val receivedBytes = AtomicLong()

        override fun create() = this
        override fun start(config: RtklibConfig): RtklibStartResult {
            assertEquals(RtklibRoverInputFormat.UBX_RXM_RAWX_SFRBX, config.routePlan.roverInput.format)
            return RtklibStartResult.started()
        }
        override fun stop() = Unit
        override fun snapshot() = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING, latestSolution = latest)
        override fun feed(chunk: RtklibInputChunk): RtklibNativeOutputBatch {
            assertEquals(RtklibInputStreamKind.ROVER, chunk.streamKind)
            if (chunk.mockGapBefore) gapChunks += chunk.bytes
            receivedBytes.addAndGet(chunk.bytes.size.toLong())
            val frame = parser.accept(chunk.bytes).singleOrNull { it.kind == "ubx" }
                ?: return RtklibNativeOutputBatch(solution = latest)
            val data = ByteBuffer.wrap(frame.bytes).order(ByteOrder.LITTLE_ENDIAN)
            val tow = (data.getDouble(6) * 1_000).toLong()
            val epoch = MockRoverEpochsTest.gpst(data.getShort(14).toInt(), tow)
            val generation = requireNotNull(chunk.mockGeneration)
            if (!retainOldSolution) {
                latest = RtklibSolutionSnapshot(RtklibFixClass.RTK_FIXED, epoch, 50.0 + tow / 1_000, 14.0, 300.0,
                    horizontalAccuracyM = if (withAccuracy) 0.15 else null,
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
        ublox: Boolean = playback != null,
        failMockObserver: Boolean = false,
        baudTransition: Boolean = false,
        private val logsBestnav: Boolean = false,
    ) : java.io.Closeable {
        val io = RecordingAlarmServiceTest.StartupIo(usbPhase).also {
            RecordingAlarmServiceTest.startupIo = it
            it.answerBaudProbes = baudTransition
        }
        val helpers = RecordingAlarmServiceTest()
        private val owner = run {
            // Robolectric can reuse a sandbox with a new Application between methods.
            if (resetProcess) ReflectionHelpers.setStaticField(ProcessMockGps::class.java, "owner", null)
            Robolectric.buildService(RecordingForegroundService::class.java).apply {
                if (failMockObserver) get().scheduleMockObserver = { throw OutOfMemoryError("optional thread only") }
            }.create()
        }
        val service: RecordingForegroundService = owner.get()
        val gps = org.robolectric.shadow.api.Shadow.extract<StrictGps>(
            service.applicationContext.getSystemService(LocationManager::class.java),
        )
        private val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot: RunningSetupSnapshot = base.copy(sessionId = UUID.randomUUID().toString(),
            recordingOutputProfile = base.recordingOutputProfile.copy(enableMockLocation = enabled, mockLocationRateHz = 1),
            config = base.config.copy(recording = base.config.recording.copy(enableMockLocation = enabled, mockLocationRateHz = 1),
                initCommands = emptyList(),
                baudSwitchCommands = if (baudTransition) listOf("CONFIG COM1 921600") else emptyList(),
                modeCommands = if (logsBestnav) listOf(BESTNAV_OUTPUT) else emptyList(),
                shutdownCommands = emptyList(),
                commandReceiverFamily = if (ublox) "ublox" else base.config.commandReceiverFamily,
                solutionPolicy = base.config.solutionPolicy.copy(mockPolicy = policy, screenPolicy = SolutionSourcePolicy.DEVICE_INTERNAL_ONLY),
                rtklib = if (playback == null) base.config.rtklib else base.config.rtklib.copy(
                    enabled = true, routePlan = "input_ubx", validationErrors = emptyList(),
                    outputPos = true, outputNmea = true, frequencyCount = 1,
                ),
                profileBaud = 230400, serialBaud = if (baudTransition) 921600 else 230400))
        val state get() = ReflectionHelpers.getField<RecordingServiceState>(service, "state")
        val status get() = ReflectionHelpers.getField<ScopedMockGpsStatus>(service, "cachedMockStatus")
        val runtime get() = ReflectionHelpers.getField<org.rtkcollector.core.capture.CaptureRuntime?>(service, "runtime")
        val recorder get() =
            ReflectionHelpers.getField<RecordingForegroundService.SessionRawRecorder?>(service, "activeRecorder")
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
        fun deviceCandidateWallMillis(): Long =
            ReflectionHelpers.getField<Map<String, org.rtkcollector.core.solution.SolutionCandidate>>(
                service, "solutionCandidates",
            ).values.singleOrNull()?.updatedAtMillis ?: 0L
        val worker get() = ReflectionHelpers.getField<RtklibWorker>(service, "rtklibWorker")
        val dashboardIntents get() = shadowOf(service.application).broadcastIntents.toTypedArray()
            .filterIsInstance<Intent>().filter { it.action == RecordingForegroundService.ACTION_STATE }
        private val expected = java.io.ByteArrayOutputStream()
        private val streamProofReceipt = java.util.concurrent.atomic.AtomicReference<String?>()
        private lateinit var raw: java.io.File

        init {
            io.onProbeReply = expected::write
            io.onStreamProof = { frame ->
                streamProofReceipt.set(
                    "elapsedMs=${android.os.SystemClock.elapsedRealtime()}, usbOpens=${io.successfulOpens.get()}"
                )
                expected.write(frame)
            }
            RecordingAlarmServiceTest.setMockAppOp(service, allowed)
            if (playback != null) ReflectionHelpers.setField(service, "rtklibBackendFactory", { playback })
        }

        fun queryDashboard(): Intent {
            service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 16)
            return dashboardIntents.last()
        }

        fun sendRover(second: Int) = send(MockRoverEpochsTest.rawx(2300, second.toDouble()))
        fun artifact(name: String) = java.io.File(raw.parentFile, name).readText()
        fun artifactBytes(name: String) = java.io.File(raw.parentFile, name).readBytes()
        fun reconnectedTx(): String = raw.parentFile?.listFiles()?.filter {
            it.name.startsWith("tx-to-receiver-generation-") && it.name.endsWith(".raw")
        }.orEmpty().joinToString("") { it.readText() }

        fun elapse(millis: Long) {
            repeat((millis / 50).toInt()) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
                Thread.sleep(15)
            }
        }

        fun await(label: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!condition() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
                Thread.sleep(10)
            }
            assertTrue("$label; GPS adds=${gps.addCalls}, rejectedDuplicates=${gps.rejectedDuplicates}, " +
                "registered=${gps.registered}, published=${gps.published}, USB opens=${io.successfulOpens.get()}, " +
                "incompleteCalls=${gps.incompleteCalls}, mock=${status.status}, " +
                "recording=${state.lifecycle}, raw=${state.receiverRxBytes}, error=${state.lastError}", condition())
        }

        fun awaitWorker(label: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!condition() && System.nanoTime() < deadline) Thread.sleep(10)
            assertTrue("$label; raw=${state.receiverRxBytes}, error=${state.lastError}", condition())
        }

        fun beginStart() {
            helpers.startWithUsb(service, snapshot)
        }

        fun detachReceiver() {
            val device = service.getSystemService(UsbManager::class.java).deviceList.values.single()
            service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun connectionEpisode() = ReflectionHelpers.getField<RecordingAlarmController>(service, "alarmController")
            .snapshot().activeEpisodes.singleOrNull { it.id.cause == RecordingAlarmEvidence.CONNECTION }?.id

        fun start() {
            armProof()
            beginStart()
            awaitStarted()
        }

        fun armProof() {
            val frame = if (logsBestnav) bestnavAtGps(2300, tow(18), "07.038", 160, hasFix = false)
                else helpers.noFixStreamProof
            helpers.armStreamProof(service, io, frame)
        }

        fun awaitStarted() {
            try {
                await("capture worker ready") {
                    state.lifecycle != RecordingLifecycleState.STARTING
                }
                assertEquals(state.lastError, RecordingLifecycleState.RECORDING, state.lifecycle)
                raw = java.io.File(requireNotNull(state.sessionPath), "receiver-rx.raw")
            } catch (failure: AssertionError) {
                val probe = try {
                    startupFailureSnapshot()
                } catch (probeFailure: Throwable) {
                    "snapshotProbeFailed=${probeFailure.javaClass.simpleName}"
                }
                failure.addSuppressed(AssertionError("Fixture startup probe: $probe"))
                throw failure
            }
        }

        private fun startupFailureSnapshot(): String {
            fun scalarFields(target: Any?, names: List<String>): String = names.mapNotNull { name ->
                val value = target?.let { runCatching { ReflectionHelpers.getField<Any?>(it, name) }.getOrNull() }
                when (value) {
                    is Number -> "$name=$value"
                    is Boolean -> "$name=$value"
                    is Enum<*> -> "$name=${value.name}"
                    else -> null
                }
            }.joinToString(",").ifEmpty { "unavailable" }

            val receiverResult = runCatching {
                ReflectionHelpers.getField<Any?>(service, "receiverRead")
            }
            val receiver = receiverResult.getOrNull()
            val provisionalResult = runCatching {
                ReflectionHelpers.getField<Any?>(service, "provisionalRead")
            }
            val provisional = provisionalResult.getOrNull()
            val read = receiver ?: provisional
            val verification = read?.let {
                runCatching { ReflectionHelpers.getField<ReceiverHandleVerification>(it, "verification") }.getOrNull()
            }
            val progress = runCatching { verification?.progress() }.getOrNull()
            val progressSummary = scalarFields(progress, listOf(
                "receivedMs", "validMs", "end", "validEnd", "gap", "checkedProtocolEnd",
            ))
            val observedEnd = runCatching { recorder?.admission?.observedEnd() }.getOrNull()
            val receiverRxBytes = runCatching { recorder?.receiverRxBytes }.getOrNull()
            return "elapsedMs=${android.os.SystemClock.elapsedRealtime()}, " +
                "proofReceipt=${streamProofReceipt.get() ?: "none"}, usbOpens=${io.successfulOpens.get()}, " +
                "lifecycle=${runCatching { state.lifecycle.name }.getOrDefault("unavailable")}, " +
                "provisionalReadPresent=${provisionalResult.getOrNull()?.let { true } ?: if (provisionalResult.isSuccess) false else "unavailable"}, " +
                "receiverReadPresent=${receiverResult.getOrNull()?.let { true } ?: if (receiverResult.isSuccess) false else "unavailable"}, " +
                "physical=${scalarFields(read, listOf("physicalGeneration", "configuredAt"))}, " +
                "verificationAvailable=${verification != null}, progressAvailable=${progress != null}, verification={$progressSummary}, " +
                "firstRx=${verification?.firstRx?.receivedMs}, framingInconclusive=${verification?.cannotEstablishBoundary()}, " +
                "pendingStreamProof=${io.pendingStreamProof.get() != null}, observedEnd=$observedEnd, " +
                "receiverRxBytes=$receiverRxBytes, mockPhase=${runCatching { status.phase.name }.getOrDefault("unavailable")}"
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

        fun sendAdmitted(input: ByteArray) {
            val total = enqueue(input)
            await("receiver bytes admitted by the original session") { recorder?.admission?.observedEnd() == total }
        }

        fun feedUntil(frame: ByteArray, label: String, condition: () -> Boolean) {
            repeat(20) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                sendAdmitted(frame)
                Thread.sleep(25)
                if (condition()) return
            }
            await(label, condition)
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

        fun assertRaw(file: java.io.File = raw) = assertArrayEquals(expected.toByteArray(), file.readBytes())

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
        private const val BESTNAV_OUTPUT = "BESTNAVB COM1 1"

        private fun latitude(minutes: String) = 48.0 + minutes.toDouble() / 60.0
        private fun tow(second: Int) = ((12 * 60 + 35) * 60 + second + 18) * 1000
        private fun utc(second: Int) = MockRoverEpochsTest.gpst(2300, tow(second).toLong()) - 18_000

        private fun fix(second: Int, latitudeMinutes: String, timeStatus: Int = 160): ByteArray =
            bestnavAtGps(2300, tow(second), latitudeMinutes, timeStatus)

        internal fun bestnavAtUtc(utcMillis: Long, hasFix: Boolean = true): ByteArray {
            val gpsElapsed = utcMillis - 315_964_800_000L + 18_000L
            return bestnavAtGps((gpsElapsed / 604_800_000L).toInt(),
                (gpsElapsed % 604_800_000L).toInt(), "07.038", 160, hasFix)
        }

        private fun bestnavAtGps(
            week: Int, towMillis: Int, latitudeMinutes: String, timeStatus: Int, hasFix: Boolean = true,
        ): ByteArray {
            val bytes = ByteArray(24 + 120 + 4)
            val frame = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            bytes[0] = 0xaa.toByte()
            bytes[1] = 0x44
            bytes[2] = 0xb5.toByte()
            frame.putShort(4, 2118)
            frame.putShort(6, 120)
            bytes[9] = timeStatus.toByte()
            frame.putShort(10, week.toShort())
            frame.putInt(12, towMillis)
            bytes[21] = 18
            frame.putInt(24, if (hasFix) 0 else 1)
            frame.putInt(28, if (hasFix) 16 else 0)
            frame.putDouble(32, latitude(latitudeMinutes))
            frame.putDouble(40, 11.0 + 31.0 / 60.0)
            frame.putDouble(48, 545.4)
            frame.putFloat(56, 46.9f)
            frame.putFloat(64, 0.8f)
            frame.putFloat(68, 0.7f)
            frame.putFloat(72, 1.2f)
            bytes[89] = 8
            var crc = 0u
            for (index in 0 until bytes.size - 4) {
                crc = crc xor bytes[index].toUByte().toUInt()
                repeat(8) { crc = (crc shr 1) xor if (crc and 1u != 0u) 0xedb88320u else 0u }
            }
            frame.putInt(bytes.size - 4, crc.toInt())
            return bytes
        }

        internal fun navPvt(second: Int, latitudeMinutes: String, validTime: Int = 7): ByteArray {
            val body = ByteBuffer.allocate(92).order(ByteOrder.LITTLE_ENDIAN)
            body.putInt(0, tow(second))
            body.putShort(4, 2024)
            body.put(6, 2).put(7, 4).put(8, 12).put(9, 35).put(10, second.toByte()).put(11, validTime.toByte())
            body.put(20, 3).put(21, 1).put(23, 8)
            body.putInt(24, ((11.0 + 31.0 / 60.0) * 1e7).toInt()).putInt(28, (latitude(latitudeMinutes) * 1e7).toInt())
            body.putInt(32, 592_300).putInt(36, 545_400).putInt(40, 800).putInt(44, 1200)
            return org.rtkcollector.receiver.ublox.UbloxFrame.build(1, 7, body.array())
        }

        private fun rtcmFrame(): ByteArray {
            val body = byteArrayOf(0xd3.toByte(), 0, 2, 0x3e, 0xd0.toByte())
            val crc = org.rtkcollector.core.correction.Rtcm3Extractor.crc24q(body, body.size)
            return body + byteArrayOf((crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte())
        }

        private fun gga(second: Int, latitudeMinutes: String): ByteArray {
            val body = "GPGGA,1235${second.toString().padStart(2, '0')},48$latitudeMinutes,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,"
            val checksum = body.fold(0) { value, char -> value xor char.code }
            return "\$$body*${checksum.toString(16).uppercase().padStart(2, '0')}\r\n".toByteArray(Charsets.US_ASCII)
        }
    }
}
