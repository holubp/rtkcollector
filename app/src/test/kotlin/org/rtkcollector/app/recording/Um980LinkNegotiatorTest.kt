package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Um980LinkNegotiatorTest {
    @Test
    fun `verified initial rate preserves device switch and verified target ordering`() {
        val port = FakePort()

        assertEquals(LinkResult.CONFIGURED, attempt(port))
        val init = Send("init-commands", initialBaud, initCommands)
        val initIndex = port.trace.indexOf(init)
        assertTrue(port.trace.indexOf(Check(initialBaud, RateProof.VERIFIED)) in 0 until initIndex)
        assertEquals(
            listOf(
                init,
                Send("device-baud-switch", initialBaud, switchCommands),
                Settle(500),
                Host(operatingBaud),
                Drain,
                Check(operatingBaud, RateProof.VERIFIED),
                Send("mode-commands", operatingBaud, modeCommands),
            ),
            port.trace.drop(initIndex),
        )
    }

    @Test
    fun missedFirstSwitchRecoversBeforeWatchdog() {
        // The reply window closes on corrupt traffic without any qualifying frame.
        val port = FakePort(ignoreFirstSwitch = true)

        assertEquals(LinkResult.RETRY, attempt(port))
        val firstRetryMs = port.nowMs
        assertTrue(firstRetryMs in 1L..14_999L, "retry requested at ${firstRetryMs}ms")
        val firstAttempt = port.trace.toList()
        val switch = Send("device-baud-switch", initialBaud, switchCommands)
        assertEquals(1, firstAttempt.count { it == switch })
        assertTrue(firstAttempt.none { it is Send && it.stage == "mode-commands" })
        assertTrue(firstAttempt.drop(firstAttempt.indexOf(switch) + 1)
            .contains(Check(operatingBaud, RateProof.ABSENT)))

        assertEquals(LinkResult.CONFIGURED, attempt(port))
        val retry = port.trace.drop(firstAttempt.size)
        val replay = retry.indexOf(switch)
        assertTrue(replay >= 0)
        val beforeReplay = retry.take(replay)
        assertTrue(Check(initialBaud, RateProof.VERIFIED) in beforeReplay)
        assertTrue(Check(operatingBaud, RateProof.ABSENT) in beforeReplay)
        assertEquals(1, retry.count { it == switch })
        assertEquals(
            listOf(Check(operatingBaud, RateProof.VERIFIED), Send("mode-commands", operatingBaud, modeCommands)),
            retry.takeLast(2),
        )
    }

    @Test
    fun alreadyAtTargetStillInitializes() {
        val port = FakePort(deviceBaud = operatingBaud, wrongRateProof = RateProof.INCONCLUSIVE)

        assertEquals(LinkResult.CONFIGURED, attempt(port))
        val init = Send("init-commands", operatingBaud, initCommands)
        assertTrue(port.trace.indexOf(Check(operatingBaud, RateProof.VERIFIED)) in 0 until port.trace.indexOf(init))
        assertEquals(listOf(init, Send("mode-commands", operatingBaud, modeCommands)), port.trace.filterIsInstance<Send>())
        assertTrue(port.trace.none { it is Settle || it == Drain })
    }

    @Test
    fun `rechecking an unverified port never blindly replays the switch or initialization`() {
        val port = FakePort(ignoreFirstSwitch = true)
        assertEquals(LinkResult.RETRY, attempt(port))
        val retryStart = port.trace.size
        port.deviceBaud = null
        port.wrongRateProof = RateProof.INCONCLUSIVE

        assertEquals(LinkResult.RETRY, attempt(port))
        val retry = port.trace.drop(retryStart)
        assertEquals(
            setOf(Check(initialBaud, RateProof.INCONCLUSIVE), Check(operatingBaud, RateProof.INCONCLUSIVE)),
            retry.filterIsInstance<Check>().toSet(),
        )
        assertTrue(retry.none { it is Send })
    }

    @Test
    fun `absent and inconclusive discovery checks try only the configured rates once`() {
        for (proof in listOf(RateProof.ABSENT, RateProof.INCONCLUSIVE)) {
            val port = FakePort(deviceBaud = null, wrongRateProof = proof)

            assertEquals(LinkResult.RETRY, attempt(port), proof.name)
            val checks = port.trace.filterIsInstance<Check>()
            assertEquals(2, checks.size, proof.name)
            assertEquals(setOf(Check(initialBaud, proof), Check(operatingBaud, proof)), checks.toSet())
            assertTrue(port.trace.none { it is Send || it is Settle || it == Drain })
        }
    }

    @Test
    fun `a single configured rate needs proof but no baud transition`() {
        val singleRatePlan = Um980BaudTransitionPlan.build(
            initialBaud, initialBaud, initCommands, emptyList(), modeCommands,
        )
        val port = FakePort()
        assertEquals(LinkResult.CONFIGURED, Um980LinkNegotiator.runAttempt(singleRatePlan, port) { true })
        assertEquals(
            listOf(
                Check(initialBaud, RateProof.VERIFIED),
                Send("init-commands", initialBaud, initCommands),
                Send("mode-commands", initialBaud, modeCommands),
            ),
            port.trace.filterNot { it is Host },
        )
    }

    @Test
    fun `receiver can finish booting after the first probe window without blind writes`() {
        val port = FakePort(deviceBaud = null)
        assertEquals(LinkResult.RETRY, attempt(port))
        assertEquals(3_000L, port.nowMs)
        assertTrue(port.trace.none { it is Send })

        val booted = port.trace.size
        port.deviceBaud = initialBaud
        assertEquals(LinkResult.CONFIGURED, attempt(port))
        val afterBoot = port.trace.drop(booted)
        val firstSend = afterBoot.indexOfFirst { it is Send }
        assertTrue(firstSend > 0)
        assertTrue(Check(initialBaud, RateProof.VERIFIED) in afterBoot.take(firstSend))
        assertEquals(1, afterBoot.filterIsInstance<Send>().count { it.stage == "device-baud-switch" })
        assertEquals(Send("mode-commands", operatingBaud, modeCommands), afterBoot.last())
        assertTrue(port.nowMs < 15_000L)
    }

    @Test
    fun `cancel during blocked init write never changes host baud or sends later commands`() {
        val rawPort = FakePort()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val current = java.util.concurrent.atomic.AtomicBoolean(true)
        val blocked = object : LinkPort by rawPort {
            override fun send(stage: String, commands: List<String>) {
                rawPort.send(stage, commands)
                if (stage == "init-commands") {
                    entered.countDown()
                    assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                }
            }
        }
        val result = java.util.concurrent.FutureTask { Um980LinkNegotiator.runAttempt(plan, blocked, current::get) }
        Thread(result).apply { isDaemon = true; start() }
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            current.set(false)
        } finally {
            release.countDown()
        }
        assertEquals(LinkResult.CANCELLED, result.get(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(listOf(Send("init-commands", initialBaud, initCommands)), rawPort.trace.filterIsInstance<Send>())
        assertTrue(rawPort.trace.none { it is Settle || it == Drain || it is Host })
    }

    @Test
    fun `invalid plan and fatal audit failure do not cause blind replay`() {
        val port = FakePort()
        val invalid = Um980BaudTransitionPlan(listOf(
            Um980BaudStep.OpenHostAtProfileBaud(initialBaud),
            Um980BaudStep.ReconfigureHostBaud(operatingBaud),
        ))
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            Um980LinkNegotiator.runAttempt(invalid, port) { true }
        }
        assertTrue(port.trace.isEmpty())
        val error = java.io.IOException("audit failure")
        val failingPort = object : LinkPort by port {
            override fun send(stage: String, commands: List<String>) { throw error }
        }
        val thrown = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) {
            Um980LinkNegotiator.runAttempt(plan, failingPort) { true }
        }
        assertEquals(error, thrown)
        assertTrue(port.trace.all { it is Check })
    }

    @Test
    fun `ownership loss fences each remaining operation and the configured result`() {
        val baseline = FakePort()
        assertEquals(LinkResult.CONFIGURED, attempt(baseline))

        for (stopAfter in 0..baseline.trace.size) {
            val port = FakePort()
            assertEquals(
                LinkResult.CANCELLED,
                Um980LinkNegotiator.runAttempt(plan, port) { port.trace.size < stopAfter },
                "ownership lost after $stopAfter operations",
            )
            assertEquals(baseline.trace.take(stopAfter), port.trace, "operations after ownership loss")
        }
    }

    private fun attempt(port: FakePort): LinkResult =
        Um980LinkNegotiator.runAttempt(plan, port) { true }

    private sealed interface Operation
    private data class Check(val baud: Int, val proof: RateProof) : Operation
    private data class Send(val stage: String, val baud: Int, val commands: List<String>) : Operation
    private data class Host(val baud: Int) : Operation
    private data class Settle(val millis: Long) : Operation
    private data object Drain : Operation

    private class FakePort(
        var deviceBaud: Int? = initialBaud,
        var wrongRateProof: RateProof = RateProof.ABSENT,
        private val ignoreFirstSwitch: Boolean = false,
    ) : LinkPort {
        val trace = mutableListOf<Operation>()
        var nowMs = 0L
            private set
        private var hostBaud = initialBaud
        private var switches = 0

        override fun checkRate(baud: Int, timeoutMs: Long): RateProof {
            expectConfiguredRate(baud)
            assertEquals(1_500L, timeoutMs, "single reply budget")
            hostBaud = baud
            val proof = if (baud == deviceBaud) RateProof.VERIFIED else wrongRateProof
            nowMs += if (proof == RateProof.VERIFIED) 1L else timeoutMs
            record(Check(baud, proof))
            return proof
        }

        override fun send(stage: String, commands: List<String>) {
            record(Send(stage, hostBaud, commands.toList()))
            if (stage == "device-baud-switch" && hostBaud == deviceBaud) {
                switches++
                if (!ignoreFirstSwitch || switches > 1) deviceBaud = operatingBaud
            }
        }

        override fun awaitSettle(delayMs: Long): Boolean {
            record(Settle(delayMs))
            nowMs += delayMs
            return true
        }

        override fun switchHost(baud: Int) {
            expectConfiguredRate(baud)
            record(Host(baud))
            hostBaud = baud
        }

        override fun drain() {
            record(Drain)
        }

        private fun record(operation: Operation) {
            assertTrue(trace.size < 24, "negotiation did not yield within its scripted I/O budget")
            trace += operation
        }

        private fun expectConfiguredRate(baud: Int) {
            assertTrue(baud == initialBaud || baud == operatingBaud, "unexpected rate $baud")
        }
    }

    private companion object {
        const val initialBaud = 230400
        const val operatingBaud = 921600
        val initCommands = listOf("UNLOG COM1")
        val switchCommands = listOf("CONFIG COM1 921600")
        val modeCommands = listOf("BESTNAVB COM1 1")
        val plan = Um980BaudTransitionPlan.build(
            initialBaud, operatingBaud, initCommands, switchCommands, modeCommands,
        )
    }
}
