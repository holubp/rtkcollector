package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.app.sessions.ActiveSessionRegistry
import org.rtkcollector.app.sessions.SessionWriterLease
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PathRecordingSessionWritersTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `raw and TX close while a prior POS owner still fences that session`() {
        val session = tempDir.resolve("recording")
        val registry = ActiveSessionRegistry()
        registry.activate(session.toString())
        val lease = SessionWriterLease(registry.retainWriter(session.toString()))
        val writers = PathRecordingSessionWriters.open(session)
        val pos = SessionArtifactFile.RTKLIB_SOLUTION_POS
        writers.claimSolutionStreams(setOf(pos))
        val flushStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val solutions = LiveSolutionWriters(
            files = setOf(pos),
            append = { _, line -> writers.appendRtklibSolutionPos(line) },
            flush = { file ->
                flushStarted.countDown()
                assertTrue(release.await(10, TimeUnit.SECONDS))
                writers.flushSolution(file)
            },
            close = writers::closeSolution,
            onAllClosed = lease.retain()::close,
        )
        val diagnostics = lease.retainDiagnostics()
        try {
            writers.appendReceiverRx(byteArrayOf(3, 5))
            writers.appendTxToReceiver(byteArrayOf(8))
            assertTrue(solutions.offer(pos, "pos"))
            solutions.beginFinish()
            assertTrue(flushStarted.await(3, TimeUnit.SECONDS))
            val close = closeRecordingSessionWriters(writers, null, timeoutMillis = 0, solutions = solutions)
            assertEquals("EVIDENCE_INCOMPLETE", close.outcome)
            assertEquals(2L, Files.size(session.resolve("receiver-rx.raw")))
            assertEquals(1L, Files.size(session.resolve("tx-to-receiver.raw")))
            registry.deactivate(session.toString())
            lease.close()
            assertThrows(IllegalArgumentException::class.java) { registry.requireInactive(session.toString(), "share") }
            val next = tempDir.resolve("next").toString()
            assertThrows(IllegalArgumentException::class.java) { registry.activate(next) }
            release.countDown()
            assertEquals(emptySet<SessionArtifactFile>(), solutions.awaitFinish(3_000).pending)
            registry.activate(next)
            assertThrows(IllegalArgumentException::class.java) { registry.requireInactive(session.toString(), "delete") }
            diagnostics.close()
            registry.requireInactive(session.toString(), "share")
            assertTrue(registry.isActive(next))
        } finally {
            release.countDown()
            solutions.beginFinish()
            solutions.awaitFinish(3_000)
            diagnostics.close()
            lease.close()
            registry.deactivate(session.toString())
        }
    }

    @Test
    fun `raw and TX are immediately recorded without flushing buffered correction input`() {
        val writers = PathRecordingSessionWriters.open(tempDir)
        writers.appendReceiverRx(byteArrayOf(0x01, 0x02))
        writers.appendTxToReceiver(byteArrayOf(0x10, 0x11))
        writers.appendCorrectionInput(byteArrayOf(0x31, 0x32))

        writers.flushRaw()

        assertEquals(2L, Files.size(tempDir.resolve(SessionArtifactFile.RECEIVER_RX_RAW.fileName)))
        assertEquals(2L, Files.size(tempDir.resolve(SessionArtifactFile.TX_TO_RECEIVER_RAW.fileName)))
        assertEquals(0L, Files.size(tempDir.resolve(SessionArtifactFile.CORRECTION_INPUT_RAW.fileName)))

        val report = writers.closeAll()

        assertTrue(report.issues.isEmpty())
        assertEquals(2L, Files.size(tempDir.resolve(SessionArtifactFile.TX_TO_RECEIVER_RAW.fileName)))
        assertEquals(2L, Files.size(tempDir.resolve(SessionArtifactFile.CORRECTION_INPUT_RAW.fileName)))
    }
}
