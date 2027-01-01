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

@Suppress("UNUSED_PARAMETER")
internal fun streamPolicy(family: String, commands: List<String>, mode: SessionMode): ReceiverStreamPolicy {
    // RED adapter: expose the RC22 family-level checks and default timeout,
    // without changing the service or interpreting the command script yet.
    val um980 = family.startsWith("um980", true) || family.startsWith("unicore", true)
    val ublox = family.startsWith("ublox", true)
    val framed = um980 || ublox || family.contains("nmea", true)
    val accepted = when {
        ublox -> setOf(
            StreamKind.UBX_NAVIGATION, StreamKind.UBX_OBSERVATIONS, StreamKind.NMEA_NAVIGATION,
            StreamKind.SECONDARY_TELEMETRY, StreamKind.MAINTENANCE_RESPONSE,
        )
        framed -> setOf(
            StreamKind.UM980_BINARY_NAVIGATION, StreamKind.UM980_ASCII_NAVIGATION,
            StreamKind.UM980_OBSERVATIONS, StreamKind.NMEA_NAVIGATION,
            StreamKind.SECONDARY_TELEMETRY, StreamKind.MAINTENANCE_RESPONSE,
        )
        else -> emptySet()
    }
    return ReceiverStreamPolicy(
        accepted = accepted,
        silenceMs = RecordingHealthMonitor.DEFAULT_RECEIVER_STALL_MILLIS,
        opaque = !framed,
        expectsPosition = framed && mode != SessionMode.FIXED_BASE,
    )
}
