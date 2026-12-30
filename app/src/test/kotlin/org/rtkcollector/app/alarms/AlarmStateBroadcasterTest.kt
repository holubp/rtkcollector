package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AlarmStateBroadcasterTest {
    @Test fun latePolicyRetirementCanUpdateOnlyTheCurrentStoppedPresentation() {
        val store = AlarmPresentationStore()
        val proof = TransferIncident(10, TransferDirection.DOWNLOAD, 23)
        val initial = requireNotNull(store.publish(AlarmBroadcastSnapshot(generation = 10)))
        assertNull(store.rememberStoppedRetirements(10, listOf(proof)))
        assertEquals(initial, store.snapshot())
        store.retire(10)
        val stopped = requireNotNull(store.rememberStoppedRetirements(10, listOf(proof)))
        assertEquals(stopped, store.snapshot())
        assertEquals(listOf(proof), stopped.retiredTransferIncidents)
        assertTrue(stopped.rows.isEmpty())
        assertFalse(stopped.audibleEnabled)
        assertNull(store.rememberStoppedRetirements(10, listOf(proof)))
        assertNull(store.publish(AlarmBroadcastSnapshot(generation = 10, message = "Late raise")))
        val next = requireNotNull(store.publish(AlarmBroadcastSnapshot(generation = 11)))
        assertNull(store.rememberStoppedRetirements(10, listOf(proof.copy(physicalAttempt = 24))))
        assertEquals(next, store.snapshot())
    }

    @Test fun delayedPublicationCannotReopenAStoppedSession() {
        val store = AlarmPresentationStore()
        val raise = AlarmBroadcastSnapshot(10, "lost", audibleEnabled = true)
        val before = requireNotNull(store.publish(raise))
        store.retire(10)
        val stopped = store.snapshot()
        assertTrue(stopped.presentationRevision > before.presentationRevision)
        assertFalse(stopped.audibleEnabled)
        assertNull(store.publish(raise))
        assertNull(store.update(10) { it.copy(delivery = "Old alarm failed.") })
        assertEquals(stopped, store.snapshot())
        val restarted = requireNotNull(store.publish(raise.copy(generation = 11)))
        store.retire(10)
        assertEquals(restarted, store.snapshot())
    }

    @Test fun sameGenerationOlderOfferCannotReplacePendingClear() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val delivered = java.util.concurrent.LinkedBlockingQueue<AlarmBroadcastSnapshot>()
        val raise = AlarmBroadcastSnapshot(1, "lost", presentationRevision = 1)
        val clear = AlarmBroadcastSnapshot(1, presentationRevision = 3)
        val broadcaster = AlarmStateBroadcaster { snapshot ->
            if (snapshot == raise) { entered.countDown(); release.await() }
            delivered.offer(snapshot)
        }
        try {
            broadcaster.offer(raise)
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            broadcaster.offer(clear)
            broadcaster.offer(raise.copy(presentationRevision = 2))
            release.countDown()
            assertEquals(raise, delivered.poll(10, TimeUnit.SECONDS))
            assertEquals(clear, delivered.poll(10, TimeUnit.SECONDS))
        } finally { release.countDown(); broadcaster.close() }
    }

    @Test fun `blocked broadcast cannot delay stop acceptance and latest cleared state is delivered`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val cleared = CountDownLatch(1)
        val broadcaster = AlarmStateBroadcaster { snapshot ->
            if (snapshot.message != null) { entered.countDown(); release.await() }
            else cleared.countDown()
        }
        try {
            broadcaster.offer(AlarmBroadcastSnapshot(1, "lost"))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            broadcaster.offer(AlarmBroadcastSnapshot(generation = 1))
            assertEquals(1L, release.count)
            release.countDown()
            assertTrue(cleared.await(10, TimeUnit.SECONDS))
        } finally { release.countDown(); broadcaster.close() }
    }
}
