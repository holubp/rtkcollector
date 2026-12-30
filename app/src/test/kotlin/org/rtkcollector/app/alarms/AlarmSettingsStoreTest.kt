package org.rtkcollector.app.alarms

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 27, 33])
class AlarmSettingsStoreTest {
    @Test fun newPreferencesRoundTripAndInvalidFieldsAreIsolated() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("rtkcollector-alarms", 0)
        prefs.edit().clear().commit()
        val store = AlarmSettingsStore(context)
        val original = AlarmSettingsSnapshot.defaults()
        val download = original.categories.getValue(AlarmCategory.DOWNLOAD_START_FAILED).copy(
            delaySeconds = 120, warningText = "Private warning", recoveryText = "Private recovery",
            speech = false, speakOnRecovery = true, repeat = true)
        val saved = original.copy(voiceId = "engine:voice", voiceRate = 1.7f, ntripRecoverySeconds = 1,
            disableTtsInBaseMode = false, disableBeepingInBaseMode = true,
            categories = original.categories + (AlarmCategory.DOWNLOAD_START_FAILED to download))
        store.write(saved)
        assertEquals(saved, AlarmSettingsStore(context).read())
        val root = org.json.JSONObject(prefs.getString("snapshot", "{}")!!)
        assertEquals(1, root.getInt("version"))
        root.put("voiceRate", 1.55)
        root.put("ntripRecoverySeconds", 121)
        root.getJSONObject("DOWNLOAD_START_FAILED").put("delaySeconds", 0).put("recoveryText", " ")
        prefs.edit().putString("snapshot", root.toString()).commit()
        val restored = AlarmSettingsStore(context).read()
        assertEquals(1f, restored.voiceRate, 0.0001f)
        assertEquals(10, restored.ntripRecoverySeconds)
        assertEquals("engine:voice", restored.voiceId)
        assertFalse(restored.disableTtsInBaseMode)
        assertTrue(restored.disableBeepingInBaseMode)
        val row = restored.categories.getValue(AlarmCategory.DOWNLOAD_START_FAILED)
        assertEquals(30, row.delaySeconds ?: -1)
        assertEquals("Private warning", row.warningText)
        assertEquals("NTRIP corrections are now being received.", row.recoveryText)
        assertFalse(row.speech)
        assertTrue(row.speakOnRecovery)
        assertTrue(row.repeat)
    }
    @Test fun malformedNewFieldsPreserveIndependentChoices() {
        val context = RuntimeEnvironment.getApplication()
        val store = AlarmSettingsStore(context)
        val base = AlarmSettingsSnapshot.defaults()
        val position = base.categories.getValue(AlarmCategory.POSITION_LOST).copy(
            visual = false, warningText = "Private warning", speech = false)
        store.write(base.copy(preferBluetoothAudio = true, voiceRate = 1.5f,
            categories = base.categories + (AlarmCategory.POSITION_LOST to position)))
        val prefs = context.getSharedPreferences("rtkcollector-alarms", 0)
        val root = org.json.JSONObject(prefs.getString("snapshot", "{}")!!)
        // The serialized field names here are the proposed Task 3 store contract.
        root.put("ntripRecoverySeconds", -1)
        root.getJSONObject("POSITION_LOST").put("delaySeconds", "invalid")
        prefs.edit().putString("snapshot", root.toString()).commit()
        val restored = AlarmSettingsStore(context).read()
        assertEquals(10, restored.ntripRecoverySeconds)
        assertTrue(restored.preferBluetoothAudio)
        assertEquals(1.5f, restored.voiceRate, 0.0001f)
        assertFalse(restored.categories.getValue(AlarmCategory.POSITION_LOST).visual)
        assertFalse(restored.categories.getValue(AlarmCategory.POSITION_LOST).speech)
        assertEquals("Private warning", restored.categories.getValue(AlarmCategory.POSITION_LOST).warningText)
    }
    @Test fun legacyMutedUpgradeTwice() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("rtkcollector-alarms", 0).edit().clear().putString("snapshot", """
            {"delay":9000,"preferBluetoothAudio":true,
             "RECORDING_INTERRUPTED":{"visual":false,"acoustic":false,"builtin":"SINGLE_LOW"},
             "CONNECTION_LOST":{"visual":true,"acoustic":false,"uri":"content://settings/system/notification_sound"},
             "POSITION_LOST":{"visual":false,"acoustic":true,"builtin":"TRIPLE_HIGH"}}
        """.trimIndent()).commit()
        val firstRead = AlarmSettingsStore(context).read()
        val upgraded = context.getSharedPreferences("rtkcollector-alarms", 0).getString("snapshot", null)
        val secondRead = AlarmSettingsStore(context).read()
        assertEquals(upgraded, context.getSharedPreferences("rtkcollector-alarms", 0).getString("snapshot", null))
        assertEquals(1, org.json.JSONObject(upgraded!!).getInt("version"))
        assertEquals(firstRead, secondRead)
        assertEquals(9_000L, secondRead.positionLossDelayMillis)
        assertTrue(secondRead.preferBluetoothAudio)
        val interruption = secondRead.categories.getValue(AlarmCategory.RECORDING_INTERRUPTED)
        assertFalse(interruption.visual)
        assertFalse(interruption.acoustic)
        assertFalse(interruption.speech)
        assertEquals(AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.SINGLE_LOW), interruption.sound)
        val connection = secondRead.categories.getValue(AlarmCategory.CONNECTION_LOST)
        assertTrue(connection.visual)
        assertFalse(connection.acoustic)
        assertFalse(connection.speech)
        assertEquals(AlarmSoundChoice.SystemNotification("content://settings/system/notification_sound"), connection.sound)
        val position = secondRead.categories.getValue(AlarmCategory.POSITION_LOST)
        assertFalse(position.visual)
        assertTrue(position.acoustic)
        assertTrue(position.speech)
        assertEquals(AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.TRIPLE_HIGH), position.sound)
        for (category in listOf(AlarmCategory.RTKLIB_FAILED, AlarmCategory.DOWNLOAD_START_FAILED,
            AlarmCategory.DOWNLOAD_INTERRUPTED, AlarmCategory.UPLOAD_START_FAILED, AlarmCategory.UPLOAD_INTERRUPTED)) {
            val row = secondRead.categories.getValue(category)
            assertFalse(row.visual)
            assertFalse(row.acoustic)
            assertFalse(row.speech)
            assertFalse(row.repeat)
            assertEquals(if (category == AlarmCategory.RTKLIB_FAILED) "DOUBLE_MEDIUM" else "DOUBLE_LOW",
                (row.sound as AlarmSoundChoice.BuiltIn).pattern.name)
        }
    }

    @Test fun malformedFieldsDoNotEraseOtherPreferences() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("rtkcollector-alarms", 0).edit().clear().putString("snapshot", """
            {"delay":"not a number","preferBluetoothAudio":true,
             "RECORDING_INTERRUPTED":{"visual":false,"acoustic":false,"uri":"https://invalid.example/sound"},
             "POSITION_LOST":{"visual":false,"acoustic":true,"builtin":"TRIPLE_HIGH"}}
        """.trimIndent()).commit()
        val actual = AlarmSettingsStore(context).read()
        assertEquals(5_000L, actual.positionLossDelayMillis)
        assertTrue(actual.preferBluetoothAudio)
        assertFalse(actual.categories.getValue(AlarmCategory.RECORDING_INTERRUPTED).visual)
        assertFalse(actual.categories.getValue(AlarmCategory.RECORDING_INTERRUPTED).acoustic)
        assertEquals(AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.TRIPLE_HIGH),
            actual.categories.getValue(AlarmCategory.RECORDING_INTERRUPTED).sound)
        assertFalse(actual.categories.getValue(AlarmCategory.POSITION_LOST).visual)
        assertEquals(AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.TRIPLE_HIGH),
            actual.categories.getValue(AlarmCategory.POSITION_LOST).sound)
    }
    @Test fun `stop timing persists without changing logging and corrupt values default safely`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("rtkcollector-stop-confirmation", 0)
        prefs.edit().clear().commit()
        val logging = org.rtkcollector.app.diagnostics.DiagnosticsSettings(context)
        logging.level = org.rtkcollector.app.diagnostics.DiagnosticLevel.VERBOSE
        val settings = org.rtkcollector.app.settings.StopConfirmationSettings(context)
        assertEquals(org.rtkcollector.app.recording.StopConfirmationTiming(2, 10), settings.timing)
        settings.timing = org.rtkcollector.app.recording.StopConfirmationTiming(60, 120)
        assertEquals(settings.timing, org.rtkcollector.app.settings.StopConfirmationSettings(context).timing)
        prefs.edit().putInt("delaySeconds", 0).commit()
        assertEquals(org.rtkcollector.app.recording.StopConfirmationTiming(), settings.timing)
        prefs.edit().putString("delaySeconds", "bad-type").commit()
        assertEquals(org.rtkcollector.app.recording.StopConfirmationTiming(), settings.timing)
        assertEquals(org.rtkcollector.app.diagnostics.DiagnosticLevel.VERBOSE, logging.level)
    }
    @Test fun `old settings retain normal routing and Bluetooth choice survives recreation`() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("rtkcollector-alarms", 0).edit().clear()
            .putString("snapshot", "{\"delay\":9000}").commit()
        val store = AlarmSettingsStore(context)
        val legacy = store.read()
        assertFalse(legacy.preferBluetoothAudio)
        assertEquals(9_000L, legacy.positionLossDelayMillis)
        store.write(legacy.copy(preferBluetoothAudio = true))
        assertTrue(AlarmSettingsStore(context).read().preferBluetoothAudio)
        assertEquals(legacy.categories, AlarmSettingsStore(context).read().categories)
    }
    @Test fun `settings survive recreation with independent outputs and selected sound`() {
        val context = RuntimeEnvironment.getApplication()
        val store = AlarmSettingsStore(context)
        val defaults = store.read()
        assertTrue(defaults.categories.values.all { it.visual && it.acoustic })
        val position = defaults.categories.getValue(AlarmCategory.POSITION_LOST)
        val changed = defaults.copy(positionLossDelayMillis = 9_000,
            categories = defaults.categories + (AlarmCategory.POSITION_LOST to position.copy(
                visual = false, sound = AlarmSoundChoice.SystemNotification("content://settings/system/notification_sound"))))
        store.write(changed)
        assertEquals(changed, AlarmSettingsStore(context).read())
        var calls = 0
        val subscription = store.observeChanges { calls++ }
        store.write(defaults)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(calls > 0)
        subscription.close()
    }
}
