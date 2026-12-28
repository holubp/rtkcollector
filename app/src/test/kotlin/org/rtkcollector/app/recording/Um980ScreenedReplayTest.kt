package org.rtkcollector.app.recording

import java.nio.file.Files
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.rtkcollector.app.profile.ExportStorage
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.app.testing.TestFiles
import org.rtkcollector.core.rtklib.RtklibFileFormat
import org.rtkcollector.core.rtklib.RtklibPostprocessBackend
import org.rtkcollector.core.rtklib.RtklibPostprocessMode
import org.rtkcollector.core.rtklib.RtklibPostprocessRequest
import org.rtkcollector.core.rtklib.RtklibPostprocessResult

class Um980ScreenedReplayTest {
    private val dir = createTempDirectory("screened")
    private val prefix = "rtklib-um980-3f"
    private val gpx = dir.resolve("$prefix-screened.gpx")
    private val refs = dir.resolve("receiver-solution.jsonl")
    private val mode = RtklibPostprocessMode.UM980_SCREENED
    private var request: RtklibPostprocessRequest? = null

    private fun session(driver: String = "um980-n4", preset: String = "ROVER_KINEMATIC_RTK") {
        TestFiles.writeString(dir.resolve("session.json"),
            """{"receiverDriverId":"$driver","rtklibPreset":"$preset","rtklibFrequencyCount":1,"stoppedAt":"2026-11-21T14:00:00Z"}""")
        TestFiles.writeString(dir.resolve("receiver-rx.raw"), "unchanged")
        TestFiles.writeString(dir.resolve("correction-input.rtcm3"), "corrections")
    }

    private fun ref(time: String, kind: String = "NARROW_INT", age: Double = 2.0) =
        """{"source":"BESTNAVB","solutionStatus":"SOL_COMPUTED","utcTime":"2026-11-21T13:00:${time}Z","latDeg":49,"lonDeg":16,"positionType":"$kind","differentialAgeS":$age}"""

    private fun pos(time: String, q: Int = 2, ns: Int = 8, sd: String = "0.030", lon: String = "16.0", age: String = "-1.0") =
        "2026/11/21 13:00:$time 49.0 $lon 300 $q $ns $sd 0.040 0.08 0 0 0 $age 2.0"

    private fun replay(vararg rows: String, format: RtklibFileFormat = RtklibFileFormat.BOTH) =
        RtklibSessionPostprocessor.postprocessFilesystemSession(
        dir, mode, object : RtklibPostprocessBackend {
            override fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult {
                this@Um980ScreenedReplayTest.request = request
                if (request.writeNmea) {
                    val clockPattern = Regex("[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}")
                    val epochs = rows.mapNotNull { row ->
                        row.split(' ').getOrNull(1)?.takeIf(clockPattern::matches)
                    }
                    TestFiles.writeString(request.outputNmea, epochs.joinToString("") { clock ->
                        replayFixtureNmea(clock.replace(":", "").take(9), "211126")
                    })
                }
                if (request.writePos) TestFiles.writeString(request.outputPos, "%  UTC   latitude(deg)\n" + rows.joinToString("\n"))
                return RtklibPostprocessResult.success()
            }
        }, format,
    )

    @Test
    fun `NMEA only screens with scratch POS without replacing unselected POS artifacts`() {
        session()
        TestFiles.writeString(refs, ref("00.000"))
        val rawPos = TestFiles.writeString(dir.resolve("$prefix.pos"), "old solver POS")
        val screenedPos = TestFiles.writeString(dir.resolve("$prefix-screened.pos"), "old screened POS")
        val result = replay(pos("00.000"), format = RtklibFileFormat.NMEA_ONLY)
        assertTrue(result.success, result.message)
        assertTrue(request!!.writeNmea && request!!.writePos)
        assertEquals(1L, result.screenedPoints)
        assertEquals("old solver POS", TestFiles.readString(rawPos))
        assertEquals("old screened POS", TestFiles.readString(screenedPos))
        assertTrue(Files.isRegularFile(gpx))
        assertTrue(Files.isRegularFile(dir.resolve("$prefix-decisions.csv")))
    }


    @Test
    fun `tuned replay preserves evidence and splits gaps without promoting floats`() {
        session()
        val times = listOf("00.000","00.500","01.000","01.500","03.000")
        TestFiles.writeString(refs, times.joinToString("\n") { ref(it, "PSRDIFF", 5.0) })
        val original = dir.resolve("rtklib-postprocessed-combined.pos")
        TestFiles.writeString(original, "previous")
        val bad = pos(times[2], lon = "16.00004")
        val result = replay(pos(times[0], q = 1), pos(times[1]), bad, pos(times[3]), pos(times[4]))
        assertTrue(result.success, result.message)
        assertEquals(4L, result.screenedPoints)
        assertEquals(3, request!!.frequencyCount)
        assertEquals(mode, request!!.mode)
        assertEquals("previous", TestFiles.readString(original))
        assertEquals("unchanged", TestFiles.readString(dir.resolve("receiver-rx.raw")))
        assertTrue(TestFiles.readString(dir.resolve("$prefix.pos")).contains(bad))
        assertEquals(times.joinToString("") { replayFixtureNmea("1300${it.take(5)}", "211126") },
            TestFiles.readString(dir.resolve("$prefix.nmea")))
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(gpx.toFile())
        assertEquals(3, xml.getElementsByTagName("trkseg").length)
        assertEquals(4, xml.getElementsByTagName("trkpt").length)
        assertEquals("FLOAT", xml.getElementsByTagName("name").item(1).textContent)
        assertFalse(TestFiles.readString(dir.resolve("$prefix-screened.pos")).contains(bad))
        val log = Files.readAllLines(dir.resolve("$prefix-decisions.csv"))
        assertEquals(6, log.size)
        assertTrue(log[3].contains("disagreement"))
    }

    @Test
    fun `success failure retry and empty screening preserve recording evidence including ZIP shares`() {
        session()
        TestFiles.writeString(refs, ref("00.000"))
        val originalFiles = listOf(
            "session.json", "receiver-rx.raw", "tx-to-receiver.raw", "correction-input.raw",
            "correction-input.rtcm3", "rtcm-extracted.rtcm3", "base-caster-upload.rtcm3",
            "receiver-solution.jsonl", "receiver-solution.nmea", "receiver-ppp-solution.jsonl",
            "rtklib-solution.nmea", "rtklib-solution.pos", "rtklib-status.jsonl",
            "quality-live.jsonl", "events.jsonl", "base-position.json",
            "rtklib-postprocessed-forward.pos", "rtklib-postprocessed-forward.nmea",
            "rtklib-postprocessed-combined.pos", "rtklib-postprocessed-combined.nmea",
        ).associateWith { name ->
            val path = dir.resolve(name)
            if (!Files.exists(path)) Files.write(path, name.toByteArray() + byteArrayOf(0, -1, 13, 10))
            Files.readAllBytes(path)
        }
        fun verify() {
            originalFiles.forEach { (name, bytes) ->
                assertContentEquals(bytes, Files.readAllBytes(dir.resolve(name)), name)
            }
        }
        assertEquals(1L, replay(pos("00.000")).screenedPoints)
        verify()
        val previous = Files.readAllBytes(gpx)
        assertFalse(replay(format = RtklibFileFormat.POS_ONLY).success) // header only
        assertFalse(replay("invalid position record", format = RtklibFileFormat.POS_ONLY).success)
        verify()
        assertContentEquals(previous, Files.readAllBytes(gpx))
        assertEquals(0L, replay(pos("00.000", lon = "16.005")).screenedPoints)
        verify()
        assertFalse(Files.exists(gpx))
        assertEquals(1L, replay(pos("00.000")).screenedPoints)
        verify()
        val zip = SessionZipExporter.export(SessionZipPlan.fromSessionDirectory(dir, dir.resolve("share.zip")))
        ZipFile(zip.toFile()).use { archive ->
            originalFiles.forEach { (name, bytes) ->
                archive.getInputStream(archive.getEntry(name)).use { assertContentEquals(bytes, it.readBytes(), name) }
            }
            assertTrue(archive.getEntry(gpx.fileName.toString()) != null)
        }
    }

    @Test
    fun `rejections remove stale track but never suppress complete diagnostics`() {
        session()
        TestFiles.writeString(gpx, "previous")
        TestFiles.writeString(dir.resolve("$prefix-screened.pos"), "previous")
        val times = (10..22).map { "$it.000" }
        TestFiles.writeString(refs, times.joinToString("\n") {
            when (it) {
                "10.000" -> ref(it, age = 5.1)
                "11.000" -> ref(it, "NARROW_FLOAT")
                "12.000" -> ref("12.001")
                "13.000" -> ref(it).replace("BESTNAVB", "ADRNAVB")
                "14.000" -> ref(it).replace("SOL_COMPUTED", "INSUFFICIENT_OBS")
                "15.000" -> ref(it) + "\n" + ref(it)
                else -> ref(it)
            }
        })
        val result = replay(*times.take(6).map { pos(it) }.toTypedArray(),
            pos("16.000", sd = "0.031"), pos("17.000", q = 4), pos("18.000", ns = 7),
            pos("19.000", sd = "NaN"), pos("20.000", age = "1.1"),
            pos("21.000", lon = "16.00004", q = 1), pos("22.000", sd = "0"))
        assertTrue(result.success, result.message)
        assertEquals(0L, result.screenedPoints)
        assertFalse(Files.exists(gpx))
        assertFalse(Files.exists(dir.resolve("$prefix-screened.pos")))
        assertEquals(14, Files.readAllLines(dir.resolve("$prefix-decisions.csv")).size)
        assertEquals(14, Files.readAllLines(dir.resolve("$prefix.pos")).size)
    }

    @Test
    fun `impossible satellite count stays in diagnostics but never enters screened tracks`() {
        session()
        TestFiles.writeString(refs, ref("00.000") + "\n" + ref("00.500"))
        val valid = pos("00.000")
        val impossible = pos("00.500", ns = 256)
        val result = replay(valid, impossible, format = RtklibFileFormat.POS_ONLY)
        assertTrue(result.success, result.message)
        assertEquals(1L, result.screenedPoints)
        assertTrue(TestFiles.readString(dir.resolve("$prefix.pos")).contains(impossible))
        assertFalse(TestFiles.readString(dir.resolve("$prefix-screened.pos")).contains(impossible))
        assertTrue(TestFiles.readString(dir.resolve("$prefix-decisions.csv")).contains("invalid_solution"))
        assertEquals(1, DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(gpx.toFile())
            .getElementsByTagName("trkpt").length)
    }

    @Test
    fun `invalid first row leaves same epoch receiver evidence for the valid row`() {
        session()
        val validRef = ref("00.000")
        for (referenceCount in 1..2) {
            TestFiles.writeString(refs, List(referenceCount) { validRef }.joinToString("\n"))
            val result = replay(pos("00.000", ns = 256), pos("00.000"), format = RtklibFileFormat.POS_ONLY)
            assertTrue(result.success, result.message)
            assertEquals(if (referenceCount == 1) 1L else 0L, result.screenedPoints)
            assertEquals(referenceCount == 1, Files.exists(gpx))
        }
    }

    @Test
    fun `screened replay reads verified packed observations and corrections without expanding the session`() {
        session()
        val metadata = dir.resolve("session.json")
        TestFiles.writeString(metadata, TestFiles.readString(metadata).dropLast(1) +
            ""","stopReason":"USER","stopOutcome":"FINALIZED"}""")
        val receiver = (10..59).joinToString("\n") { ref("$it.000") }
        TestFiles.writeString(refs, receiver)
        val mirror = dir.resolve("correction-input.rtcm3")
        val raw = Files.copy(mirror, dir.resolve("correction-input.raw"))
        val pack = dir.resolve(CompactSessionExports.PACK)
        for (storage in listOf(ExportStorage.STANDARD, ExportStorage.ESSENTIAL)) {
            CompactSessionExports.compact(dir, storage)
            val packed = Files.readAllBytes(pack)
            assertFalse(Files.exists(refs))
            assertFalse(Files.exists(mirror))
            val result = replay(pos("10.000"), pos("11.000"))
            assertTrue(result.success, result.message)
            assertEquals(2L, result.screenedPoints)
            assertEquals(raw, request!!.correctionRtcm3)
            assertFalse(Files.exists(refs))
            assertFalse(Files.exists(mirror))
            assertContentEquals(packed, Files.readAllBytes(pack))

            val previous = Files.readAllBytes(gpx)
            // Corrupt the central directory CRC, retaining a readable deflate stream.
            val corrupt = packed.clone()
            val central = (0..corrupt.size - 4).first {
                corrupt[it] == 0x50.toByte() && corrupt[it + 1] == 0x4b.toByte() &&
                    corrupt[it + 2] == 1.toByte() && corrupt[it + 3] == 2.toByte()
            }
            corrupt[central + 16] = (corrupt[central + 16].toInt() xor 1).toByte()
            Files.write(pack, corrupt)
            assertFalse(replay(pos("12.000")).success)
            assertContentEquals(previous, Files.readAllBytes(gpx))
            assertContentEquals(corrupt, Files.readAllBytes(pack))
            Files.write(pack, packed)
            CompactSessionExports.restore(dir)
            assertEquals(receiver, TestFiles.readString(refs))
            assertEquals("corrections", TestFiles.readString(mirror))
        }
    }

    @Test
    fun `rebuilding missing BESTNAVB JSON cannot turn a missing reference into live evidence`() {
        session()
        val frame = um980ReplayFrame(2118, 120) {
            putShort(10, 2445.toShort())
            putInt(12, 565_218_000) // 2026-11-21T13:00:00Z
            putInt(24 + 4, 50) // NARROW_INT
            putDouble(24 + 8, 49.0)
            putDouble(24 + 16, 16.0)
            putFloat(24 + 56, 2.0f)
        }
        Files.write(dir.resolve("receiver-rx.raw"), frame)
        val candidate = pos("00.000")
        assertEquals(0L, replay(candidate).screenedPoints)
        assertEquals(1, SessionExportRecovery.rebuildMissing(dir))
        val row = org.json.JSONObject(TestFiles.readString(refs))
        assertEquals("BESTNAVB", row.getString("source"))
        assertEquals("2026-11-21T13:00:00Z", row.getString("utcTime"))
        assertEquals(0L, replay(candidate).screenedPoints)
        assertFalse(Files.exists(gpx))
        assertTrue(row.getBoolean("replayed"))
        assertContentEquals(frame, Files.readAllBytes(dir.resolve("receiver-rx.raw")))
        row.remove("replayed")
        TestFiles.writeString(refs, row.toString())
        assertEquals(1L, replay(candidate).screenedPoints)
    }

    @Test
    fun `missing receiver evidence cannot create a track`() {
        session()
        assertTrue(replay(pos("01.000")).success)
        assertFalse(Files.exists(gpx))
        assertTrue(Files.exists(dir.resolve("$prefix.pos")))
    }

    @Test
    fun `screened replay needs completed writer-free session and excludes maintenance`() {
        session()
        val metadata = dir.resolve("session.json")
        val good = TestFiles.readString(metadata)
        TestFiles.writeString(metadata, good.replace("stoppedAt", "ignored"))
        assertFalse(replay(pos("01.000")).success)
        TestFiles.writeString(metadata, good.dropLast(1) + ""","stopOutcome":"CLOSE_FAILED"}""")
        assertFalse(replay(pos("01.000")).success)
        TestFiles.writeString(metadata, good)
        ActiveRecordingSessionRegistry.retainWriter(dir.toString()).use {
            assertFalse(replay(pos("01.000")).success)
        }
        ActiveRecordingSessionRegistry.withDestructiveOperation(dir.toString(), "archive") {
            assertFalse(replay(pos("01.000")).success)
        }
        assertEquals(null, request)
        assertTrue(replay(pos("01.000")).success)
    }

    @Test
    fun `bad rows and conflicting reports cannot bridge a track or destroy diagnostics`() {
        session()
        val times = listOf("00.000", "00.500", "01.000", "01.500", "02.000")
        TestFiles.writeString(refs, times.joinToString("\n") {
            if (it == "01.500") ref(it) + "\n" + ref(it, "NARROW_FLOAT") else ref(it)
        })
        val result = replay(pos("00.000"), "not a position", pos("00.500"), pos("01.000", sd = "bad"),
            pos("01.500"), pos("02.000"))
        assertTrue(result.success, result.message)
        assertEquals(3L, result.screenedPoints)
        assertEquals(7, Files.readAllLines(dir.resolve("$prefix-decisions.csv")).size)
        assertTrue(TestFiles.readString(dir.resolve("$prefix.pos")).contains("not a position"))
        assertEquals(3, DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(gpx.toFile()).getElementsByTagName("trkseg").length)
    }

    @Test
    fun `a late conflicting report invalidates earlier matches even after the last candidate`() {
        session()
        TestFiles.writeString(refs, listOf(ref("00.000"), ref("00.500"), ref("00.000", "NARROW_FLOAT")).joinToString("\n"))
        val result = replay(pos("00.000"))
        assertTrue(result.success, result.message)
        assertEquals(0L, result.screenedPoints)
        assertFalse(Files.exists(gpx))
        assertTrue(TestFiles.readString(dir.resolve("$prefix.pos")).contains(pos("00.000")))
        assertTrue(TestFiles.readString(dir.resolve("$prefix-decisions.csv")).contains("unordered_reference"))
    }

    @Test
    fun `reject non UM980 and static replay before invoking native solver`() {
        session(driver = "ublox-m8t")
        assertFalse(replay(pos("01.000")).success)
        session(preset = "TEMPORARY_BASE_STATIC_RTK")
        assertFalse(replay(pos("01.000")).success)
        assertEquals(null, request)
    }
}
