package org.rtkcollector.app.share

import java.util.concurrent.CancellationException
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.operatorFailureCause
import org.rtkcollector.app.diagnostics.reportOperatorDecision
import org.rtkcollector.app.recording.SessionNmeaSource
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

internal data class NmeaShareDiscovery(
    val entries: List<SessionBrowserEntry>,
    val sources: List<SessionNmeaSource>,
    val hasUnreadableEntries: Boolean,
)

internal fun discoverNmeaShareSources(
    entries: List<SessionBrowserEntry>,
    report: (OperatorDiagnostic) -> Boolean,
    readSources: (SessionBrowserEntry) -> List<SessionNmeaSource>,
): NmeaShareDiscovery {
    val readable = mutableListOf<SessionBrowserEntry>()
    val sources = linkedSetOf<SessionNmeaSource>()
    var firstFailure: DiagnosticCause? = null
    for (entry in entries) {
        try {
            val available = readSources(entry)
            readable.add(entry)
            sources.addAll(available)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (firstFailure == null) firstFailure = operatorFailureCause(failure)
        }
    }
    firstFailure?.let {
        reportOperatorDecision(report, DiagnosticCode.SESSION_NMEA_SHARE_FAILED,
            if (sources.isEmpty()) DiagnosticSeverity.ERROR else DiagnosticSeverity.WARNING, it)
    }
    return NmeaShareDiscovery(readable, sources.toList(), firstFailure != null)
}
