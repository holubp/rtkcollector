package org.rtkcollector.app.ui.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.platform.testTag
import android.graphics.Bitmap
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.rtkcollector.app.ui.ComposeRenderFixture
import org.json.JSONObject
import androidx.compose.ui.geometry.Rect

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w900dp-h1500dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WarningOverlayRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun mixedBellActionsAndAnchor() {
        val rows = (1..3).map { DashboardWarning(WarningKey(1, "alarm-$it", 1),
            "Failure $it", "Waiting for recovery", actions = listOf(WarningAction.Ack, WarningAction.Hide)) }
        val state = DashboardState.planned(workflow = "Rover", mountpoint = "Base", initProfile = "Receiver", storage = "Private")
        var actions = 0
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("mixed-bell", 360, 640, dark = false, fontScale = 1f) {
            HomeDashboard(state = state, externalWarnings = rows, onExternalWarningAction = { _, _ -> actions++ },
                onPrimaryAction = { actions++ }, onMenu = {}, onNtrip = {}, onUsbPermission = { actions++ },
                onMockGps = {}, onWorkflow = {}, onSettingsSet = {}, onDevice = {}, onInitProfiles = {},
                onUpload = {}, onStorage = {}, onSessions = {})
        }
        val dashboard = compose.onNodeWithTag("home-dashboard-scroll")
        dashboard.performTouchInput { swipeUp() }
        compose.waitForIdle()
        fun offset() = dashboard.fetchSemanticsNode().config[
            androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()
        val before = offset()
        assertTrue(before > 0f)
        compose.onNodeWithContentDescription("Hide Failure 3").performClick()
        val left = compose.onNodeWithContentDescription("Minimize 2 warnings")
        val right = compose.onNodeWithContentDescription("Restore 1 warning")
        assertTrue(left.fetchSemanticsNode().boundsInRoot.right <= right.fetchSemanticsNode().boundsInRoot.left)
        left.performTouchInput { click() }
        compose.onNodeWithTag("warning-panel").assertDoesNotExist()
        compose.onNodeWithContentDescription("Restore 3 warnings").performTouchInput { click() }
        compose.onNodeWithContentDescription("Minimize 3 warnings").assertIsDisplayed()
        compose.onNodeWithText("Failure 1").assertIsDisplayed()
        assertEquals(before, offset(), 1f)
        compose.runOnIdle { assertEquals(0, actions) }
    }

    @Test fun ackAndHideAreSeparateAndRecallIsAccessible() {
        val key = WarningKey(4, "receiver", 2)
        val calls = mutableListOf<Pair<WarningKey, WarningAction>>()
        var recalls = 0
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-fixture", 360, 240, dark = false, fontScale = 1f) {
            DashboardWarningOverlay(listOf(DashboardWarning(key, "Receiver disconnected", "Retrying",
                    actions = listOf(WarningAction.Ack, WarningAction.Copy, WarningAction.Hide))), 1, 1, { recalls++ }, 180,
                    { id, action -> calls.add(id to action) })
        }
        compose.onNodeWithTag("warning-overlay").assertIsDisplayed()
        compose.onNodeWithText("Receiver disconnected").assertIsDisplayed()
        val copy = compose.onNodeWithContentDescription("Copy Receiver disconnected").fetchSemanticsNode().boundsInRoot
        val ack = compose.onNodeWithContentDescription("Acknowledge Receiver disconnected").fetchSemanticsNode().boundsInRoot
        val hide = compose.onNodeWithContentDescription("Hide Receiver disconnected").fetchSemanticsNode().boundsInRoot
        assertTrue(copy.right <= ack.left && ack.right <= hide.left)
        compose.onNodeWithContentDescription("Acknowledge Receiver disconnected").performClick()
        compose.onNodeWithContentDescription("Hide Receiver disconnected").performClick()
        compose.onNodeWithContentDescription("1 active warnings, 1 hidden. Restore hidden warnings").performClick()
        compose.runOnIdle {
            assertEquals(listOf(key to WarningAction.Ack, key to WarningAction.Hide), calls)
            assertEquals(1, recalls)
        }
    }

    @Test fun pinnedCollapsedWarningRetainsItsName() {
        val rows = mutableStateOf(listOf(DashboardWarning(WarningKey(2, "storage", 1), "Not saving",
            "Storage unavailable", pinned = true, actions = listOf(WarningAction.Hide), detailsExpanded = false)))
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("pinned-warning", 320, 220, dark = true, fontScale = 1.5f) {
            DashboardWarningOverlay(rows.value, 1, 0, {}, 160, { _, _ -> })
        }
        compose.onNodeWithText("Not saving").assertIsDisplayed()
        compose.onNodeWithText("Storage unavailable").assertDoesNotExist()
    }

    @Test fun historyAnchorRemainsStableWhenNewWarningArrives() {
        fun warning(index: Int) = DashboardWarning(WarningKey(1, "test", index.toLong()), "Warning $index",
            actions = listOf(WarningAction.Hide))
        val rows = mutableStateOf((1..10).map(::warning))
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-history", 360, 240, dark = false, fontScale = 1f) {
            DashboardWarningOverlay(rows.value, rows.value.size, 0, {}, 170, { _, _ -> })
        }
        compose.onNodeWithTag("warning-list").performScrollToIndex(2)
        val before = compose.onNodeWithText("Warning 3").fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { rows.value = rows.value + warning(11) }
        val after = compose.onNodeWithText("Warning 3").fetchSemanticsNode().boundsInRoot.top
        assertEquals(before, after, 1f)
        compose.onNodeWithContentDescription("1 new warnings. Show latest").assertIsDisplayed()
    }

    @Test fun draggingWarningsDoesNotActivateUnderlyingDashboard() {
        var underlyingClicks = 0
        var viewport: DashboardWarningViewportMetrics? = null
        val rows = (1..10).map { DashboardWarning(WarningKey(1, "drag", it.toLong()), "Warning $it",
            actions = listOf(WarningAction.Hide)) }
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-drag", 360, 240, false, 1f) {
            Box(Modifier.fillMaxSize().testTag("warning-underlay").clickable { underlyingClicks++ }) {
                DashboardWarningOverlay(rows, rows.size, 0, {}, 170, { _, _ -> }, onMetrics = { viewport = it })
            }
        }
        // The clickable dashboard ancestor merges the list's tag in the default semantics tree.
        val list = compose.onNodeWithTag("warning-list", useUnmergedTree = true)
        list.performScrollToIndex(0)
        val before = compose.runOnIdle { requireNotNull(viewport) }
        assertEquals(rows.first().key, before.firstVisibleKey)
        list.performTouchInput { swipeUp() }
        compose.runOnIdle {
            val after = requireNotNull(viewport)
            assertTrue("The swipe must advance the warning list", after.firstVisibleKey != before.firstVisibleKey ||
                after.firstVisibleOffsetPx < before.firstVisibleOffsetPx)
            assertEquals(0, underlyingClicks)
        }
        // The area below the warnings still receives dashboard taps.
        compose.onNodeWithTag("warning-underlay").performTouchInput { click(bottomCenter) }
        compose.runOnIdle { assertEquals(1, underlyingClicks) }
    }

    @Test fun showLatestDoesNotConsumeWarningsArrivingDuringItsAnimation() {
        fun warning(index: Int) = DashboardWarning(WarningKey(1, "jump", index.toLong()), "Warning $index",
            actions = listOf(WarningAction.Hide))
        val rows = mutableStateOf((1..10).map(::warning))
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-jump", 360, 240, dark = false, fontScale = 1f) {
            DashboardWarningOverlay(rows.value, rows.value.size, 0, {}, 170, { _, _ -> })
        }
        compose.onNodeWithTag("warning-list").performScrollToIndex(2)
        compose.runOnIdle { rows.value = rows.value + warning(11) }
        val latest = compose.onNodeWithContentDescription("1 new warnings. Show latest")
        latest.assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        try {
            latest.performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { rows.value = rows.value + (12..30).map(::warning) }
            compose.mainClock.advanceTimeByFrame()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithText("Warning 11").assertIsDisplayed()
        compose.onNodeWithContentDescription("19 new warnings. Show latest").performClick()
        compose.onNodeWithText("Warning 30").assertIsDisplayed()
        compose.onNodeWithContentDescription("19 new warnings. Show latest").assertDoesNotExist()
    }

    @Test fun homeControlsRemainFixedWhenWarningAppears() {
        val warning = mutableStateOf<String?>(null)
        val state = DashboardState.planned(workflow = "Rover", mountpoint = "Base", initProfile = "Receiver", storage = "Private")
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-home", 360, 780, dark = false, fontScale = 1f) {
            HomeDashboard(state = state, usbCompatibilityWarning = warning.value, onPrimaryAction = {}, onMenu = {},
                onNtrip = {}, onUsbPermission = {}, onMockGps = {}, onWorkflow = {}, onSettingsSet = {},
                onDevice = {}, onInitProfiles = {}, onUpload = {}, onStorage = {}, onSessions = {})
        }
        val menu = compose.onNodeWithTag("home-menu").fetchSemanticsNode().boundsInRoot
        val controls = compose.onNodeWithTag("home-bottom-controls").fetchSemanticsNode().boundsInRoot
        val primary = compose.onNodeWithTag("home-primary-action").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { warning.value = "Receiver needs attention" }
        assertEquals(menu, compose.onNodeWithTag("home-menu").fetchSemanticsNode().boundsInRoot)
        assertEquals(controls, compose.onNodeWithTag("home-bottom-controls").fetchSemanticsNode().boundsInRoot)
        assertEquals(primary, compose.onNodeWithTag("home-primary-action").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription("1 active warnings, 0 hidden. Restore hidden warnings").assertIsDisplayed()
        val overlay = compose.onNodeWithTag("warning-overlay").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(overlay.bottom <= controls.top)
    }

    @Test fun footerDoesNotKeepAnUnreadRecallActionAfterWarningsClear() {
        fun warning(index: Int) = DashboardWarning(WarningKey(1, "history", index.toLong()), "History $index",
            actions = listOf(WarningAction.Hide))
        val rows = mutableStateOf((1..10).map(::warning))
        val state = DashboardState.planned(workflow = "Rover", mountpoint = "Base", initProfile = "Receiver", storage = "Private")
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-footer-clear", 360, 780, dark = false, fontScale = 1f) {
            HomeDashboard(state = state, externalWarnings = rows.value, onPrimaryAction = {}, onMenu = {},
                onNtrip = {}, onUsbPermission = {}, onMockGps = {}, onWorkflow = {}, onSettingsSet = {},
                onDevice = {}, onInitProfiles = {}, onUpload = {}, onStorage = {}, onSessions = {})
        }
        val primary = compose.onNodeWithTag("home-primary-action").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("History 10").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide History 10").performClick()
        compose.onNodeWithContentDescription("10 active warnings, 1 hidden. Restore hidden warnings").assertIsDisplayed()
        compose.onNodeWithTag("warning-list").performScrollToIndex(2)
        val historyTop = compose.onNodeWithText("History 3").fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { rows.value = rows.value.dropLast(1) }
        compose.onNodeWithContentDescription("9 active warnings, 0 hidden. Restore hidden warnings").assertIsDisplayed()
        assertEquals(historyTop, compose.onNodeWithText("History 3").fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.runOnIdle { rows.value = rows.value + warning(11) }
        assertEquals(historyTop, compose.onNodeWithText("History 3").fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithContentDescription("1 new warnings. Show latest").assertIsDisplayed()
        compose.runOnIdle { rows.value = rows.value.dropLast(1) + (12..14).map(::warning) }
        assertEquals(historyTop, compose.onNodeWithText("History 3").fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithContentDescription("3 new warnings. Show latest").performClick()
        compose.onNodeWithText("History 14").assertIsDisplayed()
        compose.runOnIdle { rows.value = rows.value.dropLast(1) + (15..17).map(::warning) }
        compose.onNodeWithText("History 17").assertIsDisplayed()
        compose.onNodeWithContentDescription("3 new warnings. Show latest").assertDoesNotExist()
        compose.onNodeWithTag("warning-list").performScrollToIndex(2)
        compose.runOnIdle { rows.value = rows.value + warning(18) }
        compose.onNodeWithContentDescription("1 new warnings. Show latest").assertIsDisplayed()
        compose.runOnIdle { rows.value = rows.value.dropLast(1) }
        compose.onNodeWithContentDescription("1 new warnings. Show latest").assertDoesNotExist()
        compose.runOnIdle { rows.value = rows.value + warning(19) }
        compose.onNodeWithContentDescription("1 new warnings. Show latest").assertIsDisplayed()
        compose.runOnIdle { rows.value = emptyList() }
        compose.onNodeWithTag("warning-recall").assertDoesNotExist()
        compose.onNodeWithTag("warning-overlay").assertDoesNotExist()
        assertEquals(primary, compose.onNodeWithTag("home-primary-action").fetchSemanticsNode().boundsInRoot)
    }

    @Test fun phoneLightGeometry() = captureGeometry(320, 640, false, 1f)
    @Test fun phoneDarkLargeGeometry() = captureGeometry(360, 780, true, 1.5f)
    @Test fun landscapeLightGeometry() = captureGeometry(780, 360, false, 1f)
    @Test fun tabletDarkLargeGeometry() = captureGeometry(800, 1280, true, 1.5f)

    @Test fun referenceCompact() = captureHome("compact-portrait", 360, 640)
    @Test fun referencePhone() = captureHome("p30-portrait", 360, 780)
    @Test fun referenceLandscape() = captureHome("p30-landscape", 780, 360)
    @Test fun referenceTablet() = captureHome("tablet-portrait", 800, 1280)

    private fun captureHome(name: String, width: Int, height: Int) {
        val rows = mutableStateOf(emptyList<DashboardWarning>())
        val state = DashboardState.planned(workflow = "Rover", mountpoint = "Base", initProfile = "Receiver", storage = "Private")
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-reference-home", width, height, dark = false, fontScale = 1f) {
            HomeDashboard(state = state, externalWarnings = rows.value, onExternalWarningAction = { warning, action ->
                if (action == WarningAction.Ack) rows.value = rows.value.map {
                    if (it.key == warning.key) it.copy(detail = "Acknowledged", actions = it.actions - WarningAction.Ack) else it
                }
            }, onPrimaryAction = {}, onMenu = {},
                onNtrip = {}, onUsbPermission = {}, onMockGps = {}, onWorkflow = {}, onSettingsSet = {},
                onDevice = {}, onInitProfiles = {}, onUpload = {}, onStorage = {}, onSessions = {})
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        fun rect(r: Rect) = JSONObject().put("x", r.left.toDouble()).put("y", r.top.toDouble())
            .put("w", r.width.toDouble()).put("h", r.height.toDouble())
        val menu = bounds("home-menu")
        val footer = bounds("home-bottom-controls")
        val primary = bounds("home-primary-action")
        compose.runOnIdle {
            rows.value = (1..5).map { DashboardWarning(WarningKey(1, "alarm-$it", 1), "Warning $it",
                "Recording continues", actions = listOf(WarningAction.Ack, WarningAction.Hide)) }
        }
        val overlay = bounds("warning-panel")
        val row = bounds("warning-row-alarm-5")
        val recall = bounds("warning-recall")
        assertEquals(menu, bounds("home-menu"))
        assertEquals(footer, bounds("home-bottom-controls"))
        assertEquals(primary, bounds("home-primary-action"))
        assertTrue(recall.top >= footer.top && recall.bottom <= footer.bottom)
        val ack = compose.onNodeWithContentDescription("Acknowledge Warning 5").fetchSemanticsNode().boundsInRoot
        val hide = compose.onNodeWithContentDescription("Hide Warning 5").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(ack.right <= hide.left + 1)
        org.junit.Assert.assertTrue(overlay.bottom <= footer.top)
        val dir = File("build/reports/alarm-visual").also { it.mkdirs() }
        val burst = fixture.draw("warning-reference-home")
        val sample = mutableSetOf<Int>()
        for (x in 0 until burst.width step 20) for (y in 0 until burst.height step 20) sample.add(burst.getPixel(x, y))
        org.junit.Assert.assertTrue("blank native capture", sample.size > 2)
        File(dir, "native-$name.png").outputStream().use {
            org.junit.Assert.assertTrue(burst.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        compose.onNodeWithContentDescription("Acknowledge Warning 5").performClick()
        compose.onNodeWithContentDescription("Acknowledge Warning 5").assertDoesNotExist()
        compose.onNodeWithContentDescription("Hide Warning 5").performClick()
        compose.onNodeWithText("Warning 5").assertDoesNotExist()
        compose.onNodeWithContentDescription("5 active warnings, 1 hidden. Restore hidden warnings").performClick()
        compose.onNodeWithText("Warning 5").assertIsDisplayed()
        compose.onNodeWithContentDescription("5 active warnings, 0 hidden. Restore hidden warnings").assertIsDisplayed()
        compose.onNodeWithContentDescription("Acknowledge Warning 5").assertDoesNotExist()
        assertEquals(menu, bounds("home-menu"))
        assertEquals(footer, bounds("home-bottom-controls"))
        assertTrue(bounds("warning-overlay").bottom <= footer.top)
        File(dir, "native-recalled-$name.png").outputStream().use {
            org.junit.Assert.assertTrue(fixture.draw("warning-reference-home").compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        File(dir, "native-$name.json").writeText(JSONObject().put("width", width).put("height", height)
            .put("menuBefore", rect(menu)).put("menuAfter", rect(bounds("home-menu")))
            .put("footerBefore", rect(footer)).put("footerAfter", rect(bounds("home-bottom-controls")))
            .put("panel", rect(overlay)).put("row", rect(row)).put("recall", rect(recall))
            .put("primaryBefore", rect(primary)).put("primaryAfter", rect(bounds("home-primary-action")))
            .put("ack", rect(ack)).put("hide", rect(hide)).toString())
    }

    private fun captureGeometry(width: Int, height: Int, dark: Boolean, fontScale: Float) {
        val rows = (1..5).map { DashboardWarning(WarningKey(1, "geometry", it.toLong()),
            "Warning $it", "Recording continues", actions = listOf(WarningAction.Ack, WarningAction.Hide)) }
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        val bitmap = fixture.capture("warning-geometry", width, height, dark, fontScale) {
            DashboardWarningOverlay(rows, rows.size, 0, {}, height / 5, { _, _ -> })
        }
        val bounds = compose.onNodeWithTag("warning-overlay").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(bounds.height <= height / 5f + 1f)
        val dir = File("build/reports/alarm-visual").also { it.mkdirs() }
        File(dir, "warning-$width-$height-${if (dark) "dark" else "light"}.png").outputStream().use {
            org.junit.Assert.assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
