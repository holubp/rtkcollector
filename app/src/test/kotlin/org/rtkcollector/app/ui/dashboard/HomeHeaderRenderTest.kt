package org.rtkcollector.app.ui.dashboard

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import org.rtkcollector.app.ui.usb.homeStatus

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w900dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeHeaderRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun narrowDarkLargeLocked() = verifyHeader(320, dark = true, scale = 1.5f, mock = 10, fixed = true)
    @Test fun narrowLightStandardOff() = verifyHeader(320, dark = false, scale = 1f, mock = 0)
    @Test fun phoneLightLargePending() = verifyHeader(360, dark = false, scale = 1.5f, mock = 10)
    @Test fun phoneDarkStandardMock() = verifyHeader(360, dark = true, scale = 1f, mock = 1)
    @Test fun widePhoneLightStandardLocked() = verifyHeader(412, dark = false, scale = 1f, mock = 10, fixed = true)
    @Test fun widePhoneDarkLargeOff() = verifyHeader(412, dark = true, scale = 1.5f, mock = 0)
    @Test fun landscapeLightLargePending() = verifyHeader(760, dark = false, scale = 1.5f, mock = 10)
    @Test fun tabletDarkStandardMock() = verifyHeader(840, dark = true, scale = 1f, mock = 1)

    private fun verifyHeader(width: Int, dark: Boolean, scale: Float, mock: Int, fixed: Boolean = false) {
        val base = DashboardState.planned(workflow = "Rover: NTRIP to phone RTKLIB",
            mountpoint = "BASE", initProfile = "A receiver profile that deliberately exceeds the subtitle width", storage = "Private")
        val flags = mutableStateOf(Triple(false, false, false))
        val configured = base.copy(status = base.status.copy(fixedMockGps = fixed),
            mockGps = base.mockGps.copy(enabled = mock != 0, rateHz = mock.coerceAtLeast(1), changePending = mock == 10))
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("home-header", width, 188, dark = dark, fontScale = scale) {
            val (recording, starting, present) = flags.value
            HomeHeader(configured.copy(isRecording = recording), starting, present, {}, {})
        }
        val menuBefore = compose.onNodeWithTag("home-menu").fetchSemanticsNode().boundsInRoot
        val brandBefore = compose.onNodeWithTag("home-brand").fetchSemanticsNode().boundsInRoot
        val captured = mutableSetOf<String>()
        for (recording in listOf(false, true)) for (starting in listOf(false, true)) for (present in listOf(false, true)) {
            compose.runOnIdle { flags.value = Triple(recording, starting, present) }
            compose.onNodeWithText("RtkCollector").assertIsDisplayed()
            val status = homeStatus(recording, starting, present)
            val glyph = compose.onNodeWithContentDescription(status.accessibleName).assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertEquals(32f, glyph.width, .01f)
            assertEquals(32f, glyph.height, .01f)
            val title = compose.onNodeWithTag("home-brand").fetchSemanticsNode().boundsInRoot
            val controls = compose.onNodeWithTag("home-controls").fetchSemanticsNode().boundsInRoot
            val mockLabel = configured.mockGps.label + if (fixed) ", fixed" else ""
            val mockBounds = compose.onNodeWithContentDescription(mockLabel).fetchSemanticsNode().boundsInRoot
            compose.onNodeWithText(if (mock == 0) "OFF" else "$mock Hz").assertIsDisplayed()
            assertEquals(52f, mockBounds.width, .01f)
            assertEquals(48f, mockBounds.height, .01f)
            assertTrue(title.right <= controls.left || title.bottom <= controls.top)
            assertTrue(mockBounds.right <= glyph.left && glyph.right <= menuBefore.left)
            assertTrue(menuBefore.width >= 48f && menuBefore.height >= 48f)
            assertEquals(brandBefore, title)
            assertEquals(menuBefore, compose.onNodeWithTag("home-menu").fetchSemanticsNode().boundsInRoot)
            if (captured.add(status.name)) {
                val mode = if (dark) "dark" else "light"
                val dir = File("build/reports/rc20-visual").also { it.mkdirs() }
                val bitmap = fixture.draw("home-header")
                File(dir, "home-$width-$mode-${status.name.lowercase()}.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        }
        assertEquals(4, captured.size)
    }
}
