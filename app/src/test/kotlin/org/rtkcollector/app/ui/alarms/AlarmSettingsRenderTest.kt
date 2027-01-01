package org.rtkcollector.app.ui.alarms

import android.graphics.Bitmap
import android.app.NotificationManager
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
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.ui.ComposeRenderFixture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w900dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlarmSettingsRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun narrowLargeFont() = render(320, 1.5f)
    @Test fun wideStandardFont() = render(840, 1f)

    @Test fun blockedNotificationSettingReportsOneTypedWarning() {
        val manager = requireNotNull(compose.activity.getSystemService(NotificationManager::class.java))
        val platform = org.robolectric.Shadows.shadowOf(manager)
        platform.setNotificationsEnabled(false)
        val events = java.util.concurrent.CopyOnWriteArrayList<OperatorDiagnostic>()
        try {
            compose.setContent {
                AlarmSettingsScreen(onBack = {}, report = { events.add(it) })
            }
            compose.waitUntil(5_000) { events.any { it.code == DiagnosticCode.ALARM_NOTIFICATIONS_BLOCKED } }
            compose.onNodeWithText("Visual alarms are blocked by Android.").assertExists()
            val warning = events.single { it.code == DiagnosticCode.ALARM_NOTIFICATIONS_BLOCKED }
            assertEquals(DiagnosticCause.PERMISSION, warning.cause)
        } finally {
            platform.setNotificationsEnabled(true)
        }
    }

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

    @Test fun oldSnapshotPreservesCustomSpeechAndShowsReceiverDefaults() {
        val prefs = compose.activity.getSharedPreferences("rtkcollector-alarms", 0)
        val store = AlarmSettingsStore(compose.activity)
        val settings = mutableStateOf(AlarmSettingsSnapshot.defaults())
        compose.setContent {
            AlarmSettingsContent(settings.value, emptyList(), true, {},
                { edit -> settings.value = edit(settings.value) }, { _, _ -> })
        }
        compose.onNodeWithText(AlarmCategory.CONNECTION_LOST.title).performScrollTo().performClick()
        for (version in listOf("", "\"version\":1,")) {
            prefs.edit().clear().putString("snapshot", """{$version
                "disableTtsInBaseMode":false,"disableBeepingInBaseMode":true,
                "CONNECTION_LOST":{"visual":false,"speech":true,"speakOnRecovery":true,
                "warningText":"Custom loss","recoveryText":"Custom return"}}
            """.trimIndent()).commit()
            compose.runOnIdle { settings.value = store.read() }
            val connection = settings.value.categories.getValue(AlarmCategory.CONNECTION_LOST)
            assertFalse(connection.visual)
            assertTrue(connection.speech)
            assertTrue(connection.speakOnRecovery)
            assertEquals("Custom loss", connection.warningText)
            assertEquals("Custom return", connection.recoveryText)
            assertFalse(settings.value.disableTtsInBaseMode)
            assertTrue(settings.value.disableBeepingInBaseMode)
            assertNativePhrase("GPS receiver communication failed. Attempting recovery.")
            assertNativePhrase("GPS receiver reconnected. Waiting for position.")
            assertEquals(8, settings.value.categories.size)
        }
    }

    @Test fun receiverPhrasesEditPreviewPersistAndResetIndependently() {
        val prefs = compose.activity.getSharedPreferences("rtkcollector-alarms", 0)
        prefs.edit().clear().commit()
        val store = AlarmSettingsStore(compose.activity)
        val initial = store.read().copy(voiceId = "missing-voice", voiceRate = 1.3f)
        store.write(initial)
        val settings = mutableStateOf(store.read())
        val previews = mutableListOf<AlarmPreview>()
        compose.setContent {
            AlarmSettingsContent(settings.value, emptyList(), true, { previews.add(it) },
                { edit -> store.update(edit); settings.value = store.read() }, { _, _ -> })
        }
        compose.onNodeWithText("Saved voice unavailable").assertExists()
        compose.onNodeWithText(AlarmCategory.CONNECTION_LOST.title).performScrollTo().performClick()
        val failure = "Communication failure phrase"
        val waiting = "Waiting for position phrase"
        compose.onNodeWithText(failure).performScrollTo()
        editNativePhrase("GPS receiver communication failed. Attempting recovery.", "Custom failure")
        compose.onNodeWithContentDescription("Preview $failure").performScrollTo().performClick()
        assertEquals(AlarmPreview.Phrase("Custom failure", "missing-voice", 1.3f), previews.last())
        compose.onAllNodesWithText("Save")[2].performScrollTo().performClick()
        compose.onNodeWithText(waiting).performScrollTo()
        editNativePhrase("GPS receiver reconnected. Waiting for position.", "Custom waiting")
        compose.onAllNodesWithText("Save")[3].performScrollTo().performClick()
        compose.runOnIdle { settings.value = AlarmSettingsStore(compose.activity).read() }
        assertNativePhrase("Custom failure")
        assertNativePhrase("Custom waiting")
        val saved = settings.value.categories.getValue(AlarmCategory.CONNECTION_LOST)
        assertEquals(initial.categories.getValue(AlarmCategory.CONNECTION_LOST),
            saved.copy(communicationFailureText = initial.categories.getValue(AlarmCategory.CONNECTION_LOST).communicationFailureText,
                waitingForPositionText = initial.categories.getValue(AlarmCategory.CONNECTION_LOST).waitingForPositionText))
        assertEquals(initial.categories - AlarmCategory.CONNECTION_LOST, settings.value.categories - AlarmCategory.CONNECTION_LOST)
        assertEquals(initial.voiceId, settings.value.voiceId)
        assertEquals(initial.voiceRate, settings.value.voiceRate, 0.001f)
        compose.onAllNodesWithText("Reset")[2].performScrollTo().performClick()
        assertNativePhrase("GPS receiver communication failed. Attempting recovery.")
        assertNativePhrase("Custom waiting")
        compose.onNodeWithText(waiting).performScrollTo()
        editNativePhrase("Custom waiting", "")
        compose.onNodeWithContentDescription("Preview $waiting").performScrollTo().performClick()
        assertEquals(AlarmPreview.Phrase("GPS receiver reconnected. Waiting for position.", "missing-voice", 1.3f), previews.last())
        compose.onAllNodesWithText("Save")[3].performScrollTo().performClick()
        compose.runOnIdle { settings.value = AlarmSettingsStore(compose.activity).read() }
        assertNativePhrase("GPS receiver reconnected. Waiting for position.")
    }

    @Test fun receiverPhraseEditorEnforces180Characters() {
        val settings = mutableStateOf(AlarmSettingsSnapshot.defaults())
        val previews = mutableListOf<AlarmPreview>()
        compose.setContent {
            AlarmSettingsContent(settings.value, emptyList(), true, { previews.add(it) },
                { edit -> settings.value = edit(settings.value) }, { _, _ -> })
        }
        compose.onNodeWithText(AlarmCategory.CONNECTION_LOST.title).performScrollTo().performClick()
        val field = compose.onNodeWithText("Communication failure phrase")
        val accepted = "a".repeat(180)
        field.performScrollTo()
        editNativePhrase("GPS receiver communication failed. Attempting recovery.", accepted)
        editNativePhrase(accepted, accepted + "b")
        compose.onNodeWithContentDescription("Preview Communication failure phrase").performScrollTo().performClick()
        assertEquals(AlarmPreview.Phrase(accepted, null, 1f), previews.last())
        compose.onAllNodesWithText("Save")[2].performScrollTo().performClick()
        assertNativePhrase(accepted)
    }

    private fun assertNativePhrase(expected: String) {
        compose.runOnIdle { nativePhrase(expected) }
    }

    private fun editNativePhrase(previous: String, next: String) {
        compose.runOnIdle { nativePhrase(previous).setText(next) }
    }

    private fun nativePhrase(value: String): android.widget.EditText {
        fun edits(view: android.view.View): Sequence<android.widget.EditText> = when (view) {
            is android.widget.EditText -> sequenceOf(view)
            is android.view.ViewGroup -> (0 until view.childCount).asSequence().flatMap { edits(view.getChildAt(it)) }
            else -> emptySequence()
        }
        return edits(compose.activity.window.decorView).single { it.text.toString() == value }
    }
}
