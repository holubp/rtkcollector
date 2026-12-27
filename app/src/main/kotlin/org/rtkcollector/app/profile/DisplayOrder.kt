package org.rtkcollector.app.profile

import org.json.JSONArray
import org.json.JSONObject

internal const val RTKLIB_FILE_FORMAT_KEY = "rtklibFileFormat"
internal const val DISPLAY_ORDERS_KEY = "displayOrders"

/** Presentation IDs never determine an active or fallback profile. */
enum class DisplayFamily(internal val profileFamily: SettingsBackupProfileFamily?) {
    SETTINGS_SET(SettingsBackupProfileFamily.SETTINGS_SET),
    COMMANDS(SettingsBackupProfileFamily.COMMAND),
    NTRIP_CASTER(SettingsBackupProfileFamily.NTRIP_CASTER),
    NTRIP_MOUNTPOINT(SettingsBackupProfileFamily.NTRIP_MOUNTPOINT),
    NTRIP_CASTER_UPLOAD(SettingsBackupProfileFamily.NTRIP_CASTER_UPLOAD),
    USB_BAUD(SettingsBackupProfileFamily.USB_BAUD),
    RECORDING_OUTPUTS(SettingsBackupProfileFamily.RECORDING_POLICY),
    RTKLIB(SettingsBackupProfileFamily.RTKLIB),
    SOLUTION_POLICY(SettingsBackupProfileFamily.SOLUTION_POLICY),
    STORAGE(SettingsBackupProfileFamily.STORAGE),
    WORKFLOW(null),
}

internal fun JSONObject.readDisplayOrders(): Map<DisplayFamily, List<String>> =
    keys().asSequence().associate { key ->
        val family = DisplayFamily.valueOf(key)
        val values = getJSONArray(key)
        require(values.length() <= 10_000) { "Too many display-order entries." }
        val ids = (0 until values.length()).map { index ->
            val id = values.get(index)
            require(id is String && id.length in 1..256 && id.none { it.isWhitespace() || it.isISOControl() }) {
                "Invalid display-order ID."
            }
            id
        }
        require(ids.size == ids.toSet().size) { "Duplicate display-order ID." }
        family to ids
    }

internal fun Map<DisplayFamily, List<String>>.displayOrdersJson(): JSONObject = JSONObject().also { json ->
    forEach { (family, ids) -> json.put(family.name, JSONArray(ids)) }
}

internal fun SettingsBackupFile.representedIds(family: DisplayFamily): List<String> = when (family) {
    DisplayFamily.SETTINGS_SET -> settingsSets.map { it.id }
    DisplayFamily.COMMANDS -> commandProfiles.map { it.id }
    DisplayFamily.NTRIP_CASTER -> ntripCasterProfiles.map { it.id }
    DisplayFamily.NTRIP_MOUNTPOINT -> ntripMountpointProfiles.map { it.id }
    DisplayFamily.NTRIP_CASTER_UPLOAD -> ntripCasterUploadProfiles.map { it.id }
    DisplayFamily.USB_BAUD -> usbBaudProfiles.map { it.id }
    DisplayFamily.RECORDING_OUTPUTS -> recordingPolicyProfiles.map { it.id }
    DisplayFamily.RTKLIB -> rtklibProfiles.map { it.id }
    DisplayFamily.SOLUTION_POLICY -> solutionPolicyProfiles.map { it.id }
    DisplayFamily.STORAGE -> storageProfiles.map { it.id }
    DisplayFamily.WORKFLOW -> displayWorkflowIds
}

internal val displayWorkflowIds = listOf(
    "plain-rover", "rover-ntrip", "rover-rtklib", "rover-ntrip-rtklib", "base-calibration", "fixed-base",
)

internal fun reconcileDisplayOrder(preferred: List<String>, canonical: List<String>): List<String> {
    val survivors = canonical.toHashSet()
    return (preferred.filter(survivors::contains) + canonical).distinct()
}

internal fun SettingsBackupFile.representedWorkflowIds(): Set<String> =
    if (includedProfileFamilies.containsAll(SettingsBackupProfileFamily.entries)) displayWorkflowIds.toSet()
    else (settingsSets.map { it.workflowId } + listOfNotNull(selectedWorkflowId)).toSet().intersect(displayWorkflowIds.toSet())

internal fun SettingsBackupFile.ordersAfterRestore(
    local: Map<DisplayFamily, List<String>>,
    publishedSettingsIds: List<String>,
): Map<DisplayFamily, List<String>> = local.toMutableMap().apply {
    for (family in DisplayFamily.entries) {
        if (family.profileFamily?.let { it !in includedProfileFamilies } == true) continue
        val imported = displayOrders?.get(family)
        val old = local[family]
        if (old == null && imported == null) continue
        val canonical = if (family == DisplayFamily.SETTINGS_SET) publishedSettingsIds else representedIds(family)
        if (family == DisplayFamily.WORKFLOW && imported != null) {
            val scoped = representedWorkflowIds()
            val preferred = reconcileDisplayOrder(imported, canonical.filter(scoped::contains)).iterator()
            put(family, reconcileDisplayOrder(old.orEmpty(), canonical).map { id ->
                if (id in scoped) preferred.next() else id
            })
        } else {
            put(family, reconcileDisplayOrder(imported ?: old.orEmpty(), canonical))
        }
    }
}
