package org.rtkcollector.app.alarms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NtripAlarmTrackerTest {
    private val defaults = AlarmSettingsSnapshot.defaults()

    private fun category(direction: TransferDirection, phase: TransferPhase): AlarmCategory = when (direction) {
        TransferDirection.DOWNLOAD -> if (phase == TransferPhase.INITIAL) AlarmCategory.DOWNLOAD_START_FAILED else AlarmCategory.DOWNLOAD_INTERRUPTED
        TransferDirection.UPLOAD -> if (phase == TransferPhase.INITIAL) AlarmCategory.UPLOAD_START_FAILED else AlarmCategory.UPLOAD_INTERRUPTED
    }

    private fun settings(initial: Int, established: Int, recovery: Int): AlarmSettingsSnapshot = defaults.copy(
        categories = defaults.categories.mapValues { (key, value) ->
            when (key) {
                AlarmCategory.DOWNLOAD_START_FAILED, AlarmCategory.UPLOAD_START_FAILED -> value.copy(delaySeconds = initial)
                AlarmCategory.DOWNLOAD_INTERRUPTED, AlarmCategory.UPLOAD_INTERRUPTED -> value.copy(delaySeconds = established)
                else -> value
            }
        },
        ntripRecoverySeconds = recovery,
    )

    private class Fixture(val direction: TransferDirection, val settings: AlarmSettingsSnapshot) {
        val tracker = NtripAlarmTracker(direction)
        fun event(time: Long, kind: TransferEvidenceKind, attempt: Long = 1, source: Long = 1,
            reason: TransferReason = TransferReason.NONE): List<TransferChange> =
            tracker.accept(TransferEvidence(source, attempt, time, kind, reason), settings)
        fun tick(time: Long) = tracker.tick(time, settings)
    }

    private fun assertChange(changes: List<TransferChange>, direction: TransferDirection,
        phase: TransferPhase, kind: TransferChangeKind, source: Long = 1) {
        val change = changes.single()
        assertEquals(source, change.sourceGeneration)
        assertEquals(phase, change.phase)
        assertEquals(category(direction, phase), change.category)
        assertEquals(kind, change.kind)
    }

    @Test fun initialThenInterrupted() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, defaults)
            assertTrue(f.event(0, TransferEvidenceKind.ENABLE).isEmpty())
            assertTrue(f.event(10_000, TransferEvidenceKind.RETRY, attempt = 2).isEmpty())
            assertTrue(f.tick(29_999).isEmpty())
            assertChange(f.tick(30_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertTrue(f.tick(30_001).isEmpty())
            assertTrue(f.event(31_000, TransferEvidenceKind.PAYLOAD, attempt = 2).isEmpty())
            assertTrue(f.event(39_000, TransferEvidenceKind.DISCONNECT, attempt = 2, reason = TransferReason.NETWORK_FAILURE).isEmpty())
            assertTrue(f.event(40_000, TransferEvidenceKind.RETRY, attempt = 3).isEmpty())
            for (second in 41..50) assertTrue(f.event(second * 1_000L, TransferEvidenceKind.PAYLOAD, attempt = 3).isEmpty())
            assertChange(f.event(51_000, TransferEvidenceKind.PAYLOAD, attempt = 3), direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)
            assertTrue(f.tick(65_999).isEmpty())
            assertChange(f.tick(66_000), direction, TransferPhase.ESTABLISHED, TransferChangeKind.RAISE)
        }
    }

    @Test fun customDelayAndRecoveryBounds() {
        for (direction in TransferDirection.entries) for (seconds in listOf(1, 120)) {
            val f = Fixture(direction, settings(seconds, seconds, seconds))
            val delay = seconds * 1_000L
            f.event(0, TransferEvidenceKind.ENABLE)
            assertTrue(f.tick(delay - 1).isEmpty())
            assertChange(f.tick(delay), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            val start = delay + 1_000
            for (step in 0 until seconds * 2) assertTrue(f.event(start + step * 500L, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertChange(f.event(start + delay, TransferEvidenceKind.PAYLOAD), direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)
            assertTrue(f.tick(start + 2 * delay - 1).isEmpty())
            assertChange(f.tick(start + 2 * delay), direction, TransferPhase.ESTABLISHED, TransferChangeKind.RAISE)
        }
    }

    @Test fun singlePayloadDoesNotProveStabilityAndFirstSuccessDoesNotRecover() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            assertTrue(f.event(1_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertChange(f.tick(16_000), direction, TransferPhase.ESTABLISHED, TransferChangeKind.RAISE)
            assertTrue(f.event(17_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertTrue(f.tick(27_000).isEmpty())
            assertTrue(f.event(33_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            for (second in 34..42) assertTrue(f.event(second * 1_000L, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertChange(f.event(43_000, TransferEvidenceKind.PAYLOAD), direction, TransferPhase.ESTABLISHED, TransferChangeKind.RECOVER)
        }
    }

    @Test fun staleAttemptCannotHealAndReplacementRetires() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            assertChange(f.tick(30_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            f.event(31_000, TransferEvidenceKind.RETRY, attempt = 2)
            for (second in 32..43) assertTrue(f.event(second * 1_000L, TransferEvidenceKind.PAYLOAD, attempt = 1).isEmpty())
            for (second in 44..53) assertTrue(f.event(second * 1_000L, TransferEvidenceKind.PAYLOAD, attempt = 2).isEmpty())
            assertChange(f.event(54_000, TransferEvidenceKind.PAYLOAD, attempt = 2), direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)
            assertChange(f.tick(69_000), direction, TransferPhase.ESTABLISHED, TransferChangeKind.RAISE)
            assertChange(f.event(70_000, TransferEvidenceKind.RETIRE, attempt = 2), direction, TransferPhase.ESTABLISHED, TransferChangeKind.RETIRE)
            assertTrue(f.event(71_000, TransferEvidenceKind.ENABLE, source = 2).isEmpty())
            assertTrue(f.event(72_000, TransferEvidenceKind.PAYLOAD, attempt = 2, source = 1).isEmpty())
            assertTrue(f.tick(100_999).isEmpty())
            assertChange(f.tick(101_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE, source = 2)
        }
    }

    @Test fun waitsPauseAndRestartDelayAndRecovery() {
        for (direction in TransferDirection.entries) {
            val initial = category(direction, TransferPhase.INITIAL)
            val repeating = defaults.copy(categories = defaults.categories +
                (initial to defaults.categories.getValue(initial).copy(repeat = true)))
            val f = Fixture(direction, repeating)
            f.event(0, TransferEvidenceKind.ENABLE)
            f.event(20_000, TransferEvidenceKind.WAIT, reason = TransferReason.MISSING_PREREQUISITE)
            assertTrue(f.tick(80_000).isEmpty())
            f.event(80_000, TransferEvidenceKind.ELIGIBLE)
            assertTrue(f.tick(109_999).isEmpty())
            assertChange(f.tick(110_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertChange(f.event(111_000, TransferEvidenceKind.WAIT, reason = TransferReason.SAFETY_SUSPENSION), direction, TransferPhase.INITIAL, TransferChangeKind.PAUSE)
            assertTrue(f.tick(200_000).isEmpty())
            assertChange(f.event(200_000, TransferEvidenceKind.ELIGIBLE), direction, TransferPhase.INITIAL, TransferChangeKind.WAIT_CLEARED)
            assertTrue(f.tick(229_999).isEmpty())
            assertChange(f.tick(230_000), direction, TransferPhase.INITIAL, TransferChangeKind.RESUME_REPEATS)
        }
    }

    @Test fun independentRejectionDuringWaitIsNotSuppressed() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            f.event(1_000, TransferEvidenceKind.WAIT, reason = TransferReason.MISSING_PREREQUISITE)
            val raised = f.event(2_000, TransferEvidenceKind.REJECTION, reason = TransferReason.AUTHENTICATION)
            assertChange(raised, direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertTrue(raised.single().waiting)
            val cleared = f.event(3_000, TransferEvidenceKind.ELIGIBLE)
            assertChange(cleared, direction, TransferPhase.INITIAL, TransferChangeKind.WAIT_CLEARED)
            assertEquals(false, cleared.single().waiting)
            assertTrue(f.tick(33_000).isEmpty())
        }
    }

    @Test fun definitiveRejectionsAreImmediateInBothPhases() {
        val reasons = listOf(TransferReason.AUTHENTICATION, TransferReason.AUTHORIZATION,
            TransferReason.TLS_VALIDATION, TransferReason.NONRETRYABLE_DENIAL)
        for (direction in TransferDirection.entries) for (phase in TransferPhase.entries) for (reason in reasons) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            if (phase == TransferPhase.ESTABLISHED) assertTrue(f.event(100, TransferEvidenceKind.PAYLOAD).isEmpty())
            val changes = f.event(200, TransferEvidenceKind.REJECTION, reason = reason)
            assertChange(changes, direction, phase, TransferChangeKind.RAISE)
            assertEquals(reason, changes.single().reason)
            assertTrue(f.tick(201).isEmpty())
        }
    }

    @Test fun independentDirections() {
        val download = Fixture(TransferDirection.DOWNLOAD, defaults)
        val upload = Fixture(TransferDirection.UPLOAD, defaults)
        download.event(0, TransferEvidenceKind.ENABLE)
        upload.event(0, TransferEvidenceKind.ENABLE)
        assertTrue(download.event(1_000, TransferEvidenceKind.PAYLOAD).isEmpty())
        assertChange(download.tick(16_000), TransferDirection.DOWNLOAD, TransferPhase.ESTABLISHED, TransferChangeKind.RAISE)
        assertTrue(upload.tick(29_999).isEmpty())
        assertChange(upload.tick(30_000), TransferDirection.UPLOAD, TransferPhase.INITIAL, TransferChangeKind.RAISE)
    }

    @Test fun exactStaleBoundaryBreaksRecovery() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, settings(1, 1, 1))
            f.event(0, TransferEvidenceKind.ENABLE)
            assertChange(f.tick(1_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertTrue(f.event(2_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertTrue(f.event(3_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertTrue(f.event(3_500, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertChange(f.event(4_000, TransferEvidenceKind.PAYLOAD), direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)
            assertTrue(f.tick(4_001).isEmpty())
        }
    }

    @Test fun endedAndOutOfOrderAttemptsCannotHeal() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            assertChange(f.tick(30_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            f.event(31_000, TransferEvidenceKind.DISCONNECT, reason = TransferReason.NETWORK_FAILURE)
            assertTrue(f.event(32_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            f.event(33_000, TransferEvidenceKind.RETRY, attempt = 2)
            assertTrue(f.event(32_500, TransferEvidenceKind.PAYLOAD, attempt = 2).isEmpty())
            for (second in 34..43) assertTrue(f.event(second * 1_000L, TransferEvidenceKind.PAYLOAD, attempt = 2).isEmpty())
            assertChange(f.event(44_000, TransferEvidenceKind.PAYLOAD, attempt = 2), direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)
            assertTrue(f.event(45_000, TransferEvidenceKind.PAYLOAD, attempt = 2).isEmpty())
        }
    }

    @Test fun waitResetsRecoveryAndIndependentNetworkLossStillRaises() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            assertChange(f.tick(30_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            for (second in 31..35) assertTrue(f.event(second * 1_000L, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertChange(f.event(36_000, TransferEvidenceKind.WAIT, reason = TransferReason.MISSING_PREREQUISITE), direction, TransferPhase.INITIAL, TransferChangeKind.PAUSE)
            f.event(60_000, TransferEvidenceKind.ELIGIBLE)
            for (second in 61..70) assertTrue(f.event(second * 1_000L, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertChange(f.event(71_000, TransferEvidenceKind.PAYLOAD), direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)

            val other = Fixture(direction, defaults)
            other.event(0, TransferEvidenceKind.ENABLE)
            other.event(1_000, TransferEvidenceKind.WAIT, reason = TransferReason.MISSING_PREREQUISITE)
            other.event(2_000, TransferEvidenceKind.DISCONNECT, reason = TransferReason.NETWORK_FAILURE)
            assertTrue(other.tick(31_999).isEmpty())
            assertChange(other.tick(32_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
        }
    }

    @Test fun replacementRetiresOnceAndOldGenerationCannotReturn() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            assertChange(f.tick(30_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertChange(f.event(31_000, TransferEvidenceKind.ENABLE, source = 2), direction, TransferPhase.INITIAL, TransferChangeKind.RETIRE)
            assertTrue(f.event(32_000, TransferEvidenceKind.ENABLE, source = 1).isEmpty())
            assertTrue(f.event(33_000, TransferEvidenceKind.RETIRE, source = 1).isEmpty())
            assertTrue(f.tick(60_999).isEmpty())
            assertChange(f.tick(61_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE, source = 2)
        }
    }

    @Test fun lateFirstPayloadDoesNotEraseAnElapsedInitialDeadline() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            assertChange(f.event(30_000, TransferEvidenceKind.PAYLOAD), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            for (second in 31..39) assertTrue(f.event(second * 1_000L, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertChange(f.event(40_000, TransferEvidenceKind.PAYLOAD), direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)
        }
    }

    @Test fun independentFailureSurvivesWaitInEitherOrder() {
        for (direction in TransferDirection.entries) for (failureFirst in listOf(true, false)) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            if (failureFirst) {
                f.event(1_000, TransferEvidenceKind.DISCONNECT, reason = TransferReason.NETWORK_FAILURE)
                f.event(2_000, TransferEvidenceKind.WAIT, reason = TransferReason.MISSING_PREREQUISITE)
            } else {
                f.event(1_000, TransferEvidenceKind.WAIT, reason = TransferReason.MISSING_PREREQUISITE)
                f.event(2_000, TransferEvidenceKind.DISCONNECT, reason = TransferReason.NETWORK_FAILURE)
            }
            assertTrue(f.event(10_000, TransferEvidenceKind.ELIGIBLE).isEmpty())
            val deadline = if (failureFirst) 31_000L else 32_000L
            assertTrue(f.tick(deadline - 1).isEmpty())
            val raised = f.tick(deadline)
            assertChange(raised, direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertEquals(TransferReason.NETWORK_FAILURE, raised.single().reason)
            assertTrue(f.tick(deadline + 1).isEmpty())
        }
    }

    @Test fun failureBeforeWaitStillRaisesWhileWaiting() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            f.event(1_000, TransferEvidenceKind.DISCONNECT, reason = TransferReason.NETWORK_FAILURE)
            f.event(2_000, TransferEvidenceKind.WAIT, reason = TransferReason.SAFETY_SUSPENSION)
            assertTrue(f.tick(30_999).isEmpty())
            val raised = f.tick(31_000)
            assertChange(raised, direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertTrue(raised.single().waiting)
            assertEquals(TransferReason.NETWORK_FAILURE, raised.single().reason)
        }
    }

    @Test fun recoveryEvidenceHasFifteenSecondCapInBothDirections() {
        for (direction in TransferDirection.entries) for (gap in listOf(14_999L, 15_000L)) {
            val f = Fixture(direction, settings(1, 120, 10))
            f.event(0, TransferEvidenceKind.ENABLE)
            assertChange(f.tick(1_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertTrue(f.event(2_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            val next = f.event(2_000 + gap, TransferEvidenceKind.PAYLOAD)
            if (gap < 15_000) {
                assertChange(next, direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)
            } else {
                assertTrue(next.isEmpty())
                for (second in 1..9) assertTrue(f.event(17_000 + second * 1_000L, TransferEvidenceKind.PAYLOAD).isEmpty())
                assertChange(f.event(27_000, TransferEvidenceKind.PAYLOAD), direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)
            }
        }
    }

    @Test fun tickOvertakingEvidenceDoesNotInventRecoveryOrDiscardRetirement() {
        for (direction in TransferDirection.entries) {
            val f = Fixture(direction, defaults)
            f.event(0, TransferEvidenceKind.ENABLE)
            assertChange(f.tick(30_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertTrue(f.tick(50_000).isEmpty())
            assertTrue(f.event(10_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertTrue(f.event(20_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertTrue(f.event(35_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertTrue(f.event(45_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertTrue(f.event(49_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertTrue(f.event(50_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            for (second in 51..54) assertTrue(f.event(second * 1_000L, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertChange(f.event(55_000, TransferEvidenceKind.PAYLOAD), direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)

            val retired = Fixture(direction, defaults)
            retired.event(0, TransferEvidenceKind.ENABLE)
            assertChange(retired.tick(30_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertTrue(retired.tick(50_000).isEmpty())
            assertChange(retired.event(40_000, TransferEvidenceKind.RETIRE), direction, TransferPhase.INITIAL, TransferChangeKind.RETIRE)
            assertTrue(retired.event(45_000, TransferEvidenceKind.PAYLOAD).isEmpty())
            assertTrue(retired.tick(60_000).isEmpty())
        }
    }

    @Test fun payloadAtIndependentFailureDeadlineCannotEraseIt() {
        for (direction in TransferDirection.entries) {
            fun fixture(): Fixture {
                val f = Fixture(direction, defaults)
                f.event(0, TransferEvidenceKind.ENABLE)
                f.event(1_000, TransferEvidenceKind.WAIT, reason = TransferReason.MISSING_PREREQUISITE)
                f.event(2_000, TransferEvidenceKind.DISCONNECT, reason = TransferReason.NETWORK_FAILURE)
                f.event(10_000, TransferEvidenceKind.ELIGIBLE)
                f.event(11_000, TransferEvidenceKind.RETRY, attempt = 2)
                return f
            }
            val before = fixture()
            assertTrue(before.event(31_999, TransferEvidenceKind.PAYLOAD, attempt = 2).isEmpty())
            assertTrue(before.tick(32_000).isEmpty())

            for (time in listOf(32_000L, 32_001L)) {
                val payloadFirst = fixture()
                val raised = payloadFirst.event(time, TransferEvidenceKind.PAYLOAD, attempt = 2)
                assertChange(raised, direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
                assertEquals(TransferReason.NETWORK_FAILURE, raised.single().reason)
                assertTrue(payloadFirst.tick(time).isEmpty())
                for (second in 1..9) assertTrue(payloadFirst.event(time + second * 1_000L, TransferEvidenceKind.PAYLOAD, attempt = 2).isEmpty())
                assertChange(payloadFirst.event(time + 10_000, TransferEvidenceKind.PAYLOAD, attempt = 2),
                    direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)

                val tickFirst = fixture()
                val tickRaised = tickFirst.tick(time)
                assertChange(tickRaised, direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
                assertEquals(TransferReason.NETWORK_FAILURE, tickRaised.single().reason)
                assertTrue(tickFirst.event(time, TransferEvidenceKind.PAYLOAD, attempt = 2).isEmpty())
                assertTrue(tickFirst.tick(time + 1).isEmpty())
                for (second in 1..10) assertTrue(tickFirst.event(time + second * 1_000L, TransferEvidenceKind.PAYLOAD, attempt = 2).isEmpty())
                assertChange(tickFirst.event(time + 11_000, TransferEvidenceKind.PAYLOAD, attempt = 2),
                    direction, TransferPhase.INITIAL, TransferChangeKind.RECOVER)
            }
        }
    }

    @Test fun overtakenEnableWaitsForOrderedEvidenceBeforeNextTick() {
        for (direction in TransferDirection.entries) {
            val flowing = Fixture(direction, defaults)
            assertTrue(flowing.tick(50_000).isEmpty())
            assertTrue(flowing.event(10_000, TransferEvidenceKind.ENABLE).isEmpty())
            for (second in 11..50) {
                assertTrue(flowing.event(second * 1_000L, TransferEvidenceKind.PAYLOAD).isEmpty())
            }
            assertTrue(flowing.tick(50_000).isEmpty())

            val silent = Fixture(direction, defaults)
            assertTrue(silent.tick(50_000).isEmpty())
            assertTrue(silent.event(10_000, TransferEvidenceKind.ENABLE).isEmpty())
            assertChange(silent.tick(50_000), direction, TransferPhase.INITIAL, TransferChangeKind.RAISE)
            assertTrue(silent.tick(50_001).isEmpty())
        }
    }
}
