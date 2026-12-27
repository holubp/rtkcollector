package org.rtkcollector.app.recording

import java.io.BufferedReader
import java.io.Writer
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONException
import org.json.JSONObject
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.app.sessions.assessSessionCompletion
import org.rtkcollector.core.rtklib.RtklibPostprocessBackend
import org.rtkcollector.core.rtklib.RtklibPostprocessMode
import org.rtkcollector.core.rtklib.RtklibPostprocessRequest
import org.rtkcollector.core.rtklib.RtklibProgressListener
import org.rtkcollector.core.rtklib.RtklibPostprocessResult
import org.rtkcollector.core.rtklib.RtklibFileFormat
import org.rtkcollector.core.rtklib.RtklibPreset
import org.rtkcollector.core.session.SessionArtifactFile

object RtklibSessionPostprocessor {
    private val stages = listOf("Converting rover", "Converting corrections",
        "POS forward", "POS backward", "NMEA forward", "NMEA backward")

    // RTKLIB postpos uses process-global state and repeated runs share staging paths.
    @JvmOverloads
    @Synchronized
    fun postprocessFilesystemSession(
        sessionDirectory: Path,
        mode: RtklibPostprocessMode,
        backend: RtklibPostprocessBackend,
        onProgress: ((String, Int?) -> Unit)? = null,
    ): RtklibPostprocessResult = postprocessFilesystemSession(sessionDirectory, mode, backend, RtklibFileFormat.BOTH, onProgress)

    @Synchronized
    fun postprocessFilesystemSession(
        sessionDirectory: Path,
        mode: RtklibPostprocessMode,
        backend: RtklibPostprocessBackend,
        format: RtklibFileFormat,
        onProgress: ((String, Int?) -> Unit)? = null,
    ): RtklibPostprocessResult = try {
        ActiveRecordingSessionRegistry.withDestructiveOperation(sessionDirectory.toString(), "regenerate RTKLIB for") {
            postprocessLocked(sessionDirectory, mode, backend, format, onProgress)
        }
    } catch (error: IllegalArgumentException) {
        RtklibPostprocessResult.failed(error.message ?: "Session is not available for replay.")
    }

    private fun postprocessLocked(
        sessionDirectory: Path,
        mode: RtklibPostprocessMode,
        backend: RtklibPostprocessBackend,
        format: RtklibFileFormat,
        onProgress: ((String, Int?) -> Unit)?,
    ): RtklibPostprocessResult {
        fun report(phase: String, percent: Int? = null) {
            try {
                onProgress?.invoke(phase, percent)
            } catch (_: Exception) {
                // A detached observer must not abort a native pass or publication.
            }
        }
        report("Checking inputs")
        if (!Files.isDirectory(sessionDirectory)) {
            return RtklibPostprocessResult.failed("RTKLIB postprocess requires a session directory: $sessionDirectory")
        }
        val metadata = sessionMetadata(sessionDirectory).getOrElse { error ->
            return RtklibPostprocessResult.failed(error.message ?: "session.json could not be read.")
        }
        metadata.replayBlockReason?.let { return RtklibPostprocessResult.failed(it) }
        val indexed = runCatching { verifyIndexedCorrection(sessionDirectory) }.getOrElse { failure ->
            return RtklibPostprocessResult.failed(failure.message ?: "Correction source boundaries could not be verified.")
        }
        if (indexed != null) {
            return RtklibPostprocessResult.failed("This session requires independent replay of each correction segment.")
        }
        val receiverRxRaw = sessionDirectory.resolve(SessionArtifactFile.RECEIVER_RX_RAW.fileName)
        if (!Files.isRegularFile(receiverRxRaw) || Files.size(receiverRxRaw) <= 0L) {
            return RtklibPostprocessResult.failed("${SessionArtifactFile.RECEIVER_RX_RAW.fileName} is required for RTKLIB postprocessing.")
        }
        val correctionRtcm3 = runCatching { CompactSessionExports.correctionSource(sessionDirectory) }.getOrElse {
            return RtklibPostprocessResult.failed(it.message ?: "Correction input failed verification.")
        }
        if (!Files.isRegularFile(correctionRtcm3) || Files.size(correctionRtcm3) <= 0L) {
            return RtklibPostprocessResult.failed("${SessionArtifactFile.CORRECTION_INPUT_RTCM3.fileName} is required for RTKLIB postprocessing.")
        }

        val roverFormat = metadata.roverFormat ?: roverFormatFor(metadata.receiverFamily)
            ?: return RtklibPostprocessResult.failed("Unsupported RTKLIB receiver family: ${metadata.receiverFamily ?: "unknown"}")
        val outputNmea = sessionDirectory.resolve(mode.outputNmeaFile.fileName)
        val outputPos = sessionDirectory.resolve(mode.outputPosFile.fileName)
        val screened = mode == RtklibPostprocessMode.UM980_SCREENED
        if (screened && (!canScreen(metadata.receiverFamily, metadata.completion) || !metadata.isRover)) {
            return RtklibPostprocessResult.failed("Screened replay requires a completed UM980 kinematic rover session.")
        }
        val outputs = linkedMapOf<Path, Path?>()
        val scratch = mutableListOf<Path>()
        fun scratchOutput(suffix: String): Path =
            Files.createTempFile(sessionDirectory, ".rtklib-private-", suffix).also { scratch.add(it) }
        fun requireNotCancelled() {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("RTKLIB regeneration cancelled.")
        }
        fun stage(target: Path): Path {
            val tmp = target.resolveSibling("${target.fileName}.tmp")
            Files.deleteIfExists(tmp)
            outputs[target] = tmp
            return tmp
        }
        try {
            requireNotCancelled()
            val temporaryNmea = if (format.nmea) stage(outputNmea) else scratchOutput(".nmea")
            val temporaryPos = if (format.pos) stage(outputPos) else scratchOutput(".pos")
            val result = backend.postprocess(
                RtklibPostprocessRequest(
                    preset = metadata.preset,
                    roverFormat = roverFormat,
                    frequencyCount = if (screened) 3 else metadata.frequencyCount,
                    mode = mode,
                    receiverRxRaw = receiverRxRaw,
                    correctionRtcm3 = correctionRtcm3,
                    outputNmea = temporaryNmea,
                    outputPos = temporaryPos,
                    writeNmea = format.nmea,
                    writePos = format.pos || screened,
                    progress = if (onProgress == null) null else RtklibProgressListener { stage, value ->
                        stages.getOrNull(stage)?.let { report(it, value.takeIf { it in 0..100 }) }
                    },
                ),
            )
            requireNotCancelled()
            if (!result.success) return result
            check(!format.nmea || (Files.isRegularFile(temporaryNmea) && Files.size(temporaryNmea) > 0)) {
                "RTKLIB postprocess produced no NMEA output."
            }
            check(!(format.pos || screened) || (Files.isRegularFile(temporaryPos) && Files.size(temporaryPos) > 0)) {
                "RTKLIB postprocess produced no POS output."
            }
            if (!screened) {
                report("Saving outputs")
                requireNotCancelled()
                return publishOutputs(outputs)
            }

            report("Screening positions")
            val pos = sessionDirectory.resolve(SessionArtifactFile.UM980_SCREENED_POS.fileName)
            val gpx = sessionDirectory.resolve(SessionArtifactFile.UM980_SCREENED_GPX.fileName)
            val screenedPos = if (format.pos) stage(pos) else scratchOutput(".pos")
            val count = Um980TrackScreen.write(
                temporaryPos,
                sessionDirectory,
                screenedPos,
                stage(gpx),
                stage(sessionDirectory.resolve(SessionArtifactFile.UM980_SCREEN_DECISIONS.fileName)),
            )
            if (count == 0L) {
                // A successful empty run must retire tracks from earlier runs.
                for (target in if (format.pos) listOf(pos, gpx) else listOf(gpx)) {
                    Files.deleteIfExists(outputs.getValue(target)!!)
                    outputs[target] = null
                }
            }
            report("Saving outputs")
            requireNotCancelled()
            val published = publishOutputs(outputs)
            return if (published.success) published.copy(screenedPoints = count) else published
        } catch (error: Throwable) {
            return RtklibPostprocessResult.failed(error.message ?: "RTKLIB postprocess failed.")
        } finally {
            (outputs.values.filterNotNull() + scratch).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    internal fun canScreen(driver: String?, completion: String?): Boolean =
        driver?.contains("um980", ignoreCase = true) == true &&
            (completion == "FINALIZED" || completion == "LEGACY_STOPPED")

    // A null source means retire the old artifact in the same rollback group.
    internal fun publishOutputs(
        outputs: Map<Path, Path?>,
        fileOperations: PublicationFileOperations = NioPublicationFileOperations,
    ): RtklibPostprocessResult {
        val backups = linkedMapOf<Path, Path>()
        val published = mutableListOf<Path>()
        try {
            for (target in outputs.keys) {
                val backup = target.resolveSibling("${target.fileName}.bak")
                if (fileOperations.exists(target)) {
                    fileOperations.move(target, backup)
                    backups[target] = backup
                } else if (fileOperations.exists(backup)) {
                    backups[target] = backup
                }
            }
            for ((target, source) in outputs) {
                if (source == null) continue
                fileOperations.move(source, target)
                published.add(target)
            }
        } catch (error: Exception) {
            for (target in published) {
                if (target !in backups) runCatching { fileOperations.deleteIfExists(target) }
            }
            for ((target, backup) in backups) {
                runCatching { fileOperations.move(backup, target) }.onFailure { error.addSuppressed(it) }
            }
            val recovery = if (error.suppressed.isEmpty()) "" else " Check backup files before retrying."
            return RtklibPostprocessResult.failed((error.message ?: "RTKLIB output publication failed.") + recovery)
        }
        backups.values.forEach { runCatching { fileOperations.deleteIfExists(it) } }
        return RtklibPostprocessResult.success().copy(publishedFiles = published.map { it.fileName.toString() })
    }

    private fun sessionMetadata(sessionDirectory: Path): Result<SessionRtklibMetadata> = runCatching {
        val json = sessionDirectory.resolve(SessionArtifactFile.SESSION_JSON.fileName)
        if (!Files.isRegularFile(json)) return@runCatching SessionRtklibMetadata()
        val parsed = JSONObject(String(Files.readAllBytes(json), StandardCharsets.UTF_8))
        SessionRtklibMetadata(
            completion = assessSessionCompletion(parsed, active = false).state,
            replayBlockReason = org.rtkcollector.app.sessions.declaredRawReplayBlock(parsed),
            receiverFamily = parsed.optString("receiverDriverId").takeIf(String::isNotBlank),
            isRover = parsed.optString("receiverRole", "ROVER") == "ROVER" &&
                parsed.optString("rtklibPreset", "ROVER_KINEMATIC_RTK") == "ROVER_KINEMATIC_RTK",
            roverFormat = parseRoverFormat(parsed.optString("rtklibRoutePlan")),
            preset = parsed.optString("rtklibPreset").takeIf(String::isNotBlank)
                ?.let { runCatching { RtklibPreset.valueOf(it) }.getOrNull() }
                ?: RtklibPreset.ROVER_KINEMATIC_RTK,
            frequencyCount = parsed.optInt("rtklibFrequencyCount", 1).coerceIn(1, 3),
        )
    }.recoverCatching { error ->
        throw IllegalArgumentException("session.json could not be parsed for RTKLIB postprocessing: ${error.message}", error)
    }

    private fun parseRoverFormat(routePlan: String): String? {
        val start = routePlan.indexOf('(')
        val end = routePlan.indexOf(')', startIndex = start + 1)
        return if (start >= 0 && end > start) routePlan.substring(start + 1, end).takeIf(String::isNotBlank) else null
    }

    private fun roverFormatFor(receiverFamily: String?): String? =
        when {
            receiverFamily == null -> null
            receiverFamily.startsWith("ublox", ignoreCase = true) -> "UBX_RXM_RAWX_SFRBX"
            receiverFamily.contains("um980", ignoreCase = true) -> "UNICORE_OBSVMB"
            receiverFamily.contains("unicore", ignoreCase = true) -> "UNICORE_OBSVMB"
            else -> null
        }

    private data class SessionRtklibMetadata(
        val completion: String? = null,
        val replayBlockReason: String? = null,
        val isRover: Boolean = false,
        val receiverFamily: String? = null,
        val roverFormat: String? = null,
        val preset: RtklibPreset = RtklibPreset.ROVER_KINEMATIC_RTK,
        val frequencyCount: Int = 1,
    )
}

internal interface PublicationFileOperations {
    fun exists(path: Path): Boolean
    fun move(source: Path, target: Path)
    fun deleteIfExists(path: Path)
}

private object NioPublicationFileOperations : PublicationFileOperations {
    override fun exists(path: Path): Boolean = Files.exists(path)

    override fun move(source: Path, target: Path) {
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
    }

    override fun deleteIfExists(path: Path) {
        Files.deleteIfExists(path)
    }
}

private val RtklibPostprocessMode.outputNmeaFile: SessionArtifactFile
    get() = when (this) {
        RtklibPostprocessMode.FORWARD -> SessionArtifactFile.RTKLIB_POSTPROCESSED_FORWARD_NMEA
        RtklibPostprocessMode.FORWARD_BACKWARD -> SessionArtifactFile.RTKLIB_POSTPROCESSED_COMBINED_NMEA
        RtklibPostprocessMode.UM980_SCREENED -> SessionArtifactFile.UM980_3F_NMEA
    }

private val RtklibPostprocessMode.outputPosFile: SessionArtifactFile
    get() = when (this) {
        RtklibPostprocessMode.FORWARD -> SessionArtifactFile.RTKLIB_POSTPROCESSED_FORWARD_POS
        RtklibPostprocessMode.FORWARD_BACKWARD -> SessionArtifactFile.RTKLIB_POSTPROCESSED_COMBINED_POS
        RtklibPostprocessMode.UM980_SCREENED -> SessionArtifactFile.UM980_3F_POS
    }

/** Screen the tuned UTC LLH output, never the saved-profile GPST files. */
private object Um980TrackScreen {
    private val timestamp = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm:ss.SSS", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)
    private val space = Regex("\\s+")
    private val maxInterval = Duration.ofMillis(500)

    fun write(pos: Path, sessionDirectory: Path, screened: Path, gpx: Path, decisions: Path): Long {
        fun render(cursor: ReferenceCursor): Long =
            Files.newBufferedReader(pos).use { input ->
                Files.newBufferedWriter(screened).use { kept ->
                    Files.newBufferedWriter(gpx).use { track ->
                        Files.newBufferedWriter(decisions).use { log ->
                            screen(input, cursor, kept, track, log)
                        }
                    }
                }
            }
        return CompactSessionExports.withReceiverSolution(sessionDirectory) { reference ->
            val cursor = ReferenceCursor(reference)
            val count = render(cursor)
            // A delayed conflicting report can invalidate an earlier match.
            // Only rescan POS on disorder, before publishing any results.
            if (cursor.orderedThroughEnd()) count else render(ReferenceCursor(null, ordered = false))
        }
    }

    private fun screen(
        input: BufferedReader,
        references: ReferenceCursor,
        kept: Writer,
        track: Writer,
        log: Writer,
    ): Long {
        track.write("""<?xml version="1.0" encoding="UTF-8"?>
            |<gpx version="1.1" creator="RtkCollector" xmlns="http://www.topografix.com/GPX/1/1"><trk>
            |""".trimMargin())
        log.write("UTC,Q,ns,age_s,sdH_m,receiver,receiver_age_s,horizontal_difference_m,decision\n")
        var count = 0L
        var candidates = 0L
        var utc = false
        var last: Instant? = null
        var segment = false
        for (line in input.lineSequence()) {
            if (line.isBlank()) continue
            if (line.startsWith('%')) {
                if (line.drop(1).trimStart().startsWith("UTC ")) utc = true
                kept.write("$line\n")
                continue
            }
            candidates++
            val fields = line.trim().split(space)
            val time = if (utc && fields.size == 15) {
                try {
                    LocalDateTime.parse(fields[0] + " " + fields[1], timestamp).toInstant(ZoneOffset.UTC)
                } catch (_: DateTimeParseException) { null }
            } else null
            if (time == null || (last != null && time <= last) ||
                fields[5].toIntOrNull() == null || fields[6].toIntOrNull() == null ||
                fields.drop(2).any { it.toDoubleOrNull()?.isFinite() != true }
            ) {
                log.write("${time ?: ""},,,,,,,,invalid_solution\n")
                if (segment) track.write("</trkseg>\n")
                segment = false
                continue
            }
            val lat = fields[2].toDouble()
            val lon = fields[3].toDouble()
            val quality = fields[5].toInt()
            val satellites = fields[6].toInt()
            val north = fields[7].toDouble()
            val east = fields[8].toDouble()
            val sd = hypot(north, east)
            val age = fields[13].toDouble()
            val ref = references.at(time)
            val distance = ref?.distance(lat, lon)
            val reason = when {
                lat !in -90.0..90.0 || lon !in -180.0..180.0 || lon == 180.0 -> "invalid_solution"
                quality != 1 && quality != 2 -> "not_rtk"
                satellites < 8 -> "few_satellites"
                age !in -1.0..1.0 -> "old_base"
                north <= 0 || east <= 0 || sd > 0.05 -> "uncertainty"
                !references.ordered -> "unordered_reference"
                ref == null || ref.kind !in acceptedTypes -> "missing_reference"
                ref.age !in 0.0..5.0 -> "old_reference"
                distance == null || distance !in 0.0..0.25 -> "disagreement"
                else -> "keep"
            }
            log.write("$time,$quality,$satellites,$age,$sd,${ref?.kind.orEmpty()},${ref?.age ?: ""},${distance ?: ""},$reason\n")
            if (segment && (reason != "keep" || Duration.between(last, time) > maxInterval)) {
                track.write("</trkseg>\n")
                segment = false
            }
            last = time
            if (reason != "keep") continue
            if (!segment) track.write("<trkseg>\n")
            segment = true
            val label = if (quality == 1) "FIX" else "FLOAT"
            val latitude = BigDecimal.valueOf(lat).toPlainString()
            val longitude = BigDecimal.valueOf(lon).toPlainString()
            track.write("<trkpt lat=\"$latitude\" lon=\"$longitude\"><time>$time</time><name>$label</name></trkpt>\n")
            kept.write("$line\n")
            count++
        }
        require(candidates > 0) { "RTKLIB returned no position epochs." }
        if (segment) track.write("</trkseg>\n")
        track.write("</trk></gpx>\n")
        return count
    }

    private val acceptedTypes = setOf("NARROW_INT", "PSRDIFF")

    private data class Reference(
        val time: Instant,
        val kind: String,
        val age: Double,
        val lat: Double,
        val lon: Double,
    ) {
        // WGS84 radii of curvature at the reference. Only sub-metre matches pass.
        fun distance(otherLat: Double, otherLon: Double): Double {
            val phi = Math.toRadians(lat)
            val f = 1 - 0.00669437999014 * sin(phi) * sin(phi)
            val east = Math.toRadians(otherLon - lon) * 6378137 * cos(phi) / sqrt(f)
            val north = Math.toRadians(otherLat - lat) * 6335439.3273 / (f * sqrt(f))
            return hypot(east, north)
        }
    }

    // Merge ordered streams with one record of lookahead, even for long 20 Hz recordings.
    private class ReferenceCursor(private val input: BufferedReader?, ordered: Boolean = true) {
        private var previous: Instant? = null
        var ordered = ordered
            private set
        private var next = advance()

        fun orderedThroughEnd(): Boolean {
            while (ordered && next != null) next = advance()
            return ordered
        }

        fun at(time: Instant): Reference? {
            while (next?.time?.isBefore(time) == true) next = advance()
            val match = next?.takeIf { it.time == time } ?: return null
            next = advance()
            return match.takeUnless { next?.time == time }
        }

        private fun advance(): Reference? {
            while (true) {
                val line = input?.readLine() ?: return null
                val row = try { JSONObject(line) } catch (_: JSONException) { continue }
                if (row.optString("source") != "BESTNAVB" || row.optBoolean("replayed", false)) continue
                val time = try { Instant.parse(row.optString("utcTime")) } catch (_: DateTimeParseException) { continue }
                if (previous?.isAfter(time) == true) ordered = false
                previous = time
                val lat = row.optDouble("latDeg")
                val lon = row.optDouble("lonDeg")
                val kind = row.optString("positionType")
                // Keep invalid reports in the time stream: they can conflict with a valid one.
                val valid = row.optString("solutionStatus") == "SOL_COMPUTED" &&
                    lat in -90.0..90.0 && lon in -180.0..180.0 && kind in acceptedTypes
                return Reference(time, if (valid) kind else "", row.optDouble("differentialAgeS"), lat, lon)
            }
        }
    }
}
