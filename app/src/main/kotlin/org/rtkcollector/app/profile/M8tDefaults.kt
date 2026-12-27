package org.rtkcollector.app.profile

import org.rtkcollector.core.session.ObservationStorage
import org.rtkcollector.core.solution.SolutionSourcePolicy

internal object M8tDefaults {
    const val FAMILY = "ublox-m8t"
    const val RAW_RTKLIB_ID = "ublox-m8t-rover-rtklib"
    private const val NATIVE_USB_ID = "ublox-m8t-native-usb"
    private const val PREFERRED_MOCK_ID = "solution-m8t-rtklib-preferred"

    private data class Preset(val id: String, val label: String, val rtklib: Boolean, val raw: Boolean, val mock: Boolean) {
        val outputId get() = "$id-outputs"
    }

    private val presets = listOf(
        Preset("ublox-m8t-raw", "Raw recording", rtklib = false, raw = true, mock = false),
        Preset(RAW_RTKLIB_ID, "Raw + RTKLIB", rtklib = true, raw = true, mock = false),
        Preset("ublox-m8t-raw-rtklib-mock", "Raw + RTKLIB + Mock GPS", rtklib = true, raw = true, mock = true),
        Preset("ublox-m8t-rtklib-no-raw", "RTKLIB (no raw)", rtklib = true, raw = false, mock = false),
        Preset("ublox-m8t-rtklib-mock-no-raw", "RTKLIB + Mock GPS (no raw)", rtklib = true, raw = false, mock = true),
    )

    val usbProfile = UsbBaudProfile(
        id = NATIVE_USB_ID, name = "u-blox M8T native USB",
        profileBaud = 9_600, serialBaud = 9_600, usbVid = 0x1546,
        isProtected = true, nativeUbloxOnly = true,
    )

    val preferredMockPolicy = SolutionPolicyProfile(
        id = PREFERRED_MOCK_ID, name = "RTKLIB screen, prefer RTKLIB for Mock GPS",
        screenPolicy = SolutionSourcePolicy.RTKLIB_ONLY,
        mockPolicy = SolutionSourcePolicy.RTKLIB_PREFERRED, isProtected = true,
    )

    fun outputs(): List<RecordingPolicyProfile> = presets.map { preset ->
        RecordingPolicyProfile(
            id = preset.outputId, name = "M8T ${preset.label}",
            recordReceiverRx = preset.raw, recordTxToReceiver = true,
            recordNtripCorrectionInput = preset.raw && preset.rtklib,
            exportNmea = preset.raw || preset.mock,
            exportJsonSolution = preset.raw,
            enableMockLocation = preset.mock, mockLocationRateHz = 1, isProtected = true,
            observationStorage = if (preset.raw) ObservationStorage.RAW else ObservationStorage.SOLUTION_ONLY,
        )
    }

    fun sets(): List<RecordingSettingsSet> = presets.map { preset ->
        RecordingSettingsSet(
            id = preset.id, name = "M8T ${preset.label}",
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
                preset.mock -> ProfileReference(preferredMockPolicy.id, preferredMockPolicy.name)
                preset.rtklib -> ProfileReference("solution-rtklib", "RTKLIB solution only")
                else -> ProfileReference("solution-device-internal", "Device internal solution only")
            },
            recordingOutputProfileRef = ProfileReference(preset.outputId, "M8T ${preset.label}"),
            storageProfileRef = ProfileReference(ProfileStores.DEFAULT_STORAGE_PROFILE_ID, "App-private external storage"),
            isProtected = true,
        ).withWorkflowActivationMode(WorkflowActivationMode.SELECT_CHANGEABLE)
    }

    fun clearsSourceOnActivation(set: RecordingSettingsSet): Boolean =
        set.isProtected && set.workflowId == "rover-rtklib" && set.ntripMountpointProfileRef == null &&
            sets().any { it.id == set.id && it.workflowId == set.workflowId }
}
