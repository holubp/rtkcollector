package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.json.JSONObject
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticLevel
import org.rtkcollector.app.diagnostics.DiagnosticsStore
import org.rtkcollector.app.diagnostics.DiagnosticsZipExporter
import org.rtkcollector.app.diagnostics.NotificationDiagnostics
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.RuntimeDiagnostics
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

class RecordingNotificationDeliveryTest {
    @TempDir lateinit var directory: Path

    @Test fun `notification diagnostics retry sink refusal without duplicating an accepted incident`() {
        val attempts = mutableListOf<OperatorDiagnostic>()
        val journal = NotificationDiagnostics { event ->
            attempts += event
            when (attempts.size) {
                1 -> false
                2 -> throw IllegalStateException("private sink error")
                else -> true
            }
        }
        fun failure() = journal.failed(1, 7L, DiagnosticCode.ALARM_NOTIFICATIONS_BLOCKED, DiagnosticCause.PERMISSION)
        repeat(5) { failure() }
        assertEquals(3, attempts.size)
        assertTrue(attempts.take(3).all { it === attempts.first() })
        journal.recovered(1)
        failure()
        failure()
        assertEquals(4, attempts.size)
        assertNotEquals(attempts.first().incident, attempts.last().incident)
    }

    @Test fun `async notification failures have one safe exported event per incident without an activity`() {
        val store = DiagnosticsStore(directory.resolve("files").toFile())
        val runtime = RuntimeDiagnostics(store) { true }
        val journal = NotificationDiagnostics { runtime.report(it, DiagnosticLevel.VERBOSE) }
        val delivered = LinkedBlockingQueue<Long>()
        val canary = "private-path password=never-in-log"
        RecordingNotificationDelivery(journal) { update ->
            delivered.add(update.revision)
            if (update.revision in setOf(1L, 2L, 4L)) throw SecurityException(canary)
        }.use { delivery ->
            for (revision in 1L..5L) {
                delivery.offer(RecordingNotificationUpdate(1, revision, if (revision == 5L) null else canary))
                assertEquals(revision, delivered.poll(5, TimeUnit.SECONDS))
            }
            assertTrue(runtime.flushForSnapshot())
        }
        val file = DiagnosticsZipExporter(directory.resolve("cache").toFile())
            .exportRuntimeLogs(store, store.status(true, false))
        val records = ZipFile(file).use { zip ->
            zip.getInputStream(zip.getEntry("runtime/runtime.jsonl")).bufferedReader().useLines { lines ->
                lines.map(::JSONObject).toList()
            }
        }
        assertEquals(2, records.size, "Repeated updates and later recovery must keep independent failure episodes")
        for (record in records) {
            assertEquals(DiagnosticCode.RECORDING_NOTIFICATION_DELIVERY_FAILED.wireCode, record.getString("type"))
            assertEquals("PERMISSION", record.getJSONObject("attributes").getString("causeCode"))
            assertFalse(record.toString().contains(canary))
        }
    }

    @Test fun `worker startup failure is disclosed without attempting delivery on the caller`() {
        val events = mutableListOf<org.rtkcollector.app.diagnostics.OperatorDiagnostic>()
        val journal = NotificationDiagnostics { events.add(it) }
        RecordingNotificationDelivery(journal, startWorker = { throw IllegalStateException("private startup") }) {
            fail<Unit>("Failed notification worker must not handle an update inline")
        }.use { delivery -> delivery.offer(RecordingNotificationUpdate(1, 1, "private status")) }
        val event = events.single()
        assertEquals(DiagnosticCode.RECORDING_NOTIFICATION_DELIVERY_FAILED, event.code)
        assertEquals("UNAVAILABLE", event.cause.name)
        assertFalse(event.toRecord().toJsonLine().contains("private"))
    }

    @Test fun `destroyed service cannot resurrect its notification with a late higher revision`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val settled = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<String?>()
        val delivery = RecordingNotificationDelivery { update ->
            if (update.text == "in flight") { entered.countDown(); release.await() }
            delivered.add(update.text)
            if (update.text != "in flight") settled.countDown()
        }
        try {
            delivery.offer(RecordingNotificationUpdate(1, 1, "in flight"))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            delivery.retire(1)
            delivery.offer(RecordingNotificationUpdate(1, Long.MAX_VALUE, "late stale recording"))
            release.countDown()
            assertTrue(settled.await(10, TimeUnit.SECONDS))
            assertEquals(listOf("in flight", null), delivered.toList())
        } finally { release.countDown(); delivery.close() }
    }

    @Test fun `blocked notify does not block receiver append or finalization and Stop reconciles late delivery`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val cleared = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<String?>()
        val delivery = RecordingNotificationDelivery { update ->
            if (update.text == "recording") { entered.countDown(); release.await() }
            delivered.add(update.text)
            if (update.text == null) cleared.countDown()
        }
        val writers = PathRecordingSessionWriters.open(directory)
        try {
            delivery.offer(RecordingNotificationUpdate(1, 1, "recording"))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            val bytes = ByteArray(16_384) { it.toByte() }
            writers.appendReceiverRx(bytes)
            delivery.offer(RecordingNotificationUpdate(1, 2, null))
            assertTrue(closeRecordingSessionWriters(writers, null).closeReport.issues.isEmpty())
            assertEquals(1L, release.count)
            assertArrayEquals(bytes, Files.readAllBytes(directory.resolve("receiver-rx.raw")))
            release.countDown()
            assertTrue(cleared.await(10, TimeUnit.SECONDS))
            assertNull(delivered.last())
        } finally { release.countDown(); delivery.close(); writers.closeAll() }
    }

    @Test fun `old service cannot clear a newer recording after blocked delivery completes`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val newest = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<String?>()
        val delivery = RecordingNotificationDelivery { update ->
            if (update.text == "old") { entered.countDown(); release.await() }
            delivered.add(update.text)
            if (update.text == "new") newest.countDown()
        }
        try {
            delivery.offer(RecordingNotificationUpdate(1, 1, "old"))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            delivery.offer(RecordingNotificationUpdate(2, 1, "new"))
            delivery.retire(1)
            release.countDown()
            assertTrue(newest.await(10, TimeUnit.SECONDS))
            assertEquals("new", delivered.last())
        } finally { release.countDown(); delivery.close() }
    }
}
