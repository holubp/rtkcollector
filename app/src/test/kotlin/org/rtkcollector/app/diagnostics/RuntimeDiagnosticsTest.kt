package org.rtkcollector.app.diagnostics

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class RuntimeDiagnosticsTest {
    @Test fun optionalTypedDiagnosticsRespectLevelAndNeverEnterTheEssentialJournal() {
        val store = DiagnosticsStore(tempDir.toFile())
        var level = DiagnosticLevel.MINIMAL
        val lanes = mutableListOf<Boolean>()
        val log = RuntimeDiagnostics(store, level = { level }, submit = { essential, task ->
            lanes += essential
            task.run()
        }) { true }
        val event = OperatorDiagnostic(DiagnosticCode.SETTINGS_BACKUP_EXPORT_FAILED, 1, 2,
            DiagnosticSeverity.ERROR, DiagnosticCause.IO, 500L, 500L)
        assertFalse(log.report(event, DiagnosticLevel.VERBOSE))
        assertTrue(lanes.isEmpty())
        level = DiagnosticLevel.VERBOSE
        assertTrue(log.report(event, DiagnosticLevel.VERBOSE))
        assertEquals(listOf(false), lanes)
        assertEquals(0L, store.status(true, false).essentialBytes)
        assertTrue(store.status(true, false).runtimeBytes > 0L)
    }

    @TempDir lateinit var tempDir: Path

    @Test fun `delete retires queued diagnostics across store instances`() {
        val store = DiagnosticsStore(tempDir.toFile())
        val other = DiagnosticsStore(tempDir.toFile())
        val tasks = ArrayDeque<Runnable>()
        val log = RuntimeDiagnostics(store, submit = { _, task -> tasks.addLast(task) }) { true }
        val performance = PerformanceDiagnostics(store, sampleIntervalMillis = 0, submit = { tasks.addLast(it) }) { true }
        val sessionArtifact = tempDir.resolve("receiver-rx.raw").toFile().apply { writeText("receiver bytes") }
        val event = OperatorDiagnostic(DiagnosticCode.USB_RX_STALLED, 1, 1, DiagnosticSeverity.WARNING,
            DiagnosticCause.TIMEOUT, atMs = 1, elapsedMs = 1)
        assertTrue(log.report(event))
        assertTrue(log.report(event.copy(atMs = 2, elapsedMs = 2)))
        log.requestRepeatFlush()
        log.record(RuntimeDiagnosticRecord(3, DiagnosticCategory.APP, "ERROR", "old legacy"))
        performance.recordIfDue(1) { PerformanceDiagnosticSample(1, 1, 2, 3, 4, 5, 6, 7, null) }
        val oldGeneration = store.generation()
        other.deleteDiagnostics()
        assertEquals("receiver bytes", sessionArtifact.readText())
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
        assertEquals(0L, store.status(true, true).essentialBytes)
        assertEquals(0L, store.status(true, true).performanceBytes)
        store.appendEssentialJson("old direct", oldGeneration)
        assertFalse(store.appendDiagnosticBatch(DiagnosticBatch(event, 0, null, null), true, oldGeneration))
        assertEquals(0L, store.status(true, true).essentialBytes)

        assertTrue(log.report(event.copy(atMs = 10, elapsedMs = 10)))
        log.record(RuntimeDiagnosticRecord(11, DiagnosticCategory.APP, "ERROR", "ordinary trace"))
        performance.recordIfDue(2) { PerformanceDiagnosticSample(2, 1, 2, 3, 4, 5, 6, 7, null) }
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
        val lines = tempDir.resolve("diagnostics/essential/essential.jsonl").toFile().readLines()
        assertEquals(2, lines.size)
        assertTrue(lines.any { it.contains("ordinary trace") })
        val typed = JSONObject(lines.single { it.contains("usb-rx-stalled") })
        assertEquals(10L, typed.getLong("timestampMillis"))
        assertTrue(store.status(true, true).performanceBytes > 0)
    }

    @Test fun `reserved old pump writes new generation first without old repeats`() {
        val store = DiagnosticsStore(tempDir.toFile())
        val tasks = ArrayDeque<Runnable>()
        val log = RuntimeDiagnostics(store, submit = { _, task -> tasks.addLast(task) }) { true }
        val event = OperatorDiagnostic(DiagnosticCode.USB_RX_STALLED, 1, 1, DiagnosticSeverity.WARNING,
            DiagnosticCause.TIMEOUT, atMs = 1, elapsedMs = 1)
        assertTrue(log.report(event))
        assertTrue(log.report(event.copy(elapsedMs = 2)))
        DiagnosticsStore(tempDir.toFile()).deleteDiagnostics()
        assertTrue(log.report(event.copy(atMs = 20, elapsedMs = 20)))
        assertEquals(1, tasks.size)
        while (tasks.isNotEmpty()) tasks.removeFirst().run()
        val lines = tempDir.resolve("diagnostics/essential/essential.jsonl").toFile().readLines()
        assertEquals(1, lines.size)
        assertEquals(20L, JSONObject(lines.single()).getLong("timestampMillis"))
        assertEquals(0L, store.status(true, false).summarizedRepeats)
    }

    @Test fun `delete retires a deferred timer pump`() {
        val store = DiagnosticsStore(tempDir.toFile())
        val tasks = java.util.concurrent.LinkedBlockingQueue<Runnable>()
        val log = RuntimeDiagnostics(store, submit = { _, task -> tasks.add(task) }) { true }
        val event = OperatorDiagnostic(DiagnosticCode.USB_RX_STALLED, 1, 1, DiagnosticSeverity.WARNING,
            DiagnosticCause.TIMEOUT, atMs = 1, elapsedMs = 1)
        assertTrue(log.report(event))
        tasks.remove().run()
        assertTrue(log.report(event.copy(elapsedMs = 2)))
        val staleTimerPump = requireNotNull(tasks.poll(DIAGNOSTIC_REPEAT_WINDOW_MS + 5_000, TimeUnit.MILLISECONDS))
        DiagnosticsStore(tempDir.toFile()).deleteDiagnostics()
        staleTimerPump.run()
        assertEquals(0L, store.status(true, false).essentialBytes)
        assertTrue(log.report(event.copy(atMs = 30, elapsedMs = 30)))
        tasks.remove().run()
        val line = tempDir.resolve("diagnostics/essential/essential.jsonl").toFile().readLines().single()
        assertEquals(30L, JSONObject(line).getLong("timestampMillis"))
    }

    @Test fun burstKeepsIndependentFailures() {
        val store = DiagnosticsStore(tempDir.toFile())
        val worker = Executors.newSingleThreadExecutor { Thread(it, "held-diagnostics").apply { isDaemon = true } }
        val releaseWorker = CountDownLatch(1)
        val submissions = AtomicInteger()
        val submit: (Boolean, Runnable) -> Unit = { _, task ->
            submissions.incrementAndGet()
            worker.execute(task)
        }
        val log = RuntimeDiagnostics(store, submit = submit) { true }
        val secondProducer = RuntimeDiagnostics(store, submit = submit) { true }
        val first = OperatorDiagnostic(DiagnosticCode.USB_RX_STALLED, 1, 1,
            DiagnosticSeverity.WARNING, DiagnosticCause.TIMEOUT,
            atMs = System.currentTimeMillis(), elapsedMs = System.nanoTime() / 1_000_000L)
        val storageError = IOException()
        assertNull(storageError.message)
        val producer = FutureTask {
            val admitted = (0L..187L).map { offset ->
                val sink = if (offset % 2L == 0L) log else secondProducer
                sink.report(first.copy(atMs = first.atMs + offset, elapsedMs = first.elapsedMs + offset))
            }
            val otherOwner = log.report(first.copy(owner = 2,
                atMs = first.atMs + 188, elapsedMs = first.elapsedMs + 188))
            log.record(RuntimeDiagnosticRecord(first.atMs + 189, DiagnosticCategory.STORAGE,
                "ERROR", "Storage write failed", failureDiagnosticAttributes(storageError, operation = "write"),
                code = "storage-write-failed", elapsedRealtimeMillis = first.elapsedMs + 189))
            admitted.all { it } && otherOwner
        }
        worker.execute { releaseWorker.await() }
        Thread(producer, "diagnostic-producer").apply { isDaemon = true; start() }
        try {
            val allAdmitted = producer.get(10, TimeUnit.SECONDS)
            val submissionsWhileHeld = submissions.get()
            releaseWorker.countDown()
            assertTrue(allAdmitted, "Both owners and every repeat must be admitted before worker progress")
            assertTrue(submissionsWhileHeld < 187, "Do not submit a worker task for every repeat")
            assertTrue(log.flushForSnapshot())

            val records = store.snapshot(tempDir.resolve("snapshot").toFile(), performance = false)
                .flatMap { (_, file) -> file.readLines().map { JSONObject(it) } }
            val stalls = records.filter { it.optString("type") == "usb-rx-stalled" }
            assertEquals(setOf("1", "2"), stalls.map { it.getJSONObject("attributes").getString("ownerId") }.toSet())
            val storage = records.singleOrNull { it.optString("type") == "storage-write-failed" }
            assertNotNull(storage, "The null-message storage failure must survive the burst")
            assertEquals("java.io.IOException", storage?.getJSONObject("attributes")?.getString("exceptionClass"))
            val status = store.status(true, false)
            assertEquals(187L, status.summarizedRepeats)
            assertEquals(0L, status.droppedRecords)
            assertEquals(0L, status.writeFailures)
        } finally {
            releaseWorker.countDown()
            producer.cancel(true)
            worker.shutdown()
            if (!worker.awaitTermination(10, TimeUnit.SECONDS)) worker.shutdownNow()
        }
    }

    @Test fun `idle journal timer persists repeats without another event or explicit flush`() {
        val store = DiagnosticsStore(tempDir.toFile())
        val summaryWritten = CountDownLatch(1)
        store.observeJournal = object : DiagnosticJournalObserver {
            override fun written(batch: DiagnosticBatch, persisted: Boolean) {
                if (persisted && batch.additional > 0) summaryWritten.countDown()
            }
        }
        val journal = RuntimeDiagnostics(store) { true }
        val first = OperatorDiagnostic(DiagnosticCode.USB_RX_STALLED, 1, 1, DiagnosticSeverity.WARNING,
            DiagnosticCause.TIMEOUT, atMs = System.currentTimeMillis(), elapsedMs = System.nanoTime() / 1_000_000L)
        assertTrue(journal.report(first))
        assertTrue(journal.report(first.copy(elapsedMs = first.elapsedMs + 1)))
        assertTrue(summaryWritten.await(DIAGNOSTIC_REPEAT_WINDOW_MS + 5_000, TimeUnit.MILLISECONDS),
            "The deadline must flush a repeat even if no new diagnostic arrives")
        val status = store.status(true, false)
        assertEquals(1L, status.summarizedRepeats)
        assertEquals(0L, status.droppedRecords)
        assertEquals(0L, status.writeFailures)
    }

    @Test fun `essential journal retains bounded stop request provenance`() {
        val store = DiagnosticsStore(tempDir.toFile())
        val log = RuntimeDiagnostics(store, directWrites = true, level = { DiagnosticLevel.MINIMAL }) { false }
        log.record(RuntimeDiagnosticRecord(1, DiagnosticCategory.SERVICE, "NOTICE", "Stop confirmation: opened",
            attributes = mapOf("controlId" to "home", "ownerId" to "owner", "requestId" to "request",
                "correlationId" to "stop", "password" to "never-export")))
        val value = org.json.JSONObject(tempDir.resolve("diagnostics/essential/essential.jsonl").toFile()
            .readLines().single()).getJSONObject("attributes")
        assertEquals("home", value.getString("controlId"))
        assertEquals("owner", value.getString("ownerId"))
        assertEquals("request", value.getString("requestId"))
        assertEquals("stop", value.getString("correlationId"))
        assertFalse(value.toString().contains("never-export"))
    }

    @Test fun `snapshot timeout does not wait on or multiply held journal work`() {
        val store = DiagnosticsStore(tempDir.toFile())
        val tasks = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        val log = RuntimeDiagnostics(store, submit = { _, task -> tasks.add(task) }) { true }
        val first = OperatorDiagnostic(DiagnosticCode.USB_RX_STALLED, 1, 1, DiagnosticSeverity.WARNING,
            DiagnosticCause.TIMEOUT, atMs = 1, elapsedMs = 1)
        assertTrue(log.report(first))
        assertTrue(log.report(first.copy(elapsedMs = 2)))
        assertFalse(log.flushForSnapshot(timeoutMillis = 0))
        repeat(10) { assertFalse(log.flushForSnapshot(timeoutMillis = 0)) }
        assertEquals(3, tasks.size, "One pump and one marker per journal lane")
        while (true) (tasks.poll() ?: break).run()
        assertEquals(1L, store.status(true, false).summarizedRepeats)
    }

    @Test fun `typed writer submission failure is counted and releases admission`() {
        val store = DiagnosticsStore(tempDir.toFile())
        val log = RuntimeDiagnostics(store, submit = { _, _ -> throw java.util.concurrent.RejectedExecutionException() }) { true }
        val first = OperatorDiagnostic(DiagnosticCode.USB_RX_STALLED, 1, 1, DiagnosticSeverity.WARNING,
            DiagnosticCause.TIMEOUT, atMs = 1, elapsedMs = 1)
        repeat(20) { assertFalse(log.report(first)) }
        val status = store.status(true, false)
        assertEquals(20L, status.writeFailures)
        assertEquals(0L, status.droppedRecords)
        assertEquals(0L, status.summarizedRepeats)
    }

    @Test fun `rejected submissions are isolated and do not leak queue capacity`() {
        val store = DiagnosticsStore(tempDir.toFile())
        val log = RuntimeDiagnostics(store, submit = { _, _ -> throw java.util.concurrent.RejectedExecutionException() }) { true }
        repeat(100) { log.record(RuntimeDiagnosticRecord(1, DiagnosticCategory.APP, "ERROR", "failure")) }
        assertEquals(100, store.status(false, false).writeFailures)
        assertEquals(0, store.status(false, false).droppedRecords)
    }
    @Test fun `minimal errors persist without enabling verbose and debug stays filtered`() {
        val store = DiagnosticsStore(tempDir.toFile())
        var level = DiagnosticLevel.MINIMAL
        val log = RuntimeDiagnostics(store, directWrites = true, level = { level }) { false }
        log.record(RuntimeDiagnosticRecord(1, DiagnosticCategory.APP, "FATAL", "failure"))
        log.record(RuntimeDiagnosticRecord(2, DiagnosticCategory.APP, "INFO", "optional"))
        log.record(RuntimeDiagnosticRecord(3, DiagnosticCategory.APP, "INFO", "debug detail"), DiagnosticLevel.DEBUG)
        assertEquals(0, store.status(false, false).runtimeBytes)
        assertTrue(store.status(false, false).essentialBytes > 0)
        level = DiagnosticLevel.DEBUG
        log.record(RuntimeDiagnosticRecord(4, DiagnosticCategory.APP, "INFO", "debug detail"), DiagnosticLevel.DEBUG)
        assertTrue(store.runtimeFiles().joinToString { it.readText() }.contains("debug detail"))
    }
}
