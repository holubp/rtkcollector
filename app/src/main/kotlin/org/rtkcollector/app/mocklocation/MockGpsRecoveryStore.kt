package org.rtkcollector.app.mocklocation

import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

interface MockGpsMarker {
    fun isPending(): Boolean
    fun markPending()
    fun clearPending()
}

/** An empty, atomically created flag in the application's private no-backup directory. */
class MockGpsRecoveryStore(private val noBackupFilesDir: () -> File) : MockGpsMarker {
    private fun flag() = noBackupFilesDir().toPath().resolve("mock-gps-registration.pending")

    override fun isPending(): Boolean = try {
        Files.readAttributes(flag(), BasicFileAttributes::class.java)
        true
    } catch (_: NoSuchFileException) {
        false
    }

    override fun markPending() {
        Files.createFile(flag())
    }

    override fun clearPending() {
        Files.deleteIfExists(flag())
    }
}
