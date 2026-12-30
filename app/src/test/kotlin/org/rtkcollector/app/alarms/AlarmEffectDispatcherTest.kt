package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class AlarmEffectDispatcherTest {
    private fun desired(revision: Long) = AlarmDesiredState(1, revision, emptyList(), null, false)
    @Test fun `closing drains final visual clear without waiting for a blocked effect`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val cleared = CountDownLatch(1)
        val dispatcher = AlarmEffectDispatcher(AlarmEffect { state, current ->
            if (state.revision == 1L) { entered.countDown(); release.await() }
            if (state.revision == 2L && current()) cleared.countDown()
        }, AlarmEffect { _, _ -> })
        try {
            dispatcher.offer(desired(1)); assertTrue(entered.await(10, TimeUnit.SECONDS))
            dispatcher.invalidate(1); dispatcher.close()
            release.countDown()
            assertTrue(cleared.await(10, TimeUnit.SECONDS))
        } finally { release.countDown(); dispatcher.close() }
    }
    @Test fun `invalidation permits an immediate clear effect for the stopped generation`() {
        val cleared = CountDownLatch(1)
        val dispatcher = AlarmEffectDispatcher(AlarmEffect { state, _ -> if (state.revision == 2L) cleared.countDown() }, AlarmEffect { _, _ -> })
        try {
            dispatcher.offer(desired(1)); dispatcher.invalidate(1)
            assertTrue(dispatcher.offer(desired(2)))
            assertTrue(cleared.await(10, TimeUnit.SECONDS))
        } finally { dispatcher.close() }
    }
    @Test fun `retirement rejects a delayed equal revision offer without blocking the next generation`() {
        fun alarm(generation: Long, revision: Long): AlarmDesiredState {
            val id = AlarmEpisodeId(generation, RecordingAlarmEvidence.CONNECTION, 1)
            return AlarmDesiredState(generation, revision, listOf(AlarmEpisode(id, "lost", false)),
                AlarmAudioSelection(id, AlarmSettingsSnapshot.defaultSound(AlarmCategory.CONNECTION_LOST)), false)
        }
        val published = AtomicInteger()
        val oldCurrent = AtomicReference<() -> Boolean>()
        val initialDelivered = CountDownLatch(1)
        val cleanupEntered = CountDownLatch(1); val releaseCleanup = CountDownLatch(1)
        val clearDelivered = CountDownLatch(1); val releaseClear = CountDownLatch(1)
        val nextAudio = CountDownLatch(1); val nextVisual = CountDownLatch(1)
        val producerReady = CountDownLatch(1); val releaseOffer = CountDownLatch(1); val offerFinished = CountDownLatch(1)
        val staleAccepted = AtomicBoolean(true)
        val dispatcher = AlarmEffectDispatcher(AlarmEffect { state, current ->
            if (current()) when {
                state.generation == 2L -> nextVisual.countDown()
                state.isCancelOnly -> { clearDelivered.countDown(); releaseClear.await(10, TimeUnit.SECONDS) }
                else -> { published.incrementAndGet(); oldCurrent.set(current); initialDelivered.countDown() }
            }
        }, AlarmEffect { state, current ->
            if (state.generation == 2L && current()) nextAudio.countDown()
        }, retireNotifications = {
            cleanupEntered.countDown()
            releaseCleanup.await(10, TimeUnit.SECONDS)
        })
        try {
            assertTrue(dispatcher.offer(alarm(1, 1)))
            assertTrue(initialDelivered.await(10, TimeUnit.SECONDS))
            val stale = alarm(1, 2) // The same revision Stop will assign to its clear.
            thread(isDaemon = true) {
                // Model a producer paused after its upstream ownership check.
                producerReady.countDown()
                if (releaseOffer.await(10, TimeUnit.SECONDS)) staleAccepted.set(dispatcher.offer(stale))
                offerFinished.countDown()
            }
            assertTrue(producerReady.await(10, TimeUnit.SECONDS))
            dispatcher.invalidate(1)
            assertTrue(cleanupEntered.await(10, TimeUnit.SECONDS))
            assertFalse(oldCurrent.get().invoke())
            releaseOffer.countDown()
            assertTrue(offerFinished.await(10, TimeUnit.SECONDS))
            assertFalse(staleAccepted.get())
            assertTrue(dispatcher.offer(desired(2))) // Cancel-only work is still admissible.

            releaseCleanup.countDown()
            assertTrue(clearDelivered.await(10, TimeUnit.SECONDS))
            assertFalse(dispatcher.offer(stale.copy(revision = 3))) // Cleanup cannot reopen admission.
            assertTrue(dispatcher.offer(alarm(2, 1)))
            assertTrue(nextAudio.await(10, TimeUnit.SECONDS))
            releaseClear.countDown()
            assertTrue(nextVisual.await(10, TimeUnit.SECONDS))
            assertEquals(1, published.get())
        } finally {
            releaseOffer.countDown(); releaseCleanup.countDown(); releaseClear.countDown()
            dispatcher.close()
        }
    }
    @Test fun `blocked notification does not block audio or bounded latest state submission`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val audio = CountDownLatch(1); val last = CountDownLatch(1)
        val oldCanceled = AtomicBoolean(false)
        val dispatcher = AlarmEffectDispatcher(
            AlarmEffect { state, current ->
                if (state.revision == 1L) {
                    entered.countDown(); release.await(10, TimeUnit.SECONDS)
                    oldCanceled.set(!current())
                }
                if (state.revision == 10_000L) last.countDown()
            }, AlarmEffect { _, _ -> audio.countDown() })
        try {
            assertTrue(dispatcher.offer(desired(1)))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            assertTrue(audio.await(10, TimeUnit.SECONDS))
            for (revision in 2L..10_000L) assertTrue(dispatcher.offer(desired(revision)))
            release.countDown()
            assertTrue(last.await(10, TimeUnit.SECONDS)); assertTrue(oldCanceled.get())
        } finally { release.countDown(); dispatcher.close() }
        assertFalse(dispatcher.offer(desired(10_001)))
    }
    @Test fun `throwing effects do not terminate worker or propagate to caller`() {
        val failures = CountDownLatch(2); val recovered = CountDownLatch(1)
        val dispatcher = AlarmEffectDispatcher(
            AlarmEffect { state, _ -> if (state.revision == 1L) error("notification unavailable") else recovered.countDown() },
            AlarmEffect { _, _ -> error("audio unavailable") }, onFailure = { failures.countDown() })
        try {
            dispatcher.offer(desired(1)); assertTrue(failures.await(10, TimeUnit.SECONDS))
            dispatcher.offer(desired(2)); assertTrue(recovered.await(10, TimeUnit.SECONDS))
        } finally { dispatcher.close() }
    }
}
