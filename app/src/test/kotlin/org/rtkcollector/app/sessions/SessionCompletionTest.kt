package org.rtkcollector.app.sessions

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.rtkcollector.app.recording.SessionExportRecovery
import org.rtkcollector.app.recording.SessionZipExporter
import org.rtkcollector.app.recording.SessionZipPlan
import org.rtkcollector.receiver.unicore.Um980NmeaExportOptions

class SessionCompletionTest {
    @Test fun `solution-only ZIP keeps original solutions and recording policy`(@TempDir root: Path) {
        val directory = Files.createDirectory(root.resolve("session-solutions"))
        Files.write(
            directory.resolve("session.json"),
            """{"observationStorage":"SOLUTION_ONLY","stoppedAt":"now","stopOutcome":"FINALIZED"}""".toByteArray(),
        )
        val nmea = "original receiver position\r\n"
        Files.write(directory.resolve("receiver-solution.nmea"), nmea.toByteArray())
        Files.write(directory.resolve("rtklib-solution.pos"), "original phone position\n".toByteArray())
        val zip = SessionZipExporter.export(SessionZipPlan.fromSessionDirectory(directory, root.resolve("session.zip")))
        ZipFile(zip.toFile()).use { archive ->
            assertNull(archive.getEntry("receiver-rx.raw"))
            assertNull(archive.getEntry("correction-input.raw"))
            assertEquals(nmea, archive.getInputStream(archive.getEntry("receiver-solution.nmea")).bufferedReader().use { it.readText() })
            assertEquals("SOLUTION_ONLY", archive.getInputStream(archive.getEntry("session.json")).bufferedReader()
                .use { JSONObject(it.readText()).getString("observationStorage") })
        }
        // An unrelated raw file copied in afterward cannot authorize replacing the original export.
        Files.write(directory.resolve("receiver-rx.raw"), byteArrayOf(21, 22, 23))
        val failure = assertThrows(IllegalArgumentException::class.java) {
            SessionExportRecovery.receiverNmea(directory, "ublox-m8t", Um980NmeaExportOptions())
        }
        assertEquals(NO_RAW_REPLAY_LABEL, failure.message)
        assertEquals(nmea, String(Files.readAllBytes(directory.resolve("receiver-solution.nmea"))))
        assertFalse(Files.exists(directory.resolve("receiver-solution.original.nmea")))
    }

    @Test fun `solution-only is distinguishable from damage and can still be shared`() {
        val completed = JSONObject("""{"observationStorage":"SOLUTION_ONLY","stoppedAt":"now","stopOutcome":"FINALIZED"}""")
        val assessment = assessSessionCompletion(completed, active = false)
        val entry = SessionBrowserEntry("test", "Session", "", "test", SessionEntryKind.RECORDING, 0,
            completionAssessment = assessment)
        assertEquals("FINALIZED", assessment.state)
        assertEquals(NO_RAW_REPLAY_LABEL, entry.rawReplayBlockReason)
        assertFalse(entry.canRegenerateRtklib)
        assertFalse(entry.canReexportNmea)
        assertTrue(entry.canShareZip)
        assertTrue(entry.canShareNmea)
        assertEquals("INCOMPLETE", assessSessionCompletion(JSONObject("""{"observationStorage":"SOLUTION_ONLY"}"""), false).state)
        assertNull(declaredRawReplayBlock(JSONObject()))
        assertNotNull(declaredRawReplayBlock(JSONObject("""{"observationStorage":"future-policy"}""")))
    }

    @Test fun `active sessions are not interrupted and missing evidence is unknown`() {
        assertEquals("Recording", sessionCompletionLabel(JSONObject(), true))
        assertEquals("Incomplete; cause unknown", sessionCompletionLabel(JSONObject(), false))
        assertEquals("Stopped (legacy evidence)", sessionCompletionLabel(JSONObject("""{"stoppedAt":"now"}"""), false))
        assertEquals("Stopped: USER", sessionCompletionLabel(JSONObject("""{"stoppedAt":"now","stopReason":"USER","stopOutcome":"FINALIZED"}"""), false))
        assertEquals("Incomplete; cause unknown", sessionCompletionLabel(JSONObject("""{"stoppedAt":"now","stopOutcome":"EVIDENCE_INCOMPLETE"}"""), false))
    }
}
