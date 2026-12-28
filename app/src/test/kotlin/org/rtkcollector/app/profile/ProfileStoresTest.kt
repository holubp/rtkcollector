package org.rtkcollector.app.profile

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfileStoresTest {
    @Test
    fun `settings set rename rejects protected built in`() {
        val profiles = listOf(RecordingSettingsSet.builtInRoverNtrip())

        assertThrows(IllegalArgumentException::class.java) {
            renameProfile(
                profiles = profiles,
                profileId = "um980-rover-ntrip",
                newName = "Renamed",
                idOf = RecordingSettingsSet::id,
                isProtectedOf = RecordingSettingsSet::isProtected,
            ) { profile, name -> profile.copy(name = name) }
        }
    }

    @Test
    fun `only UM980 rover defaults set both reliability thresholds to three`() {
        val roverIds = setOf(
            ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID,
            ProfileStores.UM980_BINARY_MULTI_HZ_RTKLIB_OBSVMB_PROFILE_ID,
            ProfileStores.UM980_ASCII_PPP_NMEA_PROFILE_ID,
            ProfileStores.UM980_ASCII_1HZ_RTK_PPP_PROFILE_ID,
        )
        val defaults = ProfileStores.defaultCommandProfilesForTests()
        assertTrue(defaults.map { it.id }.containsAll(roverIds))
        defaults.forEach { profile ->
            val commands = profile.runtimeScript.lines().filter { it.startsWith("CONFIG RTK RELIABILITY") }
            val expected = when {
                profile.id in roverIds -> listOf("CONFIG RTK RELIABILITY 3 3")
                profile.id == "um980-binary-reliability-recommended" -> listOf("CONFIG RTK RELIABILITY 4 3")
                profile.id in setOf("um980-binary-reliability-max-5", "um980-binary-reliability-max-15") ->
                    listOf("CONFIG RTK RELIABILITY 4 4")
                else -> emptyList()
            }
            assertEquals(expected, commands, profile.id)
        }
    }

    @Test
    fun `reliability upgrade refreshes a built in but preserves a named user copy`() {
        val defaults = ProfileStores.defaultCommandProfilesForTests()
        val current = defaults.single { it.id == ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID }
        val old = current.copy(runtimeScript = current.runtimeScript.replace("RELIABILITY 3 3", "RELIABILITY 3 1"))
        val custom = old.copyProfile("custom-rover", "My rover")
        val upgraded = ProfileStoreMigrations.commandProfiles(listOf(old, custom), defaults)
        assertEquals(current, upgraded.single { it.id == current.id })
        assertEquals(custom, upgraded.single { it.id == custom.id })
    }

    @Test
    fun `settings set json redacts secret material`() {
        val json = RecordingSettingsSet.builtInRoverNtrip()
            .copy(
                overrides = SettingsSetOverrides(
                    ntripCaster = NtripCasterOverride(secretId = "secret-1"),
                ),
            )
            .toJson()
            .toString()

        assertTrue(json.contains("secret-1"))
        assertTrue(!json.contains("password"))
    }

    @Test
    fun `renaming editable command profile updates name`() {
        val profiles = listOf(CommandProfile(id = "commands", name = "Original"))

        val renamed = renameProfile(
            profiles = profiles,
            profileId = "commands",
            newName = "Renamed",
            idOf = CommandProfile::id,
            isProtectedOf = CommandProfile::isProtected,
        ) { profile, name -> profile.copy(name = name) }

        assertEquals("Renamed", renamed.single().name)
    }

    @Test
    fun `protected command profile cannot be renamed`() {
        val profiles = listOf(CommandProfile(id = "commands", name = "Built-in", isProtected = true))

        assertThrows(IllegalArgumentException::class.java) {
            renameProfile(
                profiles = profiles,
                profileId = "commands",
                newName = "Renamed",
                idOf = CommandProfile::id,
                isProtectedOf = CommandProfile::isProtected,
            ) { profile, name -> profile.copy(name = name) }
        }
    }

    @Test
    fun `workflow profile defaults carry profile references`() {
        val defaults = WorkflowProfileDefaults(
            workflowId = "rover-ntrip",
            receiverProfileId = "um980",
            commandProfileId = "um980-binary-multihz",
            usbBaudProfileId = "um980-230400",
            ntripCasterProfileId = "caster",
            ntripMountpointProfileId = "mountpoint",
            recordingOutputProfileId = "default-record-everything",
            storageProfileId = "app-private",
        )

        defaults.validate()

        assertEquals("um980", defaults.receiverProfileId)
        assertEquals("um980-binary-multihz", defaults.commandProfileId)
        assertEquals("um980-230400", defaults.usbBaudProfileId)
        assertEquals("caster", defaults.ntripCasterProfileId)
        assertEquals("mountpoint", defaults.ntripMountpointProfileId)
        assertEquals("default-record-everything", defaults.recordingOutputProfileId)
        assertEquals("app-private", defaults.storageProfileId)
    }

    @Test
    fun `command profile json round trip preserves protected built in marker`() {
        val profile = CommandProfile(
            id = "um980-binary-multihz",
            name = "UM980 multi-Hz binary RTK+PPP",
            isProtected = true,
        )

        val decoded = CommandProfile.fromJson(profile.toJson())

        assertTrue(decoded.isProtected)
    }

    @Test
    fun `command profile reads legacy protected json field`() {
        val decoded = CommandProfile.fromJson(
            JSONObject()
                .put("id", "legacy")
                .put("name", "Legacy")
                .put("protected", true),
        )

        assertTrue(decoded.isProtected)
    }

    @Test
    fun `command profile json round trip preserves runtime script`() {
        val profile = CommandProfile(
            id = "um980-binary-multihz",
            name = "UM980 multi-Hz binary RTK+PPP",
            runtimeScript = ProfileStores.UM980_BINARY_MULTI_HZ_SCRIPT,
            satelliteTelemetry = SatelliteTelemetryCapability.UM980_BINARY,
        )

        val decoded = CommandProfile.fromJson(profile.toJson())

        assertEquals(SatelliteTelemetryCapability.UM980_BINARY, decoded.satelliteTelemetry)
        assertTrue(decoded.runtimeScript.contains("CONFIG PPP ENABLE E6-HAS"))
        assertTrue(decoded.runtimeScript.contains("MODE ROVER SURVEY"))
        assertTrue(decoded.runtimeScript.contains("CONFIG RTK TIMEOUT 120"))
        assertTrue(decoded.runtimeScript.contains("CONFIG RTK RELIABILITY 3 3"))
        assertTrue(decoded.runtimeScript.contains("BESTNAVB COM1 0.05"))
        assertTrue(decoded.runtimeScript.contains("ADRNAVB COM1 1"))
        assertTrue(decoded.runtimeScript.contains("PPPNAVB COM1 1"))
        assertTrue(decoded.runtimeScript.contains("RTKSTATUSB COM1 1"))
        assertTrue(decoded.runtimeScript.contains("RTCMSTATUSB COM1 ONCHANGED"))
        assertTrue(decoded.runtimeScript.contains("OBSVMCMPB COM1 0.5"))
        assertTrue(decoded.runtimeScript.contains("BESTSATB COM1 1"))
        assertTrue(decoded.runtimeScript.contains("STADOPB COM1 1"))
        assertFalse(decoded.runtimeScript.contains("SAVECONFIG", ignoreCase = true))
        assertFalse(decoded.runtimeScript.contains("NCOM20", ignoreCase = true))
    }

    @Test
    fun `legacy command profile json defaults to no satellite telemetry capability`() {
        val decoded = CommandProfile.fromJson(
            JSONObject()
                .put("id", "legacy")
                .put("name", "Legacy")
                .put("receiverFamily", "generic-nmea-rtcm"),
        )

        assertEquals(SatelliteTelemetryCapability.NONE, decoded.satelliteTelemetry)
    }

    @Test
    fun `new command profile has no hidden pre runtime init script`() {
        assertEquals("", CommandProfile(id = "commands", name = "Commands").initScript)
    }

    @Test
    fun `ascii ppp nmea profile contains requested ppp rtk and nmea commands`() {
        val script = ProfileStores.UM980_ASCII_PPP_NMEA_SCRIPT

        assertTrue(script.contains("CONFIG PPP ENABLE E6-HAS"))
        assertTrue(script.contains("CONFIG RTK TIMEOUT 120"))
        assertTrue(script.contains("GNGGA 0.05"))
        assertTrue(script.contains("PPPNAVA 1"))
        assertTrue(script.contains("ADRNAVA 1"))
        assertTrue(script.contains("RTKSTATUSA 1"))
        assertTrue(script.contains("RTCMSTATUSA ONCHANGED"))
        assertTrue(script.contains("TROPINFOA ONCHANGED"))
        assertFalse(script.contains("SAVECONFIG", ignoreCase = true))
    }

    @Test
    fun `um980 one hertz ascii profile contains ppp rtk monitoring`() {
        val script = ProfileStores.UM980_ASCII_1HZ_RTK_PPP_SCRIPT

        assertTrue(script.contains("UNLOG COM1"))
        assertTrue(script.contains("MODE ROVER SURVEY"))
        assertTrue(script.contains("GNGGA 1"))
        assertTrue(script.contains("PPPNAVA 1"))
        assertTrue(script.contains("RTKSTATUSA 1"))
        assertTrue(script.contains("RTCMSTATUSA ONCHANGED"))
        assertFalse(script.contains("SAVECONFIG", ignoreCase = true))
    }

    @Test
    fun `um980 base config profile contains base and rtcm outputs`() {
        val script = ProfileStores.UM980_BASE_CONFIG_SCRIPT

        assertTrue(script.contains("MODE BASE TIME 120 2.5"))
        assertTrue(script.contains("RTCM1006 COM1 10"))
        assertTrue(script.contains("RTCM1074 COM1 1"))
        assertTrue(script.contains("OBSVMCMPB COM1 0.5"))
        assertFalse(script.contains("SAVECONFIG", ignoreCase = true))
    }

    @Test
    fun `blank gga upload policy remains blank`() {
        val profile = NtripMountpointProfile(
            id = "mount",
            name = "Mount",
            casterProfileId = "caster",
            ggaUploadPolicy = "",
        )

        val decoded = NtripMountpointProfile.fromJson(profile.toJson())

        assertEquals("", decoded.ggaUploadPolicy)
    }

    @Test
    fun `ntrip caster secret id is bound to caster profile id`() {
        assertEquals("ntrip-caster-profile:caster-a", ntripCasterSecretId("caster-a"))
        assertEquals("ntrip-caster-profile:caster-b", ntripCasterSecretId("caster-b"))
        assertThrows(IllegalArgumentException::class.java) {
            ntripCasterSecretId("")
        }
    }

    @Test
    fun `copying ntrip caster assigns independent profile-bound secret id`() {
        val copied = NtripCasterProfile(
            id = "source",
            name = "Source",
            secretId = ntripCasterSecretId("source"),
            tlsVerification = org.rtkcollector.core.correction.NtripTlsVerification.Unsafe,
            unsafeTlsAcknowledged = true,
        ).copyProfile(id = "copy", name = "Copy")

        assertEquals("ntrip-caster-profile:copy", copied.secretId)
        assertFalse(copied.unsafeTlsAcknowledged)
    }

    @Test
    fun `NTRIP profile migration clears acknowledgement and persists disabled legacy custom CA`() {
        val migratedCaster = ProfileStoreMigrations.ntripCasterProfiles(
            profiles = listOf(
                NtripCasterProfile.fromJson(
                    JSONObject()
                        .put("id", "caster")
                        .put("name", "Caster")
                        .put("host", "private.example")
                        .put("tlsVerification", "CUSTOM_CA")
                        .put("customCaCertificateDer", "certificate-bytes")
                        .put("unsafeTlsAcknowledged", true),
                ),
            ),
            defaults = emptyList(),
        ).single()
        val migratedUpload = ProfileStoreMigrations.ntripCasterUploadProfiles(
            profiles = listOf(
                NtripCasterUploadProfile.fromJson(
                    JSONObject()
                        .put("id", "upload")
                        .put("name", "Upload")
                        .put("tlsVerification", "CUSTOM_CA")
                        .put("unsafeTlsAcknowledged", true),
                ),
            ),
            defaults = emptyList(),
        ).single()

        assertFalse(migratedCaster.unsafeTlsAcknowledged)
        assertEquals("UNSAFE", migratedCaster.toJson().getString("tlsVerification"))
        assertFalse(migratedCaster.toJson().has("customCaCertificateDer"))
        assertFalse(migratedUpload.unsafeTlsAcknowledged)
    }

    @Test
    fun `persisted NTRIP acknowledgement clears after endpoint or security change`() {
        val storedCaster = NtripCasterProfile(
            id = "caster", name = "Caster", host = "caster.example",
            tlsVerification = org.rtkcollector.core.correction.NtripTlsVerification.Unsafe,
            unsafeTlsAcknowledged = true,
        )
        val storedUpload = NtripCasterUploadProfile(
            id = "upload", name = "Upload", host = "upload.example",
            tlsVerification = org.rtkcollector.core.correction.NtripTlsVerification.Unsafe,
            unsafeTlsAcknowledged = true,
        )

        assertFalse(storedCaster.copy(host = "other.example").clearUnsafeAcknowledgementUnlessUnchanged(storedCaster)
            .unsafeTlsAcknowledged)
        assertFalse(storedCaster.copy(tlsVerification = org.rtkcollector.core.correction.NtripTlsVerification.SystemTrust)
            .clearUnsafeAcknowledgementUnlessUnchanged(storedCaster).unsafeTlsAcknowledged)
        assertFalse(storedUpload.copy(port = 2201).clearUnsafeAcknowledgementUnlessUnchanged(storedUpload)
            .unsafeTlsAcknowledged)
        assertFalse(storedUpload.copy(transportMode = org.rtkcollector.core.correction.NtripTransportMode.PLAINTEXT)
            .clearUnsafeAcknowledgementUnlessUnchanged(storedUpload).unsafeTlsAcknowledged)
    }

    @Test
    fun `former unsafe consent is always cleared`() {
        val caster = NtripCasterProfile(
            id = "caster", name = "Caster", host = "caster.example",
            tlsVerification = org.rtkcollector.core.correction.NtripTlsVerification.Unsafe,
            unsafeTlsAcknowledged = true,
        )
        val upload = NtripCasterUploadProfile(
            id = "upload", name = "Upload", host = "upload.example",
            tlsVerification = org.rtkcollector.core.correction.NtripTlsVerification.Unsafe,
            unsafeTlsAcknowledged = true,
        )
        assertFalse(caster.clearUnsafeAcknowledgementUnlessUnchanged(null, freshlyAcknowledgedInEditor = true)
            .unsafeTlsAcknowledged)
        assertFalse(upload.clearUnsafeAcknowledgementUnlessUnchanged(null, freshlyAcknowledgedInEditor = true)
            .unsafeTlsAcknowledged)
        assertFalse(caster.copy(transportMode = org.rtkcollector.core.correction.NtripTransportMode.PLAINTEXT)
            .clearUnsafeAcknowledgementUnlessUnchanged(null, freshlyAcknowledgedInEditor = true)
            .unsafeTlsAcknowledged)
        assertFalse(upload.copy(requiresTlsVerificationChoice = true)
            .clearUnsafeAcknowledgementUnlessUnchanged(null, freshlyAcknowledgedInEditor = true)
            .unsafeTlsAcknowledged)
    }

    @Test
    fun `reference lookup resolves solution policy profiles`() {
        val profile = SolutionPolicyProfile(
            id = "solution-rtklib",
            name = "RTKLIB solution only",
        )

        assertEquals(profile, listOf(profile).requireProfileReference("solution-rtklib", "solution policy profile"))
    }

    @Test
    fun `mountpoint display uses actual mountpoint not profile name`() {
        assertEquals(
            "n/a",
            NtripMountpointProfile(
                id = "mount",
                name = "TUBO00CZE0",
                casterProfileId = "caster",
                mountpoint = "",
            ).displayMountpoint(),
        )
        assertEquals(
            "TUBO00CZE0",
            NtripMountpointProfile(
                id = "mount",
                name = "Friendly name",
                casterProfileId = "caster",
                mountpoint = "TUBO00CZE0",
            ).displayMountpoint(),
        )
    }

    @Test
    fun `settings export password option defaults to redacted`() {
        assertTrue(SettingsSetExportOptions().passwordWarning == null)
        assertTrue(SettingsSetExportOptions(includePlaintextPasswords = true).passwordWarning!!.contains("Plaintext"))
    }

    @Test
    fun `migration rewrites old um980 command profile and appends ascii profile`() {
        val migrated = ProfileStoreMigrations.commandProfiles(
            profiles = listOf(
                CommandProfile(
                    id = ProfileStores.OLD_UM980_COMMAND_PROFILE_ID,
                    name = "UM980 default commands",
                    isProtected = true,
                ),
            ),
            defaults = listOf(
                CommandProfile(
                    id = ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID,
                    name = "UM980 multi-Hz binary RTK+PPP",
                    runtimeScript = ProfileStores.UM980_BINARY_MULTI_HZ_SCRIPT,
                    isProtected = true,
                ),
                CommandProfile(
                    id = ProfileStores.UM980_ASCII_PPP_NMEA_PROFILE_ID,
                    name = "UM980 multi-Hz ASCII RTK+PPP",
                    runtimeScript = ProfileStores.UM980_ASCII_PPP_NMEA_SCRIPT,
                    isProtected = true,
                ),
            ),
        )

        assertTrue(migrated.none { it.id == ProfileStores.OLD_UM980_COMMAND_PROFILE_ID })
        assertTrue(migrated.first { it.id == ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID }.runtimeScript.contains("BESTNAVB COM1 0.05"))
        assertTrue(migrated.first { it.id == ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID }.runtimeScript.contains("ADRNAVB COM1 1"))
        assertTrue(migrated.first { it.id == ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID }.runtimeScript.contains("PPPNAVB COM1 1"))
        assertTrue(migrated.first { it.id == ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID }.runtimeScript.contains("RTKSTATUSB COM1 1"))
        assertTrue(migrated.first { it.id == ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID }.runtimeScript.contains("RTCMSTATUSB COM1 ONCHANGED"))
        assertTrue(migrated.first { it.id == ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID }.runtimeScript.contains("BESTSATB COM1 1"))
        assertTrue(migrated.first { it.id == ProfileStores.UM980_ASCII_PPP_NMEA_PROFILE_ID }.runtimeScript.contains("CONFIG PPP ENABLE E6-HAS"))
        assertTrue(migrated.all { it.isProtected })
    }

    @Test
    fun `migration syncs built in profile id to canonical protected default`() {
        val migrated = ProfileStoreMigrations.commandProfiles(
            profiles = listOf(
                CommandProfile(
                    id = ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID,
                    name = "UM980 binary multi-Hz",
                    runtimeScript = """
                        UNLOG COM1
                        MODE ROVER
                        CONFIG PPP ENABLE E6-HAS
                        BESTNAVB COM1 0.05
                    """.trimIndent(),
                ),
            ),
            defaults = listOf(
                CommandProfile(
                    id = ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID,
                    name = "UM980 multi-Hz binary RTK+PPP",
                    runtimeScript = ProfileStores.UM980_BINARY_MULTI_HZ_SCRIPT,
                    isProtected = true,
                ),
            ),
        )

        val script = migrated.single().runtimeScript
        assertTrue(script.contains("PPPNAVB COM1 1"))
        assertTrue(script.contains("ADRNAVB COM1 1"))
        assertTrue(script.contains("RTKSTATUSB COM1 1"))
        assertTrue(script.contains("RTCMSTATUSB COM1 ONCHANGED"))
        assertFalse(script.contains("SAVECONFIG", ignoreCase = true))
        assertTrue(migrated.single().isProtected)
    }

    @Test
    fun `migration syncs legacy built in profile names to canonical protected defaults`() {
        val migrated = ProfileStoreMigrations.commandProfiles(
            profiles = listOf(
                CommandProfile(id = "old-binary", name = "UM980 binary multi-Hz"),
                CommandProfile(id = "old-ascii", name = "UM980 ASCII PPP/NMEA"),
                CommandProfile(id = "old-base", name = "UM980 Base"),
            ),
            defaults = listOf(
                CommandProfile(
                    id = ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID,
                    name = "UM980 multi-Hz binary RTK+PPP",
                    runtimeScript = ProfileStores.UM980_BINARY_MULTI_HZ_SCRIPT,
                    isProtected = true,
                ),
                CommandProfile(
                    id = ProfileStores.UM980_ASCII_PPP_NMEA_PROFILE_ID,
                    name = "UM980 multi-Hz ASCII RTK+PPP",
                    runtimeScript = ProfileStores.UM980_ASCII_PPP_NMEA_SCRIPT,
                    isProtected = true,
                ),
                CommandProfile(
                    id = ProfileStores.UM980_BASE_CONFIG_PROFILE_ID,
                    name = "UM980 base config",
                    runtimeScript = ProfileStores.UM980_BASE_CONFIG_SCRIPT,
                    isProtected = true,
                ),
            ),
        )

        assertEquals(
            listOf(
                ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID,
                ProfileStores.UM980_ASCII_PPP_NMEA_PROFILE_ID,
                ProfileStores.UM980_BASE_CONFIG_PROFILE_ID,
            ),
            migrated.map(CommandProfile::id),
        )
        assertTrue(migrated.all(CommandProfile::isProtected))
    }

    @Test
    fun `migration removes old fake mountpoint and blanks none gga policy`() {
        val migrated = ProfileStoreMigrations.ntripMountpointProfiles(
            profiles = listOf(
                NtripMountpointProfile(
                    id = ProfileStores.OLD_NTRIP_MOUNTPOINT_PROFILE_ID,
                    name = "NTRIP mountpoint",
                    casterProfileId = ProfileStores.DEFAULT_NTRIP_CASTER_PROFILE_ID,
                    isProtected = true,
                ),
                NtripMountpointProfile(
                    id = "real",
                    name = "Real",
                    casterProfileId = ProfileStores.DEFAULT_NTRIP_CASTER_PROFILE_ID,
                    mountpoint = "TUBO00CZE0",
                    ggaUploadPolicy = "NONE",
                ),
            ),
            defaults = emptyList(),
        )

        assertEquals(listOf("real"), migrated.map(NtripMountpointProfile::id))
        assertEquals("", migrated.single().ggaUploadPolicy)
    }

    @Test
    fun `migration rewrites old settings set profile references`() {
        val migrated = ProfileStoreMigrations.settingsSets(
            settingsSets = listOf(
                RecordingSettingsSet.builtInRoverNtrip().copy(
                    commandProfileRef = ProfileReference(ProfileStores.OLD_UM980_COMMAND_PROFILE_ID, "UM980 default commands"),
                    ntripMountpointProfileRef = ProfileReference(ProfileStores.OLD_NTRIP_MOUNTPOINT_PROFILE_ID, "NTRIP mountpoint"),
                    recordingOutputProfileRef = ProfileReference(ProfileStores.DEFAULT_RECORDING_POLICY_ID, "Default V1 recording policy"),
                ),
            ),
            defaults = emptyList(),
        )

        val set = migrated.single()
        assertEquals(ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID, set.commandProfileRef.id)
        assertEquals(null, set.ntripMountpointProfileRef)
        assertEquals("Default V1 recording outputs", set.recordingOutputProfileRef.name)
    }

    @Test
    fun `migration restores protected rover defaults without discarding explicit mountpoint override`() {
        val explicitMountpoint = ProfileReference("mount-user", "User mountpoint")
        val staleBuiltIn = RecordingSettingsSet.builtInRoverNtrip().copy(
            ntripMountpointProfileRef = ProfileReference("mount-remembered", "Remembered mountpoint"),
            ntripCasterUploadProfileRef = ProfileReference("upload-stale", "Stale upload"),
            baseCasterUploadEnabled = true,
            overrides = SettingsSetOverrides(
                ntripMountpointProfileRef = explicitMountpoint,
                ntripCasterUploadProfileRef = ProfileReference("upload-override", "Upload override"),
                baseCasterUploadEnabled = true,
                ntripCasterUpload = NtripCasterUploadOverride(host = "upload.example.org"),
            ),
        )

        val migrated = ProfileStoreMigrations.settingsSets(
            settingsSets = listOf(staleBuiltIn),
            defaults = RecordingSettingsSet.builtInDefaults(),
        ).single { it.id == staleBuiltIn.id }

        assertNull(migrated.ntripMountpointProfileRef)
        assertEquals(explicitMountpoint, migrated.overrides.ntripMountpointProfileRef)
        assertNull(migrated.ntripCasterUploadProfileRef)
        assertFalse(migrated.baseCasterUploadEnabled)
        assertNull(migrated.overrides.ntripCasterUploadProfileRef)
        assertNull(migrated.overrides.baseCasterUploadEnabled)
        assertNull(migrated.overrides.ntripCasterUpload)
    }

    @Test
    fun `migration leaves copied rover settings with predefined mountpoint unchanged`() {
        val copied = RecordingSettingsSet.builtInRoverNtrip().copy(
            id = "user-rover-ntrip",
            name = "My rover",
            ntripMountpointProfileRef = ProfileReference("mount-user", "User mountpoint"),
            isProtected = false,
        )

        val migrated = ProfileStoreMigrations.settingsSets(
            settingsSets = listOf(copied),
            defaults = RecordingSettingsSet.builtInDefaults(),
        ).single { it.id == copied.id }

        assertEquals(copied, migrated)
    }

    @Test
    fun `migration restores the default workflow and start eligibility for legacy M8T RTKLIB sets`() {
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(
            id = "ublox-m8t-rover-rtklib",
            name = "u-blox M8T rover + RTKLIB",
            workflowId = "plain-rover",
            workflowApplicationPolicy = WorkflowApplicationPolicy.LET_USER_SELECT,
            receiverProfileId = "ublox-m8t",
            commandProfileRef = ProfileReference(ProfileStores.UBLOX_M8T_RAW_1HZ_PROFILE_ID, "u-blox M8T raw 1 Hz safe"),
            ntripMountpointProfileRef = ProfileReference("mount", "TUBO"),
            rtklibProfileRef = ProfileReference("rtklib-rover-kinematic", "RTKLIB rover kinematic RTK"),
            optionPolicies = SettingsSetOptionPolicies.defaults()
                .withPolicy(ActiveSetupOptionKey.WORKFLOW, SettingsSetOptionPolicy.CHOOSE_ONCE_REMEMBER)
                .withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT, SettingsSetOptionPolicy.ASK_EVERY_TIME),
        )
        val partiallyMigrated = set.copy(
            workflowId = "rover-rtklib",
            workflowApplicationPolicy = WorkflowApplicationPolicy.SET_SPECIFIC,
        )
        val validUserSelection = partiallyMigrated.copy(workflowApplicationPolicy = WorkflowApplicationPolicy.LET_USER_SELECT)
        assertEquals(validUserSelection, ProfileStoreMigrations.settingsSets(listOf(validUserSelection), emptyList()).single())

        for (original in listOf(partiallyMigrated, partiallyMigrated.copy(ntripMountpointProfileRef = null))) {
            val migrated = ProfileStoreMigrations.settingsSets(listOf(original), emptyList()).single()
            val selections = ActiveSetupSelections(settingsSetId = migrated.id)
            assertEquals("rover-rtklib", migrated.workflowId)
            assertEquals("rover-rtklib", migrated.workflowIdAfterSettingsSetActivation(selections, "plain-rover"))
            assertNull(migrated.workflowActivationPolicyProblem())
            assertEquals(original.ntripMountpointProfileRef, migrated.ntripMountpointProfileRef)
            assertEquals(SettingsSetOptionPolicy.ASK_EVERY_TIME,
                migrated.optionPolicies.policyFor(ActiveSetupOptionKey.NTRIP_MOUNTPOINT))
            val chosen = selections.copy(transientChoices = mapOf(
                ActiveSetupOptionKey.NTRIP_MOUNTPOINT to SelectionChoice.profile("mount"),
            ))
            assertTrue(ActiveSetupResolver.resolve(migrated, chosen).canStart)
            assertEquals(migrated, ProfileStoreMigrations.settingsSets(listOf(migrated), emptyList()).single())
        }
        assertEquals(set, ProfileStoreMigrations.settingsSets(listOf(set), emptyList()).single())
        val factory = M8tDefaults.sets().single { it.id == M8tDefaults.RAW_RTKLIB_ID }
        val legacyFactory = factory.copy(workflowId = "plain-rover")
            .withWorkflowActivationMode(WorkflowActivationMode.LET_USER_SELECT_BEFORE_START)
        assertEquals(factory, ProfileStoreMigrations.settingsSets(listOf(legacyFactory), emptyList()).single())
        assertEquals(legacyFactory, ProfileStoreMigrations.settingsSets(listOf(legacyFactory), emptyList(),
            settingsSetIdsWithWorkflowChoices = setOf(factory.id)).single())
        val previousLabel = "M8T Raw + RTKLIB"
        val previousFactory = legacyFactory.copy(name = previousLabel,
            recordingOutputProfileRef = legacyFactory.recordingOutputProfileRef.copy(name = previousLabel))
        val firstPass = ProfileStoreMigrations.settingsSets(listOf(previousFactory), emptyList())
        assertEquals(listOf(factory), firstPass)
        assertEquals(firstPass, ProfileStoreMigrations.settingsSets(firstPass, emptyList()))
        val source = ActiveSetupOptionKey.NTRIP_MOUNTPOINT
        val selections = ActiveSetupSelections(factory.id).choose(factory, source, SelectionChoice.profile("previous"))
        assertEquals(emptyMap<ActiveSetupOptionKey, SelectionChoice>(), selections.onFreshActivation(firstPass.single()).activeChoices)
        val customPlain = set.copy(id = "user-plain-m8t", isProtected = false)
        assertEquals(customPlain, ProfileStoreMigrations.settingsSets(listOf(customPlain), emptyList()).single())
        assertEquals(set, ProfileStoreMigrations.settingsSets(listOf(set), emptyList(), enabledRtklibIds = emptySet()).single())
    }

    @Test
    fun `protected refresh preserves unrecognized same ID set content after reload`() {
        val defaults = RecordingSettingsSet.builtInDefaults()
        val base = defaults.single { it.id == M8tDefaults.RAW_RTKLIB_ID }
        val source = ProfileReference("custom-source", "Custom source")
        val usb = ProfileReference("bridge-baud", "My USB bridge")
        val customized = base.copy(
            ntripMountpointProfileRef = source,
            usbBaudProfileRef = usb,
            optionPolicies = base.optionPolicies
                .withPolicy(ActiveSetupOptionKey.USB_BAUD, SettingsSetOptionPolicy.LOCKED)
                .withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT, SettingsSetOptionPolicy.ASK_EVERY_TIME),
        ).withWorkflowActivationMode(WorkflowActivationMode.LET_USER_SELECT_EACH_RECORDING)
        for (original in listOf(customized, customized.copy(isProtected = false))) {
            val first = ProfileStoreMigrations.settingsSets(listOf(original), defaults)
            assertEquals(original, first.single { it.id == original.id })
            val officialRtklib = first.filter { it.id != original.id && it.isProtected && it.name == base.name }
            if (original.isProtected) {
                assertTrue(officialRtklib.isEmpty())
                assertEquals(defaults.map { it.id }.toSet(), first.map { it.id }.toSet())
            } else {
                val restored = officialRtklib.single()
                assertEquals(base, restored.copy(id = base.id))
                assertTrue(M8tDefaults.clearsSourceOnActivation(restored))
            }
            val serialized = first.map { RecordingSettingsSet.fromJson(it.toJson()) }
            assertEquals(first, ProfileStoreMigrations.settingsSets(serialized, defaults))
        }
    }
}
