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

/** Interface-only RED checkpoint. No link operations are performed. */
internal object Um980LinkNegotiator {
    @Suppress("UNUSED_PARAMETER")
    fun runAttempt(plan: Um980BaudTransitionPlan, port: LinkPort, current: () -> Boolean): LinkResult =
        LinkResult.CANCELLED
}
