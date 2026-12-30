package org.rtkcollector.app.settings

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class WarningAreaSettingsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("rtkcollector-warning-area", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun defaultAndInvalidStoredTypeUseTwentyPercent() {
        assertEquals(20, WarningAreaSettings(context).heightPercent)
        context.getSharedPreferences("rtkcollector-warning-area", Context.MODE_PRIVATE)
            .edit().putString("heightPercent", "invalid").commit()
        assertEquals(20, WarningAreaSettings(context).heightPercent)
    }

    @Test
    fun valuesAreClampedAndRoundedToNearestStep() {
        val settings = WarningAreaSettings(context)
        for ((input, expected) in listOf(-100 to 10, 12 to 10, 13 to 15, 47 to 45, 48 to 50, 100 to 50)) {
            settings.heightPercent = input
            assertEquals(expected, WarningAreaSettings(context).heightPercent)
        }
        context.getSharedPreferences("rtkcollector-warning-area", Context.MODE_PRIVATE)
            .edit().putInt("heightPercent", 23).commit()
        assertEquals(25, settings.heightPercent)
    }

    @Test
    fun selectedValuePersistsAcrossInstances() {
        WarningAreaSettings(context).heightPercent = 35
        assertEquals(35, WarningAreaSettings(context).heightPercent)
        assertEquals(35, context.getSharedPreferences("rtkcollector-warning-area", Context.MODE_PRIVATE)
            .getInt("heightPercent", -1))
    }
}
