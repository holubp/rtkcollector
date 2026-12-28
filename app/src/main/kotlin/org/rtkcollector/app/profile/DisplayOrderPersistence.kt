package org.rtkcollector.app.profile

import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

internal const val DISPLAY_ORDER_REVISIONS_KEY = "displayOrderRevisions"

/** Reordering never stages secrets, touches graph preferences, or changes selection revisions. */
internal class DisplayOrderPersistence(
    private val file: Path,
    private val legacyOrder: () -> String?,
    private val sync: (FileOutputStream) -> Unit = { it.fd.sync() },
    private val replace: (Path, Path) -> Unit = { from, to ->
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    },
) {
    class Prepared internal constructor(
        val previous: Map<String, String>,
        val changesFile: Boolean,
        private val publishFile: () -> Unit,
        private val restoreFile: () -> Unit,
        private val cleanup: () -> Unit,
    ) : AutoCloseable {
        fun publish() = publishFile()
        fun restore() = restoreFile()
        override fun close() = cleanup()
    }

    private val publicationKey = file.toAbsolutePath().normalize()

    fun allValues(): Map<String, String> {
        unpublished[publicationKey]?.let { return it }
        val values = readFile()
        return unpublished[publicationKey] ?: values
    }

    private fun readFile(): Map<String, String> {
        if (Files.notExists(file)) return legacyOrder()?.let { mapOf(DISPLAY_ORDERS_KEY to it) }.orEmpty()
        require(Files.size(file) <= MAX_BYTES) { "Oversized display order file." }
        val json = JSONObject(String(Files.readAllBytes(file), Charsets.UTF_8))
        return json.keys().asSequence().associateWith { key ->
            require(key in displayOrderKeys) { "Invalid display order key." }
            json.getString(key)
        }
    }

    /** Stage and sync storage before taking the configuration publication lock. */
    fun prepare(changes: Map<String, StoredPreferenceValue?>): Prepared? {
        require(changes.keys.all(displayOrderKeys::contains))
        val previous = allValues()
        val updated = previous.toMutableMap()
        changes.forEach { (key, value) ->
            when (value) {
                null -> updated.remove(key)
                is StoredPreferenceValue.StringValue -> updated[key] = value.value
                else -> error("Display order values must be strings.")
            }
        }
        if (updated == previous) return Prepared(previous, false, {}, {}, {})
        val encoded = JSONObject(updated).toString().toByteArray(Charsets.UTF_8)
        if (encoded.size > MAX_BYTES) return null
        return try {
            val temporary = Files.createTempFile(file.parent, ".display-order-", ".tmp")
            var old: Path? = null
            try {
                FileOutputStream(temporary.toFile()).use { stream ->
                    stream.write(encoded)
                    sync(stream)
                }
                val rollback = Files.createTempFile(file.parent, ".display-order-previous-", ".tmp")
                old = rollback
                FileOutputStream(rollback.toFile()).use { stream ->
                    stream.write(JSONObject(previous).toString().toByteArray(Charsets.UTF_8))
                    sync(stream)
                }
                Prepared(previous, true, { replace(temporary, file) }, {
                    Files.move(rollback, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                }, {
                    runCatching { Files.deleteIfExists(temporary) }
                    runCatching { Files.deleteIfExists(rollback) }
                })
            } catch (failure: Exception) {
                runCatching { Files.deleteIfExists(temporary) }
                old?.let { runCatching { Files.deleteIfExists(it) } }
                throw failure
            }
        } catch (_: Exception) {
            null
        }
    }

    fun commit(changes: Map<String, StoredPreferenceValue?>): Boolean = try {
        prepare(changes)?.use { publishIfCurrent(it) } ?: false
    } catch (_: Exception) {
        false
    }

    fun publishIfCurrent(prepared: Prepared, scopeCurrent: () -> Boolean = { true }): Boolean = synchronized(PUBLICATION_LOCK) {
        if (allValues() != prepared.previous || !scopeCurrent()) return false
        if (!prepared.changesFile) return true
        // Keep readers on the previous order until the slow replace has passed its final
        // scope check. Neither profile/credential changes nor readers take this lock.
        unpublished[publicationKey] = prepared.previous
        val accepted = try {
            prepared.publish()
            scopeCurrent()
        } catch (_: Exception) {
            false
        }
        if (!accepted) prepared.restore()
        unpublished.remove(publicationKey)
        accepted
    }

    private companion object {
        val PUBLICATION_LOCK = Any()
        val unpublished = ConcurrentHashMap<Path, Map<String, String>>()
        const val MAX_BYTES = 8 * 1024 * 1024L
    }
}

private val displayOrderKeys = setOf(DISPLAY_ORDERS_KEY, DISPLAY_ORDER_REVISIONS_KEY)

/** Include isolated order changes in a backup restore's existing cross-store rollback. */
internal class GraphWithDisplayOrders(
    private val graph: PreferenceCommitTarget,
    private val order: DisplayOrderPersistence,
    private val invalidateOrderScope: () -> Unit = {},
) : PreferenceCommitTarget {
    override fun allValues(): Map<String, *> =
        graph.allValues().filterKeys { it !in displayOrderKeys } + order.allValues()

    override fun snapshotForChanges(keys: Set<String>): Map<String, *> =
        if (keys.any(displayOrderKeys::contains)) allValues() else graph.allValues().filterKeys { it !in displayOrderKeys }

    override fun value(key: String): Any? = if (key in displayOrderKeys) order.allValues()[key] else graph.value(key)

    override fun commit(changes: Map<String, StoredPreferenceValue?>): Boolean {
        val graphChanges = changes.filterKeys { it !in displayOrderKeys }
        val orderChanges = changes.filterKeys(displayOrderKeys::contains)
        if (graphChanges.keys.any { it.endsWith("Profiles") || it in orderScopePreferenceKeys }) invalidateOrderScope()
        // Recovery can be interrupted too. Restore the separate file before the
        // graph commit removes the durable recovery marker.
        val journalKey = ProfileGraphJournal.JOURNAL_KEY
        if (orderChanges.isNotEmpty() && journalKey in graphChanges && graphChanges[journalKey] == null) {
            return order.commit(orderChanges) && graph.commit(graphChanges)
        }
        if (graphChanges.isNotEmpty() && !graph.commit(graphChanges)) return false
        return orderChanges.isEmpty() || order.commit(orderChanges)
    }
}

private val orderScopePreferenceKeys = setOf("settingsSets", "selectedSettingsSetId", "selectedDeviceFilter")
