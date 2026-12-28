package org.rtkcollector.app.profile

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.rtkcollector.core.correction.Rtcm3Frame
import org.rtkcollector.core.correction.Rtcm3MsmParser
import org.rtkcollector.core.correction.SatelliteConstellation
import org.rtkcollector.core.correction.SatelliteFrequencyBand
import org.rtkcollector.core.correction.StationGga
import org.rtkcollector.core.correction.StationService

internal data class StationBandOwner(val caster: CasterRevision, val mountpoint: String) {
    val station = StationKey(caster.casterId, mountpoint)
}

internal class StationBandStream(val owner: StationBandOwner, val expectedStationId: Int? = null)

internal data class ObservedBandSummary(
    val atMillis: Long,
    val bands: Set<Pair<SatelliteConstellation, SatelliteFrequencyBand>>,
)

internal data class StationBandSnapshot(
    val active: StationBandStream? = null,
    val live: ObservedBandSummary? = null,
    val seen: Map<StationBandOwner, ObservedBandSummary> = emptyMap(),
) {
    fun begin(stream: StationBandStream) = copy(active = stream, live = null)

    fun end(stream: StationBandStream) = if (active === stream) copy(active = null, live = null) else this

    fun record(
        stream: StationBandStream,
        atMillis: Long,
        bands: Set<Pair<SatelliteConstellation, SatelliteFrequencyBand>>,
    ): StationBandSnapshot {
        if (active !== stream || bands.isEmpty() || atMillis <= 0) return this
        val summary = ObservedBandSummary(maxOf(live?.atMillis ?: 0, atMillis), live?.bands.orEmpty() + bands)
        val kept = (seen.filterKeys { it.station.casterId != stream.owner.station.casterId || it.caster == stream.owner.caster } +
            (stream.owner to summary)).entries.sortedByDescending { it.value.atMillis }
            .take(MAX_STATIONS).associate { it.key to it.value }
        return copy(live = summary, seen = kept)
    }

    companion object {
        const val MAX_STATIONS = 128
    }
}

/** Advisory only: neither decode, revision lookup nor disk IO runs on the correction-delivery thread. */
internal class ObservedStationBands private constructor(context: Context) {
    private val store = ProfileStores(context)
    private val file = AtomicFile(File(context.noBackupFilesDir, "observed-station-bands.json"))
    private val mutableSnapshot = MutableStateFlow(StationBandSnapshot())
    val snapshot = mutableSnapshot.asStateFlow()
    private data class Frame(val stream: StationBandStream, val frame: Rtcm3Frame, val atMillis: Long)
    private val queue = Channel<Frame>(32)

    init {
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            runCatching { read() }.getOrNull()?.let { seen ->
                mutableSnapshot.update { it.copy(seen = seen + it.seen) }
            }
            var lastWritten = emptyMap<StationBandOwner, ObservedBandSummary>()
            var checkedStream: StationBandStream? = null
            var checkAt = 0L
            var physical = false
            var fetchedAt = 0L
            var nextWriteAttemptAt = 0L
            for (event in queue) {
                runCatching {
                    if (mutableSnapshot.value.active !== event.stream) return@runCatching
                    val now = System.currentTimeMillis()
                    val elapsed = SystemClock.elapsedRealtime()
                    if (checkedStream !== event.stream || elapsed - checkAt >= 5_000L) {
                        physical = false
                        checkedStream = event.stream
                        checkAt = elapsed
                        val table = store.stationCache().read(event.stream.owner.caster)
                        physical = table?.takeIf { it.freshAt(now) }?.rows
                            ?.firstOrNull { it.mountpoint == event.stream.owner.mountpoint }
                            ?.let { it.service == StationService.PHYSICAL && it.gga == StationGga.NOT_REQUIRED && it.isRtcm3 } == true
                        fetchedAt = table?.fetchedAtMillis ?: 0L
                    }
                    if (!physical || !CachedStations(event.stream.owner.caster, emptyList(), fetchedAt).freshAt(now)) return@runCatching
                    val decoded = Rtcm3MsmParser.observedBands(event.frame, event.stream.expectedStationId)
                    if (decoded.isEmpty()) return@runCatching
                    mutableSnapshot.update { it.record(event.stream, event.atMillis, decoded) }
                    val seen = mutableSnapshot.value.seen
                    val latest = seen[event.stream.owner] ?: return@runCatching
                    val previous = lastWritten[event.stream.owner]
                    if (elapsed >= nextWriteAttemptAt && (previous == null || latest.bands != previous.bands ||
                        latest.atMillis - previous.atMillis >= 30_000L)
                    ) {
                        nextWriteAttemptAt = elapsed + 5_000L
                        if (store.ifCurrentCaster(event.stream.owner.caster) { true } != true) {
                            physical = false
                            return@runCatching
                        }
                        lastWritten = write(seen)
                        nextWriteAttemptAt = 0L
                    }
                }
            }
        }
    }

    fun begin(stream: StationBandStream) = mutableSnapshot.update { it.begin(stream) }
    fun end(stream: StationBandStream) = mutableSnapshot.update { it.end(stream) }

    fun offer(stream: StationBandStream, frame: Rtcm3Frame, atMillis: Long) {
        if (frame.crcValid == true && frame.messageType?.let { it in 1071..1127 } == true &&
            mutableSnapshot.value.active === stream
        ) queue.trySend(Frame(stream, frame, atMillis))
    }

    private fun read(): Map<StationBandOwner, ObservedBandSummary> = file.openRead().use { input ->
        val buffer = ByteArray(MAX_FILE_BYTES + 1)
        var size = 0
        while (size < buffer.size) {
            val count = input.read(buffer, size, buffer.size - size)
            if (count < 0) break
            if (count == 0) return emptyMap()
            size += count
        }
        if (size > MAX_FILE_BYTES) return emptyMap()
        val root = JSONObject(String(buffer, 0, size, Charsets.UTF_8))
        if (root.getInt("version") != 1) return emptyMap()
        val entries = root.getJSONArray("stations")
        if (entries.length() > StationBandSnapshot.MAX_STATIONS) return emptyMap()
        buildMap {
            for (index in 0 until entries.length()) {
                val value = entries.getJSONObject(index)
                val owner = StationBandOwner(CasterRevision(value.getString("caster"), value.getLong("revision"),
                    value.optString("credentialRevision").takeIf { !value.isNull("credentialRevision") }),
                    value.getString("mountpoint"))
                val at = value.getLong("at")
                val signals = value.getJSONArray("bands")
                if (at !in 1..System.currentTimeMillis() || signals.length() > MAX_BANDS) continue
                val bands = (0 until signals.length()).mapNotNull { offset ->
                    val label = signals.getString(offset)
                    val constellation = SatelliteConstellation.entries.firstOrNull {
                        it != SatelliteConstellation.UNKNOWN && it.name == label.substringBefore('/')
                    }
                    val band = SatelliteFrequencyBand.entries.firstOrNull {
                        it != SatelliteFrequencyBand.UNKNOWN && it.name == label.substringAfter('/')
                    }
                    if (constellation != null && band != null) constellation to band else null
                }.toSet()
                if (bands.isNotEmpty()) put(owner, ObservedBandSummary(at, bands))
            }
        }
    }

    private fun write(seen: Map<StationBandOwner, ObservedBandSummary>): Map<StationBandOwner, ObservedBandSummary> {
        val retained = seen.entries.sortedByDescending { it.value.atMillis }.associate { it.key to it.value }.toMutableMap()
        var bytes = encode(retained)
        while (bytes.size > MAX_FILE_BYTES && retained.isNotEmpty()) {
            retained.remove(retained.keys.last())
            bytes = encode(retained)
        }
        check(bytes.size <= MAX_FILE_BYTES)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
        return retained
    }

    private fun encode(seen: Map<StationBandOwner, ObservedBandSummary>): ByteArray {
        val entries = JSONArray()
        seen.forEach { (key, summary) ->
            entries.put(JSONObject().put("caster", key.caster.casterId).put("revision", key.caster.revision)
                .put("credentialRevision", key.caster.credentialRevision ?: JSONObject.NULL)
                .put("mountpoint", key.mountpoint).put("at", summary.atMillis)
                .put("bands", JSONArray(summary.bands.map { "${it.first.name}/${it.second.name}" })))
        }
        return JSONObject().put("version", 1).put("stations", entries).toString().toByteArray(Charsets.UTF_8)
    }

    companion object {
        private const val MAX_FILE_BYTES = 256 * 1024
        private val MAX_BANDS = SatelliteConstellation.entries.size * SatelliteFrequencyBand.entries.size
        private var instance: ObservedStationBands? = null

        @Synchronized fun get(context: Context): ObservedStationBands =
            instance ?: ObservedStationBands(context.applicationContext).also { instance = it }
    }
}
