package org.rtkcollector.app.ui.ntrip

import org.rtkcollector.app.profile.StationBandOwner
import org.rtkcollector.app.profile.StationBandSnapshot
import org.rtkcollector.core.correction.SatelliteConstellation
import org.rtkcollector.core.correction.SatelliteFrequencyBand
import org.rtkcollector.core.correction.StationCarrier

internal data class StationBandDisplay(
    val bands: List<SatelliteFrequencyBand>,
    val provenance: String,
    val byConstellation: Set<Pair<SatelliteConstellation, SatelliteFrequencyBand>> = emptySet(),
) {
    val compactLabel: String get() = bands.joinToString("/") { it.name }
}

internal fun stationBandDisplay(
    snapshot: StationBandSnapshot,
    owner: StationBandOwner,
    isConnectedHere: Boolean,
    advertised: StationCarrier?,
    nowMillis: Long,
): StationBandDisplay? {
    val live = snapshot.live?.takeIf { isConnectedHere && snapshot.active?.owner == owner }
    val seen = (live ?: snapshot.seen[owner])?.takeIf { it.atMillis in 1..nowMillis }
    if (seen != null) {
        val age = (nowMillis - seen.atMillis) / 60_000L
        val provenance = when {
            live === seen -> "Observed"
            age == 0L -> "Seen just now"
            age < 60 -> "Seen ${age}m ago"
            age < 1440 -> "Seen ${age / 60}h ago"
            else -> "Seen ${age / 1440}d ago"
        }
        return StationBandDisplay(seen.bands.map { it.second }.distinct().sorted(), provenance, seen.bands)
    }
    val bands = when (advertised) {
        StationCarrier.L1 -> listOf(SatelliteFrequencyBand.L1)
        StationCarrier.L1_L2 -> listOf(SatelliteFrequencyBand.L1, SatelliteFrequencyBand.L2)
        StationCarrier.NO_PHASE, null -> return null
    }
    return StationBandDisplay(bands, "Advertised")
}

internal fun stationBandName(system: SatelliteConstellation, band: SatelliteFrequencyBand): String =
    when (system) {
        SatelliteConstellation.GALILEO -> when (band) {
            SatelliteFrequencyBand.L1 -> "E1"
            SatelliteFrequencyBand.L5 -> "E5a"
            SatelliteFrequencyBand.L6 -> "E6"
            SatelliteFrequencyBand.L7 -> "E5b"
            SatelliteFrequencyBand.L8 -> "E5"
            else -> band.name
        }
        SatelliteConstellation.BEIDOU -> when (band) {
            SatelliteFrequencyBand.L1 -> "B1"
            SatelliteFrequencyBand.L5 -> "B2a"
            SatelliteFrequencyBand.L6 -> "B3"
            SatelliteFrequencyBand.L7 -> "B2b/B2I"
            SatelliteFrequencyBand.L8 -> "B2"
            else -> band.name
        }
        SatelliteConstellation.GLONASS -> "G" + band.name.removePrefix("L")
        else -> band.name
    }
