package org.rtkcollector.app.console

import org.rtkcollector.app.recording.ProcessReceiverConnectionOwnership
import org.rtkcollector.app.recording.retireReceiverConnection
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.core.transport.SerialTransport

class DeviceConsoleController(
    private val recordingActive: () -> Boolean,
    private val transportFactory: () -> SerialTransport,
    private val stateListener: (DeviceConsoleState) -> Unit,
) {
    private val lifecycle = Any()
    @Volatile private var transport: SerialTransport? = null
    @Volatile private var disposed = false
    private var lease: java.io.Closeable? = null
    private var history = DeviceConsoleRollingBuffer(DeviceConsoleState.DEFAULT_BUFFER_LIMIT_BYTES)
    private var frozen: ByteArray? = null
    private var received = 0L

    @Volatile
    var state: DeviceConsoleState = DeviceConsoleState()
        private set

    @Synchronized fun setBufferLimit(bytes: Int) {
        require(bytes in 1..4_194_304)
        val retained = history.snapshot(bytes)
        history = DeviceConsoleRollingBuffer(bytes).also { it.append(retained) }
        frozen = frozen?.let { it.copyOfRange((it.size - bytes).coerceAtLeast(0), it.size) }
        update { it.copy(bufferLimitBytes = bytes) }
        page(0)
    }

    @Synchronized fun setPaused(paused: Boolean) {
        frozen = if (paused) history.snapshot() else null
        page(0)
    }

    // Only the UI clock requests snapshots. A slow main thread cannot accumulate queued frames.
    @Synchronized fun refreshOutput() {
        if (frozen == null && state.receivedBytes != received) page(0)
    }

    @Synchronized fun page(index: Int) {
        val bytes = frozen ?: history.snapshot(PAGE_SIZE)
        val count = maxOf(1, (bytes.size + PAGE_SIZE - 1) / PAGE_SIZE)
        val current = index.coerceIn(0, count - 1)
        val end = bytes.size - current * PAGE_SIZE
        val visible = bytes.copyOfRange(maxOf(0, end - PAGE_SIZE), end)
        update { it.copy(output = DeviceConsoleOutputFormatter.render(visible), receivedBytes = received,
            paused = frozen != null, pageIndex = current, pageCount = count) }
    }

    @Synchronized fun clearOutput() {
        history.clear()
        if (frozen != null) frozen = byteArrayOf()
        page(0)
    }

    // Open and retire off the UI thread. Keep exclusive ownership through native close retries.
    fun connect(): Result<Unit> = synchronized(lifecycle) {
        if (transport != null) return Result.success(Unit)
        update { it.copy(status = DeviceConsoleConnectionStatus.CONNECTING, lastError = null) }
        var candidate: SerialTransport? = null
        runCatching {
            check(!disposed && !receiverOwned()) { "Stop recording before opening the device console." }
            lease = checkNotNull(ProcessReceiverConnectionOwnership.tryAcquire()) { "USB receiver is busy." }
            val opened = transportFactory()
            candidate = opened
            opened.open()
            check(!disposed && !receiverOwned()) { "Console connection cancelled." }
            transport = opened
            update { it.copy(status = DeviceConsoleConnectionStatus.CONNECTED) }
            startReader(opened)
        }.onFailure { error ->
            transport = null
            retire(candidate)
            update { it.copy(status = DeviceConsoleConnectionStatus.DISCONNECTED,
                lastError = error.message ?: "Device console could not connect.") }
        }
    }

    fun send(text: String, lineEnding: DeviceConsoleLineEnding): Result<Unit> =
        write { listOf(DeviceConsoleCommandEncoder.encode(text, lineEnding)) }

    fun sendInit(family: String, init: String, runtime: String, ending: DeviceConsoleLineEnding): Result<Unit> =
        write { DeviceConsoleCommandEncoder.startup(family, init, runtime, ending) }

    private fun write(encode: () -> List<ByteArray>): Result<Unit> = runCatching {
        val opened = transport ?: error("Device console is not connected.")
        encode().forEachIndexed { index, payload ->
            if (index > 0) Thread.sleep(100)
            check(!disposed && transport === opened && !receiverOwned()) {
                "Console disconnected or recording owns the receiver."
            }
            opened.write(payload)
            update { it.copy(sentBytes = it.sentBytes + payload.size, lastError = null) }
        }
    }.onFailure { error ->
        update { it.copy(lastError = error.message ?: "Device console send failed.") }
    }

    private fun receiverOwned() = recordingActive() || ActiveRecordingSessionRegistry.isAnyActive()

    fun dispose() {
        disposed = true
        Thread({ disconnect() }, "rtkcollector-console-close").apply { isDaemon = true; start() }
    }

    fun disconnect() = synchronized(lifecycle) {
        val opened = transport ?: return@synchronized
        transport = null
        update { it.copy(status = DeviceConsoleConnectionStatus.DISCONNECTING) }
        retire(opened)
        refreshOutput()
        update { it.copy(status = DeviceConsoleConnectionStatus.DISCONNECTED) }
    }

    private fun retire(opened: SerialTransport?) {
        if (opened != null) retireReceiverConnection({ opened.close() }, { error ->
            update { it.copy(lastError = error.message ?: "Waiting for USB close.") }
        })
        lease?.close()
        lease = null
    }

    private fun startReader(opened: SerialTransport) {
        Thread {
            try {
                while (transport === opened && !disposed && opened.isOpen) {
                    check(!receiverOwned()) { "Recording owns the USB receiver." }
                    val bytes = opened.readAvailable(4096)
                    if (bytes.isNotEmpty()) synchronized(this) {
                        if (transport === opened) {
                            history.append(bytes)
                            received += bytes.size
                        }
                    }
                }
            } catch (error: Exception) {
                if (transport === opened) update { it.copy(lastError = error.message ?: "Device console read failed.") }
            } finally {
                synchronized(lifecycle) { if (transport === opened) disconnect() }
            }
        }.apply {
            name = "rtkcollector-device-console-reader"
            isDaemon = true
            start()
        }
    }

    @Synchronized private fun update(change: (DeviceConsoleState) -> DeviceConsoleState) {
        state = change(state)
        stateListener(state)
    }

    private companion object {
        const val PAGE_SIZE = 2048
    }
}
