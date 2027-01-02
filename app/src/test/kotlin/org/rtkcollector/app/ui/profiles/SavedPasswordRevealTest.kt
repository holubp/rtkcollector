package org.rtkcollector.app.ui.profiles

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.LifecycleEventObserver
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.rtkcollector.app.secrets.StoredNtripPassword
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SavedPasswordRevealTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun revealsOnlyOnRequestAndNeverSubmitsSavedText() {
        val reads = AtomicInteger()
        val readExits = AtomicInteger()
        val diagnostics = AtomicInteger()
        val demo = "demo value for reveal test"
        var saved: Map<String, String> = emptyMap()
        compose.setContent {
            MaterialTheme {
                ProfileEditorScreen(ProfileEditorData("Edit caster", credentialEditorFields("Password", true)),
                    onBack = {}, onSave = { saved = it },
                    readSavedPassword = {
                        reads.incrementAndGet()
                        try { StoredNtripPassword.Available(demo) } finally { readExits.incrementAndGet() }
                    },
                    onSavedPasswordUnavailable = { diagnostics.incrementAndGet() })
            }
        }
        compose.onNodeWithText("Password saved").assertIsDisplayed()
        compose.onNodeWithText(demo).assertDoesNotExist()
        compose.onNodeWithText("Show typed password").assertDoesNotExist()
        assertEquals(0, reads.get())

        revealAndHide(demo, reads, readExits, diagnostics) {
            assertEquals(1, reads.get())
        }
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals("", saved["password"]) }
        assertEquals(0, diagnostics.get())
    }

    @Test
    fun unreadableSavedPasswordReportsOnlyTheRequestedFailure() {
        val reads = AtomicInteger()
        val readExits = AtomicInteger()
        val diagnostics = AtomicInteger()
        val unavailable = "The saved password cannot be read. Enter a replacement to repair it."
        compose.setContent {
            MaterialTheme {
                ProfileEditorScreen(ProfileEditorData("Edit caster", credentialEditorFields("Password", true)),
                    onBack = {}, onSave = {},
                    readSavedPassword = {
                        reads.incrementAndGet()
                        try { throw IllegalStateException("private store failure canary") }
                        finally { readExits.incrementAndGet() }
                    },
                    onSavedPasswordUnavailable = { diagnostics.incrementAndGet() })
            }
        }
        assertEquals(0, diagnostics.get())
        revealAndHide(unavailable, reads, readExits, diagnostics) {
            assertEquals(1, reads.get())
            assertEquals(1, diagnostics.get())
            compose.onNodeWithText("private store failure canary").assertDoesNotExist()
        }
        assertEquals(1, diagnostics.get())
    }

    @Test
    fun unreadableSavedPasswordAfterVisibleLoadingReportsOnlyTheRequestedFailure() {
        val reads = AtomicInteger()
        val readExits = AtomicInteger()
        val diagnostics = AtomicInteger()
        val releasedByTest = AtomicBoolean()
        val releaseRead = CountDownLatch(1)
        val unavailable = "The saved password cannot be read. Enter a replacement to repair it."
        val credentialCanary = "private credential canary"
        val failureCanary = "private store failure canary"
        compose.setContent {
            MaterialTheme {
                ProfileEditorScreen(ProfileEditorData("Edit caster", credentialEditorFields("Password", true)),
                    onBack = {}, onSave = {},
                    readSavedPassword = {
                        reads.incrementAndGet()
                        try {
                            releasedByTest.set(releaseRead.await(5, TimeUnit.SECONDS))
                            throw IllegalStateException("$failureCanary $credentialCanary")
                        } finally { readExits.incrementAndGet() }
                    },
                    onSavedPasswordUnavailable = { diagnostics.incrementAndGet() })
            }
        }
        assertEquals(0, diagnostics.get())
        try {
            revealAndHide(unavailable, reads, readExits, diagnostics, afterClick = {
                compose.waitUntil(5_000) {
                    compose.mainClock.advanceTimeByFrame()
                    reads.get() == 1 && compose.onAllNodesWithText("Reading saved password...")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Reading saved password...").assertIsDisplayed()
                assertEquals(0, readExits.get())
                assertEquals(0, diagnostics.get())
                releaseRead.countDown()
            }) {
                assertEquals(true, releasedByTest.get())
                assertEquals(1, reads.get())
                assertEquals(1, readExits.get())
                assertEquals(1, diagnostics.get())
                compose.onNodeWithText(credentialCanary, substring = true).assertDoesNotExist()
                compose.onNodeWithText(failureCanary, substring = true).assertDoesNotExist()
            }
            assertEquals(1, diagnostics.get())
        } finally {
            releaseRead.countDown()
        }
    }

    private fun revealAndHide(expected: String, reads: AtomicInteger, readExits: AtomicInteger,
        diagnostics: AtomicInteger, afterClick: () -> Unit = {}, inspect: () -> Unit) {
        // The real IO read is not driven by Compose virtual time. Advance only
        // render frames while it completes; don't auto-advance the 30 s expiry.
        val previous = compose.mainClock.autoAdvance
        val lifecycleEvents = CopyOnWriteArrayList<String>()
        val observer = LifecycleEventObserver { _, event -> lifecycleEvents.add(event.name) }
        compose.runOnIdle { compose.activity.lifecycle.addObserver(observer) }
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithText("Show saved password").performClick()
            afterClick()
            val initialFrame = compose.mainClock.currentTime
            try {
                compose.waitUntil(5_000) {
                    compose.mainClock.advanceTimeByFrame()
                    compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty()
                }
            } catch (timeout: ComposeTimeoutException) {
                val details = runCatching {
                    fun <T> capture(block: () -> T): String = try {
                        block().toString()
                    } catch (error: Throwable) {
                        "error:${error.javaClass.simpleName}"
                    }
                    fun dialogIds() = compose.onAllNodesWithText("Hide").fetchSemanticsNodes().map { it.id }
                    fun loading() = compose.onAllNodesWithText("Reading saved password...").fetchSemanticsNodes().isNotEmpty()
                    fun shown() = compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty()
                    val initialIds = runCatching { dialogIds() }.getOrNull()
                    val initial = "dialog=${initialIds?.isNotEmpty()}, loading=${capture(::loading)}, " +
                        "expectedVisible=${capture(::shown)}, lifecycle=${compose.activity.lifecycle.currentState}, " +
                        "renderMillis=${compose.mainClock.currentTime - initialFrame}"
                    val initialReads = reads.get()
                    val initialExits = readExits.get()
                    val initialReports = diagnostics.get()
                    val initialEvents = lifecycleEvents.takeLast(16)
                    fun observed(): String {
                        val ids = dialogIds()
                        return "sameDialog=${!initialIds.isNullOrEmpty() && initialIds == ids}, " +
                            "loading=${loading()}, expectedVisible=${shown()}"
                    }
                    val queueProbe = "skipped:unbounded-current-queue"
                    val snapshotProbe = capture { Snapshot.sendApplyNotifications(); "ok" }
                    val afterSnapshot = capture(::observed)
                    val frameProbe = if (compose.mainClock.currentTime - initialFrame < 29_000L) {
                        capture { compose.mainClock.advanceTimeByFrame(); "ok" }
                    } else "skipped:expiry-margin"
                    val afterIds = runCatching { dialogIds() }.getOrNull()
                    val after = "dialog=${afterIds?.isNotEmpty()}, sameDialog=${!initialIds.isNullOrEmpty() && initialIds == afterIds}, " +
                        "loading=${capture(::loading)}, expectedVisible=${capture(::shown)}, " +
                        "lifecycle=${compose.activity.lifecycle.currentState}, renderMillis=${compose.mainClock.currentTime - initialFrame}"
                    "reads=$initialReads, readExits=$initialExits, " +
                        "reports=$initialReports, events=$initialEvents, $initial; " +
                        "probeQueue=$queueProbe, " +
                        "probeSnapshot=$snapshotProbe, afterSnapshot=[$afterSnapshot], probeFrame=$frameProbe, " +
                        "afterReads=${reads.get()}, afterReadExits=${readExits.get()}, afterReports=${diagnostics.get()}, " +
                        "afterEvents=${lifecycleEvents.takeLast(16)}, $after"
                }.getOrElse { "probeError:${it.javaClass.simpleName}" }
                throw AssertionError("Saved password dialog timed out: $details", timeout)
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
            runCatching { compose.runOnIdle { compose.activity.lifecycle.removeObserver(observer) } }
        }
    }
}
