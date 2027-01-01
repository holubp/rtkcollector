package org.rtkcollector.app.share

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.assertSafeUiDiagnostic
import org.rtkcollector.app.recording.SessionNmeaSource
import org.rtkcollector.app.sessions.SessionBrowserEntry
import org.rtkcollector.app.sessions.SessionEntryKind

class SessionShareModelsTest {
    @Test
    fun `NMEA share preflight reports no eligible selection before any task or chooser`() {
        val active = SessionBrowserEntry(
            id = "private-session-id", title = "Private session", subtitle = "",
            location = "content://private-session-provider/tree/local",
            kind = SessionEntryKind.CURRENT_ACTIVE, modifiedEpochMillis = 0,
        )
        val events = mutableListOf<OperatorDiagnostic>()
        val report: (OperatorDiagnostic) -> Boolean = { events += it; false }

        val recording = active.copy(kind = SessionEntryKind.RECORDING)
        assertEquals(listOf(recording), selectNmeaShareEntries(listOf(recording), report))
        assertTrue(events.isEmpty())
        assertTrue(selectNmeaShareEntries(listOf(active), report).isEmpty())
        assertEquals(1, events.size)
        assertSafeUiDiagnostic(
            events.single(), DiagnosticCode.SESSION_SELECTION_REQUIRED, DiagnosticSeverity.WARNING,
            DiagnosticCause.ABSENT, active.id, active.title, active.location,
        )
    }

    @Test
    fun `NMEA discovery distinguishes denied access from absent files and retains readable entries`() {
        val denied = SessionBrowserEntry(
            id = "denied", title = "Denied session", subtitle = "",
            location = "content://private-session-provider/tree/denied",
            kind = SessionEntryKind.RECORDING, modifiedEpochMillis = 0,
        )
        val readable = denied.copy(id = "readable", location = "/local/readable")
        val events = mutableListOf<OperatorDiagnostic>()
        val report: (OperatorDiagnostic) -> Boolean = { events += it; true }
        val source = SessionNmeaSource.RECEIVER_SOLUTION
        val partial = discoverNmeaShareSources(listOf(denied, readable), report) {
            if (it == denied) throw SecurityException(it.location)
            listOf(source)
        }
        assertEquals(NmeaShareDiscovery(listOf(readable), listOf(source), true), partial)
        assertSafeUiDiagnostic(events.single(), DiagnosticCode.SESSION_NMEA_SHARE_FAILED,
            DiagnosticSeverity.WARNING, DiagnosticCause.PERMISSION, denied.location)

        events.clear()
        val inaccessible = discoverNmeaShareSources(listOf(denied), report) { throw SecurityException(it.location) }
        assertEquals(NmeaShareDiscovery(emptyList(), emptyList(), true), inaccessible)
        assertSafeUiDiagnostic(events.single(), DiagnosticCode.SESSION_NMEA_SHARE_FAILED,
            DiagnosticSeverity.ERROR, DiagnosticCause.PERMISSION, denied.location)

        events.clear()
        assertEquals(NmeaShareDiscovery(listOf(readable), emptyList(), false),
            discoverNmeaShareSources(listOf(readable), report) { emptyList() })
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            discoverNmeaShareSources(listOf(readable), report) { throw java.util.concurrent.CancellationException() }
        }
        assertTrue(events.isEmpty())
    }

    @Test
    fun `zip sharing stays disabled for active sessions even with a legacy partial flag`() {
        assertFalse(SessionShareState(isRecording = true, allowPartialSnapshot = false).zipEnabled)
        assertFalse(SessionShareState(isRecording = true, allowPartialSnapshot = true).zipEnabled)
        assertTrue(SessionShareState(isRecording = false, allowPartialSnapshot = false).zipEnabled)
        assertTrue(SessionShareState(isRecording = false, allowPartialSnapshot = true).zipEnabled)
    }
}
