package org.rtkcollector.app.ui.ntrip

import org.rtkcollector.app.profile.CachedStations
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.app.profile.CorrectionChoice
import org.rtkcollector.app.profile.MountpointListing
import org.rtkcollector.app.profile.mountpointListing
import org.rtkcollector.app.profile.NtripCasterProfile
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.StationKey
import org.rtkcollector.app.recording.CorrectionHandoverPhase

internal enum class SwitchingScope { CURRENT, ALL }

internal data class DiscoveryCasterOption(
    val id: String,
    val label: String,
    val included: Boolean,
    val current: Boolean,
)

internal fun List<NtripCasterProfile>.forStationDiscovery(
    scope: SwitchingScope,
    currentId: String?,
    restrictedId: String?,
): List<NtripCasterProfile> = when {
    restrictedId != null -> filter { it.id == restrictedId }
    scope == SwitchingScope.CURRENT -> filter { it.id == currentId }
    else -> filter { it.includeInAllCasters || it.id == currentId }
}

internal data class StationView(
    val candidate: StationCandidate,
    val revision: CasterRevision,
    val km: Double?,
    val plaintext: Boolean,
    val bands: StationBandDisplay? = null,
) {
    val key get() = candidate.key
}

internal data class SwitchingState(
    val recording: Boolean,
    val current: StationKey?,
    val connected: Boolean,
    val scope: SwitchingScope = SwitchingScope.CURRENT,
    val scopeLocked: Boolean = false,
    val selectionLocked: Boolean = false,
    val switching: Boolean = false,
    val handoverPhase: CorrectionHandoverPhase? = null,
    val position: PositionSample? = null,
    val fallback: Boolean = false,
    val phoneFallbackBlocked: Boolean = false,
    val cacheLabel: String = "",
    val progress: SwitchingRefresh? = null,
    val problems: List<String> = emptyList(),
    val ranked: List<StationView> = emptyList(),
    val unsupported: List<StationView> = emptyList(),
    val networkExpanded: Boolean = false,
    val details: StationView? = null,
    val detailSavedId: String? = null,
    val message: String? = null,
    val casterOptions: List<DiscoveryCasterOption> = emptyList(),
    val casterOptionsOpen: Boolean = false,
    val casterOptionsSaving: Boolean = false,
    val phoneFallbackNotice: String? = null,
    val offerPrecisePhoneRetry: Boolean = false,
    val loadingSavedCatalog: Boolean = false,
) {
    val currentRow get() = ranked.firstOrNull { it.key == current }

    val sourceHeading get() = when {
        !recording -> "Selected source"
        handoverPhase == CorrectionHandoverPhase.PREVIOUS ||
            handoverPhase == CorrectionHandoverPhase.CHECKING ||
            handoverPhase == CorrectionHandoverPhase.RESTORING -> "Previous source"
        connected && !switching && handoverPhase == null -> "Connected"
        else -> "Current source"
    }
}

internal data class SwitchingRefresh(val caster: String, val ordinal: Int, val total: Int)

internal sealed interface SwitchingAction {
    data object Back : SwitchingAction
    data object OpenSaved : SwitchingAction
    data object Refresh : SwitchingAction
    data object CancelRefresh : SwitchingAction
    data class OpenCasterOptions(val open: Boolean) : SwitchingAction
    data class IncludeCaster(val id: String, val included: Boolean) : SwitchingAction
    data object ToggleNetwork : SwitchingAction
    data object Dismiss : SwitchingAction
    data class Scope(val value: SwitchingScope) : SwitchingAction
    data class Fallback(val enabled: Boolean) : SwitchingAction
    data object RequestPrecisePhonePosition : SwitchingAction
    data class Details(val row: StationView) : SwitchingAction
    data class Save(val row: StationView) : SwitchingAction
    data class SavedIdentity(val id: String) : SwitchingAction
    data class Confirm(val row: StationView, val savedId: String?) : SwitchingAction
}

internal fun stationCandidates(
    casters: List<NtripCasterProfile>,
    tables: List<CachedStations>,
    saved: List<NtripMountpointProfile>,
): List<StationCandidate> {
    val castersById = casters.associateBy(NtripCasterProfile::id)
    val stored = saved.mapNotNull { source ->
        runCatching { StationKey.of(source) }.getOrNull()?.let { it to source }
    }.groupBy({ it.first }, { it.second })
    val advertised = tables.flatMap { table ->
        table.rows.map { StationKey(table.key.casterId, it.mountpoint) to it }
    }.toMap()
    return (advertised.keys + stored.keys).mapNotNull { key ->
        val caster = castersById[key.casterId] ?: return@mapNotNull null
        StationCandidate(key, caster.name, advertised[key], stored[key].orEmpty())
    }
}

internal fun SwitchingState.validateSelection(row: StationView, savedId: String?): Boolean =
    !selectionLocked && !switching && row.key != current && row.candidate.canChoose &&
        (savedId == null && row.candidate.advertised != null && !row.candidate.hasConflictingSavedPolicies ||
            row.candidate.compatibleSaved.any { it.id == savedId })

internal enum class SavedStationDecision { WAIT_FOR_CACHE, CONFIRM_UNLISTED, SELECT }

internal fun savedStationDecision(
    choice: CorrectionChoice,
    revision: CasterRevision,
    cacheLoaded: Boolean,
    table: CachedStations?,
    nowMillis: Long,
): SavedStationDecision = when {
    choice.savedId == null -> SavedStationDecision.SELECT
    !cacheLoaded -> SavedStationDecision.WAIT_FOR_CACHE
    table?.takeIf { it.key == revision }.mountpointListing(choice.key.mountpoint, nowMillis) == MountpointListing.NOT_LISTED ->
        SavedStationDecision.CONFIRM_UNLISTED
    else -> SavedStationDecision.SELECT
}

internal fun stationSystemsLabel(row: StationView): List<String> {
    val standard = listOf("GPS", "GAL", "GLO", "BDS")
    val names = row.candidate.advertised?.systems.orEmpty().map {
        when (it) {
            "GALILEO" -> "GAL"
            "GLONASS" -> "GLO"
            "BEIDOU", "CMP", "BDS2", "BDS3" -> "BDS"
            else -> it
        }
    }.distinct()
    return standard.filter { it in names } + names.filterNot { it in standard }
}
