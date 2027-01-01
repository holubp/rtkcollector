package org.rtkcollector.app.share

import org.rtkcollector.app.diagnostics.OperatorDiagnostic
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
    @Suppress("UNUSED_PARAMETER") report: (OperatorDiagnostic) -> Boolean,
): List<SessionBrowserEntry> = selected.filter(SessionBrowserEntry::canShareNmea)
