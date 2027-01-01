package org.rtkcollector.app.share

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.assertSafeUiDiagnostic

class SettingsBackupSharePolicyTest {
    @Test
    fun `backup chooser failure reports once while successful launch and cancellation do not report`() {
        val events = mutableListOf<OperatorDiagnostic>()
        val report: (OperatorDiagnostic) -> Boolean = { events += it; false }
        val uri = "content://private-settings-provider/private-backup"
        val launched = mutableListOf<String>()
        runBlocking { performSettingsBackupShare({ uri }, { launched += it }, report) }
        assertEquals(listOf(uri), launched)
        assertThrows(CancellationException::class.java) {
            runBlocking {
                performSettingsBackupShare<String>({ throw CancellationException() }, { launched += it }, report)
            }
        }
        assertEquals(listOf(uri), launched)
        assertTrue(events.isEmpty())

        val exception = IllegalStateException("private-chooser-error $uri")
        val actual = assertThrows(IllegalStateException::class.java) {
            runBlocking { performSettingsBackupShare({ uri }, { throw exception }, report) }
        }
        assertTrue(actual === exception)
        assertEquals(1, events.size)
        assertSafeUiDiagnostic(
            events.single(), DiagnosticCode.SETTINGS_BACKUP_SHARE_FAILED, DiagnosticSeverity.ERROR,
            DiagnosticCause.FAILED, uri, exception.message.orEmpty(),
        )
    }

    @Test
    fun `backup cache preparation error is not attributed to the chooser`() {
        val events = mutableListOf<OperatorDiagnostic>()
        val path = "/data/private-cache-canary/settings.json"
        assertThrows(IOException::class.java) {
            runBlocking {
                performSettingsBackupShare<String>(
                    prepare = { throw IOException(path) },
                    launchChooser = { error("chooser ran without a prepared backup") },
                    report = { events += it; false },
                )
            }
        }
        assertEquals(1, events.size)
        assertSafeUiDiagnostic(
            events.single(), DiagnosticCode.SETTINGS_BACKUP_EXPORT_FAILED, DiagnosticSeverity.ERROR,
            DiagnosticCause.IO, path,
        )
    }

    @Test fun `a retained URI cannot reopen a share after process death or clock reversal`() {
        val name = settingsBackupFileName(1000, true)
        assertTrue(settingsShareReadable(name, 1000 + SETTINGS_SHARE_LIFETIME_MS - 1))
        assertFalse(settingsShareReadable(name, 1000 + SETTINGS_SHARE_LIFETIME_MS))
        assertFalse(settingsShareReadable(name, 999))
        assertFalse(settingsShareReadable("../$name", 1001))
    }

    @Test fun `process restart retires plaintext shares and old redacted exports only`() {
        val directory = java.nio.file.Files.createTempDirectory("backup-cache").toFile()
        try {
            val now = System.currentTimeMillis()
            val clear = directory.resolve(settingsBackupFileName(now, true)).apply { createNewFile() }
            val recent = directory.resolve(settingsBackupFileName(now, false)).apply { createNewFile() }
            val old = directory.resolve(settingsBackupFileName(10, false)).apply { createNewFile(); setLastModified(10) }
            val unrelated = directory.resolve("keep.json").apply { createNewFile() }
            cleanSettingsShares(directory, now, newProcess = true)
            assertFalse(clear.exists())
            assertFalse(old.exists())
            assertTrue(recent.exists() && unrelated.exists())
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun `plaintext backup filename is clearly marked`() {
        val name = settingsBackupFileName(epochMillis = 1234L, includesPlaintextPasswords = true)

        assertEquals("rtkcollector-settings-plaintext-passwords-1234.json", name)
    }

    @Test
    fun `redacted backup filename does not mention passwords`() {
        val name = settingsBackupFileName(epochMillis = 1234L, includesPlaintextPasswords = false)

        assertEquals("rtkcollector-settings-1234.json", name)
    }

    @Test
    fun `cleanup only targets settings backup json files`() {
        assertTrue(isSettingsBackupCacheFile("rtkcollector-settings-1234.json"))
        assertTrue(isSettingsBackupCacheFile("rtkcollector-settings-plaintext-passwords-1234.json"))
        assertFalse(isSettingsBackupCacheFile("session.zip"))
        assertFalse(isSettingsBackupCacheFile("../rtkcollector-settings-1234.json"))
        assertFalse(isSettingsBackupCacheFile("rtkcollector-settings/1234.json"))
        assertFalse(isSettingsBackupCacheFile("foo/rtkcollector-settings-1234.json"))
    }

    @Test
    fun `reject negative timestamp`() {
        assertThrows(IllegalArgumentException::class.java) {
            settingsBackupFileName(epochMillis = -1L, includesPlaintextPasswords = false)
        }
    }
}
