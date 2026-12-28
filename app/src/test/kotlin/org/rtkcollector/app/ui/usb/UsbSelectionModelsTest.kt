package org.rtkcollector.app.ui.usb

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UsbSelectionModelsTest {
    @Test fun `Home explains a selected native u-blox and UM980 mismatch without changing presence`() {
        val profile = org.rtkcollector.app.profile.UsbBaudProfile("usb", "USB")
        val native = UsbDeviceChoice(0x1546, 0x01a7, "native", productName = "Bridge")
        val bridge = UsbDeviceChoice(0x10c4, 0xea60, "bridge", productName = "u-blox")
        val message = requireNotNull(listOf(native).recordingUsbMismatch(profile, "Unicore-N4"))
        assertTrue(message.contains("native u-blox"))
        assertEquals(message, listOf(native).recordingUsbMismatch(profile, "N4"))
        assertTrue(message.contains("UM980"))
        assertTrue(message.contains("select a u-blox command profile", ignoreCase = true))
        assertEquals(HomeStatus.READY, homeStatus(false, false, true))
        assertEquals(null, listOf(native).recordingUsbMismatch(profile, "ublox-m8t"))
        assertEquals(null, listOf(bridge).recordingUsbMismatch(profile, "um980"))
        assertEquals(null, listOf(native, bridge).recordingUsbMismatch(profile, "um980"))
        assertEquals(message, listOf(bridge, native)
            .recordingUsbMismatch(profile.copy(usbDeviceName = native.deviceName), "um980-n4"))
        assertEquals(null, emptyList<UsbDeviceChoice>().recordingUsbMismatch(profile, "um980"))
    }

    @Test fun `recording never chooses between identical USB adapters by list order`() {
        val profile = org.rtkcollector.app.profile.UsbBaudProfile("usb", "USB", usbVid = 1, usbPid = 2)
        val first = UsbDeviceChoice(1, 2, "first")
        val second = UsbDeviceChoice(1, 2, "second")
        val nonSerial = first.copy(deviceName = "nonserial", serialCandidate = false)
        val choices = listOf(nonSerial, first, second)
        assertEquals(null, choices.resolveRecordingUsb(profile))
        assertEquals(null, choices.reversed().resolveRecordingUsb(profile))
        assertEquals(second, choices.resolveRecordingUsb(profile.copy(usbDeviceName = second.deviceName)))
        assertEquals(null, choices.resolveRecordingUsb(profile.copy(usbDeviceName = nonSerial.deviceName)))
        assertEquals(first, listOf(first, nonSerial).resolveRecordingUsb(profile.copy(usbDeviceName = "old-port")))
    }

    @Test fun `unknown USB pairs do not admit a proprietary probe`() {
        assertEquals(null, UsbDeviceChoice(0x1234, 0xabcd, "other").firmwarePort())
        assertEquals(null, UsbDeviceChoice(0x1546, 0x01a8, "wrong", serialCandidate = false).firmwarePort())
        assertEquals(FirmwarePort.NATIVE_UBLOX, UsbDeviceChoice(0x1546, 0x01a8, "F9").firmwarePort())
        assertEquals(FirmwarePort.FTDI, UsbDeviceChoice(0x0403, 0x6015, "adapter").firmwarePort())
        assertEquals(FirmwarePort.BRIDGE, UsbDeviceChoice(0x10c4, 0xea60, "bridge").firmwarePort())
    }
    @Test fun `idle status needs a matching serial endpoint but recording and startup take priority`() {
        val profile = org.rtkcollector.app.profile.UsbBaudProfile("usb", "USB", usbVid = 1, usbPid = 2)
        val wrong = UsbDeviceChoice(1, 3, "other")
        val match = UsbDeviceChoice(1, 2, "receiver")
        assertEquals(HomeStatus.DISCONNECTED, homeStatus(false, false, false))
        assertEquals(HomeStatus.STARTING, homeStatus(false, true, false))
        assertEquals(HomeStatus.RECORDING, homeStatus(true, true, false))
        assertEquals(emptyList<UsbDeviceChoice>(), listOf(wrong).matchingReceivers(profile))
        assertEquals(emptyList<UsbDeviceChoice>(), listOf(match).matchingReceivers(null))
        assertEquals(listOf(match), listOf(wrong, match).matchingReceivers(profile))
        assertEquals(2, listOf(wrong, match).matchingReceivers(profile.copy(usbVid = null, usbPid = null)).size)
        assertEquals(HomeStatus.READY, homeStatus(false, false, true))
    }

    @Test fun `active recording permission guidance never asks user to restart recording`() {
        assertTrue(UsbStartAccessDecision.permissionRequestedMessage(true).contains("reconnect", ignoreCase = true))
        assertTrue(UsbStartAccessDecision.permissionGrantedMessage(true).contains("automatically"))
        assertTrue(!UsbStartAccessDecision.permissionDeniedMessage(true).contains("Start"))
        assertTrue(!UsbStartAccessDecision.permissionRequestedMessage(true).contains("Start"))
        assertTrue(UsbStartAccessDecision.permissionRequestedMessage(false).contains("Start"))
    }
    @Test
    fun `baud selector exposes validated UM980 values`() {
        val state = BaudSelectorState()

        assertEquals(230400, state.selectedBaudRate)
        assertTrue(4800 in state.allowedBaudRates)
        assertTrue(256000 in state.allowedBaudRates)
        assertTrue(921600 in state.allowedBaudRates)
        assertEquals(921600, state.select(921600).selectedBaudRate)
    }

    @Test
    fun `baud selector rejects unsupported values`() {
        assertThrows(IllegalArgumentException::class.java) {
            BaudSelectorState(selectedBaudRate = 123456)
        }
    }

    @Test
    fun `device choice label includes product device and vid pid`() {
        val choice = UsbDeviceChoice(
            vendorId = 0x0403,
            productId = 0x6015,
            deviceName = "/dev/bus/usb/001/002",
            productName = "UM980 USB",
        )

        assertEquals("UM980 USB - /dev/bus/usb/001/002 - VID:0403 PID:6015", choice.label)
    }

    @Test
    fun `device choice encodes and decodes profile value`() {
        val choice = UsbDeviceChoice(
            vendorId = 0x0403,
            productId = 0x6015,
            deviceName = "/dev/bus/usb/001/002",
            productName = "UM980 USB",
        )

        val decoded = UsbDeviceChoice.fromProfileValue(choice.toProfileValue())

        assertEquals(choice, decoded)
    }

    @Test
    fun `start with no connected receiver reports no device`() {
        val result = UsbStartAccessDecision.evaluate(
            deviceConnected = false,
            permissionReportedGranted = false,
        )

        assertEquals(UsbStartAccessAction.NO_DEVICE, result.action)
        assertEquals("Selected USB receiver is not connected.", result.message)
    }

    @Test
    fun `start with missing permission requests permission and tells user to press start again`() {
        val result = UsbStartAccessDecision.evaluate(
            deviceConnected = true,
            permissionReportedGranted = false,
        )

        assertEquals(UsbStartAccessAction.REQUEST_PERMISSION, result.action)
        assertEquals(
            "USB permission requested. Approve the Android permission dialog, then press Start again.",
            result.message,
        )
    }

    @Test
    fun `start with reported permission verifies access`() {
        val result = UsbStartAccessDecision.evaluate(
            deviceConnected = true,
            permissionReportedGranted = true,
        )

        assertEquals(UsbStartAccessAction.VERIFY_AND_START, result.action)
        assertEquals("USB permission reported granted; access will be verified on Start.", result.message)
    }

    @Test
    fun `open failure message names stale permission and busy receiver cases`() {
        assertEquals(
            "Android reports USB permission, but the receiver could not be opened. Reconnect the receiver, close other serial apps, then retry USB access.",
            UsbStartAccessDecision.openFailureMessage(),
        )
    }
}
