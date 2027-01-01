package org.rtkcollector.app.ui.dashboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DashboardWarningsTest {
    @Test
    fun staleHomeAdvisorySnapshotCannotHideAnotherOccurrence() {
        val source = HomeAdvisoryWarnings()
        val model = DashboardWarnings()
        fun rows() = source.rows("USB receiver mismatch", false, "Battery warning", "Debug logging enabled")
        model.update(rows())
        val previous = model.bulk().expanded
        model.update(rows())
        assertEquals(previous, model.bulk().expanded, "An unchanged advisory keeps its occurrence")
        model.update(source.rows(null, false, null, null))
        model.update(rows())
        model.minimize(previous)
        assertEquals(3, model.visible.size, "A stale action may not hide a new occurrence")
        assertTrue(model.bulk().expanded.none { it in previous })
    }

    @Test
    fun productionDebugAdvisoryUsesDebugIcon() {
        val row = HomeAdvisoryWarnings().rows(null, false, null, "Debug logging enabled").single()
        assertEquals(WarningIcon.DEBUG, row.icon)
    }

    @Test
    fun staleMutedWarningActionDoesNotHideTheNextMuteOccurrence() {
        val source = HomeAdvisoryWarnings()
        val model = DashboardWarnings()
        val muted = org.rtkcollector.app.ui.alarms.AlarmAudibilityAdvisory("Alarm volume is zero", true)
        model.update(listOfNotNull(source.audibility(muted)))
        val before = model.bulk().expanded
        model.update(listOfNotNull(source.audibility(null)))
        model.update(listOfNotNull(source.audibility(muted)))
        model.minimize(before)
        assertEquals(WarningIcon.MUTED, model.visible.singleOrNull()?.icon)
    }

    @Test
    fun mixedSnapshotDoesNotHideNewArrival() {
        val model = DashboardWarnings()
        val a = warning(1)
        val b = warning(2)
        val c = warning(3, pinned = true, detail = "Stop details", ackToken = "ack")
        val d = warning(4, title = a.title)
        model.update(listOf(a, b, c))
        model.hide(a.key)
        val snapshot = model.bulk()
        model.update(listOf(a, b, c, d))
        model.minimize(snapshot.expanded)
        val mixed = model.bulk()
        assertEquals(WarningBulk(listOf(d.key), listOf(a.key, b.key, c.key)), mixed)
        assertEquals(c.copy(detailsExpanded = false), model.visible.first())
        model.update(listOf(a, c, d))
        assertEquals(a.key, model.restore(mixed.minimized.reversed()))
        assertEquals(listOf(a, c, d), model.visible)
        assertEquals(null, model.restore(mixed.minimized))
    }

    @Test
    fun pinnedOnlyAndEmptyStatesHaveNoDeadActions() {
        val model = DashboardWarnings()
        val fixed = warning(1, pinned = true)
        val detail = warning(2, pinned = true, detail = "More")
        model.update(listOf(fixed, detail))
        assertEquals(WarningBulk(listOf(detail.key), emptyList()), model.bulk())
        model.minimize(model.bulk().expanded)
        assertEquals(WarningBulk(emptyList(), listOf(detail.key)), model.bulk())
        model.update(emptyList())
        assertEquals(WarningBulk(emptyList(), emptyList()), model.bulk())
    }

    @Test
    fun hideIsNotAck() {
        val warning = warning(
            occurrence = 1,
            ackToken = "ack-1",
            actions = listOf(WarningAction.Ack, WarningAction.Hide),
        )
        val model = DashboardWarnings()
        model.update(listOf(warning))

        model.hide(warning.key)

        assertTrue(model.visible.isEmpty())
        assertEquals(1, model.activeCount)
        assertEquals(1, model.hiddenCount)
        model.restoreHidden()
        assertEquals("ack-1", model.visible.single().ackToken)
        assertEquals(warning.actions, model.visible.single().actions)
    }

    @Test
    fun hiddenDoesNotReturnOnTick() {
        val warning = warning(occurrence = 2)
        val model = DashboardWarnings()
        model.update(listOf(warning))
        model.hide(warning.key)

        model.update(listOf(warning))

        assertTrue(model.visible.isEmpty())
        assertEquals(1, model.activeCount)
        assertEquals(1, model.hiddenCount)
    }

    @Test
    fun sameTextNewEpisodeIsVisible() {
        val previous = warning(occurrence = 3, title = "Correction stream lost")
        val next = warning(occurrence = 4, title = "Correction stream lost")
        val model = DashboardWarnings()
        model.update(listOf(previous))
        model.hide(previous.key)

        model.update(listOf(next))

        assertEquals(listOf(next), model.visible)
        assertEquals(1, model.activeCount)
        assertEquals(0, model.hiddenCount)
    }

    @Test
    fun fatalAndLastSavingLatchStayNamed() {
        val fatal = warning(occurrence = 5, title = "Recording storage failed", pinned = true)
        val lastSaving = warning(occurrence = 6, title = "No usable solution output", pinned = true)
        val model = DashboardWarnings()
        model.update(listOf(fatal, lastSaving))

        model.hide(fatal.key)
        model.hide(lastSaving.key)

        assertEquals(listOf(fatal.title, lastSaving.title), model.visible.map { it.title })
        assertTrue(model.visible.all { it.pinned })
        assertEquals(2, model.activeCount)
        assertEquals(0, model.hiddenCount)
    }

    @Test
    fun pinnedHideCollapsesDetailsWithoutClearingTitle() {
        val warning = warning(
            occurrence = 7,
            title = "Receiver capture is degraded",
            detail = "No receiver bytes have arrived within the configured interval.",
            pinned = true,
        )
        val model = DashboardWarnings()
        model.update(listOf(warning))

        model.hide(warning.key)

        assertEquals(1, model.visible.size)
        val visible = model.visible.single()
        assertEquals(warning.title, visible.title)
        assertFalse(visible.detailsExpanded)
        assertEquals(warning.detail, visible.detail)
        assertEquals(1, model.activeCount)
        assertEquals(0, model.hiddenCount)

        model.setDetailsExpanded(warning.key, expanded = true)

        assertEquals(1, model.visible.size)
        val restored = model.visible.single()
        assertEquals(warning.title, restored.title)
        assertTrue(restored.detailsExpanded)
        assertEquals(warning.detail, restored.detail)
    }

    @Test
    fun nonfatalExpiresAtConfiguredBoundary() {
        val snapshot = DashboardErrorSnapshot(
            category = "NTRIP",
            severity = "DEGRADED",
            message = "Correction stream lost",
        )

        assertTrue(snapshot.shouldDisplay(ageMillis = 14_999))
        assertFalse(snapshot.shouldDisplay(ageMillis = 15_000))
    }

    @Test
    fun warningCapUsesInsetSafeUsableHeightAndAvailableSpace() {
        assertEquals(160, warningCapPx(usableHeight = 800, availableHeight = 600, rowHeight = 52, percent = 20))
        assertEquals(52, warningCapPx(usableHeight = 320, availableHeight = 200, rowHeight = 52, percent = 10))
        assertEquals(40, warningCapPx(usableHeight = 800, availableHeight = 40, rowHeight = 52, percent = 20))
        assertEquals(0, warningCapPx(usableHeight = 800, availableHeight = 0, rowHeight = 52, percent = 20))
        assertEquals(80, warningCapPx(usableHeight = 800, availableHeight = 600, rowHeight = 52, percent = 12))
        assertEquals(400, warningCapPx(usableHeight = 800, availableHeight = 600, rowHeight = 52, percent = 90))
        assertEquals(0, warningCapPx(usableHeight = -10, availableHeight = -1, rowHeight = 52, percent = 20))
    }

    @Test
    fun simultaneousInsertAndRemovalPreservesExistingOrder() {
        val a = warning(occurrence = 20, title = "A")
        val b = warning(occurrence = 21, title = "B")
        val c = warning(occurrence = 22, title = "C")
        val d = warning(occurrence = 23, title = "D")
        val e = warning(occurrence = 24, title = "E")
        val model = DashboardWarnings()
        model.update(listOf(a, b, c))

        model.update(listOf(c, d, b, e))

        assertEquals(listOf(b, c, d, e), model.visible)
        assertEquals(4, model.activeCount)
    }

    @Test
    fun removedKeysDoNotRetainHiddenOrPinnedPresentationState() {
        val hidden = warning(occurrence = 30)
        val pinned = warning(occurrence = 31, detail = "Details", pinned = true)
        val model = DashboardWarnings()
        model.update(listOf(hidden, pinned))
        model.hide(hidden.key)
        model.hide(pinned.key)

        model.update(emptyList())
        assertEquals(0, model.activeCount)
        assertEquals(0, model.hiddenCount)
        model.update(listOf(hidden, pinned))

        assertEquals(listOf(hidden, pinned), model.visible)
        assertTrue(model.visible.last().detailsExpanded)
        assertEquals(2, model.activeCount)
        assertEquals(0, model.hiddenCount)
    }

    @Test
    fun pinnedOccurrenceBecomesVisibleWhenItWasPreviouslyHidden() {
        val warning = warning(occurrence = 40, title = "Receiver failure")
        val model = DashboardWarnings()
        model.update(listOf(warning))
        model.hide(warning.key)

        val pinned = warning.copy(pinned = true, detail = "Capture has stopped.")
        model.update(listOf(pinned))

        assertEquals(listOf(pinned.copy(detailsExpanded = false)), model.visible)
        assertEquals(1, model.activeCount)
        assertEquals(0, model.hiddenCount)
    }

    private fun warning(
        occurrence: Long,
        title: String = "Warning $occurrence",
        detail: String? = null,
        ackToken: String? = null,
        pinned: Boolean = false,
        actions: List<WarningAction> = emptyList(),
    ) = DashboardWarning(
        key = WarningKey(owner = 1L, source = "test", occurrence = occurrence),
        title = title,
        detail = detail,
        ackToken = ackToken,
        pinned = pinned,
        actions = actions,
        detailsExpanded = detail != null,
    )
}
