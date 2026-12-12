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
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.app.testing.TestFiles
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

    private fun replay(vararg rows: String) = RtklibSessionPostprocessor.postprocessFilesystemSession(
        dir, mode, object : RtklibPostprocessBackend {
            override fun postprocess(request: RtklibPostprocessRequest): RtklibPostprocessResult {
                this@Um980ScreenedReplayTest.request = request
                TestFiles.writeString(request.outputNmea, "complete nmea")
                TestFiles.writeString(request.outputPos, "%  UTC   latitude(deg)\n" + rows.joinToString("\n"))
                return RtklibPostprocessResult.success()
            }
        },
    )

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
        assertEquals("complete nmea", TestFiles.readString(dir.resolve("$prefix.nmea")))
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
        assertFalse(replay().success) // header only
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
