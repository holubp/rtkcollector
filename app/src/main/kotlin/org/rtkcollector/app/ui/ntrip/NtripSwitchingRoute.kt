package org.rtkcollector.app.ui.ntrip

import android.Manifest
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.operatorFailureCause
import org.rtkcollector.app.diagnostics.reportOperatorDecision
import org.rtkcollector.app.profile.CachedStations
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.app.profile.CorrectionChoice
import org.rtkcollector.app.profile.NtripCasterProfile
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.ProfileStores
import org.rtkcollector.app.profile.StationKey
import org.rtkcollector.app.profile.ObservedStationBands
import org.rtkcollector.app.profile.StationBandOwner
import org.rtkcollector.app.profile.StationBandSnapshot
import org.rtkcollector.app.recording.CorrectionHandoverPhase
import org.rtkcollector.core.correction.NtripTransportMode

internal data class DiscoveryInputs(
    val casters: List<NtripCasterProfile> = emptyList(),
    val revision: Map<String, CasterRevision> = emptyMap(),
    val saved: List<NtripMountpointProfile> = emptyList(),
)

internal fun dispatchSavedStationDecision(
    decision: SavedStationDecision,
    reportDiagnostic: (OperatorDiagnostic) -> Boolean,
    waitForCache: () -> Unit,
    confirmUnlisted: () -> Unit,
    select: () -> Unit,
) {
    when (decision) {
        SavedStationDecision.WAIT_FOR_CACHE -> waitForCache()
        SavedStationDecision.CONFIRM_UNLISTED -> {
            reportOperatorDecision(reportDiagnostic, DiagnosticCode.MOUNTPOINT_SUSPECT_INVALID,
                DiagnosticSeverity.WARNING, DiagnosticCause.UNAVAILABLE)
            confirmUnlisted()
        }
        SavedStationDecision.SELECT -> select()
    }
}

@Composable
internal fun NtripSwitchingRoute(
    store: ProfileStores,
    profileRevision: Int,
    current: StationKey?,
    currentCasterId: String?,
    restrictedCasterId: String?,
    recording: Boolean,
    connected: Boolean,
    selectionLocked: Boolean,
    switching: Boolean,
    handoverPhase: CorrectionHandoverPhase?,
    activeSession: String?,
    rover: RoverDiscoveryPosition?,
    phoneFallbackBlocked: Boolean,
    liveMessage: String?,
    onBack: () -> Unit,
    onOpenSaved: () -> Unit,
    onSelected: (CorrectionChoice, CasterRevision) -> Unit,
    onUnlistedSelection: (NtripMountpointProfile, CasterRevision) -> Unit,
    onSaved: () -> Unit,
    reportDiagnostic: (OperatorDiagnostic) -> Boolean = { false },
) {
    val context = LocalContext.current
    fun reportChoiceFailure(cause: DiagnosticCause) {
        reportOperatorDecision(reportDiagnostic, DiagnosticCode.SWITCH_STATION_CHOICE_INVALID,
            DiagnosticSeverity.WARNING, cause)
    }
    val bandStore = remember(context) { runCatching { ObservedStationBands.get(context) }.getOrNull() }
    val bandSnapshot = bandStore?.snapshot?.collectAsState()?.value ?: StationBandSnapshot()
    val lifecycle = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<LifecycleOwner>().firstOrNull()?.lifecycle
    }
    var preciseRequested by remember { mutableStateOf(false) }
    val phone = remember(context, preciseRequested) {
        DiscoveryPosition(AndroidPhonePositionSource(context.applicationContext, preciseRequested))
    }
    var visible by remember(lifecycle) { mutableStateOf(lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true) }
    var fallback by rememberSaveable { mutableStateOf(false) }
    var scope by rememberSaveable { mutableStateOf(SwitchingScope.CURRENT) }
    var permission by remember { mutableStateOf(canReadCoarsePhonePosition(context)) }
    var finePermission by remember { mutableStateOf(canReadPrecisePhonePosition(context)) }
    var preciseRetryReady by remember { mutableStateOf(false) }
    var phoneLocationOn by remember { mutableStateOf(false) }
    var askedForPermission by remember { mutableStateOf(false) }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission = it
        finePermission = canReadPrecisePhonePosition(context)
        if (!it && fallback && !phoneFallbackBlocked) {
            reportOperatorDecision(reportDiagnostic, DiagnosticCode.SWITCH_POSITION_UNAVAILABLE,
                DiagnosticSeverity.WARNING, DiagnosticCause.PERMISSION)
        }
    }
    val requestPrecisePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        phone.close()
        permission = canReadCoarsePhonePosition(context)
        finePermission = canReadPrecisePhonePosition(context)
        preciseRequested = finePermission
    }
    DisposableEffect(lifecycle, phone) {
        val observer = LifecycleEventObserver { _, _ ->
            visible = lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
            if (!visible) phone.close() else {
                permission = canReadCoarsePhonePosition(context)
                finePermission = canReadPrecisePhonePosition(context)
                if (!finePermission) preciseRequested = false
            }
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            phone.close()
        }
    }
    var input by remember(store) { mutableStateOf(DiscoveryInputs()) }
    var tables by remember(store) { mutableStateOf<Map<CasterRevision, CachedStations>>(emptyMap()) }
    var refresh by remember { mutableStateOf<SwitchingRefresh?>(null) }
    var problems by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var position by remember { mutableStateOf<PositionSample?>(null) }
    var ranked by remember { mutableStateOf<List<RankedStation>>(emptyList()) }
    var trigger by remember { mutableIntStateOf(0) }
    var cancelledRefresh by remember { mutableStateOf(false) }
    var usedRefreshTrigger by remember { mutableIntStateOf(0) }
    var details by remember { mutableStateOf<StationView?>(null) }
    var detailSavedId by remember { mutableStateOf<String?>(null) }
    var networkExpanded by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var casterOptionsOpen by remember { mutableStateOf(false) }
    var casterOptionsSaving by remember { mutableStateOf(false) }
    val work = rememberCoroutineScope()

    LaunchedEffect(store, profileRevision) {
        input = withContext(Dispatchers.IO) {
            runCatching {
                val casters = store.ntripCasterProfiles()
                DiscoveryInputs(casters, casters.mapNotNull { it.id.let(store::casterRevision) }
                    .associateBy(CasterRevision::casterId), store.ntripMountpointProfiles())
            }.getOrDefault(DiscoveryInputs())
        }
    }
    val singleCaster = restrictedCasterId ?: currentCasterId ?: current?.casterId
    val filteredCasters = remember(input, singleCaster, restrictedCasterId, scope) {
        input.casters.forStationDiscovery(scope, singleCaster, restrictedCasterId)
    }
    val keys = filteredCasters.mapNotNull { input.revision[it.id] }
    var checkedCatalogs by remember(store, keys, profileRevision) { mutableStateOf(false) }
    fun publishTables(incoming: List<CachedStations>) {
        tables = tables + incoming.filter { table ->
            table.fetchedAtMillis >= (tables[table.key]?.fetchedAtMillis ?: 0L)
        }.associateBy(CachedStations::key)
    }
    // Load local listing evidence before a saved selection. A dialog refresh
    // updates profileRevision and causes a local reload, not another fetch.
    LaunchedEffect(store, keys, profileRevision) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val cache = store.stationCache()
                keys.mapNotNull { key -> runCatching { cache.read(key) }.getOrNull() }
            }.getOrDefault(emptyList())
        }
        publishTables(loaded)
        checkedCatalogs = true
    }
    val latestRover by rememberUpdatedState(rover)
    val latestSession by rememberUpdatedState(activeSession)
    val roverAvailable = rover.freshFor(activeSession, SystemClock.elapsedRealtime()) != null
    val waitingForCoarse = visible && fallback && permission && !preciseRequested && phoneLocationOn &&
        !phoneFallbackBlocked && !roverAvailable && position == null
    LaunchedEffect(waitingForCoarse) {
        preciseRetryReady = false
        if (waitingForCoarse) {
            delay(12_000)
            preciseRetryReady = true
        }
    }
    // Restart at the availability transition, not on every high-rate publication.
    LaunchedEffect(visible, fallback, permission, finePermission, phone, phoneFallbackBlocked, roverAvailable, activeSession) {
        phone.close()
        do {
            val elapsed = SystemClock.elapsedRealtime()
            val roverNow = latestRover
            val sessionNow = latestSession
            if (visible && fallback && !phoneFallbackBlocked && roverNow.freshFor(sessionNow, elapsed) == null && permission) {
                phoneLocationOn = isPhoneLocationOn(context)
            }
            position = phone.current(roverNow, sessionNow, elapsed,
                visible, fallback, permission && phoneLocationOn, phoneFallbackBlocked)
            if (!visible) break
            if (fallback && !phoneFallbackBlocked && !permission && !askedForPermission &&
                roverNow.freshFor(sessionNow, elapsed) == null) {
                askedForPermission = true
                requestPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            delay(1_000L)
        } while (true)
    }
    var refreshLease by remember { mutableStateOf<AutoCloseable?>(null) }
    DisposableEffect(store, keys, trigger, visible, cancelledRefresh) {
        var alive = true
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val force = trigger != usedRefreshTrigger
        val lease = if (visible && !cancelledRefresh && keys.isNotEmpty()) StationRefresh(store.stationCache(),
            { store.requireCasterDial(it) }, { store.ifCurrentCaster(it) { true } == true },
            report = reportDiagnostic).start(keys, force) { event ->
            handler.post {
                if (!alive) return@post
                when (event) {
                    is RefreshProgress.Cached -> {
                        publishTables(event.tables)
                        refresh = if (event.total > 0) SwitchingRefresh("Reading station lists", 0, event.total) else null
                        problems = emptyMap()
                    }
                    is RefreshProgress.Fetching -> refresh = SwitchingRefresh(event.caster, event.ordinal, event.total)
                    is RefreshProgress.Result -> {
                        event.table?.let { publishTables(listOf(it)) }
                        event.problem?.let {
                            val name = filteredCasters.firstOrNull { caster -> caster.id == event.key.casterId }?.name
                            problems = problems + (event.key.casterId to listOfNotNull(name, it).joinToString(": "))
                        }
                    }
                    RefreshProgress.Finished -> refresh = null
                }
            }
        } else null
        if (lease != null) usedRefreshTrigger = trigger
        refreshLease = lease
        onDispose {
            alive = false
            lease?.close()
            refresh = null
        }
    }
    val visibleTables = keys.mapNotNull { tables[it] }
    val candidates = remember(filteredCasters, visibleTables, input.saved) { stationCandidates(filteredCasters, visibleTables, input.saved) }
    LaunchedEffect(position, candidates) {
        val snapshot = position
        ranked = if (snapshot == null) emptyList() else withContext(Dispatchers.Default) { rankStations(snapshot, candidates) }
    }
    fun view(candidate: StationCandidate, km: Double?): StationView? = input.revision[candidate.key.casterId]?.let { revision ->
        StationView(candidate, revision, km,
            filteredCasters.firstOrNull { it.id == candidate.key.casterId }?.transportMode == NtripTransportMode.PLAINTEXT,
            bands = stationBandDisplay(bandSnapshot, StationBandOwner(revision, candidate.key.mountpoint),
                recording && connected && !switching && handoverPhase == null && current == candidate.key,
                candidate.advertised?.advertisedCarrier, System.currentTimeMillis()))
    }
    val visibleKeys = keys.toSet()
    val latestCandidates = candidates.associateBy(StationCandidate::key)
    val now = System.currentTimeMillis()
    val ageMinutes = visibleTables.minOfOrNull { it.fetchedAtMillis }?.let { (now - it).coerceAtLeast(0L) / 60_000L }
    val ui = SwitchingState(recording, current, connected,
        scope = if (restrictedCasterId != null) SwitchingScope.CURRENT else scope,
        scopeLocked = restrictedCasterId != null, selectionLocked = selectionLocked, switching = switching,
        handoverPhase = handoverPhase,
        position = position, fallback = fallback, phoneFallbackBlocked = phoneFallbackBlocked,
        cacheLabel = when {
            ageMinutes == null -> ""
            ageMinutes == 0L -> "Just updated"
            ageMinutes < 60 -> "Cache · up to ${ageMinutes}m"
            else -> "Cache · up to ${ageMinutes / 60}h"
        },
        progress = refresh, problems = filteredCasters.mapNotNull { problems[it.id] },
        ranked = ranked.mapNotNull { result -> latestCandidates[result.candidate.key]?.let { view(it, result.km) } },
        unsupported = candidates.filterNot(StationCandidate::canChoose).mapNotNull { view(it, null) },
        networkExpanded = networkExpanded,
        details = details?.let { shown ->
            val bands = latestCandidates[shown.key]?.let { view(it, shown.km) }
                ?.takeIf { it.revision == shown.revision }?.bands
            shown.copy(bands = bands)
        },
        detailSavedId = detailSavedId,
        casterOptions = input.casters.map { caster ->
            DiscoveryCasterOption(caster.id, caster.name, caster.includeInAllCasters || caster.id == singleCaster,
                caster.id == singleCaster)
        },
        casterOptionsOpen = casterOptionsOpen && scope == SwitchingScope.ALL && restrictedCasterId == null,
        casterOptionsSaving = casterOptionsSaving,
        phoneFallbackNotice = if (position != null || !fallback || phoneFallbackBlocked) null else when {
            !permission -> "Allow foreground location to use the phone position."
            !phoneLocationOn -> "Turn on Location in Android settings."
            finePermission && !preciseRequested -> "Precise access is available but has not been used on this screen."
            else -> "Waiting for a fresh phone location."
        },
        offerPrecisePhoneRetry = waitingForCoarse && (preciseRetryReady || finePermission),
        loadingSavedCatalog = !checkedCatalogs,
        message = liveMessage ?: notice ?: if (scope == SwitchingScope.CURRENT && singleCaster == null)
            "No current caster. Choose All casters or a saved mountpoint." else null)

    fun resolve(row: StationView, savedId: String? = null): CorrectionChoice {
        require(row.revision in visibleKeys && input.revision[row.key.casterId] == row.revision) {
            "The caster changed. Refresh and select again."
        }
        val candidate = requireNotNull(latestCandidates[row.key]?.takeIf(StationCandidate::canChoose)) {
            "The station is no longer available."
        }
        require(candidate == row.candidate) { "Station details changed. Open them again." }
        val chosen = savedId?.let { id ->
            requireNotNull(candidate.compatibleSaved.singleOrNull { it.id == id }) { "Saved source settings changed." }
        }
        val coordinates = candidate.coordinates
        return chosen?.let(CorrectionChoice::saved) ?:
            CorrectionChoice.temporary(row.key, coordinates?.latDeg, coordinates?.lonDeg)
    }
    NtripSwitchingScreen(ui) { action ->
        when (action) {
            SwitchingAction.Back -> onBack()
            SwitchingAction.OpenSaved -> onOpenSaved()
            SwitchingAction.Refresh -> { cancelledRefresh = false; trigger++ }
            SwitchingAction.CancelRefresh -> { cancelledRefresh = true; refreshLease?.close(); refresh = null }
            is SwitchingAction.OpenCasterOptions -> casterOptionsOpen = action.open && scope == SwitchingScope.ALL && !ui.scopeLocked
            is SwitchingAction.IncludeCaster -> {
                val revision = input.revision[action.id]
                if (ui.casterOptionsOpen && !casterOptionsSaving && action.id != singleCaster && revision != null) {
                    casterOptionsSaving = true
                    work.launch {
                        try {
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching { store.setCasterDiscoveryInclusion(revision, action.included) }
                            }
                            if (outcome.getOrNull() == true) {
                                input = input.copy(casters = input.casters.map {
                                    if (it.id == action.id) it.copy(includeInAllCasters = action.included) else it
                                })
                            } else {
                                notice = "Could not update caster inclusion. Reopen NTRIP switching and try again."
                                reportOperatorDecision(reportDiagnostic, DiagnosticCode.SWITCH_CASTER_INCLUSION_FAILED,
                                    DiagnosticSeverity.ERROR,
                                    outcome.exceptionOrNull()?.let(::operatorFailureCause) ?: DiagnosticCause.STALE)
                            }
                        } finally {
                            casterOptionsSaving = false
                        }
                    }
                }
            }
            SwitchingAction.ToggleNetwork -> networkExpanded = !networkExpanded
            SwitchingAction.Dismiss -> details = null
            is SwitchingAction.Scope -> { if (!ui.scopeLocked) { scope = action.value; details = null; cancelledRefresh = false } }
            is SwitchingAction.Fallback -> {
                fallback = action.enabled
                if (!fallback) { phone.close(); askedForPermission = false; preciseRequested = false }
            }
            SwitchingAction.RequestPrecisePhonePosition -> {
                if (ui.offerPrecisePhoneRetry && latestRover.freshFor(latestSession, SystemClock.elapsedRealtime()) == null) {
                    if (canReadPrecisePhonePosition(context)) preciseRequested = true
                    else requestPrecisePermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            }
            is SwitchingAction.Details -> {
                details = action.row
                detailSavedId = action.row.candidate.compatibleSaved.singleOrNull()?.id
            }
            is SwitchingAction.SavedIdentity -> detailSavedId = action.id
            is SwitchingAction.Save -> {
                runCatching { resolve(action.row) }.onSuccess { choice ->
                    details = null
                    work.launch {
                        val outcome = withContext(Dispatchers.IO) {
                            runCatching { store.ifCurrentCaster(action.row.revision) { store.saveStation(choice) } != null }
                        }
                        val saved = outcome.getOrNull() == true
                        notice = if (saved) "Saved ${choice.key.mountpoint}" else "Station not saved. Check existing profiles."
                        if (saved) onSaved() else {
                            reportOperatorDecision(reportDiagnostic, DiagnosticCode.SWITCH_STATION_SAVE_FAILED,
                                DiagnosticSeverity.ERROR,
                                outcome.exceptionOrNull()?.let(::operatorFailureCause) ?: DiagnosticCause.STALE)
                        }
                    }
                }.onFailure {
                    notice = it.message
                    reportChoiceFailure(DiagnosticCause.STALE)
                }
            }
            is SwitchingAction.Confirm -> {
                if (ui.validateSelection(action.row, action.savedId)) {
                    runCatching { resolve(action.row, action.savedId) }.onSuccess { choice ->
                        val revision = action.row.revision
                        dispatchSavedStationDecision(
                            savedStationDecision(choice, revision, checkedCatalogs, tables[revision], System.currentTimeMillis()),
                            reportDiagnostic,
                            waitForCache = { notice = "Reading the saved sourcetable. Select again in a moment." },
                            confirmUnlisted = {
                                details = null
                                onUnlistedSelection(choice.source, revision)
                            },
                            select = {
                                details = null
                                onSelected(choice, revision)
                            },
                        )
                    }.onFailure {
                        notice = it.message
                        reportChoiceFailure(DiagnosticCause.STALE)
                    }
                } else {
                    reportOperatorDecision(reportDiagnostic, DiagnosticCode.SWITCH_STATION_INCOMPATIBLE,
                        DiagnosticSeverity.WARNING, DiagnosticCause.INCOMPATIBLE)
                }
            }
        }
    }
}
