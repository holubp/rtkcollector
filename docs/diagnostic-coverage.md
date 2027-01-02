# RC23 operator diagnostic coverage

Task 05 source inventory at `65ea5bb4`, against the [plan](superpowers/plans/2026-12-31-rc23-recovery-diagnostics-warnings.md#05-define-coverage-and-privacy-at-the-source)
and [approved design](superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md#3-diagnostics-and-performance).
This inventory documents the originating decisions and their target codes.
See the plan ledger for implemented paths and executed evidence. A test name
in a table is a coverage reference, not a passing receipt.

Two targeted ZIP checks extend the inventory: `SettingsImportOutcomeTest`
drives the import operation wrapper through the diagnostic store and exporter;
it does not drive the Activity launcher or saved-setup refresh. The
`RecordingAlarmServiceTest` invalid download/upload settings case exercises
both service configuration producers without an Activity and verifies their
separate exported codes. It does not cover established-stream interruption.

## Conventions

- Every source path below is relative to `app/src/main/kotlin/org/rtkcollector/app/`.
  **Activity** means exactly `ui/MainActivity.kt`; **Service** means exactly
  `recording/RecordingForegroundService.kt`. A named callback without a
  standalone function is qualified by its enclosing function or screen.
- **V/W**, **V/E** = Verbose warning/error; **M/W**, **M/E** = Minimal
  essential warning/error (also in Verbose and Debug). These are proposed
  admission floors, not current labels. Essential evidence is not demoted;
  severity, floor, UI styling and whether a recording must stop are separate.
  In the current Service paths, `serviceDiagnostic` defaults to
  `DiagnosticLevel.MINIMAL`; `reportReceiverHealth` and
  `publishTransferDiagnostics` call `RuntimeDiagnostics.report` without a
  level override, whose default is also `MINIMAL`. Explicit Verbose overrides
  are noted in the rows below.
  **D/I** = Debug-only advisory/detail. Codes and causes are closed enums;
  multiple codes in a row identify separate decisions, not simultaneous emissions.
- **U** = planned Task 08 `OperatorUiCoverageTest.eachUiFailureHasOneSafeCode`;
  **B** = planned Task 09 `BackgroundDiagnosticCoverageTest.noActivityStillExplainsFailure`.
  Each U/B row calls for an individually forced transition, an exported safe
  record with the stated code/floor, and a negative check for repeat rendering.
  Names in parentheses are existing related test classes under
  `app/src/test/kotlin/org/rtkcollector/app/`, not evidence of typed export coverage.
  For repeated advisories assert one occurrence until the typed condition clears
  or changes. Test stale callbacks independently of success and cancellation.

## Activity and settings

| Source and owning transition | Proposed code and level | Operator surfaces | Evidence |
|---|---|---|---|
| Activity `RtkCollectorApp`: configuration initialization/recovery returns Blocked (idle ownership or recovery during recording) | `CONFIG_RECOVERY_BLOCKED` M/E, reason enum | Full-screen blocking message, Retry, Stop if active | U (ProfileGraphJournalTest, LegacyMigrationRepairTest) |
| Activity `RtkCollectorApp.stageSettingsImport` and `profile/SettingsImportModels.kt`: selected file read/parse/validation fails or yields a valid backup with warnings | `SETTINGS_IMPORT_INVALID` V/E; `SETTINGS_IMPORT_VALIDATION_WARNING` V/W, typed reason | Import invalid/summary and warning text in `ui/imports/SettingsImportScreen.kt::SettingsImportScreen` | U (SettingsImportModelsTest, SettingsImportIntentReaderTest) |
| Activity `SettingsImportOperation.confirm` and `RtkCollectorApp` import completion: apply/rollback failure; secrets unavailable after apply; restored settings fail to refresh; SAF grants need reselection | `SETTINGS_IMPORT_APPLY_FAILED`, `SETTINGS_IMPORT_REFRESH_FAILED` V/E; `SETTINGS_IMPORT_SECRET_DEGRADED`, `SETTINGS_IMPORT_SAF_RESELECT` V/W | Import invalid/result screen; reselection toast or combined warning | U (SettingsImportOutcomeTest, ProfileGraphJournalTest) |
| Activity `RtkCollectorApp` import callback refuses active recording; backup confirmation invokes `shareSettingsBackup` (prepare snapshot, create ZIP/cache, launch chooser) | `SETTINGS_IMPORT_RECORDING_BLOCKED` V/W; `SETTINGS_BACKUP_EXPORT_FAILED`, `SETTINGS_BACKUP_SHARE_FAILED` V/E, bounded phase | Import toast; backup failure toast even before a session task starts | U (SettingsBackupSharePolicyTest, SettingsBackupModelsTest) |
| Activity `RtkCollectorApp` diagnostics status poll, `runDiagnosticsAction` (settings/retention, export/delete), chooser launch, and RTKLIB output-format save callback | Status read failure increments the store failure counter once per consecutive failure; `DIAG_ACTION_FAILED`, `DIAG_SHARE_FAILED`, `RTKLIB_FORMAT_SAVE_FAILED` V/E | `ui/diagnostics/AppDiagnosticsScreen.kt::AppDiagnosticsScreen` last error and toast; recovering status clears only the poll warning, not a failed operator action | U (DiagnosticPolicyTest, DiagnosticsStoreTest, DiagnosticsZipExporterTest); failure counter only when the failed store is the sink |
| `ui/diagnostics/AppDiagnosticsScreen.kt::AppDiagnosticsScreen`: invalid delay/timeout for developer controls, or diagnostic loss/write-failure status | `DIAG_CONTROL_INVALID` V/W on committed/attempted invalid input; `DIAG_EVIDENCE_LOSS` M/W via counters, not a row written into the failing sink | Inline field state and loss notice | U/B plus Tasks 06/07 (DiagnosticsStoreTest, RuntimeDiagnosticsTest) |
| Activity `RtkCollectorApp.profileReorder` save returns false/throws; `ui/profiles/ReorderControls.kt::ReorderControls` renders Retry/Reload | `PROFILE_ORDER_SAVE_FAILED` V/E, typed family and stale/persistence cause | Menu/Home reorder dialog | U (DisplayOrderTest, ReorderControlsTest) |
| Activity `RtkCollectorApp.createProfile` for configured profile-list Add and Copy; `ui/profiles/ProfileListModels.kt::persistProfileCreation` | `PROFILE_ADD_FAILED`, `PROFILE_COPY_FAILED` V/E on persistence failure, V/W when copy source is absent | Profile list toast; editor and settings list are not updated on failed persistence | U (ProfileListModelsTest covers the shared outcome boundary) |
| Activity `RtkCollectorApp.renameProfile`, `deleteProfileIfUnused`, `deleteSettingsSet`, `resetFactorySettingsSet` | `PROFILE_RENAME_FAILED`, `PROFILE_FACTORY_RESET_FAILED` V/E; `PROFILE_DELETE_REFERENCED`, `PROFILE_MUTATION_RECORDING_BLOCKED` V/W | List/editor or confirmation toast | U (ProfileStoresTest, BuiltInSettingsSetTest) |
| Activity `RtkCollectorApp` profile editor `commitProfileEdit`, caster save, migration-repair callback, and derived source creation | `PROFILE_SAVE_FAILED`, `CASTER_SAVE_FAILED`, `PROFILE_REPAIR_FAILED`, `SOURCE_PROFILE_DERIVE_FAILED` V/E | Editor/list/caster and repair toasts | U (NtripCredentialEditTest, LegacyMigrationRepairTest, ProfileEditorModelsTest) |
| Activity `ProfileStores.profileEditorData` and caster upload editor inputs; `ui/profiles/ProfileListModels.kt::withRuntimeProfileValidation`; `ui/profiles/ProfileScreens.kt::ProfileEditorScreen`, `ProfileFieldError` | `PROFILE_FIELD_INVALID`, `PROFILE_REFERENCE_UNAVAILABLE` V/W, field enum + reason (e.g. retry delay below minimum, unavailable selection); do not record each keystroke | Inline error/advice, disabled save, editor warning | U (ProfileEditorModelsTest, ProfileListModelsTest) |
| Activity `ProfileStores.plannedDashboardState`, `RtkCollectorApp.rejectFixedOption`, profile list/picker assembly; `ui/dashboard/DashboardModels.kt` setup attention; `ui/profiles/ProfileScreens.kt::ProfileListItem` / `ProfileSelectorRow`; `ui/settings/SettingsHub.kt::SettingsHub` | `SETUP_UNRESOLVED`, `SETUP_MIGRATION_REVIEW`, `SETUP_FIXED_OPTION_REJECTED`, `PROFILE_OUTSIDE_DEVICE_FILTER`, `MOUNTPOINT_SUSPECT_INVALID` V/W | Home setup attention, picker/list warning, Settings rows and fixed-option toast | U/B (ActiveSetupResolverTest, DashboardOwnershipAttentionTest, ProfileListModelsTest) |
| Activity `RtkCollectorApp` Home/Menu selector callbacks, `activateSettingsSet`, `reapplySelectedSettingsSet`, `chooseActiveOption`, `updateMockGpsSelection`: recording ownership rejects edit of setup/workflow/filter/commands/upload/storage/output, or commit fails | `SETUP_CHANGE_RECORDING_BLOCKED` V/W with typed option; `SETUP_SELECTION_SAVE_FAILED` V/E | Home and Menu toasts, active choices dialog | U (ActiveSelectionContractTest, ActiveRecordingOwnershipTest) |
| Activity `RtkCollectorApp.applyCorrectionChoice`, `selectNtripMountpoint`, early picker guards and `ui/ntrip/NtripSwitchingRoute.kt::dispatchSavedStationDecision` | `CORRECTION_SELECTION_REJECTED`, `CORRECTION_SELECTION_STALE`, `CORRECTION_CASTER_UNAVAILABLE`, `SETUP_CHANGE_RECORDING_BLOCKED`, `MOUNTPOINT_SUSPECT_INVALID` V/W | Toast, pending selection failure or unlisted confirmation dialog. Loading the cache is not a failure. | U (CorrectionChoiceTest, NtripMountpointSelectionTest, StationRankingTest; discovery failure reproduced in both variants, repair pending hosted result) |
| Activity `RtkCollectorApp.reconcilePendingSetup`, `reconcileMissingMockReceipt`, timeout effect and Retry callback; `ui/profiles/LiveSetupRetryPolicy.kt` | `LIVE_SETUP_RECEIPT_MISSING`, `LIVE_SETUP_OWNER_CHANGED`, `LIVE_SETUP_RETRY_BLOCKED`, `LIVE_SETUP_NEXT_SELECTION_RETAINED` V/W; `LIVE_SETUP_DISPATCH_FAILED`, `MOCK_RESTORE_FAILED` V/E. Service rejection itself is owned by Service | Pending setup and mock restore dialogs; reconciliation toast | U (LiveSetupRetryPolicyTest, RecordingSetupBridgeTest, MockGpsServiceTest) |
| Activity `RtkCollectorApp.selectedCommandProfileOrToast`, `beginFixedBaseHandoff`, `stagedFixedBaseUpload` and accepted-average callback | `SETTINGS_SET_MISSING`, `COMMAND_PROFILE_MISSING`, `BASE_HANDOFF_INELIGIBLE`, `BASE_HANDOFF_SOURCE_STALE`, `BASE_HANDOFF_UPLOAD_UNAVAILABLE` V/W | Home/command/base toasts and upload dialog inline error | U (FixedBaseHandoffPlannerTest, FixedBaseCommandProfileSelectionTest, ConfirmedFixedBaseHandoffTest) |
| Activity `RtkCollectorApp.commitFixedBaseHandoff`, `overwriteCommandProfileForFixedBase`, `createFixedBaseCommandProfile`, fixed-base discard callback | `BASE_HANDOFF_PREPARE_FAILED`, `BASE_HANDOFF_PUBLISH_FAILED`, `BASE_HANDOFF_DISCARD_FAILED`, `BASE_COMMAND_MATERIALIZE_FAILED`, `BASE_COMMAND_CREATE_FAILED` V/E; `BASE_HANDOFF_OWNER_CHANGED`, `BASE_COMMAND_OVERWRITE_BLOCKED` V/W | Toast, fixed-base confirmation/publication dialog and Retry/Discard | U (FixedBaseProfileMaterializerTest, FixedBaseHandoffRecreationTest) |
| Activity `RtkCollectorApp` base-coordinate picker launch/import result, Add, Copy, Rename, Delete, Select and editor Save callbacks; `BaseCoordinateEditorScreen` | `BASE_COORDINATE_IMPORT_FAILED`, `BASE_COORDINATE_SAVE_FAILED`, `BASE_COORDINATE_COPY_FAILED`, `BASE_COORDINATE_RENAME_FAILED`, `BASE_COORDINATE_DELETE_FAILED`, `SETUP_SELECTION_SAVE_FAILED` V/E; `BASE_COORDINATE_REFERENCED`, `BASE_COORDINATE_INVALID` V/W | Toast, base editor validation; count apply failures after confirmation separately from read/decode. Add/Copy open the editor only after persistence succeeds. | U (BasePositionJsonCodecTest, AcceptedBaseCoordinateStoreTest; `OperatorDiagnosticTest.coordinateMutationFailuresHaveDistinctRedactedRecords` checks serialized evidence, not the UI callbacks) |
| Activity `RtkCollectorApp` base-coordinate editor Export; `share/BasePositionShare.kt::prepareBasePositionShare` | `BASE_COORDINATE_EXPORT_FAILED`, `BASE_COORDINATE_SHARE_FAILED` V/E; preparation on I/O, chooser on main | Base editor toast; no coordinate, cache path, profile ID or exception text in diagnostic evidence | U (BasePositionJsonCodecTest covers snapshot isolation, blocked cache and expiry; real chooser remains manual) |
| Activity `RtkCollectorApp` `storageFolderLauncher`: persist Android tree grant then save selected storage profile | `STORAGE_FOLDER_GRANT_FAILED`, `STORAGE_FOLDER_SAVE_FAILED` V/E | Storage editor toast, including deferred result | U (RecordingStorageTest); force both stages and callback after route changes |
| Activity `buildValidatedDashboardStartIntent`: stored config/selection missing or incompatible; workflow/base/command/RTKLIB validation; plan lease cannot stage | `START_CONFIGURATION_INVALID`, `START_WORKFLOW_MISSING`, `START_BASE_INVALID`, `START_COMMAND_INVALID`, `START_RTKLIB_INVALID`, `START_SETUP_STAGE_FAILED` M/E, using typed preflight stage | `showCannotStart` toast; setup badges remain separate advisory state | U (RecordingStartPreflightTest, ActiveRecordingConfigTest, FixedBaseCommandValidatorTest) |
| Activity `buildValidatedDashboardStartIntent`, `requestUsbPermissionForProfile`, `RtkCollectorApp` USB permission receiver `onReceive` | `START_USB_UNAVAILABLE`, `USB_PROFILE_MISSING`, `USB_ACCESS_REQUEST_FAILED`, `USB_ACCESS_DENIED` M/W, distinguish validation from permission result | Start, console, firmware and USB access toast; Home compatibility warning below is a separate observed condition | U (UsbSelectionModelsTest, RecordingForegroundServiceTest) |
| Activity `RtkCollectorApp.startAfterRuntimePermissionCheck` and Start callback: permission declined or request blocked; service dispatch fails; receiver ownership unavailable | `START_NOTIFICATION_PERMISSION_DENIED` V/W; `START_NOTIFICATION_PERMISSION_REQUEST_FAILED`, `START_SERVICE_DISPATCH_FAILED` M/E; `START_OWNERSHIP_BUSY` V/W. A permission prompt successfully launched is not a failure. | Home toast | U (RecordingPermissionModelTest, RecordingStartupOwnerTest) |
| `ui/common/StopRecordingConfirmation.kt::StopRecordingConfirmation.show`: confirmed dispatch fails; presentation unavailable; Activity `RtkCollectorApp` alarm Ack/Stop callbacks fail dispatch | `STOP_DISPATCH_FAILED` M/E; `STOP_CONFIRMATION_UNAVAILABLE` V/W; `ALARM_ACK_DISPATCH_FAILED`, `ALARM_STOP_DISPATCH_FAILED` V/E | Stop/Alarm toast, alarm notice retained; presentation-unavailable is a delivery gap, not confirmed Stop | U (StopConfirmationPresentationTest, StopConfirmationPolicyTest, AlarmUiStateTest) |
| `ui/dashboard/HomeDashboard.kt` coordinate-copy action; Activity `RtkCollectorApp` average callback with no active recording | `COORDINATE_COPY_UNAVAILABLE`, `AVERAGE_RECORDING_REQUIRED` V/W | Home toast | U (DashboardStateTest, CoordinateAveragingControllerTest) |

## Non-Home operations and advisories

| Source and owning transition | Proposed code and level | Operator surfaces | Evidence |
|---|---|---|---|
| Activity `RtkCollectorApp.runSessionTask` and Sessions `onShareSelected`, `onDeleteSelected`, `onArchiveSelected`, `onRestoreSelected`, `onRecoverExports` callbacks: operation fails; ZIP chooser fails after preparation | `SESSION_ZIP_FAILED`, `SESSION_ZIP_SHARE_FAILED`, `SESSION_DELETE_FAILED`, `SESSION_ARCHIVE_FAILED`, `SESSION_RESTORE_FAILED`, `SESSION_EXPORT_RECOVERY_FAILED` V/E; typed operation at callsite, never infer from task label | Progress clears; task/chooser toasts; `diagnostics/SessionTaskDiagnostics.kt::recordSessionTaskFailure` currently writes evidence for some failures | U (SessionTaskDiagnosticsTest, SessionZipExporterTest, SessionArchiveManagerTest, CompactSessionExportsTest) |
| Activity `RtkCollectorApp` Sessions `onShareNmeaSelected` / `onReexportNmeaSelected`, `shareNmeaFromEntries`: no usable source, per-entry replacement failure, share preparation/dispatch failure | `SESSION_SELECTION_REQUIRED`, `SESSION_NMEA_SOURCE_UNAVAILABLE` V/W; `SESSION_NMEA_REEXPORT_FAILED`, `SESSION_NMEA_SHARE_FAILED` V/E | Selection/source toast, per-batch failed count, share toast; both SAF and filesystem | U (SessionNmeaExporterTest, SafNmeaReplacementTest, SessionShareModelsTest) |
| Activity `RtkCollectorApp.runRtklibPostprocess`: unsupported selection/format before task, processing failure and partial/gapped output | `POSTPROCESS_SELECTION_UNSUPPORTED`, `POSTPROCESS_FORMAT_UNAVAILABLE`, `POSTPROCESS_OUTPUT_GAPPED` V/W; `POSTPROCESS_RTKLIB_FAILED` V/E | Sessions toast/result, separate from live RTKLIB | U (RtklibSessionPostprocessorTest, IndexedCorrectionReplayTest, SegmentedReplayTest) |
| `console/DeviceConsoleController.kt::connect`, `write` (both `send` and `sendInit`), `startReader`, `retire`; `ui/console/DeviceConsoleScreen.kt::DeviceConsoleScreen` ownership refusal and copy failure | `CONSOLE_CONNECT_FAILED`, `CONSOLE_SEND_FAILED`, `CONSOLE_READ_FAILED`, `CONSOLE_CLOSE_PENDING`, `CONSOLE_COPY_FAILED` V/E; `CONSOLE_RECORDING_BLOCKED`, `CONSOLE_USB_ACCESS_REQUIRED` V/W | Console inline last error and toast; Activity `onConnectFailure` permission prompt is not a second connection failure | U (DeviceConsoleControllerTest, DeviceConsoleModelsTest) |
| `ui/receiver/FirmwareScreen.kt::FirmwareScreen`: device/profile/bridge availability, USB query or service bridge read throws, firmware archive link launch fails | `FIRMWARE_QUERY_UNAVAILABLE` V/W (not an event for merely unsupported capability); `FIRMWARE_QUERY_FAILED`, `FIRMWARE_LINK_FAILED` V/E | Firmware inline unavailable/failure; archive links; USB permission outcome above | U (FirmwareQueryTest, FirmwareProtocolTest, FirmwareArchiveTest) |
| `receiver/FirmwareArchive.kt::check` and `compareResult`: archive connection, HTTP, bounded response, listing parse or version comparison unavailable | `FIRMWARE_ARCHIVE_LOOKUP_FAILED` V/E; `FIRMWARE_ARCHIVE_COMPARISON_UNAVAILABLE` V/W | Firmware screen comparison notice returned as a value, not an exception at the UI | U (FirmwareArchiveTest); assert typed outcomes for failed and successfully empty listings |
| Activity `writeCommandProfilePersistentlyToDevice`, `writeUsbBaudPersistentlyToDevice`, `writePersistentCommandsViaMaintenanceConnection`: missing profile, unsafe route/ownership/plan, worker startup/write failure or cleanup pending | `MAINTENANCE_PROFILE_UNAVAILABLE`, `MAINTENANCE_ROUTE_BLOCKED`, `MAINTENANCE_CLEANUP_PENDING` V/W; `MAINTENANCE_BAUD_PLAN_INVALID`, `MAINTENANCE_WORKER_FAILED`, `MAINTENANCE_WRITE_FAILED` V/E | Profile/USB maintenance toasts; active connection writes instead owned by Service | U (PersistentReceiverWritePolicyTest, PersistentReceiverCommandsTest, Um980MaintenanceConnectionCheckTest) |
| Activity `refreshNtripCasterMountpoints` / `refreshNtripCasterMountpointsForProfileId`: reject missing caster/host/port, stale credentials, conflicting credential edit, unsaved mutation or transport policy; asynchronous fetch/cache failure | `SOURCETABLE_REQUEST_INVALID`, `SOURCETABLE_OWNER_STALE`, `SOURCETABLE_SAVE_REQUIRED` V/W; `SOURCETABLE_REFRESH_FAILED` V/E, existing typed failure kind/stage when available | Caster profile/editor, mountpoint picker refresh toasts; existing `recordSourcetableFailure` covers async path, not early returns | U (CasterDialSnapshotTest, NtripOwnershipContractTest) |
| `ui/ntrip/StationRefresh.kt::StationRefresh.start` and `ui/ntrip/NtripSwitchingRoute.kt::NtripSwitchingRoute`: per-caster refresh completion (including auth/TLS/cache/stale owner), inclusion update, save/resolve/choose rejects | `SWITCH_REFRESH_CASTER_FAILED`, `SWITCH_CASTER_INCLUSION_FAILED`, `SWITCH_STATION_SAVE_FAILED` V/E; `SWITCH_STATION_CHOICE_INVALID` V/W | `ui/ntrip/NtripSwitchingScreen.kt::NtripSwitchingScreen` per-caster results, notice and details; Activity refresh error callback is a mirror of that caster attempt | U (StationRefreshTest, DiscoveryCasterScopeTest, NtripSwitchingRenderTest) |
| `ui/ntrip/NtripSwitchingRoute.kt::NtripSwitchingRoute` station/position availability model; `ui/ntrip/NtripSwitchingScreen.kt::NtripSwitchingScreen` / `SwitchingDetails` | `SWITCH_POSITION_UNAVAILABLE`, `SWITCH_STATION_INCOMPATIBLE` V/W when a real discovery prerequisite/choice fails; not for each unsupported row drawn | Position-unavailable card and compatibility/status notice | U (DiscoveryPositionTest, StationRankingTest, NtripSwitchingRenderTest) |
| `ui/alarms/AlarmSettingsScreen.kt::AlarmSettingsScreen` settings load/save, channel permission inspection/open Android settings, sound picker and result; `AlarmSettingsContent` voice resolution | `ALARM_SETTINGS_READ_FAILED`, `ALARM_SETTINGS_SAVE_FAILED`, `ALARM_SYSTEM_SETTINGS_OPEN_FAILED`, `ALARM_SOUND_PICKER_FAILED` V/E; `ALARM_SOUND_UNSUPPORTED`, `ALARM_NOTIFICATIONS_BLOCKED`, `ALARM_NOTIFICATION_STATE_UNKNOWN`, `ALARM_VOICE_UNAVAILABLE` V/W | Inline error, Retry, notification settings warning, saved voice label | U (AlarmSettingsRenderTest, AlarmSettingsStoreTest, AlarmSettingsUiModelTest) |
| Activity `RtkCollectorApp` lifecycle power check and Fix it callback; Service `sampleAlarmEnvironment` on its bounded worker independently of audible alarms; shared `permissions/BatteryOptimisationSettings.kt::BatteryRestrictionEvidence` | `BATTERY_OPTIMISATION_ACTIVE` V/W once per known restriction; `BATTERY_SETTINGS_OPEN_FAILED` V/E | Pinned Home advisory; power settings fallback toast; background journal even when no Activity is present | B/U (RecordingPermissionModelTest, RecordingAlarmServiceTest, WarningOverlayRenderTest) |
| `RecordingForegroundService.sampleAlarmEnvironment`; `alarms/AlarmDndWarning.kt::AlarmAudibilityEvidence` | `ALARM_DND_RESTRICTED`, `ALARM_STREAM_MUTED` V/W, independently guarded by available evidence. A single worker with no backlog probes only an active audible recording, at most once per 5 seconds; unknown readings do not clear a logged condition. | Service-owned background logging; Home audibility advisory uses the same platform reader but does not emit a duplicate diagnostic | U (AlarmDndWarningTest, AlarmPlatformTest); verify background observation on device |
| `ui/receiver/FirmwareHomeAdvisory.kt::FirmwareHomeEvidence.eligible` and Activity `RtkCollectorApp` firmware-warning assembly | `FIRMWARE_UPDATE_ADVISORY` V/W, eligibility/connection change, not raw version or receiver identity | Home warning with Dismiss / Don't warn for this version; firmware screen comparison | B (FirmwareHomeAdvisoryTest, FirmwareArchiveTest) |
| Activity `RtkCollectorApp` and `ui/usb/UsbSelectionModels.kt::recordingUsbMismatch`; `ui/dashboard/HomeDashboard.kt::HomeDashboard` no-raw disclosure | `USB_DEVICE_INCOMPATIBLE` V/W on detected mismatch. A deliberately selected positions-only mode is a storage disclosure, not a second warning event or a raw-write failure. | Home warnings and setup UI; positions-only service notification is the same storage-mode fact | B (UsbSelectionModelsTest, RecordingNotificationTextTest, WarningOverlayRenderTest) |
| `ui/dashboard/NtripSecurityDisclosure.kt::plaintextTag`, Home transfer option and NTRIP editor disclosure in Activity | Configuration disclosure only; optional Debug configuration metadata is not an operational warning | Home download/upload transport badge, profile policy disclosure | U/B (NtripSecurityDisclosureTest, ServiceNtripIntentParserTest) |

## Service, background and notifications

| Source and owning transition | Proposed code and level | Operator surfaces | Evidence |
|---|---|---|---|
| Service `onCreate`, `startRecording`, `initializeRecording`, `reportStartupFailure` / `failRecordingStart`: setup token/preparation, foreground startup, USB permission/open, storage, receiver init/command or worker failure | `SERVICE_START_SETUP_REJECTED`, `SERVICE_FOREGROUND_START_FAILED`, `SERVICE_START_USB_FAILED`, `SERVICE_START_STORAGE_FAILED`, `SERVICE_START_COMMAND_FAILED`, `SERVICE_START_WORKER_FAILED` M/E; `SERVICE_START_OWNERSHIP_BUSY` V/W | Home service error; fatal startup/session evidence where available, no dependency on Activity | B (RecordingForegroundServiceTest, RecordingStartupOwnerTest, RecordingStartPreflightTest) |
| Service recovery permission receiver / `requestRecoveryPermission`, `reportUsbRecoveryMismatch` and `onCreate` listener registration | `USB_RECOVERY_PERMISSION_REQUIRED`, `USB_RECOVERY_PERMISSION_DENIED`, `USB_RECOVERY_DEVICE_MISMATCH` M/W; `USB_RECOVERY_PERMISSION_REQUEST_FAILED`, `USB_RECOVERY_LISTENER_FAILED` V/E | Android permission UI and Home degraded state; request/listener failures may only be retained diagnostically | B (UsbRecoveryConsentTest, ReceiverRecoveryOwnershipTest, RecordingServiceStateUsbRecoveryTest) |
| Service `handleCaptureReadOrRawFlushFailure`, `markUsbReadLoss`, `tryReconnectUsb`, `reopenUsb`, `handleRecordingHealthEvents`, `publishReceiverProtocolStall` | `USB_RX_READ_FAILED`, `USB_RX_STALLED`, `USB_PROTOCOL_STALLED`, `USB_RECONNECT_ATTEMPT_FAILED` WARNING; `USB_RECONNECT_WORKER_FAILED` ERROR. Actual minimum level is MINIMAL for these default-floor calls. Key by current loss/generation; record verified recovery separately | Home service error/status and connection alarm; session events, no duplicate at reconnect/banner | B + Tasks 10-13 (RecordingServiceStateUsbRecoveryTest, RecordingForegroundServiceTest, ReceiverRecoveryOwnershipTest); pending exact-hosted ZIP references: `RecordingAlarmServiceTest` “continuous corrupt input triggers stall after a delayed watchdog sample” and “a checked but no longer fresh frame breaks corruption continuity” (targeted protocol-stall export only; not whole-row coverage) |
| Service `stopForFatalRawStorageFailure`, `tryStopCapture`, `completeRecordingStop` and `SessionEventSink.recordEvent`: raw open/write/flush/close failure; independent derivative/storage artifact failures | `RAW_STORAGE_FAILED` M/E (typed phase); `SESSION_ARTIFACT_FAILED` M/W/E by impact; `SESSION_STOP_METADATA_FAILED` M/E | Fatal/degraded Home error, recording-interrupted alarm when applicable, session events; retained issue mirrored in close report | B (SessionDiagnosticsIsolationTest, PathRecordingSessionWritersTest, SafSolutionWriterIsolationTest) |
| Service `recordCaptureSidecarOrAdvisoryFailure`, `buildAdvisoryFanout`, `publishDashboardSafely` and `updateSolutionSavingHealth` | `CAPTURE_ADVISORY_FAILED`, `DASHBOARD_PUBLICATION_FAILED`, `SOLUTION_ARTIFACT_UNAVAILABLE` V/W; `SOLUTION_SAVING_LOST` M/E (last path) | Home error/partial save/file list, foreground notification and possible recording-interrupted alarm; presentation failure itself may not reach Home | B (SolutionRecordingHealthTest, LiveSolutionWritersTest, SessionDiagnosticsIsolationTest, RecordingNotificationTextTest) |
| Service `routeCorrectionBytes`: correction ingress/TX failure while USB/raw recording remains separately owned | `CORRECTION_RECEIVER_TX_FAILED` M/W; `CORRECTION_SIDECAR_FAILED` V/E for distinct optional audit failure | Home degraded USB/transfer status, session sidecars; not an NTRIP dial failure | B (RecordingForegroundServiceTest, IndexedCorrectionIngressTest) |
| Service `ntripRuntimeConfig`, `startNtripController`, `handleNtripSnapshot`, `handleRecordingHealthEvents`, `reportNtripReplacementFailure`, `reportNtripReplacementDeferred` | `DOWNLOAD_CONFIG_INVALID` V/E (explicit Verbose); `DOWNLOAD_START_FAILED`, `DOWNLOAD_INTERRUPTED`, `DOWNLOAD_PAYLOAD_STALLED`, `DOWNLOAD_REPLACEMENT_FAILED` M/W (default Minimal); `DOWNLOAD_REPLACEMENT_DEFERRED` V/W (explicit Verbose) | Home download details/error and transfer alarm notifications/audio; session evidence. Use typed network/auth/authz/TLS kinds, not endpoint/message. Snapshot-display exception is `DOWNLOAD_STATUS_PUBLICATION_FAILED` V/E (explicit Verbose), separate | B (TransferAlarmEvidenceTest, NtripAlarmTrackerTest, ServiceNtripIntentParserTest, NtripUpdatePolicyTest); hosted ZIP pass: `RecordingAlarmServiceTest` “invalid download and upload settings are separately logged without credentials” (run 53264768981 at `02340edf`, limited to separate config-invalid exports and canary redaction); pending exact-hosted ZIP reference: `Rc20RecordingMatrixTest.establishedNtripDownloadLossIsExportedAndRawCaptureContinues` (established download interruption only) |
| Service `updateNtrip`, `rejectCorrectionSwitch`, `persistAcceptedCorrectionChoice`, `rejectUnstagedSetupUpdate`; `recording/RecordingSetupBridge.kt::prepareSource` identifies fresh rejection versus receipt replay | `LIVE_SETUP_REQUEST_REJECTED`, `LIVE_SETUP_NEXT_CHOICE_UNCHANGED`, `DOWNLOAD_SWITCH_PROOF_FAILED` V/W. The proof outcome is distinct from a network failure. Receipt replay and deliberate Stop do not generate a second outcome. | Home warning, pending UI receipt/dialog, session events | B/U (Rc20RecordingMatrixTest loopback: post-dial outcomes verified in both variants; competing request plus replay pending hosted repair result) |
| Service `casterUploadRuntimeConfig`, `initializeRecording` upload callbacks, `withCasterUploadSnapshot`, `buildAdvisoryFanout`; `recording/TransferAlarmEvidence.kt::UploadTransferAlarmEvidence.observe` | `UPLOAD_CONFIG_INVALID` V/E (explicit Verbose); `UPLOAD_START_FAILED`, `UPLOAD_INTERRUPTED`, `UPLOAD_RETRY_LIMIT_REACHED` M/W (default Minimal). The independent session events `base-caster-upload-frame-dropped` and `base-caster-upload-audit-overflow` describe frames withheld before enqueue; the rejection event carries only typed reason, type, length and a proved raw offset or null. | Home upload details/error and upload alarm; private session audit. Keep direction and episode separate even for same caster. | B (TransferAlarmEvidenceTest, BaseCasterUploadFrameRouterTest, SessionDiagnosticsTest, CasterUploadEventJsonTest, NtripAlarmTrackerTest; service raw-reference check pending); hosted config-invalid ZIP pass is limited to the `RecordingAlarmServiceTest` reference above; pending exact-hosted ZIP reference: `RecordingAlarmServiceTest.establishedUploadFailureIsExportedWithoutInterruptingRawRecording` (established upload only); the download-loss case separately checks that it does not report an upload interruption |
| Service `startRtklibWorkerIfEnabled` (local `launch` / `observeCommittedSnapshot`), `alarms/SolverAlarmEvidence.kt::observe` | `RTKLIB_ADMISSION_FAILED` ERROR, `RTKLIB_INPUT_DEGRADED` WARNING, `RTKLIB_ENGINE_FAILED` ERROR for a committed engine failure. All use the actual default MINIMAL floor; the shared failure guard prevents duplicate admission/engine reports, and dashboard projection does not emit again. | Home RTKLIB details and conditional solver alarm (visual/audio/notification); session RTKLIB artifact | B (RecordingAlarmEvidenceTest, RecordingForegroundServiceTest, SolutionRecordingHealthTest, SessionDiagnosticsIsolationTest); pending exact-hosted ZIP references: `RecordingAlarmServiceTest.tentativeImmediateSolverFailureRequiresPublishedIngress`, `tentativeAsyncSolverFailureRequiresPublishedIngress`, and `committedSolverFailureIsVisibleWhileNativeCloseIsBlocked` (typed admission/engine export scope only; not whole-row coverage) |
| `mocklocation/MockGpsController.kt::acquire`, `reconcile`, `publish`, `finishCleanup`, `resetUnknown`, `reportSetupFailure`, `reportCleanup`, `reportUnknown`; Service `observeMockGps` | `MOCK_PROVIDER_SETUP_FAILED`, `MOCK_PUBLISH_FAILED`, `MOCK_PROVIDER_CLEANUP_FAILED`, `MOCK_OWNERSHIP_UNCERTAIN`, `MOCK_PERMISSION_REQUIRED` V/E/W by typed issue, `MOCK_PROVIDER_UNAVAILABLE` V/W for unavailable backend | Home Mock status and recovery actions; process-owned provider may report outside Activity/session; exclude raw fix and recovery marker | B (MockGpsControllerTest, MockGpsServiceTest, MockGpsRecoveryStoreTest) |
| Service `startCoordinateAveraging`, `updateCoordinateAverageState`: no active session, no eligible sample or averaging stops on a fix change | `AVERAGE_RECORDING_REQUIRED`, `AVERAGE_FIX_UNAVAILABLE`, `AVERAGE_FIX_CHANGED` V/W (normal initial waiting is not a failure) | Home inline averaging status | B (CoordinateAveragingControllerTest) |
| Service `writePersistentReceiverConfig` and `writePersistentReceiverConfigAsync`: invalid/stale connection/command/owner or owned write failure | `PERSISTENT_WRITE_REJECTED` V/W; `PERSISTENT_WRITE_FAILED` M/E | Home error and runtime evidence; do not reuse maintenance-path code or log commands | B (PersistentReceiverWritePolicyTest, RecordingForegroundServiceTest) |
| Service `finishRecordingStop`, `retireUsbConnectionsForStop`, `completeRecordingStop`, `compileReceiverCommands`: failed shutdown compile/write, cleanup failure or deferred finalization, USB close retry | `STOP_SHUTDOWN_COMMAND_FAILED`, `STOP_FINALIZATION_DEFERRED`, `STOP_USB_CLOSE_FAILED` M/W; `STOP_FINALIZATION_FAILED` M/E | Home degraded/fatal/error retained during wait; session/terminal evidence. Mere Stop-in-progress is not a new warning | B (RecordingStopContextTest, RecordingForegroundServiceTest, SessionDiagnosticsIsolationTest) |
| `alarms/RecordingAlarmEvidence.kt` and Service `raiseAlarm`, `recoverAlarm`, `handleAlarmDesired`, `acknowledgeAlarm`: behavioral episode, not notification refresh | `ALARM_CONNECTION_LOST`, `ALARM_POSITION_LOST`, `ALARM_RECORDING_INTERRUPTED`, `ALARM_RTKLIB_FAILED`, `ALARM_DOWNLOAD_START_FAILED`, `ALARM_DOWNLOAD_INTERRUPTED`, `ALARM_UPLOAD_START_FAILED`, `ALARM_UPLOAD_INTERRUPTED` M/W (interruption M/E); record actual policy transition, Ack and recovery, not an extra raw failure record for a mirrored episode | `ui/dashboard/AlarmWarningMapping.kt::alarmWarningRows`, Home badges/overlay, `alarms/AlarmNotificationPublisher.kt::apply`, player/cues and terminal Stop-alarm notification. Can be actionable with no Activity | B + Tasks 15/16 (RecordingAlarmPolicyTest, AlarmEpisodeEvidenceTest, RecordingAlarmServiceTest, AlarmPresentationTest) |
| Service `reportAlarmSettingsUnavailable`, `alarmDeliveryFailed`, `applyAlarmForeground` and `alarms/AlarmEffectsRuntime.kt` dispatch lanes | `ALARM_SETTINGS_SERVICE_UNAVAILABLE`, `ALARM_FOREGROUND_PROMOTION_FAILED`, `ALARM_VISUAL_DELIVERY_FAILED`, `ALARM_AUDIO_DELIVERY_FAILED` V/E; currently some lanes use generic diagnostic or delivery state | Home delivery advisory when state can publish; otherwise no Home and notification/audio may be missing | B (AlarmEffectsRuntimeTest, AlarmEffectDispatcherTest, AlarmForegroundPolicyTest) |
| `alarms/AlarmAudioPlayer.kt::playManaged` and player worker/focus/clip paths; `alarms/AndroidAlarmSpeech.kt` and `alarms/AlarmAudioReporting.kt` speech result; Service `alarmAudioStatusChanged`, `alarmPlaybackIssue`, `managedAlarmFailed`, `checkAlarmPlaybackDeadline` | Owned managed attempts: `ALARM_SOUND_FALLBACK`, `ALARM_ROUTE_FALLBACK` V/W; `ALARM_FOCUS_FAILED`, `ALARM_CLIP_FAILED` V/E; one report per issue per attempt. `ALARM_PLAYBACK_TIMEOUT` M/E for incident outcome; `ALARM_SPEECH_FAILED` and `ALARM_AUDIO_WORKER_FAILED` retain separate ownership. Carry only typed phase/result, generation, attempt | Home alarm delivery state, sound/fallback, loss of scheduled speech; visual alarm continues. No UI dependency | B + Tasks 15/16 (AlarmEffectsRuntimeTest, AlarmAudioReportingTest, AlarmClipOwnerTest, AlarmPlaybackDeadlineTest, AlarmRoutingPolicyTest, AlarmSpeechRendererTest) |
| Service `createNotificationChannel`, `updateForegroundNotification`, `publishRecordingNotification`; `recording/RecordingNotificationRuntime.kt::get` / `notification`; `recording/RecordingNotificationDelivery.kt` worker initialization and deliver callback | `RECORDING_NOTIFICATION_INIT_FAILED` M/E if mandatory initial FGS setup fails (same startup event); `RECORDING_NOTIFICATION_DELIVERY_FAILED` V/E for async post/cancel/worker failure | Normal foreground notification may be the only visible warning for solution-saving loss; terminal alarm notice; delivery failure may have no visual surface | [Hosted](https://github.com/holubp/rtkcollector/actions/runs/53209114161) RecordingNotificationDeliveryTest in both variants: worker-start refusal and repeated post failures through the real journal and ZIP without an Activity, redacted and re-armed on recovery; physical Android notification delivery remains separate |
| `alarms/AlarmNotificationPublisher.kt::apply`, `cancelRetiredThrough`, `cancelAcknowledged`: create channel/post/update/cancel throws or blocked by permissions/channel policy | `ALARM_NOTIFICATION_DELIVERY_FAILED` V/E on visual lane failure; `ALARM_NOTIFICATIONS_BLOCKED` V/W on detected policy state, shared with settings when same state | Category notifications and Ack action; delivery advisory where possible, terminal episodes can outlive recording | B (AlarmPlatformTest, AlarmEffectDispatcherTest); no duplicate failure for the same `alarmDeliveryFailed` visual callback |

## Progress, disclosure and non-emissions

- No warning for Start/Stop in flight, an open or cancelled confirmation, held leases
  during an ordinary wait, permission grant or prompt shown, reading a saved
  table, firmware query, counting bytes, normal no-fix before eligibility, normal
  satellite freshness/availability, live discovery refresh, or progress and success
  of settings, profile, session, share, copy, maintenance and import operations.
  Cancellation, stale discarded updates, disabled capabilities, out-of-range data
  that was never published, and chooser dismissal are not failures by default.
  When those states prevent an attempted action or represent real degradation,
  use the typed decision above. Recovering zero exports or skipping NMEA without
  a source is not an exception; a requested share blocked by no data is.
- SAF reselection after import is a real usability warning despite successful
  import. “Recording positions only” is an intentional storage disclosure,
  not interrupted recording. Destructive-action and persistent-write confirmation
  prose, backup plaintext export consent, disabled settings, informational
  clipboard confirmation, and routine measurement/diagnostic counters do not
  generate warning events.
- `diagnostics/DiagnosticPolicy.kt::DiagnosticLevel.advisory` exposes only
  Debug. Activity `RtkCollectorApp` supplies it to
  `ui/dashboard/HomeDashboard.kt::HomeDashboard` while idle or
  recording, `DEBUG_LOGGING_ADVISORY` D/I display-only (level change is a
  separate lifecycle event, not an exported warning from Home). Test Task 05
  `DiagnosticPolicyTest.onlyDebugHasAdvisory` and Home render, including a real
  failure in Verbose. No lost real warnings at other levels.
- Minimal lifecycle/proof evidence is required even for non-warnings: access,
  rate attempt/outcome, commands completed, first admitted RX, first verified
  frame and usable fix, loss/recovery, confirmed Stop, Ack, playback start and
  outcome. Tasks 10-16 own new qualified milestones; no assertion of existing
  verified-rate or physical-audibility evidence. Routine readiness text is not
  proof of any of these.

## Ownership and duplicate policy

- `DashboardServiceMapper`, `DashboardWarnings`, `DashboardWarningOverlay`,
  settings/profile/sessions composables, `recordingNotificationText` and
  notification builders mirror state. Do not emit on rendering, activity
  reattach, scroll, recall, Ack button redraw, periodic state broadcast,
  notification refresh or repeating sound. Log distinct acknowledged, ended
  or recovered transitions at their owners. UI operation receipts are mirrors
  unless UI detects its own timeout, failed dispatch or stale reconciliation.
- `AlarmWarningMapping.mergeTransferErrorWarning` and
  `mergeSolutionSavingWarning` already associate some display copies. Physical
  failure, alarm-policy escalation, and delivery outcome are different
  transitions; repeated reports of **the same** transfer/last-path failure
  across snapshot, overlay, alarm message and notification are not. Preserve
  independent upload/download and startup/interruption identities; never use
  a destination, human message, profile label or device identity as a key.
- Use a process/operation or recording owner and incident revision with typed
  code/severity/cause, wall time and monotonic elapsed time. Per-caster or
  per-session batch failures need local allocated numeric attempt identities,
  not their stored IDs. Clear/rotate on recovery, changed cause or new
  operation. Task 06 aggregates identical repeats before bounded admission,
  flushes before recovery/Stop/level change/export and maintains separate
  repeat, truncation, rejection/eviction and write-failure counters. Preserve
  prior records; don't reinterpret historic duplicate-as-drop counts.
- Independent Minimal journal and existing session events remain available;
  Verbose export includes essential evidence without creating a second event
  per surface. Session artifacts with a documented recording purpose (e.g.
  receiver bytes, solution output) are not sources of app diagnostic fields.
  Optional logging cannot block UI actions, audio, storage close or raw RX.
- Notification workers suppress only evidence already admitted by the sink.
  Sink refusal preserves the typed incident and original time for retry on
  the next observation; it does not schedule another delivery or create a
  second failure. A recovered or superseded incident cannot be revived by
  a result from an earlier report.

## Privacy and implementation gaps

- `diagnostics/FailureDiagnostics.kt::failureDiagnosticAttributes` and
  `diagnostics/DiagnosticsRedaction.kt` are related existing safeguards, not
  sufficient input contracts. Baseline examples to replace at the source:
  Activity `runSessionTask` constructs exception text/stack detail;
  `runDiagnosticsAction` includes the exception message; Service
  `recordRuntimeDiagnostic` callers pass interpolated errors and NTRIP display
  URLs; `classifyStartError` infers the category from message text. Keep
  operator presentation separate. Do not use any of these strings as typed
  context, including from imported/third-party failures and earlier saved
  records. Audit the current serialized session-event and app-log paths
  separately; don't copy operational location data into diagnostics.
- Allow bounded, explicitly approved enums/counts/times and scoped ephemeral
  numeric IDs only. Exception class and bounded cause classes may survive
  null/cyclic chains; never persist message, stack, input field value, raw
  identifier/host/mountpoint, private path/URI, credential/secret reference,
  command/script, payload, coordinates, firmware version or rendered/custom
  speech. Debug and ZIP filenames follow the same rule. Task 05 planned
  `OperatorDiagnosticTest.untrustedInputNeverBecomesDetail` and
  `DiagnosticsRedactionTest`; include hostile canaries in Task 07 snapshots
  and U/B exported records. Do not write an error about a sink into that sink
  recursively; expose failed writes/admission/incomplete snapshot explicitly.
- Task 08 must also cover sources outside its initial file list:
  `ui/profiles/ReorderControls.kt`, `ui/profiles/ProfileListModels.kt`,
  `ui/common/StopRecordingConfirmation.kt`, `ui/diagnostics/AppDiagnosticsScreen.kt`,
  `ui/ntrip/StationRefresh.kt`, `ui/dashboard/HomeDashboard.kt`,
  `console/DeviceConsoleController.kt` and the Activity's non-composable
  preflight/maintenance/share helpers. Do not instrument trivial render
  functions instead of their validators or result owners. A cancellation or
  screen disposal may suppress display without suppressing a real completed
  failure; test callbacks accordingly.
- Task 09 also needs `recording/RecordingNotificationDelivery.kt`,
  `alarms/AlarmNotificationPublisher.kt`, `alarms/AlarmAudioPlayer.kt`,
  the speech/route result owners, and profile, permission and transfer evidence
  owners where checks currently happen only in UI. Explicit gaps include
  notification worker exceptions, permission/channel denial, source-specific
  mock/RTKLIB and partial writer faults, background DND/mute and battery
  detection, and pending essential proof/outcome coverage. Do not claim a
  platform delivery succeeded just because the queue accepted it.
- Other internal-only failures (e.g. `recording/CompactSessionExports.kt`
  background packing's logcat fallback, dashboard/receiver registration,
  silent provider probes) are not new operator warnings solely because a catch
  exists. Exercise their caller's exposed failure or document silent degradation
  in the background coverage tests. No validation, field/device testing,
  assurance binding or release qualification was performed for this inventory.
