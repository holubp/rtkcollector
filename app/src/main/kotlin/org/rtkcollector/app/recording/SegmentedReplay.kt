package org.rtkcollector.app.recording

import java.io.OutputStream
import java.io.RandomAccessFile
import java.io.Writer
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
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
            for (range in admission.probeRanges) {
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
            var unread = span.end.correctionEnd - admission.resumeAt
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
        private var previous: LocalDateTime? = null
        var epochs: Long = 0
            private set

        fun append(source: Path, onFirstEpoch: (() -> Unit)? = null) {
            var group = mutableListOf<String>()
            var pending: LocalDateTime? = null
            var emitted = false
            var previousInSpan: LocalDateTime? = null
            fun emit() {
                val epoch = pending ?: return
                val last = previous
                check(previousInSpan?.let { epoch > it } != false) { "RTKLIB emitted duplicate or unordered epochs within a segment." }
                previousInSpan = epoch
                check(last == null || epoch >= last) { "RTKLIB segment epochs are out of chronological order." }
                if (epoch != last) {
                    if (!emitted) onFirstEpoch?.invoke()
                    group.forEach { output.write(it); output.write("\n") }
                    epochs++
                    previous = epoch
                    emitted = true
                }
                group = mutableListOf()
            }
            Files.newBufferedReader(source).useLines { lines ->
                for (line in lines) {
                    notCancelled()
                    check(line.length <= 8192) { "RTKLIB output record is too large." }
                    if (line.isBlank()) continue
                    if (!nmea && line.startsWith('%')) {
                        if (epochs == 0L) { output.write(line); output.write("\n") }
                        continue
                    }
                    if (nmea && !(line.startsWith('$') && line.getOrNull(6) == ',' &&
                            line.substring(3, 6) == "RMC")) {
                        check(pending != null && group.size < 64 && line.startsWith('$')) {
                            "RTKLIB NMEA sentence has no bounded dated epoch."
                        }
                        group.add(line)
                        continue
                    }
                    emit()
                    pending = if (nmea) parseRmc(line) else LocalDateTime.parse(line.trim().take(23), posClock)
                    group.add(line)
                }
                emit()
            }
        }

        private fun parseRmc(line: String): LocalDateTime {
            val fields = line.split(',')
            val date = fields.getOrNull(9).orEmpty()
            val time = fields.getOrNull(1).orEmpty()
            check(date.length == 6 && date.all(Char::isDigit) && time.length in 6..16) {
                "RTKLIB NMEA record has no usable date and time."
            }
            val parts = time.split('.', limit = 2)
            check(parts[0].length == 6 && parts[0].all(Char::isDigit) &&
                parts.getOrNull(1)?.all(Char::isDigit) != false) { "Invalid RTKLIB NMEA epoch." }
            val year = date.substring(4).toInt().let { if (it >= 80) 1900 + it else 2000 + it }
            return LocalDateTime.of(year, date.substring(2, 4).toInt(), date.take(2).toInt(),
                time.take(2).toInt(), time.substring(2, 4).toInt(), time.substring(4, 6).toInt(),
                (parts.getOrNull(1) ?: "").padEnd(9, '0').take(9).toInt())
        }
    }

    private val posClock = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm:ss.SSS", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)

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
