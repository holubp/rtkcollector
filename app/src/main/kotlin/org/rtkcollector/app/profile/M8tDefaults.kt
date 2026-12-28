package org.rtkcollector.app.profile

import org.rtkcollector.core.session.ObservationStorage
import org.rtkcollector.core.solution.SolutionSourcePolicy

internal object M8tDefaults {
    const val FAMILY = "ublox-m8t"
    const val RAW_RTKLIB_ID = "ublox-m8t-rover-rtklib"
    private const val NATIVE_USB_ID = "ublox-m8t-native-usb"
    private const val PREFERRED_MOCK_ID = "solution-m8t-rtklib-preferred"

    private data class Preset(
        val id: String, val label: String, val rtklib: Boolean, val raw: Boolean, val mock: Boolean,
    ) {
        val outputId get() = "$id-outputs"
        val name get() = "u-blox M8T $label"
    }

    private val presets = listOf(
        Preset("ublox-m8t-raw", "Plain rover", rtklib = false, raw = true, mock = false),
        Preset("ublox-m8t-plain-rover-mock", "Plain rover + Mock GPS", rtklib = false, raw = true, mock = true),
        Preset(RAW_RTKLIB_ID, "Rover + RTKLIB", rtklib = true, raw = true, mock = false),
        Preset("ublox-m8t-raw-rtklib-mock", "Rover + RTKLIB + Mock GPS", rtklib = true, raw = true, mock = true),
    )
    private val solutionOnly = listOf(
        Preset("ublox-m8t-rtklib-no-raw", "RTKLIB (no raw)", rtklib = true, raw = false, mock = false),
        Preset("ublox-m8t-rtklib-mock-no-raw", "RTKLIB + Mock GPS (no raw)", rtklib = true, raw = false, mock = true),
    )
    private val earlierFactoryLabels = mapOf(
        "ublox-m8t-raw" to "M8T Raw recording",
        RAW_RTKLIB_ID to "M8T Raw + RTKLIB",
        "ublox-m8t-raw-rtklib-mock" to "M8T Raw + RTKLIB + Mock GPS",
    )

    val usbProfile = UsbBaudProfile(
        id = NATIVE_USB_ID, name = "u-blox M8T native USB",
        profileBaud = 9_600, serialBaud = 9_600, usbVid = 0x1546,
        isProtected = true, nativeUbloxOnly = true,
    )

    val roverSolver = RtklibProfile(
        id = ProfileStores.RTKLIB_ROVER_KINEMATIC_PROFILE_ID, name = "RTKLIB rover kinematic RTK",
        enabled = true, preset = RtklibProfile.PRESET_ROVER_KINEMATIC_RTK,
        frequencyCount = 1, serverCycleMillis = 50, serverBufferBytes = 65_536,
        solutionBufferBytes = 65_536, isProtected = true,
    )
    val devicePolicy = SolutionPolicyProfile(
        id = "solution-device-internal", name = "Device internal solution only",
        screenPolicy = SolutionSourcePolicy.DEVICE_INTERNAL_ONLY,
        mockPolicy = SolutionSourcePolicy.DEVICE_INTERNAL_ONLY, isProtected = true,
    )
    val rawCommand get() = CommandProfile(
        id = ProfileStores.UBLOX_M8T_RAW_1HZ_PROFILE_ID, name = "u-blox M8T raw 1 Hz safe",
        receiverFamily = FAMILY, runtimeScript = ProfileStores.UBLOX_M8T_RAW_1HZ_SCRIPT,
        satelliteTelemetry = SatelliteTelemetryCapability.UBLOX_NAV_SAT, isProtected = true,
    )
    val mockCommand get() = CommandProfile(
        id = ProfileStores.UBLOX_M8T_RAW_STATUS_MOCK_PROFILE_ID, name = "u-blox M8T raw + status/mock",
        receiverFamily = FAMILY, runtimeScript = ProfileStores.UBLOX_M8T_RAW_STATUS_MOCK_SCRIPT,
        satelliteTelemetry = SatelliteTelemetryCapability.UBLOX_NAV_SAT, isProtected = true,
    )

    val strictScreenPreferredMockPolicy = SolutionPolicyProfile(
        id = PREFERRED_MOCK_ID, name = "RTKLIB screen, prefer RTKLIB for Mock GPS",
        screenPolicy = SolutionSourcePolicy.RTKLIB_ONLY,
        mockPolicy = SolutionSourcePolicy.RTKLIB_PREFERRED, isProtected = true,
    )
    val preferredMockPolicy = strictScreenPreferredMockPolicy.copy(
        id = "solution-m8t-rtklib-receiver-fallback", name = "RTKLIB first, receiver fallback",
        screenPolicy = SolutionSourcePolicy.RTKLIB_PREFERRED,
    )
    val rc20ReusedPolicyId = preferredMockPolicy.copy(id = PREFERRED_MOCK_ID)

    fun outputs(): List<RecordingPolicyProfile> = (presets + solutionOnly).map(::outputProfile)

    private fun outputProfile(preset: Preset): RecordingPolicyProfile =
        RecordingPolicyProfile(
            id = preset.outputId, name = preset.name,
            recordReceiverRx = preset.raw, recordTxToReceiver = true,
            recordNtripCorrectionInput = preset.raw && preset.rtklib,
            exportNmea = preset.raw || preset.mock,
            exportJsonSolution = preset.raw,
            enableMockLocation = preset.mock, mockLocationRateHz = 1, isProtected = true,
            observationStorage = if (preset.raw) ObservationStorage.RAW else ObservationStorage.SOLUTION_ONLY,
        )

    fun sets(): List<RecordingSettingsSet> = presets.map(::settingsSet)

    fun withUnshadowedRawOutputs(
        defaults: List<RecordingPolicyProfile>,
        stored: List<RecordingPolicyProfile>,
    ): List<RecordingPolicyProfile> = defaults.map { default ->
        if (presets.any { it.outputId == default.id }) unshadowedRawOutput(default, stored) else default
    }

    private fun unshadowedRawOutput(
        factory: RecordingPolicyProfile,
        stored: List<RecordingPolicyProfile>,
    ): RecordingPolicyProfile {
        val earlierName = presets.single { it.outputId == factory.id }.let { earlierFactoryLabels[it.id] }
        return factory.unshadow(stored, RecordingPolicyProfile::id, { row, id -> row.copy(id = id) }) { row, expected ->
            (row.name == expected.name || row.name == earlierName) && row.copy(name = expected.name) == expected
        }
    }

    // Both the live getters and the backup copy resolve these IDs from the same materialized lists.
    fun factoryDependencyIds(
        commands: List<CommandProfile>,
        usb: List<UsbBaudProfile>,
        solvers: List<RtklibProfile>,
        policies: List<SolutionPolicyProfile>,
        outputs: List<RecordingPolicyProfile>,
    ): Map<String, String> = buildMap {
        listOf(rawCommand, mockCommand).forEach { factory ->
            put(factory.id, factory.unshadow(commands, CommandProfile::id) { row, id -> row.copy(id = id) }.id)
        }
        put(usbProfile.id, usbProfile.unshadow(usb, UsbBaudProfile::id) { row, id -> row.copy(id = id) }.id)
        put(roverSolver.id, roverSolver.unshadow(solvers, RtklibProfile::id) { row, id -> row.copy(id = id) }.id)
        listOf(preferredMockPolicy, devicePolicy).forEach { factory ->
            put(factory.id, factory.unshadow(policies, SolutionPolicyProfile::id) { row, id -> row.copy(id = id) }.id)
        }
        presets.forEach { preset ->
            put(preset.outputId, unshadowedRawOutput(outputProfile(preset), outputs).id)
        }
    }

    fun withFactoryReferences(
        set: RecordingSettingsSet,
        factoryIds: Map<String, String>,
    ): RecordingSettingsSet {
        val preset = presets.singleOrNull { it.ownsSetId(set.id) } ?: return set
        if (!matchesFactory(set, preset) && !isLegacyPlainFactoryChooser(set)) return set
        val factory = settingsSet(preset)
        fun ProfileReference.withFactoryId(expected: ProfileReference?): ProfileReference {
            if (expected == null || withoutFactoryAliasOf(expected).id != expected.id) return this
            return factoryIds[expected.id]?.let { copy(id = it) } ?: this
        }
        return set.copy(
            commandProfileRef = set.commandProfileRef.withFactoryId(factory.commandProfileRef),
            usbBaudProfileRef = set.usbBaudProfileRef.withFactoryId(factory.usbBaudProfileRef),
            rtklibProfileRef = set.rtklibProfileRef?.withFactoryId(factory.rtklibProfileRef),
            solutionPolicyProfileRef = set.solutionPolicyProfileRef?.withFactoryId(factory.solutionPolicyProfileRef),
            recordingOutputProfileRef = set.recordingOutputProfileRef.withFactoryId(factory.recordingOutputProfileRef),
        )
    }

    fun withUnshadowedRtklibFactory(
        defaults: List<RecordingSettingsSet>,
        stored: List<RecordingSettingsSet>,
    ): List<RecordingSettingsSet> {
        val factory = defaults.singleOrNull { it.id == RAW_RTKLIB_ID && it.isProtected } ?: return defaults
        val occupiesFactoryId = stored.any { it.id == factory.id && !it.isProtected }
        val preset = presets.single { it.id == factory.id }
        val existing = stored.firstOrNull { it.id.isFactoryAliasOf(factory.id) && matchesFactory(it, preset) }
        if (!occupiesFactoryId && (existing == null || stored.any { it.id == factory.id })) return defaults
        val aliasId = existing?.id ?: factoryAliases(factory.id).first { candidate -> stored.none { it.id == candidate } }
        return defaults.map { if (it.id == factory.id) factory.copy(id = aliasId) else it }
    }

    fun solutionOnlyOutputId(mock: Boolean): String = solutionOnly.single { it.mock == mock }.outputId

    fun isLegacyPlainFactoryChooser(set: RecordingSettingsSet): Boolean {
        if (!set.isProtected || set.id != RAW_RTKLIB_ID) return false
        if (set.workflowId != "plain-rover" ||
            set.workflowActivationMode() != WorkflowActivationMode.LET_USER_SELECT_BEFORE_START) return false
        val repaired = set.copy(workflowId = "rover-rtklib")
            .withWorkflowActivationMode(WorkflowActivationMode.SELECT_CHANGEABLE)
        return !set.overrides.hasChanges && matchesFactory(repaired, presets.single { it.id == RAW_RTKLIB_ID })
    }

    fun migrateFactorySetName(stored: RecordingSettingsSet): RecordingSettingsSet {
        if (!stored.isProtected || stored.receiverProfileId != FAMILY) return stored
        val preset = (presets + solutionOnly).singleOrNull { it.ownsSetId(stored.id) } ?: return stored
        val factory = settingsSet(preset).copy(id = stored.id)
        if (preset.raw) {
            if (!matchesFactory(stored, preset)) return stored
            val storedPolicy = stored.solutionPolicyProfileRef
            val canonicalPolicy = factory.solutionPolicyProfileRef
            return stored.copy(
                name = factory.name,
                solutionPolicyProfileRef = storedPolicy?.takeIf {
                    it.withoutFactoryAliasOf(canonicalPolicy) == canonicalPolicy
                } ?: canonicalPolicy,
                recordingOutputProfileRef = stored.recordingOutputProfileRef.copy(name = factory.recordingOutputProfileRef.name),
            )
        }
        val previousLabel = "M8T ${preset.label}"
        val previous = factory.copy(name = previousLabel, solutionPolicyProfileRef = previousRtklibPolicy(preset),
            recordingOutputProfileRef = factory.recordingOutputProfileRef.copy(name = previousLabel))
        if (stored != previous && stored != previous.copy(solutionPolicyProfileRef = rc20ReusedPolicyId.reference())) return stored
        return stored.copy(name = factory.name, isProtected = false)
    }

    private fun matchesFactory(set: RecordingSettingsSet, preset: Preset): Boolean {
        val factory = settingsSet(preset).copy(id = set.id)
        val shape = set.copy(
            overrides = SettingsSetOverrides(),
            commandProfileRef = set.commandProfileRef.withoutFactoryAliasOf(factory.commandProfileRef),
            usbBaudProfileRef = set.usbBaudProfileRef.withoutFactoryAliasOf(factory.usbBaudProfileRef),
            rtklibProfileRef = set.rtklibProfileRef?.withoutFactoryAliasOf(factory.rtklibProfileRef),
            solutionPolicyProfileRef = set.solutionPolicyProfileRef?.withoutFactoryAliasOf(factory.solutionPolicyProfileRef),
            recordingOutputProfileRef = set.recordingOutputProfileRef.withoutFactoryAliasOf(factory.recordingOutputProfileRef),
        )
        val policies = if (preset.rtklib) {
            listOf(factory.solutionPolicyProfileRef, previousRtklibPolicy(preset), rc20ReusedPolicyId.reference())
        } else listOf(factory.solutionPolicyProfileRef)
        return policies.any { policy ->
            val template = factory.copy(solutionPolicyProfileRef = policy)
            shape == template || earlierFactoryLabels[preset.id]?.let { label ->
                shape == template.copy(name = label, recordingOutputProfileRef = template.recordingOutputProfileRef.copy(name = label))
            } == true
        }
    }

    private fun Preset.ownsSetId(candidate: String): Boolean =
        candidate == id || (id == RAW_RTKLIB_ID && candidate.isFactoryAliasOf(id))

    private fun ProfileReference.withoutFactoryAliasOf(factory: ProfileReference?): ProfileReference =
        if (factory != null && id.isFactoryAliasOf(factory.id)) copy(id = factory.id) else this

    private fun SolutionPolicyProfile.reference(): ProfileReference = ProfileReference(id, name)

    private fun previousRtklibPolicy(preset: Preset): ProfileReference = when {
        !preset.rtklib -> ProfileReference("solution-device-internal", "Device internal solution only")
        preset.mock -> strictScreenPreferredMockPolicy.reference()
        else -> ProfileReference("solution-rtklib", "RTKLIB solution only")
    }

    private fun settingsSet(preset: Preset): RecordingSettingsSet =
        RecordingSettingsSet(
            id = preset.id, name = preset.name,
            workflowId = if (preset.rtklib) "rover-rtklib" else "plain-rover",
            receiverProfileId = FAMILY,
            commandProfileRef = if (preset.mock) {
                ProfileReference(ProfileStores.UBLOX_M8T_RAW_STATUS_MOCK_PROFILE_ID, "u-blox M8T raw + status/mock")
            } else {
                ProfileReference(ProfileStores.UBLOX_M8T_RAW_1HZ_PROFILE_ID, "u-blox M8T raw 1 Hz safe")
            },
            usbBaudProfileRef = ProfileReference(usbProfile.id, usbProfile.name),
            rtklibProfileRef = if (preset.rtklib) {
                ProfileReference(roverSolver.id, roverSolver.name)
            } else null,
            solutionPolicyProfileRef = when {
                preset.rtklib -> preferredMockPolicy.reference()
                else -> devicePolicy.reference()
            },
            recordingOutputProfileRef = ProfileReference(preset.outputId, preset.name),
            storageProfileRef = ProfileReference(ProfileStores.DEFAULT_STORAGE_PROFILE_ID, "App-private external storage"),
            isProtected = true,
        ).withWorkflowActivationMode(WorkflowActivationMode.SELECT_CHANGEABLE)

    fun clearsSourceOnActivation(set: RecordingSettingsSet): Boolean {
        return set.workflowId == "rover-rtklib" && !set.overrides.hasChanges &&
            presets.any { it.ownsSetId(set.id) && matchesFactory(set, it) }
    }
}

private fun factoryAliases(id: String): Sequence<String> =
    sequenceOf("$id-factory") + generateSequence(2) { it + 1 }.map { "$id-factory-$it" }

internal fun String.isFactoryAliasOf(id: String): Boolean {
    val prefix = "$id-factory"
    return this == prefix || (startsWith("$prefix-") &&
        removePrefix("$prefix-").toIntOrNull()?.let { it >= 2 && this == "$prefix-$it" } == true)
}

internal fun <T> T.unshadow(
    stored: List<T>,
    idOf: (T) -> String,
    withId: (T, String) -> T,
): T = unshadow(stored, idOf, withId) { row, expected -> row == expected }

private fun <T> T.unshadow(
    stored: List<T>,
    idOf: (T) -> String,
    withId: (T, String) -> T,
    matchesFactory: (T, T) -> Boolean,
): T {
    val id = idOf(this)
    if (stored.any { idOf(it) == id && matchesFactory(it, this) }) return this
    val alias = stored.firstOrNull { row ->
        val rowId = idOf(row)
        rowId.isFactoryAliasOf(id) && matchesFactory(row, withId(this, rowId))
    }?.let(idOf)
    val target = alias ?: (sequenceOf(id) + factoryAliases(id)).first { candidate -> stored.none { idOf(it) == candidate } }
    return withId(this, target)
}
