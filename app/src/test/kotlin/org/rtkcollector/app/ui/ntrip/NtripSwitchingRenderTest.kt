package org.rtkcollector.app.ui.ntrip

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.StationKey
import org.rtkcollector.app.ui.ComposeRenderFixture
import org.rtkcollector.core.correction.StationGga
import org.rtkcollector.core.correction.StationRow
import org.rtkcollector.core.correction.StationService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w480dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NtripSwitchingRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun narrowLightViewHasSeparateSaveTarget() {
        val actions = mutableListOf<SwitchingAction>()
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        val bitmap = fixture.capture("ntrip-nearby-render", 360, 720, dark = false, fontScale = 1f) {
            NtripSwitchingScreen(reference(), actions::add)
        }
        saveArtifact(bitmap, "ntrip-360-light.png")
        val firstSave = compose.onNodeWithContentDescription("Save SLAP01CZE0", useUnmergedTree = true)
        firstSave.assertIsDisplayed()
        val rail = firstSave.fetchSemanticsNode().boundsInRoot
        val row = compose.onNodeWithTag("station-regional-SLAP01CZE0").fetchSemanticsNode().boundsInRoot
        assertTrue(rail.width >= 48f && rail.height >= 48f)
        assertEquals(55f, rail.width, 1f)
        assertEquals(row.right, rail.right, 1f)
        firstSave.performClick()
        compose.runOnIdle {
            assertEquals(1, actions.filterIsInstance<SwitchingAction.Save>().size)
            assertEquals(0, actions.filterIsInstance<SwitchingAction.Confirm>().size)
            assertEquals(0, actions.filterIsInstance<SwitchingAction.Details>().size)
        }
    }

    @Test
    fun standardDarkViewRetainsPaletteAndFrozenRows() {
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        val bitmap = fixture.capture("ntrip-nearby-render", 412, 820, dark = true, fontScale = 1f) {
            NtripSwitchingScreen(reference()) { }
        }
        saveArtifact(bitmap, "ntrip-412-dark.png")
        compose.onNodeWithText("Physical stations (7)").assertIsDisplayed()
        compose.onNodeWithText("Rover · 1 s ago").assertIsDisplayed()
        compose.onNodeWithContentDescription("Saved CPAR00CZE0", useUnmergedTree = true).assertIsDisplayed()
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue(pixels.count { it == 0xff13342b.toInt() } > 100)
        assertTrue(pixels.count { it == 0xff203f66.toInt() } > 50)
    }

    private fun saveArtifact(bitmap: Bitmap, name: String) {
        File("build/reports/rc20-visual", name).let { file ->
            file.parentFile?.mkdirs()
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
    }

    private fun reference(): SwitchingState {
        fun station(name: String, km: Double, caster: String, place: String, country: String = "CZ",
            version: String = "3.2", systems: List<String> = listOf("GPS", "GAL", "GLO", "BDS"),
            saved: Boolean = false): StationView {
            val label = when (caster) { "euref" -> "EUREF"; "regional" -> "Regional RTK"; else -> "SurveyNet" }
            val key = StationKey(caster, name)
            val profiles = if (!saved) emptyList() else listOf(NtripMountpointProfile(name, name, caster, name))
            return StationView(StationCandidate(key, label, StationRow(name, place, country, 49.0, 15.0,
                systems, StationService.PHYSICAL, StationGga.NOT_REQUIRED, true, version), profiles),
                CasterRevision(caster, 0), km, false)
        }
        val rows = listOf(
            station("TUBO00CZE0", 12.4, "euref", "Brno", saved = true),
            station("SLAP01CZE0", 22.7, "regional", "\u0160lapanice", version = "3.3", systems = listOf("GPS", "GAL", "GLO")),
            station("VYKO00CZE0", 36.2, "survey", "Vy\u0161kov"),
            station("MICO00CZE0", 45.9, "euref", "Mikulov", systems = listOf("GPS", "GLO")),
            station("ZNOJ00CZE0", 59.1, "regional", "Znojmo", systems = listOf("GPS", "GAL", "GLO"), saved = true),
            station("CPAR00CZE0", 92.6, "euref", "Pardubice", saved = true),
            station("WROC00CZE0", 206.8, "euref", "Wroc\u0142aw", country = "PL"),
        )
        return SwitchingState(true, rows[5].key, true,
            position = PositionSample(StationCoordinates(49.0, 15.0), 1_000L, false, false),
            cacheLabel = "Cache · up to 6 h", ranked = rows)
    }
}
