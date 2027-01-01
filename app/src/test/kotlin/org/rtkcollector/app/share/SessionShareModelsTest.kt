package org.rtkcollector.app.share

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.assertSafeUiDiagnostic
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
    fun `zip sharing stays disabled for active sessions even with a legacy partial flag`() {
        assertFalse(SessionShareState(isRecording = true, allowPartialSnapshot = false).zipEnabled)
        assertFalse(SessionShareState(isRecording = true, allowPartialSnapshot = true).zipEnabled)
        assertTrue(SessionShareState(isRecording = false, allowPartialSnapshot = false).zipEnabled)
        assertTrue(SessionShareState(isRecording = false, allowPartialSnapshot = true).zipEnabled)
    }
}
