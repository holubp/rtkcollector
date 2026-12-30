package org.rtkcollector.app.recording

import org.rtkcollector.app.alarms.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

class RecordingAlarmIsolationTest {
    @TempDir lateinit var directory: Path

    @Test fun captureOutlivesConcurrentBlockedNotificationSpeechAndClipRelease() {
        val effectsEntered = CountDownLatch(3)
        val releaseEffects = CountDownLatch(1)
        val speechEngineClosed = CountDownLatch(1)
        val submittedPhrase = java.util.concurrent.atomic.AtomicBoolean()
        val alarm = AlarmEffectDispatcher(
            AlarmEffect { _, _ -> effectsEntered.countDown(); releaseEffects.await() },
            AlarmEffect { _, _ -> },
        )
        val controller = RecordingAlarmController({ 0 }, { alarm.offer(it) }, alarm::invalidate)
        val voice = SpeechEngineVoice(OfflineVoice("fixture:en", "en", "Fixture"), true)
        val renderer = AlarmSpeechRenderer(object : AlarmSpeechEngine {
            override fun voices(): List<SpeechEngineVoice> {
                effectsEntered.countDown()
                releaseEffects.await()
                return listOf(voice)
            }
            override fun select(id: String, rate: Float) = voice
            override fun synthesize(text: String, file: File, id: String, admission: SpeechAdmission,
                complete: (String, Boolean) -> Unit): SpeechSubmission {
                submittedPhrase.set(true)
                return SpeechSubmission.REJECTED
            }
            override fun materialize(file: File) = false
            override fun stop() = true
            override fun close() { speechEngineClosed.countDown() }
        }, { directory.resolve("speech").toFile() }, { Locale.ENGLISH })
        val media = Executors.newSingleThreadExecutor()
        val capture = Executors.newSingleThreadExecutor()
        val clipOwner = AlarmClipOwner()
        val actual = Files.createDirectory(directory.resolve("faulted"))
        val expected = Files.createDirectory(directory.resolve("control"))
        val writers = PathRecordingSessionWriters.open(actual)
        val first = ByteArray(3_200) { it.toByte() }
        val second = ByteArray(800) { (it * 3).toByte() }
        val rtcm = byteArrayOf(0xd3.toByte(), 0, 0)
        fun append(set: PathRecordingSessionWriters, data: ByteArray) {
            set.appendReceiverRx(data)
            set.appendCorrectionInput(rtcm)
            set.appendTxToReceiver(rtcm)
        }
        try {
            val baseline = PathRecordingSessionWriters.open(expected)
            try {
                append(baseline, first)
                append(baseline, second)
                assertTrue(closeRecordingSessionWriters(baseline, null).closeReport.issues.isEmpty())
            } finally { baseline.closeAll() }
            append(writers, first)
            controller.post(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0))
            renderer.prepare(1, "Fixture alarm", null, 1f) {}
            val releasing = media.submit {
                clipOwner.install({
                    object : AlarmClipPlayback {
                        override fun play() = Unit
                        override fun stop() { effectsEntered.countDown(); releaseEffects.await() }
                        override fun poll(now: Long) = AlarmClipStatus(AlarmClipState.PLAYING)
                    }
                }, { true })
                clipOwner.stop()
            }
            assertTrue(effectsEntered.await(10, TimeUnit.SECONDS))
            val report = capture.submit<RecordingSessionFinalization> {
                append(writers, second)
                controller.userStop(1)
                renderer.cancel(1)
                renderer.close()
                closeRecordingSessionWriters(writers, null)
            }.get(10, TimeUnit.SECONDS)
            assertTrue(report.closeReport.issues.isEmpty())
            assertEquals(1L, releaseEffects.count)
            for (artifact in listOf("receiver-rx.raw", "correction-input.raw", "tx-to-receiver.raw")) {
                assertArrayEquals(Files.readAllBytes(expected.resolve(artifact)), Files.readAllBytes(actual.resolve(artifact)), artifact)
            }
            releaseEffects.countDown()
            releasing.get(10, TimeUnit.SECONDS)
            assertTrue(speechEngineClosed.await(10, TimeUnit.SECONDS))
            assertFalse(submittedPhrase.get())
        } finally {
            releaseEffects.countDown()
            renderer.close()
            controller.close()
            alarm.close()
            media.shutdownNow()
            capture.shutdownNow()
            writers.closeAll()
        }
    }

    @Test fun `active capture interruption preserves the same raw writer and subsequent bytes`() {
        val active = java.util.concurrent.atomic.AtomicBoolean(true)
        val entered = CountDownLatch(1)
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val uncaught = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val writers = PathRecordingSessionWriters.open(directory)
        val first = byteArrayOf(0, 1, -1, 36)
        val second = byteArrayOf(13, 10, -45, 0)
        val worker = Thread {
            runCaptureLoopWhileActive(active::get) {
                if (attempts.incrementAndGet() == 1) {
                    writers.appendReceiverRx(first)
                    entered.countDown()
                    Thread.sleep(60_000)
                } else {
                    writers.appendReceiverRx(second)
                    active.set(false)
                }
            }
        }.apply { uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, error -> uncaught.set(error) } }
        try {
            worker.start()
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            worker.interrupt()
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertTrue(closeRecordingSessionWriters(writers, null).closeReport.issues.isEmpty())
            assertArrayEquals(first + second, Files.readAllBytes(directory.resolve("receiver-rx.raw")))
            assertNull(uncaught.get())
        } finally { active.set(false); worker.interrupt(); worker.join(10_000); writers.closeAll() }
    }
    @Test fun `blocked player creation after Stop cannot delay raw close or start late audio`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val current = java.util.concurrent.atomic.AtomicBoolean(true)
        val played = java.util.concurrent.atomic.AtomicBoolean(false)
        val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
        val owner = AlarmClipOwner()
        val worker = Executors.newSingleThreadExecutor()
        val writers = PathRecordingSessionWriters.open(directory)
        try {
            val creation = worker.submit {
                owner.install({
                    entered.countDown(); release.await()
                    object : AlarmClipPlayback {
                        override fun play() { played.set(true) }
                        override fun poll(now: Long) = AlarmClipStatus(AlarmClipState.PLAYING)
                        override fun stop() { stopped.set(true) }
                    }
                }, current::get)
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            val bytes = ByteArray(32_768) { it.toByte() }
            writers.appendReceiverRx(bytes)
            current.set(false)
            assertTrue(closeRecordingSessionWriters(writers, null).closeReport.issues.isEmpty())
            assertEquals(1L, release.count)
            assertArrayEquals(bytes, Files.readAllBytes(directory.resolve("receiver-rx.raw")))
            release.countDown()
            creation.get(10, TimeUnit.SECONDS)
            assertFalse(played.get())
            assertTrue(stopped.get())
        } finally { release.countDown(); worker.shutdownNow(); writers.closeAll() }
    }
    @Test fun `blocked alarm state broadcast does not own raw finalization`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val broadcaster = AlarmStateBroadcaster { entered.countDown(); release.await() }
        val writers = PathRecordingSessionWriters.open(directory)
        val close = Executors.newSingleThreadExecutor()
        try {
            broadcaster.offer(AlarmBroadcastSnapshot(1, "lost"))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            val bytes = ByteArray(4_096) { it.toByte() }
            writers.appendReceiverRx(bytes)
            broadcaster.offer(AlarmBroadcastSnapshot(generation = 1))
            val result = close.submit<RecordingSessionFinalization> { closeRecordingSessionWriters(writers, null) }.get(10, TimeUnit.SECONDS)
            assertTrue(result.closeReport.issues.isEmpty())
            assertEquals(1L, release.count)
            assertArrayEquals(bytes, Files.readAllBytes(directory.resolve("receiver-rx.raw")))
        } finally { release.countDown(); broadcaster.close(); writers.closeAll(); close.shutdownNow() }
    }
    @Test fun `blocked alarm effect cannot retain raw stream or stop finalization`() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val dispatcher = AlarmEffectDispatcher(AlarmEffect { _, _ -> entered.countDown(); release.await() }, AlarmEffect { _, _ -> })
        val controller = RecordingAlarmController({ 0 }, { dispatcher.offer(it) }, dispatcher::invalidate)
        val writers = PathRecordingSessionWriters.open(directory)
        val close = Executors.newSingleThreadExecutor()
        try {
            controller.post(AlarmCommand.Begin(1, AlarmSettingsSnapshot.defaults(), 0))
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            val bytes = ByteArray(32_768) { it.toByte() }
            writers.appendReceiverRx(bytes); writers.flushRaw()
            controller.userStop(1)
            val result = close.submit<RecordingSessionFinalization> { closeRecordingSessionWriters(writers, null) }.get(10, TimeUnit.SECONDS)
            assertTrue(result.closeReport.issues.isEmpty())
            assertEquals(1L, release.count)
            assertArrayEquals(bytes, Files.readAllBytes(directory.resolve("receiver-rx.raw")))
        } finally { release.countDown(); controller.close(); dispatcher.close(); writers.closeAll(); close.shutdownNow() }
    }
}
