package org.rtkcollector.app.ui.dashboard

import org.rtkcollector.app.alarms.TransferIncident

import java.util.Collections
import java.util.LinkedHashMap
import java.util.LinkedHashSet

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
    val failureIncident: TransferIncident? = null,
    val icon: WarningIcon = WarningIcon.GENERIC,
)

data class WarningBulk(val expanded: List<WarningKey>, val minimized: List<WarningKey>)

internal class HomeAdvisoryWarnings {
    private val activeKeys = mutableMapOf<String, WarningKey>()
    private var nextOccurrence = 0L

    fun audibility(advisory: org.rtkcollector.app.ui.alarms.AlarmAudibilityAdvisory?): DashboardWarning? {
        val muted = key("alarm-audibility:muted", advisory?.muted == true)
        val dnd = key("alarm-audibility:dnd", advisory?.muted == false)
        val warning = advisory ?: return null
        return DashboardWarning(checkNotNull(muted ?: dnd),
            warning.message, actions = listOf(WarningAction.Hide),
            icon = if (warning.muted) WarningIcon.MUTED else WarningIcon.DND)
    }

    private fun key(source: String, active: Boolean): WarningKey? {
        if (!active) {
            activeKeys.remove(source)
            return null
        }
        return activeKeys.getOrPut(source) { WarningKey(0, source, ++nextOccurrence) }
    }

    fun rows(usb: String?, solutionOnly: Boolean, battery: String?, logging: String?): List<DashboardWarning> = buildList {
        key("usb", usb != null)?.let {
            add(DashboardWarning(it, checkNotNull(usb), actions = listOf(WarningAction.Hide), icon = WarningIcon.USB))
        }
        key("solution-only", solutionOnly)?.let {
            add(DashboardWarning(it, org.rtkcollector.app.sessions.NO_RAW_REPLAY_LABEL, pinned = true,
                actions = listOf(WarningAction.Hide), icon = WarningIcon.STORAGE))
        }
        key("battery", !battery.isNullOrBlank())?.let {
            add(DashboardWarning(it, checkNotNull(battery),
                actions = listOf(WarningAction.FixIt, WarningAction.Hide), icon = WarningIcon.BATTERY))
        }
        key("logging", logging != null)?.let {
            add(DashboardWarning(it, checkNotNull(logging),
                actions = listOf(WarningAction.FixIt, WarningAction.Hide), icon = WarningIcon.DEBUG))
        }
    }
}

class DashboardWarnings {
    fun bulk(): WarningBulk {
        val expanded = mutableListOf<WarningKey>()
        val minimized = mutableListOf<WarningKey>()
        for (warning in currentByKey.values) {
            if (warning.pinned && warning.detail.isNullOrBlank()) continue
            if (warning.key in hiddenKeys || (warning.pinned && !warning.detailsExpanded)) {
                minimized.add(warning.key)
            } else {
                expanded.add(warning.key)
            }
        }
        return WarningBulk(expanded, minimized)
    }

    fun minimize(keys: List<WarningKey>) {
        val snapshot = keys.toSet()
        bulk().expanded.filter { it in snapshot }.forEach(::hide)
    }

    fun restore(keys: List<WarningKey>): WarningKey? {
        val snapshot = keys.toSet()
        val restored = bulk().minimized.filter { it in snapshot }
        restored.forEach { key ->
            if (!hiddenKeys.remove(key)) setDetailsExpanded(key, true)
        }
        return restored.firstOrNull()
    }

    private val currentByKey = LinkedHashMap<WarningKey, DashboardWarning>()
    private val hiddenKeys = LinkedHashSet<WarningKey>()
    private val detailsExpansion = HashMap<WarningKey, Boolean>()

    val visible: List<DashboardWarning>
        get() = currentByKey.values
            .asSequence()
            .filterNot { it.key in hiddenKeys }
            .map { warning ->
                warning.copy(actions = Collections.unmodifiableList(warning.actions.toList()))
            }
            .toList()

    val activeCount: Int
        get() = currentByKey.size

    val hiddenCount: Int
        get() = hiddenKeys.size

    fun update(current: List<DashboardWarning>) {
        val incomingByKey = LinkedHashMap<WarningKey, DashboardWarning>()
        current.forEach { warning ->
            if (warning.key !in incomingByKey) incomingByKey[warning.key] = warning
        }

        val incomingKeys = incomingByKey.keys
        val removedKeys = currentByKey.keys.filterNot { it in incomingKeys }
        removedKeys.forEach { key ->
            currentByKey.remove(key)
            hiddenKeys.remove(key)
            detailsExpansion.remove(key)
        }

        incomingByKey.forEach { (key, warning) ->
            if (warning.pinned) {
                hiddenKeys.remove(key)
            } else {
                detailsExpansion.remove(key)
            }
            val expanded = detailsExpansion[key] ?: warning.detailsExpanded
            currentByKey[key] = warning.copy(
                actions = Collections.unmodifiableList(warning.actions.toList()),
                detailsExpanded = expanded,
            )
        }
    }

    fun hide(key: WarningKey) {
        val warning = currentByKey[key] ?: return
        if (warning.pinned) {
            detailsExpansion[key] = false
            currentByKey[key] = warning.copy(detailsExpanded = false)
        } else {
            hiddenKeys.add(key)
        }
    }

    fun restoreHidden() {
        hiddenKeys.clear()
    }

    fun setDetailsExpanded(key: WarningKey, expanded: Boolean) {
        val warning = currentByKey[key] ?: return
        if (!warning.pinned) return
        detailsExpansion[key] = expanded
        currentByKey[key] = warning.copy(detailsExpanded = expanded)
    }
}

fun warningCapPx(
    usableHeight: Int,
    availableHeight: Int,
    rowHeight: Int,
    percent: Int,
): Int {
    val available = availableHeight.coerceAtLeast(0)
    if (available == 0) return 0

    val usable = usableHeight.coerceAtLeast(0)
    val row = rowHeight.coerceAtLeast(0)
    val chosenPercent = percent.coerceIn(10, 50).let { ((it + 2) / 5) * 5 }
    val percentageCap = (usable.toLong() * chosenPercent / 100L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    return minOf(available, maxOf(row, percentageCap))
}
