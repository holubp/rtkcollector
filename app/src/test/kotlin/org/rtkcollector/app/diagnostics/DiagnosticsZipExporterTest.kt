package org.rtkcollector.app.diagnostics

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.zip.ZipFile

class DiagnosticsZipExporterTest {
    @TempDir
    lateinit var tempDir: Path

    @Test fun failedEventWriterRetainsTypedStopSequenceInMinimalZip() {
        val store = DiagnosticsStore(tempDir.resolve("stop-fallback").toFile())
        val log = SessionDiagnostics("38b062d6-c09a-4f4b-b511-cc2dd5381768",
            fallback = store::appendEssentialJson, write = { throw IOException("Private writer path sentinel") })
        val correlation = "e184f276-777d-4c28-9c2a-a699511a8d19"
        val codes = listOf("stop-requested", "stop-contributing-cause", "shutdown-producers-stopped",
            "base-caster-upload-final", "stop-finalized")
        for ((index, code) in codes.withIndex()) {
            val fields = when (index) {
                0 -> mapOf("stopReason" to "USER")
                1 -> mapOf("stopReason" to "WRITER_CLOSE_FAILURE")
                2 -> mapOf("stopReason" to "private-reason-canary")
                3 -> mapOf("state" to "STOPPED", "uploadedBytes" to 1234L, "droppedBytes" to 56L,
                    "bitrateKbps" to 4.5, "rtcmHz" to 1.25, "stopReason" to "private-upload-reason-canary")
                else -> emptyMap()
            }
            assertTrue(log.record(code, "Private event text sentinel", correlationId = correlation,
                critical = true, fields = fields))
        }
        log.seal()
        assertTrue(log.awaitClosed(5_000))
        assertEquals(5L, log.writeFailures)
        val zip = DiagnosticsZipExporter(tempDir.resolve("stop-export").toFile())
            .exportRuntimeLogs(store, store.status(false, false))
        ZipFile(zip).use { opened ->
            val records = opened.getInputStream(opened.getEntry("essential/essential.jsonl")).bufferedReader()
                .use { lines -> lines.readLines().map(::JSONObject) }
            assertEquals(codes, records.map { it.getString("type") })
            assertTrue(records.all { it.getString("correlationId") == correlation })
            assertEquals(listOf("USER", "WRITER_CLOSE_FAILURE"), records.take(2).map { it.getString("stopReason") })
            assertTrue(records.drop(2).none { it.has("stopReason") })
            assertFalse(records.toString().contains("private-upload-reason-canary"))
            val upload = records.single { it.getString("type") == "base-caster-upload-final" }
            assertEquals("STOPPED", upload.getString("state"))
            assertEquals(1234L, upload.getLong("uploadedBytes"))
            assertEquals(56L, upload.getLong("droppedBytes"))
            assertEquals(4.5, upload.getDouble("bitrateKbps"), 0.00001)
            assertEquals(1.25, upload.getDouble("rtcmHz"), 0.00001)
            assertFalse(records.toString().contains("Private"))
            assertFalse(records.toString().contains("private-reason-canary"))
        }
    }

    @Test fun `runtime export preserves known baud stages and safe writer failure classes`() {
        val store = DiagnosticsStore(tempDir.resolve("startup-stages").toFile())
        val stages = listOf("device-baud-switch", "host-baud", "rx-drain")
        stages.forEachIndexed { index, stage ->
            store.appendRuntime(true, RuntimeDiagnosticRecord(
                timestampMillis = index.toLong() + 1,
                category = DiagnosticCategory.SERVICE,
                severity = "NOTICE",
                message = "Receiver startup stage: $stage.",
                attributes = mapOf("stage" to stage, "startupGeneration" to "7",
                    "stageElapsedMillis" to (index * 10).toString()),
                code = "startup-stage",
            ))
        }
        val failureCode = DiagnosticCode.SESSION_ARTIFACT_FAILED.wireCode
        listOf("java.io.IOException", "OtherFailure", "private.ExceptionCanary").forEachIndexed { index, exceptionClass ->
            store.appendRuntime(true, RuntimeDiagnosticRecord(
                timestampMillis = 10L + index,
                category = DiagnosticCategory.STORAGE,
                severity = "ERROR",
                message = "Session artifact close failed.",
                attributes = mapOf("artifact" to "receiver-rx.raw", "operation" to "close",
                    "exceptionClass" to exceptionClass),
                code = failureCode,
            ))
        }

        val archive = DiagnosticsZipExporter(tempDir.resolve("startup-stages-cache").toFile())
            .exportRuntimeLogs(store, store.status(true, false, DiagnosticLevel.MINIMAL))
        ZipFile(archive).use { zip ->
            val records = zip.getInputStream(zip.getEntry("runtime/runtime.jsonl")).bufferedReader()
                .use { lines -> lines.readLines().map(::JSONObject) }
            val startup = records.filter { it.getString("type") == "startup-stage" }
            assertEquals(stages, startup.map { it.getJSONObject("attributes").getString("stage") })
            assertEquals(listOf("startup-stage"), startup.map { it.getString("message") }.distinct())
            val failures = records.filter { it.getString("type") == failureCode }
            assertEquals(3, failures.size)
            assertEquals(listOf("java.io.IOException", "OtherFailure"),
                failures.mapNotNull { it.getJSONObject("attributes").optString("exceptionClass").takeIf(String::isNotEmpty) })
            assertFalse(records.toString().contains("private.ExceptionCanary"))
        }
    }

    @Test
    fun exportDuringBurstAndRotation() {
        val now = 1_767_225_600_000L
        val store = DiagnosticsStore(tempDir.resolve("files").toFile(), maxRuntimeBytes = 1_024, clock = { now })
        val canary = "rc23-private-canary"
        fun append(id: Long, padding: Int) = store.appendRuntime(true, RuntimeDiagnosticRecord(
            id, DiagnosticCategory.NTRIP, "INFO", "password=$canary " + "x".repeat(padding),
        ))
        val incident = OperatorDiagnostic(DiagnosticCode.USB_RX_STALLED, 1, 1, DiagnosticSeverity.WARNING,
            DiagnosticCause.TIMEOUT, atMs = now, elapsedMs = 0)
        fun persistRepeatSummary(additional: Long, firstMs: Long, lastMs: Long) {
            assertTrue(store.appendDiagnosticBatch(DiagnosticBatch(incident, additional, firstMs, lastMs), essential = true))
        }

        append(1, 600)
        store.noteDropped()
        val requestStatus = store.status(true, false)
        val cache = object : File(tempDir.resolve("cache").toString()) {
            private var advancedBurst = false
            override fun getUsableSpace(): Long {
                if (!advancedBurst) {
                    advancedBurst = true
                    // Preflight is before the copy. Model worker progress here
                    // without timing dependencies or Task 06 aggregation internals.
                    append(2, 720)
                    persistRepeatSummary(187, 1, 187)
                    store.noteDropped()
                    store.noteWriteFailure()
                }
                return Long.MAX_VALUE
            }
        }

        val zip = DiagnosticsZipExporter(cache).exportRuntimeLogs(store, requestStatus)
        val atExport = store.status(true, false)
        assertTrue(atExport.runtimeBytes != requestStatus.runtimeBytes)
        append(3, 680)
        persistRepeatSummary(3, 189, 191)
        store.noteDropped()
        store.noteWriteFailure()
        store.deleteDiagnostics()

        ZipFile(zip).use { opened ->
            val entries = opened.entries().asSequence().filterNot { it.isDirectory }.toList()
            val contents = entries.associate { entry ->
                assertFalse(entry.name.contains(canary), entry.name)
                val body = opened.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                assertFalse(body.contains(canary), entry.name)
                entry.name to body
            }
            assertEquals(entries.size, contents.size, "Duplicate entry names")
            fun records(prefix: String) = contents.filterKeys { it.startsWith(prefix) }.values.flatMap { jsonl ->
                assertTrue(jsonl.endsWith("\n"), "Missing final JSONL newline")
                jsonl.trimEnd('\n').lineSequence().map { JSONObject(it) }.toList()
            }
            val runtime = records("runtime/")
            assertEquals(listOf(2L), runtime.map { it.getLong("timestampMillis") })
            val repeats = records("essential/").filter { it.getString("type") == "diagnostic-repeat-summary" }
            assertEquals(1, repeats.size)
            assertEquals(187L, repeats.single().getLong("additional"))
            assertEquals(1L, repeats.single().getLong("firstRepeatMs"))
            assertEquals(187L, repeats.single().getLong("lastRepeatMs"))

            val summary = JSONObject(contents.getValue("diagnostic-summary.json"))
            assertEquals(2L, summary.getLong("droppedRecords"))
            assertEquals(1L, summary.getLong("writeFailures"))
            assertEquals(187L, summary.getLong("summarizedRepeats"))
            assertEquals(190L, store.status(true, false).summarizedRepeats)
            assertEquals(0, summary.getInt("exportOmittedRecords"))
            assertEquals(atExport.runtimeBytes, summary.getLong("runtimeBytes"))
            assertEquals(atExport.essentialBytes, summary.getLong("essentialBytes"))
            assertEquals(contents.keys.count { it.startsWith("runtime/") }, summary.getInt("runtimeFiles"))
        }
    }

    @Test fun `legacy retained logs are sanitized at export without rewriting originals`() {
        val root = tempDir.resolve("legacy").toFile()
        val legacy = root.resolve("diagnostics/runtime/runtime.jsonl")
        checkNotNull(legacy.parentFile).mkdirs()
        val nested = org.json.JSONArray().put(JSONObject().put("USER", "legacy-user-marker"))
        legacy.writeText(JSONObject().put("schemaVersion", 1).put("type", "runtime-diagnostic")
            .put("timestampMillis", 1).put("message",
            JSONObject().put("password", "legacy-secret-marker").toString())
            .put("nested", nested).toString() + "\n{malformed-marker\n" +
            JSONObject().put("message", "large-record-marker" + "x".repeat(17_000)).toString() + "\n" +
            JSONObject().put("message", "\u6e2c".repeat(6_000)).toString() + "\n" +
            "{\"message\":\"first\",\"message\":\"duplicate-marker\"}\n" +
            "{\"message\":\"valid\"} trailing-marker\n" +
            JSONObject().put("schemaVersion", 1).put("type", "stop-source").put("timestampMillis", 2)
                .put("message", "last intact record \u00e9")
                .put("array", org.json.JSONArray().put(true).put(JSONObject.NULL).put(1.25)).toString())
        val store = DiagnosticsStore(root)
        val zip = DiagnosticsZipExporter(tempDir.resolve("cache").toFile()).exportRuntimeLogs(store, store.status(true, false))
        ZipFile(zip).use { opened ->
            val entry = opened.entries().asSequence().first { it.name.startsWith("runtime/") }
            val records = opened.getInputStream(entry).bufferedReader().use { it.readLines().map(::JSONObject) }
            val sanitized = records.first()
            assertEquals("runtime-diagnostic", sanitized.getString("message"))
            assertFalse(sanitized.has("nested"))
            assertFalse(records.toString().contains("legacy-secret-marker"))
            assertFalse(records.toString().contains("legacy-user-marker"))
            assertEquals(List(5) { "diagnostic-export-omission" },
                records.subList(1, 6).map { it.getString("type") })
            assertEquals("stop-source", records.last().getString("message"))
            assertEquals(2L, records.last().getLong("timestampMillis"))
            assertFalse(records.last().has("array"))
            assertEquals(7, records.size)
            val summary = opened.getInputStream(opened.getEntry("diagnostic-summary.json")).bufferedReader()
                .use { JSONObject(it.readText()) }
            assertEquals(5, summary.getInt("exportOmittedRecords"))
        }
        assertTrue(legacy.readText().contains("legacy-secret-marker"))
    }

    @Test fun `minimal export keeps legacy event metadata but never raw payloads or exception paths`() {
        val root = tempDir.resolve("legacy-essential").toFile()
        val store = DiagnosticsStore(root)
        val payload = "0wACAQIDBAU="
        val privatePath = "/storage/emulated/0/RTK/private-path-canary/receiver-rx.raw"
        val legacy = JSONObject().put("schemaVersion", 1)
            .put("sessionId", "10da3dea-45da-4109-aeb7-6d2764cb65f2")
            .put("type", "base-caster-upload-frame-dropped")
            .put("severity", "WARN")
            .put("timestampMillis", 123L)
            .put("elapsedRealtimeMillis", 456L)
            .put("message", "Write failed for $privatePath")
            .put("messageType", 1074).put("frameBytes", 8).put("frameBase64", payload)
            .put("unknownContext", JSONObject().put("rawText", "$payload $privatePath"))
            .toString()
        store.appendEssentialJson(legacy)
        val journal = root.resolve("diagnostics/essential/essential.jsonl")
        val original = journal.readText()
        assertTrue(original.contains(payload))
        val archive = DiagnosticsZipExporter(tempDir.resolve("cache").toFile())
            .exportRuntimeLogs(store, store.status(false, false))
        ZipFile(archive).use { zip ->
            val entry = zip.entries().asSequence().single { it.name.endsWith("/essential.jsonl") }
            val json = zip.getInputStream(entry).bufferedReader().use { JSONObject(it.readText()) }
            assertEquals("base-caster-upload-frame-dropped", json.getString("type"))
            assertEquals(456L, json.getLong("elapsedRealtimeMillis"))
            assertEquals(1074, json.getInt("messageType"))
            assertEquals(8, json.getInt("frameBytes"))
            assertFalse(json.has("frameBase64"))
            assertFalse(json.toString().contains(payload))
            assertFalse(json.toString().contains("private-path-canary"))
            assertFalse(json.has("unknownContext"))
        }
        assertEquals(original, journal.readText())
    }

    @Test fun `runtime debug export keeps typed cause without retained free form details`() {
        val store = DiagnosticsStore(tempDir.resolve("typed-retained").toFile())
        val code = DiagnosticCode.DOWNLOAD_SWITCH_PROOF_FAILED.wireCode
        val canary = "private-path-receiver-capture"
        store.appendRuntime(true, RuntimeDiagnosticRecord(123L, DiagnosticCategory.NTRIP, "WARNING",
            "Could not read /tmp/$canary/session.json",
            attributes = mapOf("ownerId" to "35", "incidentId" to "12", "causeCode" to "REJECTED",
                "task" to canary), code = code))
        val retained = store.runtimeFiles().single()
        val original = retained.readText()
        assertTrue(original.contains(canary))
        val archive = DiagnosticsZipExporter(tempDir.resolve("typed-cache").toFile())
            .exportRuntimeLogs(store, store.status(true, false, DiagnosticLevel.DEBUG))
        ZipFile(archive).use { zip ->
            val record = zip.getInputStream(zip.getEntry("runtime/runtime.jsonl")).bufferedReader()
                .use { JSONObject(it.readText()) }
            assertEquals(code, record.getString("type"))
            assertEquals("35", record.getJSONObject("attributes").getString("ownerId"))
            assertEquals("REJECTED", record.getJSONObject("attributes").getString("causeCode"))
            assertFalse(record.toString().contains(canary))
            assertFalse(record.getJSONObject("attributes").has("task"))
        }
        assertEquals(original, retained.readText())
    }

    @Test fun `minimal ZIP includes typed historical session assessment`() {
        val store = DiagnosticsStore(tempDir.resolve("assessment").toFile())
        val session = "38b062d6-c09a-4f4b-b511-cc2dd5381768"
        RecoveryDiagnostics { store.appendEssential(it) }.record(
            listOf(org.rtkcollector.app.sessions.SessionCompletionAssessment("CLOSE_FAILED",
                "Private session display label", session)),
        )
        val zip = DiagnosticsZipExporter(tempDir.resolve("assessment-cache").toFile())
            .exportRuntimeLogs(store, store.status(false, false))
        ZipFile(zip).use { opened ->
            val record = opened.getInputStream(opened.getEntry("essential/essential.jsonl")).bufferedReader()
                .use { JSONObject(it.readText()) }
            assertEquals("session-recovery-assessed", record.getString("type"))
            assertEquals("CLOSE_FAILED", record.getJSONObject("attributes").getString("reason"))
            assertEquals(session, record.getJSONObject("attributes").getString("sessionId"))
            assertFalse(record.toString().contains("Private session display label"))
        }
    }

    @Test fun `sharing refuses low space before allocating snapshot copies`() {
        val store = DiagnosticsStore(tempDir.resolve("files").toFile())
        store.appendEssential(RuntimeDiagnosticRecord(1, DiagnosticCategory.APP, "NOTICE", "evidence"))
        val cache = object : java.io.File(tempDir.resolve("low-space").toString()) {
            override fun getUsableSpace(): Long = 1
        }
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) {
            DiagnosticsZipExporter(cache).exportRuntimeLogs(store, store.status(false, false))
        }
        org.junit.jupiter.api.Assertions.assertFalse(cache.listFiles().orEmpty().any { it.name.startsWith("diagnostic-snapshot") })
    }
    @Test fun `a recreated exporter cannot delete a recently shared zip`() {
        val store = DiagnosticsStore(tempDir.resolve("files").toFile())
        store.appendEssential(RuntimeDiagnosticRecord(1, DiagnosticCategory.APP, "NOTICE", "evidence"))
        val cache = tempDir.resolve("cache").toFile()
        val zip = DiagnosticsZipExporter(cache).exportRuntimeLogs(store, store.status(false, false))
        DiagnosticsZipExporter(cache).deleteTemporaryShares()
        assertTrue(zip.isFile)
        ZipFile(zip).use { assertTrue(it.entries().hasMoreElements()) }
    }

    @Test fun `share failure after snapshot leaves input intact and allows retry`() {
        val store = DiagnosticsStore(tempDir.resolve("files").toFile())
        store.appendRuntime(true, RuntimeDiagnosticRecord(1, DiagnosticCategory.APP, "WARNING", "Retained evidence"))
        val retained = store.runtimeFiles().single()
        val original = retained.readText()
        val cache = tempDir.resolve("blocked-share").toFile().apply { mkdir() }
        val blocked = cache.resolve("diagnostic-share").apply { writeText("Existing user file") }
        val exporter = DiagnosticsZipExporter(cache)

        assertThrows(IOException::class.java) { exporter.exportRuntimeLogs(store, store.status(true, false)) }
        assertEquals("Existing user file", blocked.readText())
        assertEquals(original, retained.readText())
        assertFalse(cache.listFiles().orEmpty().any { it.name.startsWith("diagnostic-snapshot-") })

        assertTrue(blocked.delete())
        ZipFile(exporter.exportRuntimeLogs(store, store.status(true, false))).use { zip ->
            val entry = zip.entries().asSequence().single { it.name.startsWith("runtime/") }
            val record = JSONObject(zip.getInputStream(entry).bufferedReader().use { it.readText() })
            assertEquals("runtime-diagnostic", record.getString("type"))
            assertEquals(1L, record.getLong("timestampMillis"))
            assertFalse(record.toString().contains("Retained evidence"))
        }
    }

    @Test fun `snapshot copy failure preserves retained logs and counters`() {
        val store = DiagnosticsStore(tempDir.resolve("files").toFile())
        store.appendRuntime(true, RuntimeDiagnosticRecord(1, DiagnosticCategory.APP, "WARNING", "Retained evidence"))
        store.noteDropped()
        val retained = store.runtimeFiles().single()
        val original = retained.readBytes()
        val target = tempDir.resolve("blocked-snapshot").toFile()
        val collision = target.resolve("runtime/runtime.jsonl").apply { mkdirs() }
        collision.resolve("keep").writeText("Unrelated file")
        val status = store.status(true, false)

        assertThrows(IOException::class.java) { store.snapshotWithStatus(target, false, status) }
        assertTrue(original.contentEquals(retained.readBytes()))
        assertEquals("Unrelated file", collision.resolve("keep").readText())
        assertEquals(status, store.status(true, false))

        val (copies, captured) = store.snapshotWithStatus(tempDir.resolve("retry-snapshot").toFile(), false, status)
        store.deleteDiagnostics()
        assertEquals(status, captured)
        assertTrue(original.contentEquals(copies.single().second.readBytes()))
    }

    @Test
    fun `minimal app export contains essential evidence and level without optional logs`() {
        val store = DiagnosticsStore(tempDir.resolve("minimal").toFile())
        store.appendEssential(RuntimeDiagnosticRecord(1, DiagnosticCategory.SERVICE, "NOTICE", "stop accepted",
            code = "stop-source"))
        val zip = DiagnosticsZipExporter(tempDir.resolve("cache").toFile())
            .exportRuntimeLogs(store, store.status(false, false))
        store.deleteDiagnostics()
        ZipFile(zip).use { opened ->
            val essential = opened.entries().asSequence().firstOrNull { it.name.startsWith("essential/") }
            assertTrue(essential != null)
            val record = opened.getInputStream(essential).bufferedReader().use { JSONObject(it.readText()) }
            assertEquals("stop-source", record.getString("type"))
            assertFalse(record.toString().contains("stop accepted"))
            assertTrue(opened.getInputStream(opened.getEntry("diagnostic-summary.json")).bufferedReader()
                .use { it.readText() }.contains("MINIMAL"))
        }
    }

    @Test
    fun `runtime zip contains summary readme and runtime jsonl`() {
        val store = DiagnosticsStore(tempDir.resolve("files").toFile())
        store.appendRuntime(
            enabled = true,
            RuntimeDiagnosticRecord(1, DiagnosticCategory.USB, "FATAL", "USB failed"),
        )
        val exporter = DiagnosticsZipExporter(tempDir.resolve("cache").toFile())

        val zip = exporter.exportRuntimeLogs(store, DiagnosticsStatus(true, false, 10, 0, 1, 0))

        ZipFile(zip).use { opened ->
            val names = opened.entries().asSequence().map { it.name }.toSet()
            assertTrue("diagnostic-summary.json" in names)
            assertTrue("README.txt" in names)
            assertTrue(names.any { it.startsWith("runtime/") && it.endsWith(".jsonl") })
        }
    }
}
