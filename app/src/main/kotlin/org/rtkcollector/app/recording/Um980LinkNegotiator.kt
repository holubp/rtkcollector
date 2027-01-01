package org.rtkcollector.app.recording

internal enum class LinkResult { CONFIGURED, RETRY, CANCELLED }

internal interface LinkPort {
    /** Selects the host rate if needed and checks fresh proof within the single-reply budget. */
    fun checkRate(baud: Int, timeoutMs: Long): RateProof
    fun send(stage: String, commands: List<String>)
    /** Waits for the device to settle; false means the owner cancelled the wait. */
    fun awaitSettle(delayMs: Long): Boolean
    fun switchHost(baud: Int)
    fun drain()
}

/** Runs only on the current initialization owner, never the USB reader. */
internal object Um980LinkNegotiator {
    private const val REPLY_BUDGET_MS = 1_500L
    private const val DEVICE_SETTLE_MS = 500L

    fun runAttempt(plan: Um980BaudTransitionPlan, port: LinkPort, current: () -> Boolean): LinkResult {
        if (!current()) return LinkResult.CANCELLED
        val initial = requireNotNull((plan.steps.firstOrNull() as? Um980BaudStep.OpenHostAtProfileBaud)?.baud)
        val target = plan.steps.filterIsInstance<Um980BaudStep.ReconfigureHostBaud>().singleOrNull()?.baud ?: initial
        val scripts = plan.steps.filterIsInstance<Um980BaudStep.SendCommands>()
        fun commands(stage: String) = scripts.filter { it.startupStage == stage }.flatMap { it.commands }
        val init = commands("init-commands")
        val switch = commands("device-baud-switch")
        val mode = commands("mode-commands")
        require(plan == Um980BaudTransitionPlan.build(initial, target, init, switch, mode)) {
            "Invalid UM980 baud transition sequence"
        }

        // Prefer an already-running target. When it cannot be proved, check
        // initial again before issuing any command, including on every retry.
        val targetReady = port.checkRate(target, REPLY_BUDGET_MS) == RateProof.VERIFIED
        if (!current()) return LinkResult.CANCELLED
        if (!targetReady) {
            if (initial == target) return LinkResult.RETRY
            val initialReady = port.checkRate(initial, REPLY_BUDGET_MS) == RateProof.VERIFIED
            if (!current()) return LinkResult.CANCELLED
            if (!initialReady) return LinkResult.RETRY
        }
        if (init.isNotEmpty()) {
            port.send("init-commands", init)
            if (!current()) return LinkResult.CANCELLED
        }
        if (!targetReady) {
            port.send("device-baud-switch", switch)
            if (!current() || !port.awaitSettle(DEVICE_SETTLE_MS) || !current()) return LinkResult.CANCELLED
            port.switchHost(target)
            if (!current()) return LinkResult.CANCELLED
            port.drain()
            if (!current()) return LinkResult.CANCELLED
            val verified = port.checkRate(target, REPLY_BUDGET_MS) == RateProof.VERIFIED
            if (!current()) return LinkResult.CANCELLED
            if (!verified) return LinkResult.RETRY
        }
        if (mode.isNotEmpty()) port.send("mode-commands", mode)
        return if (current()) LinkResult.CONFIGURED else LinkResult.CANCELLED
    }
}
