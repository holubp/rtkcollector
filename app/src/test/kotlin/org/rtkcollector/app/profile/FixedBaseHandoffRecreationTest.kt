package org.rtkcollector.app.profile

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.WindowRecomposerFactory
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import java.io.Closeable
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.rtkcollector.app.base.AcceptedBaseCoordinateStore
import org.rtkcollector.app.base.ConfirmedFixedBaseHandoff
import org.rtkcollector.app.base.FixedBaseCommandAction
import org.rtkcollector.app.base.FixedBaseHandoffPlanner
import org.rtkcollector.app.base.FixedBaseUploadNomination
import org.rtkcollector.app.recording.ProcessReceiverConnectionOwnership
import org.rtkcollector.app.recording.RecordingForegroundService
import org.rtkcollector.app.recording.RecordingSetupBridge
import org.rtkcollector.app.recording.RecordingSetupBridgeTest
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.app.sessions.SessionWriterLease
import org.rtkcollector.app.ui.MainActivity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FixedBaseHandoffRecreationTest {
    @Test
    fun recreatedHandoffWaitsForSolutionAfterReceiverAndLocationRelease() = verifyHandoff(solutionClosesLast = true)

    @Test
    fun recreatedHandoffWaitsForReceiverAfterSolutionAndLocationRelease() = verifyHandoff(solutionClosesLast = false)

    private fun verifyHandoff(solutionClosesLast: Boolean) = withLifecycleFrameClock {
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
        val template = RecordingSettingsSet.builtInFixedBase()
        val editableCommand = store.commandProfiles().single { it.id == template.commandProfileRef.id }
            .copyProfile("editable-test-base-command", "Editable base test commands")
        store.saveCommandProfiles(store.commandProfiles() + editableCommand)
        val targetId = "recreated-base-set"
        val originalSet = template.copy(id = targetId, name = "Editable fixed base", isProtected = false,
            commandProfileRef = ProfileReference(editableCommand.id, editableCommand.name),
            optionPolicies = template.optionPolicies.withPolicy(ActiveSetupOptionKey.STORAGE,
                SettingsSetOptionPolicy.CHOOSE_ONCE_REMEMBER))
        store.saveSettingsSets(store.settingsSets() + originalSet)
        store.saveUsbBaudProfiles(store.usbBaudProfiles() + listOf(
            UsbBaudProfile("base-first-usb", "First adapter"), UsbBaudProfile("base-next-usb", "Next adapter"),
        ))
        store.saveStorageProfiles(store.storageProfiles() + StorageProfile("base-storage", "Base storage"))
        val before = ActiveSetupSelections(targetId)
            .choose(originalSet, ActiveSetupOptionKey.USB_BAUD, SelectionChoice.profile("base-first-usb"))
            .choose(originalSet, ActiveSetupOptionKey.STORAGE, SelectionChoice.profile("base-storage"))
        store.saveActiveSelections(before)
        val sets = store.settingsSets()
        val commands = store.commandProfiles()
        val candidate = FixedBaseHandoffPlanner.eligibleSettingsSets(sets, commands, ProfileDeviceFilter.UM980)
            .single { it.settingsSet.id == targetId }
        assertFalse(candidate.requiresDerivedSettingsSet)
        val sessionId = UUID.randomUUID().toString()
        val coordinate = modelTestBaseCoordinate().copy(sourceSessionId = sessionId)
        val pending = ConfirmedFixedBaseHandoffStore(context, store)
        val encoded = pending.stage(ConfirmedFixedBaseHandoff.capture(
            sessionId, ProfileDeviceFilter.UM980, candidate, coordinate, targetId, "recreated-base-command",
            FixedBaseCommandAction.COPY_COMMAND, upload, before,
        ))

        // The shadow captures the real Activity request; the test controls when the service fences and releases.
        val fixture = RecordingSetupBridgeTest.snapshot()
        val snapshot = fixture.copy(sessionId = sessionId, config = fixture.config.copy(workflowId = "base-calibration",
            modeCommands = listOf("MODE ROVER SURVEY"), defersUploadToFixedBase = true))
        val lease = requireNotNull(ProcessReceiverConnectionOwnership.tryAcquire())
        val location = context.filesDir.resolve("recreation-recording").absolutePath
        val started = mutableListOf<Intent>()
        val shadow = shadowOf(context)
        fun drainServiceRequests() { started += generateSequence { shadow.nextStartedService }.toList() }
        var solutionLease: Closeable? = null
        var diagnosticLease: Closeable? = null
        try {
            ActiveRecordingSessionRegistry.activate(location)
            SessionWriterLease(ActiveRecordingSessionRegistry.retainWriter(location)).use { writer ->
                val solution = writer.retain().also { solutionLease = it }
                diagnosticLease = writer.retainDiagnostics()
                requireNotNull(RecordingSetupBridge.acceptStart(RecordingSetupBridge.stageStart(
                    snapshot, deferredUpload = FixedBaseUploadNomination.of(upload),
                )))
                Robolectric.buildActivity(MainActivity::class.java).use { controller ->
                    controller.setup()
                    layoutActivityContent(controller.get())
                    driveMainUntil({
                        "the original Activity must query and dispatch its session-bound Stop; got ${started.map { it.action }}"
                    }) {
                        drainServiceRequests()
                        started.any { it.action == RecordingForegroundService.ACTION_QUERY } &&
                            started.any { it.action == RecordingForegroundService.ACTION_STOP }
                    }
                    val expected = RecordingForegroundService.fixedBaseStopIntent(context, sessionId)
                    val actual = started.single { it.action == RecordingForegroundService.ACTION_STOP }
                    requireNotNull(expected.extras).keySet().forEach { key ->
                        assertEquals(expected.getStringExtra(key), actual.getStringExtra(key))
                    }
                    RecordingSetupBridge.stop(sessionId)
                    drainServiceRequests()
                    val first = controller.get()
                    val queries = started.count { it.action == RecordingForegroundService.ACTION_QUERY }
                    controller.recreate()
                    layoutActivityContent(controller.get())
                    driveMainUntil("the replacement Activity must query state with Stop cleanup still owned") {
                        drainServiceRequests()
                        started.count { it.action == RecordingForegroundService.ACTION_QUERY } > queries
                    }
                    assertFalse(first === controller.get())
                    assertTrue(ProcessReceiverConnectionOwnership.isOwned)
                    assertTrue(ActiveRecordingSessionRegistry.isActive(location))
                    assertEquals(previous, store.selectedSettingsSetId())
                    assertEquals(encoded, pending.read())

                    // This unrelated choice must be merged, not reset or treated as a confirmation conflict.
                    val latest = before.choose(originalSet, ActiveSetupOptionKey.USB_BAUD, SelectionChoice.profile("base-next-usb"))
                    store.saveActiveSelections(latest)
                    val otherRevision = store.selectionRevision(previous)
                    writer.close()
                    ActiveRecordingSessionRegistry.deactivate(location)
                    if (solutionClosesLast) lease.close() else solution.close()
                    assertFalse(ActiveRecordingSessionRegistry.isAnyActive())
                    assertEquals(!solutionClosesLast, ProcessReceiverConnectionOwnership.isOwned)
                    assertEquals(solutionClosesLast, ActiveRecordingSessionRegistry.hasStartBlockingOwnership())
                    assertFalse("published while the last non-diagnostic owner was still held",
                        driveMain(500) { pending.read() != encoded })
                    assertEquals(encoded, pending.read())
                    if (solutionClosesLast) solution.close() else lease.close()

                    driveMainUntil("the replacement Activity must publish and consume the confirmed handoff") { pending.read() == null }
                    assertThrows(IllegalArgumentException::class.java) {
                        ActiveRecordingSessionRegistry.requireInactive(location, "share")
                    }
                    assertEquals(targetId, store.selectedSettingsSetId())
                    assertEquals("fixed-base", store.selectedWorkflowId())
                    assertEquals(coordinate, AcceptedBaseCoordinateStore(context).selectedCoordinate())
                    val target = store.settingsSets().single { it.id == targetId }
                    val choices = store.activeSelections(target)
                    assertEquals(UploadSelection(true, SelectionChoice.profile(uploadId)),
                        choices.uploadSelection ?: choices.transientUploadSelection)
                    assertEquals(latest.activeChoices[ActiveSetupOptionKey.USB_BAUD], choices.activeChoices[ActiveSetupOptionKey.USB_BAUD])
                    assertEquals(latest.rememberedChoices[ActiveSetupOptionKey.STORAGE], choices.rememberedChoices[ActiveSetupOptionKey.STORAGE])
                    assertEquals(otherRevision, store.selectionRevision(previous))
                    val revision = store.selectionRevision(targetId)

                    drainServiceRequests()
                    val subsequentQueries = started.count { it.action == RecordingForegroundService.ACTION_QUERY }
                    controller.recreate()
                    layoutActivityContent(controller.get())
                    driveMainUntil("the later Activity must reload the published setup") {
                        drainServiceRequests()
                        started.count { it.action == RecordingForegroundService.ACTION_QUERY } > subsequentQueries
                    }
                    assertEquals(revision, store.selectionRevision(targetId))
                    assertEquals(1, started.count { it.action == RecordingForegroundService.ACTION_STOP })
                    assertFalse(started.any { it.action == RecordingForegroundService.ACTION_START })
                }
            }
        } finally {
            RecordingSetupBridge.stop(sessionId)
            ActiveRecordingSessionRegistry.deactivate(location)
            lease.close()
            solutionLease?.close()
            diagnosticLease?.close()
        }
    }

    private fun driveMainUntil(message: String, condition: () -> Boolean) {
        driveMainUntil({ message }, condition)
    }

    private fun driveMainUntil(message: () -> String, condition: () -> Boolean) {
        val matched = driveMain(5_000, condition)
        assertTrue(message(), matched)
    }

    private fun layoutActivityContent(activity: MainActivity) {
        // Drive the attached Compose root without relying on a Robolectric window traversal.
        val content = activity.findViewById<View>(android.R.id.content)
        val metrics = activity.resources.displayMetrics
        val width = View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY)
        content.measure(width, height)
        content.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

    @OptIn(InternalComposeUiApi::class)
    private fun withLifecycleFrameClock(block: () -> Unit) {
        // A per-test dispatcher avoids a cached Compose dispatcher whose callbacks
        // Robolectric can clear when it resets the Choreographer between tests.
        val frameClock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                delay(16)
                return onFrame(SystemClock.elapsedRealtimeNanos())
            }
        }
        WindowRecomposerPolicy.withFactory(WindowRecomposerFactory { view ->
            view.createLifecycleAwareWindowRecomposer(Dispatchers.Main.immediate + frameClock)
        }, block)
    }

    private fun driveMain(durationMillis: Long, condition: () -> Boolean): Boolean {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + Duration.ofMillis(durationMillis).toNanos()
        do {
            main.idleFor(Duration.ofMillis(16))
            if (condition()) return true
            // Compose's coroutine Delay may run on the real-time executor, not the shadow clock.
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        return condition()
    }
}
