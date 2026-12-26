package org.rtkcollector.app.mocklocation

import org.rtkcollector.core.solution.BestSolutionSelector
import org.rtkcollector.core.solution.BestSolutionSnapshot
import org.rtkcollector.core.solution.FixClass
import org.rtkcollector.core.solution.SolutionCandidate
import org.rtkcollector.core.solution.SolutionEngine
import org.rtkcollector.core.solution.SolutionSourcePolicy
import java.util.concurrent.atomic.AtomicLong

/** One feed per recording and mock source policy, not the dashboard's policy. */
class MockFixFeed(private val policy: SolutionSourcePolicy) {
    internal data class Source(val engine: SolutionEngine, val family: String, val id: String)
    internal class Observation internal constructor(
        val snapshot: BestSolutionSnapshot,
        val generation: Long,
        val receivedMs: Long,
        internal val source: Source,
        internal val epoch: Long,
    )

    private class Sample(val candidate: SolutionCandidate, val generation: Long, val receivedMs: Long, val epoch: Long)
    private class Track {
        var seenEpoch: Long? = null
        var sequence = 0L
        var invalidThrough = 0L
        var consumedEpoch: Long? = null
        var sample: Sample? = null
        var selected: Observation? = null
    }

    private val connection = AtomicLong(1)
    private val tracks = mutableMapOf<Source, Track>()

    fun generation(): Long = connection.get()
    fun disconnect() { connection.incrementAndGet() }

    /** Epochs are ordered per source; use a source-local ingestion sequence when no frame epoch exists. */
    fun offer(candidate: SolutionCandidate, generation: Long, receivedMs: Long, epoch: Long) =
        offerSample(candidate, generation, receivedMs, epoch)

    /** Called once per newly parsed fix, never for a polled or reselected snapshot. */
    fun offer(candidate: SolutionCandidate, generation: Long, receivedMs: Long) =
        offerSample(candidate, generation, receivedMs, epoch = null)

    @Synchronized
    private fun offerSample(candidate: SolutionCandidate, generation: Long, receivedMs: Long, epoch: Long?) {
        if (generation != generation() || receivedMs < 0 || policy == SolutionSourcePolicy.OFF) return
        val key = Source(candidate.engine, candidate.receiverFamily, candidate.sourceId)
        val track = tracks[key] ?: run {
            if (tracks.size >= MAX_SOURCES) return
            Track().also { tracks[key] = it }
        }
        if (epoch != null) {
            if (track.seenEpoch?.let { epoch <= it } == true) return
            track.seenEpoch = epoch
        }
        val sequence = ++track.sequence
        track.sample = if (
            candidate.fixClass != FixClass.NONE && candidate.updatedAtMillis > 0 &&
            candidate.latDeg in -90.0..90.0 && candidate.lonDeg in -180.0..180.0
        ) Sample(candidate, generation, receivedMs, sequence) else null
        if (track.sample == null) track.invalidThrough = sequence
    }

    fun select(nowMs: Long): BestSolutionSnapshot? = selectObservation(nowMs)?.snapshot

    @Synchronized
    internal fun selectObservation(nowMs: Long): Observation? {
        val current = generation()
        val eligible = tracks.mapNotNull { (source, track) ->
            val sample = track.sample ?: return@mapNotNull null
            if (sample.generation != current || track.consumedEpoch?.let { sample.epoch <= it } == true) {
                return@mapNotNull null
            }
            Triple(source, sample, sample.candidate.copy(updatedAtMillis = sample.receivedMs))
        }
        val selected = BestSolutionSelector.select(eligible.map { it.third }, nowMs, policy = policy) ?: return null
        val selectedSource = Source(selected.engine, selected.receiverFamily, selected.sourceId)
        val (key, sample) = eligible.first { it.first == selectedSource }
        if (generation() != current) return null
        return Observation(
            selected.copy(updatedAtMillis = sample.candidate.updatedAtMillis), current, sample.receivedMs, key, sample.epoch,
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
            track.consumedEpoch?.let { observation.epoch <= it } != true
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
