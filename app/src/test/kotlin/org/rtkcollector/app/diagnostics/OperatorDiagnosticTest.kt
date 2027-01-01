package org.rtkcollector.app.diagnostics

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class OperatorDiagnosticTest {
    @Test fun serializesOnlyClosedFieldsAndNumericScope() {
        val event = OperatorDiagnostic(DiagnosticCode.SETTINGS_BACKUP_EXPORT_FAILED, 7L, 3L,
            DiagnosticSeverity.ERROR, DiagnosticCause.IO, 100L, 25L)
        val json = JSONObject(event.toRecord().toJsonLine())
        assertEquals("settings-backup-export-failed", json.getString("type"))
        assertEquals("settings-backup-export-failed", json.getString("message"))
        assertEquals("APP", json.getString("category"))
        assertEquals("ERROR", json.getString("severity"))
        assertEquals(100L, json.getLong("timestampMillis"))
        assertEquals(25L, json.getLong("elapsedRealtimeMillis"))
        val fields = json.getJSONObject("attributes")
        assertEquals(setOf("ownerId", "incidentId", "causeCode"), fields.keys().asSequence().toSet())
        assertEquals("7", fields.getString("ownerId"))
        assertEquals("3", fields.getString("incidentId"))
        assertEquals("IO", fields.getString("causeCode"))
    }

    @Test fun stableCodesDoNotCollide() {
        assertEquals(DiagnosticCode.entries.size, DiagnosticCode.entries.map { it.wireCode }.toSet().size)
    }

    @Test fun coordinateMutationFailuresHaveDistinctRedactedRecords() {
        val recorded = mutableListOf<OperatorDiagnostic>()
        val canary = "private coordinate 50.123456, 14.234567; content://private"
        val failure = java.io.IOException(canary)
        val codes = listOf(DiagnosticCode.BASE_COORDINATE_SAVE_FAILED, DiagnosticCode.BASE_COORDINATE_COPY_FAILED,
            DiagnosticCode.BASE_COORDINATE_DELETE_FAILED, DiagnosticCode.BASE_COORDINATE_IMPORT_FAILED,
            DiagnosticCode.BASE_COORDINATE_EXPORT_FAILED, DiagnosticCode.BASE_COORDINATE_SHARE_FAILED,
            DiagnosticCode.SETUP_SELECTION_SAVE_FAILED)
        codes.forEach { reportOperatorDecision(recorded::add, it, DiagnosticSeverity.ERROR, operatorFailureCause(failure)) }
        assertEquals(codes, recorded.map { it.code })
        assertEquals(codes.size, recorded.map { it.owner }.toSet().size)
        assertEquals(setOf(DiagnosticCause.IO), recorded.map { it.cause }.toSet())
        assertFalse(recorded.any { canary in it.toRecord().toJsonLine() })
    }
}
