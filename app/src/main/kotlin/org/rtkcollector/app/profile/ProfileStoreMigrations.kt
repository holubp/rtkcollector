package org.rtkcollector.app.profile


internal object ProfileStoreMigrations {
    fun commandProfiles(
        profiles: List<CommandProfile>,
        defaults: List<CommandProfile>,
    ): List<CommandProfile> {
        val isolated = defaults.filter { profile ->
            profile.id.isUm980ReliabilityPreset() || profile.id == ProfileStores.UBLOX_M8T_RAW_1HZ_PROFILE_ID ||
                profile.id == ProfileStores.UBLOX_M8T_RAW_STATUS_MOCK_PROFILE_ID
        }
        val legacy = defaults - isolated.toSet()
        val rewritten = profiles.map { profile ->
            val factory = isolated.firstOrNull { profile.id == it.id || profile.id.isFactoryAliasOf(it.id) }
            when {
                factory == null -> profile.canonicalBuiltInCommandProfile(legacy) ?: profile
                // Refresh a recognized protected factory in place, never a user or foreign occupant.
                profile.isProtected && profile.id == factory.id && profile.name == factory.name &&
                    profile.receiverFamily.equals(factory.receiverFamily, ignoreCase = true) -> factory
                else -> profile
            }
        }.distinctBy(CommandProfile::id)

        val factoryDefaults = defaults.map { row ->
            if (row in isolated) row.unshadow(rewritten, CommandProfile::id) { profile, id -> profile.copy(id = id) }
            else row
        }
        return rewritten.withMissingDefaults(factoryDefaults, CommandProfile::id)
    }

    fun usbBaudProfiles(
        profiles: List<UsbBaudProfile>,
        defaults: List<UsbBaudProfile>,
    ): List<UsbBaudProfile> =
        profiles.map { profile ->
            if (profile.id == ProfileStores.DEFAULT_USB_BAUD_PROFILE_ID) {
                profile.copy(isProtected = false)
            } else {
                profile
            }
        }.let { stored ->
            val factoryDefaults = defaults.map { row ->
                if (row.id == M8tDefaults.usbProfile.id) {
                    row.unshadow(stored, UsbBaudProfile::id) { profile, id -> profile.copy(id = id) }
                } else row
            }
            stored.withMissingDefaults(factoryDefaults, UsbBaudProfile::id)
        }

    fun ntripCasterProfiles(
        profiles: List<NtripCasterProfile>,
        defaults: List<NtripCasterProfile>,
    ): List<NtripCasterProfile> =
        profiles.map { profile ->
            profile.copy(
                isProtected = if (profile.id == ProfileStores.DEFAULT_NTRIP_CASTER_PROFILE_ID) false else profile.isProtected,
                unsafeTlsAcknowledged = if (profile.needsSecurityPersistenceMigration) false else profile.unsafeTlsAcknowledged,
                needsSecurityPersistenceMigration = false,
            )
        }.withMissingDefaults(defaults, NtripCasterProfile::id)

    fun ntripCasterUploadProfiles(
        profiles: List<NtripCasterUploadProfile>,
        defaults: List<NtripCasterUploadProfile>,
    ): List<NtripCasterUploadProfile> =
        profiles.map { profile ->
            if (profile.needsSecurityPersistenceMigration) {
                profile.copy(
                    unsafeTlsAcknowledged = false,
                    needsSecurityPersistenceMigration = false,
                )
            } else {
                profile
            }
        }.withMissingDefaults(defaults, NtripCasterUploadProfile::id)

    fun ntripMountpointProfiles(
        profiles: List<NtripMountpointProfile>,
        defaults: List<NtripMountpointProfile>,
    ): List<NtripMountpointProfile> =
        profiles
            .filterNot { it.id == ProfileStores.OLD_NTRIP_MOUNTPOINT_PROFILE_ID && it.mountpoint.isBlank() }
            .map { profile ->
                if (profile.id == ProfileStores.OLD_NTRIP_MOUNTPOINT_PROFILE_ID) {
                    profile.copy(isProtected = false, ggaUploadPolicy = profile.ggaUploadPolicy.blankOldNone())
                } else {
                    profile.copy(ggaUploadPolicy = profile.ggaUploadPolicy.blankOldNone())
                }
            }
            .withMissingDefaults(defaults, NtripMountpointProfile::id)

    fun recordingPolicyProfiles(
        profiles: List<RecordingPolicyProfile>,
        defaults: List<RecordingPolicyProfile>,
    ): List<RecordingPolicyProfile> =
        profiles.map { profile ->
            if (profile.id == ProfileStores.DEFAULT_RECORDING_POLICY_ID) {
                profile.copy(name = "Default V1 recording outputs", isProtected = false)
            } else {
                profile
            }
        }.let { stored ->
            stored.withMissingDefaults(M8tDefaults.withUnshadowedRawOutputs(defaults, stored), RecordingPolicyProfile::id)
        }

    fun rtklibProfiles(profiles: List<RtklibProfile>, defaults: List<RtklibProfile>): List<RtklibProfile> =
        profiles.withMissingDefaults(defaults.map { row ->
            if (row.id == M8tDefaults.roverSolver.id) {
                row.unshadow(profiles, RtklibProfile::id) { profile, id -> profile.copy(id = id) }
            } else row
        }, RtklibProfile::id)

    fun solutionPolicyProfiles(
        profiles: List<SolutionPolicyProfile>,
        defaults: List<SolutionPolicyProfile>,
    ): List<SolutionPolicyProfile> = profiles.map { profile ->
        if (profile == M8tDefaults.rc20ReusedPolicyId) M8tDefaults.strictScreenPreferredMockPolicy else profile
    }.let { stored ->
        val factoryDefaults = defaults.map { row ->
            if (row.id == M8tDefaults.preferredMockPolicy.id || row.id == M8tDefaults.devicePolicy.id) {
                row.unshadow(stored, SolutionPolicyProfile::id) { profile, id -> profile.copy(id = id) }
            } else row
        }
        stored.withMissingDefaults(factoryDefaults, SolutionPolicyProfile::id)
    }

    fun storageProfiles(
        profiles: List<StorageProfile>,
        defaults: List<StorageProfile>,
    ): List<StorageProfile> =
        profiles.map { profile ->
            if (profile.id == ProfileStores.DEFAULT_STORAGE_PROFILE_ID) {
                profile.copy(isProtected = false)
            } else {
                profile
            }
        }.withMissingDefaults(defaults, StorageProfile::id)

    fun settingsSets(
        settingsSets: List<RecordingSettingsSet>,
        defaults: List<RecordingSettingsSet>,
        enabledRtklibIds: Set<String> = setOf(ProfileStores.RTKLIB_ROVER_KINEMATIC_PROFILE_ID, ProfileStores.RTKLIB_TEMPORARY_BASE_STATIC_PROFILE_ID),
        settingsSetIdsWithWorkflowChoices: Set<String> = emptySet(),
        m8tFactoryIds: Map<String, String> = emptyMap(),
    ): List<RecordingSettingsSet> =
        settingsSets.map { settingsSet ->
            val normalized = M8tDefaults.migrateFactorySetName(settingsSet.copy(
                commandProfileRef = if (settingsSet.commandProfileRef.id == ProfileStores.OLD_UM980_COMMAND_PROFILE_ID) {
                    ProfileReference(ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID, "UM980 multi-Hz binary RTK+PPP")
                } else {
                    settingsSet.commandProfileRef
                },
                ntripMountpointProfileRef = settingsSet.ntripMountpointProfileRef
                    ?.takeUnless { it.id == ProfileStores.OLD_NTRIP_MOUNTPOINT_PROFILE_ID },
                recordingOutputProfileRef = if (settingsSet.recordingOutputProfileRef.id == ProfileStores.DEFAULT_RECORDING_POLICY_ID) {
                    settingsSet.recordingOutputProfileRef.copy(name = "Default V1 recording outputs")
                } else {
                    settingsSet.recordingOutputProfileRef
                },
            ))
            val canonical = defaults.firstOrNull { it.id == normalized.id && it.isProtected }
                ?.takeIf { normalized.recognizesProtectedDefault(it) }
            val repaired = normalized.repairRtklibWorkflow(enabledRtklibIds, normalized.id in settingsSetIdsWithWorkflowChoices,
                m8tFactoryIds[M8tDefaults.roverSolver.id])
            val refreshed = if (repaired == normalized) repaired else M8tDefaults.migrateFactorySetName(repaired)
            if (canonical != null) refreshed.restoreProtectedDefault(canonical) else refreshed
        }.let { stored ->
            val dualEngine = defaults.singleOrNull { it.id == RecordingSettingsSet.UM980_DUAL_ENGINE_ROVER_ID && it.isProtected }
            val solverId = m8tFactoryIds[M8tDefaults.roverSolver.id]
            stored.withMissingDefaults(M8tDefaults.withUnshadowedFactorySets(defaults, stored), RecordingSettingsSet::id)
                .map { set ->
                    M8tDefaults.withFactoryReferences(set, m8tFactoryIds).withDualEngineFactorySolver(dualEngine, solverId)
                }
        }
}

private fun String.blankOldNone(): String =
    if (equals("NONE", ignoreCase = true)) "" else this

internal fun NtripCasterProfile.clearUnsafeAcknowledgementUnlessUnchanged(
    persisted: NtripCasterProfile?,
    freshlyAcknowledgedInEditor: Boolean = false,
): NtripCasterProfile =
    copy(unsafeTlsAcknowledged = false)

internal fun NtripCasterUploadProfile.clearUnsafeAcknowledgementUnlessUnchanged(
    persisted: NtripCasterUploadProfile?,
    freshlyAcknowledgedInEditor: Boolean = false,
): NtripCasterUploadProfile =
    copy(unsafeTlsAcknowledged = false)

private fun String.normalizedProfileName(): String =
    trim().lowercase().replace(Regex("\\s+"), " ")

private fun String.isUm980ReliabilityPreset(): Boolean =
    this in setOf("um980-binary-reliability-recommended", "um980-binary-reliability-max-5", "um980-binary-reliability-max-15")

private fun CommandProfile.canonicalBuiltInCommandProfile(defaults: List<CommandProfile>): CommandProfile? {
    val defaultsById = defaults.associateBy(CommandProfile::id)
    val defaultsByName = defaults.associateBy { it.name.normalizedProfileName() }
    val canonicalId = when {
        id == ProfileStores.OLD_UM980_COMMAND_PROFILE_ID -> ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID
        defaultsById.containsKey(id) -> id
        else -> legacyBuiltInCommandProfileIdByName(name.normalizedProfileName())
    }
    return canonicalId?.let { defaultsById[it] } ?: defaultsByName[name.normalizedProfileName()]
}

private fun legacyBuiltInCommandProfileIdByName(name: String): String? =
    when (name) {
        "um980 binary multi-hz" -> ProfileStores.UM980_BINARY_MULTI_HZ_PROFILE_ID
        "um980 ascii ppp/nmea" -> ProfileStores.UM980_ASCII_PPP_NMEA_PROFILE_ID
        "um980 ascii ppp/nmea rtk" -> ProfileStores.UM980_ASCII_PPP_NMEA_PROFILE_ID
        "um980 base" -> ProfileStores.UM980_BASE_CONFIG_PROFILE_ID
        else -> null
    }

private fun RecordingSettingsSet.repairRtklibWorkflow(
    enabledRtklibIds: Set<String>,
    hasSavedWorkflowChoice: Boolean,
    factoryRoverSolverId: String?,
): RecordingSettingsSet {
    val rtklibId = rtklibProfileRef?.id ?: return this
    if (!receiverProfileId.equals(M8tDefaults.FAMILY, ignoreCase = true)) return this
    val workflowPolicy = optionPolicies.policyFor(ActiveSetupOptionKey.WORKFLOW)
    val oldPlainChooser = !hasSavedWorkflowChoice && M8tDefaults.isLegacyPlainFactoryChooser(this)
    val enabledFactorySolver = factoryRoverSolverId != null && factoryRoverSolverId in enabledRtklibIds
    if (rtklibId !in enabledRtklibIds && !(oldPlainChooser && enabledFactorySolver)) return this
    val partiallyRepaired = workflowId == "rover-rtklib" &&
        workflowApplicationPolicy == WorkflowApplicationPolicy.SET_SPECIFIC &&
        workflowPolicy in setOf(SettingsSetOptionPolicy.CHOOSE_ONCE_REMEMBER, SettingsSetOptionPolicy.ASK_EVERY_TIME)
    if (!oldPlainChooser && !partiallyRepaired) return this
    return copy(workflowId = "rover-rtklib").withWorkflowActivationMode(WorkflowActivationMode.SELECT_CHANGEABLE)
}

private fun RecordingSettingsSet.recognizesProtectedDefault(canonical: RecordingSettingsSet): Boolean {
    if (!isProtected || receiverProfileId != canonical.receiverProfileId) return false
    val shape = copy(overrides = SettingsSetOverrides())
    if (shape == canonical) return true
    // Older protected rover defaults persisted both the last mountpoint and uploader together.
    // A changed option policy, USB profile, or any other differing owner is not that shape.
    return canonical.id == "um980-rover-ntrip" && ntripMountpointProfileRef != null &&
        ntripCasterUploadProfileRef != null && baseCasterUploadEnabled &&
        shape.copy(ntripMountpointProfileRef = null, ntripCasterUploadProfileRef = null, baseCasterUploadEnabled = false) == canonical
}

private fun RecordingSettingsSet.withDualEngineFactorySolver(
    factory: RecordingSettingsSet?,
    solverId: String?,
): RecordingSettingsSet {
    if (factory == null || id != factory.id || !isProtected || solverId == null) return this
    val factoryRef = factory.rtklibProfileRef ?: return this
    val currentRef = rtklibProfileRef ?: return this
    if (currentRef.id != factoryRef.id && !currentRef.id.isFactoryAliasOf(factoryRef.id)) return this
    // Compare the entire saved template, also when reopening with a previously allocated alias.
    if (!copy(rtklibProfileRef = currentRef.copy(id = factoryRef.id)).recognizesProtectedDefault(factory)) return this
    return copy(rtklibProfileRef = currentRef.copy(id = solverId))
}

private fun RecordingSettingsSet.restoreProtectedDefault(canonical: RecordingSettingsSet): RecordingSettingsSet {
    val retainedOverrides = if (canonical.workflowId.isRoverWorkflow()) {
        overrides.copy(
            ntripCasterUploadProfileRef = null,
            baseCasterUploadEnabled = null,
            ntripCasterUpload = null,
        )
    } else {
        overrides
    }
    return canonical.copy(overrides = retainedOverrides)
}

private fun String.isRoverWorkflow(): Boolean =
    this == "plain-rover" || startsWith("rover-")

private fun List<CommandProfile>.required(id: String): CommandProfile =
    firstOrNull { it.id == id } ?: error("Missing default command profile '$id'.")

private inline fun <T> List<T>.withMissingDefaults(
    defaults: List<T>,
    idOf: (T) -> String,
): List<T> {
    val existingIds = map(idOf).toSet()
    return this + defaults.filterNot { idOf(it) in existingIds }
}
