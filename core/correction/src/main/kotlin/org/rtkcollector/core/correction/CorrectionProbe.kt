package org.rtkcollector.core.correction

import java.time.Instant
import kotlin.math.abs

data class RoverEpoch(val utcMs: Long, val receivedElapsedMs: Long)

data class CorrectionObservationTime(val stationId: Int, val epochUtcMs: Long)

/** Reuse the full observation-body checks on already verified complete live frames. */
fun correctionObservationTime(frame: Rtcm3Frame, referenceUtcMs: Long): CorrectionObservationTime? {
    if (frame.crcValid != true || !validUtc(referenceUtcMs)) return null
    val observation = observation(frame) ?: return null
    return observation.utcAt(referenceUtcMs)?.let { CorrectionObservationTime(observation.station, it) }
}
data class AdmittedCorrectionFrame(val start: Long, val endExclusive: Long, val bytes: ByteArray)

sealed interface ProbeResult {
    data object Waiting : ProbeResult
    data class Failed(val reason: Reason) : ProbeResult
    data class Verified(
        val admittedFrames: List<AdmittedCorrectionFrame>, val resumeAt: Long,
        val stationId: Int, val epochUtcMs: Long,
    ) : ProbeResult

    enum class Reason { TIMEOUT, BUFFER_LIMIT, DISCONTINUOUS_INPUT, INVALID_CLOCK }
}

/** Serial, connection-local inspection. The owner fences rover evidence, records
 * the original bytes and commits Verified before any routing is permitted. */
class CorrectionProbe(
    private val generation: Long,
    private val startedElapsedMs: Long,
    maxAgeMs: Long,
    private val expectedStationId: Int? = null,
    private val lastAcceptedEpochUtcMs: Long? = null,
    private val constellations: Set<SatelliteConstellation> = SatelliteConstellation.entries.toSet(),
) {
    private val maxAgeMs = maxAgeMs.coerceAtMost(15_000L)
    private val buffer = ByteArray(MAX_PROBE_BYTES)
    private var start: Long? = null
    private var size = 0
    private var cursor = 0
    private var station: Int? = expectedStationId
    private val setup = mutableListOf<Pair<Int, AdmittedCorrectionFrame>>()
    private var terminal: ProbeResult? = null

    init {
        require(generation > 0 && startedElapsedMs >= 0 && maxAgeMs >= 0)
        require(expectedStationId == null || expectedStationId in 0..4095)
    }

    fun expire(elapsedMs: Long): ProbeResult {
        if (terminal is ProbeResult.Failed) return checkNotNull(terminal)
        if (elapsedMs < startedElapsedMs) return fail(ProbeResult.Reason.INVALID_CLOCK)
        if (elapsedMs - startedElapsedMs >= TIMEOUT_MS) return fail(ProbeResult.Reason.TIMEOUT)
        return terminal ?: ProbeResult.Waiting
    }

    fun stillEligible(result: ProbeResult.Verified, elapsedMs: Long, utcMs: Long, rover: RoverEpoch?): Boolean =
        expire(elapsedMs) === result && eligibleEpoch(result.epochUtcMs, elapsedMs, utcMs, rover)

    fun accept(
        generation: Long, correctionStart: Long, bytes: ByteArray, elapsedMs: Long, utcMs: Long, rover: RoverEpoch?,
    ): ProbeResult {
        if (generation != this.generation) return ProbeResult.Waiting
        val state = expire(elapsedMs)
        if (state != ProbeResult.Waiting) return state
        if (!validUtc(utcMs)) return fail(ProbeResult.Reason.INVALID_CLOCK)
        if (bytes.size > MAX_PROBE_BYTES - size) return fail(ProbeResult.Reason.BUFFER_LIMIT)
        val base = start ?: correctionStart
        if (correctionStart < 0 || correctionStart > Long.MAX_VALUE - bytes.size || correctionStart != base + size) {
            return fail(ProbeResult.Reason.DISCONTINUOUS_INPUT)
        }
        start = base
        bytes.copyInto(buffer, size)
        size += bytes.size
        while (cursor < size) {
            val first = cursor
            if (u8(first) != 0xd3) { cursor++; continue }
            if (size - first < 3) break
            if (u8(first + 1) and 0xfc != 0) { cursor++; continue }
            val payload = (u8(first + 1) shl 8) or u8(first + 2)
            if (payload < 2) { cursor++; continue }
            val end = first + payload + 6
            if (end > size) break
            val wire = buffer.copyOfRange(first, end)
            val crc = (u8(end - 3) shl 16) or (u8(end - 2) shl 8) or u8(end - 1)
            if (Rtcm3Extractor.crc24q(wire, wire.size - 3) != crc) { cursor++; continue }
            cursor = end
            val type = (u8(first + 3) shl 4) or (u8(first + 4) ushr 4)
            val admitted = AdmittedCorrectionFrame(base + first, base + end, wire)
            val frame = Rtcm3Frame(wire, payload, type, crcValid = true)
            val metadata = setupStation(frame)
            if (metadata != null) {
                if (station == null && (type == 1005 || type == 1006)) station = metadata
                if (station == null || station == metadata) setup += metadata to admitted
                continue
            }
            val observation = observation(frame) ?: continue
            if (observation.constellation !in constellations || station?.let { it != observation.station } == true) continue
            val epoch = observation.utcAt(utcMs) ?: continue
            if (!eligibleEpoch(epoch, elapsedMs, utcMs, rover)) continue
            return ProbeResult.Verified(
                setup.filter { it.first == observation.station }.map { it.second } + admitted,
                base + end, observation.station, epoch,
            ).also { terminal = it }
        }
        return ProbeResult.Waiting
    }

    private fun u8(index: Int) = buffer[index].toInt() and 0xff
    private fun eligibleEpoch(epoch: Long, elapsedMs: Long, utcMs: Long, rover: RoverEpoch?): Boolean {
        val independent = rover?.takeIf {
            validUtc(it.utcMs) && it.receivedElapsedMs in 0..elapsedMs && elapsedMs - it.receivedElapsedMs <= 5_000L
        }?.utcMs
        return validUtc(utcMs) && utcMs - epoch in -1_000L..maxAgeMs &&
            (independent == null || independent - epoch in -1_000L..maxAgeMs) &&
            (lastAcceptedEpochUtcMs == null || epoch > lastAcceptedEpochUtcMs)
    }
    private fun fail(reason: ProbeResult.Reason) = ProbeResult.Failed(reason).also { terminal = it }

    companion object {
        const val MAX_PROBE_BYTES = 256 * 1024
        const val TIMEOUT_MS = 20_000L
    }
}

private fun setupStation(frame: Rtcm3Frame): Int? {
    if (frame.messageType == 1005 || frame.messageType == 1006) {
        if (frame.payloadLength != (if (frame.messageType == 1005) 19 else 21)) return null
        return Rtcm3ReferenceStationParser.parse(frame)?.takeIf {
            it.latDeg.isFinite() && it.lonDeg.isFinite() && it.heightM.isFinite() &&
                (it.ecefXM != 0.0 || it.ecefYM != 0.0 || it.ecefZM != 0.0)
        }?.stationId
    }
    return runCatching {
        val bits = frame.payloadReader()
        val type = bits.unsigned(12).toInt()
        val station = bits.unsigned(12).toInt()
        when (type) {
            1007, 1008, 1033 -> {
                fun string() { bits.skip(bits.unsigned(8).toInt() * 8) }
                string()
                bits.skip(8)
                if (type != 1007) string()
                if (type == 1033) repeat(3) { string() }
            }
            1230 -> {
                bits.skip(4)
                val count = Integer.bitCount(bits.unsigned(4).toInt())
                if (count == 0) return null
                bits.skip(count * 16)
            }
            else -> return null
        }
        station.takeIf { bits.remaining in 0..7 }
    }.getOrNull()
}

private enum class WireClock { GPST_WEEK, BDT_WEEK, GLOT_WEEK, GLOT_DAY }

private data class Observation(
    val station: Int, val constellation: SatelliteConstellation, val epoch: Long, val clock: WireClock,
) {
    fun utcAt(reference: Long): Long? = when (clock) {
        WireClock.GPST_WEEK, WireClock.BDT_WEEK -> {
            val offset = gpsLeapDates.count { it <= reference } * 1_000L -
                (if (clock == WireClock.BDT_WEEK) 14_000L else 0L)
            nearestEpoch(epoch, reference - GPS_EPOCH + offset, WEEK_MS)?.plus(GPS_EPOCH)?.minus(offset)
        }
        WireClock.GLOT_WEEK -> {
            val day = epoch ushr 27
            val time = epoch and ((1L shl 27) - 1)
            if (day > 6 || time >= DAY_MS) null
            else nearestEpoch(day * DAY_MS + time, reference - GPS_EPOCH + GLOT_OFFSET, WEEK_MS)
                ?.plus(GPS_EPOCH)?.minus(GLOT_OFFSET)
        }
        WireClock.GLOT_DAY -> nearestEpoch(epoch, reference + GLOT_OFFSET, DAY_MS)?.minus(GLOT_OFFSET)
    }
}

private fun observation(frame: Rtcm3Frame): Observation? = runCatching {
    val bits = frame.payloadReader()
    val type = bits.unsigned(12).toInt()
    val station = bits.unsigned(12).toInt()
    if (type in setOf(1002, 1004, 1010, 1012)) return legacyObservation(bits, type, station)
    val constellation = RtcmSignalMapping.constellationFor(type) ?: return null
    val kind = type % 10
    if (kind !in 4..7) return null
    val epoch = bits.unsigned(30)
    bits.skip(19)
    val satellites = (1..64).count { bits.unsigned(1) == 1L }
    val signals = (1..32).filter { bits.unsigned(1) == 1L }
    if (satellites == 0 || signals.isEmpty() || satellites * signals.size > 64) return null
    val cells = buildList {
        repeat(satellites) { satellite ->
            signals.forEach { signal -> if (bits.unsigned(1) == 1L) add(satellite to signal) }
        }
    }
    if (cells.isEmpty()) return null
    val highResolution = kind >= 6
    val hasRate = kind == 5 || kind == 7
    // Field blocks match the pinned RTKLIB-EX decode_msm4 through decode_msm7 layouts.
    val rough = List(satellites) { bits.unsigned(8) }
    if (hasRate) bits.skip(4 * satellites)
    bits.skip(10 * satellites)
    if (hasRate) bits.skip(14 * satellites)
    val ranges = List(cells.size) { bits.signed(if (highResolution) 20 else 15) }
    val phases = List(cells.size) { bits.signed(if (highResolution) 24 else 22) }
    bits.skip(cells.size * (if (highResolution) 21 else 11))
    if (hasRate) bits.skip(15 * cells.size)
    if (bits.remaining !in 0..7 || cells.indices.none { index ->
        val (satellite, signal) = cells[index]
        rough[satellite] in 1..254 &&
            RtcmSignalMapping.bandFor(constellation, signal) != SatelliteFrequencyBand.UNKNOWN &&
            ranges[index] != (if (highResolution) -524_288L else -16_384L) &&
            phases[index] != (if (highResolution) -8_388_608L else -2_097_152L)
    }) return null
    val clock = when (constellation) {
        SatelliteConstellation.GLONASS -> WireClock.GLOT_WEEK
        SatelliteConstellation.BEIDOU -> WireClock.BDT_WEEK
        else -> WireClock.GPST_WEEK
    }
    Observation(station, constellation, epoch, clock)
}.getOrNull()

private fun legacyObservation(bits: RtcmBitReader, type: Int, station: Int): Observation? {
    val glonass = type == 1010 || type == 1012
    val epoch = bits.unsigned(if (glonass) 27 else 30)
    bits.skip(1)
    val satellites = bits.unsigned(5).toInt()
    bits.skip(4)
    var usable = false
    repeat(satellites) {
        val satellite = bits.unsigned(6)
        bits.skip(1)
        val channel = if (glonass) bits.unsigned(5) else null
        val range = bits.unsigned(if (glonass) 25 else 24)
        val phase = bits.signed(20)
        bits.skip(7)
        val ambiguity = bits.unsigned(if (glonass) 7 else 8)
        bits.skip(8)
        if (type == 1004 || type == 1012) bits.skip(51)
        if (satellite in 1..(if (glonass) 27 else 63) &&
            (channel == null || channel <= 13) && (range > 0 || ambiguity > 0) && phase != -524_288L) usable = true
    }
    return if (usable && bits.remaining in 0..7) Observation(
        station, if (glonass) SatelliteConstellation.GLONASS else SatelliteConstellation.GPS,
        epoch, if (glonass) WireClock.GLOT_DAY else WireClock.GPST_WEEK,
    ) else null
}

private fun Rtcm3Frame.payloadReader() = RtcmBitReader(bytes, 24, payloadLength * 8)

private fun nearestEpoch(epoch: Long, current: Long, period: Long): Long? {
    if (epoch !in 0 until period) return null
    val cycle = Math.floorDiv(current, period) * period
    return listOf(cycle - period, cycle, cycle + period).minBy { abs(current - it - epoch) } + epoch
}

private fun validUtc(time: Long) = time in GPS_EPOCH..(Long.MAX_VALUE / 2)
private val GPS_EPOCH = Instant.parse("1980-01-06T00:00:00Z").toEpochMilli()
private const val DAY_MS = 86_400_000L
private const val WEEK_MS = 7 * DAY_MS
private const val GLOT_OFFSET = 10_800_000L

// UTC dates at which GPST-UTC increased, in ascending order.
private val gpsLeapDates = listOf(
    "1981-07-01", "1982-07-01", "1983-07-01", "1985-07-01", "1988-01-01", "1990-01-01",
    "1991-01-01", "1992-07-01", "1993-07-01", "1994-07-01", "1996-01-01", "1997-07-01",
    "1999-01-01", "2006-01-01", "2009-01-01", "2012-07-01", "2015-07-01", "2017-01-01",
).map { Instant.parse("${it}T00:00:00Z").toEpochMilli() }
