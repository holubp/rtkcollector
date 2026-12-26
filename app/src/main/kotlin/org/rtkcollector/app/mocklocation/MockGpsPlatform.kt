package org.rtkcollector.app.mocklocation

/** Once invoked, add, remove and publish failures are uncertain unless explicitly classified. */
interface MockGpsPlatform : MockLocationSink {
    fun authorized(): Boolean
    fun add()
    fun enable()
    fun disable()
    /** Return normally on removal or definite absence of test GPS. */
    fun remove()
}

/** Rejection of a valid GPS add on a platform known to reject duplicate names. */
internal class MockGpsPossibleConflict : IllegalArgumentException()

/** A transient add failure known to have occurred before the platform could register GPS. */
internal class MockGpsAddNotRegistered : IllegalStateException()

/** A platform operation definitely did not apply, allowing a safe retry if otherwise eligible. */
internal class MockGpsNotApplied(cause: Exception) : IllegalStateException(cause)

/** A mutation returned without a reliably authorised outcome. */
internal class MockGpsUncertainMutation(cause: Exception) : IllegalStateException(cause)

fun interface MockGpsScheduledTask {
    fun cancel()
}

/** Serial, non-inline scheduling, including for zero delay. Rejection must not enqueue work. */
fun interface MockGpsScheduler {
    fun schedule(delayMs: Long, action: () -> Unit): MockGpsScheduledTask
}
