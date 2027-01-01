package org.rtkcollector.app.ui.ntrip

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.profile.CachedStations
import org.rtkcollector.app.profile.CasterDialSnapshot
import org.rtkcollector.app.profile.CasterDialUnavailable
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.app.profile.StationCache
import org.rtkcollector.core.correction.JavaNtripSocketConnector
import org.rtkcollector.core.correction.NtripSocketConnector
import org.rtkcollector.core.correction.NtripSourcetableClient
import org.rtkcollector.core.correction.SourcetableException
import org.rtkcollector.core.correction.SourcetableFailureKind
import org.rtkcollector.core.correction.SourcetableFailureStage

internal sealed interface RefreshProgress {
    data class Cached(val tables: List<CachedStations>, val total: Int) : RefreshProgress
    data class Fetching(val key: CasterRevision, val caster: String, val ordinal: Int, val total: Int) : RefreshProgress
    data class Result(
        val key: CasterRevision, val table: CachedStations?, val ordinal: Int, val total: Int, val problem: String?,
        val failureKind: SourcetableFailureKind? = null, val failureStage: SourcetableFailureStage? = null,
    ) : RefreshProgress
    data object Finished : RefreshProgress
}

internal class StationRefresh(
    private val cache: StationCache,
    private val resolve: (CasterRevision) -> CasterDialSnapshot?,
    private val isCurrent: (CasterRevision) -> Boolean,
    private val wallMillis: () -> Long = System::currentTimeMillis,
    private val connector: () -> NtripSocketConnector = ::JavaNtripSocketConnector,
    @Suppress("UNUSED_PARAMETER") report: (OperatorDiagnostic) -> Boolean = { false },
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
                        emit(RefreshProgress.Result(key, null, ordinal, todo.size,
                            SourcetableFailureKind.STALE_OWNER.userMessage, SourcetableFailureKind.STALE_OWNER))
                        continue
                    }
                    emit(RefreshProgress.Fetching(key, snapshot.displayName, ordinal, todo.size))
                    val client = snapshot.client({ !stopped.get() && isCurrent(key) }, connector = connector())
                    active.set(client)
                    try {
                        if (stopped.get()) break
                        val rows = client.fetch().stations
                        val received = wallMillis()
                        if (cache.replaceIfCurrent(key, rows, received) { !stopped.get() }) {
                            emit(RefreshProgress.Result(key, CachedStations(key, rows, received), ordinal, todo.size, null))
                        } else {
                            val kind = if (!isCurrent(key)) SourcetableFailureKind.STALE_OWNER else SourcetableFailureKind.OTHER
                            emit(RefreshProgress.Result(key, null, ordinal, todo.size, kind.userMessage, kind))
                        }
                    } finally {
                        active.compareAndSet(client, null)
                    }
                } catch (failure: CasterDialUnavailable) {
                    emit(RefreshProgress.Result(key, null, ordinal, todo.size,
                        failure.userMessage, SourcetableFailureKind.STALE_OWNER))
                } catch (failure: SourcetableException) {
                    val kind = if (!isCurrent(key)) SourcetableFailureKind.STALE_OWNER else failure.kind
                    emit(RefreshProgress.Result(key, null, ordinal, todo.size,
                        kind.userMessage, kind, failure.stage))
                } catch (_: Exception) {
                    emit(RefreshProgress.Result(key, null, ordinal, todo.size,
                        SourcetableFailureKind.OTHER.userMessage, SourcetableFailureKind.OTHER))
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
