package org.rtkcollector.app.alarms

import org.rtkcollector.core.solution.SolutionSourcePolicy
import org.rtkcollector.core.solution.SolutionCandidate
import org.rtkcollector.core.solution.BestSolutionSelector

/** Evidence is accepted from decoded frames, never copied dashboard text. */
object RecordingAlarmEvidence {
    fun validPosition(lat: Double?, lon: Double?, usableFix: Boolean): Boolean =
        usableFix && lat != null && lon != null && lat.isFinite() && lon.isFinite() &&
            lat in -90.0..90.0 && lon in -180.0..180.0

    val CONNECTION = AlarmCauseKey(AlarmCategory.CONNECTION_LOST, "receiver", "unavailable")
    internal val POSITION = AlarmCauseKey(AlarmCategory.POSITION_LOST, "position", "stale")
    val CORRECTIONS = AlarmCauseKey(AlarmCategory.RECORDING_INTERRUPTED, "corrections", "unavailable")
    val UPLOAD = AlarmCauseKey(AlarmCategory.RECORDING_INTERRUPTED, "upload", "unavailable")
    val RTKLIB = AlarmCauseKey(AlarmCategory.RTKLIB_FAILED, "processing", "unavailable")
    val SOLUTION_SAVING = AlarmCauseKey(AlarmCategory.RECORDING_INTERRUPTED, "positions", "not-saved")
    val STORAGE = AlarmCauseKey(AlarmCategory.RECORDING_INTERRUPTED, "storage", "write-failed")
    val SERVICE = AlarmCauseKey(AlarmCategory.RECORDING_INTERRUPTED, "recording", "unexpected-stop")
    fun matchesMainEngine(sourceIsRtklib: Boolean, screenPolicy: SolutionSourcePolicy, autoIsRtklib: Boolean): Boolean = when (screenPolicy) {
        SolutionSourcePolicy.OFF -> false
        SolutionSourcePolicy.RTKLIB_ONLY -> sourceIsRtklib
        SolutionSourcePolicy.DEVICE_INTERNAL_ONLY -> !sourceIsRtklib
        SolutionSourcePolicy.AUTO_BEST, SolutionSourcePolicy.RTKLIB_PREFERRED -> sourceIsRtklib == autoIsRtklib
    }
}

/** Qualifies receiver alarm recovery independently of the USB health/reconnect policy. */
internal class ReceiverAlarmRecovery(private val stallMillis: Long) {
    private var lost = false
    private var requireSustainedRx = false
    private var reopenedAt: Long? = null
    private var promotedHandle = false
    private var firstRx: Long? = null
    private var lastRx: Long? = null

    @Synchronized fun reset() {
        lost = false
        requireSustainedRx = false
        reopenedAt = null
        promotedHandle = false
        clearProgress()
    }

    @Synchronized fun lost(detached: Boolean = false): Boolean {
        // A confirmed hardware detach is distinct once per promoted handle,
        // even before read publication. Silence and IO retries never split it.
        val newEpisode = detached && promotedHandle
        if (detached) promotedHandle = false
        lost = true
        reopenedAt = null
        clearProgress()
        return newEpisode
    }

    @Synchronized fun reopened(replayedCommands: Boolean, now: Long, promoted: Boolean = true) {
        reopenedAt = now
        promotedHandle = promoted
        requireSustainedRx = replayedCommands
        clearProgress()
    }

    // Use original receipt time, never the parser's execution time. A queued
    // pre-detach fix cannot prove that the newly promoted handle is receiving.
    @Synchronized fun streamVerified(receivedAt: Long): Boolean {
        if (!lost || receivedAt <= (reopenedAt ?: return false)) return false
        reset()
        return true
    }

    fun navigationFrame(receivedAt: Long): Boolean = streamVerified(receivedAt)

    /** Called only for positive, post-append reads on the current capture transport. */
    @Synchronized fun receiverBytes(now: Long): Boolean {
        if (!lost) return false
        if (requireSustainedRx) {
            // Buffered command replies may span several reads. Require receiver
            // traffic across a full stall interval without another gap or reopen.
            if (lastRx?.let { now - it < stallMillis } != true) firstRx = now
            lastRx = now
            if (now - checkNotNull(firstRx) < stallMillis) return false
        }
        reset()
        return true
    }

    private fun clearProgress() {
        firstRx = null
        lastRx = null
    }
}

class AlarmSourceSelector(private val family: String, private val expectsBestnav: Boolean) {
    private var selected: String? = null
    private val primary = when {
            family.startsWith("um980", true) || family.startsWith("unicore", true) -> "UM980-BESTNAV"
            family.startsWith("ublox", true) -> "UBX-NAV-PVT"
            else -> "NMEA-GGA"
    }

    @Synchronized fun sourceForProof(sources: List<String>): String? {
        if (primary in sources) return primary
        if (expectsBestnav && primary == "UM980-BESTNAV") return null
        return selected?.takeIf { it in sources } ?: sources.firstOrNull().takeIf { selected == null }
    }

    @Synchronized fun accept(sourceId: String): Boolean {
        if (expectsBestnav && primary == "UM980-BESTNAV") return sourceId == primary
        if (sourceId == primary || selected == null) selected = sourceId
        return sourceId == selected
    }
}

/** GNSS solution epoch, not status-poll time, identifies genuinely new RTKLIB output. */
class AlarmRtklibEpochTracker {
    private var last: Long? = null
    private var revision = 0L

    fun acceptFresh(epochMillis: Long, nowMillis: Long, maxAgeMillis: Long): Long? =
        if (epochMillis in 1..nowMillis && nowMillis - epochMillis <= maxAgeMillis) accept(epochMillis) else null
    @Synchronized fun accept(epochMillis: Long): Long? {
        if (epochMillis <= 0 || last?.let { epochMillis <= it } == true) return null
        last = epochMillis
        return ++revision
    }
}

/** Ranks genuinely new decoded evidence using receipt time, without a mock/display ticker. */
class AlarmSolutionEvidence {
    private data class Entry(val candidate: SolutionCandidate, val sequence: Long)
    private val sources = linkedMapOf<String, Entry>()
    @Synchronized fun accept(candidate: SolutionCandidate, sequence: Long, receivedElapsedMillis: Long,
        policy: SolutionSourcePolicy, maxAgeMillis: Long = 5_000): AlarmPositionEvidence? {
        val old = sources[candidate.sourceId]
        if (old != null && sequence <= old.sequence || old == null && sources.size >= 16) return null
        sources[candidate.sourceId] = Entry(candidate.copy(updatedAtMillis = receivedElapsedMillis), sequence)
        val valid = sources.values.map { it.candidate }.filter {
            RecordingAlarmEvidence.validPosition(it.latDeg, it.lonDeg, it.fixClass != org.rtkcollector.core.solution.FixClass.NONE)
        }
        val selected = BestSolutionSelector.select(valid, receivedElapsedMillis, maxAgeMillis, policy)
        if (selected?.sourceId != candidate.sourceId) return null
        return AlarmPositionEvidence(candidate.sourceId, sequence, receivedElapsedMillis, true)
    }
}
