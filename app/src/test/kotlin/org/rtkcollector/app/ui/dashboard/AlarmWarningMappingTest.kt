package org.rtkcollector.app.ui.dashboard

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.rtkcollector.app.alarms.AlarmCategory
import org.rtkcollector.app.alarms.AlarmRow

class AlarmWarningMappingTest {
    @Test fun acknowledgementDoesNotChangeOccurrenceAndOnlyUnacknowledgedHasAck() {
        val row = AlarmRow("CONNECTION_LOST|4", AlarmCategory.CONNECTION_LOST, "Receiver disconnected", false, false, false)
        val before = alarmWarningRows(12, listOf(row), false).single()
        val after = alarmWarningRows(12, listOf(row.copy(acknowledged = true)), false).single()
        assertEquals(before.key, after.key)
        assertEquals(row.token, before.ackToken)
        assertTrue(WarningAction.Ack in before.actions)
        assertFalse(WarningAction.Ack in after.actions)
        assertTrue(WarningAction.Hide in after.actions)
        assertNotEquals(before.key, alarmWarningRows(12, listOf(row.copy(token = "CONNECTION_LOST|5")), false).single().key)
    }

    @Test fun terminalHasIndependentStopAndPinnedHide() {
        val row = AlarmRow("RECORDING_INTERRUPTED|3", AlarmCategory.RECORDING_INTERRUPTED, "Recording interrupted", false, false, true)
        val warning = alarmWarningRows(7, listOf(row), true).single()
        assertTrue(warning.pinned)
        assertTrue(WarningAction.Stop in warning.actions)
        assertTrue(WarningAction.Hide in warning.actions)
    }
}
