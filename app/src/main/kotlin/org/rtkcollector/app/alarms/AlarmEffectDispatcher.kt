package org.rtkcollector.app.alarms

import java.io.Closeable
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

fun interface AlarmEffect { fun apply(state: AlarmDesiredState, isCurrent: () -> Boolean) }

/** One in-flight and one conflated desired state per independent effect lane. */
class AlarmEffectDispatcher internal constructor(notification: AlarmEffect, audio: AlarmEffect,
    private val onFailure: (String) -> Unit = {},
    private val onScopedFailure: (String, AlarmDesiredState) -> Unit = { _, _ -> },
    private val retireNotifications: (Long) -> Unit = {},
    private val acknowledgeNotification: (AlarmNotificationAck) -> Unit = {}) : Closeable {
    private val closed = AtomicBoolean(false)
    private data class Admission(val latest: AlarmDesiredState, val retiredThrough: Long) {
        fun allows(state: AlarmDesiredState) = state.generation > retiredThrough || state.isCancelOnly
    }

    // Retire and replace the desired state atomically; draining cleanup never reopens admission.
    private val admission = AtomicReference(Admission(AlarmDesiredState.EMPTY, -1))
    private val pendingRetirement = AtomicLong(-1)
    private val pendingAcks = AtomicReference<List<AlarmNotificationAck>>(emptyList())
    private inner class Lane(private val label: String, private val effect: AlarmEffect) {
        private val pending = AtomicBoolean(false)
        private val ready = Semaphore(0)
        private val notificationLane = label == "notification"
        init {
            runCatching { Thread({
                while (!closed.get() || pending.get() ||
                    notificationLane && (pendingRetirement.get() >= 0 || pendingAcks.get().isNotEmpty())) {
                    try { ready.acquire() } catch (_: InterruptedException) { break }
                    if (notificationLane) {
                        val through = pendingRetirement.getAndSet(-1)
                        if (through >= 0) runCatching { retireNotifications(through) }
                            .onFailure { runCatching { onFailure("notification cleanup") } }
                        for (ack in pendingAcks.getAndSet(emptyList())) {
                            runCatching { acknowledgeNotification(ack) }
                                .onFailure { runCatching { onFailure("notification cleanup") } }
                        }
                    }
                    if (!pending.getAndSet(false)) continue
                    val next = admission.get().latest
                    val finalVisual = closed.get() && notificationLane
                    if (current(next, finalVisual)) runCatching { effect.apply(next) { current(next, finalVisual) } }
                        .onFailure { if (current(next, finalVisual)) runCatching { onFailure(label); onScopedFailure(label, next) } }
                }
            }, "rtkcollector-alarm-$label").apply { isDaemon = true; start() } }
                .onFailure { runCatching { onFailure(label) } }
        }
        fun offer() { if (pending.compareAndSet(false, true)) ready.release() }
        fun wake() { ready.release() }
        fun stop(drain: Boolean = false) { pending.set(drain); ready.release() }
    }
    private val visual = Lane("notification", notification)
    private val acoustic = Lane("audio", audio)
    internal fun acknowledge(ack: AlarmNotificationAck) {
        while (!closed.get()) {
            val queued = pendingAcks.get()
            if (ack in queued) return
            if (pendingAcks.compareAndSet(queued, queued.takeLast(31) + ack)) {
                if (queued.isEmpty()) visual.wake()
                return
            }
        }
    }
    private fun current(state: AlarmDesiredState, finalVisual: Boolean = false) =
        (!closed.get() || finalVisual) && admission.get().let { it.latest == state && it.allows(state) }
    fun offer(desired: AlarmDesiredState): Boolean {
        if (closed.get()) return false
        while (true) {
            val old = admission.get()
            val latest = old.latest
            if (!old.allows(desired) || desired.generation < latest.generation ||
                desired.generation == latest.generation && desired.revision < latest.revision) return false
            if (admission.compareAndSet(old, old.copy(latest = desired))) break
        }
        visual.offer(); acoustic.offer()
        return true
    }
    fun invalidate(generation: Long) {
        if (generation < 0 || closed.get()) return
        val updated = admission.updateAndGet { old ->
            val latest = old.latest
            val clear = if (latest.generation == generation)
                latest.copy(revision = latest.revision + 1, visibleEpisodes = emptyList(), activeEpisodes = emptyList(),
                    audio = null, terminalAlertPending = false, cues = emptyList()) else latest
            old.copy(latest = clear, retiredThrough = maxOf(old.retiredThrough, generation))
        }
        // A fenced or conflated next desired state cannot subsume Android cancellation.
        if (pendingRetirement.getAndUpdate { maxOf(it, generation) } < 0) visual.wake()
        if (updated.latest.generation == generation) { visual.offer(); acoustic.offer() }
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        visual.stop(drain = admission.get().latest.generation >= 0); acoustic.stop()
    }
}
