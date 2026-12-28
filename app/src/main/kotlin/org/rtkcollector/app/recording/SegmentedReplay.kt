package org.rtkcollector.app.recording

import java.io.BufferedReader
import java.io.OutputStream
import java.io.RandomAccessFile
import java.io.Writer
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import org.rtkcollector.core.correction.Rtcm3Extractor
import org.rtkcollector.core.correction.Rtcm3Frame
import org.rtkcollector.core.correction.Rtcm3ReferenceStationParser
import org.rtkcollector.core.session.CorrectionSpan
import org.rtkcollector.core.session.FrameRange
import org.rtkcollector.core.session.SegmentDecision
import org.rtkcollector.receiver.ublox.UbloxStreamParser
import org.rtkcollector.receiver.unicore.Um980BinaryParser
import org.rtkcollector.receiver.unicore.Um980StreamParser

internal const val MAX_REPLAY_RECORD_CHARS = 8192

internal fun readBoundedReplayLine(input: BufferedReader): String? {
    val line = StringBuilder(128)
    while (true) {
        val next = input.read()
        when (next) {
            -1 -> return line.toString().takeIf { it.isNotEmpty() }
            '\n'.code -> return line.toString()
            '\r'.code -> {
                input.mark(1)
                if (input.read() != '\n'.code) input.reset()
                return line.toString()
            }
        }
        check(line.length < MAX_REPLAY_RECORD_CHARS) { "RTKLIB output record is too large." }
        line.append(next.toChar())
    }
}

internal object SegmentedReplay {
    private const val CHUNK = 16 * 1024
    private const val MAX_RTCM_FRAME = 1029

    fun stageBase(raw: Path, span: CorrectionSpan, output: OutputStream): Boolean {
        val admission = span.decision as? SegmentDecision.Admit ?: error("Only admitted spans can be replayed.")
        var hasReference = false
        fun write(bytes: ByteArray, offset: Int, size: Int) {
            val type = ((bytes[offset + 3].toInt() and 255) shl 4) or ((bytes[offset + 4].toInt() and 255) ushr 4)
            if (!hasReference && type in 1005..1006) {
                hasReference = Rtcm3ReferenceStationParser.parse(
                    Rtcm3Frame(bytes.copyOfRange(offset, offset + size), size - 6, type, crcValid = true),
                )?.let { it.ecefXM != 0.0 || it.ecefYM != 0.0 || it.ecefZM != 0.0 } == true
            }
            output.write(bytes, offset, size)
        }
        RandomAccessFile(raw.toFile(), "r").use { input ->
            for (range in admission.probeRanges.take(span.liveExtent?.probeFrames ?: admission.probeRanges.size)) {
                notCancelled()
                val count = range.endExclusive - range.start
                check(count in 8..MAX_RTCM_FRAME.toLong()) { "Invalid admitted frame range." }
                val frame = ByteArray(count.toInt())
                input.seek(range.start)
                input.readFully(frame)
                check(isCompleteRtcm(frame, 0, frame.size)) { "Admitted correction frame changed." }
                write(frame, 0, frame.size)
            }
            input.seek(admission.resumeAt)
            var unread = (span.liveExtent?.suffixEnd ?: span.end.correctionEnd) - admission.resumeAt
            val chunk = ByteArray(CHUNK + MAX_RTCM_FRAME)
            var retained = 0
            while (unread > 0) {
                notCancelled()
                val count = minOf(unread, CHUNK.toLong()).toInt()
                input.readFully(chunk, retained, count)
                unread -= count
                val end = retained + count
                var at = 0
                while (at < end) {
                    if (chunk[at] != 0xd3.toByte()) { at++; continue }
                    if (end - at < 3) break
                    if (chunk[at + 1].toInt() and 0xfc != 0) { at++; continue }
                    val payload = ((chunk[at + 1].toInt() and 3) shl 8) or (chunk[at + 2].toInt() and 255)
                    if (payload < 2) { at++; continue }
                    val size = payload + 6
                    if (end - at < size) {
                        if (unread != 0L) break
                        at++
                        continue
                    }
                    if (!isCompleteRtcm(chunk, at, size)) { at++; continue }
                    write(chunk, at, size)
                    at += size
                }
                retained = end - at
                chunk.copyInto(chunk, 0, at, end)
            }
        }
        return hasReference
    }

    private fun isCompleteRtcm(bytes: ByteArray, offset: Int, size: Int): Boolean {
        if (size < 8 || bytes[offset] != 0xd3.toByte() || bytes[offset + 1].toInt() and 0xfc != 0 ||
            (((bytes[offset + 1].toInt() and 3) shl 8) or (bytes[offset + 2].toInt() and 255)) != size - 6) return false
        val frame = if (offset == 0 && size == bytes.size) bytes else bytes.copyOfRange(offset, offset + size)
        val crcStart = size - 3
        val expected = ((frame[crcStart].toInt() and 255) shl 16) or
            ((frame[crcStart + 1].toInt() and 255) shl 8) or (frame[crcStart + 2].toInt() and 255)
        return Rtcm3Extractor.crc24q(frame, crcStart) == expected
    }

    data class RoverFrame(val range: FrameRange, val bytes: ByteArray, val observation: Boolean)

    data class RoverStaging(val observations: List<Path?>, val navigation: Path, val crossingObservations: Long)

    fun stageRover(raw: Path, format: String, spans: List<CorrectionSpan>, scratch: Path): RoverStaging {
        require(spans.all { it.decision is SegmentDecision.Admit })
        val paths = MutableList<Path?>(spans.size) { null }
        val navPath = scratch.resolve("navigation.raw")
        var index = 0
        var active: OutputStream? = null
        var crossing = 0L
        try {
            Files.newOutputStream(navPath).buffered().use { nav ->
                scanRover(raw, format) { frame ->
                    if (!frame.observation) {
                        nav.write(frame.bytes)
                    } else {
                        while (index < spans.size && frame.range.start >= spans[index].end.rxEnd) {
                            active?.close()
                            active = null
                            index++
                        }
                        val span = spans.getOrNull(index)
                        if (span != null && frame.range.endExclusive > span.decisionAt.rxEnd) {
                            if (frame.range.start < span.decisionAt.rxEnd || frame.range.endExclusive > span.end.rxEnd) {
                                crossing++
                            } else {
                                val sink = active ?: scratch.resolve("rover-${span.generation}.raw").let { path ->
                                    Files.newOutputStream(path).buffered().also { active = it; paths[index] = path }
                                }
                                sink.write(frame.bytes)
                            }
                        }
                    }
                }
            }
        } finally {
            active?.close()
        }
        return RoverStaging(paths, navPath, crossing)
    }

    /** One previous epoch and one bounded group of NMEA sentences, regardless of session length. */
    class Merger(private val output: Writer, private val nmea: Boolean) {
        private data class GsvPage(val total: Int, val number: Int, val visible: Int)
        private var previous: LocalDateTime? = null
        var epochs: Long = 0
            private set

        fun append(source: Path, onEpoch: ((Long) -> Unit)? = null, onFirstEpoch: (() -> Unit)? = null) {
            var group = mutableListOf<String>()
            val headers = mutableListOf<String>()
            val gsv = mutableMapOf<Pair<String, Int?>, GsvPage>()
            var pending: LocalDateTime? = null
            var gga = false
            var scale: String? = null
            var emitted = false
            var previousInSpan: LocalDateTime? = null
            fun emit() {
                val epoch = pending ?: return
                check(!nmea || gga) { "RTKLIB NMEA epoch has no matching GGA position." }
                check(gsv.values.all { it.number == it.total }) { "Incomplete RTKLIB NMEA GSV sequence." }
                onEpoch?.invoke(epoch.toInstant(ZoneOffset.UTC).toEpochMilli())
                val last = previous
                check(previousInSpan?.let { epoch > it } != false) { "RTKLIB emitted duplicate or unordered epochs within a segment." }
                previousInSpan = epoch
                check(last == null || epoch >= last) { "RTKLIB segment epochs are out of chronological order." }
                if (epoch != last) {
                    if (!emitted) onFirstEpoch?.invoke()
                    if (epochs == 0L) headers.forEach { output.write(it); output.write("\n") }
                    group.forEach { output.write(it); output.write("\n") }
                    epochs++
                    previous = epoch
                    emitted = true
                }
                group = mutableListOf()
                gsv.clear()
                gga = false
            }
            Files.newBufferedReader(source).use { input ->
                while (true) {
                    notCancelled()
                    val line = readBoundedReplayLine(input) ?: break
                    if (line.isBlank()) continue
                    if (!nmea && line.startsWith('%')) {
                        check(pending == null && headers.size < 256) { "Unexpected RTKLIB POS header." }
                        posHeader.find(line)?.groupValues?.get(1)?.let { declared ->
                            check(scale == null || scale == declared) { "Mixed RTKLIB POS time scales." }
                            scale = declared
                        }
                        headers.add(line)
                        continue
                    }
                    if (nmea) {
                        val fields = checkedSentence(line)
                        when (fields[0].takeLast(3)) {
                            "RMC" -> {
                                emit()
                                pending = parseRmc(fields)
                            }
                            "GGA" -> {
                                val epoch = checkNotNull(pending) { "GGA precedes a dated RTKLIB RMC record." }
                                check(!gga && fields.size >= 15 && parseTime(fields[1]) == epoch.toLocalTime() &&
                                    validCoordinates(fields, 2) && fields[6].toIntOrNull()?.let { it in 1..8 } == true &&
                                    fields[7].toIntOrNull()?.let { it in 1..255 } == true &&
                                    fields[9].toDoubleOrNull()?.isFinite() == true && fields[10] == "M") {
                                    "Invalid RTKLIB NMEA GGA position."
                                }
                                gga = true
                            }
                            "GSA" -> check(pending != null && validGsa(fields)) { "Invalid RTKLIB NMEA GSA sentence." }
                            "GSV" -> {
                                check(pending != null && validGsv(fields)) { "Invalid RTKLIB NMEA GSV sentence." }
                                val signal = if ((fields.size - 4) % 4 == 1) fields.last().toInt() else null
                                val key = fields[0] to signal
                                val page = GsvPage(fields[1].toInt(), fields[2].toInt(), fields[3].toInt())
                                val prior = gsv[key]
                                check(if (prior == null) page.number == 1 else
                                    prior.number < prior.total && page == prior.copy(number = prior.number + 1)) {
                                    "Discontinuous RTKLIB NMEA GSV sequence."
                                }
                                gsv[key] = page
                            }
                            else -> error("Unexpected RTKLIB NMEA sentence type.")
                        }
                        check(group.size < 64) { "Too many sentences in an RTKLIB NMEA epoch." }
                        group.add(line)
                        continue
                    }
                    emit()
                    pending = parsePos(line, scale)
                    group.add(line)
                }
                emit()
            }
        }

        private fun validGsa(fields: List<String>): Boolean =
            fields.size in 18..19 && fields[1] in setOf("A", "M") && within(fields[2], 1..3) &&
                fields.subList(3, 15).all { it.isEmpty() || within(it, 1..999) } &&
                fields.subList(15, 18).all { it.isEmpty() || it.toDoubleOrNull()?.let { dop -> dop.isFinite() && dop >= 0.0 } == true } &&
                (fields.size == 18 || within(fields[18], 0..9))

        private fun validGsv(fields: List<String>): Boolean {
            if (fields.size < 4) return false
            val total = fields[1].toIntOrNull()?.takeIf { it in 1..99 } ?: return false
            val number = fields[2].toIntOrNull()?.takeIf { it in 1..total } ?: return false
            val visible = fields[3].toIntOrNull()?.takeIf { it in 0..999 } ?: return false
            if (total != maxOf(1, (visible + 3) / 4)) return false
            val dataSize = fields.size - 4
            if (dataSize % 4 !in 0..1 || dataSize / 4 > 4) return false
            if (dataSize % 4 == 1 && !within(fields.last(), 0..99)) return false
            val records = minOf(4, maxOf(0, visible - (number - 1) * 4))
            if (records > dataSize / 4) return false
            return (0 until dataSize / 4).all { index ->
                val offset = 4 + index * 4
                if (index >= records) fields.subList(offset, offset + 4).all(String::isEmpty)
                else within(fields[offset], 1..999) &&
                    within(fields[offset + 1], 0..90) && within(fields[offset + 2], 0..360) &&
                    (fields[offset + 3].isEmpty() || within(fields[offset + 3], 0..99))
            }
        }

        private fun within(value: String, allowed: IntRange): Boolean =
            value.toIntOrNull()?.let { it in allowed } == true

        private fun parsePos(line: String, scale: String?): LocalDateTime {
            val fields = line.trim().split(whitespace)
            check(fields.size == 15 && fields[2].toDoubleOrNull()?.let { it in -90.0..90.0 } == true &&
                fields[3].toDoubleOrNull()?.let { it in -180.0..180.0 } == true &&
                fields[5].toIntOrNull()?.let { it in 1..7 } == true &&
                fields[6].toIntOrNull()?.let { it in 1..255 } == true &&
                (listOf(fields[4]) + fields.drop(7)).all { it.toDoubleOrNull()?.isFinite() == true }) {
                "Incomplete or invalid RTKLIB POS position."
            }
            val epoch = LocalDateTime.parse("${fields[0]} ${fields[1]}", posClock)
            return when (scale) {
                "UTC" -> epoch
                "GPST" -> gpsToUtc(epoch)
                else -> error("RTKLIB POS does not declare GPST or UTC.")
            }
        }

        private fun parseRmc(fields: List<String>): LocalDateTime {
            val date = fields.getOrNull(9).orEmpty()
            check(fields.size >= 13 && fields[2] == "A" && validCoordinates(fields, 3) &&
                date.length == 6 && date.all(Char::isDigit)) {
                "Invalid RTKLIB NMEA RMC position."
            }
            val year = date.substring(4).toInt().let { if (it >= 80) 1900 + it else 2000 + it }
            return LocalDate.of(year, date.substring(2, 4).toInt(), date.take(2).toInt()).atTime(parseTime(fields[1]))
        }

        private fun checkedSentence(line: String): List<String> {
            val star = line.lastIndexOf('*')
            check(star == line.length - 3 && star > 6 && line.startsWith('$') && line[6] == ',') {
                "Truncated RTKLIB NMEA sentence."
            }
            val body = line.substring(1, star)
            val checksum = body.fold(0) { crc, char -> crc xor char.code }
            check(body.all { it.code in 32..126 } && checksum == line.substring(star + 1).toIntOrNull(16)) {
                "RTKLIB NMEA checksum mismatch."
            }
            return body.split(',')
        }

        private fun validCoordinates(fields: List<String>, at: Int): Boolean {
            fun degrees(value: String, maximum: Int): Boolean {
                val encoded = value.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return false
                val deg = (encoded / 100).toInt()
                val minutes = encoded - deg * 100
                return deg <= maximum && minutes in 0.0..<60.0 && (deg < maximum || minutes == 0.0)
            }
            return degrees(fields[at], 90) && fields[at + 1] in setOf("N", "S") &&
                degrees(fields[at + 2], 180) && fields[at + 3] in setOf("E", "W")
        }

        private fun parseTime(time: String): java.time.LocalTime {
            check(nmeaClock.matches(time)) { "Invalid RTKLIB NMEA clock." }
            return java.time.LocalTime.of(time.take(2).toInt(), time.substring(2, 4).toInt(),
                time.substring(4, 6).toInt(), time.takeLast(2).toInt() * 10_000_000)
        }
    }

    private val posHeader = Regex("^%\\s+(GPST|UTC)\\s+latitude(?:\\(deg\\))?\\s")
    private val whitespace = Regex("\\s+")
    private val nmeaClock = Regex("[0-9]{6}\\.[0-9]{2}")
    private val posClock = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm:ss.SSS", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)

    // Effective UTC dates in the RTKLIB-EX snapshot's built-in GPS leap table.
    private val leapUtc = listOf("1981-07-01", "1982-07-01", "1983-07-01", "1985-07-01", "1988-01-01",
        "1990-01-01", "1991-01-01", "1992-07-01", "1993-07-01", "1994-07-01", "1996-01-01", "1997-07-01",
        "1999-01-01", "2006-01-01", "2009-01-01", "2012-07-01", "2015-07-01", "2017-01-01")
        .map { LocalDate.parse(it).atStartOfDay() }

    private fun gpsToUtc(gpst: LocalDateTime): LocalDateTime {
        for (index in leapUtc.indices.reversed()) {
            val utc = gpst.minusSeconds(index + 1L)
            if (utc >= leapUtc[index]) return utc
        }
        return gpst
    }

    /** Parse across read boundaries, then assign measurements by the full wire-frame extent. */
    fun scanRover(raw: Path, format: String, onFrame: (RoverFrame) -> Unit) {
        val ubx = if (format == "UBX_RXM_RAWX_SFRBX") UbloxStreamParser() else null
        val unicore = when (format) {
            "UNICORE_OBSVMB", "UNICORE_OBSVMCMPB" -> Um980StreamParser()
            "UBX_RXM_RAWX_SFRBX" -> null
            else -> error("Unsupported receiver format for segmented replay.")
        }
        fun emit(start: Long, bytes: ByteArray, observation: Boolean) =
            onFrame(RoverFrame(FrameRange(start, Math.addExact(start, bytes.size.toLong())), bytes, observation))
        fun unicoreFrame(at: Long, bytes: ByteArray) {
            when (Um980BinaryParser.messageId(bytes)) {
                12, 138 -> emit(at, bytes, true) // OBSVMB and OBSVMCMPB
                106, 107, 108, 109, 110, 112, 2999 -> emit(at, bytes, false)
            }
        }
        Files.newInputStream(raw).buffered().use { input ->
            val chunk = ByteArray(CHUNK)
            var at = 0L
            while (true) {
                notCancelled()
                val count = input.read(chunk)
                if (count < 0) break
                val bytes = if (count == chunk.size) chunk else chunk.copyOf(count)
                ubx?.accept(bytes)?.forEach { record ->
                    if (record.kind == "ubx" && record.bytes[2] == 2.toByte()) {
                        when (record.bytes[3].toInt() and 255) {
                            0x10, 0x15 -> emit(at + record.startInInput, record.bytes, true) // RAW, RAWX
                            0x11, 0x13 -> emit(at + record.startInInput, record.bytes, false) // SFRB, SFRBX
                        }
                    }
                }
                unicore?.accept(bytes)?.forEach { record ->
                    if (record.kind == "unicore_binary") unicoreFrame(at + record.startInInput, record.bytes)
                }
                at = Math.addExact(at, count.toLong())
            }
            unicore?.finish()?.forEach { record ->
                if (record.kind == "unicore_binary") unicoreFrame(at + record.startInInput, record.bytes)
            }
        }
    }

    private fun notCancelled() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("RTKLIB regeneration cancelled.")
    }
}
