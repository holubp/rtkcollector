package org.rtkcollector.core.session

import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

class SessionWriters private constructor(
    private val sessionDirectory: Path,
    private val receiverRx: OutputStream,
    private val txToReceiver: OutputStream,
    private val correctionInput: OutputStream,
    private val correctionInputRtcm3: OutputStream?,
    private val baseCasterUploadRtcm3: OutputStream,
    private val events: OutputStream,
    private val qualityLive: OutputStream,
    private val receiverSolutionNmea: OutputStream,
    private val receiverSolution: OutputStream,
    private val receiverPppSolution: OutputStream,
    private val rtklibSolutionNmea: OutputStream,
    private val rtklibSolutionPos: OutputStream,
    private val rtklibStatus: OutputStream,
    private val extractedRtcm: OutputStream,
    private val correctionIndex: OutputStream?,
) : Closeable {
    private var finalCloseReport: SessionWriterCloseReport? = null
    private var eventCloseReport: SessionWriterCloseReport? = null
    @Volatile private var rawCloseReport: SessionWriterCloseReport? = null
    private val rawCloseLock = Any()

    fun writeSessionJson(json: String) {
        writeAtomicText(
            fileName = SessionArtifactFile.SESSION_JSON.fileName,
            json.trimEnd() + "\n",
        )
    }

    fun appendReceiverRx(bytes: ByteArray) {
        receiverRx.write(bytes)
    }

    fun retainedRoverFingerprint(): StreamFingerprint =
        Files.newInputStream(sessionDirectory.resolve(SessionArtifactFile.RECEIVER_RX_RAW.fileName))
            .use(::fingerprintCorrectionInput)

    fun appendTxToReceiver(bytes: ByteArray) {
        txToReceiver.write(bytes)
    }

    fun appendReconnectedTx(generation: Long, bytes: ByteArray) {
        val file = sessionDirectory.resolve(receiverTxGenerationFile(generation))
        FileOutputStream(file.toFile(), true).use { it.write(bytes) }
    }

    fun appendCorrectionInput(bytes: ByteArray) {
        correctionInput.write(bytes)
        if (!solutionOwnership.owns(SessionArtifactFile.CORRECTION_INPUT_RTCM3)) {
            correctionInputRtcm3.writeBestEffort(bytes)
        }
    }

    fun appendCorrectionMirror(bytes: ByteArray) =
        checkNotNull(correctionInputRtcm3) { "Correction mirror is disabled." }.write(bytes)

    fun appendCorrectionBoundary(record: String) {
        val index = checkNotNull(correctionIndex) { "Correction index storage is not enabled." }
        (correctionInput as? SessionDeferredOutput)?.prepare()
        correctionInput.flush()
        index.write(record.toByteArray(StandardCharsets.US_ASCII))
        index.flush()
    }

    fun appendBaseCasterUploadRtcm(bytes: ByteArray) {
        baseCasterUploadRtcm3.write(bytes)
    }

    fun appendEventJson(json: String) {
        synchronized(events) { events.writeJsonLine(json) }
    }

    fun flushEvents() { synchronized(events) { events.flush() } }

    private val solutionOwnership = SessionSolutionOwnership(mapOf(
        SessionArtifactFile.RECEIVER_SOLUTION_NMEA to receiverSolutionNmea,
        SessionArtifactFile.RECEIVER_SOLUTION_JSONL to receiverSolution,
        SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL to receiverPppSolution,
        SessionArtifactFile.RTKLIB_SOLUTION_NMEA to rtklibSolutionNmea,
        SessionArtifactFile.RTKLIB_SOLUTION_POS to rtklibSolutionPos,
        SessionArtifactFile.RTKLIB_STATUS_JSONL to rtklibStatus,
        SessionArtifactFile.QUALITY_LIVE_JSONL to qualityLive,
        SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3 to baseCasterUploadRtcm3,
        SessionArtifactFile.CORRECTION_INPUT_RTCM3 to (correctionInputRtcm3 ?: UnselectedSolutionStream),
        SessionArtifactFile.RTCM_EXTRACTED_RTCM3 to extractedRtcm,
    ))

    @Synchronized
    fun claimSolutionStreams(files: Set<SessionArtifactFile>) {
        check(finalCloseReport == null)
        solutionOwnership.claim(files)
    }

    fun flushSolution(file: SessionArtifactFile) = solutionOwnership.flush(file)
    fun prepareSolution(file: SessionArtifactFile) = solutionOwnership.prepare(file)
    fun closeSolution(file: SessionArtifactFile): SessionWriterCloseReport = solutionOwnership.close(file)

    fun appendQualityLiveJson(json: String) {
        synchronized(qualityLive) { qualityLive.writeJsonLine(json) }
    }

    fun appendReceiverSolutionNmea(sentence: String) {
        receiverSolutionNmea.write(sentence.toByteArray(StandardCharsets.US_ASCII))
    }

    fun appendReceiverSolutionJson(json: String) {
        receiverSolution.writeJsonLine(json)
    }

    fun appendReceiverPppSolutionJson(json: String) {
        receiverPppSolution.writeJsonLine(json)
    }

    fun appendRtklibSolutionNmea(sentence: String) {
        rtklibSolutionNmea.write(sentence.toByteArray(StandardCharsets.US_ASCII))
    }

    fun appendRtklibSolutionPos(line: String) {
        rtklibSolutionPos.write(line.toByteArray(StandardCharsets.US_ASCII))
    }

    fun appendRtklibStatusJson(json: String) {
        rtklibStatus.writeJsonLine(json)
    }

    fun appendExtractedRtcm(bytes: ByteArray) {
        extractedRtcm.write(bytes)
    }

    fun writeBasePositionJson(json: String) {
        writeUtf8Text(
            sessionDirectory.resolve(SessionArtifactFile.BASE_POSITION_JSON.fileName),
            json.trimEnd() + "\n",
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
        )
    }

    fun flush() {
        receiverRx.flush()
        txToReceiver.flush()
        correctionInput.flush()
        if (!solutionOwnership.owns(SessionArtifactFile.CORRECTION_INPUT_RTCM3)) correctionInputRtcm3.flushBestEffort()
        correctionIndex?.flush()
        if (!solutionOwnership.owns(SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3)) baseCasterUploadRtcm3.flush()
        events.flush()
        writerTargets().filter { it.artifact in independentlyOwnedSolutionFiles && !solutionOwnership.owns(it.artifact) }
            .forEach { target -> synchronized(target.stream) { target.stream.flush() } }
        if (!solutionOwnership.owns(SessionArtifactFile.RTCM_EXTRACTED_RTCM3)) extractedRtcm.flush()
    }

    fun flushReceiverRx() {
        if (rawCloseReport == null) receiverRx.flush()
    }

    fun closeReceiverRx(): SessionWriterCloseReport = synchronized(rawCloseLock) {
        rawCloseReport ?: SessionWriterCloseReport(buildList {
            finaliseStream(writerTargets().first { it.artifact == SessionArtifactFile.RECEIVER_RX_RAW }, this)
        }).also { rawCloseReport = it }
    }

    @Synchronized
    fun closeAll(): SessionWriterCloseReport {
        return SessionWriterCloseReport(closeNonEventStreams().issues + closeEventStream().issues)
    }

    @Synchronized
    fun closeNonEventStreams(): SessionWriterCloseReport {
        finalCloseReport?.let { return it }
        val issues = closeReceiverRx().issues.toMutableList()
        writerTargets().filter {
            it.artifact != SessionArtifactFile.EVENTS_JSONL && it.artifact != SessionArtifactFile.RECEIVER_RX_RAW &&
                !solutionOwnership.owns(it.artifact)
        }.forEach { target ->
            finaliseStream(target, issues)
        }
        return SessionWriterCloseReport(issues).also { finalCloseReport = it }
    }

    fun closeEventStream(): SessionWriterCloseReport = synchronized(events) {
        eventCloseReport?.let { return@synchronized it }
        val issues = mutableListOf<SessionWriterIssue>()
        finaliseStream(writerTargets().first { it.artifact == SessionArtifactFile.EVENTS_JSONL }, issues)
        SessionWriterCloseReport(issues).also { eventCloseReport = it }
    }

    override fun close() {
        val report = closeAll()
        if (report.issues.isNotEmpty()) {
            throw IOException(report.userMessage ?: "Session writer close failed")
        }
    }

    companion object {
        fun openNew(
            sessionDirectory: Path,
            solutionFiles: Set<SessionArtifactFile> = independentlyOwnedSolutionFiles,
            filePlan: SessionFilePlan = SessionFilePlan.raw(solutionFiles),
        ): SessionWriters {
            requireNewSessionDirectory(sessionDirectory)
            return openAppendForRecovery(sessionDirectory, filePlan)
        }

        fun openAppendForRecovery(
            sessionDirectory: Path,
            filePlan: SessionFilePlan = SessionFilePlan.raw(),
        ): SessionWriters {
            return openAppendForRecovery(sessionDirectory, filePlan) { path -> path.appendStream() }
        }

        internal fun openAppendForRecovery(
            sessionDirectory: Path,
            filePlan: SessionFilePlan = SessionFilePlan.raw(),
            streamFactory: (Path) -> OutputStream,
        ): SessionWriters {
            Files.createDirectories(sessionDirectory)
            val openedStreams = mutableListOf<OpenedSessionWriterTarget>()
            fun openStream(artifact: SessionArtifactFile): OutputStream =
                try { streamFactory(sessionDirectory.resolve(artifact.fileName)) }
                catch (failure: Throwable) { throw SessionWriterOpenException(artifact.fileName, "open", failure) }
            fun openRequired(artifact: SessionArtifactFile): OutputStream =
                (if (filePlan.isDeferred(artifact)) SessionDeferredOutput { openStream(artifact) } else openStream(artifact))
                .also { stream ->
                    openedStreams += OpenedSessionWriterTarget(artifact, stream)
                }
            fun openOptional(artifact: SessionArtifactFile): OutputStream? =
                if (artifact in filePlan) runCatching { openRequired(artifact) }.getOrNull() else null
            fun openPlanned(artifact: SessionArtifactFile): OutputStream =
                if (artifact in filePlan) openRequired(artifact) else UnselectedSolutionStream

            return try {
                SessionWriters(
                    sessionDirectory = sessionDirectory,
                    receiverRx = openPlanned(SessionArtifactFile.RECEIVER_RX_RAW),
                    txToReceiver = openPlanned(SessionArtifactFile.TX_TO_RECEIVER_RAW),
                    correctionInput = openPlanned(SessionArtifactFile.CORRECTION_INPUT_RAW),
                    correctionInputRtcm3 = openOptional(SessionArtifactFile.CORRECTION_INPUT_RTCM3),
                    baseCasterUploadRtcm3 = openPlanned(SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3),
                    events = openPlanned(SessionArtifactFile.EVENTS_JSONL),
                    qualityLive = openPlanned(SessionArtifactFile.QUALITY_LIVE_JSONL),
                    receiverSolutionNmea = openPlanned(SessionArtifactFile.RECEIVER_SOLUTION_NMEA),
                    receiverSolution = openPlanned(SessionArtifactFile.RECEIVER_SOLUTION_JSONL),
                    receiverPppSolution = openPlanned(SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL),
                    rtklibSolutionNmea = openPlanned(SessionArtifactFile.RTKLIB_SOLUTION_NMEA),
                    rtklibSolutionPos = openPlanned(SessionArtifactFile.RTKLIB_SOLUTION_POS),
                    rtklibStatus = openPlanned(SessionArtifactFile.RTKLIB_STATUS_JSONL),
                    extractedRtcm = openPlanned(SessionArtifactFile.RTCM_EXTRACTED_RTCM3),
                    correctionIndex = openOptional(SessionArtifactFile.CORRECTION_SEGMENTS_JSONL),
                )
            } catch (failure: Throwable) {
                openedStreams.forEach { target ->
                    finaliseOpenedStream(target, failure)
                }
                throw failure
            }
        }

        fun open(sessionDirectory: Path): SessionWriters = openNew(sessionDirectory)

        private fun requireNewSessionDirectory(sessionDirectory: Path) {
            if (Files.exists(sessionDirectory) && Files.list(sessionDirectory).use { it.findAny().isPresent }) {
                error("Refusing to open non-empty session directory for a new recording: $sessionDirectory")
            }
        }
    }

    private fun writeAtomicText(fileName: String, text: String) {
        val target = sessionDirectory.resolve(fileName)
        val temporary = sessionDirectory.resolve("$fileName.tmp")
        writeUtf8Text(
            temporary,
            text,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
        )
        runCatching {
            Files.move(
                temporary,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        }.getOrElse {
            Files.move(
                temporary,
                target,
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun writerTargets(): List<SessionWriterTarget> = buildList {
        add(SessionWriterTarget(receiverRx, SessionArtifactFile.RECEIVER_RX_RAW, SessionWriterIssueCategory.RAW_RX, SessionWriterIssueSeverity.FATAL))
        add(SessionWriterTarget(txToReceiver, SessionArtifactFile.TX_TO_RECEIVER_RAW, SessionWriterIssueCategory.BINARY_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        add(SessionWriterTarget(correctionInput, SessionArtifactFile.CORRECTION_INPUT_RAW, SessionWriterIssueCategory.BINARY_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        correctionInputRtcm3?.let {
            add(SessionWriterTarget(it, SessionArtifactFile.CORRECTION_INPUT_RTCM3, SessionWriterIssueCategory.BINARY_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        }
        correctionIndex?.let {
            add(SessionWriterTarget(it, SessionArtifactFile.CORRECTION_SEGMENTS_JSONL,
                SessionWriterIssueCategory.STRUCTURED_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        }
        add(SessionWriterTarget(baseCasterUploadRtcm3, SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3, SessionWriterIssueCategory.BINARY_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        add(SessionWriterTarget(extractedRtcm, SessionArtifactFile.RTCM_EXTRACTED_RTCM3, SessionWriterIssueCategory.BINARY_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        add(SessionWriterTarget(events, SessionArtifactFile.EVENTS_JSONL, SessionWriterIssueCategory.STRUCTURED_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        add(SessionWriterTarget(qualityLive, SessionArtifactFile.QUALITY_LIVE_JSONL, SessionWriterIssueCategory.STRUCTURED_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        add(SessionWriterTarget(receiverSolutionNmea, SessionArtifactFile.RECEIVER_SOLUTION_NMEA, SessionWriterIssueCategory.LINE_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        add(SessionWriterTarget(receiverSolution, SessionArtifactFile.RECEIVER_SOLUTION_JSONL, SessionWriterIssueCategory.STRUCTURED_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        add(SessionWriterTarget(receiverPppSolution, SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL, SessionWriterIssueCategory.STRUCTURED_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        add(SessionWriterTarget(rtklibSolutionNmea, SessionArtifactFile.RTKLIB_SOLUTION_NMEA, SessionWriterIssueCategory.LINE_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        add(SessionWriterTarget(rtklibSolutionPos, SessionArtifactFile.RTKLIB_SOLUTION_POS, SessionWriterIssueCategory.LINE_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
        add(SessionWriterTarget(rtklibStatus, SessionArtifactFile.RTKLIB_STATUS_JSONL, SessionWriterIssueCategory.STRUCTURED_SIDECAR, SessionWriterIssueSeverity.DEGRADED))
    }
}

private data class SessionWriterTarget(
    val stream: OutputStream,
    val artifact: SessionArtifactFile,
    val category: SessionWriterIssueCategory,
    val severity: SessionWriterIssueSeverity,
)

val independentlyOwnedSolutionFiles: Set<SessionArtifactFile> = setOf(
    SessionArtifactFile.QUALITY_LIVE_JSONL, SessionArtifactFile.RECEIVER_SOLUTION_NMEA,
    SessionArtifactFile.RECEIVER_SOLUTION_JSONL, SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL,
    SessionArtifactFile.RTKLIB_SOLUTION_NMEA, SessionArtifactFile.RTKLIB_SOLUTION_POS,
    SessionArtifactFile.RTKLIB_STATUS_JSONL,
)

val independentlyOwnedBinaryFiles: Set<SessionArtifactFile> = setOf(
    SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3, SessionArtifactFile.RTCM_EXTRACTED_RTCM3,
    SessionArtifactFile.CORRECTION_INPUT_RTCM3,
)

fun receiverTxGenerationFile(generation: Long): String {
    require(generation > 0) { "A reconnected TX artifact requires a physical generation." }
    return "tx-to-receiver-generation-$generation.raw"
}

/** An unselected destination never opens storage and must not accept a record. */
object UnselectedSolutionStream : OutputStream() {
    override fun write(value: Int): Unit = error("Solution file was not selected.")
    override fun write(bytes: ByteArray, offset: Int, length: Int): Unit = error("Solution file was not selected.")
}

private data class OpenedSessionWriterTarget(
    val artifact: SessionArtifactFile,
    val stream: OutputStream,
)

private fun finaliseStream(
    target: SessionWriterTarget,
    issues: MutableList<SessionWriterIssue>,
) {
    runCatching { target.stream.flush() }
        .onFailure { error -> issues += target.issue("flush", error) }
    runCatching { target.stream.close() }
        .onFailure { error -> issues += target.issue("close", error) }
}

private fun SessionWriterTarget.issue(operation: String, error: Throwable): SessionWriterIssue =
    SessionWriterIssue.fromFailure(
        artifact = artifact.fileName,
        category = category,
        severity = severity,
        operation = operation,
        failure = error,
    )

private fun finaliseOpenedStream(target: OpenedSessionWriterTarget, openingFailure: Throwable) {
    runCatching { target.stream.flush() }
        .onFailure { error -> openingFailure.addSuppressed(target.cleanupFailure("flush", error)) }
    runCatching { target.stream.close() }
        .onFailure { error -> openingFailure.addSuppressed(target.cleanupFailure("close", error)) }
}

private fun OpenedSessionWriterTarget.cleanupFailure(operation: String, error: Throwable): IOException =
    SessionWriterCleanupException(artifact.fileName, operation, error)

private fun writeUtf8Text(path: Path, text: String, vararg options: StandardOpenOption) {
    Files.newOutputStream(path, StandardOpenOption.WRITE, *options).use { output ->
        output.write(text.toByteArray(StandardCharsets.UTF_8))
        output.flush()
    }
}

fun exportSessionMetadata(metadata: SessionMetadata): String {
    return buildString {
        append("{")
        appendJsonField("appVersion", metadata.appVersion)
        appendJsonField("androidDeviceModel", metadata.androidDeviceModel)
        appendJsonField("androidVersion", metadata.androidVersion)
        appendJsonField("receiverDriverId", metadata.receiverDriverId)
        appendJsonField("usbVid", metadata.usbVid)
        appendJsonField("usbPid", metadata.usbPid)
        appendJsonField("baudRate", metadata.baudRate)
        appendJsonField("mode", metadata.mode.name)
        appendJsonField("startedAt", metadata.startedAt)
        appendJsonField("stoppedAt", metadata.stoppedAt)
        appendJsonField("stopReason", metadata.stopReason)
        appendJsonField("stopOutcome", metadata.stopOutcome)
        appendJsonField("stopCorrelationId", metadata.stopCorrelationId)
        appendJsonField("stopContributingReasons", metadata.stopContributingReasons)
        appendJsonField("diagnosticDroppedRecords", metadata.diagnosticDroppedRecords)
        appendJsonField("diagnosticWriteFailures", metadata.diagnosticWriteFailures)
        appendJsonField("sessionUuid", metadata.sessionUuid)
        appendJsonField("linkedBaseSessionUuid", metadata.linkedBaseSessionUuid)
        appendJsonField("workflowId", metadata.workflowId)
        appendJsonField("workflowName", metadata.workflowName)
        appendJsonField("receiverRole", metadata.receiverRole)
        appendJsonField("um980ProfileId", metadata.um980ProfileId)
        appendJsonField("commandProfileId", metadata.commandProfileId)
        appendJsonField("usbBaudProfileId", metadata.usbBaudProfileId)
        appendJsonField("ntripCasterProfileId", metadata.ntripCasterProfileId)
        appendJsonField("ntripMountpointProfileId", metadata.ntripMountpointProfileId)
        appendJsonField("recordingPolicyId", metadata.recordingPolicyId)
        appendJsonField("exportStorage", metadata.exportStorage)
        appendJsonField("pppNmeaGgaQuality", metadata.pppNmeaGgaQuality)
        appendJsonField("rtklibProfileId", metadata.rtklibProfileId)
        appendJsonField("rtklibEnabled", metadata.rtklibEnabled)
        appendJsonField("rtklibPreset", metadata.rtklibPreset)
        appendJsonField("rtklibSnapshotId", metadata.rtklibSnapshotId)
        appendJsonField("rtklibRoutePlan", metadata.rtklibRoutePlan)
        appendJsonField("rtklibValidationSummary", metadata.rtklibValidationSummary)
        appendJsonField("rtklibOutputNmea", metadata.rtklibOutputNmea)
        appendJsonField("rtklibOutputPos", metadata.rtklibOutputPos)
        if (metadata.rtklibEnabled) {
            appendJsonField("rtklibSolutionTimeScale", "UTC")
            if (metadata.rtklibOutputPos) appendJsonField("rtklibPosTimeScale", "GPST")
        }
        appendJsonField("rtklibFrequencyCount", metadata.rtklibFrequencyCount)
        appendJsonField("rtklibServerCycleMillis", metadata.rtklibServerCycleMillis)
        appendJsonField("rtklibServerBufferBytes", metadata.rtklibServerBufferBytes)
        appendJsonField("rtklibSolutionBufferBytes", metadata.rtklibSolutionBufferBytes)
        appendJsonField("solutionPolicyProfileId", metadata.solutionPolicyProfileId)
        appendJsonField("solutionScreenPolicy", metadata.solutionScreenPolicy)
        appendJsonField("solutionMockPolicy", metadata.solutionMockPolicy)
        appendJsonField("storageProfileId", metadata.storageProfileId)
        appendJsonField("storageKind", metadata.storageKind)
        appendJsonField("coordinateSource", metadata.coordinateSource)
        appendJsonField("baseCoordinateId", metadata.baseCoordinateId)
        appendJsonField("baseCoordinateName", metadata.baseCoordinateName)
        appendJsonField("baseCoordinateMethod", metadata.baseCoordinateMethod)
        appendJsonField("baseCasterUploadEnabled", metadata.baseCasterUploadEnabled)
        appendJsonField("baseCasterUploadHost", metadata.baseCasterUploadHost)
        appendJsonField("baseCasterUploadPort", metadata.baseCasterUploadPort)
        appendJsonField("baseCasterUploadMountpoint", metadata.baseCasterUploadMountpoint)
        appendJsonField("baseCasterUploadUsernamePresent", metadata.baseCasterUploadUsernamePresent)
        appendJsonField("baseCasterUploadSecretRef", metadata.baseCasterUploadSecretRef)
        appendJsonField("baseCasterUploadFinalStatus", metadata.baseCasterUploadFinalStatus)
        appendJsonField("validationSummary", metadata.validationSummary)
        appendJsonArrayField("expectedArtifacts", metadata.expectedArtifacts)
        appendJsonField("observationStorage", metadata.observationStorage.name)
        appendJsonField("receiverBytesReceived", metadata.receiverBytesReceived)
        appendJsonField("receiverBytesSaved", metadata.receiverBytesSaved)
        appendJsonField("correctionBytesReceived", metadata.correctionBytesReceived)
        appendJsonField("correctionBytesSaved", metadata.correctionBytesSaved)
        appendJsonField("correctionIndexVersion", metadata.correctionIndexVersion)
        metadata.correctionIntegrity?.let { integrity ->
            appendJsonField("indexedReceiverBytes", integrity.rover.lengthBytes)
            appendJsonField("indexedReceiverSha256", integrity.rover.sha256)
            appendJsonField("indexedCorrectionBytes", integrity.correction.lengthBytes)
            appendJsonField("indexedCorrectionSha256", integrity.correction.sha256)
            appendJsonField("correctionIndexBytes", integrity.index.lengthBytes)
            appendJsonField("correctionIndexSha256", integrity.index.sha256)
        }
        metadata.ntrip?.let { appendNtripMetadata(it) }
        append("}")
    }
}

private fun Path.appendStream(): OutputStream {
    // Android 10 Files streams close their underlying channel on thread interruption.
    val stream = FileOutputStream(toFile(), true)
    val name = fileName.toString()
    return if (name == SessionArtifactFile.RECEIVER_RX_RAW.fileName ||
        name == SessionArtifactFile.TX_TO_RECEIVER_RAW.fileName) stream
        else SessionBufferedOutput(stream)
}

private fun OutputStream?.writeBestEffort(bytes: ByteArray) {
    this ?: return
    runCatching { write(bytes) }
}

private fun OutputStream?.flushBestEffort() {
    this ?: return
    runCatching { flush() }
}


private fun OutputStream.writeJsonLine(json: String) {
    write(json.toByteArray(StandardCharsets.UTF_8))
    write('\n'.code)
}

private fun StringBuilder.appendJsonField(name: String, value: String?) {
    appendSeparatorIfNeeded()
    appendQuoted(name)
    append(":")
    if (value == null) {
        append("null")
    } else {
        appendQuoted(value)
    }
}

private fun StringBuilder.appendJsonField(name: String, value: Int?) {
    appendSeparatorIfNeeded()
    appendQuoted(name)
    append(":")
    if (value == null) {
        append("null")
    } else {
        append(value)
    }
}

private fun StringBuilder.appendJsonField(name: String, value: Boolean) {
    appendSeparatorIfNeeded()
    appendQuoted(name)
    append(":")
    append(value)
}

private fun StringBuilder.appendJsonField(name: String, value: Long?) {
    appendSeparatorIfNeeded()
    appendQuoted(name)
    append(":")
    append(value?.toString() ?: "null")
}

private fun StringBuilder.appendNtripMetadata(ntrip: NtripSessionMetadata) {
    appendSeparatorIfNeeded()
    appendQuoted("ntrip")
    append(":{")
    appendJsonField("casterHost", ntrip.casterHost)
    appendJsonField("casterPort", ntrip.casterPort)
    appendJsonField("mountpoint", ntrip.mountpoint)
    appendJsonField("usernamePresent", ntrip.usernamePresent)
    appendJsonField("ggaUploadEnabled", ntrip.ggaUploadEnabled)
    appendJsonField("secretRef", ntrip.secretRef)
    appendJsonField("protocol", ntrip.protocol)
    appendJsonField("finalStatus", ntrip.finalStatus)
    append("}")
}

private fun StringBuilder.appendJsonArrayField(name: String, values: List<String>) {
    appendSeparatorIfNeeded()
    appendQuoted(name)
    append(":[")
    values.forEachIndexed { index, value ->
        if (index > 0) {
            append(",")
        }
        appendQuoted(value)
    }
    append("]")
}

private fun StringBuilder.appendSeparatorIfNeeded() {
    if (isNotEmpty() && last() != '{') {
        append(",")
    }
}

private fun StringBuilder.appendQuoted(value: String) {
    append('"')
    value.forEach { character ->
        when (character) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(character)
        }
    }
    append('"')
}
