package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.rtkcollector.core.capture.RoverAdmission

class ProvisionalReceiverProofTest {
    @Test fun timeoutDistinguishesQuietInputFromBackloggedVerification() {
        var now = 0L
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
            { now += it; true }).use { proof ->
            val quiet = proof.arm()
            assertEquals(quiet, proof.readToken())
            assertEquals(RateProof.ABSENT, proof.await(quiet, 1500) { true })
            assertEquals(1500L, now)
            val delayed = proof.arm()
            val bytes = byteArrayOf(1, 2, 3)
            proof.offer(delayed, cursor.admit(bytes.size, 7L), now, bytes)
            assertEquals(RateProof.INCONCLUSIVE, proof.await(delayed, 1500) { true })
            assertEquals(3000L, now)
            assertEquals(1, tasks.size)
        }
    }

    @Test fun retirementCancelsTheWaitAndCannotArmAgain() {
        var now = 0L
        val timeline = RoverAdmission()
        lateinit var proof: ProvisionalReceiverProof
        proof = ProvisionalReceiverProof("um980", 7L, timeline, {}, { now }, {
            now += it
            proof.close()
            true
        })
        val attempt = proof.arm()
        assertEquals(RateProof.INCONCLUSIVE, proof.await(attempt, 1500) { true })
        assertEquals(20L, now)
        assertEquals(0L, proof.readToken())
        assertEquals(0L, proof.arm())
    }
}
