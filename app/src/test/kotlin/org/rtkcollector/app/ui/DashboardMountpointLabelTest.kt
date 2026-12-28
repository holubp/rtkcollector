package org.rtkcollector.app.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.rtkcollector.app.profile.NtripCasterProfile
import org.rtkcollector.app.profile.ActiveSetupOptionKey
import org.rtkcollector.app.profile.NtripMountpointOverride
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.ProfileReference
import org.rtkcollector.app.profile.RecordingSettingsSet
import org.rtkcollector.app.profile.SettingsSetOverrides
import org.rtkcollector.app.profile.SettingsSetOptionPolicies
import org.rtkcollector.app.profile.SettingsSetOptionPolicy
import org.rtkcollector.app.profile.WorkflowApplicationPolicy
import org.rtkcollector.app.profile.effectiveNtripCasterProfileRef
import org.rtkcollector.app.profile.effectiveNtripMountpointProfileRef
import org.rtkcollector.app.profile.workflowActivationPolicyProblem

class DashboardMountpointLabelTest {
    @Test
    fun `fixed caster allows only its own mountpoints without changing caster`() {
        val fixed = NtripCasterProfile(id = "fixed", name = "Fixed", host = "fixed.example.org")
        val other = NtripCasterProfile(id = "other", name = "Other", host = "other.example.org")
        val tubo = NtripMountpointProfile(id = "tubo", name = "TUBO", casterProfileId = "fixed", mountpoint = "TUBO")
        val gope = NtripMountpointProfile(id = "gope", name = "GOPE", casterProfileId = "fixed", mountpoint = "GOPE")
        val foreign = NtripMountpointProfile(id = "foreign", name = "Foreign", casterProfileId = "other", mountpoint = "FOREIGN")
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripCasterProfileRef = ProfileReference("fixed", "Fixed"),
            ntripMountpointProfileRef = ProfileReference("tubo", "TUBO"),
            optionPolicies = SettingsSetOptionPolicies.defaults()
                .withPolicy(ActiveSetupOptionKey.NTRIP_CASTER, SettingsSetOptionPolicy.LOCKED),
        )

        assertEquals(listOf("tubo", "gope"), set.selectableNtripMountpoints(listOf(tubo, gope, foreign)).map { it.id })
        assertThrows(IllegalArgumentException::class.java) {
            set.withSelectedNtripMountpoint(foreign, listOf(fixed, other))
        }
        val selected = set.withSelectedNtripMountpoint(gope, listOf(fixed, other))
        assertEquals("gope", selected.effectiveNtripMountpointProfileRef()?.id)
        assertEquals(null, selected.overrides.ntripCasterProfileRef)
        assertEquals("fixed", selected.resolveNtripProfiles(listOf(fixed, other), listOf(gope)).caster?.id)
        assertEquals(null, selected.resolveNtripProfiles(listOf(fixed, other), listOf(gope)).problem)
        val unrestricted = set.copy(
            optionPolicies = SettingsSetOptionPolicies.defaults(),
        ).withSelectedNtripMountpoint(foreign, listOf(fixed, other))
        assertEquals("fixed", unrestricted.effectiveNtripCasterProfileRef()?.id)
        assertEquals("other", unrestricted.resolveNtripProfiles(listOf(fixed, other), listOf(foreign)).caster?.id)
    }
    @Test
    fun `selected mountpoint label follows current settings set profile reference`() {
        val settingsSet = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripMountpointProfileRef = ProfileReference("mount-tubo", "TUBO"),
        )
        val profiles = listOf(
            NtripMountpointProfile(
                id = "mount-gope",
                name = "GOPE",
                casterProfileId = "caster",
                mountpoint = "GOPE00CZE0",
            ),
            NtripMountpointProfile(
                id = "mount-tubo",
                name = "TUBO",
                casterProfileId = "caster",
                mountpoint = "TUBO00CZE0",
            ),
        )

        assertEquals("TUBO00CZE0", settingsSet.selectedMountpointLabel(profiles))
    }

    @Test
    fun `selected mountpoint owns caster without rewriting legacy set caster`() {
        val oldCaster = NtripCasterProfile(id = "old", name = "Old", host = "old.example.org")
        val newCaster = NtripCasterProfile(id = "new", name = "New", host = "new.example.org")
        val mountpoint = NtripMountpointProfile(
            id = "mount",
            name = "Mount",
            casterProfileId = "new",
            mountpoint = "TUBO00CZE0",
        )
        val settingsSet = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripCasterProfileRef = ProfileReference("old", "Old"),
            ntripMountpointProfileRef = ProfileReference("mount", "Mount"),
        )

        val resolved = settingsSet.resolveNtripProfiles(
            casterProfiles = listOf(oldCaster, newCaster),
            mountpointProfiles = listOf(mountpoint),
        )

        assertEquals("new", resolved.caster?.id)
        assertEquals("new.example.org", resolved.caster?.host)
        assertEquals(ProfileReference("old", "Old"), resolved.settingsSet.ntripCasterProfileRef)
    }

    @Test
    fun `locked caster rejects mountpoint from another caster without switching`() {
        val fixedCaster = NtripCasterProfile(id = "fixed", name = "Fixed", host = "fixed.example.org")
        val otherCaster = NtripCasterProfile(id = "other", name = "Other", host = "other.example.org")
        val mountpoint = NtripMountpointProfile(
            id = "other-mount", name = "Other mount", casterProfileId = "other", mountpoint = "OTHER",
        )
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripCasterProfileRef = ProfileReference("fixed", "Fixed"),
            ntripMountpointProfileRef = ProfileReference("other-mount", "Other mount"),
            optionPolicies = SettingsSetOptionPolicies.defaults()
                .withPolicy(ActiveSetupOptionKey.NTRIP_CASTER, SettingsSetOptionPolicy.LOCKED),
        )

        val resolved = set.resolveNtripProfiles(listOf(fixedCaster, otherCaster), listOf(mountpoint))

        assertEquals("other", resolved.caster?.id)
        assertEquals("fixed", resolved.settingsSet.effectiveNtripCasterProfileRef()?.id)
        assertTrue(resolved.problem.orEmpty().contains("caster restriction"))
    }

    @Test
    fun `no selected source never activates set caster`() {
        val caster = NtripCasterProfile(id = "caster", name = "Caster", host = "caster.example.org")
        val settingsSet = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripCasterProfileRef = ProfileReference("caster", "Caster"),
            ntripMountpointProfileRef = null,
        )

        val resolved = settingsSet.resolveNtripProfiles(
            casterProfiles = listOf(caster),
            mountpointProfiles = emptyList(),
        )

        assertNull(resolved.caster)
        assertNotNull(resolved.problem)
        assertEquals(settingsSet, resolved.settingsSet)
    }

    @Test
    fun `missing source caster is reported without substituting set caster`() {
        val selectedCaster = NtripCasterProfile(id = "selected", name = "Selected", host = "caster.example.org")
        val mountpoint = NtripMountpointProfile(
            id = "mount",
            name = "Mount",
            casterProfileId = "missing",
            mountpoint = "TUBO00CZE0",
        )
        val settingsSet = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripCasterProfileRef = ProfileReference("selected", "Selected"),
            ntripMountpointProfileRef = ProfileReference("mount", "Mount"),
        )

        val resolved = settingsSet.resolveNtripProfiles(
            casterProfiles = listOf(selectedCaster),
            mountpointProfiles = listOf(mountpoint),
        )

        assertNull(resolved.caster)
        assertTrue(resolved.problem.orEmpty().contains("missing"))
        assertEquals("TUBO00CZE0", resolved.mountpoint?.mountpoint)
    }

    @Test
    fun `unconfigured source caster is not replaced by set caster`() {
        val selectedCaster = NtripCasterProfile(id = "selected", name = "Selected", host = "caster.example.org")
        val blankCaster = NtripCasterProfile(id = "blank", name = "Blank", host = "")
        val mountpoint = NtripMountpointProfile(
            id = "mount",
            name = "Mount",
            casterProfileId = "blank",
            mountpoint = "TUBO00CZE0",
        )
        val settingsSet = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripCasterProfileRef = ProfileReference("selected", "Selected"),
            ntripMountpointProfileRef = ProfileReference("mount", "Mount"),
        )

        val resolved = settingsSet.resolveNtripProfiles(
            casterProfiles = listOf(selectedCaster, blankCaster),
            mountpointProfiles = listOf(mountpoint),
        )

        assertEquals("blank", resolved.caster?.id)
        assertNotNull(resolved.problem)
        assertEquals(ProfileReference("selected", "Selected"), resolved.settingsSet.ntripCasterProfileRef)
    }

    @Test
    fun `sourcetable name match cannot substitute source caster`() {
        val blankCaster = NtripCasterProfile(id = "blank", name = "Blank", host = "")
        val matchingCaster = NtripCasterProfile(
            id = "matching",
            name = "Matching",
            host = "caster.example.org",
            sourcetableMountpoints = listOf("TUBO00CZE0"),
        )
        val mountpoint = NtripMountpointProfile(
            id = "mount",
            name = "Mount",
            casterProfileId = "blank",
            mountpoint = "TUBO00CZE0",
        )
        val settingsSet = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripCasterProfileRef = ProfileReference("blank", "Blank"),
            ntripMountpointProfileRef = ProfileReference("mount", "Mount"),
        )

        val resolved = settingsSet.resolveNtripProfiles(
            casterProfiles = listOf(blankCaster, matchingCaster),
            mountpointProfiles = listOf(mountpoint),
        )

        assertEquals("blank", resolved.caster?.id)
        assertNotNull(resolved.problem)
        assertEquals(ProfileReference("blank", "Blank"), resolved.settingsSet.ntripCasterProfileRef)
    }

    @Test
    fun `single configured caster cannot substitute unconfigured source caster`() {
        val blankCaster = NtripCasterProfile(id = "blank", name = "Blank", host = "")
        val configuredCaster = NtripCasterProfile(id = "configured", name = "Configured", host = "caster.example.org")
        val mountpoint = NtripMountpointProfile(
            id = "mount",
            name = "Mount",
            casterProfileId = "blank",
            mountpoint = "TUBO00CZE0",
        )
        val settingsSet = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripCasterProfileRef = ProfileReference("blank", "Blank"),
            ntripMountpointProfileRef = ProfileReference("mount", "Mount"),
        )

        val resolved = settingsSet.resolveNtripProfiles(
            casterProfiles = listOf(blankCaster, configuredCaster),
            mountpointProfiles = listOf(mountpoint),
        )

        assertEquals("blank", resolved.caster?.id)
        assertNotNull(resolved.problem)
        assertEquals(ProfileReference("blank", "Blank"), resolved.settingsSet.ntripCasterProfileRef)
    }

    @Test
    fun `selected mountpoint label prefers local override`() {
        val settingsSet = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripMountpointProfileRef = ProfileReference("mount-tubo", "TUBO"),
            overrides = SettingsSetOverrides(
                ntripMountpoint = NtripMountpointOverride(mountpoint = "USER_TYPED"),
            ),
        )

        assertEquals("USER_TYPED", settingsSet.selectedMountpointLabel(emptyList()))
    }

    @Test
    fun `blank local mountpoint override is not masked by a profile value`() {
        val settingsSet = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripMountpointProfileRef = ProfileReference("mount-tubo", "TUBO"),
            overrides = SettingsSetOverrides(
                ntripMountpoint = NtripMountpointOverride(mountpoint = ""),
            ),
        )
        val profiles = listOf(
            NtripMountpointProfile(
                id = "mount-tubo",
                name = "TUBO",
                casterProfileId = "caster",
                mountpoint = "TUBO00CZE0",
            ),
        )

        assertEquals("", settingsSet.selectedMountpointLabel(profiles))
    }

    @Test
    fun `missing remembered mountpoint is displayed as missing`() {
        val label = selectedMountpointLabelFromProfileId("missing", emptyList())

        assertEquals("n/a", label)
    }

    @Test
    fun `remembered fake mountpoint is displayed as missing`() {
        val label = selectedMountpointLabelFromProfileId("a", emptyList())

        assertEquals("n/a", label)
    }

    @Test
    fun `unknown imported workflow is rejected`() {
        assertEquals(null, restoredWorkflowIdOrNull("typo-rover"))
    }

    @Test
    fun `known imported workflow is restored`() {
        assertEquals("rover-ntrip", restoredWorkflowIdOrNull("rover-ntrip"))
    }

    @Test
    fun `ntrip workflow detection is explicit`() {
        assertEquals(false, "plain-rover".workflowUsesNtrip())
        assertEquals(true, "rover-ntrip".workflowUsesNtrip())
        assertEquals(true, "rover-rtklib".workflowUsesNtrip())
        assertEquals(true, "rover-ntrip-rtklib".workflowUsesNtrip())
        assertEquals(true, "base-calibration".workflowUsesNtrip())
        assertEquals(false, "fixed-base".workflowUsesNtrip())
        assertEquals(false, "nontrip-debug".workflowUsesNtrip())
    }

    @Test
    fun `rtklib only rover workflow does not feed ntrip corrections to receiver`() {
        assertEquals(false, "rover-rtklib".workflowSendsNtripToReceiver())
        assertEquals(true, "rover-ntrip-rtklib".workflowSendsNtripToReceiver())
        assertEquals(true, "rover-ntrip".workflowSendsNtripToReceiver())
    }

    @Test
    fun `known rtklib rover workflow is restored`() {
        assertEquals("rover-rtklib", restoredWorkflowIdOrNull("rover-rtklib"))
        assertEquals("rover-ntrip-rtklib", restoredWorkflowIdOrNull("rover-ntrip-rtklib"))
    }

    @Test
    fun `unknown workflow in imported settings set is normalised to user selection`() {
        val imported = RecordingSettingsSet.builtInRoverNtrip().copy(workflowId = "typo-rover")

        val restored = sanitizedImportedSettingsSets(listOf(imported)).single()

        assertEquals("plain-rover", restored.workflowId)
        assertEquals(WorkflowApplicationPolicy.LET_USER_SELECT, restored.workflowApplicationPolicy)
        assertEquals(SettingsSetOptionPolicy.CHOOSE_ONCE_REMEMBER,
            restored.optionPolicies.policyFor(ActiveSetupOptionKey.WORKFLOW))
        assertNull(restored.workflowActivationPolicyProblem())
    }
}
