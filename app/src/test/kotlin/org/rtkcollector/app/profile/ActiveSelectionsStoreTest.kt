package org.rtkcollector.app.profile

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.assertSafeUiDiagnostic
import org.rtkcollector.core.session.ObservationStorage
import org.rtkcollector.core.solution.SolutionSourcePolicy
import org.rtkcollector.core.workflow.SessionArtifact

@RunWith(RobolectricTestRunner::class)
class ActiveSelectionsStoreTest {
    @Test
    fun sameIdOperatorWorkflowChoiceSurvivesLegacyDecodeAndBackupRoundTrip() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val id = M8tDefaults.RAW_RTKLIB_ID
        val factory = store.settingsSets().single { it.id == id }
        val edited = factory.copy(name = "Operator plain rover", isProtected = false, workflowId = "plain-rover",
            solutionPolicyProfileRef = ProfileReference("solution-device-internal", "Device internal solution only"))
            .withWorkflowActivationMode(WorkflowActivationMode.LET_USER_SELECT_BEFORE_START)
        val legacy = edited.toJson()
        legacy.getJSONObject("optionPolicies").remove("WORKFLOW")
        val selections = ActiveSetupSelections(id).choose(edited, ActiveSetupOptionKey.WORKFLOW,
            SelectionChoice.profile("plain-rover"))
        assertTrue(prefs.edit().putString("settingsSets", org.json.JSONArray().put(legacy).toString())
            .putString("activeSetupSelections", org.json.JSONObject().put(id, selections.toJson()).toString()).commit())

        fun verify(current: ProfileStores) {
            val set = current.settingsSets().single { it.id == id }
            assertEquals(edited, set)
            assertEquals("plain-rover", set.workflowIdAfterSettingsSetActivation(current.activeSelections(set)))
        }
        repeat(2) { verify(ProfileStores(context)) }
        val backup = SettingsBackupFile.fromJson(org.json.JSONObject(store.buildCommittedBackup(SettingsSetExportOptions()).portableJson()))
        // Exercise the decoded graph; private original-input publication is covered separately.
        store.replaceImportedSettings(backup.copy(privateRecoveryInput = null), backup.settingsSets, id, null, null)
        verify(ProfileStores(context))
    }

    @Test
    fun unsupportedImportedM8tWorkflowRequiresAChoiceAfterReopenAndKeepsSource() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val original = store.settingsSets().single { it.id == M8tDefaults.RAW_RTKLIB_ID }
            .copy(workflowId = "old-unsupported-rover")
        val caster = NtripCasterProfile("import-caster", "Caster", host = "example.invalid")
        val source = NtripMountpointProfile("import-base", "Base", caster.id, "BASE")
        val remembered = ActiveSetupSelections(original.id,
            rememberedChoices = mapOf(ActiveSetupOptionKey.WORKFLOW to SelectionChoice.profile("rover-rtklib")),
            activeChoices = mapOf(ActiveSetupOptionKey.NTRIP_MOUNTPOINT to SelectionChoice.profile(source.id)))
        val backup = org.rtkcollector.app.ui.sanitizeImportedWorkflows(store.buildCommittedBackup(SettingsSetExportOptions())
            .copy(settingsSets = listOf(original), selectedSettingsSetId = original.id, selectedWorkflowId = "rover-rtklib",
                ntripCasterProfiles = listOf(caster), ntripMountpointProfiles = listOf(source),
                activeSetupSelections = mapOf(original.id to remembered)))
        store.replaceImportedSettings(backup, backup.settingsSets, original.id, backup.selectedWorkflowId, null)

        val reopened = ProfileStores(context)
        val set = reopened.settingsSets().single { it.id == original.id }
        val selections = reopened.activeSelections(set)
        assertEquals("old-unsupported-rover", set.workflowId)
        assertEquals(WorkflowActivationMode.LET_USER_SELECT_BEFORE_START, set.workflowActivationMode())
        assertEquals(null, reopened.selectedWorkflowId())
        assertFalse(selections.rememberedChoices.containsKey(ActiveSetupOptionKey.WORKFLOW))
        assertEquals(SelectionChoice.profile(source.id), selections.activeChoices[ActiveSetupOptionKey.NTRIP_MOUNTPOINT])
        assertTrue(ActiveSetupResolver.resolve(set, selections, "rover-rtklib")
            .option(ActiveSetupOptionKey.WORKFLOW).requiresUserSelection)
    }

    @Test
    fun revealLooksUpOnlyTheSelectedCommittedCasterBinding() {
        val profiles = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        val secrets = context.getSharedPreferences("ntrip-secrets", Context.MODE_PRIVATE)
        assertTrue(profiles.edit().clear().commit())
        assertTrue(secrets.edit().clear().commit())
        val store = ProfileStores(context)
        val caster = NtripCasterProfile("view-caster", "Caster", host = "example.invalid", secretId = "committed-view")
        val uploader = NtripCasterUploadProfile("view-caster", "Source", host = "example.invalid", mountpoint = "BASE",
            secretId = "upload-view")
        store.saveNtripCasterProfiles(listOf(caster))
        store.saveNtripCasterUploadProfiles(listOf(uploader))
        assertTrue(secrets.edit().putString("committed-view.iv", "test-partial-entry").commit())
        val missing = org.rtkcollector.app.secrets.StoredNtripPassword.Missing
        val unreadable = org.rtkcollector.app.secrets.StoredNtripPassword.Unreadable
        assertEquals(unreadable, store.readSavedCasterPassword(caster.id, upload = false))
        assertEquals(missing, store.readSavedCasterPassword(caster.id, upload = true))
        assertEquals(missing, store.readSavedCasterPassword("committed-view", upload = false))
        assertTrue(secrets.edit().putString("upload-view.iv", "test-partial-entry").commit())
        store.saveNtripCasterProfiles(listOf(caster.copy(secretId = "replacement-view")))
        assertEquals(missing, store.readSavedCasterPassword(caster.id, upload = false))
        assertEquals(unreadable, store.readSavedCasterPassword(caster.id, upload = true))
    }

    @Test
    fun upgradedM8tBackupIncludesMissingFactoryDependenciesWithoutWritingPreferences() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val preferred = M8tDefaults.preferredMockPolicy
        val custom = preferred.copy(id = "operator-mock-policy", name = "Operator mock policy", isProtected = false)
        val savedSolutions = store.solutionPolicyProfiles().filterNot { it.id == preferred.id } + custom
        val savedSolvers = store.rtklibProfiles().filterNot { it.id == ProfileStores.RTKLIB_ROVER_KINEMATIC_PROFILE_ID }
        store.saveSolutionPolicyProfiles(savedSolutions)
        store.saveRtklibProfiles(savedSolvers)
        val sets = RecordingSettingsSet.builtInM8tSets().map { set ->
            if (set.id == M8tDefaults.RAW_RTKLIB_ID) {
                set.copy(workflowId = "plain-rover")
                    .withWorkflowActivationMode(WorkflowActivationMode.LET_USER_SELECT_BEFORE_START)
            } else set
        }
        val staleSettings = org.json.JSONArray().apply { sets.forEach { put(it.toJson()) } }.toString()
        assertTrue(prefs.edit().putString("settingsSets", staleSettings).commit())
        val before = prefs.all.toMap()
        val backup = store.buildCommittedBackup(SettingsSetExportOptions()) {
            error("Default export must not read passwords")
        }
        val restored = SettingsBackupFile.fromJson(org.json.JSONObject(backup.portableJson()))

        assertEquals(savedSolutions + preferred, restored.solutionPolicyProfiles)
        assertEquals(savedSolvers, restored.rtklibProfiles.filterNot {
            it.id == ProfileStores.RTKLIB_ROVER_KINEMATIC_PROFILE_ID
        })
        assertTrue(restored.rtklibProfiles.single { it.id == ProfileStores.RTKLIB_ROVER_KINEMATIC_PROFILE_ID }.enabled)
        assertEquals("rover-rtklib", restored.settingsSets.single { it.id == M8tDefaults.RAW_RTKLIB_ID }.workflowId)
        assertEquals(preferred.id, restored.settingsSets.single { it.id == "ublox-m8t-raw-rtklib-mock" }
            .solutionPolicyProfileRef?.id)
        assertTrue(restored.plaintextPasswordsBySecretId.isEmpty())
        assertEquals(before, prefs.all.toMap())
    }

    @Test
    fun m8tFactoryStartKeepsRawAndCorrectionsWhenUserOutputsOccupyBothIds() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val factory = M8tDefaults.sets().single { it.id == M8tDefaults.RAW_RTKLIB_ID }
        val outputId = factory.recordingOutputProfileRef.id
        val noRaw = M8tDefaults.outputs().single { it.id == M8tDefaults.solutionOnlyOutputId(mock = false) }
        val userOutput = noRaw.copyProfile(outputId, "Operator solution-only")
        val occupiedOutputAlias = noRaw.copyProfile("$outputId-factory", "Another operator output")
        val operator = factory.copy(name = "Operator M8T", isProtected = false,
            recordingOutputProfileRef = ProfileReference(userOutput.id, userOutput.name))
        val occupiedSetAlias = operator.copy(id = "${factory.id}-factory", name = "Another operator set")
        store.saveSettingsSets(listOf(operator, occupiedSetAlias))
        store.saveRecordingPolicyProfiles(listOf(userOutput, occupiedOutputAlias))
        store.saveSelectedSettingsSetId(operator.id)
        val outputKey = ActiveSetupOptionKey.RECORDING_OUTPUT
        val choice = SelectionChoice.profile(userOutput.id)
        store.saveActiveSelections(ActiveSetupSelections(operator.id).choose(operator, outputKey, choice))

        fun verifyStart(sets: List<RecordingSettingsSet>, graph: ActiveSetupProfileGraph) {
            assertEquals(operator, sets.single { it.id == operator.id })
            assertEquals(occupiedSetAlias, sets.single { it.id == occupiedSetAlias.id })
            assertEquals(4, sets.count { it.isProtected && it.receiverProfileId == M8tDefaults.FAMILY })
            assertEquals(userOutput, graph.recordingOutputProfiles.single { it.id == userOutput.id })
            assertEquals(occupiedOutputAlias, graph.recordingOutputProfiles.single { it.id == occupiedOutputAlias.id })
            val restored = sets.single { it.isProtected && it.name == factory.name }
            assertEquals("${factory.id}-factory-2", restored.id)
            val protectedOutput = graph.recordingOutputProfiles.single { it.id == restored.recordingOutputProfileRef.id }
            assertEquals("$outputId-factory-2", protectedOutput.id)
            assertEquals(M8tDefaults.outputs().single { it.id == outputId }, protectedOutput.copy(id = outputId))

            fun start(set: RecordingSettingsSet): ActiveRecordingConfig {
                val selection = ActiveSetupSelections(set.id).choose(set, ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
                    SelectionChoice.profile("source"))
                return ActiveRecordingConfig.resolve(set, selection, graph, "RTKLIB rover", { null })
                    .also(ActiveRecordingConfig::validateForStart)
            }
            val factoryStart = start(restored)
            assertEquals(ObservationStorage.RAW, factoryStart.recording.observationStorage)
            assertTrue(factoryStart.recording.expectedSessionArtifacts.contains(SessionArtifact.RECEIVER_RX_RAW))
            assertTrue(factoryStart.recording.expectedSessionArtifacts.contains(SessionArtifact.CORRECTION_INPUT_RAW))
            val operatorStart = start(operator)
            assertEquals(ObservationStorage.SOLUTION_ONLY, operatorStart.recording.observationStorage)
            assertFalse(operatorStart.recording.expectedSessionArtifacts.contains(SessionArtifact.RECEIVER_RX_RAW))
            assertFalse(operatorStart.recording.expectedSessionArtifacts.contains(SessionArtifact.CORRECTION_INPUT_RAW))
        }

        val caster = NtripCasterProfile("caster", "Test caster", host = "example.invalid")
        val source = NtripMountpointProfile("source", "Test source", caster.id, "BASE")
        fun graph(backup: SettingsBackupFile) = ActiveSetupProfileGraph(
            commandProfiles = backup.commandProfiles, usbBaudProfiles = backup.usbBaudProfiles,
            ntripCasterProfiles = listOf(caster), ntripMountpointProfiles = listOf(source),
            rtklibProfiles = backup.rtklibProfiles, solutionPolicyProfiles = backup.solutionPolicyProfiles,
            recordingOutputProfiles = backup.recordingPolicyProfiles, storageProfiles = backup.storageProfiles,
        )
        val before = prefs.all.toMap()
        val exported = store.buildCommittedBackup(SettingsSetExportOptions())
        val decoded = SettingsBackupFile.fromJson(org.json.JSONObject(exported.portableJson()))
        assertEquals(before, prefs.all.toMap())
        assertEquals(operator.id, decoded.selectedSettingsSetId)
        assertEquals(choice, decoded.activeSetupSelections.getValue(operator.id).activeChoices[outputKey])
        verifyStart(decoded.settingsSets, graph(decoded))

        repeat(2) {
            val reopened = ProfileStores(context)
            val sets = reopened.settingsSets() // Must also work before the caller opens the output list.
            val outputs = reopened.recordingPolicyProfiles()
            assertEquals(decoded.settingsSets, sets)
            assertEquals(decoded.recordingPolicyProfiles, outputs)
            assertEquals(choice, reopened.activeSelections(operator).activeChoices[outputKey])
            verifyStart(sets, graph(decoded).copy(recordingOutputProfiles = outputs))
        }
    }

    @Test
    fun m8tFactoryDependenciesKeepTheirContentAcrossCollisionsReloadAndRestore() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val canonical = M8tDefaults.sets()
        val rover = canonical.single { it.id == M8tDefaults.RAW_RTKLIB_ID }
        val operator = rover.copy(name = "Operator M8T", isProtected = false)
        val operatorPlain = canonical.first().copy(name = "Operator plain rover", isProtected = false)
        val dualEngine = RecordingSettingsSet.builtInDefaults().single { it.id == RecordingSettingsSet.UM980_DUAL_ENGINE_ROVER_ID }
        val operatorDual = dualEngine.copySet("operator-dual-engine", "Operator dual-engine rover")
        val native = M8tDefaults.usbProfile
        val ftdi = UsbBaudProfile(native.id, "Operator FTDI", usbVid = 0x0403, usbPid = 0x6001)
        val occupiedUsbAlias = ftdi.copy(id = "${native.id}-factory")
        val solver = M8tDefaults.roverSolver
        val disabledSolver = solver.copy(name = "Operator solver off", enabled = false, isProtected = false)
        val fallback = M8tDefaults.preferredMockPolicy
        val deviceOnly = fallback.copy(name = "Operator device only", isProtected = false,
            screenPolicy = SolutionSourcePolicy.DEVICE_INTERNAL_ONLY, mockPolicy = SolutionSourcePolicy.DEVICE_INTERNAL_ONLY)
        val rawCommand = M8tDefaults.rawCommand
        val mockCommand = M8tDefaults.mockCommand
        val operatorCommands = listOf(rawCommand, mockCommand).map {
            it.copy(name = "Operator ${it.name}", runtimeScript = "# no receiver commands", isProtected = false)
        }
        store.saveSettingsSets(listOf(operator, operatorPlain, canonical.last(), dualEngine, operatorDual))
        store.saveSelectedSettingsSetId(operator.id)
        store.saveUsbBaudProfiles(listOf(ftdi, occupiedUsbAlias))
        store.saveRtklibProfiles(listOf(disabledSolver))
        store.saveSolutionPolicyProfiles(listOf(deviceOnly))
        store.saveCommandProfiles(operatorCommands)
        val assigned = mapOf(
            ActiveSetupOptionKey.USB_BAUD to SelectionChoice.profile(ftdi.id),
            ActiveSetupOptionKey.RTKLIB to SelectionChoice.profile(disabledSolver.id),
            ActiveSetupOptionKey.SOLUTION_POLICY to SelectionChoice.profile(deviceOnly.id),
            ActiveSetupOptionKey.RECEIVER_COMMAND to SelectionChoice.profile(rawCommand.id),
        )
        store.saveActiveSelections(ActiveSetupSelections(operator.id, activeChoices = assigned))
        val solverKey = ActiveSetupOptionKey.RTKLIB
        val appliedSolver = SelectionChoice.profile(disabledSolver.id)
        store.saveActiveSelections(ActiveSetupSelections(dualEngine.id).choose(dualEngine, solverKey, appliedSolver))

        fun verify(snapshot: SettingsBackupFile) {
            val c = NtripCasterProfile("fake-caster", "Fake caster", host = "example.invalid")
            val s = NtripMountpointProfile("fake-source", "Fake source", c.id, "BASE")
            val graph = ActiveSetupProfileGraph(
                commandProfiles = snapshot.commandProfiles, usbBaudProfiles = snapshot.usbBaudProfiles,
                ntripCasterProfiles = listOf(c), ntripMountpointProfiles = listOf(s),
                rtklibProfiles = snapshot.rtklibProfiles, solutionPolicyProfiles = snapshot.solutionPolicyProfiles,
                recordingOutputProfiles = snapshot.recordingPolicyProfiles, storageProfiles = snapshot.storageProfiles,
            )
            assertEquals(operator, snapshot.settingsSets.single { it.id == operator.id })
            assertEquals(operatorPlain, snapshot.settingsSets.single { it.id == operatorPlain.id })
            assertEquals(assigned, snapshot.activeSetupSelections.getValue(operator.id).activeChoices)
            assertEquals(ftdi, graph.usbBaudProfiles.single { it.id == ftdi.id })
            assertEquals(occupiedUsbAlias, graph.usbBaudProfiles.single { it.id == occupiedUsbAlias.id })
            assertEquals(disabledSolver, graph.rtklibProfiles.single { it.id == solver.id })
            assertEquals(deviceOnly, graph.solutionPolicyProfiles.single { it.id == fallback.id })
            assertEquals(operatorCommands, graph.commandProfiles.filterNot(CommandProfile::isProtected))

            val sharedSolverId = "${solver.id}-factory"
            val restoredDual = snapshot.settingsSets.single { it.id == dualEngine.id }
            assertEquals(dualEngine.copy(rtklibProfileRef = checkNotNull(dualEngine.rtklibProfileRef).copy(id = sharedSolverId)),
                restoredDual)
            assertEquals(operatorDual, snapshot.settingsSets.single { it.id == operatorDual.id })
            val sourceKey = ActiveSetupOptionKey.NTRIP_MOUNTPOINT
            val sourceChoice = SelectionChoice.profile(s.id)
            val cleanDual = ActiveSetupSelections(restoredDual.id).choose(restoredDual, sourceKey, sourceChoice)
            val dualStart = ActiveRecordingConfig.resolve(restoredDual, cleanDual, graph, "Factory UM980", { null })
            dualStart.validateForStart()
            assertTrue(dualStart.ntrip.enabled)
            assertTrue(dualStart.rtklib.enabled)
            assertEquals(sharedSolverId, dualStart.rtklib.profileId)
            assertTrue(dualStart.rtklib.routePlan.orEmpty().contains("input_unicore(UNICORE_OBSVMB)"))
            val savedDual = snapshot.activeSetupSelections.getValue(dualEngine.id)
            assertEquals(appliedSolver, savedDual.activeChoices[solverKey])
            val applied = ActiveSetupResolver.resolve(restoredDual, savedDual.choose(restoredDual, sourceKey, sourceChoice),
                profileGraph = graph)
            assertEquals(disabledSolver.id, applied.option(solverKey).effectiveValueId)
            assertFalse(applied.canStart)

            val factorySets = snapshot.settingsSets.filter { it.isProtected && it.receiverProfileId == M8tDefaults.FAMILY }
            assertEquals(canonical.map { it.name }.toSet(), factorySets.map { it.name }.toSet())
            assertEquals(4, factorySets.size)
            for (set in factorySets) {
                val usesRtklib = set.workflowId == "rover-rtklib"
                val mock = set.name.endsWith("+ Mock GPS")
                val command = if (mock) mockCommand else rawCommand
                assertEquals(native.copy(id = "${native.id}-factory-2"), graph.usbBaudProfiles.single { it.id == set.usbBaudProfileRef.id })
                assertEquals(command.copy(id = "${command.id}-factory"), graph.commandProfiles.single { it.id == set.commandProfileRef.id })
                var selection = ActiveSetupSelections(set.id)
                if (usesRtklib) {
                    selection = selection.choose(set, ActiveSetupOptionKey.NTRIP_MOUNTPOINT, SelectionChoice.profile(s.id))
                    assertEquals(solver.copy(id = "${solver.id}-factory"), graph.rtklibProfiles.single { it.id == set.rtklibProfileRef?.id })
                    assertEquals(fallback.copy(id = "${fallback.id}-factory"), graph.solutionPolicyProfiles.single { it.id == set.solutionPolicyProfileRef?.id })
                }
                val start = ActiveRecordingConfig.resolve(set, selection, graph, "Factory M8T", { null })
                start.validateForStart()
                assertTrue(start.nativeUbloxOnly)
                assertEquals(9_600, start.serialBaud)
                assertEquals(usesRtklib, start.rtklib.enabled)
                assertEquals(mock, start.recording.enableMockLocation)
                assertTrue(SessionArtifact.RECEIVER_RX_RAW in start.recording.expectedSessionArtifacts)
                assertEquals(usesRtklib, SessionArtifact.CORRECTION_INPUT_RAW in start.recording.expectedSessionArtifacts)
                if (usesRtklib) assertEquals(SolutionSourcePolicy.RTKLIB_PREFERRED, start.solutionPolicy.screenPolicy)
            }
        }

        val before = prefs.all.toMap()
        val exported = store.buildCommittedBackup(SettingsSetExportOptions())
        assertEquals(before, prefs.all.toMap())
        fun verifyReload() {
            val reopened = ProfileStores(context)
            val live = exported.copy(
                settingsSets = reopened.settingsSets(), commandProfiles = reopened.commandProfiles(),
                usbBaudProfiles = reopened.usbBaudProfiles(), rtklibProfiles = reopened.rtklibProfiles(),
                solutionPolicyProfiles = reopened.solutionPolicyProfiles(), recordingPolicyProfiles = reopened.recordingPolicyProfiles(),
                activeSetupSelections = mapOf(
                    operator.id to reopened.activeSelections(operator),
                    dualEngine.id to reopened.activeSelections(dualEngine),
                ),
            )
            assertEquals(exported.settingsSets, live.settingsSets)
            verify(live)
        }
        verifyReload()
        verifyReload()
        val decoded = SettingsBackupFile.fromJson(org.json.JSONObject(exported.portableJson()))
        verify(decoded)
        store.replaceImportedSettings(decoded.copy(privateRecoveryInput = null), decoded.settingsSets, operator.id, null, null)
        verifyReload()
    }

    @Test
    fun protectedM8tCommandUpgradesKeepTheirIdsAndExactSettingsReferences() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val current = listOf(M8tDefaults.rawCommand, M8tDefaults.mockCommand)
        val old = current.map { it.copy(runtimeScript = "# Older factory script\n${it.runtimeScript}") }
        val custom = old.first().copyProfile("operator-m8t-script", "Operator M8T script")
        val factorySets = M8tDefaults.sets()
        val operator = factorySets.first().copySet("operator-m8t-set", "Operator M8T set")
            .copy(commandProfileRef = ProfileReference(custom.id, custom.name))
        store.saveCommandProfiles(old + custom)
        store.saveSettingsSets(factorySets + operator)

        fun verify(commands: List<CommandProfile>, sets: List<RecordingSettingsSet>) {
            for (expected in current) {
                assertEquals(expected, commands.single { it.id == expected.id })
                assertFalse(commands.any { it.id.isFactoryAliasOf(expected.id) })
            }
            assertEquals(custom, commands.single { it.id == custom.id })
            assertEquals(factorySets, sets.filter { it.id in factorySets.map(RecordingSettingsSet::id) })
            assertEquals(operator, sets.single { it.id == operator.id })
        }
        val backup = store.buildCommittedBackup(SettingsSetExportOptions())
        verify(backup.commandProfiles, backup.settingsSets)
        repeat(2) {
            val reopened = ProfileStores(context)
            verify(reopened.commandProfiles(), reopened.settingsSets())
        }

        val foreign = old.first().copy(receiverFamily = "um980-n4", runtimeScript = "MODE ROVER")
        val alias = current.first().copy(id = "${foreign.id}-factory")
        store.saveCommandProfiles(listOf(foreign, current.last(), custom,
            old.first().copy(id = alias.id)))
        repeat(2) {
            val reopened = ProfileStores(context)
            val sets = reopened.settingsSets()
            val commands = reopened.commandProfiles()
            assertEquals(foreign, commands.single { it.id == foreign.id })
            assertEquals(alias, commands.single { it.id == alias.id })
            val graph = ActiveSetupProfileGraph(commandProfiles = commands)
            val factoryIds = reopened.factoryBadgeIds(graph, sets)
            val displayGraph = graph.copy(factoryIds = factoryIds)
            assertTrue(displayGraph.isFactoryProfile(ActiveSetupOptionKey.RECEIVER_COMMAND, alias.id))
            assertFalse(displayGraph.isFactoryProfile(ActiveSetupOptionKey.RECEIVER_COMMAND, foreign.id))
            assertEquals(ProfileReference(alias.id, alias.name), sets.single { it.id == factorySets.first().id }.commandProfileRef)
            assertEquals(operator, sets.single { it.id == operator.id })
        }
    }

    @Test
    fun implicitM8tSettingsAlsoResolveToProtectedOutputsAfterAnOutputOnlySave() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val factory = M8tDefaults.sets().single { it.id == M8tDefaults.RAW_RTKLIB_ID }
        val rawId = factory.recordingOutputProfileRef.id
        val noRaw = M8tDefaults.outputs().single { it.id == M8tDefaults.solutionOnlyOutputId(mock = false) }
        store.saveRecordingPolicyProfiles(listOf(noRaw.copyProfile(rawId, "Operator output")))
        repeat(2) {
            val reloaded = ProfileStores(context)
            val set = reloaded.settingsSets().single { it.id == factory.id }
            assertEquals("$rawId-factory", set.recordingOutputProfileRef.id)
            assertEquals(ObservationStorage.RAW,
                reloaded.recordingPolicyProfiles().single { it.id == set.recordingOutputProfileRef.id }.observationStorage)
        }
    }

    @Test
    fun newUm980FactoryNamesDoNotTakeOwnershipOfOperatorCommands() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val presets = store.commandProfiles().filter { it.id.startsWith("um980-binary-reliability-") }
        assertEquals(3, presets.size)
        val users = presets.map { it.copy(id = "operator-${it.id}", runtimeScript = "MODE ROVER", isProtected = false) }
        val max5 = presets.single { it.id == "um980-binary-reliability-max-5" }
        val idCollision = max5.copy(name = "Operator custom Max-5", runtimeScript = "MODE ROVER\nBESTNAVB COM1 0.1",
            isProtected = false)
        val aliasCollision = idCollision.copy(id = "${max5.id}-factory", name = "Another operator profile")
        val operatorCommands = users + listOf(idCollision, aliasCollision)
        val sets = operatorCommands.map { profile ->
            RecordingSettingsSet.builtInRoverNtrip().copy(id = "set-${profile.id}", isProtected = false,
                commandProfileRef = ProfileReference(profile.id, profile.name))
        }
        store.saveCommandProfiles(operatorCommands + presets.first().copy(runtimeScript = "MODE ROVER"))
        store.saveSettingsSets(sets)
        repeat(2) {
            val reloaded = ProfileStores(context)
            val commands = reloaded.commandProfiles().associateBy(CommandProfile::id)
            assertEquals(operatorCommands, operatorCommands.map { commands.getValue(it.id) })
            assertEquals(presets.filterNot { it == max5 }, presets.filterNot { it == max5 }.map { commands.getValue(it.id) })
            assertEquals(max5.copy(id = "${max5.id}-factory-2"), commands.getValue("${max5.id}-factory-2"))
            assertEquals(sets, reloaded.settingsSets().filter { it.id in sets.map(RecordingSettingsSet::id) })
            val backup = reloaded.buildCommittedBackup(SettingsSetExportOptions())
            assertEquals(operatorCommands, backup.commandProfiles.filterNot(CommandProfile::isProtected))
            assertEquals(sets, backup.settingsSets.filter { it.id in sets.map(RecordingSettingsSet::id) })
        }
    }

    @Test
    fun m8tFallbackPolicyDoesNotChangeTheExistingStrictScreenChoice() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        val strict = M8tDefaults.strictScreenPreferredMockPolicy
        val fallback = M8tDefaults.preferredMockPolicy
        val strictRef = ProfileReference(strict.id, strict.name)
        val mockFactory = M8tDefaults.sets().single { it.id == "ublox-m8t-raw-rtklib-mock" }
        val operator = mockFactory.copy(id = "operator-m8t", solutionPolicyProfileRef = strictRef, isProtected = false)
        val nonFactory = M8tDefaults.sets().single { it.id == M8tDefaults.RAW_RTKLIB_ID }.copy(
            name = "Customized protected M8T", solutionPolicyProfileRef = strictRef,
        )
        val policyKey = ActiveSetupOptionKey.SOLUTION_POLICY
        val strictChoice = SelectionChoice.profile(strict.id)
        assertNotEquals(strict.id, fallback.id)
        assertEquals(SolutionSourcePolicy.RTKLIB_ONLY, strict.screenPolicy)
        assertEquals(SolutionSourcePolicy.RTKLIB_PREFERRED, strict.mockPolicy)
        assertEquals(SolutionSourcePolicy.RTKLIB_PREFERRED, fallback.screenPolicy)
        for (previous in listOf(strict, M8tDefaults.rc20ReusedPolicyId)) {
            assertTrue(prefs.edit().clear().commit())
            val store = ProfileStores(context)
            val legacyFactory = mockFactory.copy(solutionPolicyProfileRef = ProfileReference(previous.id, previous.name))
            store.saveSettingsSets(listOf(legacyFactory, operator, nonFactory))
            store.saveSolutionPolicyProfiles(listOf(previous))
            store.saveActiveSelections(ActiveSetupSelections(legacyFactory.id).choose(legacyFactory, policyKey, strictChoice))
            val backup = store.buildCommittedBackup(SettingsSetExportOptions())
            repeat(2) {
                val reloaded = ProfileStores(context)
                val sets = reloaded.settingsSets()
                assertEquals(backup.settingsSets, sets)
                assertEquals(backup.solutionPolicyProfiles, reloaded.solutionPolicyProfiles())
                assertEquals(strict, backup.solutionPolicyProfiles.single { it.id == strict.id })
                assertEquals(fallback, backup.solutionPolicyProfiles.single { it.id == fallback.id })
                assertEquals(operator, sets.single { it.id == operator.id })
                assertEquals(nonFactory, sets.single { it.id == nonFactory.id })
                val restored = sets.single { it.id == legacyFactory.id }
                val selections = reloaded.activeSelections(restored)
                assertEquals(fallback.id, restored.solutionPolicyProfileRef?.id)
                assertEquals(strictChoice, selections.activeChoices[policyKey])
                assertEquals(strict.id, ActiveSetupResolver.resolve(restored, selections).option(policyKey).effectiveValueId)
            }
        }
    }

    @Test
    fun discoveryInclusionRoundTripsWithoutRetiringCasterOrSetupRevision() {
        val store = ProfileStores(context)
        val caster = NtripCasterProfile("mirror", "Mirror", host = "mirror.invalid")
        store.saveNtripCasterProfiles(store.ntripCasterProfiles().filterNot { it.id == caster.id } + caster)
        val revision = checkNotNull(store.casterRevision(caster.id))
        val allSets = store.settingsSets()
        val key = ActiveSetupOptionKey.USB_BAUD
        val set = allSets.first().copySet("mirror-user", "Mirror user").let {
            it.copy(ntripCasterProfileRef = ProfileReference(caster.id, "Older caster label"),
                optionPolicies = it.optionPolicies.withPolicy(key, SettingsSetOptionPolicy.ASK_EVERY_TIME))
        }
        store.saveSettingsSets(allSets + set)
        store.saveActiveSelections(store.activeSelections(set).choose(set, key,
            SelectionChoice.profile(set.usbBaudProfileRef.id)))
        val transient = store.activeSelections(set)
        assertTrue(key in transient.transientChoices)
        val setId = set.id
        val selectionRevision = store.selectionRevision(setId)
        assertTrue(store.setCasterDiscoveryInclusion(revision, false))
        assertEquals(false, store.ntripCasterProfiles().single { it.id == caster.id }.includeInAllCasters)
        assertEquals(revision, store.casterRevision(caster.id))
        assertEquals(selectionRevision, store.selectionRevision(setId))
        assertEquals(transient, store.activeSelections(set))
        assertEquals("Older caster label", store.settingsSets().single { it.id == setId }.ntripCasterProfileRef?.name)
        assertEquals(false, NtripCasterProfile.fromJson(caster.copy(includeInAllCasters = false).toJson()).includeInAllCasters)
        assertTrue(store.setCasterDiscoveryInclusion(revision, true))
        assertEquals(true, store.ntripCasterProfiles().single { it.id == caster.id }.includeInAllCasters)
        store.saveNtripCasterProfiles(store.ntripCasterProfiles().map {
            if (it.id == caster.id) it.copy(includeInAllCasters = false) else it
        })
        assertEquals(revision, store.casterRevision(caster.id))
        assertEquals(selectionRevision, store.selectionRevision(setId))
    }

    @Test
    fun unknownFactoryResetTargetReportsOnceAndLeavesSettingsUnchanged() {
        val store = ProfileStores(context)
        val before = store.settingsSets()
        val events = mutableListOf<OperatorDiagnostic>()
        val missing = "private-reset-target"

        assertThrows(IllegalArgumentException::class.java) {
            store.resetProtectedSettingsSet(missing) { events += it; false }
        }
        assertEquals(before, store.settingsSets())
        assertEquals(1, events.size)
        assertSafeUiDiagnostic(
            events.single(), DiagnosticCode.PROFILE_FACTORY_RESET_FAILED, DiagnosticSeverity.ERROR,
            DiagnosticCause.ABSENT, missing,
        )
    }

    @Test
    fun resetBuiltInClearsLocalAndAppliedChoicesWithoutTouchingOtherSet() {
        val store = ProfileStores(context)
        val sets = store.settingsSets()
        val target = sets.first { it.id == "um980-plain-rover" }
        val other = sets.first { it.id == "um980-rover-ntrip" }
        val key = ActiveSetupOptionKey.USB_BAUD
        val modified = target.copy(overrides = SettingsSetOverrides(
            usbBaudProfileRef = ProfileReference("user-baud", "Test override")))
        store.saveSettingsSets(sets.map { if (it.id == target.id) modified else it })
        val applied = ActiveSetupSelections(target.id).choose(modified, key, SelectionChoice.profile("chosen-usb"))
        val untouched = ActiveSetupSelections(other.id).choose(other, key, SelectionChoice.profile("other-usb"))
        store.saveActiveSelections(applied)
        store.saveActiveSelections(untouched)
        val otherRevision = store.selectionRevision(other.id)
        val targetRevision = store.selectionRevision(target.id)

        val events = mutableListOf<OperatorDiagnostic>()
        assertEquals(target, store.resetProtectedSettingsSet(target.id) { events += it; false })
        assertEquals(target, store.settingsSets().single { it.id == target.id })
        assertEquals(ActiveSetupSelections(target.id), store.activeSelections(target))
        assertEquals(targetRevision + 1, store.selectionRevision(target.id))
        assertEquals(untouched, store.activeSelections(other))
        assertEquals(otherRevision, store.selectionRevision(other.id))
        assertTrue(events.isEmpty())
    }

    @Test
    fun legacyPlaintextRequiresExplicitConfirmationAndThenAcceptsUsernameOnly() {
        val store = ProfileStores(context)
        val caster = NtripCasterProfile("legacy-plain", "Legacy", host = "caster.invalid",
            username = "rover", transportMode = org.rtkcollector.core.correction.NtripTransportMode.PLAINTEXT,
            requiresTlsVerificationChoice = true)
        store.saveNtripCasterProfiles(listOf(caster))
        val blocked = checkNotNull(store.casterRevision(caster.id))
        val failure = kotlin.test.assertFailsWith<CasterDialUnavailable> { store.requireCasterDial(blocked) }
        assertTrue(failure.userMessage.contains("choose TLS or Plaintext"))
        store.saveNtripCasterProfiles(listOf(caster.copy(requiresTlsVerificationChoice = false)))
        assertEquals(null, store.resolveForDial(blocked))
        val dial = store.requireCasterDial(checkNotNull(store.casterRevision(caster.id)))
        assertEquals(caster.transportMode, dial.endpoint.transport)
        assertEquals("rover", dial.request().credentials?.username)
        assertEquals("", dial.request().credentials?.password)
        assertEquals("", dial.correctionRequest("BASE", "NTRIP Test").credentials?.password)
    }

    @Test
    fun explicitUsernameOnlyDoesNotReadOrDeleteStoredCredential() {
        val store = ProfileStores(context)
        val secrets = context.getSharedPreferences("ntrip-secrets", Context.MODE_PRIVATE)
        val caster = NtripCasterProfile("username-only", "Username-only", host = "caster.invalid",
            username = "rover", secretId = "test-dormant-password", usernameOnly = true)
        assertTrue(secrets.edit().putString("${caster.secretId}.iv", "intentional partial entry").commit())
        store.saveNtripCasterProfiles(store.ntripCasterProfiles().filterNot { it.id == caster.id } + caster)
        val revision = checkNotNull(store.casterRevision(caster.id))
        val dial = store.requireCasterDial(revision)
        assertEquals("", dial.request().credentials?.password)
        val active = ActiveNtripConfig.fromProfiles(caster, NtripMountpointProfile("base", "Base", caster.id, "BASE")) {
            error("Username-only connection must not read the dormant password")
        }
        assertEquals("", active.password)
        assertEquals(null, active.secretRef)
        assertTrue(dial.matches(active))
        assertTrue(secrets.contains("${caster.secretId}.iv"))

        store.saveNtripCasterProfiles(store.ntripCasterProfiles().map {
            if (it.id == caster.id) it.copy(usernameOnly = false) else it
        })
        assertEquals(null, store.resolveForDial(revision))
        assertEquals(null, store.resolveForDial(checkNotNull(store.casterRevision(caster.id))))
    }

    @Test
    fun correctionCasterEditorRejectsStaleConsentAndNeverCopiesAnUnreadablePassword() {
        val store = ProfileStores(context)
        val secrets = context.getSharedPreferences("ntrip-secrets", Context.MODE_PRIVATE)
        val original = NtripCasterProfile("consent-caster", "Consent", host = "old.invalid", username = "alice",
            secretId = "consent-unreadable")
        val changed = original.copy(host = "new.invalid")
        store.saveNtripCasterProfiles(listOf(original))
        assertTrue(secrets.edit().putString("consent-unreadable.iv", "partial")
            .putString("consent-unreadable.revision", "initial").commit())
        val (revision, baseline) = requireNotNull(store.casterEditorBaseline(original.id))
        val consent = requireNotNull(CasterCredentialReuse.propose(revision, baseline, changed))
        val before = secrets.all
        assertThrows(IllegalArgumentException::class.java) {
            store.saveCorrectionCasterEdit(revision, changed, null, null)
        }
        assertThrows(IllegalStateException::class.java) {
            store.saveCorrectionCasterEdit(revision, changed, null, consent)
        }
        assertEquals(before, secrets.all)
        assertEquals(baseline, store.casterEditorBaseline(original.id)?.second)
        assertTrue(secrets.edit().putString("consent-unreadable.revision", "rotated").commit())
        val rotated = secrets.all
        assertEquals(org.rtkcollector.app.secrets.StoredNtripPassword.Unreadable, store.readSavedCorrectionEditorPassword(revision))
        assertEquals(null, store.resolveForDial(revision, editorPassword = "unsaved-preview"))
        assertThrows(IllegalStateException::class.java) {
            store.saveCorrectionCasterEdit(revision, changed, "", null)
        }
        assertEquals(rotated, secrets.all)
        assertEquals(baseline, store.casterEditorBaseline(original.id)?.second)
    }

    @Test
    fun anonymousCasterEditorStillFencesTheSavedPasswordRevision() {
        val store = ProfileStores(context)
        val secrets = context.getSharedPreferences("ntrip-secrets", Context.MODE_PRIVATE)
        val caster = NtripCasterProfile("anonymous-editor", "Anonymous", host = "caster.invalid",
            secretId = "anonymous-binding")
        store.saveNtripCasterProfiles(listOf(caster))
        assertTrue(secrets.edit().putString("anonymous-binding.revision", "initial").commit())
        val (revision, baseline) = requireNotNull(store.casterEditorBaseline(caster.id))
        assertEquals("initial", revision.credentialRevision)
        assertEquals(null, store.requireCasterDial(revision).request().credentials)
        assertTrue(secrets.edit().putString("anonymous-binding.revision", "rotated").commit())
        assertEquals(org.rtkcollector.app.secrets.StoredNtripPassword.Unreadable,
            store.readSavedCorrectionEditorPassword(revision))
        assertThrows(IllegalStateException::class.java) {
            store.saveCorrectionCasterEdit(revision, baseline, "", null)
        }
        assertEquals(baseline, store.casterEditorBaseline(caster.id)?.second)
    }

    @Test
    fun failedReferenceRenameKeepsTheOriginalCasterAndBinding() {
        val backing = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        var failNextSettingsWrite = false
        val wrappedPreferences = object : android.content.SharedPreferences by backing {
            override fun edit(): android.content.SharedPreferences.Editor {
                val delegate = backing.edit()
                var writesSettings = false
                return object : android.content.SharedPreferences.Editor by delegate {
                    override fun putString(key: String, value: String?): android.content.SharedPreferences.Editor {
                        if (key == "settingsSets") writesSettings = true
                        delegate.putString(key, value)
                        return this
                    }

                    override fun commit(): Boolean {
                        if (writesSettings && failNextSettingsWrite) {
                            failNextSettingsWrite = false
                            return false
                        }
                        return delegate.commit()
                    }
                }
            }
        }
        val wrappedContext = object : android.content.ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences =
                if (name == "profile-manager") wrappedPreferences else super.getSharedPreferences(name, mode)
        }
        val store = ProfileStores(wrappedContext)
        val caster = NtripCasterProfile("rename-caster", "Before", host = "old.invalid", username = "alice",
            secretId = "rename-binding", sourcetableMountpoints = listOf("FIRST"))
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(id = "rename-reference", isProtected = false,
            ntripCasterRestrictionRef = ProfileReference(caster.id, caster.name))
        store.saveNtripCasterProfiles(listOf(caster))
        store.saveSettingsSets(listOf(set))
        val (revision, baseline) = requireNotNull(store.casterEditorBaseline(caster.id))
        val newCaster = baseline.copy(name = "After", host = "new.invalid")
        failNextSettingsWrite = true
        assertThrows(GraphPublicationException::class.java) {
            store.saveCorrectionCasterEdit(revision, newCaster, "", null)
        }
        assertEquals(revision to baseline, store.casterEditorBaseline(caster.id))
        assertEquals(caster.name, store.settingsSets().single { it.id == set.id }.ntripCasterRestrictionRef?.name)
        val updatedSets = store.saveCorrectionCasterEdit(revision, newCaster, "", null)
        assertEquals("After", updatedSets.single { it.id == set.id }.ntripCasterRestrictionRef?.name)
        val updated = requireNotNull(store.casterEditorBaseline(caster.id)).second
        assertEquals(emptyList<String>(), updated.sourcetableMountpoints)
        assertTrue(updated.secretId != baseline.secretId)
    }

    @Test
    fun committedCasterRevisionRetiresQueuedDiscoveryAcrossOwnerChanges() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        val secretPrefs = context.getSharedPreferences("ntrip-secrets", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val owner = NtripCasterProfile("revision-a", "Test A", host = "a.invalid", port = 443,
            username = "test-a", secretId = "revision-secret-a")
        val distinct = NtripCasterProfile("revision-b", "Test B", host = "a.invalid", port = 443,
            username = "test-b", secretId = "revision-secret-b")
        fun revision() = checkNotNull(store.casterRevision(owner.id))
        fun assertRetired(previous: CasterRevision) {
            assertEquals(null, store.resolveForDial(previous, editorPassword = "test-only-unsaved"))
            assertEquals(null, store.ifCurrentCaster(previous) { error("Stale cache publication") })
            assertNotEquals(previous, revision())
        }
        fun setSecretRevision(value: String) {
            assertTrue(secretPrefs.edit().putString("${owner.secretId}.revision", value).commit())
        }
        store.saveNtripCasterProfiles(listOf(owner, distinct))
        setSecretRevision("first")
        val original = revision()
        val otherOriginal = checkNotNull(store.casterRevision(distinct.id))
        assertNotEquals(otherOriginal, original)
        assertEquals("test-a", store.resolveForDial(original, editorPassword = "test-only-a")?.request()?.credentials?.username)
        assertEquals("test-b", store.resolveForDial(otherOriginal, editorPassword = "test-only-b")?.request()?.credentials?.username)
        setSecretRevision("rotated")
        assertRetired(original)
        assertEquals(otherOriginal, store.casterRevision(distinct.id))
        assertEquals(original.revision, revision().revision)

        val beforeTransport = revision()
        val plaintext = owner.copy(transportMode = org.rtkcollector.core.correction.NtripTransportMode.PLAINTEXT)
        store.saveNtripCasterProfiles(listOf(plaintext, distinct))
        assertRetired(beforeTransport)
        assertEquals(plaintext.transportMode, store.resolveForDial(revision())?.endpoint?.transport)

        val beforeDelete = revision()
        store.saveNtripCasterProfiles(listOf(distinct))
        assertEquals(null, store.casterRevision(owner.id))
        assertEquals(null, store.resolveForDial(beforeDelete))
        store.saveNtripCasterProfiles(listOf(plaintext, distinct))
        assertRetired(beforeDelete)

        val beforeRestore = revision()
        val backup = store.buildCommittedBackup(SettingsSetExportOptions())
        val selected = backup.settingsSets.first()
        store.replaceImportedSettings(backup, backup.settingsSets, selected.id, selected.workflowId, null)
        assertRetired(beforeRestore)
    }

    @Test
    fun fullRefreshPreservesSameIdIntent() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val defaults = store.settingsSets()
        val m8t = M8tDefaults.sets()
        assertEquals(4, m8t.size)
        val base = defaults.single { it.id == M8tDefaults.RAW_RTKLIB_ID }
        val caster = NtripCasterProfile("refresh-caster", "Refresh caster", host = "example.invalid")
        val mount = NtripMountpointProfile("refresh-base", "Refresh base", caster.id, "BASE")
        store.saveNtripCasterProfiles(store.ntripCasterProfiles() + caster)
        store.saveNtripMountpointProfiles(store.ntripMountpointProfiles() + mount)
        val usbProfiles = store.usbBaudProfiles()
        val usb = usbProfiles.single { it.id == base.usbBaudProfileRef?.id }
            .copy(id = "refresh-usb", name = "Refresh USB", isProtected = false)
        store.saveUsbBaudProfiles(usbProfiles + usb)
        val legacy = base.copy(
            workflowId = "plain-rover",
            workflowApplicationPolicy = WorkflowApplicationPolicy.LET_USER_SELECT,
            optionPolicies = base.optionPolicies
                .withPolicy(ActiveSetupOptionKey.WORKFLOW, SettingsSetOptionPolicy.CHOOSE_ONCE_REMEMBER),
        )
        val partial = legacy.copy(
            workflowId = "rover-rtklib",
            workflowApplicationPolicy = WorkflowApplicationPolicy.SET_SPECIFIC,
        )
        val customized = base.copy(
            usbBaudProfileRef = ProfileReference(usb.id, usb.name),
            ntripMountpointProfileRef = ProfileReference(mount.id, mount.name),
            optionPolicies = base.optionPolicies
                .withPolicy(ActiveSetupOptionKey.USB_BAUD, SettingsSetOptionPolicy.LOCKED)
                .withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT, SettingsSetOptionPolicy.ASK_EVERY_TIME),
        ).withWorkflowActivationMode(WorkflowActivationMode.LET_USER_SELECT_EACH_RECORDING)
        for (original in listOf(base, legacy, partial, customized, customized.copy(isProtected = false))) {
            val seed = defaults.map { if (it.id == original.id) original else it }
            val json = org.json.JSONArray()
            seed.forEach { json.put(it.toJson()) }
            // Seed stored legacy shapes before the current validator can reject them.
            assertTrue(prefs.edit().putString("settingsSets", json.toString()).commit())
            val once = ProfileStores(context).settingsSets()
            val refreshed = once.single { it.id == original.id }
            assertEquals("rover-rtklib", refreshed.workflowId)
            assertEquals(null, refreshed.workflowActivationPolicyProblem())
            m8t.filter { it.id != original.id }.forEach { expected ->
                assertEquals(expected, once.single { it.id == expected.id })
            }
            assertEquals(original.usbBaudProfileRef, refreshed.usbBaudProfileRef)
            assertEquals(original.ntripMountpointProfileRef, refreshed.ntripMountpointProfileRef)
            assertEquals(original.optionPolicies.policyFor(ActiveSetupOptionKey.USB_BAUD),
                refreshed.optionPolicies.policyFor(ActiveSetupOptionKey.USB_BAUD))
            assertEquals(original.optionPolicies.policyFor(ActiveSetupOptionKey.NTRIP_MOUNTPOINT),
                refreshed.optionPolicies.policyFor(ActiveSetupOptionKey.NTRIP_MOUNTPOINT))
            if (original == customized || !original.isProtected) assertEquals(original, refreshed)
            store.saveSettingsSets(once)
            assertEquals(once, ProfileStores(context).settingsSets())
            val backup = store.buildCommittedBackup(SettingsSetExportOptions())
            val decoded = SettingsBackupFile.fromJson(backup.toJson())
            assertEquals(once, decoded.settingsSets)
            // Exercise the noncredential graph publication separately from encrypted
            // preservation of the original JSON, which the decoder attaches.
            store.replaceImportedSettings(backup, backup.settingsSets, base.id, refreshed.workflowId, null)
            val reopened = ProfileStores(context)
            assertEquals(once, reopened.settingsSets())
            reopened.saveSettingsSets(reopened.settingsSets())
            assertEquals(once, ProfileStores(context).settingsSets())
        }
    }

    @Test
    fun savingDiscoveredStationDoesNotPublishSelectionOrExpireATransientAnswer() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        val caster = NtripCasterProfile("lab-caster", "Lab caster", host = "example.invalid")
        store.saveNtripCasterProfiles(store.ntripCasterProfiles() + caster)
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(id = "selection-save-test", isProtected = false,
            optionPolicies = SettingsSetOptionPolicies.defaults().withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
                SettingsSetOptionPolicy.ASK_EVERY_TIME))
        store.saveSettingsSets(store.settingsSets() + set)
        store.saveSelectedSettingsSetId(set.id)
        val choice = CorrectionChoice.temporary(StationKey(caster.id, "BASE"), null, null)
        val selection = store.activeSelections(set).choose(set, ActiveSetupOptionKey.NTRIP_MOUNTPOINT, SelectionChoice.temporary(choice))
        val revision = store.saveActiveSelections(selection)
        val before = store.ntripMountpointProfiles().size
        val reloaded = ProfileStores(context)
        assertEquals(before, reloaded.ntripMountpointProfiles().size)
        val location = context.filesDir.resolve("recording-to-protect").path
        org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry.activate(location)
        try {
            val saved = reloaded.saveStation(choice)
            assertEquals(saved, reloaded.saveStation(choice))
            assertEquals(before + 1, ProfileStores(context).ntripMountpointProfiles().size)
            assertEquals(revision, reloaded.selectionRevision(set.id))
            assertEquals(selection, reloaded.activeSelections(set))
            assertThrows(StationSaveConflict::class.java) {
                reloaded.saveStation(CorrectionChoice.temporary(choice.key, 49.2, 16.4))
            }
            assertEquals(selection, reloaded.activeSelections(set))
        } finally {
            org.rtkcollector.app.sessions.ActiveRecordingSessionRegistry.deactivate(location)
        }
    }

    @Test
    fun presentationFileFailureCannotDiscardPendingStartAnswers() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(id = "corrupt-presentation-test", isProtected = false,
            optionPolicies = SettingsSetOptionPolicies.defaults().withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
                SettingsSetOptionPolicy.ASK_EVERY_TIME))
        store.saveSettingsSets(store.settingsSets() + set)
        val key = ActiveSetupOptionKey.NTRIP_MOUNTPOINT
        val choices = store.activeSelections(set).choose(set, key, SelectionChoice.profile("waiting-answer"))
        val revision = store.saveActiveSelections(choices)
        val order = context.filesDir.resolve("display-orders.json")
        val previous = order.takeIf { it.isFile }?.readBytes()
        try {
            order.writeText("{")
            assertEquals(emptyMap<DisplayFamily, List<String>>(), store.displayOrders())
            assertEquals(null, store.displayOrderDraft(DisplayFamily.NTRIP_MOUNTPOINT, OrderViewScope.FULL))
            assertThrows(Exception::class.java) { store.buildCommittedBackup(SettingsSetExportOptions()) }
            assertEquals(choices, store.activeSelections(set))
            assertEquals(revision, store.selectionRevision(set.id))
            store.saveRtklibFileFormat(org.rtkcollector.core.rtklib.RtklibFileFormat.BOTH)
            assertEquals(revision, store.selectionRevision(set.id))
            assertEquals(choices, store.activeSelections(set))
            assertEquals("{", order.readText())
        } finally {
            if (previous != null) order.writeBytes(previous) else order.delete()
        }
    }

    @Test
    fun stationCacheRoundTripsCarrierWithinTheCurrentOwnerRevision() {
        val directory = java.nio.file.Files.createTempDirectory("station-carrier-cache")
        val initial = CasterRevision("carrier-fixture-caster", 1)
        var current = initial
        fun cache() = StationCache(directory) { expected, action -> expected == current && action() }
        val rows = org.rtkcollector.core.correction.NtripSourcetableParser.stations(
            "STR;BASE;Station;RTCM 3.2;1077(1);2;GPS;NET;CZE;50;15;0;0;X;N;N;0;\n" +
                "STR;base;Station;RTCM 3.2;1077(1);;GPS;NET;CZE;50;15;0;0;X;N;N;0;",
        )
        try {
            assertTrue(cache().replaceIfCurrent(initial, rows, 100L))
            val stored = requireNotNull(cache().read(initial))
            assertEquals(listOf("BASE", "base"), stored.rows.map { it.mountpoint })
            assertEquals(listOf(org.rtkcollector.core.correction.StationCarrier.L1_L2, null),
                stored.rows.map { it.advertisedCarrier })
            current = initial.copy(revision = 2)
            assertEquals(null, cache().read(initial))
            assertEquals(null, cache().read(current))
            assertFalse(cache().replaceIfCurrent(initial, rows, 110L))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun failedStationCacheRenamePreservesAskEveryTimeAnswerAndRevision() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(id = "cache-failure-set", isProtected = false,
            optionPolicies = SettingsSetOptionPolicies.defaults().withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
                SettingsSetOptionPolicy.ASK_EVERY_TIME))
        val caster = NtripCasterProfile("rename-failure-caster", "Failed cache test", host = "example.invalid")
        val mountpoint = NtripMountpointProfile("cache-draft", "Pending", caster.id, "BASE")
        store.saveSettingsSets(store.settingsSets() + set)
        store.saveNtripCasterProfiles(store.ntripCasterProfiles() + caster)
        store.saveNtripMountpointProfiles(store.ntripMountpointProfiles() + mountpoint)
        val next = store.activeSelections(set).choose(set, ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
            SelectionChoice.profile(mountpoint.id))
        val selectionRevision = store.saveActiveSelections(next)
        val key = requireNotNull(store.casterRevision(caster.id))
        val path = java.nio.file.Files.createTempDirectory("blocked-station-cache")
        var blockedTarget: java.nio.file.Path? = null
        val cache = StationCache(path, install = { from, to ->
            java.nio.file.Files.move(from, blockedTarget ?: to, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }) { expected, action -> store.ifCurrentCaster(expected, action) == true }
        try {
            assertTrue(cache.replaceIfCurrent(key, emptyList(), 100L))
            val target = path.resolve("cannot-replace").toFile()
            assertTrue(target.mkdir())
            blockedTarget = target.toPath()
            val unchanged = target.resolve("existing").apply { writeText("keep") }
            assertFalse(cache.replaceIfCurrent(key, emptyList(), 200L))
            assertEquals("keep", unchanged.readText())
            assertEquals(100L, cache.read(key)?.fetchedAtMillis)
            assertEquals(key, store.casterRevision(caster.id))
            assertEquals(selectionRevision, store.selectionRevision(set.id))
            assertEquals(next, store.activeSelections(set))
        } finally {
            path.toFile().deleteRecursively()
        }
    }

    @Test
    fun orderWaitingForStorageCannotPublishAfterDeviceScopeChanges() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        store.saveSelectedDeviceFilter(ProfileDeviceFilter.ANY)
        val draft = requireNotNull(store.displayOrderDraft(DisplayFamily.COMMANDS, OrderViewScope.DEVICE))
        assertTrue(draft.movable.size >= 2)
        val original = store.displayOrders()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val temp = java.nio.file.Files.createTempDirectory("order-publication-lock")
        val unrelatedFile = DisplayOrderPersistence(temp.resolve("other.json"), legacyOrder = { null },
            replace = { from, to ->
                entered.countDown()
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                java.nio.file.Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            })
        val hold = java.util.concurrent.FutureTask {
            unrelatedFile.commit(mapOf(DISPLAY_ORDERS_KEY to StoredPreferenceValue.StringValue("{}")))
        }
        val save = java.util.concurrent.FutureTask { store.saveDisplayOrder(draft, draft.movable.reversed()) }
        val worker = Thread(save, "scoped-reorder").apply { isDaemon = true }
        Thread(hold, "unrelated-order-write").apply { isDaemon = true; start() }
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            worker.start()
            val expires = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(4)
            fun awaitingOrderLock() = worker.state in setOf(Thread.State.BLOCKED, Thread.State.WAITING) &&
                worker.stackTrace.any { it.methodName == "publishIfCurrent" }
            while (!awaitingOrderLock() && System.nanoTime() < expires) Thread.sleep(5)
            assertTrue(awaitingOrderLock())
            store.saveSelectedDeviceFilter(ProfileDeviceFilter.UM980)
            release.countDown()
            assertTrue(hold.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(save.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(original, store.displayOrders())
        } finally {
            release.countDown()
            worker.join(5_000)
            runCatching { hold.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            temp.toFile().deleteRecursively()
        }
    }

    @Test
    fun scopeChangeDuringCandidateInstallCannotExposeRejectedOrderEvenOnReopen() {
        val directory = java.nio.file.Files.createTempDirectory("order-scope-final-rename")
        val path = directory.resolve("order.json")
        val before = mapOf(DISPLAY_ORDERS_KEY to "{\"before\":[]}")
        assertTrue(DisplayOrderPersistence(path, legacyOrder = { null }).commit(
            before.mapValues { StoredPreferenceValue.StringValue(it.value) },
        ))
        val after = mapOf(DISPLAY_ORDERS_KEY to StoredPreferenceValue.StringValue("{\"after\":[]}"))
        val scope = java.util.concurrent.atomic.AtomicBoolean(true)
        val renamed = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val store = DisplayOrderPersistence(path, legacyOrder = { before[DISPLAY_ORDERS_KEY] }, replace = { from, to ->
            java.nio.file.Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            renamed.countDown()
            check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
        })
        val save = java.util.concurrent.FutureTask {
            requireNotNull(store.prepare(after)).use { store.publishIfCurrent(it, scope::get) }
        }
        val worker = Thread(save, "pending-order-replace").apply { isDaemon = true; start() }
        try {
            assertTrue(renamed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            scope.set(false)
            assertEquals(before, store.allValues())
            assertEquals(before, org.json.JSONObject(path.toFile().readText()).let { mapOf(DISPLAY_ORDERS_KEY to it.getString(DISPLAY_ORDERS_KEY)) })
            release.countDown()
            assertFalse(save.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(before, DisplayOrderPersistence(path, legacyOrder = { null }).allValues())
        } finally {
            release.countDown()
            worker.join(5_000)
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun importDoesNotJournalAnInFlightOrderAndRetryKeepsTheDurableResult() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(id = "order-restore-with-ask", isProtected = false,
            optionPolicies = SettingsSetOptionPolicies.defaults().withPolicy(ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
                SettingsSetOptionPolicy.ASK_EVERY_TIME))
        store.saveSettingsSets(store.settingsSets() + set)
        val path = context.filesDir.resolve("display-orders.json").toPath()
        val ids = store.commandProfiles().take(2).map { it.id }
        assertEquals(2, ids.size)
        val before = mapOf(DisplayFamily.COMMANDS to ids).displayOrdersJson().toString()
        val after = mapOf(DisplayFamily.COMMANDS to ids.reversed()).displayOrdersJson().toString()
        val canonical = DisplayOrderPersistence(path, legacyOrder = { null })
        assertTrue(canonical.commit(mapOf(DISPLAY_ORDERS_KEY to StoredPreferenceValue.StringValue(before))))
        val graphValues = mutableMapOf("settingsSets" to "saved setup")
        val graph = object : PreferenceCommitTarget {
            override fun allValues(): Map<String, *> = graphValues.toMap()
            override fun commit(changes: Map<String, StoredPreferenceValue?>): Boolean {
                changes.forEach { (key, value) ->
                    if (value == null) graphValues.remove(key)
                    else graphValues[key] = (value as StoredPreferenceValue.StringValue).value
                }
                return true
            }
        }
        try {
            for (fails in listOf(true, false)) {
                val nextStart = store.activeSelections(set).choose(set, ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
                    SelectionChoice.profile("waiting-answer"))
                val startRevision = store.saveActiveSelections(nextStart)
                val durableBeforeMove = canonical.allValues()[DISPLAY_ORDERS_KEY]
                val entered = java.util.concurrent.CountDownLatch(1)
                val release = java.util.concurrent.CountDownLatch(1)
                val publishing = DisplayOrderPersistence(path, legacyOrder = { null }, moveCommitted = { from, to ->
                    entered.countDown()
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    if (fails) throw java.io.IOException("No space for final rename")
                    java.nio.file.Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                })
                val pending = java.util.concurrent.FutureTask {
                    publishing.commit(mapOf(DISPLAY_ORDERS_KEY to StoredPreferenceValue.StringValue(after)))
                }
                val worker = Thread(pending, "in-flight-final-order-publish").apply { isDaemon = true; start() }
                try {
                    assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    assertEquals(durableBeforeMove, publishing.allValues()[DISPLAY_ORDERS_KEY])
                    val backup = store.buildCommittedBackup(SettingsSetExportOptions()).copy(displayOrders = null)
                    fun importWithoutOrder() = store.replaceImportedSettings(backup, backup.settingsSets,
                        requireNotNull(backup.selectedSettingsSetId), backup.selectedWorkflowId,
                        backup.lastActiveNtripMountpointProfileId)
                    assertThrows(DisplayOrderPublicationBusyException::class.java) { importWithoutOrder() }
                    assertEquals(nextStart, store.activeSelections(set))
                    assertEquals(startRevision, store.selectionRevision(set.id))
                    assertThrows(GraphPublicationException::class.java) {
                        ProfileGraphJournal(GraphWithDisplayOrders(graph, canonical)).publish(
                            mapOf("settingsSets" to "imported", DISPLAY_ORDERS_KEY to "{}"),
                        ) { error("must refuse before staging or creating a journal") }
                    }
                    assertEquals(mapOf("settingsSets" to "saved setup"), graphValues)
                    release.countDown()
                    assertEquals(!fails, pending.get(5, java.util.concurrent.TimeUnit.SECONDS))
                    importWithoutOrder()
                    val saved = if (fails) ids else ids.reversed()
                    assertEquals(saved, store.displayOrders()[DisplayFamily.COMMANDS]?.take(2))
                    assertEquals(saved, store.buildCommittedBackup(SettingsSetExportOptions()).displayOrders
                        ?.get(DisplayFamily.COMMANDS)?.take(2))
                } finally {
                    release.countDown()
                    worker.join(5_000)
                }
            }
        } finally {
            java.nio.file.Files.deleteIfExists(path)
        }
    }

    @Test
    fun liveMountpointOrderUsesTheRecordingCasterAndCannotOutliveThatScope() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        val caster = NtripCasterProfile("recording-caster", "Recording caster", host = "example.invalid")
        val other = caster.copy(id = "next-caster", name = "Next caster")
        store.saveNtripCasterProfiles(store.ntripCasterProfiles() + listOf(caster, other))
        val a = NtripMountpointProfile("recording-a", "A", caster.id, "A")
        val b = NtripMountpointProfile("recording-b", "B", caster.id, "B")
        val next = NtripMountpointProfile("other-c", "C", other.id, "C")
        store.saveNtripMountpointProfiles(listOf(a, next, b))
        val family = DisplayFamily.NTRIP_MOUNTPOINT
        val scope = OrderViewScope.ACTIVE_MOUNTPOINTS
        val live = MountpointOrderContext("running-id", caster.id)
        val draft = requireNotNull(store.displayOrderDraft(family, scope, live))
        assertEquals(listOf(a.id, b.id), draft.movable)
        assertFalse(store.saveDisplayOrder(draft, listOf(b.id, a.id)) { live.copy(sessionId = "new-recording") })
        assertTrue(store.saveDisplayOrder(draft, listOf(b.id, a.id)) { live })
        assertEquals(listOf(b.id, next.id, a.id), store.displayOrders()[family])
        assertEquals(listOf(a.id, next.id, b.id), store.ntripMountpointProfiles().map { it.id })
    }

    @Test
    fun temporarySourceRequiresItsOriginalCasterRevisionEvenAfterReopen() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        val caster = NtripCasterProfile("revision-test", "Test caster", host = "example.invalid")
        store.saveNtripCasterProfiles(store.ntripCasterProfiles() + caster)
        val revision = requireNotNull(store.casterRevision(caster.id))
        val set = RecordingSettingsSet.builtInRoverNtrip()
        val station = CorrectionChoice.temporary(StationKey(caster.id, "BASE"), null, null)
        val stored = ActiveSetupSelections(set.id).choose(set, ActiveSetupOptionKey.NTRIP_MOUNTPOINT,
            SelectionChoice.temporary(station, revision))
        store.saveActiveSelections(stored)
        val reopened = ProfileStores(context)
        val setup = reopened.activeSelections(set)
        val ntrip = ActiveNtripConfig.fromProfiles(caster, station.source) { null }
            .copy(temporaryChoiceId = station.source.id, sourceProfileId = null)
        val owner = setup.activeChoices[ActiveSetupOptionKey.NTRIP_MOUNTPOINT]?.temporaryCasterRevision
        assertEquals(revision, owner)
        assertEquals(revision, reopened.bindCorrectionDial(ntrip, owner)?.key)
        assertEquals(null, reopened.bindCorrectionDial(ntrip))
        // Even editing back to the original dial parameters cannot revive an earlier decision.
        reopened.saveNtripCasterProfiles(reopened.ntripCasterProfiles().map {
            if (it.id == caster.id) it.copy(host = "other.example.invalid") else it
        })
        reopened.saveNtripCasterProfiles(reopened.ntripCasterProfiles().map { if (it.id == caster.id) caster else it })
        assertEquals(null, reopened.bindCorrectionDial(ntrip, owner))
    }

    @Test
    fun diagnosticSettingsMigrateAndPersistIndependentlyOfProfiles() {
        val prefs = context.getSharedPreferences("rtkcollector-diagnostics", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().putBoolean("runtimeLoggingEnabled", true).commit())
        val first = org.rtkcollector.app.diagnostics.DiagnosticsSettings(context)
        assertEquals(org.rtkcollector.app.diagnostics.DiagnosticLevel.VERBOSE, first.level)
        assertEquals(10_000_000L, first.retention.maxOptionalBytes)
        first.level = org.rtkcollector.app.diagnostics.DiagnosticLevel.DEBUG
        first.retention = org.rtkcollector.app.diagnostics.DiagnosticsRetention(25_000_000L, 30)
        val second = org.rtkcollector.app.diagnostics.DiagnosticsSettings(context)
        assertEquals(org.rtkcollector.app.diagnostics.DiagnosticLevel.DEBUG, second.level)
        assertEquals(25_000_000L, second.retention.maxOptionalBytes)
        assertEquals(30, second.retention.maxOptionalAgeDays)
        assertTrue(prefs.edit().clear().commit())
    }
    @Test
    fun externalOwnerInvalidationIsDurableAndScoped() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val first = ProfileStores(context)
        val state = ActiveSetupSelections("coordinate-set").copy(transientChoices = mapOf(
            ActiveSetupOptionKey.RECEIVER_COMMAND to SelectionChoice.profile("ask")))
        val revision = first.saveActiveSelections(state)
        val unrelated = first.selectionRevision("other")
        first.invalidateNextStartConfiguration(setOf(state.settingsSetId))
        val second = ProfileStores(context)
        assertTrue(second.selectionRevision(state.settingsSetId) > revision)
        assertEquals(unrelated, second.selectionRevision("other"))
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(id = state.settingsSetId)
        assertTrue(second.activeSelections(set).transientChoices.isEmpty())
        assertThrows(SelectionRevisionConflictException::class.java) { second.saveActiveSelections(state, revision) }
    }
    @Test
    fun sameIdOwnerEditInvalidatesRevisionAndAskCache() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        val set = store.settingsSets().first().copy(optionPolicies = SettingsSetOptionPolicies.defaults().withPolicy(
            ActiveSetupOptionKey.RECEIVER_COMMAND, SettingsSetOptionPolicy.ASK_EVERY_TIME))
        store.saveSettingsSets(listOf(set))
        val choice = store.activeSelections(set).choose(set, ActiveSetupOptionKey.RECEIVER_COMMAND,
            SelectionChoice.profile(set.commandProfileRef.id))
        val revision = store.saveActiveSelections(choice)
        store.saveCommandProfiles(store.commandProfiles().map {
            if (it.id == set.commandProfileRef.id) it.copy(shutdownScript = "UNLOG COM1") else it
        })
        val second = ProfileStores(context)
        assertTrue(second.selectionRevision(set.id) > revision)
        assertTrue(second.activeSelections(set).transientChoices.isEmpty())
        assertThrows(SelectionRevisionConflictException::class.java) { second.saveActiveSelections(choice, revision) }
    }

    @Test
    fun sameIdPolicyEditClearsIncompatibleDurableMemory() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        val set = store.settingsSets().first().copy(optionPolicies = SettingsSetOptionPolicies.defaults().withPolicy(
            ActiveSetupOptionKey.RECEIVER_COMMAND, SettingsSetOptionPolicy.CHOOSE_ONCE_REMEMBER))
        store.saveSettingsSets(listOf(set))
        val state = store.activeSelections(set).choose(set, ActiveSetupOptionKey.RECEIVER_COMMAND,
            SelectionChoice.profile("old-choice"))
        val revision = store.saveActiveSelections(state)
        val locked = set.copy(optionPolicies = set.optionPolicies.withPolicy(
            ActiveSetupOptionKey.RECEIVER_COMMAND, SettingsSetOptionPolicy.LOCKED))
        store.saveSettingsSets(listOf(locked))
        val second = ProfileStores(context)
        assertTrue(second.selectionRevision(set.id) > revision)
        assertTrue(second.activeSelections(locked).rememberedChoices.isEmpty())
        val unlocked = locked.copy(optionPolicies = locked.optionPolicies.withPolicy(
            ActiveSetupOptionKey.RECEIVER_COMMAND, SettingsSetOptionPolicy.DEFAULT_OVERRIDABLE))
        second.saveSettingsSets(listOf(unlocked))
        assertTrue(ProfileStores(context).activeSelections(unlocked).rememberedChoices.isEmpty())
    }
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun staleAcknowledgementFromAnotherStoreCannotOverwriteNewChoice() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(id = "revision-set",
            optionPolicies = SettingsSetOptionPolicies.defaults().withPolicy(
                ActiveSetupOptionKey.RECEIVER_COMMAND, SettingsSetOptionPolicy.ASK_EVERY_TIME))
        val first = ProfileStores(context)
        val second = ProfileStores(context)
        val originalRevision = first.selectionRevision(set.id)
        val oldState = first.activeSelections(set)
        val newer = oldState.choose(set, ActiveSetupOptionKey.RECEIVER_COMMAND, SelectionChoice.profile("new-command"))
        val newRevision = second.saveActiveSelections(newer, originalRevision)
        assertTrue(newRevision > originalRevision)
        assertThrows(SelectionRevisionConflictException::class.java) {
            first.saveActiveSelections(oldState, originalRevision)
        }
        assertEquals(newer, ProfileStores(context).activeSelections(set))
        assertEquals(newRevision, first.selectionRevision(set.id))
    }

    @Test
    fun sameIdImportInvalidatesRevisionAndTransientChoice() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        val set = store.settingsSets().first().copy(optionPolicies = SettingsSetOptionPolicies.defaults().withPolicy(
            ActiveSetupOptionKey.RECEIVER_COMMAND, SettingsSetOptionPolicy.ASK_EVERY_TIME))
        store.saveSettingsSets(listOf(set))
        val state = store.activeSelections(set).choose(set, ActiveSetupOptionKey.RECEIVER_COMMAND,
            SelectionChoice.profile("old-ask"))
        val revision = store.saveActiveSelections(state)
        val backup = store.buildCommittedBackup(SettingsSetExportOptions(), org.rtkcollector.app.secrets.NtripSecretStore(context))
        store.replaceImportedSettings(backup, listOf(set), set.id, null, null)
        val second = ProfileStores(context)
        assertTrue(second.selectionRevision(set.id) > revision)
        assertTrue(second.activeSelections(set).transientChoices.isEmpty())
        assertThrows(SelectionRevisionConflictException::class.java) { second.saveActiveSelections(state, revision) }
    }

    @Test
    fun stopClearsAskAndResetCapturesLeaveWorkflowBaseline() {
        assertTrue(context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE).edit().clear().commit())
        val store = ProfileStores(context)
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(id = "leave-set",
            workflowApplicationPolicy = WorkflowApplicationPolicy.LEAVE_INTACT,
            optionPolicies = SettingsSetOptionPolicies.defaults().withPolicy(
                ActiveSetupOptionKey.RECEIVER_COMMAND, SettingsSetOptionPolicy.ASK_EVERY_TIME))
        store.saveActiveSelections(store.activeSelections(set).choose(set, ActiveSetupOptionKey.RECEIVER_COMMAND,
            SelectionChoice.profile("ask")))
        store.afterStopOrFailedStart(set)
        assertTrue(ProfileStores(context).activeSelections(set).transientChoices.isEmpty())
        store.resetActiveSelections(set, "plain-rover")
        assertEquals("plain-rover", ProfileStores(context).activeSelections(set).workflowBaselineId)
    }

    @Test
    fun selectionsAreStoredPerSetWithoutChangingDefaults() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val store = ProfileStores(context)
        val first = RecordingSettingsSet.builtInRoverNtrip().copy(id = "first")
        val second = RecordingSettingsSet.builtInRoverNtrip().copy(id = "second")
        val chosen = store.activeSelections(first).choose(
            first, ActiveSetupOptionKey.RECEIVER_COMMAND, SelectionChoice.profile("custom-command"),
        )

        store.saveActiveSelections(chosen)

        assertEquals(chosen, ProfileStores(context).activeSelections(first))
        assertEquals(ActiveSetupSelections("second"), store.activeSelections(second))
        assertEquals(first.commandProfileRef, RecordingSettingsSet.builtInRoverNtrip().commandProfileRef)
    }

    @Test
    fun askChoiceSurvivesNewStoreInProcessButNotProcessRestart() {
        val prefs = context.getSharedPreferences("profile-manager", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().clear().commit())
        val set = RecordingSettingsSet.builtInRoverNtrip().copy(
            id = "ask-set",
            optionPolicies = SettingsSetOptionPolicies.defaults().withPolicy(
                ActiveSetupOptionKey.RECEIVER_COMMAND, SettingsSetOptionPolicy.ASK_EVERY_TIME,
            ),
        )
        val firstStore = ProfileStores(context)
        val choice = firstStore.activeSelections(set).choose(
            set, ActiveSetupOptionKey.RECEIVER_COMMAND, SelectionChoice.profile("ask-command"),
        )

        firstStore.saveActiveSelections(choice)

        assertEquals(choice, ProfileStores(context).activeSelections(set))
        val durable = ActiveSetupSelections.fromJson(choice.toJson())
        assertNotEquals(choice, durable)
        val restartedProcessCache = ActiveSelectionsMemory()
        assertEquals(null, restartedProcessCache.cached(prefs, durable))
    }

    @Test
    fun bulkPublicationInvalidatesOldAskChoiceEvenWhenSetIdIsReused() {
        val owner = Any()
        val cache = ActiveSelectionsMemory()
        val active = ActiveSetupSelections("same-set").copy(
            transientChoices = mapOf(ActiveSetupOptionKey.RECEIVER_COMMAND to SelectionChoice.profile("old-command")),
        )
        cache.remember(owner, active)
        val cached = requireNotNull(cache.cached(owner, ActiveSetupSelections.fromJson(active.toJson())))
        assertEquals(active, cached.copy(transientAnswerGenerations = emptyMap()))
        assertEquals(setOf(ActiveSetupOptionKey.RECEIVER_COMMAND), cached.transientAnswerGenerations.keys)
        assertTrue(requireNotNull(cached.transientAnswerGenerations[ActiveSetupOptionKey.RECEIVER_COMMAND]) > 0L)

        cache.invalidate(owner)

        assertEquals(null, cache.cached(owner, ActiveSetupSelections.fromJson(active.toJson())))
    }
}
