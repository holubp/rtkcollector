package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.app.ui.alarms.AlarmSettingsUiModel
import org.rtkcollector.core.session.SessionMode

class AlarmSettingsUiModelTest {
    @Test fun factoryMatrix() {
        val snapshot = AlarmSettingsSnapshot.defaults()
        val expected = listOf(
            Triple(AlarmCategory.RECORDING_INTERRUPTED, "Recording interrupted. Check the recorder.", "Recording has resumed."),
            Triple(AlarmCategory.CONNECTION_LOST, "GPS receiver disconnected.", "GPS receiver reconnected."),
            Triple(AlarmCategory.POSITION_LOST, "Position lost.", "Position acquired again."),
            Triple(AlarmCategory.RTKLIB_FAILED, "RTKLIB processing interrupted.", "RTKLIB processing resumed."),
            Triple(AlarmCategory.DOWNLOAD_START_FAILED, "Cannot connect to the NTRIP caster.", "NTRIP corrections are now being received."),
            Triple(AlarmCategory.DOWNLOAD_INTERRUPTED, "NTRIP corrections lost.", "NTRIP corrections restored."),
            Triple(AlarmCategory.UPLOAD_START_FAILED, "Cannot start NTRIP upload.", "NTRIP upload started successfully."),
            Triple(AlarmCategory.UPLOAD_INTERRUPTED, "NTRIP upload interrupted.", "NTRIP upload resumed."),
        )
        val ordered = snapshot.categories.keys.sortedByDescending { it.priority }
        assertEquals(expected.map { it.first }, ordered)
        assertEquals(expected.map { it.second to it.third }, ordered.map {
            snapshot.categories.getValue(it).let { row -> row.warningText to row.recoveryText }
        })
        assertEquals(listOf("TRIPLE_HIGH", "TRIPLE_HIGH", "SINGLE_LOW", "DOUBLE_MEDIUM",
            "DOUBLE_LOW", "DOUBLE_LOW", "DOUBLE_LOW", "DOUBLE_LOW"), ordered.map {
            (snapshot.categories.getValue(it).sound as AlarmSoundChoice.BuiltIn).pattern.name
        })
        assertEquals(listOf(true, true, true, false, false, false, false, false), ordered.map {
            snapshot.categories.getValue(it).repeat
        })
        assertTrue(snapshot.categories.values.all { it.visual && it.acoustic && it.speech && it.speakOnRecovery })
        assertEquals(5_000L, snapshot.positionLossDelayMillis)
        assertFalse(snapshot.preferBluetoothAudio)
    }

    @Test fun temporaryAndFixedDoNotMutateRover() {
        val saved = AlarmSettingsSnapshot.defaults()
        val rover = saved.effective(SessionMode.ROVER)
        assertEquals(saved, rover)
        for (mode in listOf(SessionMode.TEMPORARY_BASE_PREPARATION, SessionMode.FIXED_BASE)) {
            val base = saved.effective(mode)
            for (category in AlarmCategory.entries) {
                val original = saved.categories.getValue(category)
                val effective = base.categories.getValue(category)
                assertEquals(original.visual, effective.visual)
                assertEquals(original.acoustic, effective.acoustic)
                assertFalse(effective.speech)
                assertFalse(effective.speakOnRecovery)
            }
            assertEquals(rover, saved.effective(SessionMode.ROVER))
        }
        assertEquals(AlarmSettingsSnapshot.defaults(), saved)
    }
    @Test fun `Bluetooth preference defaults off and survives unrelated setting edits`() {
        val defaults = AlarmSettingsSnapshot.defaults()
        assertFalse(defaults.preferBluetoothAudio)
        val enabled = AlarmSettingsUiModel(defaults).bluetooth(true)
        assertTrue(enabled.preferBluetoothAudio)
        assertEquals(defaults.categories, enabled.categories)
        val changed = AlarmSettingsUiModel(enabled).delaySeconds(9)
        assertTrue(AlarmSettingsUiModel(changed).visual(AlarmCategory.POSITION_LOST, false).preferBluetoothAudio)
        assertFalse(AlarmSettingsUiModel(enabled).bluetooth(false).preferBluetoothAudio)
    }
    @Test fun `independent controls preserve other categories and sound`() {
        val defaults = AlarmSettingsSnapshot.defaults()
        val system = AlarmSoundChoice.SystemNotification("content://settings/system/notification_sound")
        val chosen = AlarmSettingsUiModel(defaults).sound(AlarmCategory.POSITION_LOST, system)
        val disabled = AlarmSettingsUiModel(chosen).acoustic(AlarmCategory.POSITION_LOST, false)
        assertEquals(system, disabled.categories.getValue(AlarmCategory.POSITION_LOST).sound)
        assertTrue(disabled.categories.getValue(AlarmCategory.POSITION_LOST).visual)
        assertEquals(defaults.categories.getValue(AlarmCategory.CONNECTION_LOST), disabled.categories.getValue(AlarmCategory.CONNECTION_LOST))
        assertEquals(60_000L, AlarmSettingsUiModel(disabled).delaySeconds(60).positionLossDelayMillis)
        assertThrows(IllegalArgumentException::class.java) { AlarmSettingsUiModel(disabled).delaySeconds(0) }
    }
}
