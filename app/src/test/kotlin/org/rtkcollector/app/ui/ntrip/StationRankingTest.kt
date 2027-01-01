package org.rtkcollector.app.ui.ntrip

import org.junit.Assert.*
import org.junit.Test
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.assertSafeUiDiagnostic
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.StationKey
import org.rtkcollector.app.profile.CachedStations
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.app.profile.CorrectionChoice
import org.rtkcollector.core.correction.StationGga
import org.rtkcollector.core.correction.StationRow
import org.rtkcollector.core.correction.StationService

class StationRankingTest {
    @Test
    fun unlistedDiscoverySelectionReportsOnlyTheConfirmedWarningPath() {
        val revision = CasterRevision("private-caster", 1)
        val station = NtripMountpointProfile("private-id", "Private station", revision.casterId, "PRIVATE-MOUNT")
        val choice = CorrectionChoice.saved(station)
        val emptyTable = CachedStations(revision, emptyList(), 1L)
        val listed = emptyTable.copy(rows = listOf(StationRow(station.mountpoint, "", "", null, null, emptyList(),
            StationService.PHYSICAL, StationGga.NOT_REQUIRED, true)))
        val diagnostics = mutableListOf<OperatorDiagnostic>()
        val actions = mutableListOf<String>()
        fun dispatch(cacheLoaded: Boolean, table: CachedStations?) = dispatchSavedStationDecision(
            savedStationDecision(choice, revision, cacheLoaded, table, 2L),
            reportDiagnostic = { diagnostics.add(it); false },
            waitForCache = { actions += "wait" },
            confirmUnlisted = { actions += "confirm" },
            select = { actions += "select" },
        )

        dispatch(false, null)
        dispatch(true, listed)
        assertTrue(diagnostics.isEmpty())
        dispatch(true, emptyTable)
        assertEquals(listOf("wait", "select", "confirm"), actions)
        assertEquals("Unlisted discovery warning needs a Verbose entry", 1, diagnostics.size)
        assertSafeUiDiagnostic(diagnostics.single(), DiagnosticCode.MOUNTPOINT_SUSPECT_INVALID,
            DiagnosticSeverity.WARNING, DiagnosticCause.UNAVAILABLE, station.mountpoint, station.id, revision.casterId)
    }

    @Test
    fun savedOnlyStationsKeepTheirIdentityAndFreshUnlistedEvidence() {
        val revision = CasterRevision("caster", 1)
        val key = StationKey(revision.casterId, "SAVED")
        val saved = NtripMountpointProfile("a", "Saved", key.casterId, key.mountpoint)
        val row = StationView(StationCandidate(key, "Caster", null, listOf(saved)), revision, 12.0, false)
        val state = SwitchingState(recording = true, current = null, connected = false)
        assertFalse(state.validateSelection(row, savedId = null))
        assertTrue(state.validateSelection(row, saved.id))
        assertFalse(state.copy(selectionLocked = true).validateSelection(row, saved.id))

        val table = CachedStations(revision, emptyList(), 1L)
        val listed = table.copy(rows = listOf(StationRow(key.mountpoint, "", "", null, null, emptyList(),
            StationService.PHYSICAL, StationGga.NOT_REQUIRED, true)), fetchedAtMillis = 2L)
        val choice = CorrectionChoice.saved(saved)
        assertEquals(SavedStationDecision.WAIT_FOR_CACHE, savedStationDecision(choice, revision, false, null, 2L))
        assertEquals(SavedStationDecision.CONFIRM_UNLISTED, savedStationDecision(choice, revision, true, table, 2L))
        assertEquals(SavedStationDecision.SELECT, savedStationDecision(choice, revision, true, listed, 2L))
        assertEquals(SavedStationDecision.SELECT, savedStationDecision(choice, revision, true, table, 86_400_001L))
        assertEquals(SavedStationDecision.SELECT, savedStationDecision(choice, revision, true, null, 2L))
    }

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
