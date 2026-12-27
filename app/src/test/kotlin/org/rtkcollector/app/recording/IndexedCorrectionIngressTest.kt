package org.rtkcollector.app.recording

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.capture.RxAdmission
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.core.session.StreamFingerprintAccumulator

class IndexedCorrectionIngressTest {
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
