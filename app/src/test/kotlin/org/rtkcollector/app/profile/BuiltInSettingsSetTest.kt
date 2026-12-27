package org.rtkcollector.app.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BuiltInSettingsSetTest {
    @Test
    fun `M8T presets retain their order and use distinct capture and mock choices`() {
        val sets = RecordingSettingsSet.builtInM8tSets()
        val outputs = M8tDefaults.outputs().associateBy(RecordingPolicyProfile::id)
        assertEquals(listOf("ublox-m8t-raw", M8tDefaults.RAW_RTKLIB_ID, "ublox-m8t-raw-rtklib-mock",
            "ublox-m8t-rtklib-no-raw", "ublox-m8t-rtklib-mock-no-raw"), sets.map { it.id })
        assertEquals(4, sets.count { it.workflowId == "rover-rtklib" })
        assertEquals(sets, RecordingSettingsSet.builtInDefaults().filter { it.receiverProfileId == "ublox-m8t" })
        val selected = sets.map { outputs.getValue(it.recordingOutputProfileRef.id) }
        assertEquals(listOf(true, true, true, false, false), selected.map { it.recordReceiverRx })
        assertEquals(listOf(false, true, true, false, false), selected.map { it.recordNtripCorrectionInput })
        assertEquals(listOf(false, false, true, false, true), selected.map { it.enableMockLocation })
        assertEquals(listOf(true, true, true, false, true), selected.map { it.exportNmea })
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
            ),
            defaults.map(RecordingSettingsSet::id),
        )
        assertEquals(
            listOf("plain-rover", "rover-ntrip", "base-calibration", "fixed-base"),
            defaults.map(RecordingSettingsSet::workflowId),
        )
        assertTrue(defaults.all { it.receiverProfileId == "um980-n4" })
        assertTrue(defaults.all(RecordingSettingsSet::isProtected))
    }

    @Test
    fun `built in settings sets keep ntrip upload disabled by default`() {
        val defaults = RecordingSettingsSet.builtInDefaults()

        assertTrue(defaults.all { it.ntripCasterUploadProfileRef == null })
        assertTrue(defaults.all { !it.baseCasterUploadEnabled })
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
