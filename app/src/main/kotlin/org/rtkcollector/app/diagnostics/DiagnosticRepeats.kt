package org.rtkcollector.app.diagnostics

internal data class DiagnosticBatch(
    val first: OperatorDiagnostic,
    val additional: Long,
    val firstRepeatMs: Long?,
    val lastRepeatMs: Long?,
)

// Task 06 RED API only; no aggregation or worker wiring yet.
@Suppress("UNUSED_PARAMETER")
internal class DiagnosticRepeats {
    fun offer(event: OperatorDiagnostic): Boolean = false

    fun drain(nowMs: Long, force: Boolean): List<DiagnosticBatch> = emptyList()
}
