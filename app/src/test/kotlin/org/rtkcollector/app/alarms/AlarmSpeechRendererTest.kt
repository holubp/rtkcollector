package org.rtkcollector.app.alarms

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AlarmSpeechRendererTest {
    @Test fun lateReceiptDisposesPrivateClip() = withRenderer { renderer ->
        val deadline = SpeechDeadline.start()
        val receipt = AlarmSpeechReceipt(deadline)
        assertNull(receipt.poll())
        receipt.close()
        renderer.prepare(1, "late delivery", null, 1f, deadline, receipt::deliver)
        val call = calls.next().also { it.good() }
        assertEquals(call.file, disposed.next())
        assertFalse(call.file.exists())
    }

    @Test fun exactStopRevokesReadyReceiptWhilePlayerCannotPoll() = withRenderer { renderer ->
        val stopFence = AlarmPlaybackStopFence()
        val playerBlocked = CountDownLatch(1)
        val unblockPlayer = CountDownLatch(1)
        val playerFinished = CountDownLatch(1)
        val observed = AtomicReference<SpeechResult?>(null)
        val nanos = AtomicLong()
        val receipt = QueuedAlarmSpeech.managed(SpeechDeadline.start(nanos::get))
        renderer.prepare(1, "old generation", null, 1f, receipt.synthesisDeadline, { true },
            { stopFence.retired(10) }, readyUntil = receipt.readyUntil) {
            receipt.deliver(it)
            playerBlocked.countDown()
            try {
                unblockPlayer.await()
                observed.set(receipt.poll())
            } finally { playerFinished.countDown() }
        }
        val old = calls.next().also { it.good() }
        try {
            assertTrue(playerBlocked.await(2, SECONDS))
            renderer.prepare(2, "successor", null, 1f, SpeechDeadline.start { 0L }, { true },
                { stopFence.retired(11) }) { results.add(it) }
            val next = calls.next().also { it.good() }
            val ready = results.next() as SpeechResult.Ready
            nanos.set(MILLISECONDS.toNanos(4_000))
            stopFence.stop(10)
            assertEquals(old.file, disposed.next())
            assertEquals(1L, playerFinished.count)
            assertFalse(old.file.exists())
            assertTrue(next.file.exists())
            unblockPlayer.countDown()
            assertTrue(playerFinished.await(2, SECONDS))
            assertTrue((observed.get() as SpeechResult.Ready).clip.isRevoked())
            ready.clip.close()
        } finally { unblockPlayer.countDown() }
    }

    @Test fun fourSecondCustomOpeningPlaysBeforeExactlyOneReadyWarning() = withRenderer { renderer ->
        val nanos = AtomicLong()
        val policy = RecordingAlarmPolicy()
        val queue = AlarmCueQueue()
        val cause = RecordingAlarmEvidence.CONNECTION
        val other = AlarmCauseKey(AlarmCategory.DOWNLOAD_INTERRUPTED, "NTRIP DOWNLOAD", "1")
        val defaults = AlarmSettingsSnapshot.defaults()
        val custom = AlarmSoundChoice.SystemNotification("content://media/internal/audio/media/9")
        assertTrue(isAlarmSoundUri(custom.uri))
        val settings = defaults.copy(categories = defaults.categories + mapOf(
            cause.category to defaults.categories.getValue(cause.category).copy(sound = custom, repeat = false),
            other.category to defaults.categories.getValue(other.category).copy(acoustic = true, speech = false, repeat = false),
        ))
        policy.accept(AlarmCommand.Begin(1, settings, 0, 1, managedPlayback = true))
        queue.reconcile(policy.accept(AlarmCommand.CauseRaised(1, cause, "receiver", 0)))

        val opening = requireNotNull(queue.nextManagedReady(0, null, preparingSpeech = true) { true })
        assertEquals(AlarmCueMaterial.Pattern(custom), opening.material)
        val openingAttempt = requireNotNull(queue.claim(opening.id))
        queue.reconcile(policy.accept(AlarmCommand.CauseRaised(1, other, "network", 1)))
        val warning = requireNotNull(queue.nextPhrase(0) { true })
        val phrase = warning.material as AlarmCueMaterial.Phrase
        val receipt = QueuedAlarmSpeech.managed(SpeechDeadline.start(nanos::get))
        val readyDelivered = CountDownLatch(1)
        renderer.prepare(1, phrase.text, phrase.voiceId, phrase.rate, receipt.synthesisDeadline,
            { true }, { false }, readyUntil = receipt.readyUntil) {
            receipt.deliver(it)
            readyDelivered.countDown()
        }
        val call = calls.next().also { it.good() }
        assertTrue(readyDelivered.await(2, SECONDS))
        assertEquals(phrase.text, call.text)

        // The custom clip is still in flight after the synthesis cutoff. Nothing can overtake it.
        val clipEnd = 4_000L
        nanos.set(MILLISECONDS.toNanos(clipEnd))
        assertTrue(receipt.synthesisDeadline.isExpired())
        assertNull(queue.nextManagedReady(clipEnd - 1, warning, preparingSpeech = true) { true })
        assertTrue(queue.complete(opening.id, openingAttempt, played = true))
        queue.reconcile(policy.accept(AlarmCommand.CueFinished(1, opening.id, openingAttempt, true, clipEnd, opening.dueAt)))
        val ready = receipt.poll() as SpeechResult.Ready
        assertEquals(warning, queue.nextManagedReady(clipEnd, warning, preparingSpeech = true) { true })
        val speechAttempt = requireNotNull(queue.claim(warning.id))
        val playbackDeadline = ready.clip.beginPlayback()
        assertEquals(MILLISECONDS.toNanos(AlarmSpeechRenderer.READY_MS), playbackDeadline.remainingNanos())
        val speechEnd = clipEnd + AlarmSpeechRenderer.READY_MS
        RandomAccessFile(ready.clip.file, "r").use { openSource ->
            assertEquals(0x52494646, openSource.readInt())
            // A stalled native owner does not stop independent reclamation on the new cutoff.
            nanos.set(MILLISECONDS.toNanos(speechEnd))
            assertEquals(call.file, disposed.next())
            assertFalse(call.file.exists())
            assertEquals(0x52494646, openSource.run { seek(0); readInt() })
        }
        assertTrue(queue.complete(warning.id, speechAttempt, played = true))
        queue.reconcile(policy.accept(AlarmCommand.CueFinished(1, warning.id, speechAttempt, true, speechEnd, warning.dueAt)))
        val otherSound = requireNotNull(queue.nextManagedReady(speechEnd, null, preparingSpeech = false) { true })
        assertEquals(other, otherSound.id.episode.cause)
        assertEquals(CuePhase.FIRST_SOUND, otherSound.id.phase)
        assertTrue(queue.complete(otherSound.id, requireNotNull(queue.claim(otherSound.id)), played = true))
        assertNull(queue.next(speechEnd))
        assertNull(queue.nextPhrase(speechEnd) { true })
        assertTrue(calls.isEmpty())
    }

    @Test fun queuedWarningLeaseUnlinksEvenWithoutAPlaybackHandoff() = withRenderer { renderer ->
        val nanos = AtomicLong()
        val receipt = QueuedAlarmSpeech.managed(SpeechDeadline.start(nanos::get))
        val readyDelivered = CountDownLatch(1)
        renderer.prepare(1, "Queued warning", null, 1f, receipt.synthesisDeadline, { true }, { false },
            readyUntil = receipt.readyUntil) {
            receipt.deliver(it)
            readyDelivered.countDown()
        }
        val call = calls.next().also { it.good() }
        assertTrue(readyDelivered.await(2, SECONDS))
        nanos.set(receipt.readyUntil.remainingNanos())
        assertEquals(call.file, disposed.next())
        assertFalse(call.file.exists())
        assertEquals(SpeechResult.Failed(SpeechFailure.TIMEOUT), receipt.poll())
    }

    @Test fun delayedStopDoesNotRevokeSuccessorOrPostStopPreview() {
        val stopFence = AlarmPlaybackStopFence()
        val old = stopFence.stamp()
        stopFence.stop(10)
        assertTrue(stopFence.retiredPreview(10, old))
        assertFalse(stopFence.retiredPreview(11, old))
        val new = stopFence.stamp()
        stopFence.stop(10)
        stopFence.stop(9)
        assertFalse(stopFence.retiredPreview(10, new))
        stopFence.stop(11)
        assertTrue(stopFence.retiredPreview(10, new))
    }

    @Test fun cancelAnAlreadyDeliveredAttemptDoesNotRevokeAnotherAttempt() = withRenderer { renderer ->
        val deadline = SpeechDeadline.start { 0L }
        renderer.prepare(1, "old cue", null, 1f, deadline) { results.add(it) }
        val first = calls.next().also { it.good() }
        val old = results.next() as SpeechResult.Ready
        renderer.prepare(2, "successor cue", null, 1f, deadline) { results.add(it) }
        val second = calls.next().also { it.good() }
        val successor = results.next() as SpeechResult.Ready
        renderer.cancel(1)
        assertEquals(first.file, disposed.next())
        assertTrue(old.clip.isRevoked())
        assertFalse(successor.clip.isRevoked())
        assertTrue(second.file.exists())
        successor.clip.close()
    }

    @Test fun cutoffUnlinksBothAnUnpolledReceiptAndAnOpenNativeSource() = withRenderer { renderer ->
        val nanos = AtomicLong()
        val deadline = SpeechDeadline.start(nanos::get)
        val firstReceipt = AlarmSpeechReceipt(deadline)
        val firstDelivered = CountDownLatch(1)
        renderer.prepare(1, "unpolled", null, 1f, deadline) {
            firstReceipt.deliver(it)
            firstDelivered.countDown()
        }
        val unpolled = calls.next().also { it.good() }
        assertTrue(firstDelivered.await(2, SECONDS))
        val nativeReceipt = AlarmSpeechReceipt(deadline)
        val nativeDelivered = CountDownLatch(1)
        renderer.prepare(2, "native handoff", null, 1f, deadline) {
            nativeReceipt.deliver(it)
            nativeDelivered.countDown()
        }
        val native = calls.next().also { it.good() }
        assertTrue(nativeDelivered.await(2, SECONDS))
        val handedOff = nativeReceipt.poll() as SpeechResult.Ready

        RandomAccessFile(handedOff.clip.file, "r").use { openSource ->
            nanos.set(MILLISECONDS.toNanos(AlarmSpeechRenderer.READY_MS))
            assertEquals(setOf(unpolled.file, native.file), setOf(disposed.next(), disposed.next()))
            assertFalse(unpolled.file.exists())
            assertFalse(native.file.exists())
            assertTrue(handedOff.clip.isRevoked())
            assertEquals(0x52494646, openSource.readInt())
        }
        assertEquals(SpeechResult.Failed(SpeechFailure.TIMEOUT), firstReceipt.poll())
    }
    @get:Rule val folder = TemporaryFolder()
    private val local = voice("local", "en-US", true)
    private val engine = FakeEngine(listOf(local))
    private val calls = LinkedBlockingQueue<Call>()
    private val results = LinkedBlockingQueue<SpeechResult>()
    private val disposed = LinkedBlockingQueue<File>()
    private var cleanupGate: () -> Unit = {}

    @Test fun networkAndUninstalledVoicesExcluded() = withRenderer { renderer ->
        engine.catalog = listOf(local, voice("network", "en", false), voice("missing", "en", false),
            voice("different-language", "fr-FR", true))
        val lists = LinkedBlockingQueue<List<OfflineVoice>>()
        renderer.voices { lists.add(it) }
        assertEquals(listOf(local.voice, voice("different-language", "fr-FR", true).voice), lists.next())
    }

    @Test fun settingsReentryKeepsOneInventoryAndConflatesBlockedRefreshes() = withRenderer { renderer ->
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val queries = AtomicInteger()
        val factories = AtomicInteger()
        val inventory = AlarmOfflineVoiceInventory()
        val factory = { factories.incrementAndGet(); renderer }
        val replacement = voice("installed-later", "en-US", true)
        engine.catalogGate = {
            when (queries.incrementAndGet()) {
                1 -> { firstEntered.countDown(); releaseFirst.await() }
                2 -> { secondEntered.countDown(); releaseSecond.await() }
                else -> Unit
            }
        }
        try {
            inventory.refresh(factory)
            assertTrue(firstEntered.await(2, SECONDS))
            repeat(100) { inventory.refresh(factory) }
            assertEquals(1, factories.get())
            assertEquals(1, queries.get())
            releaseFirst.countDown()
            assertTrue(secondEntered.await(2, SECONDS))
            assertNull(inventory.voices.value)
            engine.catalog = listOf(replacement, voice("online", "en-US", false))
            releaseSecond.countDown()
            assertEquals(listOf(replacement.voice), runBlocking {
                withTimeout(2_000) { inventory.voices.first { it != null } }
            })
            assertEquals(2, queries.get())
        } finally {
            releaseFirst.countDown()
            releaseSecond.countDown()
        }
    }

    @Test fun removedVoiceUsesOnlyCompatibleOfflineDefault() = withRenderer { renderer ->
        engine.catalog = listOf(voice("other-script", "en-Shaw", true), voice("network", "en-US", false), local)
        renderer.prepare(1, "Receiver disconnected", "gone", 0.5f) { results.add(it) }
        val call = calls.next()
        assertEquals(local.voice.id, engine.selected)
        assertEquals(0.5f, engine.rate, 0f)
        assertFalse(call.file.name.contains("Receiver"))
        assertFalse(call.id.contains("Receiver"))
        call.good()
        val clip = results.next() as SpeechResult.Ready
        assertEquals(local.voice, clip.voice)
        assertTrue(clip.savedVoiceMissing)
        assertTrue(clip.clip.file.isFile)
        clip.clip.close()
        clip.clip.close()
        assertEquals(call.file, disposed.next())
        assertFalse(call.file.exists())
    }

    @Test fun neverPassesTextWhenActiveVoiceDoesNotMatchTheOfflineSelection() = withRenderer { renderer ->
        engine.verified = voice("local", "en-US", false)
        renderer.prepare(2, "private phrase", null, 1f) { results.add(it) }
        assertEquals(SpeechResult.Unavailable(false), results.next())
        assertTrue(calls.isEmpty())
    }

    @Test fun neverFallsBackToAnIncompatibleOrNetworkVoice() = withRenderer { renderer ->
        engine.catalog = listOf(voice("other-script", "en-Shaw", true), voice("network", "en-US", false))
        renderer.prepare(1, "private phrase", "removed", 1f) { results.add(it) }
        assertEquals(SpeechResult.Unavailable(true), results.next())
        assertNull(engine.selected)
        assertTrue(calls.isEmpty())
    }

    @Test fun savedVoiceLostDuringFinalVerificationFallsBackWithoutSendingTextToIt() = withRenderer { renderer ->
        val saved = voice("saved", "fr-FR", true)
        engine.catalog = listOf(saved, local)
        engine.beforeSubmission = {
            if (engine.selected == "saved") engine.catalog = listOf(local)
        }
        renderer.prepare(1, "private phrase", "saved", 1f) { results.add(it) }
        val call = calls.next()
        assertEquals(local.voice.id, engine.selected)
        call.good()
        val ready = results.next() as SpeechResult.Ready
        assertTrue(ready.savedVoiceMissing)
        ready.clip.close()
        assertTrue(calls.isEmpty())
    }

    @Test fun cancelWhileFinalVoiceQueryIsBlockedNeverSubmitsText() = withRenderer { renderer ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        engine.beforeSubmission = { entered.countDown(); release.await() }
        try {
            renderer.prepare(1, "private phrase", null, 1f) { results.add(it) }
            assertTrue(entered.await(2, SECONDS))
            renderer.cancel(1)
            renderer.close()
            release.countDown()
            assertTrue(engine.closed.await(2, SECONDS))
            assertTrue(calls.isEmpty())
            assertTrue(results.isEmpty())
        } finally {
            release.countDown()
        }
    }

    @Test fun blockedCleanupDoesNotDelayEitherTypedTerminalResult() = withRenderer { renderer ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        cleanupGate = { entered.countDown(); release.await() }
        try {
            renderer.prepare(1, "bad output", null, 1f) { results.add(it) }
            val malformed = calls.next()
            malformed.complete(malformed.id, true)
            assertTrue(entered.await(2, SECONDS))
            assertEquals(SpeechResult.Failed(SpeechFailure.INVALID_AUDIO), results.next())
            renderer.prepare(2, "pending deadline", null, 1f) { results.add(it) }
            assertEquals(SpeechResult.Failed(SpeechFailure.TIMEOUT), results.next())
            assertTrue(calls.isEmpty())
            assertTrue(malformed.file.exists())
        } finally {
            release.countDown()
        }
    }

    @Test fun blockedRecipientDoesNotHoldTheDeadlineLane() = withRenderer { renderer ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        engine.catalogGate = { release.await() }
        try {
            renderer.prepare(1, "first", null, 1f) {
                entered.countDown()
                release.await()
            }
            assertTrue(entered.await(5, SECONDS))
            renderer.prepare(2, "second", null, 1f) { results.add(it) }
            assertEquals(SpeechResult.Failed(SpeechFailure.TIMEOUT), results.next())
        } finally {
            release.countDown()
        }
    }

    @Test fun saturatedDeliveryDisposesQueuedAndDroppedClipsWithoutHandingOffExpiredReadiness() = withRenderer { renderer ->
        val firstEntered = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            renderer.prepare(101, "", null, 1f) { firstEntered.countDown(); release.await() }
            assertTrue(firstEntered.await(2, SECONDS))
            renderer.prepare(102, "", null, 1f) { secondEntered.countDown(); release.await() }
            assertTrue(secondEntered.await(2, SECONDS))

            val first = renderer.prepare(103, "first queued", null, 1f) { results.add(it) }
            val firstCall = calls.next()
            firstCall.good()
            val second = renderer.prepare(104, "second queued", null, 1f) { results.add(it) }
            val secondCall = calls.next()
            secondCall.good()
            val droppedResult = LinkedBlockingQueue<SpeechResult>()
            val dropped = renderer.prepare(105, "no delivery slot", null, 1f) { droppedResult.add(it) }
            val droppedCall = calls.next()
            droppedCall.good()

            // Both result workers stay blocked: rejection and expiry must dispose on other lanes.
            assertEquals(droppedCall.file, disposed.next())
            assertEquals(setOf(firstCall.file, secondCall.file), setOf(disposed.next(), disposed.next()))
            assertTrue(first.isExpired())
            assertTrue(second.isExpired())
            assertEquals(0L, first.remainingNanos())
            assertTrue(results.isEmpty())
            // The coordinator's watchdog can retire a dropped attempt without any renderer result.
            val remaining = dropped.remainingNanos()
            if (remaining > 0) CountDownLatch(1).await(remaining, java.util.concurrent.TimeUnit.NANOSECONDS)
            assertTrue(dropped.isExpired())
            assertTrue(droppedResult.isEmpty())

            release.countDown()
            repeat(2) { assertEquals(SpeechResult.Failed(SpeechFailure.TIMEOUT), results.next()) }
            assertTrue(droppedResult.isEmpty())
            val reused = renderer.prepare(106, "already stale at dispatch", null, 1f, dropped) { results.add(it) }
            assertSame(dropped, reused)
            assertEquals(SpeechResult.Failed(SpeechFailure.TIMEOUT), results.next())
            assertTrue(calls.isEmpty())
        } finally {
            release.countDown()
        }
    }

    @Test fun onlyLatestPendingRequestStartsAfterActiveSynthesis() = withRenderer { renderer ->
        renderer.prepare(1, "active", null, 1f) { results.add(it) }
        val first = calls.next()
        val replaced = CountDownLatch(1)
        renderer.prepare(2, "obsolete", null, 1f) { replaced.countDown() }
        renderer.prepare(3, "latest", null, 1f) { results.add(it) }
        assertTrue(calls.isEmpty())
        first.good()
        (results.next() as SpeechResult.Ready).clip.close()
        val last = calls.next()
        assertEquals("latest", last.text)
        last.good()
        (results.next() as SpeechResult.Ready).clip.close()
        assertEquals(1L, replaced.count)
    }

    @Test fun blockedInitDoesNotBlockCallerDeadlineOrClose() = withRenderer { renderer ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        engine.catalogGate = { entered.countDown(); release.await() }
        try {
            renderer.prepare(1, "private phrase", null, 1f) { results.add(it) }
            assertTrue(entered.await(2, SECONDS))
            val replaced = CountDownLatch(1)
            renderer.prepare(2, "superseded", null, 1f) { replaced.countDown() }
            renderer.prepare(3, "pending", null, 1f) { results.add(it) }
            assertEquals(SpeechResult.Failed(SpeechFailure.TIMEOUT), results.next())
            assertEquals(SpeechResult.Failed(SpeechFailure.TIMEOUT), results.next())
            renderer.close()
            assertTrue(calls.isEmpty())
            assertEquals(1L, replaced.count)
        } finally {
            release.countDown()
        }
    }

    @Test fun lateFileAfterCancelDisposedAndCallbackFromOldAttemptIgnored() = withRenderer { renderer ->
        renderer.prepare(10, "first", null, 1f) { results.add(it) }
        val old = calls.next()
        renderer.cancel(10)
        renderer.prepare(11, "second", null, 1f) { results.add(it) }
        val next = calls.next()
        assertFalse(old.file.exists())
        assertNotEquals(old.id, next.id)
        // A late signal from the old attempt arrives while the new attempt is active.
        old.complete(old.id, true)
        next.complete(old.id, true)
        next.good()
        val ready = results.next() as SpeechResult.Ready
        assertEquals(next.file, ready.clip.file)
        next.complete(next.id, true) // duplicate completion must not dispose an owned clip
        assertTrue(next.file.exists())
        ready.clip.close()
        assertTrue(results.isEmpty())
    }

    @Test fun deadlineDisposesFileEvenWhileSynthesisCallIsBlocked() = withRenderer { renderer ->
        val release = CountDownLatch(1)
        engine.synthesisGate = { release.await() }
        try {
            renderer.prepare(5, "blocked", null, 1f) { results.add(it) }
            val call = calls.next()
            assertTrue(call.file.exists())
            assertEquals(SpeechResult.Failed(SpeechFailure.TIMEOUT), results.next())
            assertEquals(call.file, disposed.next())
            assertFalse(call.file.exists())
            renderer.close()
            call.complete(call.id, true)
            assertTrue(results.isEmpty())
        } finally {
            release.countDown()
        }
    }

    @Test fun closeFencesActiveAndPendingWhileEngineCallIsBlocked() = withRenderer { renderer ->
        val release = CountDownLatch(1)
        engine.synthesisGate = { release.await() }
        try {
            renderer.prepare(1, "active", null, 1f) { results.add(it) }
            val active = calls.next()
            renderer.prepare(2, "pending", null, 1f) { results.add(it) }
            renderer.close()
            assertEquals(1L, engine.closed.count)
            active.complete(active.id, true)
            release.countDown()
            assertTrue(engine.closed.await(2, SECONDS))
            assertFalse(active.file.exists())
            assertTrue(results.isEmpty())
            assertTrue(calls.isEmpty())
        } finally {
            release.countDown()
        }
    }

    @Test fun invalidOversizedAndRejectedFilesNeverBecomeClips() = withRenderer { renderer ->
        renderer.prepare(1, "malformed", null, 1f) { results.add(it) }
        val malformed = calls.next()
        malformed.file.writeText("not audio")
        malformed.complete(malformed.id, true)
        assertEquals(SpeechResult.Failed(SpeechFailure.INVALID_AUDIO), results.next())
        assertEquals(malformed.file, disposed.next())
        assertFalse(malformed.file.exists())

        renderer.prepare(2, "too big", null, 1f) { results.add(it) }
        val huge = calls.next()
        RandomAccessFile(huge.file, "rw").use { it.setLength(4L * 1024 * 1024 + 1) }
        huge.complete(huge.id, true)
        assertEquals(SpeechResult.Failed(SpeechFailure.INVALID_AUDIO), results.next())
        assertEquals(huge.file, disposed.next())
        assertFalse(huge.file.exists())

        engine.accept = false
        renderer.prepare(3, "rejected", null, 1f) { results.add(it) }
        val rejected = calls.next()
        assertEquals(SpeechResult.Failed(SpeechFailure.ENGINE), results.next())
        assertEquals(rejected.file, disposed.next())
        assertFalse(rejected.file.exists())
    }

    @Test fun invalidRateAndTextAreRejectedBeforeEngineAdmission() = withRenderer { renderer ->
        listOf("private" to Float.NaN, "private" to 0.55f, " " to 1f, "x".repeat(181) to 1f)
            .forEachIndexed { index, (text, rate) ->
                renderer.prepare(index.toLong(), text, null, rate) { results.add(it) }
                assertEquals(SpeechResult.Failed(SpeechFailure.INVALID_REQUEST), results.next())
                assertTrue(calls.isEmpty())
            }
    }

    @Test fun designDefaultPhrasesReachLocalSynthesisAtSlowestRate() = withRenderer { renderer ->
        listOf(
            "Recording interrupted. Check the recorder.", "Recording has resumed.",
            "GPS receiver disconnected.", "GPS receiver reconnected.",
            "Position lost.", "Position acquired again.",
            "RTKLIB processing interrupted.", "RTKLIB processing resumed.",
            "Cannot connect to the NTRIP caster.", "NTRIP corrections are now being received.",
            "NTRIP corrections lost.", "NTRIP corrections restored.",
            "Cannot start NTRIP upload.", "NTRIP upload started successfully.",
            "NTRIP upload interrupted.", "NTRIP upload resumed.",
        ).forEachIndexed { index, phrase ->
            val deadline = renderer.prepare(index.toLong(), phrase, null, 0.5f) { results.add(it) }
            val call = calls.next()
            assertEquals(phrase, call.text)
            assertEquals(0.5f, engine.rate, 0f)
            call.good()
            val ready = results.next() as SpeechResult.Ready
            assertSame(deadline, ready.deadline)
            ready.clip.close()
        }
    }

    private fun withRenderer(block: (AlarmSpeechRenderer) -> Unit) {
        AlarmSpeechRenderer(engine, { folder.root }, { Locale.US }, { it.script.ifEmpty { "Latn" } }) {
            cleanupGate()
            it.delete()
            it.parentFile?.delete()
            disposed.add(it)
        }.use(block)
    }

    private fun <T> LinkedBlockingQueue<T>.next(): T = requireNotNull(poll(6, SECONDS))

    private fun voice(id: String, locale: String, installedOffline: Boolean) =
        SpeechEngineVoice(OfflineVoice(id, locale, id), installedOffline)

    private class Call(val text: String, val id: String, val file: File, val complete: (String, Boolean) -> Unit) {
        fun good() {
            file.writeBytes(ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(38); put("WAVEfmt ".toByteArray()); putInt(16)
                putShort(1); putShort(1); putInt(16000); putInt(32000); putShort(2); putShort(16)
                put("data".toByteArray()); putInt(2); putShort(1)
            }.array())
            complete(id, true)
        }
    }

    private inner class FakeEngine(@Volatile var catalog: List<SpeechEngineVoice>) : AlarmSpeechEngine {
        val closed = CountDownLatch(1)
        @Volatile var catalogGate = {}
        @Volatile var synthesisGate = {}
        @Volatile var beforeSubmission = {}
        @Volatile var selected: String? = null
        @Volatile var rate = 0f
        @Volatile var verified: SpeechEngineVoice? = null
        @Volatile var accept = true
        override fun voices(): List<SpeechEngineVoice> { catalogGate(); return catalog }
        override fun select(id: String, rate: Float): SpeechEngineVoice? {
            selected = id
            this.rate = rate
            return verified ?: catalog.firstOrNull { it.voice.id == id }
        }
        override fun synthesize(
            text: String, file: File, id: String, admission: SpeechAdmission, complete: (String, Boolean) -> Unit,
        ): SpeechSubmission {
            beforeSubmission()
            if (catalog.none { it.voice.id == selected && it.installedOffline }) return SpeechSubmission.VOICE_CHANGED
            if (!admission.trySubmit()) return SpeechSubmission.REVOKED
            calls.add(Call(text, id, file, complete))
            synthesisGate()
            return if (accept) SpeechSubmission.ACCEPTED else SpeechSubmission.REJECTED
        }
        override fun materialize(file: File) = true
        override fun stop() = true
        override fun close() = closed.countDown()
    }
}
