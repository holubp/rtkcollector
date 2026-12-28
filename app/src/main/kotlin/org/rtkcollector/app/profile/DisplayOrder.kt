package org.rtkcollector.app.profile

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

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

internal fun displayOrderRevisionsJson(revisions: Map<DisplayFamily, Long>): String =
    JSONObject(revisions.mapKeys { (family, _) -> family.name }).toString()

internal fun SettingsBackupFile.displayLabels(family: DisplayFamily): Map<String, String> = when (family) {
    DisplayFamily.SETTINGS_SET -> settingsSets.associate { it.id to it.name }
    DisplayFamily.COMMANDS -> commandProfiles.associate { it.id to it.name }
    DisplayFamily.NTRIP_CASTER -> ntripCasterProfiles.associate { it.id to it.name }
    DisplayFamily.NTRIP_MOUNTPOINT -> ntripMountpointProfiles.associate { it.id to it.name }
    DisplayFamily.NTRIP_CASTER_UPLOAD -> ntripCasterUploadProfiles.associate { it.id to it.name }
    DisplayFamily.USB_BAUD -> usbBaudProfiles.associate { it.id to it.name }
    DisplayFamily.RECORDING_OUTPUTS -> recordingPolicyProfiles.associate { it.id to it.name }
    DisplayFamily.RTKLIB -> rtklibProfiles.associate { it.id to it.name }
    DisplayFamily.SOLUTION_POLICY -> solutionPolicyProfiles.associate { it.id to it.name }
    DisplayFamily.STORAGE -> storageProfiles.associate { it.id to it.name }
    DisplayFamily.WORKFLOW -> displayWorkflowIds.associateWith { id ->
        when (id) {
            "base-calibration" -> "Temporary base"
            "fixed-base" -> "Fixed base"
            else -> roverWorkflowLabel(id)
        }
    }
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

/** Snapshot of one visible list; unsupported or pinned rows are outside [movable]. */
internal enum class OrderViewScope { FULL, DEVICE, ACTIVE_MOUNTPOINTS }

internal data class MountpointOrderContext(val sessionId: String, val casterRestrictionId: String?)

internal data class OrderDraft(
    val family: DisplayFamily,
    val full: List<String>,
    val movable: List<String>,
    val labels: Map<String, String>,
    val filterKey: String,
    val revision: Long,
    val scope: OrderViewScope = OrderViewScope.FULL,
) {
    private val movableSet = movable.toSet()

    init {
        require(full.size == full.toSet().size && full.toSet() == labels.keys)
        require(movable == full.filter(movableSet::contains))
        require(revision >= 0)
    }

    fun sortedIds(descending: Boolean, current: List<String> = movable): List<String> {
        require(current.size == movable.size && current.toSet() == movableSet)
        val byName = compareBy<String> { labels.getValue(it).lowercase(Locale.ROOT) }
        return current.sortedWith(if (descending) byName.reversed() else byName)
    }

    fun merge(ids: List<String>): List<String> {
        require(ids.size == movable.size && ids.toSet() == movableSet) { "Order must contain each movable ID once." }
        val order = ids.iterator()
        return full.map { if (it in movableSet) order.next() else it }
    }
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
