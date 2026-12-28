package org.rtkcollector.app.recording

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import org.rtkcollector.core.session.SessionArtifactFile
import org.rtkcollector.core.session.SessionWriterCloseReport
import org.rtkcollector.core.session.SessionWriterIssue
import org.rtkcollector.core.session.SessionWriterIssueCategory
import org.rtkcollector.core.session.SessionWriterIssueSeverity
import org.rtkcollector.core.session.SessionWriterOpenException
import org.rtkcollector.core.session.SessionWriterCleanupException
import org.rtkcollector.core.session.SessionWriters
import org.rtkcollector.core.session.SessionBufferedOutput
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import org.rtkcollector.core.session.SessionSolutionOwnership
import org.rtkcollector.core.session.UnselectedSolutionStream
import org.rtkcollector.core.session.SessionFilePlan
import org.rtkcollector.core.session.independentlyOwnedSolutionFiles
import org.rtkcollector.core.session.independentlyOwnedBinaryFiles
import org.rtkcollector.core.session.SessionDeferredOutput
import org.rtkcollector.core.session.receiverTxGenerationFile
import org.rtkcollector.core.session.StreamFingerprint
import org.rtkcollector.core.session.fingerprintCorrectionInput

internal interface RecordingSessionWriters : Closeable {
    val totalBytesWritten: Long
    fun writeSessionJson(json: String)
    fun appendReceiverRx(bytes: ByteArray)
    fun retainedRoverFingerprint(): StreamFingerprint = error("Retained rover fingerprint is not available.")
    fun appendTxToReceiver(bytes: ByteArray)
    fun appendReconnectedTx(generation: Long, bytes: ByteArray)
    fun appendCorrectionInput(bytes: ByteArray)
    fun appendCorrectionMirror(bytes: ByteArray)
    fun appendCorrectionBoundary(record: String): Unit = error("Correction index storage is not enabled.")
    fun appendBaseCasterUploadRtcm(bytes: ByteArray)
    fun appendEventJson(json: String)
    fun flushEvents() = Unit
    fun appendQualityLiveJson(json: String)
    fun appendReceiverSolutionNmea(sentence: String)
    fun appendReceiverSolutionJson(json: String)
    fun appendReceiverPppSolutionJson(json: String)
    fun appendRtklibSolutionNmea(sentence: String)
    fun appendRtklibSolutionPos(line: String)
    fun appendRtklibStatusJson(json: String)
    fun appendExtractedRtcm(bytes: ByteArray)
    fun writeBasePositionJson(json: String)
    fun flush()
    fun finish(): SessionWriterCloseReport = SessionWriterCloseReport()
    fun flushRaw()
    fun closeRaw(): SessionWriterCloseReport
    fun claimSolutionStreams(files: Set<SessionArtifactFile>)
    fun prepareSolution(file: SessionArtifactFile) = Unit
    fun flushSolution(file: SessionArtifactFile)
    fun closeSolution(file: SessionArtifactFile): SessionWriterCloseReport
    fun closeAll(): SessionWriterCloseReport
    fun closeNonEventStreams(): SessionWriterCloseReport = closeAll()
    fun closeEventStream(): SessionWriterCloseReport = SessionWriterCloseReport()
}

internal fun RecordingSessionWriters.appendOwnedSolution(file: SessionArtifactFile, line: String) {
    when (file) {
        SessionArtifactFile.RECEIVER_SOLUTION_NMEA -> appendReceiverSolutionNmea(line)
        SessionArtifactFile.RTKLIB_SOLUTION_NMEA -> appendRtklibSolutionNmea(line)
        SessionArtifactFile.RTKLIB_SOLUTION_POS -> appendRtklibSolutionPos(line)
        SessionArtifactFile.RECEIVER_SOLUTION_JSONL -> appendReceiverSolutionJson(line.removeSuffix("\n"))
        SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL -> appendReceiverPppSolutionJson(line.removeSuffix("\n"))
        SessionArtifactFile.RTKLIB_STATUS_JSONL -> appendRtklibStatusJson(line.removeSuffix("\n"))
        SessionArtifactFile.QUALITY_LIVE_JSONL -> appendQualityLiveJson(line.removeSuffix("\n"))
        else -> error("Not a solution sidecar: ${file.fileName}")
    }
}

internal class PathRecordingSessionWriters private constructor(
    private val delegate: SessionWriters,
) : RecordingSessionWriters {
    private val totalBytes = AtomicLong(0)

    override val totalBytesWritten: Long
        get() = totalBytes.get()

    override fun writeSessionJson(json: String) {
        val text = json.trimEnd() + "\n"
        delegate.writeSessionJson(json)
        countUtf8(text)
    }

    override fun appendReceiverRx(bytes: ByteArray) {
        delegate.appendReceiverRx(bytes)
        count(bytes.size.toLong())
    }

    override fun retainedRoverFingerprint(): StreamFingerprint = delegate.retainedRoverFingerprint()

    override fun appendTxToReceiver(bytes: ByteArray) {
        delegate.appendTxToReceiver(bytes)
        count(bytes.size.toLong())
    }

    override fun appendReconnectedTx(generation: Long, bytes: ByteArray) {
        delegate.appendReconnectedTx(generation, bytes)
        count(bytes.size.toLong())
    }

    override fun appendCorrectionInput(bytes: ByteArray) {
        delegate.appendCorrectionInput(bytes)
        count(bytes.size.toLong())
    }

    override fun appendCorrectionMirror(bytes: ByteArray) {
        delegate.appendCorrectionMirror(bytes)
        count(bytes.size.toLong())
    }

    override fun appendCorrectionBoundary(record: String) {
        delegate.appendCorrectionBoundary(record)
        count(record.length.toLong())
    }

    override fun appendBaseCasterUploadRtcm(bytes: ByteArray) {
        delegate.appendBaseCasterUploadRtcm(bytes)
        count(bytes.size.toLong())
    }

    override fun appendEventJson(json: String) {
        delegate.appendEventJson(json)
        countJsonLine(json)
    }

    override fun flushEvents() = delegate.flushEvents()

    override fun appendQualityLiveJson(json: String) {
        delegate.appendQualityLiveJson(json)
        countJsonLine(json)
    }

    override fun appendReceiverSolutionNmea(sentence: String) {
        delegate.appendReceiverSolutionNmea(sentence)
        countAscii(sentence)
    }

    override fun appendReceiverSolutionJson(json: String) {
        delegate.appendReceiverSolutionJson(json)
        countJsonLine(json)
    }

    override fun appendReceiverPppSolutionJson(json: String) {
        delegate.appendReceiverPppSolutionJson(json)
        countJsonLine(json)
    }

    override fun appendRtklibSolutionNmea(sentence: String) {
        delegate.appendRtklibSolutionNmea(sentence)
        countAscii(sentence)
    }

    override fun appendRtklibSolutionPos(line: String) {
        delegate.appendRtklibSolutionPos(line)
        countAscii(line)
    }

    override fun appendRtklibStatusJson(json: String) {
        delegate.appendRtklibStatusJson(json)
        countJsonLine(json)
    }

    override fun appendExtractedRtcm(bytes: ByteArray) {
        delegate.appendExtractedRtcm(bytes)
        count(bytes.size.toLong())
    }

    override fun writeBasePositionJson(json: String) {
        val text = json.trimEnd() + "\n"
        delegate.writeBasePositionJson(json)
        countUtf8(text)
    }
    override fun flush() = delegate.flush()
    override fun flushRaw() = delegate.flushReceiverRx()
    override fun closeRaw() = delegate.closeReceiverRx()
    override fun claimSolutionStreams(files: Set<SessionArtifactFile>) = delegate.claimSolutionStreams(files)
    override fun flushSolution(file: SessionArtifactFile) = delegate.flushSolution(file)
    override fun prepareSolution(file: SessionArtifactFile) = delegate.prepareSolution(file)
    override fun closeSolution(file: SessionArtifactFile) = delegate.closeSolution(file)
    override fun closeAll(): SessionWriterCloseReport = delegate.closeAll()
    override fun closeNonEventStreams(): SessionWriterCloseReport = delegate.closeNonEventStreams()
    override fun closeEventStream(): SessionWriterCloseReport = delegate.closeEventStream()

    override fun close() {
        val report = closeAll()
        if (report.issues.isNotEmpty()) {
            throw IOException(report.userMessage ?: "Session writer close failed")
        }
    }

    private fun count(bytes: Long) {
        totalBytes.addAndGet(bytes)
    }

    private fun countAscii(text: String) {
        count(text.toByteArray(StandardCharsets.US_ASCII).size.toLong())
    }

    private fun countUtf8(text: String) {
        count(text.toByteArray(StandardCharsets.UTF_8).size.toLong())
    }

    private fun countJsonLine(json: String) {
        countUtf8(json)
        count(1)
    }

    companion object {
        fun open(
            sessionDirectory: Path,
            solutionFiles: Set<SessionArtifactFile> = independentlyOwnedSolutionFiles,
            filePlan: SessionFilePlan = SessionFilePlan.raw(solutionFiles),
        ): PathRecordingSessionWriters =
            PathRecordingSessionWriters(SessionWriters.openNew(sessionDirectory, filePlan = filePlan))
    }
}

internal class SafRecordingSessionWriters(
    private val resolver: ContentResolver,
    val sessionUri: Uri,
    private val files: MutableMap<String, Uri>,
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
    private val correctionIndex: OutputStream? = null,
) : RecordingSessionWriters {
    private val totalBytes = AtomicLong(0)
    private var finalCloseReport: SessionWriterCloseReport? = null
    private var eventCloseReport: SessionWriterCloseReport? = null
    @Volatile private var rawCloseReport: SessionWriterCloseReport? = null
    private val rawCloseLock = Any()
    private val solutionStreams = mapOf(
        SessionArtifactFile.RECEIVER_SOLUTION_NMEA to receiverSolutionNmea,
        SessionArtifactFile.RECEIVER_SOLUTION_JSONL to receiverSolution,
        SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL to receiverPppSolution,
        SessionArtifactFile.RTKLIB_SOLUTION_NMEA to rtklibSolutionNmea,
        SessionArtifactFile.RTKLIB_SOLUTION_POS to rtklibSolutionPos,
        SessionArtifactFile.RTKLIB_STATUS_JSONL to rtklibStatus,
        SessionArtifactFile.QUALITY_LIVE_JSONL to qualityLive,
    )
    private val binarySidecars = mapOf(
        SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3 to baseCasterUploadRtcm3,
        SessionArtifactFile.CORRECTION_INPUT_RTCM3 to (correctionInputRtcm3 ?: UnselectedSolutionStream),
        SessionArtifactFile.RTCM_EXTRACTED_RTCM3 to extractedRtcm,
    )
    private val solutionOwnership = SessionSolutionOwnership(solutionStreams + binarySidecars)

    @Synchronized
    override fun claimSolutionStreams(files: Set<SessionArtifactFile>) {
        check(finalCloseReport == null)
        solutionOwnership.claim(files)
    }

    override fun flushSolution(file: SessionArtifactFile) = solutionOwnership.flush(file)
    override fun prepareSolution(file: SessionArtifactFile) = solutionOwnership.prepare(file)
    override fun closeSolution(file: SessionArtifactFile) = solutionOwnership.close(file)


    override val totalBytesWritten: Long
        get() = totalBytes.get()

    override fun writeSessionJson(json: String) {
        val text = json.trimEnd() + "\n"
        writeText(SessionArtifactFile.SESSION_JSON.fileName, text)
        countUtf8(text)
    }

    override fun appendReceiverRx(bytes: ByteArray) {
        receiverRx.write(bytes)
        count(bytes.size)
    }

    override fun retainedRoverFingerprint(): StreamFingerprint {
        val uri = requireNotNull(files[SessionArtifactFile.RECEIVER_RX_RAW.fileName]) { "Retained rover data is missing." }
        return checkNotNull(resolver.openInputStream(uri)) { "Retained rover data is unreadable." }
            .use(::fingerprintCorrectionInput)
    }

    override fun appendTxToReceiver(bytes: ByteArray) {
        txToReceiver.write(bytes)
        count(bytes.size)
    }

    override fun appendReconnectedTx(generation: Long, bytes: ByteArray) {
        val name = receiverTxGenerationFile(generation)
        val uri = files[name] ?: createFile(name, fileMimeType(name))
        val output = resolver.openOutputStream(uri, "wa") ?: error("Unable to append receiver TX audit.")
        output.use { it.write(bytes) }
        count(bytes.size)
    }

    override fun appendCorrectionInput(bytes: ByteArray) {
        correctionInput.write(bytes)
        count(bytes.size)
        if (correctionInputRtcm3 != null && !solutionOwnership.owns(SessionArtifactFile.CORRECTION_INPUT_RTCM3)) {
            correctionInputRtcm3.writeBestEffort(bytes)
            count(bytes.size)
        }
    }

    override fun appendCorrectionMirror(bytes: ByteArray) {
        checkNotNull(correctionInputRtcm3) { "Correction mirror is disabled." }.write(bytes)
        count(bytes.size)
    }

    override fun appendCorrectionBoundary(record: String) {
        val index = checkNotNull(correctionIndex) { "Correction index storage is not enabled." }
        (correctionInput as? SessionDeferredOutput)?.prepare()
        correctionInput.flush()
        index.write(record.toByteArray(StandardCharsets.US_ASCII))
        index.flush()
        count(record.length)
    }

    override fun appendBaseCasterUploadRtcm(bytes: ByteArray) {
        baseCasterUploadRtcm3.write(bytes)
        count(bytes.size)
    }

    override fun appendEventJson(json: String) {
        synchronized(events) { events.writeJsonLine(json) }
        countJsonLine(json)
    }

    override fun flushEvents() { synchronized(events) { events.flush() } }

    override fun appendQualityLiveJson(json: String) {
        synchronized(qualityLive) { qualityLive.writeJsonLine(json) }
        countJsonLine(json)
    }

    override fun appendReceiverSolutionNmea(sentence: String) {
        receiverSolutionNmea.write(sentence.toByteArray(StandardCharsets.US_ASCII))
        countAscii(sentence)
    }

    override fun appendReceiverSolutionJson(json: String) {
        receiverSolution.writeJsonLine(json)
        countJsonLine(json)
    }

    override fun appendReceiverPppSolutionJson(json: String) {
        receiverPppSolution.writeJsonLine(json)
        countJsonLine(json)
    }

    override fun appendRtklibSolutionNmea(sentence: String) {
        rtklibSolutionNmea.write(sentence.toByteArray(StandardCharsets.US_ASCII))
        countAscii(sentence)
    }

    override fun appendRtklibSolutionPos(line: String) {
        rtklibSolutionPos.write(line.toByteArray(StandardCharsets.US_ASCII))
        countAscii(line)
    }

    override fun appendRtklibStatusJson(json: String) {
        rtklibStatus.writeJsonLine(json)
        countJsonLine(json)
    }

    override fun appendExtractedRtcm(bytes: ByteArray) {
        extractedRtcm.write(bytes)
        count(bytes.size)
    }

    override fun writeBasePositionJson(json: String) {
        val text = json.trimEnd() + "\n"
        writeText(SessionArtifactFile.BASE_POSITION_JSON.fileName, text)
        countUtf8(text)
    }

    override fun flush() {
        receiverRx.flush()
        txToReceiver.flush()
        correctionInput.flush()
        if (!solutionOwnership.owns(SessionArtifactFile.CORRECTION_INPUT_RTCM3)) correctionInputRtcm3.flushBestEffort()
        correctionIndex?.flush()
        events.flush()
        (solutionStreams + binarySidecars).forEach { (artifact, stream) ->
            if (artifact != SessionArtifactFile.CORRECTION_INPUT_RTCM3 && !solutionOwnership.owns(artifact)) {
                synchronized(stream) { stream.flush() }
            }
        }
    }

    override fun flushRaw() {
        if (rawCloseReport == null) receiverRx.flush()
    }

    override fun closeRaw(): SessionWriterCloseReport = synchronized(rawCloseLock) {
        rawCloseReport ?: SessionWriterCloseReport(buildList {
            closeStream(receiverRx, SessionArtifactFile.RECEIVER_RX_RAW, SessionWriterIssueCategory.RAW_RX,
                SessionWriterIssueSeverity.FATAL, this)
        }).also { rawCloseReport = it }
    }

    @Synchronized
    override fun closeAll(): SessionWriterCloseReport {
        return SessionWriterCloseReport(closeNonEventStreams().issues + closeEventStream().issues)
    }

    @Synchronized
    override fun closeNonEventStreams(): SessionWriterCloseReport {
        finalCloseReport?.let { return it }
        val issues = closeRaw().issues.toMutableList()
        closeStream(
            stream = txToReceiver,
            artifact = SessionArtifactFile.TX_TO_RECEIVER_RAW,
            category = SessionWriterIssueCategory.BINARY_SIDECAR,
            severity = SessionWriterIssueSeverity.DEGRADED,
            issues = issues,
        )
        closeStream(
            stream = correctionInput,
            artifact = SessionArtifactFile.CORRECTION_INPUT_RAW,
            category = SessionWriterIssueCategory.BINARY_SIDECAR,
            severity = SessionWriterIssueSeverity.DEGRADED,
            issues = issues,
        )
        closeOptionalStream(
            stream = correctionIndex,
            artifact = SessionArtifactFile.CORRECTION_SEGMENTS_JSONL,
            category = SessionWriterIssueCategory.STRUCTURED_SIDECAR,
            severity = SessionWriterIssueSeverity.DEGRADED,
            issues = issues,
        )
        (solutionStreams + binarySidecars).forEach { (artifact, stream) ->
            if (!solutionOwnership.owns(artifact) && (artifact != SessionArtifactFile.CORRECTION_INPUT_RTCM3 ||
                    correctionInputRtcm3 != null)) closeStream(
                stream, artifact, if (artifact in independentlyOwnedBinaryFiles) SessionWriterIssueCategory.BINARY_SIDECAR
                    else SessionWriterIssueCategory.LINE_SIDECAR, SessionWriterIssueSeverity.DEGRADED, issues,
            )
        }
        return SessionWriterCloseReport(issues).also { finalCloseReport = it }
    }

    override fun closeEventStream(): SessionWriterCloseReport = synchronized(events) {
        eventCloseReport?.let { return@synchronized it }
        val issues = mutableListOf<SessionWriterIssue>()
        closeStream(events, SessionArtifactFile.EVENTS_JSONL, SessionWriterIssueCategory.LINE_SIDECAR,
            SessionWriterIssueSeverity.DEGRADED, issues)
        SessionWriterCloseReport(issues).also { eventCloseReport = it }
    }

    override fun close() {
        val report = closeAll()
        if (report.issues.isNotEmpty()) {
            throw IOException(report.userMessage ?: "Session writer close failed")
        }
    }

    private fun count(bytes: Int) {
        count(bytes.toLong())
    }

    private fun count(bytes: Long) {
        totalBytes.addAndGet(bytes)
    }

    private fun countAscii(text: String) {
        count(text.toByteArray(StandardCharsets.US_ASCII).size)
    }

    private fun countUtf8(text: String) {
        count(text.toByteArray(StandardCharsets.UTF_8).size)
    }

    private fun countJsonLine(json: String) {
        countUtf8(json)
        count(1)
    }

    private fun writeText(fileName: String, text: String) {
        val uri = files[fileName] ?: createFile(fileName, fileMimeType(fileName))
        resolver.openOutputStream(uri, "wt")?.use { output ->
            output.write(text.toByteArray(StandardCharsets.UTF_8))
            output.flush()
        } ?: error("Unable to open SAF file for writing: $fileName")
    }

    private fun createFile(fileName: String, mimeType: String): Uri =
        DocumentsContract.createDocument(resolver, sessionUri, mimeType, fileName)
            ?.also { files[fileName] = it }
            ?: error("Unable to create SAF file: $fileName")

    companion object {
        fun open(
            resolver: ContentResolver,
            treeUri: Uri,
            sessionName: String,
            onSessionCreated: (Uri) -> Unit = {},
            solutionFiles: Set<SessionArtifactFile> = independentlyOwnedSolutionFiles,
            filePlan: SessionFilePlan = SessionFilePlan.raw(solutionFiles),
        ): SafRecordingSessionWriters {
            val rootDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
            val sessionUri = DocumentsContract.createDocument(
                resolver,
                rootDocumentUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                sessionName,
            ) ?: error("Unable to create SAF session folder.")
            onSessionCreated(sessionUri)

            val files = java.util.concurrent.ConcurrentHashMap<String, Uri>()
            fun create(fileName: String): Uri =
                DocumentsContract.createDocument(resolver, sessionUri, fileMimeType(fileName), fileName)
                    ?.also { files[fileName] = it }
                    ?: error("Unable to create SAF file: $fileName")

            val openedStreams = mutableListOf<OpenedSafStream>()
            fun openStream(artifact: SessionArtifactFile): OutputStream {
                val uri = try { create(artifact.fileName) }
                    catch (failure: Throwable) { throw SessionWriterOpenException(artifact.fileName, "create", failure) }
                val output = try { resolver.openOutputStream(uri, "wa")
                    ?: error("Unable to open SAF file for append: ${artifact.fileName}") }
                catch (failure: Throwable) { throw SessionWriterOpenException(artifact.fileName, "open", failure) }
                // Never retain an accepted RX tail or re-send a partial write on close.
                val unbuffered = artifact == SessionArtifactFile.RECEIVER_RX_RAW ||
                    artifact == SessionArtifactFile.TX_TO_RECEIVER_RAW
                return if (unbuffered) output else SessionBufferedOutput(output)
            }

            fun appendStream(artifact: SessionArtifactFile): OutputStream {
                val stream = if (filePlan.isDeferred(artifact)) SessionDeferredOutput { openStream(artifact) }
                    else openStream(artifact)
                openedStreams += OpenedSafStream(artifact, stream)
                return stream
            }

            fun appendPlanned(artifact: SessionArtifactFile): OutputStream =
                if (artifact in filePlan) appendStream(artifact) else UnselectedSolutionStream

            fun tryAppendStream(artifact: SessionArtifactFile): OutputStream? =
                if (artifact in filePlan) runCatching { appendStream(artifact) }.getOrNull() else null

            return try {
                SafRecordingSessionWriters(
                    resolver = resolver,
                    sessionUri = sessionUri,
                    files = files,
                    receiverRx = appendPlanned(SessionArtifactFile.RECEIVER_RX_RAW),
                    txToReceiver = appendPlanned(SessionArtifactFile.TX_TO_RECEIVER_RAW),
                    correctionInput = appendPlanned(SessionArtifactFile.CORRECTION_INPUT_RAW),
                    correctionInputRtcm3 = tryAppendStream(SessionArtifactFile.CORRECTION_INPUT_RTCM3),
                    baseCasterUploadRtcm3 = appendPlanned(SessionArtifactFile.BASE_CASTER_UPLOAD_RTCM3),
                    events = appendPlanned(SessionArtifactFile.EVENTS_JSONL),
                    qualityLive = appendPlanned(SessionArtifactFile.QUALITY_LIVE_JSONL),
                    receiverSolutionNmea = appendPlanned(SessionArtifactFile.RECEIVER_SOLUTION_NMEA),
                    receiverSolution = appendPlanned(SessionArtifactFile.RECEIVER_SOLUTION_JSONL),
                    receiverPppSolution = appendPlanned(SessionArtifactFile.RECEIVER_PPP_SOLUTION_JSONL),
                    rtklibSolutionNmea = appendPlanned(SessionArtifactFile.RTKLIB_SOLUTION_NMEA),
                    rtklibSolutionPos = appendPlanned(SessionArtifactFile.RTKLIB_SOLUTION_POS),
                    rtklibStatus = appendPlanned(SessionArtifactFile.RTKLIB_STATUS_JSONL),
                    extractedRtcm = appendPlanned(SessionArtifactFile.RTCM_EXTRACTED_RTCM3),
                    correctionIndex = tryAppendStream(SessionArtifactFile.CORRECTION_SEGMENTS_JSONL),
                )
            } catch (failure: Throwable) {
                openedStreams.forEach { target -> finaliseOpenedSafStream(target, failure) }
                throw failure
            }
        }
    }
}

private data class OpenedSafStream(
    val artifact: SessionArtifactFile,
    val stream: OutputStream,
)

private fun finaliseOpenedSafStream(target: OpenedSafStream, openingFailure: Throwable) {
    runCatching { target.stream.flush() }
        .onFailure { error -> openingFailure.addSuppressed(safCleanupFailure(target.artifact, "flush", error)) }
    runCatching { target.stream.close() }
        .onFailure { error -> openingFailure.addSuppressed(safCleanupFailure(target.artifact, "close", error)) }
}

private fun safCleanupFailure(artifact: SessionArtifactFile, operation: String, error: Throwable): IOException =
    SessionWriterCleanupException(artifact.fileName, operation, error)

private fun closeOptionalStream(
    stream: OutputStream?,
    artifact: SessionArtifactFile,
    category: SessionWriterIssueCategory,
    severity: SessionWriterIssueSeverity,
    issues: MutableList<SessionWriterIssue>,
) {
    stream ?: return
    closeStream(stream, artifact, category, severity, issues)
}

private fun closeStream(
    stream: OutputStream,
    artifact: SessionArtifactFile,
    category: SessionWriterIssueCategory,
    severity: SessionWriterIssueSeverity,
    issues: MutableList<SessionWriterIssue>,
) {
    runCatching { stream.flush() }.onFailure { error ->
        issues += SessionWriterIssue.fromFailure(
            artifact = artifact.fileName,
            category = category,
            severity = severity,
            operation = "flush",
            failure = error,
        )
    }
    runCatching { stream.close() }.onFailure { error ->
        issues += SessionWriterIssue.fromFailure(
            artifact = artifact.fileName,
            category = category,
            severity = severity,
            operation = "close",
            failure = error,
        )
    }
}

private fun OutputStream?.writeBestEffort(bytes: ByteArray) {
    this ?: return
    runCatching { write(bytes) }
}

private fun OutputStream?.flushBestEffort() {
    this ?: return
    runCatching { flush() }
}

private fun OutputStream?.closeBestEffort() {
    this ?: return
    runCatching { close() }
}

private fun OutputStream.writeJsonLine(json: String) {
    write(json.toByteArray(StandardCharsets.UTF_8))
    write('\n'.code)
}

private fun fileMimeType(fileName: String): String =
    when {
        fileName.endsWith(".json") -> "application/json"
        fileName.endsWith(".jsonl") -> "application/x-ndjson"
        fileName.endsWith(".txt") -> "text/plain"
        fileName.endsWith(".nmea") -> "text/plain"
        fileName.endsWith(".pos") -> "text/plain"
        else -> "application/octet-stream"
    }
