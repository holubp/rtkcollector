package org.rtkcollector.app.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BuiltInSettingsSetTest {
    @Test
    fun `legacy chooser with no per-option workflow policy retains choose-once intent`() {
        val source = RecordingSettingsSet.builtInRoverNtrip().copy(id = "operator-settings", isProtected = false,
            workflowApplicationPolicy = WorkflowApplicationPolicy.LET_USER_SELECT,
            optionPolicies = SettingsSetOptionPolicies.defaults()
                .withPolicy(ActiveSetupOptionKey.USB_BAUD, SettingsSetOptionPolicy.LOCKED))
        val json = source.toJson()
        json.getJSONObject("optionPolicies").remove("WORKFLOW")
        assertFalse(json.getJSONObject("optionPolicies").has("WORKFLOW"))
        val repaired = RecordingSettingsSet.fromJson(json)
        assertEquals(WorkflowActivationMode.LET_USER_SELECT_BEFORE_START, repaired.workflowActivationMode())
        assertNull(repaired.workflowActivationPolicyProblem())
        assertTrue(repaired.isOptionLocked(ActiveSetupOptionKey.USB_BAUD))
        assertEquals(repaired, RecordingSettingsSet.fromJson(repaired.toJson()))

        json.getJSONObject("optionPolicies").put("WORKFLOW", SettingsSetOptionPolicy.LOCKED.name)
        assertEquals(WorkflowActivationMode.NEEDS_REVIEW, RecordingSettingsSet.fromJson(json).workflowActivationMode())
    }

    @Test
    fun `M8T presets retain their order and use distinct capture and mock choices`() {
        val sets = RecordingSettingsSet.builtInM8tSets()
        val outputs = M8tDefaults.outputs().associateBy(RecordingPolicyProfile::id)
        assertEquals(listOf("ublox-m8t-raw", "ublox-m8t-plain-rover-mock", M8tDefaults.RAW_RTKLIB_ID,
            "ublox-m8t-raw-rtklib-mock"), sets.map { it.id })
        assertEquals(2, sets.count { it.workflowId == "rover-rtklib" })
        assertEquals(sets, RecordingSettingsSet.builtInDefaults().filter { it.receiverProfileId == "ublox-m8t" })
        val selected = sets.map { outputs.getValue(it.recordingOutputProfileRef.id) }
        assertTrue(selected.all { it.recordReceiverRx && it.exportNmea })
        assertEquals(listOf(false, false, true, true), selected.map { it.recordNtripCorrectionInput })
        assertEquals(listOf(false, true, false, true), selected.map { it.enableMockLocation })
        assertTrue(sets.all { set -> set.name.startsWith("u-blox M8T ") &&
            ActiveSetupOptionKey.entries.none(set::isOptionLocked) })
        assertEquals("solution-device-internal", sets[1].solutionPolicyProfileRef?.id)
        assertEquals(M8tDefaults.preferredMockPolicy.id, sets[3].solutionPolicyProfileRef?.id)
        assertTrue(selected.all { it.isProtected && it.recordTxToReceiver && it.mockLocationRateHz == 1 })
        assertTrue(sets.all { it.isProtected && it.ntripMountpointProfileRef == null &&
            it.ntripCasterUploadProfileRef == null && !it.baseCasterUploadEnabled })
        val native = M8tDefaults.usbProfile
        assertTrue(native.matchesUsb(0x1546, 0x01a7))
        assertTrue(native.matchesUsb(0x1546, 0x01a8))
        assertFalse(native.matchesUsb(0x1546, 0x01a9))
        assertFalse(native.matchesUsb(0x0403, 0x6001))
        assertEquals(native.profileBaud, native.serialBaud)
    }

    @Test
    fun `retired no-raw preset becomes a saved set without losing its selection policy`() {
        val factory = M8tDefaults.sets().last()
        val outputId = M8tDefaults.solutionOnlyOutputId(mock = true)
        val historicalPolicy = M8tDefaults.strictScreenPreferredMockPolicy
        val legacy = factory.copy(id = "ublox-m8t-rtklib-mock-no-raw", name = "M8T RTKLIB + Mock GPS (no raw)",
            solutionPolicyProfileRef = ProfileReference(historicalPolicy.id, historicalPolicy.name),
            recordingOutputProfileRef = ProfileReference(outputId, "M8T RTKLIB + Mock GPS (no raw)"))
        val migrated = ProfileStoreMigrations.settingsSets(listOf(legacy), M8tDefaults.sets())
        val retained = migrated.single { it.id == legacy.id }
        assertEquals(legacy.copy(name = "u-blox M8T RTKLIB + Mock GPS (no raw)", isProtected = false), retained)
        assertEquals(migrated, ProfileStoreMigrations.settingsSets(migrated, M8tDefaults.sets()))
        assertFalse(M8tDefaults.outputs().single { it.id == outputId }.recordReceiverRx)
        val edited = legacy.copy(optionPolicies = legacy.optionPolicies.withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
            SettingsSetOptionPolicy.LOCKED))
        assertEquals(edited, M8tDefaults.migrateFactorySetName(edited))
    }

    @Test
    fun `fresh activation clears only an explicitly scoped built in mountpoint`() {
        val set = RecordingSettingsSet.builtInM8tSets().first { it.id == M8tDefaults.RAW_RTKLIB_ID }
        val source = ActiveSetupOptionKey.NTRIP_MOUNTPOINT
        val baud = ActiveSetupOptionKey.USB_BAUD
        val selected = ActiveSetupSelections(set.id)
            .choose(set, source, SelectionChoice.profile("chosen-source"))
            .choose(set, baud, SelectionChoice.profile("custom-baud"))
        val activated = selected.onFreshActivation(set)
        assertEquals(selected.activeChoices - source, activated.activeChoices)
        assertEquals(selected.rememberedChoices - source, activated.rememberedChoices)
        assertEquals(selected.transientChoices - source, activated.transientChoices)
        assertTrue(source in selected.activeChoices || source in selected.rememberedChoices || source in selected.transientChoices)
        assertEquals(selected, selected.onFreshActivation(set.copy(isProtected = false)))
        assertEquals(selected, ActiveSetupSelections.fromJson(selected.toJson()))
    }

    @Test
    fun `built in settings sets expose focused UM980 workflows`() {
        val defaults = RecordingSettingsSet.builtInDefaults().filter { it.receiverProfileId == "um980-n4" }

        assertEquals(
            listOf(
                "um980-plain-rover",
                "um980-rover-ntrip",
                "um980-temporary-base",
                "um980-fixed-base",
                "um980-dual-engine-rover",
                RecordingSettingsSet.TEMPORARY_BASE_CASTING_ID,
                "um980-plain-rover-mock",
                "um980-rover-ntrip-mock",
            ),
            defaults.map(RecordingSettingsSet::id),
        )
        assertEquals(
            listOf("plain-rover", "rover-ntrip", "base-calibration", "fixed-base",
                "rover-ntrip-rtklib", "base-calibration", "plain-rover", "rover-ntrip"),
            defaults.map(RecordingSettingsSet::workflowId),
        )
        assertTrue(defaults.all { it.receiverProfileId == "um980-n4" })
        assertTrue(defaults.all(RecordingSettingsSet::isProtected))
    }

    @Test
    fun `only dedicated casting template requests upload and still requires explicit profiles`() {
        val defaults = RecordingSettingsSet.builtInDefaults()

        assertTrue(defaults.all { it.ntripCasterUploadProfileRef == null })
        val casting = defaults.single { it.baseCasterUploadEnabled }
        assertEquals(RecordingSettingsSet.TEMPORARY_BASE_CASTING_ID, casting.id)
        val setup = ActiveSetupResolver.resolve(casting, ActiveSetupSelections(casting.id))
        assertFalse(setup.canStart)
        assertTrue(setup.messages.any { it.key == ActiveSetupOptionKey.NTRIP_CASTER_UPLOAD })
        assertTrue(setup.defersUploadToFixedBase)
        assertFalse(setup.option(ActiveSetupOptionKey.BASE_COORDINATE).applicable)
        assertFalse(setup.snapshot().uploadEnabled)
        val copied = RecordingSettingsSet.fromJson(casting.copySet("my-casting", "My casting").toJson())
        val draft = ActiveSetupSelections(copied.id)
            .choose(copied, ActiveSetupOptionKey.NTRIP_MOUNTPOINT, SelectionChoice.profile("reference"))
            .chooseUpload(copied, UploadSelection(true, SelectionChoice.profile("caster-upload")))
        val ready = ActiveSetupResolver.resolve(copied, draft)
        assertTrue(ready.canStart)
        assertEquals("caster-upload", ready.uploadSelection?.profile?.profileId)
        assertNull(ready.snapshot().profileId(ActiveSetupOptionKey.NTRIP_CASTER_UPLOAD))
        val projected = ready.projectSettingsSet(copied) { _, id -> ProfileReference(id, id) }
        assertFalse(projected.baseCasterUploadEnabled)
        assertNull(projected.ntripCasterUploadProfileRef)
        val off = ActiveSetupSelections(casting.id, uploadSelection = UploadSelection(false, SelectionChoice.none()))
        val inactive = ActiveSetupResolver.resolve(copied,
            draft.chooseUpload(copied, UploadSelection(false, SelectionChoice.none())))
        assertFalse(inactive.canStart)
        assertTrue(inactive.messages.any { it.key == ActiveSetupOptionKey.NTRIP_CASTER_UPLOAD })
        assertTrue(off.onFreshActivation(casting).uploadSelection?.enabled == true)
    }

    @Test
    fun `built in rover variants select no ntrip caster upload`() {
        val roverDefaults = RecordingSettingsSet.builtInDefaults().filter {
            it.workflowId == "plain-rover" || it.workflowId.startsWith("rover-")
        }

        assertTrue(roverDefaults.isNotEmpty())
        assertTrue(roverDefaults.all { it.ntripCasterUploadProfileRef == null })
        assertTrue(roverDefaults.all { !it.baseCasterUploadEnabled })
        assertTrue(roverDefaults.all { it.overrides.ntripCasterUploadProfileRef == null })
        assertTrue(roverDefaults.all { it.overrides.baseCasterUploadEnabled == null })
        assertTrue(roverDefaults.all { it.overrides.ntripCasterUpload == null })
    }

    @Test
    fun `built in um980 rover ntrip requires explicit mountpoint selection`() {
        val roverNtrip = RecordingSettingsSet.builtInRoverNtrip()

        assertNull(roverNtrip.ntripMountpointProfileRef)
        assertNull(roverNtrip.overrides.ntripMountpointProfileRef)
        assertNull(roverNtrip.overrides.ntripMountpoint)
    }

    @Test
    fun `plain rover and fixed base defaults do not configure correction download`() {
        val defaults = RecordingSettingsSet.builtInDefaults().associateBy(RecordingSettingsSet::id)

        assertNull(defaults.getValue("um980-plain-rover").ntripCasterProfileRef)
        assertNull(defaults.getValue("um980-fixed-base").ntripCasterProfileRef)
        assertFalse(defaults.getValue("um980-plain-rover").workflowId.contains("ntrip", ignoreCase = true))
        assertFalse(defaults.getValue("um980-fixed-base").workflowId.contains("ntrip", ignoreCase = true))
    }

    @Test
    fun `temporary base and rover ntrip defaults keep correction download selectable`() {
        val defaults = RecordingSettingsSet.builtInDefaults().associateBy(RecordingSettingsSet::id)

        assertEquals("ntrip-caster-default", defaults.getValue("um980-rover-ntrip").ntripCasterProfileRef?.id)
        assertEquals("ntrip-caster-default", defaults.getValue("um980-temporary-base").ntripCasterProfileRef?.id)
    }
}
