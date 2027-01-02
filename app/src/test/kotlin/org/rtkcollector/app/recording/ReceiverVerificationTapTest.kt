package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.app.alarms.ReceiverAlarmRecovery
import org.rtkcollector.app.receiver.FirmwareProtocol
import org.rtkcollector.app.receiver.FirmwareVersion
import org.rtkcollector.core.capture.RxAdmission
import org.rtkcollector.core.capture.RoverAdmission
import org.rtkcollector.core.capture.RecordingHealthEvent
import org.rtkcollector.core.capture.RecordingHealthMonitor
import org.rtkcollector.core.session.SessionMode
import java.util.ArrayDeque
import java.util.concurrent.Executor

class ReceiverVerificationTapTest {
    @Test
    fun recoveredUntimedNoFixInsideARejectedCarrierStillVetoesAnEarlierProofPosition() {
        val fix = MockGpsServiceTest.navPvt(19, "07.038")
        val noFixBody = MockGpsServiceTest.navPvt(20, "07.048").copyOfRange(6, 98).apply {
            this[20] = 0
            this[21] = 0
        }
        val noFix = org.rtkcollector.receiver.ublox.UbloxFrame.build(1, 7, noFixBody)
        val outer = org.rtkcollector.receiver.ublox.UbloxFrame.build(2, 21, noFix + ByteArray(40))
        outer[outer.lastIndex] = (outer.last().toInt() xor 1).toByte()
        val cursor = RoverAdmission()
        val worker = ManualExecutor()
        val policy = streamPolicy("ublox-m8t", emptyList(), SessionMode.ROVER)
        var time = 0L
        ReceiverHandleVerification("ublox", GENERATION, cursor, worker, policy, { time }, { false }).use { read ->
            val attempt = read.proof.arm(policy)
            fun offer(bytes: ByteArray) {
                read.offer(read.readToken(), cursor.admit(bytes.size, GENERATION), ++time, bytes)
                worker.drain()
            }
            offer(fix)
            assertTrue(requireNotNull(read.proof.witness(attempt)).positions.single().candidate != null)
            offer(outer.copyOf(6))
            outer.copyOfRange(6, outer.size).forEach { offer(byteArrayOf(it)) }
            val proof = requireNotNull(read.proof.witness(attempt))
            assertEquals(0L, proof.latestFrameStart, "an ambiguous attempt owner cannot prove the stream")
            val veto = proof.positions.single()
            assertEquals(fix.size.toLong() + 6, veto.frameStart)
            assertNull(veto.receivedMs)
            assertNull(veto.candidate)
        }
    }

    @Test
    fun invalidSuffixReleasedByRejectedCarrierUsesTheOriginalReceiptInterval() {
        val fix = MockGpsServiceTest.navPvt(19, "07.038")
        val outer = org.rtkcollector.receiver.ublox.UbloxFrame.build(2, 21, fix + ByteArray(16))
        outer[outer.lastIndex] = (outer.last().toInt() xor 1).toByte()
        val worker = ManualExecutor()
        val cursor = RoverAdmission()
        val policy = streamPolicy("ublox-m8t", emptyList(), SessionMode.ROVER)
        ReceiverVerificationTap("ublox", worker, continuous = true).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            val first = outer.copyOf(6 + fix.size + 1)
            tap.offer(ATTEMPT, cursor.admit(first.size, GENERATION), 1, first)
            worker.drain()
            for (second in 1..16) {
                val offset = first.size + second - 1
                val part = outer.copyOfRange(offset, if (second == 16) outer.size else offset + 1)
                tap.offer(ATTEMPT, cursor.admit(part.size, GENERATION), 1 + second * 1_000L, part)
                worker.drain()
            }
            val progress = requireNotNull(tap.progress())
            assertEquals(1L, progress.validMs)
            assertEquals(6L + fix.size, progress.invalidStart)
            assertEquals(1L, progress.invalidSinceMs)
            assertEquals(16_001L, progress.invalidReceivedMs)
        }
    }

    @Test
    fun authoritativeCorruptionVetoesStartupClaimUntilAnotherValidFrame() {
        val fix = MockGpsServiceTest.navPvt(19, "07.038")
        val outer = org.rtkcollector.receiver.ublox.UbloxFrame.build(2, 21, fix + ByteArray(16))
        outer[outer.lastIndex] = (outer.last().toInt() xor 1).toByte()
        val worker = ManualExecutor()
        val cursor = RoverAdmission()
        val policy = streamPolicy("ublox-m8t", emptyList(), SessionMode.ROVER)
        var now = 1L
        ReceiverHandleVerification("ublox", GENERATION, cursor, worker, policy, { now }, { false }).use { read ->
            val attempt = read.proof.arm(policy)
            fun offer(bytes: ByteArray) {
                read.offer(read.readToken(), cursor.admit(bytes.size, GENERATION), now, bytes)
                worker.drain()
            }
            val first = outer.copyOf(6 + fix.size + 1)
            offer(first)
            for (second in 1..16) {
                val offset = first.size + second - 1
                now = 1 + second * 1_000L
                offer(outer.copyOfRange(offset, if (second == 16) outer.size else offset + 1))
            }
            assertEquals(1L, requireNotNull(read.progress()).invalidSinceMs)
            val progress = requireNotNull(read.proof.witness(attempt))
            assertEquals(cursor.observedEnd(), progress.checkedFaultAfter)
            assertEquals(1L, progress.latestReceivedMs)
            assertNull(read.proof.claim(attempt, 20_000))
            now++
            offer(fix)
            assertTrue(read.proof.claim(attempt, 20_000) != null)
        }
    }

    @Test
    fun evictedInvalidEndpointDoesNotAcquireTheDecisionTime() {
        val innerHeader = byteArrayOf(0xb5.toByte(), 0x62, 1, 7, 0xd0.toByte(), 7)
        val outer = org.rtkcollector.receiver.ublox.UbloxFrame.build(2, 21, innerHeader + ByteArray(160))
        outer[outer.lastIndex] = (outer.last().toInt() xor 1).toByte()
        val worker = ManualExecutor()
        val cursor = RoverAdmission()
        val policy = streamPolicy("ublox-m8t", emptyList(), SessionMode.ROVER)
        ReceiverVerificationTap("ublox", worker, continuous = true).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            fun offer(bytes: ByteArray, time: Long) {
                tap.offer(ATTEMPT, cursor.admit(bytes.size, GENERATION), time, bytes)
                worker.drain()
            }
            for (second in 0..10) offer(byteArrayOf(0), second * 1_000L)
            offer(outer.copyOf(6), 10_000)
            outer.copyOfRange(6, outer.size).forEachIndexed { index, value ->
                offer(byteArrayOf(value), 10_000 + 6_000L * (index + 1) / (outer.size - 6))
            }
            val progress = requireNotNull(tap.progress())
            assertEquals(17L, progress.checkedProtocolEnd, "The larger inner envelope is still pending")
            assertEquals(0L, progress.invalidSinceMs)
            assertEquals(10_000L, progress.invalidReceivedMs)
        }
    }

    @Test
    fun validFrameWithoutItsEvictedReceiptBreaksCorruptionButDoesNotProveRecovery() {
        val fix = MockGpsServiceTest.navPvt(19, "07.038")
        val outer = org.rtkcollector.receiver.ublox.UbloxFrame.build(2, 21, fix + ByteArray(160))
        outer[outer.lastIndex] = (outer.last().toInt() xor 1).toByte()
        val worker = ManualExecutor()
        val cursor = RoverAdmission()
        val checked = mutableListOf<CheckedReceiverRead>()
        val policy = streamPolicy("ublox-m8t", emptyList(), SessionMode.ROVER)
        ReceiverVerificationTap("ublox", worker, continuous = true, onFramedRead = { checked += it }).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            fun offer(bytes: ByteArray, time: Long) {
                tap.offer(ATTEMPT, cursor.admit(bytes.size, GENERATION), time, bytes)
                worker.drain()
            }
            for (second in 0..10) offer(byteArrayOf(0), second * 1_000L)
            val first = outer.copyOf(6 + fix.size)
            offer(first, 10_000)
            outer.copyOfRange(first.size, outer.size).forEachIndexed { index, value ->
                offer(byteArrayOf(value), 10_000 + 6_000L * (index + 1) / (outer.size - first.size))
            }
            val progress = requireNotNull(tap.progress())
            assertEquals(11L + first.size, progress.protocolBreakEnd)
            assertEquals(progress.protocolBreakEnd, progress.invalidStart)
            assertTrue(requireNotNull(progress.invalidSinceMs) >= 10_000)
            assertEquals(Long.MIN_VALUE, progress.validMs)
            assertEquals(-1L, checked.last().checkedFaultAfter)
            assertNull(checked.last().frames.single().lastRead)
        }
    }

    @Test
    fun verifierDropInsideAnEnvelopeKeepsTheDeclaredEndAndNotTheNestedPosition() {
        val embedded = MockGpsServiceTest.navPvt(1, "07.038")
        val actual = MockGpsServiceTest.navPvt(2, "07.048")
        val prefix = ByteArray(129)
        val outer = org.rtkcollector.receiver.ublox.UbloxFrame.build(2, 21, prefix + embedded + ByteArray(12))
        val cursor = RoverAdmission()
        val worker = ManualExecutor()
        val checked = mutableListOf<CheckedReceiverRead>()
        val policy = streamPolicy("ublox-m8t", emptyList(), SessionMode.ROVER)
        var time = 0L
        ReceiverVerificationTap("ublox", worker, continuous = true, onFramedRead = { checked += it }).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            fun offer(bytes: ByteArray) {
                tap.offer(ATTEMPT, cursor.admit(bytes.size, GENERATION), ++time, bytes)
            }
            offer(outer.copyOf(6))
            worker.drain()
            prefix.forEach { offer(byteArrayOf(it)) }
            assertTrue(tap.droppedInput(), "the 129th queued read must be dropped")
            worker.drain()
            offer(embedded)
            worker.drain()
            assertTrue(checked.flatMap { it.frames }.isEmpty())
            val afterGap = requireNotNull(tap.progress())
            assertEquals(1L, afterGap.gap)
            assertNull(afterGap.invalidSinceMs, "unverified outer bytes are not confirmed corruption")
            offer(outer.copyOfRange(6 + prefix.size + embedded.size, outer.size) + actual)
            worker.drain()
            val delivered = checked.flatMap { it.frames }.single()
            assertEquals(outer.size.toLong(), delivered.start)
            assertTrue(delivered.record.bytes.contentEquals(actual))
            assertEquals(time, requireNotNull(tap.progress()).validMs)
        }
    }

    @Test
    fun verifierDropRestartsInvalidTimingInsideAnAlreadyRejectedEnvelope() {
        val embedded = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val header = contradictoryObservationHeader(embedded)
        val cursor = RoverAdmission()
        val worker = ManualExecutor()
        val checked = mutableListOf<CheckedReceiverRead>()
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 1"), SessionMode.ROVER)
        ReceiverVerificationTap("um980", worker, continuous = true, onFramedRead = { checked += it }).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            fun offer(bytes: ByteArray, time: Long) {
                tap.offer(ATTEMPT, cursor.admit(bytes.size, GENERATION), time, bytes)
            }
            offer(header, 1)
            worker.drain()
            repeat(129) { offer(byteArrayOf(0), 2) }
            assertTrue(tap.droppedInput())
            worker.drain()
            offer(embedded, 1_000)
            worker.drain()
            val afterGap = requireNotNull(tap.progress())
            assertEquals(1L, afterGap.gap)
            assertEquals(1_000L, afterGap.invalidSinceMs, "Dropped receipts must break invalid continuity")
            for (second in 2..16) {
                offer(byteArrayOf(0), second * 1_000L)
                worker.drain()
            }
            assertTrue(checked.all { it.frames.isEmpty() })
            assertEquals(cursor.observedEnd(), checked.last().checkedFaultAfter)
            assertEquals(16_000L, requireNotNull(tap.progress()).invalidReceivedMs)
        }
    }

    @Test
    fun verifierDropWithNoKnownBoundaryIsInconclusiveNotCorruptOrQualified() {
        val worker = ManualExecutor()
        val cursor = RoverAdmission()
        val checked = mutableListOf<CheckedReceiverRead>()
        val policy = streamPolicy("ublox-m8t", emptyList(), SessionMode.ROVER)
        ReceiverVerificationTap("ublox", worker, continuous = true, onFramedRead = { checked += it }).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            val bytes = byteArrayOf(0)
            repeat(129) { tap.offer(ATTEMPT, cursor.admit(1, GENERATION), 1, bytes) }
            worker.drain()
            val later = MockGpsServiceTest.navPvt(1, "07.038")
            tap.offer(ATTEMPT, cursor.admit(later.size, GENERATION), 20_000, later)
            worker.drain()
            assertTrue(checked.last().framingInconclusive)
            assertTrue(checked.last().frames.isEmpty())
            assertNull(requireNotNull(tap.progress()).invalidSinceMs)
            assertEquals(Long.MIN_VALUE, requireNotNull(tap.progress()).validStart)
        }
    }

    @Test
    fun authoritativeFragmentKeepsAttemptOwnershipWithoutFabricatingAPositionReceipt() {
        val fix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val noFix = MockGpsServiceTest.bestnavAtUtc(1_710_000_001_000L, hasFix = false)
        val cursor = RoverAdmission()
        val worker = ManualExecutor()
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 1"), SessionMode.ROVER)
        var now = 1L
        ReceiverHandleVerification("um980", GENERATION, cursor, worker, policy, { now }, { true }).use { read ->
            val attempt = read.proof.arm(policy)
            fun offer(bytes: ByteArray) {
                read.offer(read.readToken(), cursor.admit(bytes.size, GENERATION), now++, bytes)
                worker.drain()
            }
            fix.forEach { offer(byteArrayOf(it)) }
            val initial = requireNotNull(read.proof.witness(attempt))
            assertEquals(0L, initial.firstFrameStart)
            assertEquals(fix.size.toLong(), initial.receivedMs)
            assertNull(initial.positions.single().receivedMs)
            assertNull(initial.positions.single().candidate)
            offer(fix)
            assertTrue(requireNotNull(read.proof.witness(attempt)).positions.single().candidate != null)
            noFix.forEach { offer(byteArrayOf(it)) }
            val latest = requireNotNull(read.proof.witness(attempt)).positions.single()
            assertEquals(fix.size.toLong() * 2, latest.frameStart)
            assertNull(latest.receivedMs)
            assertNull(latest.candidate, "a checked no-fix vetoes an older fix despite evicted timing")
        }
    }

    @Test
    fun failedOuterChecksumCannotRefreshTheOlderFrameCompletionReceipt() {
        val inner = MockGpsServiceTest.navPvt(1, "07.038")
        val outer = org.rtkcollector.receiver.ublox.UbloxFrame.build(2, 21, inner + ByteArray(32))
        outer[outer.lastIndex] = (outer.last().toInt() xor 1).toByte()
        val boundary = 6 + inner.size
        val first = outer.copyOf(boundary)
        val tail = outer.copyOfRange(boundary, outer.size)
        val cursor = RoverAdmission()
        val worker = ManualExecutor()
        val policy = streamPolicy("ublox-m8t", emptyList(), SessionMode.ROVER)
        var now = 100L
        ReceiverHandleVerification("ublox", GENERATION, cursor, worker, policy, { now }, { false }).use { read ->
            val attempt = read.proof.arm(policy)
            read.offer(read.readToken(), cursor.admit(first.size, GENERATION), now, first)
            worker.drain()
            assertNull(read.proof.witness(attempt))
            now = policy.silenceMs + 101
            read.offer(read.readToken(), cursor.admit(tail.size, GENERATION), now, tail)
            worker.drain()
            val evidence = requireNotNull(read.proof.witness(attempt))
            assertEquals(100L, evidence.latestReceivedMs)
            assertEquals(100L, requireNotNull(read.progress()).validMs)
            assertNull(read.proof.preparePromotion(attempt, policy.silenceMs) { true }, "old nested evidence must not become fresh")
        }
    }

    @Test
    fun streamArmedInsideUndecidedEnvelopeNeedsTopLevelProofOnThatHandle() {
        val embedded = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val actual = MockGpsServiceTest.bestnavAtUtc(1_710_000_001_000L, hasFix = false)
        val header = contradictoryObservationHeader(embedded, 164)
        val cursor = RoverAdmission()
        val worker = ManualExecutor()
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 1"), SessionMode.ROVER)
        ReceiverHandleVerification("um980", GENERATION, cursor, worker, policy, { 10L }, { true }).use { read ->
            fun offer(bytes: ByteArray, time: Long) {
                read.offer(read.readToken(), cursor.admit(bytes.size, GENERATION), time, bytes)
                worker.drain()
            }
            offer(header.copyOf(26), 1)
            val attempt = read.proof.arm(policy)
            offer(byteArrayOf(header[26]), 2)
            offer(byteArrayOf(header[27]) + embedded, 3)
            assertNull(read.proof.witness(attempt), "stream arm is not a framing boundary")
            offer(ByteArray(164 - embedded.size) + actual, 4)
            val proof = requireNotNull(read.proof.witness(attempt))
            assertEquals(192L, proof.firstFrameStart)
            assertEquals(4L, proof.receivedMs)
        }
    }

    @Test
    fun provisionalOverflowAndRearmDoNotExposeTheInteriorOnTheSameHandle() {
        val navigation = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val header = contradictoryObservationHeader(navigation)
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 1"), SessionMode.ROVER)
        val worker = ManualExecutor()
        ReceiverVerificationTap("um980", worker).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            tap.offer(ATTEMPT, span(0, header), 1, header)
            worker.drain()
            val extra = byteArrayOf(0)
            repeat(17) { index -> tap.offer(ATTEMPT, span(header.size.toLong() + index, extra), 2L + index, extra) }
            assertTrue(tap.attemptFailed(ATTEMPT))
            val next = header.size.toLong() + 17
            tap.arm(GENERATION, ATTEMPT + 1, next, policy)
            tap.offer(ATTEMPT + 1, span(next, navigation), 20, navigation)
            worker.drain()
            assertNull(tap.proofAt(ATTEMPT + 1), "same-handle rearm cannot prove an interior frame")
            val reopened = next + navigation.size
            tap.arm(GENERATION + 1, ATTEMPT + 2, reopened, policy)
            tap.offer(ATTEMPT + 2, span(reopened, navigation, GENERATION + 1), 21, navigation)
            worker.drain()
            assertEquals(21L, tap.proofAt(ATTEMPT + 2))
        }
    }

    @Test
    fun validFrameAndInvalidSuffixInTheSameReadKeepSeparateReceiptEvidence() {
        val navigation = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L, hasFix = false)
        val first = navigation + contradictoryObservationHeader(navigation)
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 1"), SessionMode.ROVER)
        val worker = ManualExecutor()
        ReceiverVerificationTap("um980", worker, continuous = true).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            tap.offer(ATTEMPT, span(0, first), 1, first)
            worker.drain()
            val progress = requireNotNull(tap.progress())
            assertEquals(navigation.size.toLong(), progress.validEnd)
            assertEquals(first.size.toLong(), progress.checkedProtocolEnd)
            assertEquals(navigation.size.toLong(), progress.invalidStart)
            assertEquals(1L, progress.invalidSinceMs)
            var cursor = first.size.toLong()
            for (second in listOf(5, 10, 15)) {
                tap.offer(ATTEMPT, span(cursor, navigation), 1 + second * 1_000L, navigation)
                cursor += navigation.size
                worker.drain()
            }
            val current = requireNotNull(tap.progress())
            assertEquals(1L, current.invalidSinceMs)
            assertEquals(15_001L, current.invalidReceivedMs)
            assertEquals(1L, current.validMs)
        }
    }

    @Test
    fun contradictoryEnvelopeAdvancesInvalidReceiptsWithoutPromotingInteriorNavigation() {
        val navigation = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val header = contradictoryObservationHeader(navigation)
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 1"), SessionMode.ROVER)
        for (continuous in listOf(false, true)) {
            val worker = ManualExecutor()
            ReceiverVerificationTap("um980", worker, continuous = continuous).use { tap ->
                tap.arm(GENERATION, ATTEMPT, 0, policy)
                tap.offer(ATTEMPT, span(0, header), 1, header)
                worker.drain()
                var cursor = header.size.toLong()
                for (second in 1..15) {
                    tap.offer(ATTEMPT, span(cursor, navigation), 1 + second * 1_000L, navigation)
                    cursor += navigation.size
                    worker.drain()
                    assertNull(tap.proofAt(ATTEMPT))
                }
                if (continuous) {
                    val progress = requireNotNull(tap.progress())
                    assertEquals(cursor, progress.checkedProtocolEnd)
                    assertEquals(1L, progress.invalidSinceMs)
                    assertEquals(15_001L, progress.invalidReceivedMs)
                    assertTrue(progress.recoveryPositions.isEmpty())
                } else {
                    val progress = requireNotNull(tap.retryProgress(ATTEMPT))
                    assertEquals(cursor, progress.checkedFaultAfter)
                    assertNull(progress.pendingFrameStart)
                }
            }
        }
    }

    private fun contradictoryObservationHeader(navigation: ByteArray, payloadBytes: Int = 65524): ByteArray =
        navigation.copyOf(28).apply {
            this[4] = 12
            this[5] = 0
            this[6] = payloadBytes.toByte()
            this[7] = (payloadBytes ushr 8).toByte()
            fill(0, 24)
        }

    @Test
    fun navigationBeforeObservationsInOneReadStillSuppliesRecoveryPosition() {
        val worker = ManualExecutor()
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05", "OBSVMB COM1 0.5"), SessionMode.ROVER)
        val fix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val observation = ByteArray(24 + 4 + 4)
        fix.copyInto(observation, endIndex = 24)
        val header = java.nio.ByteBuffer.wrap(observation).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.putShort(4, 12)
        header.putShort(6, 4)
        var crc = 0u
        for (index in 0 until observation.size - 4) {
            crc = crc xor observation[index].toUByte().toUInt()
            repeat(8) { crc = (crc shr 1) xor if (crc and 1u != 0u) 0xedb88320u else 0u }
        }
        header.putInt(observation.size - 4, crc.toInt())
        assertEquals(fix.size, ExpectedReceiverStream("um980", policy).lastMatchStart(fix + observation))

        ReceiverVerificationTap("um980", worker).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            val read = fix + observation
            tap.offer(ATTEMPT, span(0, read), 120, read)
            worker.drain()
            val witness = requireNotNull(tap.witness(ATTEMPT))
            assertEquals(120L, witness.receivedMs)
            assertEquals(48.0 + 7.038 / 60.0, requireNotNull(witness.positions.single().candidate).latDeg, 0.000001)
        }
        ReceiverVerificationTap("um980", worker).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            tap.offer(ATTEMPT, span(0, observation), 100, observation)
            worker.drain()
            assertTrue(requireNotNull(tap.witness(ATTEMPT)).positions.isEmpty())
            tap.offer(ATTEMPT, span(observation.size.toLong(), fix), 140, fix)
            worker.drain()
            val witness = requireNotNull(tap.witness(ATTEMPT))
            assertEquals(100L, witness.receivedMs, "later navigation must not move original stream proof")
            assertEquals(140L, witness.positions.single().receivedMs)
            assertEquals("UM980-BESTNAV", witness.positions.single().source)
        }
    }

    @Test
    fun splitCheckedProofCarriesItsOwnPositionAndRetiresWithTheAttempt() {
        val worker = ManualExecutor()
        val policy = streamPolicy("um980", listOf("GNGGA COM1 1"), SessionMode.ROVER)
        val payload = "GNGGA,120000,5000.000,N,01400.000,E,1,09,1.0,100.0,M,40.0,M,,"
        val checksum = payload.fold(0) { crc, char -> crc xor char.code }
        val frame = ("$" + payload + "*" + "%02X".format(checksum) + "\r\n").encodeToByteArray()
        val first = frame.copyOf(20)
        val second = frame.copyOfRange(20, frame.size)
        ReceiverVerificationTap("um980", worker).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            tap.offer(ATTEMPT, span(0, first), 100, first)
            worker.drain()
            assertNull(tap.witness(ATTEMPT))
            tap.offer(ATTEMPT, span(first.size.toLong(), second), 120, second)
            worker.drain()
            val witness = requireNotNull(tap.witness(ATTEMPT))
            assertEquals(120L, witness.receivedMs)
            assertEquals(100L, witness.positions.single().receivedMs, "the age starts with the first received byte")
            assertEquals(50.0, requireNotNull(witness.positions.single().candidate).latDeg, 0.000001)
            tap.arm(GENERATION, ATTEMPT + 1, frame.size.toLong(), policy)
            assertNull(tap.witness(ATTEMPT))
            assertNull(tap.witness(ATTEMPT + 1))
        }
    }

    @Test
    fun newerFrameWithEvictedReceiptInvalidatesEarlierPositionInBothVerifierModes() {
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        val fix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val noFix = MockGpsServiceTest.bestnavAtUtc(1_710_000_001_000L, hasFix = false)
        for (continuous in listOf(false, true)) {
            val worker = ManualExecutor()
            val admission = RoverAdmission()
            ReceiverVerificationTap("um980", worker, continuous = continuous).use { tap ->
                tap.arm(GENERATION, ATTEMPT, 0, policy)
                if (continuous) admission.beginRecovery(GENERATION, 100)
                fun positions() = if (continuous) requireNotNull(tap.progress()).recoveryPositions
                    else requireNotNull(tap.witness(ATTEMPT)).positions
                tap.offer(ATTEMPT, admission.admit(fix.size, GENERATION), 100, fix)
                worker.drain()
                assertTrue(positions().single().candidate != null)
                noFix.forEachIndexed { index, value ->
                    val byte = byteArrayOf(value)
                    tap.offer(ATTEMPT, admission.admit(1, GENERATION), 101L + index, byte)
                    worker.drain()
                }
                val latest = positions().single()
                assertEquals(fix.size.toLong(), latest.frameStart)
                assertNull(latest.receivedMs, "frame completion must not fabricate a new position timestamp")
                assertNull(latest.candidate, "a checked no-fix must supersede the earlier fix")
            }
        }
    }

    @Test
    fun recoveryBoundaryTravelsWithTheFirstAdmittedReadEvenIfEarlierInputIsStillQueued() {
        val worker = ManualExecutor()
        val admission = RoverAdmission()
        val fix = MockGpsServiceTest.bestnavAtUtc(1_710_000_000_000L)
        val policy = streamPolicy("um980", listOf("BESTNAVB COM1 0.05"), SessionMode.ROVER)
        ReceiverHandleVerification("um980", GENERATION, admission, worker, policy,
            { 120L }, { true }).use { verification ->
            val before = admission.admit(fix.size, GENERATION)
            assertEquals(fix.size.toLong(), verification.beginSameHandleRecovery(120))
            val first = admission.admit(fix.size, GENERATION)
            val second = admission.admit(fix.size, GENERATION)
            val token = verification.readToken()
            verification.offer(token, before, 120, fix)
            assertNull(verification.firstSameHandleRecoveryRx(), "same-clock pre-boundary data is not recovery")
            verification.offer(token, first, 120, fix)
            verification.offer(token, second, 121, fix)
            assertEquals(first.rxEnd, requireNotNull(verification.firstSameHandleRecoveryRx()).end)
            worker.drain()
            val progress = requireNotNull(verification.progress())
            assertEquals(120L, requireNotNull(progress.firstRecoveryStream).receivedMs)
            assertEquals(second.rxStart, progress.recoveryPositions.single().frameStart)
            verification.finishSameHandleRecovery()
            assertNull(verification.firstSameHandleRecoveryRx())
            assertNull(admission.admit(fix.size, GENERATION).recovery)
        }
    }

    @Test
    fun corruptionNeverClearsConnection() {
        val policy = streamPolicy("um980", listOf("GNGGA COM1 1"), SessionMode.ROVER)
        val noFix = "\$GNGGA,120000,5000.000,N,01400.000,E,0,00,99.9,,,,,,*57\r\n".toByteArray(Charsets.US_ASCII)
        for (total in listOf(66_470, 71_487)) {
            val monitor = RecordingHealthMonitor().apply { reset(0) }
            val alarm = ReceiverAlarmRecovery(policy.silenceMs).apply {
                lost(detached = true)
                reopened(replayedCommands = true, now = 0, promoted = false)
            }
            val worker = ManualExecutor()
            ReceiverVerificationTap("um980", worker).use { tap ->
                tap.arm(GENERATION, ATTEMPT, 0, policy)
                var cursor = 0L
                repeat(15) { second ->
                    val size = total / 15 + if (second < total % 15) 1 else 0
                    val invalid = ByteArray(size) { 0x55 }
                    val now = second * 1_000L
                    assertTrue(monitor.recordReceiverRead(size, now).isEmpty())
                    monitor.recordReceiverProtocolBytes(size, now)
                    tap.offer(ATTEMPT, span(cursor, invalid), now, invalid)
                    cursor += size
                    worker.drain()
                    assertNull(tap.proofAt(ATTEMPT))
                    assertTrue(monitor.checkReceiverProtocol(now, true, "um980").isEmpty())
                }
                assertEquals(total.toLong(), cursor)
                assertFalse(alarm.lost(detached = true), "A provisional reopen must retain the original incident")
                monitor.receiverReopened(14_999)
                alarm.reopened(replayedCommands = true, now = 14_999, promoted = false)
                tap.arm(GENERATION + 1, ATTEMPT + 1, cursor, policy)
                assertTrue(monitor.checkReceiverProtocol(14_999, true, "um980").isEmpty())
                val stale = monitor.checkReceiverProtocol(15_000, true, "um980").single()
                    as RecordingHealthEvent.ReceiverProtocolStalled
                assertEquals(15_000L, stale.staleForMillis)
                assertEquals(total.toLong(), stale.bytesSinceLastValidFrame)
                tap.offer(ATTEMPT, span(cursor, noFix), 15_000, noFix)
                worker.drain()
                assertNull(tap.proofAt(ATTEMPT + 1))
                tap.offer(ATTEMPT + 1, span(cursor, noFix, GENERATION + 1), 15_001, noFix)
                worker.drain()
                val proofTime = checkNotNull(tap.proofAt(ATTEMPT + 1))
                assertEquals(15_001L, proofTime)
                assertTrue(alarm.streamVerified(proofTime))
                assertFalse(alarm.streamVerified(proofTime), "A proof can clear the incident only once")
                assertEquals(listOf(RecordingHealthEvent.ReceiverProtocolRecovered("um980")),
                    monitor.recordValidReceiverProtocolFrame(proofTime, "um980"))
            }
        }
    }

    @Test
    fun framedVersionIsRateEvidenceButOnlyFreshConfiguredFramesProveTheStream() {
        val worker = ManualExecutor()
        ReceiverVerificationTap("um980", worker).use { tap ->
            val nmea = "\$GNGGA,120000,5000.000,N,01400.000,E,0,00,99.9,,,,,,*57\r\n".toByteArray(Charsets.US_ASCII)
            val policy = streamPolicy("um980", listOf("GNGGA COM1 1"), SessionMode.ROVER)
            tap.arm(GENERATION, ATTEMPT, 0, streamPolicy = policy)
            tap.offer(ATTEMPT, span(0, reply), 110, reply)
            worker.drain()
            assertNull(tap.proofAt(ATTEMPT))
            val start = reply.size.toLong()
            val bad = nmea.copyOf().apply { set(lastIndex - 2, '0'.code.toByte()) }
            tap.offer(ATTEMPT, span(start, bad), 111, bad)
            worker.drain()
            assertNull(tap.proofAt(ATTEMPT))
            val head = nmea.copyOfRange(0, 7)
            val rest = nmea.copyOfRange(7, nmea.size)
            tap.offer(ATTEMPT, span(start + bad.size, head), 112, head)
            worker.drain()
            assertNull(tap.proofAt(ATTEMPT))
            tap.offer(ATTEMPT, span(start + bad.size + head.size, rest), 113, rest)
            worker.drain()
            assertEquals(113L, tap.proofAt(ATTEMPT))
        }
    }

    @Test
    fun saturatedOrClosedTapCannotPublishAQueuedValidReply() {
        val worker = ManualExecutor()
        val tap = ReceiverVerificationTap("um980", worker)
        tap.arm(GENERATION, ATTEMPT, 0)
        tap.offer(ATTEMPT, span(0, reply), 110, reply)
        val noise = byteArrayOf(1)
        repeat(64) { index ->
            tap.offer(ATTEMPT, span(reply.size.toLong() + index, noise), 111L + index, noise)
        }
        worker.drain()
        assertEquals(RateProof.INCONCLUSIVE, tap.proofFor(ATTEMPT))
        tap.arm(GENERATION, ATTEMPT + 1, 512)
        tap.offer(ATTEMPT + 1, span(512, reply), 200, reply)
        tap.close()
        worker.drain()
        assertEquals(RateProof.INCONCLUSIVE, tap.proofFor(ATTEMPT + 1))
    }

    @Test
    fun lateReadCannotAnswerNewProbe() = rejectsThenAcceptsFresh { tap, _ ->
        tap.arm(GENERATION, OLD_ATTEMPT, 0)
        tap.arm(GENERATION, ATTEMPT, 0)
        // The old read completed after arm, so its receipt and admission both look fresh.
        tap.offer(OLD_ATTEMPT, span(0, reply), 110, reply)
    }

    @Test
    fun queuedValidPacketCannotPublishAfterRearm() = rejectsThenAcceptsFresh { tap, _ ->
        tap.arm(GENERATION, OLD_ATTEMPT, 0)
        tap.offer(OLD_ATTEMPT, span(0, reply), 100, reply)
        tap.arm(GENERATION, ATTEMPT, reply.size.toLong())
    }

    @Test
    fun splitSyncCannotCrossProbeBoundary() = rejectsThenAcceptsFresh { tap, worker ->
        val sync = reply.copyOfRange(0, 1)
        val tail = reply.copyOfRange(1, reply.size)
        tap.arm(GENERATION, OLD_ATTEMPT, 0)
        tap.offer(OLD_ATTEMPT, span(0, sync), 100, sync)
        worker.drain()
        tap.arm(GENERATION, ATTEMPT, 1)
        tap.offer(ATTEMPT, span(1, tail), 110, tail)
    }

    @Test
    fun frameOverlappingFirstOffsetCannotProveRate() = rejectsThenAcceptsFresh { tap, _ ->
        tap.arm(GENERATION, ATTEMPT, 1)
        tap.offer(ATTEMPT, span(0, reply), 110, reply)
    }

    @Test
    fun fragmentsCannotJoinAcrossDroppedChunk() = rejectsThenAcceptsFresh { tap, worker ->
        val head = reply.copyOfRange(0, 12)
        val tail = reply.copyOfRange(12, reply.size)
        tap.arm(GENERATION, ATTEMPT, 0)
        tap.offer(ATTEMPT, span(0, head), 100, head)
        worker.drain()
        // Concatenation would be a valid reply, but the RX cursor shows a hole.
        tap.offer(ATTEMPT, span(15, tail), 110, tail)
    }

    @Test
    fun validReplyFromReplacedHandleCannotProveRate() = rejectsThenAcceptsFresh { tap, _ ->
        tap.arm(GENERATION, ATTEMPT, 0)
        tap.offer(ATTEMPT, span(0, reply, generation = GENERATION - 1), 110, reply)
    }

    @Test
    fun embeddedVersionTextAndQueryEchoCannotProveRate() = rejectsThenAcceptsFresh { tap, _ ->
        val noise = "noise VERSIONA,79,GPS;\"UM980\",\"R4.10\"\r\nVERSIONA\r\n".toByteArray()
        tap.arm(GENERATION, ATTEMPT, 0)
        tap.offer(ATTEMPT, span(0, noise), 110, noise)
    }

    @Test
    fun unknownInterruptedSentenceNeedsAFreshPhysicalHandleBeforeProof() {
        val worker = ManualExecutor()
        val policy = streamPolicy("um980", emptyList(), SessionMode.ROVER)
        val frame = "\$GNGGA,120000,5000.000,N,01400.000,E,0,00,99.9,,,,,,*57\r\n".encodeToByteArray()
        ReceiverVerificationTap("um980", worker, continuous = true).use { tap ->
            val prefix = frame.copyOf(12)
            val tail = frame.copyOfRange(12, frame.size)
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            tap.offer(ATTEMPT, span(0, prefix), 100, prefix)
            worker.drain()
            tap.offer(ATTEMPT, span(14, tail), 200, tail)
            worker.drain()
            val afterGap = checkNotNull(tap.progress())
            assertEquals(1L, afterGap.gap)
            assertEquals(Long.MIN_VALUE, afterGap.validMs)
            tap.offer(ATTEMPT, span(afterGap.end, frame), 300, frame)
            worker.drain()
            assertTrue(tap.cannotEstablishBoundary())
            assertEquals(Long.MIN_VALUE, tap.progress()?.validMs)
            val newStart = afterGap.end + frame.size
            tap.arm(GENERATION + 1, ATTEMPT + 1, newStart, policy)
            tap.offer(ATTEMPT + 1, span(newStart, frame, GENERATION + 1), 400, frame)
            worker.drain()
            assertFalse(tap.cannotEstablishBoundary())
            assertEquals(newStart, tap.progress()?.validStart)
            assertEquals(400L, tap.progress()?.validMs)
        }
    }

    @Test
    fun opaqueProofRequiresSustainedPostBoundaryTraffic() {
        val worker = ManualExecutor()
        val policy = streamPolicy("opaque-bytes", emptyList(), SessionMode.ROVER)
        ReceiverVerificationTap("opaque-bytes", worker).use { tap ->
            tap.arm(GENERATION, ATTEMPT, 0, policy)
            val byte = byteArrayOf(1)
            for ((offset, now) in listOf(0L, 10_000L, 15_000L, 19_999L, 20_000L).withIndex()) {
                tap.offer(ATTEMPT, span(offset.toLong(), byte), now, byte)
                worker.drain()
                assertEquals(now.takeIf { it == 20_000L }, tap.proofAt(ATTEMPT))
            }
        }
    }

    private fun rejectsThenAcceptsFresh(offerStale: (ReceiverVerificationTap, ManualExecutor) -> Unit) {
        assertEquals(FirmwareVersion("UM980", "R4.10"), FirmwareProtocol.forFamily("um980")!!.accept(reply))
        val worker = ManualExecutor()
        ReceiverVerificationTap(family = "um980", worker = worker).use { tap ->
            offerStale(tap, worker)
            worker.drain()
            val staleProof = tap.proofFor(ATTEMPT)
            assertNotEquals(RateProof.VERIFIED, staleProof)

            val freshAttempt = ATTEMPT + 1
            tap.arm(GENERATION, freshAttempt, 512)
            tap.offer(freshAttempt, span(512, reply), 120, reply)
            assertNotEquals(RateProof.VERIFIED, tap.proofFor(freshAttempt), "Do not decode inline on RX")
            worker.drain()
            assertEquals(RateProof.VERIFIED, tap.proofFor(freshAttempt), "Fresh control must reach the mailbox")
        }
    }

    private fun span(start: Long, bytes: ByteArray, generation: Long = GENERATION) =
        RxAdmission(start, start + bytes.size, generation, null)

    private class ManualExecutor : Executor {
        private val queued = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            queued.addLast(command)
        }

        fun drain() {
            while (queued.isNotEmpty()) queued.removeFirst().run()
        }
    }

    private companion object {
        const val GENERATION = 4L
        const val OLD_ATTEMPT = 7L
        const val ATTEMPT = 8L

        val reply: ByteArray = run {
            val body = "VERSIONA,79,GPS,FINE,2326,378237000,15434,0,18,889;\"UM980\",\"R4.10\""
            var crc = 0u
            body.forEach { ch ->
                crc = crc xor ch.code.toUInt()
                repeat(8) { crc = if (crc and 1u != 0u) (crc shr 1) xor 0xedb88320u else crc shr 1 }
            }
            ("#$body*${crc.toString(16).padStart(8, '0')}\r\n").toByteArray()
        }
    }
}
