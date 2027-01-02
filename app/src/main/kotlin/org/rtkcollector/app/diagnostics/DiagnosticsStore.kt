package org.rtkcollector.app.diagnostics

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class DiagnosticsStore(
    private val appFilesDir: File,
    private val maxRuntimeBytes: Long = 10_000_000L,
    private val maxPerformanceBytes: Long = 1_000_000L,
    private val clock: () -> Long = System::currentTimeMillis,
    private val retentionProvider: (() -> DiagnosticsRetention)? = null,
) {
    private val diagnosticsDir: File = appFilesDir.resolve("diagnostics")
    private val runtimeDir: File = diagnosticsDir.resolve("runtime")
    private val essentialDir: File = diagnosticsDir.resolve("essential")
    private val performanceDir: File = diagnosticsDir.resolve("performance")
    private val runtimeFile: File = runtimeDir.resolve("runtime.jsonl")
    private val performanceFile: File = performanceDir.resolve("performance.jsonl")
    private val shared = stores.computeIfAbsent(diagnosticsDir.absolutePath) { SharedState() }
    internal val diagnosticWork get() = shared.work
    internal val optionalDiagnosticWork get() = shared.optionalWork
    internal fun generation(): Long = shared.generation.get()
    internal var observeJournal: DiagnosticJournalObserver? = null
    private var retention = DiagnosticsRetention(maxRuntimeBytes)

    fun appendRuntime(enabled: Boolean, record: RuntimeDiagnosticRecord) = appendRuntime(enabled, record, generation())
    internal fun appendRuntime(enabled: Boolean, record: RuntimeDiagnosticRecord, generation: Long): Unit = synchronized(shared) {
        if (enabled && generation == shared.generation.get()) {
            retention = retentionProvider?.invoke() ?: retention
            appendBounded(runtimeDir, runtimeFile, record.toJsonLine(::noteTruncated),
                retention.maxOptionalBytes, retention.maxOptionalAgeDays)
        }
    }

    fun appendPerformance(enabled: Boolean, sample: PerformanceDiagnosticSample) = appendPerformance(enabled, sample, generation())
    internal fun appendPerformance(enabled: Boolean, sample: PerformanceDiagnosticSample, generation: Long): Unit = synchronized(shared) {
        if (enabled && generation == shared.generation.get()) appendBounded(performanceDir, performanceFile, sample.toJsonLine(), maxPerformanceBytes)
    }

    fun appendEssential(record: RuntimeDiagnosticRecord) = appendEssential(record, generation())
    internal fun appendEssential(record: RuntimeDiagnosticRecord, generation: Long): Unit = synchronized(shared) {
        if (generation == shared.generation.get()) appendBounded(essentialDir, essentialDir.resolve("essential.jsonl"), record.toJsonLine(::noteTruncated), 1_000_000L)
    }

    fun appendEssentialJson(json: String) = appendEssentialJson(json, generation())
    internal fun appendEssentialJson(json: String, generation: Long): Unit = synchronized(shared) {
        if (generation == shared.generation.get()) appendBounded(essentialDir, essentialDir.resolve("essential.jsonl"), json, 1_000_000L)
    }

    internal fun appendDiagnosticBatch(batch: DiagnosticBatch, essential: Boolean, generation: Long = generation()): Boolean = synchronized(shared) {
        if (generation != shared.generation.get()) return@synchronized false
        val json = if (batch.additional == 0L) batch.first.toRecord().toJsonLine(::noteTruncated)
            else batch.toSummaryJson()
        val weight = batch.additional.coerceAtLeast(1L)
        val stored = if (essential) appendBounded(essentialDir, essentialDir.resolve("essential.jsonl"), json, 1_000_000L,
            lossWeight = weight)
        else {
            retention = retentionProvider?.invoke() ?: retention
            appendBounded(runtimeDir, runtimeFile, json, retention.maxOptionalBytes, retention.maxOptionalAgeDays,
                lossWeight = weight)
        }
        if (stored) {
            shared.repeats.addAndGet(batch.additional)
        }
        stored
    }

    fun applyRetention(policy: DiagnosticsRetention): Unit = synchronized(shared) {
        retention = policy
        reconcile(runtimeDir, policy.maxOptionalBytes, policy.maxOptionalAgeDays, clock())
    }

    fun status(
        runtimeEnabled: Boolean,
        performanceEnabled: Boolean,
        level: DiagnosticLevel = if (runtimeEnabled) DiagnosticLevel.VERBOSE else DiagnosticLevel.MINIMAL,
    ): DiagnosticsStatus = synchronized(shared) {
        DiagnosticsStatus(
            runtimeLoggingEnabled = runtimeEnabled,
            performanceMonitoringEnabled = performanceEnabled,
            runtimeBytes = runtimeDir.totalBytes(),
            performanceBytes = performanceDir.totalBytes(),
            runtimeFiles = runtimeDir.fileCount(),
            performanceFiles = performanceDir.fileCount(),
            level = level,
            retention = retentionProvider?.invoke() ?: retention,
            essentialBytes = essentialDir.totalBytes(),
            essentialFiles = essentialDir.fileCount(),
            droppedRecords = shared.dropped.get(),
            writeFailures = shared.failures.get(),
            summarizedRepeats = shared.repeats.get(),
            truncatedRecords = shared.truncated.get(),
        )
    }

    fun runtimeFiles(): List<File> = synchronized(shared) { files(runtimeDir) }

    fun performanceFiles(): List<File> = synchronized(shared) { files(performanceDir) }

    fun deleteDiagnostics() = synchronized(shared) {
        shared.generation.incrementAndGet()
        listOf(runtimeDir, essentialDir, performanceDir).forEach {
            shared.bounds.remove(it)
            if (it.exists()) check(it.deleteRecursively()) { "Unable to delete diagnostic logs." }
        }
    }

    // Copy bounded files before ZIP streaming; no raw-capture code uses this lock.
    fun snapshot(destination: File, performance: Boolean): List<Pair<String, File>> = synchronized(shared) {
        copySnapshot(destination, performance)
    }

    internal fun snapshotWithStatus(destination: File, performance: Boolean, requested: DiagnosticsStatus):
        Pair<List<Pair<String, File>>, DiagnosticsStatus> = synchronized(shared) {
        applyRetention(retentionProvider?.invoke() ?: retention)
        val captured = status(requested.runtimeLoggingEnabled, requested.performanceMonitoringEnabled, requested.level)
        copySnapshot(destination, performance) to captured
    }

    private fun copySnapshot(destination: File, performance: Boolean): List<Pair<String, File>> {
        check(destination.mkdirs() || destination.isDirectory)
        val dirs = if (performance) listOf(performanceDir) else listOf(essentialDir, runtimeDir)
        return dirs.flatMap { dir -> files(dir).map { file ->
            val name = "${dir.name}/${file.name}"
            val copy = destination.resolve(name)
            val parent = checkNotNull(copy.parentFile)
            check(parent.mkdirs() || parent.isDirectory)
            file.copyTo(copy, overwrite = true)
            name to copy
        } }
    }

    fun noteDropped() { shared.dropped.incrementAndGet() }
    fun noteWriteFailure() { noteWriteFailures(1) }
    internal fun noteWriteFailures(count: Long) { shared.failures.addAndGet(count) }
    internal fun writeFailureCount(): Long = shared.failures.get()
    private fun noteTruncated() { shared.truncated.incrementAndGet() }

    private fun appendBounded(
        directory: File, file: File, line: String, maxBytes: Long, days: Int = Int.MAX_VALUE, lossWeight: Long = 1L,
    ): Boolean {
        check(directory.mkdirs() || directory.isDirectory)
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        val fileCap = (maxBytes / 4).coerceAtLeast(minOf(maxBytes, 1024L))
        if (bytes.size > minOf(fileCap, 16_384)) { shared.dropped.addAndGet(lossWeight); return false }
        val now = clock()
        try {
            observeJournal?.beforeAppend()
            val known = shared.bounds[directory]?.takeIf {
                it.maxBytes == maxBytes && it.days == days && now >= it.checkedAt &&
                    now - it.checkedAt < RETENTION_RECHECK_MS
            } ?: reconcile(directory, maxBytes, days, now)
            val rotated = file.length() + bytes.size > fileCap
            if (rotated) {
                val name = file.nameWithoutExtension
                val oldest = directory.resolve("$name-3.jsonl")
                if (oldest.exists()) check(oldest.delete())
                for (index in 2 downTo 1) {
                    val old = directory.resolve("$name-$index.jsonl")
                    if (old.exists()) check(old.renameTo(directory.resolve("$name-${index + 1}.jsonl")))
                }
                if (file.exists()) check(file.renameTo(directory.resolve("$name-1.jsonl")))
            }
            file.appendBytes(bytes)
            check(file.setLastModified(now))
            val total = known.totalBytes + bytes.size
            if (rotated || total > maxBytes) reconcile(directory, maxBytes, days, now)
            else shared.bounds[directory] = known.copy(totalBytes = total)
            if (rotated) observeJournal?.rotated()
            return true
        } catch (failure: Exception) {
            shared.bounds.remove(directory)
            throw failure
        }
    }

    private fun reconcile(directory: File, cap: Long, days: Int, now: Long): Bounds {
        shared.bounds.remove(directory)
        val retained = files(directory).filter {
            if (now - it.lastModified() <= days * 86_400_000L) true
            else {
                check(it.delete()) { "Unable to expire diagnostic log." }
                false
            }
        }
        // Rotation numbers reflect write order even if the device wall clock moved backwards.
        val ordered = retained.sortedWith(compareByDescending<File> { rotationGeneration(it) }
            .thenBy { it.lastModified() }.thenBy { it.name })
        var total = ordered.sumOf(File::length)
        ordered.forEach { if (total > cap) { val size = it.length(); check(it.delete()); total -= size } }
        return Bounds(total, cap, days, now).also { shared.bounds[directory] = it }
    }

    private fun files(directory: File): List<File> = directory.listFiles()?.filter(File::isFile).orEmpty()
    private fun rotationGeneration(file: File): Int =
        file.nameWithoutExtension.substringAfterLast('-', "").toIntOrNull() ?: 0
    private data class Bounds(val totalBytes: Long, val maxBytes: Long, val days: Int, val checkedAt: Long)
    private class SharedState {
        val generation = AtomicLong()
        val dropped = AtomicLong()
        val failures = AtomicLong()
        val repeats = AtomicLong()
        val truncated = AtomicLong()
        val work by lazy { RuntimeDiagnosticWork() }
        val optionalWork by lazy { RuntimeDiagnosticWork(essential = false) }
        val bounds = mutableMapOf<File, Bounds>()
    }
    companion object {
        private val stores = ConcurrentHashMap<String, SharedState>()
        private const val RETENTION_RECHECK_MS = 60_000L
    }
}

// Internal test seam: admission callbacks must not block. Sink callbacks run on
// the journal worker and may hold or fail actual storage in hosted tests.
internal interface DiagnosticJournalObserver {
    fun admitted(occupancy: Int, capacity: Int) = Unit
    fun beforeAppend() = Unit
    fun waitingForSnapshot() = Unit
    fun rotated() = Unit
    fun written(batch: DiagnosticBatch, persisted: Boolean) = Unit
}

private fun File.totalBytes(): Long =
    walkExistingFiles().sumOf(File::length)

private fun File.fileCount(): Int =
    walkExistingFiles().count()

private fun File.walkExistingFiles(): Sequence<File> =
    if (exists()) walkTopDown().filter(File::isFile) else emptySequence()
