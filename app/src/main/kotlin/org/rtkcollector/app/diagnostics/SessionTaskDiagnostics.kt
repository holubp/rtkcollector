package org.rtkcollector.app.diagnostics

internal fun recordSessionTaskFailure(
    diagnostics: RuntimeDiagnostics,
    code: DiagnosticCode,
    error: Throwable,
) = reportOperatorDecision(
    { event -> diagnostics.report(event, DiagnosticLevel.VERBOSE) },
    code,
    DiagnosticSeverity.ERROR,
    operatorFailureCause(error),
)
