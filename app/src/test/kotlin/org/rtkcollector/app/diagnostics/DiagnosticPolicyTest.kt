package org.rtkcollector.app.diagnostics

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.app.ui.diagnostics.DiagnosticsScreenErrors

class DiagnosticPolicyTest {
    @Test fun `defaults and migration preserve operator opt in`() {
        assertEquals(DiagnosticLevel.MINIMAL, DiagnosticLevel.fromStored(null, false))
        assertEquals(DiagnosticLevel.VERBOSE, DiagnosticLevel.fromStored(null, true))
        assertEquals(DiagnosticLevel.DEBUG, DiagnosticLevel.fromStored("DEBUG", false))
        assertEquals(DiagnosticLevel.MINIMAL, DiagnosticLevel.fromStored("bad", false))
        assertEquals(10_000_000L, DiagnosticsRetention().maxOptionalBytes)
        assertEquals(7, DiagnosticsRetention().maxOptionalAgeDays)
        assertEquals(listOf(5, 10, 25, 50), DiagnosticsRetention.SIZE_CHOICES_MB)
    }

    @Test fun onlyDebugHasAdvisory() {
        assertTrue(DiagnosticLevel.DEBUG.includes(DiagnosticLevel.VERBOSE))
        assertFalse(DiagnosticLevel.MINIMAL.includes(DiagnosticLevel.VERBOSE))
        assertNull(DiagnosticLevel.MINIMAL.advisory)
        assertNull(DiagnosticLevel.VERBOSE.advisory)
        assertEquals("Debug logging enabled", DiagnosticLevel.DEBUG.advisory)
    }

    @Test fun statusReadsNeverOverwriteAnActionErrorOrLeaveAStaleWarning() {
        var failures = 0
        val noteFailure = { failures++; Unit }
        val initial = DiagnosticsScreenErrors(action = "Could not export logs.")
        val failed = initial.afterStatusRead(available = false, noteFailure)
        assertEquals(initial.action, failed.message)
        val stillFailed = failed.afterStatusRead(available = false, noteFailure)
        assertEquals(1, failures)
        assertEquals("Could not read diagnostics status.", stillFailed.copy(action = null).message)
        val recovered = stillFailed.afterStatusRead(available = true, noteFailure)
        assertEquals(initial.action, recovered.message)
        assertNull(recovered.copy(action = null).message)
        recovered.afterStatusRead(available = false, noteFailure)
        assertEquals(2, failures)
    }
}
