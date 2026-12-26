package org.rtkcollector.app.console

enum class DeviceConsoleLineEnding(
    val label: String,
    val bytes: ByteArray,
) {
    CRLF("CRLF", byteArrayOf(13, 10)),
    LF("LF", byteArrayOf(10)),
    CR("CR", byteArrayOf(13)),
    NONE("None", byteArrayOf());
}

data class DeviceConsoleAvailability(
    val canConnect: Boolean,
    val message: String? = null,
) {
    companion object {
        fun fromRecordingState(recordingActive: Boolean): DeviceConsoleAvailability =
            if (recordingActive) {
                DeviceConsoleAvailability(
                    canConnect = false,
                    message = "Stop recording before opening the device console.",
                )
            } else {
                DeviceConsoleAvailability(canConnect = true)
            }
    }
}

internal fun consoleBaudRates(initial: Int, target: Int) = listOf(target, initial).distinct()

/** Retain raw bytes; expanding binary markers is only needed for a visible page or explicit copy. */
internal class DeviceConsoleRollingBuffer(private val capacity: Int) {
    private val data = ByteArray(capacity)
    private var end = 0
    private var size = 0

    init { require(capacity > 0) }

    fun append(chunk: ByteArray) {
        val count = minOf(chunk.size, capacity)
        val start = chunk.size - count
        val first = minOf(count, capacity - end)
        chunk.copyInto(data, end, start, start + first)
        chunk.copyInto(data, 0, start + first)
        end = (end + count) % capacity
        size = minOf(capacity, size + count)
    }

    fun snapshot(limit: Int = capacity): ByteArray {
        val count = minOf(size, limit)
        val start = (end + capacity - count) % capacity
        val first = minOf(count, capacity - start)
        val result = ByteArray(count)
        data.copyInto(result, 0, start, start + first)
        data.copyInto(result, first, 0, count - first)
        return result
    }

    fun clear() { end = 0; size = 0 }
}

object DeviceConsoleOutputFormatter {
    private const val HEX = "0123456789ABCDEF"

    fun render(bytes: ByteArray): String =
        buildString(bytes.size) {
            bytes.forEach { raw ->
                val value = raw.toInt() and 0xFF
                when (value) {
                    10, 13, in 0x20..0x7E -> append(value.toChar())
                    else -> append('<').append(HEX[value shr 4]).append(HEX[value and 15]).append('>')
                }
            }
        }
}

object DeviceConsoleCommandEncoder {
    fun startup(family: String, init: String, runtime: String, lineEnding: DeviceConsoleLineEnding): List<ByteArray> {
        val script = "$init\n$runtime"
        val commands = if (family.startsWith("ublox", ignoreCase = true)) {
            org.rtkcollector.receiver.ublox.UbloxScriptCompiler.compile(script).map { it.payload }
        } else {
            require(lineEnding != DeviceConsoleLineEnding.NONE) { "Select a line ending for Send init (normally CRLF)." }
            script.lineSequence().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
                .map { line ->
                    if (family.startsWith("um980", ignoreCase = true)) {
                        org.rtkcollector.receiver.unicore.Um980RuntimeCommandValidator.validateRuntimeCommand(line)
                    }
                    encode(line, lineEnding)
                }.toList()
        }
        require(commands.isNotEmpty()) { "Selected init script is empty." }
        return commands
    }
    fun encode(text: String, lineEnding: DeviceConsoleLineEnding): ByteArray {
        if (lineEnding == DeviceConsoleLineEnding.NONE) return text.encodeToByteArray()
        val ending = lineEnding.bytes.decodeToString()
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n').let { parts ->
            if (parts.lastOrNull()?.isEmpty() == true) parts.dropLast(1) else parts
        }
        return (lines.joinToString(ending) + ending).encodeToByteArray()
    }
}

enum class DeviceConsoleConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING,
}

data class DeviceConsoleState(
    val status: DeviceConsoleConnectionStatus = DeviceConsoleConnectionStatus.DISCONNECTED,
    val output: String = "",
    val input: String = "",
    val paused: Boolean = false,
    val pageIndex: Int = 0,
    val pageCount: Int = 1,
    val receivedBytes: Long = 0,
    val sentBytes: Long = 0,
    val lineEnding: DeviceConsoleLineEnding = DeviceConsoleLineEnding.CRLF,
    val bufferLimitBytes: Int = DEFAULT_BUFFER_LIMIT_BYTES,
    val selectedUsbProfileId: String? = null,
    val selectedCommandProfileId: String? = null,
    val lastError: String? = null,
) {
    val connected: Boolean
        get() = status == DeviceConsoleConnectionStatus.CONNECTED

    companion object {
        const val DEFAULT_BUFFER_LIMIT_BYTES = 1_048_576
    }
}
