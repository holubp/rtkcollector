package org.rtkcollector.app.ui.usb

import org.rtkcollector.app.profile.UsbBaudProfile
import org.rtkcollector.app.profile.isNativeUbloxUsb
import org.rtkcollector.app.usb.recordingUsbMismatchMessage

internal fun List<UsbDeviceChoice>.matchingReceivers(profile: UsbBaudProfile?): List<UsbDeviceChoice> =
    if (profile == null) emptyList() else filter { it.serialCandidate && profile.matchesUsb(it.vendorId, it.productId) }

internal fun List<UsbDeviceChoice>.resolveRecordingUsb(profile: UsbBaudProfile): UsbDeviceChoice? {
    val eligible = matchingReceivers(profile)
    return eligible.singleOrNull() ?: profile.usbDeviceName?.let { name ->
        eligible.singleOrNull { it.deviceName == name }
    }
}

internal fun List<UsbDeviceChoice>.recordingUsbMismatch(profile: UsbBaudProfile?, commandFamily: String?): String? =
    profile?.let { resolveRecordingUsb(it) }?.let { recordingUsbMismatchMessage(it.vendorId, it.productId, commandFamily) }

internal enum class HomeStatus(val accessibleName: String) {
    DISCONNECTED("USB receiver disconnected"),
    READY("Ready"),
    STARTING("Starting"),
    RECORDING("Recording"),
}

internal fun homeStatus(recording: Boolean, starting: Boolean, present: Boolean): HomeStatus = when {
    recording -> HomeStatus.RECORDING
    starting -> HomeStatus.STARTING
    !present -> HomeStatus.DISCONNECTED
    else -> HomeStatus.READY
}

internal enum class FirmwarePort { NATIVE_UBLOX, FTDI, BRIDGE }

// Keep in sync with usb_device_filter.xml. A bridge does not identify its attached receiver.
internal fun UsbDeviceChoice.firmwarePort(): FirmwarePort? = when {
    !serialCandidate -> null
    isNativeUbloxUsb(vendorId, productId) -> FirmwarePort.NATIVE_UBLOX
    vendorId == 0x0403 && productId in setOf(0x6001, 0x6010, 0x6011, 0x6014, 0x6015) -> FirmwarePort.FTDI
    vendorId == 0x10c4 && productId == 0xea60 ||
        vendorId == 0x1a86 && productId == 0x7523 ||
        vendorId == 0x067b && productId == 0x2303 -> FirmwarePort.BRIDGE
    else -> null
}

data class UsbDeviceChoice(
    val vendorId: Int,
    val productId: Int,
    val deviceName: String,
    val productName: String? = null,
    val serialCandidate: Boolean = true,
) {
    val label: String =
        listOfNotNull(
            productName?.takeIf { it.isNotBlank() },
            deviceName.takeIf { it.isNotBlank() },
            "VID:%04X PID:%04X".format(vendorId, productId),
        ).joinToString(" - ")

    fun toProfileValue(): String =
        listOf(vendorId.toString(), productId.toString(), deviceName, productName.orEmpty()).joinToString("\t")

    companion object {
        fun fromProfileValue(value: String): UsbDeviceChoice? {
            if (value.isBlank()) return null
            val parts = value.split('\t', limit = 4)
            if (parts.size < 3) return null
            return UsbDeviceChoice(
                vendorId = parts[0].toIntOrNull() ?: return null,
                productId = parts[1].toIntOrNull() ?: return null,
                deviceName = parts[2],
                productName = parts.getOrNull(3)?.takeIf { it.isNotBlank() },
            )
        }
    }
}

data class BaudSelectorState(
    val allowedBaudRates: List<Int> = ALLOWED_UM980_BAUD_RATES,
    val selectedBaudRate: Int = 230400,
) {
    init {
        require(selectedBaudRate in allowedBaudRates) {
            "Selected baud rate must be one of the allowed values."
        }
    }

    fun select(baudRate: Int): BaudSelectorState =
        copy(selectedBaudRate = baudRate)

    companion object {
        val ALLOWED_UM980_BAUD_RATES = listOf(4800, 9600, 14400, 19200, 38400, 57600, 115200, 128000, 230400, 256000, 460800, 921600)
    }
}

enum class UsbStartAccessAction {
    NO_DEVICE,
    REQUEST_PERMISSION,
    VERIFY_AND_START,
}

data class UsbStartAccessResult(
    val action: UsbStartAccessAction,
    val message: String,
)

object UsbStartAccessDecision {
    fun evaluate(
        deviceConnected: Boolean,
        permissionReportedGranted: Boolean,
    ): UsbStartAccessResult =
        when {
            !deviceConnected -> UsbStartAccessResult(
                action = UsbStartAccessAction.NO_DEVICE,
                message = "Selected USB receiver is not connected.",
            )
            !permissionReportedGranted -> UsbStartAccessResult(
                action = UsbStartAccessAction.REQUEST_PERMISSION,
                message = "USB permission requested. Approve the Android permission dialog, then press Start again.",
            )
            else -> UsbStartAccessResult(
                action = UsbStartAccessAction.VERIFY_AND_START,
                message = "USB permission reported granted; access will be verified on Start.",
            )
        }

    fun permissionRequestedMessage(recordingActive: Boolean = false): String =
        if (recordingActive) "USB permission requested. Approve the Android dialog; recording will retry reconnection automatically."
        else "USB permission requested. Approve the Android permission dialog, then press Start again."

    fun permissionDeniedMessage(recordingActive: Boolean = false): String =
        if (recordingActive) "USB permission was denied. Recording is waiting for USB access; approve it to resume."
        else "USB permission was denied. Approve USB access before starting recording."

    fun permissionGrantedMessage(recordingActive: Boolean = false): String =
        if (recordingActive) "USB permission granted. Recording will retry reconnection automatically."
        else "USB permission granted. Press Start again to begin recording."

    fun openFailureMessage(): String =
        "Android reports USB permission, but the receiver could not be opened. Reconnect the receiver, close other serial apps, then retry USB access."
}
