package org.rtkcollector.app.recording

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.capture.RxAdmission
import org.rtkcollector.core.rtklib.RtklibInputChunk
import org.rtkcollector.core.rtklib.RtklibInputStreamKind
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.core.session.StreamFingerprintAccumulator

class IndexedCorrectionIngressTest {
    @Test
    fun omittedInputsRetainRedactedDialTransitionsWithoutPayloadOrReplayIndex() {
        val rover = RoverAdmission()
        val transitions = mutableListOf<OmittedCorrectionTransition>()
        val intake = IndexedCorrectionIngress(rover, false, { error("must not save correction bytes") },
            { error("must not save a replay index") }, observeOmittedTransition = { transitions.add(it) })
        val rejected = intake.begin("opaque-a")
        intake.end(rejected)
        val accepted = intake.begin("opaque-b")
        intake.payload(accepted, byteArrayOf(2, 4))
        rover.admit(8, 1)
        intake.decide(accepted, SegmentDecision.Admit(emptyList(), 2), publish = false)
        rover.admit(3, 1)
        intake.publish(accepted)
        intake.end(accepted)
        assertNull(intake.finish(StreamFingerprintAccumulator().finish()))
        assertEquals(listOf("begin", "reject", "end", "begin", "admit", "end"), transitions.map { it.phase })
        assertEquals(listOf(rejected, rejected, rejected, accepted, accepted, accepted), transitions.map { it.generation })
        assertEquals("opaque-b", transitions[4].sourceRef)
        assertEquals(8L, transitions[4].cursor.rxEnd)
        assertEquals(2L, transitions[4].cursor.correctionEnd)
        assertEquals(11L, transitions.last().cursor.rxEnd)
    }

    @Test
    fun queuedReadCannotCrossSourceBoundaryAndDoesNotWaitForJournal() {
        val rover = RoverAdmission()
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val sink = Executors.newSingleThreadExecutor()
        val intake = IndexedCorrectionIngress(rover, true, {}, { row ->
            if (row.contains("\"outcome\":\"admit\"")) {
                writing.countDown()
                check(release.await(5, TimeUnit.SECONDS)) { "Journal test barrier timed out" }
            }
        })
        fun roverChunk(stamp: RxAdmission, bytes: ByteArray) =
            RtklibInputChunk(RtklibInputStreamKind.ROVER, bytes, 42, stamp.rxEnd, 7L)
        val delivered = mutableListOf<Pair<Long, RtklibInputChunk>>()
        val dispatch: (Long, RtklibInputChunk) -> Unit = { id, chunk -> delivered.add(id to chunk); Unit }
        try {
            val before = rover.admit(1, 1)
            val generation = intake.begin("a")
            val decision = sink.submit { intake.decide(generation, SegmentDecision.Admit(emptyList(), 0), publish = false) }
            assertTrue(writing.await(2, TimeUnit.SECONDS))
            val pending = rover.admit(2, 1)
            val saved = roverChunk(pending, byteArrayOf(5, 6))
            // These offers complete even while the correction-owner thread cannot finish its write.
            intake.offerRover(before, roverChunk(before, byteArrayOf(4)), dispatch)
            intake.offerRover(pending, saved, dispatch)
            val overflow = ByteArray(128 * 1024)
            val overflowStamp = rover.admit(overflow.size, 1)
            intake.offerRover(overflowStamp, roverChunk(overflowStamp, overflow), dispatch)
            assertEquals(overflow.size.toLong(), intake.droppedRoverBytes())
            intake.primeRover(generation, dispatch)
            assertTrue(delivered.isEmpty())
            release.countDown()
            decision.get(2, TimeUnit.SECONDS)

            intake.publish(generation)
            assertTrue(delivered.isEmpty())
            intake.primeRover(generation, dispatch)
            assertEquals(listOf(generation to saved), delivered)
            val live = rover.admit(1, 1)
            val direct = roverChunk(live, byteArrayOf(7))
            intake.offerRover(live, direct, dispatch)
            assertEquals(generation to direct.copy(mockGapBefore = true), delivered.last())

            intake.end(generation)
            val next = intake.begin("b")
            intake.decide(next, SegmentDecision.Admit(emptyList(), 0))
            intake.offerRover(live, direct, dispatch) // Late work from A.
            intake.primeRover(next, dispatch)
            assertEquals(2, delivered.size)
            intake.end(next)
        } finally {
            release.countDown()
            sink.shutdownNow()
        }
    }

    @Test
    fun admitsAtObservedOffsetButPublishesOnlyAfterDurableDecision() {
        val rover = RoverAdmission()
        val raw = ByteArrayOutputStream()
        val journal = StringBuilder()
        var duringCommit: RxAdmission? = null
        lateinit var intake: IndexedCorrectionIngress
        intake = IndexedCorrectionIngress(rover, true, { raw.write(it) }, { row ->
            if (row.contains("\"outcome\":\"admit\"")) {
                duringCommit = rover.admit(4, 1)
                assertFalse(intake.permits(checkNotNull(duringCommit)))
            }
            journal.append(row)
        })
        val before = rover.admit(3, 1)
        val generation = intake.begin("source-a")
        intake.payload(generation, byteArrayOf(1, 2))
        intake.decide(generation, SegmentDecision.Admit(emptyList(), 0))
        val committed = checkNotNull(duringCommit)
        assertEquals(3L, committed.rxStart)
        assertEquals(generation, committed.correctionGeneration)
        assertFalse(intake.permits(before))
        assertTrue(intake.permits(committed))
        intake.end(generation)
        assertFalse(intake.permits(committed))
        assertArrayEquals(byteArrayOf(1, 2), raw.toByteArray())
        val fingerprints = checkNotNull(intake.finish(StreamFingerprintAccumulator().finish()))
        assertEquals(2L, fingerprints.correction.lengthBytes)
        assertEquals(journal.length.toLong(), fingerprints.index.lengthBytes)
    }

    @Test
    fun failedJournalDecisionDetachesRoverAndBlocksReplayWithoutStoppingRoverReads() {
        val rover = RoverAdmission()
        val intake = IndexedCorrectionIngress(rover, true, {}, { row ->
            if (row.contains("\"outcome\"")) throw IOException("test write failure")
        })
        val generation = intake.begin("source-a")
        try {
            intake.decide(generation, SegmentDecision.Admit(emptyList(), 0))
            fail("Expected journal failure")
        } catch (_: IOException) {
            assertNull(rover.admit(1, 1).correctionGeneration)
            assertNull(intake.acceptedGeneration())
        }
        intake.end(generation)
        assertNull(intake.finish(StreamFingerprintAccumulator().finish()))
    }

    @Test
    fun solutionOnlyTracksPhysicalGenerationsWithoutWritingInputs() {
        val rover = RoverAdmission()
        val intake = IndexedCorrectionIngress(rover, false, { error("raw write") }, { error("journal write") })
        val failed = intake.begin("source-a")
        intake.end(failed)
        val accepted = intake.begin("source-a")
        intake.payload(accepted, byteArrayOf(1))
        intake.decide(accepted, SegmentDecision.Admit(emptyList(), 0))
        assertEquals(failed + 1, accepted)
        assertTrue(intake.permits(rover.admit(1, 1)))
        assertNull(intake.payload(failed, byteArrayOf(2)))
        intake.end(accepted)
        assertNull(intake.finish(StreamFingerprintAccumulator().finish()))
    }
}
