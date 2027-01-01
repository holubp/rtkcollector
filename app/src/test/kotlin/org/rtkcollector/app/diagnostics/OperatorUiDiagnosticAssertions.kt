package org.rtkcollector.app.diagnostics

import kotlin.test.assertEquals
import kotlin.test.assertFalse

internal fun assertSafeUiDiagnostic(
    event: OperatorDiagnostic,
    code: DiagnosticCode,
    severity: DiagnosticSeverity,
    cause: DiagnosticCause,
    vararg privateValues: String,
) {
    val record = event.toRecord()
    assertEquals(code, event.code)
    assertEquals(severity, event.severity)
    assertEquals(cause, event.cause)
    assertEquals(code.wireCode, record.code)
    assertEquals(code.wireCode, record.message)
    assertEquals(severity.name, record.severity)
    assertEquals(
        mapOf("ownerId" to event.owner.toString(), "incidentId" to event.incident.toString(), "causeCode" to cause.name),
        record.attributes,
    )
    privateValues.forEach { assertFalse(record.toString().contains(it), "Operator record exposed private input") }
}
