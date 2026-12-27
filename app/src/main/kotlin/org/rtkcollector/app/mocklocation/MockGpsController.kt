package org.rtkcollector.app.mocklocation

import java.util.concurrent.RejectedExecutionException

data class MockGpsRequest(
    val sessionId: String, val revision: Long, val enabled: Boolean, val rateHz: Int,
    val omitSatelliteExtras: Boolean = false,
)

enum class MockGpsPhase { OFF, PENDING, WAITING_FOR_FIX, PUBLISHED, NOT_PERMITTED, FAILED, CLEANUP_PENDING, RESET_REQUIRED }
enum class MockGpsIssue { PERMISSION, ADD, ENABLE, PUBLISH, REMOVE, MARKER, OWNERSHIP_UNCERTAIN, ACTIVATION_REQUIRED, UNAVAILABLE }
enum class MockGpsRecoveryAction { RETRY_CLEANUP, RESET }

data class MockGpsStatus(
    val sessionId: String?,
    val revision: Long?,
    val phase: MockGpsPhase,
    val intervalMs: Long? = null,
    val ageMs: Long? = null,
    val issue: MockGpsIssue? = null,
    val recoveryAction: MockGpsRecoveryAction? = null,
    val recoveryToken: Long? = null,
    val receiverGeneration: Long? = null,
    val sourceEngine: org.rtkcollector.core.solution.SolutionEngine? = null,
)

class MockGpsController(
    private val platform: MockGpsPlatform,
    private val nowMs: () -> Long,
    private val scheduler: MockGpsScheduler,
    private val marker: MockGpsMarker,
    private val onStatus: (MockGpsStatus) -> Unit = {},
) {
    private class Target(val request: MockGpsRequest?, val lease: Long, val cadence: Long, val retired: Boolean = false) {
        val enabled get() = !retired && request?.enabled == true
    }

    private class Fix(
        val target: Target, val receivedMs: Long, val update: MockLocationUpdate, val observationId: Long,
        val feed: MockFixFeed? = null, val observation: MockFixFeed.Observation? = null,
    )
    private class Recovery(val target: Target, val action: MockGpsRecoveryAction, val token: Long)
    private class Command(val recovery: Recovery, val confirmed: Boolean)

    // Admission mailbox: clock/atomic reads and enqueue on the non-inline scheduler only.
    private val lock = Any()
    private var target = Target(null, 0, 0)
    private var queued = false
    private var timerPending = false
    private var offered: Fix? = null
    private var feed: MockFixFeed? = null
    private var announcedGeneration: Long? = null
    private var statusFix: Fix? = null
    private var recovery: Recovery? = null
    private var command: Command? = null
    private var tokenSequence = 0L
    private var latest = MockGpsStatus(null, null, MockGpsPhase.PENDING)

    // Worker-only state. Ownership includes partial setup and is independent of request and publisher state.
    private class Registration(val lease: Long) {
        var enabled = false
        var retiring = false
        var disableAttempted = false
    }

    private class Attempt {
        var due: Long? = null
        var issue: MockGpsIssue? = null
        var exhausted = false

        fun fail(now: Long, failure: MockGpsIssue, retryable: Boolean) {
            exhausted = !retryable || due != null
            due = if (exhausted) null else now + RETRY_MS
            issue = failure
        }

        fun reset() {
            due = null
            issue = null
            exhausted = false
        }
    }

    private var activeLease = -1L
    private var activeCadence = -1L
    private var activeFeed: MockFixFeed? = null
    private var activeGeneration: Long? = null
    private var initialized = false
    private var resetRequired = false
    private var resetAttemptLease: Long? = null
    private var registration: Registration? = null
    private var clearMarker = false
    private val setup = Attempt()
    private val cleanup = Attempt()
    private val publishing = Attempt()
    private var cleanupActivation: Long? = null
    private var nextPublishAt = 0L
    private var lastCompletedAt: Long? = null
    private var lastSuccessAt: Long? = null
    private var intervalMs: Long? = null
    private var lastPublished: Fix? = null
    private var retryFix: Fix? = null
    // Independent of metrics and cadence: Android might have injected these observations.
    private val possiblySent = mutableMapOf<Pair<String, Long>, Long>()
    private val sent = mutableMapOf<Pair<String, Long>, Long>()
    private var timer: MockGpsScheduledTask? = null
    private var wakeAt: Long? = null
    private var absorbOffersAt: Long? = null

    init {
        synchronized(lock) { enqueueLocked() }
    }

    /** A different session ID is a Start. The caller must fence updates from retired services. */
    fun request(value: MockGpsRequest): Boolean = synchronized(lock) {
        if (value.rateHz !in SUPPORTED_RATES) return false
        val old = target.request
        if (old?.sessionId == value.sessionId) {
            if (target.retired || value.revision < old.revision) return false
            if (value.revision == old.revision) return value == old
        }
        if (!enqueueLocked()) return false
        val newLease = old?.sessionId != value.sessionId || target.enabled != value.enabled
        val newCadence = newLease || old.rateHz != value.rateHz
        setTargetLocked(Target(value, target.lease + if (newLease) 1 else 0, target.cadence + if (newCadence) 1 else 0))
        true
    }

    fun retire(sessionId: String) {
        synchronized(lock) {
            if (target.request?.sessionId != sessionId || target.retired) return
            setTargetLocked(Target(target.request, target.lease + 1, target.cadence + 1, retired = true))
            enqueueLocked()
        }
    }

    /** A cleanup token only retires; a reset token requires confirmation of possible third-party impact. */
    fun recover(token: Long, confirmedReset: Boolean) {
        synchronized(lock) {
            val action = recovery?.takeIf { it.token == token } ?: return
            if (!enqueueLocked()) return
            recovery = null
            latest = latest.copy(recoveryToken = null)
            command = Command(action, confirmedReset)
        }
    }

    fun status(): MockGpsStatus = synchronized(lock) {
        val fix = statusFix ?: return latest
        val age = nowMs() - fix.receivedMs
        if (age !in 0..MAX_AGE_MS || !sameConnection(fix)) {
            latest.copy(phase = MockGpsPhase.WAITING_FOR_FIX, ageMs = null, intervalMs = null, sourceEngine = null)
        } else {
            latest.copy(ageMs = age)
        }
    }

    /**
     * Attach/notify after an advisory offer, or after disconnect invalidates a feed.
     * Selection occurs at the opportunity, on the same worker as platform calls.
     */
    fun offerFeed(sessionId: String, revision: Long, value: MockFixFeed): Boolean = synchronized(lock) {
        val request = target.request ?: return false
        if (!target.enabled || request.sessionId != sessionId || request.revision != revision) return false
        val generation = value.generation()
        val changed = feed !== value || announcedGeneration != generation
        if ((changed || !timerPending) && !enqueueLocked()) return false
        feed = value
        announcedGeneration = generation
        offered = null
        true
    }

    /**
     * The caller qualifies provenance and keeps an observation's original receipt and identity stable
     * across re-selection. An explicit identity must be distinct for different observations in the
     * freshness window, including across sources.
     */
    fun offer(
        sessionId: String,
        revision: Long,
        receivedMs: Long,
        update: MockLocationUpdate,
        observationId: Long = receivedMs,
    ): Boolean =
        synchronized(lock) {
            val work = target
            val request = work.request ?: return false
            if (!work.enabled || request.sessionId != sessionId || request.revision != revision || feed != null) return false
            if (!timerPending && !enqueueLocked()) return false
            offered = Fix(work, receivedMs, update, observationId)
            true
        }

    private fun setTargetLocked(value: Target) {
        val sameCadence = target.cadence == value.cadence
        if (target.lease != value.lease) {
            feed = null
            announcedGeneration = null
        }
        target = value
        offered = null
        recovery = null
        command = null
        val request = value.request
        latest = if (sameCadence || latest.phase == MockGpsPhase.CLEANUP_PENDING) {
            latest.copy(
                sessionId = request?.sessionId, revision = request?.revision,
                recoveryAction = null, recoveryToken = null,
            )
        } else {
            statusFix = null
            MockGpsStatus(request?.sessionId, request?.revision, MockGpsPhase.PENDING)
        }
    }

    private fun enqueueLocked(): Boolean {
        if (queued) return true
        return try {
            scheduler.schedule(0) { pump(fromMailbox = true) }
            queued = true
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    private fun current(work: Target) = synchronized(lock) { target === work }

    private fun pump(fromMailbox: Boolean) {
        val (work, action) = synchronized(lock) {
            if (fromMailbox) queued = false
            timerPending = false
            (target to command).also { command = null }
        }
        timer?.cancel()
        timer = null
        wakeAt = null
        absorbOffersAt = null
        reconcile(work, action)
        wakeAt?.let { due ->
            val delay = (due - nowMs()).coerceAtLeast(0)
            synchronized(lock) {
                try {
                    timer = scheduler.schedule(delay) { pump(fromMailbox = false) }
                    timerPending = absorbOffersAt == due
                } catch (_: RejectedExecutionException) {
                    // This scheduler is process-lifetime in production. Invalidation still works.
                }
            }
        }
    }

    private fun reconcile(work: Target, action: Command?) {
        if (activeLease != work.lease) {
            activeLease = work.lease
            activeFeed = null
            activeGeneration = null
            lastCompletedAt = null
            setup.reset()
            publishing.reset()
        }
        if (activeCadence != work.cadence) {
            activeCadence = work.cadence
            nextPublishAt = lastCompletedAt?.let { it + 1000 / checkNotNull(work.request).rateHz } ?: 0L
            clearMetrics()
        }
        if (!initialized) {
            if (!ready(setup)) {
                reportSetupFailure(work)
                return
            }
            try {
                resetRequired = marker.isPending()
                initialized = true
                setup.reset()
            } catch (_: Exception) {
                setup.fail(nowMs(), MockGpsIssue.MARKER, retryable = true)
                reportSetupFailure(work)
                return
            }
        }
        if (!current(work)) return

        if (action?.recovery?.target === work) {
            when (action.recovery.action) {
                MockGpsRecoveryAction.RETRY_CLEANUP -> {
                    cleanup.reset()
                    if (work.enabled && !setup.exhausted) {
                        setup.fail(nowMs(), MockGpsIssue.ACTIVATION_REQUIRED, retryable = false)
                    }
                }
                MockGpsRecoveryAction.RESET -> if (action.confirmed && !resetUnknown(work)) return
            }
        }
        if (!current(work)) return
        registration?.let { if (!work.enabled || it.lease != work.lease) it.retiring = true }
        if (!finishCleanup(work) || !current(work)) return

        if (resetRequired) {
            reportUnknown(work)
            return
        }
        if (!work.enabled) {
            report(work, MockGpsPhase.OFF)
            return
        }
        if (!ready(setup)) {
            reportSetupFailure(work)
            return
        }
        if (!acquire(work)) return
        publish(work)
    }

    private fun acquire(work: Target): Boolean {
        if (registration == null) {
            try {
                authorize()
            } catch (error: Exception) {
                failSetup(work, error, MockGpsIssue.ADD)
                return false
            }
            if (!current(work)) return false
            try {
                marker.markPending()
            } catch (_: Exception) {
                failSetup(work, MockGpsAddNotRegistered(), MockGpsIssue.MARKER)
                return false
            }
            var addStarted = false
            try {
                if (current(work)) authorize()
                if (!current(work)) {
                    clearMarker = true
                    return false
                }
                addStarted = true
                platform.add()
                // A late successful add belongs to the old lease. Never drop its retirement obligation.
                registration = Registration(work.lease)
                setup.reset()
            } catch (_: MockGpsPossibleConflict) {
                resetRequired = true
                reportUnknown(work)
                return false
            } catch (error: Exception) {
                if (!addStarted || error is MockGpsNotApplied || error is MockGpsAddNotRegistered) {
                    clearMarker = true
                    if (finishCleanup(work)) {
                        failSetup(work, error, MockGpsIssue.ADD, retryable = resetAttemptLease != work.lease)
                    } else {
                        setup.fail(nowMs(), setupIssue(error, MockGpsIssue.ADD), retryable = false)
                    }
                } else {
                    resetRequired = true
                    reportUnknown(work, setupIssue(error, MockGpsIssue.OWNERSHIP_UNCERTAIN))
                }
                return false
            }
        }
        if (!current(work)) return false
        val owned = checkNotNull(registration)
        if (owned.enabled) return true
        try {
            authorize()
            if (!current(work)) return false
            platform.enable()
            owned.enabled = true
            setup.reset()
        } catch (error: Exception) {
            setup.fail(nowMs(), setupIssue(error, MockGpsIssue.ENABLE), retryable = !permissionFailure(error))
            if (setup.exhausted) {
                owned.retiring = true
                if (!finishCleanup(work)) return false
            }
            reportSetupFailure(work)
            return false
        }
        return current(work)
    }

    private fun finishCleanup(work: Target): Boolean {
        val owned = registration?.takeIf { it.retiring }
        if (owned == null && !clearMarker) return true
        if (work.enabled && cleanupActivation != work.lease) {
            cleanupActivation = work.lease
            // First cleanup for this activation, or a new explicit activation after an earlier failure.
            if (cleanup.exhausted) cleanup.reset()
        }
        if (!ready(cleanup)) {
            reportCleanup(work)
            return false
        }
        // Retirement is bound to the tracked registration, not to the newest request. Even if that
        // request changes during either call, no other worker can add a replacement before removal.
        if (owned != null) {
            var removeStarted = false
            try {
                if (!owned.disableAttempted) {
                    authorize()
                    owned.disableAttempted = true
                    try {
                        platform.disable()
                    } catch (_: Exception) {
                        // Disable and remove are independent attempts.
                    }
                }
                authorize()
                removeStarted = true
                platform.remove()
                registration = null
                clearMarker = true
                cleanup.reset()
            } catch (error: Exception) {
                if (removeStarted && error !is MockGpsNotApplied) {
                    // A retry by name could remove somebody else's replacement after a lost response.
                    registration = null
                    resetRequired = true
                    cleanup.reset()
                    reportUnknown(work, setupIssue(error, MockGpsIssue.OWNERSHIP_UNCERTAIN))
                } else {
                    cleanup.fail(nowMs(), setupIssue(error, MockGpsIssue.REMOVE), retryable = !permissionFailure(error))
                    reportCleanup(work)
                }
                return false
            }
        }
        try {
            marker.clearPending()
            clearMarker = false
            cleanup.reset()
        } catch (_: Exception) {
            cleanup.fail(nowMs(), MockGpsIssue.MARKER, retryable = true)
            reportCleanup(work)
            return false
        }
        return true
    }

    private fun resetUnknown(work: Target): Boolean {
        if (!resetRequired || resetAttemptLease == work.lease) return false
        try {
            authorize()
        } catch (error: Exception) {
            reportUnknown(work, setupIssue(error, MockGpsIssue.REMOVE))
            return false
        }
        if (!current(work)) return false
        resetAttemptLease = work.lease
        try {
            platform.remove()
            resetRequired = false
            clearMarker = true
            return finishCleanup(work)
        } catch (error: Exception) {
            reportUnknown(work, setupIssue(error, MockGpsIssue.REMOVE))
            return false
        }
    }

    private fun publish(work: Target) {
        val input = synchronized(lock) { if (target === work) feed else return }
        val generation = input?.generation()
        if (activeFeed !== input || activeGeneration != generation) {
            activeFeed = input
            activeGeneration = generation
            clearMetrics()
        }
        if (!ready(publishing)) {
            absorbOffersAt = publishing.due
            report(work, MockGpsPhase.FAILED, publishing.issue)
            return
        }
        val now = nowMs()
        if (lastPublished?.let { !fresh(it) } == true) clearSamples()
        if (nextPublishAt > now) {
            if (input != null || retryFix != null || synchronized(lock) { offered != null }) {
                wake(nextPublishAt)
                absorbOffersAt = nextPublishAt
            }
            reportCadence(work)
            return
        }
        val fix = if (input != null) {
            input.selectWinner(now)?.let { Fix(work, it.receivedMs, it.toUpdate(), 0, input, it) }
        } else {
            retryFix?.takeIf { it.target === work && fresh(it) && eligible(it) }
                ?: synchronized(lock) { if (target !== work) null else offered.also { offered = null } }
        }
        retryFix = null
        possiblySent.entries.removeAll { it.value < now }
        sent.entries.removeAll { it.value < now }
        // Never evict a live entry to make room: even rapid Off/On must not make an old fix eligible.
        val key = fix?.takeIf { it.feed == null }?.let { checkNotNull(work.request).sessionId to it.observationId }
        if (fix == null || !fix.update.isCompleteForMock() || !fresh(fix) || !eligible(fix) ||
            (key != null && (key in possiblySent || key in sent ||
                possiblySent.size >= MAX_POSSIBLY_SENT || sent.size >= MAX_POSSIBLY_SENT))
        ) {
            // A consumed winner still holds its rank until it ages out, even after a rate change.
            if (fix?.feed != null && fresh(fix)) wake(fix.receivedMs + MAX_AGE_MS + 1)
            reportCadence(work)
            return
        }
        var publishStarted = false
        try {
            if (!current(work)) return
            authorize()
            if (!current(work)) return
            if (!fresh(fix) || !eligible(fix)) {
                reportCadence(work)
                return
            }
            publishStarted = true
            platform.publish(fix.update.copy(omitSatelliteExtras = checkNotNull(work.request).omitSatelliteExtras))
            val completed = nowMs()
            consume(fix)
            if (key != null) sent[key] = maxOf(completed, fix.receivedMs) + MAX_AGE_MS
            publishing.reset()
            lastCompletedAt = completed
            nextPublishAt = completed + 1000 / checkNotNull(work.request).rateHz
            if (synchronized(lock) { target === work && sameConnection(fix) }) {
                intervalMs = lastSuccessAt?.let { completed - it }
                lastSuccessAt = completed
                lastPublished = fix
                reportCadence(work)
            }
        } catch (error: Exception) {
            val uncertain = publishStarted && error !is MockGpsNotApplied
            if (uncertain) {
                consume(fix)
                if (key != null) possiblySent[key] = nowMs() + MAX_AGE_MS
            }
            if (fix.feed != null && !synchronized(lock) { target === work && sameConnection(fix) }) return
            clearMetrics()
            if (permissionFailure(error)) {
                setup.fail(nowMs(), MockGpsIssue.PERMISSION, retryable = false)
                checkNotNull(registration).retiring = true
                if (finishCleanup(work)) reportSetupFailure(work)
            } else {
                publishing.fail(nowMs(), MockGpsIssue.PUBLISH, retryable = true)
                if (input == null && !uncertain && !publishing.exhausted && current(work)) retryFix = fix
                report(work, MockGpsPhase.FAILED, publishing.issue)
            }
        }
        // A retry or a newer offer can survive this call, but never schedule a catch-up burst.
        if (!publishing.exhausted && current(work) && (input != null || synchronized(lock) { offered != null })) {
            val due = publishing.due ?: nextPublishAt
            wake(due)
            absorbOffersAt = due
        }
        publishing.due?.let(::wake)
    }

    private fun fresh(fix: Fix) = nowMs() - fix.receivedMs in 0..MAX_AGE_MS

    private fun sameConnection(fix: Fix) = feed === fix.feed &&
        fix.feed?.generation() == fix.observation?.generation

    private fun eligible(fix: Fix) =
        (fix.observation == null || checkNotNull(fix.feed).isEligible(fix.observation)) &&
            synchronized(lock) { target === fix.target && sameConnection(fix) } &&
            fix.observation?.receipt?.valid != false

    private fun consume(fix: Fix) {
        fix.observation?.let { checkNotNull(fix.feed).consumed(it) }
    }

    private fun clearMetrics() {
        clearSamples()
        retryFix = null
    }

    private fun clearSamples() {
        lastSuccessAt = null
        intervalMs = null
        lastPublished = null
    }

    private fun authorize() {
        if (!platform.authorized()) throw SecurityException()
    }

    private fun ready(attempt: Attempt): Boolean {
        if (attempt.exhausted) return false
        val due = attempt.due ?: return true
        if (due <= nowMs()) return true
        wake(due)
        return false
    }

    private fun wake(at: Long) {
        wakeAt = minOf(wakeAt ?: at, at)
    }

    private fun failSetup(work: Target, error: Exception, issue: MockGpsIssue, retryable: Boolean = true) {
        setup.fail(nowMs(), setupIssue(error, issue), retryable && !permissionFailure(error))
        reportSetupFailure(work)
    }

    private fun setupIssue(error: Exception, fallback: MockGpsIssue) =
        if (permissionFailure(error)) MockGpsIssue.PERMISSION else fallback

    private fun permissionFailure(error: Exception) = when (error) {
        is MockGpsNotApplied, is MockGpsUncertainMutation -> error.cause is SecurityException
        else -> error is SecurityException
    }

    private fun reportSetupFailure(work: Target) {
        setup.due?.let(::wake)
        report(work, if (setup.issue == MockGpsIssue.PERMISSION) MockGpsPhase.NOT_PERMITTED else MockGpsPhase.FAILED, setup.issue)
    }

    private fun reportCleanup(work: Target) {
        cleanup.due?.let(::wake)
        report(
            work, MockGpsPhase.CLEANUP_PENDING, cleanup.issue,
            action = MockGpsRecoveryAction.RETRY_CLEANUP.takeIf { cleanup.exhausted },
        )
    }

    private fun reportUnknown(work: Target, issue: MockGpsIssue = MockGpsIssue.OWNERSHIP_UNCERTAIN) {
        report(
            work, MockGpsPhase.RESET_REQUIRED, issue,
            action = MockGpsRecoveryAction.RESET.takeIf { resetAttemptLease != work.lease },
        )
    }

    private fun reportCadence(work: Target) {
        val now = nowMs()
        val fix = lastPublished?.takeIf {
            now - it.receivedMs in 0..MAX_AGE_MS && synchronized(lock) { sameConnection(it) }
        }
        val age = fix?.let { now - it.receivedMs }
        if (fix != null) wake(fix.receivedMs + MAX_AGE_MS + 1) else clearSamples()
        report(
            work, if (age == null) MockGpsPhase.WAITING_FOR_FIX else MockGpsPhase.PUBLISHED,
            interval = intervalMs.takeIf { age != null }, age = age, displayedFix = fix,
        )
    }

    private fun report(
        work: Target,
        phase: MockGpsPhase,
        issue: MockGpsIssue? = null,
        action: MockGpsRecoveryAction? = null,
        interval: Long? = null,
        age: Long? = null,
        displayedFix: Fix? = null,
    ) {
        val status = synchronized(lock) {
            if (target !== work) return
            if (displayedFix != null && !sameConnection(displayedFix)) return
            statusFix = displayedFix
            val pendingAction = recovery?.takeIf { it.action == action }
            recovery = if (action == null || command != null) null else
                pendingAction ?: Recovery(work, action, ++tokenSequence)
            val result = MockGpsStatus(
                work.request?.sessionId, work.request?.revision, phase, interval, age, issue, action, recovery?.token,
                displayedFix?.observation?.generation ?: feed?.generation(),
                displayedFix?.observation?.snapshot?.engine,
            )
            if (latest == result) return
            latest = result
            result
        }
        // Recipients reconcile session/revision with their own current snapshot. Never block admission.
        try {
            onStatus(status)
        } catch (_: Exception) {
            // Status is advisory; the immutable snapshot remains available.
        }
    }

    private companion object {
        val SUPPORTED_RATES = setOf(1, 2, 5, 10)
        const val RETRY_MS = 1000L
        const val MAX_AGE_MS = 5000L
        const val MAX_POSSIBLY_SENT = 64
    }
}

private fun MockFixFeed.Observation.toUpdate() = with(snapshot) {
    MockLocationUpdate(
        latDeg, lonDeg, ellipsoidalHeightM, mslAltitudeM, horizontalAccuracyM?.toFloat(),
        verticalAccuracyM?.toFloat(), updatedAtMillis, satellitesUsed, satellitesInView,
    )
}
