package org.rtkcollector.app.recording

import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.session.SessionDeferredOutput

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SafSolutionWriterIsolationTest {
    @Test
    fun rawContinuesAndClosesWhilePosOpenIsBlocked() {
        val blocking = CountDownLatch(1)
        val release = CountDownLatch(1)
        val raw = ProbeStream()
        val pos = SessionDeferredOutput {
            blocking.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            throw IOException("Injected POS open failure")
        }
        val writers = SafRecordingSessionWriters(
            resolver = RuntimeEnvironment.getApplication().contentResolver,
            sessionUri = Uri.parse("content://fixture/session"), files = mutableMapOf(),
            receiverRx = raw, txToReceiver = ProbeStream(), correctionInput = ProbeStream(),
            correctionInputRtcm3 = null, baseCasterUploadRtcm3 = ProbeStream(), events = ProbeStream(),
            qualityLive = ProbeStream(), receiverSolutionNmea = ProbeStream(), receiverSolution = ProbeStream(),
            receiverPppSolution = ProbeStream(), rtklibSolutionNmea = ProbeStream(), rtklibSolutionPos = pos,
            rtklibStatus = ProbeStream(), extractedRtcm = ProbeStream(),
        )
        val file = SessionArtifactFile.RTKLIB_SOLUTION_POS
        writers.claimSolutionStreams(setOf(file))
        val owners = LiveSolutionWriters(setOf(file), append = writers::appendOwnedSolution,
            flush = writers::flushSolution, close = writers::closeSolution, prepare = writers::prepareSolution)
        try {
            owners.start()
            assertTrue(blocking.await(3, TimeUnit.SECONDS))
            writers.appendReceiverRx(byteArrayOf(2, 4))
            val stop = closeRecordingSessionWriters(writers, null, timeoutMillis = 0, solutions = owners)
            assertEquals("EVIDENCE_INCOMPLETE", stop.outcome)
            assertEquals(setOf(file), stop.pendingSolutions)
            assertEquals(1, raw.closes)
            assertContentEquals(byteArrayOf(2, 4), raw.toByteArray())
            release.countDown()
            val late = owners.awaitFinish(3_000)
            assertTrue(late.pending.isEmpty())
            assertEquals("open", late.report.issues.single().operation)
        } finally {
            release.countDown()
            owners.beginFinish()
            owners.awaitFinish(3_000)
        }
    }

    @Test
    fun stopDoesNotWaitForPosToCloseRawEvenWhenLatePosCloseFails() {
        val blocking = CountDownLatch(1)
        val release = CountDownLatch(1)
        val raw = ProbeStream()
        val tx = ProbeStream()
        val pos = ProbeStream(failClose = true)
        val writers = SafRecordingSessionWriters(
            resolver = RuntimeEnvironment.getApplication().contentResolver,
            sessionUri = Uri.parse("content://fixture/session"),
            files = mutableMapOf(),
            receiverRx = raw,
            txToReceiver = tx,
            correctionInput = ProbeStream(),
            correctionInputRtcm3 = null,
            baseCasterUploadRtcm3 = ProbeStream(),
            events = ProbeStream(),
            qualityLive = ProbeStream(),
            receiverSolutionNmea = ProbeStream(),
            receiverSolution = ProbeStream(),
            receiverPppSolution = ProbeStream(),
            rtklibSolutionNmea = ProbeStream(),
            rtklibSolutionPos = pos,
            rtklibStatus = ProbeStream(),
            extractedRtcm = ProbeStream(),
        )
        val artifact = SessionArtifactFile.RTKLIB_SOLUTION_POS
        writers.claimSolutionStreams(setOf(artifact))
        val solutions = LiveSolutionWriters(
            files = setOf(artifact),
            append = writers::appendOwnedSolution,
            flush = { file ->
                blocking.countDown()
                assertTrue(release.await(10, TimeUnit.SECONDS))
                writers.flushSolution(file)
            },
            close = writers::closeSolution,
        )
        try {
            writers.appendReceiverRx(byteArrayOf(2, 4))
            writers.appendTxToReceiver(byteArrayOf(6))
            assertTrue(solutions.offer(artifact, "old-session"))
            solutions.beginFinish()
            assertTrue(blocking.await(3, TimeUnit.SECONDS))
            val stop = closeRecordingSessionWriters(writers, null, timeoutMillis = 0, solutions = solutions)
            assertEquals("EVIDENCE_INCOMPLETE", stop.outcome)
            assertEquals(setOf(artifact), stop.pendingSolutions)
            assertEquals(1, raw.closes)
            assertEquals(1, tx.closes)
            assertEquals(0, pos.closes)
            assertContentEquals(byteArrayOf(2, 4), raw.toByteArray())
            assertContentEquals(byteArrayOf(6), tx.toByteArray())
            release.countDown()
            val late = solutions.awaitFinish(3_000)
            assertTrue(late.pending.isEmpty())
            assertEquals("close", late.report.issues.single().operation)
            assertEquals(1, pos.closes)
            assertFalse(solutions.offer(artifact, "new-session"))
            assertEquals(1, raw.closes)
        } finally {
            release.countDown()
            solutions.beginFinish()
            solutions.awaitFinish(3_000)
        }
    }

    private class ProbeStream(private val failClose: Boolean = false) : ByteArrayOutputStream() {
        @Volatile var closes = 0
        override fun close() {
            closes++
            if (failClose) throw IOException("Injected SAF close failure")
        }
    }
}
