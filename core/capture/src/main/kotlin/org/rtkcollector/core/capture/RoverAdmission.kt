package org.rtkcollector.core.capture

import java.util.concurrent.atomic.AtomicReference

data class RxAdmission(
    val rxStart: Long,
    val rxEnd: Long,
    val usbGeneration: Long,
    val correctionGeneration: Long?,
    val recovery: RxRecoveryBoundary? = null,
)

class RxRecoveryBoundary internal constructor(
    val afterOffset: Long,
    val armedAtMillis: Long,
    internal val usbGeneration: Long,
)

/** One session-wide observed cursor, independent of persistence or advisory delivery. */
class RoverAdmission {
    private data class State(
        val observedEnd: Long,
        val correctionGeneration: Long?,
        val recovery: RxRecoveryBoundary? = null,
    )
    private val current = AtomicReference(State(0L, null))

    fun observedEnd(): Long = current.get().observedEnd

    fun admit(count: Int, usbGeneration: Long): RxAdmission {
        require(count > 0) { "Cannot admit an empty receiver read" }
        while (true) {
            val before = current.get()
            val after = before.copy(observedEnd = Math.addExact(before.observedEnd, count.toLong()))
            if (current.compareAndSet(before, after)) {
                return RxAdmission(before.observedEnd, after.observedEnd, usbGeneration, before.correctionGeneration,
                    before.recovery?.takeIf { it.usbGeneration == usbGeneration })
            }
        }
    }

    fun beginRecovery(usbGeneration: Long, nowMillis: Long): RxRecoveryBoundary {
        while (true) {
            val before = current.get()
            val boundary = RxRecoveryBoundary(before.observedEnd, nowMillis, usbGeneration)
            if (current.compareAndSet(before, before.copy(recovery = boundary))) return boundary
        }
    }

    fun finishRecovery(boundary: RxRecoveryBoundary) {
        while (true) {
            val before = current.get()
            if (before.recovery !== boundary) return
            if (current.compareAndSet(before, before.copy(recovery = null))) return
        }
    }

    fun transition(expected: Long?, next: Long?): Long {
        while (true) {
            val before = current.get()
            check(before.correctionGeneration == expected) { "Receiver admission owner changed" }
            if (current.compareAndSet(before, before.copy(correctionGeneration = next))) return before.observedEnd
        }
    }
}
