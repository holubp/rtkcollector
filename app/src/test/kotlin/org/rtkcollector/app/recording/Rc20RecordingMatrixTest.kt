package org.rtkcollector.app.recording

import android.content.Intent
import android.content.Context
import android.location.LocationManager
import android.net.Uri
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.rtkcollector.app.alarms.AlarmCommand
import org.rtkcollector.app.alarms.AlarmCategory
import org.rtkcollector.app.alarms.AlarmCauseKey
import org.rtkcollector.app.alarms.AlarmEffect
import org.rtkcollector.app.alarms.AlarmEffectsRuntime
import org.rtkcollector.app.alarms.AlarmSettingsFence
import org.rtkcollector.app.alarms.RecordingAlarmController
import org.rtkcollector.app.alarms.RecordingAlarmEvidence
import org.rtkcollector.app.diagnostics.DiagnosticLevel
import org.rtkcollector.app.diagnostics.DiagnosticsSettings
import org.rtkcollector.app.diagnostics.DiagnosticsStore
import org.rtkcollector.app.diagnostics.RuntimeDiagnostics
import org.rtkcollector.app.profile.NtripCasterProfile
import org.rtkcollector.app.profile.ActiveNtripConfig
import org.rtkcollector.app.profile.ActiveRecordingConfig
import org.rtkcollector.app.profile.ActiveSetupOptionKey
import org.rtkcollector.app.profile.ActiveSetupProfileGraph
import org.rtkcollector.app.profile.ActiveSetupResolver
import org.rtkcollector.app.profile.CorrectionChoice
import org.rtkcollector.app.profile.ActiveSetupSelections
import org.rtkcollector.app.profile.DisplayFamily
import org.rtkcollector.app.profile.DisplayOrderPersistence
import org.rtkcollector.app.profile.M8tDefaults
import org.rtkcollector.app.profile.OrderViewScope
import org.rtkcollector.app.profile.ProfileReference
import org.rtkcollector.app.profile.RecordingSettingsSet
import org.rtkcollector.app.profile.StationCache
import org.rtkcollector.app.profile.StationKey
import org.rtkcollector.app.profile.SelectionChoice
import org.rtkcollector.app.mocklocation.MockRoverEpochsTest
import org.rtkcollector.app.mocklocation.ProcessMockGps
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.ProfileStores
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.app.sessions.SessionArchiveManager
import org.rtkcollector.core.capture.RecordingHealthEvent
import org.rtkcollector.core.correction.JavaNtripSocketConnector
import org.rtkcollector.core.correction.NtripEndpointSecurityPolicy
import org.rtkcollector.core.correction.NtripSocket
import org.rtkcollector.core.correction.NtripSocketConnector
import org.rtkcollector.core.correction.NtripTransportMode
import org.rtkcollector.core.correction.RoverEpoch
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.rtklib.*
import org.rtkcollector.receiver.ublox.UbloxStreamParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [
    RecordingAlarmServiceTest.StartupUsbManagerShadow::class,
    RecordingAlarmServiceTest.StartupUsbConnectionShadow::class,
    RecordingAlarmServiceTest.StartupUsbRequestShadow::class,
    RecordingAlarmServiceTest.StartupDocumentsShadow::class,
    MockGpsServiceTest.StrictGps::class,
])
class Rc20RecordingMatrixTest {
    private enum class Handover { REJECT_RESTORE, ACCEPT_RETURN, STOP_WITH_PENDING_PROOF, ROTATED_ROLLBACK }

    @Test
    fun rejectedSwitchAndRestorationKeepRawCaptureAndOnePhysicalSocket() = runHandover(Handover.REJECT_RESTORE)

    @Test
    fun acceptedSwitchAndExplicitReturnUseTheirOwnProofRangesAndPhysicalSockets() = runHandover(Handover.ACCEPT_RETURN)

    @Test
    fun stopWhileCandidateWaitsForProofCancelsWithoutRestorationOrRawLoss() = runHandover(Handover.STOP_WITH_PENDING_PROOF)

    @Test
    fun rotatedOwnerNeverDialsStaleEndpointOnRollback() = runHandover(Handover.ROTATED_ROLLBACK)

    @Test fun m8tRawRecording() =
        verifyM8tPreset("ublox-m8t-raw", raw = true, solver = false, mock = false, format = RtklibFileFormat.BOTH)

    @Test fun m8tRawRecordingWithDeviceMock() =
        verifyM8tPreset("ublox-m8t-plain-rover-mock", raw = true, solver = false, mock = true, format = RtklibFileFormat.BOTH)

    @Test fun m8tRawAndRtklib() =
        verifyM8tPreset(M8tDefaults.RAW_RTKLIB_ID, raw = true, solver = true, mock = false, format = RtklibFileFormat.POS_ONLY)

    @Test fun establishedNtripDownloadLossIsExportedAndRawCaptureContinues() =
        verifyM8tPreset(M8tDefaults.RAW_RTKLIB_ID, raw = true, solver = true, mock = false,
            format = RtklibFileFormat.POS_ONLY, verifyDownloadLoss = true)

    @Test fun m8tRawRtklibAndMock() =
        verifyM8tPreset("ublox-m8t-raw-rtklib-mock", raw = true, solver = true, mock = true, format = RtklibFileFormat.BOTH)

    @Test fun m8tRtklibWithoutRaw() =
        verifyM8tPreset(M8tDefaults.RAW_RTKLIB_ID, raw = false, solver = true, mock = false, format = RtklibFileFormat.NMEA_ONLY)

    @Test fun m8tRtklibAndMockWithoutRaw() =
        verifyM8tPreset("ublox-m8t-raw-rtklib-mock", raw = false, solver = true, mock = true, format = RtklibFileFormat.POS_ONLY)

    @Test fun m8tLastSolutionOutputRecoversFromAnActiveVerifierGap() =
        verifyM8tPreset("ublox-m8t-raw-rtklib-mock", raw = false, solver = true, mock = true,
            format = RtklibFileFormat.POS_ONLY, allowMock = false, recoverLastReceiverOutput = true)

    @Test fun m8tSolutionOnlyRetryFailureAndRecoveryUseANewDiagnosticIncident() =
        verifyM8tPreset("ublox-m8t-raw-rtklib-mock", raw = false, solver = true, mock = true,
            format = RtklibFileFormat.POS_ONLY, allowMock = false, recoverLastReceiverOutput = true,
            verifySolutionRetryIncident = true)

    @Test fun m8tViableSolverKeepsUsbThroughActiveVerifierGap() =
        verifyM8tPreset("ublox-m8t-raw-rtklib-mock", raw = false, solver = true, mock = true,
            format = RtklibFileFormat.POS_ONLY, allowMock = false, preserveViableSolver = true)

    @Test fun rawAndSolutionOnlyNtripSessionsFinalizeWithBothAlarmLanesBlocked() {
        for (raw in listOf(true, false)) verifyM8tPreset(M8tDefaults.RAW_RTKLIB_ID, raw = raw, solver = true,
            mock = false, format = RtklibFileFormat.BOTH, blockAlarmEffects = true)
    }

    @Test fun m8tSolutionOnlySafDoesNotOpenRawWhenMockIsDenied() =
        verifyM8tPreset("ublox-m8t-raw-rtklib-mock", raw = false, solver = true, mock = true,
            format = RtklibFileFormat.BOTH, saf = true, allowMock = false)

    @Test fun m8tSolutionOnlySafFailurePreservesPartialFileAndLiveSolverUntilStop() =
        verifyM8tPreset(M8tDefaults.RAW_RTKLIB_ID, raw = false, solver = true, mock = false,
            format = RtklibFileFormat.POS_ONLY, saf = true, failPos = true)

    @Test fun switchUnderBackpressure() =
        verifyM8tPreset("ublox-m8t-raw-rtklib-mock", raw = true, solver = true, mock = true,
            format = RtklibFileFormat.BOTH, switchWhileMockBlocked = true)

    @Test fun pendingCloseIsNotFinalizedAndKeepsDestructiveLease() =
        verifyM8tPreset(M8tDefaults.RAW_RTKLIB_ID, raw = true, solver = true, mock = false,
            format = RtklibFileFormat.BOTH, saf = true, blockPosClose = true)

    @Test fun pendingSafRtcmOpenDoesNotHoldRawOrSolverAndStopRetainsItsLease() =
        verifyM8tPreset(M8tDefaults.RAW_RTKLIB_ID, raw = true, solver = true, mock = false,
            format = RtklibFileFormat.BOTH, saf = true, blockExtractedRtcmOpen = true)

    @Test fun pendingSafCorrectionMirrorDoesNotHoldAuthoritativeInputOrSolver() =
        verifyM8tPreset(M8tDefaults.RAW_RTKLIB_ID, raw = true, solver = true, mock = false,
            format = RtklibFileFormat.BOTH, saf = true, blockCorrectionMirrorOpen = true)

    @Test fun pendingSafIndexOpenBlocksCorrectionAdmissionButNotRawStartup() =
        verifyM8tPreset(M8tDefaults.RAW_RTKLIB_ID, raw = true, solver = true, mock = false,
            format = RtklibFileFormat.BOTH, saf = true, blockCorrectionIndexOpen = true)

    private fun verifyM8tPreset(id: String, raw: Boolean, solver: Boolean, mock: Boolean, format: RtklibFileFormat,
        saf: Boolean = false, allowMock: Boolean = true, failPos: Boolean = false, switchWhileMockBlocked: Boolean = false,
        blockPosClose: Boolean = false, blockExtractedRtcmOpen: Boolean = false,
        blockCorrectionMirrorOpen: Boolean = false, blockCorrectionIndexOpen: Boolean = false,
        blockAlarmEffects: Boolean = false, recoverLastReceiverOutput: Boolean = false,
        preserveViableSolver: Boolean = false, verifyDownloadLoss: Boolean = false,
        verifySolutionRetryIncident: Boolean = false) {
        val correction = msm(System.currentTimeMillis())
        val downloadPassword = "private-download-password-canary"
        val rawFixtureCanary = "ntrip-raw-fixture-canary-$downloadPassword".toByteArray(Charsets.US_ASCII)
        val excludedCorrection = msm(System.currentTimeMillis() - 45_000L)
        val nextCorrection = AtomicReference<ByteArray>()
        val dials = AtomicInteger()
        val allowCorrections = CountDownLatch(1)
        val releaseEstablishedConnection = CountDownLatch(if (verifyDownloadLoss) 1 else 0)
        val releaseRetryConnection = CountDownLatch(if (verifyDownloadLoss) 1 else 0)
        val allowSwitchProof = CountDownLatch(if (switchWhileMockBlocked) 1 else 0)
        val blocked = MockGpsServiceTest.Barrier().takeIf { switchWhileMockBlocked }
        val sockets = CountedConnector()
        LoopbackCaster { socket, request ->
            val dial = dials.incrementAndGet()
            check(allowCorrections.await(12, TimeUnit.SECONDS)) { "test did not release first caster response" }
            if (dial == 1) {
                check(request.startsWith("GET /BASE ")) { "Unexpected first mountpoint" }
                send(socket, if (verifyDownloadLoss) correction + rawFixtureCanary else correction)
                if (verifyDownloadLoss) {
                    check(releaseEstablishedConnection.await(12, TimeUnit.SECONDS)) {
                        "test did not release the established caster connection"
                    }
                    return@LoopbackCaster
                }
            } else if (verifyDownloadLoss && dial == 2) {
                check(request.startsWith("GET /BASE ")) { "Unexpected retry mountpoint" }
                check(releaseRetryConnection.await(12, TimeUnit.SECONDS)) {
                    "test did not release the held retry connection"
                }
            } else {
                check(dial == 2 && switchWhileMockBlocked && request.startsWith("GET /BASE-B ")) { "Unexpected switch mountpoint" }
                check(allowSwitchProof.await(12, TimeUnit.SECONDS)) { "test did not release switch proof" }
                val proof = msm(System.currentTimeMillis())
                nextCorrection.set(proof)
                send(socket, excludedCorrection + proof.copyOf(9))
                socket.getOutputStream().apply { write(proof.copyOfRange(9, proof.size)); flush() }
            }
            while (socket.getInputStream().read() != -1) Unit
        }.use { casterSocket ->
            ReflectionHelpers.setStaticField(ProcessMockGps::class.java, "owner", null)
            val io = RecordingAlarmServiceTest.StartupIo("rc20-m8t").also { RecordingAlarmServiceTest.startupIo = it }
            val extractedFile = "rtcm-extracted.rtcm3"
            val mirrorFile = "correction-input.rtcm3"
            val blockedOpen = when {
                blockExtractedRtcmOpen -> extractedFile
                blockCorrectionMirrorOpen -> mirrorFile
                else -> null
            }
            io.blockOpenArtifact = blockedOpen ?: "correction-segments.jsonl".takeIf { blockCorrectionIndexOpen }
            val helpers = RecordingAlarmServiceTest()
            val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
            val service = controller.get()
            val transferDiagnosticsDirectory = if (verifyDownloadLoss)
                java.nio.file.Files.createTempDirectory("ntrip-download-loss-diagnostics").toFile() else null
            val transferDiagnosticsStore = transferDiagnosticsDirectory?.let {
                org.rtkcollector.app.diagnostics.DiagnosticsStore(it)
            }
            val transferDiagnostics = transferDiagnosticsStore?.let { store ->
                org.rtkcollector.app.diagnostics.RuntimeDiagnostics(
                    store, submit = { _, task -> task.run() },
                ) { true }
            }
            val sessionId = UUID.randomUUID().toString()
            val effectsEntered = CountDownLatch(2)
            val effectsReleased = CountDownLatch(1)
            val effectsExited = CountDownLatch(2)
            val lateEffect = AtomicBoolean()
            val previousEffects = if (blockAlarmEffects)
                ReflectionHelpers.getField<AlarmEffectsRuntime?>(service, "alarmEffects") else null
            fun blockedAlarmLane() = AlarmEffect { desired, current ->
                if (desired.activeEpisodes.any { it.id.cause == RecordingAlarmEvidence.RTKLIB }) {
                    effectsEntered.countDown()
                    check(effectsReleased.await(20, TimeUnit.SECONDS)) { "Fixture did not release alarm effect" }
                    if (current()) lateEffect.set(true)
                    effectsExited.countDown()
                }
            }
            val blockedEffects = if (blockAlarmEffects)
                AlarmEffectsRuntime(blockedAlarmLane(), blockedAlarmLane()).also {
                    previousEffects?.detach(service)
                    it.attach(service)
                    ReflectionHelpers.setField(service, "alarmEffects", it)
                } else null
            try {
                val solved = AtomicInteger()
                val sink = M8tPresetSolver(solved)
                val newSink = M8tPresetSolver(solved)
                val engines = AtomicInteger()
                ReflectionHelpers.setField(service, "rtklibBackendFactory", {
                    if (engines.incrementAndGet() == 1) sink else newSink
                })
                ReflectionHelpers.setField(service, "ntripConnector", sockets)
                RecordingAlarmServiceTest.setMockAppOp(service, allowMock)
                val location = org.robolectric.shadow.api.Shadow.extract<MockGpsServiceTest.StrictGps>(
                    service.getSystemService(LocationManager::class.java),
                )
                location.publishGate = blocked
                val stores = ProfileStores(service)
                val caster = caster("test-caster", casterSocket.port)
                val source = NtripMountpointProfile("test-source", "Test source", caster.id, "BASE")
                val set = M8tDefaults.sets().single { it.id == id }
                val graph = ActiveSetupProfileGraph(stores.commandProfiles(), stores.usbBaudProfiles(),
                    listOf(caster), listOf(source), emptyList(), stores.rtklibProfiles(), stores.solutionPolicyProfiles(),
                    stores.recordingPolicyProfiles(), stores.storageProfiles())
                val baseSelections = ActiveSetupSelections(id)
                val withSource = if (solver) baseSelections.choose(set, ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
                    SelectionChoice.profile(source.id)) else baseSelections
                val selections = if (raw) withSource else withSource.choose(set, ActiveSetupOptionKey.RECORDING_OUTPUT,
                    SelectionChoice.profile(M8tDefaults.solutionOnlyOutputId(mock)))
                val setup = ActiveSetupResolver.resolve(set, selections, set.workflowId, profileGraph = graph)
                val resolved = ActiveRecordingConfig.resolve(set, selections,
                    graph, set.name, { null }, currentWorkflowId = set.workflowId, rtklibFileFormat = format)
                val config = if (!saf) resolved else {
                    val tree = Uri.parse("content://recording-test/tree/root")
                    service.contentResolver.takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    resolved.copy(storage = resolved.storage.copy(kind = "SAF_TREE", treeUri = tree.toString()))
                }
                config.validateForStart()
                val output = stores.recordingPolicyProfiles().single {
                    it.id == setup.option(ActiveSetupOptionKey.RECORDING_OUTPUT).effectiveValueId
                }
                val snapshot = RunningSetupSnapshot(sessionId, 0, id, config, output,
                    setup.snapshot().profileIds, emptySet(), null)
                fun state(): RecordingServiceState = ReflectionHelpers.getField(service, "state")
                if (verifyDownloadLoss) {
                    ReflectionHelpers.setField(service, "runtimeDiagnostics\$delegate", lazyOf(checkNotNull(transferDiagnostics)))
                }
                stores.saveNtripCasterProfiles(listOf(caster))
                val owner = if (solver) requireNotNull(stores.bindCorrectionDial(config.ntrip)) else null
                val startupProof = helpers.armStreamProof(service, io, MockRoverEpochsTest.rawx(2300, 0.0))
                helpers.startWithUsb(service, snapshot, owner, nativeUblox = true)
                await {
                    state().lifecycle == RecordingLifecycleState.RECORDING &&
                        (!solver || blockCorrectionIndexOpen || dials.get() == 1)
                }
                val earlyRx = if (blockCorrectionIndexOpen) byteArrayOf(23, 24, 25) else byteArrayOf()
                if (blockCorrectionIndexOpen) {
                    assertTrue(io.entered.await(5, TimeUnit.SECONDS))
                    io.incoming.add(earlyRx)
                    await { state().receiverRxBytes == (startupProof.size + earlyRx.size).toLong() }
                    assertArrayEquals(startupProof + earlyRx, io.streams.getValue("receiver-rx.raw").toByteArray())
                    assertEquals(0, dials.get())
                    assertFalse(sink.correctionSeen.get())
                    io.release.countDown()
                }
                service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 2)
                assertFalse(state().solutionSavingFailed)
                assertFalse(sink.correctionSeen.get())
                if (blockAlarmEffects) {
                    await(explain = { "Alarm settings did not finish loading" }) {
                        ReflectionHelpers.getField<AlarmSettingsFence>(service, "alarmSettingsFence").validatedRevision > 0
                    }
                    val generation = ReflectionHelpers.getField<Long>(service, "alarmGeneration")
                    val alarms = ReflectionHelpers.getField<RecordingAlarmController>(service, "alarmController")
                    assertTrue(alarms.post(AlarmCommand.CauseRaised(generation, RecordingAlarmEvidence.RTKLIB,
                        "Fixture blocked alarm effects", android.os.SystemClock.elapsedRealtime())))
                    await(explain = { "Alarm effect lanes not entered: ${alarms.snapshot()}" }) { effectsEntered.count == 0L }
                }
                allowCorrections.countDown()
                await { state().lifecycle == RecordingLifecycleState.RECORDING && (!solver || sink.correctionSeen.get()) }
                if (verifyDownloadLoss) {
                    val receiverBytesBeforeLoss = startupProof
                    assertEquals(receiverBytesBeforeLoss.size.toLong(), state().receiverRxBytes)
                    val recorderBeforeLoss = ReflectionHelpers.getField<Any>(service, "activeRecorder")
                    val receiverBeforeLoss = ReflectionHelpers.getField<Any>(service, "receiverRead")
                    val payloadEvidence = ReflectionHelpers.getField<Any>(service, "downloadOperatorEvidence")
                    fun payloadSeen(): Boolean = synchronized(payloadEvidence) {
                        ReflectionHelpers.getField<Boolean>(payloadEvidence, "payloadSeen")
                    }
                    await(explain = { "Valid caster RTCM did not reach the solver and download evidence" }) {
                        sink.correctionSeen.get() && payloadSeen()
                    }
                    assertTrue(sink.correctionBytes.toByteArray().toList().windowed(correction.size)
                        .any { it == correction.toList() })
                    releaseEstablishedConnection.countDown()

                    val diagnosticCode = org.rtkcollector.app.diagnostics.DiagnosticCode.DOWNLOAD_INTERRUPTED.wireCode
                    val essentialFile = checkNotNull(transferDiagnosticsDirectory)
                        .resolve("diagnostics/essential/essential.jsonl")
                    fun hasInterruptedRecord(): Boolean = essentialFile.isFile && essentialFile.useLines { lines ->
                        lines.any { line -> runCatching { JSONObject(line).optString("type") == diagnosticCode }.getOrDefault(false) }
                    }
                    await(explain = { "Established caster disconnect was not recorded as DOWNLOAD_INTERRUPTED" }) {
                        hasInterruptedRecord()
                    }
                    assertTrue(checkNotNull(transferDiagnostics).flushForSnapshot())
                    val diagnosticsStore = checkNotNull(transferDiagnosticsStore)
                    val archive = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(
                        checkNotNull(transferDiagnosticsDirectory).resolve("export-cache"),
                    ).exportRuntimeLogs(diagnosticsStore, diagnosticsStore.status(false, false))
                    java.util.zip.ZipFile(archive).use { zip ->
                        val jsonl = listOf("essential/essential.jsonl", "runtime/runtime.jsonl").mapNotNull { name ->
                            zip.getEntry(name)?.let { entry -> zip.getInputStream(entry).bufferedReader().use { it.readText() } }
                        }
                        val records = jsonl.flatMap { text ->
                            text.lineSequence().filter(String::isNotBlank).map { JSONObject(it) }.toList()
                        }
                        val interruptions = records.filter { it.optString("type") == diagnosticCode }
                        assertEquals(1, interruptions.size)
                        assertEquals("TRANSPORT", interruptions.single().getJSONObject("attributes").getString("causeCode"))
                        assertTrue(records.none {
                            it.optString("type") in setOf(
                                org.rtkcollector.app.diagnostics.DiagnosticCode.DOWNLOAD_START_FAILED.wireCode,
                                org.rtkcollector.app.diagnostics.DiagnosticCode.UPLOAD_INTERRUPTED.wireCode,
                            )
                        })
                        val exportedJsonl = jsonl.joinToString("\n")
                        for (privateValue in listOf("127.0.0.1:${casterSocket.port}", "/BASE", downloadPassword,
                            String(rawFixtureCanary, Charsets.US_ASCII))) {
                            assertFalse("Export leaked a private diagnostic value", exportedJsonl.contains(privateValue))
                        }
                    }

                    assertEquals(RecordingLifecycleState.RECORDING, state().lifecycle)
                    assertSame(recorderBeforeLoss, ReflectionHelpers.getField<Any>(service, "activeRecorder"))
                    assertSame(receiverBeforeLoss, ReflectionHelpers.getField<Any>(service, "receiverRead"))
                    val afterLossReceiver = MockRoverEpochsTest.rawx(2300, 1.0)
                    io.incoming.add(afterLossReceiver)
                    await(explain = { "Receiver capture did not continue after NTRIP download loss" }) {
                        state().receiverRxBytes == receiverBytesBeforeLoss.size.toLong() + afterLossReceiver.size
                    }
                    assertSame(recorderBeforeLoss, ReflectionHelpers.getField<Any>(service, "activeRecorder"))
                    assertSame(receiverBeforeLoss, ReflectionHelpers.getField<Any>(service, "receiverRead"))
                    val sessionDirectory = java.io.File(requireNotNull(state().sessionPath))
                    service.onStartCommand(helpers.confirmedStopForTest(service), 0, 3)
                    helpers.awaitStop(service)
                    assertEquals(RecordingLifecycleState.STOPPED, state().lifecycle)
                    assertArrayEquals(receiverBytesBeforeLoss + afterLossReceiver,
                        sessionDirectory.resolve("receiver-rx.raw").readBytes())
                    releaseRetryConnection.countDown()
                    return
                }
                if (recoverLastReceiverOutput) {
                    verifyReceiverOutputReopensAfterVerifierGap(service, helpers, io, verifySolutionRetryIncident)
                    return
                }
                if (preserveViableSolver) {
                    verifyViableSolverSurvivesVerifierGap(service, helpers, io, sink, solved)
                    return
                }
                // This epoch intentionally puts an ASCII dollar byte inside a valid receiver RTCM frame.
                val receiverRtcm = if (blockExtractedRtcmOpen || blockAlarmEffects) msm(1_798_450_000_057L) else byteArrayOf()
                if (blockedOpen != null) assertTrue(io.entered.await(5, TimeUnit.SECONDS))
                val deviceFix = if (!solver && mock) MockGpsServiceTest.navPvt(19, "07.038") else byteArrayOf()
                val roverObservation = MockRoverEpochsTest.rawx(2300, 1.0)
                val remainingRx = receiverRtcm + roverObservation + deviceFix
                val receiver = startupProof + earlyRx + remainingRx
                remainingRx.asList().chunked(64).forEach { io.incoming.add(it.toByteArray()) }
                await(explain = {
                    "Receiver progress: ${state()}, solver rover=${sink.roverSeen.get()}, " +
                        "mock publishes=${location.published.size}, blocked writer released=${io.release.count == 0L}, " +
                        "solver input ranges=${sink.roverInputs.map { it.sessionOffsetBytes to it.bytes.size }}"
                }) {
                    if (solver) {
                        service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 2)
                        val state = state()
                        val mockProgress = if (blocked != null) blocked.entered.count == 0L
                            else !(mock && allowMock) || location.published.isNotEmpty()
                        sink.roverSeen.get() && mockProgress &&
                            (!format.nmea || state.rtklibOutputNmeaLines > 0) &&
                            (!format.pos || state.rtklibOutputPosLines > 0)
                    } else state().receiverRxBytes == receiver.size.toLong() &&
                        (!(mock && allowMock) || location.published.isNotEmpty())
                }
                if (blockExtractedRtcmOpen) {
                    assertEquals(1L, io.release.count)
                    val start = startupProof.size.toLong()
                    assertEquals(listOf(start until start + 64, start + 64 until start + 92),
                        sink.roverInputs.map {
                            val end = requireNotNull(it.sessionOffsetBytes)
                            (end - it.bytes.size) until end
                        })
                    assertArrayEquals(earlyRx + remainingRx, sink.roverInputs.fold(byteArrayOf()) { bytes, input -> bytes + input.bytes })
                }
                assertEquals(mock && allowMock && blocked == null, location.published.isNotEmpty())
                assertFalse(state().solutionSavingFailed)
                if (mock && allowMock && blocked == null) {
                    assertEquals(if (solver) 51.0 else 48.1173, location.published.first().first, .001)
                }
                val directory = java.io.File(requireNotNull(state().sessionPath))
                fun artifact(name: String): ByteArray? = if (saf) io.streams[name]?.toByteArray()
                    else directory.resolve(name).takeIf { it.isFile }?.readBytes()
                val switchedRx = if (switchWhileMockBlocked) {
                    val request = SetupPatchRequest("mock-isolation-switch", sessionId, 0, stores.selectionRevision(set.id))
                    val candidate = CorrectionChoice.temporary(StationKey(caster.id, "BASE-B"), null, null).source
                    val token = RecordingSetupBridge.stageSourceUpdate(request, id, candidate, caster, null,
                        checkNotNull(owner), temporary = true)
                    service.onStartCommand(Intent(RecordingForegroundService.ACTION_UPDATE_NTRIP)
                        .putExtra(RecordingForegroundService.EXTRA_SETUP_TOKEN, token), 0, 3)
                    await { dials.get() == 2 && service.correctionHandoverPresentation().pending }
                    val unowned = MockRoverEpochsTest.rawx(2300, 1.5)
                    val crossing = MockRoverEpochsTest.rawx(2300, 1.75)
                    val prefix = crossing.copyOf(9)
                    val suffix = crossing.copyOfRange(prefix.size, crossing.size)
                    io.incoming.add(unowned)
                    io.incoming.add(prefix)
                    await { state().receiverRxBytes == (receiver.size + unowned.size + prefix.size).toLong() }
                    allowSwitchProof.countDown()
                    await { RecordingSetupBridge.result(request.requestId)?.correctionGeneration == 2L &&
                        newSink.correctionSeen.get() }
                    val admitted = MockRoverEpochsTest.rawx(2300, 2.0)
                    io.incoming.add(suffix)
                    io.incoming.add(admitted)
                    await {
                        service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 4)
                        solved.get() == 2 && newSink.roverSeen.get() &&
                            state().rtklibOutputNmeaLines >= 2 && state().rtklibOutputPosLines >= 2 &&
                            state().receiverRxBytes == (receiver.size + unowned.size + crossing.size + admitted.size).toLong()
                    }
                    assertEquals(2, engines.get())
                    assertEquals(1L, checkNotNull(blocked).release.count)
                    assertTrue(location.published.isEmpty())
                    unowned + crossing + admitted
                } else byteArrayOf()
                val retainedPos = if (failPos) {
                    await { artifact("rtklib-solution.pos")?.isNotEmpty() == true }
                    val prior = checkNotNull(artifact("rtklib-solution.pos"))
                    val generation = ReflectionHelpers.getField<Long>(service, "alarmGeneration")
                    val alarms = ReflectionHelpers.getField<RecordingAlarmController>(service, "alarmController")
                    val marker = AlarmCauseKey(AlarmCategory.POSITION_LOST, "fixture", "after-protocol-stall")
                    service.publishReceiverProtocolStall(RecordingHealthEvent.ReceiverProtocolStalled("ublox", 10_000, 32))
                    assertTrue(alarms.post(AlarmCommand.CauseRaised(generation, marker, "Fixture policy barrier",
                        android.os.SystemClock.elapsedRealtime())))
                    await { alarms.snapshot().activeEpisodes.any { it.id.cause == marker } }
                    assertFalse(alarms.snapshot().activeEpisodes.any { it.id.cause.category == AlarmCategory.RECORDING_INTERRUPTED })
                    assertFalse(state().solutionSavingFailed)
                    alarms.post(AlarmCommand.CauseRecovered(generation, marker, android.os.SystemClock.elapsedRealtime(),
                        announceRecovery = false))
                    io.failWriteArtifact = "rtklib-solution.pos"
                    io.incoming.add(MockRoverEpochsTest.rawx(2300, 2.0))
                    await {
                        service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 3)
                        state().solutionSavingFailed
                    }
                    await { alarms.snapshot().activeEpisodes.any { it.id.cause == RecordingAlarmEvidence.SOLUTION_SAVING } }
                    assertEquals(listOf("rtklib-solution.pos"), state().failedSolutionFiles)
                    assertEquals(RecordingLifecycleState.RECORDING, state().lifecycle)
                    io.incoming.add(MockRoverEpochsTest.rawx(2300, 3.0))
                    await {
                        service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 4)
                        solved.get() >= 3 && state().rtklibFixClass == "RTK_FIXED"
                    }
                    assertTrue(state().solutionSavingFailed)
                    assertEquals(RecordingLifecycleState.RECORDING, state().lifecycle)
                    prior
                } else null
                if (blockPosClose) io.blockCloseArtifact = "rtklib-solution.pos"
                if (blockAlarmEffects) {
                    await {
                        service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 2)
                        val latest = shadowOf(service.application).broadcastIntents.toTypedArray().filterIsInstance<Intent>()
                            .lastOrNull { it.action == RecordingForegroundService.ACTION_STATE &&
                                it.getStringExtra(RecordingForegroundService.EXTRA_STATE_SETUP_SESSION_ID) == sessionId }
                        latest?.getLongExtra(RecordingForegroundService.EXTRA_STATE_RTCM_FRAMES, -1) == 2L
                    }
                }
                service.onStartCommand(if (blockAlarmEffects) helpers.confirmedStopForTest(service)
                    else RecordingForegroundService.fixedBaseStopIntent(service, snapshot.sessionId), 0, 3)
                if (blockPosClose) assertTrue(io.entered.await(5, TimeUnit.SECONDS))
                helpers.awaitStop(service)
                assertEquals(if (switchWhileMockBlocked) 2 else if (solver) 1 else 0, dials.get())
                assertEquals(if (solver) 1 else 0, sockets.maximum.get())
                assertEquals(0, sockets.open.get())
                if (blocked != null) assertEquals(1L, blocked.release.count)
                assertEquals(solver, sink.correctionSeen.get())
                val metadata = JSONObject(String(checkNotNull(artifact("session.json")), Charsets.UTF_8))
                val expectedOutcome = when {
                    failPos -> "CLOSE_FAILED"
                    blockPosClose || blockedOpen != null -> "EVIDENCE_INCOMPLETE"
                    else -> "FINALIZED"
                }
                val actualOutcome = metadata.getString("stopOutcome")
                val diagnostic = if (actualOutcome == "CLOSE_FAILED" && actualOutcome != expectedOutcome) {
                    val journal = org.rtkcollector.app.diagnostics.DiagnosticsStore(service.filesDir)
                    org.rtkcollector.app.diagnostics.RuntimeDiagnostics(journal) { true }.flushForSnapshot()
                    val essential = service.filesDir.resolve("diagnostics/essential").listFiles().orEmpty().filter { it.isFile }
                    val failures = (essential + journal.runtimeFiles()).flatMap { file ->
                        file.useLines { lines -> lines.mapNotNull { line ->
                            runCatching { JSONObject(line) }.getOrNull()?.takeIf {
                                it.optString("message") == "Session artifact close failed."
                            }?.optJSONObject("attributes")?.let {
                                "${it.optString("artifact")}:${it.optString("operation")}:${it.optString("exceptionClass")}"
                            }
                        }.toList() }
                    }
                    "unexpected close failure; journal artifacts=$failures, closed test documents=${io.closedDocuments.sorted()}"
                } else "recording Stop outcome"
                assertEquals(diagnostic, expectedOutcome, actualOutcome)
                if (blockPosClose || blockedOpen != null) {
                    val location = checkNotNull(io.sessionUri)
                    val blockedFile = if (blockPosClose) "rtklib-solution.pos" else checkNotNull(blockedOpen)
                    assertFalse(ActiveRecordingSessionRegistry.isActive(location))
                    assertTrue("receiver-rx.raw" in io.closedDocuments)
                    assertTrue("tx-to-receiver.raw" in io.closedDocuments)
                    assertFalse(blockedFile in io.closedDocuments)
                    assertThrows(IllegalArgumentException::class.java) {
                        ActiveRecordingSessionRegistry.withDestructiveOperation(location, "archive") {
                            fail("A pending writer must prevent archiving")
                        }
                    }
                    if (blockPosClose) {
                        await { !ReflectionHelpers.getField<RecordingStopDispatcher>(service, "stopDispatcher").isBusy }
                        assertFalse(ProcessReceiverConnectionOwnership.isOwned)
                        val next = snapshot.copy(sessionId = UUID.randomUUID().toString(),
                            config = config.copy(storage = config.storage.copy(kind = "APP_PRIVATE", treeUri = null)))
                        val opens = io.successfulOpens.get()
                        try {
                            val token = RecordingSetupBridge.stageStart(next, dial = owner)
                            service.onStartCommand(Intent(RecordingForegroundService.ACTION_START)
                                .putExtra(RecordingForegroundService.EXTRA_SETUP_TOKEN, token), 0, 4)
                            assertEquals("Previous recording files are still finalizing. Wait before pressing Start.", state().lastError)
                            assertEquals(RecordingLifecycleState.FAILED, state().lifecycle)
                            assertNull(RecordingSetupBridge.current())
                            assertNull(RecordingSetupBridge.acceptStart(token))
                            assertEquals(opens, io.successfulOpens.get())
                            assertFalse(ProcessReceiverConnectionOwnership.isOwned)
                        } finally {
                            RecordingSetupBridge.stop(next.sessionId)
                        }
                    }
                    io.release.countDown()
                    await {
                        blockedFile in io.closedDocuments && runCatching {
                            ActiveRecordingSessionRegistry.requireInactive(location, "archive")
                        }.isSuccess
                    }
                    val reopened = JSONObject(String(checkNotNull(artifact("session.json")), Charsets.UTF_8))
                    assertEquals("EVIDENCE_INCOMPLETE", reopened.getString("stopOutcome"))
                    if (blockExtractedRtcmOpen) assertArrayEquals(receiverRtcm, artifact(extractedFile))
                    if (blockCorrectionMirrorOpen) assertArrayEquals(correction, artifact(mirrorFile))
                }
                if (retainedPos != null) assertArrayEquals(retainedPos, artifact("rtklib-solution.pos"))
                for ((name, expected) in mapOf(
                    "receiver-rx.raw" to raw,
                    "correction-segments.jsonl" to (solver && raw),
                    "rtklib-solution.nmea" to (solver && format.nmea),
                    "rtklib-solution.pos" to (solver && format.pos),
                )) {
                    assertEquals(name, expected, artifact(name) != null)
                    if (saf) assertEquals("open attempt for $name", expected, name in io.openedDocuments)
                }
                if (raw) assertArrayEquals(receiver + switchedRx, artifact("receiver-rx.raw"))
                if (solver && raw) {
                    val second = nextCorrection.get()?.let { excludedCorrection + it } ?: byteArrayOf()
                    assertArrayEquals(correction + second, artifact("correction-input.raw"))
                } else if (raw) {
                    // Raw sessions retain the legacy empty correction sidecar, but never fill it without NTRIP.
                    assertEquals(0, artifact("correction-input.raw")?.size ?: 0)
                } else {
                    assertNull(artifact("correction-input.raw"))
                    if (saf) assertFalse("correction-input.raw" in io.openedDocuments)
                }
                if (solver && format.nmea) assertTrue(artifact("rtklib-solution.nmea")?.decodeToString()?.contains("fixture: NMEA solution") == true)
                if (solver && format.pos) assertTrue(artifact("rtklib-solution.pos")?.decodeToString()?.contains("fixture: POS solution") == true)
                val transmitted = io.serialTx.toByteArray()
                assertTrue(transmitted.isNotEmpty()) // Native init and shutdown commands are still sent.
                assertTrue(Rtcm3Extractor(validateCrc = true).accept(transmitted).isEmpty())
                assertArrayEquals(transmitted, artifact("tx-to-receiver.raw"))
                if (blockAlarmEffects) {
                    assertEquals(1L, effectsReleased.count)
                    assertEquals(1, solved.get())
                    assertEquals(2L, service.rtcmFrameCount())
                    assertArrayEquals(correction, sink.correctionBytes.toByteArray())
                    assertArrayEquals(roverObservation, sink.decodedRover.single())
                    assertTrue(checkNotNull(artifact("events.jsonl")).decodeToString().lineSequence().filter { it.isNotBlank() }
                        .map(::JSONObject).any { it.optString("type") == "stop-source" &&
                            it.optString("message") == "CONFIRMED_CONTROL" })
                    effectsReleased.countDown()
                    assertTrue(effectsExited.await(5, TimeUnit.SECONDS))
                    assertFalse("Confirmed Stop must revoke both blocked effects", lateEffect.get())
                }
                if (switchWhileMockBlocked) {
                    val root = directory.toPath()
                    val beforePacking = requireNotNull(verifyIndexedCorrection(root))
                    val archived = SessionArchiveManager.archiveSession(root)
                    val restored = SessionArchiveManager.restoreArchive(archived)
                    val evidence = requireNotNull(verifyIndexedCorrection(restored))
                    val scratch = java.nio.file.Files.createTempDirectory(restored.parent, "verified-rc20-staging-")
                    try {
                        assertEquals(beforePacking.spans, evidence.spans)
                        assertEquals(listOf(1L, 2L), evidence.spans.map { it.generation })
                        val staged = SegmentedReplay.stageRover(evidence.rover, "UBX_RXM_RAWX_SFRBX", evidence.spans, scratch)
                        assertEquals(1L, staged.crossingObservations)
                        for ((index, engine) in listOf(sink, newSink).withIndex()) {
                            val bytes = java.nio.file.Files.readAllBytes(requireNotNull(staged.observations[index]))
                            assertArrayEquals(engine.decodedRover.single(), bytes)
                            val base = ByteArrayOutputStream()
                            SegmentedReplay.stageBase(evidence.corrections, evidence.spans[index], base)
                            assertArrayEquals(engine.correctionBytes.toByteArray(), base.toByteArray())
                        }
                    } finally { scratch.toFile().deleteRecursively() }
                }
            } finally {
                effectsReleased.countDown()
                io.release.countDown()
                allowCorrections.countDown()
                releaseEstablishedConnection.countDown()
                releaseRetryConnection.countDown()
                allowSwitchProof.countDown()
                blocked?.release?.countDown()
                controller.destroy()
                blockedEffects?.close()
                helpers.awaitStop(service)
                RecordingSetupBridge.stop(sessionId)
                RecordingAlarmServiceTest.startupIo = null
                transferDiagnosticsDirectory?.deleteRecursively()
            }
        }
    }

    private fun verifyReceiverOutputReopensAfterVerifierGap(service: RecordingForegroundService,
        helpers: RecordingAlarmServiceTest, io: RecordingAlarmServiceTest.StartupIo, verifyIncident: Boolean = false) {
        val recorder = ReflectionHelpers.getField<RecordingForegroundService.SessionRawRecorder>(service, "activeRecorder")
        val writers = ReflectionHelpers.getField<LiveSolutionWriters>(service, "liveSolutionWriters")
        val rtklib = ReflectionHelpers.getField<RtklibWorker>(service, "rtklibWorker")
        fun state(): RecordingServiceState = ReflectionHelpers.getField(service, "state")
        val nmea = SessionArtifactFile.RECEIVER_SOLUTION_NMEA
        fun offerNavigation(second: Int) {
            MockGpsServiceTest.navPvt(second, "07.038").asList().chunked(64)
                .forEach { io.incoming.add(it.toByteArray()) }
        }
        assertFalse(recorder.savesObservations)
        offerNavigation(19)
        await { (writers.health()[nmea]?.written ?: 0L) > 0L }
        val initialLines = checkNotNull(writers.health()[nmea]).written
        rtklib.stop()
        val receiverRead = ReflectionHelpers.getField<Any>(service, "receiverRead")
        val verification = ReflectionHelpers.getField<ReceiverHandleVerification>(receiverRead, "verification")
        val executor = ReflectionHelpers.getField<java.util.concurrent.ExecutorService>(service, "receiverVerifier")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val injected = AtomicBoolean()
        val timeline = ReflectionHelpers.getField<org.rtkcollector.app.diagnostics.RecoveryEvidenceOwner>(service, "recoveryEvidence")
        val initialAttempt = timeline.current()
        if (verifyIncident) {
            assertTrue(requireNotNull(initialAttempt).has(org.rtkcollector.app.diagnostics.RecoveryStage.FIRST_VALID_STREAM))
            io.beforeOutQueue = {
                if (injected.compareAndSet(false, true)) throw java.io.IOException("test solution retry failure")
            }
        }
        try {
            executor.execute {
                entered.countDown()
                check(release.await(15, TimeUnit.SECONDS))
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            repeat(129) { io.incoming.add(byteArrayOf(0x55)) }
            await { verification.droppedInput() }
            release.countDown()
            executor.submit {}.get(2, TimeUnit.SECONDS)
            io.incoming.add(byteArrayOf(0x55))
            await {
                service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 7)
                nmea.fileName in state().failedSolutionFiles &&
                    (if (verifyIncident) io.successfulOpens.get() >= 3 else io.successfulOpens.get() == 2)
            }
            assertFalse(state().solutionSavingFailed)
            assertEquals(initialLines, checkNotNull(writers.health()[nmea]).written)
            assertSame(recorder, ReflectionHelpers.getField<Any>(service, "activeRecorder"))
            assertSame(writers, ReflectionHelpers.getField<Any>(service, "liveSolutionWriters"))
            val retryAttempt = timeline.current()
            if (verifyIncident) {
                val retry = requireNotNull(retryAttempt)
                val initial = requireNotNull(initialAttempt)
                assertTrue(injected.get())
                assertNotEquals(initial.number, retry.number)
                assertFalse(retry.has(org.rtkcollector.app.diagnostics.RecoveryStage.ALARM_RAISED))
                val alarms = ReflectionHelpers.getField<RecordingAlarmController>(service, "alarmController")
                assertTrue(alarms.snapshot().activeEpisodes.none { it.id.cause == RecordingAlarmEvidence.CONNECTION })
            }
            helpers.armStreamProof(service, io, MockRoverEpochsTest.rawx(2300, 2.0))
            await {
                ReflectionHelpers.getField<Any?>(service, "receiverRead")?.let { it !== receiverRead } == true
            }
            offerNavigation(21)
            await {
                service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 8)
                nmea.fileName !in state().failedSolutionFiles &&
                    (writers.health()[nmea]?.written ?: 0L) > initialLines
            }
            assertFalse(state().solutionSavingFailed)
            if (verifyIncident) {
                val retry = requireNotNull(retryAttempt)
                val initial = requireNotNull(initialAttempt)
                assertSame(retry, timeline.current())
                assertFalse(retry.has(org.rtkcollector.app.diagnostics.RecoveryStage.ALARM_RAISED))
                val diagnostics = ReflectionHelpers.getField<Lazy<RuntimeDiagnostics>>(service, "runtimeDiagnostics\$delegate").value
                assertTrue(diagnostics.flushForSnapshot())
                val store = DiagnosticsStore(service.filesDir)
                val archive = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(service.cacheDir)
                    .exportRuntimeLogs(store, store.status(false, false))
                try {
                    java.util.zip.ZipFile(archive).use { zip ->
                        val jsonl = zip.getInputStream(requireNotNull(zip.getEntry("essential/essential.jsonl")))
                            .bufferedReader().use { it.readText() }
                        val rows = jsonl.lineSequence().filter(String::isNotBlank).map { JSONObject(it) }.toList()
                        val failure = rows.single { it.optString("type") == "usb-reconnect-attempt-failed" &&
                            it.optJSONObject("attributes")?.optString("incidentId") == retry.number.toString() }
                        val first = rows.single { it.optString("type") == "receiver-stream-verified" &&
                            it.optJSONObject("attributes")?.optString("incidentId") == initial.number.toString() }
                        val recovered = rows.single { it.optString("type") == "receiver-stream-verified" &&
                            it.optJSONObject("attributes")?.optString("incidentId") == retry.number.toString() }
                        val owner = failure.getJSONObject("attributes").getString("ownerId")
                        assertEquals(owner, first.getJSONObject("attributes").getString("ownerId"))
                        assertEquals(owner, recovered.getJSONObject("attributes").getString("ownerId"))
                        assertTrue(rows.indexOf(first) < rows.indexOf(failure))
                        assertTrue(rows.indexOf(failure) < rows.indexOf(recovered))
                        assertFalse(rows.any { it.optString("type") == "alarm-connection-lost" })
                        assertFalse(jsonl.contains("test solution retry failure"))
                    }
                } finally { archive.delete() }
            }
            val directory = java.io.File(requireNotNull(state().sessionPath))
            service.onStartCommand(helpers.confirmedStopForTest(service), 0, 9)
            helpers.awaitStop(service)
            assertFalse(directory.resolve("receiver-rx.raw").exists())
            val events = directory.resolve("events.jsonl").readText()
            assertTrue(events.contains("receiver-solution-framing-gap"))
            assertTrue(events.contains("receiver-solution-retry"))
            assertFalse(events.contains("receiver-protocol-stalled"))
        } finally {
            release.countDown()
            if (verifyIncident) io.beforeOutQueue = null
        }
    }

    private fun verifyViableSolverSurvivesVerifierGap(service: RecordingForegroundService,
        helpers: RecordingAlarmServiceTest, io: RecordingAlarmServiceTest.StartupIo,
        sink: M8tPresetSolver, solved: AtomicInteger) {
        val recorder = ReflectionHelpers.getField<RecordingForegroundService.SessionRawRecorder>(service, "activeRecorder")
        val writers = ReflectionHelpers.getField<LiveSolutionWriters>(service, "liveSolutionWriters")
        val worker = ReflectionHelpers.getField<RtklibWorker>(service, "rtklibWorker")
        val receiverRead = ReflectionHelpers.getField<Any>(service, "receiverRead")
        val verification = ReflectionHelpers.getField<ReceiverHandleVerification>(receiverRead, "verification")
        val executor = ReflectionHelpers.getField<java.util.concurrent.ExecutorService>(service, "receiverVerifier")
        val nmea = SessionArtifactFile.RECEIVER_SOLUTION_NMEA
        val pos = SessionArtifactFile.RTKLIB_SOLUTION_POS
        fun state(): RecordingServiceState = ReflectionHelpers.getField(service, "state")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        assertFalse(recorder.savesObservations)
        assertTrue(sink.correctionSeen.get())
        assertTrue(checkNotNull(writers.health()[pos]).usable)
        io.incoming.add(MockRoverEpochsTest.rawx(2300, 1.0))
        await { solved.get() > 0 && (writers.health()[pos]?.written ?: 0L) > 0L }
        val initialSolutions = solved.get()
        val initialPos = checkNotNull(writers.health()[pos]).written
        try {
            executor.execute {
                entered.countDown()
                check(release.await(15, TimeUnit.SECONDS))
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            repeat(129) { io.incoming.add(byteArrayOf(0x55)) }
            await { verification.droppedInput() }
            release.countDown()
            executor.submit {}.get(2, TimeUnit.SECONDS)
            io.incoming.add(byteArrayOf(0x55))
            await { verification.cannotEstablishBoundary() }
            ReflectionHelpers.callInstanceMethod<Unit>(service, "checkReceiverHealth",
                ReflectionHelpers.ClassParameter.from(RecordingForegroundService.SessionRawRecorder::class.java, recorder))
            service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 7)
            assertTrue(nmea.fileName in state().failedSolutionFiles)
            assertFalse(state().solutionSavingFailed)
            assertSame(recorder, ReflectionHelpers.getField<Any>(service, "activeRecorder"))
            assertSame(writers, ReflectionHelpers.getField<Any>(service, "liveSolutionWriters"))
            assertSame(worker, ReflectionHelpers.getField<Any>(service, "rtklibWorker"))
            assertSame(receiverRead, ReflectionHelpers.getField<Any>(service, "receiverRead"))
            assertEquals(1, io.successfulOpens.get())
            io.incoming.add(MockRoverEpochsTest.rawx(2300, 2.0))
            await { solved.get() > initialSolutions && (writers.health()[pos]?.written ?: 0L) > initialPos }
            service.onStartCommand(Intent(RecordingForegroundService.ACTION_QUERY), 0, 8)
            assertEquals(RecordingLifecycleState.RECORDING, state().lifecycle)
            assertTrue(nmea.fileName in state().failedSolutionFiles)
            assertFalse(state().solutionSavingFailed)
            assertTrue(checkNotNull(writers.health()[pos]).usable)
            assertSame(receiverRead, ReflectionHelpers.getField<Any>(service, "receiverRead"))
            assertEquals(1, io.successfulOpens.get())
            val directory = java.io.File(requireNotNull(state().sessionPath))
            service.onStartCommand(helpers.confirmedStopForTest(service), 0, 9)
            helpers.awaitStop(service)
            assertFalse(directory.resolve("receiver-rx.raw").exists())
            val events = directory.resolve("events.jsonl").readText()
            assertTrue(events.contains("receiver-solution-framing-gap"))
            assertFalse(events.contains("receiver-solution-retry"))
            assertFalse(events.contains("receiver-protocol-stalled"))
        } finally {
            release.countDown()
        }
    }

    private class M8tPresetSolver(private val solved: AtomicInteger) : RtklibBackend, RtklibBackendFactory {
        val correctionSeen = AtomicBoolean()
        val roverSeen = AtomicBoolean()
        val decodedRover = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
        val roverInputs = java.util.concurrent.CopyOnWriteArrayList<RtklibInputChunk>()
        val correctionBytes = ByteArrayOutputStream()
        private val framing = UbloxStreamParser()
        @Volatile private var last: RtklibSolutionSnapshot? = null
        override fun create() = this
        override fun start(config: RtklibConfig) = RtklibStartResult.started()
        override fun stop() = Unit
        override fun snapshot() = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING, latestSolution = last)
        override fun feed(chunk: RtklibInputChunk): RtklibNativeOutputBatch {
            if (chunk.streamKind == RtklibInputStreamKind.CORRECTION) {
                correctionBytes.write(chunk.bytes)
                correctionSeen.set(true)
                return RtklibNativeOutputBatch()
            }
            roverInputs.add(chunk)
            val observation = framing.accept(chunk.bytes).singleOrNull { it.kind == "ubx" &&
                it.bytes[2] == 2.toByte() && it.bytes[3] == 0x15.toByte() } ?: return RtklibNativeOutputBatch()
            decodedRover.add(observation.bytes)
            val sequence = solved.incrementAndGet()
            val epoch = MockRoverEpochsTest.gpst(2300, sequence * 1_000L)
            val solution = RtklibSolutionSnapshot(RtklibFixClass.RTK_FIXED, epoch, 50.0 + sequence, 14.0, 300.0,
                horizontalAccuracyM = .15, mockProvenance = RtklibMockProvenance(chunk.mockGeneration ?: 0L, epoch, epoch - 18_000L))
            last = solution
            roverSeen.set(true)
            return RtklibNativeOutputBatch(nmeaLines = listOf("fixture: NMEA solution $sequence"),
                posLines = listOf("fixture: POS solution $sequence"),
                solution = solution)
        }
    }

    private fun runHandover(mode: Handover) {
        val advanceRoverDuringHandshake = mode == Handover.ACCEPT_RETURN
        val now = System.currentTimeMillis()
        val fresh = msm(now)
        val rejected = msm(now - 45_000L)
        val releaseRejected = CountDownLatch(1)
        val candidateHeadersRead = CountDownLatch(1)
        val candidateCanReply = CountDownLatch(if (advanceRoverDuringHandshake) 1 else 0)
        val rejectedSent = CountDownLatch(1)
        val acceptedB = AtomicReference<ByteArray>()
        val sockets = CountedConnector()
        val dialed = java.util.concurrent.LinkedBlockingQueue<String>()
        val firstBaseDials = AtomicInteger()
        val restored = AtomicReference<ByteArray>()
        val rotate = mode == Handover.ROTATED_ROLLBACK
        val passwordA = "test-only-A".takeIf { rotate }
        val passwordB = "test-only-B".takeIf { rotate }
        LoopbackCaster(expectedAuthorization = expectedAuth("user-a", passwordA)) { socket, request ->
            dialed.add(request.split(' ').take(2).joinToString(" "))
            val payload = if (firstBaseDials.incrementAndGet() == 1) fresh
                else msm(maxOf(now + 1, System.currentTimeMillis())).also(restored::set)
            send(socket, payload)
            // Hold the old socket until the client closes it. Restoration uses a new socket to this caster.
            while (socket.getInputStream().read() != -1) Unit
        }.use { a ->
            LoopbackCaster(expectedAuthorization = expectedAuth("user-b", passwordB)) { socket, request ->
                dialed.add(request.split(' ').take(2).joinToString(" "))
                candidateHeadersRead.countDown()
                check(candidateCanReply.await(8, TimeUnit.SECONDS)) { "test did not release candidate handshake" }
                send(socket, rejected)
                rejectedSent.countDown()
                check(releaseRejected.await(12, TimeUnit.SECONDS)) { "test did not release candidate" }
                if (mode == Handover.ACCEPT_RETURN) {
                    val proof = msm(System.currentTimeMillis())
                    acceptedB.set(proof)
                    socket.getOutputStream().apply { write(proof); flush() }
                    while (socket.getInputStream().read() != -1) Unit
                }
            }.use { b ->
                val io = RecordingAlarmServiceTest.StartupIo("rc20-loopback").also { RecordingAlarmServiceTest.startupIo = it }
                val helpers = RecordingAlarmServiceTest()
                val controller = Robolectric.buildService(RecordingForegroundService::class.java).create()
                val service = controller.get()
                ReflectionHelpers.setField(service, "ntripConnector", sockets)
                val diagnosticsSettings = DiagnosticsSettings(service)
                val previousLevel = diagnosticsSettings.level
                diagnosticsSettings.level = DiagnosticLevel.VERBOSE
                val store = ProfileStores(service)
                val base = RecordingSetupBridgeTest.snapshot()
                val casterA = caster("caster", a.port).let {
                    if (rotate) it.copy(username = "user-a", secretId = "test-owner-a") else it
                }
                val casterB = caster("candidate", b.port).let {
                    if (rotate) it.copy(username = "user-b", secretId = "test-owner-b") else it
                }
                val old = NtripMountpointProfile("old-source", "Old", casterA.id, "OLD")
                val next = NtripMountpointProfile("test-source-b", "Candidate", casterB.id, "NEXT")
                val liveSet = RecordingSettingsSet.builtInRoverNtrip().copy(id = base.settingsSetId,
                    name = "Handover settings", isProtected = false,
                    ntripCasterProfileRef = null,
                    ntripMountpointProfileRef = ProfileReference(old.id, old.name))
                val snapshot = base.copy(sessionId = UUID.randomUUID().toString(),
                    config = base.config.copy(ntrip = ActiveNtripConfig.fromProfiles(casterA, old) { passwordA },
                        initCommands = emptyList(), baudSwitchCommands = emptyList(), modeCommands = emptyList(),
                        shutdownCommands = emptyList()))
                val expectedRx = ByteArrayOutputStream()
                fun state(): RecordingServiceState = ReflectionHelpers.getField(service, "state")
                fun receiveBytes(bytes: ByteArray) {
                    expectedRx.write(bytes)
                    // This USB endpoint reports a 64-byte maximum packet size.
                    bytes.asList().chunked(64).forEach { io.incoming.add(it.toByteArray()) }
                    await { state().receiverRxBytes == expectedRx.size().toLong() }
                }
                fun receiveOnUsb(marker: Byte) = receiveBytes(byteArrayOf(marker, 0x62, 0, 0, 13, 10))
                fun receiveRoverClock(utcMillis: Long) {
                    receiveBytes(MockGpsServiceTest.bestnavAtUtc(utcMillis))
                    await {
                        val read = ReflectionHelpers.getField<Any>(service, "receiverRead")
                        ReflectionHelpers.getField<RoverEpoch?>(read, "correctionClock")?.utcMs == utcMillis
                    }
                }
                try {
                    store.saveNtripCasterProfiles(store.ntripCasterProfiles().filterNot {
                        it.id == casterA.id || it.id == casterB.id
                    } + listOf(casterA, casterB))
                    val secretPrefs = service.getSharedPreferences("ntrip-secrets", Context.MODE_PRIVATE)
                    if (rotate) {
                        assertTrue(secretPrefs.edit().putString("${casterA.secretId}.revision", "test-a-1")
                            .putString("${casterB.secretId}.revision", "test-b-1").commit())
                    }
                    if (mode == Handover.ACCEPT_RETURN) {
                        store.saveNtripMountpointProfiles(store.ntripMountpointProfiles() + listOf(old, next))
                        store.saveSettingsSets(store.settingsSets() + liveSet)
                    }
                    val revisionA = requireNotNull(store.casterRevision(casterA.id)) { "Missing source A caster revision" }
                    val ownerA = requireNotNull(store.resolveForDial(revisionA, editorPassword = passwordA)) { "Cannot resolve source A caster" }
                    check(ownerA.matches(snapshot.config.ntrip)) { "Source A caster does not match the test start config" }
                    expectedRx.write(helpers.armStreamProof(service, io))
                    helpers.startWithUsb(service, snapshot, ownerA)
                    await { state().lifecycle == RecordingLifecycleState.RECORDING && state().correctionsActive &&
                        state().correctionInputBytes == fresh.size.toLong() }
                    receiveOnUsb(0x11)
                    // This clock is fresh by receipt, but would reject a current candidate
                    // measurement as too far in the future if frozen at the start of the dial.
                    if (advanceRoverDuringHandshake) receiveRoverClock(System.currentTimeMillis() - 10_000L)
                    val oldRxEnd = expectedRx.size().toLong()
                    fun requestSource(id: String, revision: Long, source: NtripMountpointProfile,
                        caster: NtripCasterProfile, owner: org.rtkcollector.app.profile.CasterDialSnapshot,
                        password: String? = null): SetupPatchRequest {
                        val request = SetupPatchRequest(id, snapshot.sessionId, revision,
                            store.selectionRevision(snapshot.settingsSetId))
                        val token = RecordingSetupBridge.stageSourceUpdate(request, snapshot.settingsSetId,
                            source, caster, password, owner)
                        service.onStartCommand(Intent(RecordingForegroundService.ACTION_UPDATE_NTRIP)
                            .putExtra(RecordingForegroundService.EXTRA_SETUP_TOKEN, token), 0, 2)
                        return request
                    }
                    val ownerB = requireNotNull(store.resolveForDial(requireNotNull(store.casterRevision(casterB.id)),
                        editorPassword = passwordB))
                    val request = requestSource("test-change", 0, next, casterB, ownerB, passwordB)
                    if (advanceRoverDuringHandshake) {
                        await { candidateHeadersRead.count == 0L && service.correctionHandoverPresentation().pending }
                        receiveRoverClock(System.currentTimeMillis())
                        candidateCanReply.countDown()
                    }
                    await { rejectedSent.count == 0L && service.correctionHandoverPresentation().pending }
                    assertEquals(CorrectionHandoverPhase.CHECKING, service.correctionHandoverPresentation().phase)
                    assertFalse(state().correctionsActive)
                    assertEquals(0L, RecordingSetupBridge.current()?.revision)
                    receiveOnUsb(0x22)
                    val candidateProofRx = expectedRx.size().toLong()
                    val recorder = ReflectionHelpers.getField<RecordingForegroundService.SessionRawRecorder>(
                        service, "activeRecorder",
                    )
                    await { recorder.correctionBytesReceived == (fresh.size + rejected.size).toLong() }
                    when (mode) {
                        Handover.REJECT_RESTORE -> {
                            releaseRejected.countDown()
                            await { RecordingSetupBridge.result(request.requestId)?.accepted == false && state().correctionsActive &&
                                state().correctionInputBytes == (fresh.size * 2 + rejected.size).toLong() }
                        }
                        Handover.ACCEPT_RETURN -> {
                            val priorChoice = store.activeSelections(liveSet)
                            val attempts = AtomicInteger()
                            val stagedOrder = CountDownLatch(1)
                            val releaseOrder = CountDownLatch(1)
                            ReflectionHelpers.setField(store, "orderPersistence", DisplayOrderPersistence(
                                service.filesDir.resolve("display-orders.json").toPath(), legacyOrder = { null },
                                sync = { stream ->
                                    stagedOrder.countDown()
                                    check(releaseOrder.await(10, TimeUnit.SECONDS)) { "test did not release display order sync" }
                                    stream.fd.sync()
                                },
                                replace = { _, _ ->
                                    attempts.incrementAndGet()
                                    throw java.io.IOException("Test order replacement is blocked.")
                                },
                            ))
                            val order = checkNotNull(store.displayOrderDraft(DisplayFamily.NTRIP_MOUNTPOINT, OrderViewScope.FULL))
                            assertTrue(order.movable.size >= 2)
                            val save = java.util.concurrent.FutureTask { store.saveDisplayOrder(order, order.movable.reversed()) }
                            Thread(save, "pending-order-sync").apply { isDaemon = true; start() }
                            val cacheDir = java.nio.file.Files.createTempDirectory("pending-switch-cache")
                            val movingCache = CountDownLatch(1)
                            val releaseCache = CountDownLatch(1)
                            val cache = StationCache(cacheDir, install = { _, _ ->
                                movingCache.countDown()
                                check(releaseCache.await(12, TimeUnit.SECONDS))
                                throw java.io.IOException("Test deferred cache rename failed.")
                            }) { key, action -> store.ifCurrentCaster(key, action) == true }
                            val casterRevision = requireNotNull(store.casterRevision(casterB.id))
                            val refresh = java.util.concurrent.FutureTask {
                                cache.replaceIfCurrent(casterRevision, emptyList(), 200L)
                            }
                            Thread(refresh, "pending-cache-rename").apply { isDaemon = true; start() }
                            try {
                                assertTrue(stagedOrder.await(5, TimeUnit.SECONDS))
                                assertTrue(movingCache.await(5, TimeUnit.SECONDS))
                                assertEquals(priorChoice, store.activeSelections(liveSet))
                                assertEquals(request.selectionRevision, store.selectionRevision(liveSet.id))
                                assertNull(RecordingSetupBridge.result(request.requestId))
                                releaseRejected.countDown()
                                await { RecordingSetupBridge.result(request.requestId)?.correctionGeneration == 2L &&
                                    io.serialTx.size() == fresh.size * 2 }
                                assertFalse(save.isDone)
                                assertFalse(refresh.isDone)
                            } finally {
                                releaseOrder.countDown()
                                releaseCache.countDown()
                                try { assertFalse(refresh.get(5, TimeUnit.SECONDS)) }
                                finally { cacheDir.toFile().deleteRecursively() }
                            }
                            assertFalse(save.get(5, TimeUnit.SECONDS))
                            assertEquals(1, attempts.get())
                            assertTrue(store.displayOrders().isEmpty())
                            assertEquals(1L, RecordingSetupBridge.current()?.revision)
                            receiveOnUsb(0x33)
                            // The published receipt can precede release of the handover coordinator.
                            await { ReflectionHelpers.getField<Thread?>(service, "ntripReconnectThread") == null }
                            assertEquals(SelectionChoice.profile(next.id),
                                store.activeSelections(liveSet).activeChoices[ActiveSetupOptionKey.NTRIP_MOUNTPOINT])
                            assertEquals(request.selectionRevision + 1, store.selectionRevision(liveSet.id))
                            val returned = requestSource("test-return", 1, old, casterA, ownerA)
                            await { RecordingSetupBridge.result(returned.requestId)?.correctionGeneration == 3L &&
                                io.serialTx.size() == fresh.size * 3 && state().correctionsActive }
                            assertEquals(2L, RecordingSetupBridge.current()?.revision)
                        }
                        Handover.STOP_WITH_PENDING_PROOF -> {
                            assertNull(RecordingSetupBridge.result(request.requestId))
                            assertEquals(fresh.size, io.serialTx.size())
                            val busyId = "test-busy-private-request"
                            val busy = requestSource(busyId, 0, old, casterA, ownerA, passwordA)
                            val rejectedWhileBusy = requireNotNull(RecordingSetupBridge.result(busy.requestId))
                            assertFalse(rejectedWhileBusy.accepted)
                            requestSource(busyId, 0, old, casterA, ownerA, passwordA)
                            assertEquals(rejectedWhileBusy, RecordingSetupBridge.result(busy.requestId))
                            assertNull(RecordingSetupBridge.result(request.requestId))
                        }
                        Handover.ROTATED_ROLLBACK -> {
                            assertTrue(secretPrefs.edit().putString("${casterA.secretId}.revision", "test-a-2").commit())
                            assertNull(store.resolveForDial(revisionA, editorPassword = passwordA))
                            releaseRejected.countDown()
                            await { RecordingSetupBridge.result(request.requestId)?.accepted == false &&
                                service.correctionHandoverPresentation().phase == CorrectionHandoverPhase.DISCONNECTED &&
                                ReflectionHelpers.getField<Thread?>(service, "ntripReconnectThread") == null }
                            assertFalse(state().correctionsActive)
                            assertEquals(0L, RecordingSetupBridge.current()?.revision)
                            assertEquals(old.id, RecordingSetupBridge.current()?.profileIds?.get(ActiveSetupOptionKey.NTRIP_MOUNTPOINT))
                        }
                    }
                    if (mode != Handover.STOP_WITH_PENDING_PROOF) {
                        if (!rotate) assertNull(service.correctionHandoverPresentation().phase)
                        receiveOnUsb(0x44)
                    }
                    val session = java.nio.file.Paths.get(requireNotNull(state().sessionPath))
                    service.onStartCommand(RecordingForegroundService.fixedBaseStopIntent(service, snapshot.sessionId), 0, 3)
                    helpers.awaitStop(service)
                    val evidence = requireNotNull(verifyIndexedCorrection(session))
                    assertArrayEquals(expectedRx.toByteArray(), evidence.rover.toFile().readBytes())
                    val bProof = acceptedB.get() ?: byteArrayOf()
                    val restoredBytes = restored.get() ?: byteArrayOf()
                    assertArrayEquals(fresh + rejected + bProof + restoredBytes, evidence.corrections.toFile().readBytes())
                    assertArrayEquals(fresh + bProof + restoredBytes, io.serialTx.toByteArray())
                    assertEquals(1, sockets.maximum.get())
                    assertEquals(0, sockets.open.get())
                    val admitted = evidence.spans.filter { it.decision is SegmentDecision.Admit }.map { it.generation }
                    when (mode) {
                        Handover.REJECT_RESTORE -> {
                            assertEquals(listOf(1L, 3L), admitted)
                            assertEquals(SegmentDecision.Reject, evidence.spans[1].decision)
                        }
                        Handover.ACCEPT_RETURN -> {
                            assertEquals(listOf(1L, 2L, 3L), admitted)
                            val decision = evidence.spans[1].decision as SegmentDecision.Admit
                            val bStart = (fresh.size + rejected.size).toLong()
                            assertEquals(listOf(org.rtkcollector.core.session.FrameRange(bStart, bStart + bProof.size)),
                                decision.probeRanges)
                            assertEquals(oldRxEnd, evidence.spans[0].end.rxEnd)
                            assertEquals(candidateProofRx, evidence.spans[1].decisionAt.rxEnd)
                            assertEquals(candidateProofRx + 6L, evidence.spans[1].end.rxEnd)
                        }
                        Handover.STOP_WITH_PENDING_PROOF -> {
                            assertEquals(listOf(1L), admitted)
                            assertEquals(SegmentDecision.Cancel, evidence.spans[1].decision)
                            assertEquals(listOf("GET /OLD", "GET /NEXT"), dialed.toList())
                        }
                        Handover.ROTATED_ROLLBACK -> {
                            assertEquals(listOf(1L), admitted)
                            assertEquals(SegmentDecision.Reject, evidence.spans[1].decision)
                            assertEquals(listOf("GET /OLD", "GET /NEXT"), dialed.toList())
                            assertEquals(1, firstBaseDials.get())
                        }
                    }
                    if (mode == Handover.REJECT_RESTORE || mode == Handover.ACCEPT_RETURN) {
                        assertEquals(listOf("GET /OLD", "GET /NEXT", "GET /OLD"), dialed.toList())
                        assertEquals(evidence.spans.first().sourceRef, evidence.spans.last().sourceRef)
                    }
                    val journal = ReflectionHelpers.getField<Lazy<RuntimeDiagnostics>>(
                        service, "runtimeDiagnostics\$delegate").value
                    assertTrue(journal.flushForSnapshot())
                    val records = DiagnosticsStore(service.filesDir).runtimeFiles()
                        .flatMap { file -> file.readLines().map(::JSONObject) }
                    val switchFailures = records.filter { it.optString("type") == "download-switch-proof-failed" }
                    if (mode == Handover.STOP_WITH_PENDING_PROOF) {
                        val busy = records.filter { it.optString("type") == "live-setup-request-rejected" }
                        assertEquals("Fresh pre-dial rejection needs one diagnostic", 1, busy.size)
                        assertEquals("WARNING", busy.single().getString("severity"))
                        assertFalse(busy.single().toString().contains("test-busy-private-request"))
                        assertFalse(busy.single().toString().contains("switch is already in progress"))
                        assertFalse(records.any { it.optString("repeatedCode") == "live-setup-request-rejected" })

                        val exportRoot = java.nio.file.Files.createTempDirectory("live-setup-busy-export").toFile()
                        try {
                            val diagnosticsStore = DiagnosticsStore(service.filesDir)
                            val archive = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(
                                exportRoot.resolve("export-cache"),
                            ).exportRuntimeLogs(diagnosticsStore, diagnosticsStore.status(false, false))
                            java.util.zip.ZipFile(archive).use { zip ->
                                val exportedJsonl = listOf("essential/essential.jsonl", "runtime/runtime.jsonl")
                                    .mapNotNull { name ->
                                        zip.getEntry(name)?.let { entry ->
                                            zip.getInputStream(entry).bufferedReader().use { it.readText() }
                                        }
                                    }.joinToString("\n")
                                val exportedRecords = exportedJsonl.lineSequence().filter(String::isNotBlank)
                                    .map { JSONObject(it) }.toList()
                                val exportedBusy = exportedRecords.filter {
                                    it.optString("type") == "live-setup-request-rejected"
                                }
                                assertEquals(1, exportedBusy.size)
                                assertEquals("WARNING", exportedBusy.single().getString("severity"))
                                assertFalse(exportedRecords.any {
                                    it.optString("repeatedCode") == "live-setup-request-rejected"
                                })
                                assertFalse(exportedJsonl.contains("test-busy-private-request"))
                            }
                        } finally {
                            exportRoot.deleteRecursively()
                        }
                    }
                    assertEquals(if (mode == Handover.REJECT_RESTORE || mode == Handover.ROTATED_ROLLBACK) 1 else 0,
                        switchFailures.size)
                    for (entry in switchFailures) {
                        assertEquals("WARNING", entry.getString("severity"))
                        val detail = entry.toString()
                        listOf("127.0.0.1", "OLD", "NEXT", "user-b", "test-change", "test-only-").forEach {
                            assertFalse("Switch diagnostic included private connection data", detail.contains(it))
                        }
                    }
                    val text = session.resolve("session.json").toFile().readText()
                    if (rotate) {
                        assertFalse(text.contains(requireNotNull(passwordA)))
                        assertFalse(text.contains(requireNotNull(passwordB)))
                    }
                    val metadata = JSONObject(text)
                    assertEquals("FINALIZED", metadata.getString("stopOutcome"))
                } finally {
                    diagnosticsSettings.level = previousLevel
                    candidateCanReply.countDown()
                    releaseRejected.countDown()
                    controller.destroy()
                    helpers.awaitStop(service)
                    RecordingSetupBridge.stop(snapshot.sessionId)
                    RecordingAlarmServiceTest.startupIo = null
                }
            }
        }
    }

    private fun caster(id: String, port: Int) = NtripCasterProfile(id, id, host = "127.0.0.1", port = port,
        protocolPolicy = "NTRIP_V1_ONLY", transportMode = NtripTransportMode.PLAINTEXT)

    private fun await(explain: () -> String = { "Service did not reach the expected gate" }, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(10)
        }
        if (!condition()) fail(explain())
    }

    private class CountedConnector : NtripSocketConnector {
        private val delegate = JavaNtripSocketConnector()
        val open = AtomicInteger()
        val maximum = AtomicInteger()
        override fun connect(policy: NtripEndpointSecurityPolicy): NtripSocket {
            val socket = delegate.connect(policy)
            maximum.accumulateAndGet(open.incrementAndGet()) { a, b -> maxOf(a, b) }
            val closed = AtomicBoolean()
            return object : NtripSocket by socket {
                override fun close() {
                    socket.close()
                    if (closed.compareAndSet(false, true)) open.decrementAndGet()
                }
            }
        }
    }

    private class LoopbackCaster(private val expectedAuthorization: String? = null,
        private val respond: (Socket, String) -> Unit) : AutoCloseable {
        private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        private val active = AtomicReference<Socket?>()
        private val failure = AtomicReference<Throwable?>()
        val port = server.localPort
        private val worker = Thread({
            try {
                while (!server.isClosed) {
                    server.accept().use { socket ->
                        active.set(socket)
                        socket.soTimeout = 12_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val request = requireNotNull(reader.readLine())
                        var line = reader.readLine()
                        val authorization = mutableListOf<String>()
                        while (!line.isNullOrEmpty()) {
                            if (line.startsWith("Authorization:", ignoreCase = true)) authorization.add(line)
                            line = reader.readLine()
                        }
                        check(authorization == listOfNotNull(expectedAuthorization)) { "Incorrect caster authentication binding." }
                        respond(socket, request)
                    }
                    active.set(null)
                }
            } catch (problem: Throwable) {
                if (!server.isClosed) failure.set(problem)
            }
        }, "test-loopback-caster").apply { isDaemon = true; start() }

        override fun close() {
            server.close()
            active.get()?.close()
            worker.join(2_000)
            assertFalse("Loopback caster remained alive", worker.isAlive)
            failure.get()?.let { throw AssertionError("Loopback caster failed", it) }
        }
    }

    private fun expectedAuth(user: String, password: String?): String? = password?.let {
        "Authorization: Basic " + java.util.Base64.getEncoder().encodeToString("$user:$it".toByteArray(Charsets.UTF_8))
    }

    private fun send(socket: Socket, payload: ByteArray) {
        socket.getOutputStream().apply {
            write("ICY 200 OK\r\n\r\n".toByteArray(Charsets.US_ASCII))
            write(payload)
            flush()
        }
    }

    private fun msm(utc: Long): ByteArray {
        val epoch = Math.floorMod(utc - 315_964_800_000L + 18_000L, 604_800_000L)
        val fields = listOf(12 to 1074L, 12 to 7L, 30 to epoch, 19 to 0L, 64 to Long.MIN_VALUE,
            32 to (1L shl 30), 1 to 1L, 8 to 80L, 10 to 0L, 15 to 5L, 22 to 7L, 4 to 0L, 1 to 0L, 6 to 40L)
        val size = (fields.sumOf { it.first } + 7) / 8
        val frame = ByteArray(size + 6)
        frame[0] = 0xd3.toByte()
        frame[2] = size.toByte()
        var index = 24
        for ((width, value) in fields) for (shift in width - 1 downTo 0) {
            val at = index / 8
            frame[at] = (frame[at].toInt() or (((value ushr shift) and 1L).toInt() shl (7 - index % 8))).toByte()
            index++
        }
        val crc = Rtcm3Extractor.crc24q(frame, frame.size - 3)
        repeat(3) { frame[frame.size - 3 + it] = (crc ushr ((2 - it) * 8)).toByte() }
        return frame
    }
}
