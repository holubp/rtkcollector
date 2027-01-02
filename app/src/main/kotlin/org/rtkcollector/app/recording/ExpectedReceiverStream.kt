package org.rtkcollector.app.recording

import org.rtkcollector.core.correction.Rtcm3Extractor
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

    fun accept(bytes: ByteArray): Boolean = lastMatchStart(bytes) != null

    fun lastMatchStart(bytes: ByteArray, positionStartsAt: Int = Int.MIN_VALUE,
        receiptAt: (Int) -> Long? = { null },
        positionReport: ((String, Int, Long?, SolutionCandidate?) -> Unit)? = null): Int? {
        if (policy.opaque) return null
        val ubx = ublox
        if (ubx != null) return latestExpected(ubx.accept(bytes), positionReport, positionStartsAt, receiptAt, start = { it.startInInput }, kind = { record ->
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
        return latestExpected(mixed!!.accept(bytes), positionReport, positionStartsAt, receiptAt, start = { it.startInInput }, kind = { record ->
            when (record.kind) {
                "unicore_binary" -> when (Um980BinaryParser.messageId(record.bytes)) {
                    2118 -> StreamKind.UM980_BINARY_NAVIGATION.takeIf { record.bytes.size >= 100 }
                    12, 138 -> StreamKind.UM980_OBSERVATIONS.takeIf { record.bytes.size >= 32 }
                    else -> null
                }
                "unicore_ascii" -> if (ReceiverProtocolHealth.isValidUnicoreAscii(record.bytes)) {
                    when (record.text?.substringBefore(',')) {
                        "#BESTNAVA", "#BESTPOSA" -> StreamKind.UM980_ASCII_NAVIGATION
                        "#OBSVMA", "#OBSVMCMPA" -> StreamKind.UM980_OBSERVATIONS
                        else -> null
                    }
                } else null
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
        start: (Frame) -> Int,
        kind: (Frame) -> StreamKind?,
        positionSource: (Frame) -> String?,
        position: (Frame, Long) -> SolutionCandidate?,
    ): Int? {
        var streamStart: Int? = null
        for (index in records.lastIndex downTo 0) {
            val record = records[index]
            val recordKind = kind(record) ?: continue
            if (!policy.accepts(recordKind)) continue
            val offset = start(record)
            if (streamStart == null) streamStart = offset
            if (positionReport == null) return streamStart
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
                    2 -> payloadBytes >= 28 // NAV-POSLLH
                    6 -> payloadBytes >= 52 // NAV-SOL
                    7 -> payloadBytes >= UbloxNavPvtParser.MIN_PAYLOAD_BYTES
                    else -> false
                }
            }
            2 -> StreamKind.UBX_OBSERVATIONS.takeIf { id in ubxObservations && bytes.size >= 16 }
            else -> null
        }
    }

    private fun nmeaKind(bytes: ByteArray, text: String?): StreamKind? {
        val talkerAndType = text?.substringBefore(',') ?: return null
        return StreamKind.NMEA_NAVIGATION.takeIf {
            talkerAndType.length == 6 && talkerAndType.takeLast(3) in nmeaNavigation &&
                ReceiverProtocolHealth.isValidNmea(bytes)
        }
    }

    private fun baseKind(bytes: ByteArray): StreamKind? {
        if (bytes.size < 12) return null
        val type = ((bytes[3].toInt() and 255) shl 4) or ((bytes[4].toInt() and 255) ushr 4)
        return StreamKind.BASE_RTCM.takeIf { type in 1001..1013 || type == 1033 || type in 1071..1137 || type == 1230 }
    }

    private fun validRtcmCrc(bytes: ByteArray): Boolean {
        var wireCrc = 0
        for (i in bytes.size - 3 until bytes.size) wireCrc = (wireCrc shl 8) or (bytes[i].toInt() and 255)
        return Rtcm3Extractor.crc24q(bytes, bytes.size - 3) == wireCrc
    }

    private companion object {
        val nmeaNavigation = setOf("GGA", "GNS", "RMC", "GLL")
        val ubxObservations = setOf(16, 19, 21)
    }
}
