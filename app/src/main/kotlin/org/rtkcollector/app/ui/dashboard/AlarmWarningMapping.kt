package org.rtkcollector.app.ui.dashboard

import org.rtkcollector.app.alarms.AlarmRow
import org.rtkcollector.app.alarms.TransferIncident
import org.rtkcollector.app.recording.NO_POSITIONS_SAVING_MESSAGE

private fun savingWarningKey(generation: Long) = WarningKey(generation, "solution-saving", 0)

private fun TransferIncident.warningKey() = WarningKey(generation, "transfer:${direction.name}", physicalAttempt)

fun alarmWarningRows(generation: Long, rows: List<AlarmRow>, terminalPending: Boolean): List<DashboardWarning> =
    rows.map { row ->
        val incident = row.exactTransferIncident(generation)
        DashboardWarning(
            key = if (row.solutionSaving) savingWarningKey(generation)
                else incident?.warningKey() ?: WarningKey(generation, "alarm:${row.token}", 0),
            title = if (row.solutionSaving) NO_POSITIONS_SAVING_MESSAGE else row.category.title,
            detail = listOfNotNull(row.receiverFault?.safeDetail ?: row.detail.takeUnless { it == row.category.title },
                "Acknowledged".takeIf { row.acknowledged }, "Waiting".takeIf { row.waiting }).joinToString(" · ").ifBlank { null },
            ackToken = row.token,
            pinned = row.terminal || row.solutionSaving,
            failureIncident = incident,
            icon = if (row.acknowledged) WarningIcon.ACKNOWLEDGED else if (row.solutionSaving) WarningIcon.RECORDING else warningIcon(row.category),
            actions = buildList {
                if (!row.acknowledged) add(WarningAction.Ack)
                if (row.terminal && terminalPending) add(WarningAction.Stop)
                add(WarningAction.Hide)
            },
        )
    }

internal fun mergeTransferErrorWarning(
    warnings: List<DashboardWarning>,
    error: DashboardErrorSnapshot,
    errorVisible: Boolean,
    failureIncident: TransferIncident?,
    retiredTransferIncidents: List<TransferIncident> = emptyList(),
): List<DashboardWarning> {
    val reason = error.message?.takeUnless { it.isBlank() } ?: return warnings
    val incident = failureIncident?.takeIf { error.category == "NTRIP" && error.severity == "DEGRADED" }
    val match = incident?.let { proof -> warnings.indexOfFirst { it.failureIncident == proof && it.ackToken != null } } ?: -1
    return when {
        match >= 0 -> warnings.mapIndexed { index, warning ->
            if (index != match) warning else warning.copy(
                detail = listOfNotNull(warning.detail, reason).joinToString(" · "),
                detailsExpanded = true,
                actions = (warning.actions + WarningAction.Copy).distinct(),
            )
        }
        incident != null && incident in retiredTransferIncidents -> warnings
        errorVisible -> listOf(DashboardWarning(incident?.warningKey() ?: WarningKey(0, "error", 1),
            error.category, reason, pinned = error.severity.equals("FATAL", ignoreCase = true),
            actions = listOf(WarningAction.Copy, WarningAction.Hide), icon = warningIconForError(error.category, incident?.direction))) + warnings
        else -> warnings
    }
}

internal fun mergeSolutionSavingWarning(
    alarms: List<DashboardWarning>,
    generation: Long,
    failed: Boolean,
    failedFiles: List<String>,
): List<DashboardWarning> {
    val fileDetail = failedFiles.takeIf { it.isNotEmpty() }?.joinToString(prefix = "Not saving: ")
    if (!failed) return if (fileDetail == null) alarms else alarms + DashboardWarning(
        WarningKey(0, "saving", 1), fileDetail, pinned = true, actions = listOf(WarningAction.Hide), icon = WarningIcon.RECORDING)
    val key = savingWarningKey(generation)
    if (generation >= 0 && alarms.any { it.key == key }) {
        return alarms.map { row ->
            if (row.key != key) row else row.copy(
                detail = listOfNotNull(row.detail, fileDetail).joinToString(" · ").ifBlank { null },
                detailsExpanded = row.detail != null || fileDetail != null,
            )
        }
    }
    return alarms + DashboardWarning(key, NO_POSITIONS_SAVING_MESSAGE, fileDetail,
        pinned = true, actions = listOf(WarningAction.Hide), icon = WarningIcon.RECORDING)
}
