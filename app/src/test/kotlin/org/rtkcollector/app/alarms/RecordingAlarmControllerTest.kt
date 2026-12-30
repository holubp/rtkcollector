package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.app.ui.dashboard.DashboardErrorSnapshot
import org.rtkcollector.app.ui.dashboard.alarmWarningRows
import org.rtkcollector.app.ui.dashboard.mergeTransferErrorWarning
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class RecordingAlarmControllerTest {
    @Test fun oneCollapsedBatchPublishesRetirementProofsForBothDirectionsWithoutRaisingRows() {
        val begun = CountDownLatch(1)
        val release = CountDownLatch(1)
        val published = LinkedBlockingQueue<AlarmBroadcastSnapshot>()
        val store = AlarmPresentationStore()
        val generation = 7L
        val proofs = TransferDirection.entries.map { TransferIncident(generation, it, 23) }
        val controller = RecordingAlarmController({ 10L }, { desired ->
            published.add(requireNotNull(store.publish(AlarmBroadcastSnapshot(desired.generation,
                rows = desired.activeEpisodes.map(AlarmRow::fromEpisode),
                retiredTransferIncidents = desired.retiredTransferIncidents))))
            if (desired.revision == 1L) {
                begun.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        })
        try {
            assertTrue(controller.post(AlarmCommand.Begin(generation, AlarmSettingsSnapshot.defaults(), 0)))
            assertTrue(begun.await(10, TimeUnit.SECONDS))
            val initial = requireNotNull(published.poll(10, TimeUnit.SECONDS))
            assertTrue(initial.rows.isEmpty())
            assertTrue(initial.retiredTransferIncidents.isEmpty())
            for (proof in proofs) {
                assertTrue(controller.postTransfers(generation, proof.direction, listOf(
                    TransferEvidence(1, 1, 1, TransferEvidenceKind.ENABLE),
                    TransferEvidence(1, 1, 2, TransferEvidenceKind.REJECTION, TransferReason.AUTHORIZATION, proof),
                    TransferEvidence(1, 1, 3, TransferEvidenceKind.RETIRE),
                )))
            }
            release.countDown()
            val clear = requireNotNull(published.poll(10, TimeUnit.SECONDS))
            assertTrue(clear.rows.isEmpty())
            assertEquals(proofs, clear.retiredTransferIncidents)
            assertEquals(proofs, controller.snapshot().retiredTransferIncidents)
            assertEquals(initial.presentationRevision + 1, clear.presentationRevision)
            assertEquals(clear, store.snapshot())
            val rows = alarmWarningRows(generation, clear.rows, false)
            val error = DashboardErrorSnapshot("NTRIP", "DEGRADED", "Delayed HTTP 403")
            for (proof in proofs) {
                assertTrue(mergeTransferErrorWarning(rows, error, true, proof, clear.retiredTransferIncidents).isEmpty())
                val unproved = mergeTransferErrorWarning(rows, error, true, proof.copy(physicalAttempt = 24),
                    clear.retiredTransferIncidents).single()
                assertEquals(error.message, unproved.detail)
            }
        } finally { release.countDown(); controller.close() }
    }

    @Test fun ackTwoEpisodesOneTick() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val controller = RecordingAlarmController({ 100L }, { state ->
            if (state.visibleEpisodes.size == 3) {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        })
        try {
            assertTrue(controller.post(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0)))
            listOf("first", "second", "unchanged").forEachIndexed { index, name ->
                val key = AlarmCauseKey(AlarmCategory.CONNECTION_LOST, "receiver", name)
                assertTrue(controller.post(AlarmCommand.CauseRaised(1, key, name, index + 1L)))
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            val episodes = controller.snapshot().activeEpisodes.associateBy { it.id.cause.code }
            assertTrue(controller.post(AlarmCommand.Acknowledge(1, setOf(episodes.getValue("first").id), 4)))
            assertTrue(controller.post(AlarmCommand.Acknowledge(1, setOf(episodes.getValue("second").id), 5)))
            release.countDown()
            val untouched = episodes.getValue("unchanged").id
            // Permission for one row to be silenced must never silence a third row.
            await { controller.snapshot().audio?.episodeId == untouched }
            assertEquals(episodes.values.map { it.id }.toSet(), controller.snapshot().activeEpisodes.map { it.id }.toSet())
        } finally {
            release.countDown()
            controller.close()
        }
    }

    @Test fun `settings update has one reserved conflated mailbox slot`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val controller = RecordingAlarmController({ 0L }, { state ->
            if (state.revision == 1L) { entered.countDown(); release.await(10, TimeUnit.SECONDS) }
        })
        try {
            assertTrue(controller.post(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0)))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            repeat(128) { index ->
                assertTrue(controller.post(AlarmCommand.CauseRecovered(1,
                    AlarmCauseKey(AlarmCategory.CONNECTION_LOST, "source", index.toString()), 1)))
            }
            assertTrue(controller.post(AlarmCommand.SettingsChanged(1, AlarmSettingsSnapshot.defaults(), 2, 1)))
            assertTrue(controller.post(AlarmCommand.SettingsChanged(1, AlarmSettingsSnapshot.defaults(), 3, 2)))
            assertFalse(controller.post(AlarmCommand.CauseRecovered(1,
                AlarmCauseKey(AlarmCategory.CONNECTION_LOST, "overflow", "x"), 4)))
            release.countDown()
            await { controller.snapshot().settingsRevision == 2L }
        } finally { release.countDown(); controller.close() }
    }
    @Test fun `a detach while navigation is queued survives an immediate read error and old acknowledgement`() {
        val muted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val recovery = ReceiverAlarmRecovery(10_000)
        val key = RecordingAlarmEvidence.CONNECTION
        val controller = RecordingAlarmController({ 100L }, { state ->
            if (state.activeEpisodes.isNotEmpty() && state.audio == null) {
                muted.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        })
        try {
            controller.post(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0))
            recovery.lost()
            controller.post(AlarmCommand.CauseRaised(1, key, "silent", 1))
            await { controller.snapshot().audio != null }
            val first = controller.snapshot().audio!!.episodeId
            controller.post(AlarmCommand.Acknowledge(1, setOf(first), 2))
            assertTrue(muted.await(10, TimeUnit.SECONDS))
            recovery.reopened(replayedCommands = true, now = 3)
            // The replacement handle can detach before the raw append is published.
            assertFalse(recovery.lost())
            val split = recovery.lost(detached = true)
            assertTrue(split)
            assertFalse(recovery.lost(detached = true))
            assertFalse(recovery.navigationFrame(4))
            controller.post(AlarmCommand.CauseRaised(1, key, "detached", 5, split))
            controller.post(AlarmCommand.CauseRaised(1, key, "read error", 6))
            controller.post(AlarmCommand.Acknowledge(1, setOf(first), 7))
            release.countDown()
            await { controller.snapshot().audio?.episodeId?.let { it != first } == true }
        } finally { release.countDown(); controller.close() }
    }

    @Test fun `terminal intent owns a bounded pending decision before policy can consume it`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val controller = RecordingAlarmController({ 0L }, { state ->
            if (state.revision == 1L) { entered.countDown(); release.await(10, TimeUnit.SECONDS) }
        })
        try {
            controller.post(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            controller.post(AlarmCommand.TerminalStop(1, RecordingAlarmEvidence.STORAGE, "failed", 1))
            assertTrue(controller.hasPendingTerminal(1, 1))
            assertFalse(controller.hasPendingTerminal(1, 30_001))
            release.countDown()
            await { controller.snapshot().terminalAlertPending }
            assertTrue(controller.hasPendingTerminal(1, 30_000))
            assertFalse(controller.hasPendingTerminal(1, 30_001))
            val episode = requireNotNull(controller.snapshot().audio).episodeId
            assertTrue(controller.post(AlarmCommand.Acknowledge(1, setOf(episode), 2)))
            await { !controller.hasPendingTerminal(1, 2) }
            controller.userStop(1)
            assertFalse(controller.hasPendingTerminal(1, 2))
        } finally { release.countDown(); controller.close() }
    }
    @Test fun `recovery and immediate refailure create a new audible episode after acknowledgement`() {
        val muted = CountDownLatch(1); val release = CountDownLatch(1)
        val controller = RecordingAlarmController({ 10L }, { state ->
            if (state.activeEpisodes.isNotEmpty() && state.visibleEpisodes.isEmpty() && state.audio == null) {
                muted.countDown(); release.await(10, TimeUnit.SECONDS)
            }
        })
        try {
            controller.post(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0))
            controller.post(AlarmCommand.CauseRaised(1, RecordingAlarmEvidence.CONNECTION, "first", 1))
            await { controller.snapshot().audio != null }
            val previous = controller.snapshot().audio!!.episodeId
            controller.post(AlarmCommand.Acknowledge(1, setOf(previous), 2))
            assertTrue(muted.await(10, TimeUnit.SECONDS))
            assertEquals(previous, controller.snapshot().activeEpisodes.single().id)
            controller.post(AlarmCommand.CauseRecovered(1, RecordingAlarmEvidence.CONNECTION, 3))
            controller.post(AlarmCommand.CauseRaised(1, RecordingAlarmEvidence.CONNECTION, "again", 3))
            release.countDown()
            await { controller.snapshot().audio?.episodeId?.let { it != previous } == true }
            val replacement = controller.snapshot().audio!!.episodeId
            controller.post(AlarmCommand.Acknowledge(1, setOf(previous), 4))
            Thread.sleep(300)
            assertEquals(replacement, controller.snapshot().audio?.episodeId)
        } finally { release.countDown(); controller.close() }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue(condition())
    }
    @Test fun `conflation preserves first valid fix and recovery without mock output`() {
        val clock = AtomicLong(0)
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val lost = CountDownLatch(1); val recovered = CountDownLatch(1)
        val controller = RecordingAlarmController(clock::get, { state ->
            if (state.revision == 1L) { entered.countDown(); release.await(10, TimeUnit.SECONDS) }
            if (state.audio?.episodeId?.cause?.category == AlarmCategory.POSITION_LOST) lost.countDown()
            if (lost.count == 0L && state.visibleEpisodes.isEmpty()) recovered.countDown()
        })
        try {
            controller.post(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            controller.post(AlarmCommand.Position(1, AlarmPositionEvidence("main", 1, 0, true)))
            controller.post(AlarmCommand.Position(1, AlarmPositionEvidence("main", 2, 100, false)))
            clock.set(6_000); release.countDown()
            assertTrue(lost.await(10, TimeUnit.SECONDS))
            clock.set(6_001)
            controller.post(AlarmCommand.Position(1, AlarmPositionEvidence("main", 3, 6_001, true)))
            assertTrue(recovered.await(10, TimeUnit.SECONDS))
        } finally { release.countDown(); controller.close() }
    }
    @Test fun `stop invalidation does not wait for stalled advisory callback`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val invalidated = CountDownLatch(1)
        val controller = RecordingAlarmController({ 0 }, { entered.countDown(); release.await(10, TimeUnit.SECONDS) },
            onInvalidate = { invalidated.countDown() })
        try {
            controller.post(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            controller.userStop(1)
            assertTrue(invalidated.await(1, TimeUnit.SECONDS))
            assertFalse(controller.post(AlarmCommand.CauseRaised(1, RecordingAlarmEvidence.CONNECTION, "late", 1)))
        } finally { release.countDown(); controller.close() }
    }
}
