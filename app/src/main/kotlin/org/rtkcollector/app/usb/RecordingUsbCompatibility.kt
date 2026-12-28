package org.rtkcollector.app.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import org.rtkcollector.app.profile.isNativeUbloxUsb

/** USB descriptors can prove a native u-blox device, but not the receiver behind a bridge. */
internal fun recordingUsbMismatchMessage(vendorId: Int, productId: Int, commandFamily: String?): String? {
    if (!isNativeUbloxUsb(vendorId, productId)) return null
    val family = commandFamily.orEmpty().trim()
    if (!family.startsWith("um980", ignoreCase = true) && !family.startsWith("unicore", ignoreCase = true)) return null
    return "USB receiver/profile mismatch: native u-blox cannot use UM980 commands. " +
        "Select a u-blox command profile or connect the UM980 receiver."
}

internal class RecordingUsbMismatchException(message: String) : IllegalStateException(message)

/** Immutable setup constraint, applied to the live attachment rather than the selection parcel. */
internal class RecordingUsbOpenPolicy(
    private val commandFamily: String,
    private val nativeUbloxOnly: Boolean,
) {
    fun mismatch(device: UsbDevice): String? =
        recordingUsbMismatchMessage(device.vendorId, device.productId, commandFamily)

    fun requireCurrent(manager: UsbManager, expected: UsbDevice, expectedSerial: String? = null): UsbDevice {
        val actual = checkNotNull(manager.deviceList[expected.deviceName]) {
            "Selected USB receiver is no longer connected."
        }
        mismatch(actual)?.let { throw RecordingUsbMismatchException(it) }
        require(!nativeUbloxOnly || isNativeUbloxUsb(actual.vendorId, actual.productId)) {
            "The selected USB profile requires a native u-blox device."
        }
        check(actual.deviceId == expected.deviceId &&
            actual.vendorId == expected.vendorId && actual.productId == expected.productId) {
            "USB receiver changed before opening. Reconnect the selected receiver and try again."
        }
        check(manager.hasPermission(actual)) { "USB permission has not been granted for the current attachment." }
        check(expectedSerial == null || runCatching { actual.serialNumber }.getOrNull() == expectedSerial) {
            "USB serial number changed before opening. Reconnect the original receiver."
        }
        return actual
    }
}
