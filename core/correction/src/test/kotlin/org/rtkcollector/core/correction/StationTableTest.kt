package org.rtkcollector.core.correction

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StationTableTest {
    @Test
    fun `preserves exact names and keeps the first complete well-formed row`() {
        val text = listOf(
            "STR;base;truncated",
            row("base", locality = "Prague", latitude = "-14.5", longitude = "345.2"),
            row("base", locality = "Duplicate", latitude = "1", longitude = "1"),
            row("BASE", locality = "Brno", latitude = "49", longitude = "16.6"),
            row("Bad Name"),
        ).joinToString("\r\n")
        val stations = NtripSourcetableParser.stations(text)
        assertEquals(listOf("base", "BASE"), stations.map { it.mountpoint })
        val station = stations.first()
        assertEquals("Prague", station.locality)
        assertEquals("CZE", station.country)
        assertEquals(-14.5, station.latitudeDeg)
        assertEquals(-14.8, station.longitudeDeg!!, 1e-8)
        assertEquals(listOf("GPS", "GAL", "GLO"), station.systems)
        assertTrue(station.canRank)
    }

    @Test
    fun `advertised availability distinguishes virtual streams and unknown flags from physical bases`() {
        val rows = listOf(
            row("physical"),
            row("VRS_RTCM"),
            row("NEAR_BASE"),
            row("network", networkSolution = "1"),
            row("gga", gga = "1"),
            row("unknown", gga = ""),
            row("legacy", format = "RTCM 2.3"),
            row("missing", latitude = "", longitude = "14"),
            row("badRange", latitude = "91", longitude = "25"),
        )
        val byName = NtripSourcetableParser.stations(rows.joinToString("\n")).associateBy { it.mountpoint }
        assertEquals(rows.size, byName.size)
        assertEquals(listOf("physical"), byName.values.filter { it.canRank }.map { it.mountpoint })
        assertEquals(StationService.VIRTUAL, byName.getValue("VRS_RTCM").service)
        assertEquals(StationService.NEAR, byName.getValue("NEAR_BASE").service)
        assertEquals(StationService.VIRTUAL, byName.getValue("network").service)
        assertEquals(StationGga.REQUIRED, byName.getValue("gga").gga)
        assertEquals(StationGga.UNKNOWN, byName.getValue("unknown").gga)
        assertFalse(byName.getValue("legacy").isRtcm3)
        assertNull(byName.getValue("missing").longitudeDeg)
        assertNull(byName.getValue("badRange").latitudeDeg)
    }

    @Test
    fun `legacy carrier metadata is partial and conflicting duplicates do not advertise bands`() {
        val text = listOf(
            row("single", carrier = "1"),
            row("dual", carrier = "2"),
            row("none", carrier = "0"),
            row("blank", carrier = ""),
            row("malformed", carrier = "3"),
            row("conflict", locality = "First", carrier = "1"),
            row("conflict", locality = "Second", carrier = "2"),
            row("conflict", carrier = "1"),
            row("same", carrier = "2"),
            row("same", carrier = "2"),
        ).joinToString("\n")
        val stations = NtripSourcetableParser.stations(text).associateBy { it.mountpoint }
        assertEquals(StationCarrier.L1, stations.getValue("single").advertisedCarrier)
        assertEquals(StationCarrier.L1_L2, stations.getValue("dual").advertisedCarrier)
        assertEquals(StationCarrier.NO_PHASE, stations.getValue("none").advertisedCarrier)
        assertNull(stations.getValue("blank").advertisedCarrier)
        assertNull(stations.getValue("malformed").advertisedCarrier)
        assertNull(stations.getValue("conflict").advertisedCarrier)
        assertEquals("First", stations.getValue("conflict").locality)
        assertEquals(StationCarrier.L1_L2, stations.getValue("same").advertisedCarrier)
        assertTrue(stations.values.all { it.canRank })
    }

    private fun row(name: String, locality: String = "Station", latitude: String = "50",
        longitude: String = "15", gga: String = "0", networkSolution: String = "0", format: String = "RTCM 3.2",
        carrier: String = "2") =
        "STR;$name;$locality;$format;1077(1);$carrier;gps+GAL+GLO;NET;CZE;$latitude;$longitude;$gga;$networkSolution;X;N;N;0;"
}
