package org.rtkcollector.app.ui.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.rtkcollector.app.ui.ComposeRenderFixture
import org.rtkcollector.app.ui.usb.homeStatus

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w480dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeHeaderRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun titleAndControlsNeverOverlapOrShiftWhenReceiverStateChanges() {
        val base = DashboardState.planned(workflow = "Rover: NTRIP to phone RTKLIB",
            mountpoint = "BASE", initProfile = "A receiver profile that deliberately exceeds the subtitle width", storage = "Private")
        val flags = mutableStateOf(Triple(false, false, false))
        val fixedMock = base.copy(status = base.status.copy(fixedMockGps = true),
            mockGps = base.mockGps.copy(enabled = true, rateHz = 10, changePending = true))
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("home-header", 320, 180, dark = true, fontScale = 1.5f) {
            val (recording, starting, present) = flags.value
            HomeHeader(fixedMock.copy(isRecording = recording), starting, present, {}, {})
        }
        val menuBefore = compose.onNodeWithTag("home-menu").fetchSemanticsNode().boundsInRoot
        val brandBefore = compose.onNodeWithTag("home-brand").fetchSemanticsNode().boundsInRoot
        for (recording in listOf(false, true)) for (starting in listOf(false, true)) for (present in listOf(false, true)) {
            compose.runOnIdle { flags.value = Triple(recording, starting, present) }
            compose.onNodeWithText("RtkCollector").assertIsDisplayed()
            compose.onNodeWithContentDescription(homeStatus(recording, starting, present).accessibleName).assertIsDisplayed()
            val title = compose.onNodeWithTag("home-brand").fetchSemanticsNode().boundsInRoot
            val controls = compose.onNodeWithTag("home-controls").fetchSemanticsNode().boundsInRoot
            assertTrue(title.right <= controls.left || title.bottom <= controls.top)
            assertEquals(brandBefore, title)
            assertEquals(menuBefore, compose.onNodeWithTag("home-menu").fetchSemanticsNode().boundsInRoot)
        }
    }
}
