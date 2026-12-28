package org.rtkcollector.app.ui.receiver

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.rtkcollector.app.receiver.Um980ListedFirmware

internal data class FirmwareConnection(val usbToken: String, val generation: Int)

internal data class FirmwareHomeEvidence(
    val connection: FirmwareConnection,
    val update: Um980ListedFirmware,
) {
    fun eligible(
        current: FirmwareConnection?,
        dismissed: FirmwareHomeEvidence?,
        suppressedVersions: Set<String>,
    ): Boolean = connection == current && this != dismissed && update.installed !in suppressedVersions
}

internal class FirmwareWarningPreferences(context: Context) {
    private val values = context.getSharedPreferences("firmware-advisories", Context.MODE_PRIVATE)

    fun suppressedVersions(): Set<String> = values.getStringSet("um980-versions", emptySet()).orEmpty().toSet()

    fun suppress(version: String) {
        values.edit().putStringSet("um980-versions", suppressedVersions() + version).apply()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FirmwareHomeAdvisory(
    update: Um980ListedFirmware,
    onDismiss: () -> Unit,
    onSuppressVersion: () -> Unit,
) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer, shape = MaterialTheme.shapes.small) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text("Newer UM980 firmware listed: ${update.newer} (installed: ${update.installed}). Verify compatibility before updating.",
                style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDismiss) { Text("Dismiss") }
                TextButton(onClick = onSuppressVersion) { Text("Don't warn for this version") }
            }
        }
    }
}
