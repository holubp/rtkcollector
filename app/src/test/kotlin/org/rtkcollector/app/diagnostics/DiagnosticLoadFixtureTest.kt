package org.rtkcollector.app.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.receiver.unicore.Um980BinaryParser

class DiagnosticLoadFixtureTest {
    @Test fun scheduleHasIndependentStableFingerprintsAndFramedInput() {
        val input = DiagnosticLoadFixture.schedule()
        val nav = input.filter { it.kind == LoadInputKind.RX }
        assertEquals(400, nav.count { Um980BinaryParser.messageId(it.bytes) == 2118 })
        assertEquals(40, nav.count { Um980BinaryParser.messageId(it.bytes) == 12 })
        assertTrue(nav.all { Um980BinaryParser.isValidFrame(it.bytes) })
        val rtcms = input.filter { it.kind == LoadInputKind.CORRECTION }
            .flatMap { Rtcm3Extractor().accept(it.bytes) }
        assertEquals(listOf(1005, 1074), rtcms.mapNotNull { it.messageType }.distinct())
        assertEquals(20, rtcms.count { it.crcValid == true })
        val incidents = input.filter { it.kind == LoadInputKind.INCIDENT }.groupBy(LoadInput::incident)
        assertEquals(DiagnosticLoadFixture.DISTINCT, incidents.size)
        assertEquals(DiagnosticLoadFixture.REPEATS, incidents.values.sumOf { it.size - 1 })
        val expected = DiagnosticLoadFixture.expectedStreams(input)
        assertTrue(expected.getValue("tx").length > expected.getValue("correction").length)
        assertEquals(expected, DiagnosticLoadFixture.expectedStreams(DiagnosticLoadFixture.schedule()))
        assertEquals(DiagnosticLoadFixture.scheduleSha256(input),
            DiagnosticLoadFixture.scheduleSha256(DiagnosticLoadFixture.schedule()))
        assertNotEquals(expected, DiagnosticLoadFixture.expectedStreams(input.drop(1)))
        assertTrue(input.maxOf(LoadInput::relativeNs) < DiagnosticLoadFixture.DURATION_NS)
    }
}
