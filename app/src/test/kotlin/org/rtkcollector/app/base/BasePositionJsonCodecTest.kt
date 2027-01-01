package org.rtkcollector.app.base

import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.rtkcollector.app.share.prepareBasePositionShare

class BasePositionJsonCodecTest {
    @Test
    fun shareUsesUniquePrivateSnapshotsAndExpiresOnlyOldShares(@TempDir cache: File) {
        val coordinate = BasePositionJsonCodec.decode("""{"latDeg":49.9,"lonDeg":15.1,"mslAltitudeM":280.5}""",
            fallbackId = "imported-private-id", fallbackName = "Private station")
        val first = prepareBasePositionShare(cache, coordinate)
        val updated = coordinate.copy(latDeg = 50.1)
        val second = prepareBasePositionShare(cache, updated)
        assertEquals(cache.resolve("base-position-share"), first.parentFile)
        assertTrue(first.name.endsWith(".base-position.json"))
        assertFalse(first.name.contains(coordinate.id))
        assertNotEquals(first, second)
        assertEquals(coordinate, BasePositionJsonCodec.decode(first.readText(), "", ""))
        assertEquals(updated, BasePositionJsonCodec.decode(second.readText(), "", ""))

        assertTrue(first.setLastModified(1_000L))
        val unrelated = requireNotNull(first.parentFile).resolve("other.txt").apply { writeText("keep") }
        assertTrue(unrelated.setLastModified(1_000L))
        prepareBasePositionShare(cache, updated)
        assertFalse(first.exists())
        assertTrue(second.exists())
        assertTrue(unrelated.exists())
    }

    @Test
    fun blockedShareDirectoryDoesNotOverwriteExistingData(@TempDir cache: File) {
        val sentinel = cache.resolve("base-position-share").apply { writeText("existing data") }
        val coordinate = BasePositionJsonCodec.decode("""{"latDeg":49.9,"lonDeg":15.1,"mslAltitudeM":280.5}""", "base", "Base")
        assertThrows(IOException::class.java) { prepareBasePositionShare(cache, coordinate) }
        assertEquals("existing data", sentinel.readText())
    }

    @Test
    fun roundTripsFullAcceptedCoordinate() {
        val coordinate = AcceptedBaseCoordinate(
            id = "base-1",
            name = "Tripod base",
            latDeg = 49.463759313,
            lonDeg = 15.451254479,
            ellipsoidalHeightM = 752.9215,
            mslAltitudeM = 707.8,
            geoidSeparationM = 45.1215,
            frame = "ETRS89",
            epoch = "2026.46",
            method = "STATIC_RTK",
            durationSeconds = 1200,
            horizontalUncertaintyM = 0.01,
            verticalUncertaintyM = 0.02,
            antennaHeightM = 1.234,
            antennaReferencePoint = "ARP",
            sourceSessionId = "session-uuid",
            sourceDescription = "Imported precise base",
        )

        val decoded = BasePositionJsonCodec.decode(
            BasePositionJsonCodec.encode(coordinate),
            fallbackId = "ignored",
            fallbackName = "Ignored",
        )

        assertEquals(coordinate, decoded)
    }

    @Test
    fun importsLegacyDashboardBasePositionJson() {
        val legacyJson = JSONObject()
            .put("latDeg", 49.9)
            .put("lonDeg", 15.1)
            .put("heightM", 280.5)
            .put("frame", "UNKNOWN")
            .put("method", "MANUAL_KNOWN_POINT")
            .put("source", "TEMPORARY_BASE_AVERAGE")
            .put("sampleCount", 42)
            .toString()

        val decoded = BasePositionJsonCodec.decode(
            legacyJson,
            fallbackId = "legacy-1",
            fallbackName = "Legacy import",
        )

        assertEquals("legacy-1", decoded.id)
        assertEquals("Legacy import", decoded.name)
        assertEquals(49.9, decoded.latDeg)
        assertEquals(15.1, decoded.lonDeg)
        assertEquals(280.5, decoded.ellipsoidalHeightM)
        assertNull(decoded.mslAltitudeM)
        assertEquals("UNKNOWN", decoded.frame)
        assertEquals("MANUAL_KNOWN_POINT", decoded.method)
        assertEquals("TEMPORARY_BASE_AVERAGE", decoded.sourceDescription)
        assertEquals(42, decoded.durationSeconds)
        assertNull(decoded.epoch)
    }

    @Test
    fun importsAltitudeAliasAsMslAltitude() {
        val json = JSONObject()
            .put("latDeg", 49.463759313)
            .put("lonDeg", 15.451254479)
            .put("altitudeM", 707.8)
            .put("frame", "UNKNOWN")
            .put("method", "MANUAL_KNOWN_POINT")
            .toString()

        val decoded = BasePositionJsonCodec.decode(
            json,
            fallbackId = "fallback-id",
            fallbackName = "Fallback",
        )

        assertNull(decoded.ellipsoidalHeightM)
        assertEquals(707.8, decoded.mslAltitudeM)
        assertNull(decoded.geoidSeparationM)
    }

    @Test
    fun decodesHeightAndGeoidSeparationIntoMslAltitude() {
        val json = JSONObject()
            .put("latDeg", 49.463759313)
            .put("lonDeg", 15.451254479)
            .put("heightM", 752.9215)
            .put("geoidSeparationM", 45.1215)
            .put("frame", "UNKNOWN")
            .put("method", "MANUAL_KNOWN_POINT")
            .toString()

        val decoded = BasePositionJsonCodec.decode(
            json,
            fallbackId = "fallback-id",
            fallbackName = "Fallback",
        )

        assertEquals(752.9215, decoded.ellipsoidalHeightM)
        assertEquals(707.8, decoded.mslAltitudeM!!, 1e-9)
        assertEquals(45.1215, decoded.geoidSeparationM)
    }
}
