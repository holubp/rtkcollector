package org.rtkcollector.app.base

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.rtkcollector.app.profile.ActiveSetupOptionKey
import org.rtkcollector.app.profile.ActiveSetupSelections
import org.rtkcollector.app.profile.CommandProfile
import org.rtkcollector.app.profile.NtripCasterUploadProfile
import org.rtkcollector.app.profile.ProfileDeviceFilter
import org.rtkcollector.app.profile.ProfileReference
import org.rtkcollector.app.profile.RecordingSettingsSet
import org.rtkcollector.app.profile.SelectionChoice
import org.rtkcollector.app.profile.UploadSelection
import org.rtkcollector.app.profile.modelTestBaseCoordinate

class ConfirmedFixedBaseHandoffTest {
    private val command = CommandProfile("base", "Base", "um980", runtimeScript = "MODE BASE 49 15 707")
    private val set = RecordingSettingsSet.builtInFixedBase()
        .copy(commandProfileRef = ProfileReference(command.id, command.name))
    private val candidate = FixedBaseHandoffPlanner.eligibleSettingsSets(
        listOf(set), listOf(command), ProfileDeviceFilter.UM980).single()
    private val coordinate = modelTestBaseCoordinate().copy(sourceSessionId = "temporary-session")
    private val upload = NtripCasterUploadProfile("uplink", "Casting", host = "caster.invalid",
        mountpoint = "BASE", username = "private-user", secretId = "private-secret-ref")

    private fun confirmed() = ConfirmedFixedBaseHandoff.capture(
        "temporary-session", ProfileDeviceFilter.UM980, candidate, coordinate, "new-set", "new-command",
        FixedBaseCommandAction.COPY_COMMAND, upload,
    )

    @Test
    fun `recreated controller stops only the confirmed session and publishes the same next Start plan`() {
        val saved = confirmed().encode()
        assertFalse(saved.contains(upload.host))
        assertFalse(saved.contains(upload.username))
        assertFalse(saved.contains(upload.secretId))
        assertFalse(saved.contains(command.runtimeScript))
        val restored = ConfirmedFixedBaseHandoff.decode(saved)
        assertEquals(confirmed(), restored)

        assertEquals(FixedBaseRecoveryAction.STOP_CONFIRMED_SESSION, restored.recoveryAction("temporary-session", true))
        assertEquals(FixedBaseRecoveryAction.WAIT, restored.recoveryAction(null, true))
        assertEquals(FixedBaseRecoveryAction.SUPERSEDED, restored.recoveryAction("other-session", true))
        // No recovery action starts anything; idle recovery only prepares configuration for the explicit Start.
        assertEquals(FixedBaseRecoveryAction.PUBLISH_NEXT_START, restored.recoveryAction(null, false))
        val plan = restored.prepare(candidate, listOf(set), listOf(command), listOf(upload))
        assertEquals(coordinate, plan.coordinate)
        assertEquals("new-set", plan.targetSet.id)
        assertEquals("new-command", plan.targetSet.commandProfileRef.id)
        assertEquals(upload, plan.handoffUpload)
        assertEquals(upload.id, (plan.selections.uploadSelection ?: plan.selections.transientUploadSelection)?.profile?.profileId)
    }

    @Test
    fun `recovery does not silently substitute an edited upload or command`() {
        val restored = ConfirmedFixedBaseHandoff.decode(confirmed().encode())
        assertThrows(IllegalArgumentException::class.java) {
            restored.prepare(candidate, listOf(set), listOf(command), listOf(upload.copy(host = "other.invalid")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            restored.prepare(candidate, listOf(set), listOf(command.copy(name = "Changed")), listOf(upload))
        }
    }

    @Test
    fun `older pending request cannot publish without the new confirmation evidence`() {
        val older = JSONObject(confirmed().encode()).put("version", 1)
        assertThrows(IllegalArgumentException::class.java) {
            ConfirmedFixedBaseHandoff.decode(older.toString())
        }
    }

    @Test
    fun `ordinary handoff preserves an unrelated target upload edit`() {
        val editable = set.copy(isProtected = false)
        val target = FixedBaseHandoffPlanner.eligibleSettingsSets(
            listOf(editable), listOf(command), ProfileDeviceFilter.UM980).single()
        val pending = ConfirmedFixedBaseHandoff.capture(
            "temporary-session", ProfileDeviceFilter.UM980, target, coordinate, editable.id, "new-command",
            FixedBaseCommandAction.COPY_COMMAND, upload = null,
        )
        val uploadChoice = UploadSelection(true, SelectionChoice.profile("target-upload"))
        val plan = pending.prepare(target, listOf(editable), listOf(command), emptyList(),
            ActiveSetupSelections(editable.id, uploadSelection = uploadChoice))
        assertEquals(uploadChoice, plan.selections.uploadSelection)
    }

    @Test
    fun `recovery merges new unrelated choices but refuses conflicting confirmed fields`() {
        val editable = set.copy(isProtected = false)
        val target = FixedBaseHandoffPlanner.eligibleSettingsSets(
            listOf(editable), listOf(command), ProfileDeviceFilter.UM980).single()
        val before = ActiveSetupSelections(editable.id,
            activeChoices = mapOf(ActiveSetupOptionKey.USB_BAUD to SelectionChoice.profile("usb-at-confirm")),
            rememberedChoices = mapOf(ActiveSetupOptionKey.STORAGE to SelectionChoice.profile("saved-storage")))
        val encoded = ConfirmedFixedBaseHandoff.capture(
            "temporary-session", ProfileDeviceFilter.UM980, target, coordinate, editable.id, "new-command",
            FixedBaseCommandAction.COPY_COMMAND, upload, before,
        ).encode()
        val recovery = ConfirmedFixedBaseHandoff.decode(encoded)
        val latest = before.copy(activeChoices = mapOf(ActiveSetupOptionKey.USB_BAUD to SelectionChoice.profile("new-usb")))
        val unrelated = CommandProfile("unrelated", "Edited during Stop", "um980")
        val commands = listOf(command, unrelated)
        val editedSet = editable.copy(usbBaudProfileRef = ProfileReference("edited-usb-default", "Edited default"))
        val plan = recovery.prepare(target.copy(settingsSet = editedSet), listOf(editedSet), commands, listOf(upload), latest)
        assertEquals(editedSet.usbBaudProfileRef, plan.targetSet.usbBaudProfileRef)
        assertEquals(SelectionChoice.profile("new-usb"), plan.selections.activeChoices[ActiveSetupOptionKey.USB_BAUD])
        assertEquals(before.rememberedChoices[ActiveSetupOptionKey.STORAGE], plan.selections.rememberedChoices[ActiveSetupOptionKey.STORAGE])
        assertEquals(unrelated, plan.commands.single { it.id == unrelated.id })
        assertEquals(latest, plan.priorTargetSelections)
        assertThrows(IllegalArgumentException::class.java) {
            recovery.prepare(target, listOf(editable), commands, listOf(upload),
                latest.copy(uploadSelection = UploadSelection(true, SelectionChoice.profile("other-upload"))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            recovery.prepare(target, listOf(editable), commands, listOf(upload), latest.copy(
                activeChoices = latest.activeChoices + (ActiveSetupOptionKey.BASE_COORDINATE to SelectionChoice.profile("other-base"))))
        }
    }
}
