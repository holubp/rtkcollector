package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AlarmClipOwnerTest {
    private class Clip : AlarmClipPlayback {
        var played = false
        var stopped = false
        var failStop = false
        var failStart = false
        var state = AlarmClipState.PLAYING
        var polls = 0
        override fun play() { if (failStart) error("start failed"); played = true }
        override fun poll(now: Long): AlarmClipStatus {
            polls++
            return AlarmClipStatus(state)
        }
        override fun stop() { if (failStop) error("release failed"); stopped = true }
    }

    @Test fun systemClipEndsOnce() {
        val owner = AlarmClipOwner()
        val clip = Clip()
        owner.install({ clip }, { true })
        assertEquals(AlarmClipState.PLAYING, owner.poll(0)?.state)
        clip.state = AlarmClipState.ENDED
        assertEquals(AlarmClipState.ENDED, owner.poll(100)?.state)
        assertTrue(clip.stopped)
        assertNull(owner.poll(2_000))
        assertEquals(2, clip.polls)
    }

    @Test fun disconnectAfterEndCannotReplay() {
        val owner = AlarmClipOwner()
        val clip = Clip().apply { state = AlarmClipState.ENDED }
        owner.install({ clip }, { true })
        assertEquals(AlarmClipState.ENDED, owner.poll(0)?.state)
        clip.state = AlarmClipState.FAILED // A retired route reports an error.
        assertNull(owner.poll(2_000))
        assertEquals(1, clip.polls)
    }

    @Test fun `route failure is returned once and never retried by the owner`() {
        val owner = AlarmClipOwner()
        val clip = Clip().apply { state = AlarmClipState.FAILED }
        owner.install({ clip }, { true })
        assertEquals(AlarmClipState.FAILED, owner.poll(0)?.state)
        assertNull(owner.poll(2_000))
        assertTrue(clip.stopped)
    }

    @Test fun `failed release returns one typed terminal result for the owned attempt`() {
        for (endState in listOf(AlarmClipState.ENDED, AlarmClipState.FAILED)) {
            val owner = AlarmClipOwner()
            val clip = Clip().apply { state = endState; failStop = true }
            owner.install({ clip }, { true }, attempt = 42)
            val terminal = owner.poll(0)
            assertEquals(AlarmClipState.FAILED, terminal?.state)
            assertEquals(AlarmClipFailure.RELEASE, terminal?.failure)
            assertEquals(42L, terminal?.attempt)
            assertNull(owner.poll(1))
            assertTrue(owner.hasClip)
            var allocated = false
            assertThrows(IllegalStateException::class.java) {
                owner.install({ allocated = true; Clip() }, { true })
            }
            assertFalse(allocated)
        }
    }

    @Test fun `a throwing start with unconfirmed shutdown cannot escape or lose its attempt identity`() {
        val owner = AlarmClipOwner()
        val clip = Clip().apply { failStart = true; failStop = true }
        owner.install({ clip }, { true }, attempt = 43)
        val terminal = owner.poll(0)
        assertEquals(AlarmClipFailure.RELEASE, terminal?.failure)
        assertEquals(43L, terminal?.attempt)
        assertNull(owner.poll(1))
        assertEquals(0, clip.polls)
        assertTrue(owner.hasClip)
    }

    @Test fun canceledPreparationDoesNotReportCompletionForReplacement() {
        val owner = AlarmClipOwner()
        val clip = Clip().apply { state = AlarmClipState.PREPARING }
        var current = true
        owner.install({ clip }, { current })
        assertEquals(AlarmClipState.PREPARING, owner.poll(0)?.state)
        current = false
        clip.state = AlarmClipState.ENDED
        assertNull(owner.poll(100))
        assertTrue(clip.stopped)
    }

    @Test fun `cancel during blocked creation cannot play a stale alarm`() {
        val owner = AlarmClipOwner()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val clip = Clip()
        val current = java.util.concurrent.atomic.AtomicBoolean(true)
        val worker = Thread { owner.install({ entered.countDown(); release.await(); clip }, current::get) }
        worker.start()
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        current.set(false)
        release.countDown()
        worker.join(1_000)
        assertFalse(worker.isAlive)
        assertFalse(clip.played)
        assertTrue(clip.stopped)
        assertFalse(owner.hasClip)
    }

    @Test fun `failed release retains ownership and prevents allocating another player`() {
        val owner = AlarmClipOwner()
        val clip = Clip()
        owner.install({ clip }, { true })
        clip.failStop = true
        assertThrows(IllegalStateException::class.java) { owner.stop() }
        var created = false
        assertThrows(IllegalStateException::class.java) { owner.install({ created = true; Clip() }, { true }) }
        assertFalse(created)
        assertTrue(owner.hasClip)
        clip.failStop = false
        assertThrows(IllegalStateException::class.java) { owner.stop() }
        assertFalse(clip.stopped)
        assertTrue(owner.hasClip)
    }

    @Test fun `cancel immediately after play stops created player`() {
        val owner = AlarmClipOwner()
        val clip = Clip()
        var checks = 0
        owner.install({ clip }, { ++checks < 3 })
        assertTrue(clip.played)
        assertTrue(clip.stopped)
        assertFalse(owner.hasClip)
    }
}
