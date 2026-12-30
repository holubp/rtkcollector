package org.rtkcollector.app.ui.dashboard

import org.rtkcollector.app.alarms.AlarmRow
import org.rtkcollector.app.recording.NO_POSITIONS_SAVING_MESSAGE

private fun savingWarningKey(generation: Long) = WarningKey(generation, "solution-saving", 0)

fun alarmWarningRows(generation: Long, rows: List<AlarmRow>, terminalPending: Boolean): List<DashboardWarning> =
    rows.map { row ->
        DashboardWarning(
            key = if (row.solutionSaving) savingWarningKey(generation) else WarningKey(generation, "alarm:${row.token}", 0),
            title = if (row.solutionSaving) NO_POSITIONS_SAVING_MESSAGE else row.category.title,
            detail = listOfNotNull(row.detail.takeUnless { it == row.category.title },
                "Acknowledged".takeIf { row.acknowledged }, "Waiting".takeIf { row.waiting }).joinToString(" · ").ifBlank { null },
            ackToken = row.token,
            pinned = row.terminal || row.solutionSaving,
            actions = buildList {
                if (!row.acknowledged) add(WarningAction.Ack)
                if (row.terminal && terminalPending) add(WarningAction.Stop)
                add(WarningAction.Hide)
            },
        )
    }

internal fun mergeSolutionSavingWarning(
    alarms: List<DashboardWarning>,
    generation: Long,
    failed: Boolean,
    failedFiles: List<String>,
): List<DashboardWarning> {
    val fileDetail = failedFiles.takeIf { it.isNotEmpty() }?.joinToString(prefix = "Not saving: ")
    if (!failed) return if (fileDetail == null) alarms else alarms + DashboardWarning(
        WarningKey(0, "saving", 1), fileDetail, pinned = true, actions = listOf(WarningAction.Hide))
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
        pinned = true, actions = listOf(WarningAction.Hide))
}
