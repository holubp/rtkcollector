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
                "Minimal evidence is always on. Verbose/Debug logs are optional and may span sessions. Known credential forms are redacted. Session recordings are shared separately.\n",
            )
            var omitted = 0
            files.forEach { (entryName, file) ->
                if (file.isFile) {
                    out.putNextEntry(ZipEntry(entryName))
                    omitted += out.putSanitizedRecords(file)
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
private fun ZipOutputStream.putSanitizedRecords(file: File): Int {
    var omitted = 0
    val input = CharArray(MAX_DIAGNOSTIC_LINE)
    val readBuffer = CharArray(4096)
    val sanitized = BoundedDiagnosticJson()
    file.bufferedReader(Charsets.UTF_8).use { reader ->
        var length = 0
        var oversized = false
        fun emit() {
            if (length == 0 && !oversized) return
            if (!oversized && sanitized.parse(input, length)) sanitized.writeTo(this)
            else {
                write(RuntimeDiagnosticRecord(System.currentTimeMillis(), DiagnosticCategory.APP,
                    "NOTICE", "Malformed or oversized retained diagnostic record omitted.", code = "diagnostic-export-omission")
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

    fun parse(input: CharArray, length: Int): Boolean = runCatching {
        size = 0
        JsonReader(CharArrayReader(input, 0, length)).use { source ->
            source.strictness = Strictness.STRICT
            check(source.peek() == JsonToken.BEGIN_OBJECT)
            JsonWriter(this).use { destination ->
                destination.strictness = Strictness.STRICT
                writeSanitizedValue(source, destination, depth = 0)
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

private fun writeSanitizedValue(source: JsonReader, destination: JsonWriter, depth: Int) {
    if (depth > DIAGNOSTIC_REDACTION_DEPTH) {
        source.skipValue()
        destination.value("<omitted>")
        return
    }
    when (source.peek()) {
        JsonToken.BEGIN_OBJECT -> {
            source.beginObject()
            destination.beginObject()
            val keys = hashSetOf<String>()
            while (source.hasNext()) {
                val key = source.nextName()
                check(keys.add(key))
                destination.name(key)
                if (isDiagnosticSecretKey(key)) {
                    source.skipValue()
                    destination.value("<redacted>")
                } else writeSanitizedValue(source, destination, depth + 1)
            }
            source.endObject()
            destination.endObject()
        }
        JsonToken.BEGIN_ARRAY -> {
            source.beginArray()
            destination.beginArray()
            while (source.hasNext()) writeSanitizedValue(source, destination, depth + 1)
            source.endArray()
            destination.endArray()
        }
        JsonToken.STRING -> destination.value(normalizeDiagnosticJsonValue(source.nextString(), depth + 1))
        // The strict reader has already validated this token as a JSON number.
        JsonToken.NUMBER -> destination.jsonValue(source.nextString())
        JsonToken.BOOLEAN -> destination.value(source.nextBoolean())
        JsonToken.NULL -> { source.nextNull(); destination.nullValue() }
        else -> error("Invalid diagnostic JSON value.")
    }
}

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
