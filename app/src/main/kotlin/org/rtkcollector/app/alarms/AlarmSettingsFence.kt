package org.rtkcollector.app.alarms

import java.util.concurrent.atomic.AtomicReference

/** Effects are admitted only for the settings revision applied by the current policy. */
class AlarmSettingsFence {
    private data class Expected(val generation: Long, val requested: Long, val validated: Long)
    private val expected = AtomicReference(Expected(-1, 0, 0))
    val requestedRevision: Long get() = expected.get().requested
    val validatedRevision: Long get() = expected.get().let { if (it.requested == it.validated) it.validated else 0 }

    fun request() { expected.updateAndGet { it.copy(requested = it.requested + 1) } }
    fun bind(generation: Long): Long = expected.updateAndGet { it.copy(generation = generation) }
        .let { if (it.requested == it.validated) it.validated else 0 }
    fun validate(revision: Long): Boolean {
        while (true) {
            val old = expected.get()
            if (old.requested != revision || revision == 0L) return false
            if (expected.compareAndSet(old, old.copy(validated = revision))) return true
        }
    }

    internal fun expect(generation: Long, revision: Long) { expected.set(Expected(generation, revision, revision)) }
    fun allows(state: AlarmDesiredState): Boolean = allows(state.generation, state.settingsRevision)
    fun allows(generation: Long, revision: Long): Boolean = expected.get().let {
        it.generation >= 0 && it.validated > 0 && it.validated == it.requested &&
            generation == it.generation && revision == it.validated
    }
}
