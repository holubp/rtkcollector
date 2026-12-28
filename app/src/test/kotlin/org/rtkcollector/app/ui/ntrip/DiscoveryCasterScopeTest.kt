package org.rtkcollector.app.ui.ntrip

import kotlin.test.Test
import kotlin.test.assertEquals
import org.rtkcollector.app.profile.NtripCasterProfile

class DiscoveryCasterScopeTest {
    @Test
    fun exclusionAffectsOnlyAllCastersAndNeverHidesCurrentOrRestrictedCaster() {
        val first = NtripCasterProfile("first", "First", includeInAllCasters = false)
        val mirror = NtripCasterProfile("mirror", "Mirror", includeInAllCasters = false)
        val regional = NtripCasterProfile("regional", "Regional")
        val casters = listOf(first, mirror, regional)

        assertEquals(listOf(first, regional), casters.forStationDiscovery(SwitchingScope.ALL, first.id, null))
        assertEquals(listOf(mirror), casters.forStationDiscovery(SwitchingScope.CURRENT, mirror.id, null))
        assertEquals(listOf(first), casters.forStationDiscovery(SwitchingScope.ALL, regional.id, first.id))
        assertEquals(listOf(regional), casters.forStationDiscovery(SwitchingScope.ALL, null, null))
    }
}
