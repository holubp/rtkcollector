package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AlarmPlaybackProgressTest {
    @Test fun `reconnected Bluetooth error before actual confirmation still retries speaker`() {
        val routes = AlarmRoutingPolicy()
        val attempts = AlarmPlaybackAttempts()
        val speaker = AlarmRouteDevice(1, AlarmRouteKind.SPEAKER)
        val bluetooth = AlarmRouteDevice(2, AlarmRouteKind.BLUETOOTH)
        attempts.prepare(routes.decide(true, listOf(speaker), 1, 0, 1))
        val requested = routes.decide(true, listOf(speaker, bluetooth), 1, 1, 2)
        assertFalse(requested.confirmed)
        attempts.request(requested)
        val failed = attempts.failure()
        assertEquals(2, failed.deviceId)
        assertFalse(failed.speaker)
        assertEquals(AlarmPlaybackAction.RETRY_SPEAKER,
            AlarmPlaybackProgress().observe(1, false, false, true, failed.speaker))
        routes.reject(failed.deviceId!!, AlarmRouteKind.BLUETOOTH)
        assertEquals(1, routes.decide(true, listOf(speaker, bluetooth), 1, 2, 2).deviceId)
    }
    @Test fun `disconnect plus native error is attributed to Bluetooth not newly selected speaker`() {
        val routes = AlarmRoutingPolicy()
        val attempts = AlarmPlaybackAttempts()
        val bluetooth = AlarmRouteDevice(2, AlarmRouteKind.BLUETOOTH)
        val speaker = AlarmRouteDevice(1, AlarmRouteKind.SPEAKER)
        attempts.prepare(routes.decide(true, listOf(bluetooth, speaker), 2, 0, 1))
        val newlyDesired = routes.decide(true, listOf(speaker), 2, 1, 2)
        attempts.confirm(newlyDesired, true)
        val failed = attempts.failure()
        assertEquals(2, failed.deviceId)
        assertFalse(failed.speaker)
        assertEquals(AlarmPlaybackAction.RETRY_SPEAKER,
            AlarmPlaybackProgress().observe(1, false, false, true, failed.speaker))
        routes.reject(failed.deviceId!!)
        val retry = routes.decide(true, listOf(speaker), 2, 2, 2)
        assertEquals(1, retry.deviceId)
        assertFalse(retry.failed)
        attempts.prepare(retry)
        assertTrue(attempts.failure().speaker)
    }
    @Test fun `failed retired Bluetooth attempt forces speaker rather than trying another headset`() {
        val routes = AlarmRoutingPolicy()
        val first = AlarmRouteDevice(2, AlarmRouteKind.BLUETOOTH)
        val other = AlarmRouteDevice(3, AlarmRouteKind.BLUETOOTH)
        val speaker = AlarmRouteDevice(1, AlarmRouteKind.SPEAKER)
        routes.decide(true, listOf(first, speaker), 2, 0, 1)
        routes.decide(true, listOf(other, speaker), 2, 1, 2)
        routes.reject(2, AlarmRouteKind.BLUETOOTH)
        assertEquals(1, routes.decide(true, listOf(other, speaker), 2, 2, 2).deviceId)
    }
    @Test fun `Bluetooth accepted but never playing retries on speaker before failure`() {
        val progress = AlarmPlaybackProgress()
        progress.start(0)
        assertEquals(AlarmPlaybackAction.CONTINUE, progress.observe(9_999, false, false, false, false))
        assertEquals(AlarmPlaybackAction.RETRY_SPEAKER, progress.observe(10_000, false, false, false, false))
        progress.start(10_000)
        assertEquals(AlarmPlaybackAction.CONTINUE, progress.observe(10_100, true, false, false, true))
        progress.start(20_000)
        assertEquals(AlarmPlaybackAction.FAILED, progress.observe(30_000, false, false, false, true))
    }
    @Test fun `each Bluetooth failure including after reconnection can retry speaker`() {
        val progress = AlarmPlaybackProgress()
        progress.start(0)
        assertEquals(AlarmPlaybackAction.RETRY_SPEAKER, progress.observe(1, false, false, true, false))
        progress.start(1)
        assertEquals(AlarmPlaybackAction.CONTINUE, progress.observe(2, true, false, false, true))
        assertEquals(AlarmPlaybackAction.CONTINUE, progress.observe(100, true, false, false, false))
        assertEquals(AlarmPlaybackAction.RETRY_SPEAKER, progress.observe(101, false, false, true, false))
        progress.start(101)
        assertEquals(AlarmPlaybackAction.FAILED, progress.observe(102, false, false, true, true))
    }
    @Test fun completePatternDoesNotLoop() {
        val progress = AlarmPlaybackProgress()
        progress.start(0)
        progress.observe(1, true, false, false, true)
        progress.observe(1_200, false, true, false, true)
        assertNotEquals("REPLAY", progress.observe(2_800, false, true, false, true).name)
        assertNotEquals("RETRY_SPEAKER", progress.observe(2_900, false, true, true, false).name)
    }

    @Test fun `a native error after a submitted frame fails instead of restarting the pattern`() {
        val progress = AlarmPlaybackProgress()
        progress.start(0)
        progress.observe(1, true, false, false, false)
        assertEquals(AlarmPlaybackAction.FAILED,
            progress.observe(2, false, false, true, false, mayRetry = false))
    }

    @Test fun `preview readiness does not consume the playback deadline after first PCM`() {
        val preview = AlarmPreviewRequest.create(AlarmCategory.RTKLIB_FAILED,
            AlarmSoundChoice.SystemNotification("content://sounds/bad"), 10L, 123L)
        assertEquals(BuiltInAlarmSound.DOUBLE_MEDIUM, alarmCustomSoundFallback(preview.selection))
        val networkPreview = AlarmPreviewRequest.create(AlarmCategory.DOWNLOAD_INTERRUPTED,
            preview.selection.sound, 10L, 124L)
        assertEquals(BuiltInAlarmSound.DOUBLE_LOW, alarmCustomSoundFallback(networkPreview.selection))
        assertEquals(3_010L, preview.readyBy)
        val progress = AlarmPlaybackProgress()
        progress.start(10)
        assertEquals(AlarmPlaybackAction.CONTINUE, progress.observe(3_010, true, false, false, true, firstPcmAt = 3_009))
        assertEquals(AlarmPlaybackAction.CONTINUE, progress.observe(30_010, true, false, false, true, firstPcmAt = 3_009))
        assertEquals(AlarmPlaybackAction.FAILED, progress.observe(33_009, true, false, false, true, firstPcmAt = 3_009))
    }

    @Test fun `queued tail keeps its verified route through a Bluetooth arrival and fails on loss before end`() {
        val tail = AlarmClipTail()
        val speaker = AlarmTailRoute(1, 10)
        tail.begin(speaker) { 1 }
        var switched = false
        assertFalse(tail.beforeDrain { switched = true })
        assertFalse(switched)
        assertNull(tail.failedRoute(null, 10)) // Stopped tracks can no longer report an actual route.
        assertEquals(speaker, tail.failedRoute(null, null))
        assertEquals(speaker, tail.failedRoute(null, 11)) // Same ID disconnected and came back.
    }

    @Test fun `queued tail observes a mismatched native route at drain start even if Media3 ends`() {
        val tail = AlarmClipTail()
        val bluetooth = AlarmTailRoute(2, 20)
        tail.begin(bluetooth) { 1 }
        assertEquals(bluetooth, tail.failedRoute(null, 20))
        assertEquals(bluetooth, tail.failedRoute(null, 20, drained = true))
    }

    @Test fun completedDrainDoesNotUseLaterDeviceAvailabilityAsFailureEvidence() {
        val route = AlarmTailRoute(2, 20)
        val tail = AlarmClipTail()
        tail.begin(route) { 2 }
        assertEquals(route, tail.failedRoute(1, 21))
        assertNull(tail.failedRoute(1, 21, drained = true))
    }

    @Test fun staleOutputFailureCannotBlacklistTheReconnectedDeviceWithTheSameId() {
        val policy = AlarmRoutingPolicy()
        val outputs = listOf(AlarmRouteDevice(1, AlarmRouteKind.SPEAKER), AlarmRouteDevice(2, AlarmRouteKind.BLUETOOTH))
        assertEquals(2, policy.decide(true, outputs, 2, 0, 1).deviceId)
        assertEquals(AlarmOutputRecovery.RESUME_CURSOR, recoverAlarmOutput(policy, outputs, 2, 100,
            AlarmPlaybackAttempt(2, false, 1), submitted = true, canRetainCursor = true, currentIncarnation = 2))
        assertEquals(2, policy.decide(true, outputs, 2, 101, 2).deviceId)
        assertEquals(AlarmOutputRecovery.RESUME_CURSOR, recoverAlarmOutput(policy, outputs, 2, 102,
            AlarmPlaybackAttempt(2, false, 2), submitted = true, canRetainCursor = true, currentIncarnation = 2))
        assertEquals(1, policy.decide(true, outputs, 1, 103, 2).deviceId)
    }

    @Test fun onlySourceReadinessTimeoutAllowsCategoryFallback() {
        assertEquals(AlarmClipFailure.SOURCE_TIMEOUT, alarmReadinessFailure(outputCreated = false))
        assertEquals(AlarmClipFailure.ROUTE_TIMEOUT, alarmReadinessFailure(outputCreated = true))
        assertTrue(alarmMayFallback(alarmReadinessFailure(outputCreated = false)))
        assertFalse(alarmMayFallback(alarmReadinessFailure(outputCreated = true)))
    }

    @Test fun `post PCM Bluetooth write failure requests speaker without restarting the current cursor`() {
        val policy = AlarmRoutingPolicy()
        val speaker = AlarmRouteDevice(1, AlarmRouteKind.SPEAKER)
        val bluetooth = AlarmRouteDevice(2, AlarmRouteKind.BLUETOOTH)
        val outputs = listOf(speaker, bluetooth)
        policy.decide(true, outputs, 2, 0, 1)
        val recovery = recoverAlarmOutput(policy, outputs, 2, 100,
            AlarmPlaybackAttempt(2, false), submitted = true, canRetainCursor = true)
        assertEquals(AlarmOutputRecovery.RESUME_CURSOR, recovery)
        assertEquals(1, policy.decide(true, outputs, 1, 101, 2).deviceId)
        val lost = recoverAlarmOutput(policy, outputs, 2, 102,
            AlarmPlaybackAttempt(2, false), submitted = true, canRetainCursor = false)
        assertEquals(AlarmOutputRecovery.INCOMPLETE_NEXT_SPEAKER, lost)
        assertEquals(1, policy.decide(true, outputs, 1, 103, 2).deviceId)
        assertEquals(AlarmOutputRecovery.FAIL, recoverAlarmOutput(policy, outputs, 2, 104,
            AlarmPlaybackAttempt(1, true), submitted = true, canRetainCursor = false))
    }

    @Test fun invalidCustomSoundUsesCategoryDefault() {
        val custom = AlarmSoundChoice.SystemNotification("https://invalid.example/sound")
        val expected = mapOf(
            AlarmCategory.CONNECTION_LOST to BuiltInAlarmSound.TRIPLE_HIGH,
            AlarmCategory.POSITION_LOST to BuiltInAlarmSound.SINGLE_LOW,
            AlarmCategory.RECORDING_INTERRUPTED to BuiltInAlarmSound.TRIPLE_HIGH,
            AlarmCategory.RTKLIB_FAILED to BuiltInAlarmSound.DOUBLE_MEDIUM,
            AlarmCategory.DOWNLOAD_START_FAILED to BuiltInAlarmSound.DOUBLE_LOW,
            AlarmCategory.DOWNLOAD_INTERRUPTED to BuiltInAlarmSound.DOUBLE_LOW,
            AlarmCategory.UPLOAD_START_FAILED to BuiltInAlarmSound.DOUBLE_LOW,
            AlarmCategory.UPLOAD_INTERRUPTED to BuiltInAlarmSound.DOUBLE_LOW
        )
        for ((category, pattern) in expected) {
            val selected = AlarmAudioSelection(AlarmEpisodeId(1, AlarmCauseKey(category, "source", "failure"), 1), custom)
            assertEquals(pattern, alarmCustomSoundFallback(selected))
            assertNull(alarmCustomSoundFallback(selected.copy(sound = AlarmSoundChoice.BuiltIn(pattern))))
        }
    }
    @Test fun `callback only release timeout remains sticky and retains player ownership`() {
        val guard = AlarmReleaseGuard()
        val owner = AlarmClipOwner()
        var released = 0
        val clip = object : AlarmClipPlayback {
            override fun play() = Unit
            override fun poll(now: Long) = AlarmClipStatus(AlarmClipState.PLAYING)
            override fun stop() = guard.release { released++; guard.timeout() /* playerError can still be null */ }
        }
        owner.install({ clip }, { true })
        assertThrows(IllegalStateException::class.java) { owner.stop() }
        assertTrue(owner.hasClip)
        var created = false
        assertThrows(IllegalStateException::class.java) { owner.install({ created = true; clip }, { true }) }
        assertFalse(created)
        assertEquals(1, released)
    }
}
