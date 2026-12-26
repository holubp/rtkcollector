package org.rtkcollector.app.receiver

import org.rtkcollector.app.recording.ProcessReceiverConnectionOwnership
import org.rtkcollector.app.recording.retireReceiverConnection
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.core.transport.SerialTransport

/** IO worker only. Never reuse a recording transport or run a startup script. */
internal fun queryFirmware(
    family: String,
    current: () -> Boolean,
    createPort: () -> SerialTransport,
    onClosing: () -> Unit = {},
    elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
): FirmwareVersion {
    val protocol = requireNotNull(FirmwareProtocol.forFamily(family)) { "No version query for this receiver." }
    fun checkIdle() = check(current() && !ActiveRecordingSessionRegistry.isAnyActive()) {
        "Receiver changed or recording is active."
    }
    checkIdle()
    checkNotNull(ProcessReceiverConnectionOwnership.tryAcquire()) { "USB receiver is busy." }.use {
        val port = createPort()
        try {
            checkIdle()
            port.open()
            checkIdle()
            port.write(protocol.request)
            val start = elapsedMillis()
            while (elapsedMillis() - start < 3_000) {
                checkIdle()
                val chunk = port.readAvailable(4096)
                if (chunk.isNotEmpty()) protocol.accept(chunk)?.let { version ->
                    checkIdle()
                    return version
                }
            }
            error("No valid version reply. Check the receiver profile and host baud.")
        } finally {
            // Notify before entering native close: it can block without throwing.
            runCatching(onClosing)
            retireReceiverConnection(port::close, {})
        }
    }
}
