package org.rtkcollector.app.ui

import org.rtkcollector.app.profile.PreferenceCommitException
import org.rtkcollector.app.profile.PreferenceRollbackStatus
import org.rtkcollector.app.profile.SecretStoreImportOutcome
import org.rtkcollector.app.profile.classifySecretStoreImportFailure
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.DiagnosticLevel
import org.rtkcollector.app.diagnostics.DiagnosticsStore
import org.rtkcollector.app.diagnostics.DiagnosticsZipExporter
import org.rtkcollector.app.diagnostics.RuntimeDiagnostics
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import java.util.zip.ZipFile

class SettingsImportOutcomeTest {
    @Test
    fun `settings import wrapper exports each degraded or failed outcome once without canaries`(@TempDir directory: Path) {
        val store = DiagnosticsStore(directory.resolve("files").toFile())
        val runtime = RuntimeDiagnostics(store, submit = { _, task -> task.run() }) { true }
        val report: (OperatorDiagnostic) -> Boolean = { runtime.report(it, DiagnosticLevel.VERBOSE) }
        val successful = SettingsImportOutcome(0, SecretStoreImportOutcome.STORED)
        assertEquals(Result.success(successful), captureSettingsImportOutcome(report) { successful })
        assertTrue(store.runtimeFiles().isEmpty())

        val degraded = SettingsImportOutcome(1, SecretStoreImportOutcome.FAILED)
        assertEquals(Result.success(degraded), captureSettingsImportOutcome(report) { degraded })
        val canary = "settings-path-canary credential-password-canary"
        val failed = captureSettingsImportOutcome(report) { throw IOException(canary) }
        assertTrue(failed.isFailure)
        assertEquals("Settings backup could not be imported. Check the original backup and try again.",
            failed.exceptionOrNull()?.message)
        assertTrue(runtime.flushForSnapshot())

        val archive = DiagnosticsZipExporter(directory.resolve("cache").toFile())
            .exportRuntimeLogs(store, store.status(true, false, DiagnosticLevel.VERBOSE))
        ZipFile(archive).use { zip ->
            val rows = zip.getInputStream(requireNotNull(zip.getEntry("runtime/runtime.jsonl")))
                .bufferedReader().useLines { lines -> lines.map(::JSONObject).toList() }
            assertEquals(
                listOf(
                    DiagnosticCode.SETTINGS_IMPORT_SAF_RESELECT.wireCode,
                    DiagnosticCode.SETTINGS_IMPORT_SECRET_DEGRADED.wireCode,
                    DiagnosticCode.SETTINGS_IMPORT_APPLY_FAILED.wireCode,
                ),
                rows.map { it.getString("type") },
            )
            assertEquals("IO", rows.last().getJSONObject("attributes").getString("causeCode"))
            assertFalse(rows.any { row ->
                canary.split(' ').any { token -> row.toString().contains(token) }
            })
        }
    }

    @Test
    fun `completed import emits only owned safe results and ignores logger rejection`() {
        val events = mutableListOf<OperatorDiagnostic>()
        val report: (OperatorDiagnostic) -> Boolean = { events += it; false }
        val successful = SettingsImportOutcome(0, SecretStoreImportOutcome.STORED)
        assertEquals(successful, captureSettingsImportOutcome(report) { successful }.getOrThrow())
        assertTrue(events.isEmpty())
        val degraded = SettingsImportOutcome(2, SecretStoreImportOutcome.FAILED)
        assertEquals(degraded, captureSettingsImportOutcome(report) { degraded }.getOrThrow())
        assertEquals(listOf(DiagnosticCode.SETTINGS_IMPORT_SAF_RESELECT, DiagnosticCode.SETTINGS_IMPORT_SECRET_DEGRADED),
            events.map(OperatorDiagnostic::code))
        assertTrue(events.all { it.severity == DiagnosticSeverity.WARNING })

        val privatePath = "private-path-and-credential"
        val failed = captureSettingsImportOutcome(report) { throw java.io.IOException(privatePath) }
        assertTrue(failed.isFailure)
        assertFalse(failed.exceptionOrNull().toString().contains(privatePath))
        assertEquals(DiagnosticCode.SETTINGS_IMPORT_APPLY_FAILED, events.last().code)
        assertEquals("IO", events.last().cause.name)
        assertTrue(events.none { it.toRecord().toJsonLine().contains(privatePath) })
    }

    @Test
    fun `every credential failure reports restored profiles and disabled bindings without secret values`() {
        SecretStoreImportOutcome.entries.filter { it != SecretStoreImportOutcome.STORED }.forEach { outcome ->
            assertTrue(outcome.userMessage.orEmpty().contains("Profiles restored"))
            assertTrue(outcome.userMessage.orEmpty().contains("bindings remain disabled"))
            assertFalse(outcome.userMessage.orEmpty().contains("secret-password"))
        }
    }

    @Test
    fun `successful secret import has no warning`() {
        assertNull(SecretStoreImportOutcome.STORED.userMessage)
    }

    @Test
    fun `primary failure with successful rollback is reported as restored`() {
        val outcome = classifySecretStoreImportFailure(
            PreferenceCommitException(
                "Unable to commit imported NTRIP secrets. Previous preference values were restored synchronously.",
                PreferenceRollbackStatus.RESTORED,
            ),
        )

        assertEquals(SecretStoreImportOutcome.PRIMARY_COMMIT_FAILED_ROLLBACK_SUCCEEDED, outcome)
        assertFalse(outcome.userMessage.orEmpty().contains("secret-password"))
        assertFalse(outcome.userMessage.orEmpty().contains("Unable to commit"))
    }

    @Test
    fun `primary and rollback failure is reported as uncertain state`() {
        val outcome = classifySecretStoreImportFailure(
            PreferenceCommitException(
                "Unable to commit imported NTRIP secrets. Rollback also failed; persisted preference state may be inconsistent.",
                PreferenceRollbackStatus.FAILED,
            ),
        )

        assertEquals(SecretStoreImportOutcome.PRIMARY_AND_ROLLBACK_FAILED, outcome)
        assertEquals(
            "Profiles restored, but NTRIP password state is uncertain because password rollback failed. Imported credential bindings remain disabled. Check and enter the passwords again.",
            outcome.userMessage,
        )
    }

    @Test
    fun `unexpected failure gets generic sanitized message`() {
        val outcome = classifySecretStoreImportFailure(
            IllegalStateException("ciphertext=secret-password"),
        )

        assertEquals(SecretStoreImportOutcome.FAILED, outcome)
        assertEquals(
            "Profiles restored, but NTRIP passwords could not be stored securely. Imported credential bindings remain disabled. Enter the passwords again.",
            outcome.userMessage,
        )
    }
}
