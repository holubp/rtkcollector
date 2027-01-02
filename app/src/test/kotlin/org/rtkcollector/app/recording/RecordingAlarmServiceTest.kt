package org.rtkcollector.app.recording

import org.rtkcollector.receiver.unicore.Um980NmeaExporter

import android.content.Intent
import android.content.Context
import android.app.NotificationManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import android.os.Looper
import android.hardware.usb.*
import android.net.Uri
import android.os.Parcelable
import android.provider.DocumentsContract
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.robolectric.annotation.Config
import org.rtkcollector.app.alarms.*
import org.rtkcollector.app.mocklocation.MockRoverEpochsTest
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.app.sessions.SessionWriterLease
import org.rtkcollector.app.ui.alarms.AlarmUiState
import org.rtkcollector.app.ui.dashboard.DashboardErrorSnapshot
import org.rtkcollector.app.ui.dashboard.WarningAction
import org.rtkcollector.app.ui.dashboard.alarmWarningRows
import org.rtkcollector.app.ui.dashboard.dashboardStateFromRecordingIntent
import org.rtkcollector.app.ui.dashboard.mergeTransferErrorWarning
import org.rtkcollector.core.correction.CorrectionStatus
import org.rtkcollector.core.correction.NtripConnectionState
import org.rtkcollector.core.rtklib.RtklibBackend
import org.rtkcollector.core.rtklib.RtklibBackendFactory
import org.rtkcollector.core.rtklib.RtklibConfig
import org.rtkcollector.core.rtklib.RtklibEngineSnapshot
import org.rtkcollector.core.rtklib.RtklibEngineState
import org.rtkcollector.core.rtklib.RtklibInputChunk
import org.rtkcollector.core.rtklib.RtklibMockProvenance
import org.rtkcollector.core.rtklib.RtklibNativeOutputBatch
import org.rtkcollector.core.rtklib.RtklibStartResult
import org.rtkcollector.core.rtklib.RtklibWorker
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.session.SessionFilePlan
import org.rtkcollector.core.session.SessionMode
import org.rtkcollector.core.session.SessionWriterCloseReport
import org.rtkcollector.core.session.SessionWriterIssue
import org.rtkcollector.core.session.SessionWriterIssueCategory
import org.rtkcollector.core.session.SessionWriterIssueSeverity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 35], shadows = [RecordingAlarmServiceTest.StartupUsbRequestShadow::class])
class RecordingAlarmServiceTest {
    private enum class SolverFailureTiming { IMMEDIATE, ASYNC_BEFORE_DECISION, ASYNC_AFTER_DECISION, BLOCKED_CLOSE }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun activeVerifierOverflowReportsTheOutputGapWithoutReopeningHealthyRawCapture() {
        val io = StartupIo("framing-gap-active-raw")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = listOf("GNGGA COM1 1"), shutdownCommands = emptyList(),
                recording = base.config.recording.copy(exportNmea = true)))
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val verifier = field("receiverVerifier").get(service) as java.util.concurrent.ExecutorService
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            val first = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            awaitUsbCondition("initial proof was not promoted") { state().rawRecordingActive }
            val owner = requireNotNull(field("receiverRead").get(service))
            val verification = ReflectionHelpers.getField<ReceiverHandleVerification>(owner, "verification")
            val recorder = field("activeRecorder").get(service) as RecordingForegroundService.SessionRawRecorder
            verifier.execute {
                blocked.countDown()
                check(release.await(15, TimeUnit.SECONDS))
            }
            assertTrue(blocked.await(5, TimeUnit.SECONDS))
            val overflow = ByteArray(129) { 0x55 }
            overflow.forEach { io.incoming.add(byteArrayOf(it)) }
            awaitUsbCondition("verifier queue did not overflow") { verification.droppedInput() }
            release.countDown()
            verifier.submit {}.get(2, TimeUnit.SECONDS)
            io.incoming.add(noFixStreamProof)
            awaitUsbCondition("the missing receiver output was not reported") {
                SessionArtifactFile.RECEIVER_SOLUTION_NMEA.fileName in state().failedSolutionFiles
            }
            assertTrue(state().rawRecordingActive)
            assertFalse(state().solutionSavingFailed)
            assertEquals(1, io.successfulOpens.get())
            assertSame(owner, field("receiverRead").get(service))
            val path = requireNotNull(state().sessionPath)
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(first + overflow + noFixStreamProof, java.io.File(path, "receiver-rx.raw").readBytes())
            val events = java.io.File(path, "events.jsonl").readText()
            assertTrue(events.contains("receiver-solution-framing-gap"))
            assertFalse(events.contains("receiver-protocol-stalled"))
        } finally {
            release.countDown()
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun startupVerifierOverflowReopensInconclusiveHandleWithoutClosingTheRecording() {
        val io = StartupIo("framing-gap-start")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = listOf("GNGGA COM1 1"), shutdownCommands = emptyList()))
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val verifier = field("receiverVerifier").get(service) as java.util.concurrent.ExecutorService
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            verifier.execute {
                blocked.countDown()
                check(release.await(15, TimeUnit.SECONDS))
            }
            assertTrue(blocked.await(5, TimeUnit.SECONDS))
            startWithUsb(service, snapshot)
            awaitUsbCondition("first receiver did not complete configuration") {
                field("provisionalRead").get(service)?.let { ReflectionHelpers.getField<Long?>(it, "configuredAt") } != null
            }
            val original = requireNotNull(field("provisionalRead").get(service))
            val verification = ReflectionHelpers.getField<ReceiverHandleVerification>(original, "verification")
            val recorder = field("activeRecorder").get(service) as RecordingForegroundService.SessionRawRecorder
            val overflow = ByteArray(129) { 0x55 }
            overflow.forEach { io.incoming.add(byteArrayOf(it)) }
            awaitUsbCondition("raw bytes were not saved during verifier backlog") {
                recorder.admission.observedEnd() == overflow.size.toLong() && verification.droppedInput()
            }
            release.countDown()
            verifier.submit {}.get(2, TimeUnit.SECONDS)
            val uncertain = noFixStreamProof
            io.incoming.add(uncertain)
            awaitUsbCondition("an inconclusive startup handle was not replaced") { io.successfulOpens.get() == 2 }
            assertSame(recorder, field("activeRecorder").get(service))
            val checked = armStreamProof(service, io)
            awaitUsbCondition("fresh owner failed to verify the stream") { state().rawRecordingActive }
            val path = requireNotNull(state().sessionPath)
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(overflow + uncertain + checked, java.io.File(path, "receiver-rx.raw").readBytes())
            val events = java.io.File(path, "events.jsonl").readText()
            assertTrue(events.contains("usb-reconnect-pending"))
            assertFalse("a verifier gap alone is not corruption", events.contains("receiver-protocol-stalled"))
        } finally {
            release.countDown()
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun coldStartupRetriesCloseTheirDiagnosticIncidentOnVerifiedPromotion() =
        verifyProvisionalDiagnosticClosure(readFailures = false)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun repeatedProvisionalReadFailuresAggregateUntilVerifiedPromotion() =
        verifyProvisionalDiagnosticClosure(readFailures = true)

    private fun verifyProvisionalDiagnosticClosure(readFailures: Boolean) {
        val io = StartupIo("provisional-diagnostic")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val directory = java.nio.file.Files.createTempDirectory("provisional-diagnostic")
        val store = org.rtkcollector.app.diagnostics.DiagnosticsStore(directory.toFile())
        val diagnostics = org.rtkcollector.app.diagnostics.RuntimeDiagnostics(store, submit = { _, work -> work.run() }) { true }
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400, initCommands = emptyList(),
                baudSwitchCommands = emptyList(), modeCommands = listOf("GNGGA COM1 1"), shutdownCommands = emptyList()))
        val remaining = java.util.concurrent.atomic.AtomicInteger(2)
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val inject: () -> Unit = {
            if (remaining.getAndUpdate { (it - 1).coerceAtLeast(0) } > 0) {
                failures.incrementAndGet()
                throw java.io.IOException("test provisional failure")
            }
        }
        if (readFailures) io.beforeRead = inject else io.beforeOutQueue = inject
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            field("runtimeDiagnostics\$delegate").set(service, lazyOf(diagnostics))
            startWithUsb(service, snapshot)
            awaitUsbCondition("two real provisional failures did not lead to another configured handle") {
                failures.get() == 2 && io.successfulOpens.get() >= 3 &&
                    field("provisionalRead").get(service)?.let {
                        ReflectionHelpers.getField<Long?>(it, "configuredAt") != null
                    } == true
            }
            val timeline = field("recoveryEvidence").get(service) as org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner
            val incident = requireNotNull(timeline.current())
            if (!readFailures) assertEquals(0L, incident.number)
            val recorder = requireNotNull(field("activeRecorder").get(service))
            val writers = requireNotNull(field("writers").get(service))
            val initial = armStreamProof(service, io)
            awaitUsbCondition("fresh provisional proof did not promote") { state().rawRecordingActive }
            assertSame(recorder, field("activeRecorder").get(service))
            assertSame(writers, field("writers").get(service))
            assertSame(incident, timeline.current())
            val alarms = field("alarmController").get(service) as RecordingAlarmController
            awaitUsbCondition("receiver alarm did not settle") {
                alarms.snapshot().activeEpisodes.none { it.id.cause == RecordingAlarmEvidence.CONNECTION }
            }
            assertTrue(diagnostics.flushForSnapshot())
            val archive = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(directory.resolve("cache").toFile())
                .exportRuntimeLogs(store, store.status(false, false))
            java.util.zip.ZipFile(archive).use { zip ->
                val jsonl = zip.getInputStream(requireNotNull(zip.getEntry("essential/essential.jsonl")))
                    .bufferedReader().use { it.readText() }
                val records = jsonl.lineSequence().filter(String::isNotBlank).map { org.json.JSONObject(it) }.toList()
                val code = if (readFailures) "usb-rx-read-failed" else "usb-reconnect-attempt-failed"
                val first = records.single { it.optString("type") == code }
                val attributes = first.getJSONObject("attributes")
                assertEquals(incident.number.toString(), attributes.getString("incidentId"))
                assertEquals("WARNING", first.getString("severity"))
                assertEquals("IO", attributes.getString("causeCode"))
                val recovered = records.single {
                    it.optString("type") == "receiver-stream-verified" &&
                        it.getJSONObject("attributes").optString("incidentId") == incident.number.toString()
                }
                assertEquals(attributes.getString("ownerId"), recovered.getJSONObject("attributes").getString("ownerId"))
                val repeats = records.filter {
                    it.optString("repeatedCode") == code &&
                        it.optJSONObject("attributes")?.optString("ownerId") == attributes.getString("ownerId") &&
                        it.optJSONObject("attributes")?.optString("incidentId") == incident.number.toString()
                }
                assertEquals(1L, repeats.sumOf { it.getLong("additional") })
                assertTrue(repeats.all { records.indexOf(it) < records.indexOf(recovered) })
                if (!readFailures) assertFalse(records.any { it.optString("type") == "alarm-connection-lost" })
                assertFalse(jsonl.contains("test provisional failure"))
            }
            val path = requireNotNull(state().sessionPath)
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(initial, java.io.File(path, "receiver-rx.raw").readBytes())
        } finally {
            io.beforeRead = null
            io.beforeOutQueue = null
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun ubloxHandoffExportsOnlyTheTopLevelPositionAfterASplitOuterFrame() {
        val io = StartupIo("ublox-envelope-handoff")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(receiverProfileId = "ublox-m8t", commandReceiverFamily = "ublox",
                profileBaud = 230400, serialBaud = 230400, recording = base.config.recording.copy(exportNmea = true),
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = listOf("!UBX CFG-MSG 1 7 0 0 0 1 0 0"), shutdownCommands = emptyList()))
        val embedded = MockGpsServiceTest.navPvt(20, "07.038")
        val actual = MockGpsServiceTest.navPvt(21, "07.048")
        val noFixPayload = MockGpsServiceTest.navPvt(19, "07.038").copyOfRange(6, 98).apply {
            this[20] = 0
            this[21] = 0
        }
        val noFix = org.rtkcollector.receiver.ublox.UbloxFrame.build(1, 7, noFixPayload)
        val carrierPayload = ByteArray(16 + 32 * 5).apply {
            this[11] = 5
            embedded.copyInto(this, 16)
        }
        val carrier = org.rtkcollector.receiver.ublox.UbloxFrame.build(2, 21, carrierPayload)
        val initial = noFix + carrier.copyOf(6)
        val live = carrier.copyOfRange(6, carrier.size)
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            armStreamProof(service, io, initial)
            startWithUsb(service, snapshot, nativeUblox = true, inputPacketSize = 512)
            awaitUsbCondition("top-level no-fix did not verify the u-blox stream") { state().rawRecordingActive }
            val path = requireNotNull(state().sessionPath)
            val timeline = field("recoveryEvidence").get(service) as org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner
            val attempt = requireNotNull(timeline.current())
            val fix = org.rtkcollector.app.diagnostics.RecoveryStage.FIRST_SELECTED_FIX
            assertFalse(attempt.has(fix))

            io.incoming.add(live)
            val read = requireNotNull(field("receiverRead").get(service))
            val verification = ReflectionHelpers.getField<ReceiverHandleVerification>(read, "verification")
            awaitUsbCondition("verifier did not see the complete outer frame") {
                verification.progress()?.end == (initial.size + live.size).toLong()
            }
            (field("receiverVerifier").get(service) as java.util.concurrent.ExecutorService).submit {}.get(2, TimeUnit.SECONDS)
            val delivered = CountDownLatch(1)
            val fanout = field("advisoryFanout").get(service) as org.rtkcollector.core.capture.AsyncAdvisoryFanout
            fanout.postDecoded(1, 1) { delivered.countDown() }
            assertTrue(delivered.await(2, TimeUnit.SECONDS))
            assertFalse("a nested NAV-PVT is not a selected position", attempt.has(fix))

            io.incoming.add(actual)
            awaitUsbCondition("genuine NAV-PVT did not publish without another read") { attempt.has(fix) }
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(initial + live + actual, java.io.File(path, "receiver-rx.raw").readBytes())
            val nmea = java.io.File(path, "receiver-solution.nmea").readLines()
            assertTrue(nmea.none { ",123520" in it })
            assertEquals(1, nmea.count { ",123521" in it })
        } finally {
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun livePositionParserInheritsTheSamePhysicalHandleExclusionAfterPromotion() =
        verifyPositionExclusionHandoff(28, holdVerifier = false)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun livePositionCannotOvertakeVerificationOfAProvisionalHeaderPrefix() =
        verifyPositionExclusionHandoff(26, holdVerifier = true)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun speculativeNestedHeaderCannotSuppressTheFirstGenuineLiveFrame() =
        verifyPositionExclusionHandoff(26, holdVerifier = true, nestedHeader = true)

    private fun verifyPositionExclusionHandoff(prefixBytes: Int, holdVerifier: Boolean, nestedHeader: Boolean = false) {
        val io = StartupIo("bestnav-exclusion-handoff")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                recording = base.config.recording.copy(exportNmea = true),
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = listOf("BESTNAVB COM1 1"), shutdownCommands = emptyList()))
        val utc = MockRoverEpochsTest.gpst(2300, 1000) - 18_000L
        val noFix = MockGpsServiceTest.bestnavAtUtc(utc, hasFix = false)
        val embedded = MockGpsServiceTest.bestnavAtUtc(utc + 1_000L)
        val valid = MockGpsServiceTest.bestnavAtUtc(utc + 2_000L)
        fun observationHeader(payload: Int) = noFix.copyOf(28).apply {
            this[4] = 12
            this[5] = 0
            this[6] = payload.toByte()
            this[7] = (payload ushr 8).toByte()
            fill(0, 24)
        }
        val outerPayload = if (nestedHeader) 204 else 164
        val header = observationHeader(outerPayload)
        val embeddedPayload = if (nestedHeader) observationHeader(65524) + embedded else embedded
        val first = noFix + header.copyOf(prefixBytes)
        val interior = header.copyOfRange(prefixBytes, header.size) + embeddedPayload
        val tail = ByteArray(outerPayload - embeddedPayload.size) + valid
        val verifier = field("receiverVerifier").get(service) as java.util.concurrent.ExecutorService
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            armStreamProof(service, io, first)
            startWithUsb(service, snapshot, inputPacketSize = 512)
            awaitUsbCondition("top-level no-fix did not verify the stream") { state().rawRecordingActive }
            val path = requireNotNull(state().sessionPath)
            val timeline = field("recoveryEvidence").get(service) as org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner
            val attempt = requireNotNull(timeline.current())
            val fix = org.rtkcollector.app.diagnostics.RecoveryStage.FIRST_SELECTED_FIX
            assertFalse(attempt.has(fix))
            if (holdVerifier) {
                verifier.execute {
                    blocked.countDown()
                    check(release.await(15, TimeUnit.SECONDS))
                }
                assertTrue(blocked.await(5, TimeUnit.SECONDS))
            }
            val fanout = field("advisoryFanout").get(service) as org.rtkcollector.core.capture.AsyncAdvisoryFanout
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            val admission = android.os.SystemClock.elapsedRealtime()
            io.incoming.add(interior)
            awaitUsbCondition("interior bytes never passed the live parser") { fanout.processedThroughMillis >= admission }
            assertFalse("live parser treated interior navigation as a fresh fix", attempt.has(fix))
            release.countDown()
            verifier.submit {}.get(2, TimeUnit.SECONDS)
            assertFalse("completion of the provisional envelope exposed interior navigation", attempt.has(fix))
            io.incoming.add(tail)
            awaitUsbCondition("top-level navigation after the envelope did not establish position") { attempt.has(fix) }
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(first + interior + tail, java.io.File(path, "receiver-rx.raw").readBytes())
            val nmea = java.io.File(path, "receiver-solution.nmea").readLines()
            fun expectedGga(frame: ByteArray) = Um980NmeaExporter.export(
                requireNotNull(org.rtkcollector.receiver.unicore.Um980BinaryParser.parseBestnavb(frame)),
            ).single { it.contains("GGA,") }.trim()
            assertTrue("interior navigation was exported", expectedGga(embedded) !in nmea)
            assertEquals("export the genuine successor once", 1, nmea.count { it == expectedGga(valid) })
        } finally {
            release.countDown()
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun incompleteLiveBestnavCannotEstablishAlarmPosition() {
        val io = StartupIo("bestnava-proof")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = listOf("BESTNAVA COM1 1"), shutdownCommands = emptyList()))
        fun report(body: String): ByteArray {
            val text = "BESTNAVA,97,GPS,FINE,2294,472312000,0,0,18,16;$body"
            val crc = text.encodeToByteArray().fold(0u) { prior, byte ->
                var next = prior xor byte.toUByte().toUInt()
                repeat(8) { next = (next shr 1) xor if (next and 1u != 0u) 0xedb88320u else 0u }
                next
            }
            return "#$text*${crc.toString(16).padStart(8, '0')}\r\n".encodeToByteArray()
        }
        val noFix = report("INSUFFICIENT_OBS,NONE,0,0,0,0,WGS84,0,0,0,\"0\",0,0,0,0,0,0,0,00,00,00," +
            "INSUFFICIENT_OBS,NONE,0,0,0,0,0,0,0")
        val incomplete = report("SOL_COMPUTED,NARROW_INT,50,14,300")
        val valid = report("SOL_COMPUTED,SINGLE,40.07895888272,116.23651029820,65.8312,-8.4925,WGS84," +
            "1.2221,1.1053,2.1970,\"0\",0.000,0.000,50,28,28,0,1,12,12,41," +
            "SOL_COMPUTED,DOPPLER_VELOCITY,0.000,0.000,0.0046,335.592288,0.0045,0.0194,0.0123")
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            armStreamProof(service, io, noFix)
            startWithUsb(service, snapshot, inputPacketSize = 512)
            awaitUsbCondition("no-fix BESTNAVA never verified the stream") { state().rawRecordingActive }
            val path = requireNotNull(state().sessionPath)
            val timeline = field("recoveryEvidence").get(service) as org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner
            val attempt = requireNotNull(timeline.current())
            val fix = org.rtkcollector.app.diagnostics.RecoveryStage.FIRST_SELECTED_FIX
            assertFalse(attempt.has(fix))
            val fanout = field("advisoryFanout").get(service) as org.rtkcollector.core.capture.AsyncAdvisoryFanout
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            val admission = android.os.SystemClock.elapsedRealtime()
            io.incoming.add(incomplete)
            awaitUsbCondition("incomplete frame never passed the live parser") { fanout.processedThroughMillis >= admission }
            assertFalse("a five-field BESTNAVA established alarm position", attempt.has(fix))
            io.incoming.add(valid)
            awaitUsbCondition("complete BESTNAVA did not establish alarm position") { attempt.has(fix) }
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(noFix + incomplete + valid, java.io.File(path, "receiver-rx.raw").readBytes())
        } finally {
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test fun tentativeImmediateSolverFailureRequiresPublishedIngress() {
        for (accept in listOf(false, true)) verifySolverFailureOwnership(SolverFailureTiming.IMMEDIATE, accept)
    }

    @Test fun tentativeAsyncSolverFailureRequiresPublishedIngress() {
        for (timing in listOf(SolverFailureTiming.ASYNC_BEFORE_DECISION, SolverFailureTiming.ASYNC_AFTER_DECISION)) {
            for (accept in listOf(false, true)) verifySolverFailureOwnership(timing, accept)
        }
    }

    @Test fun committedSolverFailureIsVisibleWhileNativeCloseIsBlocked() {
        verifySolverFailureOwnership(SolverFailureTiming.BLOCKED_CLOSE, accept = true)
    }

    @Test fun `solver position without recorded receiver provenance cannot arm a position alarm`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val running = field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean
        val solutions = LiveSolutionWriters(setOf(SessionArtifactFile.RTKLIB_SOLUTION_POS),
            append = { _, _ -> }, flush = {}, close = { SessionWriterCloseReport(emptyList()) })
        val factory: () -> RtklibBackendFactory = {
            object : RtklibBackendFactory {
                override fun create(): RtklibBackend = object : RtklibBackend {
                    override fun start(config: RtklibConfig) = RtklibStartResult.started()
                    override fun feed(chunk: RtklibInputChunk) = RtklibNativeOutputBatch(solution =
                        org.rtkcollector.core.rtklib.RtklibSolutionSnapshot(
                            org.rtkcollector.core.rtklib.RtklibFixClass.SINGLE,
                            timestampMillis = chunk.timestampMillis, latDeg = 50.0, lonDeg = 14.0,
                            ellipsoidalHeightM = 120.0))
                    override fun snapshot() = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING)
                    override fun stop() = Unit
                }
            }
        }
        try {
            field("rtklibBackendFactory").set(service, factory)
            field("liveSolutionWriters").set(service, solutions)
            field("screenSolutionPolicy").set(service, org.rtkcollector.core.solution.SolutionSourcePolicy.RTKLIB_ONLY)
            running.set(true)
            ReflectionHelpers.callInstanceMethod<Unit>(service, "beginAlarms",
                ClassParameter.from(SessionMode::class.java, SessionMode.ROVER))
            val intent = Intent().putExtra(RecordingForegroundService.EXTRA_RTKLIB_ENABLED, true)
                .putExtra(RecordingForegroundService.EXTRA_RTKLIB_OUTPUT_POS, true)
                .putExtra(RecordingForegroundService.EXTRA_RTKLIB_ROUTE_PLAN, "input_ubx")
                .putExtra(RecordingForegroundService.EXTRA_RECEIVER_PROFILE_ID, "test-receiver")
            ReflectionHelpers.callInstanceMethod<Unit>(service, "startRtklibWorkerIfEnabled",
                ClassParameter.from(Intent::class.java, intent), ClassParameter.from(LiveSolutionWriters::class.java, solutions))
            val worker = field("rtklibWorker").get(service) as RtklibWorker
            val epoch = System.currentTimeMillis() + 86_400_000L
            assertTrue(worker.offerRoverBytes(byteArrayOf(1), epoch).accepted)
            val recovery = field("recoveryEvidence").get(service) as org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner
            awaitUsbCondition("solver never published its latest result") { worker.snapshot().latestSolution?.timestampMillis == epoch }
            assertFalse(requireNotNull(recovery.current()).has(org.rtkcollector.app.diagnostics.RecoveryStage.FIRST_SELECTED_FIX))
            val candidates = field("solutionCandidates").get(service) as Map<*, *>
            assertFalse(candidates.containsKey("RTKLIB"))
        } finally {
            controller.destroy()
            awaitStop(service)
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `solver output from a detached receiver cannot prove position on its replacement`() =
        verifySolverPositionAfterDetach(delayFreshSolve = false)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `solver position uses configured alarm age and original receiver deadline with mock off`() =
        verifySolverPositionAfterDetach(delayFreshSolve = true)

    private fun verifySolverPositionAfterDetach(delayFreshSolve: Boolean) {
        val io = StartupIo("old-solver-feed")
        val oldInput = MockRoverEpochsTest.unicore(138, 2300, 1000)
        val newInput = MockRoverEpochsTest.unicore(138, 2300, 2000)
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val freshHeld = CountDownLatch(1)
        val freshRelease = CountDownLatch(1)
        val oldEpoch = MockRoverEpochsTest.gpst(2300, 1000) - 18_000L
        val newEpoch = oldEpoch + 1_000L
        val alarmStore = AlarmSettingsStore(org.robolectric.RuntimeEnvironment.getApplication())
        if (delayFreshSolve) alarmStore.write(AlarmSettingsSnapshot.defaults().copy(positionLossDelayMillis = 10_000))
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = listOf("GNGGA COM1 1"), shutdownCommands = emptyList(),
                recording = base.config.recording.copy(enableMockLocation = false),
                rtklib = base.config.rtklib.copy(enabled = true, routePlan = "input_unicore", outputPos = true),
                solutionPolicy = base.config.solutionPolicy.copy(
                    screenPolicy = org.rtkcollector.core.solution.SolutionSourcePolicy.RTKLIB_ONLY)))
        fun state() = field("state").get(service) as RecordingServiceState
        val factory: () -> RtklibBackendFactory = {
            object : RtklibBackendFactory {
                override fun create(): RtklibBackend = object : RtklibBackend {
                    override fun start(config: RtklibConfig) = RtklibStartResult.started()
                    override fun feed(chunk: RtklibInputChunk): RtklibNativeOutputBatch {
                        val epoch = when {
                            chunk.bytes.contentEquals(oldInput) -> {
                                held.countDown()
                                check(release.await(15, TimeUnit.SECONDS))
                                oldEpoch
                            }
                            chunk.bytes.contentEquals(newInput) -> {
                                if (delayFreshSolve) {
                                    freshHeld.countDown()
                                    check(freshRelease.await(15, TimeUnit.SECONDS))
                                }
                                newEpoch
                            }
                            else -> return RtklibNativeOutputBatch()
                        }
                        return RtklibNativeOutputBatch(solution = org.rtkcollector.core.rtklib.RtklibSolutionSnapshot(
                            org.rtkcollector.core.rtklib.RtklibFixClass.SINGLE,
                            timestampMillis = epoch, latDeg = 50.0, lonDeg = 14.0, ellipsoidalHeightM = 120.0,
                            mockProvenance = RtklibMockProvenance(requireNotNull(chunk.mockGeneration), epoch + 18_000L, epoch)))
                    }
                    override fun snapshot() = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING)
                    override fun stop() = Unit
                }
            }
        }
        try {
            field("rtklibBackendFactory").set(service, factory)
            val initial = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            awaitUsbCondition("initial USB stream never qualified the recording") { state().rawRecordingActive }
            val path = requireNotNull(state().sessionPath)
            val worker = field("rtklibWorker").get(service) as RtklibWorker
            io.incoming.add(oldInput)
            assertTrue("initial USB input did not reach the solver", held.await(3, TimeUnit.SECONDS))
            val device = (service.getSystemService(Context.USB_SERVICE) as UsbManager).deviceList.values.single()
            service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            awaitUsbCondition("replacement did not reopen") { io.successfulOpens.get() == 2 }
            val replacement = armStreamProof(service, io)
            awaitUsbCondition("replacement no-fix stream never qualified") { state().rawRecordingActive }
            val evidence = field("recoveryEvidence").get(service) as org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner
            val attempt = requireNotNull(evidence.current())
            val fixStage = org.rtkcollector.app.diagnostics.RecoveryStage.FIRST_SELECTED_FIX
            assertTrue(attempt.number > 0)
            assertFalse(attempt.has(fixStage))
            release.countDown()
            awaitUsbCondition("old native computation did not return") {
                worker.snapshot().latestSolution?.timestampMillis == oldEpoch
            }
            assertFalse("a fix from the old USB input proved position on the replacement", attempt.has(fixStage))
            io.incoming.add(newInput)
            val observedAt = if (delayFreshSolve) {
                assertTrue("new observation never reached the solver", freshHeld.await(3, TimeUnit.SECONDS))
                val origin = requireNotNull(field("receiverRead").get(service))
                val receipts = ReflectionHelpers.getField<org.rtkcollector.app.mocklocation.MockRoverEpochs>(
                    origin, "alarmRoverReceipts")
                val tag = ReflectionHelpers.callInstanceMethod<Long>(origin, "readTag")
                awaitUsbCondition("advisory parser did not index the current observation receipt", advanceClock = false) {
                    receipts.receipt(newEpoch + 18_000L, tag) != null
                }
                val received = requireNotNull(receipts.receipt(newEpoch + 18_000L, tag))
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6))
                freshRelease.countDown()
                received
            } else null
            awaitUsbCondition("fresh receiver input did not establish position") { attempt.has(fixStage) }
            if (observedAt != null) {
                val alarms = field("alarmController").get(service) as RecordingAlarmController
                val policy = ReflectionHelpers.getField<RecordingAlarmPolicy>(alarms, "policy")
                // The service journals the admitted fix before posting it to the policy owner.
                // A synthetic future tick must not overtake that command across batches.
                awaitUsbCondition("alarm policy did not accept the original observation receipt", advanceClock = false) {
                    ReflectionHelpers.getField<Long?>(policy, "lastValid") == observedAt
                }
                assertTrue(alarms.snapshot().activeEpisodes.none { it.id.cause == RecordingAlarmEvidence.POSITION })
                assertTrue(alarms.post(AlarmCommand.Tick(alarms.snapshot().generation, observedAt + 10_000)))
                awaitUsbCondition("RTKLIB alarm did not expire on the observation's original deadline") {
                    alarms.snapshot().activeEpisodes.any { it.id.cause == RecordingAlarmEvidence.POSITION }
                }
            }
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(initial + oldInput + replacement + newInput, java.io.File(path, "receiver-rx.raw").readBytes())
        } finally {
            release.countDown()
            freshRelease.countDown()
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
            if (delayFreshSolve) alarmStore.write(AlarmSettingsSnapshot.defaults())
        }
    }

    @Test fun tentativeCorrectionSolverFixNeedsCommittedHandover() {
        for ((accept, parserFirst) in listOf(false to true, true to true, true to false)) {
            val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
            val service = controller.get()
            val running = field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean
            val directory = java.nio.file.Files.createTempDirectory("solver-position-handover")
            val writers = PathRecordingSessionWriters.open(directory, filePlan = SessionFilePlan.raw(indexedCorrections = false))
            val recorder = RecordingForegroundService.SessionRawRecorder(writers, false, false, 0)
            recorder.enableCorrectionIngress()
            val ingress = requireNotNull(recorder.correctionIngress)
            val solutions = LiveSolutionWriters(setOf(SessionArtifactFile.RTKLIB_SOLUTION_POS),
                append = { _, _ -> }, flush = {}, close = { SessionWriterCloseReport(emptyList()) })
            val stamp = MockReceiverReadStamp(org.rtkcollector.app.mocklocation.MockFixFeed(
                org.rtkcollector.core.solution.SolutionSourcePolicy.RTKLIB_ONLY))
            val clock = android.os.SystemClock::elapsedRealtime
            val verification = ReceiverHandleVerification("um980", 1, recorder.admission, java.util.concurrent.Executor { it.run() },
                streamPolicy("um980", listOf("GNGGA COM1 1"), SessionMode.ROVER), clock, { true })
            val rover = MockRoverEpochsTest.unicore(138, 2300, 1000)
            val gpst = MockRoverEpochsTest.gpst(2300, 1000)
            val receipts = org.rtkcollector.app.mocklocation.MockRoverEpochs(clock)
            val originType = field("receiverRead").type
            val origin = originType.getDeclaredConstructor(MockReceiverReadStamp::class.java, Long::class.javaPrimitiveType,
                ReceiverHandleVerification::class.java, receipts.javaClass).apply { isAccessible = true }
                .newInstance(stamp, 1L, verification, receipts)
            originType.getDeclaredMethod("promote").apply { isAccessible = true }.invoke(origin)
            val observedAt = clock()
            if (parserFirst) receipts.record(rover, stamp.readTag(), observedAt)
            val factory: () -> RtklibBackendFactory = {
                object : RtklibBackendFactory {
                    override fun create(): RtklibBackend = object : RtklibBackend {
                        override fun start(config: RtklibConfig) = RtklibStartResult.started()
                        override fun feed(chunk: RtklibInputChunk) = RtklibNativeOutputBatch(solution =
                            org.rtkcollector.core.rtklib.RtklibSolutionSnapshot(org.rtkcollector.core.rtklib.RtklibFixClass.SINGLE,
                                timestampMillis = gpst - 18_000L, latDeg = 50.0, lonDeg = 14.0, ellipsoidalHeightM = 120.0,
                                mockProvenance = RtklibMockProvenance(requireNotNull(chunk.mockGeneration), gpst, gpst - 18_000L)))
                        override fun snapshot() = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING)
                        override fun stop() = Unit
                    }
                }
            }
            var generation: Long? = null
            fun retire(id: Long) = ReflectionHelpers.callInstanceMethod<Unit>(service, "retireCorrectionGeneration",
                ClassParameter.from(Long::class.javaPrimitiveType!!, id))
            try {
                running.set(true)
                field("activeRecorder").set(service, recorder)
                field("receiverRead").set(service, origin)
                field("liveSolutionWriters").set(service, solutions)
                field("rtklibBackendFactory").set(service, factory)
                field("screenSolutionPolicy").set(service, org.rtkcollector.core.solution.SolutionSourcePolicy.RTKLIB_ONLY)
                ReflectionHelpers.callInstanceMethod<Unit>(service, "beginAlarms",
                    ClassParameter.from(SessionMode::class.java, SessionMode.ROVER))
                val evidence = field("recoveryEvidence").get(service) as org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner
                val attempt = requireNotNull(evidence.current())
                val fix = org.rtkcollector.app.diagnostics.RecoveryStage.FIRST_SELECTED_FIX
                val intent = Intent().putExtra(RecordingForegroundService.EXTRA_NTRIP_ENABLED, true)
                    .putExtra(RecordingForegroundService.EXTRA_RTKLIB_ENABLED, true)
                    .putExtra(RecordingForegroundService.EXTRA_RTKLIB_OUTPUT_POS, true)
                    .putExtra(RecordingForegroundService.EXTRA_RTKLIB_ROUTE_PLAN, "input_unicore")
                    .putExtra(RecordingForegroundService.EXTRA_RECEIVER_PROFILE_ID, "test-receiver")
                ReflectionHelpers.callInstanceMethod<Unit>(service, "startRtklibWorkerIfEnabled",
                    ClassParameter.from(Intent::class.java, intent), ClassParameter.from(LiveSolutionWriters::class.java, solutions))
                val dial = CorrectionHandoverDial("test-solver-position", ingress, clock, { 0L }, { null },
                    { true }, running::get, probeRequired = { false }, maxCorrectionAgeMs = 15_000,
                    commit = { id, _ ->
                        assertTrue(ReflectionHelpers.callInstanceMethod<Boolean>(service, "startCorrectionSolver",
                            ClassParameter.from(Long::class.javaPrimitiveType!!, id)))
                        val worker = field("rtklibWorker").get(service) as RtklibWorker
                        assertTrue(worker.offerRoverBytes(rover, clock(), null, stamp.readTag()).accepted)
                        awaitUsbCondition("tentative native worker never produced its fix") {
                            worker.latestSolutionReceipt()?.solution?.timestampMillis == gpst - 18_000L
                        }
                        assertNull(ingress.acceptedGeneration())
                        assertFalse("a tentative solver cannot prove position", attempt.has(fix))
                        accept
                    }, retire = ::retire, deliver = { _, _ -> true }, onState = { _, _ -> },
                    onCommitted = {
                        val owner = requireNotNull(field("correctionSolver").get(service))
                        ReflectionHelpers.getField<() -> Unit>(owner, "publishCommittedSnapshot").invoke()
                    })
                val id = dial.beginDial()
                generation = id
                if (accept) dial.onStatus(id, CorrectionStatus(NtripConnectionState.STREAMING))
                else assertEquals("Correction admission expired or was cancelled.",
                    runCatching { dial.onStatus(id, CorrectionStatus(NtripConnectionState.STREAMING)) }.exceptionOrNull()?.message)
                assertEquals(id.takeIf { accept }, ingress.acceptedGeneration())
                assertEquals(accept && parserFirst, attempt.has(fix))
                if (!parserFirst) {
                    // Feed the genuine advisory receipt only after the native result
                    // has run both its callback and the post-commit snapshot hook.
                    val readType = Class.forName("org.rtkcollector.app.recording.MockAdvisoryRead")
                    val read = readType.declaredConstructors.single().apply { isAccessible = true }
                        .newInstance(null)
                    val admission = recorder.admission.admit(rover.size, 1)
                    val readStamp = ReceiverFrameReadStamp(admission.rxStart, admission.rxEnd,
                        observedAt, stamp.readTag(), origin, proofToken = 1, publicationLease = null)
                    val framed = ExpectedReceiverStream("um980",
                        streamPolicy("um980", listOf("OBSVMB COM1 0.5"), SessionMode.ROVER)).frameRead(rover).single()
                    val checked = CheckedReceiverFrame(framed, admission.rxStart, readStamp,
                        readStamp.proofToken, readStamp)
                    val batch = CheckedReceiverRead(admission, readStamp, admission.rxEnd,
                        pendingStart = null, gap = 0, frames = listOf(checked), framingInconclusive = false)
                    readType.getDeclaredMethod("beginCheckedFrame", CheckedReceiverRead::class.java,
                        CheckedReceiverFrame::class.java, Any::class.java).apply { isAccessible = true }
                        .invoke(read, batch, checked, origin)
                    RecordingForegroundService::class.java
                        .getDeclaredMethod("recordAlarmRoverReceipt", readType, ByteArray::class.java)
                        .apply { isAccessible = true }.invoke(service, read, rover)
                    assertTrue("native-first solution was dropped when its observation was indexed", attempt.has(fix))
                }
                dial.endDial(id)
                generation = null
            } finally {
                generation?.let { ingress.end(it, cancelled = true); retire(it) }
                running.set(false)
                field("activeRecorder").set(service, null)
                field("receiverRead").set(service, null)
                field("liveSolutionWriters").set(service, null)
                verification.close()
                solutions.beginFinish()
                try { assertTrue(solutions.awaitFinish(5_000).pending.isEmpty()) }
                finally { controller.destroy(); writers.closeAll() }
            }
        }
    }

    private fun verifySolverFailureOwnership(timing: SolverFailureTiming, accept: Boolean) {
        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        val label = "$timing, accept=$accept"
        val blockedClose = timing == SolverFailureTiming.BLOCKED_CLOSE
        val receiverBytes = byteArrayOf(1, 0, 0xd3.toByte(), 2)
        val directory = java.nio.file.Files.createTempDirectory("solver-alarm-ownership")
        val diagnosticsStore = org.rtkcollector.app.diagnostics.DiagnosticsStore(directory.resolve("diagnostics").toFile())
        val diagnostics = org.rtkcollector.app.diagnostics.RuntimeDiagnostics(
            diagnosticsStore,
            level = { org.rtkcollector.app.diagnostics.DiagnosticLevel.VERBOSE },
            submit = { _, task -> task.run() },
        ) { true }
        field("runtimeDiagnostics\$delegate").set(service, lazyOf(diagnostics))
        val writers = PathRecordingSessionWriters.open(directory, filePlan = SessionFilePlan.raw(indexedCorrections = false))
        val recorder = RecordingForegroundService.SessionRawRecorder(writers, blockedClose, false, 0)
        recorder.enableCorrectionIngress()
        val ingress = requireNotNull(recorder.correctionIngress)
        val saving = SolutionRecordingHealth(solutionOnly = !blockedClose)
        // A rejected candidate must not assess saving viability even when it would latch.
        // An accepted candidate has a usable writer and a replaceable correction worker.
        val solutions = LiveSolutionWriters(if (accept) setOf(SessionArtifactFile.RTKLIB_SOLUTION_POS) else emptySet(),
            append = { _, _ -> }, flush = {}, close = { SessionWriterCloseReport(emptyList()) })
        val startEntered = CountDownLatch(1)
        val releaseFailure = CountDownLatch(1)
        val closeEntered = CountDownLatch(1)
        val releaseClose = CountDownLatch(1)
        val running = ReflectionHelpers.getField<java.util.concurrent.atomic.AtomicBoolean>(service, "running")
        val factory: () -> RtklibBackendFactory = {
            object : RtklibBackendFactory {
                override fun create(): RtklibBackend = object : RtklibBackend {
                    override fun start(config: RtklibConfig): RtklibStartResult {
                        startEntered.countDown()
                        check(releaseFailure.await(10, TimeUnit.SECONDS))
                        return RtklibStartResult.failed("Injected asynchronous startup failure startup-error-canary")
                    }
                    override fun feed(chunk: RtklibInputChunk) = error("Failed startup must not feed")
                    override fun snapshot() = error("Failed startup must not query the backend")
                    override fun stop() {
                        if (blockedClose) {
                            closeEntered.countDown()
                            check(releaseClose.await(10, TimeUnit.SECONDS)) { "Fixture did not release the native close" }
                        }
                    }
                }
            }
        }
        ReflectionHelpers.setField(service, "rtklibBackendFactory", factory)
        ReflectionHelpers.setField(service, "activeRecorder", recorder)
        ReflectionHelpers.setField(service, "liveSolutionWriters", solutions)
        ReflectionHelpers.setField(service, "solutionRecordingHealth", saving)
        // Keep the real mailbox and policy without delivering fixtures to the audio/UI lanes.
        val alarms = RecordingAlarmController(android.os.SystemClock::elapsedRealtime, {})
        ReflectionHelpers.getField<RecordingAlarmController>(service, "alarmController").close()
        ReflectionHelpers.setField(service, "alarmController", alarms)
        running.set(true)
        ReflectionHelpers.callInstanceMethod<Unit>(service, "beginAlarms", ClassParameter.from(SessionMode::class.java, SessionMode.ROVER))
        val alarmGeneration = ReflectionHelpers.getField<Long>(service, "alarmGeneration")
        lateinit var worker: RtklibWorker
        var observedCommits = 0
        var phase = 0
        fun assertAlarmState(hasSolverAlarm: Boolean) {
            // A marker posted after the direct call or worker join drains preceding alarm commands.
            val marker = AlarmCauseKey(AlarmCategory.POSITION_LOST, "test-barrier", "phase-${++phase}")
            assertTrue(label, alarms.post(AlarmCommand.CauseRaised(alarmGeneration, marker, label,
                android.os.SystemClock.elapsedRealtime())))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (alarms.snapshot().activeEpisodes.none { it.id.cause == marker } && System.nanoTime() < deadline) {
                Thread.sleep(1)
            }
            val causes = alarms.snapshot().activeEpisodes.map { it.id.cause }
            assertTrue("$label: mailbox did not reduce $marker", marker in causes)
            assertEquals(label, hasSolverAlarm, RecordingAlarmEvidence.RTKLIB in causes)
            assertFalse(label, RecordingAlarmEvidence.SOLUTION_SAVING in causes)
            assertFalse(label, saving.hasFailed())
        }
        fun finishAsyncFailure() {
            val owner = ReflectionHelpers.getField<Thread>(worker, "workerThread")
            releaseFailure.countDown()
            owner.join(5_000)
            assertFalse("$label: worker must finish its final FAILED status callback", owner.isAlive)
            assertEquals(label, RtklibEngineState.FAILED, worker.snapshot().state)
        }

        val streaming = CorrectionStatus(NtripConnectionState.STREAMING)
        val dial = CorrectionHandoverDial(
            "solver-alarm-test", ingress, { 0L }, { 0L }, { null }, { true }, running::get,
            probeRequired = { false }, maxCorrectionAgeMs = 15_000,
            commit = { generation, _ ->
                assertTrue(ReflectionHelpers.callInstanceMethod<Boolean>(service, "startCorrectionSolver",
                    ClassParameter.from(Long::class.javaPrimitiveType!!, generation)))
                worker = ReflectionHelpers.getField(service, "rtklibWorker")
                if (timing == SolverFailureTiming.IMMEDIATE) {
                    assertEquals(label, RtklibEngineState.FAILED, worker.snapshot().state)
                    assertEquals(label, 1L, startEntered.count)
                } else {
                    assertTrue(label, startEntered.await(5, TimeUnit.SECONDS))
                    if (timing == SolverFailureTiming.ASYNC_BEFORE_DECISION) finishAsyncFailure()
                }
                assertNull(label, ingress.acceptedGeneration())
                assertAlarmState(hasSolverAlarm = false)
                accept
            },
            retire = { generation ->
                ReflectionHelpers.callInstanceMethod<Unit>(service, "retireCorrectionGeneration",
                    ClassParameter.from(Long::class.javaPrimitiveType!!, generation))
            },
            deliver = { _, _ -> true },
            onState = { _, _ -> },
            onCommitted = { generation ->
                assertEquals(generation, ingress.acceptedGeneration())
                observedCommits++
                val owner = ReflectionHelpers.getField<Any>(service, "correctionSolver")
                ReflectionHelpers.getField<() -> Unit>(owner, "publishCommittedSnapshot").invoke()
            },
        )
        var generation: Long? = null
        try {
            val intent = Intent().putExtra(RecordingForegroundService.EXTRA_NTRIP_ENABLED, true)
                .putExtra(RecordingForegroundService.EXTRA_RTKLIB_ENABLED, true)
                .putExtra(RecordingForegroundService.EXTRA_RTKLIB_OUTPUT_POS, true)
                .putExtra(RecordingForegroundService.EXTRA_RTKLIB_ROUTE_PLAN, "input_ubx")
                .putExtra(RecordingForegroundService.EXTRA_RECEIVER_PROFILE_ID,
                    if (timing == SolverFailureTiming.IMMEDIATE) "" else "test-receiver")
            ReflectionHelpers.callInstanceMethod<Unit>(service, "startRtklibWorkerIfEnabled",
                ClassParameter.from(Intent::class.java, intent), ClassParameter.from(LiveSolutionWriters::class.java, solutions))
            val dialGeneration = dial.beginDial()
            generation = dialGeneration
            if (accept) dial.onStatus(dialGeneration, streaming)
            else {
                val rejected = runCatching { dial.onStatus(dialGeneration, streaming) }.exceptionOrNull()
                assertEquals(label, "Correction admission expired or was cancelled.", rejected?.message)
            }
            assertEquals(label, dialGeneration.takeIf { accept }, ingress.acceptedGeneration())
            assertEquals(label, if (accept) 1 else 0, observedCommits)
            if (timing == SolverFailureTiming.ASYNC_AFTER_DECISION) {
                assertAlarmState(hasSolverAlarm = false)
                finishAsyncFailure()
            }
            if (blockedClose) {
                assertAlarmState(hasSolverAlarm = false)
                releaseFailure.countDown()
                assertTrue("native close was not blocked", closeEntered.await(5, TimeUnit.SECONDS))
                assertEquals(RtklibEngineState.FAILED, worker.snapshot().state)
                recorder.appendReceiverBytes(receiverBytes)
                val epoch = ReflectionHelpers.getField<java.util.concurrent.atomic.AtomicLong>(
                    service, "dashboardPublicationEpoch").get()
                ReflectionHelpers.callInstanceMethod<Unit>(service, "publishDashboard",
                    ClassParameter.from(Long::class.javaPrimitiveType!!, epoch))
                assertAlarmState(hasSolverAlarm = true)
                assertEquals(1L, releaseClose.count)
                assertEquals(receiverBytes.size.toLong(), recorder.receiverRxBytes)
            }
            assertAlarmState(hasSolverAlarm = accept)
            assertTrue(diagnostics.flushForSnapshot())
            val archive = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(directory.resolve("diagnostic-cache").toFile())
                .exportRuntimeLogs(diagnosticsStore, diagnosticsStore.status(false, false))
            java.util.zip.ZipFile(archive).use { zip ->
                val jsonl = listOf("essential/essential.jsonl", "runtime/runtime.jsonl").mapNotNull { entryName ->
                    zip.getEntry(entryName)?.let { entry ->
                        zip.getInputStream(entry).bufferedReader().use { it.readText() }
                    }
                }
                val records = jsonl.flatMap { content ->
                    content.lineSequence().filter(String::isNotBlank).map { org.json.JSONObject(it) }.toList()
                }
                val engineFailures = records.filter {
                    it.getString("type") == org.rtkcollector.app.diagnostics.DiagnosticCode.RTKLIB_ENGINE_FAILED.wireCode
                }
                val admissionFailures = records.filter {
                    it.getString("type") == org.rtkcollector.app.diagnostics.DiagnosticCode.RTKLIB_ADMISSION_FAILED.wireCode
                }
                val immediate = timing == SolverFailureTiming.IMMEDIATE
                assertEquals(if (immediate) 1 else 0, admissionFailures.size)
                if (immediate) {
                    assertEquals("UNAVAILABLE",
                        admissionFailures.single().getJSONObject("attributes").getString("causeCode"))
                }
                assertEquals(if (!immediate && accept) 1 else 0, engineFailures.size)
                if (!immediate && accept) {
                    assertEquals("FAILED", engineFailures.single().getJSONObject("attributes").getString("causeCode"))
                }
                assertFalse(jsonl.any { it.contains("startup-error-canary") })
            }
        } finally {
            releaseFailure.countDown()
            releaseClose.countDown()
            try { generation?.let(dial::endDial) }
            finally {
                running.set(false)
                ReflectionHelpers.setField(service, "activeRecorder", null)
                ReflectionHelpers.setField(service, "liveSolutionWriters", null)
                solutions.beginFinish()
                try { assertTrue(solutions.awaitFinish(5_000).pending.isEmpty()) }
                finally { serviceController.destroy(); writers.closeAll() }
            }
        }
        if (blockedClose) assertArrayEquals(receiverBytes, directory.resolve("receiver-rx.raw").toFile().readBytes())
    }

    @Test fun `download recovery preserves upload snapshot error and fatal state`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        try {
            val service = owner.get()
            val snapshot = org.rtkcollector.core.correction.NtripCasterUploadSnapshot(
                state = "RECONNECT_WAIT", bytesUploaded = 0, bytesDropped = 0, lastError = "upload failed",
                mountpointUrl = "", bitrateKbps = 0.0, totalRtcmHz = 0.0, messageRates = emptyList(),
                currentRetryDelayMillis = null, consecutiveFailures = 1, stopReason = null,
                safetyEnabled = false, safetyForced = false, failureAttempt = 5)
            val method = RecordingForegroundService::class.java.getDeclaredMethod("withCasterUploadSnapshot",
                RecordingServiceState::class.java, org.rtkcollector.core.correction.NtripCasterUploadSnapshot::class.java,
                Long::class.javaPrimitiveType!!)
                .apply { isAccessible = true }
            fun apply(state: RecordingServiceState) = method.invoke(service, state, snapshot, 4L) as RecordingServiceState
            val uploaded = apply(RecordingServiceState())
            assertEquals(TransferDirection.UPLOAD, uploaded.errorTransferDirection)
            assertEquals(TransferIncident(4, TransferDirection.UPLOAD, 5), uploaded.correlatedTransferError())
            assertEquals("upload failed", uploaded.afterCorrectionsRecovered().lastError)
            val fatal = RecordingServiceState(lastError = "storage failure", errorCategory = RecordingErrorCategory.STORAGE,
                errorSeverity = RecordingErrorSeverity.FATAL)
            assertEquals(fatal.recordingErrorSnapshot(), apply(fatal).recordingErrorSnapshot())
        } finally { owner.destroy() }
    }
    @Test fun `download snapshot without detail cannot relabel upload error and never overwrites fatal`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        try {
            val service = owner.get()
            val field = RecordingForegroundService::class.java.getDeclaredField("state").apply { isAccessible = true }
            val method = RecordingForegroundService::class.java.getDeclaredMethod("handleNtripSnapshot",
                org.rtkcollector.core.correction.NtripRuntimeSnapshot::class.java, Long::class.javaPrimitiveType!!)
                .apply { isAccessible = true }
            val withoutDetail = org.rtkcollector.core.correction.NtripRuntimeSnapshot(
                org.rtkcollector.core.correction.NtripRuntimeState.NETWORK_ERROR, true, false)
            val upload = RecordingServiceState(lastError = "upload failed", errorCategory = RecordingErrorCategory.NTRIP,
                errorSeverity = RecordingErrorSeverity.DEGRADED, errorTransferDirection = TransferDirection.UPLOAD)
            field.set(service, upload)
            method.invoke(service, withoutDetail, 4L)
            val preserved = field.get(service) as RecordingServiceState
            assertEquals("upload failed", preserved.lastError)
            assertEquals(TransferDirection.UPLOAD, preserved.errorTransferDirection)
            assertEquals("upload failed", preserved.afterCorrectionsRecovered().lastError)
            method.invoke(service, withoutDetail.copy(message = "download failed", failureAttempt = 5), 4L)
            assertEquals(TransferIncident(4, TransferDirection.DOWNLOAD, 5),
                (field.get(service) as RecordingServiceState).correlatedTransferError())
            method.invoke(service, withoutDetail.copy(message = "unproved failure"), 4L)
            assertNull((field.get(service) as RecordingServiceState).correlatedTransferError())
            val fatal = RecordingServiceState(lastError = "storage failure", errorCategory = RecordingErrorCategory.STORAGE,
                errorSeverity = RecordingErrorSeverity.FATAL)
            field.set(service, fatal)
            method.invoke(service, withoutDetail.copy(message = "download failed", failureAttempt = 5), 4L)
            assertEquals(fatal.recordingErrorSnapshot(), (field.get(service) as RecordingServiceState).recordingErrorSnapshot())
        } finally { owner.destroy() }
    }

    @Test
    @Config(qualifiers = "w600dp-h1000dp-mdpi")
    fun `Stop dialog is centered and action backgrounds remain filled in both phases`() {
        val controller = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val activity = controller.get()
        val failures = mutableListOf<Throwable>()
        fun check(assertions: () -> Unit) {
            try { assertions() } catch (failure: AssertionError) { failures += failure }
        }
        val wasChoreographerPaused = org.robolectric.shadows.ShadowChoreographer.isPaused()
        RecordingStopConfirmation.activate("presentation-owner")
        try {
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
            val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            check { assertEquals(android.view.Gravity.CENTER, requireNotNull(dialog.window).attributes.gravity) }
            val confirm = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            val cancel = dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
            fun assertSeparatedButtons(expectedPhase: StopConfirmationPhase) {
                val window = requireNotNull(dialog.window)
                val decor = window.decorView as android.view.ViewGroup
                val buttonBar = confirm.parent as android.widget.LinearLayout
                val density = activity.resources.displayMetrics.density
                val minimumGap = kotlin.math.round(12 * density).toInt()
                val frameDelay = org.robolectric.shadows.ShadowChoreographer.getFrameDelay()
                val request = requireNotNull(RecordingStopConfirmation.pending())
                val phaseEnd = request.window.openedAtMillis + request.window.timing.delaySeconds * 1000L +
                    if (expectedPhase == StopConfirmationPhase.ACTIVE) request.window.timing.timeoutSeconds * 1000L else 0L
                val frameBudget = frameDelay.multipliedBy(48).toMillis() + 48
                fun requireBudget(caseId: String, budget: Long) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (RecordingStopConfirmation.pending()?.requestId != request.requestId || request.window.phase(now) != expectedPhase ||
                        budget >= phaseEnd - now) {
                        failures += AssertionError("$caseId cannot advance $budget ms inside existing $expectedPhase window; " +
                            "now=$now deadline=$phaseEnd actual=${request.window.phase(now)}")
                        throw org.junit.runners.model.MultipleFailureException(failures.toList())
                    }
                }
                requireBudget("$expectedPhase matrix", frameBudget)
                fun rect(value: android.graphics.Rect) = org.json.JSONArray(listOf(value.left, value.top, value.right, value.bottom))
                fun viewState(view: android.view.View): org.json.JSONObject {
                    val matrix = FloatArray(9).also { view.matrix.getValues(it) }
                    val locationWindow = IntArray(2).also { view.getLocationInWindow(it) }
                    val locationScreen = IntArray(2).also { view.getLocationOnScreen(it) }
                    val state = org.json.JSONObject()
                        .put("class", view.javaClass.simpleName).put("id", view.id)
                        .put("bounds", rect(android.graphics.Rect(view.left, view.top, view.right, view.bottom)))
                        .put("measured", org.json.JSONArray(listOf(view.measuredWidth, view.measuredHeight)))
                        .put("padding", org.json.JSONArray(listOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)))
                        .put("scroll", org.json.JSONArray(listOf(view.scrollX, view.scrollY)))
                        .put("matrix", org.json.JSONArray(matrix.toList()))
                        .put("windowLocation", org.json.JSONArray(locationWindow.toList()))
                        .put("screenLocation", org.json.JSONArray(locationScreen.toList()))
                        .put("visibility", view.visibility).put("layoutRequested", view.isLayoutRequested)
                        .put("baseline", view.baseline).put("focused", view.isFocused)
                    (view.layoutParams as? android.widget.LinearLayout.LayoutParams)?.let { params ->
                        state.put("margins", org.json.JSONArray(listOf(params.leftMargin, params.topMargin, params.rightMargin, params.bottomMargin)))
                            .put("layoutGravity", params.gravity)
                    }
                    if (view is android.view.ViewGroup) state.put("clipChildren", view.clipChildren)
                        .put("clipToPadding", view.clipToPadding)
                    state.put("clipBounds", view.clipBounds?.let(::rect) ?: org.json.JSONObject.NULL)
                    return state
                }
                fun snapshot(caseId: String, stage: String, frame: Int) {
                    val root = requireNotNull(decor.parent)
                    val rootRect = android.graphics.Rect(0, 0, decor.width, decor.height)
                    val rootVisible = root.getChildVisibleRect(decor, rootRect, null)
                    val buttons = org.json.JSONArray()
                    for (button in listOf(confirm, cancel)) {
                        val buttonToGlobal = android.graphics.Matrix().also { button.transformMatrixToGlobal(it) }
                        val visible = android.graphics.Rect()
                        val visibleResult = button.getLocalVisibleRect(visible)
                        val ancestors = org.json.JSONArray()
                        var firstClip: String? = null
                        var ancestor = button.parent as? android.view.ViewGroup
                        while (ancestor != null) {
                            val state = viewState(ancestor)
                            val ancestorToGlobal = android.graphics.Matrix()
                            ancestor.transformMatrixToGlobal(ancestorToGlobal)
                            val globalToAncestor = android.graphics.Matrix()
                            val invertible = ancestorToGlobal.invert(globalToAncestor)
                            val transform = android.graphics.Matrix().apply { setConcat(globalToAncestor, buttonToGlobal) }
                            val buttonBounds = android.graphics.RectF(0f, 0f, button.width.toFloat(), button.height.toFloat())
                            if (invertible) transform.mapRect(buttonBounds)
                            val outer = android.graphics.RectF(0f, 0f, ancestor.width.toFloat(), ancestor.height.toFloat())
                            val padded = android.graphics.RectF(ancestor.paddingLeft.toFloat(), ancestor.paddingTop.toFloat(),
                                (ancestor.width - ancestor.paddingRight).toFloat(), (ancestor.height - ancestor.paddingBottom).toFloat())
                            val paddingActive = ancestor.clipToPadding &&
                                (ancestor.paddingLeft != 0 || ancestor.paddingTop != 0 || ancestor.paddingRight != 0 || ancestor.paddingBottom != 0)
                            val explicit = ancestor.clipBounds?.let { android.graphics.RectF(it) }
                            val outerClip = ancestor.clipChildren && !outer.contains(buttonBounds)
                            val paddingClip = paddingActive && !padded.contains(buttonBounds)
                            val explicitClip = explicit != null && !explicit.contains(buttonBounds)
                            val candidate = invertible && (outerClip || paddingClip || explicitClip)
                            state.put("buttonBounds", org.json.JSONArray(listOf(buttonBounds.left, buttonBounds.top, buttonBounds.right, buttonBounds.bottom)))
                                .put("transformInvertible", invertible).put("clipsButtonCandidate", candidate)
                                .put("outerClip", outerClip).put("paddingClip", paddingClip).put("explicitClip", explicitClip)
                            if (candidate && firstClip == null) firstClip = ancestor.javaClass.simpleName
                            ancestors.put(state)
                            ancestor = ancestor.parent as? android.view.ViewGroup
                        }
                        buttons.put(viewState(button).put("text", button.text).put("visibleResult", visibleResult)
                            .put("visibleRect", rect(visible)).put("firstClippingCandidate", firstClip ?: org.json.JSONObject.NULL)
                            .put("ancestors", ancestors))
                    }
                    val children = org.json.JSONArray()
                    for (index in 0 until buttonBar.childCount) {
                        val child = buttonBar.getChildAt(index)
                        if (child.visibility == android.view.View.VISIBLE) children.put(viewState(child))
                    }
                    val attrs = window.attributes
                    println("STOP_DIALOG_MATRIX " + org.json.JSONObject().put("case", caseId).put("stage", stage).put("frame", frame)
                        .put("sdk", android.os.Build.VERSION.SDK_INT).put("elapsed", android.os.SystemClock.elapsedRealtime())
                        .put("uptime", android.os.SystemClock.uptimeMillis()).put("frameDelayNanos", frameDelay.toNanos())
                        .put("actualPhase", RecordingStopConfirmation.pending()?.window?.phase(android.os.SystemClock.elapsedRealtime())?.name)
                        .put("rootWidth", ReflectionHelpers.getField<Int>(root, "mWidth"))
                        .put("rootHeight", ReflectionHelpers.getField<Int>(root, "mHeight"))
                        .put("rootVisible", rootVisible).put("rootRect", rect(rootRect)).put("decor", viewState(decor))
                        .put("window", org.json.JSONObject().put("width", attrs.width).put("height", attrs.height)
                            .put("gravity", attrs.gravity).put("x", attrs.x).put("y", attrs.y).put("focused", decor.hasWindowFocus())
                            .put("focusedView", window.currentFocus?.let(::viewState) ?: org.json.JSONObject.NULL))
                        .put("bar", viewState(buttonBar).put("orientation", buttonBar.orientation).put("gravity", buttonBar.gravity)
                            .put("baselineAligned", buttonBar.isBaselineAligned).put("children", children))
                        .put("buttons", buttons))
                }
                fun ready(width: Int): Boolean {
                    val root = requireNotNull(decor.parent)
                    val bounds = android.graphics.Rect(0, 0, decor.width, decor.height)
                    val visible = android.graphics.Rect(bounds)
                    return decor.width == width && decor.height > 0 &&
                        ReflectionHelpers.getField<Int>(root, "mWidth") == decor.width &&
                        ReflectionHelpers.getField<Int>(root, "mHeight") >= decor.height && !decor.isLayoutRequested &&
                        root.getChildVisibleRect(decor, visible, null) && visible == bounds
                }
                for (direction in listOf(android.view.View.LAYOUT_DIRECTION_LTR, android.view.View.LAYOUT_DIRECTION_RTL)) {
                    buttonBar.layoutDirection = direction
                    val orientations = mutableSetOf<Int>()
                    for (widthDp in listOf(220, 320, 480)) {
                        val width = (widthDp * density).toInt()
                        val caseId = "$expectedPhase/dir=$direction/width=$widthDp"
                        var frame = 0
                        var preDraws = 0
                        val observer = decor.viewTreeObserver
                        val preDraw = android.view.ViewTreeObserver.OnPreDrawListener {
                            if (preDraws++ < 8) snapshot(caseId, "pre-draw", frame)
                            true
                        }
                        fun bounds(button: android.widget.Button) = android.graphics.Rect(0, 0, button.width, button.height).also {
                            decor.offsetDescendantRectToMyCoords(button, it)
                        }
                        fun validate(stage: String) {
                            val label = "$caseId/$stage/frame=$frame"
                            check { assertEquals(label, expectedPhase, requireNotNull(RecordingStopConfirmation.pending()).window
                                .phase(android.os.SystemClock.elapsedRealtime())) }
                            check { assertEquals(label, expectedPhase == StopConfirmationPhase.ACTIVE, confirm.isEnabled) }
                            check { assertEquals(label, direction, buttonBar.layoutDirection) }
                            check { assertTrue("$label root readiness", ready(width)) }
                            orientations += buttonBar.orientation
                            val positive = bounds(confirm)
                            val negative = bounds(cancel)
                            check { assertTrue("$label buttons must have nonempty bounds: $positive, $negative", !positive.isEmpty && !negative.isEmpty) }
                            val gap = maxOf(positive.left - negative.right, negative.left - positive.right,
                                positive.top - negative.bottom, negative.top - positive.bottom)
                            check { assertTrue("$label filled buttons need a 12dp gap: positive=$positive negative=$negative gap=$gap", gap >= minimumGap) }
                            for (rect in listOf(positive, negative)) {
                                check { assertTrue("$label button clipped by dialog: $rect in ${decor.width}x${decor.height}",
                                    rect.left >= 0 && rect.top >= 0 && rect.right <= decor.width && rect.bottom <= decor.height) }
                            }
                            for (button in listOf(confirm, cancel)) {
                                val visible = android.graphics.Rect()
                                val rootRect = android.graphics.Rect(0, 0, decor.width, decor.height)
                                val root = requireNotNull(decor.parent)
                                val rootVisible = root.getChildVisibleRect(decor, rootRect, null)
                                val rootWidth = runCatching { ReflectionHelpers.getField<Int>(root, "mWidth") }.getOrNull()
                                val rootHeight = runCatching { ReflectionHelpers.getField<Int>(root, "mHeight") }.getOrNull()
                                val ancestors = generateSequence(button as android.view.View) { it.parent as? android.view.View }
                                    .joinToString(" -> ") { view ->
                                        "${view.javaClass.simpleName}[${view.left},${view.top},${view.right},${view.bottom};" +
                                            "scroll=${view.scrollX},${view.scrollY};visibility=${view.visibility};" +
                                            "clip=${(view as? android.view.ViewGroup)?.clipChildren},${(view as? android.view.ViewGroup)?.clipToPadding}]"
                                    }
                                val message = "$label action must remain visible through clipping ancestors: " +
                                    "button=${button.text} rootVisible=$rootVisible rootRect=$rootRect rootSize=${rootWidth}x$rootHeight " +
                                    "decor=${decor.width}x${decor.height} ancestors=$ancestors"
                                check { assertTrue(message, button.getLocalVisibleRect(visible)) }
                                check { assertEquals(message, android.graphics.Rect(0, 0, button.width, button.height), visible) }
                            }
                        }
                        snapshot(caseId, "before-request", frame)
                        observer.addOnPreDrawListener(preDraw)
                        try {
                            window.setLayout(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
                            decor.requestLayout()
                            snapshot(caseId, "requested", frame)
                            var firstReady = false
                            repeat(8) {
                                frame = it + 1
                                requireBudget("$caseId/frame=$frame", frameDelay.toMillis() + 1)
                                shadowOf(Looper.getMainLooper()).idleFor(frameDelay)
                                if (!firstReady && ready(width)) {
                                    firstReady = true
                                    snapshot(caseId, "first-ready", frame)
                                    validate("first-ready")
                                }
                            }
                            check { assertTrue("$caseId root did not settle in eight frames", firstReady) }
                            snapshot(caseId, "frame-eight", frame)
                            validate("frame-eight")
                        } finally { if (observer.isAlive) observer.removeOnPreDrawListener(preDraw) }
                        if (expectedPhase == StopConfirmationPhase.ACTIVE && direction == android.view.View.LAYOUT_DIRECTION_RTL &&
                            widthDp == 480 && buttonBar.orientation == android.widget.LinearLayout.HORIZONTAL) {
                            val originalConfirm = confirm.layoutParams as android.widget.LinearLayout.LayoutParams
                            val originalCancel = cancel.layoutParams as android.widget.LinearLayout.LayoutParams
                            snapshot(caseId, "gravity-probe-before", frame)
                            try {
                                for (button in listOf(confirm, cancel)) {
                                    button.layoutParams = android.widget.LinearLayout.LayoutParams(
                                        button.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
                                        gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
                                    }
                                }
                                decor.requestLayout()
                                repeat(8) {
                                    frame = it + 1
                                    requireBudget("$caseId/gravity-probe/frame=$frame", frameDelay.toMillis() + 1)
                                    shadowOf(Looper.getMainLooper()).idleFor(frameDelay)
                                }
                                snapshot(caseId, "gravity-probe-after", frame)
                                validate("gravity-probe-after")
                            } finally {
                                confirm.layoutParams = originalConfirm
                                cancel.layoutParams = originalCancel
                                decor.requestLayout()
                                snapshot(caseId, "gravity-probe-restored-requested", frame)
                            }
                        }
                    }
                    check { assertEquals("$expectedPhase/dir=$direction exercise both side-by-side and stacked button bars", setOf(
                        android.widget.LinearLayout.HORIZONTAL, android.widget.LinearLayout.VERTICAL), orientations) }
                }
            }
            fun filledColor(button: android.widget.Button): Int {
                val background = button.background.current
                val shape = if (background is android.graphics.drawable.RippleDrawable)
                    background.getDrawable(0) else background
                return requireNotNull((shape as android.graphics.drawable.GradientDrawable).color).defaultColor
            }
            check { assertFalse(confirm.isEnabled) }
            val reservedWidth = confirm.minWidth
            check { assertEquals(android.graphics.Color.rgb(207, 216, 215), filledColor(confirm)) }
            check { assertTrue(cancel.isEnabled) }
            check { assertEquals(android.graphics.Color.rgb(227, 227, 227), filledColor(cancel)) }
            assertSeparatedButtons(StopConfirmationPhase.WAITING)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
            check { assertTrue(confirm.isEnabled) }
            check { assertEquals(reservedWidth, confirm.minWidth) }
            assertSeparatedButtons(StopConfirmationPhase.ACTIVE)
            val normal = android.graphics.Color.rgb(0, 108, 103)
            val focused = android.graphics.Color.rgb(0, 77, 73)
            check { assertEquals("focused=${confirm.isFocused} pressed=${confirm.isPressed} " +
                "drawableStates=${confirm.drawableState.joinToString()}",
                if (confirm.isFocused || confirm.isPressed) focused else normal, filledColor(confirm)) }
            val originalState = confirm.background.state.clone()
            try {
                confirm.background.state = intArrayOf(android.R.attr.state_enabled)
                check { assertEquals(normal, filledColor(confirm)) }
                confirm.background.state = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_focused)
                check { assertEquals(focused, filledColor(confirm)) }
                confirm.background.state = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed)
                check { assertEquals(focused, filledColor(confirm)) }
            } finally { confirm.background.state = originalState }
            check { assertEquals(android.graphics.Color.rgb(227, 227, 227), filledColor(cancel)) }
            org.junit.runners.model.MultipleFailureException.assertEmpty(failures)
        } finally {
            try { controller.pause().stop().destroy() } finally {
                try { RecordingStopConfirmation.retire("presentation-owner") } finally {
                    org.robolectric.shadows.ShadowChoreographer.setPaused(wasChoreographerPaused)
                }
            }
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `dialog in either phase leaves raw capture USB recovery and position alarms intact`() {
        for (waiting in listOf(true, false)) {
            val io = StartupIo("live-recording"); startupIo = io
            val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
            val service = serviceController.get()
            val activityController = Robolectric.buildActivity(android.app.Activity::class.java).setup()
            val activity = activityController.get()
            org.rtkcollector.app.settings.StopConfirmationSettings(activity).timing =
                StopConfirmationTiming(if (waiting) 60 else 1, 120)
            val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
            val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
                config = base.config.copy(initCommands = emptyList(), baudSwitchCommands = emptyList(),
                    modeCommands = emptyList(), shutdownCommands = emptyList(), profileBaud = 230400, serialBaud = 230400))
            val expected = java.io.ByteArrayOutputStream()
            fun await(label: String, advanceRecoveryClock: Boolean = false, condition: () -> Boolean) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (!condition() && System.nanoTime() < deadline) {
                    val mainLooper = shadowOf(Looper.getMainLooper())
                    // A detach can cancel an in-flight reopen and start a retry delay.
                    // Wall-clock sleeps do not advance Robolectric's elapsedRealtime.
                    if (advanceRecoveryClock) mainLooper.idleFor(java.time.Duration.ofMillis(10))
                    else mainLooper.idle()
                    Thread.sleep(10)
                }
                assertTrue("$label (waiting=$waiting, state=${field("state").get(service)})", condition())
            }
            fun alarms() = (field("alarmController").get(service) as RecordingAlarmController).snapshot()
            fun hasAlarm(category: AlarmCategory) = alarms().activeEpisodes.any { it.id.cause.category == category }
            fun hasSound(category: AlarmCategory) = alarms().cues.any {
                it.id.episode.cause.category == category && it.material is AlarmCueMaterial.Pattern
            }
            fun send(bytes: ByteArray, recovering: Boolean = false) {
                expected.write(bytes)
                // Model a real endpoint: the transport may request one packet at a time.
                bytes.asList().chunked(64).forEach { io.incoming.add(it.toByteArray()) }
                await("receiver bytes not recorded", advanceRecoveryClock = recovering) {
                    (field("state").get(service) as RecordingServiceState).receiverRxBytes == expected.size().toLong()
                }
            }
            val gga = "\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n".toByteArray(Charsets.US_ASCII)
            try {
                expected.write(armStreamProof(service, io))
                startWithUsb(service, snapshot)
                await("capture worker not started") { (field("captureThread").get(service) as? Thread)?.isAlive == true }
                await("alarm policy not ready") { alarms().generation == field("alarmGeneration").getLong(service) }
                await("recording session not published") {
                    val state = field("state").get(service) as RecordingServiceState
                    state.lifecycle == RecordingLifecycleState.RECORDING && state.sessionPath != null
                }
                val raw = java.io.File((field("state").get(service) as RecordingServiceState).sessionPath!!, "receiver-rx.raw")
                org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
                val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
                val request = requireNotNull(RecordingStopConfirmation.pending())
                if (!waiting) shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
                val phase = if (waiting) StopConfirmationPhase.WAITING else StopConfirmationPhase.ACTIVE
                assertEquals(phase, request.window.phase(android.os.SystemClock.elapsedRealtime()))

                send(gga)
                await("decoded position not accepted by alarm policy") {
                    val policy = ReflectionHelpers.getField<RecordingAlarmPolicy>(field("alarmController").get(service), "policy")
                    ReflectionHelpers.getField<Long?>(policy, "lastValid") != null
                }
                // Keep receiver bytes flowing, but withhold a fresh position past its normal loss deadline.
                send(byteArrayOf(1, 2, 3))
                val lossDelay = (field("alarmSettingsSnapshot").get(service) as AlarmSettingsSnapshot).positionLossDelayMillis
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(lossDelay + 1_000))
                await("position-loss alarm not raised") { hasAlarm(AlarmCategory.POSITION_LOST) }
                assertTrue("dialog must not acknowledge or suppress the positioning sound cue", hasSound(AlarmCategory.POSITION_LOST))
                send(gga)
                await("position-loss alarm not recovered") { !hasAlarm(AlarmCategory.POSITION_LOST) }

                val device = (service.getSystemService(Context.USB_SERVICE) as UsbManager).deviceList.values.single()
                val opens = io.successfulOpens.get()
                io.disconnected = true
                await("USB read failure not exercised") { io.readFailures.get() > 0 }
                service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
                await("failed USB reopen not exercised", advanceRecoveryClock = true) { io.openFailures.get() > 0 }
                await("connection-loss alarm not raised") { hasAlarm(AlarmCategory.CONNECTION_LOST) }
                val evidenceOwner = ReflectionHelpers.getField<org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner>(
                    service, "recoveryEvidence")
                val interruption = requireNotNull(evidenceOwner.current())
                val expectedFailures = io.openFailures.get() + 3
                await("repeated USB reopen failures not exercised", advanceRecoveryClock = true) {
                    io.openFailures.get() >= expectedFailures
                }
                assertSame(interruption, evidenceOwner.current())
                assertTrue("disconnect sound cue must remain active", hasSound(AlarmCategory.CONNECTION_LOST))
                assertTrue(dialog.isShowing)
                assertTrue((field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).get())
                assertFalse((field("stopping").get(service) as java.util.concurrent.atomic.AtomicBoolean).get())
                assertSame(request, RecordingStopConfirmation.pending())

                io.disconnected = false
                expected.write(armStreamProof(service, io))
                await("USB capture did not reopen", advanceRecoveryClock = true) { io.successfulOpens.get() > opens }
                await("connection-loss alarm not recovered", advanceRecoveryClock = true) { !hasAlarm(AlarmCategory.CONNECTION_LOST) }
                send(gga, recovering = true)
                await("position alarm remained after receiver recovery") { !hasAlarm(AlarmCategory.POSITION_LOST) }
                assertTrue(dialog.isShowing)
                assertEquals(phase, request.window.phase(android.os.SystemClock.elapsedRealtime()))
                assertNull("dialog must not dispatch Stop", shadowOf(activity).nextStartedService)

                // Explicit test cleanup only, after all dialog-open recording assertions.
                service.onStartCommand(RecordingForegroundService.fixedBaseStopIntent(service, snapshot.sessionId), 0, 2)
                awaitStop(service)
                assertArrayEquals(expected.toByteArray(), raw.readBytes())
                val diagnostics = ReflectionHelpers.getField<Lazy<org.rtkcollector.app.diagnostics.RuntimeDiagnostics>>(
                    service, "runtimeDiagnostics\$delegate").value
                assertTrue(diagnostics.flushForSnapshot())
                val store = org.rtkcollector.app.diagnostics.DiagnosticsStore(service.filesDir)
                val archive = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(service.cacheDir)
                    .exportRuntimeLogs(store, store.status(false, false))
                try {
                    java.util.zip.ZipFile(archive).use { zip ->
                        val records = zip.entries().asSequence().filter {
                            it.name.startsWith("essential/") && it.name.endsWith(".jsonl")
                        }.flatMap { entry ->
                            zip.getInputStream(entry).bufferedReader().use { reader ->
                                reader.readLines().filter(String::isNotBlank).map { org.json.JSONObject(it) }
                            }.asSequence()
                        }.toList()
                        val recovered = records.last { it.optString("type") == "receiver-stream-verified" }
                        val attributes = recovered.getJSONObject("attributes")
                        assertEquals(interruption.number.toString(), attributes.getString("incidentId"))
                        val first = records.single {
                            it.optString("type") == "usb-reconnect-attempt-failed" &&
                                it.optJSONObject("attributes")?.optString("ownerId") == attributes.getString("ownerId") &&
                                it.optJSONObject("attributes")?.optString("incidentId") == interruption.number.toString()
                        }
                        assertEquals("WARNING", first.getString("severity"))
                        val summaries = records.filter {
                            it.optString("repeatedCode") == "usb-reconnect-attempt-failed" &&
                                it.optJSONObject("attributes")?.optString("ownerId") == attributes.getString("ownerId") &&
                                it.optJSONObject("attributes")?.optString("incidentId") == interruption.number.toString()
                        }
                        assertTrue(summaries.sumOf { it.getLong("additional") } >= 2L)
                        assertTrue(summaries.all { records.indexOf(it) < records.indexOf(recovered) })
                    }
                } finally {
                    archive.delete()
                }
            } finally {
                io.disconnected = false; io.release.countDown()
                activityController.pause().stop().destroy()
                serviceController.destroy(); awaitStop(service)
                RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
            }
        }
    }

    @Test fun `startup rejected before USB preparation does not retain confirmation authority`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString())
        try {
            val token = RecordingSetupBridge.stageStart(snapshot)
            service.onStartCommand(Intent(service, RecordingForegroundService::class.java)
                .setAction(RecordingForegroundService.ACTION_START)
                .putExtra(RecordingForegroundService.EXTRA_SETUP_TOKEN, token), 0, 1)
            assertFalse((field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).get())
            assertNull(RecordingStopConfirmation.open("home", android.os.SystemClock.elapsedRealtime(), StopConfirmationTiming()))
        } finally { controller.destroy(); awaitStop(service); RecordingSetupBridge.stop(snapshot.sessionId) }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `actual startup ownership fences old confirmed Stop after new Start and accepts base handoff`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        var oldStop: Intent? = null
        try {
            repeat(2) { index ->
                val io = StartupIo("usb-open"); startupIo = io
                val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
                val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
                    config = base.config.copy(shutdownCommands = emptyList()))
                try {
                    startWithUsb(service, snapshot)
                    assertTrue(io.entered.await(10, TimeUnit.SECONDS))
                    val running = field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean
                    if (index == 0) {
                        val request = requireNotNull(RecordingStopConfirmation.open("home", android.os.SystemClock.elapsedRealtime(), StopConfirmationTiming()))
                        assertEquals(snapshot.sessionId, request.ownerId)
                        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
                        oldStop = RecordingForegroundService.confirmedStopIntent(service, request.requestId)
                        // Leave A's confirmation outstanding; retire A through an independent accepted path.
                        service.onStartCommand(RecordingForegroundService.fixedBaseStopIntent(service, snapshot.sessionId), 0, 2)
                    } else {
                        service.onStartCommand(oldStop, 0, 3)
                        assertTrue("old confirmation stopped new session", running.get())
                        val fresh = requireNotNull(RecordingStopConfirmation.open("home", android.os.SystemClock.elapsedRealtime(), StopConfirmationTiming()))
                        assertEquals("new Start must replace production authority", snapshot.sessionId, fresh.ownerId)
                        service.onStartCommand(RecordingForegroundService.stopIntent(service)
                            .putExtra(AlarmActions.GENERATION, 0L), 0, 4)
                        assertTrue("terminal alarm action stopped active session", running.get())
                        service.onStartCommand(RecordingForegroundService.fixedBaseStopIntent(service, snapshot.sessionId), 0, 5)
                    }
                    assertFalse(running.get())
                } finally { io.release.countDown(); awaitStop(service); RecordingSetupBridge.stop(snapshot.sessionId) }
            }
        } finally { startupIo?.release?.countDown(); controller.destroy(); awaitStop(service); startupIo = null }
    }

    @Test fun `dialog Cancel Back and recreation revoke authorization without service requests`() {
        val controller = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val activity = controller.get()
        RecordingStopConfirmation.activate("dialog-owner")
        try {
            for (back in listOf(false, true)) {
                org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "recovery")
                val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
                if (back) dialog.cancel() else dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                assertNull(RecordingStopConfirmation.pending())
                assertNull(shadowOf(activity).nextStartedService)
            }
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
            val previous = requireNotNull(RecordingStopConfirmation.pending())
            controller.recreate()
            assertNull(RecordingStopConfirmation.pending())
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(controller.get(), "home")
            val next = requireNotNull(RecordingStopConfirmation.pending())
            assertNotEquals(previous.requestId, next.requestId)
            assertEquals(StopConfirmationPhase.WAITING, next.window.phase(android.os.SystemClock.elapsedRealtime()))
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.dismissForNavigation(controller.get())
            assertNull(RecordingStopConfirmation.pending())
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(controller.get(), "home")
            val reopened = requireNotNull(RecordingStopConfirmation.pending())
            assertNotEquals(next.requestId, reopened.requestId)
            assertEquals(StopConfirmationPhase.WAITING, reopened.window.phase(android.os.SystemClock.elapsedRealtime()))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(reopened.requestId, RecordingStopConfirmation.pending()?.requestId)
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.dismissForNavigation(controller.get())
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(RecordingStopConfirmation.pending())
            assertNull(shadowOf(controller.get()).nextStartedService)
        } finally { controller.pause().stop().destroy(); RecordingStopConfirmation.retire("dialog-owner") }
    }

    @Test fun `overdue refresh preserves cancellation before queued dismissal listener`() {
        val controller = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val activity = controller.get()
        val outcomes = mutableListOf<String>()
        RecordingStopConfirmation.activate("dialog-owner") { outcome, _ -> outcomes += outcome }
        try {
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
            val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            var message: android.os.Message? = ReflectionHelpers.getField(Looper.getMainLooper().queue, "mMessages")
            var refresh: StopConfirmationRefreshLoop? = null
            while (message != null) {
                val current = message
                if (current.callback is StopConfirmationRefreshLoop) {
                    refresh = current.callback as StopConfirmationRefreshLoop
                    break
                }
                message = ReflectionHelpers.getField(current, "next")
            }
            val queuedRefresh = requireNotNull(refresh)
            dialog.dismiss()
            assertFalse(dialog.isShowing)
            assertEquals(listOf("opened"), outcomes)
            // Simulate an overdue callback already delivered before onDismiss cleans up.
            queuedRefresh.run()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("opened", "cancelled"), outcomes)
            assertNull(RecordingStopConfirmation.pending())
            assertNull(shadowOf(activity).nextStartedService)
        } finally { controller.pause().stop().destroy(); RecordingStopConfirmation.retire("dialog-owner") }
    }

    @Test fun `pause revokes waiting and active requests before delayed dismissal without revoking replacement`() {
        for (elapsedSeconds in listOf(0L, 2L)) {
            val controller = Robolectric.buildActivity(android.app.Activity::class.java).setup()
            val activity = controller.get()
            val outcomes = mutableListOf<String>()
            RecordingStopConfirmation.activate("dialog-owner") { outcome, _ -> outcomes += outcome }
            try {
                org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
                if (elapsedSeconds > 0) shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(elapsedSeconds))
                controller.pause()
                assertNull(RecordingStopConfirmation.pending())
                assertEquals(listOf("opened", "backgrounded"), outcomes)
                assertNull(shadowOf(activity).nextStartedService)
                val replacement = requireNotNull(RecordingStopConfirmation.open("replacement",
                    android.os.SystemClock.elapsedRealtime(), StopConfirmationTiming()))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(replacement.requestId, RecordingStopConfirmation.pending()?.requestId)
            } finally { controller.stop().destroy(); RecordingStopConfirmation.retire("dialog-owner") }
        }
    }

    class FailedStopDispatchActivity : android.app.Activity() {
        override fun startService(service: Intent): android.content.ComponentName? =
            throw IllegalStateException("Stop dispatch unavailable for test")
    }

    @Test fun `pause after failed dispatch immediately revokes authorization`() {
        val controller = Robolectric.buildActivity(FailedStopDispatchActivity::class.java).setup()
        val activity = controller.get()
        RecordingStopConfirmation.activate("dialog-owner")
        try {
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
            val button = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
                .getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            assertTrue(button.isEnabled)
            button.performClick()
            controller.pause()
            assertNull(RecordingStopConfirmation.pending())
            assertNull(shadowOf(activity).nextStartedService)
        } finally { controller.stop().destroy(); RecordingStopConfirmation.retire("dialog-owner") }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `successful dialog confirmation submits one service-owned Stop during startup`() {
        val io = StartupIo("usb-open"); startupIo = io
        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        val activityController = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val activity = activityController.get()
        var activityPaused = false
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(), config = base.config.copy(shutdownCommands = emptyList()))
        try {
            startWithUsb(service, snapshot); assertTrue(io.entered.await(10, TimeUnit.SECONDS))
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
            val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            val button = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            button.performClick(); assertNull(shadowOf(activity).nextStartedService)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
            assertTrue("confirmation must be visibly usable", button.isEnabled)
            assertEquals("Confirm (10s)", button.text.toString())
            button.performClick(); button.performClick()
            val intent = requireNotNull(shadowOf(activity).nextStartedService)
            assertNull(shadowOf(activity).nextStartedService)
            val pending = requireNotNull(RecordingStopConfirmation.pending())
            shadowOf(Looper.getMainLooper()).idle()
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
            assertSame(dialog, org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog())
            assertFalse(dialog.isShowing)
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.dismissForNavigation(activity)
            activityController.pause(); activityPaused = true
            assertEquals(pending.requestId, RecordingStopConfirmation.pending()?.requestId)
            service.onStartCommand(intent, 0, 2)
            assertFalse((field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).get())
            service.onStartCommand(intent, 0, 3)
            assertNull(RecordingStopConfirmation.pending())
        } finally {
            io.release.countDown(); awaitStop(service); serviceController.destroy()
            if (!activityPaused) activityController.pause()
            activityController.stop().destroy(); RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test fun `expired submitted request allows a fresh confirmation instead of blocking retries`() {
        val serviceController = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = serviceController.get()
        val running = field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean
        running.set(true)
        field("activeSetupSessionId").set(service, "dialog-owner")
        val controller = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val activity = controller.get()
        RecordingStopConfirmation.activate("dialog-owner")
        try {
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
            val original = requireNotNull(RecordingStopConfirmation.pending())
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
            org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
                .getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            val oldStop = requireNotNull(shadowOf(activity).nextStartedService)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(10))
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
            val fresh = requireNotNull(RecordingStopConfirmation.pending())
            assertNotEquals(original.requestId, fresh.requestId)
            assertEquals(StopConfirmationPhase.WAITING, fresh.window.phase(android.os.SystemClock.elapsedRealtime()))
            service.onStartCommand(oldStop, 0, 1)
            assertTrue(running.get())
            assertEquals(fresh.requestId, RecordingStopConfirmation.pending()?.requestId)
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.dismissForNavigation(activity)
            assertNull(RecordingStopConfirmation.pending())
        } finally {
            controller.pause().stop().destroy(); RecordingStopConfirmation.retire("dialog-owner")
            serviceController.destroy(); awaitStop(service)
        }
    }

    @Test fun `unconfirmed expired and previous-session Stop cannot stop current recording`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val running = field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean
        try {
            running.set(true)
            field("activeSetupSessionId").set(service, "session-A")
            RecordingStopConfirmation.activate("session-A")
            service.onStartCommand(RecordingForegroundService.stopIntent(service), 0, 1)
            assertTrue(running.get())
            val expired = requireNotNull(RecordingStopConfirmation.open("home", android.os.SystemClock.elapsedRealtime(), StopConfirmationTiming(1, 1)))
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
            service.onStartCommand(RecordingForegroundService.confirmedStopIntent(service, expired.requestId), 0, 2)
            assertTrue(running.get())
            RecordingStopConfirmation.cancel(expired.requestId)
            val old = requireNotNull(RecordingStopConfirmation.open("home", android.os.SystemClock.elapsedRealtime(), StopConfirmationTiming()))
            field("activeSetupSessionId").set(service, "session-B")
            RecordingStopConfirmation.activate("session-B")
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
            service.onStartCommand(RecordingForegroundService.confirmedStopIntent(service, old.requestId), 0, 3)
            assertTrue(running.get())
            service.onStartCommand(RecordingForegroundService.fixedBaseStopIntent(service, "session-A"), 0, 4)
            assertTrue(running.get())
        } finally { controller.destroy(); awaitStop(service) }
    }

    @Test fun `dialog delay and timeout leave recording running and cancel on background`() {
        val activityController = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val activity = activityController.get()
        val settings = org.rtkcollector.app.settings.StopConfirmationSettings(activity)
        settings.timing = StopConfirmationTiming(2, 10)
        RecordingStopConfirmation.activate("dialog-owner")
        try {
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
            val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            val confirm = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            assertFalse(confirm.isEnabled); assertEquals("Confirm (2s)", confirm.text.toString())
            val request = requireNotNull(RecordingStopConfirmation.pending())
            val beforeElapsed = android.os.SystemClock.elapsedRealtime()
            val beforeUptime = android.os.SystemClock.uptimeMillis()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
            val now = android.os.SystemClock.elapsedRealtime()
            assertTrue("elapsed=$now uptime=${android.os.SystemClock.uptimeMillis()} " +
                "elapsedDelta=${now - beforeElapsed} uptimeDelta=${android.os.SystemClock.uptimeMillis() - beforeUptime} " +
                "window=${request.window} phase=${request.window.phase(now)} remaining=${request.window.remainingSeconds(now)} " +
                "label=${confirm.text} visible=${dialog.isShowing} pending=${RecordingStopConfirmation.pending()?.requestId} " +
                "captured=${request.requestId} next=${shadowOf(Looper.getMainLooper()).nextScheduledTaskTime}", confirm.isEnabled)
            assertEquals("Confirm (10s)", confirm.text.toString())
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(9))
            assertTrue(dialog.isShowing); assertEquals("Confirm (1s)", confirm.text.toString())
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            assertFalse(dialog.isShowing); assertNull(RecordingStopConfirmation.pending())
            assertNull(shadowOf(activity).nextStartedService)
            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(activity, "home")
            activityController.pause()
            assertFalse(org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().isShowing)
            assertNull(RecordingStopConfirmation.pending()); assertNull(shadowOf(activity).nextStartedService)
        } finally { RecordingStopConfirmation.retire("dialog-owner"); activityController.stop().destroy() }
    }

    internal fun confirmedStopForTest(service: RecordingForegroundService): Intent {
        val owner = field("activeSetupSessionId").get(service) as? String ?: "test-owner".also {
            field("activeSetupSessionId").set(service, it)
            // Older finalization fixtures seed fields instead of starting a receiver.
            RecordingStopConfirmation.activate(it)
        }
        val request = requireNotNull(RecordingStopConfirmation.open("test", android.os.SystemClock.elapsedRealtime(), StopConfirmationTiming()))
        assertEquals("production startup must install confirmation ownership", owner, request.ownerId)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        return RecordingForegroundService.confirmedStopIntent(service, request.requestId)
    }
    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `Stop rechecks late reconnect handle retirement after capture exits`() {
        val io = StartupIo("usb-open"); startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val delegate = PathRecordingSessionWriters.open(java.nio.file.Files.createTempDirectory("late-usb-close"))
        val transport = org.rtkcollector.app.usb.AndroidUsbSerialTransport(
            service.getSystemService(Context.USB_SERVICE) as UsbManager, testUsbDevice(service),
            org.rtkcollector.app.usb.UsbSerialOpenOptions(230400))
        val lease = requireNotNull(ProcessReceiverConnectionOwnership.tryAcquire())
        val worker = Thread {
            try { transport.open() } finally {
                runCatching { transport.close() }
                synchronized(field("captureThreadLock").get(service)) { field("captureThread").set(service, null) }
            }
        }
        try {
            field("writers").set(service, delegate); field("reconnectTransport").set(service, transport)
            field("receiverConnectionLease").set(service, lease); field("captureThread").set(service, worker)
            (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
            worker.start(); assertTrue(io.entered.await(5, TimeUnit.SECONDS))
            service.onStartCommand(confirmedStopForTest(service), 0, 1)
            val waitingUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            fun coordinatorJoining(): Boolean = Thread.getAllStackTraces().any { (thread, frames) ->
                thread.name == "rtkcollector-stop-coordinator" && thread.state == Thread.State.TIMED_WAITING &&
                    frames.any { it.methodName.startsWith("tryStopCapture") }
            }
            while (!coordinatorJoining() && System.nanoTime() < waitingUntil) Thread.sleep(5)
            assertTrue("Stop must complete initial retirement and reach the producer barrier", coordinatorJoining())
            io.closeFailures.set(100); io.release.countDown(); worker.join(5_000)
            assertFalse(worker.isAlive)
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (io.closes.get() < 2 && System.nanoTime() < until) Thread.sleep(10)
            assertTrue(io.closes.get() >= 2)
            assertTrue(transport.hasPendingConnection)
            assertTrue(ProcessReceiverConnectionOwnership.isOwned)
            assertNotNull(field("writers").get(service))
            io.closeFailures.set(0); awaitStop(service)
            assertFalse(transport.hasPendingConnection)
            assertFalse(ProcessReceiverConnectionOwnership.isOwned)
        } finally {
            io.closeFailures.set(0); io.release.countDown(); worker.join(5_000)
            controller.destroy(); awaitStop(service); lease.close(); delegate.closeAll(); startupIo = null
        }
    }

    @Test fun `disconnected persistent write only journals a typed rejection in Verbose`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val directory = java.nio.file.Files.createTempDirectory("persistent-write-rejected")
        val store = org.rtkcollector.app.diagnostics.DiagnosticsStore(directory.toFile())
        var verbose = false
        val diagnostics = org.rtkcollector.app.diagnostics.RuntimeDiagnostics(
            store, submit = { _, task -> task.run() }, enabled = { verbose },
        )
        val request = Intent(service, RecordingForegroundService::class.java)
            .setAction(RecordingForegroundService.ACTION_WRITE_PERSISTENT_RECEIVER_CONFIG)
            .putStringArrayListExtra(RecordingForegroundService.EXTRA_PERSISTENT_COMMANDS,
                arrayListOf("private-command-canary"))
        try {
            field("runtimeDiagnostics\$delegate").set(service, lazyOf(diagnostics))
            service.onStartCommand(request, 0, 1)
            assertTrue(diagnostics.flushForSnapshot())
            assertTrue(store.runtimeFiles().isEmpty())
            verbose = true
            service.onStartCommand(request, 0, 2)
            assertTrue(diagnostics.flushForSnapshot())
            val rows = store.runtimeFiles().flatMap { it.readLines() }.map { org.json.JSONObject(it) }
            val code = org.rtkcollector.app.diagnostics.DiagnosticCode.PERSISTENT_WRITE_REJECTED.wireCode
            val event = rows.single { it.optString("type") == code }
            assertEquals("UNAVAILABLE", event.getJSONObject("attributes").getString("causeCode"))
            assertFalse(rows.any { it.toString().contains("private-command-canary") })
            assertNull(field("persistentWriteThread").get(service))
        } finally { controller.destroy(); awaitStop(service) }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun establishedUploadFailureIsExportedWithoutInterruptingRawRecording() {
        val io = StartupIo("upload-diagnostic")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val directory = java.nio.file.Files.createTempDirectory("upload-diagnostic")
        val store = org.rtkcollector.app.diagnostics.DiagnosticsStore(directory.toFile())
        val diagnostics = org.rtkcollector.app.diagnostics.RuntimeDiagnostics(store, submit = { _, task -> task.run() }) { true }
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        var serviceStopped = false
        try {
            val password = "upload-secret-canary"
            val mountpoint = "UPLOADPRIVATECANARY"
            val peer = java.util.concurrent.atomic.AtomicReference<java.net.Socket?>()
            val serverFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
            val received = CountDownLatch(1)
            val handshake = CountDownLatch(1)
            val closePeer = CountDownLatch(1)
            val peerClosed = CountDownLatch(1)
            val expectedRaw = java.io.ByteArrayOutputStream()
            val coordinate = org.rtkcollector.app.base.AcceptedBaseCoordinate("upload-base", "Base", 0.0, 0.0,
                100.0, 100.0, 0.0, "WGS84", null, "survey", null, null, null, null, null, null, "test")

            fun frame(fields: List<Pair<Int, Long>>): ByteArray {
                val payload = ByteArray((fields.sumOf { it.first } + 7) / 8)
                var bit = 0
                fields.forEach { (width, value) ->
                    for (shift in width - 1 downTo 0) {
                        if ((value ushr shift) and 1L != 0L) {
                            payload[bit / 8] = (payload[bit / 8].toInt() or (1 shl (7 - bit % 8))).toByte()
                        }
                        bit++
                    }
                }
                val bytes = ByteArray(payload.size + 6)
                bytes[0] = 0xd3.toByte()
                bytes[1] = (payload.size ushr 8).toByte()
                bytes[2] = payload.size.toByte()
                payload.copyInto(bytes, 3)
                val crc = org.rtkcollector.core.correction.Rtcm3Extractor.crc24q(bytes, bytes.size - 3)
                repeat(3) { bytes[bytes.size - 3 + it] = (crc ushr (16 - 8 * it)).toByte() }
                return bytes
            }
            val reference = frame(listOf(12 to 1005L, 12 to 42L, 6 to 0L, 1 to 1L, 1 to 1L, 1 to 1L,
                1 to 0L, 38 to 63_782_370_000L, 1 to 0L, 1 to 0L, 38 to 0L, 2 to 0L, 38 to 0L))
            val observation = frame(listOf(12 to 1074L, 12 to 42L, 30 to 123_000L, 19 to 0L,
                64 to Long.MIN_VALUE, 32 to (1L shl 30), 1 to 1L, 8 to 80L, 10 to 0L, 15 to 5L,
                22 to 7L, 4 to 0L, 1 to 0L, 6 to 40L))
            assertTrue(org.rtkcollector.core.correction.Rtcm3MsmParser.hasCompleteBaseLayout(observation))
            val parsed = requireNotNull(org.rtkcollector.core.correction.Rtcm3ReferenceStationParser.parse(
                org.rtkcollector.core.correction.Rtcm3Extractor(validateCrc = true).accept(reference).single()))
            assertEquals(42, parsed.stationId)
            assertEquals(coordinate.latDeg, parsed.latDeg, 1e-8)
            assertEquals(coordinate.lonDeg, parsed.lonDeg, 1e-8)
            assertEquals(coordinate.ellipsoidalHeightM!!, parsed.heightM, 0.001)
            val upload = org.rtkcollector.app.profile.NtripCasterUploadProfile(
                id = "upload", name = "Upload", host = "127.0.0.1", port = server.localPort,
                mountpoint = mountpoint, username = "upload-user-canary", secretId = "upload-test-secret",
                protocolPolicy = "NTRIP_V1_ONLY",
                retryMode = org.rtkcollector.app.profile.NtripCasterUploadRetryMode.FIXED, fixedReconnectDelaySeconds = 300,
                transportMode = org.rtkcollector.core.correction.NtripTransportMode.PLAINTEXT,
                safetyRulesEnabled = true,
                safetyMaxBitrateKbps = 35, safetyBitrateWindowSeconds = 60, safetyMaxSessionUploadMb = 500)
            upload.validateForStart()
            val command = org.rtkcollector.app.profile.CommandProfile("commands", "Commands", receiverFamily = "um980",
                runtimeScript = "MODE BASE 0 0 100\nRTCM1005 COM1 10\nRTCM1074 COM1 1")
            val baud = org.rtkcollector.app.profile.UsbBaudProfile("baud", "Baud")
            val output = org.rtkcollector.app.profile.RecordingPolicyProfile("record", "Record")
            val storage = org.rtkcollector.app.profile.StorageProfile("storage", "Storage")
            fun ref(id: String, name: String) = org.rtkcollector.app.profile.ProfileReference(id, name)
            val set = org.rtkcollector.app.profile.RecordingSettingsSet.builtInFixedBase().copy(
                commandProfileRef = ref(command.id, command.name), usbBaudProfileRef = ref(baud.id, baud.name),
                recordingOutputProfileRef = ref(output.id, output.name), storageProfileRef = ref(storage.id, storage.name),
                basePositionProfileRef = ref(coordinate.id, coordinate.name),
                ntripCasterUploadProfileRef = ref(upload.id, upload.name), baseCasterUploadEnabled = true)
            val graph = org.rtkcollector.app.profile.ActiveSetupProfileGraph(
                commandProfiles = listOf(command), usbBaudProfiles = listOf(baud), ntripCasterProfiles = emptyList(),
                ntripMountpointProfiles = emptyList(), ntripCasterUploadProfiles = listOf(upload), rtklibProfiles = emptyList(),
                solutionPolicyProfiles = emptyList(), recordingOutputProfiles = listOf(output),
                storageProfiles = listOf(storage), baseCoordinates = listOf(coordinate))
            val selections = org.rtkcollector.app.profile.ActiveSetupSelections(set.id)
            val setup = org.rtkcollector.app.profile.ActiveSetupResolver.resolve(set, selections, "fixed-base", profileGraph = graph)
            assertTrue("fixed-base profile graph did not resolve", setup.canStart)
            val config = org.rtkcollector.app.profile.ActiveRecordingConfig.resolve(set, selections, graph, "Fixed base",
                { password }, currentWorkflowId = "fixed-base")
            val snapshot = RunningSetupSnapshot(java.util.UUID.randomUUID().toString(), 0, set.id, config, output,
                setup.snapshot().profileIds, emptySet(), null)
            val caster = Thread({
                try {
                    server.accept().use { socket ->
                        peer.set(socket)
                        socket.soTimeout = 5_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        check(reader.readLine() == "SOURCE $password /$mountpoint")
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        socket.getOutputStream().apply { write("ICY 200 OK\r\n\r\n".toByteArray()); flush() }
                        handshake.countDown()
                        check(socket.getInputStream().readNBytes(reference.size).contentEquals(reference))
                        received.countDown()
                        check(closePeer.await(10, TimeUnit.SECONDS))
                        socket.setSoLinger(true, 0)
                    }
                    peerClosed.countDown()
                } catch (error: Throwable) {
                    if (!server.isClosed) serverFailure.set(error)
                    peerClosed.countDown()
                }
            }, "upload-diagnostic-caster").apply { isDaemon = true; start() }
            fun state() = field("state").get(service) as RecordingServiceState
            fun send(bytes: ByteArray) { expectedRaw.write(bytes); io.incoming.add(bytes) }
            val essential = directory.resolve("diagnostics/essential/essential.jsonl").toFile()
            try {
                field("runtimeDiagnostics\$delegate").set(service, lazyOf(diagnostics))
                snapshot.config.validateForStart()
                expectedRaw.write(armStreamProof(service, io, reference))
                val token = RecordingSetupBridge.stageStart(snapshot, basePosition = coordinate)
                service.onStartCommand(Intent(service, RecordingForegroundService::class.java)
                    .setAction(RecordingForegroundService.ACTION_START)
                    .putExtra(RecordingForegroundService.EXTRA_SETUP_TOKEN, token)
                    .putExtra(RecordingForegroundService.EXTRA_USB_DEVICE, testUsbDevice(service)), 0, 1)
                awaitUsbCondition("fixed-base receiver was not promoted") { state().rawRecordingActive }
                val recorder = requireNotNull(field("activeRecorder").get(service))
                val receiver = requireNotNull(field("receiverRead").get(service))
                assertTrue("caster handshake did not finish", handshake.await(5, TimeUnit.SECONDS))
                awaitUsbCondition("upload was not admitted", advanceClock = false) { field("startupUploadAdmitted").getBoolean(service) }
                send(reference)
                assertTrue("caster did not receive the promoted reference", received.await(5, TimeUnit.SECONDS))
                val evidence = field("uploadOperatorEvidence").get(service)
                awaitUsbCondition("upload payload callback was not committed", advanceClock = false) {
                    synchronized(evidence) { ReflectionHelpers.getField<Boolean>(evidence, "payloadSeen") }
                }
                closePeer.countDown()
                assertTrue("caster did not close", peerClosed.await(5, TimeUnit.SECONDS))
                serverFailure.get()?.let { throw AssertionError("caster fixture failed: ${it.javaClass.simpleName}") }
                repeat(32) { send(observation) }
                awaitUsbCondition("no established upload interruption was journaled", advanceClock = false) {
                    runCatching { essential.readText().contains("upload-interrupted") }.getOrDefault(false)
                }
                send(noFixStreamProof)
                awaitUsbCondition("receiver bytes did not continue after upload failure", advanceClock = false) {
                    state().receiverRxBytes == expectedRaw.size().toLong()
                }
                assertEquals(RecordingLifecycleState.RECORDING, state().lifecycle)
                assertTrue(state().rawRecordingActive)
                assertSame(recorder, field("activeRecorder").get(service))
                assertSame(receiver, field("receiverRead").get(service))
                assertEquals(1, io.successfulOpens.get())
                assertTrue(diagnostics.flushForSnapshot())
                val archive = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(directory.resolve("cache").toFile())
                    .exportRuntimeLogs(store, store.status(true, false))
                java.util.zip.ZipFile(archive).use { zip ->
                    val jsonl = zip.getInputStream(requireNotNull(zip.getEntry("essential/essential.jsonl")))
                        .bufferedReader().use { it.readText() }
                    val rows = jsonl.lineSequence().filter(String::isNotBlank).map { org.json.JSONObject(it) }.toList()
                    val interruption = rows.single { it.getString("type") == "upload-interrupted" }
                    assertEquals("TRANSPORT", interruption.getJSONObject("attributes").getString("causeCode"))
                    assertFalse(rows.any { it.getString("type") in setOf("upload-start-failed", "download-start-failed", "download-interrupted") })
                    listOf(password, mountpoint, "upload-user-canary", "127.0.0.1", "127.0.0.1:${server.localPort}",
                        java.util.Base64.getEncoder().encodeToString(reference),
                        java.util.Base64.getEncoder().encodeToString(observation)).forEach {
                        assertFalse(jsonl.contains(it))
                    }
                }
                val path = requireNotNull(state().sessionPath)
                service.onStartCommand(confirmedStopForTest(service), 0, 2)
                awaitStop(service)
                assertArrayEquals(expectedRaw.toByteArray(), java.io.File(path, "receiver-rx.raw").readBytes())
            } finally {
                closePeer.countDown()
                server.close()
                runCatching { peer.get()?.close() }
                caster.join(5_000)
                val location = state().sessionPath ?: field("activeSessionLocation").get(service) as? String
                val sessionDirectory = location?.let { java.io.File(it) }
                controller.destroy()
                awaitStop(service)
                serviceStopped = true
                RecordingSetupBridge.stop(snapshot.sessionId)
                startupIo = null
                assertFalse("caster fixture did not stop", caster.isAlive)
                if (sessionDirectory != null) {
                    val sessionsRoot = service.getExternalFilesDir("sessions") ?: service.filesDir.resolve("sessions")
                    check(sessionDirectory.canonicalFile.parentFile == sessionsRoot.canonicalFile &&
                        sessionDirectory.name.startsWith("session-")) { "Unexpected test session location" }
                    check(!sessionDirectory.exists() || sessionDirectory.deleteRecursively()) { "Could not remove test session" }
                }
            }
        } finally {
            runCatching { server.close() }
            if (!serviceStopped) {
                controller.destroy()
                awaitStop(service)
                startupIo = null
            }
            check(directory.toFile().deleteRecursively()) { "Could not remove test diagnostics" }
        }
    }

    @Test fun `invalid download and upload settings are separately logged without credentials`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val directory = java.nio.file.Files.createTempDirectory("invalid-ntrip-service-config")
        val writers = PathRecordingSessionWriters.open(directory, filePlan = SessionFilePlan.raw(indexedCorrections = false))
        val recorder = RecordingForegroundService.SessionRawRecorder(writers, false, false, 0)
        val store = org.rtkcollector.app.diagnostics.DiagnosticsStore(directory.toFile())
        val diagnostics = org.rtkcollector.app.diagnostics.RuntimeDiagnostics(store, submit = { _, task -> task.run() }) { true }
        val request = Intent().putExtra(RecordingForegroundService.EXTRA_NTRIP_ENABLED, true)
            .putExtra(RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_ENABLED, true)
            .putExtra(RecordingForegroundService.EXTRA_NTRIP_PASSWORD, "download-password-canary")
            .putExtra(RecordingForegroundService.EXTRA_BASE_CASTER_UPLOAD_PASSWORD, "upload-password-canary")
        try {
            field("runtimeDiagnostics\$delegate").set(service, lazyOf(diagnostics))
            assertNull(ReflectionHelpers.callInstanceMethod<Any?>(service, "ntripRuntimeConfig",
                ClassParameter.from(Intent::class.java, request),
                ClassParameter.from(RecordingForegroundService.SessionRawRecorder::class.java, recorder)))
            assertNull(ReflectionHelpers.callInstanceMethod<Any?>(service, "casterUploadRuntimeConfig",
                ClassParameter.from(Intent::class.java, request)))
            assertTrue(diagnostics.flushForSnapshot())
            val rows = store.runtimeFiles().flatMap { it.readLines() }.map { org.json.JSONObject(it) }
            assertEquals(listOf("download-config-invalid", "upload-config-invalid"),
                rows.map { it.getString("type") }.filter { it.endsWith("-config-invalid") })
            assertFalse(rows.any { it.toString().contains("password-canary") })

            val archive = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(
                directory.resolve("diagnostic-cache").toFile(),
            ).exportRuntimeLogs(
                store,
                store.status(true, false, org.rtkcollector.app.diagnostics.DiagnosticLevel.VERBOSE),
            )
            java.util.zip.ZipFile(archive).use { zip ->
                val exported = zip.getInputStream(requireNotNull(zip.getEntry("runtime/runtime.jsonl")))
                    .bufferedReader().useLines { lines -> lines.map { org.json.JSONObject(it) }.toList() }
                assertEquals(listOf("download-config-invalid", "upload-config-invalid"),
                    exported.map { it.getString("type") })
                assertFalse(exported.any { it.toString().contains("password-canary") })
            }
        } finally {
            controller.destroy()
            awaitStop(service)
            writers.closeAll()
        }
    }

    @Test fun `final metadata write failure retains null-message exception and correlation`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val directory = java.nio.file.Files.createTempDirectory("metadata-identity")
        val delegate = PathRecordingSessionWriters.open(directory.resolve("session"))
        val store = org.rtkcollector.app.diagnostics.DiagnosticsStore(directory.resolve("app").toFile())
        val diagnostics = org.rtkcollector.app.diagnostics.RuntimeDiagnostics(store, directWrites = true, enabled = { false })
        val invoked = java.util.concurrent.atomic.AtomicBoolean()
        try {
            field("runtimeDiagnostics\$delegate").set(service, lazyOf(diagnostics))
            seedMetadata(service, "metadata-test")
            val raw = byteArrayOf(21, 22, 23)
            delegate.appendReceiverRx(raw)
            field("writers").set(service, object : RecordingSessionWriters by delegate {
                override fun writeSessionJson(json: String) { invoked.set(true); throw java.io.IOException() }
            })
            (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
            service.onStartCommand(confirmedStopForTest(service), 0, 1)
            awaitStop(service)
            assertTrue("final writer must be invoked, not fail during provenance serialization", invoked.get())
            val record = directory.resolve("app/diagnostics/essential/essential.jsonl").toFile().readLines()
                .map { org.json.JSONObject(it) }.single { it.getString("message") == "Session stop metadata could not be persisted." }
            assertEquals("stop-finalization-failed", record.getString("type"))
            val entry = record.getJSONObject("attributes")
            assertEquals("java.io.IOException", entry.getString("exceptionClass"))
            assertEquals("session.json", entry.getString("artifact")); assertEquals("write", entry.getString("operation"))
            assertEquals("metadata-test", entry.getString("sessionId")); assertTrue(entry.has("processInstanceId"))
            val state = field("state").get(service) as RecordingServiceState
            assertEquals(RecordingLifecycleState.STOPPED, state.lifecycle)
            assertEquals(RecordingErrorCategory.STORAGE, state.errorCategory)
            assertEquals(RecordingErrorSeverity.DEGRADED, state.errorSeverity)
            assertTrue(state.lastError.orEmpty().contains("Recorded files were kept"))
            assertArrayEquals(raw, directory.resolve("session/receiver-rx.raw").toFile().readBytes())
            val stop = field("stopContext").get(service) as RecordingStopContext
            assertEquals(RecordingStopReason.USER, stop.initiator)
            assertTrue(RecordingStopReason.WRITER_CLOSE_FAILURE in stop.contributors)
            assertFalse((field("alarmController").get(service) as RecordingAlarmController).snapshot().terminalAlertPending)
        } finally { controller.destroy(); awaitStop(service); delegate.closeAll() }
    }

    @Test fun `Stop preserves in-flight raw append flush and NTRIP correction writes`() {
        for (phase in listOf("raw-append", "raw-flush", "correction-append", "raw-append-failure", "raw-flush-failure")) {
            val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
            val service = controller.get()
            val directory = java.nio.file.Files.createTempDirectory("in-flight-writer")
            val delegate = PathRecordingSessionWriters.open(directory, filePlan =
                org.rtkcollector.core.session.SessionFilePlan.raw(indexedCorrections = phase == "correction-append"))
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            val inWriter = java.util.concurrent.atomic.AtomicBoolean()
            val first = java.util.concurrent.atomic.AtomicBoolean(true)
            val interrupted = java.util.concurrent.atomic.AtomicBoolean()
            val closes = java.util.concurrent.atomic.AtomicInteger()
            val rawClosed = CountDownLatch(1)
            val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
            fun block() {
                if (!first.getAndSet(false)) return
                inWriter.set(true); entered.countDown()
                try { assertTrue(release.await(10, TimeUnit.SECONDS)) }
                catch (error: InterruptedException) { interrupted.set(true); throw error }
                finally { interrupted.set(interrupted.get() || Thread.currentThread().isInterrupted); inWriter.set(false) }
                if (phase.endsWith("failure")) throw java.io.IOException()
            }
            val writers = object : RecordingSessionWriters by delegate {
                override fun appendReceiverRx(bytes: ByteArray) {
                    if (phase.startsWith("raw-append")) block()
                    delegate.appendReceiverRx(bytes)
                }
                override fun flushRaw() { if (phase.startsWith("raw-flush")) block(); delegate.flushRaw() }
                override fun appendCorrectionInput(bytes: ByteArray) {
                    if (phase == "correction-append") block()
                    delegate.appendCorrectionInput(bytes)
                }
                override fun closeNonEventStreams(): org.rtkcollector.core.session.SessionWriterCloseReport {
                    assertFalse("writer still in flight", inWriter.get()); closes.incrementAndGet()
                    return delegate.closeNonEventStreams()
                }
                override fun closeRaw(): org.rtkcollector.core.session.SessionWriterCloseReport {
                    if (phase != "correction-append") assertFalse("raw still in use", inWriter.get())
                    return delegate.closeRaw().also { rawClosed.countDown() }
                }
            }
            val recorder = RecordingForegroundService.SessionRawRecorder(
                writers, savesObservations = true, recordCorrectionInput = true, initialFlushElapsedRealtimeMillis = 0L,
            )
            val payload = byteArrayOf(1, 2, 3, 4, 5, 6)
            var worker: Thread? = null
            var intake: org.rtkcollector.core.correction.NtripRuntimeController? = null
            try {
                field("writers").set(service, writers); field("activeRecorder").set(service, recorder)
                seedMetadata(service, "in-flight-test")
                (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
                if (phase == "correction-append") {
                    recorder.enableCorrectionIngress()
                    val ingress = requireNotNull(recorder.correctionIngress)
                    val generation = ingress.begin("test-source")
                    intake = org.rtkcollector.core.correction.NtripRuntimeController(
                        clientFactory = { object : org.rtkcollector.core.correction.NtripRuntimeClient {
                            override fun run(ggaLines: Iterable<String>,
                                onState: (org.rtkcollector.core.correction.CorrectionStatus) -> Unit,
                                onRtcmBytes: (ByteArray) -> Unit): org.rtkcollector.core.correction.NtripConnectionResult {
                                onRtcmBytes(payload)
                                return org.rtkcollector.core.correction.NtripConnectionResult.Completed(payload.size.toLong())
                            }
                            override fun cancel() = Unit
                        } }, emit = {}, onRtcmBytes = {
                            try { ingress.payload(generation, it) }
                            finally { ingress.end(generation, cancelled = true) }
                        })
                    field("ntripController").set(service, intake)
                    intake.start(org.rtkcollector.core.correction.NtripRuntimeConfig(
                        org.rtkcollector.core.correction.NtripRequest(
                            policy = org.rtkcollector.core.correction.NtripEndpointSecurityPolicy.systemTrust("caster.example", 443),
                            mountpoint = "TEST")))
                } else {
                    worker = Thread {
                        runCatching {
                            recorder.appendReceiverBytes(payload)
                            if (phase.startsWith("raw-flush")) recorder.flushRawNow(1L)
                        }.onFailure {
                            if (phase.endsWith("failure")) {
                                val actual = (it as? java.lang.reflect.InvocationTargetException)?.targetException ?: it
                                val fence = field("usbReadFence").get(service) as ReceiverReadRecoveryFence
                                RecordingForegroundService::class.java.declaredMethods.single {
                                    it.name == "handleCaptureReadOrRawFlushFailure" }.apply { isAccessible = true }
                                    .invoke(service, actual, recorder, fence.beforeRead(), { true })
                            } else failure.set(it)
                        }
                    }
                    field("captureThread").set(service, worker); worker.start()
                }
                assertTrue("writer did not enter $phase", entered.await(5, TimeUnit.SECONDS))
                service.onStartCommand(confirmedStopForTest(service), 0, 1)
                Thread.sleep(100)
                assertEquals(0, closes.get()); assertTrue(inWriter.get()); assertFalse(interrupted.get())
                if (phase == "correction-append") {
                    assertTrue("raw close depends on stalled corrections", rawClosed.await(5, TimeUnit.SECONDS))
                    assertEquals(0, closes.get())
                } else assertEquals(1L, rawClosed.count)
                release.countDown(); awaitStop(service); worker?.join(5_000)
                assertNull(failure.get()); assertFalse(interrupted.get()); assertEquals(1, closes.get())
                val artifact = if (phase == "correction-append") "correction-input.raw" else "receiver-rx.raw"
                assertArrayEquals(if (phase == "raw-append-failure") byteArrayOf() else payload,
                    java.nio.file.Files.readAllBytes(directory.resolve(artifact)))
                if (phase.endsWith("failure")) {
                    val stop = field("stopContext").get(service) as RecordingStopContext
                    assertEquals(RecordingStopReason.USER, stop.initiator)
                    assertTrue(stop.contributors.contains(RecordingStopReason.RAW_STORAGE_FAILURE))
                    assertEquals(RecordingErrorSeverity.FATAL, (field("state").get(service) as RecordingServiceState).errorSeverity)
                    assertEquals("CLOSE_FAILED", org.json.JSONObject(directory.resolve("session.json").toFile().readText()).getString("stopOutcome"))
                }
            } finally {
                release.countDown(); worker?.join(5_000); intake?.stop(5_000)
                controller.destroy(); awaitStop(service); delegate.closeAll()
            }
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `claim failure retains USB handle when first cleanup close fails`() {
        val io = StartupIo("claim").apply { failClaim = true; closeFailures.set(1) }; startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val transport = org.rtkcollector.app.usb.AndroidUsbSerialTransport(
            service.getSystemService(Context.USB_SERVICE) as UsbManager, testUsbDevice(service),
            org.rtkcollector.app.usb.UsbSerialOpenOptions(230400))
        try {
            val error = runCatching { transport.open() }.exceptionOrNull()
            assertNotNull(error)
            assertTrue(error!!.suppressed.isNotEmpty())
            assertTrue(transport.hasPendingConnection)
            assertFalse(transport.isOpen)
            transport.close()
            assertFalse(transport.hasPendingConnection)
            assertEquals(2, io.closes.get())
        } finally { io.closeFailures.set(0); transport.close(); controller.destroy(); startupIo = null }
    }

    @Test fun `raw fatal remains fatal when only TX sidecar close fails`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val delegate = PathRecordingSessionWriters.open(java.nio.file.Files.createTempDirectory("mixed-failure"))
        val writers = object : RecordingSessionWriters by delegate {
            override fun appendReceiverRx(bytes: ByteArray) { throw java.io.IOException() }
            override fun closeNonEventStreams(): org.rtkcollector.core.session.SessionWriterCloseReport {
                val closed = delegate.closeNonEventStreams()
                return org.rtkcollector.core.session.SessionWriterCloseReport(closed.issues +
                    org.rtkcollector.core.session.SessionWriterIssue("tx-to-receiver.raw",
                        org.rtkcollector.core.session.SessionWriterIssueCategory.BINARY_SIDECAR,
                        org.rtkcollector.core.session.SessionWriterIssueSeverity.DEGRADED, "TX close failed"))
            }
        }
        try {
            field("writers").set(service, writers)
            (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
            val failure = runCatching { writers.appendReceiverRx(byteArrayOf(1)) }.exceptionOrNull()!!
            RecordingForegroundService::class.java.getDeclaredMethod("stopForFatalRawStorageFailure", Throwable::class.java)
                .apply { isAccessible = true }.invoke(service,
                    org.rtkcollector.core.capture.RawRecordingStorageException("raw failed", failure,
                        "receiver-rx.raw", "append"))
            awaitStop(service)
            val state = field("state").get(service) as RecordingServiceState
            assertEquals(RecordingErrorSeverity.FATAL, state.errorSeverity)
            assertEquals(RecordingErrorCategory.STORAGE, state.errorCategory)
            assertEquals(RecordingLifecycleState.FAILED, state.lifecycle)
        } finally { controller.destroy(); awaitStop(service); delegate.closeAll() }
    }

    @Test fun `startup storage failure survives Stop before queued main report`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val startup = RecordingStartupOwner()
        try {
            field("startupOwner").set(service, startup)
            (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
            val report = RecordingForegroundService::class.java.getDeclaredMethod("reportStartupFailure",
                RecordingStartupLease::class.java, Throwable::class.java).apply { isAccessible = true }
            assertTrue(startup.start("failure-first", {
                throw org.rtkcollector.core.capture.RawRecordingStorageException("raw append failed",
                    java.io.IOException("disk failure"))
            }, { lease, error -> report.invoke(service, lease, error) }))
            assertTrue(startup.awaitStopped(5_000))
            // Do not drain the main looper: Stop overtakes failure presentation.
            service.onStartCommand(confirmedStopForTest(service), 0, 1)
            awaitStop(service)
            val state = field("state").get(service) as RecordingServiceState
            assertEquals(RecordingErrorCategory.STORAGE, state.errorCategory)
            assertEquals(RecordingErrorSeverity.FATAL, state.errorSeverity)
            val close = field("retainedStorageFailureReport").get(service) as org.rtkcollector.core.session.SessionWriterCloseReport
            assertTrue(close.hasFatalIssue)
            val stop = field("stopContext").get(service) as RecordingStopContext
            assertEquals(RecordingStopReason.RAW_STORAGE_FAILURE, stop.initiator)
        } finally { startup.cancel(); startup.awaitStopped(5_000); controller.destroy(); awaitStop(service) }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `real startup Stop remains responsive during USB open command phases and RX drain`() {
        for (phase in listOf("usb-open", "UNLOG", "CONFIG", "rx-drain", "BESTNAV")) {
            val io = StartupIo(phase).apply { answerBaudProbes = true }
            startupIo = io
            val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
            val service = controller.get()
            val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
            val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
                config = base.config.copy(ntrip = base.config.ntrip.copy(enabled = false),
                    profileBaud = 230400, serialBaud = 921600,
                    initCommands = listOf("UNLOG COM1"), baudSwitchCommands = listOf("CONFIG COM1 921600"),
                    modeCommands = listOf("BESTNAVB COM1 1"), shutdownCommands = emptyList()))
            try {
                startWithUsb(service, snapshot)
                awaitUsbCondition("startup never reached $phase") { io.entered.count == 0L }
                if (phase == "usb-open") {
                    val facade = Class.forName("org.rtkcollector.app.ui.MainActivityKt")
                    facade.getDeclaredMethod("writeCommandProfilePersistentlyToDevice", Context::class.java,
                        List::class.java, String::class.java, String::class.java, String::class.java,
                        Boolean::class.javaPrimitiveType).apply { isAccessible = true }
                        .invoke(null, service, emptyList<Any>(), "set", "commands", "", false)
                    assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().toString().contains("starting", true))
                    facade.getDeclaredMethod("writeUsbBaudPersistentlyToDevice", Context::class.java,
                        String::class.java, Map::class.java, Boolean::class.javaPrimitiveType)
                        .apply { isAccessible = true }.invoke(null, service, "baud", emptyMap<String, String>(), false)
                    assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().toString().contains("starting", true))
                    assertEquals("maintenance attempted a second USB open", 1, io.opens.get())
                }
                val started = System.nanoTime()
                service.onStartCommand(Intent(service, RecordingForegroundService::class.java)
                    .setAction(RecordingForegroundService.ACTION_QUERY), 0, 2)
                service.onStartCommand(confirmedStopForTest(service), 0, 3)
                assertTrue("Android callback blocked in $phase", System.nanoTime() - started < TimeUnit.SECONDS.toNanos(2))
                if (phase == "rx-drain") {
                    assertTrue((field("captureThread").get(service) as? Thread)?.isAlive == true)
                } else assertTrue((field("startupOwner").get(service) as RecordingStartupOwner).isBusy)
                io.release.countDown()
                awaitStop(service)
                assertFalse(io.interrupted)
                assertEquals("canceled initialization reopened USB", 1, io.opens.get())
                assertNull(field("captureThread").get(service))
                assertNull(field("ntripController").get(service))
                if (phase == "rx-drain") {
                    val files = service.getExternalFilesDir("sessions")!!.listFiles().orEmpty()
                    val raw = files.map { it.resolve("receiver-rx.raw") }.filter { it.isFile }
                    assertTrue(raw.any { it.readBytes().contentEquals(byteArrayOf(9, 8, 7, 6)) })
                }
            } finally {
                io.release.countDown(); controller.destroy()
                RecordingSetupBridge.stop(snapshot.sessionId)
                startupIo = null
            }
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupDocumentsShadow::class])
    fun `initial TX audit cannot block raw RX or hide its close failure behind Stop cleanup`() {
        val io = StartupIo("initial-audit").apply {
            blockOpenArtifact = "tx-to-receiver.raw"
            failRawClose = true
        }
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val tree = Uri.parse("content://recording-test/tree/root")
        service.contentResolver.takePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(storage = base.config.storage.copy(kind = "SAF_TREE", treeUri = tree.toString()),
                profileBaud = 230400, serialBaud = 230400, initCommands = listOf("UNLOG COM1"),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
        fun state() = field("state").get(service) as RecordingServiceState
        val payload = byteArrayOf(0xd3.toByte(), 0, 2, 0x43, 0x20, 0, 0, 0)
        val crc = org.rtkcollector.core.correction.Rtcm3Extractor.crc24q(payload, payload.size - 3)
        repeat(3) { payload[payload.size - 3 + it] = (crc shr (16 - 8 * it)).toByte() }
        fun await(label: String, condition: () -> Boolean) {
            val expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!condition() && System.nanoTime() < expires) Thread.sleep(10)
            assertTrue("$label: ${state().lastError}", condition())
        }
        try {
            startWithUsb(service, snapshot)
            assertTrue(io.entered.await(5, TimeUnit.SECONDS))
            // A configured uploader object can already exist during initialization.
            field("casterUploadController").set(service, org.rtkcollector.core.correction.NtripCasterUploadController())
            io.incoming.add(payload)
            await("raw RX waited for the initial TX audit") {
                io.streams["receiver-rx.raw"]?.toByteArray()?.contentEquals(payload) == true
            }
            assertEquals("provisional RTCM must not reach advisory consumers", 0L, service.rtcmFrameCount())
            assertEquals(RecordingLifecycleState.STARTING, state().lifecycle)
            assertFalse("unused correction file was opened", "correction-input.raw" in io.openedDocuments)
            val lateRx = byteArrayOf(21, 22)
            io.blockRawWrite = true
            io.incoming.add(lateRx)
            assertTrue(io.rawWriteEntered.await(5, TimeUnit.SECONDS))
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            await("Stop did not exhaust its first reader wait") {
                state().lastError?.contains("receiver initialization to release session writers") == true
            }
            io.rawWriteRelease.countDown()
            await("raw close failure hidden by pending startup") { state().errorSeverity == RecordingErrorSeverity.FATAL }
            assertEquals(RecordingErrorCategory.STORAGE, state().errorCategory)
            assertEquals(1L, io.release.count)
            assertTrue((field("startupOwner").get(service) as RecordingStartupOwner).isBusy)
            io.release.countDown()
            awaitStop(service)
            assertArrayEquals(payload + lateRx, io.streams.getValue("receiver-rx.raw").toByteArray())
            assertEquals(0, io.streams["rtcm-extracted.rtcm3"]?.size() ?: 0)
            assertEquals(0, io.streams["base-caster-upload.rtcm3"]?.size() ?: 0)
            assertEquals(0, io.serialTx.size())
        } finally {
            io.rawWriteRelease.countDown(); io.release.countDown(); controller.destroy(); awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupDocumentsShadow::class])
    fun `startup RTCM is retained without publication and live frames keep independent outputs`() {
        val io = StartupIo("initial-audit").apply { blockOpenArtifact = "tx-to-receiver.raw" }
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val tree = Uri.parse("content://recording-test/tree/root")
        service.contentResolver.takePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(storage = base.config.storage.copy(kind = "SAF_TREE", treeUri = tree.toString()),
                profileBaud = 230400, serialBaud = 230400, initCommands = listOf("UNLOG COM1"),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
        fun state() = field("state").get(service) as RecordingServiceState
        fun frame(marker: Byte): ByteArray = byteArrayOf(0xd3.toByte(), 0, 3, 0x43, 0x20, marker, 0, 0, 0).apply {
            val crc = org.rtkcollector.core.correction.Rtcm3Extractor.crc24q(this, size - 3)
            repeat(3) { this[size - 3 + it] = (crc shr (16 - 8 * it)).toByte() }
        }
        fun await(label: String, condition: () -> Boolean) {
            val expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!condition() && System.nanoTime() < expires) Thread.sleep(10)
            assertTrue("$label: ${state().lastError}", condition())
        }
        val early = frame(1)
        val split = frame(2)
        val live = frame(3)
        val rejected = frame(4).apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        try {
            // A configured uploader exists when startup builds the advisory pipeline.
            field("casterUploadController").set(service, org.rtkcollector.core.correction.NtripCasterUploadController())
            startWithUsb(service, snapshot)
            assertTrue(io.entered.await(5, TimeUnit.SECONDS))
            io.blockRawWrite = true
            io.incoming.add(early + split.copyOf(2))
            assertTrue(io.rawWriteEntered.await(5, TimeUnit.SECONDS))
            io.release.countDown()
            val proof = armStreamProof(service, io)
            assertEquals("an unfinished raw append cannot prove startup", RecordingLifecycleState.STARTING, state().lifecycle)
            io.rawWriteRelease.countDown()
            await("receiver did not promote on post-append proof") { state().lifecycle == RecordingLifecycleState.RECORDING }
            assertTrue((field("startupOwner").get(service) as RecordingStartupOwner).awaitStopped(5_000))
            val splitTail = split.copyOfRange(2, split.size)
            io.incoming.add(splitTail + rejected.copyOf(5))
            io.incoming.add(rejected.copyOfRange(5, rejected.size) + live)
            val expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (service.rtcmFrameCount() != 1L && System.nanoTime() < expires) Thread.sleep(10)
            val observed = state()
            val artifacts = listOf("receiver-rx.raw", "rtcm-extracted.rtcm3", "base-caster-upload.rtcm3")
                .associateWith { io.streams[it]?.size() ?: -1 }
            assertEquals("Frame count did not settle: retained artifact bytes $artifacts, " +
                "raw read bytes ${observed.receiverRxBytes}, runtime error ${observed.lastError}", 1L,
                service.rtcmFrameCount())
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            val beforeRejected = early + split.copyOf(2) + proof + splitTail
            val raw = io.streams.getValue("receiver-rx.raw").toByteArray()
            assertArrayEquals(beforeRejected + rejected + live, raw)
            assertArrayEquals(live, io.streams.getValue("rtcm-extracted.rtcm3").toByteArray())
            assertArrayEquals(live, io.streams.getValue("base-caster-upload.rtcm3").toByteArray())
            val rejection = io.streams.getValue("events.jsonl").toByteArray().decodeToString().lineSequence()
                .filter { it.isNotBlank() }.map { org.json.JSONObject(it) }
                .single { it.getString("type") == "base-caster-upload-frame-dropped" }
            assertEquals("invalid-rtcm-crc", rejection.getString("reason"))
            assertEquals(1074, rejection.getInt("messageType"))
            assertEquals(rejected.size, rejection.getInt("frameBytes"))
            assertEquals(beforeRejected.size.toLong(), rejection.getLong("rxOffsetBytes"))
            val offset = rejection.getInt("rxOffsetBytes")
            assertArrayEquals(rejected, raw.copyOfRange(offset, offset + rejected.size))
            assertFalse(rejection.has("frameBase64"))
        } finally {
            io.rawWriteRelease.countDown(); io.release.countDown(); controller.destroy(); awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupDocumentsShadow::class])
    fun `detach retires startup receiver before blocked initial audit releases its writers`() {
        val io = StartupIo("initial-audit").apply { blockOpenArtifact = "tx-to-receiver.raw" }
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val tree = Uri.parse("content://recording-test/tree/root")
        service.contentResolver.takePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(storage = base.config.storage.copy(kind = "SAF_TREE", treeUri = tree.toString()),
                profileBaud = 230400, serialBaud = 230400, initCommands = listOf("UNLOG COM1"),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            startWithUsb(service, snapshot)
            assertTrue(io.entered.await(5, TimeUnit.SECONDS))
            val device = (service.getSystemService(Context.USB_SERVICE) as UsbManager).deviceList.values.single()
            service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            shadowOf(Looper.getMainLooper()).idle()
            awaitUsbCondition("detach did not open a replacement while startup TX was blocked") { io.successfulOpens.get() == 2 }
            val replacementCommand = "UNLOG COM1\r\n".encodeToByteArray()
            awaitUsbCondition("replacement did not replay its own audited initialization") {
                io.serialTx.size() == replacementCommand.size
            }
            assertArrayEquals(replacementCommand, io.serialTx.toByteArray())
            assertFalse("detach must preserve the admitted raw writer", "receiver-rx.raw" in io.closedDocuments)
            assertEquals(RecordingLifecycleState.STARTING, state().lifecycle)
            assertNotEquals(RecordingErrorSeverity.FATAL, state().errorSeverity)
            assertEquals(1L, io.release.count)
            assertTrue((field("startupOwner").get(service) as RecordingStartupOwner).isBusy)
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitUsbCondition("confirmed Stop did not close raw independently") { "receiver-rx.raw" in io.closedDocuments }
            io.release.countDown()
            awaitStop(service)
            assertEquals(RecordingStopReason.USER, (field("stopContext").get(service) as RecordingStopContext).initiator)
            // Unblocking the retired writer may finish its audit, not a second USB write.
            assertArrayEquals(replacementCommand, io.serialTx.toByteArray())
        } finally {
            io.release.countDown(); controller.destroy(); awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `detach during initial baud transition keeps the session stoppable`() {
        val io = StartupIo("CONFIG").apply { answerBaudProbes = true }
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 921600, initCommands = emptyList(),
                baudSwitchCommands = listOf("CONFIG COM1 921600"), modeCommands = emptyList(), shutdownCommands = emptyList()))
        try {
            startWithUsb(service, snapshot)
            awaitUsbCondition("baud-switch write not reached") { io.entered.count == 0L }
            val device = (service.getSystemService(Context.USB_SERVICE) as UsbManager).deviceList.values.single()
            service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            shadowOf(Looper.getMainLooper()).idle()
            val starting = field("state").get(service) as RecordingServiceState
            assertEquals(RecordingLifecycleState.STARTING, starting.lifecycle)
            assertNotEquals(RecordingErrorSeverity.FATAL, starting.errorSeverity)
            assertNotNull(field("captureThread").get(service))
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            io.release.countDown()
            awaitStop(service)
            assertNull(field("captureThread").get(service))
            assertEquals(RecordingStopReason.USER, (field("stopContext").get(service) as RecordingStopContext).initiator)
        } finally {
            io.release.countDown(); controller.destroy(); awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class,
        StartupDocumentsShadow::class])
    fun `Stop during actual SAF open retains late writer close failure and final metadata`() {
        val io = StartupIo("storage-open").apply { failRawClose = true }
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val tree = Uri.parse("content://recording-test/tree/root")
        service.contentResolver.takePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(ntrip = base.config.ntrip.copy(enabled = false),
                storage = base.config.storage.copy(kind = "SAF_TREE", treeUri = tree.toString()),
                profileBaud = 230400, serialBaud = 230400, initCommands = emptyList(),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
        try {
            startWithUsb(service, snapshot)
            assertTrue(io.entered.await(10, TimeUnit.SECONDS))
            assertTrue(org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry.isActive(io.sessionUri!!))
            service.onStartCommand(confirmedStopForTest(service), 0, 2)
            assertTrue((field("startupOwner").get(service) as RecordingStartupOwner).isBusy)
            io.release.countDown()
            awaitStop(service)
            assertFalse(io.interrupted)
            val metadata = org.json.JSONObject(io.streams.getValue("session.json").toString("UTF-8"))
            assertEquals("CLOSE_FAILED", metadata.getString("stopOutcome"))
            assertEquals("USER", metadata.getString("stopReason"))
            assertTrue(metadata.getString("stopContributingReasons").contains("WRITER_CLOSE_FAILURE"))
            assertFalse(org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry.isActive(io.sessionUri!!))
        } finally {
            io.release.countDown(); controller.destroy()
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupDocumentsShadow::class])
    fun `replacement USB records while reinitialization audit waits and Stop closes only raw`() {
        val io = StartupIo("replacement-audit").apply { blockReconnectedTxOpen = true }
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val tree = Uri.parse("content://recording-test/tree/root")
        service.contentResolver.takePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(storage = base.config.storage.copy(kind = "SAF_TREE", treeUri = tree.toString()),
                profileBaud = 230400, serialBaud = 230400, initCommands = listOf("UNLOG COM1"),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
        val payload = byteArrayOf(21, 22, 23, 24)
        fun await(label: String, condition: () -> Boolean) {
            val expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!condition() && System.nanoTime() < expires) {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
                Thread.sleep(10)
            }
            assertTrue(label, condition())
        }
        try {
            val proof = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            assertTrue((field("startupOwner").get(service) as RecordingStartupOwner).awaitStopped(10_000))
            val device = (service.getSystemService(Context.USB_SERVICE) as UsbManager).deviceList.values.single()
            io.disconnected = true
            service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            await("disconnect never entered recovery") { io.openFailures.get() > 0 }
            io.disconnected = false
            await("replacement never entered TX audit") { io.entered.count == 0L }
            io.incoming.add(payload)
            await("replacement RX not retained while audit was blocked") {
                io.streams["receiver-rx.raw"]?.toByteArray()?.contentEquals(proof + payload) == true
            }
            val opens = io.successfulOpens.get()
            service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            await("second replacement could not open while first replacement TX was pending") {
                io.successfulOpens.get() > opens
            }
            val nextPayload = byteArrayOf(31, 32, 33)
            io.incoming.add(nextPayload)
            await("second replacement RX depends on the retired TX audit") {
                io.streams["receiver-rx.raw"]?.toByteArray()?.contentEquals(proof + payload + nextPayload) == true
            }
            assertEquals(1L, io.release.count)
            assertTrue((field("usbRecoveryNeeded").get(service) as java.util.concurrent.atomic.AtomicBoolean).get())
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            await("raw did not close independently of replacement TX") { "receiver-rx.raw" in io.closedDocuments }
            assertTrue((field("stopping").get(service) as java.util.concurrent.atomic.AtomicBoolean).get())
            assertFalse("tx-to-receiver.raw" in io.closedDocuments)
            io.release.countDown()
            awaitStop(service)
            assertArrayEquals(proof + payload + nextPayload, io.streams.getValue("receiver-rx.raw").toByteArray())
            assertEquals("UNLOG COM1\r\n", io.serialTx.toString("US-ASCII"))
        } finally {
            io.disconnected = false; io.release.countDown(); controller.destroy(); awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `Stop preserves persistent command writer until its actual USB write returns`() {
        val io = StartupIo("CONFIG"); startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(ntrip = base.config.ntrip.copy(enabled = false),
                profileBaud = 230400, serialBaud = 230400, initCommands = emptyList(),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
        try {
            armStreamProof(service, io)
            startWithUsb(service, snapshot)
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while ((field("state").get(service) as RecordingServiceState).lifecycle != RecordingLifecycleState.RECORDING &&
                System.nanoTime() < until) Thread.sleep(10)
            assertEquals(RecordingLifecycleState.RECORDING, (field("state").get(service) as RecordingServiceState).lifecycle)
            val path = field("activeSessionLocation").get(service) as String
            service.onStartCommand(Intent(service, RecordingForegroundService::class.java)
                .setAction(RecordingForegroundService.ACTION_WRITE_PERSISTENT_RECEIVER_CONFIG)
                .putStringArrayListExtra(RecordingForegroundService.EXTRA_PERSISTENT_COMMANDS,
                    arrayListOf("CONFIG COM1 230400")), 0, 2)
            assertTrue(io.entered.await(10, TimeUnit.SECONDS))
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            assertNotNull(field("writers").get(service))
            io.release.countDown()
            awaitStop(service)
            assertFalse(io.interrupted)
            assertEquals("CONFIG COM1 230400\r\n", java.io.File(path, "tx-to-receiver.raw").readText())
        } finally {
            io.release.countDown(); controller.destroy()
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupDocumentsShadow::class])
    fun `real storage failure returned after Stop still preserves partial cleanup failure`() {
        val io = StartupIo("storage-open").apply { failRawClose = true; failOpenArtifact = "events.jsonl" }
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val tree = Uri.parse("content://recording-test/tree/root")
        service.contentResolver.takePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(ntrip = base.config.ntrip.copy(enabled = false),
                storage = base.config.storage.copy(kind = "SAF_TREE", treeUri = tree.toString()),
                profileBaud = 230400, serialBaud = 230400, initCommands = emptyList(),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
        try {
            startWithUsb(service, snapshot)
            assertTrue(io.entered.await(10, TimeUnit.SECONDS))
            service.onStartCommand(confirmedStopForTest(service), 0, 2)
            io.release.countDown(); awaitStop(service)
            val state = field("state").get(service) as RecordingServiceState
            assertEquals(RecordingErrorCategory.STORAGE, state.errorCategory)
            assertEquals(RecordingErrorSeverity.FATAL, state.errorSeverity)
            val report = field("retainedStorageFailureReport").get(service) as org.rtkcollector.core.session.SessionWriterCloseReport
            val cleanup = report.issues.single { it.operation == "close" }
            assertEquals("receiver-rx.raw", cleanup.artifact)
            assertEquals("java.nio.channels.ClosedChannelException", cleanup.exceptionClass)
            assertTrue(report.issues.any { it.artifact == "events.jsonl" && it.operation == "open" })
            val stop = field("stopContext").get(service) as RecordingStopContext
            assertEquals(RecordingStopReason.USER, stop.initiator)
            assertTrue(stop.contributors.contains(RecordingStopReason.WRITER_CLOSE_FAILURE))
        } finally {
            io.release.countDown(); controller.destroy(); awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `shutdown TX timeout reports deferred stop without closing writers under a blocked native transfer`() {
        val io = StartupIo("UNLOG")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400, initCommands = emptyList(),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = listOf("UNLOG COM1")))
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            field("shutdownWaitMillis").setLong(service, 200L)
            armStreamProof(service, io)
            startWithUsb(service, snapshot)
            val startup = field("startupOwner").get(service) as RecordingStartupOwner
            assertTrue("Receiver startup did not finish", startup.awaitStopped(10_000))
            assertEquals(RecordingLifecycleState.RECORDING, state().lifecycle)
            service.onStartCommand(confirmedStopForTest(service), 0, 2)
            assertTrue("Shutdown UNLOG write did not reach USB", io.entered.await(5, TimeUnit.SECONDS))
            val wait = System.nanoTime() + TimeUnit.SECONDS.toNanos(7)
            while (state().lastError?.contains("shutdown TX") != true && System.nanoTime() < wait) Thread.sleep(10)
            assertTrue(state().lastError?.contains("shutdown TX") == true)
            assertNotNull(field("writers").get(service))
            assertFalse(io.interrupted)
            io.release.countDown()
            awaitStop(service)
            assertNull(field("writers").get(service))
        } finally {
            io.release.countDown(); controller.destroy(); awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `confirmed Stop after receiver publication sends shutdown before retiring USB`() {
        val io = StartupIo("hold-continuation")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = emptyList(), shutdownCommands = listOf("UNLOG COM1")))
        val launches = java.util.concurrent.atomic.AtomicInteger()
        val continuationHeld = CountDownLatch(1)
        val releaseContinuation = CountDownLatch(1)
        val startup = RecordingStartupOwner { runnable ->
            val continuation = launches.incrementAndGet() == 2
            Thread({
                if (continuation) {
                    continuationHeld.countDown()
                    releaseContinuation.await(10, TimeUnit.SECONDS)
                }
                runnable.run()
            }, "rtkcollector-startup").apply { isDaemon = true; start() }
        }
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            field("startupOwner").set(service, startup)
            val proof = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            awaitUsbCondition("recording not published") { state().lifecycle == RecordingLifecycleState.RECORDING }
            assertTrue(continuationHeld.await(5, TimeUnit.SECONDS))
            assertTrue(startup.isBusy)
            val path = requireNotNull(state().sessionPath)
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            val shutdown = "UNLOG COM1\r\n".encodeToByteArray()
            awaitUsbCondition("shutdown not sent while startup retained its barrier") { io.serialTx.size() == shutdown.size }
            releaseContinuation.countDown()
            awaitStop(service)
            assertArrayEquals(shutdown, io.serialTx.toByteArray())
            assertArrayEquals(proof, java.io.File(path, "receiver-rx.raw").readBytes())
        } finally {
            releaseContinuation.countDown()
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test fun `onDestroy preserves rejected diagnostic cleanup until startup relinquishes writers`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val startup = RecordingStartupOwner()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val directory = java.nio.file.Files.createTempDirectory("destroy-cleanup")
        val writers = PathRecordingSessionWriters.open(directory)
        val registry = org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
        registry.activate(directory.toString())
        val writerLease = registry.retainWriter(directory.toString())
        val maintenance = field("diagnosticMaintenance").get(service) as java.util.concurrent.ScheduledExecutorService
        val log = createSessionDiagnostics("partial", writers,
            org.rtkcollector.app.diagnostics.DiagnosticsStore(directory.resolve("logs").toFile()), writerLease,
            scheduleCleanup = { maintenance.execute(it) },
            startWorker = { throw java.util.concurrent.RejectedExecutionException() })
        try {
            field("startupOwner").set(service, startup)
            field("writers").set(service, writers)
            field("sessionDiagnostics").set(service, log)
            field("activeSessionLocation").set(service, directory.toString())
            (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
            startup.start("partial", { entered.countDown(); release.await() }, { _, error -> throw error })
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val start = System.nanoTime()
            controller.destroy()
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2))
            assertTrue(maintenance.isShutdown)
            release.countDown()
            awaitStop(service)
            assertTrue(log.awaitClosed(5_000))
            registry.requireInactive(directory.toString(), "share")
        } finally {
            release.countDown(); startup.cancel(); startup.awaitStopped(5_000)
            log.seal()
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupMockLocationShadow::class])
    fun `Stop during platform mock-provider acquisition cannot enable it after cancellation`() {
        val io = StartupIo("mock-provider"); startupIo = io
        ReflectionHelpers.setStaticField(org.rtkcollector.app.mocklocation.ProcessMockGps::class.java, "owner", null)
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            recordingOutputProfile = base.recordingOutputProfile.copy(enableMockLocation = true),
            config = base.config.copy(ntrip = base.config.ntrip.copy(enabled = false),
                recording = base.config.recording.copy(enableMockLocation = true),
                profileBaud = 230400, serialBaud = 230400, initCommands = emptyList(),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
        setMockAppOp(service, true)
        try {
            startWithUsb(service, snapshot)
            assertTrue(io.entered.await(10, TimeUnit.SECONDS))
            io.canceled = true
            val before = System.nanoTime()
            controller.destroy()
            assertTrue(System.nanoTime() - before < TimeUnit.SECONDS.toNanos(2))
            awaitStop(service)
            assertNull(field("mockSession").get(service))
            assertNull(field("captureThread").get(service))
            assertEquals(1L, io.mockRemoved.count)
            io.release.countDown()
            assertTrue("late add must be retired", io.mockRemoved.await(5, TimeUnit.SECONDS))
            assertEquals(0, io.lateMockEnables.get())
        } finally {
            io.release.countDown(); RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `recording admission cannot compete with an already owned maintenance connection`() {
        val maintenance = requireNotNull(ProcessReceiverConnectionOwnership.tryAcquire())
        val io = StartupIo("usb-open"); startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val snapshot = RecordingSetupBridgeTest.snapshot().copy(sessionId = java.util.UUID.randomUUID().toString())
        try {
            startWithUsb(service, snapshot)
            assertEquals(0, io.opens.get())
            assertFalse((field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).get())
            assertFalse((field("startupOwner").get(service) as RecordingStartupOwner).isBusy)
            assertNull(RecordingSetupBridge.current())
        } finally {
            maintenance.close(); io.release.countDown(); controller.destroy()
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `service can start at a different location while only old diagnostics retain ownership`() {
        val io = StartupIo("diagnostic-tail-admission")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val oldLocation = service.filesDir.resolve("old-diagnostic-session").absolutePath
        val root = SessionWriterLease(ActiveRecordingSessionRegistry.retainWriter(oldLocation))
        val diagnostics = root.retainDiagnostics()
        val next = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
            .copy(sessionId = java.util.UUID.randomUUID().toString())
        try {
            root.close()
            assertFalse(ActiveRecordingSessionRegistry.hasStartBlockingOwnership())
            armStreamProof(service, io)
            startWithUsb(service, next)
            val startup = field("startupOwner").get(service) as RecordingStartupOwner
            assertTrue(startup.awaitStopped(10_000))
            val state = field("state").get(service) as RecordingServiceState
            assertEquals(RecordingLifecycleState.RECORDING, state.lifecycle)
            assertNotEquals(oldLocation, state.sessionPath)
            assertTrue(ActiveRecordingSessionRegistry.isActive(requireNotNull(state.sessionPath)))
            assertThrows(IllegalArgumentException::class.java) {
                ActiveRecordingSessionRegistry.requireInactive(oldLocation, "share")
            }
        } finally {
            diagnostics.close()
            root.close()
            io.release.countDown()
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(next.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `validated UM980 start rejects native u-blox before writes or correction dial`() {
        for (replacementAt in listOf("already-attached", "after-permission", "during-open")) {
            val io = StartupIo("compatibility-start")
            startupIo = io
            val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
            val service = controller.get()
            val base = RecordingSetupBridgeTest.snapshot()
            val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
                config = base.config.copy(receiverProfileId = "ublox-m8p", commandReceiverFamily = "N4",
                    profileBaud = 230400, serialBaud = 230400, initCommands = listOf("UNLOG COM1"),
                    baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
            val dials = java.util.concurrent.atomic.AtomicInteger()
            val connector = object : org.rtkcollector.core.correction.NtripSocketConnector {
                override fun connect(policy: org.rtkcollector.core.correction.NtripEndpointSecurityPolicy):
                    org.rtkcollector.core.correction.NtripSocket {
                    dials.incrementAndGet()
                    error("Startup must not dial the caster")
                }
            }
            try {
                val stores = org.rtkcollector.app.profile.ProfileStores(service)
                stores.saveNtripCasterProfiles(listOf(org.rtkcollector.app.profile.NtripCasterProfile(
                    "caster", "Caster", host = "caster.example")))
                val dial = requireNotNull(stores.bindCorrectionDial(snapshot.config.ntrip))
                field("ntripConnector").set(service, connector)
                val replace = { testUsbDevice(service, nativeUblox = true); Unit }
                if (replacementAt == "after-permission") io.afterPermission.set(replace)
                if (replacementAt == "during-open") io.afterOpen.set(replace)
                startWithUsb(service, snapshot, dial, nativeUblox = replacementAt == "already-attached")
                awaitUsbCondition(replacementAt) {
                    val state = field("state").get(service) as RecordingServiceState
                    state.errorCategory == RecordingErrorCategory.USB &&
                        state.lastError.orEmpty().contains("select a u-blox command profile", ignoreCase = true)
                }
                assertTrue((field("startupOwner").get(service) as RecordingStartupOwner).awaitStopped(10_000))
                awaitUsbCondition("failed startup released the setup") { RecordingSetupBridge.current() == null }
                awaitStop(service)
                val expectedOpens = if (replacementAt == "during-open") 1 else 0
                assertEquals(expectedOpens, io.opens.get())
                assertEquals(expectedOpens, io.closes.get())
                assertEquals(0, io.claims.get())
                assertEquals(0, io.serialTx.size())
                assertEquals(0, dials.get())
                assertNull(field("captureThread").get(service))
                assertNull(field("writers").get(service))
                assertNull(field("ntripController").get(service))
                assertNull(RecordingSetupBridge.current())
            } finally {
                io.release.countDown(); controller.destroy(); awaitStop(service)
                RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
            }
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `ambiguous reconnect reports one safe essential warning without an Activity`() {
        val io = StartupIo("ambiguous-reconnect")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val settings = org.rtkcollector.app.diagnostics.DiagnosticsSettings(service)
        val previousLevel = settings.level
        settings.level = org.rtkcollector.app.diagnostics.DiagnosticLevel.MINIMAL
        val manager = service.getSystemService(Context.USB_SERVICE) as UsbManager
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400, initCommands = emptyList(),
                baudSwitchCommands = emptyList(), modeCommands = listOf("GNGGA COM1 1"), shutdownCommands = emptyList()))
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            val initial = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            awaitUsbCondition("initial proof never verified") { state().rawRecordingActive }
            val path = requireNotNull(state().sessionPath)
            val original = manager.deviceList.values.single()
            val first = testUsbDevice(service, path = "/dev/bus/usb/001/002")
            val second = testUsbDevice(service, path = "/dev/bus/usb/001/003")
            shadowOf(manager).removeUsbDevice(original)
            service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, original))
            awaitUsbCondition("ambiguous attachment not detected") {
                state().lastError.orEmpty().contains("Disconnect other matching USB receivers")
            }
            val recorder = requireNotNull(field("activeRecorder").get(service))
            val retry = RecordingForegroundService::class.java.getDeclaredMethod("tryReconnectUsb", recorder.javaClass)
                .apply { isAccessible = true }
            repeat(2) { retry.invoke(service, recorder) }
            assertEquals(1, io.successfulOpens.get())
            assertEquals(snapshot.sessionId, RecordingSetupBridge.current()?.sessionId)
            val diagnosticRuntime = (field("runtimeDiagnostics\$delegate").get(service) as Lazy<*>).value
                as org.rtkcollector.app.diagnostics.RuntimeDiagnostics
            assertTrue(diagnosticRuntime.flushForSnapshot())
            val log = java.io.File(service.filesDir, "diagnostics/essential/essential.jsonl")
            val ambiguity = if (!log.isFile) emptyList() else log.readLines().map { org.json.JSONObject(it) }
                .filter { it.optString("type") == "usb-recovery-device-ambiguous" }
            assertEquals("Ambiguous recovery needs one essential warning", 1, ambiguity.size)
            assertEquals("WARNING", ambiguity.single().getString("severity"))
            assertFalse(ambiguity.single().toString().contains(first.deviceName))
            assertFalse(ambiguity.single().toString().contains(second.deviceName))
            shadowOf(manager).removeUsbDevice(first)
            shadowOf(manager).removeUsbDevice(second)
            awaitUsbCondition("receiver absence not detected") {
                state().lastError.orEmpty().contains("Receiver absent")
            }
            repeat(2) { retry.invoke(service, recorder) }
            assertTrue(diagnosticRuntime.flushForSnapshot())
            val absence = log.readLines().map { org.json.JSONObject(it) }
                .filter { it.optString("type") == "usb-recovery-device-absent" }
            assertEquals("Receiver absence needs one essential warning", 1, absence.size)
            assertEquals("WARNING", absence.single().getString("severity"))
            assertFalse(absence.single().toString().contains(original.deviceName))
            assertEquals(1, io.successfulOpens.get())
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(initial, java.io.File(path, "receiver-rx.raw").readBytes())
        } finally {
            settings.level = previousLevel
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `conflicting replacement cannot reopen or write and the same raw session resumes`() {
        val io = StartupIo("compatibility-reconnect")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val manager = service.getSystemService(Context.USB_SERVICE) as UsbManager
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400, initCommands = listOf("UNLOG COM1"),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
        val command = "UNLOG COM1\r\n".encodeToByteArray()
        val before = byteArrayOf(21, 22, 23)
        val after = byteArrayOf(31, 32, 33)
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            val firstProof = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            assertTrue((field("startupOwner").get(service) as RecordingStartupOwner).awaitStopped(10_000))
            assertEquals(RecordingLifecycleState.RECORDING, state().lifecycle)
            assertArrayEquals(command, io.serialTx.toByteArray())
            io.incoming.add(before)
            awaitUsbCondition("initial raw bytes") { state().receiverRxBytes == (firstProof.size + before.size).toLong() }
            val device = manager.deviceList.values.single()
            val writers = requireNotNull(field("writers").get(service))
            val path = requireNotNull(state().sessionPath)

            // Replace the bridge after recovery selected it and retired the previous handle.
            io.afterClose.set { testUsbDevice(service, nativeUblox = true) }
            service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            awaitUsbCondition("recovery mismatch") {
                state().lastError.orEmpty().contains("native u-blox") && field("usbReconnectThread").get(service) == null
            }
            assertEquals(1, io.opens.get())
            assertEquals(1, io.claims.get())
            assertArrayEquals(command, io.serialTx.toByteArray())
            assertNull(field("provisionalUsbRx").get(service))
            assertNull(field("reconnectTransport").get(service))
            assertEquals(RecordingLifecycleState.RECORDING, state().lifecycle)
            assertEquals(path, state().sessionPath)
            assertSame(writers, field("writers").get(service))
            assertEquals(snapshot.sessionId, RecordingSetupBridge.current()?.sessionId)
            assertTrue(ActiveRecordingSessionRegistry.isActive(path))

            shadowOf(manager).addOrUpdateUsbDevice(device, true)
            val secondProof = armStreamProof(service, io)
            awaitUsbCondition("original bridge did not resume") {
                io.successfulOpens.get() == 2 &&
                    !(field("usbRecoveryNeeded").get(service) as java.util.concurrent.atomic.AtomicBoolean).get()
            }
            io.incoming.add(after)
            val expected = firstProof + before + secondProof + after
            awaitUsbCondition("resumed raw bytes") { state().receiverRxBytes == expected.size.toLong() }
            service.onStartCommand(RecordingForegroundService.fixedBaseStopIntent(service, snapshot.sessionId), 0, 3)
            awaitStop(service)
            assertArrayEquals(expected, java.io.File(path, "receiver-rx.raw").readBytes())
            assertArrayEquals(command + command, io.serialTx.toByteArray())
        } finally {
            io.release.countDown(); controller.destroy(); awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupUsbRequestShadow::class])
    fun `detach cancels a held IN request and preserves its late bytes before reopening`() =
        verifyDetachCancelledRead(delayedCompletion = false)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupUsbRequestShadow::class])
    fun `retired IN completion reaches raw capture while replacement waits for USB access`() =
        verifyDetachCancelledRead(delayedCompletion = true)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupUsbRequestShadow::class])
    fun `late IN completion remains owned while native cancel exceeds retirement budget`() =
        verifyDetachCancelledRead(delayedCompletion = true, holdCancel = true)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupUsbRequestShadow::class])
    fun `failed IN cancel retains late raw bytes while OUT still owns the handle`() =
        verifyDetachCancelledRead(delayedCompletion = true, rejectCancel = true, outGate = OutGate.BEFORE_COMPLETION)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupUsbRequestShadow::class])
    fun `accepted cancel retains late IN until the native handle can retire`() =
        verifyDetachCancelledRead(delayedCompletion = true, outGate = OutGate.BEFORE_COMPLETION)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, StartupUsbRequestShadow::class])
    fun `visible OUT completion does not relinquish an outstanding native submission`() =
        verifyDetachCancelledRead(delayedCompletion = true, rejectCancel = true, outGate = OutGate.AFTER_COMPLETION)

    private enum class OutGate { NONE, BEFORE_COMPLETION, AFTER_COMPLETION }

    private fun verifyDetachCancelledRead(delayedCompletion: Boolean, holdCancel: Boolean = false,
        rejectCancel: Boolean = false, outGate: OutGate = OutGate.NONE) {
        val io = StartupIo("cancel-only-input")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val manager = service.getSystemService(Context.USB_SERVICE) as UsbManager
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = emptyList(), shutdownCommands = emptyList()))
        fun state() = field("state").get(service) as RecordingServiceState
        val delayed = CancelOnlyInput(noFixStreamProof.copyOf(18), delayedCompletion, holdCancel, rejectCancel)
        val outEntered = CountDownLatch(1)
        val releaseOut = CountDownLatch(1)
        var out: Thread? = null
        try {
            val first = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            awaitUsbCondition("initial receiver never became ready") { state().lifecycle == RecordingLifecycleState.RECORDING }
            val path = requireNotNull(state().sessionPath)
            val writers = requireNotNull(field("writers").get(service))
            val reader = requireNotNull(field("captureThread").get(service))
            io.cancelOnlyInput.set(delayed)
            assertTrue(delayed.queued.await(5, TimeUnit.SECONDS))
            if (outGate != OutGate.NONE) {
                val usb = field("transport").get(service) as org.rtkcollector.core.transport.SerialTransport
                val hold: () -> Unit = {
                    outEntered.countDown()
                    check(releaseOut.await(8, TimeUnit.SECONDS))
                }
                if (outGate == OutGate.BEFORE_COMPLETION) io.beforeOutQueue = hold
                else io.afterOutQueue = hold
                out = Thread { runCatching { usb.write(byteArrayOf(0x55)) } }.apply { start() }
                assertTrue(outEntered.await(5, TimeUnit.SECONDS))
            }
            val device = manager.deviceList.values.single()
            if (delayedCompletion) shadowOf(manager).addOrUpdateUsbDevice(device, false)
            service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("watchdog did not cancel the old IN request", delayed.cancelled.await(5, TimeUnit.SECONDS))
            if (delayedCompletion) {
                assertTrue("failed wait did not enter the retirement drain", delayed.firstDrain.await(2, TimeUnit.SECONDS))
                Thread.sleep(if (holdCancel || outGate != OutGate.NONE) 1_300L else 400L)
                assertEquals(1, io.successfulOpens.get())
                if (outGate != OutGate.NONE) assertEquals("Native handle closed before OUT submission exited", 0, io.closes.get())
                delayed.releaseCompletion()
                awaitUsbCondition("retired partial read did not reach raw capture") {
                    state().receiverRxBytes == (first.size + delayed.bytes.size).toLong()
                }
                assertEquals(1, io.successfulOpens.get())
                releaseOut.countDown()
                shadowOf(manager).addOrUpdateUsbDevice(device, true)
            }
            awaitUsbCondition("replacement did not reopen") { io.successfulOpens.get() == 2 }
            assertFalse("old partial bytes proved the replacement", state().rawRecordingActive)
            val second = armStreamProof(service, io)
            try {
                awaitUsbCondition("replacement proof did not restore the session") { state().rawRecordingActive }
            } catch (failure: AssertionError) {
                runCatching {
                    val provisional = field("provisionalRead").get(service)
                    val configured = provisional?.let { ReflectionHelpers.getField<Long?>(it, "configuredAt") } != null
                    val current = state()
                    failure.addSuppressed(AssertionError(
                        "timeout context: provisionalPresent=${provisional != null}, configured=$configured, " +
                            "proofPending=${io.pendingStreamProof.get() != null}, " +
                            "receiverBytes=${current.receiverRxBytes}, lifecycle=${current.lifecycle}, " +
                            "rawActive=${current.rawRecordingActive}, successfulOpens=${io.successfulOpens.get()}"
                    ))
                }
                throw failure
            }
            assertSame(reader, field("captureThread").get(service))
            assertSame(writers, field("writers").get(service))
            assertEquals(path, state().sessionPath)
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(first + delayed.bytes + second, java.io.File(path, "receiver-rx.raw").readBytes())
            assertEquals(2, io.successfulOpens.get())
        } finally {
            releaseOut.countDown()
            out?.join(5_000)
            delayed.cancelled.countDown()
            delayed.releaseCompletion()
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `isolated partial input within the receiver silence window does not reopen USB`() {
        val io = StartupIo("sparse-traffic")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = listOf("GNGGA COM1 1"), shutdownCommands = emptyList()))
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            val initial = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            awaitUsbCondition("initial expected frame never verified") { state().rawRecordingActive }
            val health = requireNotNull(field("recordingHealthMonitor").get(service))
            val read = requireNotNull(field("receiverRead").get(service))
            val verification = ReflectionHelpers.getField<ReceiverHandleVerification>(read, "verification")
            val path = requireNotNull(state().sessionPath)
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(java.time.Duration.ofSeconds(8))
            val partial = noFixStreamProof.copyOf(18)
            io.incoming.add(partial)
            awaitUsbCondition("protocol verifier never saw partial input", advanceClock = false) {
                verification.progress()?.end == (initial.size + partial.size).toLong()
            }
            assertEquals(initial.size.toLong(), requireNotNull(verification.progress()).checkedProtocolEnd)
            // More than 15 s since the valid frame, but less than the 10 s
            // silence timeout since the single partial receiver read.
            main.idleFor(java.time.Duration.ofSeconds(8))
            val recorder = requireNotNull(field("activeRecorder").get(service))
            RecordingForegroundService::class.java.getDeclaredMethod("checkReceiverHealth", recorder.javaClass)
                .apply { isAccessible = true }.invoke(service, recorder)
            assertEquals(0L, ReflectionHelpers.getField<Long>(health, "receiverBytesSinceLastProtocolFrame"))
            assertTrue(state().rawRecordingActive)
            assertEquals(1, io.successfulOpens.get())
            assertNull(field("usbReconnectThread").get(service))
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(initial + partial, java.io.File(path, "receiver-rx.raw").readBytes())
        } finally {
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `wrong-size NAV-PVT is saved but only a complete no-fix can promote u-blox`() {
        verifyUbloxStreamLayout("ublox-m8p", 1, 7, ByteArray(20), ByteArray(93), ByteArray(92))
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `malformed RAWX is saved but only a complete observation header can promote u-blox`() {
        verifyUbloxStreamLayout("ublox-m8t", 2, 21, ByteArray(8), ByteArray(16).also { it[11] = 1 }, ByteArray(16))
    }

    private fun verifyUbloxStreamLayout(family: String, messageClass: Int, messageId: Int,
        shortBody: ByteArray, wrongBody: ByteArray, validBody: ByteArray) {
        val io = StartupIo("ublox-stream-structure")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(receiverProfileId = family, commandReceiverFamily = family,
                profileBaud = 230400, serialBaud = 230400, initCommands = emptyList(),
                baudSwitchCommands = emptyList(), modeCommands = listOf("!UBX CFG-MSG $messageClass $messageId 0 1 0 1 0 0"),
                shutdownCommands = emptyList()))
        val malformed = org.rtkcollector.receiver.ublox.UbloxFrame.build(messageClass, messageId, shortBody)
        val inconsistent = org.rtkcollector.receiver.ublox.UbloxFrame.build(messageClass, messageId, wrongBody)
        val complete = org.rtkcollector.receiver.ublox.UbloxFrame.build(messageClass, messageId, validBody)
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            armStreamProof(service, io, malformed)
            startWithUsb(service, snapshot, nativeUblox = true)
            awaitUsbCondition("truncated UBX frame was not appended") {
                state().receiverRxBytes == malformed.size.toLong()
            }
            val decoder = field("receiverVerifier").get(service) as java.util.concurrent.ExecutorService
            decoder.submit {}.get(2, TimeUnit.SECONDS)
            assertFalse("Checksum alone cannot establish stream proof", state().rawRecordingActive)
            val read = requireNotNull(field("provisionalRead").get(service))
            val proof = ReflectionHelpers.getField<ReceiverHandleVerification>(read, "verification").proof
            assertNull("A truncated UBX frame must not qualify", proof.witness(proof.readToken()))
            inconsistent.asList().chunked(62).forEach { io.incoming.add(it.toByteArray()) }
            awaitUsbCondition("inconsistent UBX frame was not appended") {
                state().receiverRxBytes == (malformed.size + inconsistent.size).toLong()
            }
            decoder.submit {}.get(2, TimeUnit.SECONDS)
            assertFalse("A mismatched payload must not qualify", state().rawRecordingActive)
            assertNull("Only a complete supported UBX body can qualify", proof.witness(proof.readToken()))
            complete.asList().chunked(62).forEach { io.incoming.add(it.toByteArray()) }
            awaitUsbCondition("structurally valid UBX did not qualify") { state().rawRecordingActive }
            assertSame(read, field("receiverRead").get(service))
            val path = requireNotNull(state().sessionPath)
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(malformed + inconsistent + complete, java.io.File(path, "receiver-rx.raw").readBytes())
        } finally {
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `continuous corrupt input triggers stall after a delayed watchdog sample`() =
        verifyDelayedCorruptionWatchdog(insertFrame = false)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `a checked but no longer fresh frame breaks corruption continuity`() =
        verifyDelayedCorruptionWatchdog(insertFrame = true)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `expired provisional proof reopens USB and preserves the same raw recording`() {
        val io = StartupIo("expired-provisional-proof")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400, initCommands = emptyList(),
                baudSwitchCommands = emptyList(), modeCommands = listOf("GNGGA COM1 1"), shutdownCommands = emptyList()))
        val verifier = field("receiverVerifier").get(service) as java.util.concurrent.ExecutorService
        val decoderBlocked = CountDownLatch(1)
        val decode = CountDownLatch(1)
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            verifier.execute {
                decoderBlocked.countDown()
                check(decode.await(15, TimeUnit.SECONDS))
            }
            assertTrue(decoderBlocked.await(5, TimeUnit.SECONDS))
            val first = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            awaitUsbCondition("first bytes not admitted before decoder release") {
                state().receiverRxBytes == first.size.toLong()
            }
            val firstRead = requireNotNull(field("provisionalRead").get(service))
            val recording = requireNotNull(field("activeRecorder").get(service))
            val writers = requireNotNull(field("writers").get(service))
            val checkHealth = RecordingForegroundService::class.java
                .getDeclaredMethod("checkReceiverHealth", recording.javaClass).apply { isAccessible = true }
            val watch = field("receiverWatch").get(service) as java.util.concurrent.Future<*>
            watch.cancel(false)
            (field("receiverWatchdog").get(service) as java.util.concurrent.ScheduledExecutorService)
                .submit {}.get(2, TimeUnit.SECONDS)

            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(11))
            decode.countDown()
            val verification = ReflectionHelpers.getField<ReceiverHandleVerification>(firstRead, "verification")
            awaitUsbCondition("late stale frame never reached the decoder") {
                verification.proof.witness(verification.proof.readToken()) != null
            }
            assertFalse(state().rawRecordingActive)
            checkHealth.invoke(service, recording)
            assertNotSame("Expired proof kept the old provisional owner", firstRead, field("provisionalRead").get(service))
            awaitUsbCondition("USB never reopened after expired proof") { io.successfulOpens.get() == 2 }
            val second = armStreamProof(service, io)
            awaitUsbCondition("fresh proof on the reopened receiver was not promoted") { state().rawRecordingActive }
            val path = requireNotNull(state().sessionPath)
            assertEquals(snapshot.sessionId, RecordingSetupBridge.current()?.sessionId)
            assertSame(writers, field("writers").get(service))
            assertSame(recording, field("activeRecorder").get(service))
            assertEquals(2, io.successfulOpens.get())
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(first + second, java.io.File(path, "receiver-rx.raw").readBytes())
        } finally {
            decode.countDown()
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `first split provisional frame keeps the handle only within its proof grace`() {
        verifyFirstProvisionalTail(20)
        verifyFirstProvisionalTail(null)
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `late first split frame cannot promote between watchdog ticks`() {
        verifyFirstProvisionalTail(501)
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `silence and corruption together invalidate a pre-silence partial frame`() {
        verifyFirstProvisionalTail(null, silenceBeforeFault = true)
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `reopened corrupt stream changes the acknowledged disconnect without a new episode`() {
        verifyFirstProvisionalTail(20, afterDetach = true)
    }

    private fun verifyFirstProvisionalTail(tailAt: Long?, silenceBeforeFault: Boolean = false, afterDetach: Boolean = false) {
        val io = StartupIo("first-provisional-tail")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400, initCommands = emptyList(),
                baudSwitchCommands = emptyList(), modeCommands = listOf("GNGGA COM1 1"), shutdownCommands = emptyList()))
        val main = shadowOf(Looper.getMainLooper())
        val frame = noFixStreamProof
        val prefix = frame.copyOf(20)
        val noise = ByteArray(20) { 0x55 }
        val expected = java.io.ByteArrayOutputStream()
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            if (afterDetach) expected.write(armStreamProof(service, io))
            startWithUsb(service, snapshot)
            val disconnected = if (afterDetach) {
                awaitUsbCondition("initial proof was not promoted") { state().rawRecordingActive }
                val alarms = field("alarmController").get(service) as RecordingAlarmController
                val usb = service.getSystemService(Context.USB_SERVICE) as UsbManager
                val device = usb.deviceList.values.single()
                service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
                awaitUsbCondition("disconnect episode missing") {
                    alarms.snapshot().activeEpisodes.any { it.receiverFault == org.rtkcollector.app.alarms.ReceiverFault.DISCONNECTED }
                }
                val episode = alarms.snapshot().activeEpisodes.single { it.id.cause == RecordingAlarmEvidence.CONNECTION }
                assertTrue(alarms.post(AlarmCommand.Acknowledge(episode.id.generation, setOf(episode.id),
                    android.os.SystemClock.elapsedRealtime())))
                awaitUsbCondition("disconnect acknowledgement missing") {
                    alarms.snapshot().activeEpisodes.any { it.id == episode.id && it.acknowledged }
                }
                episode.id
            } else null
            awaitUsbCondition("initial reader was not ready for proof") {
                field("provisionalRead").get(service)?.let {
                    ReflectionHelpers.getField<Long?>(it, "configuredAt")
                } != null
            }
            var first = requireNotNull(field("provisionalRead").get(service))
            val recorder = requireNotNull(field("activeRecorder").get(service))
            val writers = requireNotNull(field("writers").get(service))
            (field("receiverWatch").get(service) as java.util.concurrent.Future<*>).cancel(false)
            (field("receiverWatchdog").get(service) as java.util.concurrent.ScheduledExecutorService)
                .submit {}.get(2, TimeUnit.SECONDS)
            val checkHealth = RecordingForegroundService::class.java
                .getDeclaredMethod("checkReceiverHealth", recorder.javaClass).apply { isAccessible = true }
            fun feedCorruption(read: Any, samplingFirstRead: Boolean) {
                val verifier = ReflectionHelpers.getField<ReceiverHandleVerification>(read, "verification")
                for (second in 0..15) {
                    if (second > 0) main.idleFor(java.time.Duration.ofSeconds(1))
                    val chunk = if (second == 15) noise + prefix else noise
                    expected.write(chunk)
                    io.incoming.add(chunk)
                    awaitUsbCondition("verifier did not check input at second $second", advanceClock = false) {
                        (verifier.progress()?.end ?: 0L) >= expected.size().toLong()
                    }
                    if (second == 0 && samplingFirstRead) checkHealth.invoke(service, recorder)
                }
                assertNull(verifier.proof.witness(verifier.proof.readToken()))
            }
            feedCorruption(first, samplingFirstRead = true)
            if (silenceBeforeFault) {
                main.idleFor(java.time.Duration.ofSeconds(11))
                checkHealth.invoke(service, recorder)
                assertNotSame("A pre-silence prefix cannot extend a failed transport",
                    first, field("provisionalRead").get(service))
                return
            }
            checkHealth.invoke(service, recorder)
            if (disconnected != null) {
                val alarms = field("alarmController").get(service) as RecordingAlarmController
                fun awaitSameFault(fault: org.rtkcollector.app.alarms.ReceiverFault) {
                    awaitUsbCondition("original acknowledged alarm did not change to $fault", advanceClock = false) {
                        alarms.snapshot().activeEpisodes.any { it.id == disconnected && it.acknowledged && it.receiverFault == fault }
                    }
                }
                awaitSameFault(org.rtkcollector.app.alarms.ReceiverFault.UNDECODABLE)
                assertFalse(alarms.snapshot().cues.any { it.id.episode == disconnected })
                val usb = service.getSystemService(Context.USB_SERVICE) as UsbManager
                val device = usb.deviceList.values.single()
                service.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device))
                main.idle()
                awaitSameFault(org.rtkcollector.app.alarms.ReceiverFault.DISCONNECTED)
                checkHealth.invoke(service, recorder)
                awaitUsbCondition("second provisional receiver did not initialize") {
                    field("provisionalRead").get(service)?.takeIf { it !== first }?.let {
                        ReflectionHelpers.getField<Long?>(it, "configuredAt")
                    } != null
                }
                first = requireNotNull(field("provisionalRead").get(service))
                feedCorruption(first, samplingFirstRead = false)
                checkHealth.invoke(service, recorder)
                awaitSameFault(org.rtkcollector.app.alarms.ReceiverFault.UNDECODABLE)
                assertFalse(alarms.snapshot().cues.any { it.id.episode == disconnected })
            }
            assertSame("The first valid frame prefix deserves a bounded wait", first, field("provisionalRead").get(service))
            if (tailAt != null) {
                main.idleFor(java.time.Duration.ofMillis(tailAt))
                val tail = frame.copyOfRange(prefix.size, frame.size)
                expected.write(tail)
                io.incoming.add(tail)
            }
            if (tailAt == 20L) {
                awaitUsbCondition("completed tail was not promoted on its original transport") { state().rawRecordingActive }
                assertEquals(if (afterDetach) 3 else 1, io.successfulOpens.get())
            } else if (tailAt == null) {
                main.idleFor(java.time.Duration.ofMillis(499))
                checkHealth.invoke(service, recorder)
                assertSame(first, field("provisionalRead").get(service))
                main.idleFor(java.time.Duration.ofMillis(1))
                checkHealth.invoke(service, recorder)
                assertNotSame("No tail must retire the old handle at the deadline", first, field("provisionalRead").get(service))
            } else {
                awaitUsbCondition("After processing the late tail the original handle must not be promoted") {
                    field("receiverRead").get(service) === first || field("provisionalRead").get(service) !== first
                }
                assertNotSame("Late-tail proof must not promote the expired handle", first, field("receiverRead").get(service))
            }
            if (tailAt != 20L) {
                checkHealth.invoke(service, recorder)
                awaitUsbCondition("receiver did not reopen after the first prefix expired") { io.successfulOpens.get() == 2 }
                expected.write(armStreamProof(service, io))
                awaitUsbCondition("replacement receiver did not verify") { state().rawRecordingActive }
            }
            assertEquals(snapshot.sessionId, RecordingSetupBridge.current()?.sessionId)
            assertSame(writers, field("writers").get(service))
            val path = requireNotNull(state().sessionPath)
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertArrayEquals(expected.toByteArray(), java.io.File(path, "receiver-rx.raw").readBytes())
            val journal = java.io.File(path, "events.jsonl").readLines().map { org.json.JSONObject(it) }
            val stalled = journal.single { it.optString("type") == "receiver-protocol-stalled" }
            val recovered = journal.single { it.optString("type") == "receiver-protocol-recovered" }
            assertEquals(stalled.getString("correlationId"), recovered.getString("correlationId"))
            assertTrue(journal.indexOf(stalled) < journal.indexOf(recovered))
        } finally {
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `a checked frame breaks corruption continuity before handle promotion`() =
        verifyDelayedCorruptionWatchdog(insertFrame = true, provisional = true)

    private fun verifyDelayedCorruptionWatchdog(insertFrame: Boolean, provisional: Boolean = false) {
        val io = StartupIo("delayed-health-sample")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val diagnosticsDirectory = java.nio.file.Files.createTempDirectory("delayed-corruption-diagnostics").toFile()
        val diagnosticsStore = org.rtkcollector.app.diagnostics.DiagnosticsStore(diagnosticsDirectory)
        val diagnostics = org.rtkcollector.app.diagnostics.RuntimeDiagnostics(
            diagnosticsStore,
            level = { org.rtkcollector.app.diagnostics.DiagnosticLevel.VERBOSE },
            submit = { _, task -> task.run() },
        ) { true }
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = listOf("GNGGA COM1 1"), shutdownCommands = emptyList()))
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            field("runtimeDiagnostics\$delegate").set(service, lazyOf(diagnostics))
            val initial = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            awaitUsbCondition("initial expected frame never verified") { state().rawRecordingActive }
            val scheduled = field("receiverWatch").get(service) as java.util.concurrent.Future<*>
            scheduled.cancel(false)
            val scheduler = field("receiverWatchdog").get(service) as java.util.concurrent.ScheduledExecutorService
            scheduler.submit {}.get(2, TimeUnit.SECONDS)

            val read = requireNotNull(field("receiverRead").get(service))
            // Hold the watchdog in its provisional branch while the real reader
            // and verifier deliver the two intervals in byte-admission order.
            if (provisional) field("provisionalRead").set(service, read)
            val verification = ReflectionHelpers.getField<ReceiverHandleVerification>(read, "verification")
            val recorder = requireNotNull(field("activeRecorder").get(service))
            val checkHealth = RecordingForegroundService::class.java
                .getDeclaredMethod("checkReceiverHealth", recorder.javaClass).apply { isAccessible = true }
            val monitor = requireNotNull(field("recordingHealthMonitor").get(service))
            val noise = ByteArray(20) { 0x55 }
            val canary = "rc23-bad"
            canary.toByteArray(Charsets.US_ASCII).copyInto(noise)
            val exporter = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(diagnosticsDirectory.resolve("cache"))
            fun exportedStalls(): List<org.json.JSONObject> {
                assertTrue(diagnostics.flushForSnapshot())
                val archive = exporter.exportRuntimeLogs(diagnosticsStore, diagnosticsStore.status(true, false,
                    org.rtkcollector.app.diagnostics.DiagnosticLevel.VERBOSE))
                return java.util.zip.ZipFile(archive).use { zip ->
                    val jsonl = zip.getEntry("essential/essential.jsonl")?.let {
                        zip.getInputStream(it).bufferedReader().use { reader -> reader.readText() }
                    }.orEmpty()
                    assertFalse(jsonl.contains(canary))
                    jsonl.lineSequence().filter(String::isNotBlank).map { org.json.JSONObject(it) }
                        .filter { it.getString("type") == org.rtkcollector.app.diagnostics.DiagnosticCode.USB_PROTOCOL_STALLED.wireCode }
                        .toList()
                }
            }
            val main = shadowOf(Looper.getMainLooper())
            var expectedEnd = initial.size.toLong()
            fun submit(bytes: ByteArray, time: Int) {
                if (time != 0) main.idleFor(java.time.Duration.ofSeconds(1))
                expectedEnd += bytes.size
                io.incoming.add(bytes)
                awaitUsbCondition("verifier did not check read at $time") {
                    (verification.progress()?.end ?: 0L) >= expectedEnd
                }
            }
            val firstSample = if (insertFrame) 18 else 15
            for (time in 0..firstSample) {
                submit(if (insertFrame && time == 8) initial else noise, time)
                if (time == 0) checkHealth.invoke(service, recorder)
            }
            assertFalse(ReflectionHelpers.getField<Boolean>(monitor, "receiverProtocolStalled"))
            checkHealth.invoke(service, recorder)
            if (insertFrame) {
                assertFalse("a stale valid frame separated the two corrupt intervals",
                    ReflectionHelpers.getField<Boolean>(monitor, "receiverProtocolStalled"))
                assertTrue("Continuous corruption must be observed before an export reports it", exportedStalls().isEmpty())
                for (time in 19..24) submit(noise, time)
                checkHealth.invoke(service, recorder)
            }
            assertTrue("watchdog missed 15 seconds of verified continuous corruption",
                ReflectionHelpers.getField<Boolean>(monitor, "receiverProtocolStalled"))
            val stalled = exportedStalls()
            assertEquals(1, stalled.size)
            assertEquals("INVALID", stalled.single().getJSONObject("attributes").getString("causeCode"))
        } finally {
            if (provisional) field("provisionalRead").set(service, null)
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
            diagnosticsDirectory.deleteRecursively()
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `same handle recovery announces its checked position before offering a waiting cue`() =
        verifySameHandleRecoveryPosition(bestnavFirst = null)

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `selected BESTNAV recovery fix survives either order of secondary GGA in the same read`() {
        verifySameHandleRecoveryPosition(bestnavFirst = false)
        verifySameHandleRecoveryPosition(bestnavFirst = true)
    }

    private enum class RecoverySplit { STALE_FIRST_BYTE, PREFIX_BEFORE_LOSS }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `split stale and pre-loss GGA frames cannot suppress the waiting cue`() {
        verifySameHandleRecoveryPosition(bestnavFirst = null, split = RecoverySplit.STALE_FIRST_BYTE)
        verifySameHandleRecoveryPosition(bestnavFirst = null, split = RecoverySplit.PREFIX_BEFORE_LOSS)
    }

    private fun verifySameHandleRecoveryPosition(bestnavFirst: Boolean?, split: RecoverySplit? = null) {
        val store = AlarmSettingsStore(org.robolectric.RuntimeEnvironment.getApplication())
        if (split != null) store.write(AlarmSettingsSnapshot.defaults().copy(positionLossDelayMillis = 1_000))
        val io = StartupIo("same-handle-proof")
        startupIo = io
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                baudSwitchCommands = emptyList(), initCommands = emptyList(),
                modeCommands = if (bestnavFirst == null) listOf("GNGGA COM1 1")
                    else listOf("BESTNAVB COM1 1", "GNGGA COM1 1"), shutdownCommands = emptyList()))
        val speechEffects = field("alarmEffects").get(service)
        val gga = "\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n".encodeToByteArray()
        val prefixSize = 20
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            field("alarmEffects").set(service, null)
            val initial = armStreamProof(service, io)
            startWithUsb(service, snapshot, inputPacketSize = if (bestnavFirst == null) 64 else 512)
            awaitUsbCondition("initial no-fix stream never qualified") { state().rawRecordingActive }
            val scheduled = field("receiverWatch").get(service) as java.util.concurrent.Future<*>
            scheduled.cancel(false)
            val scheduler = field("receiverWatchdog").get(service) as java.util.concurrent.ScheduledExecutorService
            scheduler.submit {}.get(2, TimeUnit.SECONDS)
            val fanout = field("advisoryFanout").get(service) as org.rtkcollector.core.capture.AsyncAdvisoryFanout
            assertTrue(fanout.shutdown(2_000))
            val recorder = requireNotNull(field("activeRecorder").get(service))
            val check = RecordingForegroundService::class.java
                .getDeclaredMethod("checkReceiverHealth", recorder.javaClass).apply { isAccessible = true }
            val alarms = field("alarmController").get(service) as RecordingAlarmController
            val read = requireNotNull(field("receiverRead").get(service))
            val verification = ReflectionHelpers.getField<ReceiverHandleVerification>(read, "verification")
            check.invoke(service, recorder)
            if (split == RecoverySplit.PREFIX_BEFORE_LOSS) {
                io.incoming.add(gga.copyOf(prefixSize))
                awaitUsbCondition("pre-loss frame prefix did not enter the verifier") {
                    (verification.progress()?.end ?: 0L) >= (initial.size + prefixSize).toLong()
                }
                check.invoke(service, recorder)
            }
            // Deliberately disallow reopening in this fixture: the same transport resumes.
            field("activeUsbVid").set(service, null)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(11))
            check.invoke(service, recorder)
            awaitUsbCondition("receiver stall did not raise its alarm") {
                alarms.snapshot().activeEpisodes.any { it.id.cause == RecordingAlarmEvidence.CONNECTION }
            }
            val timeline = field("recoveryEvidence").get(service) as org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner
            val episode = requireNotNull(timeline.current())
            val path = requireNotNull(state().sessionPath)
            val lost = alarms.snapshot().activeEpisodes.single { it.id.cause == RecordingAlarmEvidence.CONNECTION }
            assertTrue(alarms.post(AlarmCommand.Acknowledge(lost.id.generation, setOf(lost.id),
                android.os.SystemClock.elapsedRealtime())))
            awaitUsbCondition("receiver alarm was not acknowledged") {
                alarms.snapshot().activeEpisodes.any { it.id == lost.id && it.acknowledged }
            }
            val checkStallJournal = bestnavFirst == null && split == null
            if (checkStallJournal) {
                repeat(2) {
                    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(
                        org.rtkcollector.core.capture.RecordingHealthMonitor.DEFAULT_REPEAT_MILLIS))
                    check.invoke(service, recorder)
                }
            }
            // Put fresh fixture input strictly after the alarm's millisecond, even if Ack was immediate.
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            val valid = if (bestnavFirst == null) gga else {
                val bestnav = MockGpsServiceTest.bestnavAtUtc(MockRoverEpochsTest.gpst(2300, 1000) - 18_000L)
                if (bestnavFirst) bestnav + gga else gga + bestnav
            }
            val extra = when (split) {
                RecoverySplit.STALE_FIRST_BYTE -> {
                    io.incoming.add(gga.copyOf(prefixSize))
                    awaitUsbCondition("first bytes of the stale split fix never reached the verifier") {
                        (verification.progress()?.end ?: 0L) >= (initial.size + prefixSize).toLong()
                    }
                    shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_300))
                    io.incoming.add(gga.copyOfRange(prefixSize, gga.size))
                    0
                }
                RecoverySplit.PREFIX_BEFORE_LOSS -> {
                    io.incoming.add(gga.copyOfRange(prefixSize, gga.size))
                    // This independent post-loss no-fix frame qualifies the stream.
                    io.incoming.add(noFixStreamProof)
                    noFixStreamProof.size
                }
                null -> {
                    if (bestnavFirst == null) valid.asList().chunked(64).forEach { io.incoming.add(it.toByteArray()) }
                    else io.incoming.add(valid)
                    0
                }
            }
            awaitUsbCondition("receiver verifier did not see the valid fix") {
                (verification.progress()?.validEnd ?: 0L) >= (initial.size + valid.size + extra).toLong()
            }
            val at = requireNotNull(verification.progress()).validMs
            val rmc = "\$GPRMC,123519,A,4807.038,N,01131.000,E,022.4,084.4,230394,003.1,W*6A\r\n".encodeToByteArray()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
            rmc.asList().chunked(64).forEach { io.incoming.add(it.toByteArray()) }
            awaitUsbCondition("receiver verifier did not see the second stream frame") {
                (verification.progress()?.validEnd ?: 0L) >= (initial.size + valid.size + extra + rmc.size).toLong()
            }
            assertTrue(requireNotNull(verification.progress()).validMs > at)
            check.invoke(service, recorder)
            awaitUsbCondition("the connection did not recover") {
                alarms.snapshot().activeEpisodes.none { it.id.cause == RecordingAlarmEvidence.CONNECTION }
            }
            val recovered = alarms.snapshot().cues.single { it.id.phase == CuePhase.RECOVERY &&
                it.id.episode.cause == RecordingAlarmEvidence.CONNECTION }
            assertEquals(split != null, recovered.id.receiverWaiting)
            assertEquals(if (split == null) "GPS receiver reconnected." else
                "GPS receiver reconnected. Waiting for position.", (recovered.material as AlarmCueMaterial.Phrase).text)
            assertSame(read, field("receiverRead").get(service))
            val delay = (field("alarmSettingsSnapshot").get(service) as AlarmSettingsSnapshot).positionLossDelayMillis
            val generation = alarms.snapshot().generation
            assertFalse(alarms.snapshot().activeEpisodes.any { it.id.cause == RecordingAlarmEvidence.POSITION })
            if (split == null) {
                alarms.post(AlarmCommand.Tick(generation, at + delay))
                awaitUsbCondition("position grace never expired without another fix") {
                    alarms.snapshot().activeEpisodes.any { it.id.cause == RecordingAlarmEvidence.POSITION }
                }
            }
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            val journal = java.io.File(path, "events.jsonl").readLines().map { org.json.JSONObject(it) }
            if (checkStallJournal) {
                val type = "receiver-rx-stalled"
                val warnings = journal.filter { it.optString("type") == type }
                assertEquals("Stall repeats must not look like separate failures", 1, warnings.size)
                val repeats = journal.filter { it.optString("type") == "diagnostic-repeat-summary" &&
                    it.optString("repeatedCode") == type }
                assertEquals("Two repeat samples must be retained", 2L, repeats.sumOf { it.getLong("additional") })
                val recoveredAt = journal.indexOfFirst { it.optString("type") == "receiver-rx-recovered" }
                assertTrue("Outstanding repeat counts must precede recovery",
                    recoveredAt > journal.indexOf(repeats.last()))
                assertEquals(warnings.single().getString("correlationId"), journal[recoveredAt].getString("correlationId"))
            }
            val records = journal.filter { it.optString("incidentId") == episode.number.toString() }
            val firstRx = records.single { it.getString("type") == "recovery-first-rx" }
                .getLong("elapsedRealtimeMillis")
            assertTrue("the first RX receipt cannot come from before this interruption", firstRx > episode.startedAt)
            assertTrue("the first RX receipt cannot follow verified recovery", firstRx <= at)
            assertEquals(at, records.single { it.getString("type") == "recovery-first-valid-stream" }
                .getLong("elapsedRealtimeMillis"))
            if (split != null) {
                assertTrue(records.none { it.getString("type") == "recovery-first-selected-fix" })
            }
        } finally {
            field("alarmEffects").set(service, speechEffects)
            controller.destroy()
            awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId)
            startupIo = null
            if (split != null) store.write(AlarmSettingsSnapshot.defaults())
        }
    }

    private fun awaitUsbCondition(label: String, advanceClock: Boolean = true, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < until) {
            if (advanceClock) shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            Thread.sleep(5)
        }
        assertTrue(label, condition())
    }

    private fun field(name: String) = RecordingForegroundService::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun seedMetadata(service: RecordingForegroundService, id: String) {
        field("activeSessionMetadata").set(service, org.rtkcollector.core.session.SessionMetadata(
            appVersion = "test", androidDeviceModel = "test", androidVersion = "test", receiverDriverId = "test",
            receiverIdentification = null, usbVid = null, usbPid = null, baudRate = 230400,
            serialParameters = org.rtkcollector.core.session.SerialParameters(), mode = org.rtkcollector.core.session.SessionMode.ROVER,
            startedAt = "2026-11-01T00:00:00Z", stoppedAt = null, ntrip = null,
            antenna = org.rtkcollector.core.session.AntennaMetadata(), sessionUuid = id, linkedBaseSessionUuid = null))
        val provenance = SetupBridgeState(id, 1L, "test", emptyMap())
        field("startedSetupState").set(service, provenance); field("latestAcceptedSetupState").set(service, provenance)
    }

    internal fun awaitStop(service: RecordingForegroundService) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        val stopping = field("stopping").get(service) as java.util.concurrent.atomic.AtomicBoolean
        while (stopping.get() && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertFalse("recording did not finish cleanup", stopping.get())
    }

    internal fun startWithUsb(service: RecordingForegroundService, snapshot: RunningSetupSnapshot,
        dial: org.rtkcollector.app.profile.CasterDialSnapshot? = null, nativeUblox: Boolean = false,
        inputPacketSize: Int = 64) {
        val device = testUsbDevice(service, nativeUblox, inputPacketSize)
        val token = RecordingSetupBridge.stageStart(snapshot, dial = dial)
        service.onStartCommand(Intent(service, RecordingForegroundService::class.java)
            .setAction(RecordingForegroundService.ACTION_START)
            .putExtra(RecordingForegroundService.EXTRA_SETUP_TOKEN, token)
            .putExtra(RecordingForegroundService.EXTRA_USB_DEVICE, device), 0, 1)
    }

    internal fun armStreamProof(service: RecordingForegroundService, io: StartupIo,
        frame: ByteArray = noFixStreamProof): ByteArray {
        io.streamReady = {
            field("provisionalRead").get(service)?.let { ReflectionHelpers.getField<Long?>(it, "configuredAt") } != null
        }
        check(io.pendingStreamProof.compareAndSet(null, frame))
        return frame
    }

    internal val noFixStreamProof: ByteArray
        get() = "\$GNGGA,120000,5000.000,N,01400.000,E,0,00,99.9,,,,,,*57\r\n".encodeToByteArray()

    private fun testUsbDevice(service: RecordingForegroundService, nativeUblox: Boolean = false,
        inputPacketSize: Int = 64, path: String = "/dev/bus/usb/001/001"): UsbDevice {
        val input = ReflectionHelpers.callConstructor(UsbEndpoint::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, 0x81), ClassParameter.from(Int::class.javaPrimitiveType, 2),
            ClassParameter.from(Int::class.javaPrimitiveType, inputPacketSize), ClassParameter.from(Int::class.javaPrimitiveType, 0))
        val output = ReflectionHelpers.callConstructor(UsbEndpoint::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, 2), ClassParameter.from(Int::class.javaPrimitiveType, 2),
            ClassParameter.from(Int::class.javaPrimitiveType, 64), ClassParameter.from(Int::class.javaPrimitiveType, 0))
        val usbInterface = ReflectionHelpers.callConstructor(UsbInterface::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, 0), ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(String::class.java, "serial"), ClassParameter.from(Int::class.javaPrimitiveType, 10),
            ClassParameter.from(Int::class.javaPrimitiveType, 0), ClassParameter.from(Int::class.javaPrimitiveType, 0))
        ReflectionHelpers.callInstanceMethod<Unit>(usbInterface, "setEndpoints",
            ClassParameter.from(Array<Parcelable>::class.java, arrayOf<Parcelable>(input, output)))
        val configuration = ReflectionHelpers.callConstructor(UsbConfiguration::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, 1), ClassParameter.from(String::class.java, "serial"),
            ClassParameter.from(Int::class.javaPrimitiveType, 0), ClassParameter.from(Int::class.javaPrimitiveType, 0))
        ReflectionHelpers.callInstanceMethod<Unit>(configuration, "setInterfaces",
            ClassParameter.from(Array<Parcelable>::class.java, arrayOf<Parcelable>(usbInterface)))
        val device = org.robolectric.shadow.api.Shadow.newInstanceOf(UsbDevice::class.java)
        ReflectionHelpers.setField(device, "mName", path)
        if (nativeUblox) {
            ReflectionHelpers.setField(device, "mVendorId", 0x1546)
            ReflectionHelpers.setField(device, "mProductId", 0x01a8)
        }
        ReflectionHelpers.setField(device, "mConfigurations", arrayOf(configuration))
        shadowOf(service.getSystemService(Context.USB_SERVICE) as UsbManager).addOrUpdateUsbDevice(device, true)
        return device
    }

    class CancelOnlyInput(
        val bytes: ByteArray,
        val delayedCompletion: Boolean = false,
        val holdCancel: Boolean = false,
        val rejectCancel: Boolean = false,
    ) {
        val queued = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val firstDrain = CountDownLatch(1)
        val failedWait = java.util.concurrent.atomic.AtomicBoolean()
        val pendingCompletion = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>()
        val cancelCanReturn = CountDownLatch(1)
        fun releaseCompletion() {
            pendingCompletion.getAndSet(null)?.invoke()
            cancelCanReturn.countDown()
        }
    }

    class StartupIo(val phase: String) {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val opens = java.util.concurrent.atomic.AtomicInteger()
        val successfulOpens = java.util.concurrent.atomic.AtomicInteger()
        val readFailures = java.util.concurrent.atomic.AtomicInteger()
        val openFailures = java.util.concurrent.atomic.AtomicInteger()
        val closes = java.util.concurrent.atomic.AtomicInteger()
        val claims = java.util.concurrent.atomic.AtomicInteger()
        val afterPermission = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>()
        val afterOpen = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>()
        val afterClose = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>()
        val incoming = java.util.concurrent.ConcurrentLinkedQueue<ByteArray>()
        val cancelOnlyInput = java.util.concurrent.atomic.AtomicReference<CancelOnlyInput?>()
        val serialTx = java.io.ByteArrayOutputStream()
        @Volatile var disconnected = false
        @Volatile var beforeRead: (() -> Unit)? = null
        @Volatile var beforeOutQueue: (() -> Unit)? = null
        @Volatile var afterOutQueue: (() -> Unit)? = null
        @Volatile var streamReady: (() -> Boolean)? = null
        val pendingStreamProof = java.util.concurrent.atomic.AtomicReference<ByteArray?>()
        @Volatile var onStreamProof: ((ByteArray) -> Unit)? = null
        @Volatile var answerBaudProbes = false
        @Volatile var onProbeReply: ((ByteArray) -> Unit)? = null
        val closeFailures = java.util.concurrent.atomic.AtomicInteger()
        @Volatile var failClaim = false
        val streams = java.util.concurrent.ConcurrentHashMap<String, java.io.ByteArrayOutputStream>()
        val openedDocuments = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val closedDocuments = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        @Volatile var interrupted = false
        @Volatile var failRawClose = false
        @Volatile var failOpenArtifact: String? = null
        @Volatile var blockOpenArtifact: String? = null
        @Volatile var blockReconnectedTxOpen = false
        @Volatile var blockRawWrite = false
        val rawWriteEntered = CountDownLatch(1)
        val rawWriteRelease = CountDownLatch(1)
        @Volatile var failWriteArtifact: String? = null
        @Volatile var blockCloseArtifact: String? = null
        @Volatile var canceled = false
        val lateMockEnables = java.util.concurrent.atomic.AtomicInteger()
        val mockRemoved = CountDownLatch(1)
        @Volatile var sessionUri: String? = null
        fun block() {
            entered.countDown()
            // These barriers must be retained through Stop until the test explicitly releases them.
            val seconds = if (blockOpenArtifact != null || blockCloseArtifact != null || blockReconnectedTxOpen) 30L else 10L
            try { check(release.await(seconds, TimeUnit.SECONDS)) { "fixture timed out in $phase" } }
            catch (error: InterruptedException) { interrupted = true; throw error }
            interrupted = interrupted || Thread.currentThread().isInterrupted
        }
    }

    @Implements(UsbManager::class)
    class StartupUsbManagerShadow : org.robolectric.shadows.ShadowUsbManager() {
        @Implementation override fun hasPermission(device: UsbDevice): Boolean =
            super.hasPermission(device).also { if (it) startupIo?.afterPermission?.getAndSet(null)?.invoke() }

        @Implementation override fun openDevice(device: UsbDevice): UsbDeviceConnection? {
            startupIo?.let { it.opens.incrementAndGet(); if (it.phase == "usb-open") it.block() }
            startupIo?.let { if (it.disconnected) { it.openFailures.incrementAndGet(); return null } }
            return super.openDevice(device).also {
                if (it != null) {
                    startupIo?.successfulOpens?.incrementAndGet()
                    startupIo?.afterOpen?.getAndSet(null)?.invoke()
                }
            }
        }
    }

    @Implements(android.hardware.usb.UsbRequest::class)
    class StartupUsbRequestShadow {
        @org.robolectric.annotation.RealObject lateinit var request: android.hardware.usb.UsbRequest
        private lateinit var owner: UsbDeviceConnection
        private lateinit var endpoint: UsbEndpoint
        @Volatile private var cancelCompletion: (() -> Boolean)? = null
        @Implementation fun initialize(connection: UsbDeviceConnection, endpoint: UsbEndpoint): Boolean {
            owner = connection
            this.endpoint = endpoint
            return true
        }
        @Implementation fun queue(buffer: java.nio.ByteBuffer): Boolean {
            if (endpoint.direction == UsbConstants.USB_DIR_IN) {
                startupIo?.cancelOnlyInput?.getAndSet(null)?.let { delayed ->
                    val connection = org.robolectric.shadow.api.Shadow.extract<StartupUsbConnectionShadow>(owner)
                    val complete: () -> Unit = {
                        buffer.put(delayed.bytes)
                        connection.completed.add(request)
                    }
                    cancelCompletion = {
                        if (delayed.delayedCompletion) delayed.pendingCompletion.set(complete) else complete()
                        delayed.cancelled.countDown()
                        if (delayed.holdCancel) check(delayed.cancelCanReturn.await(8, TimeUnit.SECONDS))
                        !delayed.rejectCancel
                    }
                    connection.cancelOnlyWaiting = delayed
                    delayed.queued.countDown()
                    return true
                }
            }
            val bytes = ByteArray(buffer.remaining())
            if (endpoint.direction == UsbConstants.USB_DIR_OUT) {
                startupIo?.beforeOutQueue?.invoke()
                buffer.duplicate().get(bytes)
            }
            val count = owner.bulkTransfer(endpoint, bytes, bytes.size, 1000)
            if (count < 0) return false
            if (endpoint.direction == UsbConstants.USB_DIR_IN) buffer.put(bytes, 0, count)
            else buffer.position(buffer.position() + count)
            org.robolectric.shadow.api.Shadow.extract<StartupUsbConnectionShadow>(owner).completed.add(request)
            if (endpoint.direction == UsbConstants.USB_DIR_OUT) startupIo?.afterOutQueue?.invoke()
            return true
        }
        @Implementation fun cancel(): Boolean {
            return cancelCompletion?.also { cancelCompletion = null }?.invoke() ?: true
        }
        @Implementation fun close() = Unit
    }

    @Implements(UsbDeviceConnection::class)
    class StartupUsbConnectionShadow : org.robolectric.shadows.ShadowUsbDeviceConnection() {
        val completed = java.util.concurrent.LinkedBlockingQueue<android.hardware.usb.UsbRequest>()
        @Volatile var cancelOnlyWaiting: CancelOnlyInput? = null
        private var sawStreamBoundary = false
        private var versionQueries = 0
        @Implementation override fun requestWait(timeout: Long): android.hardware.usb.UsbRequest {
            val held = cancelOnlyWaiting
            if (held?.delayedCompletion == true) {
                if (timeout > 0 && held.failedWait.compareAndSet(false, true)) {
                    check(held.cancelled.await(8, TimeUnit.SECONDS))
                    error("Native wait failed after the device disconnected")
                }
                if (timeout == 0L) held.firstDrain.countDown()
            }
            val budget = if (held?.cancelled?.count == 1L) 8_000L else timeout
            return completed.poll(budget, TimeUnit.MILLISECONDS) ?: throw java.util.concurrent.TimeoutException()
        }

        @Implementation override fun claimInterface(usbInterface: UsbInterface, force: Boolean): Boolean {
            startupIo?.claims?.incrementAndGet()
            if (startupIo?.failClaim == true) throw java.io.IOException("claim failed")
            return super.claimInterface(usbInterface, force)
        }
        @Implementation fun close() {
            startupIo?.let {
                it.closes.incrementAndGet()
                if (it.closeFailures.getAndDecrement() > 0) throw java.io.IOException("close failed")
                it.afterClose.getAndSet(null)?.invoke()
            }
        }
        @Implementation override fun bulkTransfer(endpoint: UsbEndpoint, bytes: ByteArray, length: Int, timeout: Int): Int {
            val io = startupIo ?: return 0
            if (endpoint.direction == UsbConstants.USB_DIR_OUT) {
                io.serialTx.write(bytes, 0, length)
                val command = String(bytes, 0, length, Charsets.US_ASCII)
                if (command.startsWith(io.phase)) io.block()
                if (io.answerBaudProbes && command == "VERSIONA\r\n" && ++versionQueries >= 2) {
                    // This test receiver starts at the initial rate on each handle;
                    // only the first target-rate query is unanswered.
                    val reply = versionReply()
                    io.onProbeReply?.invoke(reply)
                    reply.asList().chunked(64).forEach { io.incoming.add(it.toByteArray()) }
                }
                return length
            }
            io.beforeRead?.invoke()
            if (io.disconnected) {
                io.readFailures.incrementAndGet()
                throw java.io.IOException("Receiver disconnected for test")
            }
            val ready = io.streamReady?.invoke() == true
            if (ready && sawStreamBoundary && io.incoming.isEmpty()) {
                io.pendingStreamProof.getAndSet(null)?.let { frame ->
                    io.onStreamProof?.invoke(frame)
                    frame.asList().chunked(64).forEach { io.incoming.add(it.toByteArray()) }
                }
            }
            sawStreamBoundary = ready
            io.incoming.poll()?.let { chunk ->
                require(chunk.size <= length)
                chunk.copyInto(bytes)
                return chunk.size
            }
            if (io.phase == "rx-drain" && io.entered.count != 0L) {
                io.block()
                byteArrayOf(9, 8, 7, 6).copyInto(bytes)
                return 4
            }
            if (Thread.currentThread().name == "rtkcollector-startup") {
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(100))
            } else Thread.sleep(5)
            return 0
        }

        private fun versionReply(): ByteArray =
            "#VERSIONA,79,GPS,FINE,2326,378237000,15434,0,18,889;\"UM980\",\"R4.10\"*386b1705\r\n".encodeToByteArray()
    }

    @Implements(DocumentsContract::class)
    class StartupDocumentsShadow {
        companion object {
            @JvmStatic @Implementation fun createDocument(resolver: android.content.ContentResolver,
                parent: Uri, mimeType: String, name: String): Uri {
                val uri = DocumentsContract.buildDocumentUriUsingTree(parent, name)
                val io = requireNotNull(startupIo)
                if (name == "receiver-rx.raw") shadowOf(resolver).registerInputStreamSupplier(uri) {
                    java.io.ByteArrayInputStream(requireNotNull(io.streams[name]).toByteArray())
                }
                if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) io.sessionUri = uri.toString()
                else shadowOf(resolver).registerOutputStreamSupplier(uri) {
                    io.openedDocuments.add(name)
                    if (name == "receiver-rx.raw" && io.phase == "storage-open") io.block()
                    if (name == io.blockOpenArtifact) io.block()
                    if (io.blockReconnectedTxOpen && name.startsWith("tx-to-receiver-generation-")) io.block()
                    if (name == io.failOpenArtifact) throw java.nio.channels.ClosedChannelException()
                    object : java.io.ByteArrayOutputStream() {
                        @Synchronized override fun write(bytes: ByteArray, offset: Int, length: Int) {
                            if (io.blockRawWrite && name == "receiver-rx.raw") {
                                io.rawWriteEntered.countDown()
                                check(io.rawWriteRelease.await(12, TimeUnit.SECONDS)) { "fixture raw write timed out" }
                            }
                            if (name == io.failWriteArtifact) throw java.nio.channels.ClosedChannelException()
                            super.write(bytes, offset, length)
                        }

                        override fun close() {
                            if (name == io.blockCloseArtifact) io.block()
                            if (io.failRawClose && name == "receiver-rx.raw") throw java.nio.channels.ClosedChannelException()
                            super.close()
                            io.closedDocuments.add(name)
                        }
                    }.also { io.streams[name] = it }
                }
                return uri
            }
        }
    }

    @Implements(android.location.LocationManager::class)
    class StartupMockLocationShadow : org.robolectric.shadows.ShadowLocationManager() {
        @Implementation fun addTestProvider(provider: String, requiresNetwork: Boolean, requiresSatellite: Boolean,
            requiresCell: Boolean, monetaryCost: Boolean, altitude: Boolean, speed: Boolean, bearing: Boolean,
            power: Int, accuracy: Int) { startupIo?.block() }
        @Implementation fun setTestProviderEnabled(provider: String, enabled: Boolean) {
            startupIo?.let { if (enabled && it.canceled) it.lateMockEnables.incrementAndGet() }
        }
        @Implementation fun removeTestProvider(provider: String) { startupIo?.mockRemoved?.countDown() }
    }

    companion object {
        @JvmField var startupIo: StartupIo? = null

        internal fun setMockAppOp(context: Context, allowed: Boolean) {
            val app = context.applicationContext
            val ops = requireNotNull(app.getSystemService(android.app.AppOpsManager::class.java))
            val mode = if (allowed) android.app.AppOpsManager.MODE_ALLOWED else android.app.AppOpsManager.MODE_IGNORED
            shadowOf(ops).setMode(android.app.AppOpsManager.OPSTR_MOCK_LOCATION, android.os.Process.myUid(), app.packageName, mode)
            assertEquals(mode, ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_MOCK_LOCATION, android.os.Process.myUid(), app.packageName))
        }
    }

    @Test fun `Stop retains partial startup writers until its producer exits without interruption`() {
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        fun field(name: String) = RecordingForegroundService::class.java.getDeclaredField(name).apply { isAccessible = true }
        val startup = RecordingStartupOwner()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val directory = java.nio.file.Files.createTempDirectory("startup-stop")
        try {
            field("startupOwner").set(service, startup)
            (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
            assertTrue(startup.start("partial", { lease ->
                val writers = PathRecordingSessionWriters.open(directory)
                if (!startup.publish(lease) {
                    field("writers").set(service, writers)
                    org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry.activate(directory.toString())
                    field("activeSessionLocation").set(service, directory.toString())
                }) { writers.closeAll(); return@start }
                writers.appendReceiverRx(byteArrayOf(1, 2, 3))
                entered.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                assertFalse(Thread.currentThread().isInterrupted)
                writers.appendReceiverRx(byteArrayOf(4, 5, 6))
            }, { _, error -> failed.set(error) }))
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            service.onStartCommand(confirmedStopForTest(service), 0, 1)
            service.onStartCommand(Intent(service, RecordingForegroundService::class.java)
                .setAction(RecordingForegroundService.ACTION_QUERY), 0, 2)
            assertNotNull(field("writers").get(service))
            assertFalse(startup.awaitStopped(0))
            release.countDown()
            assertTrue(startup.awaitStopped(5_000))
            val until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            val stopping = field("stopping").get(service) as java.util.concurrent.atomic.AtomicBoolean
            while (stopping.get() && System.nanoTime() < until) Thread.sleep(10)
            assertFalse("Stop must finalize after startup exits", stopping.get())
            assertNull(failed.get())
            assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), java.nio.file.Files.readAllBytes(directory.resolve("receiver-rx.raw")))
            assertFalse(org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry.isActive(directory.toString()))
        } finally {
            release.countDown(); startup.cancel(); startup.awaitStopped(5_000)
            controller.destroy()
        }
    }

    @Test fun `Start returns foreground while queued initialization remains owned and Stop fences it`() {
        val snapshot = RecordingSetupBridgeTest.snapshot().copy(sessionId = java.util.UUID.randomUUID().toString())
        val token = RecordingSetupBridge.stageStart(snapshot)
        val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = controller.get()
        lateinit var queued: Runnable
        val startup = RecordingStartupOwner(launch = { queued = it })
        fun field(name: String) = RecordingForegroundService::class.java.getDeclaredField(name).apply { isAccessible = true }
        try {
            field("startupOwner").set(service, startup)
            service.onStartCommand(Intent(service, RecordingForegroundService::class.java)
                .setAction(RecordingForegroundService.ACTION_START)
                .putExtra(RecordingForegroundService.EXTRA_SETUP_TOKEN, token)
                .putExtra(RecordingForegroundService.EXTRA_USB_DEVICE,
                    org.robolectric.shadow.api.Shadow.newInstanceOf(android.hardware.usb.UsbDevice::class.java)), 0, 1)
            assertTrue(startup.isBusy)
            assertNotNull(shadowOf(service).lastForegroundNotification)
            assertNull(field("writers").get(service))
            assertNull(field("captureThread").get(service))
            service.onStartCommand(Intent(service, RecordingForegroundService::class.java)
                .setAction(RecordingForegroundService.ACTION_QUERY), 0, 2)
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            assertTrue(startup.isBusy)
            assertFalse((field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).get())
            queued.run()
            assertTrue(startup.awaitStopped(0))
            assertNull(field("writers").get(service))
            assertNull(field("captureThread").get(service))
        } finally {
            startup.cancel()
            if (startup.isBusy) queued.run()
            controller.destroy()
            RecordingSetupBridge.stop(snapshot.sessionId)
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `acknowledged receiver alarm survives repeated silent UM980 reinitialization`() {
        val io = StartupIo("silent-um980")
        startupIo = io
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        val base = RecordingSetupBridgeTest.snapshot(ntripEnabled = false)
        val snapshot = base.copy(sessionId = java.util.UUID.randomUUID().toString(),
            commandProfileName = "UM980 multi-Hz binary RTK+PPP reliability fix",
            config = base.config.copy(profileBaud = 230400, serialBaud = 230400,
                initCommands = listOf("UNLOG COM1", "VERSIONA COM1"),
                baudSwitchCommands = emptyList(), modeCommands = emptyList(), shutdownCommands = emptyList()))
        val initTx = "UNLOG COM1\r\nVERSIONA COM1\r\n".encodeToByteArray()
        val version = ("#VERSIONA,79,GPS,FINE,2326,378237000,15434,0,18,889;\"UM982\",\"R4.10Build15434\"," +
            "\"HRPT00-S10C-P\",\"2310415000012-LR23A2225208904\",\"ff2740966a10124c\",\"2024/08/08\"*769fd54f\r\n").encodeToByteArray()
        val gga = "\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n".encodeToByteArray()
        val received = java.io.ByteArrayOutputStream()
        val main = shadowOf(Looper.getMainLooper())
        val manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        fun state() = field("state").get(service) as RecordingServiceState
        fun alarms() = (field("alarmController").get(service) as RecordingAlarmController).snapshot()
        fun connection() = alarms().activeEpisodes.singleOrNull { it.id.cause == RecordingAlarmEvidence.CONNECTION }
        fun hasConnectionSound() = alarms().cues.any {
            it.id.episode.cause == RecordingAlarmEvidence.CONNECTION && it.material is AlarmCueMaterial.Pattern
        }
        fun notification() = manager.activeNotifications.singleOrNull {
            it.id == AlarmNotificationPublisher.notificationId(AlarmCategory.CONNECTION_LOST)
        }?.notification
        fun await(label: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!condition() && System.nanoTime() < deadline) {
                main.idleFor(java.time.Duration.ofMillis(20))
                Thread.sleep(10)
            }
            if (!condition()) {
                val usbThreads = Thread.getAllStackTraces().entries
                    .filter { it.key.name in setOf("rtkcollector-capture", "rtkcollector-usb-reconnect") }
                    .joinToString("\n") { (worker, stack) ->
                        "${worker.name}: ${worker.state}\n${stack.take(18).joinToString("\n")}"
                    }
                org.junit.Assert.fail("$label: opens=${io.successfulOpens.get()} closes=${io.closes.get()} " +
                    "wireBytes=${io.serialTx.size()} savedTX=${state().txToReceiverBytes}, " +
                    "state=${state().lastError}, ${alarms()}\n$usbThreads")
            }
        }
        fun advance(ms: Long) = main.idleFor(java.time.Duration.ofMillis(ms))
        fun inject(bytes: ByteArray) {
            received.write(bytes)
            bytes.asList().chunked(64).forEach { io.incoming.add(it.toByteArray()) }
            await("receiver data not published") { state().receiverRxBytes == received.size().toLong() }
        }
        try {
            received.write(armStreamProof(service, io))
            startWithUsb(service, snapshot)
            await("startup commands not written") { state().txToReceiverBytes == initTx.size.toLong() }
            await("active profile name lost on Start") {
                state().receiverLabel == snapshot.commandProfileName && state().settingsCommandProfileLabel == snapshot.commandProfileName
            }
            inject(version)
            advance(10_001)
            await("first connection alarm not delivered") { connection() != null && hasConnectionSound() && notification() != null }
            val first = requireNotNull(connection()).id
            val pending = requireNotNull(notification()).actions.single().actionIntent
            service.onStartCommand(shadowOf(pending).savedIntent, 0, 2)
            await("acknowledgment did not silence episode") {
                connection()?.acknowledged == true && alarms().cues.none { it.id.episode == first } && notification() == null
            }
            repeat(2) { retry ->
                await("reinit did not replay both commands") { state().txToReceiverBytes == initTx.size.toLong() * (retry + 2) }
                await("completed reinit still owns USB recovery") { field("usbReconnectThread").get(service) == null }
                await("replacement is waiting for stream proof") { io.streamReady?.invoke() == true }
                inject(version)
                advance(10_001)
            }
            await("next reconnect did not complete") { state().txToReceiverBytes == initTx.size.toLong() * 4 }
            assertEquals(first, connection()?.id)
            assertTrue(alarms().cues.none { it.id.episode == first })
            assertNull(notification())

            await("last replacement ready for proof") { io.streamReady?.invoke() == true }
            advance(100)
            inject(gga)
            await("fresh navigation did not clear the warning") { connection() == null && notification() == null }
            advance(10_001)
            await("new RX loss did not rearm") { connection()?.id?.let { it != first } == true && hasConnectionSound() }
            val raw = java.io.File(requireNotNull(state().sessionPath), "receiver-rx.raw")
            service.onStartCommand(RecordingForegroundService.fixedBaseStopIntent(service, snapshot.sessionId), 0, 3)
            awaitStop(service)
            assertArrayEquals(received.toByteArray(), raw.readBytes())
        } finally {
            owner.destroy(); awaitStop(service)
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test fun `queued RX recovered health event cannot undo a later detach`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        fun field(name: String) = RecordingForegroundService::class.java.getDeclaredField(name).apply { isAccessible = true }
        try {
            val monitor = field("recordingHealthMonitor").get(service) as org.rtkcollector.core.capture.RecordingHealthMonitor
            monitor.reset(0)
            monitor.recordReceiverRead(0, 60_000)
            val recovered = monitor.recordReceiverRead(10, 60_001)
            assertTrue(recovered.contains(org.rtkcollector.core.capture.RecordingHealthEvent.ReceiverRxRecovered))
            val lost = field("alarmReceiverLost").get(service) as java.util.concurrent.atomic.AtomicBoolean
            lost.set(true)
            (field("usbRecoveryNeeded").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
            val before = field("state").get(service)
            RecordingForegroundService::class.java.getDeclaredMethod("handleRecordingHealthEvents", List::class.java)
                .apply { isAccessible = true }.invoke(service, recovered)
            assertTrue(lost.get())
            assertSame(before, field("state").get(service))
        } finally { owner.destroy() }
    }
    @Test fun `accepted permission reply changes consent only and never repaints recovered service state`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        fun field(name: String) = RecordingForegroundService::class.java.getDeclaredField(name).apply { isAccessible = true }
        val active = field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean
        try {
            val device = org.robolectric.shadow.api.Shadow.newInstanceOf(android.hardware.usb.UsbDevice::class.java)
            val consent = field("usbConsent").get(service) as UsbRecoveryConsent
            active.set(true)
            consent.begin(7); consent.observe(device.deviceId)
            val ticket = requireNotNull(consent.request())
            val before = field("state").get(service)
            val receiver = field("usbPermissionReceiver").get(service) as android.content.BroadcastReceiver
            receiver.onReceive(service, usbConsentIntent(service, ticket)
                .putExtra(android.hardware.usb.UsbManager.EXTRA_DEVICE, device)
                .putExtra(android.hardware.usb.UsbManager.EXTRA_PERMISSION_GRANTED, false))
            assertTrue(consent.denied)
            assertSame(before, field("state").get(service))
            consent.accessAvailable()
            receiver.onReceive(service, usbConsentIntent(service, ticket)
                .putExtra(android.hardware.usb.UsbManager.EXTRA_DEVICE, device))
            assertSame(before, field("state").get(service))
            assertFalse(consent.denied)
        } finally { active.set(false); owner.destroy() }
    }

    @Test fun `background recording journals restricted battery policy with audible alarms off`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        val running = field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean
        val power = requireNotNull(service.getSystemService(android.os.PowerManager::class.java))
        val settings = org.rtkcollector.app.diagnostics.DiagnosticsSettings(service)
        val journal = org.rtkcollector.app.diagnostics.DiagnosticsStore(service.filesDir)
        val code = org.rtkcollector.app.diagnostics.DiagnosticCode.BATTERY_OPTIMISATION_ACTIVE.wireCode
        val evidence = org.rtkcollector.app.permissions.batteryRestrictionEvidence
        val previousLevel = settings.level
        val previouslyExempt = power.isIgnoringBatteryOptimizations(service.packageName)
        fun reportCount() = journal.runtimeFiles().sumOf { file ->
            file.readLines().count { line ->
                runCatching { org.json.JSONObject(line).optString("type") == code }.getOrDefault(false)
            }
        }
        try {
            // The UI and every service instance share the restriction incident within this process.
            shadowOf(power).setIgnoringBatteryOptimizations(service.packageName, true)
            val exemption = org.rtkcollector.app.permissions.batteryOptimisationExemption(service)
            assertEquals(true, exemption)
            evidence.observe(exemption) { error("Battery exemption must not report a restriction") }
            val baseline = reportCount()
            shadowOf(power).setIgnoringBatteryOptimizations(service.packageName, false)
            assertEquals(false, org.rtkcollector.app.permissions.batteryOptimisationExemption(service))
            settings.level = org.rtkcollector.app.diagnostics.DiagnosticLevel.VERBOSE
            awaitUsbCondition("service did not observe Verbose logging") {
                field("observedDiagnosticLevel").get(service) == org.rtkcollector.app.diagnostics.DiagnosticLevel.VERBOSE
            }
            running.set(true)
            field("alarmGeneration").setLong(service, 23)
            val sample = RecordingForegroundService::class.java.getDeclaredMethod(
                "sampleAlarmEnvironment", Long::class.javaPrimitiveType!!,
            ).apply { isAccessible = true }
            awaitUsbCondition("battery policy was not logged without the Activity or alarm audio") {
                // Exercise the real five-second cadence; a busy zero-backlog probe can drop one sample.
                sample.invoke(service, android.os.SystemClock.elapsedRealtime())
                reportCount() > baseline
            }
            assertEquals(baseline + 1, reportCount())
        } finally {
            running.set(false)
            evidence.observe(true) { error("Battery exemption must not report a restriction") }
            shadowOf(power).setIgnoringBatteryOptimizations(service.packageName, previouslyExempt)
            settings.level = previousLevel
            owner.destroy()
        }
    }

    @Test fun `revoked USB access after a completed prompt gives reconnect guidance without reprompting`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        val running = field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean
        try {
            val device = org.robolectric.shadow.api.Shadow.newInstanceOf(UsbDevice::class.java)
            val consent = field("usbConsent").get(service) as UsbRecoveryConsent
            running.set(true)
            consent.begin(7)
            consent.observe(device.deviceId)
            val ticket = requireNotNull(consent.request())
            assertTrue(consent.complete(ticket, granted = true))
            consent.accessAvailable()
            val request = RecordingForegroundService::class.java
                .getDeclaredMethod("requestRecoveryPermission", UsbDevice::class.java).apply { isAccessible = true }
            request.invoke(service, device)
            shadowOf(Looper.getMainLooper()).idle()
            val state = field("state").get(service) as RecordingServiceState
            assertTrue("revoked access must explain what the operator can do",
                state.lastError.orEmpty().contains("reconnect", ignoreCase = true))
            assertEquals(RecordingErrorCategory.USB, state.errorCategory)
            assertNull(field("usbPermissionIntent").get(service))
            assertNull(consent.request())
        } finally {
            running.set(false)
            owner.destroy()
        }
    }

    @Test fun `queued consent request is fenced by Stop or next session before main dispatch`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        fun field(name: String) = RecordingForegroundService::class.java.getDeclaredField(name).apply { isAccessible = true }
        val active = field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean
        try {
            val device = org.robolectric.shadow.api.Shadow.newInstanceOf(android.hardware.usb.UsbDevice::class.java)
            val consent = field("usbConsent").get(service) as UsbRecoveryConsent
            active.set(true); consent.begin(7); consent.observe(device.deviceId)
            val request = RecordingForegroundService::class.java.getDeclaredMethod("requestRecoveryPermission", android.hardware.usb.UsbDevice::class.java)
                .apply { isAccessible = true }
            request.invoke(service, device)
            active.set(false); consent.stop()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(field("usbPermissionIntent").get(service))
            active.set(true); consent.begin(8); consent.observe(device.deviceId)
            request.invoke(service, device)
            consent.begin(9); consent.observe(device.deviceId)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(field("usbPermissionIntent").get(service))
        } finally { active.set(false); owner.destroy() }
    }
    @Test fun `USB recovery permission intent keeps ticket identity and uses Android device extra`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val ticket = UsbConsentTicket(7, 20, 1)
        val intent = usbConsentIntent(context, ticket)
        assertEquals(context.packageName, intent.`package`)
        assertEquals(ticket, usbConsentTicket(intent))
        assertFalse(intent.filterEquals(usbConsentIntent(context, ticket.copy(nonce = 2))))
        assertTrue(usbConsentFilter().matchData(intent.type, intent.scheme, intent.data) >= 0)
        assertTrue(usbConsentPendingIntent(context, ticket) != usbConsentPendingIntent(context, ticket.copy(nonce = 2)))
        val device = org.robolectric.shadow.api.Shadow.newInstanceOf(android.hardware.usb.UsbDevice::class.java)
        assertSame(device, Intent().putExtra(android.hardware.usb.UsbManager.EXTRA_DEVICE, device).platformUsbDevice())
        assertNull(Intent().putExtra("usbDevice", device).platformUsbDevice())
    }
    @Test fun `deliberate Stop fences an already queued delivery failure`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        try {
            RecordingForegroundService::class.java.getDeclaredField("alarmGeneration")
                .apply { isAccessible = true }.setLong(service, 77)
            val old = AlarmDesiredState(77, 2, emptyList(), null, false)
            RecordingForegroundService::class.java.getDeclaredField("alarmLastDesired")
                .apply { isAccessible = true }.set(service, old)
            service.alarmDeliveryFailed("audio", old)
            service.onStartCommand(confirmedStopForTest(service), 0, 1)
            shadowOf(Looper.getMainLooper()).idle()
            val presentation = field("alarmPresentation").get(service) as org.rtkcollector.app.alarms.AlarmPresentationStore
            assertNull(presentation.snapshot().delivery)
        } finally { owner.destroy() }
    }
    @Test fun `posted delivery failures cannot repaint a recovered revision`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        try {
            RecordingForegroundService::class.java.getDeclaredField("alarmGeneration")
                .apply { isAccessible = true }.setLong(service, 77)
            val recovered = AlarmDesiredState(77, 2, emptyList(), null, false)
            RecordingForegroundService::class.java.getDeclaredField("alarmLastDesired")
                .apply { isAccessible = true }.set(service, recovered)
            val presentation = field("alarmPresentation").get(service) as org.rtkcollector.app.alarms.AlarmPresentationStore
            presentation.publish(AlarmBroadcastSnapshot(generation = 77))
            service.alarmDeliveryFailed("notification", recovered.copy(revision = 1))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(presentation.snapshot().delivery)
            service.alarmDeliveryFailed("notification", recovered)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Alarm notification delivery unavailable.", presentation.snapshot().delivery)
        } finally { owner.destroy() }
    }

    class AlarmBarrierApplication : android.app.Application() {
        val afterSettingsRead = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>()

        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
            val backing = super.getSharedPreferences(name, mode)
            if (name != "rtkcollector-alarms") return backing
            return object : android.content.SharedPreferences by backing {
                override fun getString(key: String, defValue: String?): String? = backing.getString(key, defValue).also {
                    if (key == "snapshot" && Thread.currentThread().name == "rtkcollector-alarm-settings")
                        afterSettingsRead.getAndSet(null)?.invoke()
                }
            }
        }
    }

    @Implements(NotificationManager::class)
    class AlarmNotificationBarrierShadow : org.robolectric.shadows.ShadowNotificationManager() {
        @Implementation
        override fun getActiveNotifications(): Array<android.service.notification.StatusBarNotification> =
            super.getActiveNotifications().also { afterLookup.getAndSet(null)?.invoke() }

        companion object {
            val afterLookup = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>()
        }
    }

    private class AlarmBarrier {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        @Volatile var thread: String? = null
        fun block() {
            thread = Thread.currentThread().name
            entered.countDown()
            check(release.await(30, TimeUnit.SECONDS)) { "alarm fixture was not released" }
        }
    }

    private fun alarmFenceSetup(): RunningSetupSnapshot = RecordingSetupBridgeTest.snapshot(ntripEnabled = false).let {
        it.copy(sessionId = java.util.UUID.randomUUID().toString(),
            config = it.config.copy(initCommands = emptyList(), baudSwitchCommands = emptyList(),
                modeCommands = emptyList(), shutdownCommands = emptyList()))
    }

    private fun awaitAlarmFence(label: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue(label, condition())
    }

    private fun blockAudioAcquisition(service: RecordingForegroundService, block: AlarmBarrier,
        constructionMonitor: Any = Any(),
        revokePreviewAdmission: () -> Unit = { AlarmAudioPlayer.revokePreviewsForStop() }): AlarmEffectsRuntime {
        val publisher = lazy { AlarmNotificationPublisher(service) }
        return AlarmEffectsRuntime(
            notificationFactory = { publisher.value },
            audioFactory = { synchronized(constructionMonitor) { block.block(); AlarmEffect { _, _ -> } } },
            retireNotifications = { publisher.value.cancelRetiredThrough(it) },
            acknowledgeNotification = { publisher.value.cancelAcknowledged(it) },
            revokePreviewAdmission = revokePreviewAdmission,
        ).also {
            ReflectionHelpers.getField<AlarmEffectsRuntime?>(service, "alarmEffects")?.detach(service)
            it.attach(service)
            ReflectionHelpers.setField(service, "alarmEffects", it)
        }
    }

    @Test
    @Config(application = AlarmBarrierApplication::class,
        shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `blocked audio construction leaves queued Preview and confirmed Stop available`() {
        val block = AlarmBarrier()
        val io = StartupIo("alarm-construction")
        startupIo = io
        val snapshot = alarmFenceSetup()
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        val constructionMonitor = Any()
        val previewLookup = CountDownLatch(1)
        val previewAcquired = CountDownLatch(1)
        val submitted = java.util.concurrent.LinkedBlockingQueue<AlarmPreviewOwner.Request>()
        val handoff: (AlarmPreviewOwner.Request, Boolean) -> Boolean = { item, _ -> submitted.add(item) }
        val previews = AlarmPreviewOwner(nanos = { 0L }, readBluetoothPreference = { false }) {
            previewLookup.countDown()
            synchronized(constructionMonitor) {
                previewAcquired.countDown()
                handoff
            }
        }
        val effects = blockAudioAcquisition(service, block, constructionMonitor, previews::revokeForStop)
        val oldScreen = previews.open(service.application)
        val currentScreen = previews.open(service.application)
        val bytes = byteArrayOf(0x55, 0x7f, 0, 0x31)
        val manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        fun state() = field("state").get(service) as RecordingServiceState
        try {
            assertNotNull("policy must exist even if audio construction would fail", field("alarmController").get(service))
            val policy = field("alarmController").get(service) as RecordingAlarmController
            val proof = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            awaitAlarmFence("Start waited for alarm audio") {
                state().lifecycle == RecordingLifecycleState.RECORDING && policy.snapshot().settingsRevision > 0
            }
            assertEquals(1L, block.entered.count)
            val generation = policy.snapshot().generation
            val now = android.os.SystemClock.elapsedRealtime()
            assertTrue(policy.postTransfers(generation, TransferDirection.UPLOAD, listOf(
                TransferEvidence(1, 1, now, TransferEvidenceKind.ENABLE),
                TransferEvidence(1, 1, now, TransferEvidenceKind.REJECTION, TransferReason.AUTHENTICATION))))
            awaitAlarmFence("audio platform lookup did not enter its lane") { block.entered.count == 0L }
            assertEquals("rtkcollector-alarm-audio", block.thread)
            io.incoming.add(bytes)
            awaitAlarmFence("Raw append waited for the player") { state().receiverRxBytes == (proof.size + bytes.size).toLong() }
            val raw = java.io.File(requireNotNull(state().sessionPath), "receiver-rx.raw")
            val category = AlarmCategory.UPLOAD_START_FAILED
            awaitAlarmFence("directional policy or notification waited for audio") {
                policy.snapshot().cues.any { it.id.episode.cause.category == category } &&
                    manager.activeNotifications.any { it.id == AlarmNotificationPublisher.notificationId(category) }
            }
            // Same scoped admission as Main; the injected player lookup shares the blocked audio monitor.
            val acquiring = requireNotNull(oldScreen.submit(category, AlarmCueMaterial.Phrase("Old screen", null, 1f)))
            assertTrue("Preview did not queue its lookup", previewLookup.await(5, TimeUnit.SECONDS))
            currentScreen.submit(category, AlarmCueMaterial.Phrase("Replaced request", null, 1f))
            val pending = requireNotNull(currentScreen.submit(category, AlarmCueMaterial.Phrase("Before Stop", null, 1f)))
            oldScreen.close()
            assertTrue("Older screen disposal cleared the pending request", pending.isCurrent())
            assertEquals(1L, previewAcquired.count)
            service.onStartCommand(Intent(RecordingForegroundService.ACTION_STOP), 0, 2)
            assertTrue("Unconfirmed Stop revoked Preview", pending.mayAdmit())
            service.onStartCommand(confirmedStopForTest(service), 0, 3)
            awaitStop(service)
            assertFalse(policy.acceptsGeneration(generation))
            assertEquals(1L, block.release.count)
            assertEquals("Preview lookup returned before construction was released", 1L, previewAcquired.count)
            assertFalse(acquiring.mayAdmit())
            assertFalse("Confirmed Stop left a queued Preview eligible", pending.mayAdmit())
            assertArrayEquals(proof + bytes, raw.readBytes())
            awaitAlarmFence("Stop did not retire the upload notification") {
                manager.activeNotifications.none { it.tag?.startsWith("alarm-$generation-") == true }
            }
            val afterStop = currentScreen.submit(category, AlarmCueMaterial.Phrase("After Stop", null, 1f))
            block.release.countDown()
            val admitted = requireNotNull(submitted.poll(5, TimeUnit.SECONDS))
            assertSame(afterStop, admitted)
            assertTrue(admitted.isCurrent())
            currentScreen.close()
            assertFalse(admitted.isCurrent())
            assertTrue(submitted.isEmpty())
        } finally {
            block.release.countDown()
            oldScreen.close()
            currentScreen.close()
            previews.close()
            owner.destroy(); awaitStop(service)
            effects.close()
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class, AlarmNotificationBarrierShadow::class])
    fun `stale notification Ack lookup survives service recreation without canceling successor`() {
        val retired = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val oldService = retired.get()
        val manager = oldService.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val block = AlarmBarrier()
        val category = AlarmCategory.CONNECTION_LOST
        val old = AlarmEpisode(AlarmEpisodeId(1, RecordingAlarmEvidence.CONNECTION, 1), "old", true)
        val notificationId = AlarmNotificationPublisher.notificationId(category)
        AlarmNotificationPublisher(oldService).apply(AlarmDesiredState(1, 1, listOf(old), null, true)) { true }
        val oldNotification = manager.activeNotifications.single { it.id == notificationId }
        val oldAction = oldNotification.notification.actions.single().actionIntent
        // Exercise the real exact-token lookup for a notification posted before episode tags.
        manager.cancel(oldNotification.tag, notificationId)
        manager.notify("alarm-1", notificationId, oldNotification.notification)
        val ack = shadowOf(oldAction).savedIntent
        AlarmNotificationBarrierShadow.afterLookup.set {
            check(Thread.currentThread().name == "rtkcollector-alarm-notification") { "stale Ack blocked service control" }
            block.block()
        }
        val io = StartupIo("alarm-ack")
        startupIo = io
        val snapshot = alarmFenceSetup()
        val next = Robolectric.buildService(RecordingForegroundService::class.java)
        var destroyedOld = false
        var createdNext = false
        try {
            oldService.onStartCommand(ack, 0, 1)
            assertTrue("exact-token lookup did not reach the notification lane", block.entered.await(5, TimeUnit.SECONDS))
            retired.destroy()
            destroyedOld = true
            val service = next.create().get()
            createdNext = true
            startWithUsb(service, snapshot)
            val policy = field("alarmController").get(service) as RecordingAlarmController
            awaitAlarmFence("Begin blocked behind stale Ack") { policy.snapshot().generation > old.id.generation }
            val generation = policy.snapshot().generation
            assertTrue(policy.post(AlarmCommand.CauseRaised(generation, RecordingAlarmEvidence.CONNECTION, "successor",
                android.os.SystemClock.elapsedRealtime())))
            awaitAlarmFence("policy blocked behind stale Ack") { policy.snapshot().activeEpisodes.isNotEmpty() }
            assertEquals(1L, block.release.count)
            block.release.countDown()
            awaitAlarmFence("successor was lost by cleanup") {
                val alarms = manager.activeNotifications.filter { it.id == notificationId }
                alarms.singleOrNull()?.tag?.startsWith("alarm-$generation-") == true
            }
            assertFalse(policy.snapshot().activeEpisodes.single().acknowledged)
            service.onStartCommand(confirmedStopForTest(service), 0, 2)
            awaitStop(service)
        } finally {
            block.release.countDown()
            AlarmNotificationBarrierShadow.afterLookup.set(null)
            if (!destroyedOld) retired.destroy()
            if (createdNext) { next.destroy(); awaitStop(next.get()) }
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test
    @Config(application = AlarmBarrierApplication::class,
        shadows = [StartupUsbManagerShadow::class, StartupUsbConnectionShadow::class])
    fun `accepted alarm edits fence claims before read and late reads cannot reopen Stop`() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as AlarmBarrierApplication
        val original = AlarmSettingsSnapshot.defaults()
        val category = AlarmCategory.CONNECTION_LOST
        val muted = original.copy(categories = original.categories +
            (category to original.categories.getValue(category).copy(acoustic = false, speech = false)))
        val store = AlarmSettingsStore(app)
        store.write(original)
        val audio = AlarmBarrier()
        val stale = AlarmBarrier()
        val latest = AlarmBarrier()
        val stopRead = AlarmBarrier()
        val io = StartupIo("alarm-settings")
        startupIo = io
        val snapshot = alarmFenceSetup()
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        val effects = blockAudioAcquisition(service, audio)
        val policy = field("alarmController").get(service) as RecordingAlarmController
        val pending = field("alarmSettingsPending").get(service) as java.util.concurrent.atomic.AtomicBoolean
        try {
            val proof = armStreamProof(service, io)
            startWithUsb(service, snapshot)
            awaitAlarmFence("stream not verified") {
                (field("state").get(service) as RecordingServiceState).lifecycle == RecordingLifecycleState.RECORDING
            }
            awaitAlarmFence("initial settings never applied") { policy.snapshot().settingsRevision > 0 }
            val generation = policy.snapshot().generation
            assertTrue(policy.post(AlarmCommand.CauseRaised(generation, RecordingAlarmEvidence.CONNECTION, "lost",
                android.os.SystemClock.elapsedRealtime())))
            awaitAlarmFence("opening cue was not admitted") {
                audio.entered.count == 0L && policy.snapshot().cues.firstOrNull()?.let(service::ownsAlarmCue) == true
            }
            val before = policy.snapshot()
            val cue = before.cues.first()
            val ticket = AlarmCueAttempt(cue.id, cue.dueAt, 1)
            field("alarmPlaybackForeground").setBoolean(service, true)
            assertTrue(service.beginAlarmCue(ticket))

            app.afterSettingsRead.set { stale.block() }
            store.write(muted)
            assertTrue("edit did not trigger a validated read", stale.entered.await(5, TimeUnit.SECONDS))
            assertFalse(service.ownsAlarmCue(cue))
            assertFalse(service.ownsAlarmAttempt(ticket))
            assertFalse(service.beginAlarmCue(ticket.copy(attempt = 2)))
            stale.release.countDown()

            // Hold main dispatch while the older read completes, then supersede its result.
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (pending.get() && System.nanoTime() < until) Thread.sleep(5)
            assertFalse("older read did not publish its result", pending.get())
            app.afterSettingsRead.set { latest.block() }
            store.write(muted.copy(positionLossDelayMillis = 6_000))
            assertTrue(latest.entered.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(before.settingsRevision, policy.snapshot().settingsRevision)
            assertFalse(service.ownsAlarmCue(cue))
            latest.release.countDown()
            awaitAlarmFence("matching settings did not replace the old revision") {
                val desired = policy.snapshot()
                desired.settingsRevision > before.settingsRevision && service.ownsAlarmState(desired)
            }
            assertEquals(before.activeEpisodes.single().id, policy.snapshot().activeEpisodes.single().id)
            assertTrue(policy.snapshot().cues.isEmpty())

            app.afterSettingsRead.set { stopRead.block() }
            store.write(original)
            assertTrue(stopRead.entered.await(5, TimeUnit.SECONDS))
            val bytes = byteArrayOf(0x55, 0x7f, 0, 0x31)
            io.incoming.add(bytes)
            fun state() = field("state").get(service) as RecordingServiceState
            awaitAlarmFence("settings provider blocked raw capture") { state().receiverRxBytes == (proof.size + bytes.size).toLong() }
            val raw = java.io.File(requireNotNull(state().sessionPath), "receiver-rx.raw")
            service.onStartCommand(confirmedStopForTest(service), 0, 2)
            awaitStop(service)
            assertEquals(1L, stopRead.release.count)
            assertArrayEquals(proof + bytes, raw.readBytes())
            stopRead.release.countDown()
            awaitAlarmFence("late read did not drain") { !pending.get() }
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(policy.acceptsGeneration(generation))
            assertFalse(service.ownsAlarmCue(cue))
        } finally {
            listOf(audio, stale, latest, stopRead).forEach { it.release.countDown() }
            app.afterSettingsRead.set(null)
            owner.destroy(); awaitStop(service)
            effects.close()
            RecordingSetupBridge.stop(snapshot.sessionId); startupIo = null
        }
    }

    @Test fun expiredReceiverRecoveryCannotBeClaimedBeforePolicyTick() {
        val service = Robolectric.buildService(RecordingForegroundService::class.java).get()
        val states = java.util.concurrent.LinkedBlockingQueue<AlarmDesiredState>()
        val effects = java.util.concurrent.LinkedBlockingQueue<Pair<Long, () -> Boolean>>()
        val visualStates = java.util.concurrent.LinkedBlockingQueue<Long>()
        val visualCalls = java.util.concurrent.atomic.AtomicInteger()
        val dispatcher = AlarmEffectDispatcher(AlarmEffect { state, _ ->
            visualCalls.incrementAndGet(); visualStates.offer(state.revision)
        }, AlarmEffect { state, current ->
            effects.offer(state.revision to current)
        })
        val publications = java.util.concurrent.atomic.AtomicInteger()
        val initial = android.os.SystemClock.elapsedRealtime()
        val controller = RecordingAlarmController({ initial }, {
            publications.incrementAndGet(); states.offer(it); dispatcher.offer(it)
        })
        val generation = 91L
        field("alarmGeneration").setLong(service, generation)
        field("alarmController").set(service, controller)
        (field("alarmSettingsFence").get(service) as AlarmSettingsFence).expect(generation, 1)
        fun next(label: String, predicate: (AlarmDesiredState) -> Boolean): AlarmDesiredState {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (true) {
                val remaining = deadline - System.nanoTime()
                assertTrue(label, remaining > 0)
                val state = states.poll(remaining, TimeUnit.NANOSECONDS) ?: throw AssertionError(label)
                if (predicate(state)) return state
            }
        }
        fun effectFor(revision: Long): () -> Boolean {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (true) {
                val remaining = deadline - System.nanoTime()
                assertTrue("effect publication timed out", remaining > 0)
                val effect = effects.poll(remaining, TimeUnit.NANOSECONDS) ?: throw AssertionError("effect publication timed out")
                if (effect.first == revision) return effect.second
            }
        }
        fun awaitVisual(revision: Long) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (true) {
                val remaining = deadline - System.nanoTime()
                assertTrue("visual publication timed out", remaining > 0)
                val seen = visualStates.poll(remaining, TimeUnit.NANOSECONDS) ?: throw AssertionError("visual publication timed out")
                if (seen == revision) return
            }
        }
        try {
            assertTrue(controller.post(AlarmCommand.Begin(generation, AlarmSettingsSnapshot.defaults(), initial,
                settingsRevision = 1, managedPlayback = true)))
            assertTrue(controller.post(AlarmCommand.CauseRaised(generation, RecordingAlarmEvidence.CONNECTION,
                "Receiver detached", initial, receiverFault = ReceiverFault.DISCONNECTED)))
            val lost = next("receiver loss") { it.activeEpisodes.any { episode ->
                episode.id.cause == RecordingAlarmEvidence.CONNECTION
            } }
            val episode = lost.activeEpisodes.single().id
            assertTrue(controller.post(AlarmCommand.Acknowledge(generation, setOf(episode), initial)))
            next("receiver acknowledgement") { it.activeEpisodes.any { row -> row.id == episode && row.acknowledged } }
            assertTrue(controller.post(AlarmCommand.CauseRecovered(generation, RecordingAlarmEvidence.CONNECTION,
                initial, positionExpected = true)))
            next("waiting recovery") { it.cues.any { cue -> cue.id.episode == episode && cue.id.receiverWaiting } }
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1))
            val fixAt = android.os.SystemClock.elapsedRealtime()
            assertTrue(controller.post(AlarmCommand.Position(generation,
                AlarmPositionEvidence("checked-receiver", 1, fixAt, true))))
            val ordinary = next("ordinary receiver recovery") { it.cues.any { cue ->
                cue.id.episode == episode && !cue.id.receiverWaiting && cue.id.phase == CuePhase.RECOVERY
            } }
            val cue = ordinary.cues.single { it.id.episode == episode }
            val queuedEffect = effectFor(ordinary.revision)
            awaitVisual(ordinary.revision)
            assertEquals(fixAt + 5_000L, ordinary.receiverCueValidity?.expiresAt)
            service.handleAlarmDesired(ordinary, fixAt)
            field("alarmPlaybackForeground").setBoolean(service, true)
            assertTrue(service.ownsAlarmCue(cue))
            val queuedPublications = publications.get()
            val queuedVisualCalls = visualCalls.get()
            repeat(10) { index ->
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
                val receipt = android.os.SystemClock.elapsedRealtime()
                assertTrue(controller.post(AlarmCommand.Position(generation,
                    AlarmPositionEvidence("checked-receiver", index + 2L, receipt, true))))
                awaitAlarmFence("queued freshness not updated") {
                    controller.snapshot().receiverCueValidity?.expiresAt == receipt + 5_000L
                }
                assertEquals(ordinary.revision, controller.snapshot().revision)
                assertTrue(controller.isCurrent(ordinary))
                assertTrue(service.ownsAlarmState(ordinary))
                assertTrue(service.ownsAlarmCue(cue))
                assertTrue(queuedEffect())
            }
            assertEquals(queuedPublications, publications.get())
            assertEquals(queuedVisualCalls, visualCalls.get())
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(5_000))
            assertTrue(controller.isCurrent(ordinary))
            assertFalse(service.beginAlarmCue(AlarmCueAttempt(cue.id, cue.dueAt, 1)))
            val waiting = next("expired recovery was not replaced") { it.cues.any { candidate ->
                candidate.id.episode == episode && candidate.id.receiverWaiting
            } }
            assertEquals(episode, waiting.cues.single { it.id.receiverWaiting }.id.episode)
            assertFalse(waiting.cues.any { it.id == cue.id })
            service.handleAlarmDesired(waiting, android.os.SystemClock.elapsedRealtime())
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1))
            val newFixAt = android.os.SystemClock.elapsedRealtime()
            assertTrue(controller.post(AlarmCommand.Position(generation,
                AlarmPositionEvidence("checked-receiver", 12, newFixAt, true))))
            val refreshed = next("fresh position did not restore ordinary recovery") { state ->
                state.cues.any { it.id == cue.id } && state.receiverCueValidity?.expiresAt == newFixAt + 5_000L
            }
            service.handleAlarmDesired(refreshed, newFixAt)
            val active = AlarmCueAttempt(cue.id, cue.dueAt, 2)
            assertTrue(service.beginAlarmCue(active))
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(5_000))
            assertTrue(service.ownsAlarmAttempt(active))
            assertFalse(service.mayWriteFirstPcm(active))
            val rewait = next("pre-PCM expiry did not restore waiting") { state ->
                state.cues.any { it.id.episode == episode && it.id.receiverWaiting }
            }
            service.endAlarmCue(active, played = null, repeatOnFailure = false)
            service.handleAlarmDesired(rewait, android.os.SystemClock.elapsedRealtime())
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1))
            val finalFixAt = android.os.SystemClock.elapsedRealtime()
            assertTrue(controller.post(AlarmCommand.Position(generation,
                AlarmPositionEvidence("checked-receiver", 13, finalFixAt, true))))
            val finalOrdinary = next("fresh position did not restore recovery after pre-PCM rejection") { state ->
                state.cues.any { it.id == cue.id } && state.receiverCueValidity?.expiresAt == finalFixAt + 5_000L
            }
            val playingEffect = effectFor(finalOrdinary.revision)
            awaitVisual(finalOrdinary.revision)
            service.handleAlarmDesired(finalOrdinary, finalFixAt)
            val started = AlarmCueAttempt(cue.id, cue.dueAt, 3)
            assertTrue(service.beginAlarmCue(started))
            assertTrue(service.mayWriteFirstPcm(started))
            service.alarmCueStarted(started, finalFixAt)
            val playingPublications = publications.get()
            val playingVisualCalls = visualCalls.get()
            repeat(10) { index ->
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
                val receipt = android.os.SystemClock.elapsedRealtime()
                assertTrue(controller.post(AlarmCommand.Position(generation,
                    AlarmPositionEvidence("checked-receiver", index + 14L, receipt, true))))
                awaitAlarmFence("playing freshness not updated") {
                    controller.snapshot().receiverCueValidity?.expiresAt == receipt + 5_000L
                }
                assertEquals(finalOrdinary.revision, controller.snapshot().revision)
                assertTrue(controller.isCurrent(finalOrdinary))
                assertTrue(service.ownsAlarmState(finalOrdinary))
                assertTrue(service.ownsAlarmAttempt(started))
                assertTrue(playingEffect())
            }
            assertEquals(playingPublications, publications.get())
            assertEquals(playingVisualCalls, visualCalls.get())
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(5_000))
            assertTrue(service.ownsAlarmAttempt(started))
            service.endAlarmCue(started, played = true, repeatOnFailure = false)
            val finished = next("admitted recovery did not complete") { state -> state.cues.none { it.id == cue.id } }
            assertFalse(finished.cues.any { it.id.episode == episode && it.id.receiverWaiting })
        } finally { controller.close(); dispatcher.close() }
    }

    @Test fun `managed terminal speech releases the shell and leaves terminal evidence`() {
        val service = Robolectric.buildService(RecordingForegroundService::class.java).get()
        val terminalStates = java.util.concurrent.LinkedBlockingQueue<AlarmDesiredState>()
        val controller = RecordingAlarmController(android.os.SystemClock::elapsedRealtime,
            { if (it.terminalAlertPending) terminalStates.offer(it) })
        val defaults = AlarmSettingsSnapshot.defaults()
        val settings = defaults.copy(categories = defaults.categories.mapValues {
            it.value.copy(acoustic = false, speech = true)
        })
        val now = android.os.SystemClock.elapsedRealtime()
        field("alarmGeneration").setLong(service, 91)
        field("alarmController").set(service, controller)
        (field("alarmSettingsFence").get(service) as AlarmSettingsFence).expect(91, 1)
        try {
            controller.post(AlarmCommand.Begin(91, settings, now, 1, managedPlayback = true))
            controller.post(AlarmCommand.TerminalStop(91, RecordingAlarmEvidence.STORAGE, "storage", now))
            val terminal = requireNotNull(terminalStates.poll(10, TimeUnit.SECONDS))
            assertNull(terminal.audio)
            val cue = terminal.cues.single()
            assertEquals(CuePhase.WARNING, cue.id.phase)
            service.handleAlarmDesired(terminal, now)
            assertTrue(service.alarmKeepsAlive(now))
            field("alarmPlaybackForeground").setBoolean(service, true)
            val ticket = AlarmCueAttempt(cue.id, cue.dueAt, 1)
            assertTrue(service.beginAlarmCue(ticket))
            service.endAlarmCue(ticket, played = true, repeatOnFailure = true)
            val finished = requireNotNull(terminalStates.poll(10, TimeUnit.SECONDS))
            service.handleAlarmDesired(finished, now + 1)
            assertFalse(service.ownsAlarmAttempt(ticket))
            assertFalse(service.alarmKeepsAlive(now + 1))
            assertTrue(finished.terminalAlertPending)
            assertTrue(finished.cues.isEmpty())
            assertTrue(finished.visibleEpisodes.isNotEmpty())
        } finally { controller.close() }
    }

    @Test fun `fenced terminal audio exits at the decision deadline and late settings retain evidence only`() {
        verifyFencedTerminalDeadline(managed = false)
        verifyFencedTerminalDeadline(managed = true)
    }

    private fun verifyFencedTerminalDeadline(managed: Boolean) {
        val service = Robolectric.buildService(RecordingForegroundService::class.java).get()
        val terminalStates = java.util.concurrent.LinkedBlockingQueue<AlarmDesiredState>()
        val controller = RecordingAlarmController({ 100L }, { if (it.terminalAlertPending) terminalStates.offer(it) })
        val defaults = AlarmSettingsSnapshot.defaults()
        val fence = field("alarmSettingsFence").get(service) as AlarmSettingsFence
        val playback = field("alarmPlaybackDeadline").get(service) as AlarmPlaybackDeadline
        field("alarmGeneration").setLong(service, 88)
        field("alarmController").set(service, controller)
        try {
            fence.expect(88, 0)
            assertTrue(controller.post(AlarmCommand.Begin(88, defaults, 100, 0, managedPlayback = managed)))
            assertTrue(controller.post(AlarmCommand.TerminalStop(88, RecordingAlarmEvidence.STORAGE, "storage", 100)))
            val provisional = requireNotNull(terminalStates.poll(10, TimeUnit.SECONDS))
            if (managed) assertTrue(provisional.cues.isNotEmpty()) else assertNotNull(provisional.audio)
            assertTrue(service.alarmKeepsAlive(30_099))
            assertFalse(service.alarmKeepsAlive(30_100))
            if (!managed) assertFalse(playback.allowed(requireNotNull(provisional.audio)))

            fence.expect(88, 1)
            assertTrue(controller.post(AlarmCommand.SettingsChanged(88, defaults, 30_101, 1)))
            val loaded = requireNotNull(terminalStates.poll(10, TimeUnit.SECONDS))
            service.handleAlarmDesired(loaded, 30_101)
            assertFalse(service.alarmKeepsAlive(30_101))
            if (managed) {
                assertNull(loaded.audio)
                assertFalse((field("managedAlarmDeadline").get(service) as ManagedAlarmDeadline).allowed(88, 30_101))
            } else assertFalse(playback.allowed(requireNotNull(loaded.audio)))
            val broadcast = (field("alarmPresentation").get(service) as org.rtkcollector.app.alarms.AlarmPresentationStore).snapshot()
            assertTrue(broadcast.terminalPending)
            assertTrue(broadcast.tokens.isNotEmpty())
        } finally { controller.close() }
    }

    @Test fun `rejected Start preserves the existing terminal alarm service`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java)
        val service = owner.get()
        // Model the recording owner while arming, then isolate admission from audio-provider effects.
        (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
        owner.create()
        try {
            RecordingForegroundService::class.java.getDeclaredField("alarmGeneration")
                .apply { isAccessible = true }.setLong(service, 88)
            (field("alarmController").get(service) as RecordingAlarmController).close()
            val controller = RecordingAlarmController(android.os.SystemClock::elapsedRealtime, {})
            field("alarmController").set(service, controller)
            val now = android.os.SystemClock.elapsedRealtime()
            controller.post(AlarmCommand.Begin(88, AlarmSettingsSnapshot.defaults(), now, 1))
            controller.post(AlarmCommand.TerminalStop(88, RecordingAlarmEvidence.STORAGE, "storage", now))
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!controller.snapshot().terminalAlertPending && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue(controller.snapshot().terminalAlertPending)
            val admitted = controller.snapshot()
            (field("alarmSettingsFence").get(service) as AlarmSettingsFence).expect(88, 1)
            (field("alarmPlaybackDeadline").get(service) as AlarmPlaybackDeadline).select(requireNotNull(admitted.audio), now)
            field("alarmLastDesired").set(service, admitted)
            assertFalse("terminal fixture must be alive before the rejected Start", shadowOf(service).isStoppedBySelf)
            (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(false)
            service.onStartCommand(Intent(service, RecordingForegroundService::class.java)
                .setAction(RecordingForegroundService.ACTION_START), 0, 1)
            assertFalse(shadowOf(service).isStoppedBySelf)
            assertEquals(88L, controller.snapshot().generation)
            assertTrue(controller.snapshot().terminalAlertPending)
        } finally { owner.destroy() }
    }
    @Test fun `Stop after alert service exited clears the retained visual alarm`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        val manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val publisher = AlarmNotificationPublisher(service)
        val episode = AlarmEpisode(AlarmEpisodeId(0, RecordingAlarmEvidence.STORAGE, 1), "storage", true)
        publisher.apply(AlarmDesiredState(0, 1, listOf(episode), null, true)) { true }
        try {
            assertFalse(manager.activeNotifications.isEmpty())
            service.onStartCommand(Intent(service, RecordingForegroundService::class.java)
                .setAction(RecordingForegroundService.ACTION_STOP).putExtra(AlarmActions.GENERATION, 0L), 0, 1)
            val deadline = System.nanoTime() + 10_000_000_000L
            while (manager.activeNotifications.isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue(manager.activeNotifications.isEmpty())
        } finally { owner.destroy() }
    }
    @Test fun `deliberate Stop fences active alarms even without running capture`() {
        assertEquals("alarmTerminalPending", RecordingForegroundService.EXTRA_STATE_ALARM_TERMINAL_PENDING)
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        try {
            val generation = RecordingForegroundService::class.java.getDeclaredField("alarmGeneration").apply { isAccessible = true }
            generation.setLong(service, 77)
            val controller = RecordingForegroundService::class.java.getDeclaredField("alarmController")
                .apply { isAccessible = true }.get(service) as RecordingAlarmController
            val defaults = AlarmSettingsSnapshot.defaults()
            controller.post(AlarmCommand.Begin(77, defaults.copy(categories = defaults.categories.mapValues { it.value.copy(acoustic = false) }), 0))
            controller.post(AlarmCommand.CauseRaised(77, RecordingAlarmEvidence.CONNECTION, "lost", 1))
            var deadline = System.nanoTime() + 10_000_000_000L
            while (controller.snapshot().visibleEpisodes.isEmpty() && System.nanoTime() < deadline) Thread.sleep(5)
            assertFalse(controller.snapshot().visibleEpisodes.isEmpty())
            service.onStartCommand(confirmedStopForTest(service), 0, 1)
            deadline = System.nanoTime() + 10_000_000_000L
            while (controller.snapshot().visibleEpisodes.isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue(controller.snapshot().visibleEpisodes.isEmpty())
            assertFalse(controller.post(AlarmCommand.CauseRaised(77, RecordingAlarmEvidence.CONNECTION, "late", 2)))
        } finally { owner.destroy() }
    }

    @Test fun `confirmed Stop dashboard retires exact NTRIP errors but still shows a writer close failure`() {
        val cases = listOf(TransferDirection.DOWNLOAD to false, TransferDirection.UPLOAD to false,
            TransferDirection.UPLOAD to true)
        for ((caseIndex, case) in cases.withIndex()) {
            val (direction, failClose) = case
            val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
            val service = owner.get()
            val generation = 770L + caseIndex
            val directory = java.nio.file.Files.createTempDirectory("retired-warning-stop")
            val delegate = PathRecordingSessionWriters.open(directory, filePlan = SessionFilePlan.raw(indexedCorrections = false))
            val reason = "HTTP 403 Forbidden: access not granted"
            val closeFailure = "Receiver recording finalization failed."
            val proof = TransferIncident(generation, direction, 23)
            val payload = byteArrayOf(1, 2, 0xd3.toByte(), 4)
            val writers = object : RecordingSessionWriters by delegate {
                override fun closeNonEventStreams(): SessionWriterCloseReport {
                    val closed = delegate.closeNonEventStreams()
                    if (!failClose) return closed
                    return SessionWriterCloseReport(closed.issues + SessionWriterIssue(
                        "receiver-rx.raw", SessionWriterIssueCategory.RAW_RX, SessionWriterIssueSeverity.FATAL, closeFailure))
                }
            }
            try {
                delegate.appendReceiverRx(payload)
                field("writers").set(service, writers)
                field("alarmGeneration").setLong(service, generation)
                field("state").set(service, RecordingServiceState(running = true, lifecycle = RecordingLifecycleState.RECORDING,
                    lastError = reason, errorCategory = RecordingErrorCategory.NTRIP, errorSeverity = RecordingErrorSeverity.DEGRADED,
                    errorTransferDirection = direction, errorTransferIncident = proof))
                (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
                val alarms = field("alarmController").get(service) as RecordingAlarmController
                val presentation = field("alarmPresentation").get(service) as AlarmPresentationStore
                val now = android.os.SystemClock.elapsedRealtime()
                val defaults = AlarmSettingsSnapshot.defaults()
                val quiet = defaults.copy(categories = defaults.categories.mapValues { (_, value) ->
                    value.copy(acoustic = false, speech = false, speakOnRecovery = false)
                })
                assertTrue(alarms.post(AlarmCommand.Begin(generation, quiet, now, settingsRevision = 1)))
                assertTrue(alarms.postTransfers(generation, direction, listOf(
                    TransferEvidence(1, 1, now, TransferEvidenceKind.ENABLE),
                    TransferEvidence(1, 1, now, TransferEvidenceKind.REJECTION, TransferReason.AUTHORIZATION, proof),
                )))
                val reducedBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (alarms.snapshot().activeEpisodes.isEmpty() && System.nanoTime() < reducedBy) Thread.sleep(5)
                val raised = alarms.snapshot()
                assertEquals(proof, raised.activeEpisodes.single().failureIncident)
                if (direction == TransferDirection.DOWNLOAD) {
                    (field("alarmSettingsFence").get(service) as AlarmSettingsFence).expect(generation, 1)
                    service.handleAlarmDesired(raised, now)
                    assertEquals(proof, presentation.snapshot().rows.single().failureIncident)
                } else {
                    // This variant stops before Main admits the active row.
                    assertTrue(presentation.snapshot().rows.isEmpty())
                }

                service.onStartCommand(confirmedStopForTest(service), 0, 1)
                awaitStop(service)
                val expectedLifecycle = if (failClose) "FAILED" else "STOPPED"
                fun stoppedIntent() = shadowOf(service.application).broadcastIntents.toTypedArray().filterIsInstance<Intent>()
                    .lastOrNull { it.action == RecordingForegroundService.ACTION_STATE &&
                        it.getLongExtra(AlarmActions.GENERATION, -1) == generation &&
                        it.getStringExtra(RecordingForegroundService.EXTRA_STATE_LIFECYCLE) == expectedLifecycle }
                val publishedBy = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                var latest = stoppedIntent()
                while (latest == null && System.nanoTime() < publishedBy) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(5)
                    latest = stoppedIntent()
                }
                val published = requireNotNull(latest)
                val dashboard = dashboardStateFromRecordingIntent(published)
                val alarm = published.readAlarmSnapshot()
                assertFalse(dashboard.isRecording)
                assertTrue(alarm.rows.isEmpty())
                assertEquals(listOf(proof), alarm.retiredTransferIncidents)
                val warnings = mergeTransferErrorWarning(alarmWarningRows(alarm.generation, alarm.rows, false),
                    DashboardErrorSnapshot(dashboard.errorCategory, dashboard.errorSeverity, dashboard.lastError),
                    true, dashboard.errorTransferIncident, alarm.retiredTransferIncidents)
                if (failClose) {
                    assertNull(dashboard.errorTransferIncident)
                    assertEquals("STORAGE", dashboard.errorCategory)
                    val warning = warnings.single()
                    assertTrue(warning.pinned)
                    assertEquals(closeFailure, warning.detail)
                    assertTrue(WarningAction.Copy in warning.actions)
                } else {
                    assertEquals(reason, dashboard.lastError)
                    assertEquals(proof, dashboard.errorTransferIncident)
                    assertTrue(warnings.isEmpty())
                }
                assertEquals(RecordingStopReason.USER, (field("stopContext").get(service) as RecordingStopContext).initiator)
                assertArrayEquals(payload, java.nio.file.Files.readAllBytes(directory.resolve("receiver-rx.raw")))
            } finally { owner.destroy(); awaitStop(service); delegate.closeAll() }
        }
    }

    @Test fun `a collapsed exact retirement is broadcast after confirmed Stop destroys the service`() {
        val owner = Robolectric.buildService(RecordingForegroundService::class.java).create()
        val service = owner.get()
        ReflectionHelpers.callInstanceMethod<Unit>(service, "beginAlarms",
            ClassParameter.from(SessionMode::class.java, SessionMode.ROVER))
        val generation = field("alarmGeneration").getLong(service)
        val proof = TransferIncident(generation, TransferDirection.DOWNLOAD, 23)
        val reason = "HTTP 403 Forbidden: access not granted"
        val alarms = field("alarmController").get(service) as RecordingAlarmController
        val parked = CountDownLatch(1)
        val interruptedByDestroy = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reduced = java.util.concurrent.atomic.AtomicReference<AlarmDesiredState>()
        var destroyed = false

        fun awaitBroadcast(action: String, matches: (Intent) -> Boolean): Intent {
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            do {
                val intent = shadowOf(service.application).broadcastIntents.toTypedArray().filterIsInstance<Intent>()
                    .lastOrNull { it.action == action && it.getLongExtra(AlarmActions.GENERATION, -1) == generation && matches(it) }
                if (intent != null) return intent
                Thread.sleep(5)
            } while (System.nanoTime() < until)
            error("No matching $action for generation $generation")
        }

        alarms.beforeDesiredPublication = { desired ->
            if (proof in desired.retiredTransferIncidents) {
                reduced.set(desired)
                parked.countDown()
                val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
                while (release.count != 0L && System.nanoTime() < until) {
                    try {
                        release.await((until - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
                    } catch (_: InterruptedException) {
                        interruptedByDestroy.countDown()
                    }
                }
            }
        }
        try {
            field("state").set(service, RecordingServiceState(running = true, lifecycle = RecordingLifecycleState.RECORDING,
                lastError = reason, errorCategory = RecordingErrorCategory.NTRIP, errorSeverity = RecordingErrorSeverity.DEGRADED,
                errorTransferDirection = proof.direction, errorTransferIncident = proof))
            (field("running").get(service) as java.util.concurrent.atomic.AtomicBoolean).set(true)
            val now = android.os.SystemClock.elapsedRealtime()
            assertTrue(alarms.postTransfers(generation, proof.direction, listOf(
                TransferEvidence(1, 1, now, TransferEvidenceKind.ENABLE),
                TransferEvidence(1, 1, now, TransferEvidenceKind.REJECTION, TransferReason.AUTHORIZATION, proof),
                TransferEvidence(1, 1, now, TransferEvidenceKind.RETIRE),
            )))
            assertTrue("retirement was not reduced", parked.await(5, TimeUnit.SECONDS))
            assertTrue(requireNotNull(reduced.get()).activeEpisodes.isEmpty())
            assertEquals(listOf(proof), requireNotNull(reduced.get()).retiredTransferIncidents)
            val previous = alarms.snapshot()
            assertTrue(previous.retiredTransferIncidents.isEmpty())

            service.onStartCommand(confirmedStopForTest(service), 0, 1)
            awaitStop(service)
            val stopped = awaitBroadcast(RecordingForegroundService.ACTION_STATE) {
                it.getStringExtra(RecordingForegroundService.EXTRA_STATE_LIFECYCLE) == "STOPPED"
            }
            val dashboard = dashboardStateFromRecordingIntent(stopped)
            val stoppedUi = AlarmUiState.fromIntent(stopped)
            val error = DashboardErrorSnapshot(dashboard.errorCategory, dashboard.errorSeverity, dashboard.lastError)
            assertFalse(dashboard.isRecording)
            assertEquals(reason, dashboard.lastError)
            assertEquals(proof, dashboard.errorTransferIncident)
            assertTrue(stoppedUi.retiredTransferIncidents.isEmpty())
            assertEquals(reason, mergeTransferErrorWarning(emptyList(), error, true, proof).single().detail)

            owner.destroy()
            destroyed = true
            assertTrue(field("alarmDestroyed").getBoolean(service))
            assertTrue("service teardown did not interrupt the still-parked reducer",
                interruptedByDestroy.await(5, TimeUnit.SECONDS))
            assertEquals(previous, alarms.snapshot())
            release.countDown()

            // Do not drain Main here: the live service callback is destroyed.
            val late = awaitBroadcast(RecordingForegroundService.ACTION_ALARM_STATE) {
                it.readAlarmSnapshot().retiredTransferIncidents.contains(proof)
            }
            val retired = stoppedUi.accept(AlarmUiState.fromIntent(late))
            assertTrue(retired.presentationRevision > stoppedUi.presentationRevision)
            assertEquals(listOf(proof), retired.retiredTransferIncidents)
            assertTrue(retired.rows.isEmpty())
            assertFalse(retired.audibleEnabled)
            assertFalse(retired.terminalPending)
            val rows = alarmWarningRows(retired.generation, retired.rows, retired.terminalPending)
            assertTrue(mergeTransferErrorWarning(rows, error, true, dashboard.errorTransferIncident,
                retired.retiredTransferIncidents).isEmpty())
            for (unrelated in listOf(null, proof.copy(physicalAttempt = 24), proof.copy(direction = TransferDirection.UPLOAD))) {
                val warning = mergeTransferErrorWarning(rows, error, true, unrelated, retired.retiredTransferIncidents).single()
                assertEquals(reason, warning.detail)
                assertTrue(WarningAction.Copy in warning.actions)
            }
        } finally {
            release.countDown()
            if (!destroyed) owner.destroy()
            awaitStop(service)
        }
    }
}
