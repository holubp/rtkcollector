package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.session.SessionMode

class ProvisionalReceiverProofTest {
    @Test
    fun authoritativeInputBacklogCannotBeReportedAsAnAbsentBaudReply() {
        var now = 0L
        var gap = true
        ProvisionalReceiverProof("um980", 7L, RoverAdmission(), {}, { now },
            { now += it; true }, authorityHasGap = { gap }).use { proof ->
            val attempt = proof.arm()
            assertEquals(RateProof.INCONCLUSIVE, proof.await(attempt, 40) { true })
            gap = false
            assertEquals(RateProof.ABSENT, proof.await(attempt, 40) { true })
        }
    }

    @Test fun expiredRetryHandoffCannotPublishAnOlderFixBehindAnUncheckedSplitTail() {
        verifyExpiredRetryHandoff(decodePrefixBeforeClaim = false)
    }

    @Test fun aRetainedPartialFrameIsNotCheckedPositionEvidenceAtRetryClaim() {
        verifyExpiredRetryHandoff(decodePrefixBeforeClaim = true)
    }

    private fun verifyExpiredRetryHandoff(decodePrefixBeforeClaim: Boolean) {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val fix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val noFix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_100L, hasFix = false)
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        var now = 100L
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
            { now += it; true }).use { proof ->
            val attempt = proof.arm(policy)
            fun offer(bytes: ByteArray) {
                proof.offer(attempt, cursor.admit(bytes.size, 7L), ++now, bytes)
            }
            offer(fix)
            tasks.removeFirst().run()
            val head = noFix.copyOf(noFix.size - 1)
            offer(head)
            if (decodePrefixBeforeClaim) tasks.removeFirst().run()
            val through = requireNotNull(proof.preparePromotion(attempt, policy.silenceMs, 0,
                retryWindow = true) { true })
            val claim = requireNotNull(proof.claim(attempt, policy.silenceMs, through,
                afterFaultOffset = 0, keepPositionHandoff = true, receivedBefore = 500))
            assertTrue(claim.positions.isEmpty(), "A pre-seal partial frame may invalidate the previous fix")
            proof.sealPositionHandoff()
            if (!decodePrefixBeforeClaim) tasks.removeFirst().run()
            offer(noFix.copyOfRange(head.size, noFix.size))
            assertTrue(proof.takePositionHandoff().isEmpty())
            now += 2_000
            assertTrue(proof.takePositionHandoff().isEmpty(), "Expiry must not expose the superseded fix")
            assertEquals(0L, proof.readToken())
        }
    }

    @Test fun timelyStreamProofDoesNotPublishAPositionAheadOfItsFixedAdmissionCursor() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val fix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val noFix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_100L, hasFix = false)
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        var now = 100L
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
            { now += it; true }).use { proof ->
            val attempt = proof.arm(policy)
            proof.offer(attempt, cursor.admit(fix.size, 7L), now, fix)
            tasks.removeFirst().run()
            assertNotNull(proof.witness(attempt)?.positions?.single()?.candidate)
            proof.offer(attempt, cursor.admit(noFix.size, 7L), ++now, noFix)
            val through = requireNotNull(proof.preparePromotion(attempt, policy.silenceMs, 0,
                retryWindow = true) { true })
            assertEquals(fix.size.toLong(), through)
            val claim = requireNotNull(proof.claim(attempt, policy.silenceMs, through,
                afterFaultOffset = 0, keepPositionHandoff = true, receivedBefore = 500))
            assertEquals(emptyList<ReceiverVerificationTap.Position>(), claim.positions,
                "The pending read may supersede this position, but not the checked stream proof")
            proof.sealPositionHandoff()
            assertEquals(emptyList<ReceiverVerificationTap.Position>(), proof.takePositionHandoff())
            tasks.removeFirst().run()
            val latest = proof.takePositionHandoff().single()
            assertEquals(fix.size.toLong(), latest.frameStart)
            assertNull(latest.candidate)
        }
    }

    @Test fun ordinaryPromotionWithholdsAFixBehindANewerAdmittedReport() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val fix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val noFix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_100L, hasFix = false)
        for (decodeHead in listOf(false, true)) {
            val cursor = RoverAdmission()
            val tasks = ArrayDeque<Runnable>()
            var now = 100L
            ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
                { now += it; true }).use { proof ->
                val attempt = proof.arm(policy)
                fun offer(bytes: ByteArray) = proof.offer(attempt, cursor.admit(bytes.size, 7L), ++now, bytes)
                offer(fix)
                tasks.removeFirst().run()
                val through = requireNotNull(proof.preparePromotion(attempt, policy.silenceMs) { true })
                offer(noFix.copyOf(noFix.size - 1))
                if (decodeHead) tasks.removeFirst().run()
                val claim = requireNotNull(proof.claim(attempt, policy.silenceMs, through, keepPositionHandoff = true))
                assertTrue(claim.positions.isEmpty(), "A newer undecoded or partial report must veto the old fix")
                proof.sealPositionHandoff()
                if (!decodeHead) tasks.removeFirst().run()
                assertTrue(proof.takePositionHandoff().isEmpty())
                offer(noFix.takeLast(1).toByteArray())
                tasks.removeFirst().run()
                assertNull(proof.takePositionHandoff().single().candidate)
                assertTrue(proof.takePositionHandoff().isEmpty())
            }
        }
    }

    @Test fun baudProbeUsesReplyReceiptRatherThanPollTime() {
        val reply = "#VERSIONA,79,GPS,FINE,2326,378237000,15434,0,18,889;\"UM980\",\"R4.10\"*386b1705\r\n"
            .encodeToByteArray()
        for ((receivedAt, expected) in listOf(1_499L to RateProof.VERIFIED, 1_500L to RateProof.ABSENT,
            1_501L to RateProof.ABSENT)) {
            val cursor = RoverAdmission()
            val tasks = ArrayDeque<Runnable>()
            var now = 0L
            ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
                { error("The write and scheduler delay already used the reply budget") }).use { proof ->
                val attempt = proof.arm()
                proof.offer(attempt, cursor.admit(reply.size, 7L), receivedAt, reply)
                now = 1_600L
                tasks.removeFirst().run()
                assertEquals(receivedAt, proof.witness(attempt)?.receivedMs)
                assertEquals(expected, proof.awaitProbe(attempt, 1_500L) { true })
            }
        }
    }

    @Test fun timelySilenceRecoveryProofIsNotLostToAnUncheckedRead() {
        verifyTimelySilenceRecovery(decodeLaterRead = false)
    }

    @Test fun timelySilenceRecoveryReceiptSurvivesALaterCheckedFrame() {
        verifyTimelySilenceRecovery(decodeLaterRead = true)
    }

    private fun verifyTimelySilenceRecovery(decodeLaterRead: Boolean) {
        val policy = streamPolicy("um980", listOf("GNGGA COM1 1"), SessionMode.ROVER)
        val frame = "\$GNGGA,120000,5000.000,N,01400.000,E,0,00,99.9,,,,,,*57\r\n".encodeToByteArray()
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        var now = 0L
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
            { now += it; true }).use { proof ->
            val attempt = proof.arm(policy)
            fun offer(time: Long, decode: Boolean) {
                now = time
                proof.offer(attempt, cursor.admit(frame.size, 7L), now, frame)
                if (decode) tasks.removeFirst().run()
            }
            offer(0, decode = true)
            val faultOffset = cursor.observedEnd()
            val start = policy.silenceMs + 1
            val deadline = start + 500
            offer(start + 1, decode = false)
            val pending = proof.retryEvidence(policy.silenceMs, faultOffset, receivedBefore = deadline)
            assertEquals(ProvisionalRetryEvidence.PENDING, pending)
            assertFalse(pending.keepsHandle(deadline, deadline))
            assertNull(proof.claim(attempt, policy.silenceMs, through = faultOffset,
                afterFaultOffset = faultOffset, receivedBefore = deadline))
            assertEquals(attempt, proof.readToken(), "A fault after preparation cannot consume the pending decoder")
            tasks.removeFirst().run()
            val timelyCursor = cursor.observedEnd()
            offer(if (decodeLaterRead) deadline + 20 else deadline - 1, decode = decodeLaterRead)
            now = maxOf(now, deadline)
            val fresh = proof.retryEvidence(policy.silenceMs, faultOffset, receivedBefore = deadline)
            assertEquals(ProvisionalRetryEvidence.FRESH, fresh,
                "The timely post-silence frame still qualifies against its checked prefix")
            assertTrue(fresh.keepsHandle(now, deadline), "A failed prior claim and an elapsed deadline do not erase a timely receipt")
            if (!decodeLaterRead) {
                assertEquals(timelyCursor, proof.preparePromotion(attempt, policy.silenceMs, faultOffset,
                    retryWindow = true) { true })
            }
            val confirmed = requireNotNull(proof.claim(attempt, policy.silenceMs, through = timelyCursor,
                afterFaultOffset = faultOffset, receivedBefore = deadline))
            assertEquals(start + 1, confirmed.recoveryReceivedMs(faultOffset))
        }
    }

    @Test fun firstSplitFrameCanCompleteAfterCorruptionWithoutAPriorWitness() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val frame = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        var now = 0L
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
            { now += it; true }).use { proof ->
            val attempt = proof.arm(policy)
            fun observe(bytes: ByteArray, time: Long) {
                now = time
                proof.offer(attempt, cursor.admit(bytes.size, 7L), now, bytes)
                tasks.removeFirst().run()
            }
            val noise = ByteArray(500) { 0x55 }
            for (second in 0L..14L) observe(noise, second * 1_000)
            val prefix = frame.copyOfRange(0, 40)
            observe(noise + prefix, 15_000)
            val faultOffset = cursor.observedEnd() - prefix.size
            assertNull(proof.witness(attempt))
            assertEquals(ProvisionalRetryEvidence.PENDING, proof.retryEvidence(policy.silenceMs, faultOffset))
            observe(frame.copyOfRange(prefix.size, frame.size), 15_020)
            observe(frame, 15_520)
            assertEquals(ProvisionalRetryEvidence.FRESH, proof.retryEvidence(policy.silenceMs, faultOffset, receivedBefore = 15_500))
            val confirmed = requireNotNull(proof.claim(attempt, policy.silenceMs, afterFaultOffset = faultOffset,
                receivedBefore = 15_500))
            assertEquals(15_020L, confirmed.recoveryReceivedMs(faultOffset))
            assertEquals(faultOffset, confirmed.firstFrameStart)
        }
    }

    @Test fun expiredProofCannotKeepSilentProvisionalHandleOpen() {
        val policy = streamPolicy("um980", listOf("GNGGA COM1 1"), SessionMode.ROVER)
        val frame = "\$GNGGA,120000,5000.000,N,01400.000,E,0,00,99.9,,,,,,*57\r\n".encodeToByteArray()
        val admission = RoverAdmission()
        var now = 100L
        val jobs = ArrayDeque<Runnable>()
        ReceiverHandleVerification("um980", 7L, admission, { jobs.addLast(it) }, policy, { now },
            { now += it; true }).use { verifier ->
            val attempt = verifier.proof.arm(policy)
            verifier.offer(attempt, admission.admit(frame.size, 7L), now, frame)
            while (jobs.isNotEmpty()) jobs.removeFirst().run()
            val deadline = now + policy.silenceMs
            now = deadline - 1
            assertEquals(ProvisionalRetryEvidence.FRESH, verifier.retryEvidence(-1L))
            now = deadline
            assertEquals(ProvisionalRetryEvidence.NONE, verifier.retryEvidence(-1L),
                "A stale proof must not suppress watchdog retry")
            assertEquals(attempt, verifier.readToken(), "The watchdog owns retirement of the handle")
        }
    }

    @Test fun liveDeviceNoFixSupersedesOnlyItsOwnSourceWithoutUsingItsClockOrFixStatus() {
        val order = LiveReceiverPositionOrder()
        val pending = ReceiverVerificationTap.Position("UM980-BESTNAV", 0, 100, 5, null, 250)
        order.observe("RTKLIB", 1_000)
        order.observe("NMEA-GGA", 400)
        order.observe("UM980-BESTNAV", 249)
        assertEquals(setOf("NMEA-GGA", "UM980-BESTNAV"), order.observedSources())
        assertEquals(false, order.supersedes(pending))

        // A live report must also advance this order when its parsed candidate
        // is null, or its device receipt shares the same clock tick.
        order.observe("UM980-BESTNAV", 251)
        order.observe("UM980-BESTNAV", 200)
        assertEquals(true, order.supersedes(pending))
    }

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

    @Test fun claimRejectsAnOlderPositionWhileAnAlreadyAdmittedReportIsUndecoded() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val fix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val noFix = MockGpsServiceTest.bestnavAtUtc(1_710_000_001_000L, hasFix = false)
        for ((first, newer) in listOf(fix to noFix, noFix to fix)) {
            var now = 100L
            val cursor = RoverAdmission()
            val tasks = ArrayDeque<Runnable>()
            ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
                { now += it; true }).use { proof ->
                val attempt = proof.arm(policy)
                proof.offer(attempt, cursor.admit(first.size, 7L), now, first)
                tasks.removeFirst().run()
                assertNotNull(proof.witness(attempt))
                now += 20
                proof.offer(attempt, cursor.admit(newer.size, 7L), now, newer)
                assertNull(proof.claim(attempt, 1_000), "promotion must not claim ahead of decoded input")
            }
        }
    }

    @Test fun freshCheckedFramesKeepFirstStreamMilestoneWithoutExpiringTheHandle() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        var now = 100L
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
            { now += it; true }).use { proof ->
            val attempt = proof.arm(policy)
            for ((receipt, hasFix) in listOf(100L to true, 700L to true, 1_200L to false)) {
                now = receipt
                val frame = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L + receipt, hasFix)
                proof.offer(attempt, cursor.admit(frame.size, 7L), receipt, frame)
                tasks.removeFirst().run()
            }
            val claimed = requireNotNull(proof.claim(attempt, 1_000))
            assertEquals(100L, claimed.receivedMs)
            assertEquals(1_200L, claimed.latestReceivedMs)
            assertEquals(1_200L, claimed.positions.single().receivedMs)
            assertNull(claimed.positions.single().candidate)
        }
    }

    @Test fun promotionWaitsForFixedAdmittedPrefixWithoutChasingConcurrentReads() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val frames = listOf(
            MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L),
            MockGpsServiceTest.bestnavAtUtc(1_710_000_001_000L, hasFix = false),
        )
        var now = 100L
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now }, {
            now += it
            // The producer can admit another read while the verifier catches up.
            cursor.admit(10, 7L)
            tasks.removeFirst().run()
            true
        }).use { proof ->
            val attempt = proof.arm(policy)
            proof.offer(attempt, cursor.admit(frames[0].size, 7L), now, frames[0])
            tasks.removeFirst().run()
            now += 20
            proof.offer(attempt, cursor.admit(frames[1].size, 7L), now, frames[1])
            val expectedEnd = cursor.observedEnd()
            val through = requireNotNull(proof.preparePromotion(attempt, 1_000) { true })
            assertEquals(expectedEnd, through)
            assertEquals(expectedEnd + 10, cursor.observedEnd())
            val claimed = requireNotNull(proof.claim(attempt, 1_000, through))
            assertTrue(claimed.positions.isEmpty(), "Newly admitted input can change position, not stream proof")
            assertEquals(expectedEnd, claimed.checkedThrough)
        }
    }

    @Test fun confirmedFaultRequiresANewCheckedFrameEvenWhenTheOldFrameHasNotExpired() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 30"), SessionMode.ROVER)
        val frame = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val noise = ByteArray(20) { 0x55 }
        for (nextFrame in listOf(false, true)) {
            var now = 100L
            val cursor = RoverAdmission()
            val tasks = ArrayDeque<Runnable>()
            ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
                { now += it; true }).use { proof ->
                val attempt = proof.arm(policy)
                fun observe(bytes: ByteArray) {
                    proof.offer(attempt, cursor.admit(bytes.size, 7L), now, bytes)
                    tasks.removeFirst().run()
                }
                observe(frame)
                val prepared = requireNotNull(proof.preparePromotion(attempt, 60_000) { true })
                now += 16_000
                observe(noise)
                val fault = cursor.observedEnd()
                assertNull(proof.preparePromotion(attempt, 60_000, fault) { true })
                if (nextFrame) observe(frame)
                val claim = proof.claim(attempt, 60_000, through = prepared, afterFaultOffset = fault)
                if (nextFrame) assertEquals(fault, requireNotNull(claim).latestFrameStart)
                else assertNull(claim, "the owner must recheck the fault boundary after preparation")
            }
        }
    }

    @Test fun positionSplitAcrossTheLastProvisionalAndFirstLiveReadIsDeliveredOnce() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05", "GNGGA COM1 1"), SessionMode.ROVER)
        val noFix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L, hasFix = false)
        val fix = MockGpsServiceTest.bestnavAtUtc(1_710_000_001_000L)
        val ordinaryLiveGga = "\$GNGGA,120000,5000.000,N,01400.000,E,0,00,99.9,,,,,,*57\r\n".encodeToByteArray()
        var now = 100L
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
            { now += it; true }).use { proof ->
            val attempt = proof.arm(policy)
            proof.offer(attempt, cursor.admit(noFix.size, 7L), now, noFix)
            tasks.removeFirst().run()
            val prefix = requireNotNull(proof.preparePromotion(attempt, 1_000) { true })
            val head = fix.copyOfRange(0, 40)
            val tail = fix.copyOfRange(40, fix.size) + ordinaryLiveGga
            proof.offer(attempt, cursor.admit(head.size, 7L), ++now, head)
            val claimed = requireNotNull(proof.claim(attempt, 1_000, prefix, keepPositionHandoff = true))
            assertTrue(claimed.positions.isEmpty())
            assertEquals(attempt, proof.readToken())
            proof.sealPositionHandoff()
            tasks.removeFirst().run()
            assertEquals(emptyList<ReceiverVerificationTap.Position>(), proof.takePositionHandoff())
            assertEquals(attempt, proof.readToken(), "a frame that starts before the seal can still finish")
            proof.offer(attempt, cursor.admit(tail.size, 7L), ++now, tail)
            tasks.removeFirst().run()
            val position = proof.takePositionHandoff().single()
            assertEquals("UM980-BESTNAV", position.source, "newly started live GGA belongs only to the ordinary parser")
            assertEquals(101L, position.receivedMs, "position age is still measured from its first byte")
            assertEquals(cursor.observedEnd(), position.completedReadEnd)
            assertNotNull(position.candidate)
            assertEquals(emptyList<ReceiverVerificationTap.Position>(), proof.takePositionHandoff())
            assertEquals(0L, proof.readToken())
        }
    }

    @Test fun decodedCorruptionFencesPromotionEvenIfTheWatchdogHasNotPublishedItYet() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 30"), SessionMode.ROVER)
        val frame = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L, hasFix = false)
        val noise = ByteArray(20) { 0x55 }
        for (resumeStream in listOf(false, true)) {
            var now = 0L
            val cursor = RoverAdmission()
            val tasks = ArrayDeque<Runnable>()
            ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
                { now += it; true }).use { proof ->
                val attempt = proof.arm(policy)
                fun observe(bytes: ByteArray, at: Long) {
                    now = at
                    proof.offer(attempt, cursor.admit(bytes.size, 7L), at, bytes)
                    tasks.removeFirst().run()
                }
                observe(frame, 0)
                val prepared = requireNotNull(proof.preparePromotion(attempt, 60_000) { true })
                for (second in 1L..16L) observe(noise, second * 1_000)
                val fault = cursor.observedEnd()
                assertNull(proof.preparePromotion(attempt, 60_000) { true })
                if (!resumeStream) {
                    assertNull(proof.claim(attempt, 60_000, prepared))
                } else {
                    observe(frame.copyOfRange(0, 40), 17_000)
                    assertEquals(fault, requireNotNull(proof.witness(attempt)).checkedFaultAfter)
                    observe(frame.copyOfRange(40, frame.size), 17_010)
                    observe(frame, 21_000)
                    val witness = requireNotNull(proof.claim(attempt, 60_000))
                    assertEquals(17_010L, witness.recoveryReceivedMs(-1))
                    assertEquals(17_010L, witness.recoveryReceivedMs(fault))
                    assertEquals(21_000L, witness.latestReceivedMs)
                }
            }
        }
    }

    @Test fun initializationKeepsThePendingRecoveryFrameAcrossAPromotionPoll() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val frame = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        var now = 0L
        var onDelay: (() -> Unit)? = null
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
            { now += it; onDelay?.invoke(); true }).use { proof ->
            val attempt = proof.arm(policy)
            fun observe(bytes: ByteArray, at: Long) {
                now = at
                proof.offer(proof.readToken(), cursor.admit(bytes.size, 7L), at, bytes)
                tasks.removeFirst().run()
            }
            observe(frame, 0)
            val noise = ByteArray(5_000) { 0x55 }
            for (second in 1L..16L) observe(noise, second * 1_000)
            val faultOffset = cursor.observedEnd()
            observe(frame.copyOfRange(0, 40), 17_000)
            assertEquals(faultOffset, requireNotNull(proof.witness(attempt)).pendingFrameStart)
            assertEquals(ProvisionalRetryEvidence.PENDING, proof.retryEvidence(policy.silenceMs, faultOffset))
            onDelay = {
                onDelay = null
                observe(frame.copyOfRange(40, frame.size), now)
            }
            val promotion = requireNotNull(proof.awaitPromotion(attempt, policy, { faultOffset }, { now < 18_000L }) {
                error("An intact decoder must not be rearmed")
            })
            assertEquals(attempt, promotion.first)
            assertEquals(ProvisionalRetryEvidence.FRESH, proof.retryEvidence(policy.silenceMs, faultOffset))
            val claimed = requireNotNull(proof.claim(promotion.first, policy.silenceMs, promotion.second, faultOffset))
            assertEquals(17_020L, claimed.recoveryReceivedMs(faultOffset))
            assertEquals(cursor.observedEnd(), claimed.checkedThrough)
        }
    }

    @Test fun initializationRearmsAfterAGenuineVerificationGap() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val frame = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        var now = 100L
        var onDelay: (() -> Unit)? = null
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
            { now += it; onDelay?.invoke(); true }).use { proof ->
            val attempt = proof.arm(policy)
            // Hold the worker while capture keeps admitting bytes, overrunning this advisory lane.
            repeat(17) { proof.offer(attempt, cursor.admit(1, 7L), now, byteArrayOf(0x55)) }
            assertEquals(true, proof.attemptFailed(attempt))
            var resets = 0
            var receivedAt: Long? = null
            val promotion = requireNotNull(proof.awaitPromotion(attempt, policy, { -1L }, { now < 2_000L }) {
                resets++
                tasks.removeFirst().run()
                onDelay = {
                    onDelay = null
                    receivedAt = now
                    proof.offer(proof.readToken(), cursor.admit(frame.size, 7L), now, frame)
                    tasks.removeFirst().run()
                }
            })
            assertEquals(1, resets)
            assertEquals(attempt + 1L, promotion.first)
            val claimed = requireNotNull(proof.claim(promotion.first, policy.silenceMs, promotion.second))
            assertEquals(receivedAt, claimed.receivedMs)
        }
    }

    @Test fun positionHandoffExpiresWithoutBlockingReaderOrRevivingStalePosition() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val frame = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        var now = 100L
        val cursor = RoverAdmission()
        val tasks = ArrayDeque<Runnable>()
        ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
            { now += it; true }).use { proof ->
            val attempt = proof.arm(policy)
            proof.offer(attempt, cursor.admit(frame.size, 7L), now, frame)
            tasks.removeFirst().run()
            assertNotNull(proof.claim(attempt, 1_000, keepPositionHandoff = true))
            proof.offer(attempt, cursor.admit(frame.size, 7L), ++now, frame)
            proof.sealPositionHandoff()
            now += 2_000
            assertEquals(emptyList<ReceiverVerificationTap.Position>(), proof.takePositionHandoff())
            tasks.removeFirst().run()
            assertEquals(emptyList<ReceiverVerificationTap.Position>(), proof.takePositionHandoff())
            assertEquals(0L, proof.readToken())
        }
    }

    @Test fun tailReceiptMustPrecedeExpiryEvenWhenTheWatchdogPollsLate() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val frame = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        for (arrivedOnTime in listOf(false, true)) {
            var now = 100L
            val cursor = RoverAdmission()
            val tasks = ArrayDeque<Runnable>()
            ProvisionalReceiverProof("um980", 7L, cursor, { tasks.addLast(it) }, { now },
                { now += it; true }).use { proof ->
                val attempt = proof.arm(policy)
                fun observe(bytes: ByteArray, at: Long) {
                    now = at
                    proof.offer(attempt, cursor.admit(bytes.size, 7L), at, bytes)
                    while (tasks.isNotEmpty()) tasks.removeFirst().run()
                }
                observe(frame, 100)
                assertNotNull(proof.claim(attempt, 5_000, keepPositionHandoff = true))
                observe(frame.copyOfRange(0, 40), 110)
                proof.sealPositionHandoff()
                observe(frame.copyOfRange(40, frame.size), if (arrivedOnTime) 2_099 else 2_101)
                now = 2_120
                assertEquals(if (arrivedOnTime) 1 else 0, proof.takePositionHandoff().size)
                assertEquals(0L, proof.readToken())
            }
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
