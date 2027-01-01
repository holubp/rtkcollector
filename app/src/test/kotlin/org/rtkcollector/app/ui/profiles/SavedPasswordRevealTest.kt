package org.rtkcollector.app.ui.profiles

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.ComposeTimeoutException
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

        revealAndHide(demo, reads, diagnostics) {
            assertEquals(1, reads.get())
        }
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals("", saved["password"]) }
        assertEquals(0, diagnostics.get())
    }

    @Test
    fun unreadableSavedPasswordReportsOnlyTheRequestedFailure() {
        val reads = AtomicInteger()
        val diagnostics = AtomicInteger()
        val unavailable = "The saved password cannot be read. Enter a replacement to repair it."
        compose.setContent {
            MaterialTheme {
                ProfileEditorScreen(ProfileEditorData("Edit caster", credentialEditorFields("Password", true)),
                    onBack = {}, onSave = {},
                    readSavedPassword = {
                        reads.incrementAndGet()
                        throw IllegalStateException("private store failure canary")
                    },
                    onSavedPasswordUnavailable = { diagnostics.incrementAndGet() })
            }
        }
        assertEquals(0, diagnostics.get())
        revealAndHide(unavailable, reads, diagnostics) {
            assertEquals(1, reads.get())
            assertEquals(1, diagnostics.get())
            compose.onNodeWithText("private store failure canary").assertDoesNotExist()
        }
        assertEquals(1, diagnostics.get())
    }

    private fun revealAndHide(expected: String, reads: AtomicInteger, diagnostics: AtomicInteger, inspect: () -> Unit) {
        // The real IO read is not driven by Compose virtual time. Advance only
        // render frames while it completes; don't auto-advance the 30 s expiry.
        val previous = compose.mainClock.autoAdvance
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithText("Show saved password").performClick()
            val initialFrame = compose.mainClock.currentTime
            try {
                compose.waitUntil(5_000) {
                    compose.mainClock.advanceTimeByFrame()
                    compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty()
                }
            } catch (timeout: ComposeTimeoutException) {
                val dialog = compose.onAllNodesWithText("Hide").fetchSemanticsNodes().isNotEmpty()
                val reading = compose.onAllNodesWithText("Reading saved password...").fetchSemanticsNodes().isNotEmpty()
                throw AssertionError(
                    "Saved password dialog timed out: reads=${reads.get()}, reports=${diagnostics.get()}, " +
                        "dialog=$dialog, loading=$reading, lifecycle=${compose.activity.lifecycle.currentState}, " +
                        "renderMillis=${compose.mainClock.currentTime - initialFrame}",
                    timeout,
                )
            }
            compose.onNodeWithText(expected).assertIsDisplayed()
            inspect()
            compose.onNodeWithText("Hide").performClick()
            compose.waitUntil(5_000) {
                compose.mainClock.advanceTimeByFrame()
                compose.onAllNodesWithText("Hide").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText(expected).assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = previous
        }
    }
}
