package org.rtkcollector.receiver.unicore

import java.io.ByteArrayOutputStream

data class Um980StreamRecord(
    val kind: String,
    val bytes: ByteArray,
    val text: String? = null,
    /** Frame start relative to this call's input; negative for a retained prefix. */
    val startInInput: Int = 0,
)

/** Strict service admission and health validation; standalone text parsers stay permissive. */
object ReceiverProtocolHealth {
    internal const val MAX_NMEA_RECORD_BYTES = 8 * 1024
    // Advisory retention policy, not a protocol maximum: OBSVMA has variable observations.
    internal const val MAX_UNICORE_ASCII_RECORD_BYTES = 64 * 1024

    fun isValidNmea(bytes: ByteArray): Boolean {
        val line = printableLine(bytes, MAX_NMEA_RECORD_BYTES) ?: return false
        if (!line.startsWith('$')) return false
        val star = line.indexOf('*')
        if (star < 0 || star + 3 != line.length) return false
        val checksum = line.substring(star + 1)
        if (!checksum.all(::isHex)) return false
        val comma = line.indexOf(',')
        if (comma < 0 || comma >= star - 1) return false
        val address = line.substring(1, comma)
        // Includes standard talker/formatter, Unicore extensions and u-blox PUBX.
        val addressLength = if (address.startsWith('P')) 4..8 else 5..8
        if (address.length !in addressLength || !address.take(2).all { it in 'A'..'Z' } ||
            !address.all { it in 'A'..'Z' || it in '0'..'9' }
        ) return false
        val body = line.substring(1, star)
        if (body.any { it == '$' || it == '#' }) return false
        val expected = body.fold(0) { crc, char -> crc xor char.code }
        return expected == checksum.toInt(16)
    }

    fun isValidUnicoreAscii(bytes: ByteArray): Boolean {
        val line = printableLine(bytes, MAX_UNICORE_ASCII_RECORD_BYTES) ?: return false
        if (!line.startsWith('#')) return false
        val star = line.lastIndexOf('*')
        if (star < 0 || star + 9 != line.length) return false
        val checksum = line.substring(star + 1)
        if (!checksum.all(::isHex)) return false
        val comma = line.indexOf(',')
        val separator = line.indexOf(';')
        if (comma !in 2..33 || separator <= comma + 1 || separator >= star - 1) return false
        if (!line.substring(1, comma).all { it in 'A'..'Z' || it in '0'..'9' }) return false
        // N4 reference manual 7.3 / Appendix 1: exclude #, *CRC and CR/LF;
        // reflected CRC-32, initial value zero, no final complement.
        var crc = 0u
        for (i in 1 until star) {
            crc = crc xor line[i].code.toUInt()
            repeat(8) {
                crc = if ((crc and 1u) != 0u) (crc shr 1) xor 0xEDB88320u else crc shr 1
            }
        }
        return crc == checksum.toUInt(16)
    }

    private fun printableLine(bytes: ByteArray, maxBytes: Int): String? {
        if (bytes.size !in 2..maxBytes || bytes.last() != '\n'.code.toByte()) return null
        val end = bytes.size - if (bytes[bytes.lastIndex - 1] == '\r'.code.toByte()) 2 else 1
        if ((0 until end).any { bytes[it].toInt() !in 0x20..0x7e }) return null
        return bytes.decodeToString(0, end)
    }

    private fun isHex(char: Char): Boolean = char in '0'..'9' || char in 'A'..'F' || char in 'a'..'f'
}

class Um980StreamParser(private val validateRtcmFrame: ((ByteArray) -> Boolean)? = null) {
    private var buffer = ByteArray(1024)
    private var start = 0
    private var end = 0
    private var textScan = 0
    private var recoveringBinary = false
    private var quarantinedBinaryBytes = 0L

    /** Bytes of an incomplete candidate retained between reads. */
    val retainedByteCount: Int get() = end - start

    fun accept(input: ByteArray): List<Um980StreamRecord> = accept(input, onQuarantineEnd = null)

    fun accept(input: ByteArray, onQuarantineEnd: ((Int) -> Unit)?): List<Um980StreamRecord> =
        parse(input, eof = false, onQuarantineEnd = onQuarantineEnd)

    /** Keep a declared framing boundary across an advisory gap; null means that none is proven. */
    fun discardPartialAfterGap(skippedBytes: Long, knownQuarantineBytes: Long = 0): Long? {
        require(skippedBytes >= 0 && knownQuarantineBytes >= 0)
        val remaining = maxOf(quarantinedBinaryBytes, remainingEnvelopeBytes().toLong())
        val boundary = maxOf(remaining - skippedBytes,
            if (knownQuarantineBytes > 0) knownQuarantineBytes else -1L)
        quarantinedBinaryBytes = boundary.coerceAtLeast(0)
        start = 0
        end = 0
        textScan = 0
        recoveringBinary = false
        return boundary.takeIf { remaining > 0 && it >= 0 || knownQuarantineBytes > 0 }
    }

    private fun remainingEnvelopeBytes(): Int {
        val count = retainedByteCount
        if (count >= BINARY_LENGTH_FIELD_END && buffer[start] == 0xAA.toByte() &&
            buffer[start + 1] == 0x44.toByte() && buffer[start + 2] == 0xB5.toByte()) {
            val payload = (buffer[start + 6].toInt() and 255) or ((buffer[start + 7].toInt() and 255) shl 8)
            return (BINARY_HEADER_LENGTH + payload + CRC_LENGTH - count).coerceAtLeast(0)
        }
        if (count >= 3 && buffer[start] == 0xD3.toByte() && (buffer[start + 1].toInt() and 0xfc) == 0) {
            val payload = ((buffer[start + 1].toInt() and 3) shl 8) or (buffer[start + 2].toInt() and 255)
            return (payload + 6 - count).coerceAtLeast(0)
        }
        return 0
    }

    /** Only for an actual end of input. A partial USB read must never split a valid outer frame. */
    fun finish(): List<Um980StreamRecord> = parse(byteArrayOf(), eof = true, onQuarantineEnd = null)

    private fun parse(input: ByteArray, eof: Boolean, onQuarantineEnd: ((Int) -> Unit)?): List<Um980StreamRecord> {
        val records = mutableListOf<Um980StreamRecord>()
        var noise: ByteArrayOutputStream? = null
        fun collectNoise(from: Int, to: Int) {
            if (from == to) return
            val sink = noise ?: ByteArrayOutputStream(to - from).also { noise = it }
            sink.write(buffer, from, to - from)
        }
        fun flushNoise() {
            noise?.let { records += Um980StreamRecord("noise", it.toByteArray()) }
            noise = null
        }

        var offset = 0
        while (offset < input.size || (eof && start < end)) {
            makeRoom()
            val inputOrigin = offset - end
            val count = minOf(input.size - offset, buffer.size - end)
            input.copyInto(buffer, end, offset, offset + count)
            end += count
            offset += count

            var noiseStart = start
            parse@ while (start < end) {
                if (quarantinedBinaryBytes > 0) {
                    val skipped = minOf((end - start).toLong(), quarantinedBinaryBytes).toInt()
                    start += skipped
                    quarantinedBinaryBytes -= skipped
                    continue@parse
                }
                val prefix = buffer[start]
                val record = when (prefix) {
                    '$'.code.toByte(), '#'.code.toByte() -> {
                        val nmea = prefix == '$'.code.toByte()
                        val maxLength = if (nmea) ReceiverProtocolHealth.MAX_NMEA_RECORD_BYTES
                            else ReceiverProtocolHealth.MAX_UNICORE_ASCII_RECORD_BYTES
                        val lineEnd = scanText(maxLength)
                        when (lineEnd) {
                            INCOMPLETE -> {
                                if (!eof) break@parse
                                start = end
                                break@parse
                            }
                            OVERSIZED -> {
                                start++
                                continue@parse
                            }
                            NOT_TEXT -> {
                                // Leave the offending byte for sync detection, except for a stray CR.
                                start = textScan + if (buffer[textScan] == '\r'.code.toByte()) 1 else 0
                                continue@parse
                            }
                        }
                        var bytes = buffer.copyOfRange(start, lineEnd)
                        var isNmea = nmea
                        // A false printable prefix can run into a real checksummed sentence.
                        // Only the last marker is a candidate; avoid quadratic scans of noise.
                        val suffix = bytes.indexOfLast { it == '$'.code.toByte() || it == '#'.code.toByte() }
                        if (suffix > 0 && !validText(bytes, nmea)) {
                            val candidate = bytes.copyOfRange(suffix, bytes.size)
                            val candidateNmea = candidate[0] == '$'.code.toByte()
                            if (validText(candidate, candidateNmea)) {
                                start += suffix
                                bytes = candidate
                                isNmea = candidateNmea
                            }
                        }
                        // Printable fragments inside a rejected binary frame are not text evidence.
                        // Outside recovery, preserve framing independently of checksum admission.
                        if (recoveringBinary && !validText(bytes, isNmea)) {
                            start = lineEnd
                            continue@parse
                        }
                        Um980StreamRecord(if (isNmea) "nmea" else "unicore_ascii", bytes, bytes.decodeToString(), inputOrigin + start)
                    }
                    0xD3.toByte() -> {
                        if (validateRtcmFrame == null) {
                            start++
                            continue@parse
                        }
                        if (end - start < 3) {
                            if (!eof) break@parse
                            start++
                            continue@parse
                        }
                        if ((buffer[start + 1].toInt() and 0xfc) != 0) {
                            start++
                            continue@parse
                        }
                        val payload = ((buffer[start + 1].toInt() and 3) shl 8) or
                            (buffer[start + 2].toInt() and 0xff)
                        val length = 6 + payload
                        if (end - start < length && !eof) break@parse
                        val frame = if (end - start >= length) buffer.copyOfRange(start, start + length) else null
                        frame?.takeIf(validateRtcmFrame)?.let {
                            Um980StreamRecord("rtcm3", it, startInInput = inputOrigin + start)
                        }
                    }
                    0xAA.toByte() -> {
                        val remaining = end - start
                        if (eof && remaining < BINARY_LENGTH_FIELD_END) {
                            start++
                            continue@parse
                        }
                        if (remaining < 2) break@parse
                        if (buffer[start + 1] != 0x44.toByte()) {
                            start++
                            continue@parse
                        }
                        if (remaining < 3) break@parse
                        if (buffer[start + 2] != 0xB5.toByte()) {
                            start++
                            continue@parse
                        }
                        if (remaining < BINARY_LENGTH_FIELD_END) break@parse
                        val payloadLength = (buffer[start + 6].toInt() and 0xff) or
                            ((buffer[start + 7].toInt() and 0xff) shl 8)
                        val messageId = (buffer[start + 4].toInt() and 0xff) or
                            ((buffer[start + 5].toInt() and 0xff) shl 8)
                        if (Um980BinaryParser.acceptsBinaryPayload(messageId, payloadLength)) {
                            val length = BINARY_HEADER_LENGTH + payloadLength + CRC_LENGTH
                            if (Um980BinaryParser.hasContradictoryObservationCount(buffer, start, end, messageId, payloadLength)) {
                                // Count proves the observation invalid, not a boundary inside its declared payload.
                                quarantinedBinaryBytes = length.toLong()
                                onQuarantineEnd?.invoke(inputOrigin + start + length)
                                continue@parse
                            }
                            // Do not interpret embedded sync or text in a plausible frame before its CRC.
                            if (remaining < length) {
                                if (!eof) break@parse
                                null
                            } else {
                                val bytes = buffer.copyOfRange(start, start + length)
                                if (Um980BinaryParser.isValidFrame(bytes)) {
                                    Um980StreamRecord("unicore_binary", bytes, startInInput = inputOrigin + start)
                                } else null
                            }
                        } else null
                    }
                    else -> {
                        start++
                        continue@parse
                    }
                }
                if (record == null) {
                    recoveringBinary = true
                    start++
                    continue
                }
                collectNoise(noiseStart, start)
                flushNoise()
                records += record
                start += record.bytes.size
                noiseStart = start
                recoveringBinary = false
            }
            collectNoise(noiseStart, start)
        }
        flushNoise()
        return records
    }

    private fun makeRoom() {
        if (start == end) {
            start = 0
            end = 0
            textScan = 0
        } else if (end == buffer.size) {
            // Retain at most one candidate. Grow or reclaim at least half the buffer
            // so compaction never copies a long partial line for each short input.
            if (start < buffer.size / 2 && buffer.size < MAX_BUFFER_LENGTH) {
                buffer = buffer.copyOf(buffer.size * 2)
            } else {
                buffer.copyInto(buffer, 0, start, end)
                end -= start
                textScan = maxOf(0, textScan - start)
                start = 0
            }
        }
    }

    private fun scanText(maxLength: Int): Int {
        val limit = minOf(end, start + maxLength)
        textScan = maxOf(start + 1, textScan)
        while (textScan < limit) {
            when (buffer[textScan].toInt()) {
                in 0x20..0x7e -> textScan++
                '\n'.code -> return textScan + 1
                '\r'.code -> {
                    val next = textScan + 1
                    return when {
                        next >= start + maxLength -> OVERSIZED
                        next == end -> INCOMPLETE
                        buffer[next] == '\n'.code.toByte() -> next + 1
                        else -> NOT_TEXT
                    }
                }
                else -> return NOT_TEXT
            }
        }
        return if (end - start < maxLength) INCOMPLETE else OVERSIZED
    }

    private fun validText(bytes: ByteArray, nmea: Boolean): Boolean =
        if (nmea) ReceiverProtocolHealth.isValidNmea(bytes) else ReceiverProtocolHealth.isValidUnicoreAscii(bytes)

    private companion object {
        const val INCOMPLETE = -1
        const val OVERSIZED = -2
        const val NOT_TEXT = -3
        const val MAX_BUFFER_LENGTH = 2 * ReceiverProtocolHealth.MAX_UNICORE_ASCII_RECORD_BYTES
        const val BINARY_LENGTH_FIELD_END = 8
        const val BINARY_HEADER_LENGTH = 24
        const val CRC_LENGTH = 4
    }
}
