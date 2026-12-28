package org.rtkcollector.app.recording

import android.content.Intent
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
import org.rtkcollector.app.profile.NtripCasterProfile
import org.rtkcollector.app.profile.ActiveNtripConfig
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.ProfileStores
import org.rtkcollector.core.correction.JavaNtripSocketConnector
import org.rtkcollector.core.correction.NtripEndpointSecurityPolicy
import org.rtkcollector.core.correction.NtripSocket
import org.rtkcollector.core.correction.NtripSocketConnector
import org.rtkcollector.core.correction.NtripTransportMode
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.session.SegmentDecision

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [
    RecordingAlarmServiceTest.StartupUsbManagerShadow::class,
    RecordingAlarmServiceTest.StartupUsbConnectionShadow::class,
    RecordingAlarmServiceTest.StartupUsbRequestShadow::class,
])
class Rc20RecordingMatrixTest {
    private enum class Handover { REJECT_RESTORE, ACCEPT_RETURN, STOP_WITH_PENDING_PROOF }

    @Test
    fun rejectedSwitchAndRestorationKeepRawCaptureAndOnePhysicalSocket() = runHandover(Handover.REJECT_RESTORE)

    @Test
    fun acceptedSwitchAndExplicitReturnUseTheirOwnProofRangesAndPhysicalSockets() = runHandover(Handover.ACCEPT_RETURN)

    @Test
    fun stopWhileCandidateWaitsForProofCancelsWithoutRestorationOrRawLoss() = runHandover(Handover.STOP_WITH_PENDING_PROOF)

    private fun runHandover(mode: Handover) {
        val now = System.currentTimeMillis()
        val fresh = msm(now)
        val rejected = msm(now - 45_000L)
        val releaseRejected = CountDownLatch(1)
        val rejectedSent = CountDownLatch(1)
        val acceptedB = AtomicReference<ByteArray>()
        val sockets = CountedConnector()
        val dialed = java.util.concurrent.LinkedBlockingQueue<String>()
        val firstBaseDials = AtomicInteger()
        val restored = AtomicReference<ByteArray>()
        LoopbackCaster { socket, request ->
            dialed.add(request.split(' ').take(2).joinToString(" "))
            val payload = if (firstBaseDials.incrementAndGet() == 1) fresh
                else msm(maxOf(now + 1, System.currentTimeMillis())).also(restored::set)
            send(socket, payload)
            // Hold the old socket until the client closes it. Restoration uses a new socket to this caster.
            while (socket.getInputStream().read() != -1) Unit
        }.use { a ->
            LoopbackCaster { socket, request ->
                dialed.add(request.split(' ').take(2).joinToString(" "))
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
                val store = ProfileStores(service)
                val base = RecordingSetupBridgeTest.snapshot()
                val casterA = caster("caster", a.port)
                val casterB = caster("candidate", b.port)
                val old = NtripMountpointProfile("old-source", "Old", casterA.id, "OLD")
                val next = NtripMountpointProfile("test-source-b", "Candidate", casterB.id, "NEXT")
                val snapshot = base.copy(sessionId = UUID.randomUUID().toString(),
                    config = base.config.copy(ntrip = ActiveNtripConfig.fromProfiles(casterA, old) { null },
                        initCommands = emptyList(), baudSwitchCommands = emptyList(), modeCommands = emptyList(),
                        shutdownCommands = emptyList()))
                val expectedRx = ByteArrayOutputStream()
                fun state(): RecordingServiceState = ReflectionHelpers.getField(service, "state")
                fun receiveOnUsb(marker: Byte) {
                    val bytes = byteArrayOf(marker, 0x62, 0, 0, 13, 10)
                    expectedRx.write(bytes)
                    io.incoming.add(bytes)
                    await { state().receiverRxBytes == expectedRx.size().toLong() }
                }
                try {
                    store.saveNtripCasterProfiles(store.ntripCasterProfiles().filterNot {
                        it.id == casterA.id || it.id == casterB.id
                    } + listOf(casterA, casterB))
                    val revisionA = requireNotNull(store.casterRevision(casterA.id)) { "Missing source A caster revision" }
                    val ownerA = requireNotNull(store.resolveForDial(revisionA)) { "Cannot resolve source A caster" }
                    check(ownerA.matches(snapshot.config.ntrip)) { "Source A caster does not match the test start config" }
                    helpers.startWithUsb(service, snapshot, ownerA)
                    await { state().lifecycle == RecordingLifecycleState.RECORDING && state().correctionsActive &&
                        state().correctionInputBytes == fresh.size.toLong() }
                    receiveOnUsb(0x11)
                    fun requestSource(id: String, revision: Long, source: NtripMountpointProfile,
                        caster: NtripCasterProfile, owner: org.rtkcollector.app.profile.CasterDialSnapshot): SetupPatchRequest {
                        val request = SetupPatchRequest(id, snapshot.sessionId, revision, 0)
                        val token = RecordingSetupBridge.stageSourceUpdate(request, snapshot.settingsSetId,
                            source, caster, null, owner)
                        service.onStartCommand(Intent(RecordingForegroundService.ACTION_UPDATE_NTRIP)
                            .putExtra(RecordingForegroundService.EXTRA_SETUP_TOKEN, token), 0, 2)
                        return request
                    }
                    val ownerB = requireNotNull(store.resolveForDial(requireNotNull(store.casterRevision(casterB.id))))
                    val request = requestSource("test-change", 0, next, casterB, ownerB)
                    await { rejectedSent.count == 0L && state().ntripSwitchPending }
                    assertEquals(CorrectionHandoverPhase.CHECKING, state().ntripHandoverPhase)
                    assertFalse(state().correctionsActive)
                    assertEquals(0L, RecordingSetupBridge.current()?.revision)
                    receiveOnUsb(0x22)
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
                            releaseRejected.countDown()
                            await { RecordingSetupBridge.result(request.requestId)?.correctionGeneration == 2L &&
                                io.serialTx.size() == fresh.size * 2 }
                            assertEquals(1L, RecordingSetupBridge.current()?.revision)
                            receiveOnUsb(0x33)
                            // The published receipt can precede release of the handover coordinator.
                            await { ReflectionHelpers.getField<Thread?>(service, "ntripReconnectThread") == null }
                            val returned = requestSource("test-return", 1, old, casterA, ownerA)
                            await { RecordingSetupBridge.result(returned.requestId)?.correctionGeneration == 3L &&
                                io.serialTx.size() == fresh.size * 3 && state().correctionsActive }
                            assertEquals(2L, RecordingSetupBridge.current()?.revision)
                        }
                        Handover.STOP_WITH_PENDING_PROOF -> {
                            assertNull(RecordingSetupBridge.result(request.requestId))
                            assertEquals(fresh.size, io.serialTx.size())
                        }
                    }
                    if (mode != Handover.STOP_WITH_PENDING_PROOF) {
                        assertNull(state().ntripHandoverPhase)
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
                            assertEquals(6L, evidence.spans[0].end.rxEnd)
                            assertEquals(12L, evidence.spans[1].decisionAt.rxEnd)
                            assertEquals(18L, evidence.spans[1].end.rxEnd)
                        }
                        Handover.STOP_WITH_PENDING_PROOF -> {
                            assertEquals(listOf(1L), admitted)
                            assertEquals(SegmentDecision.Cancel, evidence.spans[1].decision)
                            assertEquals(listOf("GET /OLD", "GET /NEXT"), dialed.toList())
                        }
                    }
                    if (mode != Handover.STOP_WITH_PENDING_PROOF) {
                        assertEquals(listOf("GET /OLD", "GET /NEXT", "GET /OLD"), dialed.toList())
                        assertEquals(evidence.spans.first().sourceRef, evidence.spans.last().sourceRef)
                    }
                    val metadata = JSONObject(session.resolve("session.json").toFile().readText())
                    assertEquals("FINALIZED", metadata.getString("stopOutcome"))
                } finally {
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

    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(10)
        }
        assertTrue("Service did not reach the expected gate", condition())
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

    private class LoopbackCaster(private val respond: (Socket, String) -> Unit) : AutoCloseable {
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
                        while (!line.isNullOrEmpty()) line = reader.readLine()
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
