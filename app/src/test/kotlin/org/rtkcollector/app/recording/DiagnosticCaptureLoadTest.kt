package org.rtkcollector.app.recording

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.io.TempDir
import org.json.JSONArray
import org.json.JSONObject
import org.rtkcollector.app.diagnostics.DiagnosticCaptureLoadTestObserver
import org.rtkcollector.app.diagnostics.DiagnosticCategory
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticLevel
import org.rtkcollector.app.diagnostics.DiagnosticLoadFixture
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.DiagnosticsStore
import org.rtkcollector.app.diagnostics.DiagnosticsZipExporter
import org.rtkcollector.app.diagnostics.LoadFingerprint
import org.rtkcollector.app.diagnostics.LoadInput
import org.rtkcollector.app.diagnostics.LoadInputKind
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.RuntimeDiagnostics
import org.rtkcollector.app.diagnostics.RuntimeDiagnosticRecord
import org.rtkcollector.core.capture.AsyncAdvisoryFanout
import org.rtkcollector.core.capture.CaptureEventSink
import org.rtkcollector.core.capture.CaptureEvent
import org.rtkcollector.core.capture.CaptureRuntime
import org.rtkcollector.core.capture.RawRecorder
import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.session.SessionMode
import org.rtkcollector.core.session.SessionWriters
import org.rtkcollector.core.transport.SerialTransport
import org.rtkcollector.receiver.unicore.Um980BinaryParser
import org.rtkcollector.receiver.unicore.Um980NmeaExporter
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiagnosticCaptureLoadTest {
    @Test
    @Tag("rc23-timed-load")
    fun hostedPairedLoadReports(@TempDir root: Path) {
        val sha = requireNotNull(System.getenv("RC23_CANDIDATE_SHA"))
        require(sha.matches(Regex("[0-9a-f]{40}")))
        val out = Path.of(requireNotNull(System.getenv("RC23_REPORT_DIR")))
        Files.createDirectories(out)
        check(Files.list(out).use { it.findAny().isEmpty }) { "Performance reports must be fresh" }
        val schedule = DiagnosticLoadFixture.schedule()
        val expected = DiagnosticLoadFixture.expectedStreams(schedule)
        val digest = DiagnosticLoadFixture.scheduleSha256(schedule)
        fun write(name: String, data: JSONObject) {
            Files.write(out.resolve("$name.json"), (data.toString(2) + "\n").toByteArray(Charsets.UTF_8),
                java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)
        }
        write("manifest", JSONObject().put("schema_version", 1).put("candidate_sha", sha)
            .put("schedule_sha256", digest).put("expected_streams", streamJson(expected)))

        val levels = DiagnosticLevel.entries
        for (pair in 1..5) {
            val shift = (pair - 1) % levels.size
            val order = levels.drop(shift) + levels.take(shift)
            for ((position, level) in order.withIndex()) {
                val name = "pair-$pair-${level.wireName()}"
                val trial = runTimed(root.resolve(name), level, schedule)
                assertEquals(expected, trial.streams)
                write(name, trial.json(level, sha, digest).put("pair", pair)
                    .put("run_index", (pair - 1) * levels.size + position + 1))
            }
        }
        for (level in levels) for (fault in Fault.entries) {
            val name = "${fault.wireName}-${level.wireName()}"
            val trial = runFault(root.resolve(name), level, schedule, fault)
            assertEquals(expected, trial.streams)
            write(name, trial.json(level, sha, digest).put("fault", fault.wireName))
        }
    }

    private fun runTimed(root: Path, level: DiagnosticLevel, schedule: List<LoadInput>): LoadResult {
        val captureInputs = schedule.filter { it.kind != LoadInputKind.INCIDENT }
        val diagnosticInputs = schedule.filter { it.kind == LoadInputKind.INCIDENT }
        val recorderDirectory = root.resolve("capture")
        val store = DiagnosticsStore(root.resolve("application").toFile())
        val diagnostics = RuntimeDiagnostics(store, level = { level }) { level != DiagnosticLevel.MINIMAL }
        val meter = HostResourceMeter()
        val worker = Executors.newFixedThreadPool(3)
        val timing = CaptureBoundaryTiming()
        val captureOwner = AtomicLong()
        val diagnosticOwner = AtomicLong()
        val exports = AtomicInteger()
        val accounting = LoadAccounting()
        val observer = DiagnosticCaptureLoadTestObserver(captureOwner, diagnosticOwner) {
            waitForCaptureSchedule(System.nanoTime() + DiagnosticLoadFixture.SINK_DELAY_NS)
        }
        val capture = CaptureProbe(recorderDirectory, timing)
        try {
            // Warm up both production paths, without adding bytes to measured outputs.
            CaptureProbe(root.resolve("warmup")).use { warmup ->
                captureInputs.take(64).forEach(warmup::accept)
            }
            for (event in diagnosticInputs.take(33)) assertTrue(report(diagnostics, event, level, owner = 2))
            assertTrue(diagnostics.flushForSnapshot())
            primeRotation(store, level, root.resolve("application"))
            store.observeJournal = observer
            val start = System.nanoTime() + 200_000_000L
            val raw = worker.submit<Unit> {
                captureOwner.set(Thread.currentThread().id)
                captureInputs.forEach { input ->
                    waitForCaptureSchedule(start + input.relativeNs)
                    capture.accept(input)
                }
            }
            val generated = worker.submit<Unit> {
                diagnosticOwner.set(Thread.currentThread().id)
                diagnosticInputs.forEach { input ->
                    waitForCaptureSchedule(start + input.relativeNs)
                    accounting.offer(input) { report(diagnostics, input, level) }
                }
            }
            val shared = worker.submit<Unit> {
                val exporter = DiagnosticsZipExporter(root.resolve("export").toFile())
                waitForCaptureSchedule(start + 5_000_000_000L)
                check(diagnostics.flushForSnapshot())
                val zip = exporter.exportRuntimeLogs(store, store.status(level != DiagnosticLevel.MINIMAL, false, level))
                ZipFile(zip).use { check(it.getEntry("diagnostic-summary.json") != null) }
                if (System.nanoTime() - start < DiagnosticLoadFixture.DURATION_NS) exports.incrementAndGet()
            }
            waitForCaptureSchedule(start)
            val before = meter.sample()
            waitForCaptureSchedule(start + DiagnosticLoadFixture.DURATION_NS)
            val window = meter.sample().since(before)
            val rotationsInWindow = observer.rotations.get()
            raw.get(8, TimeUnit.SECONDS)
            generated.get(8, TimeUnit.SECONDS)
            shared.get(8, TimeUnit.SECONDS)
            assertTrue(diagnostics.flushForSnapshot())
            val verification = capture.requireCompleteVerification()
            capture.close()
            val delivery = capture.requireCompleteDelivery()
            assertEquals(captureInputs.count { it.kind == LoadInputKind.RX }, timing.appendNs.size)
            assertEquals(timing.appendNs.size - 1, timing.interReadNs.size)
            return LoadResult(streams(recorderDirectory), observer, accounting, timing, window, exports.get(),
                rotationsInWindow, verifiedReceiverBytes = verification, delivery = delivery)
        } finally {
            worker.shutdownNow()
            if (worker.awaitTermination(5, TimeUnit.SECONDS)) capture.close()
            store.observeJournal = null
        }
    }

    private fun primeRotation(store: DiagnosticsStore, level: DiagnosticLevel, files: Path) {
        val essential = level == DiagnosticLevel.MINIMAL
        val active = files.resolve(if (essential) "diagnostics/essential/essential.jsonl" else "diagnostics/runtime/runtime.jsonl")
        val cap = if (essential) 250_000L else 2_500_000L
        val seed = RuntimeDiagnosticRecord(System.currentTimeMillis(), DiagnosticCategory.APP, "INFO",
            "Synthetic retention prefill " + "x".repeat(1_750))
        val seedLength = seed.toJsonLine().toByteArray(Charsets.UTF_8).size + 1
        val current = if (Files.exists(active)) Files.size(active) else 0
        repeat(((cap - current) / seedLength).toInt()) {
            if (essential) store.appendEssential(seed) else store.appendRuntime(true, seed)
        }
        check(Files.size(active) in (cap - seedLength)..cap)
    }

    private enum class Fault(val wireName: String) { OVERLOAD("overload"), STORAGE_FAILURE("storage-failure") }

    private fun runFault(root: Path, level: DiagnosticLevel, schedule: List<LoadInput>, fault: Fault): LoadResult {
        val entered = CountDownLatch(1)
        val held = CountDownLatch(1)
        val capturedWhileHeld = AtomicLong()
        val captureOwner = AtomicLong()
        val diagnosticOwner = AtomicLong()
        val injectedFailures = Semaphore(0)
        val observer = DiagnosticCaptureLoadTestObserver(captureOwner, diagnosticOwner) {
            if (fault == Fault.STORAGE_FAILURE) {
                injectedFailures.release()
                throw IOException("Injected diagnostic storage failure")
            }
            entered.countDown()
            check(held.await(15, TimeUnit.SECONDS)) { "Fault runner did not release journal storage" }
        }
        val store = DiagnosticsStore(root.resolve("application").toFile()).apply { observeJournal = observer }
        val diagnostics = RuntimeDiagnostics(store, level = { level }) { level != DiagnosticLevel.MINIMAL }
        val accounting = LoadAccounting()
        val incidentGroups = schedule.filter { it.kind == LoadInputKind.INCIDENT }.groupBy(LoadInput::incident).values
        val rawPath = root.resolve("capture")
        val worker = Executors.newFixedThreadPool(2)
        try {
            val incidents = worker.submit<Unit> {
                diagnosticOwner.set(Thread.currentThread().id)
                for ((index, group) in incidentGroups.withIndex()) {
                    group.forEach { input -> accounting.offer(input) { report(diagnostics, input, level) } }
                    if (fault == Fault.STORAGE_FAILURE) {
                        // Fixture pacing, outside the measured workload. Do not
                        // overload admission in the disk-failure case.
                        check(injectedFailures.tryAcquire(5, TimeUnit.SECONDS))
                    } else if (index == 0) {
                        check(entered.await(5, TimeUnit.SECONDS))
                    }
                }
            }
            if (fault == Fault.OVERLOAD) assertTrue(entered.await(5, TimeUnit.SECONDS))
            val capture = worker.submit<Unit> {
                captureOwner.set(Thread.currentThread().id)
                CaptureProbe(rawPath) { n -> if (fault == Fault.OVERLOAD && held.count > 0) capturedWhileHeld.addAndGet(n.toLong()) }.use { probe ->
                    schedule.asSequence().filter { it.kind != LoadInputKind.INCIDENT }.forEach(probe::accept)
                }
            }
            capture.get(5, TimeUnit.SECONDS)
            incidents.get(12, TimeUnit.SECONDS)
            held.countDown()
            val drained = diagnostics.flushForSnapshot()
            if (fault == Fault.OVERLOAD) assertTrue(drained)
            return LoadResult(streams(rawPath), observer, accounting, heldBytes = capturedWhileHeld.get())
        } finally {
            held.countDown()
            worker.shutdownNow()
            store.observeJournal = null
        }
    }

    private class LoadAccounting {
        private val seen = hashSetOf<Long>()
        var distinctOverflow = 0L
            private set
        var repeatsOverflow = 0L
            private set

        fun offer(input: LoadInput, report: () -> Boolean) {
            val first = seen.add(input.incident)
            if (!report()) {
                if (first) distinctOverflow++ else repeatsOverflow++
            }
        }
    }

    private data class LoadResult(
        val streams: Map<String, LoadFingerprint>,
        val observer: DiagnosticCaptureLoadTestObserver,
        val accounting: LoadAccounting,
        val timing: CaptureBoundaryTiming? = null,
        val window: HostResourceMeter.Sample? = null,
        val exports: Int = 0,
        val rotations: Int = 0,
        val heldBytes: Long = 0,
        val verifiedReceiverBytes: Long? = null,
        val delivery: DeliveryTiming? = null,
    ) {
        fun json(level: DiagnosticLevel, sha: String, digest: String): JSONObject = JSONObject()
            .put("candidate_sha", sha).put("schedule_sha256", digest).put("level", level.wireName())
            .put("streams", streamJson(streams))
            .put("diagnostic_waits", observer.diagnosticWaits.get())
            .put("diagnostic_stalls", observer.captureSinkEntries.get())
            .put("queue_capacity", observer.capacity.get()).put("queue_high_water", observer.highWater.get())
            .put("distinct_observed", observer.distinctObserved.get()).put("repeats_observed", observer.repeatsObserved.get())
            .put("distinct_overflow", accounting.distinctOverflow).put("repeats_overflow", accounting.repeatsOverflow)
            .put("distinct_write_lost", observer.distinctWriteLost.get()).put("repeats_write_lost", observer.repeatsWriteLost.get())
            .put("rx_bytes_while_sink_held", heldBytes)
            .also { json ->
                if (timing != null && window != null) json.put("warmup_completed", true)
                    .put("scheduled_ns", DiagnosticLoadFixture.DURATION_NS).put("sink_delay_ns", DiagnosticLoadFixture.SINK_DELAY_NS)
                    .put("elapsed_ns", window.wallNs).put("process_cpu_ns", window.cpuNs).put("allocated_bytes", window.allocatedBytes)
                    .put("append_ns", JSONArray(timing.appendNs)).put("inter_read_ns", JSONArray(timing.interReadNs))
                    .put("exports_completed", exports).put("rotations_completed", rotations)
                    .put("verification_checked_receiver_bytes", checkNotNull(verifiedReceiverBytes))
                    .put("expected_live_frames", checkNotNull(delivery).expected)
                    .put("frame_decision_lag_ms", JSONArray(checkNotNull(delivery).decisionMs))
                    .put("frame_delivery_lag_ms", JSONArray(checkNotNull(delivery).deliveryMs))
            }
    }

    @Test
    fun receiverCaptureCompletesWhileJournalStorageIsHeld(@TempDir root: Path) {
        val schedule = DiagnosticLoadFixture.schedule()
        for (level in DiagnosticLevel.entries) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val heldBytes = AtomicLong()
            val store = DiagnosticsStore(root.resolve(level.name).toFile())
            val observer = DiagnosticCaptureLoadTestObserver {
                entered.countDown()
                check(release.await(15, TimeUnit.SECONDS)) { "The capture isolation probe did not release storage" }
            }
            store.observeJournal = observer
            val diagnostics = RuntimeDiagnostics(store, level = { level }) { level != DiagnosticLevel.MINIMAL }
            val directory = root.resolve("${level.name}-capture")
            val executor = Executors.newFixedThreadPool(2)
            val first = schedule.first { it.kind == LoadInputKind.INCIDENT }
            val seen = hashSetOf(first.incident)
            var distinctOverflow = 0L
            var repeatsOverflow = 0L
            try {
                assertTrue(report(diagnostics, first, level))
                assertTrue(entered.await(5, TimeUnit.SECONDS), "The sink never started")
                val offered = executor.submit<Unit> {
                    schedule.asSequence().filter { it.kind == LoadInputKind.INCIDENT && it !== first }.forEach { input ->
                        val distinct = seen.add(input.incident)
                        if (!report(diagnostics, input, level)) {
                            if (distinct) distinctOverflow++ else repeatsOverflow++
                        }
                    }
                }
                val complete = executor.submit<Unit> {
                    CaptureProbe(directory) { size -> if (release.count > 0) heldBytes.addAndGet(size.toLong()) }.use { capture ->
                        schedule.filter { it.kind != LoadInputKind.INCIDENT }.forEach(capture::accept)
                    }
                }
                complete.get(5, TimeUnit.SECONDS)
                offered.get(5, TimeUnit.SECONDS)
                assertTrue(heldBytes.get() > 0, "No RX append was observed during the held write")
                assertEquals(DiagnosticLoadFixture.expectedStreams(schedule), streams(directory))
            } finally {
                release.countDown()
                executor.shutdownNow()
                assertTrue(diagnostics.flushForSnapshot())
                store.observeJournal = null
            }
            assertTrue(distinctOverflow > 0, "The held sink did not saturate diagnostic admission")
            assertTrue(observer.highWater.get() in 1..observer.capacity.get())
            assertEquals(DiagnosticLoadFixture.DISTINCT.toLong(), observer.distinctObserved.get() + distinctOverflow)
            assertEquals(DiagnosticLoadFixture.REPEATS.toLong(), observer.repeatsObserved.get() + repeatsOverflow)
            assertEquals(0L, observer.distinctWriteLost.get() + observer.repeatsWriteLost.get())
        }
    }

    @Test
    fun failedJournalWriteIsCountedWithoutStoppingCapture(@TempDir root: Path) {
        val schedule = DiagnosticLoadFixture.schedule()
        val store = DiagnosticsStore(root.resolve("application").toFile())
        val observer = DiagnosticCaptureLoadTestObserver { throw IOException("Injected diagnostic storage failure") }
        store.observeJournal = observer
        val level = DiagnosticLevel.VERBOSE
        val diagnostics = RuntimeDiagnostics(store, level = { level }) { true }
        val directory = root.resolve("capture")
        val measured = schedule.first { it.kind == LoadInputKind.INCIDENT }
        assertTrue(report(diagnostics, measured, level))
        CaptureProbe(directory).use { capture ->
            schedule.filter { it.kind != LoadInputKind.INCIDENT }.forEach(capture::accept)
        }
        // A flush's return can differ depending on whether the first write had
        // already failed before the barrier. A recorded failure is definitive.
        diagnostics.flushForSnapshot()
        assertTrue(observer.writeLost.await(5, TimeUnit.SECONDS))
        assertEquals(1L, observer.distinctWriteLost.get())
        assertFalse(store.status(true, false).droppedRecords > 0)
        assertEquals(DiagnosticLoadFixture.expectedStreams(schedule), streams(directory))
    }

    @Test
    fun receiverCaptureCompletesWhileItsVerificationWorkerIsHeld(@TempDir root: Path) {
        val schedule = DiagnosticLoadFixture.schedule()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val producer = Executors.newSingleThreadExecutor()
        val probe = CaptureProbe(root, beforeVerificationWork = {
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        })
        try {
            val raw = producer.submit<Unit> {
                schedule.asSequence().filter { it.kind != LoadInputKind.INCIDENT }.forEach(probe::accept)
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            raw.get(5, TimeUnit.SECONDS)
            assertTrue(probe.verificationOverflowed())
        } finally {
            release.countDown()
            producer.shutdownNow()
            check(producer.awaitTermination(5, TimeUnit.SECONDS))
            probe.close()
        }
        assertEquals(DiagnosticLoadFixture.expectedStreams(schedule), streams(root))
    }

    private fun report(diagnostics: RuntimeDiagnostics, input: LoadInput, level: DiagnosticLevel, owner: Long = 1): Boolean =
        diagnostics.report(OperatorDiagnostic(
            DiagnosticCode.SWITCH_REFRESH_CASTER_FAILED, owner, input.incident, DiagnosticSeverity.ERROR,
            DiagnosticCause.TRANSPORT, 1_800_000_000_000L + input.relativeNs / 1_000_000L,
            input.relativeNs / 1_000_000L,
        ), level)

    private fun streams(directory: Path): Map<String, LoadFingerprint> = mapOf(
        "rx" to "receiver-rx.raw", "tx" to "tx-to-receiver.raw", "correction" to "correction-input.raw",
    ).mapValues { (_, name) ->
        val bytes = Files.readAllBytes(directory.resolve(name))
        LoadFingerprint(bytes.size.toLong(), DiagnosticLoadFixture.hex(MessageDigest.getInstance("SHA-256").digest(bytes)))
    }

    private class CaptureProbe(
        path: Path,
        private val timing: CaptureBoundaryTiming? = null,
        beforeVerificationWork: (() -> Unit)? = null,
        onAppend: (Int) -> Unit = {},
    ) : AutoCloseable {
        private var closed = false
        private val writers = SessionWriters.open(path)
        private val events = ConcurrentLinkedQueue<CaptureEvent>()
        private val eventSink = object : CaptureEventSink {
            override fun recordEvent(event: CaptureEvent) { events.add(event) }
        }
        private var next = byteArrayOf()
        private val admission = RoverAdmission()
        private val liveOrigin = Any()
        private val expectedLiveFrames = AtomicInteger()
        private val completedLiveFrames = AtomicInteger()
        private val decisionLag = ConcurrentLinkedQueue<Long>()
        private val deliveryLag = ConcurrentLinkedQueue<Long>()
        private val advisory = if (timing == null) null else AsyncAdvisoryFanout(delegate = {}, eventSink = eventSink)
        private val verificationWorker = Executors.newSingleThreadExecutor()
        private val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05", "OBSVMB COM1 0.5"), SessionMode.ROVER)
        private val verification = ReceiverHandleVerification("um980", 1, admission,
            executor = if (beforeVerificationWork == null) verificationWorker else java.util.concurrent.Executor { task ->
                verificationWorker.execute { beforeVerificationWork(); task.run() }
            }, policy = policy, elapsedMs = { System.nanoTime() / 1_000_000L }, delay = { false },
            onCheckedRead = { read ->
                if (advisory != null && read.lastRead.origin === liveOrigin) {
                    val eligible = read.frames.filter { it.firstRead?.origin === liveOrigin }
                    if (eligible.isNotEmpty()) {
                        val decided = System.nanoTime() / 1_000_000L - read.lastRead.elapsedMs
                        eligible.forEach { decisionLag.add(decided) }
                        advisory.postDecoded(eligible.size, eligible.sumOf { it.record.bytes.size }) {
                            for (frame in eligible) {
                                val bytes = frame.record.bytes
                                when (Um980BinaryParser.messageId(bytes)) {
                                    2118 -> check(Um980NmeaExporter.export(checkNotNull(Um980BinaryParser.parseBestnavb(bytes))).isNotEmpty())
                                    12 -> check(Um980BinaryParser.parseObsvmbObservations(bytes).isNotEmpty())
                                    else -> error("Unexpected frame in the timed receiver fixture")
                                }
                                deliveryLag.add(System.nanoTime() / 1_000_000L - read.lastRead.elapsedMs)
                                completedLiveFrames.incrementAndGet()
                            }
                        }
                    }
                }
            })
        private val proofAttempt = verification.proof.arm(policy)
        private var qualified = false
        private val transport = object : SerialTransport {
            override var isOpen = false
                private set
            override fun open() { isOpen = true }
            override fun close() { isOpen = false }
            override fun readAvailable(maxBytes: Int) = next.also {
                check(it.size <= maxBytes)
                if (it.isNotEmpty()) timing?.readCompleted()
            }
            override fun write(bytes: ByteArray) = Unit
        }
        private val recorder = object : RawRecorder {
            override fun appendReceiverBytes(bytes: ByteArray) {
                val entered = if (timing != null) System.nanoTime() else 0L
                writers.appendReceiverRx(bytes)
                timing?.appendCompleted(entered)
                onAppend(bytes.size)
            }
            override fun appendTransmittedBytes(bytes: ByteArray) = writers.appendTxToReceiver(bytes)
            override fun appendCorrectionInputBytes(bytes: ByteArray) = writers.appendCorrectionInput(bytes)
            override fun close() = writers.close()
        }
        private val capture = CaptureRuntime(transport, recorder, eventSink, rxAdmission = admission, physicalReadGeneration = 1,
            admittedAdvisoryFanout = advisory?.let { fanout -> { data, rx, stamp, received, origin ->
                fanout.accept(data, stamp, origin, received, continuityOrigin = liveOrigin, admission = rx)
            } },
            advisoryOriginBeforeRead = { liveOrigin },
            verificationAttemptBeforeRead = verification::readToken,
            verificationAfterAppend = verification::offer).also { it.open() }

        fun accept(event: LoadInput) {
            when (event.kind) {
                LoadInputKind.RX -> {
                    next = event.bytes
                    if (!qualified && verification.proof.witness(proofAttempt) != null) {
                        qualified = true
                        verification.proof.close()
                    }
                    if (qualified && advisory != null) expectedLiveFrames.incrementAndGet()
                    val received = if (qualified) capture.readOnce(16_384) else capture.readProvisionalOnce(16_384)
                    assertEquals(next.size, received)
                }
                LoadInputKind.TX -> capture.sendToReceiver(event.bytes)
                LoadInputKind.CORRECTION -> capture.injectCorrectionBytes(event.bytes)
                LoadInputKind.INCIDENT -> error("Diagnostics are not owned by the raw capture producer")
            }
        }

        fun requireCompleteVerification(): Long {
            // Wait off the producer and outside the measured interval only.
            val end = admission.observedEnd()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var progress = verification.progress()
            while (progress?.end != end && System.nanoTime() < deadline) {
                Thread.sleep(2L)
                progress = verification.progress()
            }
            check(qualified || verification.proof.witness(proofAttempt) != null) { "Provisional stream never qualified" }
            val checked = checkNotNull(progress) { "Verifier did not check any admitted bytes" }
            check(checked.end == end && checked.validEnd == end && checked.gap == 0L &&
                !verification.droppedInput()) { "Verifier did not check the complete admitted stream" }
            if (advisory != null) {
                while (completedLiveFrames.get() < expectedLiveFrames.get() && System.nanoTime() < deadline) Thread.sleep(2L)
                check(completedLiveFrames.get() == expectedLiveFrames.get()) { "Live frame delivery was incomplete" }
            }
            return end
        }

        fun requireCompleteDelivery(): DeliveryTiming {
            val expected = expectedLiveFrames.get()
            check(expected > 0 && decisionLag.size == expected && deliveryLag.size == expected)
            return DeliveryTiming(expected, decisionLag.toList(), deliveryLag.toList())
        }

        fun verificationOverflowed(): Boolean = verification.droppedInput()

        override fun close() {
            if (closed) return
            closed = true
            try { capture.close() } finally {
                verification.close()
                verificationWorker.shutdown()
                if (!verificationWorker.awaitTermination(5, TimeUnit.SECONDS)) verificationWorker.shutdownNow()
                advisory?.close()
            }
            assertTrue(events.isEmpty(), "Unexpected capture errors: ${events.map(CaptureEvent::type)}")
        }
    }

    private data class DeliveryTiming(val expected: Int, val decisionMs: List<Long>, val deliveryMs: List<Long>)

    private companion object {
        fun DiagnosticLevel.wireName() = name.lowercase(java.util.Locale.ROOT)

        fun streamJson(streams: Map<String, LoadFingerprint>): JSONObject = JSONObject().also { json ->
            streams.forEach { (name, value) ->
                json.put(name, JSONObject().put("length", value.length).put("sha256", value.sha256))
            }
        }
    }
}
