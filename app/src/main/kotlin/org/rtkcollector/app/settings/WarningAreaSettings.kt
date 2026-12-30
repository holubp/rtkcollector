package org.rtkcollector.app.settings

import android.content.Context

class WarningAreaSettings(context: Context) {
    private val preferences = context.getSharedPreferences("rtkcollector-warning-area", Context.MODE_PRIVATE)

    var heightPercent: Int
        get() = normalize(runCatching { preferences.getInt("heightPercent", 20) }.getOrDefault(20))
        set(value) {
            preferences.edit().putInt("heightPercent", normalize(value)).apply()
        }

    private fun normalize(value: Int): Int = ((value.coerceIn(10, 50) + 2) / 5) * 5
}
