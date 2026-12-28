package org.rtkcollector.app.recording

import java.io.ByteArrayOutputStream
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.rtkcollector.app.sessions.SessionArchiveManager
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.session.CorrectionSpan
import org.rtkcollector.core.session.CorrectionSegmentIndex
import org.rtkcollector.core.session.fingerprintCorrectionInput
import org.rtkcollector.core.rtklib.RtklibFileFormat
import org.rtkcollector.core.rtklib.RtklibPostprocessBackend
import org.rtkcollector.core.rtklib.RtklibPostprocessMode
import org.rtkcollector.core.rtklib.RtklibPostprocessRequest
import org.rtkcollector.core.rtklib.RtklibPostprocessResult
import org.rtkcollector.core.session.FrameRange
import org.rtkcollector.core.session.InputCursor
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.core.session.SessionFilePlan
import org.rtkcollector.core.session.SessionWriters
import org.rtkcollector.receiver.ublox.UbloxFrame

class SegmentedReplayTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun refusesAnOversizedRecordBeforeReadingTheRest() {
        var consumed = 0
        val unbounded = object : java.io.BufferedReader(java.io.StringReader("")) {
            override fun read(): Int {
                consumed++
                return 'x'.code
            }
        }
        assertThrows(IllegalStateException::class.java) { readBoundedReplayLine(unbounded) }
        assertEquals(MAX_REPLAY_RECORD_CHARS + 1, consumed)
        val records = java.io.BufferedReader(java.io.StringReader("one\r\ntwo\nthree\rfour"))
        assertEquals(listOf("one", "two", "three", "four"), List(4) { readBoundedReplayLine(records) })
        assertNull(readBoundedReplayLine(records))
    }

    @Test
    fun stagesOnlyAdmittedProbeFramesAndOneContinuousSuffix() {
        val setup = frame(1005)
        val excluded = frame(1077, 23)
        val proof = frame(1077, 47)
        val next = frame(1087, 13)
        val nextSocket = frame(1097, 63)
        val beforeEnd = setup + excluded + proof
        val suffix = ByteArray(16 * 1024 - 2) + next
        val end = beforeEnd.size + suffix.size + nextSocket.size / 2
        val raw = folder.newFile().toPath()
        Files.write(raw, beforeEnd + suffix + nextSocket)
        val proofStart = setup.size + excluded.size
        val span = CorrectionSpan(1, "a", InputCursor(0, 0), SegmentDecision.Admit(
            listOf(FrameRange(0, setup.size.toLong()), FrameRange(proofStart.toLong(), beforeEnd.size.toLong())),
            beforeEnd.size.toLong(),
        ), InputCursor(0, beforeEnd.size.toLong()), InputCursor(10, end.toLong()))
        val staged = ByteArrayOutputStream()
        SegmentedReplay.stageBase(raw, span, staged)
        assertArrayEquals(setup + proof + next, staged.toByteArray())
    }

    @Test
    fun scansFullRawxExtentAcrossReadBoundaryAndPreservesNavigation() {
        val nav = UbloxFrame.build(2, 0x13, byteArrayOf(1))
        val rawx = UbloxFrame.build(2, 0x15, ByteArray(80))
        val noise = ByteArray(16 * 1024 - 1 - nav.size)
        val raw = folder.newFile().toPath()
        Files.write(raw, nav + noise + rawx + rawx)
        val seen = mutableListOf<SegmentedReplay.RoverFrame>()
        SegmentedReplay.scanRover(raw, "UBX_RXM_RAWX_SFRBX", seen::add)
        assertEquals(listOf(false, true, true), seen.map { it.observation })
        assertArrayEquals(nav, seen[0].bytes)
        val boundary = 16 * 1024L
        assertTrue(seen[1].range.start < boundary && seen[1].range.endExclusive > boundary)
        assertEquals(seen[1].range.endExclusive, seen[2].range.start)
    }

    @Test
    fun mergesDatedGroupsAcrossMidnightAndKeepsFirstOwnerOfSharedEpoch() {
        val early = group("235959.95", "271226", 300)
        val midnight = group("000000.00", "281226", 300)
        val next = group("000000.05", "281226", 400)
        val first = folder.newFile().toPath()
        val second = folder.newFile().toPath()
        Files.write(first, (early + midnight).toByteArray())
        Files.write(second, (group("000000.00", "281226", 400) + next).toByteArray())
        val out = StringWriter()
        val merger = SegmentedReplay.Merger(out, nmea = true)
        merger.append(first)
        merger.append(second)
        assertEquals(3L, merger.epochs)
        assertEquals(early + midnight + next, out.toString())
        try {
            merger.append(first)
            fail("Expected chronological order check")
        } catch (_: IllegalStateException) {
            assertEquals(early + midnight + next, out.toString())
        }
    }

    @Test
    fun regeneratedSpansAccountForRejectionAndNoDataBeforeAnyPublication() {
        val directory = folder.newFolder().toPath()
        val navigation = UbloxFrame.build(2, 0x13, byteArrayOf(91))
        val measurements = (1..4).map { UbloxFrame.build(2, 0x15, byteArrayOf(it.toByte())) }
        val bases = listOf(300, 600, 900, 300).mapIndexed { index, east ->
            referenceFrame(east) + frame(1074, index + 1)
        }
        val rover = ByteArrayOutputStream().apply { write(navigation); measurements.forEach { write(it) } }.toByteArray()
        val correction = ByteArrayOutputStream().apply { bases.forEach { write(it) } }.toByteArray()
        val records = StringBuilder()
        val journal = CorrectionSegmentIndex { records.append(it) }
        var rxAt = navigation.size.toLong()
        var correctionAt = 0L
        bases.forEachIndexed { index, base ->
            val id = index + 1L
            val before = InputCursor(rxAt, correctionAt)
            journal.begin(id, if (index == 0 || index == 3) "A" else "B", before)
            journal.decide(id, if (index == 1) SegmentDecision.Reject
                else SegmentDecision.Admit(emptyList(), correctionAt), before)
            rxAt += measurements[index].size
            correctionAt += base.size
            journal.end(id, InputCursor(rxAt, correctionAt))
        }
        val indexBytes = records.toString().toByteArray(Charsets.US_ASCII)
        Files.write(directory.resolve("receiver-rx.raw"), rover)
        Files.write(directory.resolve("correction-input.raw"), correction)
        Files.write(directory.resolve("correction-segments.jsonl"), indexBytes)
        Files.write(directory.resolve("correction-input.rtcm3"), frame(1074))
        val metadata = JSONObject().put("stopOutcome", "FINALIZED").put("stopReason", "USER")
            .put("stoppedAt", "2026-12-28T00:01:00Z").put("receiverDriverId", "ublox-m8t")
            .put("observationStorage", "RAW").put("correctionIndexVersion", 1)
        for ((key, bytes) in listOf("indexedReceiver" to rover, "indexedCorrection" to correction, "correctionIndex" to indexBytes)) {
            val digest = bytes.inputStream().use(::fingerprintCorrectionInput)
            metadata.put("${key}Bytes", digest.lengthBytes).put("${key}Sha256", digest.sha256)
        }
        Files.write(directory.resolve("session.json"), metadata.toString().toByteArray())
        val nmea = directory.resolve("rtklib-postprocessed-combined.nmea")
        val output = directory.resolve("rtklib-postprocessed-combined.pos")
        Files.write(nmea, "previous nmea".toByteArray())
        Files.write(output, "previous pos".toByteArray())
        val invoked = mutableListOf<Long>()
        val posHeader = "%  GPST latitude longitude height Q ns\n"
        val a = "2026/12/28 00:00:17.949 49.0 15.0 300.0 1 11 0 0 0 0 0 0 0 5\n"
        val restored = "2026/12/28 00:00:18.050 49.0 15.0 300.0 2 10 0 0 0 0 0 0 0 5\n"
        val aNmea = group("235959.95", "271226", 300)
        val restoredNmea = group("000000.05", "281226", 300)
        fun run(failLast: Boolean, path: Path = directory, format: RtklibFileFormat = RtklibFileFormat.POS_ONLY,
            corrupt: String? = null): RtklibPostprocessResult =
            RtklibSessionPostprocessor.postprocessFilesystemSession(path, RtklibPostprocessMode.FORWARD_BACKWARD,
                object : RtklibPostprocessBackend {
                    override fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult {
                        val id = checkNotNull(request.segmentGeneration)
                        invoked.add(id)
                        assertArrayEquals(bases[(id - 1).toInt()], Files.readAllBytes(request.correctionRtcm3))
                        assertArrayEquals(measurements[(id - 1).toInt()] + navigation, Files.readAllBytes(request.receiverRxRaw))
                        if (id == 3L && corrupt == "navigation-nul") {
                            return RtklibPostprocessResult.failed("RTKLIB could not read complete converted RINEX navigation")
                        }
                        if (id == 3L && corrupt == "bad-satellites") {
                            if (request.writePos) {
                                val middle = "2026/12/28 00:00:18.000 49.0 15.0 300.0 2 10 0 0 0 0 0 0 0 5\n"
                                Files.write(request.outputPos, (posHeader + middle).toByteArray())
                            }
                            Files.write(request.outputNmea, replayFixtureNmea("000000.00", "281226", satellites = "xx").toByteArray())
                            return RtklibPostprocessResult.success()
                        }
                        if (id == 1L && corrupt == "empty-first") {
                            Files.write(request.outputPos, posHeader.toByteArray())
                            return RtklibPostprocessResult.success()
                        }
                        if (id == 3L) return RtklibPostprocessResult.failed("No paired base observations").copy(insufficientData = true)
                        if (failLast && id == 4L) return RtklibPostprocessResult.failed("Segment solver fault")
                        if (request.writePos) Files.write(request.outputPos, (posHeader + when {
                            id == 1L -> a
                            corrupt == "truncated-pos" -> restored.take(23) + "\n"
                            else -> restored
                        }).toByteArray())
                        if (request.writeNmea) Files.write(request.outputNmea, (when {
                            id == 1L -> aNmea
                            corrupt == "epoch-mismatch" -> group("000000.15", "281226", 300)
                            corrupt == "missing-gga" -> restoredNmea.lineSequence().first() + "\n"
                            else -> restoredNmea
                        }).toByteArray())
                        return RtklibPostprocessResult.success()
                    }
                }, format)

        assertFalse(run(failLast = true).success)
        assertEquals(listOf(1L, 3L, 4L), invoked)
        assertEquals("previous pos", String(Files.readAllBytes(output)))
        invoked.clear()
        val navigationFailure = run(failLast = false, format = RtklibFileFormat.BOTH, corrupt = "navigation-nul")
        assertFalse(navigationFailure.success)
        assertTrue(navigationFailure.message, navigationFailure.message?.contains("RINEX navigation") == true)
        assertEquals(listOf(1L, 3L), invoked)
        assertEquals("previous pos", output.toFile().readText())
        assertEquals("previous nmea", nmea.toFile().readText())
        for (defect in listOf("truncated-pos", "epoch-mismatch", "missing-gga")) {
            invoked.clear()
            val failure = run(failLast = false, format = RtklibFileFormat.BOTH, corrupt = defect)
            assertFalse(defect, failure.success)
            assertEquals(listOf(1L, 3L, 4L), invoked)
            assertEquals("previous pos", output.toFile().readText())
            assertEquals("previous nmea", nmea.toFile().readText())
        }
        for (format in listOf(RtklibFileFormat.NMEA_ONLY, RtklibFileFormat.BOTH)) {
            invoked.clear()
            val satelliteFailure = run(failLast = false, format = format, corrupt = "bad-satellites")
            assertFalse(satelliteFailure.success)
            assertTrue(satelliteFailure.message, satelliteFailure.message?.contains("GGA position") == true)
            assertEquals(listOf(1L, 3L), invoked)
            assertEquals("previous pos", output.toFile().readText())
            assertEquals("previous nmea", nmea.toFile().readText())
        }
        invoked.clear()
        val laterOnly = run(failLast = false, corrupt = "empty-first")
        assertTrue(laterOnly.message, laterOnly.success)
        assertEquals(1, laterOnly.processedSegments)
        assertEquals(posHeader + restored, output.toFile().readText())
        invoked.clear()
        val done = run(failLast = false)
        assertTrue(done.message, done.success)
        assertEquals(2, done.processedSegments)
        assertEquals(setOf(2L, 3L), done.segmentGaps.mapNotNull { it.generation }.toSet())
        assertEquals(posHeader + a + restored, String(Files.readAllBytes(output)))
        assertEquals("previous nmea", String(Files.readAllBytes(nmea)))
        assertArrayEquals(rover, Files.readAllBytes(directory.resolve("receiver-rx.raw")))
        assertArrayEquals(correction, Files.readAllBytes(directory.resolve("correction-input.raw")))
        val verified = CompactSessionExports.verifySegments(directory)
        val archived = SessionArchiveManager.archiveSession(directory)
        val reopened = SessionArchiveManager.restoreArchive(archived)
        assertEquals(verified, CompactSessionExports.verifySegments(reopened))
        assertArrayEquals(indexBytes, Files.readAllBytes(reopened.resolve("correction-segments.jsonl")))
        assertArrayEquals(rover, Files.readAllBytes(reopened.resolve("receiver-rx.raw")))
        assertArrayEquals(correction, Files.readAllBytes(reopened.resolve("correction-input.raw")))
        invoked.clear()
        val afterRestore = run(failLast = false, path = reopened, format = RtklibFileFormat.BOTH)
        assertTrue(afterRestore.message, afterRestore.success)
        assertEquals(listOf(1L, 3L, 4L), invoked)
        assertEquals(done.segmentGaps, afterRestore.segmentGaps)
        assertEquals(posHeader + a + restored, reopened.resolve(output.fileName).toFile().readText())
        assertEquals(aNmea + restoredNmea, reopened.resolve(nmea.fileName).toFile().readText())
        invoked.clear()
        Files.write(reopened.resolve("correction-input.raw"), correction.copyOf(correction.size - 1))
        assertFalse(run(failLast = false, path = reopened, format = RtklibFileFormat.BOTH).success)
        assertTrue(invoked.isEmpty())
        assertEquals(posHeader + a + restored, reopened.resolve(output.fileName).toFile().readText())
        assertEquals(aNmea + restoredNmea, reopened.resolve(nmea.fileName).toFile().readText())
        System.getenv("RTKCOLLECTOR_NATIVE_REPLAY_FIXTURE")?.let { fixture ->
            verifySameCaptureWithNativeSolver(Paths.get(fixture))
        }
    }

    private fun verifySameCaptureWithNativeSolver(fixture: Path) {
        val publicRover = Files.readAllBytes(fixture.resolve("paired-solver-rover.ubx"))
        val starts = mutableListOf(0)
        while (starts.last() < publicRover.size) {
            val at = starts.last()
            check(at + 8 <= publicRover.size && publicRover[at] == 0xb5.toByte() &&
                publicRover[at + 1] == 0x62.toByte() && publicRover[at + 2] == 2.toByte() &&
                publicRover[at + 3] == 0x15.toByte()) { "Expected a whole fixture RAWX frame" }
            val payload = (publicRover[at + 4].toInt() and 255) + ((publicRover[at + 5].toInt() and 255) shl 8)
            starts += at + 8 + payload
        }
        val epochs = starts.size - 1
        assertEquals(publicRover.size, starts.last())
        assertTrue("fixture must have enough epochs in each interval", epochs >= 30)
        val roverBySpan = List(3) { index ->
            publicRover.copyOfRange(starts[index * epochs / 3], starts[(index + 1) * epochs / 3])
        }
        val baseBySpan = List(3) { index ->
            Files.readAllBytes(fixture.resolve("paired-solver-base-$index.shifted.rtcm3"))
        }
        val work = folder.newFolder("native-capture").toPath()
        val session = work.resolve("session")
        val exportedPos = "rtklib-postprocessed-combined.pos"
        val exportedNmea = "rtklib-postprocessed-combined.nmea"
        val executable = fixture.resolve("build/rtkcollector_rtklib").toAbsolutePath()
        assertTrue("native solver executable unavailable", Files.isExecutable(executable))
        val excluded = frame(1074, 17)
        val receivedCorrections = ByteArrayOutputStream()

        SessionWriters.openNew(session, filePlan = SessionFilePlan.raw(indexedCorrections = true)).use { writer ->
            val journal = CorrectionSegmentIndex(writer::appendCorrectionBoundary)
            var rxEnd = 0L
            for ((index, base) in baseBySpan.withIndex()) {
                val generation = index + 1L
                val offset = receivedCorrections.size().toLong()
                val setupLength = 6 + ((base[1].toInt() and 3) shl 8) + (base[2].toInt() and 255)
                val setup = base.copyOfRange(0, setupLength)
                assertEquals(1005, Rtcm3Extractor().accept(setup).single().messageType)
                journal.begin(generation, if (index == 1) "fixture-B" else "fixture-A", InputCursor(rxEnd, offset))
                val preface = setup + excluded
                receivedCorrections.write(preface)
                writer.appendCorrectionInput(preface)
                journal.decide(generation, SegmentDecision.Admit(listOf(FrameRange(offset, offset + setupLength)),
                    offset + preface.size), InputCursor(rxEnd, offset + preface.size))
                val body = base.copyOfRange(setupLength, base.size)
                receivedCorrections.write(body)
                writer.appendCorrectionInput(body)
                writer.appendReceiverRx(roverBySpan[index])
                rxEnd += roverBySpan[index].size
                journal.end(generation, InputCursor(rxEnd, receivedCorrections.size().toLong()))
            }
            writer.writeSessionJson(JSONObject().put("stopOutcome", "FINALIZED").put("stopReason", "USER")
                .put("stoppedAt", "2026-12-28T00:01:00Z").put("receiverDriverId", "ublox-m8t")
                .put("observationStorage", "RAW").put("correctionIndexVersion", 1).apply {
                    for ((key, filename) in listOf("indexedReceiver" to "receiver-rx.raw",
                        "indexedCorrection" to "correction-input.raw", "correctionIndex" to "correction-segments.jsonl")) {
                        val digest = Files.newInputStream(session.resolve(filename)).use(::fingerprintCorrectionInput)
                        put("${key}Bytes", digest.lengthBytes).put("${key}Sha256", digest.sha256)
                    }
                }.toString())
        }

        fun solve(rover: Path, base: Path, result: Path): List<String> {
            val log = work.resolve("native-solver.log").toFile()
            val worker = ProcessBuilder(executable.toString(), "solve-staged", rover.toAbsolutePath().toString(),
                base.toAbsolutePath().toString(), result.toAbsolutePath().toString())
                .directory(work.toFile()).redirectErrorStream(true).redirectOutput(log).start()
            if (!worker.waitFor(60, TimeUnit.SECONDS)) {
                worker.destroyForcibly()
                fail("Native replay fixture timed out.")
            }
            assertEquals(log.readText().takeLast(4_000), 0, worker.exitValue())
            val solutions = solutionRows(result)
            if (result.fileName.toString().endsWith(".pos")) {
                assertTrue("segment did not produce precise native solution: ${result.fileName}", solutions.any { row ->
                    row.trim().split(Regex("\\s+")).getOrNull(5) in setOf("1", "2")
                })
            }
            return solutions
        }

        val independentPos = mutableListOf<String>()
        val independentNmea = mutableListOf<String>()
        for (index in roverBySpan.indices) {
            val rover = Files.write(work.resolve("expected-$index.ubx"), roverBySpan[index])
            val base = Files.write(work.resolve("expected-$index.rtcm3"), baseBySpan[index])
            independentPos += solve(rover, base, work.resolve("expected-$index.pos"))
            independentNmea += solve(rover, base, work.resolve("expected-$index.nmea"))
        }
        val seen = mutableListOf<Long>()
        val backend = object : RtklibPostprocessBackend {
            override fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult {
                val id = checkNotNull(request.segmentGeneration)
                val index = id.toInt() - 1
                assertEquals("UBX_RXM_RAWX_SFRBX", request.roverFormat)
                assertEquals(1, request.frequencyCount)
                assertTrue(request.writePos && request.writeNmea)
                assertArrayEquals(roverBySpan[index], Files.readAllBytes(request.receiverRxRaw))
                assertArrayEquals(baseBySpan[index], Files.readAllBytes(request.correctionRtcm3))
                solve(request.receiverRxRaw, request.correctionRtcm3, request.outputPos)
                solve(request.receiverRxRaw, request.correctionRtcm3, request.outputNmea)
                seen += id
                return RtklibPostprocessResult.success()
            }
        }
        fun regen(path: Path) = RtklibSessionPostprocessor.postprocessFilesystemSession(
            path, RtklibPostprocessMode.FORWARD_BACKWARD, backend, RtklibFileFormat.BOTH)
        val originalIndex = requireNotNull(verifyIndexedCorrection(session)).spans
        fun checkReplay(path: Path) {
            assertArrayEquals(publicRover, Files.readAllBytes(path.resolve("receiver-rx.raw")))
            assertArrayEquals(receivedCorrections.toByteArray(), Files.readAllBytes(path.resolve("correction-input.raw")))
            assertEquals(originalIndex, verifyIndexedCorrection(path)?.spans)
            seen.clear()
            val result = regen(path)
            assertTrue(result.message, result.success)
            assertEquals(emptyList<Any>(), result.segmentGaps)
            assertEquals(listOf(1L, 2L, 3L), seen)
            assertEquals(independentPos, solutionRows(path.resolve(exportedPos)))
            assertEquals(independentNmea, solutionRows(path.resolve(exportedNmea)))
        }
        checkReplay(session)
        val packed = SessionArchiveManager.archiveSession(session)
        val restored = SessionArchiveManager.restoreArchive(packed)
        checkReplay(restored)
        seen.clear()
        Files.write(restored.resolve("correction-input.raw"), receivedCorrections.toByteArray().copyOf(receivedCorrections.size() - 1))
        assertFalse(regen(restored).success)
        assertTrue("corrupt authoritative input invoked native solver", seen.isEmpty())
        assertEquals(independentPos, solutionRows(restored.resolve(exportedPos)))
        assertEquals(independentNmea, solutionRows(restored.resolve(exportedNmea)))
        Files.write(fixture.resolve("android-replay-verified.txt"),
            "A/B/A captured, packed and regenerated: ${independentPos.size} native POS epochs, ${independentNmea.size} NMEA records\n"
                .toByteArray(Charsets.US_ASCII))
    }

    private fun solutionRows(path: Path): List<String> = Files.readAllLines(path)
        .filter { it.isNotBlank() && !it.startsWith('%') }

    private fun group(clock: String, date: String, altitude: Int): String = replayFixtureNmea(clock, date, altitude)

    private fun referenceFrame(east: Int): ByteArray {
        val fields = listOf(12 to 1005L, 12 to 7L, 6 to 0L, 4 to 0L, 38 to 63_781_370_000L,
            2 to 0L, 38 to east * 10_000L, 2 to 0L, 38 to 0L)
        val bytes = ByteArray(25)
        bytes[0] = 0xd3.toByte()
        bytes[2] = 19
        var at = 24
        for ((width, value) in fields) for (shift in width - 1 downTo 0) {
            val pos = at / 8
            bytes[pos] = (bytes[pos].toInt() or (((value ushr shift) and 1L).toInt() shl (7 - at % 8))).toByte()
            at++
        }
        val crc = Rtcm3Extractor.crc24q(bytes, 22)
        repeat(3) { bytes[22 + it] = (crc ushr ((2 - it) * 8)).toByte() }
        return bytes
    }

    private fun frame(type: Int, marker: Int = 0): ByteArray = ByteArray(9).apply {
        this[0] = 0xd3.toByte()
        this[2] = 3
        this[3] = (type shr 4).toByte()
        this[4] = (type shl 4).toByte()
        this[5] = marker.toByte()
        val crc = Rtcm3Extractor.crc24q(this, 6)
        this[6] = (crc shr 16).toByte()
        this[7] = (crc shr 8).toByte()
        this[8] = crc.toByte()
    }
}
