package org.rtkcollector.app.ui.dashboard

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.app.alarms.AlarmCategory
import org.rtkcollector.app.alarms.AlarmBroadcastSnapshot
import org.rtkcollector.app.alarms.AlarmPresentationStore
import org.rtkcollector.app.alarms.AlarmRow
import org.rtkcollector.app.alarms.AlarmCommand
import org.rtkcollector.app.alarms.AlarmEpisode
import org.rtkcollector.app.alarms.AlarmSettingsSnapshot
import org.rtkcollector.app.alarms.RecordingAlarmPolicy
import org.rtkcollector.app.alarms.TransferDirection
import org.rtkcollector.app.alarms.TransferEvidence
import org.rtkcollector.app.alarms.TransferEvidenceKind
import org.rtkcollector.app.alarms.TransferIncident
import org.rtkcollector.app.alarms.TransferReason
import org.rtkcollector.app.recording.TransferAlarmEvidence
import org.rtkcollector.app.recording.TransferEndpoint
import org.rtkcollector.app.recording.UploadTransferAlarmEvidence
import org.rtkcollector.core.correction.NtripCasterUploadFailureKind
import org.rtkcollector.core.correction.UploadProgress
import org.rtkcollector.core.correction.UploadProgressKind

class AlarmWarningMappingTest {
    @Test fun exactRejectionStaysRetiredAfterQualifiedRecoveryInEitherDirection() {
        val error = DashboardErrorSnapshot("NTRIP", "DEGRADED", "Caster rejected the connection.")
        for (direction in TransferDirection.entries) {
            val generation = 12L
            val proof = TransferIncident(generation, direction, 7)
            val policy = RecordingAlarmPolicy()
            val store = AlarmPresentationStore()
            val warnings = DashboardWarnings()
            val settings = AlarmSettingsSnapshot.defaults().copy(ntripRecoverySeconds = 1)
            policy.accept(AlarmCommand.Begin(generation, settings, 0))
            fun submit(attempt: Long, at: Long, kind: TransferEvidenceKind, reason: TransferReason = TransferReason.NONE,
                incident: TransferIncident? = null): AlarmBroadcastSnapshot {
                val desired = policy.accept(AlarmCommand.Transfer(generation, direction,
                    TransferEvidence(1, attempt, at, kind, reason, incident)))
                return requireNotNull(store.publish(AlarmBroadcastSnapshot(generation,
                    rows = desired.activeEpisodes.map(AlarmRow::fromEpisode))))
            }
            fun resolve(snapshot: AlarmBroadcastSnapshot, diagnostic: TransferIncident?) = mergeTransferErrorWarning(
                alarmWarningRows(snapshot.generation, snapshot.rows, false), error, true, diagnostic,
                snapshot.retiredTransferIncidents)

            val before = submit(1, 0, TransferEvidenceKind.ENABLE)
            val diagnosticFirst = resolve(before, proof).single()
            val raised = submit(1, 100, TransferEvidenceKind.REJECTION, TransferReason.AUTHORIZATION, proof)
            val matched = resolve(raised, proof).single()
            assertEquals(diagnosticFirst.key, matched.key)
            assertNotNull(matched.ackToken)
            assertTrue(WarningAction.Copy in matched.actions)
            warnings.update(listOf(matched))
            warnings.hide(matched.key)

            submit(2, 200, TransferEvidenceKind.RETRY)
            submit(2, 300, TransferEvidenceKind.PAYLOAD)
            val justBeforeRecovery = submit(2, 1_299, TransferEvidenceKind.PAYLOAD)
            assertEquals(matched, resolve(justBeforeRecovery, proof).single())
            assertTrue(justBeforeRecovery.retiredTransferIncidents.isEmpty())
            val recovered = submit(2, 1_300, TransferEvidenceKind.PAYLOAD)
            assertEquals(listOf(proof), recovered.retiredTransferIncidents)
            assertTrue(resolve(recovered, proof).isEmpty())
            warnings.update(resolve(recovered, proof))
            warnings.restoreHidden()
            assertEquals(0, warnings.activeCount)
            assertEquals(0, warnings.hiddenCount)
            // The late diagnostic can arrive after this snapshot even if Home never saw the raised row.
            val replay = requireNotNull(store.update(generation) { it.copy(delivery = "Audio unavailable.") })
            assertTrue(resolve(replay, proof).isEmpty())
            val otherDirection = if (direction == TransferDirection.DOWNLOAD) TransferDirection.UPLOAD else TransferDirection.DOWNLOAD
            for (other in listOf(null, proof.copy(physicalAttempt = 8), proof.copy(physicalAttempt = 6),
                proof.copy(generation = 11), proof.copy(direction = otherDirection))) {
                val standalone = resolve(replay, other).single()
                assertEquals(error.message, standalone.detail)
                assertNull(standalone.ackToken)
                assertTrue(WarningAction.Copy in standalone.actions)
            }
        }
    }

    @Test fun exactPhysicalRejectionKeepsOneOccurrenceWithDiagnosticCopyAndExactAck() {
        val endpoint = TransferEndpoint("private-caster.example", 2101, "PRIVATE")
        val error = DashboardErrorSnapshot("NTRIP", "DEGRADED", "HTTP 403 Forbidden: " + "diagnostic evidence ".repeat(20))
        val policy = RecordingAlarmPolicy()
        val generation = 12L
        val settings = AlarmSettingsSnapshot.defaults()
        val download = TransferAlarmEvidence()
        val upload = UploadTransferAlarmEvidence(endpoint) { 0 }
        policy.accept(AlarmCommand.Begin(generation, settings, 0))
        val intake = TransferIncident(generation, TransferDirection.DOWNLOAD, 7)
        val output = TransferIncident(generation, TransferDirection.UPLOAD, 7)
        fun apply(direction: TransferDirection, events: List<TransferEvidence>) {
            events.forEach { policy.accept(AlarmCommand.Transfer(generation, direction, it)) }
        }
        apply(intake.direction, download.committed(endpoint, 1, 0, currentDial = 7))
        apply(intake.direction, download.physical(1, 7, 1, TransferEvidenceKind.REJECTION,
            TransferReason.AUTHORIZATION, intake))
        apply(output.direction, upload.started())
        apply(output.direction, upload.observe(UploadProgress(7, UploadProgressKind.DIALING, 1_000_000), generation))
        apply(output.direction, upload.observe(UploadProgress(7, UploadProgressKind.REJECTION, 2_000_000,
            NtripCasterUploadFailureKind.AUTHORIZATION_FAILED), generation))
        val desired = policy.accept(AlarmCommand.Tick(generation, 2))
        fun map(episodes: List<AlarmEpisode>) =
            alarmWarningRows(generation, episodes.map(AlarmRow::fromEpisode), false)
        val alarms = map(desired.visibleEpisodes)
        assertEquals(setOf(intake, output), alarms.map { it.failureIncident }.toSet())
        assertTrue(alarms.none { "private-caster" in it.key.source || "private-caster" in it.ackToken.orEmpty() })
        for (proof in listOf(intake, output)) {
            val standalone = mergeTransferErrorWarning(emptyList(), error, true, proof).single()
            val matched = mergeTransferErrorWarning(alarms, error, true, proof)
            assertEquals(2, matched.size)
            val merged = matched.single { it.failureIncident == proof }
            assertEquals(standalone.key, merged.key)
            assertEquals(listOfNotNull(alarms.single { it.failureIncident == proof }.detail, error.message)
                .joinToString(" · "), merged.detail)
            assertEquals(setOf(WarningAction.Ack, WarningAction.Copy, WarningAction.Hide), merged.actions.toSet())
            assertEquals(alarms.single { it.failureIncident == proof }.ackToken, merged.ackToken)
            assertFalse(WarningAction.Copy in matched.single { it.failureIncident != proof }.actions)
            // Either broadcast may arrive first, and a live alarm keeps the reason past standalone error expiry.
            assertEquals(merged, mergeTransferErrorWarning(alarms, error, false, proof).single { it.key == merged.key })
            val visibility = DashboardWarnings()
            for (first in listOf(standalone, alarms.single { it.failureIncident == proof })) {
                visibility.update(listOf(first))
                visibility.hide(first.key)
                visibility.update(listOf(merged))
                assertEquals(1, visibility.hiddenCount)
                assertTrue(visibility.visible.isEmpty())
                visibility.restoreHidden()
                assertEquals(merged, visibility.visible.single())
            }
        }
        val acknowledged = policy.accept(AlarmCommand.Acknowledge(generation,
            setOf(desired.visibleEpisodes.single { it.failureIncident == intake }.id), nowElapsedMillis = 3))
        val matchedAfterAck = mergeTransferErrorWarning(map(acknowledged.visibleEpisodes), error, true, intake)
        val acknowledgedRow = matchedAfterAck.single { it.failureIncident == intake }
        assertEquals(setOf(WarningAction.Copy, WarningAction.Hide), acknowledgedRow.actions.toSet())
        assertTrue(WarningAction.Ack in matchedAfterAck.single { it.failureIncident == output }.actions)
    }

    @Test fun unrelatedSameTextAttemptDirectionOrGenerationNeverMerges() {
        val proof = TransferIncident(12, TransferDirection.DOWNLOAD, 7)
        val row = AlarmRow("DOWNLOAD_START_FAILED|3", AlarmCategory.DOWNLOAD_START_FAILED, "Same text",
            false, false, false, failureIncident = proof)
        val warnings = alarmWarningRows(12, listOf(row), false)
        val error = DashboardErrorSnapshot("NTRIP", "DEGRADED", "Same text")
        for (other in listOf(null, proof.copy(physicalAttempt = 8), proof.copy(direction = TransferDirection.UPLOAD),
            proof.copy(generation = 11))) {
            val separate = mergeTransferErrorWarning(warnings, error, true, other)
            assertEquals(2, separate.size)
            assertNotEquals(separate[0].key, separate[1].key)
            assertEquals(warnings.single(), separate.single { it.ackToken != null })
        }
        assertEquals(2, mergeTransferErrorWarning(alarmWarningRows(13, listOf(row), false), error, true, proof).size)
        assertEquals(2, mergeTransferErrorWarning(warnings, error.copy(category = "USB"), true, proof).size)
    }

    @Test fun savingLatchKeepsItsKeyAndActionsAcrossSnapshotOrdering() {
        val row = AlarmRow("RECORDING_INTERRUPTED|3", AlarmCategory.RECORDING_INTERRUPTED,
            "Recording interrupted", false, false, false, solutionSaving = true)
        val alarm = alarmWarningRows(12, listOf(row), false).single()
        val files = listOf("rtklib-solution.pos")
        val dashboardFirst = mergeSolutionSavingWarning(emptyList(), 12, true, files).single()
        val merged = mergeSolutionSavingWarning(listOf(alarm), 12, true, files).single()
        assertEquals(dashboardFirst.key, merged.key)
        assertEquals(alarm.key, merged.key)
        assertEquals(alarm.ackToken, merged.ackToken)
        assertEquals(listOf(WarningAction.Ack, WarningAction.Hide), merged.actions)
        assertTrue(merged.pinned)
        assertEquals("Not saving: rtklib-solution.pos", merged.detail)

        assertEquals(2, mergeSolutionSavingWarning(listOf(alarm), 13, true, files).size)
        val unrelated = alarmWarningRows(12, listOf(row.copy(solutionSaving = false)), false).single()
        assertEquals(2, mergeSolutionSavingWarning(listOf(unrelated), 12, true, files).size)
        val warnings = DashboardWarnings()
        warnings.update(listOf(dashboardFirst))
        warnings.hide(dashboardFirst.key)
        warnings.update(listOf(merged))
        assertFalse(warnings.visible.single().detailsExpanded)
        assertTrue(WarningAction.Ack in warnings.visible.single().actions)
    }

    @Test fun acknowledgementDoesNotChangeOccurrenceAndOnlyUnacknowledgedHasAck() {
        val row = AlarmRow("CONNECTION_LOST|4", AlarmCategory.CONNECTION_LOST, "Receiver disconnected", false, false, false)
        val before = alarmWarningRows(12, listOf(row), false).single()
        val after = alarmWarningRows(12, listOf(row.copy(acknowledged = true)), false).single()
        assertEquals(before.key, after.key)
        assertEquals(row.token, before.ackToken)
        assertTrue(WarningAction.Ack in before.actions)
        assertFalse(WarningAction.Ack in after.actions)
        assertTrue(WarningAction.Hide in after.actions)
        assertNotEquals(before.key, alarmWarningRows(12, listOf(row.copy(token = "CONNECTION_LOST|5")), false).single().key)
    }

    @Test fun terminalHasIndependentStopAndPinnedHide() {
        val row = AlarmRow("RECORDING_INTERRUPTED|3", AlarmCategory.RECORDING_INTERRUPTED, "Recording interrupted", false, false, true)
        val warning = alarmWarningRows(7, listOf(row), true).single()
        assertTrue(warning.pinned)
        assertTrue(WarningAction.Stop in warning.actions)
        assertTrue(WarningAction.Hide in warning.actions)
    }
}
