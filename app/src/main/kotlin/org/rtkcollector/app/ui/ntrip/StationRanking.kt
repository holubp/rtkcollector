package org.rtkcollector.app.ui.ntrip

import android.location.Location
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.StationKey
import org.rtkcollector.core.correction.StationGga
import org.rtkcollector.core.correction.StationRow
import org.rtkcollector.core.correction.StationService

internal data class StationCoordinates(val latDeg: Double, val lonDeg: Double) {
    init { require(latDeg in -90.0..90.0 && lonDeg in -180.0..180.0) }
}

internal fun stationCoordinates(lat: Double?, lon: Double?): StationCoordinates? =
    if (lat != null && lat in -90.0..90.0 && lon != null && lon in -180.0..180.0) StationCoordinates(lat, lon) else null

internal data class PositionSample(
    val coordinates: StationCoordinates,
    val ageMs: Long,
    val approximate: Boolean,
    val fromPhone: Boolean,
)

internal data class StationCandidate(
    val key: StationKey,
    val casterName: String,
    val advertised: StationRow?,
    val saved: List<NtripMountpointProfile>,
) {
    val compatibleSaved = saved.filter { source ->
        source.ggaUploadPolicy.isBlank() && source.expectedFormat.equals("RTCM3", true) &&
            !source.remoteBaseRawAvailable
    }
    val canChoose: Boolean
        get() = advertised?.let { it.service == StationService.PHYSICAL &&
            it.gga == StationGga.NOT_REQUIRED && it.isRtcm3 } ?: compatibleSaved.isNotEmpty()
    val hasConflictingSavedPolicies: Boolean
        get() = saved.size > 1 && saved.map { listOf(it.ggaUploadPolicy, it.expectedFormat,
            it.remoteBaseRawAvailable) }.distinct().size > 1
    val coordinates: StationCoordinates?
        get() {
            val stored = compatibleSaved.mapNotNull { stationCoordinates(it.baseLatDeg, it.baseLonDeg) }.distinct()
            return stored.singleOrNull() ?: stationCoordinates(advertised?.latitudeDeg, advertised?.longitudeDeg)
        }
}

internal data class RankedStation(val candidate: StationCandidate, val km: Double)

internal fun rankStations(
    position: PositionSample,
    stations: List<StationCandidate>,
    distanceMetres: (StationCoordinates, StationCoordinates) -> Double = ::wgs84Distance,
): List<RankedStation> = stations.mapNotNull { candidate ->
    val target = candidate.coordinates?.takeIf { candidate.canChoose } ?: return@mapNotNull null
    val metres = distanceMetres(position.coordinates, target)
    if (!metres.isFinite() || metres < 0.0) null else RankedStation(candidate, metres / 1_000.0)
}.sortedWith(compareBy<RankedStation>({ it.km }, { it.candidate.key.casterId }, { it.candidate.key.mountpoint }))

internal fun wgs84Distance(first: StationCoordinates, second: StationCoordinates): Double {
    val result = FloatArray(1)
    Location.distanceBetween(first.latDeg, first.lonDeg, second.latDeg, second.lonDeg, result)
    return result[0].toDouble()
}
