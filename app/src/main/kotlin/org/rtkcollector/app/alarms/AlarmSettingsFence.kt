package org.rtkcollector.app.alarms

import java.util.concurrent.atomic.AtomicReference

/** Effects are admitted only for the settings revision applied by the current policy. */
class AlarmSettingsFence {
    private data class Expected(val generation: Long, val revision: Long)
    private val expected = AtomicReference(Expected(-1, 0))
    fun expect(generation: Long, revision: Long) { expected.set(Expected(generation, revision)) }
    fun allows(state: AlarmDesiredState): Boolean = expected.get().let {
        it.generation >= 0 && it.revision > 0 && state.generation == it.generation && state.settingsRevision == it.revision
    }
}
