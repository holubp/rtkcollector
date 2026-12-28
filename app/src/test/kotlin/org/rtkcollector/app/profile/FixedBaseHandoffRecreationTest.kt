package org.rtkcollector.app.profile

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.rtkcollector.app.base.AcceptedBaseCoordinateStore
import org.rtkcollector.app.base.ConfirmedFixedBaseHandoff
import org.rtkcollector.app.base.FixedBaseCommandAction
import org.rtkcollector.app.base.FixedBaseHandoffPlanner
import org.rtkcollector.app.recording.ProcessReceiverConnectionOwnership
import org.rtkcollector.app.recording.RecordingForegroundService
import org.rtkcollector.app.ui.MainActivity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FixedBaseHandoffRecreationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun confirmedBaseHandoffSurvivesActivityRecreationWhileStopStillOwnsReceiver() {
        // This fixture represents a configured app; do not invoke legacy secret-store migration.
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(preferences.edit().putString("profileOwnershipMigrationVersion", "1").commit())
        val store = ProfileStores(context)
        val previous = store.selectedSettingsSetId()
        val uploadId = "recreation-upload"
        store.saveNtripCasterUploadProfiles(listOf(NtripCasterUploadProfile(
            uploadId, "Casting", host = "caster.invalid", mountpoint = "BASE",
            secretId = ntripCasterUploadSecretId(uploadId),
        )))
        val upload = store.ntripCasterUploadProfiles().single { it.id == uploadId }
        val sets = store.settingsSets()
        val commands = store.commandProfiles()
        val candidate = FixedBaseHandoffPlanner.eligibleSettingsSets(sets, commands, ProfileDeviceFilter.UM980).single()
        val coordinate = modelTestBaseCoordinate().copy(sourceSessionId = "temporary-session")
        val pending = ConfirmedFixedBaseHandoffStore(context, store)
        val targetId = "recreated-base-set"
        val encoded = pending.stage(ConfirmedFixedBaseHandoff.capture(
            "temporary-session", ProfileDeviceFilter.UM980, candidate, coordinate, targetId, "recreated-base-command",
            FixedBaseCommandAction.COPY_COMMAND, sets, commands, upload,
        ))

        // The STOP fence has retired the setup bridge but not yet released receiver ownership.
        val lease = requireNotNull(ProcessReceiverConnectionOwnership.tryAcquire())
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                compose.onNodeWithText("Fixed-base handoff").assertIsDisplayed()
                scenario.recreate()
                compose.onNodeWithText("Waiting for recording to stop before applying fixed-base settings.").assertIsDisplayed()
                assertEquals(previous, store.selectedSettingsSetId())
                assertEquals(encoded, pending.read())
                lease.close()

                compose.mainClock.advanceTimeBy(1_000)
                compose.waitUntil(5_000) { pending.read() == null }
                assertEquals(targetId, store.selectedSettingsSetId())
                assertEquals("fixed-base", store.selectedWorkflowId())
                assertEquals(coordinate, AcceptedBaseCoordinateStore(context).selectedCoordinate())
                val target = store.settingsSets().single { it.id == targetId }
                val choices = store.activeSelections(target)
                assertEquals(UploadSelection(true, SelectionChoice.profile(uploadId)),
                    choices.uploadSelection ?: choices.transientUploadSelection)
                val revision = store.selectionRevision(targetId)

                scenario.recreate()
                compose.waitForIdle()
                assertEquals(revision, store.selectionRevision(targetId))
                scenario.onActivity { activity ->
                    assertFalse(generateSequence { shadowOf(activity).nextStartedService }
                        .any { it.action == RecordingForegroundService.ACTION_START })
                }
            }
        } finally {
            lease.close()
        }
    }
}
