package org.rtkcollector.app.ui.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import android.graphics.Bitmap
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.rtkcollector.app.ui.ComposeRenderFixture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w900dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WarningOverlayRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun ackAndHideAreSeparateAndRecallIsAccessible() {
        val key = WarningKey(4, "receiver", 2)
        val calls = mutableListOf<Pair<WarningKey, WarningAction>>()
        var recalls = 0
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-fixture", 360, 240, dark = false, fontScale = 1f) {
            DashboardWarningOverlay(listOf(DashboardWarning(key, "Receiver disconnected", "Retrying",
                    actions = listOf(WarningAction.Ack, WarningAction.Hide))), 1, 1, { recalls++ }, 180,
                    { id, action -> calls.add(id to action) })
        }
        compose.onNodeWithTag("warning-overlay").assertIsDisplayed()
        compose.onNodeWithText("Receiver disconnected").assertIsDisplayed()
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
        compose.runOnIdle { warning.value = "Receiver needs attention" }
        assertEquals(menu, compose.onNodeWithTag("home-menu").fetchSemanticsNode().boundsInRoot)
        assertEquals(controls, compose.onNodeWithTag("home-bottom-controls").fetchSemanticsNode().boundsInRoot)
        val overlay = compose.onNodeWithTag("warning-overlay").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(overlay.bottom <= controls.top)
    }

    @Test fun phoneLightGeometry() = captureGeometry(320, 640, false, 1f)
    @Test fun phoneDarkLargeGeometry() = captureGeometry(360, 780, true, 1.5f)
    @Test fun landscapeLightGeometry() = captureGeometry(780, 360, false, 1f)
    @Test fun tabletDarkLargeGeometry() = captureGeometry(800, 1280, true, 1.5f)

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
