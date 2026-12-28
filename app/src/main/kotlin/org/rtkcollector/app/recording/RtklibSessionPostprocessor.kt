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
import org.rtkcollector.core.rtklib.RtklibSegmentGap
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.session.SegmentDecision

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
        val receiverRxRaw = indexed?.rover ?: sessionDirectory.resolve(SessionArtifactFile.RECEIVER_RX_RAW.fileName)
        if (!Files.isRegularFile(receiverRxRaw) || Files.size(receiverRxRaw) <= 0L) {
            return RtklibPostprocessResult.failed("${SessionArtifactFile.RECEIVER_RX_RAW.fileName} is required for RTKLIB postprocessing.")
        }
        val correctionRtcm3 = indexed?.corrections ?: runCatching { CompactSessionExports.correctionSource(sessionDirectory) }.getOrElse {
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
        var segments: RtklibPostprocessResult? = null
        val segmentStarts = mutableSetOf<Long>()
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
            val request = RtklibPostprocessRequest(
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
            )
            val result = if (indexed == null) backend.postprocess(request) else {
                replaySegments(sessionDirectory, indexed, request, backend, segmentStarts, ::report)
                    .also { segments = it }
            }
            requireNotCancelled()
            if (!result.success) return result
            check(!format.nmea || (Files.isRegularFile(temporaryNmea) && Files.size(temporaryNmea) > 0)) {
                "RTKLIB postprocess produced no NMEA output."
            }
            check(!(format.pos || screened) || (Files.isRegularFile(temporaryPos) && Files.size(temporaryPos) > 0)) {
                "RTKLIB postprocess produced no POS output."
            }
            if (indexed == null) {
                val nmea = if (format.nmea) SegmentedReplay.Merger(DiscardedSolution, nmea = true) else null
                val pos = if (format.pos && !screened) SegmentedReplay.Merger(DiscardedSolution, nmea = false) else null
                if (pos != null && nmea != null) {
                    appendMatchingEpochs(pos, temporaryPos, nmea, temporaryNmea, scratchOutput(".epochs"))
                } else {
                    pos?.append(temporaryPos)
                    nmea?.append(temporaryNmea)
                }
                check(pos == null || pos.epochs > 0L) { "RTKLIB postprocess produced no valid POS solution epochs." }
                check(nmea == null || nmea.epochs > 0L) { "RTKLIB postprocess produced no valid NMEA solution epochs." }
            }
            if (!screened) {
                report("Saving outputs")
                requireNotCancelled()
                return publishOutputs(outputs).withSegmentSummary(segments)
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
                segmentStarts,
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
            return if (published.success) published.copy(screenedPoints = count).withSegmentSummary(segments) else published
        } catch (error: Throwable) {
            return RtklibPostprocessResult.failed(error.message ?: "RTKLIB postprocess failed.")
        } finally {
            (outputs.values.filterNotNull() + scratch).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private fun RtklibPostprocessResult.withSegmentSummary(summary: RtklibPostprocessResult?) =
        if (!success || summary == null) this else copy(
            processedSegments = summary.processedSegments, segmentGaps = summary.segmentGaps,
        )

    private object DiscardedSolution : Writer() {
        override fun write(cbuf: CharArray, off: Int, len: Int) = Unit
        override fun flush() = Unit
        override fun close() = Unit
    }

    private fun appendMatchingEpochs(
        pos: SegmentedReplay.Merger, posFile: Path, nmea: SegmentedReplay.Merger, nmeaFile: Path,
        epochs: Path, onFirstPosEpoch: (() -> Unit)? = null,
    ) {
        java.io.DataOutputStream(Files.newOutputStream(epochs).buffered()).use { clock ->
            pos.append(posFile, onEpoch = clock::writeLong, onFirstEpoch = onFirstPosEpoch)
        }
        java.io.DataInputStream(Files.newInputStream(epochs).buffered()).use { clock ->
            nmea.append(nmeaFile, onEpoch = { epoch ->
                val posEpoch = try { clock.readLong() } catch (_: java.io.EOFException) {
                    error("RTKLIB returned more NMEA than POS epochs.")
                }
                // NMEA rounds to 0.01 s, POS to 0.001 s.
                check(epoch - posEpoch in -5L..5L) { "RTKLIB POS and NMEA epochs do not correspond." }
            })
            check(clock.read() < 0) { "RTKLIB returned more POS than NMEA epochs." }
        }
    }

    private fun replaySegments(
        directory: Path,
        evidence: VerifiedIndexedCorrection,
        request: RtklibPostprocessRequest,
        backend: RtklibPostprocessBackend,
        segmentStarts: MutableSet<Long>,
        report: (String, Int?) -> Unit,
    ): RtklibPostprocessResult {
        val scratch = Files.createTempDirectory(directory, ".rtklib-segments-")
        try {
            val gaps = mutableListOf<RtklibSegmentGap>()
            val admitted = evidence.spans.filter { span ->
                when (span.decision) {
                    is SegmentDecision.Admit -> true
                    SegmentDecision.Cancel -> false.also { gaps += RtklibSegmentGap(span.generation, "Connection cancelled") }
                    SegmentDecision.Reject -> false.also { gaps += RtklibSegmentGap(span.generation, "Connection rejected") }
                }
            }
            report("Assigning rover observations", null)
            val staged = SegmentedReplay.stageRover(evidence.rover, request.roverFormat, admitted, scratch)
            if (staged.crossingObservations > 0) {
                gaps += RtklibSegmentGap(null, "${staged.crossingObservations} rover observations crossed a source boundary")
            }
            var processed = 0
            val nmea = if (request.writeNmea) Files.newBufferedWriter(request.outputNmea) else null
            nmea.use { nmeaWriter ->
                val pos = if (request.writePos) Files.newBufferedWriter(request.outputPos) else null
                pos.use { posWriter ->
                    val nmeaMerge = nmeaWriter?.let { SegmentedReplay.Merger(it, nmea = true) }
                    val posMerge = posWriter?.let { SegmentedReplay.Merger(it, nmea = false) }
                    val base = scratch.resolve("base.rtcm3")
                    val segmentNmea = scratch.resolve("segment.nmea")
                    val segmentPos = scratch.resolve("segment.pos")
                    val segmentEpochs = scratch.resolve("segment-epochs.bin")
                    for ((index, span) in admitted.withIndex()) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException("RTKLIB regeneration cancelled.")
                        val rover = staged.observations[index]
                        if (rover == null) {
                            gaps += RtklibSegmentGap(span.generation, "No complete rover observations")
                            continue
                        }
                        val reference = Files.newOutputStream(base).buffered().use {
                            SegmentedReplay.stageBase(evidence.corrections, span, it)
                        }
                        if (!reference) {
                            gaps += RtklibSegmentGap(span.generation, "No verified base reference position")
                            continue
                        }
                        Files.newOutputStream(rover, java.nio.file.StandardOpenOption.APPEND).buffered().use { out ->
                            Files.newInputStream(staged.navigation).use { it.copyTo(out) }
                        }
                        Files.deleteIfExists(segmentNmea)
                        Files.deleteIfExists(segmentPos)
                        report("Solving correction segment ${index + 1} of ${admitted.size}", null)
                        val result = backend.postprocess(request.copy(receiverRxRaw = rover, correctionRtcm3 = base,
                            outputNmea = segmentNmea, outputPos = segmentPos, segmentGeneration = span.generation))
                        if (!result.success && result.insufficientData) {
                            gaps += RtklibSegmentGap(span.generation, result.message ?: "Insufficient paired observations")
                            Files.deleteIfExists(rover)
                            continue
                        }
                        if (!result.success) return result.copy(message = "Correction segment ${span.generation}: " +
                            (result.message ?: "RTKLIB failed."))
                        val priorPos = posMerge?.epochs
                        val priorNmea = nmeaMerge?.epochs
                        if (posMerge != null && nmeaMerge != null) {
                            appendMatchingEpochs(posMerge, segmentPos, nmeaMerge, segmentNmea, segmentEpochs) {
                                segmentStarts += Math.addExact(posMerge.epochs, 1L)
                            }
                        } else {
                            posMerge?.let { merger ->
                                merger.append(segmentPos) { segmentStarts += Math.addExact(merger.epochs, 1L) }
                            }
                            nmeaMerge?.append(segmentNmea)
                        }
                        if (posMerge?.epochs == priorPos && nmeaMerge?.epochs == priorNmea) {
                            gaps += RtklibSegmentGap(span.generation, "No additional solution epochs")
                        } else {
                            check(posMerge == null || posMerge.epochs != priorPos) { "RTKLIB returned mismatched POS and NMEA output." }
                            check(nmeaMerge == null || nmeaMerge.epochs != priorNmea) { "RTKLIB returned mismatched POS and NMEA output." }
                            processed++
                        }
                        Files.deleteIfExists(rover)
                    }
                }
            }
            if (processed == 0) return RtklibPostprocessResult.failed(
                "No correction segment produced a solution. Previous outputs were preserved.",
            ).copy(processedSegments = 0, segmentGaps = gaps)
            return RtklibPostprocessResult.success().copy(processedSegments = processed, segmentGaps = gaps)
        } finally {
            Files.walk(scratch).use { it.sorted(Comparator.reverseOrder()).forEach { path ->
                runCatching { Files.deleteIfExists(path) }
            } }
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

    fun write(pos: Path, sessionDirectory: Path, screened: Path, gpx: Path, decisions: Path,
        segmentStarts: Set<Long> = emptySet()): Long {
        fun render(cursor: ReferenceCursor): Long =
            Files.newBufferedReader(pos).use { input ->
                Files.newBufferedWriter(screened).use { kept ->
                    Files.newBufferedWriter(gpx).use { track ->
                        Files.newBufferedWriter(decisions).use { log ->
                            screen(input, cursor, kept, track, log, segmentStarts)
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
        segmentStarts: Set<Long>,
    ): Long {
        track.write("""<?xml version="1.0" encoding="UTF-8"?>
            |<gpx version="1.1" creator="RtkCollector" xmlns="http://www.topografix.com/GPX/1/1"><trk>
            |""".trimMargin())
        log.write("UTC,Q,ns,age_s,sdH_m,receiver,receiver_age_s,horizontal_difference_m,decision\n")
        var count = 0L
        var candidates = 0L
        var parsed = 0L
        var utc = false
        var last: Instant? = null
        var segment = false
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("RTKLIB screening cancelled.")
            val line = readBoundedReplayLine(input) ?: break
            if (line.isBlank()) continue
            if (line.startsWith('%')) {
                if (line.drop(1).trimStart().startsWith("UTC ")) utc = true
                kept.write("$line\n")
                continue
            }
            candidates++
            if (segment && candidates in segmentStarts) {
                track.write("</trkseg>\n")
                segment = false
            }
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
            val validPosition = lat in -90.0..90.0 && lon in -180.0..<180.0 && quality in 1..7 && satellites in 1..255
            if (validPosition) parsed++
            val north = fields[7].toDouble()
            val east = fields[8].toDouble()
            val sd = hypot(north, east)
            val age = fields[13].toDouble()
            // An invalid row must not consume evidence another row may need at the same epoch.
            val ref = if (validPosition) references.at(time) else null
            val distance = ref?.distance(lat, lon)
            val reason = when {
                !validPosition -> "invalid_solution"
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
            if (validPosition) last = time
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
        require(parsed > 0) { "RTKLIB returned no valid position epochs." }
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
