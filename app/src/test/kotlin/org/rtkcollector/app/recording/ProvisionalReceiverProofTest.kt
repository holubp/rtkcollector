package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.session.SessionMode

class ProvisionalReceiverProofTest {
    @Test fun promotionClaimsOnlyCurrentFreshProofAndCannotClaimTwice() {
        val policy = streamPolicy("um980", listOf("GNGGA COM1 1"), SessionMode.ROVER)
        val frame = "\$GNGGA,120000,5000.000,N,01400.000,E,0,00,99.9,,,,,,*57\r\n".encodeToByteArray()
        for (scenario in listOf("fresh", "expired", "overflow")) {
            var now = 100L
            val cursor = RoverAdmission()
            val tasks = ArrayDeque<Runnable>()
            ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
                { now += it; true }).use { proof ->
                val attempt = proof.arm(policy)
                proof.offer(attempt, cursor.admit(frame.size, 7L), now, frame)
                tasks.removeFirst().run()
                assertNotNull(proof.witness(attempt))
                if (scenario == "expired") now += 1_000
                if (scenario == "overflow") repeat(17) {
                    proof.offer(attempt, cursor.admit(frame.size, 7L), now, frame)
                }
                val claimed = proof.claim(attempt, 1_000)
                assertEquals(scenario == "fresh", claimed != null, scenario)
                assertNull(proof.claim(attempt, 1_000))
            }
        }
    }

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
