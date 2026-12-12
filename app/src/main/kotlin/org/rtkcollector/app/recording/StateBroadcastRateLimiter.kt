package org.rtkcollector.app.recording

internal class StateBroadcastRateLimiter(
    private val minIntervalMillis: Long,
) {
    private var lastBroadcastAtMillis: Long? = null

    @Synchronized fun shouldBroadcast(nowMillis: Long): Boolean {
        val last = lastBroadcastAtMillis
        if (last != null && nowMillis - last < minIntervalMillis) {
            return false
        }
        lastBroadcastAtMillis = nowMillis
        return true
    }

    @Synchronized fun reset() {
        lastBroadcastAtMillis = null
    }
}

/** Queue only the worker identity. Read the current snapshot at delivery, never replay a stale copy. */
internal class CaptureDashboardDelivery(
    private val schedule: (Runnable) -> Unit,
    private val current: () -> Thread?,
    publish: () -> Unit,
) {
    private val delivery = LatestNtripStatusDelivery<Thread>(schedule) { owner ->
        if (owner === current()) publish()
    }
    fun offer(owner: Thread) = delivery.offer(owner)
    fun transition(owner: Thread, publishSnapshot: () -> Unit) {
        schedule(Runnable { if (owner === current()) publishSnapshot() })
    }
}
