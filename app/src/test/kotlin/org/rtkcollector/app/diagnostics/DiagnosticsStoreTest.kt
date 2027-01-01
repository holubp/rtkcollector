package org.rtkcollector.app.diagnostics

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class DiagnosticsStoreTest {
    @TempDir
    lateinit var tempDir: Path

    @Test fun rejectedRepeatSummaryCountsEveryUnpersistedOccurrence() {
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 128)
        val first = OperatorDiagnostic(DiagnosticCode.USB_RX_STALLED, 1, 1, DiagnosticSeverity.WARNING,
            DiagnosticCause.TIMEOUT, atMs = 1, elapsedMs = 1)
        assertFalse(store.appendDiagnosticBatch(DiagnosticBatch(first, 187, 2, 188), essential = false))
        val status = store.status(true, false)
        assertEquals(187L, status.droppedRecords)
        assertEquals(0L, status.summarizedRepeats)
        assertEquals(0L, status.writeFailures)
    }

    @Test fun clockRollbackCannotEvictTheActiveLogBeforeItsRotatedPredecessor() {
        val now = 1_767_225_600_000L
        val root = tempDir.toFile()
        val runtime = root.resolve("diagnostics/runtime")
        check(runtime.mkdirs())
        val older = runtime.resolve("runtime-1.jsonl")
        val newest = runtime.resolve("runtime.jsonl")
        val row = RuntimeDiagnosticRecord(1, DiagnosticCategory.APP, "INFO", "x".repeat(300)).toJsonLine() + "\n"
        older.writeText(row)
        newest.writeText(row)
        check(older.setLastModified(now))
        check(newest.setLastModified(now - 60_000L))
        val store = DiagnosticsStore(root, clock = { now })
        store.applyRetention(DiagnosticsRetention(newest.length()))
        assertEquals(listOf(newest), store.runtimeFiles())
    }

    @Test fun failedSnapshotCannotDestroyRetainedFiles() {
        val root = tempDir.toFile()
        val store = DiagnosticsStore(root)
        store.appendRuntime(true, RuntimeDiagnosticRecord(1, DiagnosticCategory.APP, "INFO", "retained"))
        val source = store.runtimeFiles().single()
        val expected = source.readText()
        val destination = root.resolve("existing-file").apply { writeText("Do not overwrite") }
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) {
            store.snapshot(destination, performance = false)
        }
        assertEquals(expected, source.readText())
        assertEquals("Do not overwrite", destination.readText())
    }

    @Test
    fun equalTimestampsRetainNewest() {
        val now = 1_767_225_600_000L
        val root = tempDir.toFile()
        val dir = root.resolve("diagnostics/runtime")
        check(dir.mkdirs())
        // Historical rollover files from the 50 MB policy. One whole generation
        // must go after the shrink; lexical order picks -1 before the oldest (-3).
        val names = listOf("runtime-3.jsonl", "runtime-2.jsonl", "runtime-1.jsonl", "runtime.jsonl")
        val rowsPerGeneration = 1_400
        for ((index, name) in names.withIndex()) {
            val file = dir.resolve(name)
            file.bufferedWriter().use { writer ->
                repeat(rowsPerGeneration) { row ->
                    // Payload timestamps can go backward; rotation order cannot.
                    writer.appendLine(RuntimeDiagnosticRecord(
                        ((names.lastIndex - index) * rowsPerGeneration + row).toLong(),
                        DiagnosticCategory.APP, "INFO", "x".repeat(900),
                        elapsedRealtimeMillis = 1,
                    ).toJsonLine())
                }
            }
            check(file.setLastModified(now))
        }
        val sessionEvents = root.resolve("sessions/session-a/events.jsonl")
        check(checkNotNull(sessionEvents.parentFile).mkdirs())
        sessionEvents.writeText("{}\n")
        val store = DiagnosticsStore(root, maxRuntimeBytes = 50_000_000L, clock = { now })
        val filesBefore = store.runtimeFiles()
        assertEquals(setOf(now), filesBefore.map { it.lastModified() }.toSet())
        assertTrue(filesBefore.sumOf { it.length() } in 5_000_001L..50_000_000L)
        assertTrue(filesBefore.filterNot { it.name == names.first() }.sumOf { it.length() } <= 5_000_000L)

        store.applyRetention(DiagnosticsRetention(5_000_000L))

        val filesAfter = store.runtimeFiles()
        val timestamps = filesAfter.flatMap { file ->
            assertTrue(file.readBytes().last() == '\n'.code.toByte(), "Incomplete JSONL in ${file.name}")
            file.useLines { lines -> lines.map { JSONObject(it).getLong("timestampMillis") }.toList() }
        }.sorted()
        assertEquals((0L until 3L * rowsPerGeneration).toList(), timestamps)
        val status = store.status(true, false)
        assertEquals(filesAfter.sumOf { it.length() }, status.runtimeBytes)
        assertTrue(status.runtimeBytes <= 5_000_000L)
        assertEquals(filesAfter.size, status.runtimeFiles)
        assertEquals("{}\n", sessionEvents.readText())
    }

    @Test
    fun essentialOptionalAndPerformanceHaveIndependentCaps() {
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 4_096, maxPerformanceBytes = 1_024,
            clock = { 1_767_225_600_000L })
        repeat(900) { index ->
            store.appendEssential(RuntimeDiagnosticRecord(index.toLong(), DiagnosticCategory.APP, "NOTICE",
                "e".repeat(1_800)))
        }
        val essentialBefore = store.snapshot(tempDir.resolve("before").toFile(), performance = false)
        val firstStatus = store.status(false, false)
        assertTrue(firstStatus.essentialBytes in 1L..1_000_000L)
        assertEquals(0L, firstStatus.runtimeBytes)
        assertEquals(0L, firstStatus.performanceBytes)

        repeat(48) { index ->
            store.appendRuntime(true, RuntimeDiagnosticRecord(index.toLong(), DiagnosticCategory.APP, "INFO", "r".repeat(400)))
            store.appendPerformance(true, PerformanceDiagnosticSample(index.toLong(), 1, 2, 3, 4, 5, 6, 7, null))
        }

        val runtimeSnapshot = store.snapshot(tempDir.resolve("app").toFile(), performance = false)
        val performanceSnapshot = store.snapshot(tempDir.resolve("perf").toFile(), performance = true)
        val status = store.status(true, true)
        assertEquals(firstStatus.essentialBytes, status.essentialBytes)
        assertTrue(status.runtimeBytes in 1L..4_096L)
        assertTrue(status.performanceBytes in 1L..1_024L)
        val (essential, optional) = runtimeSnapshot.partition { it.first.startsWith("essential/") }
        assertTrue(optional.all { it.first.startsWith("runtime/") })
        assertTrue(performanceSnapshot.all { it.first.startsWith("performance/") })
        fun timestampIds(files: List<Pair<String, File>>): List<Long> =
            files.flatMap { (_, copy) ->
                copy.useLines { lines -> lines.map { JSONObject(it).getLong("timestampMillis") }.toList() }
            }.sorted()
        val essentialIds = timestampIds(essentialBefore)
        assertEquals(essentialIds, timestampIds(essential))
        assertFalse(0L in essentialIds)
        assertEquals(899L, essentialIds.last())
        for (files in listOf(optional, performanceSnapshot)) {
            val ids = timestampIds(files)
            assertFalse(0L in ids)
            assertEquals(47L, ids.last())
        }
    }

    @Test
    fun snapshotSurvivesActiveFileReuseAndDeletion() {
        val now = 1_767_225_600_000L
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 1_024, clock = { now })
        fun append(id: Long) = store.appendRuntime(true,
            RuntimeDiagnosticRecord(id, DiagnosticCategory.APP, "INFO", "r".repeat(600)))

        append(1)
        val (_, copiedFile) = store.snapshot(tempDir.resolve("copy").toFile(), performance = false).single()
        val originalContents = store.runtimeFiles().single().readText()
        assertEquals(1L, JSONObject(originalContents.trim()).getLong("timestampMillis"))
        append(2)
        assertTrue(store.runtimeFiles().single().readText() != originalContents)
        assertEquals(originalContents, copiedFile.readText())
        store.deleteDiagnostics()
        assertTrue(store.runtimeFiles().isEmpty())
        assertEquals(originalContents, copiedFile.readText())
    }

    @Test
    fun `rotation uses byte cap with complete json records`() {
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 1024)
        repeat(100) {
            store.appendRuntime(true, RuntimeDiagnosticRecord(it.toLong(), DiagnosticCategory.APP, "INFO", "測定".repeat(1000)))
        }
        assertTrue(store.runtimeFiles().sumOf { it.length() } <= 1024)
        assertEquals(100, store.status(true, false).droppedRecords)
        repeat(100) { store.appendRuntime(true, RuntimeDiagnosticRecord(it.toLong(), DiagnosticCategory.APP, "INFO", "測定".repeat(10))) }
        assertTrue(store.runtimeFiles().isNotEmpty())
        assertTrue(store.runtimeFiles().sumOf { it.length() } <= 1024)
        store.runtimeFiles().forEach { file ->
            file.readLines().forEach { org.json.JSONObject(it) }
        }
    }

    @Test
    fun `essential journal survives optional rotation and snapshot survives deletion`() {
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 1024)
        store.appendEssential(RuntimeDiagnosticRecord(1, DiagnosticCategory.SERVICE, "INFO", "Stop accepted"))
        repeat(50) { store.appendRuntime(true, RuntimeDiagnosticRecord(2, DiagnosticCategory.APP, "INFO", "detail".repeat(30))) }
        val snapshot = store.snapshot(tempDir.resolve("snapshot").toFile(), performance = false)
        store.deleteDiagnostics()
        assertTrue(snapshot.any { it.first.startsWith("essential/") && it.second.readText().contains("Stop accepted") })
    }

    @Test
    fun `reduced cap and age prune optional files without touching sessions`() {
        var now = 1_000L
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 4096, clock = { now })
        repeat(20) { store.appendRuntime(true, RuntimeDiagnosticRecord(1, DiagnosticCategory.APP, "INFO", "detail".repeat(30))) }
        store.applyRetention(DiagnosticsRetention(1024, 1))
        assertTrue(store.runtimeFiles().sumOf { it.length() } <= 1024)
        now += 2 * 86_400_000L
        store.applyRetention(DiagnosticsRetention(1024, 1))
        assertTrue(store.runtimeFiles().isEmpty())
    }

    @Test
    fun `disabled runtime logging writes nothing`() {
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 1024, maxPerformanceBytes = 1024)
        store.appendRuntime(
            enabled = false,
            RuntimeDiagnosticRecord(1, DiagnosticCategory.USB, "FATAL", "USB failed"),
        )

        assertEquals(0, store.status(runtimeEnabled = false, performanceEnabled = false).runtimeBytes)
    }

    @Test
    fun `runtime logging writes jsonl when enabled`() {
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 1024, maxPerformanceBytes = 1024)
        store.appendRuntime(
            enabled = true,
            RuntimeDiagnosticRecord(1, DiagnosticCategory.NTRIP, "DEGRADED", "password=secret"),
        )

        val file = tempDir.resolve("diagnostics/runtime/runtime.jsonl").toFile()
        assertTrue(file.exists())
        assertFalse(file.readText().contains("secret"))
    }

    @Test
    fun `delete removes diagnostics only`() {
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 1024, maxPerformanceBytes = 1024)
        val unrelated = tempDir.resolve("sessions/session-a/receiver-rx.raw").toFile()
        checkNotNull(unrelated.parentFile).mkdirs()
        unrelated.writeText("raw")

        store.appendPerformance(
            enabled = true,
            PerformanceDiagnosticSample(1, 1, 2, 3, 4, 5, 6, 7, null),
        )
        store.deleteDiagnostics()

        assertTrue(unrelated.exists())
        assertEquals(0, store.status(runtimeEnabled = false, performanceEnabled = false).performanceBytes)
    }
}
