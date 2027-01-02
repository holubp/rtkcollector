package org.rtkcollector.receiver.ublox

data class UbloxStreamRecord(
    val kind: String,
    val bytes: ByteArray,
    val text: String? = null,
    /** Frame start relative to this call's input; negative for a retained prefix. */
    val startInInput: Int = 0,
)

/**
 * Incremental parser that frames mixed UBX, NMEA and noise bytes.
 *
 * Maintains an internal buffer of bytes spanning calls (`pending`). Not
 * thread-safe. Confine to a single advisory-consumer thread or wrap
 * `accept()` calls in external synchronization.
 */
class UbloxStreamParser(private val validateRtcmFrame: ((ByteArray) -> Boolean)? = null) {
    private var pending = ByteArray(0)
    private var discardingOversizedNmea = false
    private var skipToEnvelopeEnd = 0L

    /** Bytes of an incomplete candidate retained between reads. */
    val retainedByteCount: Int get() = pending.size

    /** A payload remaining after a verifier gap must not be rescanned for interior sync. */
    fun discardPartialAfterGap(skippedBytes: Long): Long? {
        require(skippedBytes >= 0)
        val remaining = when {
            skipToEnvelopeEnd > 0 -> skipToEnvelopeEnd
            pending.size >= 6 && hasUbxSync(pending, 0) -> {
                val payload = (pending[4].toInt() and 255) or ((pending[5].toInt() and 255) shl 8)
                (payload + 8 - pending.size).toLong()
            }
            pending.size >= 3 && pending[0] == 0xd3.toByte() && (pending[1].toInt() and 0xfc) == 0 -> {
                val payload = ((pending[1].toInt() and 3) shl 8) or (pending[2].toInt() and 255)
                (payload + 6 - pending.size).toLong()
            }
            else -> 0L
        }
        pending = ByteArray(0)
        discardingOversizedNmea = false
        skipToEnvelopeEnd = (remaining - skippedBytes).coerceAtLeast(0)
        return (remaining - skippedBytes).takeIf { remaining > 0 && it >= 0 }
    }

    fun accept(input: ByteArray): List<UbloxStreamRecord> {
        val retained = pending.size
        val data = pending + input
        pending = ByteArray(0)
        val records = mutableListOf<UbloxStreamRecord>()
        var index = minOf(data.size.toLong(), skipToEnvelopeEnd).toInt()
        skipToEnvelopeEnd -= index
        while (index < data.size) {
            if (discardingOversizedNmea) {
                val end = findNmeaBoundary(data, index)
                if (end < 0) {
                    index = data.size
                } else {
                    discardingOversizedNmea = false
                    index = if (data[end] == NMEA_LF) end + 1 else end
                }
                continue
            }
            when {
                hasUbxSync(data, index) -> {
                    val end = frameEnd(data, index)
                    if (end == INCOMPLETE) {
                        pending = data.copyOfRange(index, data.size)
                        index = data.size
                    } else if (end > 0 && UbloxFrame.isValid(data.copyOfRange(index, end))) {
                        records += UbloxStreamRecord("ubx", data.copyOfRange(index, end), startInInput = index - retained)
                        index = end
                    } else {
                        records += UbloxStreamRecord("noise", data.copyOfRange(index, index + 1))
                        index += 1
                    }
                }
                data[index] == 0xd3.toByte() && validateRtcmFrame != null -> {
                    if (index + 3 > data.size) {
                        pending = data.copyOfRange(index, data.size)
                        break
                    }
                    if ((data[index + 1].toInt() and 0xfc) != 0) {
                        index++
                        continue
                    }
                    val payload = ((data[index + 1].toInt() and 3) shl 8) or (data[index + 2].toInt() and 255)
                    val end = index + payload + 6
                    if (end > data.size) {
                        pending = data.copyOfRange(index, data.size)
                        break
                    }
                    val frame = data.copyOfRange(index, end)
                    if (validateRtcmFrame.invoke(frame)) {
                        records += UbloxStreamRecord("rtcm3", frame, startInInput = index - retained)
                        index = end
                    } else index++
                }
                data[index] == '$'.code.toByte() -> {
                    val end = findNmeaBoundary(data, index + 1)
                    if (end < 0) {
                        if (data.size - index > MAX_NMEA_LINE_LENGTH) {
                            discardingOversizedNmea = true
                        } else {
                            pending = data.copyOfRange(index, data.size)
                        }
                        index = data.size
                    } else if (data[end] != NMEA_LF) {
                        // A dollar byte in damaged or mixed binary input is not a license to eat the next UBX frame.
                        records += UbloxStreamRecord("noise", data.copyOfRange(index, end))
                        index = end
                    } else if (end + 1 - index > MAX_NMEA_LINE_LENGTH) {
                        index = end + 1
                    } else {
                        val bytes = data.copyOfRange(index, end + 1)
                        records += UbloxStreamRecord("nmea", bytes, bytes.decodeToString(), index - retained)
                        index = end + 1
                    }
                }
                else -> {
                    if (data[index] == 0xB5.toByte() && index + 1 == data.size) {
                        pending = data.copyOfRange(index, data.size)
                        index = data.size
                    } else {
                        records += UbloxStreamRecord("noise", data.copyOfRange(index, index + 1))
                        index += 1
                    }
                }
            }
        }
        return records
    }

    private fun hasUbxSync(data: ByteArray, index: Int): Boolean =
        index + 1 < data.size && data[index] == 0xB5.toByte() && data[index + 1] == 0x62.toByte()

    private fun frameEnd(data: ByteArray, start: Int): Int {
        if (start + 6 > data.size) return INCOMPLETE
        val length = (data[start + 4].toInt() and 0xff) or ((data[start + 5].toInt() and 0xff) shl 8)
        if (length > MAX_PAYLOAD_LENGTH) return INVALID
        val end = start + 8 + length
        return if (end <= data.size) end else INCOMPLETE
    }

    private fun findNmeaBoundary(input: ByteArray, start: Int): Int {
        for (i in start until input.size) {
            val byte = input[i].toInt() and 0xff
            if (byte == '$'.code || byte != '\r'.code && byte !in 0x20..0x7e) return i
        }
        return -1
    }

    private companion object {
        const val INCOMPLETE = -1
        const val INVALID = -2
        val NMEA_LF = '\n'.code.toByte()
        const val MAX_PAYLOAD_LENGTH = 65_535
        // Bounds retained NMEA candidates; oversized lines are discarded through LF.
        const val MAX_NMEA_LINE_LENGTH = 8 * 1024
    }
}
