package org.rtkcollector.app.ui.dashboard

import org.rtkcollector.app.alarms.AlarmRow

fun alarmWarningRows(generation: Long, rows: List<AlarmRow>, terminalPending: Boolean): List<DashboardWarning> =
    rows.map { row ->
        DashboardWarning(
            key = WarningKey(generation, "alarm:${row.token}", 0),
            title = row.category.title,
            detail = listOfNotNull(row.detail.takeUnless { it == row.category.title },
                "Acknowledged".takeIf { row.acknowledged }, "Waiting".takeIf { row.waiting }).joinToString(" · ").ifBlank { null },
            ackToken = row.token,
            pinned = row.terminal,
            actions = buildList {
                if (!row.acknowledged) add(WarningAction.Ack)
                if (row.terminal && terminalPending) add(WarningAction.Stop)
                add(WarningAction.Hide)
            },
        )
    }
