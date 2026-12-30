package org.rtkcollector.app.ui.alarms

import android.content.Intent
import org.rtkcollector.app.alarms.AlarmRow
import org.rtkcollector.app.alarms.TransferIncident
import org.rtkcollector.app.alarms.readAlarmSnapshot

/** One broadcast snapshot, independent of high-rate recording/dashboard state. */
data class AlarmUiState(
    val generation: Long = -1,
    val message: String? = null,
    val terminalPending: Boolean = false,
    val tokens: List<String> = emptyList(),
    val delivery: String? = null,
    val presentationRevision: Long = 0,
    val rows: List<AlarmRow> = emptyList(),
    val audibleEnabled: Boolean = false,
    val retiredTransferIncidents: List<TransferIncident> = emptyList(),
) {
    val hasContent: Boolean get() = message != null || terminalPending || delivery != null || tokens.isNotEmpty()
    val hasActions: Boolean get() = tokens.isNotEmpty() || terminalPending
    fun accept(next: AlarmUiState): AlarmUiState =
        if (next.generation > generation ||
            next.generation == generation && next.presentationRevision >= presentationRevision) next else this
    companion object {
        fun fromIntent(intent: Intent): AlarmUiState = intent.readAlarmSnapshot().let {
            AlarmUiState(it.generation, it.message, it.terminalPending, it.tokens, it.delivery,
                it.presentationRevision, it.rows, it.audibleEnabled, it.retiredTransferIncidents)
        }
    }
}
