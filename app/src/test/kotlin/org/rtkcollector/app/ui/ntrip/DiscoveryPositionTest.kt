package org.rtkcollector.app.ui.ntrip

import org.junit.Assert.*
import org.junit.Test

class DiscoveryPositionTest {
    @Test
    fun roverFirstAndLocalOnly() {
        var calls = 0
        var closes = 0
        var update: ((PhoneDiscoveryPosition?) -> Unit)? = null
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
        oldCallback(PhoneDiscoveryPosition(loc, 7_000L, mocked = true))
        assertNull(controller.current(null, "active", 8_000L, true, true, true))
        oldCallback(PhoneDiscoveryPosition(loc, 7_200L, mocked = false))
        assertNull(controller.current(null, "active", 7_199L, true, true, true))
        val approximate = requireNotNull(controller.current(null, "active", 7_300L, true, true, true))
        assertTrue(approximate.approximate)
        assertEquals(100L, approximate.ageMs)
        oldCallback(null)
        assertNull(controller.current(null, "active", 7_300L, true, true, true))
        oldCallback(PhoneDiscoveryPosition(loc, 7_200L, mocked = false))
        assertNull(controller.current(null, "active", 37_201L, true, true, true))

        assertFalse(requireNotNull(controller.current(rover.copy(receivedMs = 37_200L), "active",
            37_201L, true, true, true)).fromPhone)
        assertEquals(1, closes)
        controller.current(null, "active", 40_000L, true, true, true)
        oldCallback(PhoneDiscoveryPosition(loc, 40_000L, mocked = false))
        assertNull(controller.current(null, "active", 40_000L, true, true, true))
        assertNull(controller.current(null, "active", 40_010L, false, true, true))
        assertEquals(2, closes)
    }
}
