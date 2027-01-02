package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File

class AlarmNativeBoundaryTest {
    @Test fun expiredAfterClaimBeforeFirstPcmNeverCallsNativeWrite() {
        var now = 4_999L
        val expiresAt = 5_000L
        val claim = now < expiresAt
        assertTrue(claim)
        val gate = AlarmFirstPcmAdmission { now < expiresAt }
        now = expiresAt
        var writes = 0
        if (gate.allow(clipSubmitted = false)) writes++
        assertEquals(0, writes)
        assertTrue(gate.rejected.get())
    }

    @Test fun expiredFirstPcmAdmissionIsStickyAndDoesNotSubmit() {
        var fresh = true
        var checks = 0
        val gate = AlarmFirstPcmAdmission { checks++; fresh }
        assertTrue(gate.allow(clipSubmitted = false))
        fresh = false
        assertFalse(gate.allow(clipSubmitted = false))
        fresh = true
        assertFalse(gate.allow(clipSubmitted = false))
        assertEquals(2, checks)
        assertTrue(gate.rejected.get())
    }

    @Test fun submittedFirstPcmDoesNotRecheckExpiredPosition() {
        var fresh = true
        var checks = 0
        val gate = AlarmFirstPcmAdmission { checks++; fresh }
        assertTrue(gate.allow(clipSubmitted = false))
        gate.markSubmitted()
        fresh = false
        assertTrue(gate.allow(clipSubmitted = false))
        assertTrue(gate.allow(clipSubmitted = true))
        assertEquals(1, checks)
        assertFalse(gate.rejected.get())
    }

    @Test fun disconnectBeforeFirstFrame() {
        val gate = AlarmFrameGate<Any>(preferBluetooth = true)
        val track = Any()
        val frames = mutableListOf<Int>()
        var current = true
        gate.request(track, 2)
        assertFalse(gate.canWrite(track, { current }) { 1 })
        gate.clear()
        assertFalse(gate.canWrite(track, { current }) { 2 })
        gate.request(track, 1)
        assertFalse(gate.canWrite(track, { current }) { 2 })
        fun submit(frame: Int, actual: Int) {
            if (gate.canWrite(track, { current }) { actual }) frames.add(frame)
        }
        submit(1, 1)
        submit(2, 1)
        gate.request(track, 2) // Bluetooth returns during the same pattern.
        submit(3, 1) // Hold the final frame on a still-pending route.
        assertEquals(listOf(1, 2), frames)
        submit(3, 2)
        assertEquals(listOf(1, 2, 3), frames)
        assertFalse(gate.canWrite(track, { current }) { current = false; 2 })
    }

    @Test fun `normal routing never consults or changes native preferred route`() {
        val gate = AlarmFrameGate<Any>(preferBluetooth = false)
        assertTrue(gate.canWrite(Any(), { true }) { error("must not query route") })
    }

    @Test fun `retired native output cannot pass an actual route check`() {
        val gate = AlarmFrameGate<Any>(preferBluetooth = true)
        val retired = Any()
        val replacement = Any()
        gate.request(retired, 2)
        assertFalse(gate.canWrite(retired, { true }) {
            gate.request(replacement, 2)
            2
        })
        assertTrue(gate.canWrite(replacement, { true }) { 2 })
    }

    @Test fun `private speech paths admit only bounded regular files directly in the private directory`() {
        val root = java.nio.file.Files.createTempDirectory("alarm-speech-test").toFile()
        try {
            val speech = File(root, "speech").apply { mkdir() }
            val clip = File(speech, "clip.wav").apply { writeBytes(byteArrayOf(1)) }
            val slot = File(speech, "clip-managed").apply { mkdir() }
            val phrase = File(slot, "speech.wav").apply { writeBytes(byteArrayOf(1)) }
            val outside = File(root, "other.wav").apply { writeBytes(byteArrayOf(1)) }
            val link = File(speech, "link.wav")
            java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
            assertEquals(clip.canonicalFile, validatedAlarmSpeechFile(speech, clip))
            assertEquals(phrase.canonicalFile, validatedAlarmSpeechFile(speech, phrase))
            assertNull(validatedAlarmSpeechFile(speech, outside))
            assertNull(validatedAlarmSpeechFile(speech, link))
            java.io.RandomAccessFile(clip, "rw").use { it.setLength(4L * 1024 * 1024 + 1) }
            assertNull(validatedAlarmSpeechFile(speech, clip))
        } finally { root.deleteRecursively() }
    }
    @Test fun `settings revision revokes queued start and repeat even when the selection is unchanged`() {
        val selected = AlarmAudioSelection(AlarmEpisodeId(4, RecordingAlarmEvidence.CONNECTION, 1),
            AlarmSettingsSnapshot.defaultSound(AlarmCategory.CONNECTION_LOST))
        val desired = AlarmDesiredState(4, 9, emptyList(), selected, false, settingsRevision = 1)
        val fence = AlarmSettingsFence()
        fence.expect(4, 1)
        val request = AlarmAudioRequest(desired) { fence.allows(desired) }
        val calls = mutableListOf<String>()
        val queuedRepeat = { startCurrentAlarmPlayback(request::isCurrent, { calls.add("seek") }, { true },
            {}, { calls.add("repeat") }) }

        startCurrentAlarmPlayback(request::isCurrent, { calls.add("source") }, { true },
            { calls.add("prepare"); fence.expect(4, 2) }, { calls.add("play") })
        queuedRepeat()
        assertEquals(listOf("source", "prepare"), calls)
        assertNull(request.admittedAudio())

        val updated = desired.copy(settingsRevision = 2)
        val replacement = AlarmAudioRequest(updated) { fence.allows(updated) }
        assertEquals(selected, replacement.admittedAudio())
        assertFalse(request.isCurrent())
    }
    @Test fun `source is initialized before routing preparation and first beep`() {
        val calls = mutableListOf<String>()
        startCurrentAlarmPlayback({ true }, { calls.add("source") }, { calls.add("route"); true },
            { calls.add("prepare") }, { calls.add("play") })
        assertEquals(listOf("source", "route", "prepare", "play"), calls)
    }
    @Test fun `unavailable route never prepares or plays default audio`() {
        var calls = 0
        startCurrentAlarmPlayback({ true }, {}, { false }, { calls++ }, { calls++ })
        assertEquals(0, calls)
    }
    @Test fun `cancellation while preparing cannot start late audio`() {
        var current = true
        var played = false
        startCurrentAlarmPlayback({ current }, {}, { true }, { current = false }, { played = true })
        assertFalse(played)
    }
    @Test fun `canceled output creation is disposed and initialization retry allocates nothing`() {
        var current = true
        var created = 0
        var disposed = 0
        val create = { created++; current = false; Any() }
        assertThrows(IllegalStateException::class.java) {
            createCurrentAlarmOutput({ current }, create, { disposed++ }, { fail("unexpected disposal failure") })
        }
        assertEquals(1, created)
        assertEquals(1, disposed)
        assertThrows(IllegalStateException::class.java) {
            createCurrentAlarmOutput({ current }, create, { disposed++ }, { fail("unexpected disposal failure") })
        }
        assertEquals(1, created)
    }
    @Test fun `disposal failure on creation thread prevents replacement ownership`() {
        val guard = AlarmReleaseGuard()
        var current = true
        assertThrows(IllegalStateException::class.java) {
            createCurrentAlarmOutput({ current }, { current = false; Any() }, { error("native release failed") }, guard::unconfirmed)
        }
        var cleanupCalls = 0
        assertThrows(IllegalStateException::class.java) { guard.release { cleanupCalls++ } }
        assertEquals(1, cleanupCalls) // Still request renderer shutdown once; never claim disposal confirmed.
        assertThrows(IllegalStateException::class.java) { guard.release { cleanupCalls++ } }
        assertEquals(1, cleanupCalls)
    }
    @Test fun `successful player release cannot discard still pending native output`() {
        var now = 0L
        val guard = AlarmReleaseGuard({ now }, { now += it })
        var released = false
        assertThrows(IllegalStateException::class.java) { guard.release({ true }) { released = true } }
        assertTrue(released)
        assertEquals(500L, now)
        assertThrows(IllegalStateException::class.java) { guard.release { fail("must retain failed release") } }
    }
    @Test fun `completed native disposal allows subsequent replacement`() {
        var now = 0L
        val guard = AlarmReleaseGuard({ now }, { now += it })
        var releases = 0
        guard.release({ now < 100 }) { releases++ }
        guard.release { releases++ }
        assertEquals(100L, now)
        assertEquals(2, releases)
    }
}
