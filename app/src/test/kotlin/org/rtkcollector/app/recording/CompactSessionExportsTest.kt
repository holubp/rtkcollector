package org.rtkcollector.app.recording

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import org.rtkcollector.app.profile.ExportStorage
import org.rtkcollector.app.profile.RecordingPolicyProfile
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.app.sessions.SessionArchiveManager

class CompactSessionExportsTest {
    private val dir = createTempDirectory("exports").resolve("session-case").also { Files.createDirectory(it) }
    private val exports = listOf("receiver-solution.jsonl", "receiver-ppp-solution.jsonl", "quality-live.jsonl", "receiver-solution.nmea")
    private val retained = listOf("receiver-rx.raw", "tx-to-receiver.raw", "correction-input.raw", "events.jsonl",
        "base-position.json", "rtklib-solution.nmea", "rtklib-solution.pos", "rtklib-status.jsonl", "base-caster-upload.rtcm3")
    private val mirror = "correction-input.rtcm3"
    private val data = ("$" + "test-123\r\n").repeat(50).toByteArray()
    private fun write(name: String, bytes: ByteArray = data) = Files.write(dir.resolve(name), bytes)
    private fun checkBytes(name: String, path: Path = dir) = assertContentEquals(data, Files.readAllBytes(path.resolve(name)))

    @BeforeTest fun setup() {
        (exports + retained + mirror).forEach { write(it) }
        metadata("FINALIZED")
    }
    @AfterTest fun cleanup() { dir.parent.toFile().deleteRecursively() }
    private fun metadata(outcome: String) {
        write("session.json", """{"receiverDriverId":"um980","stopReason":"USER","stopOutcome":"$outcome","stoppedAt":"2026-12-01T00:00:00Z"}""".toByteArray())
    }
    @Test fun legacyAndExplicitProfiles() {
        val profile = RecordingPolicyProfile("p","P")
        assertEquals(ExportStorage.FULL, RecordingPolicyProfile.fromJson(profile.toJson().apply { remove("exportStorage") }).exportStorage)
        ExportStorage.entries.forEach {
            val selected = profile.copy(exportStorage = it)
            assertEquals(selected, RecordingPolicyProfile.fromJson(selected.toJson()))
        }
    }
    @Test fun essentialRoundTripsWithArchiveAndProtectsLiveFiles() {
        CompactSessionExports.compact(dir, ExportStorage.ESSENTIAL)
        (exports + mirror).forEach { assertFalse(Files.exists(dir.resolve(it)), it) }
        retained.forEach { checkBytes(it) }
        assertEquals(dir.resolve("correction-input.raw"), CompactSessionExports.correctionSource(dir))
        val share = SessionNmeaShareSelection.fromSessionDirectories(listOf(dir), dir.parent.resolve("cache"),
            setOf(SessionNmeaSource.RECEIVER_SOLUTION))
        assertContentEquals(data, Files.readAllBytes(SessionNmeaExporter.export(share.plans.single())))
        assertFalse(Files.exists(dir.resolve(exports.last())))
        val archive = SessionArchiveManager.archiveSession(dir)
        val restored = SessionArchiveManager.restoreArchive(archive)
        CompactSessionExports.restore(restored)
        (exports + retained + mirror).forEach { checkBytes(it, restored) }
    }
    @Test fun standardKeepsNmeaAndDifferentMirrorAndDoesNotOverwrite() {
        write(mirror, byteArrayOf(3))
        CompactSessionExports.compact(dir, ExportStorage.STANDARD)
        checkBytes(exports.last())
        assertEquals(1L, Files.size(dir.resolve(mirror)))
        write(exports.first(), byteArrayOf(9))
        assertFails { CompactSessionExports.restore(dir) }
        assertEquals(1L, Files.size(dir.resolve(exports.first())))
        assertTrue(Files.exists(dir.resolve(CompactSessionExports.PACK)))
    }
    @Test fun fullActiveAndBadCloseAreNotPacked() {
        CompactSessionExports.compact(dir, ExportStorage.FULL)
        ActiveRecordingSessionRegistry.retainWriter(dir.toString()).use {
            assertFails { CompactSessionExports.compact(dir, ExportStorage.ESSENTIAL) }
        }
        listOf("", "CLOSE_FAILED", "EVIDENCE_INCOMPLETE").forEach {
            metadata(it)
            CompactSessionExports.compact(dir, ExportStorage.ESSENTIAL)
        }
        (exports + retained + mirror).forEach { checkBytes(it) }
        assertFalse(Files.exists(dir.resolve(CompactSessionExports.PACK)))
    }
    @Test fun corruptedCorrectionInputIsNotPassedToReplay() {
        CompactSessionExports.compact(dir, ExportStorage.STANDARD)
        write("correction-input.raw", byteArrayOf(1))
        assertFails { CompactSessionExports.correctionSource(dir) }
        assertFails { CompactSessionExports.restore(dir) }
        assertFalse(Files.exists(dir.resolve(mirror)))
    }
    @Test fun interruptedRestoreDoesNotPermitUncheckedCorrections() {
        CompactSessionExports.compact(dir, ExportStorage.ESSENTIAL)
        write(mirror, "different".toByteArray())
        assertEquals(dir.resolve("correction-input.raw"), CompactSessionExports.correctionSource(dir))
        write("correction-input.raw", "different".toByteArray())
        assertFails { CompactSessionExports.correctionSource(dir) }
    }
    @Test fun differingRegeneratedNmeaDoesNotBlockExactRestore() {
        write("receiver-rx.raw", "\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n".toByteArray())
        CompactSessionExports.compact(dir, ExportStorage.ESSENTIAL)
        assertTrue(SessionExportRecovery.receiverNmea(dir, "um980", org.rtkcollector.receiver.unicore.Um980NmeaExportOptions()))
        val generated = Files.readAllBytes(dir.resolve(exports.last()))
        assertFalse(data.contentEquals(generated))
        assertTrue(SessionExportRecovery.receiverNmea(dir, "um980", org.rtkcollector.receiver.unicore.Um980NmeaExportOptions()))
        write("receiver-rx.raw", "\$GPGGA,123520,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*4D\r\n".toByteArray())
        assertFailsWith<IllegalArgumentException> {
            SessionExportRecovery.receiverNmea(dir, "um980", org.rtkcollector.receiver.unicore.Um980NmeaExportOptions())
        }
        assertFalse(Files.exists(dir.resolve("receiver-solution.original.nmea")))
        assertEquals(5, CompactSessionExports.restore(dir))
        assertContentEquals(generated, Files.readAllBytes(dir.resolve(exports.last())))
        checkBytes("receiver-solution.original.nmea")
        (exports.dropLast(1) + mirror).forEach { checkBytes(it) }
    }
    @Test fun invalidExistingPackCannotReplaceAnything() {
        ZipOutputStream(Files.newOutputStream(dir.resolve(CompactSessionExports.PACK))).use {
            it.putNextEntry(ZipEntry("receiver-rx.raw"))
            it.write(3)
        }
        assertFails { CompactSessionExports.restore(dir) }
        assertFails { CompactSessionExports.compact(dir, ExportStorage.ESSENTIAL) }
        (exports + retained + mirror).forEach { checkBytes(it) }
    }
    @Test fun failedCloseCannotShortenNmeaOrExistingJson() {
        metadata("CLOSE_FAILED")
        val gga = "\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n"
        write("receiver-rx.raw", gga.toByteArray())
        assertFalse(SessionExportRecovery.receiverNmea(dir, "um980", org.rtkcollector.receiver.unicore.Um980NmeaExportOptions()))
        assertEquals(0, SessionExportRecovery.rebuildMissing(dir))
        exports.forEach { checkBytes(it) }
        Files.delete(dir.resolve(exports.first()))
        assertEquals(1, SessionExportRecovery.rebuildMissing(dir))
        assertTrue(Files.readAllLines(dir.resolve(exports.first())).single().contains("nmea-gga"))
        checkBytes("quality-live.jsonl")
    }
    @Test fun recordedPppOptionOverridesTodaysProfile() {
        val fallback = org.rtkcollector.receiver.unicore.Um980NmeaExportOptions(pppGgaQuality = 5)
        val metadata = org.json.JSONObject().put("pppNmeaGgaQuality", 9)
        assertEquals(9, SessionExportRecovery.options(metadata, fallback).pppGgaQuality)
        assertEquals(5, SessionExportRecovery.options(null, fallback).pppGgaQuality)
    }
    @Test fun replayFillsZeroLengthSolutionWithoutTouchingOtherExports() {
        write("receiver-rx.raw", "\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n".toByteArray())
        write(exports.first(), byteArrayOf())
        assertEquals(1, SessionExportRecovery.rebuildMissing(dir))
        assertTrue(Files.size(dir.resolve(exports.first())) > 0)
        exports.drop(1).forEach { checkBytes(it) }
    }
    @Test fun packedNmeaShareAndReplayDoNotUnpackOtherFiles() {
        CompactSessionExports.compact(dir, ExportStorage.ESSENTIAL)
        write(exports.last(), byteArrayOf())
        val selection = SessionNmeaShareSelection.fromSessionDirectories(listOf(dir), dir.parent.resolve("cache"),
            setOf(SessionNmeaSource.RECEIVER_SOLUTION))
        assertContentEquals(data, Files.readAllBytes(SessionNmeaExporter.export(selection.plans.single())))
        Files.delete(dir.resolve(exports.last()))
        assertFalse(SessionExportRecovery.receiverNmea(dir, "um980", org.rtkcollector.receiver.unicore.Um980NmeaExportOptions()))
        assertTrue(Files.isRegularFile(dir.resolve(CompactSessionExports.PACK)))
        (exports + mirror).forEach { assertFalse(Files.exists(dir.resolve(it))) }
        assertEquals(5, CompactSessionExports.restore(dir))
    }
    @Test fun damagedPackDoesNotPublishPartialExports() {
        CompactSessionExports.compact(dir, ExportStorage.ESSENTIAL)
        val pack = dir.resolve(CompactSessionExports.PACK)
        val bytes = Files.readAllBytes(pack)
        Files.write(pack, bytes.copyOf(bytes.size / 2))
        assertFails { CompactSessionExports.restore(dir) }
        exports.forEach { assertFalse(Files.exists(dir.resolve(it))) }
        retained.forEach { checkBytes(it) }
        assertTrue(Files.exists(pack))
    }

    @Test fun interruptedPublicationKeepsVerifiedBackupAndCanResume() {
        CompactSessionExports.compact(dir, ExportStorage.ESSENTIAL)
        var installed = 0
        assertFails {
            CompactSessionExports.restore(dir) { tmp, target ->
                if (installed++ == 1) error("interrupted")
                CompactSessionExports.publish(tmp, target)
            }
        }
        assertTrue(Files.exists(dir.resolve(CompactSessionExports.PACK)))
        assertEquals(4, CompactSessionExports.restore(dir))
        (exports + retained + mirror).forEach { checkBytes(it) }
    }

    @Test fun destinationCorruptionKeepsPackAndCorrectionMarker() {
        CompactSessionExports.compact(dir, ExportStorage.ESSENTIAL)
        assertFails {
            CompactSessionExports.restore(dir) { tmp, target ->
                CompactSessionExports.publish(tmp, target)
                if (target.fileName.toString() == exports.first()) Files.write(target, byteArrayOf(1))
            }
        }
        assertTrue(Files.exists(dir.resolve(CompactSessionExports.PACK)))
        assertTrue(Files.exists(dir.resolve(CompactSessionExports.MIRROR_DIGEST)))
        retained.forEach { checkBytes(it) }
    }
}
