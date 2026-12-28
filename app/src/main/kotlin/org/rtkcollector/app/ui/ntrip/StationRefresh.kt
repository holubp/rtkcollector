package org.rtkcollector.app.ui.ntrip

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import org.rtkcollector.app.profile.CachedStations
import org.rtkcollector.app.profile.CasterDialSnapshot
import org.rtkcollector.app.profile.CasterDialUnavailable
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.app.profile.StationCache
import org.rtkcollector.core.correction.JavaNtripSocketConnector
import org.rtkcollector.core.correction.NtripSocketConnector
import org.rtkcollector.core.correction.NtripSourcetableClient
import org.rtkcollector.core.correction.NtripSourcetableParser

internal sealed interface RefreshProgress {
    data class Cached(val tables: List<CachedStations>, val total: Int) : RefreshProgress
    data class Fetching(val key: CasterRevision, val caster: String, val ordinal: Int, val total: Int) : RefreshProgress
    data class Result(
        val key: CasterRevision, val table: CachedStations?, val ordinal: Int, val total: Int, val problem: String?,
    ) : RefreshProgress
    data object Finished : RefreshProgress
}

internal class StationRefresh(
    private val cache: StationCache,
    private val resolve: (CasterRevision) -> CasterDialSnapshot?,
    private val isCurrent: (CasterRevision) -> Boolean,
    private val wallMillis: () -> Long = System::currentTimeMillis,
    private val connector: () -> NtripSocketConnector = ::JavaNtripSocketConnector,
) {
    fun start(keys: List<CasterRevision>, force: Boolean, onProgress: (RefreshProgress) -> Unit): AutoCloseable {
        val selected = keys.distinct()
        val stopped = AtomicBoolean()
        val active = AtomicReference<NtripSourcetableClient?>()
        fun emit(progress: RefreshProgress) {
            if (!stopped.get()) runCatching { onProgress(progress) }
        }
        Thread({
            val cached = selected.mapNotNull { key -> runCatching { cache.read(key) }.getOrNull() }
            val cachedByKey = cached.associateBy { it.key }
            val now = wallMillis()
            val todo = selected.filter { force || cachedByKey[it]?.freshAt(now) != true }
            emit(RefreshProgress.Cached(cached, todo.size))
            for ((index, key) in todo.withIndex()) {
                if (stopped.get()) break
                val ordinal = index + 1
                try {
                    val snapshot = resolve(key)
                    if (snapshot == null) {
                        emit(RefreshProgress.Result(key, null, ordinal, todo.size, "Caster changed or its credentials are unavailable."))
                        continue
                    }
                    emit(RefreshProgress.Fetching(key, snapshot.displayName, ordinal, todo.size))
                    val client = snapshot.client({ !stopped.get() && isCurrent(key) }, connector = connector())
                    active.set(client)
                    try {
                        if (stopped.get()) break
                        val table = client.fetch().rawText
                        val rows = NtripSourcetableParser.stations(table)
                        check(rows.isNotEmpty() || table.lineSequence().none { it.startsWith("STR;") }) {
                            "No well-formed station rows"
                        }
                        val received = wallMillis()
                        if (cache.replaceIfCurrent(key, rows, received) { !stopped.get() }) {
                            emit(RefreshProgress.Result(key, CachedStations(key, rows, received), ordinal, todo.size, null))
                        } else {
                            emit(RefreshProgress.Result(key, null, ordinal, todo.size, "Caster changed or its station cache could not be saved."))
                        }
                    } finally {
                        active.compareAndSet(client, null)
                    }
                } catch (failure: CasterDialUnavailable) {
                    emit(RefreshProgress.Result(key, null, ordinal, todo.size, failure.userMessage))
                } catch (failure: Exception) {
                    val tls = generateSequence<Throwable>(failure) { it.cause }.take(8).any { it is SSLException }
                    emit(RefreshProgress.Result(key, null, ordinal, todo.size,
                        if (tls) "TLS negotiation failed." else "Could not read a complete sourcetable."))
                }
            }
            emit(RefreshProgress.Finished)
        }, "rtkcollector-station-refresh").apply { isDaemon = true; start() }
        return AutoCloseable {
            stopped.set(true)
            active.get()?.let { client ->
                // Closing a socket is not UI work; the stopped flag fences all publication immediately.
                Thread(client::cancel, "rtkcollector-station-refresh-cancel").apply { isDaemon = true; start() }
            }
        }
    }
}
