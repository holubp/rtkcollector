package org.rtkcollector.app.alarms

import android.content.Intent
import android.app.NotificationManager
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.rtkcollector.app.ui.alarms.AlarmUiState
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.NotificationDiagnostics
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.profile.ProfileStores
import org.rtkcollector.app.profile.SettingsSetExportOptions
import org.rtkcollector.app.recording.RecordingForegroundService
import org.rtkcollector.app.ui.dashboard.DashboardErrorSnapshot
import org.rtkcollector.app.ui.dashboard.WarningAction
import org.rtkcollector.app.ui.dashboard.alarmWarningRows
import org.rtkcollector.app.ui.dashboard.dashboardStateFromRecordingIntent
import org.rtkcollector.app.ui.dashboard.errorClipboardText
import org.rtkcollector.app.ui.dashboard.mergeTransferErrorWarning

@RunWith(RobolectricTestRunner::class)
class AlarmPresentationTest {
    @Test fun blockedNotificationPolicyIsReportedOnceUntilItClears() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)!!
        val platform = shadowOf(manager)
        val events = mutableListOf<OperatorDiagnostic>()
        val publisher = AlarmNotificationPublisher(context, NotificationDiagnostics(events::add))
        val episode = AlarmEpisode(AlarmEpisodeId(101, RecordingAlarmEvidence.CONNECTION, 1),
            "Private receiver detail", false)
        val desired = AlarmDesiredState(101, 1, listOf(episode), null, false)
        platform.setNotificationsEnabled(false)
        try {
            publisher.apply(desired) { false }
            assertTrue(events.isEmpty())
            publisher.apply(desired) { true }
            publisher.apply(desired.copy(revision = 2)) { true }
            assertEquals(1, events.size)
            platform.setNotificationsEnabled(true)
            publisher.apply(desired.copy(revision = 3)) { true }
            platform.setNotificationsEnabled(false)
            publisher.apply(desired.copy(revision = 4)) { true }
            assertEquals(2, events.size)
            for (event in events) {
                assertEquals(DiagnosticCode.ALARM_NOTIFICATIONS_BLOCKED, event.code)
                assertEquals("PERMISSION", event.cause.name)
                assertFalse(event.toRecord().toJsonLine().contains("Private receiver detail"))
            }
        } finally {
            platform.setNotificationsEnabled(true)
        }
    }

    @Test fun noSavedPositionsNotificationNeverClaimsRecordingContinues() {
        val context = RuntimeEnvironment.getApplication()
        val policy = RecordingAlarmPolicy()
        policy.accept(AlarmCommand.Begin(12, AlarmSettingsSnapshot.defaults(), 0))
        val saving = policy.accept(AlarmCommand.CauseRaised(12, RecordingAlarmEvidence.SOLUTION_SAVING,
            "Private storage details not for a notification", 1))
        AlarmNotificationPublisher(context).apply(saving) { true }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = manager.activeNotifications.single {
            it.id == AlarmNotificationPublisher.notificationId(AlarmCategory.RECORDING_INTERRUPTED)
        }.notification
        assertEquals("Recording failed: no positions are being saved",
            notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString())
        assertFalse(notification.extras.toString().contains("Private storage details"))
    }

    @Test fun customPhraseNeverExportedOrPublished() {
        val context = RuntimeEnvironment.getApplication()
        val store = AlarmSettingsStore(context)
        val prior = store.read()
        val canary = "Private spoken alarm fixture 3c1f."
        val category = AlarmCategory.CONNECTION_LOST
        val configured = prior.copy(categories = prior.categories + (category to prior.categories.getValue(category)
            .copy(speech = true, warningText = canary, recoveryText = canary)))
        try {
            store.write(configured)
            val policy = RecordingAlarmPolicy()
            policy.accept(AlarmCommand.Begin(7, store.read(), 0))
            val desired = policy.accept(AlarmCommand.CauseRaised(7, RecordingAlarmEvidence.CONNECTION, "Receiver lost", 1))
            val phrase = desired.cues.single { it.id.phase == CuePhase.WARNING }.material as AlarmCueMaterial.Phrase
            assertEquals(canary, phrase.text)
            assertFalse(desired.toString().contains(canary))
            val backup = ProfileStores(context).buildCommittedBackup(SettingsSetExportOptions())
            assertFalse(backup.toJson().toString().contains(canary))
            val snapshot = AlarmBroadcastSnapshot(generation = 7, rows = desired.activeEpisodes.map(AlarmRow::fromEpisode))
            val broadcast = Intent().putAlarmSnapshot(snapshot)
            assertFalse(broadcast.extras.toString().contains(canary))
            assertFalse(AlarmUiState.fromIntent(broadcast).toString().contains(canary))
            val publisher = AlarmNotificationPublisher(context)
            publisher.apply(desired) { true }
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val row = manager.activeNotifications.single { it.id == AlarmNotificationPublisher.notificationId(category) }
            assertFalse(row.notification.extras.toString().contains(canary))
            assertTrue(row.notification.actions.none { it.title.toString().contains(canary) })
        } finally {
            store.write(prior)
        }
    }

    @Test fun liveAndReplayUseIdenticalTypedPayloadWithoutPrivateDetails() {
        val episode = AlarmEpisode(AlarmEpisodeId(7, AlarmCauseKey(AlarmCategory.DOWNLOAD_INTERRUPTED,
            "private component", "private code"), 4), "private supplied phrase", false,
            failureIncident = TransferIncident(7, TransferDirection.DOWNLOAD, 23))
        val row = AlarmRow.fromEpisode(episode)
        val saving = AlarmRow.fromEpisode(AlarmEpisode(
            AlarmEpisodeId(7, RecordingAlarmEvidence.SOLUTION_SAVING, 5), "private file path", false))
        val unrelated = AlarmRow.fromEpisode(AlarmEpisode(
            AlarmEpisodeId(7, RecordingAlarmEvidence.STORAGE, 6), "private storage details", false))
        val rows = listOf(row, saving, unrelated)
        val snapshot = AlarmBroadcastSnapshot(generation = 7, presentationRevision = 3, rows = rows)
        val live = AlarmUiState.fromIntent(Intent().putAlarmSnapshot(snapshot))
        val replay = AlarmUiState.fromIntent(Intent().putAlarmSnapshot(snapshot))
        assertEquals(live, replay)
        assertEquals(rows, live.rows)
        assertEquals(listOf(saving), live.rows.filter { it.solutionSaving })
        assertEquals(3L, live.presentationRevision)
        assertFalse(row.toString().contains("private"))
    }

    @Test fun receiverFaultUpdatesPublicDetailWithoutChangingTheAckTarget() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val publisher = AlarmNotificationPublisher(context)
        val id = AlarmEpisodeId(71, RecordingAlarmEvidence.CONNECTION, 1)
        val category = id.cause.category
        val warnings = ReceiverFault.entries.mapIndexed { index, fault ->
            val episode = AlarmEpisode(id, "private receiver detail", false, receiverFault = fault)
            val wire = Intent().putAlarmSnapshot(AlarmBroadcastSnapshot(id.generation,
                rows = listOf(AlarmRow.fromEpisode(episode))))
            val decoded = wire.readAlarmSnapshot()
            val warning = alarmWarningRows(decoded.generation, decoded.rows, decoded.terminalPending).single()
            assertEquals(fault, decoded.rows.single().receiverFault)
            assertEquals(fault.safeDetail, warning.detail)
            assertFalse(wire.extras.toString().contains("private receiver detail"))

            publisher.apply(AlarmDesiredState(id.generation, index + 1L, listOf(episode), null, false)) { true }
            val posted = manager.activeNotifications.single { it.id == AlarmNotificationPublisher.notificationId(category) }
            assertEquals("alarm-71-1", posted.tag)
            assertEquals(fault.safeDetail, posted.notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
            val action = shadowOf(posted.notification.actions.single().actionIntent).savedIntent
            assertEquals(AlarmActions.token(id), action.getStringExtra(AlarmActions.TOKEN))
            warning
        }
        assertEquals(warnings.first().key, warnings.last().key)
        assertEquals(warnings.first().ackToken, warnings.last().ackToken)
    }

    @Test fun dashboardAndAlarmWireProofGiveOneCopyableWarningWithoutShippingReasonOnAlarmLane() {
        val proof = TransferIncident(7, TransferDirection.DOWNLOAD, 23)
        val reason = "HTTP 403 Forbidden: token=<redacted>; access not granted"
        val episode = AlarmEpisode(AlarmEpisodeId(7, AlarmCauseKey(AlarmCategory.DOWNLOAD_START_FAILED,
            "NTRIP", "23"), 4), reason, false, failureIncident = proof)
        val alarmWire = Intent().putAlarmSnapshot(AlarmBroadcastSnapshot(generation = 7,
            rows = listOf(AlarmRow.fromEpisode(episode))))
        assertFalse(alarmWire.extras.toString().contains("access not granted"))
        val decoded = alarmWire.readAlarmSnapshot()
        val alarms = alarmWarningRows(decoded.generation, decoded.rows, decoded.terminalPending)
        val dashboard = dashboardStateFromRecordingIntent(Intent()
            .putExtra(RecordingForegroundService.EXTRA_STATE_RUNNING, true)
            .putExtra(RecordingForegroundService.EXTRA_STATE_ERROR_CATEGORY, "NTRIP")
            .putExtra(RecordingForegroundService.EXTRA_STATE_ERROR_SEVERITY, "DEGRADED")
            .putExtra(RecordingForegroundService.EXTRA_STATE_ERROR, reason)
            .putExtra(RecordingForegroundService.EXTRA_STATE_ERROR_TRANSFER_INCIDENT, proof.toWire()))
        val error = DashboardErrorSnapshot(dashboard.errorCategory, dashboard.errorSeverity, dashboard.lastError)
        val merged = mergeTransferErrorWarning(alarms, error, true, dashboard.errorTransferIncident).single()
        assertEquals(reason, merged.detail)
        assertEquals("NTRIP: $reason", dashboard.errorClipboardText())
        assertEquals(AlarmActions.token(episode.id), merged.ackToken)
        assertTrue(WarningAction.Copy in merged.actions)
    }

    @Test fun acknowledgementPreservesNonfatalRowAndOtherAudio() {
        val policy = RecordingAlarmPolicy()
        policy.accept(AlarmCommand.Begin(9, AlarmSettingsSnapshot.defaults(), 0))
        val receiver = AlarmCauseKey(AlarmCategory.CONNECTION_LOST, "receiver", "lost")
        val download = AlarmCauseKey(AlarmCategory.DOWNLOAD_INTERRUPTED, "download", "lost")
        policy.accept(AlarmCommand.CauseRaised(9, receiver, "private", 1))
        val state = policy.accept(AlarmCommand.CauseRaised(9, download, "private", 2))
        val downloadId = state.activeEpisodes.single { it.id.cause == download }.id
        val acknowledged = policy.accept(AlarmCommand.Acknowledge(9, setOf(downloadId), 3))
        assertTrue(acknowledged.activeEpisodes.single { it.id == downloadId }.acknowledged)
        assertEquals(receiver, acknowledged.audio?.episodeId?.cause)
    }

    @Test fun stalePresentationRevisionCannotReplaceDeliveryUpdate() {
        val newer = AlarmUiState(generation = 2, presentationRevision = 5, delivery = "Alarm audio delivery unavailable.")
        assertEquals(newer, newer.accept(AlarmUiState(generation = 2, presentationRevision = 4)))
    }

    @Test fun replayOfRetirementIsSufficientAndAnOlderRaiseCannotUndoIt() {
        val store = AlarmPresentationStore()
        val generation = 7L
        val down = TransferIncident(generation, TransferDirection.DOWNLOAD, 23)
        val up = TransferIncident(generation, TransferDirection.UPLOAD, 23)
        val rows = listOf(
            AlarmRow("DOWNLOAD_START_FAILED|1", AlarmCategory.DOWNLOAD_START_FAILED, "secret download detail",
                false, false, false, failureIncident = down),
            AlarmRow("UPLOAD_START_FAILED|2", AlarmCategory.UPLOAD_START_FAILED, "secret upload detail",
                false, false, false, failureIncident = up),
        )
        val raised = requireNotNull(store.publish(AlarmBroadcastSnapshot(generation, rows = rows)))
        val partial = requireNotNull(store.publish(AlarmBroadcastSnapshot(generation, rows = rows.drop(1))))
        assertEquals(listOf(down), partial.retiredTransferIncidents)
        val error = DashboardErrorSnapshot("NTRIP", "DEGRADED", "Delayed download rejection")
        val remaining = mergeTransferErrorWarning(alarmWarningRows(generation, partial.rows, false), error, true,
            down, partial.retiredTransferIncidents).single()
        assertEquals(up, remaining.failureIncident)
        assertFalse(WarningAction.Copy in remaining.actions)
        val acknowledged = requireNotNull(store.publish(partial.copy(rows = partial.rows.map { it.copy(acknowledged = true) })))
        assertEquals(listOf(down), acknowledged.retiredTransferIncidents)
        store.retire(generation)
        val replay = Intent().putAlarmSnapshot(store.snapshot())
        val ui = AlarmUiState.fromIntent(replay)
        assertEquals(listOf(down, up), ui.retiredTransferIncidents)
        assertEquals(ui, ui.accept(AlarmUiState.fromIntent(Intent().putAlarmSnapshot(raised))))
        assertFalse(replay.extras.toString().contains("secret"))
    }

    @Test fun stalePendingIntentCannotCancelReplacement() {
        val context = RuntimeEnvironment.getApplication()
        val publisher = AlarmNotificationPublisher(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val key = AlarmCauseKey(AlarmCategory.UPLOAD_INTERRUPTED, "private", "private")
        val old = AlarmEpisode(AlarmEpisodeId(900001, key, 1), "private", false)
        val replacement = old.copy(id = old.id.copy(revision = 2))
        publisher.apply(AlarmDesiredState(900001, 1, listOf(old), null, false)) { true }
        val id = AlarmNotificationPublisher.notificationId(key.category)
        val action = manager.activeNotifications.single { it.id == id }.notification.actions.single().actionIntent
        val intent = shadowOf(action).savedIntent
        assertEquals(AlarmActions.token(old.id), intent.getStringExtra(AlarmActions.TOKEN))
        publisher.apply(AlarmDesiredState(900001, 2, listOf(replacement), null, false)) { true }
        publisher.cancelAcknowledged(requireNotNull(AlarmNotificationAck.from(intent)))
        assertEquals("alarm-900001-2", manager.activeNotifications.single { it.id == id }.tag)
        assertNull(AlarmNotificationAck.from(Intent(intent).putExtra(AlarmActions.TOKEN, "POSITION_LOST|2")))
        assertEquals("alarm-900001-2", manager.activeNotifications.single { it.id == id }.tag)
    }

    @Test fun encodedRowsAreBounded() {
        val rows = (1L..40L).map { revision -> AlarmRow.fromEpisode(AlarmEpisode(
            AlarmEpisodeId(5, AlarmCauseKey(AlarmCategory.POSITION_LOST, "x", "y"), revision), "secret", false)) }
        assertEquals(32, AlarmUiState.fromIntent(Intent().putAlarmSnapshot(
            AlarmBroadcastSnapshot(generation = 5, rows = rows))).rows.size)
    }

    @Test fun allAlarmCategoriesHaveDistinctChannelsAndIds() {
        assertEquals(AlarmCategory.entries.size, AlarmCategory.entries.map(AlarmNotificationPublisher::channelId).toSet().size)
        assertEquals(AlarmCategory.entries.size, AlarmCategory.entries.map(AlarmNotificationPublisher::notificationId).toSet().size)
    }

    @Test fun homeRowsDoNotDependOnNotificationDelivery() {
        val episode = AlarmEpisode(AlarmEpisodeId(8, AlarmCauseKey(AlarmCategory.DOWNLOAD_START_FAILED,
            "private", "private"), 1), "secret", false)
        val snapshot = AlarmBroadcastSnapshot(generation = 8, presentationRevision = 2,
            delivery = "Alarm notification delivery unavailable.", rows = listOf(AlarmRow.fromEpisode(episode)))
        val home = AlarmUiState.fromIntent(Intent().putAlarmSnapshot(snapshot))
        assertEquals(1, home.rows.size)
        assertTrue(home.hasActions)
        assertEquals(snapshot.delivery, home.delivery)
    }
}
