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
    @TempDir lateinit var tempDir: Path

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
