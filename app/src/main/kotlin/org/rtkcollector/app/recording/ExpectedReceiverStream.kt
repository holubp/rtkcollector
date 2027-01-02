package org.rtkcollector.app.recording

import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.correction.Rtcm3MsmParser
import org.rtkcollector.core.solution.SolutionCandidate
import org.rtkcollector.receiver.ublox.UbloxNavPvtParser
import org.rtkcollector.receiver.ublox.UbloxStreamParser
import org.rtkcollector.receiver.unicore.NmeaGgaParser
import org.rtkcollector.receiver.unicore.ReceiverProtocolHealth
import org.rtkcollector.receiver.unicore.Um980AsciiSolutionParser
import org.rtkcollector.receiver.unicore.Um980BinaryParser
import org.rtkcollector.receiver.unicore.Um980StreamParser
import org.rtkcollector.receiver.unicore.toBestnavCandidate
import org.rtkcollector.receiver.unicore.toCandidate

/** Framing state belongs to one verification attempt on the verifier worker. */
internal class ExpectedReceiverStream(private val family: String, private val policy: ReceiverStreamPolicy) {
    private val ublox = if (family.startsWith("ublox", true)) UbloxStreamParser(
        validateRtcmFrame = if (policy.accepts(StreamKind.BASE_RTCM)) ::validRtcmCrc else null,
    ) else null
    private val mixed = if (ublox == null) Um980StreamParser(validateRtcmFrame = ::validRtcmCrc) else null
    val retainedByteCount: Int get() = ublox?.retainedByteCount ?: mixed?.retainedByteCount ?: 0
    var matchEnd: Int? = null
        private set

    fun discardPartialAfterGap(skippedBytes: Long, knownQuarantineBytes: Long = 0): Boolean {
        val parser = mixed ?: return false
        parser.discardPartialAfterGap(skippedBytes, knownQuarantineBytes)
        return true
    }

    fun accept(bytes: ByteArray): Boolean = lastMatchStart(bytes) != null

    fun lastMatchStart(bytes: ByteArray, positionStartsAt: Int = Int.MIN_VALUE,
        receiptAt: (Int) -> Long? = { null },
        onQuarantineEnd: ((Int) -> Unit)? = null,
        onNavigationRange: ((String, Int, Int) -> Unit)? = null,
        positionReport: ((String, Int, Long?, SolutionCandidate?) -> Unit)? = null): Int? {
        matchEnd = null
        if (policy.opaque) return null
        val ubx = ublox
        if (ubx != null) return latestExpected(ubx.accept(bytes), positionReport, positionStartsAt, receiptAt, null, start = { it.startInInput }, size = { it.bytes.size }, kind = { record ->
            when (record.kind) {
                "ubx" -> ubloxKind(record.bytes)
                "nmea" -> nmeaKind(record.bytes, record.text)
                "rtcm3" -> baseKind(record.bytes)
                else -> null
            }
        }, positionSource = { record ->
            when {
                record.kind == "ubx" && record.bytes[3].toInt() == 7 -> "UBX-NAV-PVT"
                record.kind == "nmea" && isGga(record.text) -> "NMEA-GGA"
                else -> null
            }
        }, position = { record, receipt ->
            when (record.kind) {
                "ubx" -> UbloxNavPvtParser.parse(record.bytes, receipt)?.toSolutionCandidate()
                "nmea" -> nmeaFix(record.text, receipt)
                else -> null
            }
        })
        return latestExpected(mixed!!.accept(bytes, onQuarantineEnd), positionReport, positionStartsAt, receiptAt, onNavigationRange, start = { it.startInInput }, size = { it.bytes.size }, kind = { record ->
            when (record.kind) {
                "unicore_binary" -> when (Um980BinaryParser.messageId(record.bytes)) {
                    2118 -> StreamKind.UM980_BINARY_NAVIGATION.takeIf {
                        ReceiverNavigationLayout.completeBestnavBinary(record.bytes)
                    }
                    12, 138 -> StreamKind.UM980_OBSERVATIONS.takeIf { Um980BinaryParser.hasCompleteObservationLayout(record.bytes) }
                    else -> null
                }
                "unicore_ascii" -> unicoreAsciiKind(record.bytes, record.text)
                "nmea" -> nmeaKind(record.bytes, record.text)
                "rtcm3" -> baseKind(record.bytes)
                else -> null
            }
        }, positionSource = { record ->
            when {
                record.kind == "unicore_binary" && Um980BinaryParser.messageId(record.bytes) == 2118 ||
                    record.kind == "unicore_ascii" && record.text?.startsWith("#BESTNAVA,") == true -> "UM980-BESTNAV"
                record.kind == "nmea" && isGga(record.text) -> "NMEA-GGA"
                else -> null
            }
        }, position = { record, receipt ->
            when (record.kind) {
                "unicore_binary" -> Um980BinaryParser.parseBestnavb(record.bytes)?.toBestnavCandidate(receipt)
                "unicore_ascii" -> record.text?.let { Um980AsciiSolutionParser().parseLine(it) }?.toBestnavCandidate(receipt)
                "nmea" -> nmeaFix(record.text, receipt)
                else -> null
            }
        })
    }

    private inline fun <Frame> latestExpected(
        records: List<Frame>,
        noinline positionReport: ((String, Int, Long?, SolutionCandidate?) -> Unit)?,
        positionStartsAt: Int,
        receiptAt: (Int) -> Long?,
        noinline onNavigationRange: ((String, Int, Int) -> Unit)?,
        start: (Frame) -> Int,
        size: (Frame) -> Int,
        kind: (Frame) -> StreamKind?,
        positionSource: (Frame) -> String?,
        position: (Frame, Long) -> SolutionCandidate?,
    ): Int? {
        var streamStart: Int? = null
        for (index in records.lastIndex downTo 0) {
            val record = records[index]
            val recordKind = kind(record) ?: continue
            val offset = start(record)
            if (onNavigationRange != null) {
                positionSource(record)?.let { onNavigationRange(it, offset, offset + size(record)) }
            }
            if (!policy.accepts(recordKind)) continue
            if (streamStart == null) {
                streamStart = offset
                matchEnd = offset + size(record)
            }
            if (positionReport == null) {
                if (onNavigationRange == null) return streamStart
                continue
            }
            if (offset < positionStartsAt) continue
            val source = positionSource(record) ?: continue
            val receivedMs = receiptAt(offset)
            // A checked newer report still supersedes older evidence if its
            // first-byte receipt was evicted. Never stamp it at completion.
            positionReport(source, offset, receivedMs,
                receivedMs?.let { runCatching { position(record, it) }.getOrNull() })
        }
        return streamStart
    }

    private fun nmeaFix(text: String?, receipt: Long): SolutionCandidate? =
        text?.let { NmeaGgaParser().parseLine(it) }?.toCandidate(family, receipt)

    private fun isGga(text: String?): Boolean = text?.substringBefore(',')?.endsWith("GGA") == true

    private fun ubloxKind(bytes: ByteArray): StreamKind? {
        val id = bytes.getOrNull(3)?.toInt() ?: return null
        val payloadBytes = bytes.size - 8 // The framer already verified length and checksum.
        return when (bytes[2].toInt()) {
            1 -> StreamKind.UBX_NAVIGATION.takeIf {
                when (id) {
                    2 -> payloadBytes == 28 // NAV-POSLLH
                    6 -> payloadBytes == 52 // NAV-SOL
                    7 -> payloadBytes == UbloxNavPvtParser.PAYLOAD_BYTES
                    else -> false
                }
            }
            2 -> StreamKind.UBX_OBSERVATIONS.takeIf {
                when (id) {
                    16 -> countedUbxPayload(bytes, payloadBytes, 8, 6, 24) // RXM-RAW
                    19 -> completeUbxSubframe(bytes, payloadBytes)
                    21 -> countedUbxPayload(bytes, payloadBytes, 16, 11, 32) // RXM-RAWX
                    else -> false
                }
            }
            else -> null
        }
    }

    private fun countedUbxPayload(bytes: ByteArray, payloadBytes: Int, headerBytes: Int, countOffset: Int,
        recordBytes: Int): Boolean = payloadBytes >= headerBytes &&
        payloadBytes == headerBytes + recordBytes * (bytes[6 + countOffset].toInt() and 255)

    private fun completeUbxSubframe(bytes: ByteArray, payloadBytes: Int): Boolean {
        if (!countedUbxPayload(bytes, payloadBytes, 8, 4, 4)) return false
        val words = bytes[10].toInt() and 255
        // UBX-13003221, decoded subframe data formats for the supported M8 signals.
        return when (bytes[6].toInt() and 255) {
            0, 3 -> words == 10 // GPS, BeiDou
            1, 2 -> words == 8 // SBAS, Galileo
            4 -> words in 1..4 // IMES
            5 -> words == 8 || words == 10 // QZSS L1SAIF / L1C/A
            6 -> words == 4 // GLONASS
            else -> false
        }
    }

    private fun unicoreAsciiKind(bytes: ByteArray, text: String?): StreamKind? {
        if (text == null || !ReceiverNavigationLayout.validUnicoreLine(bytes, text)) return null
        val fields = text.substringAfter(';').substringBefore('*').split(',', '|')
        return when (text.substringBefore(',')) {
            "#BESTNAVA", "#BESTPOSA" -> StreamKind.UM980_ASCII_NAVIGATION.takeIf {
                ReceiverNavigationLayout.completeUnicorePosition(fields, text.startsWith("#BESTNAVA,"))
            }
            "#OBSVMA", "#OBSVMCMPA" -> {
                val count = fields[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null
                val compressed = text.startsWith("#OBSVMCMPA,")
                val width = if (compressed) 1 else 11
                val fieldCount = fields.size - 1
                StreamKind.UM980_OBSERVATIONS.takeIf {
                    fieldCount % width == 0 && count == fieldCount / width &&
                        if (compressed) fields.drop(1).all { it.length == 48 && it.all { digit -> digit.digitToIntOrNull(16) != null } }
                        else (1 until fields.size step width).all { observationFieldsDecode(fields, it) }
                }
            }
            else -> null
        }
    }

    private fun observationFieldsDecode(fields: List<String>, start: Int): Boolean {
        for (index in 0..9) {
            val field = fields[start + index]
            val valid = when (index) {
                0, 1, 4, 5, 7, 8 -> field.toUShortOrNull() != null
                else -> field.toDoubleOrNull()?.isFinite() == true
            }
            if (!valid) return false
        }
        val flags = fields[start + 10]
        return flags.removePrefix("0x").removePrefix("0X").toUIntOrNull(16) != null || flags.toUIntOrNull() != null
    }

    private fun nmeaKind(bytes: ByteArray, text: String?): StreamKind? =
        StreamKind.NMEA_NAVIGATION.takeIf { ReceiverNavigationLayout.completeNmea(bytes, text) }

    private fun baseKind(bytes: ByteArray): StreamKind? =
        StreamKind.BASE_RTCM.takeIf { Rtcm3MsmParser.hasCompleteBaseLayout(bytes) }

    private fun validRtcmCrc(bytes: ByteArray): Boolean {
        var wireCrc = 0
        for (i in bytes.size - 3 until bytes.size) wireCrc = (wireCrc shl 8) or (bytes[i].toInt() and 255)
        return Rtcm3Extractor.crc24q(bytes, bytes.size - 3) == wireCrc
    }
}

/** Recovery proof and live position admission share the same wire layouts. */
internal object ReceiverNavigationLayout {
    // Binary callers have already validated the frame CRC and message ID.
    fun completeBestnavBinary(bytes: ByteArray): Boolean =
        bytes.size == 24 + Um980BinaryParser.BESTNAV_PAYLOAD_BYTES + 4

    fun validUnicoreLine(bytes: ByteArray, text: String): Boolean =
        ';' in text && text.substringBefore(';').count { it == ',' } >= 9 &&
            ReceiverProtocolHealth.isValidUnicoreAscii(bytes)

    fun completeBestnavAscii(bytes: ByteArray, text: String?): Boolean =
        text != null && text.startsWith("#BESTNAVA,") && validUnicoreLine(bytes, text) &&
            completeUnicorePosition(text.substringAfter(';').substringBefore('*').split(',', '|'), bestnav = true)

    // N4 Table 7-85: position enum and numeric fields, datum, station ID, counters and masks.
    fun completeUnicorePosition(fields: List<String>, bestnav: Boolean): Boolean =
        fields.size == (if (bestnav) 30 else 21) && isWireEnum(fields[0]) && isWireEnum(fields[1]) &&
            (2..5).all { fields[it].toDoubleOrNull()?.isFinite() == true } &&
            isWireEnum(fields[6]) && (7..9).all { fields[it].toDoubleOrNull()?.isFinite() == true } &&
            (11..12).all { fields[it].toDoubleOrNull()?.isFinite() == true } &&
            (13..17).all { fields[it].toUByteOrNull() != null } &&
            (18..20).all { fields[it].toUByteOrNull(16) != null } &&
            (!bestnav || (isWireEnum(fields[21]) && isWireEnum(fields[22]) &&
                (23..29).all { fields[it].toDoubleOrNull()?.isFinite() == true }))

    private fun isWireEnum(value: String): Boolean =
        value.firstOrNull()?.let { it in 'A'..'Z' } == true &&
            value.all { it in 'A'..'Z' || it in '0'..'9' || it == '_' }

    fun completeNmea(bytes: ByteArray, text: String?): Boolean {
        if (text == null || !ReceiverProtocolHealth.isValidNmea(bytes)) return false
        val fields = text.substringBefore('*').split(',')
        val header = fields[0]
        if (header.length != 6) return false
        return when (header.takeLast(3)) {
            "GGA" -> fields.size == 15 && fields[6].toIntOrNull()?.let {
                it in 0..9 && (it == 0 || hasNmeaPosition(fields, 2))
            } == true
            "GNS" -> fields.size in 13..14 && fields[6].isNotEmpty() && fields[6].all { it in "NADPRFEMS" } &&
                (fields[6].all { it == 'N' } || hasNmeaPosition(fields, 2))
            "RMC" -> fields.size in 12..14 && (fields[2] == "V" || fields[2] == "A" && hasNmeaPosition(fields, 3))
            "GLL" -> fields.size in 7..8 && (fields[6] == "V" || fields[6] == "A" && hasNmeaPosition(fields, 1))
            else -> false
        }
    }

    private fun hasNmeaPosition(fields: List<String>, lat: Int): Boolean {
        val northSouth = fields[lat + 1]
        val eastWest = fields[lat + 3]
        return (northSouth == "N" || northSouth == "S") && (eastWest == "E" || eastWest == "W") &&
            validNmeaCoordinate(fields[lat], 4, 90) && validNmeaCoordinate(fields[lat + 2], 5, 180)
    }

    private fun validNmeaCoordinate(field: String, wholeDigits: Int, maxDegrees: Int): Boolean {
        if (field.length < wholeDigits || !field.take(wholeDigits).all { it in '0'..'9' }) return false
        if (field.length > wholeDigits && (field[wholeDigits] != '.' || field.length == wholeDigits + 1 ||
                !field.drop(wholeDigits + 1).all { it in '0'..'9' })) return false
        val value = field.toDoubleOrNull() ?: return false
        return value <= maxDegrees * 100.0 && value % 100 < 60
    }

}
