package org.rtkcollector.app.recording

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.rtkcollector.app.testing.TestFiles
import org.rtkcollector.core.rtklib.RtklibFileFormat
import org.rtkcollector.core.rtklib.RtklibPostprocessBackend
import org.rtkcollector.core.rtklib.RtklibPostprocessMode
import org.rtkcollector.core.rtklib.RtklibPostprocessRequest
import org.rtkcollector.core.rtklib.RtklibPostprocessResult

internal fun replayFixtureSentence(body: String): String {
    val checksum = body.fold(0) { crc, ch -> crc xor ch.code }
    return "\$$body*${"%02X".format(checksum)}\n"
}

internal fun replayFixtureNmea(clock: String, date: String, altitude: Int = 300, satellites: String = "11"): String =
    replayFixtureSentence("GNRMC,$clock,A,4900.0000000,N,01500.0000000,E,0.0,0.0,$date,0.0,E,R,V") +
        replayFixtureSentence("GNGGA,$clock,4900.0000000,N,01500.0000000,E,4,$satellites,1.0,$altitude,M,0.0,M,0.0,0007")

private const val fixturePosHeader = "%  UTC latitude longitude height Q ns\n"
private const val fixturePos = fixturePosHeader + "2026/12/28 00:00:00.000 49.0 15.0 300 1 11 0 0 0 0 0 0 0 5\n"
private val fixtureNmea = replayFixtureNmea("000000.00", "281226") +
    replayFixtureSentence((listOf("GPGSA", "A", "3", "08") + List(11) { "" } + listOf("1.2", "0.9", "2.0", "1")).joinToString(",")) +
    replayFixtureSentence("GPGSV,2,1,05,08,38,331,41,09,25,040,36,10,19,180,39,11,45,270,42,0") +
    replayFixtureSentence("GPGSV,2,2,05,12,38,014,41,,,,,,,,,,,,,0")

class RtklibSessionPostprocessorTest {
    @Test
    fun `publish only owned formats for both rover families and both replay modes`() {
        for (isUm980 in listOf(false, true)) {
            for ((mode, suffix) in listOf(
                RtklibPostprocessMode.FORWARD to "forward",
                RtklibPostprocessMode.FORWARD_BACKWARD to "combined",
            )) for (format in RtklibFileFormat.entries) {
                val session = ubloxRtklibSession()
                try {
                    if (isUm980) {
                        TestFiles.writeString(session.resolve("session.json"),
                            """{"receiverDriverId":"um980-n4","rtklibRoutePlan":"rover=input_unicore(UNICORE_OBSVMB)"}""")
                    }
                    val nmea = TestFiles.writeString(session.resolve("rtklib-postprocessed-$suffix.nmea"), "old NMEA")
                    val pos = TestFiles.writeString(session.resolve("rtklib-postprocessed-$suffix.pos"), "old POS")
                    val backend = object : RtklibPostprocessBackend {
                        override fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult {
                            assertEquals(format.nmea, request.writeNmea)
                            assertEquals(format.pos, request.writePos)
                            if (request.writeNmea) TestFiles.writeString(request.outputNmea, fixtureNmea)
                            if (request.writePos) TestFiles.writeString(request.outputPos, fixturePos)
                            return RtklibPostprocessResult.success()
                        }
                    }
                    val outcome = RtklibSessionPostprocessor.postprocessFilesystemSession(session, mode, backend, format)
                    assertTrue(outcome.success, outcome.message)
                    assertEquals(if (format.nmea) fixtureNmea else "old NMEA", TestFiles.readString(nmea))
                    assertEquals(if (format.pos) fixturePos else "old POS", TestFiles.readString(pos))
                    assertFalse(Files.list(session).use { paths ->
                        paths.anyMatch { it.fileName.toString().let { name ->
                            name.endsWith(".tmp") || name.endsWith(".bak") || name.startsWith(".rtklib-private-")
                        } }
                    })
                } finally {
                    session.toFile().deleteRecursively()
                }
            }
        }
    }

    @Test
    fun `cancel before publication preserves selected and unselected prior outputs`() {
        val session = ubloxRtklibSession()
        try {
            val nmea = TestFiles.writeString(session.resolve("rtklib-postprocessed-forward.nmea"), "old NMEA")
            val pos = TestFiles.writeString(session.resolve("rtklib-postprocessed-forward.pos"), "old POS")
            val outcome = RtklibSessionPostprocessor.postprocessFilesystemSession(
                session, RtklibPostprocessMode.FORWARD, CapturingPostprocessBackend(), RtklibFileFormat.NMEA_ONLY,
            ) { phase, _ -> if (phase == "Saving outputs") Thread.currentThread().interrupt() }
            assertFalse(outcome.success)
            assertEquals("old NMEA", TestFiles.readString(nmea))
            assertEquals("old POS", TestFiles.readString(pos))
        } finally {
            Thread.interrupted()
            session.toFile().deleteRecursively()
        }
    }


    @Test
    fun `reports phases inside one replay without depending on the observer`() {
        val session = ubloxRtklibSession()
        val updates = mutableListOf<Pair<String, Int?>>()
        val result = RtklibSessionPostprocessor.postprocessFilesystemSession(
            session, RtklibPostprocessMode.FORWARD_BACKWARD, CapturingPostprocessBackend(),
        ) { phase, percent ->
            updates.add(phase to percent)
            if (percent == 37) error("detached UI")
        }
        assertTrue(result.success)
        assertEquals(listOf("Checking inputs" to null, "Converting rover" to null,
            "POS forward" to 37, "POS backward" to 61, "NMEA forward" to 92,
            "Saving outputs" to null), updates)
        assertTrue(Files.isRegularFile(session.resolve("rtklib-postprocessed-combined.nmea")))
    }

    @Test
    fun `backup cleanup failure preserves the complete published pair`() {
        val session = createTempDirectory("rtklib-publish-cleanup")
        val temporaryNmea = TestFiles.writeString(session.resolve("new.nmea.tmp"), "new nmea\n")
        val temporaryPos = TestFiles.writeString(session.resolve("new.pos.tmp"), "new pos\n")
        val outputNmea = TestFiles.writeString(session.resolve("new.nmea"), "old nmea\n")
        val outputPos = TestFiles.writeString(session.resolve("new.pos"), "old pos\n")
        val fileOperations = FaultingPublicationFileOperations(
            failDelete = { path -> path == outputPos.resolveSibling("new.pos.bak") && Files.exists(path) },
        )

        val result = RtklibSessionPostprocessor.publishOutputs(
            mapOf(outputNmea to temporaryNmea, outputPos to temporaryPos),
            fileOperations,
        )

        assertTrue(result.success)
        assertEquals("new nmea\n", TestFiles.readString(outputNmea))
        assertEquals("new pos\n", TestFiles.readString(outputPos))
        assertTrue(Files.exists(outputPos.resolveSibling("new.pos.bak")))
    }

    @Test
    fun `publication failure restores both previous outputs`() {
        val session = createTempDirectory("rtklib-publish-failure")
        val temporaryNmea = TestFiles.writeString(session.resolve("new.nmea.tmp"), "new nmea\n")
        val temporaryPos = TestFiles.writeString(session.resolve("new.pos.tmp"), "new pos\n")
        val outputNmea = TestFiles.writeString(session.resolve("new.nmea"), "old nmea\n")
        val outputPos = TestFiles.writeString(session.resolve("new.pos"), "old pos\n")
        val fileOperations = FaultingPublicationFileOperations(
            failMove = { source, target -> source == temporaryPos && target == outputPos },
        )

        val outputTrack = TestFiles.writeString(session.resolve("track.gpx"), "old track")
        val result = RtklibSessionPostprocessor.publishOutputs(
            mapOf(outputNmea to temporaryNmea, outputTrack to null, outputPos to temporaryPos),
            fileOperations,
        )

        assertFalse(result.success)
        assertEquals("old track", TestFiles.readString(outputTrack))
        assertEquals("old nmea\n", TestFiles.readString(outputNmea))
        assertEquals("old pos\n", TestFiles.readString(outputPos))
    }

    @Test
    fun `packed UM980 uses only verified mirror bytes for forward backward processing`() {
        val session = ubloxRtklibSession()
        try {
            TestFiles.writeString(session.resolve("session.json"),
                """{"receiverDriverId":"um980-n4","stoppedAt":"2026-12-01T00:00:00Z","stopReason":"USER","stopOutcome":"FINALIZED"}""")
            val raw = session.resolve("correction-input.raw")
            Files.copy(session.resolve("correction-input.rtcm3"), raw)
            CompactSessionExports.compact(session, org.rtkcollector.app.profile.ExportStorage.STANDARD)
            val backend = CapturingPostprocessBackend()
            fun solve() = RtklibSessionPostprocessor.postprocessFilesystemSession(
                session, RtklibPostprocessMode.FORWARD_BACKWARD, backend)
            assertTrue(solve().success)
            assertEquals(raw, backend.requests.single().correctionRtcm3)
            assertEquals("UNICORE_OBSVMB", backend.requests.single().roverFormat)
            TestFiles.writeString(raw, "corrupt")
            assertFalse(solve().success)
            assertEquals(1, backend.requests.size)
        } finally {
            session.toFile().deleteRecursively()
        }
    }

    @Test
    fun `forward postprocess uses receiver raw and rtcm3 corrections`() {
        val session = ubloxRtklibSession()
        val backend = CapturingPostprocessBackend()

        val result = RtklibSessionPostprocessor.postprocessFilesystemSession(
            sessionDirectory = session,
            mode = RtklibPostprocessMode.FORWARD,
            backend = backend,
        )

        assertTrue(result.success)
        val request = backend.requests.single()
        assertEquals(session.resolve("receiver-rx.raw"), request.receiverRxRaw)
        assertEquals(session.resolve("correction-input.rtcm3"), request.correctionRtcm3)
        assertEquals(session.resolve("rtklib-postprocessed-forward.nmea.tmp"), request.outputNmea)
        assertEquals(session.resolve("rtklib-postprocessed-forward.pos.tmp"), request.outputPos)
        assertEquals("UBX_RXM_RAWX_SFRBX", request.roverFormat)
        assertEquals(1, request.frequencyCount)
        assertEquals(RtklibPostprocessMode.FORWARD, request.mode)
        assertTrue(Files.isRegularFile(session.resolve("rtklib-postprocessed-forward.nmea")))
        assertTrue(Files.isRegularFile(session.resolve("rtklib-postprocessed-forward.pos")))
        assertFalse(Files.exists(request.outputNmea))
        assertFalse(Files.exists(request.outputPos))
    }

    @Test
    fun `combined postprocess writes combined artifact names`() {
        val session = ubloxRtklibSession()
        val backend = CapturingPostprocessBackend()

        RtklibSessionPostprocessor.postprocessFilesystemSession(
            sessionDirectory = session,
            mode = RtklibPostprocessMode.FORWARD_BACKWARD,
            backend = backend,
        )

        val request = backend.requests.single()
        assertEquals(session.resolve("rtklib-postprocessed-combined.nmea.tmp"), request.outputNmea)
        assertEquals(session.resolve("rtklib-postprocessed-combined.pos.tmp"), request.outputPos)
        assertEquals(RtklibPostprocessMode.FORWARD_BACKWARD, request.mode)
        assertTrue(Files.isRegularFile(session.resolve("rtklib-postprocessed-combined.nmea")))
        assertTrue(Files.isRegularFile(session.resolve("rtklib-postprocessed-combined.pos")))
    }

    @Test
    fun `postprocess rejects sessions without rtcm3 corrections`() {
        val session = ubloxRtklibSession()
        Files.delete(session.resolve("correction-input.rtcm3"))

        val result = RtklibSessionPostprocessor.postprocessFilesystemSession(
            sessionDirectory = session,
            mode = RtklibPostprocessMode.FORWARD,
            backend = CapturingPostprocessBackend(),
        )

        assertFalse(result.success)
        assertTrue(result.message.orEmpty().contains("correction-input.rtcm3"))
    }

    @Test
    fun `postprocess cleans temporary outputs when backend throws`() {
        val session = ubloxRtklibSession()

        val result = RtklibSessionPostprocessor.postprocessFilesystemSession(
            sessionDirectory = session,
            mode = RtklibPostprocessMode.FORWARD,
            backend = ThrowingPostprocessBackend(),
        )

        assertFalse(result.success)
        assertFalse(Files.exists(session.resolve("rtklib-postprocessed-forward.nmea.tmp")))
        assertFalse(Files.exists(session.resolve("rtklib-postprocessed-forward.pos.tmp")))
        assertFalse(Files.exists(session.resolve("rtklib-postprocessed-forward.nmea")))
        assertFalse(Files.exists(session.resolve("rtklib-postprocessed-forward.pos")))
    }

    @Test
    fun `postprocess replaces final artifact pair only after both outputs are valid`() {
        val session = ubloxRtklibSession()
        TestFiles.writeString(session.resolve("rtklib-postprocessed-forward.nmea"), "old nmea\n")
        TestFiles.writeString(session.resolve("rtklib-postprocessed-forward.pos"), "old pos\n")

        val result = RtklibSessionPostprocessor.postprocessFilesystemSession(
            sessionDirectory = session,
            mode = RtklibPostprocessMode.FORWARD,
            backend = EmptyPosPostprocessBackend(),
        )

        assertFalse(result.success)
        assertEquals("old nmea\n", TestFiles.readString(session.resolve("rtklib-postprocessed-forward.nmea")))
        assertEquals("old pos\n", TestFiles.readString(session.resolve("rtklib-postprocessed-forward.pos")))
    }

    @Test
    fun `successful legacy backend must produce complete matching epochs before replacing prior outputs`() {
        val session = ubloxRtklibSession()
        try {
            val nmea = TestFiles.writeString(session.resolve("rtklib-postprocessed-forward.nmea"), fixtureNmea)
            val pos = TestFiles.writeString(session.resolve("rtklib-postprocessed-forward.pos"), fixturePos)
            for ((newNmea, newPos, format) in listOf(
                Triple(fixtureNmea, fixturePosHeader, RtklibFileFormat.POS_ONLY),
                Triple(fixtureNmea, fixturePosHeader + "bad POS\n", RtklibFileFormat.BOTH),
                Triple("malformed NMEA\n", fixturePos, RtklibFileFormat.BOTH),
                Triple(fixtureNmea + replayFixtureSentence("GPGSV,1"), fixturePos, RtklibFileFormat.NMEA_ONLY),
                Triple(fixtureNmea + replayFixtureSentence("GPGSA,A,3"), fixturePos, RtklibFileFormat.NMEA_ONLY),
                Triple(fixtureNmea + replayFixtureSentence("GLGSV,2,1,05,65,38,331,41,66,25,040,36,67,19,180,39,68,45,270,42,0"),
                    fixturePos, RtklibFileFormat.NMEA_ONLY),
                Triple(replayFixtureNmea("000001.00", "281226"), fixturePos, RtklibFileFormat.BOTH),
            )) {
                val backend = object : RtklibPostprocessBackend {
                    override fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult {
                        if (request.writeNmea) TestFiles.writeString(request.outputNmea, newNmea)
                        if (request.writePos) TestFiles.writeString(request.outputPos, newPos)
                        return RtklibPostprocessResult.success()
                    }
                }
                val result = RtklibSessionPostprocessor.postprocessFilesystemSession(
                    session, RtklibPostprocessMode.FORWARD, backend, format)
                assertFalse(result.success)
                assertEquals(fixturePos, TestFiles.readString(pos))
                assertEquals(fixtureNmea, TestFiles.readString(nmea))
            }
        } finally {
            session.toFile().deleteRecursively()
        }
    }

    @Test
    fun `postprocess reports malformed session metadata as structured failure`() {
        val session = ubloxRtklibSession()
        TestFiles.writeString(session.resolve("session.json"), "{")

        val result = RtklibSessionPostprocessor.postprocessFilesystemSession(
            sessionDirectory = session,
            mode = RtklibPostprocessMode.FORWARD,
            backend = CapturingPostprocessBackend(),
        )

        assertFalse(result.success)
        assertTrue(result.message.orEmpty().contains("session.json"))
    }

    private fun ubloxRtklibSession(): Path {
        val session = createTempDirectory("rtklib-postprocess-test")
        TestFiles.writeString(session.resolve("receiver-rx.raw"), "receiver")
        TestFiles.writeString(session.resolve("correction-input.rtcm3"), "correction")
        TestFiles.writeString(
            session.resolve("session.json"),
            """
            {
              "receiverDriverId": "ublox-m8t",
              "rtklibPreset": "ROVER_KINEMATIC_RTK",
              "rtklibRoutePlan": "rover=input_ubx(UBX_RXM_RAWX_SFRBX); correction=input_rtcm3(RTCM3); direction=FORWARD_ONLY",
              "rtklibFrequencyCount": 1
            }
            """.trimIndent(),
        )
        return session
    }

    private class CapturingPostprocessBackend : RtklibPostprocessBackend {
        val requests = mutableListOf<RtklibPostprocessRequest>()

        override fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult {
            requests += request
            request.progress?.apply {
                update(0, -1)
                update(2, 37)
                update(3, 61)
                update(4, 92)
            }
            if (request.writeNmea) TestFiles.writeString(request.outputNmea, fixtureNmea)
            if (request.writePos) TestFiles.writeString(request.outputPos, fixturePos)
            return RtklibPostprocessResult.success()
        }
    }

    private class ThrowingPostprocessBackend : RtklibPostprocessBackend {
        override fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult {
            TestFiles.writeString(request.outputNmea, "\$GPGGA,partial\n")
            TestFiles.writeString(request.outputPos, "partial pos\n")
            error("native failure")
        }
    }

    private class EmptyPosPostprocessBackend : RtklibPostprocessBackend {
        override fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult {
            TestFiles.writeString(request.outputNmea, "\$GPGGA,new\n")
            TestFiles.writeString(request.outputPos, "")
            return RtklibPostprocessResult.success()
        }
    }

    private class FaultingPublicationFileOperations(
        private val failDelete: (Path) -> Boolean = { false },
        private val failMove: (Path, Path) -> Boolean = { _, _ -> false },
    ) : PublicationFileOperations {
        override fun exists(path: Path): Boolean = Files.exists(path)

        override fun move(source: Path, target: Path) {
            if (failMove(source, target)) error("injected publication failure")
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }

        override fun deleteIfExists(path: Path) {
            if (failDelete(path)) error("injected backup cleanup failure")
            Files.deleteIfExists(path)
        }
    }
}
