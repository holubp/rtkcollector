package org.rtkcollector.app.ui.profiles

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.json.JSONObject
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticLevel
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.DiagnosticsStore
import org.rtkcollector.app.diagnostics.DiagnosticsZipExporter
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.RuntimeDiagnostics
import org.rtkcollector.app.diagnostics.assertSafeUiDiagnostic
import org.rtkcollector.app.profile.NtripMountpointOverride
import org.rtkcollector.app.profile.RecordingSettingsSet
import org.rtkcollector.app.profile.SettingsSetOverrides
import java.io.IOException
import java.nio.file.Path
import java.util.zip.ZipFile

class ProfileListModelsTest {
    @Test
    fun profileCreationExportsOnlyRedactedVerboseFailures(@TempDir temp: Path) {
        val privateInput = "do-not-export private-profile-canary content://local/profile"
        for (level in listOf(DiagnosticLevel.MINIMAL, DiagnosticLevel.VERBOSE)) {
            val root = temp.resolve(level.name).toFile()
            val store = DiagnosticsStore(root)
            val runtime = RuntimeDiagnostics(store, level = { level }, submit = { _, task -> task.run() }) { true }
            val report: (OperatorDiagnostic) -> Boolean = { runtime.report(it, DiagnosticLevel.VERBOSE) }

            assertEquals("new-id", persistProfileCreation(ProfileCreation.ADD, report) { "new-id" })
            assertNull(persistProfileCreation<String>(ProfileCreation.ADD, report) { throw IOException(privateInput) })
            assertNull(persistProfileCreation<String>(ProfileCreation.COPY, report) { null })
            assertTrue(runtime.flushForSnapshot())

            val status = store.status(level != DiagnosticLevel.MINIMAL, false, level)
            val archive = DiagnosticsZipExporter(root.resolve("cache")).exportRuntimeLogs(store, status)
            ZipFile(archive).use { zip ->
                val entry = zip.getEntry("runtime/runtime.jsonl")
                if (level == DiagnosticLevel.MINIMAL) {
                    assertNull(entry)
                } else {
                    val content = zip.getInputStream(requireNotNull(entry)).bufferedReader().use { it.readText() }
                    assertFalse(content.contains("private-profile-canary"))
                    assertFalse(content.contains("content://"))
                    val rows = content.lineSequence().filter(String::isNotBlank).map(::JSONObject).toList()
                    assertEquals(listOf("profile-add-failed", "profile-copy-failed"), rows.map { it.getString("type") })
                    assertEquals(listOf("ERROR", "WARNING"), rows.map { it.getString("severity") })
                    assertEquals(listOf("IO", "ABSENT"),
                        rows.map { it.getJSONObject("attributes").getString("causeCode") })
                }
            }
        }
    }

    @Test
    fun `profile creation returns a target only after persistence and reports action failures once`() {
        val events = mutableListOf<OperatorDiagnostic>()
        val report: (OperatorDiagnostic) -> Boolean = { events += it; false }
        val privateProfile = "private profile text at content://local/profile"

        assertEquals("new-id", persistProfileCreation(ProfileCreation.ADD, report) { "new-id" })
        assertTrue(events.isEmpty())
        assertNull(persistProfileCreation<String>(ProfileCreation.ADD, report) {
            throw java.io.IOException(privateProfile)
        })
        assertSafeUiDiagnostic(events.single(), DiagnosticCode.PROFILE_ADD_FAILED,
            DiagnosticSeverity.ERROR, DiagnosticCause.IO, privateProfile)
        events.clear()
        assertNull(persistProfileCreation<String>(ProfileCreation.COPY, report) { null })
        assertSafeUiDiagnostic(events.single(), DiagnosticCode.PROFILE_COPY_FAILED,
            DiagnosticSeverity.WARNING, DiagnosticCause.ABSENT, privateProfile)
    }

    @Test
    fun `factory badge does not depend on reset availability`() {
        val factory = ProfileListRow("factory", "Factory", true, false, showFactoryBadge = true)
        val modified = factory.copy(hasLocalOverrides = true)
        val custom = factory.copy(id = "copy", showFactoryBadge = false)
        assertTrue(factory.showFactoryBadge)
        assertTrue(modified.showFactoryBadge)
        assertFalse(custom.showFactoryBadge)
        assertFalse(custom.canEdit)
        assertFalse(modified.canResetFactorySettings)
        assertTrue(modified.copy(hasFactoryResetBaseline = true).canResetFactorySettings)
    }

    @Test
    fun `protected profile row is viewable and copyable`() {
        val row = ProfileListRow(
            id = "built-in",
            name = "Built-in",
            isProtected = true,
            hasLocalOverrides = false,
        )

        assertFalse(row.canEdit)
        assertTrue(row.canViewDetails)
        assertEquals("View", row.editActionLabel)
        assertTrue(row.canCopy)
        assertFalse(row.canRename)
        assertFalse(row.canDelete)
        assertFalse(row.isSelected)
        assertEquals("Built-in", row.displayName)
        assertEquals("", row.summary)
        assertEquals("", row.displaySummary)
        assertEquals(ProfileRowTone.DEFAULT, row.tone)
    }

    @Test
    fun `editable profile row uses edit action label`() {
        val row = ProfileListRow(
            id = "custom",
            name = "Custom",
            isProtected = false,
            hasLocalOverrides = false,
        )

        assertTrue(row.canEdit)
        assertTrue(row.canViewDetails)
        assertEquals("Edit", row.editActionLabel)
    }

    @Test
    fun `settings set local override label is visible`() {
        val state = SettingsSetListState.from(
            settingsSets = listOf(
                RecordingSettingsSet.builtInRoverNtrip().copy(
                    overrides = SettingsSetOverrides(
                        ntripMountpoint = NtripMountpointOverride(mountpoint = "TUBO00CZE0"),
                    ),
                ),
            ),
            selectedId = "um980-rover-ntrip",
        )

        assertEquals("UM980 rover + NTRIP (+)", state.rows.single().displayName)
        assertTrue(state.rows.single().summary.contains("rover-ntrip"))
        assertTrue(state.rows.single().summary.contains("TUBO00CZE0"))
        assertTrue(state.rows.single().isSelected)
        assertTrue(state.rows.single().canDelete)
        assertEquals(ProfileRowTone.MODIFIED, state.rows.single().tone)
    }

    @Test
    fun `clean selected settings set uses applied tone`() {
        val row = ProfileListRow(
            id = "settings",
            name = "Fixed base",
            isProtected = false,
            hasLocalOverrides = false,
            isSelected = true,
        )

        assertEquals("Fixed base", row.displayName)
        assertEquals(ProfileRowTone.APPLIED, row.tone)
    }

    @Test
    fun `outside filter subtitle is visible`() {
        val row = ProfileListRow(
            id = "active",
            name = "u-blox M8T raw",
            isProtected = false,
            hasLocalOverrides = false,
            isSelected = true,
            outsideFilter = true,
        )

        assertEquals("Outside filter", row.displaySummary)
        assertEquals(ProfileRowTone.WARNING, row.tone)
        assertTrue(row.hasWarning)
    }

    @Test
    fun `profile rename text is trimmed and blank names cannot be saved`() {
        assertEquals("New name", profileRenameSaveName("  New name  "))
        assertTrue(canSaveProfileRename("Old name", "  New name  "))
        assertFalse(canSaveProfileRename("Old name", "   "))
        assertFalse(canSaveProfileRename("Old name", "Old name"))
    }

    @Test
    fun `protected override delete action is labelled as reset`() {
        val protectedOverrideRow = ProfileListRow(
            id = "built-in",
            name = "Built-in",
            isProtected = true,
            hasLocalOverrides = true,
        )
        val editableRow = ProfileListRow(
            id = "custom",
            name = "Custom",
            isProtected = false,
            hasLocalOverrides = false,
        )

        assertEquals("Reset local overrides", profileDeleteActionLabel(protectedOverrideRow))
        assertEquals("Delete", profileDeleteActionLabel(editableRow))
    }

    @Test
    fun `editable profile field can expose fixed options`() {
        val field = EditableProfileField(
            key = "serialBaud",
            label = "Host serial baud",
            value = "230400",
            options = listOf("115200", "230400", "921600"),
        )

        assertEquals(listOf("115200", "230400", "921600"), field.options)
        assertEquals("230400", field.optionItems[1].value)
        assertEquals("230400", field.optionItems[1].label)
    }

    @Test
    fun `editable profile field can expose labelled options and readonly list`() {
        val selector = EditableProfileField(
            key = "commandProfileId",
            label = "Command profile",
            value = "um980-binary-multihz",
            optionItems = listOf(
                EditableProfileOption("um980-binary-multihz", "UM980 multi-Hz binary RTK+PPP"),
                EditableProfileOption("um980-ascii-ppp-nmea", "UM980 multi-Hz ASCII RTK+PPP"),
            ),
        )
        val list = EditableProfileField(
            key = "sourcetableMountpoints",
            label = "Known mountpoints",
            value = "",
            readOnlyList = listOf("TUBO00CZE0", "GOPE00CZE0"),
        )

        assertEquals("UM980 multi-Hz binary RTK+PPP", selector.optionItems.first().label)
        assertEquals(listOf("TUBO00CZE0", "GOPE00CZE0"), list.readOnlyList)
    }

    @Test
    fun `editable profile field can expose validation error`() {
        val field = EditableProfileField(
            key = "mountpoint",
            label = "Mountpoint",
            value = "OLD",
            errorText = "Mountpoint is not in the selected caster sourcetable.",
        )

        assertTrue(field.hasError)
        assertEquals("Mountpoint is not in the selected caster sourcetable.", field.errorText)
    }

    @Test
    fun `unlisted is advisory but invalid mountpoint syntax blocks save`() {
        val field = EditableProfileField(
            key = "mountpoint",
            label = "Mountpoint",
            value = "TUBO00CZE0",
            optionGroups = mapOf(
                "caster-a" to listOf(EditableProfileOption("TUBO00CZE0", "TUBO00CZE0")),
                "caster-b" to listOf(EditableProfileOption("GOPE00CZE0", "GOPE00CZE0")),
                "empty" to emptyList(),
            ),
            confirmedOptionGroups = setOf("caster-a", "caster-b", "empty"),
        )

        val valid = field.withRuntimeProfileValidation(
            mapOf("casterProfileId" to "caster-a", "mountpoint" to "TUBO00CZE0"),
        )
        val unlisted = field.withRuntimeProfileValidation(
            mapOf("casterProfileId" to "caster-b", "mountpoint" to "TUBO00CZE0"),
        )

        assertFalse(valid.hasError)
        assertFalse(unlisted.hasError)
        assertTrue(unlisted.helperText.orEmpty().contains("Not listed"))
        assertEquals(listOf("GOPE00CZE0"), unlisted.optionItems.map { it.value })
        assertTrue(field.withRuntimeProfileValidation(
            mapOf("casterProfileId" to "empty", "mountpoint" to "TUBO00CZE0"),
        ).helperText.orEmpty().contains("Not listed"))
        assertTrue(field.withRuntimeProfileValidation(
            mapOf("casterProfileId" to "stale", "mountpoint" to "TUBO00CZE0"),
        ).helperText.orEmpty().contains("No current"))
        assertTrue(field.withRuntimeProfileValidation(
            mapOf("casterProfileId" to "caster-b", "mountpoint" to "Bad name"),
        ).hasError)
    }

    @Test
    fun `ntrip source upload username is preserved but disabled for v1`() {
        val field = EditableProfileField(
            key = "username",
            label = "Username",
            value = "base01",
            sourceUploadUsername = true,
        )

        val v1 = field.withRuntimeProfileValidation(
            mapOf("protocolPolicy" to "NTRIP_V1_ONLY", "username" to "base01"),
        )
        val v2 = field.withRuntimeProfileValidation(
            mapOf("protocolPolicy" to "NTRIP_V2_ONLY", "username" to "base01"),
        )

        assertEquals("base01", v1.value)
        assertTrue(v1.readOnly)
        assertTrue(v1.label.contains("not used", ignoreCase = true))
        assertTrue(v1.helperText.orEmpty().contains("not sent", ignoreCase = true))
        assertEquals("base01", v2.value)
        assertFalse(v2.readOnly)
        assertEquals("Username", v2.label)
    }

    @Test
    fun `ntrip correction download username remains editable for v1`() {
        val field = EditableProfileField(
            key = "username",
            label = "Username",
            value = "rover",
        )

        val rendered = field.withRuntimeProfileValidation(
            mapOf("protocolPolicy" to "NTRIP_V1_ONLY", "username" to "rover"),
        )

        assertEquals("rover", rendered.value)
        assertFalse(rendered.readOnly)
        assertEquals("Username", rendered.label)
        assertEquals(null, rendered.helperText)
    }

    @Test
    fun `rtk2go safety state follows unsaved host value`() {
        val field = EditableProfileField(
            key = "safetyRulesEnabled",
            label = "RTK2go safety rules",
            value = "false",
            boolean = true,
            casterUploadSafety = true,
        )

        val forced = field.withRuntimeProfileValidation(
            mapOf("host" to "rtk2go.com", "safetyRulesEnabled" to "false"),
        )
        val manual = field.withRuntimeProfileValidation(
            mapOf("host" to "private.example.org", "safetyRulesEnabled" to "false"),
        )

        assertEquals("true", forced.value)
        assertTrue(forced.readOnly)
        assertTrue(forced.label.contains("required", ignoreCase = true))
        assertTrue(forced.helperText.orEmpty().contains("enforced", ignoreCase = true))
        assertEquals("false", manual.value)
        assertFalse(manual.readOnly)
        assertEquals("RTK2go safety rules", manual.label)
    }

    @Test
    fun `profile list row can expose warning state`() {
        val row = ProfileListRow(
            id = "mount",
            name = "Mount",
            isProtected = false,
            hasLocalOverrides = false,
            warningText = SuspectInvalidMountpointWarning,
        )

        assertTrue(row.hasWarning)
        assertEquals(SuspectInvalidMountpointWarning, row.warningText)
    }

    @Test
    fun `profile editor cannot save while field has validation error`() {
        val fields = listOf(
            EditableProfileField(
                key = "mountpoint",
                label = "Mountpoint",
                value = "OLD",
                errorText = "Mountpoint is not in the selected caster sourcetable.",
            ),
        )

        assertFalse(canSaveProfileEditor(fields))
    }

    @Test
    fun `validation emits typed transitions without copying field content or repeating a stable issue`() {
        val delay = EditableProfileField("fixedReconnectDelaySeconds", "Fixed retry delay", "10")
        val invalid = delay.withRuntimeProfileValidation(mapOf(delay.key to "private-invalid-input"))
        val otherInvalid = delay.withRuntimeProfileValidation(mapOf(delay.key to "9"))
        val corrected = delay.withRuntimeProfileValidation(mapOf(delay.key to "10"))
        assertTrue(invalid.hasError)
        assertFalse(corrected.hasError)
        val owner = ProfileEditorFindingTransitions()
        val events = mutableListOf<ProfileEditorFinding>()
        for (field in listOf(invalid, otherInvalid, corrected, invalid)) {
            owner.accept(setOfNotNull(field.validationFinding)) { events.add(it) }
        }
        assertEquals(List(2) { ProfileEditorFinding.INVALID_FIXED_RETRY_DELAY }, events)
    }

    @Test
    fun `profile editor actions are non destructive by default`() {
        val action = ProfileEditorAction(label = "Refresh", onClick = {})

        assertFalse(action.destructive)
    }
}
