package org.rtkcollector.app.profile

import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.rtkcollector.core.correction.StationCarrier
import org.rtkcollector.core.correction.StationGga
import org.rtkcollector.core.correction.StationRow
import org.rtkcollector.core.correction.StationService

internal data class CachedStations(val key: CasterRevision, val rows: List<StationRow>, val fetchedAtMillis: Long) {
    fun freshAt(nowMillis: Long): Boolean =
        nowMillis >= fetchedAtMillis && nowMillis - fetchedAtMillis < 24 * 60 * 60 * 1000L
}

internal enum class MountpointListing { LISTED, NOT_LISTED, NO_CURRENT_TABLE }

internal fun CachedStations?.mountpointListing(mountpoint: String, nowMillis: Long): MountpointListing =
    when {
        this == null || !freshAt(nowMillis) -> MountpointListing.NO_CURRENT_TABLE
        rows.any { it.mountpoint == mountpoint } -> MountpointListing.LISTED
        else -> MountpointListing.NOT_LISTED
    }

internal class StationCache(
    private val directory: Path,
    private val sync: (FileOutputStream) -> Unit = { it.fd.sync() },
    private val install: (Path, Path) -> Unit = { from, to ->
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
    },
    private val discard: (Path) -> Unit = { Files.deleteIfExists(it) },
    private val ifCurrent: (CasterRevision, () -> Boolean) -> Boolean,
) {
    private fun cacheLock(key: CasterRevision): Any =
        CACHE_LOCKS[(31 * directory.hashCode() + key.casterId.hashCode()) and (CACHE_LOCKS.size - 1)]

    fun read(key: CasterRevision): CachedStations? {
        if (!ifCurrent(key) { true }) return null
        val result = synchronized(cacheLock(key)) { runCatching { readBounded(key) }.getOrNull() } ?: return null
        return result.takeIf { ifCurrent(key) { true } }
    }

    fun replaceIfCurrent(
        key: CasterRevision, rows: List<StationRow>, fetchedAtMillis: Long, allowed: () -> Boolean = { true },
    ): Boolean {
        require(fetchedAtMillis >= 0)
        if (rows.size > MAX_ROWS || rows.distinctBy(StationRow::mountpoint).size != rows.size) return false
        val json = JSONObject().put("version", 1).put("casterId", key.casterId).put("revision", key.revision)
            .put("credentialRevision", key.credentialRevision ?: JSONObject.NULL)
            .put("fetchedAtMillis", fetchedAtMillis)
            .put("stations", JSONArray(rows.map { row -> row.toCacheJson(key.casterId) }))
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) return false
        if (!allowed() || !ifCurrent(key) { true }) return false
        return runCatching {
            Files.createDirectories(directory)
            val destination = directory.resolve("${cacheNamespace(key)}.${UUID.randomUUID()}.json")
            val temp = Files.createTempFile(directory, ".stations-", ".tmp")
            try {
                FileOutputStream(temp.toFile()).use { stream ->
                    stream.write(bytes)
                    sync(stream)
                }
                synchronized(cacheLock(key)) {
                    if (!allowed() || !ifCurrent(key) { true }) return@synchronized false
                    // This cache is not dial authority. Publication can wait on storage without
                    // holding either profiles or credentials, and cannot replace another revision.
                    val pointer = Files.createTempFile(directory, ".stations-ref-", ".tmp")
                    var committed = false
                    try {
                        Files.write(pointer, destination.fileName.toString().toByteArray(Charsets.US_ASCII))
                        install(temp, destination)
                        if (!allowed() || !ifCurrent(key) { true }) return@synchronized false
                        Files.move(pointer, reference(key), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                        committed = true
                        runCatching { removeOlderSnapshots(key, destination) }
                        true
                    } finally {
                        runCatching { Files.deleteIfExists(pointer) }
                        if (!committed) runCatching { discard(destination) }
                    }
                }
            } finally {
                runCatching { Files.deleteIfExists(temp) }
            }
        }.getOrDefault(false)
    }

    private fun readBounded(key: CasterRevision): CachedStations? {
        val pointer = reference(key)
        val file = if (Files.notExists(pointer, NOFOLLOW_LINKS)) {
            directory.resolve("${ownerPrefix(key)}.json")
        } else {
            if (!Files.isRegularFile(pointer, NOFOLLOW_LINKS) || Files.size(pointer) != REFERENCE_BYTES.toLong()) return null
            val name = String(Files.readAllBytes(pointer), Charsets.US_ASCII)
            val prefix = "${cacheNamespace(key)}."
            if (!name.startsWith(prefix) || !SNAPSHOT_SUFFIX.matches(name.removePrefix(prefix))) return null
            directory.resolve(name)
        }
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > MAX_BYTES) return null
        val json = JSONObject(String(Files.readAllBytes(file), Charsets.UTF_8))
        if (json.getInt("version") != 1 || json.getString("casterId") != key.casterId ||
            json.getLong("revision") != key.revision ||
            json.optString("credentialRevision").takeIf { !json.isNull("credentialRevision") } != key.credentialRevision) return null
        val fetchedAt = json.getLong("fetchedAtMillis")
        val rows = json.getJSONArray("stations")
        if (rows.length() > MAX_ROWS || fetchedAt < 0) return null
        val stations = List(rows.length()) { offset -> rows.getJSONObject(offset).stationRow(key.casterId) }
        require(stations.distinctBy(StationRow::mountpoint).size == stations.size)
        return CachedStations(key, stations, fetchedAt)
    }

    private fun ownerPrefix(key: CasterRevision): String = digest(key.casterId)
    private fun cacheNamespace(key: CasterRevision): String =
        ownerPrefix(key) + "." + digest("${key.revision}:${key.credentialRevision.orEmpty()}")

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun reference(key: CasterRevision): Path = directory.resolve("${cacheNamespace(key)}.current")

    private fun removeOlderSnapshots(key: CasterRevision, current: Path) {
        Files.newDirectoryStream(directory, "${ownerPrefix(key)}.*.json").use { files ->
            files.filter { it != current && Files.isRegularFile(it, NOFOLLOW_LINKS) }
                .forEach { Files.deleteIfExists(it) }
        }
        Files.newDirectoryStream(directory, "${ownerPrefix(key)}.*.current").use { files ->
            files.filter { it != reference(key) && Files.isRegularFile(it, NOFOLLOW_LINKS) }
                .forEach { Files.deleteIfExists(it) }
        }
        Files.deleteIfExists(directory.resolve("${ownerPrefix(key)}.json"))
    }

    private companion object {
        val CACHE_LOCKS = Array(32) { Any() }
        const val MAX_BYTES = 2 * 1024 * 1024L
        const val MAX_ROWS = 16_384
        const val REFERENCE_BYTES = 64 + 1 + 64 + 1 + 36 + 5
        val SNAPSHOT_SUFFIX = Regex("[a-f0-9-]{36}\\.json")
    }
}

private fun StationRow.toCacheJson(ownerId: String): JSONObject {
    StationKey(ownerId, mountpoint)
    return JSONObject().put("station", mountpoint)
        .put("locality", locality.safeStationLabel()).put("country", country.safeStationLabel())
        .put("lat", latitudeDeg ?: JSONObject.NULL).put("lon", longitudeDeg ?: JSONObject.NULL)
        .put("systems", JSONArray(systems.filter { it.matches(Regex("[A-Z0-9]{1,12}")) }.distinct().take(16)))
        .put("service", service.name).put("gga", gga.name).put("rtcm3", isRtcm3)
        .put("rtcmVersion", rtcmVersion?.takeIf { it.matches(Regex("3(?:\\.\\d{1,2})?")) } ?: JSONObject.NULL)
        .put("carrier", advertisedCarrier?.name ?: JSONObject.NULL)
}

private fun JSONObject.stationRow(ownerId: String): StationRow {
    val name = getString("station")
    StationKey(ownerId, name)
    val systems = getJSONArray("systems")
    val lat = optDouble("lat").takeIf { it in -90.0..90.0 }
    val lon = optDouble("lon").takeIf { it in -180.0..180.0 }
    return StationRow(name, getString("locality").safeStationLabel(), getString("country").safeStationLabel(),
        lat.takeIf { lon != null }, lon.takeIf { lat != null },
        List(minOf(16, systems.length())) { systems.getString(it) }.filter { it.matches(Regex("[A-Z0-9]{1,12}")) },
        StationService.valueOf(getString("service")), StationGga.valueOf(getString("gga")), getBoolean("rtcm3"),
        optString("rtcmVersion").takeIf { it.matches(Regex("3(?:\\.\\d{1,2})?")) },
        StationCarrier.entries.firstOrNull { it.name == optString("carrier") })
}

private fun String.safeStationLabel(): String =
    filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }.trim().take(80)
