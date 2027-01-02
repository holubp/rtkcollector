package org.rtkcollector.app.diagnostics

import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class SessionDiagnosticsTest {
    @Test fun oldFailedSessionWritesAloneCannotRecreateAppLog(@TempDir root: Path) {
        val store = DiagnosticsStore(root.toFile())
        lateinit var worker: Runnable
        val log = SessionDiagnostics("failed", startWorker = { worker = it },
            fallbackGeneration = store::generation,
            generationFallback = { line, generation -> store.appendEssentialJson(line, generation) },
            write = { throw java.io.IOException("session failure") })
        assertTrue(log.record("old-event", "old pending"))
        DiagnosticsStore(root.toFile()).deleteDiagnostics()
        log.seal()
        worker.run()
        assertTrue(log.awaitClosed(0))
        assertEquals(0L, store.status(true, false).essentialBytes)
        assertFalse(root.resolve("diagnostics/essential").toFile().exists())
    }

    @Test fun deferredSessionFallbackHonorsDeletionWithoutLosingHealthySessionEvents(@TempDir root: Path) {
        val store = DiagnosticsStore(root.toFile())
        lateinit var worker: Runnable
        val log = SessionDiagnostics("failed", startWorker = { worker = it },
            fallbackGeneration = store::generation,
            generationFallback = { line, generation -> store.appendEssentialJson(line, generation) },
            write = { throw java.io.IOException("session failure") })
        assertTrue(log.record("old-event", "old pending"))
        assertTrue(log.record("usb-rx-stalled", "stall", "WARNING", correlationId = "1"))
        assertTrue(log.record("usb-rx-stalled", "stall", "WARNING", correlationId = "1"))
        DiagnosticsStore(root.toFile()).deleteDiagnostics()
        assertTrue(log.record("usb-rx-stalled", "stall", "WARNING", correlationId = "1"))
        assertTrue(log.record("new-event", "new fallback"))
        log.seal()
        worker.run()
        assertTrue(log.awaitClosed(0))
        val lines = root.resolve("diagnostics/essential/essential.jsonl").toFile().readLines()
        assertEquals(2, lines.size)
        assertFalse(lines.any { it.contains("old pending") })
        assertTrue(lines.any { it.contains("new fallback") })
        val summary = JSONObject(lines.single { it.contains("diagnostic-repeat-summary") })
        assertEquals(1L, summary.getLong("additional"))

        lateinit var healthyWorker: Runnable
        val sessionLines = mutableListOf<String>()
        val healthy = SessionDiagnostics("healthy", startWorker = { healthyWorker = it },
            fallbackGeneration = store::generation,
            generationFallback = { line, generation -> store.appendEssentialJson(line, generation) },
            write = { sessionLines.add(it) })
        assertTrue(healthy.record("healthy-old", "retained in session"))
        DiagnosticsStore(root.toFile()).deleteDiagnostics()
        healthy.seal()
        healthyWorker.run()
        assertTrue(healthy.awaitClosed(0))
        assertTrue(sessionLines.single().contains("retained in session"))
        assertEquals(0L, store.status(true, false).essentialBytes)
    }

    @Test fun saturatedRecoveryClosesTheMatchingStallAndAccountsForItsRepeats() {
        lateinit var worker: Runnable
        val fillerWritten = CountDownLatch(1)
        val records = mutableListOf<JSONObject>()
        val log = SessionDiagnostics("session", capacity = 4, startWorker = { worker = it }, write = {
            val event = JSONObject(it)
            records += event
            if (event.getString("type") == "filler") fillerWritten.countDown()
        })
        fun stalled() = log.record("receiver-rx-stalled", "No bytes", "WARNING", correlationId = "first")
        assertTrue(stalled())
        assertTrue(stalled())
        assertTrue(log.record("filler", "Independent event"))
        assertFalse(log.record("receiver-rx-recovered", "Stream resumed", correlationId = "first"))
        Thread(worker).apply { isDaemon = true; start() }
        try {
            assertTrue(fillerWritten.await(5, TimeUnit.SECONDS))
            assertTrue(stalled(), "Recovery must retire the previous repeat run even at saturation")
        } finally {
            log.seal()
            assertTrue(log.awaitClosed(5_000))
        }
        assertEquals(2, records.count { it.optString("type") == "receiver-rx-stalled" })
        assertEquals(2L, log.droppedRecords, "Unwritten recovery and its detached repeat must both be accounted for")
    }

    @Test fun stopFlushesAppJournalEvenIfSessionJournalHasNoSpace() {
        lateinit var worker: Runnable
        var appFlushRequests = 0
        val log = SessionDiagnostics("session", capacity = 4, startWorker = { worker = it },
            requestAppRepeatFlush = { appFlushRequests++ }, write = {})
        repeat(4) { assertTrue(log.record("terminal-$it", "terminal event", critical = true)) }
        assertFalse(log.record("stop-requested", "Stop requested", critical = true))
        assertEquals(1, appFlushRequests)
        assertTrue(log.hasCriticalLoss)
        log.seal()
        worker.run()
        assertTrue(log.awaitClosed(0))
    }

    @Test fun eventAdmissionKeepsRejectionCountersButExcludesRawFramesAndPrivateProfileFields() {
        val records = mutableListOf<String>()
        val log = SessionDiagnostics("generated-session", write = { records.add(it) })
        val canary = "dGVzdC1wcml2YXRlLXJ0Y20="
        assertTrue(log.record("untrusted-frame-event", "Invalid RTCM frame withheld.", fields = mapOf(
            "frameBase64" to canary, "frameBytes" to 24, "messageType" to 1005, "reason" to "invalid-rtcm-crc",
            "url" to canary, "host" to canary, "mountpoint" to canary, "label" to canary,
            "lastError" to canary, "casterProfileId" to canary, "sourceProfileId" to canary,
        )))
        log.seal()
        assertTrue(log.awaitClosed(5_000))
        val json = org.json.JSONObject(records.single())
        assertEquals(24, json.getInt("frameBytes"))
        assertEquals(1005, json.getInt("messageType"))
        assertFalse(json.toString().contains(canary))
    }

    @Test fun rejectedUploadAuditSerializesOnlyTypedRawReferences() {
        val records = mutableListOf<String>()
        val log = SessionDiagnostics("generated-session", write = { records.add(it) })
        assertTrue(log.record("base-caster-upload-frame-dropped", "Invalid RTCM frame withheld.",
            fields = mapOf("reason" to "invalid-rtcm-crc", "frameBytes" to 24, "messageType" to 1005,
                "rxOffsetBytes" to 4_294_967_296L, "frameBase64" to "0wAA")))
        assertTrue(log.record("base-caster-upload-frame-dropped", "Invalid RTCM frame withheld.",
            fields = mapOf("reason" to "invalid-rtcm-crc", "frameBytes" to 24, "rxOffsetBytes" to null)))
        assertTrue(log.record("different-event", "Not an upload audit.",
            fields = mapOf("rxOffsetBytes" to 12L, "frameBase64" to "0wAA")))
        assertTrue(log.record("base-caster-upload-frame-dropped", "Invalid RTCM frame withheld.",
            fields = mapOf("rxOffsetBytes" to "private-offset-canary")))
        assertTrue(log.record("base-caster-upload-frame-dropped", "Invalid RTCM frame withheld.",
            fields = mapOf("rxOffsetBytes" to -1L)))
        log.seal()
        assertTrue(log.awaitClosed(5_000))
        val entries = records.map(::JSONObject)
        assertTrue(entries.none { it.has("frameBase64") })
        assertEquals(4_294_967_296L, entries[0].getLong("rxOffsetBytes"))
        assertEquals(24, entries[0].getInt("frameBytes"))
        assertEquals(1005, entries[0].getInt("messageType"))
        assertEquals("invalid-rtcm-crc", entries[0].getString("reason"))
        assertTrue(entries[1].has("rxOffsetBytes"))
        assertTrue(entries[1].isNull("rxOffsetBytes"))
        assertFalse(entries[2].has("rxOffsetBytes"))
        assertFalse(entries[3].has("rxOffsetBytes"))
        assertFalse(entries[4].has("rxOffsetBytes"))
        assertFalse(records.any { "private-offset-canary" in it })
    }

    @Test fun `stop control owner and request survive serialized session evidence`() {
        val lines = mutableListOf<String>()
        val log = SessionDiagnostics("session", write = { lines.add(it) })
        log.record("stop-source", "CONFIRMED_CONTROL", correlationId = "stop-id", critical = true,
            fields = mapOf("controlId" to "home", "ownerId" to "session", "requestId" to "request-id", "password" to "never-export"))
        log.seal(); assertTrue(log.awaitClosed(1000))
        val value = JSONObject(lines.single())
        assertEquals("home", value.getString("controlId"))
        assertEquals("session", value.getString("ownerId"))
        assertEquals("request-id", value.getString("requestId"))
        assertEquals("stop-id", value.getString("correlationId"))
        assertFalse(lines.single().contains("never-export"))
    }
    @Test fun `oversized structured messages do not leak secrets through truncated framing`() {
        val lines = mutableListOf<String>()
        val body = "{\"password\":\"oversize-secret-marker\",\"padding\":\"" + "x".repeat(4000) + "\"}"
        val log = SessionDiagnostics("s", write = { lines.add(it) })
        log.record("error", JSONObject().put("body", body).toString())
        log.seal()
        assertTrue(log.awaitClosed(1000))
        assertFalse(lines.single().contains("oversize-secret-marker"))
        assertEquals(1L, JSONObject(lines.single()).optLong("truncatedRecords", -1L))
        assertEquals(0L, log.droppedRecords)
    }

    @Test fun blockedWriterDoesNotDelayProducerAndStopFlushesRepeats() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lines = mutableListOf<String>()
        val log = SessionDiagnostics("s", capacity = 8, write = {
            entered.countDown()
            release.await()
            lines.add(it)
        })
        val producer = FutureTask {
            val repeats = List(187) {
                log.record("usb-rx-stalled", "No bytes", severity = "WARNING", correlationId = "stall-1")
            }
            val stop = log.record("stop-requested", "USER", correlationId = "stop-1", critical = true)
            log.seal()
            repeats.all { it } && stop
        }
        try {
            assertTrue(log.record("usb-rx-stalled", "No bytes", severity = "WARNING", correlationId = "stall-1"))
            assertTrue(entered.await(10, TimeUnit.SECONDS), "Session writer did not reach the held sink")
            Thread(producer, "session-diagnostic-producer").apply { isDaemon = true; start() }
            assertTrue(producer.get(10, TimeUnit.SECONDS), "Repeats and Stop must be accepted while the sink is held")
            assertFalse(log.awaitClosed(0), "Cannot close while the sink is held")
        } finally {
            release.countDown()
            producer.cancel(true)
            log.seal()
            assertTrue(log.awaitClosed(10_000))
        }

        val records = lines.map { JSONObject(it) }
        val stopIndex = records.indexOfFirst { it.getString("type") == "stop-requested" }
        val summaryIndex = records.indexOfFirst { it.optLong("additional") > 0L }
        assertTrue(summaryIndex in 1 until stopIndex, "Expected the repeat summary before Stop")
        assertEquals(187L, records[summaryIndex].getLong("additional"))
        assertEquals(1, records.count { it.optLong("additional") > 0L })
        assertEquals("stop-1", records[stopIndex].getString("correlationId"))
        assertEquals(0L, log.droppedRecords)
        assertEquals(0L, log.writeFailures)
    }
    @Test fun `interrupted drain does not throw or close an active writer`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val log = SessionDiagnostics("s", write = { entered.countDown(); release.await() })
        log.record("start", "start")
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        log.seal()
        try {
            Thread.currentThread().interrupt()
            assertFalse(log.awaitClosed(10))
        } finally { Thread.interrupted(); release.countDown() }
        assertTrue(log.awaitClosed(1000))
    }

    @Test fun `seal drains interleaved incidents without merging uncorrelated milestones`() {
        val lines = mutableListOf<String>()
        val log = SessionDiagnostics("s", write = { lines.add(it) })
        repeat(3) {
            assertTrue(log.record("usb-rx-stalled", "No bytes", "WARNING", correlationId = "one"))
            assertTrue(log.record("usb-rx-stalled", "No bytes", "WARNING", correlationId = "two"))
            assertTrue(log.record("first-verified-frame", "Frame verified"))
        }
        log.seal()
        assertTrue(log.awaitClosed(10_000))
        assertFalse(log.record("usb-rx-stalled", "No bytes", "WARNING", correlationId = "one"))
        val records = lines.map { JSONObject(it) }
        val summaries = records.filter { it.optLong("additional") > 0 }
        assertEquals(mapOf("one" to 2L, "two" to 2L),
            summaries.associate { it.getString("correlationId") to it.getLong("additional") })
        assertEquals(3, records.count { it.getString("type") == "first-verified-frame" })
        assertEquals(4L, log.summarizedRepeats)
        assertEquals(0L, log.droppedRecords)
    }

    @Test fun `minimal events have identity and are delivered off caller thread`() {
        val lines = mutableListOf<String>()
        val caller = Thread.currentThread()
        val log = SessionDiagnostics("s1", write = { assertNotEquals(caller, Thread.currentThread()); synchronized(lines) { lines.add(it) } })
        log.record("session-created", "Started")
        log.record("stop-requested", "USER", correlationId = "stop1", critical = true)
        log.seal()
        assertTrue(log.awaitClosed(1000))
        val event = JSONObject(lines.last())
        assertEquals("s1", event.getString("sessionId"))
        assertEquals("stop1", event.getString("correlationId"))
        assertEquals(1, event.getInt("schemaVersion"))
        assertTrue(event.has("elapsedRealtimeMillis"))
        assertFalse(log.record("late", "must not write"))
    }

    @Test fun `ordinary event saturation reserves stop evidence and reports drops`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lines = mutableListOf<String>()
        val log = SessionDiagnostics("s", capacity = 4, write = {
            entered.countDown(); release.await()
            synchronized(lines) { lines.add(it) }
        })
        try {
            log.record("first", "first")
            assertTrue(entered.await(10, TimeUnit.SECONDS), "Worker failures: ${log.writeFailures}")
            repeat(100) { log.record("ordinary", "repeat $it") }
            assertTrue(log.record("stop-requested", "USER", critical = true))
            log.seal()
            assertFalse(log.awaitClosed(1))
        } finally { release.countDown(); log.seal() }
        assertTrue(log.awaitClosed(10_000))
        assertTrue(log.droppedRecords > 0)
        assertTrue(lines.any { JSONObject(it).getString("type") == "stop-requested" })
    }

    @Test fun `failed event writes do not escape and are observable`() {
        val log = SessionDiagnostics("s", write = { throw java.io.IOException("disk full") })
        log.record("session-created", "Started")
        log.seal()
        assertTrue(log.awaitClosed(1000))
        assertEquals(1, log.writeFailures)
    }
}
