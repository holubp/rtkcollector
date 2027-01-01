package org.rtkcollector.app.alarms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.app.ui.alarms.AlarmSettingsUiModel
import org.rtkcollector.core.session.SessionMode

class AlarmSettingsUiModelTest {
    @Test fun receiverPhrasesNormalizeIndependentlyAndEnforceLimit() {
        val defaults = AlarmSettingsSnapshot.defaults()
        val category = AlarmCategory.CONNECTION_LOST
        val original = defaults.categories.getValue(category)
        val changed = AlarmSettingsUiModel(defaults).update(category, original.copy(
            warningText = "Keep warning", communicationFailureText = "  ", waitingForPositionText = " Private wait "))
        val row = changed.categories.getValue(category)
        assertEquals("Keep warning", row.warningText)
        assertEquals(original.communicationFailureText, row.communicationFailureText)
        assertEquals("Private wait", row.waitingForPositionText)
        assertEquals(defaults.categories - category, changed.categories - category)
        assertThrows(IllegalArgumentException::class.java) {
            AlarmSettingsUiModel(defaults).update(category, original.copy(communicationFailureText = "x".repeat(181)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AlarmSettingsUiModel(defaults).update(category, original.copy(waitingForPositionText = "x".repeat(181)))
        }
    }
    @Test fun rateDelayBoundsAndPhraseReset() {
        val defaults = AlarmSettingsSnapshot.defaults()
        val category = AlarmCategory.UPLOAD_INTERRUPTED
        val original = defaults.categories.getValue(category)
        val updated = AlarmSettingsUiModel(defaults).update(category,
            original.copy(warningText = "  ", recoveryText = " Custom recovery. ", delaySeconds = 120))
        assertEquals(original.warningText, updated.categories.getValue(category).warningText)
        assertEquals("Custom recovery.", updated.categories.getValue(category).recoveryText)
        assertEquals(120, updated.categories.getValue(category).delaySeconds)
        assertEquals(defaults.categories.getValue(AlarmCategory.POSITION_LOST),
            updated.categories.getValue(AlarmCategory.POSITION_LOST))
        val ui = AlarmSettingsUiModel(updated)
        assertEquals(2f, ui.rateTenths(20).voiceRate)
        assertEquals(0.5f, ui.rateTenths(5).voiceRate)
        assertEquals(1, ui.stableRecovery(1).ntripRecoverySeconds)
        assertThrows(IllegalArgumentException::class.java) { ui.rateTenths(21) }
        assertThrows(IllegalArgumentException::class.java) { ui.stableRecovery(121) }
        assertThrows(IllegalArgumentException::class.java) { ui.update(category, original.copy(warningText = "x".repeat(181))) }
        assertThrows(IllegalArgumentException::class.java) { ui.update(category, original.copy(delaySeconds = 0)) }
    }

    @Test fun titlesAndLegacyIdentifiersStayStable() {
        val ordered = AlarmCategory.entries.sortedByDescending { it.priority }
        assertEquals(listOf("Recording interrupted", "Receiver disconnected", "Position lost",
            "RTKLIB processing failed", "NTRIP download failed to start", "NTRIP download interrupted",
            "NTRIP upload failed to start", "NTRIP upload interrupted"), ordered.map { it.title })
        assertEquals(listOf("CONNECTION_LOST", "POSITION_LOST", "RECORDING_INTERRUPTED"),
            AlarmCategory.entries.take(3).map { it.name })
        assertEquals(listOf(0, 1, 2), AlarmCategory.entries.take(3).map { it.ordinal })
    }
    @Test fun numericDefaultsAndRateBounds() {
        val defaults = AlarmSettingsSnapshot.defaults()
        assertEquals(1f, defaults.voiceRate)
        assertEquals(10, defaults.ntripRecoverySeconds)
        assertEquals(listOf(30, 15, 30, 15), listOf(
            AlarmCategory.DOWNLOAD_START_FAILED, AlarmCategory.DOWNLOAD_INTERRUPTED,
            AlarmCategory.UPLOAD_START_FAILED, AlarmCategory.UPLOAD_INTERRUPTED
        ).map { defaults.categories.getValue(it).delaySeconds })
        assertTrue(defaults.disableTtsInBaseMode)
        assertFalse(defaults.disableBeepingInBaseMode)
        assertEquals(0.5f, defaults.copy(voiceRate = 0.5f).voiceRate)
        assertEquals(2.0f, defaults.copy(voiceRate = 2.0f).voiceRate)
        for (invalid in listOf(0.4f, 0.55f, 2.1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { defaults.copy(voiceRate = invalid) }
        }
    }

    @Test fun recoveryDependsOnSpeechWithoutChangingSavedChoice() {
        val defaults = AlarmSettingsSnapshot.defaults()
        val position = defaults.categories.getValue(AlarmCategory.POSITION_LOST).copy(speech = false, speakOnRecovery = true)
        val saved = defaults.copy(categories = defaults.categories + (AlarmCategory.POSITION_LOST to position))
        assertFalse(saved.effective(SessionMode.ROVER).categories.getValue(AlarmCategory.POSITION_LOST).speakOnRecovery)
        assertTrue(saved.categories.getValue(AlarmCategory.POSITION_LOST).speakOnRecovery)
    }

    @Test fun baseSwitchesAreIndependentAndPreserveSavedChoices() {
        val original = AlarmSettingsSnapshot.defaults()
        val position = original.categories.getValue(AlarmCategory.POSITION_LOST)
        val saved = original.copy(disableTtsInBaseMode = false, disableBeepingInBaseMode = true,
            categories = original.categories + (AlarmCategory.POSITION_LOST to position.copy(
                sound = AlarmSoundChoice.SystemNotification("content://settings/system/notification_sound"))))
        for (mode in listOf(SessionMode.TEMPORARY_BASE_PREPARATION, SessionMode.FIXED_BASE)) {
            val base = saved.effective(mode)
            for (category in AlarmCategory.entries) {
                val before = saved.categories.getValue(category)
                val after = base.categories.getValue(category)
                assertEquals(before.visual, after.visual)
                assertFalse(after.acoustic)
                assertEquals(before.speech, after.speech)
                assertEquals(before.speakOnRecovery, after.speakOnRecovery)
                assertEquals(before.sound, after.sound)
            }
        }
        assertEquals(saved, saved.effective(SessionMode.ROVER))
        assertTrue(saved.categories.getValue(AlarmCategory.POSITION_LOST).acoustic)
    }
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
