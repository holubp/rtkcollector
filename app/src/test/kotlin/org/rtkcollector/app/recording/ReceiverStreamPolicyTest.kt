package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.core.capture.RecordingHealthEvent
import org.rtkcollector.core.capture.RecordingHealthMonitor
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.session.SessionMode
import org.rtkcollector.core.workflow.ReceiverCommandPhase
import org.rtkcollector.core.workflow.ReceiverCommandSequence
import org.rtkcollector.core.workflow.ReceiverCommandSource
import org.rtkcollector.receiver.unicore.NmeaGgaParser
import org.rtkcollector.receiver.unicore.ReceiverProtocolHealth
import org.rtkcollector.receiver.unicore.Um980BinaryParser
import org.rtkcollector.receiver.unicore.toCandidate
import org.rtkcollector.receiver.ublox.UbloxFrame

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
        val base = ExpectedReceiverStream("ublox", streamPolicy("ublox", emptyList(), SessionMode.FIXED_BASE))
        val rover = ExpectedReceiverStream("ublox", streamPolicy("ublox", emptyList(), SessionMode.ROVER))
        assertFalse(base.accept(rtcm(1074, 6)), "CRC does not supply missing MSM masks")
        val selected = rtcm(1074, 22) {
            it[12] = 0x40 // First satellite bit.
            it[20] = 0x40 // First signal bit.
            it[24] = 0x40 // Active cell.
        }
        assertFalse(base.accept(selected), "An active MSM cell requires measurement data")
        val frame = rtcm(1074, 22) // Complete 169-bit header and empty masks.
        assertFalse(base.accept(frame.copyOf(4)))
        assertTrue(base.accept(frame.copyOfRange(4, frame.size)))
        assertFalse(rover.accept(frame))
        frame[frame.lastIndex] = (frame.last().toInt() xor 1).toByte()
        assertFalse(base.accept(frame))
    }

    @Test fun recognizedChecksummedObservationsRequireCompleteCountedBodies() {
        fun stream(family: String, command: String) =
            ExpectedReceiverStream(family, streamPolicy(family, listOf(command), SessionMode.ROVER))
        for ((id, header, countOffset) in listOf(Triple(16, 8, 6), Triple(21, 16, 11))) {
            val ublox = stream("ublox-m8t", "!UBX CFG-MSG 2 $id 0 0 0 1 0 0")
            assertFalse(ublox.accept(UbloxFrame.build(2, id, ByteArray(header - 1))))
            assertFalse(ublox.accept(UbloxFrame.build(2, id, ByteArray(header).also { it[countOffset] = 1 })))
            assertTrue(ublox.accept(UbloxFrame.build(2, id, ByteArray(header))))
        }
        val subframe = stream("ublox-m8t", "!UBX CFG-MSG 2 19 0 0 0 1 0 0")
        for (words in listOf(0, 1, 10)) {
            val payload = ByteArray(8 + 4 * words).also { it[1] = 1; it[4] = words.toByte(); it[6] = 2 }
            assertEquals(words == 10, subframe.accept(UbloxFrame.build(2, 19, payload)), "GPS subframe of $words words")
        }
        for ((id, command, width) in listOf(Triple(12, "OBSVMB", 40), Triple(138, "OBSVMCMPB", 24))) {
            val unicore = stream("um980-n4", "$command COM1 1")
            assertFalse(unicore.accept(unicoreFrame(id, byteArrayOf(1, 0, 0, 0))))
            assertTrue(unicore.accept(unicoreFrame(id, ByteArray(4))))
            assertTrue(unicore.accept(unicoreFrame(id, ByteArray(4 + width).also { it[0] = 1 })))
        }
        val compressed = stream("um980-n4", "OBSVMCMPA COM1 1")
        assertFalse(compressed.accept(unicoreAscii("OBSVMCMPA", "1,00")))
        assertTrue(compressed.accept(unicoreAscii("OBSVMCMPA", "1," + "00".repeat(24))))
        val uncompressed = stream("um980-n4", "OBSVMA COM1 1")
        assertFalse(uncompressed.accept(unicoreAscii("OBSVMA", "1,1")))
        assertFalse(uncompressed.accept(unicoreAscii("OBSVMA", "1," + List(11) { "x" }.joinToString(","))))
        assertTrue(uncompressed.accept(unicoreAscii("OBSVMA", "0")))
        assertTrue(uncompressed.accept(unicoreAscii("OBSVMA", "1,0,21,25260138.371,136999037.257,20,99,-963.336,3531,0,45.120,0050800b")))
        val nav = stream("um980-n4", "BESTNAVA COM1 1")
        assertFalse(nav.accept(unicoreAscii("BESTNAVA", "SOL_COMPUTED")))
        assertFalse(nav.accept(unicoreAscii("BESTNAVA", "SOL_COMPUTED,SINGLE,50,14,300")))
        val computed = "SOL_COMPUTED,SINGLE,40.07895888272,116.23651029820,65.8312,-8.4925,WGS84," +
            "1.2221,1.1053,2.1970,\"0\",0.000,0.000,50,28,28,0,1,12,12,41," +
            "SOL_COMPUTED,DOPPLER_VELOCITY,0.000,0.000,0.0046,335.592288,0.0045,0.0194,0.0123"
        assertTrue(nav.accept(unicoreAscii("BESTNAVA", computed)), "N4 manual Table 7-85")
        val noFix = "INSUFFICIENT_OBS,NONE,0,0,0,0,WGS84,0,0,0,\"0\",0,0,0,0,0,0,0,00,00,00," +
            "INSUFFICIENT_OBS,NONE,0,0,0,0,0,0,0"
        assertTrue(nav.accept(unicoreAscii("BESTNAVA", noFix)))
        val missingVelocity = computed.split(",").take(21) + List(9) { "" }
        assertFalse(nav.accept(unicoreAscii("BESTNAVA", missingVelocity.joinToString(","))))
    }

    @Test fun unicoreProofRequiresFullBestnavAndHandlesDenseObservationEpochs() {
        val nav = ExpectedReceiverStream("um980-n4", streamPolicy("um980-n4", listOf("BESTNAVB COM1 1"), SessionMode.ROVER))
        assertFalse(nav.accept(unicoreFrame(2118, ByteArray(72))))
        assertTrue(nav.accept(unicoreFrame(2118, ByteArray(120))))
        val body = ByteArray(4 + 103 * 40).also { it[0] = 103 }
        val dense = unicoreFrame(12, body)
        val observations = ExpectedReceiverStream("um980-n4", streamPolicy("um980-n4", listOf("OBSVMB COM1 1"), SessionMode.ROVER))
        assertFalse(observations.accept(dense.copyOf(2000)))
        assertTrue(observations.accept(dense.copyOfRange(2000, dense.size)))
    }

    @Test fun contradictoryLongObservationQuarantinesItsInteriorWithoutRetainingThePayload() {
        val nav = unicoreFrame(2118, ByteArray(120))
        for ((id, payload) in listOf(12 to 65524, 138 to 65524)) {
            val contradictory = unicoreFrame(id, ByteArray(payload)).copyOf(28)
            val policy = streamPolicy("um980-n4", listOf("BESTNAVB COM1 1"), SessionMode.ROVER)
            val verifier = ExpectedReceiverStream("um980-n4", policy)
            assertFalse(verifier.accept(contradictory.copyOf(26)))
            assertFalse(verifier.accept(contradictory.copyOfRange(26, 28) + nav), "ambiguous message $id")
            assertEquals(0, verifier.retainedByteCount)
            assertTrue(Um980BinaryParser.extractFrames(contradictory + nav).isEmpty())
            val skipped = 100L
            assertTrue(verifier.discardPartialAfterGap(skipped) != null)
            assertFalse(verifier.accept(nav), "a same-stream gap does not retire the envelope")
            val remaining = payload + 28 - contradictory.size - 2 * nav.size - skipped.toInt()
            assertTrue(verifier.accept(ByteArray(remaining) + nav), "only a frame beyond the boundary can prove recovery")
        }
    }

    @Test fun checksummedObservationEnvelopeCannotProveRecoveryUsingItsEmbeddedBytes() {
        val nested = unicoreFrame(2118, ByteArray(120))
        val policy = streamPolicy("um980-n4", listOf("BESTNAVB COM1 1"), SessionMode.ROVER)
        for ((id, payload) in listOf(12 to 164, 138 to 172)) {
            val outer = unicoreFrame(id, ByteArray(payload).also { nested.copyInto(it, 4) })
            for (split in 0..outer.size) {
                val verifier = ExpectedReceiverStream("um980-n4", policy)
                assertFalse(verifier.accept(outer.copyOf(split)), "message $id prefix $split")
                assertFalse(verifier.accept(outer.copyOfRange(split, outer.size)), "message $id suffix $split")
                assertTrue(verifier.accept(nested), "message $id top-level navigation after split $split")
            }
            val oneByteAtATime = ExpectedReceiverStream("um980-n4", policy)
            outer.forEachIndexed { index, byte ->
                assertFalse(oneByteAtATime.accept(byteArrayOf(byte)), "message $id byte $index")
            }
            assertTrue(oneByteAtATime.accept(nested))
            val extracted = Um980BinaryParser.extractFrames(outer + nested)
            assertEquals(1, extracted.count { it.contentEquals(nested) }, "only the following top-level navigation")
        }
    }

    @Test fun checkedLegacyBaseMessagesRequireTheirDeclaredBodies() {
        val verifier = ExpectedReceiverStream("um980-n4", streamPolicy("um980-n4", emptyList(), SessionMode.FIXED_BASE))
        assertFalse(verifier.accept(rtcm(1006, 20)))
        assertTrue(verifier.accept(rtcm(1006, 21)))
        assertFalse(verifier.accept(rtcm(1007, 5) { it[6] = 4 }))
        assertTrue(verifier.accept(rtcm(1007, 5)))
        assertFalse(verifier.accept(rtcm(1230, 4) { it[6] = 1 }))
        assertTrue(verifier.accept(rtcm(1230, 6) { it[6] = 1 }))
        assertFalse(verifier.accept(rtcm(1002, 8) { it[10] = 0x10 }))
        assertTrue(verifier.accept(rtcm(1002, 8)))
    }

    @Test fun expectedNmeaNavigationRequiresTheSentenceShapeNotOnlyItsChecksum() {
        val family = "generic-nmea-rtcm"
        val verifier = ExpectedReceiverStream(family, streamPolicy(family, emptyList(), SessionMode.ROVER))
        for (type in listOf("GGA", "GNS", "RMC", "GLL")) assertFalse(verifier.accept(nmea("GN$type,0")), type)
        assertFalse(verifier.accept(nmea("GNGGA,120000,5000.000,N,01400.000,E,1,08,1.0,12.0")))
        assertFalse(verifier.accept(nmea("GNGNS,120000,,,,,NN,00,99.9,,")))
        assertFalse(verifier.accept(nmea("GNRMC,120000,V,,,,,,,010127")))
        assertFalse(verifier.accept(nmea("GNGLL,,,,,120000,V,N,X,Y")))
        assertFalse(verifier.accept(nmea("GNGLL,,,,,120000,A,A")))
        assertFalse(verifier.accept(nmea("GNRMC,120000,A,,,,,,,010127,,,A")))
        assertFalse(verifier.accept(nmea("GNGGA,120000,,,,,1,08,1.0,12.0,M,1.0,M,,")))
        assertFalse(verifier.accept(nmea("GNGNS,120000,,,,,AA,08,1.0,12.0,1.0,,")))
        assertTrue(verifier.accept(nmea("GNGLL,5000.000,N,01400.000,E,120000,A,A")))
        assertTrue(verifier.accept(nmea("GNGGA,120000,,,,,0,00,99.9,,,,,,")))
        assertTrue(verifier.accept(nmea("GNGNS,120000,,,,,NN,00,99.9,,,,,")))
        assertTrue(verifier.accept(nmea("GNRMC,120000,V,,,,,,,010127,,,N")))
        assertTrue(verifier.accept(nmea("GNGLL,,,,,120000,V,N")))
    }

    private fun rtcm(type: Int, payloadBytes: Int, setup: (ByteArray) -> Unit = {}): ByteArray =
        ByteArray(payloadBytes + 6).apply {
            this[0] = 0xd3.toByte()
            this[1] = (payloadBytes ushr 8).toByte()
            this[2] = payloadBytes.toByte()
            this[3] = (type ushr 4).toByte()
            this[4] = (type shl 4).toByte()
            setup(this)
            val crc = Rtcm3Extractor.crc24q(this, size - 3)
            repeat(3) { this[size - 3 + it] = (crc ushr (16 - 8 * it)).toByte() }
        }

    private fun nmea(body: String): ByteArray {
        val checksum = body.fold(0) { crc, char -> crc xor char.code }
        return ("$" + body + "*" + checksum.toString(16).padStart(2, '0') + "\r\n").encodeToByteArray()
    }

    private fun unicoreFrame(type: Int, payload: ByteArray): ByteArray =
        ByteArray(24 + payload.size + 4).apply {
            this[0] = 0xaa.toByte()
            this[1] = 0x44
            this[2] = 0xb5.toByte()
            this[4] = type.toByte()
            this[5] = (type ushr 8).toByte()
            this[6] = payload.size.toByte()
            this[7] = (payload.size ushr 8).toByte()
            payload.copyInto(this, 24)
            val crc = unicoreCrc(copyOfRange(0, size - 4))
            repeat(4) { this[size - 4 + it] = (crc shr (8 * it)).toByte() }
        }

    private fun unicoreAscii(name: String, body: String): ByteArray {
        val text = "$name,97,GPS,FINE,2244,271100000,0,0,18,14;$body"
        return ("#" + text + "*" + unicoreCrc(text.encodeToByteArray()).toString(16).padStart(8, '0') + "\r\n")
            .encodeToByteArray()
    }

    private fun unicoreCrc(bytes: ByteArray): UInt = bytes.fold(0u) { crc, byte ->
        var state = crc xor byte.toUByte().toUInt()
        repeat(8) { state = (state shr 1) xor if (state and 1u != 0u) 0xedb88320u else 0u }
        state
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
