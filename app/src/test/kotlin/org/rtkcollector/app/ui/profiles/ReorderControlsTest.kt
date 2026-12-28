package org.rtkcollector.app.ui.profiles

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.rtkcollector.app.profile.DisplayFamily
import org.rtkcollector.app.profile.OrderDraft
import org.rtkcollector.app.ui.ComposeRenderFixture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w480dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReorderControlsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun sortAndSaveCannotSelectAProfileOrMoveOff() {
        val labels = linkedMapOf("z" to "Zulu", "a" to "Alpha")
        val rows = listOf(ProfileListRow("__rtkcollector_upload_off__", "Off", false, false)) +
            labels.map { (id, name) -> ProfileListRow(id, name, true, false) }
        val draft = OrderDraft(DisplayFamily.NTRIP_CASTER_UPLOAD, labels.keys.toList(), labels.keys.toList(), labels, "full", 0)
        var saved: List<String>? = null
        var selections = 0
        compose.setContent {
            ProfileSelectorDialog("Uploads", rows, { selections++ }, onDismiss = {},
                reorder = ProfileReorderBinding(labels.keys.toList(), { draft }, { _, ids -> saved = ids; true }))
        }
        compose.onNodeWithContentDescription("Reorder").performClick()
        compose.onNodeWithContentDescription("Sort A-Z").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(listOf("a", "z"), saved)
            assertEquals(0, selections)
            assertEquals("Off", rows.inPresentationOrder(saved.orEmpty()).first().name)
        }
    }

    @Test
    fun fixtureRendersNonBlankNativePixels() {
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        val bitmap = fixture.capture("render-sanity", 300, 180, false, 1f) { Text("Rendered") }
        assertEquals(300, bitmap.width)
        assertEquals(180, bitmap.height)
        val background = bitmap.getPixel(bitmap.width - 1, bitmap.height - 1)
        assertTrue((0 until bitmap.width).any { x -> (0 until 36).any { y -> bitmap.getPixel(x, y) != background } })
    }
}
