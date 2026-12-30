package org.rtkcollector.app.ui.profiles

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.rtkcollector.app.secrets.StoredNtripPassword
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SavedPasswordRevealTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun revealsOnlyOnRequestAndNeverSubmitsSavedText() {
        val reads = AtomicInteger()
        val demo = "demo value for reveal test"
        var saved: Map<String, String> = emptyMap()
        compose.setContent {
            MaterialTheme {
                ProfileEditorScreen(ProfileEditorData("Edit caster", credentialEditorFields("Password", true)),
                    onBack = {}, onSave = { saved = it },
                    readSavedPassword = { reads.incrementAndGet(); StoredNtripPassword.Available(demo) })
            }
        }
        compose.onNodeWithText("Password saved").assertIsDisplayed()
        compose.onNodeWithText(demo).assertDoesNotExist()
        compose.onNodeWithText("Show typed password").assertDoesNotExist()
        assertEquals(0, reads.get())

        compose.onNodeWithText("Show saved password").performClick()
        try {
            compose.waitUntil(5_000) { compose.onAllNodesWithText(demo).fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            fun has(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            throw AssertionError(
                "Reveal fixture: reads=${reads.get()}, test clock=${compose.mainClock.currentTime}, " +
                    "lifecycle=${compose.activity.lifecycle.currentState}, " +
                    "dialog=${has("Saved password")}, reading=${has("Reading saved password...")}, " +
                    "unreadable=${has("The saved password cannot be read. Enter a replacement to repair it.")}",
                failure,
            )
        }
        compose.onNodeWithText(demo).assertIsDisplayed()
        assertEquals(1, reads.get())
        compose.onNodeWithText("Hide").performClick()
        compose.onNodeWithText(demo).assertDoesNotExist()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals("", saved["password"]) }
    }
}
