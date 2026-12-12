package org.rtkcollector.app.recording

import java.io.InputStream
import java.io.OutputStream
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.correction.Rtcm3Frame
import org.rtkcollector.receiver.unicore.NmeaGgaFix
import org.rtkcollector.receiver.unicore.NmeaGgaParser
import org.rtkcollector.receiver.unicore.ReceiverProtocolHealth
import org.rtkcollector.receiver.unicore.Um980AsciiSolution
import org.rtkcollector.receiver.unicore.Um980AsciiSolutionParser
import org.rtkcollector.receiver.unicore.Um980BinaryParser
import org.rtkcollector.receiver.unicore.Um980StreamParser
import org.rtkcollector.receiver.unicore.Um980StreamRecord
import org.rtkcollector.receiver.unicore.Um980Telemetry

internal object Um980ExportReplay {
    fun replay(
        receiver: InputStream,
        corrections: InputStream?,
        solution: OutputStream,
        ppp: OutputStream,
        quality: OutputStream,
    ) {
        val stream = Um980StreamParser()
        val gga = NmeaGgaParser()
        val ascii = Um980AsciiSolutionParser()
        val receiverRtcm = Rtcm3Extractor(validateCrc = true)
        fun emit(records: List<Um980StreamRecord>) {
            records.forEach { record ->
                when (record.kind) {
                    "nmea" -> if (ReceiverProtocolHealth.isValidNmea(record.bytes)) {
                        gga.accept(record.bytes).forEach { solution.line(it.toJson()) }
                    }
                    "unicore_ascii" -> if (ReceiverProtocolHealth.isValidUnicoreAscii(record.bytes)) {
                        ascii.accept(record.bytes).forEach {
                            when (it.logName) {
                                "BESTNAVA", "ADRNAVA" -> solution.line(it.toJson())
                                "PPPNAVA" -> ppp.line(it.toJson())
                            }
                        }
                    }
                    "unicore_binary" -> {
                        Um980BinaryParser.parseBestnavb(record.bytes)?.let { solution.line(it.toJson()) }
                        Um980BinaryParser.parseAdrnavb(record.bytes)?.let { solution.line(it.toJson()) }
                        Um980BinaryParser.parsePppnavb(record.bytes)?.let { ppp.line(it.toJson()) }
                        Um980BinaryParser.parseRtkstatusb(record.bytes)?.let { quality.line(it.toJson()) }
                        Um980BinaryParser.parseRtcmstatusb(record.bytes)?.let { quality.line(it.toJson()) }
                        Um980BinaryParser.parseStadopb(record.bytes)?.let { quality.line(it.toJson()) }
                    }
                }
            }
        }
        readChunks(receiver) { bytes ->
            emit(stream.accept(bytes))
            receiverRtcm.accept(bytes).filter { it.crcValid == true }.forEach {
                // Upload outcome is not present in the receiver byte stream.
                quality.line(it.toJson("rtcm3-frame"))
            }
        }
        emit(stream.finish())
        if (corrections != null) {
            val correctionRtcm = Rtcm3Extractor(validateCrc = true)
            readChunks(corrections) { bytes ->
                correctionRtcm.accept(bytes).forEach { quality.line(it.toJson("ntrip-rtcm3-frame")) }
            }
        }
    }

    private fun readChunks(input: InputStream, consume: (ByteArray) -> Unit) {
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return
            if (count == 0) {
                val byte = input.read()
                if (byte < 0) return
                consume(byteArrayOf(byte.toByte()))
            } else {
                consume(buffer.copyOf(count))
            }
        }
    }

    private fun OutputStream.line(json: String) {
        // Mark only rebuilt exports, without reformatting the receiver's numbers or changing live rows.
        require(json.startsWith('{'))
        write(("""{"replayed":true,""" + json.substring(1) + "\n").toByteArray(Charsets.UTF_8))
    }

    private fun Rtcm3Frame.toJson(type: String): String =
        """{"type":"$type","payloadLength":$payloadLength,"messageType":${messageType ?: "null"},"crcValid":${crcValid ?: "null"}}"""
}

internal fun NmeaGgaFix.toJson(): String =
    """{"type":"nmea-gga","talker":"${talker.jsonEscape()}","utcTime":"${utcTime.jsonEscape()}","latDeg":${latDeg ?: "null"},"lonDeg":${lonDeg ?: "null"},"fixQuality":${fixQuality ?: "null"},"satelliteCount":${satelliteCount ?: "null"},"hdop":${hdop ?: "null"},"altitudeM":${altitudeM ?: "null"},"geoidSeparationM":${geoidSeparationM ?: "null"},"ellipsoidalHeightM":${ellipsoidalHeightM ?: "null"},"differentialAgeS":${differentialAgeS ?: "null"},"stationId":${stationId.jsonStringOrNull()}}"""

internal fun Um980AsciiSolution.toJson(): String =
    """{"type":"um980-ascii-solution","logName":"${logName.jsonEscape()}","solutionStatus":${solutionStatus.jsonStringOrNull()},"positionType":${positionType.jsonStringOrNull()},"latDeg":${latDeg ?: "null"},"lonDeg":${lonDeg ?: "null"},"heightM":${heightM ?: "null"}}"""

internal fun Um980Telemetry.toJson(): String =
    """{"type":"um980-binary-telemetry","source":"${source.jsonEscape()}","solutionStatus":${solutionStatus.jsonStringOrNull()},"positionType":${positionType.jsonStringOrNull()},"latDeg":${latDeg ?: "null"},"lonDeg":${lonDeg ?: "null"},"altitudeM":${altitudeM ?: "null"},"ellipsoidalHeightM":${ellipsoidalHeightM ?: "null"},"latErrorM":${latErrorM ?: "null"},"lonErrorM":${lonErrorM ?: "null"},"verticalAccuracyM":${verticalAccuracyM ?: "null"},"satellitesInView":${satellitesInView ?: "null"},"satellitesUsed":${satellitesUsed ?: "null"},"satellitesTracked":${satellitesTracked ?: "null"},"gdop":${gdop ?: "null"},"pdop":${pdop ?: "null"},"tdop":${tdop ?: "null"},"hdop":${hdop ?: "null"},"vdop":${vdop ?: "null"},"ndop":${ndop ?: "null"},"edop":${edop ?: "null"},"differentialAgeS":${differentialAgeS ?: "null"},"baselineLengthM":${baselineLengthM ?: "null"},"stationId":${stationId.jsonStringOrNull()},"utcTime":${utcTime.jsonStringOrNull()},"rtkPositionType":${rtkPositionType.jsonStringOrNull()},"rtkCalculateStatus":${rtkCalculateStatus ?: "null"},"rtkCalculateStatusDescription":${rtkCalculateStatusDescription.jsonStringOrNull()},"ionDetected":${ionDetected ?: "null"},"adrNumber":${adrNumber ?: "null"},"gpsSource":${gpsSource ?: "null"},"bdsSource1":${bdsSource1 ?: "null"},"bdsSource2":${bdsSource2 ?: "null"},"gloSource":${gloSource ?: "null"},"galSource1":${galSource1 ?: "null"},"galSource2":${galSource2 ?: "null"},"qzssSource":${qzssSource ?: "null"},"rtcmMessageId":${rtcmMessageId ?: "null"},"rtcmMessageCount":${rtcmMessageCount ?: "null"},"rtcmBaseId":${rtcmBaseId ?: "null"},"rtcmSatelliteCount":${rtcmSatelliteCount ?: "null"},"rtcmObservableCounts":[${rtcmObservableCounts.joinToString(",")}]}"""

internal fun String?.jsonStringOrNull(): String =
    if (this == null) "null" else "\"${jsonEscape()}\""

internal fun String.jsonEscape(): String =
    buildString {
        this@jsonEscape.forEach { character ->
            when (character) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(character)
            }
        }
    }
