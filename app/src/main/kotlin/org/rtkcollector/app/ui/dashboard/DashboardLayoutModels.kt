package org.rtkcollector.app.ui.dashboard

internal data class HomeHeaderFit(val iconMenu: Boolean, val secondLine: Boolean)

internal fun fitHomeHeader(width: Int, brand: Int, mock: Int, fullMenu: Int, iconMenu: Int, status: Int): HomeHeaderFit =
    when {
        brand + mock + fullMenu + status <= width -> HomeHeaderFit(false, false)
        brand + mock + iconMenu + status <= width -> HomeHeaderFit(true, false)
        else -> HomeHeaderFit(true, true)
    }

enum class DashboardLayoutPreference(
    val storageId: String,
    val displayName: String,
) {
    COMPACT_FIELD("compact_field", "Compact field dashboard"),
    RAIL("rail", "Rail layout");

    companion object {
        val default: DashboardLayoutPreference = COMPACT_FIELD

        fun fromStorageId(value: String?): DashboardLayoutPreference =
            entries.firstOrNull { it.storageId == value } ?: default
    }
}

enum class DashboardDistanceUnitPreference(
    val storageId: String,
    val displayName: String,
) {
    DYNAMIC("dynamic", "Dynamic m/cm/mm"),
    STATIC_METERS("meters", "Static metres"),
    ;

    companion object {
        val default: DashboardDistanceUnitPreference = DYNAMIC

        fun fromStorageId(value: String?): DashboardDistanceUnitPreference =
            entries.firstOrNull { it.storageId == value } ?: default
    }
}

enum class SatelliteMonitorCardThemePreference(
    val storageId: String,
    val displayName: String,
) {
    LIGHT("light", "Light satellite card"),
    DARK("dark", "Dark satellite card"),
    ;

    companion object {
        val default: SatelliteMonitorCardThemePreference = LIGHT

        fun fromStorageId(value: String?): SatelliteMonitorCardThemePreference =
            entries.firstOrNull { it.storageId == value } ?: default
    }
}
