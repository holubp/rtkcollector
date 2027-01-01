package org.rtkcollector.app.alarms

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.media.AudioFocusRequest
import android.os.HandlerThread
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 27, 33])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AlarmPlatformTest {
    @Test
    @Config(shadows = [ThrowingFocusRequestBuilder::class])
    fun managedAlarmReportsFocusWhenAndroidRequestConstructionThrows() {
        val context = RuntimeEnvironment.getApplication()
        val player = ReflectionHelpers.callConstructor(AlarmAudioPlayer::class.java,
            ReflectionHelpers.ClassParameter.from(Context::class.java, context))
        val handler = ReflectionHelpers.getField<HandlerThread>(player, "worker")
        val generation = 101L
        val episode = AlarmEpisodeId(generation, RecordingAlarmEvidence.CONNECTION, 1)
        val cue = AlarmCue(AlarmCueId(episode, CuePhase.FIRST_SOUND), 0,
            material = AlarmCueMaterial.Pattern(AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.TRIPLE_HIGH)))
        val state = AlarmDesiredState(generation, 1, emptyList(), null, false,
            cues = listOf(cue), managedPlayback = true)
        val issues = LinkedBlockingQueue<AlarmPlaybackIssue>()
        val failed = CountDownLatch(1)
        val started = AtomicBoolean()
        try {
            player.applyManaged(state, object : ManagedAlarmSession {
                override fun owns(cue: AlarmCue) = true
                override fun begin(ticket: AlarmCueAttempt) = true
                override fun owns(ticket: AlarmCueAttempt) = true
                override fun progress(ticket: AlarmCueAttempt, status: AlarmEffectStatus) = Unit
                override fun started(ticket: AlarmCueAttempt, startedElapsedMillis: Long) { started.set(true) }
                override fun end(ticket: AlarmCueAttempt, played: Boolean?, repeatOnFailure: Boolean) = Unit
                override fun fail(ticket: AlarmCueAttempt) { failed.countDown() }
                override fun playbackIssue(ticket: AlarmCueAttempt, issue: AlarmPlaybackIssue) { issues.add(issue) }
            })
            assertTrue("the managed audio path did not reach the platform failure", failed.await(3, SECONDS))
            assertEquals(AlarmPlaybackIssue.FOCUS, issues.poll())
            assertFalse(started.get())
        } finally {
            player.cancel(generation)
            handler.quitSafely()
            handler.join(2_000)
        }
    }

    @Implements(AudioFocusRequest.Builder::class)
    class ThrowingFocusRequestBuilder {
        @Implementation
        fun build(): AudioFocusRequest = throw IllegalStateException("Platform audio focus construction failed")
    }

    @Test fun submissionRacingStopCannotReplaceAPostStopPreview() {
        val starting = CountDownLatch(1)
        val finishOldSubmission = CountDownLatch(1)
        val firstClockRead = AtomicBoolean(true)
        val submitted = LinkedBlockingQueue<AlarmPreviewOwner.Request>()
        val handoff: (AlarmPreviewOwner.Request, Boolean) -> Boolean = { item, _ -> submitted.add(item) }
        val owner = AlarmPreviewOwner(nanos = {
            if (firstClockRead.compareAndSet(true, false)) {
                starting.countDown()
                check(finishOldSubmission.await(5, SECONDS))
            }
            0L
        }, readBluetoothPreference = { false }) { handoff }
        val submitter = Executors.newSingleThreadExecutor()
        val scope = owner.open(RuntimeEnvironment.getApplication())
        val category = AlarmCategory.CONNECTION_LOST
        try {
            val old = submitter.submit<AlarmPreviewOwner.Request?> {
                scope.submit(category, AlarmCueMaterial.Phrase("Before Stop", null, 1f))
            }
            assertTrue(starting.await(5, SECONDS))
            owner.revokeForStop()
            val next = requireNotNull(scope.submit(category, AlarmCueMaterial.Phrase("After Stop", null, 1f)))
            finishOldSubmission.countDown()
            assertNull(old.get(5, SECONDS))
            assertSame(next, submitted.poll(5, SECONDS))
            assertTrue(next.isCurrent())
            assertTrue(submitted.isEmpty())
        } finally {
            finishOldSubmission.countDown()
            scope.close()
            owner.close()
            submitter.shutdownNow()
        }
    }

    @Test fun firstPreviewReadsSavedBluetoothPreferenceWithoutPriorAudioConfiguration() {
        val app = RuntimeEnvironment.getApplication()
        val store = AlarmSettingsStore(app)
        val settings = store.read()
        val acquired = AtomicInteger()
        val routing = LinkedBlockingQueue<Boolean>()
        val handoff: (AlarmPreviewOwner.Request, Boolean) -> Boolean = { _, bluetooth -> routing.add(bluetooth) }
        val owner = AlarmPreviewOwner(nanos = { 0L }) {
            acquired.incrementAndGet()
            handoff
        }
        val scope = owner.open(app)
        val category = AlarmCategory.CONNECTION_LOST
        val sound = AlarmCueMaterial.Pattern(AlarmSettingsSnapshot.defaultSound(category))
        try {
            store.write(settings.copy(preferBluetoothAudio = true))
            assertEquals(0, acquired.get())
            scope.submit(category, sound)
            assertEquals(true, routing.poll(5, SECONDS))
            store.write(settings.copy(preferBluetoothAudio = false))
            scope.submit(category, sound)
            assertEquals(false, routing.poll(5, SECONDS))
        } finally {
            scope.close()
            owner.close()
            store.write(settings)
        }
    }

    @Test fun catalogIdsAreScopedToObservationsAndExcludeAmbiguousVoiceNames() {
        fun voice(name: String, locale: java.util.Locale, network: Boolean = false) =
            android.speech.tts.Voice(name, locale, 300, 300, network, emptySet())
        val local = voice("local", java.util.Locale.US)
        val ambiguous = voice("same", java.util.Locale.US)
        val other = voice("same", java.util.Locale.UK, network = true)
        val catalog = offlineAlarmVoiceCatalog("preferred", listOf("preferred", "alternate"), setOf(local, ambiguous, other))
        assertEquals(setOf(local), catalog.keys)
        val id = catalog.getValue(local).id
        assertFalse(id.contains("preferred"))
        assertEquals(id, offlineAlarmVoiceCatalog(
            "preferred", listOf("alternate", "preferred"), setOf(other, local, ambiguous),
        ).getValue(local).id)
        assertNotEquals(id, offlineAlarmVoiceCatalog(
            "alternate", listOf("preferred", "alternate"), setOf(local, ambiguous, other),
        ).getValue(local).id)
        assertNotEquals(id, offlineAlarmVoiceCatalog(
            "preferred", listOf("preferred", "alternate"), setOf(local, ambiguous),
        ).getValue(local).id)
    }

    @Test
    @Config(sdk = [26, 29])
    fun androidBeforeApi30FailsWithoutAFileSynthesisFallback() {
        val results = java.util.concurrent.LinkedBlockingQueue<SpeechResult>()
        androidAlarmSpeechRenderer(RuntimeEnvironment.getApplication()).use { renderer ->
            renderer.prepare(1, "private phrase", null, 1f) { results.add(it) }
            assertEquals(
                SpeechResult.Failed(SpeechFailure.UNSUPPORTED_PLATFORM),
                results.poll(3, java.util.concurrent.TimeUnit.SECONDS),
            )
        }
    }

    @Test fun proxyCapsExtentAndTotalWritesIncludingHeaderRewrites() {
        var live = true
        val proxy = BoundedAlarmSpeechProxy({ live }, {})
        val chunk = ByteArray(4096)
        val limit = AlarmSpeechRenderer.MAX_BYTES
        assertEquals(44, proxy.onWrite(0, 44, chunk))
        assertEquals(44, proxy.onWrite(0, 44, chunk))
        var offset = 44L
        while (offset < limit - 44) {
            val size = minOf(chunk.size.toLong(), limit - 44 - offset).toInt()
            assertEquals(size, proxy.onWrite(offset, size, chunk))
            offset += size
        }
        assertEquals(limit - 44, proxy.onGetSize())
        val budget = runCatching { proxy.onWrite(0, 1, chunk) }.exceptionOrNull() as android.system.ErrnoException
        assertEquals(android.system.OsConstants.EFBIG, budget.errno)
        val outside = BoundedAlarmSpeechProxy({ live }, {})
        val overflow = runCatching { outside.onWrite(Long.MAX_VALUE, 2, chunk) }.exceptionOrNull() as android.system.ErrnoException
        assertEquals(android.system.OsConstants.EFBIG, overflow.errno)
        val cancelled = BoundedAlarmSpeechProxy({ live }, {})
        live = false
        val revoked = runCatching { cancelled.onWrite(0, 1, chunk) }.exceptionOrNull() as android.system.ErrnoException
        assertEquals(android.system.OsConstants.ECANCELED, revoked.errno)
    }

    @Test fun androidVoiceMetadataRejectsNetworkMissingAndUnknownInstallation() {
        fun voice(network: Boolean, features: Set<String>?) = android.speech.tts.Voice(
            "voice", java.util.Locale.US, 300, 300, network, features,
        )
        assertTrue(isInstalledOfflineAlarmVoice(voice(false, emptySet())))
        assertFalse(isInstalledOfflineAlarmVoice(voice(true, emptySet())))
        assertFalse(isInstalledOfflineAlarmVoice(voice(false, setOf(
            android.speech.tts.TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED,
        ))))
        assertFalse(isInstalledOfflineAlarmVoice(voice(false, null)))
    }

    @Test fun legacyAlarmNotificationIdentifiersRemainStable() {
        val categories = listOf(AlarmCategory.CONNECTION_LOST, AlarmCategory.POSITION_LOST, AlarmCategory.RECORDING_INTERRUPTED)
        assertEquals(listOf(8200, 8201, 8202), categories.map { AlarmNotificationPublisher.notificationId(it) })
        assertEquals(listOf("recording-alarm-connection_lost", "recording-alarm-position_lost",
            "recording-alarm-recording_interrupted"), categories.map { AlarmNotificationPublisher.channelId(it) })
    }
    @Test fun `Home reads alarm volume rather than notification or media volume`() {
        val context = RuntimeEnvironment.getApplication()
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        audio.setStreamVolume(android.media.AudioManager.STREAM_ALARM, 0, 0)
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 5, 0)
        val silent = readAlarmAudioEnvironment(context)
        assertEquals(0, silent.alarmVolume)
        assertTrue(alarmAudibilityWarning(true, true, silent)!!.contains("No audible alarm will be heard."))
        audio.setStreamVolume(android.media.AudioManager.STREAM_ALARM, 3, 0)
        val restored = readAlarmAudioEnvironment(context)
        assertEquals(3, restored.alarmVolume)
        assertEquals(audio.isStreamMute(android.media.AudioManager.STREAM_ALARM), restored.alarmMuted)
        audio.adjustStreamVolume(android.media.AudioManager.STREAM_ALARM, android.media.AudioManager.ADJUST_MUTE, 0)
        val muted = readAlarmAudioEnvironment(context)
        assertEquals(true, muted.alarmMuted)
        assertTrue(alarmAudibilityWarning(true, true, muted)!!.contains("No audible alarm will be heard."))
        audio.adjustStreamVolume(android.media.AudioManager.STREAM_ALARM, android.media.AudioManager.ADJUST_UNMUTE, 0)
        val unmuted = readAlarmAudioEnvironment(context)
        assertEquals(false, unmuted.alarmMuted)
    }
    @Test fun `recording notification snapshot adds Stop only for terminal alarm shell`() {
        val context = RuntimeEnvironment.getApplication()
        val regular = org.rtkcollector.app.recording.RecordingNotificationRuntime.notification(context, "Recording", null)
        assertTrue(regular.actions.isNullOrEmpty())
        val terminal = org.rtkcollector.app.recording.RecordingNotificationRuntime.notification(context, "Recording stopped. Alarm active.", 20)
        assertEquals("Recording stopped. Alarm active.", terminal.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("Stop alarm", terminal.actions.single().title.toString())
    }
    @Test fun `device callback failures are isolated and callbacks after close are ignored`() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        var queries = 0
        val devices = AlarmAudioDevices(manager, android.os.Handler(android.os.Looper.getMainLooper())) {
            queries++
            if (queries > 1) error("device service unavailable")
            emptyList()
        }
        val callback = AlarmAudioDevices::class.java.getDeclaredField("callback").let {
            it.isAccessible = true; it.get(devices) as android.media.AudioDeviceCallback
        }
        val initialQueries = queries
        callback.onAudioDevicesRemoved(emptyArray())
        assertTrue(devices.devices.isEmpty())
        val version = devices.version
        assertEquals(initialQueries + 1, queries)
        devices.close()
        callback.onAudioDevicesAdded(emptyArray())
        assertEquals(initialQueries + 1, queries)
        assertEquals(version, devices.version)
    }
    @Test fun `routed local playback can be constructed and released without changing communication routing`() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val originalMode = manager.mode
        val originalSpeaker = manager.isSpeakerphoneOn
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val devices = AlarmAudioDevices(manager, handler)
        try {
            assertTrue(LocalAlarmBandwidthMeter.getBitrateEstimate() > 0)
            assertNull(LocalAlarmBandwidthMeter.getTransferListener())
            val clip = Media3AlarmClip(context, handler,
                AlarmAudioPlayer.builtinUri(context, BuiltInAlarmSound.SINGLE_LOW), true, devices) { true }
            clip.stop()
            assertEquals(originalMode, manager.mode)
            assertEquals(originalSpeaker, manager.isSpeakerphoneOn)
        } finally { devices.close() }
    }
    @Test fun `late clear from an old generation cannot cancel a new recording alarm`() {
        val context = RuntimeEnvironment.getApplication()
        val publisher = AlarmNotificationPublisher(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val episode = AlarmEpisode(AlarmEpisodeId(200, RecordingAlarmEvidence.CONNECTION, 1), "lost", false)
        publisher.apply(AlarmDesiredState(200, 1, listOf(episode), null, false)) { true }
        val id = AlarmNotificationPublisher.notificationId(AlarmCategory.CONNECTION_LOST)
        val retired = Notification.Builder(context, AlarmNotificationPublisher.channelId(AlarmCategory.CONNECTION_LOST))
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setExtras(android.os.Bundle().apply { putLong(AlarmActions.GENERATION, 100) }).build()
        manager.notify("alarm-100", id, retired)
        manager.notify("unrelated", id, retired)
        publisher.apply(AlarmDesiredState(100, 2, emptyList(), null, false)) { true }
        assertEquals(setOf("alarm-200-1", "unrelated"), manager.activeNotifications.map { it.tag }.toSet())
    }
    @Test fun `built in sound URIs refer to distinct packaged assets`() {
        val context = RuntimeEnvironment.getApplication()
        val low = AlarmAudioPlayer.builtinUri(context, BuiltInAlarmSound.SINGLE_LOW)
        val high = AlarmAudioPlayer.builtinUri(context, BuiltInAlarmSound.TRIPLE_HIGH)
        assertEquals("android.resource", low.scheme)
        assertNotEquals(low, high)
        context.contentResolver.openInputStream(low).use { assertTrue(it!!.read() >= 0) }
    }
    @Test fun `alarm channels are distinct silent and recovery removes warning`() {
        val context = RuntimeEnvironment.getApplication()
        val publisher = AlarmNotificationPublisher(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val episode = AlarmEpisode(AlarmEpisodeId(1, RecordingAlarmEvidence.CONNECTION, 1), "private path must not escape", false)
        publisher.apply(AlarmDesiredState(1, 1, listOf(episode), null, false)) { true }
        val notification = Shadows.shadowOf(manager).allNotifications.single()
        assertEquals(Notification.VISIBILITY_PUBLIC, notification.visibility)
        assertFalse(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("private path"))
        assertEquals(0, notification.flags and Notification.FLAG_LOCAL_ONLY)
        assertNull(manager.getNotificationChannel(AlarmNotificationPublisher.channelId(AlarmCategory.CONNECTION_LOST)).sound)
        assertNotEquals(AlarmNotificationPublisher.channelId(AlarmCategory.CONNECTION_LOST),
            AlarmNotificationPublisher.channelId(AlarmCategory.POSITION_LOST))
        publisher.apply(AlarmDesiredState(1, 2, emptyList(), null, false)) { true }
        assertTrue(Shadows.shadowOf(manager).allNotifications.isEmpty())
    }
}
