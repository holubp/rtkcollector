package org.rtkcollector.app.alarms

import java.io.Closeable
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

fun interface AlarmEffect { fun apply(state: AlarmDesiredState, isCurrent: () -> Boolean) }

/** One in-flight and one conflated desired state per independent effect lane. */
class AlarmEffectDispatcher(notification: AlarmEffect, audio: AlarmEffect,
    private val onFailure: (String) -> Unit = {},
    private val onScopedFailure: (String, AlarmDesiredState) -> Unit = { _, _ -> },
    private val retireNotifications: (Long) -> Unit = {}) : Closeable {
    private val closed = AtomicBoolean(false)
    private val latest = AtomicReference(AlarmDesiredState.EMPTY)
    private val pendingRetirement = AtomicLong(-1)
    private inner class Lane(private val label: String, private val effect: AlarmEffect) {
        private val pending = AtomicBoolean(false)
        private val ready = Semaphore(0)
        private val notificationLane = label == "notification"
        init {
            runCatching { Thread({
                while (!closed.get() || pending.get() || notificationLane && pendingRetirement.get() >= 0) {
                    try { ready.acquire() } catch (_: InterruptedException) { break }
                    if (notificationLane) {
                        val through = pendingRetirement.getAndSet(-1)
                        if (through >= 0) runCatching { retireNotifications(through) }
                            .onFailure { runCatching { onFailure("notification cleanup") } }
                    }
                    if (!pending.getAndSet(false)) continue
                    val next = latest.get()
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
    private fun current(state: AlarmDesiredState, finalVisual: Boolean = false) =
        (!closed.get() || finalVisual) && latest.get() == state
    fun offer(desired: AlarmDesiredState): Boolean {
        if (closed.get()) return false
        while (true) {
            val old = latest.get()
            if (desired.generation < old.generation || desired.generation == old.generation && desired.revision < old.revision) return false
            if (latest.compareAndSet(old, desired)) break
        }
        visual.offer(); acoustic.offer()
        return true
    }
    fun invalidate(generation: Long) {
        if (generation < 0 || closed.get()) return
        val clear = latest.updateAndGet { if (it.generation == generation)
            it.copy(revision = it.revision + 1, visibleEpisodes = emptyList(), activeEpisodes = emptyList(),
                audio = null, terminalAlertPending = false) else it }
        // A fenced or conflated next desired state cannot subsume Android cancellation.
        if (pendingRetirement.getAndUpdate { maxOf(it, generation) } < 0) visual.wake()
        if (clear.generation == generation) { visual.offer(); acoustic.offer() }
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        visual.stop(drain = latest.get().generation >= 0); acoustic.stop()
    }
}
