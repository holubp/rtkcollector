package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.core.capture.RecordingHealthEvent
import org.rtkcollector.core.capture.RecordingHealthMonitor
import org.rtkcollector.core.session.SessionMode
import org.rtkcollector.core.workflow.ReceiverCommandPhase
import org.rtkcollector.core.workflow.ReceiverCommandSequence
import org.rtkcollector.core.workflow.ReceiverCommandSource
import org.rtkcollector.receiver.unicore.NmeaGgaParser
import org.rtkcollector.receiver.unicore.ReceiverProtocolHealth
import org.rtkcollector.receiver.unicore.toCandidate

class ReceiverStreamPolicyTest {
    @Test fun sparseIsNotCorrupt() {
        val sparse = streamPolicy("um980-n4", listOf("BESTNAVB COM1 30"), SessionMode.ROVER)
        val mixed = streamPolicy(
            "um980-n4", listOf("BESTNAVB COM1 30", "GNGGA COM1 0.05"), SessionMode.ROVER,
        )

        assertEquals(60_000L, sparse.silenceMs)
        assertEquals(10_000L, mixed.silenceMs)
        assertSilenceBoundary(sparse, 60_000L)
        assertSilenceBoundary(mixed, 10_000L)
        assertSilenceBoundary(streamPolicy("um980", listOf("BESTNAVB COM1 30", "GNGGA COM1 ONCHANGED"),
            SessionMode.ROVER), 10_000L)
    }

    @Test fun sparseScheduleDoesNotExtendTheInvalidTrafficDeadline() {
        val sparse = streamPolicy("um980-n4", listOf("BESTNAVB COM1 30"), SessionMode.ROVER)
        val invalid = RecordingHealthMonitor(receiverStallMillis = sparse.silenceMs)
        invalid.reset(0)
        for (now in 0L..14_000L step 1_000L) {
            assertTrue(invalid.recordReceiverRead(1, now).isEmpty())
            assertTrue(invalid.observeConfirmedReceiverProtocolBytes(1, now, true, "um980-n4").isEmpty())
        }
        invalid.receiverReopened(14_999L)
        assertTrue(invalid.recordReceiverRead(1, 15_000L).isEmpty())
        assertEquals(
            listOf(RecordingHealthEvent.ReceiverProtocolStalled("um980-n4", 15_000L, 16L)),
            invalid.observeConfirmedReceiverProtocolBytes(1, 15_000L, true, "um980-n4"),
        )
    }

    @Test fun isolatedBytesDoNotTurnSparseSilenceIntoCorruption() {
        val monitor = RecordingHealthMonitor(receiverStallMillis = 60_000L)
        monitor.reset(0)
        assertTrue(monitor.observeConfirmedReceiverProtocolBytes(3, 5_000L, true, "um980").isEmpty())
        assertTrue(monitor.recordReceiverRead(0, 20_000L).isEmpty())
        assertTrue(monitor.observeConfirmedReceiverProtocolBytes(2, 26_000L, true, "um980").isEmpty())
        assertTrue(monitor.observeConfirmedReceiverProtocolBytes(1, 27_000L, false, "um980").isEmpty())
        assertTrue(monitor.recordValidReceiverProtocolFrame(30_000L, "um980").isEmpty())
    }

    @Test fun importedAndRenamedProfilesUseCommandsWithoutChangingThem() {
        val commands = mutableListOf("  bestnava COM1 30  ", "GNGGA COM1 8", "VERSIONA")
        val original = commands.toList()
        val imported = ReceiverCommandSequence(
            id = "imported", name = "Field profile", phase = ReceiverCommandPhase.ROVER,
            commands = commands, source = ReceiverCommandSource.USER_SCRIPT_REFERENCE,
        )
        val renamed = imported.copy(id = "renamed", name = "Opaque raw-only")
        for (profile in listOf(imported, renamed)) {
            val policy = streamPolicy("Unicore-N4", profile.commands, SessionMode.ROVER)
            assertEquals(16_000L, policy.silenceMs)
            assertTrue(policy.accepts(StreamKind.UM980_ASCII_NAVIGATION))
            assertTrue(policy.accepts(StreamKind.NMEA_NAVIGATION))
            assertFalse(policy.opaque)
            assertEquals(original, commands)
        }
    }

    @Test fun knownFramingSurvivesEmptyUnknownCadenceAndOnChangeOnlyScripts() {
        val cases = listOf(
            Triple("um980-n4", emptyList<String>(), StreamKind.UM980_BINARY_NAVIGATION),
            Triple("ublox-m8p", emptyList<String>(), StreamKind.UBX_NAVIGATION),
            Triple("generic-nmea-rtcm", emptyList<String>(), StreamKind.NMEA_NAVIGATION),
            Triple("um980-n4", listOf("BESTNAVA COM1 ONCHANGED"), StreamKind.UM980_ASCII_NAVIGATION),
            Triple("um980-n4", listOf("CONFIG PPP CONVERGE 15 30"), StreamKind.UM980_BINARY_NAVIGATION),
        )
        for ((family, commands, expected) in cases) {
            val policy = streamPolicy(family, commands, SessionMode.ROVER)
            assertEquals(10_000L, policy.silenceMs, "$family $commands")
            assertFalse(policy.opaque, "$family $commands")
            assertTrue(policy.accepts(expected), "$family $commands")
            assertFalse(policy.accepts(StreamKind.UNVERIFIED), "$family $commands")
        }
    }

    @Test fun onlyAnExpectedReceiverFrameCanProveAConfiguredBinaryStream() {
        val policy = streamPolicy(
            "um980-n4",
            listOf("BESTNAVB COM1 30", "BESTSATB COM1 1", "VERSIONB"),
            SessionMode.ROVER,
        )
        assertTrue(policy.expectsPosition)
        assertTrue(policy.accepts(StreamKind.UM980_BINARY_NAVIGATION))
        for (other in listOf(
            StreamKind.MAINTENANCE_RESPONSE, StreamKind.CASTER_GGA, StreamKind.UNSOLICITED_CORRECTIONS,
            StreamKind.SECONDARY_TELEMETRY, StreamKind.UBX_NAVIGATION, StreamKind.UNVERIFIED,
        )) {
            assertFalse(policy.accepts(other), other.name)
        }
        assertEquals(60_000L, policy.silenceMs, "Unrelated secondary output must not shorten the budget")
    }

    @Test fun ubxNavigationIsNotUbxMaintenanceTraffic() {
        val policy = streamPolicy(
            "ublox-m8p", listOf("!UBX CFG-MSG 1 7 0 0 0 1 0 0"), SessionMode.ROVER,
        )
        assertTrue(policy.expectsPosition)
        assertTrue(policy.accepts(StreamKind.UBX_NAVIGATION))
        assertFalse(policy.accepts(StreamKind.MAINTENANCE_RESPONSE))
        assertFalse(policy.accepts(StreamKind.UM980_BINARY_NAVIGATION))
    }

    @Test fun rawOnlyRoversRequireObservationsNotNavigationOrASolvedPosition() {
        val cases = listOf(
            Triple("um980-n4", "OBSVMB COM1 1", StreamKind.UM980_OBSERVATIONS),
            Triple("um980-n4", "OBSVMCMPB COM1 1", StreamKind.UM980_OBSERVATIONS),
            Triple("ublox-m8t", "!UBX CFG-MSG 2 21 0 0 0 1 0 0", StreamKind.UBX_OBSERVATIONS),
        )
        for ((family, command, expected) in cases) {
            val policy = streamPolicy(family, listOf(command), SessionMode.ROVER)
            assertTrue(policy.accepts(expected), command)
            assertFalse(policy.opaque, command)
            assertFalse(policy.expectsPosition, command)
            assertFalse(policy.accepts(StreamKind.UM980_BINARY_NAVIGATION), command)
            assertFalse(policy.accepts(StreamKind.UBX_NAVIGATION), command)
        }
    }

    @Test fun baseRtcmProvesStreamWithoutPositionButNotForRoverCorrections() {
        val base = streamPolicy(
            "um980-n4", listOf("MODE BASE TIME 120 2.5", "RTCM1074 COM1 30"), SessionMode.FIXED_BASE,
        )
        val rover = streamPolicy("um980-n4", listOf("BESTNAVB COM1 1"), SessionMode.ROVER)
        assertTrue(base.accepts(StreamKind.BASE_RTCM))
        assertEquals(60_000L, base.silenceMs)
        assertFalse(base.expectsPosition)
        assertFalse(base.opaque)
        assertFalse(base.accepts(StreamKind.UNSOLICITED_CORRECTIONS))
        assertFalse(rover.accepts(StreamKind.BASE_RTCM))
    }

    @Test fun checkedRtcmOnUbloxProvesBaseStreamButNotRoverStream() {
        val frame = byteArrayOf(0xd3.toByte(), 0, 6, 0x43, 0x20, 1, 2, 3, 4, 0, 0, 0)
        val crc = org.rtkcollector.core.correction.Rtcm3Extractor.crc24q(frame, frame.size - 3)
        repeat(3) { frame[frame.size - 3 + it] = (crc shr (16 - 8 * it)).toByte() }
        val base = ExpectedReceiverStream("ublox", streamPolicy("ublox", emptyList(), SessionMode.FIXED_BASE))
        val rover = ExpectedReceiverStream("ublox", streamPolicy("ublox", emptyList(), SessionMode.ROVER))
        assertFalse(base.accept(frame.copyOf(4)))
        assertTrue(base.accept(frame.copyOfRange(4, frame.size)))
        assertFalse(rover.accept(frame))
        frame[frame.lastIndex] = (frame.last().toInt() xor 1).toByte()
        assertFalse(base.accept(frame))
    }

    @Test fun checkedNoFixNavigationRecoversTheStreamWithoutAPositionCandidate() {
        val family = "generic-nmea-rtcm"
        val policy = streamPolicy(family, emptyList(), SessionMode.ROVER)
        val gga = "\$GNGGA,120000,5000.000,N,01400.000,E,0,00,99.9,,,,,,*57\r\n"
        assertTrue(ReceiverProtocolHealth.isValidNmea(gga.toByteArray(Charsets.US_ASCII)))
        val fix = NmeaGgaParser().acceptText(gga).single()
        assertEquals(0, fix.fixQuality)
        assertNull(fix.toCandidate(family, 15_001L))
        assertTrue(policy.expectsPosition)
        assertFalse(policy.accepts(StreamKind.CASTER_GGA))

        val monitor = RecordingHealthMonitor()
        monitor.reset(0)
        monitor.recordReceiverProtocolBytes(1, 0)
        val stalled = monitor.checkReceiverProtocol(15_000L, !policy.opaque, family).single()
        assertTrue(monitor.isCurrent(stalled))
        val recovery = if (policy.accepts(StreamKind.NMEA_NAVIGATION)) {
            monitor.recordValidReceiverProtocolFrame(15_001L, family)
        } else {
            emptyList()
        }
        assertEquals(listOf(RecordingHealthEvent.ReceiverProtocolRecovered(family)), recovery)
        assertFalse(monitor.isCurrent(stalled))
        assertFalse(policy.accepts(StreamKind.UM980_BINARY_NAVIGATION))
    }

    @Test fun opaqueCaptureAloneCanUseTheByteOnlyFallback() {
        val opaque = streamPolicy("opaque-byte-capture", emptyList(), SessionMode.ROVER)
        assertTrue(opaque.opaque)
        assertFalse(opaque.expectsPosition)
        assertFalse(opaque.accepts(StreamKind.UNVERIFIED))
        assertEquals(10_000L, opaque.silenceMs)
        assertFalse(streamPolicy("generic-nmea-rtcm", emptyList(), SessionMode.ROVER).opaque)
    }

    private fun assertSilenceBoundary(policy: ReceiverStreamPolicy, deadline: Long) {
        val monitor = RecordingHealthMonitor(receiverStallMillis = policy.silenceMs)
        monitor.reset(0)
        assertTrue(monitor.recordReceiverRead(0, deadline - 1).isEmpty())
        assertEquals(listOf(RecordingHealthEvent.ReceiverRxStalled(deadline)), monitor.recordReceiverRead(0, deadline))
        assertTrue(monitor.checkReceiverProtocol(deadline, !policy.opaque, "um980-n4").isEmpty())
    }
}
