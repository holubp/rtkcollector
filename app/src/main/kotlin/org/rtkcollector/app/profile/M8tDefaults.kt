package org.rtkcollector.app.profile

import org.rtkcollector.core.session.ObservationStorage
import org.rtkcollector.core.solution.SolutionSourcePolicy

internal object M8tDefaults {
    const val FAMILY = "ublox-m8t"
    const val RAW_RTKLIB_ID = "ublox-m8t-rover-rtklib"
    private const val RAW_RTKLIB_FACTORY_ALIAS = "ublox-m8t-rover-rtklib-factory"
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

    val preferredMockPolicy = SolutionPolicyProfile(
        id = PREFERRED_MOCK_ID, name = "RTKLIB first, receiver fallback",
        screenPolicy = SolutionSourcePolicy.RTKLIB_PREFERRED,
        mockPolicy = SolutionSourcePolicy.RTKLIB_PREFERRED, isProtected = true,
    )
    val previousPreferredMockPolicy = preferredMockPolicy.copy(
        name = "RTKLIB screen, prefer RTKLIB for Mock GPS", screenPolicy = SolutionSourcePolicy.RTKLIB_ONLY,
    )

    fun outputs(): List<RecordingPolicyProfile> = (presets + solutionOnly).map { preset ->
        RecordingPolicyProfile(
            id = preset.outputId, name = preset.name,
            recordReceiverRx = preset.raw, recordTxToReceiver = true,
            recordNtripCorrectionInput = preset.raw && preset.rtklib,
            exportNmea = preset.raw || preset.mock,
            exportJsonSolution = preset.raw,
            enableMockLocation = preset.mock, mockLocationRateHz = 1, isProtected = true,
            observationStorage = if (preset.raw) ObservationStorage.RAW else ObservationStorage.SOLUTION_ONLY,
        )
    }

    fun sets(): List<RecordingSettingsSet> = presets.map(::settingsSet)

    fun withUnshadowedRtklibFactory(
        defaults: List<RecordingSettingsSet>,
        stored: List<RecordingSettingsSet>,
    ): List<RecordingSettingsSet> {
        val factory = defaults.singleOrNull { it.id == RAW_RTKLIB_ID && it.isProtected } ?: return defaults
        val alias = factory.copy(id = RAW_RTKLIB_FACTORY_ALIAS)
        val occupiesFactoryId = stored.any { it.id == factory.id && !it.isProtected }
        val hasAlias = stored.any { it.id == alias.id && it.isProtected }
        if (!occupiesFactoryId && !hasAlias) return defaults
        return defaults.map { if (it.id == factory.id) alias else it }
    }

    fun solutionOnlyOutputId(mock: Boolean): String = solutionOnly.single { it.mock == mock }.outputId

    fun isLegacyPlainFactoryChooser(set: RecordingSettingsSet): Boolean {
        if (!set.isProtected || set.id != RAW_RTKLIB_ID) return false
        val factory = settingsSet(presets.single { it.id == RAW_RTKLIB_ID })
        val previousLabel = earlierFactoryLabels.getValue(RAW_RTKLIB_ID)
        val previous = factory.copy(name = previousLabel,
            solutionPolicyProfileRef = previousRtklibPolicy(presets.single { it.id == RAW_RTKLIB_ID }),
            recordingOutputProfileRef = factory.recordingOutputProfileRef.copy(name = previousLabel))
        fun RecordingSettingsSet.asLegacyChooser() = copy(workflowId = "plain-rover")
            .withWorkflowActivationMode(WorkflowActivationMode.LET_USER_SELECT_BEFORE_START)
        return listOf(factory, previous).any { template ->
            listOf(factory.solutionPolicyProfileRef, previous.solutionPolicyProfileRef).any { policy ->
                set == template.copy(solutionPolicyProfileRef = policy).asLegacyChooser()
            }
        }
    }

    fun migrateFactorySetName(stored: RecordingSettingsSet): RecordingSettingsSet {
        if (!stored.isProtected || stored.receiverProfileId != FAMILY) return stored
        val preset = (presets + solutionOnly).singleOrNull {
            it.id == stored.id || (it.id == RAW_RTKLIB_ID && stored.id == RAW_RTKLIB_FACTORY_ALIAS)
        } ?: return stored
        val factory = settingsSet(preset)
            .copy(id = stored.id)
        val previousPolicy = previousRtklibPolicy(preset)
        val oldPolicy = factory.copy(solutionPolicyProfileRef = previousPolicy)
        if (preset.raw && oldPolicy != factory && stored.copy(overrides = SettingsSetOverrides()) == oldPolicy) {
            return factory.copy(overrides = stored.overrides)
        }
        val previousLabel = earlierFactoryLabels[preset.id]
            ?: "M8T ${preset.label}".takeIf { !preset.raw } ?: return stored
        val previous = oldPolicy.copy(name = previousLabel,
            recordingOutputProfileRef = factory.recordingOutputProfileRef.copy(name = previousLabel))
        if (stored != previous && stored != previous.copy(solutionPolicyProfileRef = factory.solutionPolicyProfileRef)) return stored
        return if (preset.raw) factory else stored.copy(name = factory.name, isProtected = false)
    }

    private fun previousRtklibPolicy(preset: Preset): ProfileReference = when {
        !preset.rtklib -> ProfileReference("solution-device-internal", "Device internal solution only")
        preset.mock -> ProfileReference(previousPreferredMockPolicy.id, previousPreferredMockPolicy.name)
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
                ProfileReference(ProfileStores.RTKLIB_ROVER_KINEMATIC_PROFILE_ID, "RTKLIB rover kinematic RTK")
            } else null,
            solutionPolicyProfileRef = when {
                preset.rtklib -> ProfileReference(preferredMockPolicy.id, preferredMockPolicy.name)
                else -> ProfileReference("solution-device-internal", "Device internal solution only")
            },
            recordingOutputProfileRef = ProfileReference(preset.outputId, preset.name),
            storageProfileRef = ProfileReference(ProfileStores.DEFAULT_STORAGE_PROFILE_ID, "App-private external storage"),
            isProtected = true,
        ).withWorkflowActivationMode(WorkflowActivationMode.SELECT_CHANGEABLE)

    fun clearsSourceOnActivation(set: RecordingSettingsSet): Boolean {
        val comparable = if (set.id == RAW_RTKLIB_FACTORY_ALIAS) set.copy(id = RAW_RTKLIB_ID) else set
        return set.workflowId == "rover-rtklib" && sets().any { it == comparable }
    }
}
