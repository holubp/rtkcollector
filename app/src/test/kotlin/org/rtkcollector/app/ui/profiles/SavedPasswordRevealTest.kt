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
        val diagnostics = AtomicInteger()
        val demo = "demo value for reveal test"
        var saved: Map<String, String> = emptyMap()
        compose.setContent {
            MaterialTheme {
                ProfileEditorScreen(ProfileEditorData("Edit caster", credentialEditorFields("Password", true)),
                    onBack = {}, onSave = { saved = it },
                    readSavedPassword = { reads.incrementAndGet(); StoredNtripPassword.Available(demo) },
                    onSavedPasswordUnavailable = { diagnostics.incrementAndGet() })
            }
        }
        compose.onNodeWithText("Password saved").assertIsDisplayed()
        compose.onNodeWithText(demo).assertDoesNotExist()
        compose.onNodeWithText("Show typed password").assertDoesNotExist()
        assertEquals(0, reads.get())

        compose.onNodeWithText("Show saved password").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(demo).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(demo).assertIsDisplayed()
        assertEquals(1, reads.get())
        compose.onNodeWithText("Hide").performClick()
        compose.onNodeWithText(demo).assertDoesNotExist()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals("", saved["password"]) }
        assertEquals(0, diagnostics.get())
    }

    @Test
    fun unreadableSavedPasswordReportsOnlyTheRequestedFailure() {
        val diagnostics = AtomicInteger()
        val unavailable = "The saved password cannot be read. Enter a replacement to repair it."
        compose.setContent {
            MaterialTheme {
                ProfileEditorScreen(ProfileEditorData("Edit caster", credentialEditorFields("Password", true)),
                    onBack = {}, onSave = {},
                    readSavedPassword = { throw IllegalStateException("private store failure canary") },
                    onSavedPasswordUnavailable = { diagnostics.incrementAndGet() })
            }
        }
        assertEquals(0, diagnostics.get())
        compose.onNodeWithText("Show saved password").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(unavailable).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(unavailable).assertIsDisplayed()
        assertEquals(1, diagnostics.get())
        compose.onNodeWithText("private store failure canary").assertDoesNotExist()
        compose.onNodeWithText("Hide").performClick()
        assertEquals(1, diagnostics.get())
    }
}
