package org.rtkcollector.app.ui.profiles

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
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
import kotlinx.coroutines.CompletableDeferred

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w480dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReorderControlsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun resetIsCircular() {
        val drawable = compose.activity.getDrawable(org.rtkcollector.app.R.drawable.ic_revert_uturn)!!
        val bitmap = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, 96, 96)
        drawable.draw(android.graphics.Canvas(bitmap))
        fun ink(x: Int, y: Int) = android.graphics.Color.alpha(bitmap.getPixel(x, y)) > 100
        // A circular shaft crosses the bottom center and both sides, unlike the U-turn.
        assertTrue((74..89).any { ink(48, it) })
        assertTrue((6..20).any { ink(it, 48) })
        assertTrue((75..90).any { ink(it, 48) })
        assertTrue((32..64).any { x -> (3..10).any { y -> ink(x, y) } })
        assertTrue(!ink(48, 48))
    }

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
        compose.onNodeWithContentDescription("Save").performClick()
        compose.runOnIdle {
            assertEquals(listOf("a", "z"), saved)
            assertEquals(0, selections)
            assertEquals("Off", rows.inPresentationOrder(saved.orEmpty()).first().name)
        }
    }

    @Test
    fun operatorCanReachStopWhileAnAcceptedSaveIsStillWaitingForStorage() {
        val editing = mutableStateOf(true)
        val release = CompletableDeferred<Unit>()
        val labels = mapOf("a" to "Alpha")
        val rows = listOf(ProfileListRow("a", "Alpha", false, false))
        val draft = OrderDraft(DisplayFamily.COMMANDS, listOf("a"), listOf("a"), labels, "full", 0)
        var stopped = false
        var saveStarted = false
        try {
            compose.setContent {
                Button(onClick = { stopped = true }) { Text("Stop recording") }
                if (editing.value) ReorderControls(draft, rows, onSave = {
                    saveStarted = true
                    release.await()
                    true
                }, onReload = {}, onCancel = { editing.value = false })
            }
            compose.onNodeWithContentDescription("Save").performClick()
            compose.onNodeWithContentDescription("Close").performClick()
            compose.onNodeWithText("Stop recording").performClick()
            compose.runOnIdle {
                assertTrue(saveStarted)
                assertTrue(!release.isCompleted)
                assertTrue(stopped)
            }
        } finally { release.complete(Unit) }
    }

    @Test
    @Config(qualifiers = "w320dp-h400dp-mdpi")
    fun headerActionsRemainVisibleAndFixedWhileListScrollsAtLargeFont() {
        val labels = (0 until 30).associate { "id$it" to "Profile $it" }
        val rows = labels.map { (id, name) -> ProfileListRow(id, name, false, false) }
        val draft = OrderDraft(DisplayFamily.COMMANDS, labels.keys.toList(), labels.keys.toList(), labels, "full", 0)
        var cancelled = false
        var saved = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.8f)) {
                ReorderControls(draft, rows, onSave = { saved = true; true }, onReload = {}, onCancel = { cancelled = true })
            }
        }
        val names = listOf("Sort A-Z", "Sort Z-A", "Cancel", "Save")
        val before = names.map { compose.onNodeWithContentDescription(it).fetchSemanticsNode().boundsInWindow }
        val listBounds = compose.onNodeWithTag("reorder-list").fetchSemanticsNode().boundsInWindow
        before.forEach { bounds ->
            assertTrue("minimum touch size: $bounds", bounds.width >= 48f && bounds.height >= 48f)
            assertTrue("action inside screen: $bounds", bounds.left >= 0f && bounds.right <= 320f &&
                bounds.top >= 0f && bounds.bottom <= 400f)
            assertTrue("header above list: $bounds / $listBounds", bounds.bottom <= listBounds.top)
        }
        before.zipWithNext().forEach { (left, right) -> assertTrue(left.right <= right.left) }
        compose.onNodeWithTag("reorder-list").performScrollToIndex(29)
        names.forEachIndexed { index, name ->
            assertEquals("$name moved while scrolling", before[index],
                compose.onNodeWithContentDescription(name).fetchSemanticsNode().boundsInWindow)
        }
        compose.onNodeWithContentDescription("Save").performClick()
        compose.onNodeWithContentDescription("Cancel").performClick()
        compose.runOnIdle { assertTrue(saved); assertTrue(cancelled) }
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
