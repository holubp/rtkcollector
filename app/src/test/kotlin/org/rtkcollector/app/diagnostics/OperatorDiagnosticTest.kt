package org.rtkcollector.app.diagnostics

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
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
}
