package org.rtkcollector.app.recording

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.session.SessionWriterCloseReport

class LiveSolutionWritersTest {
    @Test
    fun `blocked or failed upload audit never holds the solver writer or sends unaudited bytes`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val posAdvanced = CountDownLatch(1)
        val upload = SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3
        val owners = LiveSolutionWriters(setOf(upload, POS), append = { _, _ -> posAdvanced.countDown() },
            flush = {}, close = { SessionWriterCloseReport() }, appendBytes = { _, _ ->
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                throw java.io.IOException("Injected sidecar write failure")
            })
        val sent = java.util.concurrent.atomic.AtomicBoolean()
        try {
            assertTrue(owners.offerBytes(upload, byteArrayOf(1, 2, 3)) { sent.set(true) })
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertTrue(owners.offer(POS, "next rover epoch"))
            assertTrue(posAdvanced.await(3, TimeUnit.SECONDS))
            assertFalse(sent.get())
            release.countDown()
            owners.beginFinish()
            val final = owners.awaitFinish(3_000)
            assertTrue(final.pending.isEmpty())
            assertEquals(upload.fileName, final.report.issues.single().artifact)
            assertFalse(sent.get())
        } finally {
            release.countDown()
            owners.beginFinish()
            owners.awaitFinish(3_000)
        }
    }

    @Test
    fun `idle flush deadline starts on the first dirty write and never slides`() {
        val scheduler = ManualOwnerScheduler()
        val writes = mutableListOf<String>()
        var flushes = 0
        var closes = 0
        val writers = LiveSolutionWriters(
            files = setOf(POS), nowMs = { scheduler.now }, schedulerFor = { scheduler },
            append = { _, line -> writes += line },
            flush = { flushes++ },
            close = { closes++; SessionWriterCloseReport() },
        )
        assertTrue(writers.offer(POS, "one"))
        scheduler.advanceTo(0)
        scheduler.advanceTo(1_500)
        assertTrue(writers.offer(POS, "two\n"))
        scheduler.advanceTo(1_999)
        assertEquals(0, flushes)
        scheduler.advanceTo(2_000)
        assertEquals(1, flushes)
        assertEquals(listOf("one\n", "two\n"), writes)

        assertTrue(writers.offer(POS, "x".repeat(262_143)))
        scheduler.advanceTo(2_000)
        assertEquals(2, flushes, "ASCII bytes including the appended separator reach the flush threshold")
        writers.beginFinish()
        writers.beginFinish()
        scheduler.advanceTo(2_000)
        assertEquals(emptySet(), writers.awaitFinish(0).pending)
        assertEquals(1, closes)
        assertFalse(writers.offer(POS, "after stop"))
    }

    @Test
    fun `Stop supersedes a delayed wake even when the elapsed deadline already passed`() {
        val scheduler = ManualOwnerScheduler()
        var elapsed = 0L
        var flushed = 0
        val writers = LiveSolutionWriters(setOf(POS), nowMs = { elapsed }, schedulerFor = { scheduler },
            append = { _, _ -> }, flush = { flushed++ }, close = { SessionWriterCloseReport() })
        assertTrue(writers.offer(POS, "one record"))
        scheduler.advanceTo(0)
        assertEquals(0, flushed)

        elapsed = 10_000
        writers.beginFinish()
        scheduler.advanceTo(0)
        assertEquals(1, flushed)
        assertEquals(emptySet(), writers.awaitFinish(0).pending)
    }

    @Test
    fun `a blocked POS owner does not stop NMEA or make Stop claim both are closed`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val nmeaClosed = CountDownLatch(1)
        val posClosed = CountDownLatch(1)
        val writers = LiveSolutionWriters(
            files = setOf(POS, NMEA),
            append = { file, _ ->
                if (file == POS) {
                    entered.countDown()
                    assertTrue(release.await(10, TimeUnit.SECONDS))
                }
            },
            flush = {},
            close = { file ->
                if (file == POS) posClosed.countDown() else nmeaClosed.countDown()
                SessionWriterCloseReport()
            },
        )
        try {
            assertTrue(writers.offer(POS, "blocked"))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertTrue(writers.offer(NMEA, "still recording"))
            assertFalse(writers.offer(POS, "x".repeat(262_144)), "one record with separator exceeds the bound")
            writers.beginFinish()
            assertTrue(nmeaClosed.await(3, TimeUnit.SECONDS))
            assertEquals(setOf(POS), writers.awaitFinish(3_000).pending)
            assertEquals(1L, posClosed.count)
        } finally {
            release.countDown()
            writers.beginFinish()
        }
        assertTrue(posClosed.await(3, TimeUnit.SECONDS))
        assertEquals(emptySet(), writers.awaitFinish(3_000).pending)
    }

    private class ManualOwnerScheduler : SolutionOwnerScheduler {
        private data class Task(val at: Long, val run: () -> Unit, var cancelled: Boolean = false)
        private val tasks = mutableListOf<Task>()
        var now = 0L
            private set

        override fun schedule(delayMillis: Long, run: () -> Unit): AutoCloseable {
            val task = Task(now + delayMillis, run)
            tasks += task
            return AutoCloseable { task.cancelled = true }
        }

        override fun close() { tasks.clear() }

        fun advanceTo(then: Long) {
            while (true) {
                val next = tasks.filter { !it.cancelled && it.at <= then }.minByOrNull { it.at } ?: break
                tasks.remove(next)
                now = next.at
                next.run()
            }
            now = then
        }
    }

    private companion object {
        val POS = SessionArtifactFile.RTKLIB_SOLUTION_POS
        val NMEA = SessionArtifactFile.RTKLIB_SOLUTION_NMEA
    }
}
