package org.rtkcollector.app.ui.ntrip

import org.junit.Assert.*
import org.junit.Test
import org.rtkcollector.app.mocklocation.MockGpsPhase

class DiscoveryPositionTest {
    @Test
    fun coarsePhoneFallbackDoesNotExposePreciseLocation() {
        assertEquals(StationCoordinates(49.46, 15.46), phoneDiscoveryCoordinates(49.46375, 15.45125, false))
        assertEquals(StationCoordinates(49.46375, 15.45125), phoneDiscoveryCoordinates(49.46375, 15.45125, true))
        assertNull(phoneDiscoveryCoordinates(Double.NaN, 15.0, false))
    }

    @Test
    fun coarseFirstSkipsAllPhoneSourcesWhenOnlyFineAcquisitionCanBeGuaranteed() {
        assertTrue(phoneDiscoveryProviders(false, true).isEmpty())
        assertEquals(listOf("fused", "network"), phoneDiscoveryProviders(false, false))
        assertEquals(listOf("fused", "network"), phoneDiscoveryProviders(true, false))
        assertEquals(listOf("gps", "fused", "network"), phoneDiscoveryProviders(true, true))
    }

    @Test
    fun liveMockAndRetiredProviderCleanupBlockPhoneFallback() {
        assertFalse(blocksPhoneFallback(false, false, MockGpsPhase.OFF))
        assertTrue(blocksPhoneFallback(true, false, MockGpsPhase.OFF))
        assertTrue(blocksPhoneFallback(false, true, MockGpsPhase.OFF))
        assertTrue(blocksPhoneFallback(false, false, MockGpsPhase.CLEANUP_PENDING))
        assertTrue(blocksPhoneFallback(false, false, MockGpsPhase.RESET_REQUIRED))
    }

    @Test
    fun elapsedTimeExpiresRoverWithoutAnotherPublication() {
        val rover = RoverDiscoveryPosition("active", StationCoordinates(49.0, 15.0), 1_000L)
        assertSame(rover, rover.freshFor("active", 6_000L))
        assertNull(rover.freshFor("active", 6_001L))
        assertNull(rover.freshFor("active", 999L))
        assertNull(rover.freshFor("other", 1_000L))
    }

    @Test
    fun sourceStripDefaultsToCurrentAndOnlyLabelsRealHandoverPrevious() {
        val state = SwitchingState(recording = true, current = null, connected = false)
        assertEquals(SwitchingScope.CURRENT, state.scope)
        assertEquals("Current source", state.sourceHeading)
        assertEquals("Connected", state.copy(connected = true).sourceHeading)
        assertEquals("Previous source", state.copy(handoverPhase =
            org.rtkcollector.app.recording.CorrectionHandoverPhase.RESTORING).sourceHeading)
    }

    @Test
    fun mockBlocksPhoneOnlyAndClearsCachedPhoneFix() {
        var starts = 0
        var stops = 0
        lateinit var update: (String, PhoneDiscoveryPosition?) -> Unit
        val position = DiscoveryPosition {
            starts++
            update = it
            AutoCloseable { stops++ }
        }
        val coords = StationCoordinates(49.0, 15.0)
        fun sample(mock: Boolean, rover: RoverDiscoveryPosition? = null) =
            position.current(rover, "session", 500L, true, true, true, mockOutputActive = mock)
        assertNull(sample(true))
        assertEquals(0, starts)
        assertNull(sample(false))
        update("fused", PhoneDiscoveryPosition(coords, 499L, mocked = false))
        assertTrue(requireNotNull(sample(false)).fromPhone)
        assertNull(sample(true))
        update("fused", PhoneDiscoveryPosition(coords, 500L, mocked = false))
        assertNull(sample(true))
        assertEquals(1, stops)
        assertFalse(requireNotNull(sample(true, RoverDiscoveryPosition("session", coords, 500L))).fromPhone)
        assertNull(sample(false))
        assertEquals(2, starts)
    }

    @Test
    fun roverFirstAndLocalOnly() {
        var calls = 0
        var closes = 0
        var update: ((String, PhoneDiscoveryPosition?) -> Unit)? = null
        val controller = DiscoveryPosition(PhonePositionSource { callback ->
            calls++
            update = callback
            AutoCloseable { closes++ }
        })
        val loc = StationCoordinates(49.0, 15.0)
        val rover = RoverDiscoveryPosition("active", loc, 1_000L)
        assertNull(controller.current(null, "active", 1_000L, true, false, true))
        assertNull(controller.current(rover.copy(sessionId = "previous"), "active", 1_000L, true, true, false))
        assertFalse(requireNotNull(controller.current(rover, "active", 1_040L, true, true, true)).fromPhone)
        assertEquals(0, calls)

        assertNull(controller.current(rover, "active", 7_000L, true, true, true))
        val oldCallback = requireNotNull(update)
        oldCallback("fused", PhoneDiscoveryPosition(loc, 7_000L, mocked = true))
        assertNull(controller.current(null, "active", 8_000L, true, true, true))
        oldCallback("fused", PhoneDiscoveryPosition(loc, 7_200L, mocked = false))
        oldCallback("network", null)
        oldCallback("gps", PhoneDiscoveryPosition(loc, 7_300L, mocked = true))
        assertNull(controller.current(null, "active", 7_199L, true, true, true))
        val approximate = requireNotNull(controller.current(null, "active", 7_300L, true, true, true))
        assertTrue(approximate.approximate)
        assertEquals(100L, approximate.ageMs)
        oldCallback("fused", null)
        assertNull(controller.current(null, "active", 7_300L, true, true, true))
        oldCallback("fused", PhoneDiscoveryPosition(loc, 7_200L, mocked = false))
        assertNull(controller.current(null, "active", 37_201L, true, true, true))

        assertFalse(requireNotNull(controller.current(rover.copy(receivedMs = 37_200L), "active",
            37_201L, true, true, true)).fromPhone)
        assertEquals(1, closes)
        controller.current(null, "active", 40_000L, true, true, true)
        oldCallback("fused", PhoneDiscoveryPosition(loc, 40_000L, mocked = false))
        assertNull(controller.current(null, "active", 40_000L, true, true, true))
        assertNull(controller.current(null, "active", 40_010L, false, true, true))
        assertEquals(2, closes)
    }
}
