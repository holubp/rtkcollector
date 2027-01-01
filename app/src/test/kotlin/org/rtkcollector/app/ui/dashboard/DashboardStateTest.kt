package org.rtkcollector.app.ui.dashboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.app.profile.StorageProfile
import org.rtkcollector.app.profile.StorageProfileOverride
import org.rtkcollector.app.profile.ActiveSetupOptionKey
import org.rtkcollector.app.profile.RecordingSettingsSet
import org.rtkcollector.app.profile.SettingsSetOptionPolicies
import org.rtkcollector.app.profile.SettingsSetOptionPolicy
import org.rtkcollector.app.profile.RecordingPolicyProfile
import org.rtkcollector.app.recording.SetupBridgeState
import org.rtkcollector.app.recording.SetupBridgeReceipt
import org.rtkcollector.app.recording.SetupPatchRequest
import org.rtkcollector.app.mocklocation.MockGpsPhase
import org.rtkcollector.app.mocklocation.MockGpsIssue
import org.rtkcollector.app.mocklocation.MockGpsRecoveryAction
import org.rtkcollector.app.mocklocation.MockGpsStatus

class DashboardStateTest {
    @Test
    fun `a rendered Stop is never reinterpreted for a later Home state`() {
        val idle = DashboardState.planned(workflow = "Rover", mountpoint = "Off", initProfile = "USB", storage = "Private")
        val start = idle.homeRecordingCommand(false)
        val stopA = idle.copy(receiverBusy = true, stopSessionId = "A").homeRecordingCommand(true)
        val stopB = idle.copy(receiverBusy = true, stopSessionId = "B").homeRecordingCommand(true)
        assertEquals(HomeRecordingCommand.Stop("A"), resolveHomeRecordingClick(stopA, stopA))
        assertEquals(HomeRecordingCommand.Unavailable, resolveHomeRecordingClick(stopA, stopB))
        assertEquals(HomeRecordingCommand.Unavailable, resolveHomeRecordingClick(stopA, start))
        assertEquals(HomeRecordingCommand.Unavailable, resolveHomeRecordingClick(start, stopB))
    }

    @Test
    fun `missing mock receipt reconciles only exact running snapshot`() {
        val request = SetupPatchRequest("request", "session", 4, 8)
        val output = RecordingPolicyProfile(id = "output", name = "Output", enableMockLocation = true, mockLocationRateHz = 5)
        val snapshot = SetupBridgeState("session", 5, "set", mapOf(ActiveSetupOptionKey.RECORDING_OUTPUT to output.id), output)
        assertTrue(matchesPendingMockSnapshot(request, "set", output, snapshot))
        assertFalse(matchesPendingMockSnapshot(request, "set", output, snapshot.copy(sessionId = "other")))
        assertFalse(matchesPendingMockSnapshot(request, "set", output, snapshot.copy(settingsSetId = "other")))
        assertFalse(matchesPendingMockSnapshot(request, "set", output, snapshot.copy(revision = 6)))
        assertFalse(matchesPendingMockSnapshot(request, "set", output, snapshot.copy(recordingOutputProfile = output.copy(mockLocationRateHz = 1))))
        assertFalse(matchesPendingMockSnapshot(request, "set", output, snapshot.copy(profileIds = emptyMap())))
        val receipt = SetupBridgeReceipt("request", "session", true, 5, 8, snapshot.profileIds, null, "set")
        assertTrue(matchesPendingMockReceipt(request, "set", output, snapshot, receipt))
        assertTrue(matchesPendingMockReceipt(request, "set", output, snapshot.copy(revision = 6), receipt))
        assertFalse(matchesPendingMockReceipt(request, "set", output, snapshot.copy(revision = 6,
            recordingOutputProfile = output.copy(mockLocationRateHz = 1)), receipt))
        assertFalse(matchesPendingMockReceipt(request, "set", output, snapshot, receipt.copy(accepted = false)))
        assertFalse(matchesPendingMockReceipt(request, "set", output, snapshot, receipt.copy(requestId = "other")))
        assertFalse(matchesPendingMockReceipt(request, "set", output, snapshot, receipt.copy(selectionRevision = 9)))
    }

    @Test
    fun `idle cleanup remains visible and unrelated error survives recovery`() {
        val initial = DashboardState.planned(workflow = "Rover", mountpoint = "n/a", initProfile = "Receiver",
            storage = "App", lastError = "USB disconnected")
        val pending = initial.withCurrentMockStatus(MockGpsStatus(null, null, MockGpsPhase.CLEANUP_PENDING,
            recoveryAction = MockGpsRecoveryAction.RETRY_CLEANUP, recoveryToken = 7), null)
        assertTrue(pending.mockGps.cleanupPending)
        assertEquals(7L, pending.mockGps.recoveryToken)
        assertEquals("Cleanup pending", pending.fix.mockLocation)
        val after = pending.withCurrentMockStatus(MockGpsStatus(null, null, MockGpsPhase.OFF), null)
        assertEquals("USB disconnected", after.lastError)
        assertNull(after.mockGps.recoveryToken)
        assertFalse(after.mockGps.cleanupPending)
        assertEquals("Off", after.fix.mockLocation)
        assertTrue(initial.withCurrentMockStatus(MockGpsStatus(null, null, MockGpsPhase.CLEANUP_PENDING,
            issue = MockGpsIssue.PERMISSION), null).mockGps.permissionRequired)
    }

    @Test
    fun `reset needs confirmation and stale recovery tokens cannot act`() {
        val reset = MockGpsStatus(null, null, MockGpsPhase.RESET_REQUIRED,
            recoveryAction = MockGpsRecoveryAction.RESET, recoveryToken = 7)
        assertFalse(isCurrentMockRecovery(reset, 7, false))
        assertFalse(isCurrentMockRecovery(reset, 6, true))
        assertTrue(isCurrentMockRecovery(reset, 7, true))
        val cleanup = reset.copy(recoveryAction = MockGpsRecoveryAction.RETRY_CLEANUP)
        assertTrue(isCurrentMockRecovery(cleanup, 7, false))
        assertFalse(isCurrentMockRecovery(cleanup, 7, true))
        assertFalse(isCurrentMockRecovery(cleanup.copy(recoveryToken = null), 7, false))
    }

    @Test
    fun `live bridge retains accepted mock selection and lock before recreated activity receives state`() {
        val planned = DashboardState.planned(workflow = "Rover", mountpoint = "n/a", initProfile = "Receiver", storage = "App")
        val setup = SetupBridgeState("session", 3, "set", emptyMap(),
            lockedOptions = setOf(ActiveSetupOptionKey.RECORDING_OUTPUT), mockEnabled = true, mockRateHz = 5)
        val projected = planned.withCurrentMockStatus(MockGpsStatus("session", 3, MockGpsPhase.WAITING_FOR_FIX), setup)
        assertTrue(projected.mockGps.enabled)
        assertEquals(5, projected.mockGps.rateHz)
        assertTrue(projected.status.fixedMockGps)
        val nextStartLocked = planned.copy(status = planned.status.copy(fixedMockGps = true))
        assertFalse(nextStartLocked.withCurrentMockStatus(MockGpsStatus("session", 3, MockGpsPhase.WAITING_FOR_FIX),
            setup.copy(lockedOptions = emptySet())).status.fixedMockGps)
    }

    @Test
    fun `current mock age refreshes and stale session or revision clears metrics`() {
        val initial = DashboardState.planned(workflow = "Rover", mountpoint = "n/a", initProfile = "Receiver", storage = "App")
            .copy(isRecording = true, mockGps = MockGpsDashboardState(enabled = true, rateHz = 5,
                sessionId = "session", revision = 2))
        val setup = SetupBridgeState("session", 3, "set", emptyMap(), mockEnabled = true, mockRateHz = 5)
        val published = MockGpsStatus("session", 2, MockGpsPhase.PUBLISHED, intervalMs = 1000, ageMs = 120)
        assertEquals("Published 1.0 Hz | last 1000 ms | age 120 ms", initial.withCurrentMockStatus(published, setup).fix.mockLocation)
        assertEquals("Waiting for fresh fix", initial.withCurrentMockStatus(published.copy(
            phase = MockGpsPhase.WAITING_FOR_FIX, intervalMs = null, ageMs = null), setup).fix.mockLocation)
        assertEquals("Pending", initial.withCurrentMockStatus(published.copy(revision = 1), setup).fix.mockLocation)
        assertEquals("Pending", initial.withCurrentMockStatus(published, setup.copy(mockRateHz = 1)).fix.mockLocation)
        assertEquals("Off", initial.withCurrentMockStatus(published, setup.copy(mockEnabled = false)).fix.mockLocation)
    }

    @Test
    fun `new service receiver fence wins over held process publication status`() {
        val waiting = DashboardState.planned(workflow = "Rover", mountpoint = "n/a", initProfile = "Receiver", storage = "App")
            .let { it.copy(isRecording = true, fix = it.fix.copy(mockLocation = "Waiting for fresh fix"),
                mockGps = MockGpsDashboardState(enabled = true, rateHz = 5, sessionId = "s", revision = 2,
                    receiverGeneration = 4)) }
        val setup = SetupBridgeState("s", 2, "set", emptyMap(), mockEnabled = true, mockRateHz = 5)
        val held = MockGpsStatus("s", 2, MockGpsPhase.PUBLISHED, intervalMs = 1000, ageMs = 120, receiverGeneration = 3)
        assertEquals("Waiting for fresh fix", waiting.withCurrentMockStatus(held, setup).fix.mockLocation)
        val fresh = held.copy(intervalMs = 200, ageMs = 20, receiverGeneration = 4)
        assertEquals("Published 5.0 Hz | last 200 ms | age 20 ms",
            waiting.withCurrentMockStatus(fresh, setup).fix.mockLocation)
    }

    @Test
    fun `fixed settings disable only affected home controls`() {
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(
            optionPolicies = SettingsSetOptionPolicies.defaults()
                .withPolicy(ActiveSetupOptionKey.WORKFLOW, SettingsSetOptionPolicy.LOCKED)
                .withPolicy(ActiveSetupOptionKey.NTRIP_CASTER, SettingsSetOptionPolicy.LOCKED)
                .withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT, SettingsSetOptionPolicy.LOCKED)
                .withPolicy(ActiveSetupOptionKey.RECEIVER_COMMAND, SettingsSetOptionPolicy.LOCKED)
                .withPolicy(ActiveSetupOptionKey.NTRIP_CASTER_UPLOAD, SettingsSetOptionPolicy.LOCKED)
                .withPolicy(ActiveSetupOptionKey.STORAGE, SettingsSetOptionPolicy.LOCKED),
        )
        val status = validDashboardStatus().copy(fixedSetupItems = set.fixedDashboardSetupItems())

        listOf(
            DashboardSetupItem.WORKFLOW,
            DashboardSetupItem.MOUNTPOINT,
            DashboardSetupItem.INIT_PROFILES,
            DashboardSetupItem.UPLOAD,
            DashboardSetupItem.STORAGE,
        ).forEach { item ->
            assertFalse(status.isSetupItemEnabled(item))
            assertTrue(status.setupItemLabel(item).contains("Fixed"))
        }
        listOf(DashboardSetupItem.DEVICE, DashboardSetupItem.SETTINGS, DashboardSetupItem.SESSIONS)
            .forEach { item -> assertTrue(status.isSetupItemEnabled(item)) }
    }

    @Test
    fun `fixed caster does not lock an editable mountpoint tile`() {
        val casterFixed = RecordingSettingsSet.builtInRoverNtrip().copy(
            optionPolicies = SettingsSetOptionPolicies.defaults()
                .withPolicy(ActiveSetupOptionKey.NTRIP_CASTER, SettingsSetOptionPolicy.LOCKED),
        )
        val mountpointFixed = casterFixed.copy(
            optionPolicies = casterFixed.optionPolicies
                .withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT, SettingsSetOptionPolicy.LOCKED),
        )

        assertFalse(DashboardSetupItem.MOUNTPOINT in casterFixed.fixedDashboardSetupItems())
        assertTrue(validDashboardStatus().copy(fixedSetupItems = casterFixed.fixedDashboardSetupItems())
            .isSetupItemEnabled(DashboardSetupItem.MOUNTPOINT))
        assertTrue(DashboardSetupItem.MOUNTPOINT in mountpointFixed.fixedDashboardSetupItems())
    }

    @Test
    fun `running session retains its fixed controls until recording stops`() {
        val running = DashboardState.planned(
            workflow = "Rover",
            mountpoint = "n/a",
            initProfile = "Receiver",
            storage = "App storage",
            fixedMockGps = true,
            fixedSetupItems = setOf(DashboardSetupItem.MOUNTPOINT),
        ).copy(isRecording = true)
        val planned = DashboardState.planned(
            workflow = "Rover",
            mountpoint = "n/a",
            initProfile = "Receiver",
            storage = "App storage",
        )

        assertTrue(running.withPlannedConfiguration(planned).status.fixedMockGps)
        assertTrue(DashboardSetupItem.MOUNTPOINT in running.withPlannedConfiguration(planned).status.fixedSetupItems)
        val serviceState = running.copy(status = validDashboardStatus())
        val resumed = serviceState.withRecordingLocks(running, planned)
        assertTrue(resumed.status.fixedMockGps)
        assertTrue(DashboardSetupItem.MOUNTPOINT in resumed.status.fixedSetupItems)
        assertTrue(serviceState.withRecordingLocks(planned, running).status.fixedMockGps)
    }
    @Test
    fun `setup selectors default to expanded`() {
        assertTrue(DefaultDashboardSetupExpanded)
    }

    @Test
    fun `setup fold preference persists without changing the default`() {
        val store = FakeDashboardUiPreferenceStore()
        val preferences = DashboardUiPreferences(store)

        assertTrue(preferences.setupExpanded())
        preferences.saveSetupExpanded(false)

        assertFalse(DashboardUiPreferences(store).setupExpanded())
    }

    @Test
    fun `forced expansion does not overwrite a remembered collapsed preference`() {
        val store = FakeDashboardUiPreferenceStore()
        val preferences = DashboardUiPreferences(store)
        preferences.saveSetupExpanded(false)
        val invalidStatus = validDashboardStatus().copy(
            mountpointRequired = true,
            mountpoint = "n/a",
        )

        assertTrue(effectiveDashboardSetupExpanded(preferences.setupExpanded(), invalidStatus))
        assertFalse(DashboardUiPreferences(store).setupExpanded())
        assertFalse(effectiveDashboardSetupExpanded(preferences.setupExpanded(), validDashboardStatus()))
    }

    @Test
    fun `collapsed setup stays collapsed when configuration is valid`() {
        val status = DashboardStatus(
            settingsSet = "UM980 rover",
            workflow = "Plain rover",
            mountpoint = "n/a",
            initProfile = "UM980 rover binary",
            upload = "Off",
            uploadAvailable = false,
            storage = "App-private storage",
        )

        assertFalse(status.requiresSetupAttention())
        assertFalse(effectiveDashboardSetupExpanded(preferredExpanded = false, status = status))
    }

    @Test
    fun `required missing NTRIP mountpoint forces setup expansion`() {
        val status = DashboardStatus(
            settingsSet = "UM980 rover with NTRIP",
            workflow = "Rover with NTRIP",
            mountpoint = "n/a",
            mountpointRequired = true,
            initProfile = "UM980 rover binary",
            upload = "Off",
            uploadAvailable = false,
            storage = "App-private storage",
        )

        assertEquals(
            "Required NTRIP configuration is incomplete",
            status.setupWarningReason(DashboardSetupItem.MOUNTPOINT),
        )
        assertTrue(status.requiresSetupAttention())
        assertTrue(effectiveDashboardSetupExpanded(preferredExpanded = false, status = status))
    }

    @Test
    fun `missing mountpoint is valid when workflow does not use NTRIP`() {
        val status = DashboardStatus(
            settingsSet = "UM980 plain rover",
            workflow = "Plain rover",
            mountpoint = "n/a",
            mountpointRequired = false,
            initProfile = "UM980 rover binary",
            upload = "Off",
            uploadAvailable = false,
            storage = "App-private storage",
        )

        assertNull(status.setupWarningReason(DashboardSetupItem.MOUNTPOINT))
        assertFalse(setupValueNeedsMissingAccent(DashboardSetupItem.MOUNTPOINT.label, "n/a"))
        assertFalse(setupValueNeedsMissingAccent(DashboardSetupItem.UPLOAD.label, "n/a"))
        assertTrue(setupValueNeedsMissingAccent(DashboardSetupItem.STORAGE.label, "n/a"))
        assertFalse(status.requiresSetupAttention())
    }

    @Test
    fun `enabled unresolved base upload forces setup expansion`() {
        val status = DashboardStatus(
            settingsSet = "UM980 fixed base",
            workflow = "Fixed base",
            mountpoint = "n/a",
            initProfile = "UM980 fixed base RTCM",
            upload = "Off",
            uploadAvailable = true,
            uploadEnabled = true,
            uploadConfigurationResolved = false,
            storage = "App-private storage",
        )

        assertEquals(
            "Enabled NTRIP upload configuration is incomplete",
            status.setupWarningReason(DashboardSetupItem.UPLOAD),
        )
        assertTrue(status.requiresSetupAttention())
        assertTrue(effectiveDashboardSetupExpanded(preferredExpanded = false, status = status))
    }

    @Test
    fun `explicit upload off does not force setup expansion`() {
        val status = DashboardStatus(
            settingsSet = "UM980 fixed base",
            workflow = "Fixed base",
            mountpoint = "n/a",
            initProfile = "UM980 fixed base RTCM",
            upload = "Off",
            uploadAvailable = true,
            uploadEnabled = false,
            uploadConfigurationResolved = false,
            storage = "App-private storage",
        )

        assertNull(status.setupWarningReason(DashboardSetupItem.UPLOAD))
        assertFalse(status.requiresSetupAttention())
    }

    @Test
    fun `enabled upload outside a base workflow forces expansion and remains selectable`() {
        val status = validDashboardStatus().copy(
            upload = "Private caster",
            uploadAvailable = false,
            uploadEnabled = true,
        )

        assertEquals(
            "NTRIP upload is enabled outside a base workflow",
            status.setupWarningReason(DashboardSetupItem.UPLOAD),
        )
        assertTrue(status.isSetupItemEnabled(DashboardSetupItem.UPLOAD))
        assertTrue(effectiveDashboardSetupExpanded(preferredExpanded = false, status = status))
    }

    @Test
    fun `storage configuration requires a selected SAF folder`() {
        val appPrivate = StorageProfile(id = "private", name = "Private")
        val selectedSaf = StorageProfile(
            id = "saf",
            name = "Selected folder",
            kind = "SAF_TREE",
            treeUri = "content://tree/selected",
        )
        val pendingSaf = StorageProfile(
            id = "pending",
            name = "Select folder",
            kind = "SAF_TREE",
            requiresTreeReselection = true,
        )

        assertTrue(dashboardStorageConfigurationResolved(appPrivate, override = null))
        assertTrue(dashboardStorageConfigurationResolved(selectedSaf, override = null))
        assertFalse(dashboardStorageConfigurationResolved(pendingSaf, override = null))
        assertFalse(
            dashboardStorageConfigurationResolved(
                appPrivate,
                StorageProfileOverride(kind = "SAF_TREE", requiresTreeReselection = true),
            ),
        )
        assertTrue(
            dashboardStorageConfigurationResolved(
                pendingSaf,
                StorageProfileOverride(kind = "APP_PRIVATE"),
            ),
        )
    }

    @Test
    fun `missing core setup values and device mismatches require attention`() {
        val valid = DashboardStatus(
            settingsSet = "UM980 plain rover",
            workflow = "Plain rover",
            mountpoint = "n/a",
            initProfile = "UM980 rover binary",
            upload = "Off",
            uploadAvailable = false,
            storage = "App-private storage",
        )

        assertEquals(
            "Settings set is missing",
            valid.copy(settingsSet = "n/a").setupWarningReason(DashboardSetupItem.SETTINGS),
        )
        assertEquals(
            "Workflow is missing",
            valid.copy(workflow = "Select workflow").setupWarningReason(DashboardSetupItem.WORKFLOW),
        )
        assertEquals(
            "Init/shutdown profile is missing",
            valid.copy(initProfile = "n/a").setupWarningReason(DashboardSetupItem.INIT_PROFILES),
        )
        assertEquals(
            "Storage profile is missing",
            valid.copy(storage = "n/a").setupWarningReason(DashboardSetupItem.STORAGE),
        )
        assertEquals(
            "Settings set is unavailable",
            valid.copy(settingsSetResolved = false).setupWarningReason(DashboardSetupItem.SETTINGS),
        )
        assertEquals(
            "Workflow is unavailable",
            valid.copy(workflowResolved = false).setupWarningReason(DashboardSetupItem.WORKFLOW),
        )
        assertEquals(
            "Init/shutdown profile is unavailable",
            valid.copy(initProfileResolved = false).setupWarningReason(DashboardSetupItem.INIT_PROFILES),
        )
        assertEquals(
            "Storage profile is unavailable",
            valid.copy(storageProfileResolved = false).setupWarningReason(DashboardSetupItem.STORAGE),
        )
        assertEquals(
            "Storage configuration is incomplete",
            valid.copy(storageConfigurationResolved = false).setupWarningReason(DashboardSetupItem.STORAGE),
        )
        assertTrue(valid.copy(settingsSetOutsideDeviceFilter = true).requiresSetupAttention())
        assertTrue(valid.copy(initProfileOutsideDeviceFilter = true).requiresSetupAttention())
    }

    @Test
    fun `dashboard setup items include explicit mountpoint selector and retain existing items`() {
        assertEquals(
            listOf(
                DashboardSetupItem.DEVICE,
                DashboardSetupItem.SETTINGS,
                DashboardSetupItem.WORKFLOW,
                DashboardSetupItem.MOUNTPOINT,
                DashboardSetupItem.INIT_PROFILES,
                DashboardSetupItem.UPLOAD,
                DashboardSetupItem.STORAGE,
                DashboardSetupItem.SESSIONS,
            ),
            defaultDashboardSetupItems,
        )
        assertEquals(
            listOf(DashboardSetupItem.STORAGE, DashboardSetupItem.SESSIONS),
            defaultDashboardSetupItems.chunked(2).last(),
        )
        assertEquals("Mountpoint", DashboardSetupItem.MOUNTPOINT.label)
        assertEquals("Profiles", DashboardSetupItem.INIT_PROFILES.label)
    }

    @Test
    fun `sessions shortcut stays enabled without setup warning semantics`() {
        val status = validDashboardStatus()

        assertNull(status.setupWarningReason(DashboardSetupItem.SESSIONS))
        assertTrue(status.isSetupItemEnabled(DashboardSetupItem.SESSIONS))
    }

    private fun validDashboardStatus(): DashboardStatus = DashboardStatus(
        settingsSet = "UM980 plain rover",
        workflow = "Plain rover",
        mountpoint = "n/a",
        initProfile = "UM980 rover binary",
        upload = "Off",
        uploadAvailable = false,
        storage = "App-private storage",
    )

    @Test
    fun `planned session shows start as primary action`() {
        val state = DashboardState.planned(
            workflow = "Rover + NTRIP",
            device = "UM980",
            mountpoint = "TUBO00CZE0",
            initProfile = "UM980",
            upload = "Off",
            storage = "SAF folder",
        )

        assertFalse(state.isRecording)
        assertEquals("Start", state.primaryAction.label)
        assertEquals(DashboardActionKind.START, state.primaryAction.kind)
        assertEquals(listOf(DashboardAction("USB access", DashboardActionKind.USB_PERMISSION)), state.secondaryActions)
        assertEquals("Rover + NTRIP", state.status.workflow)
        assertEquals("UM980", state.status.device)
        assertEquals("TUBO00CZE0", state.status.mountpoint)
        assertEquals("Off", state.status.upload)
        assertFalse(state.status.settingsSetOutsideDeviceFilter)
        assertFalse(state.status.initProfileOutsideDeviceFilter)
    }

    @Test
    fun `planned session can preserve last known files after stop`() {
        val state = DashboardState.planned(
            workflow = "Rover + NTRIP",
            mountpoint = "TUBO00CZE0",
            initProfile = "UM980",
            upload = "Off",
            storage = "SAF folder",
            files = FilesCardState(
                sessionLocation = "content://session/current",
                receiverRxBytes = "123 B",
                zipShareEnabled = true,
            ),
        )

        assertFalse(state.isRecording)
        assertEquals(DashboardActionKind.START, state.primaryAction.kind)
        assertEquals("content://session/current", state.files.sessionLocation)
        assertEquals("123 B", state.files.receiverRxBytes)
        assertTrue(state.files.zipShareEnabled)
        assertEquals("Available", state.files.zipShareLabel)
    }

    @Test
    fun `running session keeps stop visible`() {
        val state = DashboardState.running(
            status = DashboardStatus(
                workflow = "Rover + NTRIP",
                mountpoint = "TUBO00CZE0",
                initProfile = "UM980",
                storage = "SAF folder",
            ),
            position = PositionCardState(latLon = "50.087451234, 14.421253456"),
            fix = FixCardState(fixType = "RTK float"),
            ntrip = NtripCardState(status = "Streaming"),
            files = FilesCardState(sessionLocation = ".../session"),
        )

        assertTrue(state.isRecording)
        assertEquals("Stop", state.primaryAction.label)
        assertEquals(DashboardActionKind.STOP, state.primaryAction.kind)
        assertEquals(
            listOf(
                DashboardAction("NTRIP", DashboardActionKind.NTRIP),
            ),
            state.secondaryActions,
        )
    }

    @Test
    fun `mock gps dashboard label shows off and fixed rate states`() {
        assertEquals("Mock GPS off", MockGpsDashboardState().label)
        assertEquals("Mock GPS 5 Hz", MockGpsDashboardState(enabled = true, rateHz = 5).label)
    }

    @Test
    fun `factory tiles follow displayed profile ids and do not badge an off upload`() {
        val factory = org.rtkcollector.app.profile.NtripMountpointProfile("factory-base", "Factory", "caster", "BASE",
            isProtected = true)
        val custom = factory.copy(id = "foreign-protected")
        val upload = org.rtkcollector.app.profile.NtripCasterUploadProfile("factory-upload", "Built-in upload",
            isProtected = true)
        val graph = org.rtkcollector.app.profile.ActiveSetupProfileGraph(
            ntripMountpointProfiles = listOf(factory, custom), ntripCasterUploadProfiles = listOf(upload),
            factoryIds = mapOf(
                org.rtkcollector.app.profile.DisplayFamily.NTRIP_MOUNTPOINT to setOf(factory.id),
                org.rtkcollector.app.profile.DisplayFamily.NTRIP_CASTER_UPLOAD to setOf(upload.id),
            ))
        val live = mapOf(ActiveSetupOptionKey.NTRIP_MOUNTPOINT to factory.id,
            ActiveSetupOptionKey.NTRIP_CASTER_UPLOAD to upload.id)
        assertEquals(setOf(DashboardSetupItem.MOUNTPOINT), factoryDashboardTiles(graph, live, false, false))
        assertEquals(setOf(DashboardSetupItem.SETTINGS, DashboardSetupItem.UPLOAD),
            factoryDashboardTiles(graph, live + (ActiveSetupOptionKey.NTRIP_MOUNTPOINT to custom.id), true, true))
        assertEquals(emptySet<DashboardSetupItem>(),
            factoryDashboardTiles(graph, mapOf(ActiveSetupOptionKey.NTRIP_MOUNTPOINT to "temporary"), false, false))
    }

    @Test
    fun `stopped service state keeps planned configuration chips`() {
        val serviceState = DashboardState.planned(
            workflow = "n/a",
            mountpoint = "a",
            initProfile = "n/a",
            upload = "Off",
            storage = "n/a",
            files = FilesCardState(sessionLocation = "content://session/current", receiverRxBytes = "123 B"),
        )
        val planned = DashboardState.planned(
            workflow = "Rover + NTRIP",
            mountpoint = "n/a",
            initProfile = "UM980",
            upload = "RTK2go BASE01",
            storage = "App-private external storage",
            profiles = ProfilesCardState(settingsSet = "UM980 rover + NTRIP"),
        )

        val merged = serviceState.withPlannedConfiguration(planned)

        assertEquals("Rover + NTRIP", merged.status.workflow)
        assertEquals("n/a", merged.status.mountpoint)
        assertEquals("UM980", merged.status.initProfile)
        assertEquals("RTK2go BASE01", merged.status.upload)
        assertEquals("App-private external storage", merged.status.storage)
        assertEquals(planned.mockGps, merged.mockGps)
        assertEquals("content://session/current", merged.files.sessionLocation)
        assertEquals("123 B", merged.files.receiverRxBytes)
    }

    @Test
    fun `planned dashboard status carries upload label`() {
        val state = DashboardState.planned(
            workflow = "Fixed base",
            mountpoint = "n/a",
            initProfile = "UM980",
            upload = "Off",
            storage = "App-private external storage",
        )

        assertEquals("Off", state.status.upload)
    }

    @Test
    fun `planned dashboard can mark upload unavailable for rover workflows`() {
        val state = DashboardState.planned(
            workflow = "Plain rover",
            mountpoint = "n/a",
            initProfile = "UM980",
            upload = "Off",
            uploadAvailable = false,
            storage = "App-private external storage",
        )

        assertFalse(state.status.uploadAvailable)
    }

    @Test
    fun `planned dashboard carries device filter incompatibility warnings`() {
        val state = DashboardState.planned(
            workflow = "Plain rover",
            device = "UM980",
            mountpoint = "n/a",
            initProfile = "u-blox M8T",
            upload = "Off",
            settingsSetOutsideDeviceFilter = true,
            initProfileOutsideDeviceFilter = true,
            storage = "App-private external storage",
        )

        assertTrue(state.status.settingsSetOutsideDeviceFilter)
        assertTrue(state.status.initProfileOutsideDeviceFilter)
    }

    @Test
    fun `current position base candidate preserves MSL altitude and geoid separation`() {
        val state = PositionCardState(
            latLon = "49.463759313, 15.451254479",
            ellipsoidalHeight = "752.922 m",
            altitude = "707.800 m",
        )

        val candidate = requireNotNull(state.baseCoordinateCandidateOrNull())

        assertEquals(752.922, candidate.ellipsoidalHeightM, 1e-12)
        assertEquals(707.800, requireNotNull(candidate.mslAltitudeM), 1e-12)
        assertEquals(45.122, requireNotNull(candidate.geoidSeparationM), 1e-12)
    }

    @Test
    fun `numeric base candidate does not reuse stale displayed altitude when MSL is absent`() {
        val state = PositionCardState(
            latLon = "49.000000000, 15.000000000",
            ellipsoidalHeight = "700.000 m",
            altitude = "655.000 m",
            baseCandidateLatDeg = 49.463759313,
            baseCandidateLonDeg = 15.451254479,
            baseCandidateEllipsoidalHeightM = 752.922,
            baseCandidateMslAltitudeM = null,
        )

        val candidate = requireNotNull(state.baseCoordinateCandidateOrNull())

        assertEquals("49.4637593130", candidate.coordinates.lat)
        assertEquals("15.4512544790", candidate.coordinates.lon)
        assertEquals(752.922, candidate.ellipsoidalHeightM, 1e-12)
        assertNull(candidate.mslAltitudeM)
        assertNull(candidate.geoidSeparationM)
    }

    @Test
    fun `incomplete numeric base candidate does not reuse stale displayed height`() {
        val state = PositionCardState(
            latLon = "49.000000000, 15.000000000",
            ellipsoidalHeight = "700.000 m",
            altitude = "655.000 m",
            baseCandidateLatDeg = 49.463759313,
            baseCandidateLonDeg = 15.451254479,
            baseCandidateEllipsoidalHeightM = null,
            baseCandidateMslAltitudeM = null,
        )

        assertNull(state.baseCoordinateCandidateOrNull())
    }

    @Test
    fun `service average base candidate preserves averaged MSL altitude`() {
        val state = PositionCardState(
            baseAverageActive = false,
            baseAverageLatDeg = 49.463759313,
            baseAverageLonDeg = 15.451254479,
            baseAverageHeightM = 752.922,
            baseAverageMslAltitudeM = 707.800,
            baseAverageSampleCount = 12,
        )

        val candidate = requireNotNull(state.serviceCoordinateAveragingState().averageBaseCandidateOrNull())

        assertEquals(752.922, candidate.ellipsoidalHeightM, 1e-12)
        assertEquals(707.800, requireNotNull(candidate.mslAltitudeM), 1e-12)
        assertEquals(45.122, requireNotNull(candidate.geoidSeparationM), 1e-12)
        assertEquals("AVERAGE", candidate.source)
    }

    @Test
    fun `stopped service state does not preserve stale mountpoint when planned mountpoint is missing`() {
        val serviceState = DashboardState.planned(
            workflow = "Rover + NTRIP",
            mountpoint = "TUBO00CZE0",
            initProfile = "UM980",
            storage = "SAF folder",
            files = FilesCardState(sessionLocation = "content://session/current", receiverRxBytes = "123 B"),
        )
        val planned = DashboardState.planned(
            workflow = "Rover + NTRIP",
            mountpoint = "n/a",
            initProfile = "UM980",
            storage = "SAF folder",
        )

        val merged = serviceState.withPlannedConfiguration(planned)

        assertEquals("n/a", merged.status.mountpoint)
    }

    @Test
    fun `stopped service state updates planned receiver frequency without clearing telemetry`() {
        val serviceState = DashboardState.planned(
            workflow = "Rover + NTRIP",
            mountpoint = "TUBO00CZE0",
            initProfile = "UM980",
            storage = "SAF folder",
            position = PositionCardState(latLon = "50.087451234, 14.421253456"),
            fix = FixCardState(
                fixType = "DGPS",
                receiverFrequency = DefaultUm980ReceiverFrequency,
            ),
        )
        val planned = DashboardState.planned(
            workflow = "Rover + NTRIP",
            mountpoint = "TUBO00CZE0",
            initProfile = "u-blox M8T",
            storage = "SAF folder",
            fix = FixCardState(receiverFrequency = DefaultUbloxReceiverFrequency),
        )

        val merged = serviceState.withPlannedConfiguration(planned)

        assertEquals("50.087451234, 14.421253456", merged.position.latLon)
        assertEquals("DGPS", merged.fix.fixType)
        assertEquals(DefaultUbloxReceiverFrequency, merged.fix.receiverFrequency)
    }

    @Test
    fun `running service state ignores planned configuration during live broadcasts`() {
        val serviceState = DashboardState.running(
            status = DashboardStatus(
                workflow = "Recording workflow",
                mountpoint = "TUBO00CZE0",
                initProfile = "UM980 runtime",
                storage = "Session folder",
            ),
            position = PositionCardState(latLon = "50.087451234, 14.421253456"),
            fix = FixCardState(fixType = "RTK fixed", receiverFrequency = "live 20 Hz"),
            ntrip = NtripCardState(status = "STREAMING"),
            files = FilesCardState(receiverRxBytes = "128 KiB"),
        )
        val planned = DashboardState.planned(
            workflow = "Planned workflow",
            mountpoint = "n/a",
            initProfile = "Planned init profile",
            storage = "Planned storage",
            fix = FixCardState(receiverFrequency = DefaultUbloxReceiverFrequency),
        )

        val merged = serviceState.withPlannedConfiguration(planned)

        assertEquals("Recording workflow", merged.status.workflow)
        assertEquals("TUBO00CZE0", merged.status.mountpoint)
        assertEquals("UM980 runtime", merged.status.initProfile)
        assertEquals("50.087451234, 14.421253456", merged.position.latLon)
        assertEquals("RTK fixed", merged.fix.fixType)
        assertEquals("live 20 Hz", merged.fix.receiverFrequency)
        assertEquals("128 KiB", merged.files.receiverRxBytes)
    }

    @Test
    fun `card states have dashboard friendly defaults`() {
        assertEquals("n/a", PositionCardState().latLon)
        assertEquals("Not configured", FixCardState().rtklibStatus)
        assertEquals("n/a", NtripCardState().status)
        assertEquals("0 B", FilesCardState().receiverRxBytes)
        assertFalse(FilesCardState().zipShareEnabled)
        assertEquals("No recording available yet", FilesCardState(zipShareEnabled = true).zipShareLabel)
        assertEquals("After stop", FilesCardState(sessionLocation = ".../session").zipShareLabel)
    }

    @Test
    fun `position display splits lat and lon for narrow layout`() {
        val lines = PositionCardState(latLon = "50.087451234, 14.421253456").latLonLinesForNarrowLayout()

        assertEquals(listOf("Lat 50.087451234", "Lon 14.421253456"), lines)
    }

    @Test
    fun `position display leaves missing value single line`() {
        assertEquals(listOf("n/a"), PositionCardState().latLonLinesForNarrowLayout())
    }

    @Test
    fun `position coordinate pair parses lat lon for actions`() {
        val coordinates = PositionCardState(latLon = "50.087451234, 14.421253456").coordinatePairOrNull()

        assertEquals(CoordinatePair("50.087451234", "14.421253456"), coordinates)
    }

    @Test
    fun `position coordinate pair ignores missing value`() {
        assertEquals(null, PositionCardState().coordinatePairOrNull())
    }

    @Test
    fun `coordinate copy formats are stable`() {
        val coordinates = CoordinatePair("50.087451234", "14.421253456")

        assertEquals("geo:50.087451234,14.421253456", CoordinateCopyFormat.GEO_URI.format(coordinates))
        assertEquals("50.087451234,14.421253456", CoordinateCopyFormat.LAT_LON.format(coordinates))
        assertEquals("50.087451234", CoordinateCopyFormat.LAT.format(coordinates))
        assertEquals("14.421253456", CoordinateCopyFormat.LON.format(coordinates))
    }

    @Test
    fun `base candidate includes dashboard height and source`() {
        val candidate = PositionCardState(
            latLon = "50.087451234, 14.421253456",
            ellipsoidalHeight = "321.456 m",
        ).baseCoordinateCandidateOrNull(source = "AVERAGE", sampleCount = 12)

        assertEquals("50.087451234, 14.421253456, h 321.456 m", candidate?.displayLabel())
        assertEquals(
            "{" +
                "\"latDeg\":50.087451234," +
                "\"lonDeg\":14.421253456," +
                "\"heightM\":321.456," +
                "\"mslAltitudeM\":null," +
                "\"geoidSeparationM\":null," +
                "\"frame\":\"UNKNOWN\"," +
                "\"method\":\"MANUAL_KNOWN_POINT\"," +
                "\"source\":\"AVERAGE\"," +
                "\"sampleCount\":12" +
                "}",
            candidate?.toManualBasePositionJsonOrNull(),
        )
    }

    @Test
    fun `base candidate requires ellipsoidal height and does not fall back to altitude`() {
        val candidate = PositionCardState(
            latLon = "50.087451234, 14.421253456",
            ellipsoidalHeight = "n/a",
            altitude = "287.000 m",
        ).baseCoordinateCandidateOrNull()

        assertEquals(null, candidate)
    }

    @Test
    fun `coordinate averaging starts and accumulates mean`() {
        val started = startCoordinateAveraging(
            sessionLocation = "/sessions/current",
            fixType = "RTK fixed",
            coordinates = CoordinatePair("50.0", "14.0"),
            ellipsoidalHeightM = 300.0,
        )
        val updated = started.addSample(
            sessionLocation = "/sessions/current",
            fixType = "RTK fixed",
            coordinates = CoordinatePair("52.0", "16.0"),
            ellipsoidalHeightM = 304.0,
        )

        assertTrue(updated.active)
        assertEquals(2, updated.sampleCount)
        assertEquals(51.0, updated.meanLat)
        assertEquals(15.0, updated.meanLon)
        assertEquals(302.0, updated.meanEllipsoidalHeightM)
        assertEquals("Avg 2x 51.0000000000, 15.0000000000, h 302.000 m", updated.statusLabel)
    }

    @Test
    fun `coordinate averaging stops when fix type changes`() {
        val started = startCoordinateAveraging(
            sessionLocation = "/sessions/current",
            fixType = "RTK fixed",
            coordinates = CoordinatePair("50.0", "14.0"),
            ellipsoidalHeightM = 300.0,
        )
        val stopped = started.addSample(
            sessionLocation = "/sessions/current",
            fixType = "DGPS",
            coordinates = CoordinatePair("50.1", "14.1"),
            ellipsoidalHeightM = 301.0,
        )

        assertFalse(stopped.active)
        assertEquals("Fix changed", stopped.stoppedReason)
        assertEquals("Fix changed · Avg 1x 50.0000000000, 14.0000000000, h 300.000 m", stopped.statusLabel)
    }

    @Test
    fun `coordinate averaging does not start without known fix`() {
        val started = startCoordinateAveraging(
            sessionLocation = "/sessions/current",
            fixType = "n/a",
            coordinates = CoordinatePair("50.0", "14.0"),
            ellipsoidalHeightM = 300.0,
        )

        assertFalse(started.active)
        assertEquals("No fix", started.stoppedReason)
    }

    @Test
    fun `coordinate averaging does not start without ellipsoidal height`() {
        val started = startCoordinateAveraging(
            sessionLocation = "/sessions/current",
            fixType = "RTK fixed",
            coordinates = CoordinatePair("50.0", "14.0"),
            ellipsoidalHeightM = null,
        )

        assertFalse(started.active)
        assertEquals("No ellipsoidal height", started.stoppedReason)
    }

    @Test
    fun `coordinate averaging does not start without active session`() {
        val started = startCoordinateAveraging(
            sessionLocation = "n/a",
            fixType = "RTK fixed",
            coordinates = CoordinatePair("50.0", "14.0"),
            ellipsoidalHeightM = 300.0,
        )

        assertFalse(started.active)
        assertEquals("No active session", started.stoppedReason)
    }

    @Test
    fun `coordinate averaging stops when session changes`() {
        val started = startCoordinateAveraging(
            sessionLocation = "/sessions/old",
            fixType = "RTK fixed",
            coordinates = CoordinatePair("50.0", "14.0"),
            ellipsoidalHeightM = 300.0,
        )
        val stopped = started.addSample(
            sessionLocation = "/sessions/new",
            fixType = "RTK fixed",
            coordinates = CoordinatePair("52.0", "16.0"),
            ellipsoidalHeightM = 304.0,
        )

        assertFalse(stopped.active)
        assertEquals("Session changed", stopped.stoppedReason)
        assertEquals(1, stopped.sampleCount)
    }

    @Test
    fun `error clipboard text includes category and full message`() {
        val state = DashboardState.planned(
            workflow = "Rover + NTRIP",
            mountpoint = "TUBO00CZE0",
            initProfile = "UM980",
            storage = "App-private",
            lastError = "No static method writeString(Ljava/nio/file/Path;Ljava/lang/CharSequence;)",
            errorCategory = "SERVICE_LIFECYCLE",
        )

        assertEquals(
            "SERVICE_LIFECYCLE: No static method writeString(Ljava/nio/file/Path;Ljava/lang/CharSequence;)",
            state.errorClipboardText(),
        )
    }

    @Test
    fun `error clipboard text is null without an error`() {
        val state = DashboardState.planned(
            workflow = "Plain rover",
            mountpoint = "n/a",
            initProfile = "UM980",
            storage = "App-private",
        )

        assertEquals(null, state.errorClipboardText())
    }
}

private class FakeDashboardUiPreferenceStore : DashboardUiPreferenceStore {
    private val values = mutableMapOf<String, Boolean>()

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        values[key] ?: defaultValue

    override fun putBoolean(key: String, value: Boolean) {
        values[key] = value
    }
}
