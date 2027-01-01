package org.rtkcollector.app.share

import java.io.File
import org.rtkcollector.app.diagnostics.OperatorDiagnostic

internal const val SETTINGS_SHARE_LIFETIME_MS = 5L * 60L * 1000L

internal suspend fun <T> performSettingsBackupShare(
    prepare: suspend () -> T,
    launchChooser: (T) -> Unit,
    @Suppress("UNUSED_PARAMETER") report: (OperatorDiagnostic) -> Boolean,
) {
    launchChooser(prepare())
}

internal fun settingsShareReadable(name: String, now: Long): Boolean {
    if (!isSettingsBackupCacheFile(name)) return false
    val created = name.removeSuffix(".json").substringAfterLast('-').toLongOrNull() ?: return false
    return now >= created && now - created < SETTINGS_SHARE_LIFETIME_MS
}

/** A recipient can wake the provider without starting the Activity or its cleanup timer. */
class RtkShareProvider : androidx.core.content.FileProvider() {
    override fun openFile(uri: android.net.Uri, mode: String): android.os.ParcelFileDescriptor {
        val parts = uri.pathSegments
        if (parts.firstOrNull() == "settings_backups" &&
            (mode != "r" || parts.size != 2 || !settingsShareReadable(parts[1], System.currentTimeMillis()))) {
            throw java.io.FileNotFoundException("Settings share expired or unavailable.")
        }
        return super.openFile(uri, mode) ?: throw java.io.FileNotFoundException("Shared file unavailable.")
    }
}

internal fun cleanSettingsShares(directory: File, now: Long, newProcess: Boolean = false) {
    directory.listFiles()?.forEach { file ->
        if (file.isFile && isSettingsBackupCacheFile(file.name) &&
            ((newProcess && "-plaintext-passwords-" in file.name) ||
                !settingsShareReadable(file.name, now))) {
            file.delete()
        }
    }
}

private val SETTINGS_BACKUP_FILE_NAME = Regex("""^rtkcollector-settings(?:-plaintext-passwords)?-\d+\.json$""")

fun settingsBackupFileName(
    epochMillis: Long,
    includesPlaintextPasswords: Boolean,
): String {
    require(epochMillis >= 0) { "Settings backup timestamp must not be negative." }
    val suffix = if (includesPlaintextPasswords) "-plaintext-passwords" else ""
    return "rtkcollector-settings$suffix-$epochMillis.json"
}

fun isSettingsBackupCacheFile(name: String): Boolean {
    if (name.contains('/') || name.contains('\\')) return false
    return SETTINGS_BACKUP_FILE_NAME.matches(name)
}
