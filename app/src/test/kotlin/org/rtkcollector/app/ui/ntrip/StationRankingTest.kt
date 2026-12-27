package org.rtkcollector.app.ui.ntrip

import org.junit.Assert.*
import org.junit.Test
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.StationKey
import org.rtkcollector.core.correction.StationGga
import org.rtkcollector.core.correction.StationRow
import org.rtkcollector.core.correction.StationService

class StationRankingTest {
    @Test
    fun ranksOnlyPhysicalCompatibleStationsWithoutChangingSelectionOrder() {
        fun candidate(caster: String, station: String, longitude: Double?, service: StationService = StationService.PHYSICAL,
            gga: StationGga = StationGga.NOT_REQUIRED, saved: List<NtripMountpointProfile> = emptyList()) =
            StationCandidate(StationKey(caster, station), caster,
                StationRow(station, "", "", 0.0, longitude, emptyList(), service, gga, true), saved)
        val near = NtripMountpointProfile("stored", "Stored", "z", "END", baseLatDeg = 0.0, baseLonDeg = 179.0)
        val candidates = listOf(candidate("z", "END", 100.0, saved = listOf(near)),
            candidate("b", "SAME", -179.0), candidate("a", "SAME", -179.0),
            candidate("a", "VRS", 179.9, service = StationService.VIRTUAL),
            candidate("a", "NEEDS_GGA", 179.9, gga = StationGga.REQUIRED),
            candidate("a", "MISSING", null))
        val original = candidates.map { it.key }
        val ranked = rankStations(PositionSample(StationCoordinates(0.0, 180.0), 0L, false, false), candidates) { a, b ->
            val separation = kotlin.math.abs(a.lonDeg - b.lonDeg)
            minOf(separation, 360.0 - separation) * 111_319.49
        }
        assertEquals(listOf("a", "b", "z"), ranked.map { it.candidate.key.casterId })
        assertEquals(111.31949, ranked.first().km, 0.001)
        assertEquals(original, candidates.map { it.key })
        assertNull(stationCoordinates(91.0, 0.0))
        assertNull(stationCoordinates(45.0, Double.NaN))
    }
}
