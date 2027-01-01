package org.rtkcollector.app.recording

import org.rtkcollector.core.capture.RecordingHealthMonitor
import org.rtkcollector.core.session.SessionMode

/** Evidence at the policy boundary; protocol kinds require prior framing and checksum checks. */
internal enum class StreamKind {
    UM980_BINARY_NAVIGATION,
    UM980_ASCII_NAVIGATION,
    UM980_OBSERVATIONS,
    UBX_NAVIGATION,
    UBX_OBSERVATIONS,
    NMEA_NAVIGATION,
    BASE_RTCM,
    SECONDARY_TELEMETRY,
    MAINTENANCE_RESPONSE,
    CASTER_GGA,
    UNSOLICITED_CORRECTIONS,
    UNVERIFIED,
}

internal class ReceiverStreamPolicy(
    private val accepted: Set<StreamKind>,
    val silenceMs: Long,
    val opaque: Boolean,
    val expectsPosition: Boolean,
) {
    fun accepts(kind: StreamKind): Boolean = kind in accepted
}

internal fun streamPolicy(family: String, commands: List<String>, mode: SessionMode): ReceiverStreamPolicy {
    val um980 = family.startsWith("um980", true) || family.startsWith("unicore", true)
    val ublox = family.startsWith("ublox", true)
    val generic = family.contains("nmea", true)
    val base = mode == SessionMode.FIXED_BASE
    val fallback = buildSet {
        if (um980) addAll(um980Streams)
        if (ublox) addAll(ubloxStreams)
        if (um980 || ublox || generic) add(StreamKind.NMEA_NAVIGATION)
        if (base && (um980 || generic || ublox)) add(StreamKind.BASE_RTCM)
    }
    val configured = mutableMapOf<Pair<String, String>, Pair<StreamKind, Double?>>()
    for (command in commands) {
        val fields = command.substringBefore('#').trim().split(commandSeparator)
        val head = fields.first().uppercase(java.util.Locale.ROOT)
        if (um980 && head == "UNLOG") {
            val port = fields.getOrNull(1)?.uppercase(java.util.Locale.ROOT)
            if (port == null) configured.clear()
            else configured.keys.removeAll { it.second == port }
            continue
        }
        if (ublox && head == "!UBX" && fields.getOrNull(1).equals("CFG-MSG", true) && fields.size == 10) {
            val classId = fields[2].toIntOrNull()
            val messageId = fields[3].toIntOrNull()
            val key = "${fields[2]}:${fields[3]}" to ""
            val kind = when {
                classId == 1 && messageId in setOf(2, 6, 7) -> StreamKind.UBX_NAVIGATION
                classId == 2 && messageId in setOf(16, 19, 21) -> StreamKind.UBX_OBSERVATIONS
                classId == 240 && messageId in setOf(0, 1, 4) -> StreamKind.NMEA_NAVIGATION
                else -> null
            }
            if (kind != null) {
                val rates = fields.drop(4).mapNotNull { it.toIntOrNull() }
                if (rates.size == 6 && rates.any { it > 0 }) configured[key] = kind to null
                else if (rates.size == 6) configured.remove(key)
            }
            continue
        }
        val name = if (head == "LOG") fields.getOrNull(1)?.uppercase(java.util.Locale.ROOT) ?: continue else head
        val kind = when {
            um980 && name in setOf("BESTNAVB", "BESTPOSB") -> StreamKind.UM980_BINARY_NAVIGATION
            um980 && name in setOf("BESTNAVA", "BESTPOSA") -> StreamKind.UM980_ASCII_NAVIGATION
            um980 && name in setOf("OBSVMB", "OBSVMA", "OBSVMCMPB", "OBSVMCMPA") -> StreamKind.UM980_OBSERVATIONS
            nmeaNavigation.matches(name) -> StreamKind.NMEA_NAVIGATION
            base && rtcmOutput.matches(name) -> StreamKind.BASE_RTCM
            else -> null
        }
        if (kind !in fallback || kind == null) continue
        val tail = fields.drop(if (head == "LOG") 2 else 1)
        val port = tail.firstOrNull()?.uppercase(java.util.Locale.ROOT)?.takeIf { it.startsWith("COM") }.orEmpty()
        val interval = tail.lastOrNull()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
        configured[name to port] = kind to interval
    }
    val accepted = if (configured.isEmpty()) fallback else configured.values.mapTo(mutableSetOf()) { it.first }
    val fastestSeconds = configured.values.map { it.second }.takeIf { periods -> periods.all { it != null } }
        ?.filterNotNull()?.minOrNull()
    val scheduledSilence = fastestSeconds?.let { kotlin.math.ceil(it * 2_000).toLong() } ?: 0L
    return ReceiverStreamPolicy(
        accepted = accepted,
        silenceMs = maxOf(RecordingHealthMonitor.DEFAULT_RECEIVER_STALL_MILLIS, scheduledSilence),
        opaque = fallback.isEmpty(),
        expectsPosition = !base && accepted.any { it in positioningStreams },
    )
}

private val commandSeparator = Regex("\\s+")
private val nmeaNavigation = Regex("G[ABLNPSQ][A-Z]?(?:GGA|GNS|RMC|GLL)")
private val rtcmOutput = Regex("RTCM[0-9]{4}")
private val um980Streams = setOf(StreamKind.UM980_BINARY_NAVIGATION, StreamKind.UM980_ASCII_NAVIGATION, StreamKind.UM980_OBSERVATIONS)
private val ubloxStreams = setOf(StreamKind.UBX_NAVIGATION, StreamKind.UBX_OBSERVATIONS)
private val positioningStreams = setOf(StreamKind.UM980_BINARY_NAVIGATION, StreamKind.UM980_ASCII_NAVIGATION,
    StreamKind.UBX_NAVIGATION, StreamKind.NMEA_NAVIGATION)
