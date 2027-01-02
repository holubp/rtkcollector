package org.rtkcollector.receiver.unicore

import org.rtkcollector.core.quality.SatelliteConstellation
import org.rtkcollector.core.quality.SatelliteMonitorSource
import org.rtkcollector.core.quality.SatelliteSignalKey
import org.rtkcollector.core.quality.SatelliteSignalObservation
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Um980BinaryParser {
    const val BESTNAV_PAYLOAD_BYTES = 120
    private const val OBSVMB_MESSAGE_ID = 12
    private const val OBSVMCMPB_MESSAGE_ID = 138
    private const val UNICORE_BINARY_CRC32_POLY = 0xEDB88320u
    private const val ADRNAVB_MESSAGE_ID = 142
    private const val RTKSTATUSB_MESSAGE_ID = 509
    private const val PPPNAVB_MESSAGE_ID = 1026
    private const val STADOPB_MESSAGE_ID = 954
    private const val BESTSATB_MESSAGE_ID = 1041
    private const val BESTNAVB_MESSAGE_ID = 2118
    private const val RTCMSTATUSB_MESSAGE_ID = 2125
    private const val BINARY_HEADER_LENGTH = 24
    private const val CRC_LENGTH = 4
    private const val MAX_BINARY_PAYLOAD_LENGTH = 4096
    private const val SATELLITE_MONITOR_COUNT_LENGTH = 4
    private const val OBSVMB_RECORD_LENGTH = 40
    private const val OBSVMCMPB_RECORD_LENGTH = 24
    private const val BESTSATB_RECORD_LENGTH = 16
    private const val NAV_COMMON_MIN_PAYLOAD_LENGTH = 72
    private const val RTKSTATUSB_MIN_PAYLOAD_LENGTH = 56
    private const val RTCMSTATUSB_MIN_PAYLOAD_LENGTH = 22
    private const val STADOPB_MIN_PAYLOAD_LENGTH = 42

    private val solutionStatusNames = mapOf(
        0 to "SOL_COMPUTED",
        1 to "INSUFFICIENT_OBS",
        2 to "NO_CONVERGENCE",
        4 to "COV_TRACE",
    )
    private val positionTypeNames = mapOf(
        0 to "NONE",
        1 to "FIXEDPOS",
        2 to "FIXEDHEIGHT",
        8 to "DOPPLER_VELOCITY",
        16 to "SINGLE",
        17 to "PSRDIFF",
        18 to "SBAS",
        32 to "L1_FLOAT",
        33 to "IONOFREE_FLOAT",
        34 to "NARROW_FLOAT",
        48 to "L1_INT",
        49 to "WIDE_INT",
        50 to "NARROW_INT",
        52 to "INS",
        53 to "INS_PSRSP",
        54 to "INS_PSRDIFF",
        55 to "INS_RTKFLOAT",
        56 to "INS_RTKFIXED",
        68 to "PPP_CONVERGING",
        69 to "PPP",
    )
    private val rtkCalculateStatusNames = mapOf(
        0 to "NO_DIFFERENTIAL_DATA",
        1 to "INSUFFICIENT_BASE_OBSERVATION",
        2 to "HIGH_CORRECTION_LATENCY",
        3 to "ACTIVE_IONOSPHERE",
        4 to "INSUFFICIENT_ROVER_OBSERVATION",
        5 to "RTK_SOLUTION_AVAILABLE",
    )

    fun extractFrames(input: ByteArray): List<ByteArray> {
        val frames = mutableListOf<ByteArray>()
        var index = 0
        while (index <= input.size - BINARY_HEADER_LENGTH) {
            if (!hasBinarySync(input, index)) {
                index += 1
                continue
            }
            val payloadLength = u16(input, index + 6)
            val message = u16(input, index + 4)
            if (!acceptsBinaryPayload(message, payloadLength)) {
                index += 1
                continue
            }
            val frameLength = BINARY_HEADER_LENGTH + payloadLength + CRC_LENGTH
            // A contradictory count rejects the whole declared envelope, not just its sync.
            if (hasContradictoryObservationCount(input, index, input.size, message, payloadLength)) {
                if (frameLength > input.size - index) break
                index += frameLength
                continue
            }
            if (index + frameLength > input.size) {
                break
            }
            val frame = input.copyOfRange(index, index + frameLength)
            if (isValidFrame(frame)) {
                frames += frame
                index += frameLength
            } else {
                index += 1
            }
        }
        return frames
    }

    fun isValidFrame(frame: ByteArray): Boolean {
        if (frame.size < BINARY_HEADER_LENGTH + CRC_LENGTH) return false
        if (!hasBinarySync(frame, 0)) return false
        val payloadLength = u16(frame, 6)
        if (!acceptsBinaryPayload(u16(frame, 4), payloadLength)) return false
        val expectedLength = BINARY_HEADER_LENGTH + payloadLength + CRC_LENGTH
        if (frame.size != expectedLength) return false
        return u32(frame, frame.size - CRC_LENGTH) == crc32(frame, 0, frame.size - CRC_LENGTH)
    }

    fun parseBestnavb(frame: ByteArray): Um980Telemetry? {
        if (!isValidFrame(frame)) return null
        if (messageId(frame) != BESTNAVB_MESSAGE_ID) return null
        return parseNavPayload(frame, source = "BESTNAVB")
    }

    internal fun acceptsBinaryPayload(message: Int, bytes: Int): Boolean {
        if (bytes in 0..MAX_BINARY_PAYLOAD_LENGTH) return true
        if (bytes !in 0..65535) return false // The wire payload length is an unsigned short.
        // Even a count-invalid observation declaration owns its bounded envelope.
        return observationRecordWidth(message) != null
    }

    internal fun hasContradictoryObservationCount(
        input: ByteArray, start: Int, end: Int, message: Int, payloadBytes: Int,
    ): Boolean {
        val width = observationRecordWidth(message) ?: return false
        val body = start + BINARY_HEADER_LENGTH
        val recordsBytes = payloadBytes - SATELLITE_MONITOR_COUNT_LENGTH
        if (recordsBytes < 0 || recordsBytes % width != 0) return true
        if (end - body < SATELLITE_MONITOR_COUNT_LENGTH) return false
        return u32(input, body).toLong() != (recordsBytes / width).toLong()
    }

    private fun observationRecordWidth(message: Int): Int? =
        when (message) {
            OBSVMB_MESSAGE_ID -> OBSVMB_RECORD_LENGTH
            OBSVMCMPB_MESSAGE_ID -> OBSVMCMPB_RECORD_LENGTH
            else -> null
        }

    fun parsePppnavb(frame: ByteArray): Um980Telemetry? {
        if (!isValidFrame(frame)) return null
        if (messageId(frame) != PPPNAVB_MESSAGE_ID) return null
        return parseNavPayload(frame, source = "PPPNAVB")
    }

    fun parseAdrnavb(frame: ByteArray): Um980Telemetry? {
        if (!isValidFrame(frame)) return null
        if (messageId(frame) != ADRNAVB_MESSAGE_ID) return null
        return parseNavPayload(frame, source = "ADRNAVB")
    }

    private fun parseNavPayload(frame: ByteArray, source: String): Um980Telemetry? {
        val payloadLength = u16(frame, 6)
        if (payloadLength < NAV_COMMON_MIN_PAYLOAD_LENGTH) return null
        val payload = ByteBuffer
            .wrap(frame.copyOfRange(BINARY_HEADER_LENGTH, BINARY_HEADER_LENGTH + payloadLength))
            .order(ByteOrder.LITTLE_ENDIAN)
        val solutionStatus = payload.getInt(0)
        val positionType = payload.getInt(4)
        val altitudeM = payload.getDouble(24)
        val undulationM = payload.getFloat(32).toDouble()
        return Um980Telemetry(
            source = source,
            utcTime = gpsWeekTowUtc(frame),
            solutionStatus = solutionStatusNames[solutionStatus] ?: "STATUS_$solutionStatus",
            positionType = positionTypeNames[positionType] ?: "TYPE_$positionType",
            latDeg = payload.getDouble(8),
            lonDeg = payload.getDouble(16),
            altitudeM = altitudeM,
            ellipsoidalHeightM = altitudeM + undulationM,
            latErrorM = payload.getFloat(40).toDouble(),
            lonErrorM = payload.getFloat(44).toDouble(),
            verticalAccuracyM = payload.getFloat(48).toDouble(),
            stationId = stationId(frame.copyOfRange(BINARY_HEADER_LENGTH + 52, BINARY_HEADER_LENGTH + 56)),
            differentialAgeS = payload.getFloat(56).toDouble(),
            solutionAgeS = payload.getFloat(60).toDouble(),
            satellitesInView = payload.get(64).toInt() and 0xff,
            satellitesUsed = payload.get(65).toInt() and 0xff,
            horizontalSpeedMps = if (payloadLength >= 96) payload.getDouble(88) else null,
            trackDeg = if (payloadLength >= 104) payload.getDouble(96) else null,
            verticalSpeedMps = if (payloadLength >= 112) payload.getDouble(104) else null,
        )
    }

    fun parseRtkstatusb(frame: ByteArray): Um980Telemetry? {
        if (!isValidFrame(frame)) return null
        if (messageId(frame) != RTKSTATUSB_MESSAGE_ID) return null
        val payloadLength = u16(frame, 6)
        if (payloadLength < RTKSTATUSB_MIN_PAYLOAD_LENGTH) return null
        val payload = ByteBuffer
            .wrap(frame.copyOfRange(BINARY_HEADER_LENGTH, BINARY_HEADER_LENGTH + payloadLength))
            .order(ByteOrder.LITTLE_ENDIAN)
        val positionType = payload.getInt(44)
        val calculateStatus = payload.getInt(48)
        return Um980Telemetry(
            source = "RTKSTATUSB",
            utcTime = gpsWeekTowUtc(frame),
            rtkPositionType = positionTypeNames[positionType] ?: "TYPE_$positionType",
            rtkCalculateStatus = calculateStatus,
            rtkCalculateStatusDescription = rtkCalculateStatusNames[calculateStatus] ?: "STATUS_$calculateStatus",
            ionDetected = payload.get(52).toInt() != 0,
            adrNumber = payload.get(54).toInt() and 0xff,
            gpsSource = payload.getInt(0),
            bdsSource1 = payload.getInt(8),
            bdsSource2 = payload.getInt(12),
            gloSource = payload.getInt(20),
            galSource1 = payload.getInt(28),
            galSource2 = payload.getInt(32),
            qzssSource = payload.getInt(36),
        )
    }

    fun parseRtcmstatusb(frame: ByteArray): Um980Telemetry? {
        if (!isValidFrame(frame)) return null
        if (messageId(frame) != RTCMSTATUSB_MESSAGE_ID) return null
        val payloadLength = u16(frame, 6)
        if (payloadLength < RTCMSTATUSB_MIN_PAYLOAD_LENGTH) return null
        val payload = ByteBuffer
            .wrap(frame.copyOfRange(BINARY_HEADER_LENGTH, BINARY_HEADER_LENGTH + payloadLength))
            .order(ByteOrder.LITTLE_ENDIAN)
        return Um980Telemetry(
            source = "RTCMSTATUSB",
            utcTime = gpsWeekTowUtc(frame),
            rtcmMessageId = payload.getInt(0),
            rtcmMessageCount = payload.getInt(4),
            rtcmBaseId = payload.getInt(8),
            rtcmSatelliteCount = payload.getInt(12),
            rtcmObservableCounts = (16..21).map { offset -> payload.get(offset).toInt() and 0xff },
        )
    }

    fun parseObsvmbObservations(frame: ByteArray): List<SatelliteSignalObservation> {
        val payload = payloadFor(frame, OBSVMB_MESSAGE_ID) ?: return emptyList()
        if (payload.size < SATELLITE_MONITOR_COUNT_LENGTH) return emptyList()
        val count = payload.intLe(0)
        if (!isReasonableRecordSet(payload.size, count, OBSVMB_RECORD_LENGTH)) return emptyList()
        val observedAt = receiverTimestampMillis(frame) ?: 0L
        return buildList {
            repeat(count) { index ->
                val offset = SATELLITE_MONITOR_COUNT_LENGTH + index * OBSVMB_RECORD_LENGTH
                val svid = payload.u16Le(offset + 2)
                val trackingStatus = payload.intLe(offset + 36)
                observationKeyFromTrackingStatus(svid, trackingStatus)?.let { key ->
                    add(
                        SatelliteSignalObservation(
                            key = key,
                            source = SatelliteMonitorSource.ROVER,
                            observedAtEpochMillis = observedAt,
                            cn0DbHz = payload.i16Le(offset + 28) / 100.0,
                        ),
                    )
                }
            }
        }
    }

    /** Layout check for an already CRC-checked observation frame, including an empty epoch. */
    fun hasCompleteObservationLayout(frame: ByteArray): Boolean {
        val width = when (messageId(frame)) {
            OBSVMB_MESSAGE_ID -> OBSVMB_RECORD_LENGTH
            OBSVMCMPB_MESSAGE_ID -> OBSVMCMPB_RECORD_LENGTH
            else -> return false
        }
        val payloadBytes = frame.size - BINARY_HEADER_LENGTH - CRC_LENGTH
        if (payloadBytes < SATELLITE_MONITOR_COUNT_LENGTH || payloadBytes != u16(frame, 6)) return false
        val count = frame.intLe(BINARY_HEADER_LENGTH)
        return isReasonableRecordSet(payloadBytes, count, width) &&
            payloadBytes == SATELLITE_MONITOR_COUNT_LENGTH + count * width
    }

    fun parseObsvmcmpbObservations(frame: ByteArray): List<SatelliteSignalObservation> {
        val payload = payloadFor(frame, OBSVMCMPB_MESSAGE_ID) ?: return emptyList()
        if (payload.size < SATELLITE_MONITOR_COUNT_LENGTH) return emptyList()
        val count = payload.intLe(0)
        if (!isReasonableRecordSet(payload.size, count, OBSVMCMPB_RECORD_LENGTH)) return emptyList()
        val observedAt = receiverTimestampMillis(frame) ?: 0L
        return buildList {
            repeat(count) { index ->
                val offset = SATELLITE_MONITOR_COUNT_LENGTH + index * OBSVMCMPB_RECORD_LENGTH
                val record = payload.copyOfRange(offset, offset + OBSVMCMPB_RECORD_LENGTH)
                val trackingStatus = record.bitsLe(0, 32).toInt()
                val svid = record.bitsLe(136, 8).toInt()
                val cn0DbHz = 20.0 + record.bitsLe(165, 5).toDouble()
                observationKeyFromTrackingStatus(svid, trackingStatus)?.let { key ->
                    add(
                        SatelliteSignalObservation(
                            key = key,
                            source = SatelliteMonitorSource.ROVER,
                            observedAtEpochMillis = observedAt,
                            cn0DbHz = cn0DbHz,
                        ),
                    )
                }
            }
        }
    }

    fun parseBestsatbObservations(frame: ByteArray): List<SatelliteSignalObservation> {
        val payload = payloadFor(frame, BESTSATB_MESSAGE_ID) ?: return emptyList()
        if (payload.size < SATELLITE_MONITOR_COUNT_LENGTH) return emptyList()
        val count = payload.intLe(0)
        if (!isReasonableRecordSet(payload.size, count, BESTSATB_RECORD_LENGTH)) return emptyList()
        val observedAt = receiverTimestampMillis(frame) ?: 0L
        return buildList {
            repeat(count) { index ->
                val offset = SATELLITE_MONITOR_COUNT_LENGTH + index * BESTSATB_RECORD_LENGTH
                val constellation = Um980SatelliteMapping.bestsatConstellationForSystem(payload.intLe(offset))
                val svid = Um980SatelliteMapping.bestsatMonitorSvid(
                    constellation = constellation,
                    satelliteIdLow = payload.u16Le(offset + 4),
                    satelliteIdHigh = payload.u16Le(offset + 6),
                ) ?: return@repeat
                val signalMask = payload.intLe(offset + 12)
                if (constellation == SatelliteConstellation.UNKNOWN || svid <= 0 || signalMask == 0) {
                    return@repeat
                }
                val signals = Um980SatelliteMapping.bestsatSignalsFor(constellation, signalMask)
                val keys = signals
                    .map { signal -> SatelliteSignalKey(constellation, svid, signal.band, signal.signalCode) }
                    .ifEmpty { listOf(SatelliteSignalKey(constellation, svid, SatelliteSignalKey.BAND_ANY)) }
                keys.forEach { key ->
                    add(
                        SatelliteSignalObservation(
                            key = key,
                            source = SatelliteMonitorSource.SOLUTION,
                            observedAtEpochMillis = observedAt,
                            used = true,
                        ),
                    )
                }
            }
        }
    }

    fun parseStadopb(frame: ByteArray): Um980Telemetry? {
        if (!isValidFrame(frame)) return null
        if (messageId(frame) != STADOPB_MESSAGE_ID) return null
        val payloadLength = u16(frame, 6)
        if (payloadLength < STADOPB_MIN_PAYLOAD_LENGTH) return null
        val payload = ByteBuffer
            .wrap(frame.copyOfRange(BINARY_HEADER_LENGTH, BINARY_HEADER_LENGTH + payloadLength))
            .order(ByteOrder.LITTLE_ENDIAN)
        val tracked = payload.getShort(40).toInt() and 0xffff
        return Um980Telemetry(
            source = "STADOPB",
            utcTime = gpsWeekTowUtc(frame),
            satellitesTracked = tracked,
            gdop = payload.getFloat(4).toDouble(),
            pdop = payload.getFloat(8).toDouble(),
            tdop = payload.getFloat(12).toDouble(),
            vdop = payload.getFloat(16).toDouble(),
            hdop = payload.getFloat(20).toDouble(),
            ndop = payload.getFloat(24).toDouble(),
            edop = payload.getFloat(28).toDouble(),
            cutoffDeg = payload.getFloat(32).toDouble(),
            satellitesInView = tracked,
        )
    }

    fun messageId(frame: ByteArray): Int? =
        if (frame.size >= BINARY_HEADER_LENGTH && hasBinarySync(frame, 0)) u16(frame, 4) else null

    fun receiverTimestampMillis(frame: ByteArray): Long? {
        if (frame.size < BINARY_HEADER_LENGTH || !hasBinarySync(frame, 0)) return null
        val week = u16(frame, 10).toLong()
        val towMillis = u32(frame, 12).toLong() and 0xffff_ffffL
        return week * 604_800_000L + towMillis
    }

    private fun hasBinarySync(input: ByteArray, index: Int): Boolean =
        index + 2 < input.size &&
            input[index] == 0xAA.toByte() &&
            input[index + 1] == 0x44.toByte() &&
            input[index + 2] == 0xB5.toByte()

    private fun u16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

    private fun u32(bytes: ByteArray, offset: Int): UInt =
        ((bytes[offset].toInt() and 0xff).toUInt()) or
            ((bytes[offset + 1].toInt() and 0xff).toUInt() shl 8) or
            ((bytes[offset + 2].toInt() and 0xff).toUInt() shl 16) or
            ((bytes[offset + 3].toInt() and 0xff).toUInt() shl 24)

    private fun crc32(bytes: ByteArray, offset: Int, length: Int): UInt {
        var crc = 0u
        for (i in offset until offset + length) {
            crc = crc xor (bytes[i].toUInt() and 0xffu)
            repeat(8) {
                crc = if ((crc and 1u) != 0u) {
                    (crc shr 1) xor UNICORE_BINARY_CRC32_POLY
                } else {
                    crc shr 1
                }
            }
        }
        return crc
    }

    private fun stationId(bytes: ByteArray): String? =
        bytes.takeWhile { it != 0.toByte() }
            .toByteArray()
            .decodeToString()
            .filter { it.isLetterOrDigit() || it == '_' || it == '-' }
            .takeIf(String::isNotBlank)

    private fun gpsWeekTowUtc(frame: ByteArray): String? =
        runCatching {
            val gpsWeek = u16(frame, 10)
            val towMillis = u32(frame, 12).toLong()
            java.time.Instant.parse("1980-01-06T00:00:00Z")
                .plus(java.time.Duration.ofDays(gpsWeek.toLong() * 7L))
                .plusMillis(towMillis)
            .minusSeconds(18)
            .toString()
        }.getOrNull()

    private fun payloadFor(frame: ByteArray, expectedMessageId: Int): ByteArray? {
        if (!isValidFrame(frame)) return null
        if (messageId(frame) != expectedMessageId) return null
        val payloadLength = u16(frame, 6)
        return frame.copyOfRange(BINARY_HEADER_LENGTH, BINARY_HEADER_LENGTH + payloadLength)
    }

    private fun isReasonableRecordSet(payloadSize: Int, count: Int, recordLength: Int): Boolean =
        payloadSize >= SATELLITE_MONITOR_COUNT_LENGTH &&
            count in 0..((payloadSize - SATELLITE_MONITOR_COUNT_LENGTH) / recordLength)

    private fun observationKeyFromTrackingStatus(svid: Int, trackingStatus: Int): SatelliteSignalKey? =
        Um980SatelliteMapping.signalKeyFromTrackingStatus(svid, trackingStatus)

    private fun ByteArray.intLe(offset: Int): Int =
        (this[offset].toInt() and 0xff) or
            ((this[offset + 1].toInt() and 0xff) shl 8) or
            ((this[offset + 2].toInt() and 0xff) shl 16) or
            ((this[offset + 3].toInt() and 0xff) shl 24)

    private fun ByteArray.u16Le(offset: Int): Int =
        (this[offset].toInt() and 0xff) or ((this[offset + 1].toInt() and 0xff) shl 8)

    private fun ByteArray.i16Le(offset: Int): Int =
        ByteBuffer.wrap(this, offset, Short.SIZE_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .short
            .toInt()

    private fun ByteArray.bitsLe(startBit: Int, bitCount: Int): Long {
        require(bitCount in 0..Long.SIZE_BITS)
        var value = 0L
        for (bit in 0 until bitCount) {
            val absoluteBit = startBit + bit
            val byteIndex = absoluteBit / 8
            val bitIndex = absoluteBit % 8
            if (((this[byteIndex].toInt() ushr bitIndex) and 0x1) != 0) {
                value = value or (1L shl bit)
            }
        }
        return value
    }
}
