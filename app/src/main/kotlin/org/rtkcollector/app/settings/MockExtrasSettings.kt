package org.rtkcollector.app.settings

import android.content.Context
import android.os.Build

internal fun omitSatelliteExtras(manufacturer: String, sdk: Int, overrideValue: Boolean?): Boolean =
    overrideValue ?: (sdk == 29 && manufacturer.trim().equals("Huawei", ignoreCase = true))

/** Not a profile or portable backup setting. Read only on mock control paths. */
internal class MockExtrasSettings(context: Context) {
    private val preferences = context.getSharedPreferences("mock-gps-device-settings", Context.MODE_PRIVATE)

    fun shouldOmit(): Boolean = omitSatelliteExtras(Build.MANUFACTURER.orEmpty(), Build.VERSION.SDK_INT,
        if (preferences.contains(KEY)) preferences.getBoolean(KEY, false) else null)

    fun setOmit(value: Boolean) {
        preferences.edit().putBoolean(KEY, value).apply()
    }

    private companion object {
        const val KEY = "omitSatelliteExtras"
    }
}
