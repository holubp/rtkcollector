package org.rtkcollector.app.recording

import java.io.BufferedReader
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipFile
import org.json.JSONObject
import org.rtkcollector.app.profile.ExportStorage
import org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry
import org.rtkcollector.core.session.ArchiveIntegrity
import org.rtkcollector.core.session.ArchiveManifest
import org.rtkcollector.core.session.ArchiveIntegrityPolicy
import org.rtkcollector.core.session.ArchiveSourceFile
import org.rtkcollector.core.session.SessionArtifactFile.*

/** Only run off the capture path. A crash may leave duplicate copies, never a dependency on replay. */
internal object CompactSessionExports {
    const val PACK = "recorded-exports.zip"
    const val MIRROR_DIGEST = "correction-input.rtcm3.sha256"
    private val jsonNames = listOf(RECEIVER_SOLUTION_JSONL, RECEIVER_PPP_SOLUTION_JSONL, QUALITY_LIVE_JSONL).map { it.fileName }
    private val allowed = jsonNames + RECEIVER_SOLUTION_NMEA.fileName
    private val limits = ArchiveIntegrityPolicy(maxEntries = allowed.size, maxPathDepth = 1)

    // Best effort only. Do not retain a service, wait for disk I/O on Stop, or build up a backlog.
    private val worker by lazy {
        ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue(2), { task ->
            Thread(task, "export-packing").apply { priority = Thread.MIN_PRIORITY }
        }, ThreadPoolExecutor.DiscardPolicy())
    }

    fun schedule(location: String, storage: ExportStorage) {
        runCatching {
            worker.execute {
                runCatching { compact(Paths.get(location), storage) }
                    .onFailure { android.util.Log.w("RtkCollector", "Export packing skipped: ${it.javaClass.simpleName}") }
            }
        }
    }

    fun isPacked(dir: Path) = Files.exists(dir.resolve(PACK), NOFOLLOW_LINKS) ||
        Files.exists(dir.resolve(MIRROR_DIGEST), NOFOLLOW_LINKS)

    fun hasReceiverNmea(dir: Path): Boolean {
        val pack = dir.resolve(PACK)
        if (!Files.isRegularFile(pack, NOFOLLOW_LINKS)) return false
        return runCatching {
            ZipFile(pack.toFile()).use { (it.getEntry(RECEIVER_SOLUTION_NMEA.fileName)?.size ?: 0L) > 0L }
        }.getOrDefault(false)
    }

    /** Share one entry directly into a temporary cache file, without altering the recording. */
    fun copyReceiverNmea(dir: Path, cache: Path) {
        withPackedEntry(dir, RECEIVER_SOLUTION_NMEA.fileName) { input ->
            requireNotNull(input) { "No recorded receiver NMEA." }
            Files.newOutputStream(cache).use { output -> input.copyTo(output, 64 * 1024) }
        }
    }

    /** Prefer the recorded copy over a loose replay. Never expand a session just to screen it. */
    fun <T> withReceiverSolution(dir: Path, read: (BufferedReader?) -> T): T {
        val name = RECEIVER_SOLUTION_JSONL.fileName
        return withPackedEntry(dir, name) { input ->
            val loose = dir.resolve(name)
            when {
                input != null -> read(input.bufferedReader())
                Files.isRegularFile(loose, NOFOLLOW_LINKS) -> Files.newBufferedReader(loose).use(read)
                else -> read(null)
            }
        }
    }

    // Callers stage their outputs until this returns. ZipFile streams need an explicit CRC check.
    private fun <T> withPackedEntry(dir: Path, name: String, read: (InputStream?) -> T): T {
        val pack = dir.resolve(PACK)
        if (Files.notExists(pack, NOFOLLOW_LINKS)) return read(null)
        require(Files.isRegularFile(pack, NOFOLLOW_LINKS)) { "Invalid recorded export pack." }
        return ZipFile(pack.toFile()).use { zip ->
            require(zip.size() in 1..allowed.size) { "Invalid recorded export count." }
            val names = zip.entries().asSequence().map { it.name }.toSet()
            require(names.size == zip.size() && names.all { it in allowed }) { "Invalid recorded export names." }
            val entry = zip.getEntry(name) ?: return@use read(null)
            require(entry.size in 1..limits.maxEntryUncompressedBytes && entry.compressedSize > 0 &&
                (entry.size - 1) / limits.maxCompressionRatio < entry.compressedSize) { "Invalid packed $name size." }
            val crc = CRC32()
            var total = 0L
            val checked = object : CheckedInputStream(zip.getInputStream(entry), crc) {
                override fun read(): Int = super.read().also {
                    if (it >= 0) account(1)
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    super.read(buffer, offset, length).also { if (it > 0) account(it) }

                private fun account(count: Int) {
                    total += count
                    require(total <= entry.size) { "Packed $name exceeds its declared size." }
                }
            }
            checked.use { input ->
                val result = read(input)
                // A disordered timeline may stop the screen early. Verify the rest as well.
                val buffer = ByteArray(8192)
                while (input.read(buffer) != -1) Unit
                require(total == entry.size && crc.value == entry.crc) { "Packed $name failed verification." }
                result
            }
        }
    }

    fun compact(dir: Path, storage: ExportStorage) {
        if (storage == ExportStorage.FULL) return
        ActiveRecordingSessionRegistry.withDestructiveOperation(dir.toString(), "compact") {
            val metadata = metadata(dir)
            if (ActiveRecordingSessionRegistry.isAnyActive() ||
                org.rtkcollector.app.sessions.declaredRawReplayBlock(metadata) != null ||
                metadata.optString("stopOutcome") != "FINALIZED" ||
                metadata.optString("stopReason") != "USER" ||
                metadata.isNull("stoppedAt") || metadata.optString("stoppedAt").isBlank() ||
                !isUm980(metadata.optString("receiverDriverId")) ||
                !dir.resolve(RECEIVER_RX_RAW.fileName).hasBytes()
            ) return@withDestructiveOperation
            val pack = dir.resolve(PACK)
            val marker = dir.resolve(MIRROR_DIGEST)
            require(Files.notExists(pack, NOFOLLOW_LINKS) && Files.notExists(marker, NOFOLLOW_LINKS)) {
                "Restore the previous compact exports first."
            }
            val names = if (storage == ExportStorage.ESSENTIAL) allowed else jsonNames
            val originals = names.map(dir::resolve).filter { it.hasBytes() }
            if (originals.isNotEmpty()) {
                if (dir.toFile().usableSpace < originals.sumOf(Files::size) + 64L * 1024 * 1024) return@withDestructiveOperation
                val tmp = Files.createTempFile(dir, ".exports-", ".tmp")
                try {
                    SessionZipExporter.export(SessionZipPlan(dir, tmp, originals), Deflater.BEST_SPEED)
                    if (Files.size(tmp) >= originals.sumOf(Files::size)) return@withDestructiveOperation
                    verifyPack(tmp, originals)
                    publish(tmp, pack)
                    verifyPack(pack, originals)
                    originals.forEach(Files::delete)
                } finally {
                    Files.deleteIfExists(tmp)
                }
            }
            // These are separate writers. A partial write must not become a reference to different data.
            val raw = dir.resolve(CORRECTION_INPUT_RAW.fileName)
            val mirror = dir.resolve(CORRECTION_INPUT_RTCM3.fileName)
            if (raw.hasBytes() && mirror.hasBytes() && Files.size(raw) == Files.size(mirror)) {
                val expected = digest(mirror)
                if (!expected.contentEquals(digest(raw))) return@withDestructiveOperation
                val tmp = Files.createTempFile(dir, ".mirror-", ".tmp")
                try {
                    Files.write(tmp, expected)
                    publish(tmp, marker)
                    check(expected.contentEquals(readDigest(marker)))
                    Files.delete(mirror)
                } finally {
                    Files.deleteIfExists(tmp)
                }
            }
        }
    }

    private fun verifyPack(pack: Path, originals: List<Path>) {
        ZipFile(pack.toFile()).use { zip ->
            require(zip.size() == originals.size && originals.all { zip.getEntry(it.fileName.toString()) != null })
        }
        Files.newInputStream(pack).buffered().use {
            ArchiveIntegrity.verifyArchiveAgainstSources(it, originals.map(::source), limits)
        }
    }

    fun correctionSource(dir: Path): Path {
        val mirror = dir.resolve(CORRECTION_INPUT_RTCM3.fileName)
        val marker = dir.resolve(MIRROR_DIGEST)
        if (Files.notExists(marker, NOFOLLOW_LINKS)) return mirror
        val raw = dir.resolve(CORRECTION_INPUT_RAW.fileName)
        require(raw.hasBytes() && readDigest(marker).contentEquals(digest(raw))) {
            "The original correction input is missing or differs from the recorded RTCM3 mirror."
        }
        return raw
    }

    fun verifySegments(directory: Path): List<org.rtkcollector.core.session.CorrectionSpan> =
        verifyIndexedCorrection(directory)?.spans.orEmpty()

    fun restore(dir: Path): Int = restore(dir, ::publish)

    internal fun restore(dir: Path, install: (Path, Path) -> Unit): Int =
        ActiveRecordingSessionRegistry.withDestructiveOperation(dir.toString(), "restore exports") {
            require(Files.isDirectory(dir, NOFOLLOW_LINKS))
            val pack = dir.resolve(PACK)
            val marker = dir.resolve(MIRROR_DIGEST)
            val staged = mutableMapOf<Path, Path>()
            var packedManifest: ArchiveManifest? = null
            var correctionDigest: ByteArray? = null
            try {
                if (Files.exists(pack, NOFOLLOW_LINKS)) {
                    require(Files.isRegularFile(pack, NOFOLLOW_LINKS))
                    val manifest = Files.newInputStream(pack).buffered().use { input ->
                        ArchiveIntegrity.extract(input, { name ->
                            require(name in allowed) { "Unexpected packed export: $name" }
                            val tmp = Files.createTempFile(dir, ".restore-", ".tmp")
                            staged[dir.resolve(name)] = tmp
                            Files.newOutputStream(tmp).buffered()
                        }, limits)
                    }
                    require(staged.isNotEmpty())
                    ZipFile(pack.toFile()).use { zip ->
                        require(zip.size() == staged.size && staged.keys.all { zip.getEntry(it.fileName.toString()) != null })
                    }
                    ArchiveIntegrity.verifySourcesAgainstManifest(
                        staged.map { (target, tmp) -> ArchiveSourceFile(target.fileName.toString()) { Files.newInputStream(tmp) } },
                        manifest, limits,
                    )
                    packedManifest = manifest
                }
                if (Files.exists(marker, NOFOLLOW_LINKS)) {
                    val tmp = Files.createTempFile(dir, ".restore-", ".tmp")
                    staged[dir.resolve(CORRECTION_INPUT_RTCM3.fileName)] = tmp
                    val raw = dir.resolve(CORRECTION_INPUT_RAW.fileName)
                    require(raw.hasBytes())
                    Files.newInputStream(raw).use { input -> Files.newOutputStream(tmp).use { input.copyTo(it) } }
                    correctionDigest = readDigest(marker)
                    require(correctionDigest.contentEquals(digest(tmp))) { "Correction input failed verification." }
                }
                // Replay may legitimately differ from the live receiver export. Keep the replay
                // in place, and verify the original under a distinct name before retiring the pack.
                val nmea = dir.resolve(RECEIVER_SOLUTION_NMEA.fileName)
                val alternate = dir.resolve("receiver-solution.original.nmea")
                val packedNmea = staged[nmea]
                val useAlternate = packedNmea != null && Files.isRegularFile(nmea, NOFOLLOW_LINKS) &&
                    !sameBytes(nmea, packedNmea)
                if (useAlternate) staged[alternate] = requireNotNull(staged.remove(nmea))
                val missing = staged.filter { (target, tmp) ->
                    if (Files.notExists(target, NOFOLLOW_LINKS)) true else {
                        require(target.hasBytes() && digest(target).contentEquals(digest(tmp))) {
                            "Keeping both copies: ${target.fileName} differs from the packed original."
                        }
                        false
                    }
                }
                missing.forEach { (target, tmp) -> install(tmp, target) }
                // Verify the canonical destinations, not just the temporary copies, before retiring either source.
                packedManifest?.let { manifest ->
                    val published = manifest.entries.map { entry ->
                        val file = dir.resolve(entry.relativePath)
                        if (useAlternate && file == nmea) {
                            ArchiveSourceFile(entry.relativePath) { Files.newInputStream(alternate) }
                        } else source(file)
                    }
                    ArchiveIntegrity.verifySourcesAgainstManifest(published, manifest, limits)
                }
                correctionDigest?.let { expected ->
                    require(expected.contentEquals(digest(dir.resolve(CORRECTION_INPUT_RTCM3.fileName))))
                }
                if (packedManifest != null) Files.delete(pack)
                if (correctionDigest != null) Files.delete(marker)
                missing.size
            } finally {
                staged.values.forEach(Files::deleteIfExists)
            }
        }

    fun metadata(dir: Path): JSONObject {
        require(Files.isDirectory(dir, NOFOLLOW_LINKS))
        val file = dir.resolve(SESSION_JSON.fileName)
        require(file.hasBytes() && Files.size(file) <= 1024 * 1024) { "Missing or invalid session.json" }
        return JSONObject(String(Files.readAllBytes(file), Charsets.UTF_8))
    }

    fun isUm980(driver: String) = driver.startsWith("um980", true) || driver.startsWith("unicore", true)

    private fun Path.hasBytes() = Files.isRegularFile(this, NOFOLLOW_LINKS) && Files.size(this) > 0
    private fun source(path: Path) = ArchiveSourceFile(path.fileName.toString()) { Files.newInputStream(path).buffered() }

    private fun readDigest(file: Path): ByteArray {
        require(Files.isRegularFile(file, NOFOLLOW_LINKS) && Files.size(file) == 32L)
        return Files.readAllBytes(file)
    }

    fun sameBytes(first: Path, second: Path) =
        Files.size(first) == Files.size(second) && digest(first).contentEquals(digest(second))

    private fun digest(file: Path): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        Files.newInputStream(file).use { input ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return hash.digest()
    }

    internal fun publish(tmp: Path, target: Path) {
        FileChannel.open(tmp, StandardOpenOption.WRITE).use { it.force(true) }
        Files.move(tmp, target)
        // Do not unlink the other representation if the filesystem cannot commit the rename.
        FileChannel.open(target.parent, StandardOpenOption.READ).use { it.force(true) }
    }
}
