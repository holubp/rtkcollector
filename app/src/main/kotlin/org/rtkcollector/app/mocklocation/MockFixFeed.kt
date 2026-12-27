package org.rtkcollector.app.mocklocation

import org.rtkcollector.core.solution.BestSolutionSelector
import org.rtkcollector.core.solution.BestSolutionSnapshot
import org.rtkcollector.core.solution.FixClass
import org.rtkcollector.core.solution.SolutionCandidate
import org.rtkcollector.core.solution.SolutionEngine
import org.rtkcollector.core.solution.SolutionSourcePolicy
import java.util.concurrent.atomic.AtomicReference

/** One feed per recording and mock source policy, not the dashboard's policy. */
class MockFixFeed(private val policy: SolutionSourcePolicy) {
    internal data class Source(val engine: SolutionEngine, val family: String, val id: String)
    internal class Observation internal constructor(
        val snapshot: BestSolutionSnapshot,
        val generation: Long,
        val receivedMs: Long,
        internal val source: Source,
        internal val epoch: Long,
        internal val receipt: MockRoverEpochs.Receipt?,
    )

    private class Sample(
        val candidate: SolutionCandidate, val generation: Long, val receivedMs: Long, val epoch: Long,
        val receipt: MockRoverEpochs.Receipt?,
    )
    private class Track {
        private var seenEpoch: Long? = null
        var sequence = 0L
        var invalidThrough = 0L
        var consumedEpoch: Long? = null
        var sample: Sample? = null
        var selected: Observation? = null

        fun observeEpoch(epoch: Long): Boolean {
            if (seenEpoch?.let { epoch <= it } == true) return false
            seenEpoch = epoch
            return true
        }
    }

    internal enum class Phase { UNOWNED, ACTIVE, STALLED }
    internal data class Connection(val generation: Long, val owner: Any?, val phase: Phase)

    private val connection = AtomicReference(Connection(1, null, Phase.UNOWNED))
    private val tracks = mutableMapOf<Source, Track>()

    fun generation(): Long = connection.get().generation
    internal fun connection() = connection.get()
    internal fun changeConnection(expected: Connection, replacement: Connection): Boolean =
        connection.compareAndSet(expected, replacement)

    fun disconnect() {
        connection.updateAndGet { Connection(it.generation + 1, null, Phase.UNOWNED) }
    }

    /** Epochs are ordered per source; use a source-local ingestion sequence when no frame epoch exists. */
    fun offer(candidate: SolutionCandidate, generation: Long, receivedMs: Long, epoch: Long) =
        offerSample(candidate, generation, receivedMs, epoch)

    /** Called once per newly parsed fix, never for a polled or reselected snapshot. */
    fun offer(candidate: SolutionCandidate, generation: Long, receivedMs: Long) =
        offerSample(candidate, generation, receivedMs, epoch = null)

    /** A qualified device epoch is seen even if its first frame cannot become a sample. */
    @Synchronized
    internal fun observeDevice(
        candidate: SolutionCandidate, generation: Long, receivedMs: Long?, time: MockDeviceTime,
    ) {
        val track = trackFor(candidate) ?: return
        // Recovery/straddling and buffered old-generation frames belong to this session,
        // but only an original receipt in the current generation can confer freshness.
        if (!track.observeEpoch(time.epoch)) return
        if (receivedMs == null || receivedMs < 0 || generation != generation()) return
        recordSample(track, candidate.copy(updatedAtMillis = time.utcMillis), generation, receivedMs, receipt = null)
    }

    internal fun offerRover(candidate: SolutionCandidate, receipt: MockRoverEpochs.Receipt) =
        offerSample(candidate, receipt.generation, receipt.receivedMs, receipt.epochMs, receipt)

    /** Apply an explicitly absent native result from the current ordered RTKLIB snapshot stream. */
    @Synchronized
    fun invalidateNative(generation: Long) {
        if (generation != generation()) return
        tracks.forEach { (source, track) ->
            if (source.engine == SolutionEngine.RTKLIB_REALTIME) {
                track.sample = null
                track.invalidThrough = track.sequence
            }
        }
    }

    @Synchronized
    private fun offerSample(
        candidate: SolutionCandidate, generation: Long, receivedMs: Long, epoch: Long?,
        receipt: MockRoverEpochs.Receipt? = null,
    ) {
        if (generation != generation() || receivedMs < 0 || receipt?.valid == false) return
        val track = trackFor(candidate) ?: return
        if (epoch != null && !track.observeEpoch(epoch)) return
        recordSample(track, candidate, generation, receivedMs, receipt)
    }

    private fun trackFor(candidate: SolutionCandidate): Track? {
        if (policy == SolutionSourcePolicy.OFF) return null
        val key = Source(candidate.engine, candidate.receiverFamily, candidate.sourceId)
        return tracks[key] ?: run {
            if (tracks.size >= MAX_SOURCES) return null
            Track().also { tracks[key] = it }
        }
    }

    private fun recordSample(
        track: Track, candidate: SolutionCandidate, generation: Long, receivedMs: Long,
        receipt: MockRoverEpochs.Receipt?,
    ) {
        val sequence = ++track.sequence
        track.sample = if (
            candidate.fixClass != FixClass.NONE && candidate.updatedAtMillis > 0 &&
            candidate.horizontalAccuracyM?.let { it >= 0 && it.toFloat().isMockAccuracy() } == true &&
            candidate.latDeg in -90.0..90.0 && candidate.lonDeg in -180.0..180.0
        ) Sample(candidate, generation, receivedMs, sequence, receipt) else null
        if (track.sample == null) track.invalidThrough = sequence
    }

    @Synchronized
    fun select(nowMs: Long): BestSolutionSnapshot? = selectWinner(nowMs)?.takeIf(::isEligible)?.snapshot

    @Synchronized
    internal fun selectWinner(nowMs: Long): Observation? {
        val current = generation()
        val eligible = tracks.mapNotNull { (source, track) ->
            val sample = track.sample ?: return@mapNotNull null
            if (sample.generation != current || sample.receipt?.valid == false ||
                (policy == SolutionSourcePolicy.RTKLIB_PREFERRED &&
                    (sample.epoch <= track.invalidThrough ||
                        track.consumedEpoch?.let { sample.epoch <= it } == true))) {
                return@mapNotNull null
            }
            Triple(source, sample, sample.candidate.copy(updatedAtMillis = sample.receivedMs))
        }
        val candidates = eligible.map { it.third }
        val selected = if (policy == SolutionSourcePolicy.RTKLIB_PREFERRED) {
            BestSolutionSelector.select(candidates, nowMs, policy = SolutionSourcePolicy.RTKLIB_ONLY)
                ?: BestSolutionSelector.select(candidates, nowMs, policy = SolutionSourcePolicy.DEVICE_INTERNAL_ONLY)
        } else {
            BestSolutionSelector.select(candidates, nowMs, policy = policy)
        } ?: return null
        val selectedSource = Source(selected.engine, selected.receiverFamily, selected.sourceId)
        val (key, sample) = eligible.first { it.first == selectedSource }
        if (generation() != current) return null
        return Observation(
            selected.copy(updatedAtMillis = sample.candidate.updatedAtMillis), current, sample.receivedMs, key,
            sample.epoch, sample.receipt,
        ).also { tracks.getValue(key).selected = it }
    }

    @Synchronized
    fun published(snapshot: BestSolutionSnapshot) {
        val track = tracks[Source(snapshot.engine, snapshot.receiverFamily, snapshot.sourceId)] ?: return
        val selection = track.selected?.takeIf { it.snapshot === snapshot } ?: return
        consumed(selection)
    }

    @Synchronized
    internal fun isEligible(observation: Observation): Boolean {
        if (generation() != observation.generation) return false
        val track = tracks[observation.source] ?: return false
        return observation.epoch > track.invalidThrough &&
            track.consumedEpoch?.let { observation.epoch <= it } != true && observation.receipt?.valid != false
    }

    /** Also used if Android may have injected an observation before throwing. */
    @Synchronized
    internal fun consumed(observation: Observation) {
        val track = tracks[observation.source] ?: return
        track.consumedEpoch = maxOf(track.consumedEpoch ?: Long.MIN_VALUE, observation.epoch)
    }

    private companion object {
        const val MAX_SOURCES = 16
    }
}
