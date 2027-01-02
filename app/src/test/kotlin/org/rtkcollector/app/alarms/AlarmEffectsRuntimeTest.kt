package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AlarmEffectsRuntimeTest {
    @Test fun visualOnlyStateDoesNotConstructTheAudioPlatform() {
        val visual = CountDownLatch(1)
        val foreground = LinkedBlockingQueue<Long>()
        val constructed = CountDownLatch(1)
        val effects = AlarmEffectsRuntime(
            notificationFactory = { AlarmEffect { _, _ -> visual.countDown() } },
            audioFactory = { constructed.countDown(); AlarmEffect { _, _ -> } },
        )
        val host = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = generation == 1L
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean): Boolean {
                if (state.cues.isEmpty()) foreground.offer(state.revision)
                return current() && state.cues.isNotEmpty()
            }
            override fun alarmDeliveryFailed(lane: String) {}
        }
        val state = desired(1)
        val audio = requireNotNull(state.audio)
        val first = AlarmCue(AlarmCueId(audio.episodeId, CuePhase.FIRST_SOUND), 0,
            material = AlarmCueMaterial.Pattern(audio.sound))
        try {
            effects.attach(host)
            val reset = state.copy(audio = null, managedPlayback = true,
                visibleEpisodes = emptyList(), activeEpisodes = emptyList())
            effects.offer(reset)
            assertEquals(1L, foreground.poll(5, TimeUnit.SECONDS))
            assertEquals(1L, constructed.count)
            effects.offer(state.copy(revision = 2, audio = null, managedPlayback = true))
            assertEquals(2L, foreground.poll(5, TimeUnit.SECONDS))
            assertTrue(visual.await(5, TimeUnit.SECONDS))
            assertEquals(1L, constructed.count)
            effects.offer(state.copy(revision = 3, audio = null, cues = listOf(first), managedPlayback = true))
            assertTrue(constructed.await(5, TimeUnit.SECONDS))
        } finally { effects.close() }
    }

    @Test fun cachedAudioFactoryFailureDoesNotBlockLaterSilentForeground() {
        val attempts = AtomicInteger()
        val failures = LinkedBlockingQueue<Pair<String, Long>>()
        val quiet = LinkedBlockingQueue<Long>()
        val effects = AlarmEffectsRuntime(
            notificationFactory = { AlarmEffect { _, _ -> } },
            audioFactory = { attempts.incrementAndGet(); error("Injected audio construction failure") },
        )
        val host = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = generation == 1L
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean): Boolean {
                if (current() && state.audio == null && state.cues.isEmpty()) quiet.offer(state.revision)
                return false
            }
            override fun alarmDeliveryFailed(lane: String) = Unit
            override fun alarmDeliveryFailed(lane: String, state: AlarmDesiredState) {
                failures.offer(lane to state.revision)
            }
        }
        val state = desired(1)
        try {
            effects.attach(host)
            effects.offer(state)
            assertEquals("audio" to 1L, failures.poll(5, TimeUnit.SECONDS))
            effects.offer(state.copy(revision = 2, audio = null))
            assertEquals(2L, quiet.poll(5, TimeUnit.SECONDS))
            effects.offer(state.copy(revision = 3))
            // Same lane: any spurious failure for the quiet revision must precede this one.
            assertEquals("audio" to 3L, failures.poll(5, TimeUnit.SECONDS))
            assertEquals(1, attempts.get())
        } finally { effects.close() }
    }

    @Test fun `a newer validated read lets an old ticket settle but never start playback`() {
        val accepted = java.util.concurrent.atomic.AtomicLong(1)
        val firstPcmFresh = java.util.concurrent.atomic.AtomicBoolean(true)
        val delivered = java.util.concurrent.LinkedBlockingQueue<ManagedAlarmSession>()
        val cue = desired(1).audio!!.let { AlarmCue(AlarmCueId(it.episodeId, CuePhase.FIRST_SOUND), 0,
            material = AlarmCueMaterial.Pattern(it.sound)) }
        val state = desired(1).copy(audio = null, cues = listOf(cue), settingsRevision = 1, managedPlayback = true)
        val ticket = AlarmCueAttempt(cue.id, cue.dueAt, 1)
        val settled = CountDownLatch(1)
        val starts = mutableListOf<Pair<AlarmCueAttempt, Long>>()
        val issues = mutableListOf<Pair<AlarmCueAttempt, AlarmPlaybackIssue>>()
        val host = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = generation == 1L
            override fun ownsAlarmSettings(generation: Long, revision: Long) =
                ownsAlarmGeneration(generation) && accepted.get() == revision
            override fun ownsAlarmCue(cue: AlarmCue) = accepted.get() > 0
            override fun beginAlarmCue(ticket: AlarmCueAttempt) = accepted.get() > 0
            override fun ownsAlarmAttempt(ticket: AlarmCueAttempt) = accepted.get() > 0
            override fun mayWriteFirstPcm(ticket: AlarmCueAttempt) = firstPcmFresh.get()
            override fun alarmCueStarted(ticket: AlarmCueAttempt, startedElapsedMillis: Long) {
                starts.add(ticket to startedElapsedMillis)
            }
            override fun alarmPlaybackIssue(ticket: AlarmCueAttempt, issue: AlarmPlaybackIssue) {
                issues.add(ticket to issue)
            }
            override fun endAlarmCue(ticket: AlarmCueAttempt, played: Boolean?, repeatOnFailure: Boolean) { settled.countDown() }
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean) = current()
            override fun alarmDeliveryFailed(lane: String) {}
        }
        val effect = object : ManagedAlarmEffect {
            override fun apply(state: AlarmDesiredState, isCurrent: () -> Boolean) = error("Expected managed effect")
            override fun applyManaged(state: AlarmDesiredState, session: ManagedAlarmSession) { delivered.offer(session) }
        }
        val effects = AlarmEffectsRuntime(AlarmEffect { _, _ -> }, effect)
        try {
            effects.attach(host)
            effects.offer(state)
            val session = requireNotNull(delivered.poll(5, TimeUnit.SECONDS))
            assertTrue(session.begin(ticket))
            assertTrue(session.canPlay(ticket))
            assertTrue(session.mayWriteFirstPcm(ticket))
            firstPcmFresh.set(false)
            assertTrue(session.canPlay(ticket))
            assertFalse(session.mayWriteFirstPcm(ticket))
            firstPcmFresh.set(true)
            session.progress(ticket, AlarmEffectStatus.ACTIVE)
            assertTrue(starts.isEmpty())
            session.started(ticket, 100)
            assertEquals(listOf(ticket to 100L), starts)
            session.playbackIssue(ticket, AlarmPlaybackIssue.SOUND_FALLBACK)
            accepted.set(0)
            assertFalse(session.canPlay(ticket))
            assertFalse(session.mayWriteFirstPcm(ticket))
            accepted.set(2)
            assertTrue(session.owns(ticket))
            assertFalse(session.owns(cue))
            assertFalse(session.canPlay(ticket))
            session.started(ticket, 101)
            assertEquals(listOf(ticket to 100L), starts)
            session.playbackIssue(ticket, AlarmPlaybackIssue.CLIP)
            assertEquals(listOf(ticket to AlarmPlaybackIssue.SOUND_FALLBACK), issues)
            session.end(ticket, true, true)
            assertEquals(0L, settled.count)
        } finally { effects.close() }
    }

    @Test fun managedEmptyStateNeverDispatchesTheLegacyEffect() {
        val received = java.util.concurrent.LinkedBlockingQueue<AlarmDesiredState>()
        val legacy = java.util.concurrent.atomic.AtomicInteger()
        val audio = object : ManagedAlarmEffect {
            override fun apply(state: AlarmDesiredState, isCurrent: () -> Boolean) { legacy.incrementAndGet() }
            override fun applyManaged(state: AlarmDesiredState, session: ManagedAlarmSession) { received.offer(state) }
        }
        val host = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = generation == 1L
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean) =
                current() && state.cues.isNotEmpty()
            override fun alarmDeliveryFailed(lane: String) {}
        }
        val state = desired(1)
        val selection = requireNotNull(state.audio)
        val opening = AlarmCue(AlarmCueId(selection.episodeId, CuePhase.FIRST_SOUND), 0,
            material = AlarmCueMaterial.Pattern(selection.sound))
        val effects = AlarmEffectsRuntime(AlarmEffect { _, _ -> }, audio)
        try {
            effects.attach(host)
            effects.offer(state.copy(audio = null, cues = listOf(opening), managedPlayback = true))
            assertEquals(listOf(opening), received.poll(10, TimeUnit.SECONDS)?.cues)
            effects.offer(state.copy(revision = 2, audio = null, managedPlayback = true))
            assertTrue(requireNotNull(received.poll(10, TimeUnit.SECONDS)).cues.isEmpty())
            assertEquals(0, legacy.get())
        } finally { effects.close() }
    }

    @Test fun authorizedTerminalVisualCanOutliveManagedAudioShell() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val retained = CountDownLatch(1)
        val effects = AlarmEffectsRuntime(AlarmEffect { state, current ->
            if (state.terminalAlertPending) {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
                if (current()) retained.countDown()
            }
        }, AlarmEffect { _, _ -> })
        val host = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = generation == 1L
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean) = false
            override fun alarmDeliveryFailed(lane: String) {}
        }
        val initial = desired(1)
        val terminal = initial.copy(activeEpisodes = initial.activeEpisodes.map { it.copy(terminal = true) },
            visibleEpisodes = initial.visibleEpisodes.map { it.copy(terminal = true) },
            audio = null, terminalAlertPending = true, managedPlayback = true)
        try {
            effects.attach(host); effects.offer(terminal)
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            effects.retainTerminalOnExit(host, terminal)
            effects.detach(host)
            release.countDown()
            assertTrue(retained.await(10, TimeUnit.SECONDS))
        } finally { release.countDown(); effects.close() }
    }
    @Test fun `explicit notification retirement survives detach and a fenced next generation`() {
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val retired = CountDownLatch(1)
        val notifications = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
        notifications.addAll(listOf(1L, 2L))
        val effects = AlarmEffectsRuntime(AlarmEffect { state, _ ->
            if (state.generation == 1L) { blocked.countDown(); release.await() }
        }, AlarmEffect { _, _ -> }, retireNotifications = { through ->
            notifications.removeAll { it <= through }
            retired.countDown()
        })
        fun host(generation: Long, ready: Boolean) = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = generation == thisGeneration
            private val thisGeneration = generation
            override fun ownsAlarmState(state: AlarmDesiredState) = ownsAlarmGeneration(state.generation) && ready
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean) = false
            override fun alarmDeliveryFailed(lane: String) {}
        }
        val old = host(1, true)
        val next = host(2, false)
        try {
            effects.attach(old); effects.offer(desired(1))
            assertTrue(blocked.await(10, TimeUnit.SECONDS))
            effects.invalidate(1); effects.detach(old)
            effects.attach(next); assertTrue(effects.offer(desired(2)))
            release.countDown()
            assertTrue(retired.await(10, TimeUnit.SECONDS))
            assertEquals(setOf(2L), notifications)
        } finally { release.countDown(); effects.close() }
    }
    @Test fun `late failed effect cannot report failure against recovered revision`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val recovered = CountDownLatch(1)
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val effects = AlarmEffectsRuntime(AlarmEffect { state, _ ->
            if (state.revision == 1L) { entered.countDown(); release.await(); error("old failure") }
            recovered.countDown()
        }, AlarmEffect { _, _ -> })
        val host = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = true
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean) = false
            override fun alarmDeliveryFailed(lane: String) { failures.incrementAndGet() }
        }
        try {
            effects.attach(host); effects.offer(desired(1))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            effects.offer(desired(1).copy(revision = 2, visibleEpisodes = emptyList(), activeEpisodes = emptyList(), audio = null))
            release.countDown(); assertTrue(recovered.await(10, TimeUnit.SECONDS))
            assertEquals(0, failures.get())
        } finally { release.countDown(); effects.close() }
    }
    private fun desired(generation: Long): AlarmDesiredState {
        val id = AlarmEpisodeId(generation, RecordingAlarmEvidence.CONNECTION, 1)
        return AlarmDesiredState(generation, 1, listOf(AlarmEpisode(id, "lost", false)),
            AlarmAudioSelection(id, AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.TRIPLE_HIGH)), false)
    }
    @Test fun `blocked foreground promotion leaves notification lane and new generation free`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val visible = CountDownLatch(1); val newAudio = CountDownLatch(1)
        val oldAudio = java.util.concurrent.atomic.AtomicBoolean(false)
        val effects = AlarmEffectsRuntime(AlarmEffect { state, _ -> if (state.generation == 2L) visible.countDown() },
            AlarmEffect { state, _ ->
                if (state.generation == 1L && state.audio != null) oldAudio.set(true)
                if (state.generation == 2L && state.audio != null) newAudio.countDown()
            })
        val old = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = generation == 1L
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean): Boolean {
                entered.countDown(); release.await(); return true
            }
            override fun alarmDeliveryFailed(lane: String) {}
        }
        val next = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = generation == 2L
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean) = true
            override fun alarmDeliveryFailed(lane: String) {}
        }
        try {
            effects.attach(old); effects.offer(desired(1))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            effects.invalidate(1); effects.detach(old); effects.attach(next); effects.offer(desired(2))
            assertTrue(visible.await(10, TimeUnit.SECONDS))
            release.countDown(); assertTrue(newAudio.await(10, TimeUnit.SECONDS)); assertFalse(oldAudio.get())
        } finally { release.countDown(); effects.close() }
    }
    @Test fun `foreground rejection clears acoustic request instead of leaving old playback`() {
        val cleared = CountDownLatch(1)
        val effects = AlarmEffectsRuntime(AlarmEffect { _, _ -> }, AlarmEffect { state, _ -> if (state.audio == null) cleared.countDown() })
        val host = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = true
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean) = false
            override fun alarmDeliveryFailed(lane: String) {}
        }
        try { effects.attach(host); effects.offer(desired(1)); assertTrue(cleared.await(10, TimeUnit.SECONDS)) }
        finally { effects.close() }
    }
    @Test fun `exit request does not wait behind a stalled foreground call`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val exited = CountDownLatch(1)
        val effects = AlarmEffectsRuntime(AlarmEffect { _, _ -> }, AlarmEffect { _, _ -> })
        val host = object : AlarmForegroundHost {
            override fun ownsAlarmGeneration(generation: Long) = true
            override fun applyAlarmForeground(state: AlarmDesiredState, current: () -> Boolean): Boolean {
                entered.countDown(); release.await(); return true
            }
            override fun alarmDeliveryFailed(lane: String) {}
            override fun alarmStartId() = 7
            override fun finishAlarmService(generation: Long, startId: Int) {
                assertEquals(7, startId); exited.countDown()
            }
        }
        try {
            effects.attach(host); effects.offer(desired(1))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            effects.requestExit(host, 1)
            assertTrue(exited.await(10, TimeUnit.SECONDS)); assertEquals(1L, release.count)
        } finally { release.countDown(); effects.close() }
    }
}
