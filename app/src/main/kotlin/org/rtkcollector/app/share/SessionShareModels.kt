package org.rtkcollector.app.share

import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.reportOperatorDecision
import org.rtkcollector.app.sessions.SessionBrowserEntry

data class SessionShareState(
    val isRecording: Boolean,
    val allowPartialSnapshot: Boolean,
) {
    val zipEnabled: Boolean
        get() = !isRecording
}

internal fun selectNmeaShareEntries(
    selected: List<SessionBrowserEntry>,
    report: (OperatorDiagnostic) -> Boolean,
): List<SessionBrowserEntry> = selected.filter(SessionBrowserEntry::canShareNmea).also { eligible ->
    if (eligible.isEmpty()) reportOperatorDecision(report, DiagnosticCode.SESSION_SELECTION_REQUIRED,
        DiagnosticSeverity.WARNING, DiagnosticCause.ABSENT)
}
