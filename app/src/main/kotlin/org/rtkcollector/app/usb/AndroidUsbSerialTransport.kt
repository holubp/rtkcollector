package org.rtkcollector.app.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import org.rtkcollector.core.transport.SerialTransport
import kotlin.math.min

class AndroidUsbSerialTransport(
    private val usbManager: UsbManager,
    private val device: UsbDevice,
    private val options: UsbSerialOpenOptions,
    private val validateRecordingAttachment: ((UsbDevice) -> UsbDevice)? = null,
) : SerialTransport {
    private val io = UsbIoGate()
    @Volatile private var connection: UsbDeviceConnection? = null
    @Volatile private var ready = false
    private var claimedInterface: UsbInterface? = null
    @Volatile private var completions: UsbCompletionQueue<UsbRequest>? = null
    @Volatile private var closedByQueue: UsbDeviceConnection? = null
    private var input: EndpointTransfer? = null
    private var output: EndpointTransfer? = null
    private var ftdiMode: Boolean = false
    private var inMaxPacketSize: Int = 64

    override val isOpen: Boolean
        get() = ready

    internal val hasPendingConnection: Boolean get() = connection != null
    internal val deviceId: Int get() = device.deviceId
    internal val deviceName: String get() = device.deviceName

    override fun open() = io.exclusive {
        if (isOpen) return@exclusive
        if (hasPendingConnection) close()
        val attached = validateRecordingAttachment?.invoke(device) ?: device
        val selected = selectEndpoint(attached) ?: error("No usable USB serial IN endpoint found.")
        val opened = usbManager.openDevice(attached) ?: error("Unable to open USB device.")
        connection = opened
        try {
            // Opening crosses Binder; reject a replacement before claim, configuration or reads.
            validateRecordingAttachment?.invoke(attached)
            check(opened.claimInterface(selected.usbInterface, true)) {
                "Unable to claim USB interface ${selected.usbInterface.id}."
            }
            claimedInterface = selected.usbInterface
            val queue = UsbCompletionQueue<UsbRequest>({ opened.requestWait(it) }, { it.cancel() }) {
                ready = false
                opened.close()
                closedByQueue = opened
            }
            completions = queue
            input = EndpointTransfer(opened, selected.inEndpoint, queue, 16 * 1024)
            output = selected.outEndpoint?.let { EndpointTransfer(opened, it, queue, MAX_WRITE_CHUNK) }
            inMaxPacketSize = selected.inEndpoint.maxPacketSize.takeIf { it > 0 } ?: 64
            ftdiMode = attached.vendorId == FTDI_VENDOR_ID
            if (ftdiMode) configureFtdi(opened, selected.usbInterface.id, options.baudRate)
            check(connection === opened) { "USB connection closed during initialization." }
            ready = true
        } catch (failure: Throwable) {
            try { close() } catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    override fun close() {
        // A late open is retired again after the producer barrier.
        if (connection == null) return
        ready = false
        completions?.cancelAll()
        io.retire(maxOf(options.readTimeoutMillis, options.writeTimeoutMillis) + USB_RETIRE_DRAIN_MILLIS + 250L) {
            closeHandle()
        }
    }

    private fun closeHandle() {
        ready = false
        val opened = connection ?: return
        // An IN/OUT waiter can exit just before its asynchronously cancelled URB returns.
        // Give that cancellation one bounded grace interval before retrying retirement.
        completions?.requireRetirable(cancellationWaitMillis = 250)
        if (closedByQueue !== opened) {
            val iface = claimedInterface
            val releaseFailure = if (iface != null) runCatching { opened.releaseInterface(iface) }.exceptionOrNull() else null
            try { opened.close() } catch (failure: Throwable) {
                if (releaseFailure != null && releaseFailure !== failure) failure.addSuppressed(releaseFailure)
                throw failure
            }
        }
        if (connection === opened) {
            connection = null
            closedByQueue = null
            claimedInterface = null
            completions = null
            try { input?.close() } finally { output?.close() }
            input = null
            output = null
        }
    }

    override fun readAvailable(maxBytes: Int): ByteArray = io.transfer {
        require(maxBytes > 0) { "maxBytes must be positive" }
        check(ready) { "USB serial transport is not ready." }
        val endpoint = checkNotNull(input) { "USB serial IN endpoint is not open." }
        val bytes = endpoint.read(if (ftdiMode) maxBytes else min(maxBytes, inMaxPacketSize), options.readTimeoutMillis)
        if (ftdiMode) stripFtdiStatus(bytes, bytes.size, inMaxPacketSize) else bytes
    }

    override fun write(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val owner = connection ?: error("USB serial transport is not open.")
        var offset = 0
        while (offset < bytes.size) {
            val chunkSize = min(MAX_WRITE_CHUNK, bytes.size - offset)
            val written = io.transfer {
                check(ready && connection === owner) { "USB connection replaced during write." }
                val endpoint = checkNotNull(output) { "USB serial OUT endpoint is not available." }
                endpoint.write(bytes, offset, chunkSize, options.writeTimeoutMillis)
            }
            if (written <= 0) {
                error("USB serial write failed.")
            }
            offset += written
        }
    }

    /** One direct buffer per endpoint. Cancellation can race with a successful partial read. */
    private class EndpointTransfer(
        connection: UsbDeviceConnection,
        endpoint: UsbEndpoint,
        private val completions: UsbCompletionQueue<UsbRequest>,
        capacity: Int,
    ) {
        private val buffer = ByteBuffer.allocateDirect(capacity)
        private val request = UsbRequest()
        init {
            if (!request.initialize(connection, endpoint)) {
                request.close()
                error("Could not initialize USB endpoint request.")
            }
        }

        @Synchronized fun read(maxBytes: Int, timeout: Int): ByteArray {
            buffer.clear()
            buffer.limit(min(maxBytes, buffer.capacity()))
            completions.transfer(request, timeout) { request.queue(buffer) }
            val received = ByteArray(buffer.position())
            buffer.flip()
            buffer.get(received)
            return received
        }

        @Synchronized fun write(bytes: ByteArray, offset: Int, length: Int, timeout: Int): Int {
            buffer.clear()
            buffer.put(bytes, offset, length)
            buffer.flip()
            completions.transfer(request, timeout) { request.queue(buffer) }
            return buffer.position()
        }

        fun close() = request.close()
    }

    fun reconfigureBaud(baudRate: Int) = io.exclusive {
        check(ready) { "USB serial transport is not ready." }
        val opened = connection ?: error("USB serial transport is not open.")
        val iface = claimedInterface ?: error("USB serial interface is not open.")
        if (ftdiMode) {
            setFtdiLineCoding(opened, iface.id, baudRate)
        }
    }

    private fun configureFtdi(connection: UsbDeviceConnection, interfaceId: Int, baudRate: Int) {
        val index = interfaceId + 1
        control(connection, request = 0, value = 0, index = index, label = "FTDI reset")
        control(connection, request = 0, value = 1, index = index, label = "FTDI RX purge")
        control(connection, request = 0, value = 2, index = index, label = "FTDI TX purge")
        setFtdiLineCoding(connection, interfaceId, baudRate)
    }

    private fun setFtdiLineCoding(connection: UsbDeviceConnection, interfaceId: Int, baudRate: Int) {
        val index = interfaceId + 1
        control(connection, request = 4, value = 8, index = index, label = "FTDI 8N1")
        val divisor = ftdiBaudDivisor(baudRate)
        val value = divisor and 0xffff
        val baudIndex = index or ((divisor shr 8) and 0xff00)
        control(connection, request = 3, value = value, index = baudIndex, label = "FTDI baud")
    }

    private fun control(
        connection: UsbDeviceConnection,
        request: Int,
        value: Int,
        index: Int,
        label: String,
    ) {
        val result = connection.controlTransfer(0x40, request, value, index, null, 0, 1000)
        if (result < 0) {
            error("$label control transfer failed.")
        }
    }

    private data class SelectedEndpoint(
        val usbInterface: UsbInterface,
        val inEndpoint: UsbEndpoint,
        val outEndpoint: UsbEndpoint?,
    )

    companion object {
        private const val FTDI_VENDOR_ID = 0x0403
        private const val MAX_WRITE_CHUNK = 4096
        private val FTDI_FRAC_CODE = intArrayOf(0, 3, 2, 4, 1, 5, 6, 7)

        fun hasUsableSerialEndpoint(device: UsbDevice): Boolean =
            selectEndpoint(device) != null

        private fun selectEndpoint(device: UsbDevice): SelectedEndpoint? {
            var selected: SelectedEndpoint? = null
            var bestScore = Int.MIN_VALUE
            for (interfaceIndex in 0 until device.interfaceCount) {
                val usbInterface = device.getInterface(interfaceIndex)
                var inEndpoint: UsbEndpoint? = null
                var outEndpoint: UsbEndpoint? = null
                var hasBulkIn = false
                var hasInterruptIn = false
                var hasBulkOut = false
                for (endpointIndex in 0 until usbInterface.endpointCount) {
                    val endpoint = usbInterface.getEndpoint(endpointIndex)
                    val isIn = endpoint.direction == UsbConstants.USB_DIR_IN
                    val isBulk = endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK
                    val isInterrupt = endpoint.type == UsbConstants.USB_ENDPOINT_XFER_INT
                    if (isIn && isBulk) {
                        inEndpoint = endpoint
                        hasBulkIn = true
                    } else if (isIn && isInterrupt && inEndpoint == null) {
                        inEndpoint = endpoint
                        hasInterruptIn = true
                    } else if (!isIn && isBulk) {
                        outEndpoint = endpoint
                        hasBulkOut = true
                    }
                }
                val score = when {
                    hasBulkIn -> 100
                    hasInterruptIn -> 10
                    else -> -1000
                } + if (hasBulkOut) 50 else 0
                if (inEndpoint != null && score > bestScore) {
                    selected = SelectedEndpoint(usbInterface, inEndpoint, outEndpoint)
                    bestScore = score
                }
            }
            return selected
        }

        internal fun stripFtdiStatus(bytes: ByteArray, count: Int, maxPacketSize: Int): ByteArray {
            val packetSize = maxPacketSize.coerceAtLeast(64)
            val payload = ByteArray(count - (count / packetSize) * 2 - min(2, count % packetSize))
            var offset = 0
            var written = 0
            while (offset < count) {
                val packetLen = min(packetSize, count - offset)
                if (packetLen > 2) {
                    bytes.copyInto(payload, written, offset + 2, offset + packetLen)
                    written += packetLen - 2
                }
                offset += packetLen
            }
            return payload
        }

        private fun ftdiBaudDivisor(baudRate: Int): Int {
            require(baudRate > 0) { "baudRate must be positive" }
            val divisor3 = ((24_000_000L + baudRate / 2L) / baudRate).coerceAtLeast(1).toInt()
            var divisor = (divisor3 shr 3) or (FTDI_FRAC_CODE[divisor3 and 7] shl 14)
            if (divisor == 1) {
                divisor = 0
            } else if (divisor == 0x4001) {
                divisor = 1
            }
            return divisor
        }
    }
}
