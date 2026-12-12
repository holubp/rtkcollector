package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StateBroadcastRateLimiterTest {
    @Test fun `loss and recovery are not coalesced with routine dashboard updates`() {
        val queue = mutableListOf<Runnable>()
        val owner = Thread()
        val seen = mutableListOf<String>()
        val delivery = CaptureDashboardDelivery({ queue.add(it) }, { owner }, { seen.add("routine") })
        delivery.transition(owner) { seen.add("lost") }
        delivery.transition(owner) { seen.add("recovered") }
        repeat(50) { delivery.offer(owner) }
        queue.forEach { it.run() }
        assertTrue(seen == listOf("lost", "recovered", "routine"))
    }

    @Test fun `receiver only queues one dashboard update and stale sessions cannot publish`() {
        val queue = mutableListOf<Runnable>()
        var current = Thread()
        var publications = 0
        val delivery = CaptureDashboardDelivery({ queue.add(it) }, { current }, { publications++ })
        repeat(1000) { delivery.offer(current) }
        assertTrue(publications == 0)
        current = Thread()
        queue.single().run()
        assertTrue(publications == 0)
        queue.clear()
        repeat(1000) { delivery.offer(current) }
        queue.single().run()
        assertTrue(publications == 1)
    }

    @Test
    fun `routine broadcasts are limited to configured interval`() {
        val limiter = StateBroadcastRateLimiter(minIntervalMillis = 250)

        assertTrue(limiter.shouldBroadcast(10_000))
        assertFalse(limiter.shouldBroadcast(10_249))
        assertTrue(limiter.shouldBroadcast(10_250))
        assertFalse(limiter.shouldBroadcast(10_499))
        assertTrue(limiter.shouldBroadcast(10_500))
    }

    @Test
    fun `reset allows the next routine broadcast immediately`() {
        val limiter = StateBroadcastRateLimiter(minIntervalMillis = 1_000)

        assertTrue(limiter.shouldBroadcast(10_000))
        assertFalse(limiter.shouldBroadcast(10_100))

        limiter.reset()

        assertTrue(limiter.shouldBroadcast(10_100))
    }
}
