package org.rtkcollector.app.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class SessionTaskDiagnosticsTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `debug session task failure records typed evidence once without native output or file paths`() {
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 4096, maxPerformanceBytes = 4096)
        recordSessionTaskFailure(
            diagnostics = diagnostics(store, DiagnosticLevel.DEBUG),
            code = DiagnosticCode.POSTPROCESS_RTKLIB_FAILED,
            error = java.io.IOException("postpos failed in /private/session-name\nnative detail"),
        )

        val text = tempDir.resolve("diagnostics/runtime/runtime.jsonl").toFile().readText()
        assertTrue(text.contains("\"category\":\"RTKLIB\""))
        assertTrue(text.contains("\"type\":\"postprocess-rtklib-failed\""))
        assertTrue(text.contains("\"causeCode\":\"IO\""))
        assertFalse(text.contains("native detail"))
        assertFalse(text.contains("/private/session-name"))
        assertEquals(1, text.lineSequence().count { it.isNotBlank() })
    }

    @Test
    fun `disabled session task diagnostics write nothing`() {
        val store = DiagnosticsStore(tempDir.toFile(), maxRuntimeBytes = 4096, maxPerformanceBytes = 4096)

        recordSessionTaskFailure(
            diagnostics = diagnostics(store, DiagnosticLevel.MINIMAL),
            code = DiagnosticCode.POSTPROCESS_RTKLIB_FAILED,
            error = IllegalStateException("RTKLIB postpos failed"),
        )

        assertEquals(0L, store.status(runtimeEnabled = false, performanceEnabled = false).runtimeBytes)
        assertEquals(0L, store.status(false, false).essentialBytes)
    }

    @Test
    fun `diagnostic storage failure cannot escape task failure handling`() {
        val blocked = tempDir.resolve("not-a-directory").toFile().apply { writeText("blocked") }
        val store = DiagnosticsStore(blocked)
        recordSessionTaskFailure(diagnostics(store, DiagnosticLevel.VERBOSE), DiagnosticCode.SESSION_ZIP_FAILED,
            IllegalStateException("original failure"))
        assertTrue(store.status(false, false).writeFailures > 0)
    }

    private fun diagnostics(store: DiagnosticsStore, level: DiagnosticLevel) =
        RuntimeDiagnostics(store, level = { level }, submit = { _, task -> task.run() }) { true }
}
