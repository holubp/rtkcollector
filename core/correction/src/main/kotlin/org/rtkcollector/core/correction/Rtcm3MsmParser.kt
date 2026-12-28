package org.rtkcollector.core.correction

object Rtcm3MsmParser {
    fun parse(frame: Rtcm3Frame): Rtcm3MsmObservation {
        return runCatching {
            if (frame.crcValid == false) {
                return Rtcm3MsmObservation(diagnostic = "RTCM frame failed CRC validation.")
            }

            val bits = RtcmBitReader(frame.bytes, bitOffset = 24, bitLength = frame.payloadLength * 8)
            val messageType = bits.unsigned(12).toInt()
            val constellation = RtcmSignalMapping.constellationFor(messageType) ?: return Rtcm3MsmObservation(
                diagnostic = "Unsupported message type $messageType",
            )
            val stationId = bits.unsigned(12).toInt()
            val msmKind = messageType % 10

            val (satellites, activeCells) = readCells(bits)

            val cn0Values = readCn0Values(bits, satellites.size, activeCells.size, msmKind)

            val parsedSignals = activeCells.mapIndexed { index, (satellite, signal) ->
                Rtcm3MsmSignal(
                    key = SatelliteSignalKey(
                        constellation = constellation,
                        svid = satellite,
                        band = RtcmSignalMapping.bandFor(constellation, signal),
                        signalCode = RtcmSignalMapping.signalCode(signal),
                    ),
                    base = BaseSignalState(
                        stationId = stationId,
                        cn0DbHz = cn0Values?.getOrNull(index),
                    ),
                )
            }

            Rtcm3MsmObservation(
                messageType = messageType,
                stationId = stationId,
                signals = parsedSignals,
            )
        }.getOrElse {
            Rtcm3MsmObservation(diagnostic = "Malformed or truncated RTCM MSM frame: ${it.message ?: it::class.simpleName}")
        }
    }

    /** Strict evidence for discovery; the live monitor can still show mask-only visibility. */
    fun observedBands(
        frame: Rtcm3Frame,
        expectedStationId: Int? = null,
    ): Set<Pair<SatelliteConstellation, SatelliteFrequencyBand>> {
        if (frame.crcValid != true || frame.payloadLength !in 1..1023 ||
            frame.bytes.size != frame.payloadLength + 6
        ) return emptySet()

        return runCatching {
            val bits = RtcmBitReader(frame.bytes, bitOffset = 24, bitLength = frame.payloadLength * 8)
            val type = bits.unsigned(12).toInt()
            val constellation = RtcmSignalMapping.constellationFor(type) ?: return emptySet()
            val layout = ObservationLayout.forKind(type % 10) ?: return emptySet()
            val station = bits.unsigned(12).toInt()
            if (expectedStationId != null && station != expectedStationId) return emptySet()
            val (satellites, cells) = readCells(bits, strict = true)
            if (cells.isEmpty()) return emptySet()
            val required = satellites.size * layout.satelliteBits +
                cells.size * (layout.pseudorangeBits + layout.phaseBits + layout.otherCellBits)
            if (bits.remaining - required !in 0..7) return emptySet()

            val missingRoughRange = if (layout.satelliteBits > 10) {
                satellites.filterTo(mutableSetOf()) { bits.unsigned(8) == 255L }
                    .also { bits.skip((layout.satelliteBits - 8) * satellites.size) }
            } else {
                bits.skip(layout.satelliteBits * satellites.size)
                emptySet()
            }
            val pseudorange = validMeasurements(bits, cells.size, layout.pseudorangeBits)
            val phase = validMeasurements(bits, cells.size, layout.phaseBits)
            buildSet {
                cells.forEachIndexed { index, (satellite, signal) ->
                    val band = RtcmSignalMapping.bandFor(constellation, signal)
                    if (satellite !in missingRoughRange && band != SatelliteFrequencyBand.UNKNOWN &&
                        (pseudorange[index] || phase[index])
                    ) add(constellation to band)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun validMeasurements(bits: RtcmBitReader, count: Int, width: Int): BooleanArray {
        if (width == 0) return BooleanArray(count)
        val invalid = 1L shl (width - 1)
        return BooleanArray(count) { bits.unsigned(width) != invalid }
    }

    private fun readCells(bits: RtcmBitReader, strict: Boolean = false): Pair<List<Int>, List<Pair<Int, Int>>> {
        // Epoch, continuation, station issue, clocks and smoothing precede the masks.
        bits.skip(30 + 1 + 3 + 7 + 2 + 2 + 1 + 3)
        val satellites = readMask(bits, 64)
        val signals = readMask(bits, 32)
        require(!strict || satellites.size * signals.size <= 64)
        return satellites to satellites.flatMap { satellite ->
            signals.mapNotNull { signal ->
                if (bits.unsigned(1) == 1L) satellite to signal else null
            }
        }
    }

    private fun readCn0Values(
        bits: RtcmBitReader,
        satelliteCount: Int,
        cellCount: Int,
        msmKind: Int,
    ): List<Double?>? {
        if (cellCount == 0) return emptyList()
        val layout = MsmLayout.forKind(msmKind) ?: return null
        val requiredBits = layout.satelliteBits * satelliteCount +
            layout.cellBitsBeforeCn0 * cellCount +
            layout.cn0Bits * cellCount
        if (bits.remaining < requiredBits) return null

        bits.skip(layout.satelliteBits * satelliteCount)
        bits.skip(layout.cellBitsBeforeCn0 * cellCount)
        return List(cellCount) {
            when (layout.cn0Bits) {
                6 -> bits.unsigned(6).toDouble()
                10 -> bits.unsigned(10) * 0.0625
                else -> null
            }
        }
    }

    private fun readMask(bits: RtcmBitReader, width: Int): List<Int> {
        val result = mutableListOf<Int>()
        for (index in 1..width) {
            if (bits.unsigned(1) == 1L) {
                result += index
            }
        }
        return result
    }

    private data class MsmLayout(
        val satelliteBits: Int,
        val cellBitsBeforeCn0: Int,
        val cn0Bits: Int,
    ) {
        companion object {
            fun forKind(kind: Int): MsmLayout? = when (kind) {
                4 -> MsmLayout(
                    satelliteBits = 18,
                    cellBitsBeforeCn0 = 15 + 22 + 4 + 1,
                    cn0Bits = 6,
                )
                5 -> MsmLayout(
                    satelliteBits = 36,
                    cellBitsBeforeCn0 = 15 + 22 + 4 + 1,
                    cn0Bits = 6,
                )
                6 -> MsmLayout(
                    satelliteBits = 18,
                    cellBitsBeforeCn0 = 20 + 24 + 10 + 1,
                    cn0Bits = 10,
                )
                7 -> MsmLayout(
                    satelliteBits = 36,
                    cellBitsBeforeCn0 = 20 + 24 + 10 + 1,
                    cn0Bits = 10,
                )
                else -> null
            }
        }
    }

    private data class ObservationLayout(
        val satelliteBits: Int,
        val pseudorangeBits: Int,
        val phaseBits: Int,
        val otherCellBits: Int,
    ) {
        companion object {
            fun forKind(kind: Int): ObservationLayout? = when (kind) {
                1 -> ObservationLayout(10, 15, 0, 0)
                2 -> ObservationLayout(10, 0, 22, 5)
                3 -> ObservationLayout(10, 15, 22, 5)
                4 -> ObservationLayout(18, 15, 22, 11)
                5 -> ObservationLayout(36, 15, 22, 26)
                6 -> ObservationLayout(18, 20, 24, 21)
                7 -> ObservationLayout(36, 20, 24, 36)
                else -> null
            }
        }
    }
}
