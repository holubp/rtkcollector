package org.rtkcollector.app.recording

import java.util.UUID
import org.json.JSONObject
import org.rtkcollector.app.base.AcceptedBaseCoordinate
import org.rtkcollector.app.base.FixedBaseUploadNomination
import org.rtkcollector.app.profile.ActiveSetupOptionKey
import org.rtkcollector.app.profile.NtripCasterProfile
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.RecordingPolicyProfile
import org.rtkcollector.app.profile.StartSelectionLease
import org.rtkcollector.app.profile.ActiveSetupSelections
import org.rtkcollector.app.profile.CasterDialSnapshot
import org.rtkcollector.app.profile.CorrectionChoice
import org.rtkcollector.app.profile.SelectionChoice
import org.rtkcollector.app.profile.StationKey

/** Secret-free service state suitable for UI reconciliation after broadcasts or resume. */
data class SetupBridgeState(
    val sessionId: String,
    val revision: Long,
    val settingsSetId: String,
    val profileIds: Map<ActiveSetupOptionKey, String?>,
    val recordingOutputProfile: RecordingPolicyProfile? = null,
    val lockedOptions: Set<ActiveSetupOptionKey> = emptySet(),
    val casterRestrictionId: String? = null,
    val mockEnabled: Boolean = false,
    val mockRateHz: Int = RecordingPolicyProfile.DEFAULT_MOCK_LOCATION_RATE_HZ,
    val defersUploadToFixedBase: Boolean = false,
)

/** Acceptance means configuration changed; it does not claim a network connection succeeded. */
data class SetupBridgeReceipt(
    val requestId: String,
    val sessionId: String,
    val accepted: Boolean,
    val revision: Long,
    val selectionRevision: Long,
    val profileIds: Map<ActiveSetupOptionKey, String?>,
    val message: String?,
    val settingsSetId: String? = null,
    val correctionGeneration: Long? = null,
)

internal class PendingSource(
    val request: SetupPatchRequest,
    val candidate: RunningSetupSnapshot,
    val dial: CasterDialSnapshot?,
    val source: NtripMountpointProfile,
    val selection: SelectionChoice,
)

internal sealed interface SourcePreparation {
    class Prepared(val pending: PendingSource) : SourcePreparation
    data class Terminal(val receipt: SetupBridgeReceipt, val newlyRejected: Boolean) : SourcePreparation
    data object InProgress : SourcePreparation
}

/** Adds only identities and selection constraints to already-redacted session metadata. */
internal fun withRecordingSetupProvenance(
    metadataJson: String,
    started: SetupBridgeState,
    latestAccepted: SetupBridgeState,
): String {
    fun projection(state: SetupBridgeState): JSONObject = JSONObject()
        .put("sessionId", state.sessionId)
        .put("revision", state.revision)
        .put("settingsSetId", state.settingsSetId)
        .put("profileIds", JSONObject().apply {
            state.profileIds.entries.sortedBy { it.key.name }.forEach { (key, id) ->
                put(key.name, id ?: JSONObject.NULL)
            }
        })
        .put("lockedOptions", org.json.JSONArray(state.lockedOptions.map { it.name }.sorted()))
        .put("casterRestrictionId", state.casterRestrictionId ?: JSONObject.NULL)
    require(started.sessionId == latestAccepted.sessionId && started.settingsSetId == latestAccepted.settingsSetId) {
        "Session provenance must belong to one recording setup."
    }
    val metadata = JSONObject(metadataJson)
    require(metadata.optString("sessionUuid") == started.sessionId) {
        "Session provenance must match the session metadata."
    }
    return metadata.put("settingsOwnership", JSONObject()
        .put("started", projection(started))
        .put("latestAccepted", projection(latestAccepted))).toString()
}

internal fun shouldApplySetupReceipt(previousRevision: Long?, receipt: SetupBridgeReceipt?): Boolean =
    previousRevision != null && receipt?.accepted == true && receipt.revision > previousRevision

open class RecordingSetupAuthority {
    private sealed interface Pending {
        class Start(val snapshot: RunningSetupSnapshot, val basePosition: AcceptedBaseCoordinate?,
            val selectionLease: StartSelectionLease?, val dial: CasterDialSnapshot?,
            val deferredUpload: FixedBaseUploadNomination?) : Pending
        class Source(val request: SetupPatchRequest, val source: NtripMountpointProfile,
            val caster: NtripCasterProfile, val password: String?, val dial: CasterDialSnapshot?,
            val temporary: Boolean) : Pending
        class Mock(val request: SetupPatchRequest, val output: RecordingPolicyProfile) : Pending
    }

    private val running = RunningSetupConfiguration()
    private val staged = LinkedHashMap<String, Pending>()
    private val receipts = LinkedHashMap<String, SetupBridgeReceipt>()
    private val usedSessionIds = LinkedHashSet<String>()
    private var activeBasePosition: AcceptedBaseCoordinate? = null
    private var activeDeferredUpload: FixedBaseUploadNomination? = null
    private var activeSelectionLease: StartSelectionLease? = null
    private var preparedSource: Pair<Pending.Source, PendingSource>? = null
    private var activeDial: CasterDialSnapshot? = null

    internal fun stageStart(snapshot: RunningSetupSnapshot, basePosition: AcceptedBaseCoordinate? = null,
        selectionLease: StartSelectionLease? = null, dial: CasterDialSnapshot? = null,
        deferredUpload: FixedBaseUploadNomination? = null): String = try {
        synchronized(this) { stageValidatedStart(snapshot, basePosition, selectionLease, dial, deferredUpload) }
    } catch (failure: Throwable) {
        selectionLease?.finish()
        throw failure
    }

    private fun stageValidatedStart(snapshot: RunningSetupSnapshot, basePosition: AcceptedBaseCoordinate?,
        selectionLease: StartSelectionLease?, dial: CasterDialSnapshot?, deferredUpload: FixedBaseUploadNomination?): String {
        require(selectionLease == null || selectionLease.selections.settingsSetId == snapshot.settingsSetId) {
            "Start answers belong to another settings set."
        }
        check(running.snapshot() == null) { "A recording configuration is already active." }
        require(snapshot.revision == 0L && snapshot.sessionId !in usedSessionIds) {
            "A new recording requires a fresh session identity and revision zero."
        }
        if (snapshot.config.workflowId == "fixed-base") {
            require(basePosition != null &&
                basePosition.id == snapshot.profileIds[ActiveSetupOptionKey.BASE_COORDINATE]) {
                "A validated selected base coordinate is required for fixed-base recording."
            }
            basePosition.validate()
        } else {
            require(basePosition == null) { "Only fixed-base recording may stage a base coordinate." }
        }
        snapshot.config.validateForStart()
        require(snapshot.config.defersUploadToFixedBase == (deferredUpload != null) &&
            (deferredUpload == null || snapshot.profileIds[ActiveSetupOptionKey.NTRIP_CASTER_UPLOAD] == null)) {
            "A temporary casting recording requires a nominated upload profile for handoff only."
        }
        require(dial == null || snapshot.config.ntrip.enabled && dial.matches(snapshot.config.ntrip)) {
            "The committed correction caster does not match the selected Start configuration."
        }
        require(!snapshot.config.ntrip.enabled || snapshot.config.ntrip.protocolPolicy != "NTRIP_V2_ONLY") {
            "Strict NTRIP v2 correction download is unavailable until the client can disable v1 fallback."
        }
        val owner = snapshot.recordingOutputProfile
        owner.validate()
        val output = snapshot.config.recording
        require(snapshot.profileIds[ActiveSetupOptionKey.RECEIVER_COMMAND] == snapshot.config.commandProfileId &&
            snapshot.profileIds[ActiveSetupOptionKey.USB_BAUD] == snapshot.config.usbBaudProfileId &&
            snapshot.profileIds[ActiveSetupOptionKey.STORAGE] == snapshot.config.storage.id &&
            snapshot.profileIds[ActiveSetupOptionKey.RTKLIB] == snapshot.config.rtklib.profileId &&
            snapshot.profileIds[ActiveSetupOptionKey.SOLUTION_POLICY] == snapshot.config.solutionPolicy.profileId &&
            (!snapshot.config.ntrip.enabled ||
                snapshot.profileIds[ActiveSetupOptionKey.NTRIP_CASTER] == snapshot.config.ntrip.casterProfileId &&
                snapshot.profileIds[ActiveSetupOptionKey.NTRIP_MOUNTPOINT] == snapshot.config.ntrip.sourceProfileId)) {
            "Selected profile provenance does not match the validated configuration."
        }
        require(snapshot.profileIds[ActiveSetupOptionKey.RECORDING_OUTPUT] == owner.id &&
            output.recordTxToReceiver == owner.recordTxToReceiver &&
            output.recordNtripCorrectionInput == (snapshot.config.ntrip.enabled && owner.recordNtripCorrectionInput) &&
            output.exportNmea == owner.exportNmea && output.pppNmeaGgaQuality == owner.pppNmeaGgaQuality &&
            output.exportJsonSolution == owner.exportJsonSolution && output.exportGpx == owner.exportGpx &&
            output.exportStorage == owner.exportStorage &&
            output.recordRemoteBaseRaw == (snapshot.config.ntrip.enabled && owner.recordRemoteBaseRaw) &&
            output.enableMockLocation == owner.enableMockLocation && output.mockLocationRateHz == owner.mockLocationRateHz) {
            "Recording outputs do not match their selected owner profile."
        }
        return stage(Pending.Start(snapshot.copy(
            config = snapshot.config.copy(
                initCommands = snapshot.config.initCommands.toList(),
                baudSwitchCommands = snapshot.config.baudSwitchCommands.toList(),
                modeCommands = snapshot.config.modeCommands.toList(),
                shutdownCommands = snapshot.config.shutdownCommands.toList(),
                rtklib = snapshot.config.rtklib.copy(validationErrors = snapshot.config.rtklib.validationErrors.toList()),
                recording = snapshot.config.recording.copy(
                    expectedSessionArtifacts = snapshot.config.recording.expectedSessionArtifacts.toSet(),
                ),
            ),
            profileIds = snapshot.profileIds.toMap(),
            lockedOptions = snapshot.lockedOptions.toSet(),
        ), basePosition, selectionLease, dial, deferredUpload))
    }

    @Synchronized
    internal fun stageSourceUpdate(
        request: SetupPatchRequest,
        originSettingsSetId: String,
        source: NtripMountpointProfile,
        caster: NtripCasterProfile,
        boundPassword: String?,
        dial: CasterDialSnapshot? = null,
        temporary: Boolean = false,
    ): String {
        require(running.snapshot()?.settingsSetId == originSettingsSetId) {
            "The update belongs to another settings set or no recording is active."
        }
        require(caster.protocolPolicy != "NTRIP_V2_ONLY") {
            "Strict NTRIP v2 correction download is unavailable until the client can disable v1 fallback."
        }
        return stage(Pending.Source(request, source, caster.copy(
            sourcetableMountpoints = caster.sourcetableMountpoints.toList(),
        ), boundPassword, dial, temporary))
    }

    @Synchronized
    fun stageMockUpdate(
        request: SetupPatchRequest,
        originSettingsSetId: String,
        output: RecordingPolicyProfile,
    ): String {
        require(running.snapshot()?.settingsSetId == originSettingsSetId) {
            "The update belongs to another settings set or no recording is active."
        }
        return stage(Pending.Mock(request, output))
    }

    fun acceptStart(token: String?): RunningSetupSnapshot? {
        var pending: Pending.Start? = null
        return try {
            synchronized(this) {
                val start = staged.remove(token ?: return null) as? Pending.Start ?: return null
                pending = start
                running.begin(start.snapshot)
                activeBasePosition = start.basePosition
                activeDeferredUpload = start.deferredUpload
                activeDial = start.dial
                activeSelectionLease = start.selectionLease ?: StartSelectionLease(
                    ActiveSetupSelections(start.snapshot.settingsSetId), 0L) {}
                usedSessionIds += start.snapshot.sessionId
                if (usedSessionIds.size > MAX_SESSION_IDS) usedSessionIds.remove(usedSessionIds.first())
                receipts.clear()
                running.snapshot()
            }
        } catch (failure: Throwable) {
            pending?.selectionLease?.finish()
            throw failure
        }
    }

    fun dispatchStart(token: String?, dispatch: () -> Unit) {
        try { dispatch() } catch (failure: Throwable) {
            cancelStart(token)
            throw failure
        }
    }

    fun consumePublishedSelections(receipt: SetupBridgeReceipt, consumed: StartSelectionLease) {
        if (!receipt.accepted || receipt.settingsSetId != consumed.selections.settingsSetId) return
        val sessionLease = synchronized(this) {
            activeSelectionLease.takeIf {
                running.snapshot()?.let { it.sessionId == receipt.sessionId && it.settingsSetId == receipt.settingsSetId } == true
            }
        }
        // If Stop raced publication or adoption, finish immediately without taking bridge locks.
        if (sessionLease == null) consumed.finish() else sessionLease.adopt(consumed)
    }

    fun cancelStart(token: String?) {
        val pending = synchronized(this) { staged.remove(token ?: return) as? Pending.Start }
        pending?.selectionLease?.finish()
    }

    @Synchronized
    internal fun prepareSource(
        token: String?,
        validateCandidate: (RunningSetupSnapshot) -> Unit = {},
    ): SourcePreparation? {
        val source = staged.remove(token ?: return null) as? Pending.Source ?: return null
        val request = source.request
        fun reject(result: SetupPatchResult.Rejected) = SourcePreparation.Terminal(
            record(request, result), newlyRejected = true,
        )
        fun reject(reason: String) = reject(SetupPatchResult.Rejected(request.requestId, reason))
        receipts[request.requestId]?.takeIf { it.sessionId == request.sessionId }?.let {
            return SourcePreparation.Terminal(it, newlyRejected = false)
        }
        preparedSource?.let { (_, existing) ->
            return if (existing.request == request) SourcePreparation.InProgress
            else if (existing.request.requestId == request.requestId) null
            else reject("A correction source switch is already in progress.")
        }
        val current = running.snapshot() ?: return reject("No recording configuration is active.")
        val result = RunningSetupConfiguration().apply { begin(current) }.updateSource(
            request, source.source, source.caster, source.temporary,
        ) { secretId -> source.password.takeIf { secretId == source.caster.secretId } }
        if (result is SetupPatchResult.Rejected) return reject(result)
        val snapshot = (result as SetupPatchResult.Accepted).snapshot
        if (source.dial?.matches(snapshot.config.ntrip) == false) {
            return reject("The committed correction caster changed before selection.")
        }
        try {
            validateCandidate(snapshot)
        } catch (_: IllegalArgumentException) {
            return reject("Selected correction endpoint cannot be used.")
        }
        val selected = if (source.temporary) SelectionChoice.temporary(CorrectionChoice(
            StationKey.of(source.source), null, source.source,
        ), source.dial?.key) else SelectionChoice.profile(source.source.id)
        val prepared = PendingSource(request, snapshot, source.dial, source.source, selected)
        preparedSource = source to prepared
        return SourcePreparation.Prepared(prepared)
    }

    @Synchronized
    internal fun commitSource(pending: PendingSource, generation: Long): SetupBridgeReceipt? {
        require(generation > 0) { "A committed correction source requires a physical connection generation." }
        val (staged, reserved) = preparedSource ?: return null
        if (reserved !== pending) return null
        preparedSource = null
        val result = running.updateSource(staged.request, staged.source, staged.caster, staged.temporary) { secretId ->
            staged.password.takeIf { secretId == staged.caster.secretId }
        }
        if (result is SetupPatchResult.Accepted) activeDial = pending.dial
        return record(staged.request, result, correctionGeneration = generation)
    }

    @Synchronized
    internal fun rejectSource(pending: PendingSource, reason: String): SetupBridgeReceipt? {
        if (preparedSource?.second !== pending) return null
        preparedSource = null
        return record(pending.request, SetupPatchResult.Rejected(pending.request.requestId, reason))
    }


    @Synchronized
    fun acceptMock(
        token: String?,
        admit: (RunningSetupSnapshot) -> Boolean = { true },
    ): SetupBridgeReceipt? {
        val pending = staged.remove(token ?: return null) as? Pending.Mock ?: return null
        receipts[pending.request.requestId]?.takeIf { it.sessionId == pending.request.sessionId }?.let { return it }
        if (preparedSource?.second?.request?.let {
                it.sessionId == pending.request.sessionId && it.requestId == pending.request.requestId
            } == true) return null
        if (preparedSource != null) return record(pending.request, SetupPatchResult.Rejected(
            pending.request.requestId, "A correction source switch is already in progress.",
        ))
        return record(pending.request, running.updateMock(pending.request, pending.output, admit))
    }

    @Synchronized
    fun current(): SetupBridgeState? = running.snapshot()?.let {
        SetupBridgeState(it.sessionId, it.revision, it.settingsSetId, it.profileIds.toMap(),
            it.recordingOutputProfile, it.lockedOptions.toSet(), it.casterRestrictionId,
            it.config.recording.enableMockLocation, it.config.recording.mockLocationRateHz,
            it.config.defersUploadToFixedBase)
    }

    @Synchronized
    fun currentOutputProfile(): RecordingPolicyProfile? = running.snapshot()?.recordingOutputProfile

    @Synchronized
    internal fun deferredFixedBaseUpload(sessionId: String): FixedBaseUploadNomination? =
        activeDeferredUpload.takeIf { running.snapshot()?.sessionId == sessionId }

    @Synchronized
    internal fun isCurrentDashboardSetup(sessionId: String?, revision: Long): Boolean {
        val snapshot = running.snapshot()
        return sessionId == snapshot?.sessionId && revision == (snapshot?.revision ?: -1L)
    }

    @Synchronized
    internal fun serviceSnapshot(sessionId: String): RunningSetupSnapshot? =
        running.snapshot()?.takeIf { it.sessionId == sessionId }

    @Synchronized
    internal fun serviceDial(sessionId: String): CasterDialSnapshot? =
        activeDial.takeIf { running.snapshot()?.sessionId == sessionId }

    @Synchronized
    internal fun serviceBasePosition(sessionId: String): AcceptedBaseCoordinate? =
        activeBasePosition?.takeIf { running.snapshot()?.sessionId == sessionId }

    @Synchronized
    fun result(requestId: String): SetupBridgeReceipt? = receipts[requestId]
        ?.takeIf { running.snapshot()?.sessionId == it.sessionId }

    fun stop(sessionId: String) {
        val lease = synchronized(this) {
            if (running.snapshot()?.sessionId != sessionId) return
            running.stop(sessionId)
            preparedSource = null
            activeDial = null
            activeBasePosition = null
            activeDeferredUpload = null
            staged.entries.removeAll { it.value !is Pending.Start }
            receipts.clear()
            activeSelectionLease.also { activeSelectionLease = null }
        }
        lease?.finish()
    }

    fun cancelPending() {
        val leases = synchronized(this) {
            staged.values.filterIsInstance<Pending.Start>().mapNotNull { it.selectionLease }.also { staged.clear() }
        }
        leases.forEach(StartSelectionLease::finish)
    }

    private fun record(request: SetupPatchRequest, result: SetupPatchResult, correctionGeneration: Long? = null): SetupBridgeReceipt {
        val snapshot = running.snapshot()
        val receipt = when (result) {
            is SetupPatchResult.Accepted -> SetupBridgeReceipt(result.requestId, result.snapshot.sessionId,
                true, result.snapshot.revision, result.selectionRevision, result.snapshot.profileIds.toMap(), null,
                result.snapshot.settingsSetId, correctionGeneration)
            is SetupPatchResult.Rejected -> SetupBridgeReceipt(result.requestId, request.sessionId,
                false, snapshot?.revision ?: -1L, request.selectionRevision,
                snapshot?.profileIds?.toMap().orEmpty(), result.reason, snapshot?.settingsSetId)
        }
        if (snapshot?.sessionId == request.sessionId) {
            receipts[request.requestId] = receipt
            if (receipts.size > MAX_RECEIPTS) receipts.remove(receipts.keys.first())
        }
        return receipt
    }

    private fun stage(pending: Pending): String {
        check(staged.size < MAX_STAGED) { "Too many pending configuration requests." }
        val token = UUID.randomUUID().toString()
        staged[token] = pending
        return token
    }

    private companion object {
        const val MAX_STAGED = 16
        const val MAX_RECEIPTS = 32
        const val MAX_SESSION_IDS = 64
    }
}

/** The Activity and non-exported service share the app's default process. */
object RecordingSetupBridge : RecordingSetupAuthority()
