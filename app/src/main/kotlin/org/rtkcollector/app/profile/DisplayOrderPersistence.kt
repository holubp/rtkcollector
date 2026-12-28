package org.rtkcollector.app.profile

import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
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
        private val publishFile: () -> Unit,
        private val cleanup: () -> Unit,
    ) : AutoCloseable {
        fun publish() = publishFile()
        override fun close() = cleanup()
    }

    fun allValues(): Map<String, String> {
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
        if (updated == previous) return Prepared(previous, {}, {})
        val encoded = JSONObject(updated).toString().toByteArray(Charsets.UTF_8)
        if (encoded.size > MAX_BYTES) return null
        return try {
            val temporary = Files.createTempFile(file.parent, ".display-order-", ".tmp")
            try {
                FileOutputStream(temporary.toFile()).use { stream ->
                    stream.write(encoded)
                    sync(stream)
                }
                Prepared(previous, { replace(temporary, file) }, { runCatching { Files.deleteIfExists(temporary) }; Unit })
            } catch (failure: Exception) {
                runCatching { Files.deleteIfExists(temporary) }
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
        prepared.publish()
        true
    }

    private companion object {
        val PUBLICATION_LOCK = Any()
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
