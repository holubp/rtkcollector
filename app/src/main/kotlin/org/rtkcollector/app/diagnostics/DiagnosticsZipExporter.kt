package org.rtkcollector.app.diagnostics

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import org.json.JSONObject
import java.io.CharArrayReader
import java.io.File
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.UUID
import java.util.Locale
import org.rtkcollector.app.BuildConfig
import java.util.concurrent.ConcurrentHashMap
import java.io.IOException

class DiagnosticsZipExporter(private val cacheDir: File) {
    private val shareDir: File = cacheDir.resolve("diagnostic-share")
    private val shareLock = shareLocks.computeIfAbsent(shareDir.absolutePath) { Any() }

    fun exportRuntimeLogs(store: DiagnosticsStore, status: DiagnosticsStatus): File =
        synchronized(shareLock) { snapshotExport(store, status, performance = false) }

    fun exportPerformanceLogs(store: DiagnosticsStore, status: DiagnosticsStatus): File =
        synchronized(shareLock) { snapshotExport(store, status, performance = true) }

    fun deleteTemporaryShares() = synchronized(shareLock) {
        shareDir.listFiles().orEmpty().filter { System.currentTimeMillis() - it.lastModified() >= SHARE_GRACE_MILLIS }
            .forEach { check(it.delete()) { "Unable to remove expired diagnostic share." } }
    }

    private fun snapshotExport(store: DiagnosticsStore, status: DiagnosticsStatus, performance: Boolean): File {
        deleteTemporaryShares()
        if (shareDir.listFiles().orEmpty().size >= 3) {
            throw IOException("Three recently shared log copies are still reserved for recipients. Try again after one hour.")
        }
        val current = store.status(status.runtimeLoggingEnabled, status.performanceMonitoringEnabled, status.level)
        store.applyRetention(current.retention)
        check(cacheDir.mkdirs() || cacheDir.isDirectory)
        val preflight = store.status(status.runtimeLoggingEnabled, status.performanceMonitoringEnabled, status.level)
        val inputBytes = if (performance) preflight.performanceBytes else preflight.runtimeBytes + preflight.essentialBytes
        if (cacheDir.usableSpace < inputBytes * 2 + 64_000_000L) {
            throw IOException("Not enough free space to share diagnostics safely. Free storage and retry.")
        }
        val snapshot = cacheDir.resolve("diagnostic-snapshot-${UUID.randomUUID()}")
        try {
            val (files, retained) = store.snapshotWithStatus(snapshot, performance, status)
            return export(if (performance) "rtkcollector-performance-logs" else "rtkcollector-runtime-logs",
                if (performance) "performance-summary.json" else "diagnostic-summary.json",
                retained.toSummaryJson(if (performance) "performance" else "runtime"), files)
        } finally { snapshot.deleteRecursively() }
    }

    private fun export(
        namePrefix: String,
        summaryName: String,
        summary: String,
        files: List<Pair<String, File>>,
    ): File {
        shareDir.mkdirs()
        val zip = shareDir.resolve("$namePrefix-${UUID.randomUUID()}.zip")
        try { ZipOutputStream(zip.outputStream().buffered()).use { out ->
            out.putTextEntry(
                "README.txt",
                "Minimal evidence is always on. Verbose/Debug logs are optional and may span sessions. Exports retain recognized diagnostic codes and safe fields, not original messages or unrecognized fields. Session recordings are shared separately.\n",
            )
            var omitted = 0
            files.forEach { (entryName, file) ->
                if (file.isFile) {
                    out.putNextEntry(ZipEntry(entryName))
                    omitted += out.putSanitizedRecords(file, performance = entryName.startsWith("performance/"))
                    out.closeEntry()
                }
            }
            out.putTextEntry(summaryName, JSONObject(summary).put("exportOmittedRecords", omitted).toString(2))
        } } catch (error: Exception) { zip.delete(); throw error }
        return zip
    }

    companion object {
        private const val SHARE_GRACE_MILLIS = 3_600_000L
        private val shareLocks = ConcurrentHashMap<String, Any>()
    }
}

// BufferedReader.readLine is unbounded; old retained records may predate current limits.
private fun ZipOutputStream.putSanitizedRecords(file: File, performance: Boolean): Int {
    var omitted = 0
    val input = CharArray(MAX_DIAGNOSTIC_LINE)
    val readBuffer = CharArray(4096)
    val sanitized = BoundedDiagnosticJson()
    file.bufferedReader(Charsets.UTF_8).use { reader ->
        var length = 0
        var oversized = false
        fun emit() {
            if (length == 0 && !oversized) return
            if (!oversized && sanitized.parse(input, length, performance)) sanitized.writeTo(this)
            else {
                write(RuntimeDiagnosticRecord(System.currentTimeMillis(), DiagnosticCategory.APP,
                    "NOTICE", "Unrecognized, malformed or oversized retained diagnostic record omitted.", code = "diagnostic-export-omission")
                    .toJsonLine().toByteArray(Charsets.UTF_8))
                omitted++
            }
            write('\n'.code)
            length = 0
            oversized = false
        }
        while (true) {
            val count = reader.read(readBuffer)
            if (count < 0) break
            for (index in 0 until count) {
                val character = readBuffer[index]
                if (character == '\n') emit()
                else if (length < input.size) input[length++] = character
                else oversized = true
            }
        }
        emit()
    }
    return omitted
}

private const val MAX_DIAGNOSTIC_LINE = 16_384

// Stage one valid record before touching the archive: malformed or oversized
// input must never leave a partial JSON object in an exported line.
private class BoundedDiagnosticJson : Writer() {
    private val chars = CharArray(MAX_DIAGNOSTIC_LINE)
    private val charBuffer = CharBuffer.wrap(chars)
    private val utf8 = ByteBuffer.allocate(MAX_DIAGNOSTIC_LINE)
    private val encoder = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPLACE)
    private var size = 0

    fun parse(input: CharArray, length: Int, performance: Boolean): Boolean = runCatching {
        size = 0
        JsonReader(CharArrayReader(input, 0, length)).use { source ->
            source.strictness = Strictness.STRICT
            check(source.peek() == JsonToken.BEGIN_OBJECT)
            JsonWriter(this).use { destination ->
                destination.strictness = Strictness.STRICT
                destination.serializeNulls = true
                writeDiagnosticProjection(source, destination, performance)
                check(source.peek() == JsonToken.END_DOCUMENT)
            }
        }
        charBuffer.clear()
        charBuffer.limit(size)
        utf8.clear()
        encoder.reset()
        encoder.encode(charBuffer, utf8, true).isUnderflow && encoder.flush(utf8).isUnderflow
    }.getOrDefault(false)

    fun writeTo(destination: ZipOutputStream) = destination.write(utf8.array(), 0, utf8.position())

    override fun write(value: Int) { requireCapacity(1); chars[size++] = value.toChar() }
    override fun write(value: CharArray, offset: Int, count: Int) {
        requireCapacity(count)
        value.copyInto(chars, size, offset, offset + count)
        size += count
    }
    override fun write(value: String, offset: Int, count: Int) {
        requireCapacity(count)
        value.toCharArray(chars, size, offset, offset + count)
        size += count
    }
    override fun flush() = Unit
    override fun close() = Unit

    private fun requireCapacity(count: Int) {
        if (count > chars.size - size) throw IOException("Sanitized diagnostic record exceeds the output limit.")
    }
}

// Retained files may predate source redaction. Never copy a key or value merely
// because it parses as JSON, including ordinary strings in legacy messages.
private fun writeDiagnosticProjection(source: JsonReader, destination: JsonWriter, performance: Boolean) {
    source.beginObject()
    destination.beginObject()
    val keys = hashSetOf<String>()
    var code: String? = null
    var recognizedVersion = false
    var timestamp = false
    var offsetPresent = false
    var offset: Long? = null
    while (source.hasNext()) {
        val key = source.nextName()
        check(keys.add(key))
        val token = source.peek()
        when {
            key == "timestampMillis" && token == JsonToken.NUMBER -> {
                val value = source.nextString().toLongOrNull()
                if (value != null && value >= 0) {
                    destination.name(key).value(value)
                    timestamp = true
                }
            }
            performance -> if (key in PERFORMANCE_NUMBERS && token == JsonToken.NUMBER) {
                source.nextString().toLongOrNull()?.takeIf { it >= 0 }?.let { destination.name(key).value(it) }
            } else source.skipValue()
            key == "schemaVersion" && token == JsonToken.NUMBER -> {
                recognizedVersion = source.nextString() == "1"
                if (recognizedVersion) destination.name(key).value(1)
            }
            key == "type" && token == JsonToken.STRING -> {
                code = source.nextString().takeIf(EXPORT_CODES::contains)
                code?.let { destination.name(key).value(it) }
            }
            key == "rxOffsetBytes" && token == JsonToken.NULL -> {
                source.nextNull()
                offsetPresent = true
            }
            key == "rxOffsetBytes" && token == JsonToken.NUMBER -> {
                offset = source.nextString().toLongOrNull()?.takeIf { it >= 0 }
                offsetPresent = offset != null
            }
            key == "attributes" && token == JsonToken.BEGIN_OBJECT -> {
                source.beginObject()
                destination.name(key).beginObject()
                val attributes = hashSetOf<String>()
                while (source.hasNext()) {
                    val attribute = source.nextName()
                    check(attributes.add(attribute))
                    writeDiagnosticField(source, destination, attribute)
                }
                source.endObject()
                destination.endObject()
            }
            else -> writeDiagnosticField(source, destination, key)
        }
    }
    source.endObject()
    check(timestamp && (performance || recognizedVersion && code != null))
    if (!performance) destination.name("message").value(code)
    if (code == "base-caster-upload-frame-dropped" && offsetPresent) {
        destination.name("rxOffsetBytes")
        if (offset == null) destination.nullValue() else destination.value(offset)
    }
    destination.endObject()
}

private fun writeDiagnosticField(source: JsonReader, destination: JsonWriter, key: String) {
    when (source.peek()) {
        JsonToken.NUMBER -> if (key in DIAGNOSTIC_NUMBERS) {
            source.nextString().toLongOrNull()?.let { destination.name(key).value(it) }
        } else if (key in DIAGNOSTIC_RATES) {
            source.nextString().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
                ?.let { destination.name(key).value(it) }
        } else source.skipValue()
        JsonToken.BOOLEAN -> if (key in DIAGNOSTIC_BOOLEANS) destination.name(key).value(source.nextBoolean())
            else source.skipValue()
        JsonToken.STRING -> {
            val value = source.nextString()
            val safe = when (key) {
                in DIAGNOSTIC_NUMBERS -> value.toLongOrNull() != null
                in DIAGNOSTIC_IDS -> value.toLongOrNull() != null || DIAGNOSTIC_UUID.matches(value)
                "category" -> value in EXPORT_CATEGORIES
                "severity" -> value in EXPORT_SEVERITIES
                "causeCode" -> value in EXPORT_CAUSES
                "cuePhase" -> value in EXPORT_CUE_PHASES
                "repeatedCode" -> value in EXPORT_CODES
                "stage" -> value in EXPORT_STARTUP_STAGES
                "controlId" -> value in EXPORT_STOP_CONTROLS
                "reason" -> value == "invalid-rtcm-crc" || value == "CLOSE_FAILED" || value in EXPORT_CAUSES
                "stopReason" -> value in EXPORT_STOP_REASONS
                "state" -> value in EXPORT_UPLOAD_STATES
                "level" -> value in EXPORT_LEVELS
                else -> isSafeExportFailureField(key, value)
            }
            if (safe) destination.name(key).value(value)
        }
        else -> source.skipValue()
    }
}

private val EXPORT_CODES = DiagnosticCode.entries.mapTo(mutableSetOf()) { it.wireCode } +
    RecoveryStage.entries.map { "recovery-" + it.name.lowercase(Locale.ROOT).replace('_', '-') } +
    setOf("runtime-diagnostic", "diagnostic-repeat-summary", "diagnostic-export-omission",
        "base-caster-upload", "base-caster-upload-started", "base-caster-upload-audit-overflow", "base-caster-upload-final",
        "base-caster-upload-frame-dropped", "capture-started", "correction-dial", "correction-mirror-backpressure",
        "logging-level", "logging-level-changed", "ntrip-config-updated", "ntrip-corrections-recovered",
        "ntrip-corrections-stalled", "ntrip-next-selection-not-updated", "ntrip-reconnect-deferred", "ntrip-reconnect-failed",
        "ntrip-reconnect-requested", "ntrip-state-changed", "persistent-receiver-write-failed",
        "persistent-receiver-write-started", "persistent-receiver-write-succeeded", "raw-storage-failed",
        "receiver-protocol-recovered", "receiver-protocol-stalled", "receiver-rx-recovered", "receiver-rx-stalled",
        "receiver-stream-verified", "receiver-tx-generation", "recording-alarm-state", "session-created", "session-recovery-assessed",
        "shutdown-command-failed", "shutdown-commands-finished", "shutdown-producers-stopped", "shutdown-started",
        "solution-saving-failed", "start-accepted", "start-failed", "startup-stage", "stop-confirmation",
        "stop-contributing-cause", "stop-finalized", "stop-requested", "stop-source",
        "usb-reconnect-failed", "usb-reconnect-pending", "usb-reconnect-succeeded",
        "advisory-async-error", "advisory-consumer-error", "advisory-queue-drop-summary", "advisory-queue-dropped")
private val EXPORT_CATEGORIES = DiagnosticCategory.entries.mapTo(mutableSetOf()) { it.name }
private val EXPORT_CAUSES = DiagnosticCause.entries.mapTo(mutableSetOf()) { it.name }
private val EXPORT_STOP_REASONS = org.rtkcollector.app.recording.RecordingStopReason.entries.mapTo(mutableSetOf()) { it.name }
private val EXPORT_UPLOAD_STATES = org.rtkcollector.core.correction.NtripConnectionState.entries.mapTo(mutableSetOf()) { it.name } +
    setOf("IDLE", "DEGRADED", "RECONNECT_WAIT", "TLS_ERROR", "AUTH_ERROR", "STOPPED")
private val EXPORT_CUE_PHASES = org.rtkcollector.app.alarms.CuePhase.entries.mapTo(mutableSetOf()) { it.name }
private val EXPORT_LEVELS = DiagnosticLevel.entries.mapTo(mutableSetOf()) { it.name }
private val EXPORT_SEVERITIES = DiagnosticSeverity.entries.mapTo(mutableSetOf()) { it.name } +
    setOf("NOTICE", "DEBUG", "WARN", "DEGRADED")
private val EXPORT_STARTUP_STAGES = setOf("accepted", "capture-started", "failed", "canceled", "receiver-open", "storage-open",
    "init-commands", "baud-switch", "mode-commands", "rate-attempt", "rate-verified", "rate-inconclusive",
    "device-baud-switch", "host-baud", "rx-drain")
private val EXPORT_STOP_CONTROLS = setOf("home", "settings-recovery")
private val PERFORMANCE_NUMBERS = setOf("receiverRxBytes", "correctionInputBytes", "txToReceiverBytes",
    "sessionTotalBytes", "heapUsedBytes", "heapMaxBytes", "threadCount", "mockLastIntervalMs")
private val DIAGNOSTIC_NUMBERS = setOf("elapsedRealtimeMillis", "rxEnd", "correctionEnd", "frameBytes", "messageType",
    "additional", "firstRepeatMs", "lastRepeatMs", "droppedRecords", "writeFailures", "truncatedRecords",
    "summarizedRepeats", "staleForMillis", "bytesSinceLastValidFrame", "receiverRxBytes", "txBytes", "correctionBytes",
    "generation", "configurationRevision", "commandCount", "processId", "startupGeneration", "stageElapsedMillis",
    "playbackAttempt", "cueDueElapsedMs", "alarmEpisodeRevision", "speechPreparation", "sourceTimestampMillis",
    "uploadedBytes", "droppedBytes")
private val DIAGNOSTIC_BOOLEANS = setOf("ntripEnabled", "rtklibEnabled", "usernamePresent")
private val DIAGNOSTIC_RATES = setOf("bitrateKbps", "rtcmHz")
private val DIAGNOSTIC_IDS = setOf("sessionId", "ownerId", "incidentId", "requestId", "correlationId", "processInstanceId")
private val DIAGNOSTIC_UUID = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

private fun DiagnosticsStatus.toSummaryJson(kind: String): String =
    JSONObject()
        .put("kind", kind)
        .put("schemaVersion", 1)
        .put("appVersion", BuildConfig.VERSION_NAME)
        .put("level", level.name)
        .put("optionalCapBytes", retention.maxOptionalBytes)
        .put("optionalAgeDays", retention.maxOptionalAgeDays)
        .put("essentialBytes", essentialBytes)
        .put("droppedRecords", droppedRecords)
        .put("writeFailures", writeFailures)
        .put("summarizedRepeats", summarizedRepeats)
        .put("truncatedRecords", truncatedRecords)
        .put("runtimeLoggingEnabled", runtimeLoggingEnabled)
        .put("performanceMonitoringEnabled", performanceMonitoringEnabled)
        .put("runtimeBytes", runtimeBytes)
        .put("performanceBytes", performanceBytes)
        .put("runtimeFiles", runtimeFiles)
        .put("performanceFiles", performanceFiles)
        .toString(2)

private fun ZipOutputStream.putTextEntry(name: String, text: String) {
    putNextEntry(ZipEntry(name))
    write(text.toByteArray(Charsets.UTF_8))
    closeEntry()
}
