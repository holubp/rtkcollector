package org.rtkcollector.app.ui.alarms

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.rtkcollector.app.alarms.*
import org.rtkcollector.app.ui.ComposeRenderFixture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w900dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlarmSettingsRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun narrowLargeFont() = render(320, 1.5f)
    @Test fun wideStandardFont() = render(840, 1f)

    private fun render(width: Int, scale: Float) {
        val settings = mutableStateOf(AlarmSettingsSnapshot.defaults())
        val requests = mutableListOf<AlarmPreview>()
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        val bitmap = fixture.capture("alarm-settings", width, 900, dark = false, fontScale = scale) {
            AlarmSettingsContent(settings.value, emptyList(), true, { requests.add(it) },
                { edit -> settings.value = edit(settings.value) }, { _, _ -> })
        }
        val dir = File("build/reports/rc22-visual").also { it.mkdirs() }
        File(dir, "alarm-settings-$width.png").outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        compose.onNodeWithText("Expand all").performScrollTo().performClick()
        for (category in AlarmCategory.entries) {
            compose.onNodeWithContentDescription("Collapse ${category.title}").assertExists()
        }
        compose.onNodeWithText("Recording interrupted").performScrollTo()
        File(dir, "alarm-category-$width.png").outputStream().use {
            assertTrue(fixture.draw("alarm-settings").compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        compose.onNodeWithText("Collapse all").performScrollTo().performClick()
        for (category in AlarmCategory.entries) {
            compose.onNodeWithContentDescription("Expand ${category.title}").assertExists()
        }
        assertEquals(AlarmSettingsSnapshot.defaults(), settings.value)
    }

    @Test fun previewDoesNotAlterSettingsAndCarriesCurrentVoiceAndRate() {
        val voice = OfflineVoice("offline-id", "en-US", "Offline English")
        val settings = mutableStateOf(AlarmSettingsSnapshot.defaults().copy(voiceId = voice.id, voiceRate = 1.3f))
        val before = settings.value
        val requests = mutableListOf<AlarmPreview>()
        compose.setContent {
            AlarmSettingsContent(settings.value, listOf(voice), true, { requests.add(it) },
                { edit -> settings.value = edit(settings.value) }, { _, _ -> })
        }
        compose.onNodeWithText("Preview voice").performScrollTo().performClick()
        assertEquals(AlarmPreview.Phrase("Alarm voice preview.", voice.id, 1.3f), requests.single())
        assertEquals(before, settings.value)
        compose.onNodeWithText("Recording interrupted").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Preview Recording interrupted sound").performScrollTo().performClick()
        assertEquals(AlarmPreview.Sound(AlarmCategory.RECORDING_INTERRUPTED,
            before.categories.getValue(AlarmCategory.RECORDING_INTERRUPTED).sound), requests.last())
        assertEquals(before, settings.value)
    }

    @Test fun rateDelayBoundsAndPhraseReset() {
        val category = AlarmCategory.RECORDING_INTERRUPTED
        val defaults = AlarmSettingsSnapshot.defaults()
        val changed = defaults.categories.getValue(category).copy(warningText = "Changed warning")
        val settings = mutableStateOf(defaults.copy(voiceRate = 0.5f, positionLossDelayMillis = 60_000,
            categories = defaults.categories + (category to changed)))
        compose.setContent {
            AlarmSettingsContent(settings.value, emptyList(), true, {},
                { edit -> settings.value = edit(settings.value) }, { _, _ -> })
        }
        compose.onNodeWithContentDescription("Decrease Speech rate").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Increase Position loss delay").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(category.title).performScrollTo().performClick()
        compose.onAllNodesWithText("Reset")[0].performScrollTo().performClick()
        assertEquals(AlarmDefaults.category(category).warningText, settings.value.categories.getValue(category).warningText)
        assertEquals(0.5f, settings.value.voiceRate, 0.001f)
        assertEquals(60_000L, settings.value.positionLossDelayMillis)
    }
}
