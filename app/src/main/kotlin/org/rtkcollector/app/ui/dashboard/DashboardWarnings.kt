package org.rtkcollector.app.ui.dashboard

data class WarningKey(
    val owner: Long,
    val source: String,
    val occurrence: Long,
)

sealed interface WarningAction {
    data object Ack : WarningAction
    data object Hide : WarningAction
    data object Copy : WarningAction
    data object FixIt : WarningAction
    data class Firmware(val actionId: String) : WarningAction
    data object Stop : WarningAction
}

data class DashboardWarning(
    val key: WarningKey,
    val title: String,
    val detail: String? = null,
    val ackToken: String? = null,
    val pinned: Boolean = false,
    val actions: List<WarningAction> = emptyList(),
    val detailsExpanded: Boolean = detail != null,
)

class DashboardWarnings {
    val visible: List<DashboardWarning>
        get() = emptyList()
    val activeCount: Int
        get() = 0
    val hiddenCount: Int
        get() = 0

    fun update(current: List<DashboardWarning>) = Unit

    fun hide(key: WarningKey) = Unit

    fun restoreHidden() = Unit

    fun setDetailsExpanded(key: WarningKey, expanded: Boolean) = Unit
}

fun warningCapPx(
    usableHeight: Int,
    availableHeight: Int,
    rowHeight: Int,
    percent: Int,
): Int = 0
