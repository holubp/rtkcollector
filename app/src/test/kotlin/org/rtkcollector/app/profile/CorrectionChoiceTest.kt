package org.rtkcollector.app.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CorrectionChoiceTest {
    @Test
    fun `temporary station survives restore and remaps only its caster owner`() {
        val temporary = CorrectionChoice.temporary(StationKey("caster", "Tubo"), 49.2, 16.4)
        val decoded = CorrectionChoice.temporaryFromJson(temporary.temporaryJson())
        assertEquals(temporary, decoded)
        val remapped = decoded.remapCaster("imported-caster")
        val caster = NtripCasterProfile("imported-caster", "New caster", host = "example.invalid")
        assertEquals(StationKey(caster.id, "Tubo"), remapped.key)
        assertEquals(decoded.source.id, remapped.source.id)
        assertEquals(16.4, resolveChoice(remapped, caster, caster.id).baseLonDeg)
        assertThrows(IllegalArgumentException::class.java) { resolveChoice(decoded, caster, null) }
        assertThrows(IllegalArgumentException::class.java) { resolveChoice(remapped, caster, "other-account") }
        assertThrows(IllegalArgumentException::class.java) {
            CorrectionChoice.temporaryFromJson(temporary.temporaryJson().put("ggaUploadPolicy", "CURRENT_POSITION"))
        }
    }

    @Test
    fun `same station can reuse an existing save only with the same owner case and policy`() {
        val choice = CorrectionChoice.temporary(StationKey("owner", "TUBO"), null, null)
        val saved = choice.source.copy(id = "saved-one", name = "Preferred station")
        assertTrue(choice.matchesSavedPolicy(saved))
        assertFalse(choice.matchesSavedPolicy(saved.copy(casterProfileId = "second-account")))
        assertFalse(choice.matchesSavedPolicy(saved.copy(mountpoint = "tubo")))
        assertFalse(choice.matchesSavedPolicy(saved.copy(ggaUploadPolicy = "CURRENT_POSITION")))
        assertFalse(choice.matchesSavedPolicy(saved.copy(baseLatDeg = 49.2, baseLonDeg = 16.4)))
        assertThrows(IllegalArgumentException::class.java) { StationKey("owner", "TUBO/OTHER") }
    }

    @Test
    fun `temporary choices project through their caster without inserting a profile reference`() {
        val set = RecordingSettingsSet.builtInRoverNtrip()
        val caster = NtripCasterProfile("owner", "Managed caster", host = "example.invalid")
        val graph = ActiveSetupProfileGraph(
            commandProfiles = ProfileStores.defaultCommandProfilesForTests(),
            usbBaudProfiles = listOf(UsbBaudProfile(set.usbBaudProfileRef.id, "Baud")),
            ntripCasterProfiles = listOf(caster),
            recordingOutputProfiles = listOf(RecordingPolicyProfile(set.recordingOutputProfileRef.id, "Outputs")),
            storageProfiles = listOf(StorageProfile(set.storageProfileRef.id, "Storage")),
        )
        val choice = CorrectionChoice.temporary(StationKey(caster.id, "NEW"), 49.2, 16.4)
        val revision = CasterRevision(caster.id, 4L, "credential-token")
        val selections = ActiveSetupSelections(set.id).choose(set, ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
            SelectionChoice.temporary(choice, revision))
        val restored = ActiveSetupSelections.fromJson(selections.toJson())
        assertEquals(revision, restored.activeChoices[ActiveSetupOptionKey.NTRIP_MOUNTPOINT]?.temporaryCasterRevision)
        val portable = selections.toJson(includeLocalCasterRevision = false)
        assertFalse(portable.toString().contains("credential-token"))
        val unbound = ActiveSetupSelections.fromJson(portable).activeChoices[ActiveSetupOptionKey.NTRIP_MOUNTPOINT]
        assertEquals(choice.source, unbound?.temporarySource)
        assertEquals(null, unbound?.temporaryCasterRevision)
        assertThrows(IllegalArgumentException::class.java) {
            SelectionChoice.temporary(choice, revision.copy(casterId = "another-caster"))
        }
        val config = ActiveRecordingConfig.resolve(set, restored, graph, "Rover", { null })
        assertEquals(0, graph.ntripMountpointProfiles.size)
        assertEquals("NEW", config.ntrip.mountpoint)
        assertEquals(caster.id, config.ntrip.casterProfileId)
        assertEquals(null, config.ntrip.sourceProfileId)
        assertEquals(choice.source.id, config.ntrip.temporaryChoiceId)
        assertThrows(IllegalArgumentException::class.java) {
            ActiveRecordingConfig.resolve(set, restored, graph.copy(ntripCasterProfiles = emptyList()), "Rover", { null })
        }
        val reapplied = restored.reapply(set)
        assertFalse(ActiveSetupResolver.resolve(set, reapplied, profileGraph = graph).canStart)
        val ask = set.copy(optionPolicies = set.optionPolicies.withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
            SettingsSetOptionPolicy.ASK_EVERY_TIME))
        val transient = ActiveSetupSelections(ask.id).choose(ask, ActiveSetupOptionKey.NTRIP_MOUNTPOINT, SelectionChoice.temporary(choice))
        assertTrue(transient.transientChoices.isNotEmpty())
        assertTrue(ActiveSetupSelections.fromJson(transient.toJson()).transientChoices.isEmpty())
    }
}
