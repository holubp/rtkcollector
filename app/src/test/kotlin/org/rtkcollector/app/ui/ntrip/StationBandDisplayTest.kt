package org.rtkcollector.app.ui.ntrip

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.app.profile.StationBandOwner
import org.rtkcollector.app.profile.StationBandSnapshot
import org.rtkcollector.app.profile.StationBandStream
import org.rtkcollector.core.correction.SatelliteConstellation
import org.rtkcollector.core.correction.SatelliteFrequencyBand
import org.rtkcollector.core.correction.StationCarrier

class StationBandDisplayTest {
    private val owner = StationBandOwner(CasterRevision("caster", 1, "credential"), "Base")
    private val l5 = setOf(SatelliteConstellation.GPS to SatelliteFrequencyBand.L5)

    @Test
    fun `band summaries distinguish live, historic and advisory evidence`() {
        val stream = StationBandStream(owner)
        val live = StationBandSnapshot().begin(stream).record(stream, 1_000L, l5)
        val observed = requireNotNull(stationBandDisplay(live, owner, true, StationCarrier.L1_L2, 1_001L))
        assertEquals("L5", observed.compactLabel)
        assertEquals("Observed", observed.provenance)
        val retired = live.end(stream)
        assertNull(retired.active)
        assertEquals("Seen 2m ago", stationBandDisplay(retired, owner, false, StationCarrier.L1_L2, 121_000L)?.provenance)
        assertEquals("Advertised", stationBandDisplay(retired, owner.copy(mountpoint = "BASE"),
            false, StationCarrier.L1_L2, 121_000L)?.provenance)
        assertNull(stationBandDisplay(retired, owner.copy(caster = owner.caster.copy(credentialRevision = "new")),
            false, null, 121_000L))
        assertNull(stationBandDisplay(retired, owner, false, StationCarrier.NO_PHASE, 999L))
    }

    @Test
    fun `late callbacks and failed candidates cannot update accepted observations`() {
        val first = StationBandStream(owner)
        val second = StationBandStream(owner)
        val rejected = StationBandStream(owner.copy(mountpoint = "other"))
        val current = StationBandSnapshot().begin(first).record(first, 1_000L, l5).begin(second)
        assertSame(current, current.end(first))
        assertSame(current, current.record(first, 2_000L, l5))
        assertSame(current, current.record(rejected, 2_000L, l5))
        assertNull(current.live)
        val bands = setOf(SatelliteConstellation.GALILEO to SatelliteFrequencyBand.L7)
        assertEquals(bands, current.record(second, 2_000L, bands).live?.bands)
        assertEquals("E5b", stationBandName(SatelliteConstellation.GALILEO, SatelliteFrequencyBand.L7))
    }

    @Test
    fun `station history evicts oldest entries at its bound`() {
        var state = StationBandSnapshot()
        repeat(StationBandSnapshot.MAX_STATIONS + 1) { index ->
            val stream = StationBandStream(owner.copy(mountpoint = "Station$index"))
            state = state.begin(stream).record(stream, 1L + index, l5).end(stream)
        }
        assertEquals(StationBandSnapshot.MAX_STATIONS, state.seen.size)
        assertNull(state.seen[owner.copy(mountpoint = "Station0")])
    }
}
