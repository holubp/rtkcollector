# Traceability

This file maps Superpowers design history and existing docs to the formal
specification. Superpowers files remain useful rationale, but formal
requirements live under `docs/specification/`.

| Source | Formal spec destination | Notes |
| --- | --- | --- |
| [RC23 design](../superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md) and [plan](../superpowers/plans/2026-12-31-rc23-recovery-diagnostics-warnings.md) | Android runtime, UI, privacy and session artifacts | See [checkpoint 01 bindings](#rc23-checkpoint-01-draft-bindings). Design approval does not bind formal digests. |
| [Post-RC21 design](../superpowers/specs/2026-12-30-post-rc21-alarms-design.md), [Task 1 plan](../superpowers/plans/2026-12-30-post-rc21-alarms.md), [visual reference](../superpowers/specs/references/post-rc21-alarms.html) | ANDROID-ALARM-001..011, UI-DASH-006..008, ANDROID-DIAGNOSTICS-006 | Draft only. See bindings and pending approval below. |
| `docs/superpowers/specs/2026-11-01-recording-stop-confirmation-design.md`, `docs/superpowers/plans/2026-11-01-recording-stop-confirmation.md` | `ui-requirements.md` (`UI-STOP-001`), verification matrix | Approved two-phase configurable Stop confirmation, service-bound one-use authorization and essential origin evidence. |
| `docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md` | all formal specification files and assurance records | Reconcile the September framework with current RC10 without waivers or stale approvals; retain exact digest-matching approvals only. |
| `docs/superpowers/specs/2026-12-26-mock-gps-lifecycle-design.md`, `docs/superpowers/plans/2026-12-26-mock-gps-lifecycle.md` | `android-runtime.md`, `ui-requirements.md`, `verification-matrix.md` | The design and plan are source material. The owner separately approved the translated requirements and updated capability inventory. Mock GPS lifecycle and dashboard changes are implemented; consult the verification matrix for pending evidence. |
| `docs/superpowers/plans/2026-10-30-background-usb-recovery.md` | `android-runtime.md`, `verification-matrix.md` | Confirmed Stop/retry crash, service-owned USB consent, stale callback rejection and epoch-fenced recovery publication. |
| `docs/superpowers/specs/2026-10-29-recording-alarms-design.md`, `docs/superpowers/specs/2026-10-29-alarm-bluetooth-routing-design.md`, `docs/superpowers/plans/2026-10-30-muted-alarm-warning.md` | `android-runtime.md`, `verification-matrix.md` | Recording-isolated alarms, Bluetooth fallback, DND and confirmed-silence advisories. |
| `docs/superpowers/specs/2026-10-26-tiered-diagnostics-design.md`, `docs/superpowers/plans/2026-10-26-tiered-diagnostics.md` | `android-runtime.md`, `security-privacy.md`, `verification-matrix.md` | Minimal always-present lifecycle evidence, optional diagnostic tiers, retention limits and redaction. |
| `docs/sideload-signing.md`, `docs/superpowers/plans/2026-09-29-stable-sideload-signing.md` | `publication-readiness.md`, `verification-matrix.md` | Stable sideload signing, fail-closed publication and owner backup/update continuity checks. |
| `docs/workflows.md` | `workflows.md` | Workflow concepts, lifecycle and validation. |
| `docs/user-workflows.md` | `workflows.md`, `ui-requirements.md` | User workflow semantics and UI obligations. |
| `docs/session-format.md` | `session-artifacts.md`, `security-privacy.md` | Session artifact separation and secret redaction. |
| `docs/ntrip-and-corrections.md` | `functional-requirements.md`, `security-privacy.md` | Correction intake/routing, auth and secrets. |
| `docs/superpowers/specs/2026-09-23-ntrip-tls-design.md` | `security-privacy.md`, `publication-readiness.md`, `verification-matrix.md` | Historical design, superseded by RC4 for plaintext and unsafe TLS policy. |
| `docs/superpowers/plans/2026-09-23-ntrip-tls-completion.md` | `security-privacy.md`, `publication-readiness.md`, `verification-matrix.md` | Historical plan, superseded by RC4. |
| `docs/superpowers/plans/2026-09-25-ntrip-rc4.md` | `security-privacy.md`, `publication-readiness.md`, `ui-requirements.md`, `verification-matrix.md` | Current RC4 transport, migration, UI and release checklist. |
| `docs/android-background-operation.md` | `android-runtime.md` | Foreground-service and background recording requirements. |
| `docs/superpowers/specs/2026-06-08-integrated-v1-usability-and-um980-telemetry-design.md` | `receiver-behaviour.md`, `ui-requirements.md` | Dashboard, profiles and UM980 telemetry. |
| `docs/superpowers/plans/2026-06-11-um980-rtk-monitoring-and-editor-input.md` | `receiver-behaviour.md`, `verification-matrix.md` | RTK/PPP separation and UM980 monitoring. |
| `docs/superpowers/plans/2026-06-13-ublox-m8t-and-mock-provider.md` | `receiver-behaviour.md`, `verification-matrix.md` | M8T and mock-provider requirements. |
| `docs/superpowers/plans/2026-06-14-google-play-readiness.md` | `security-privacy.md`, `android-runtime.md`, `publication-readiness.md` | Publication, privacy and permission requirements. |
| `docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md` | `publication-readiness.md`, `verification-matrix.md` | Current-state review and execution gates for the Google Play readiness plan. |
| `docs/superpowers/plans/2026-06-16-base-workflow-coordinate-actions.md` | `workflows.md`, `ui-requirements.md` | Temporary-base coordinate actions. |
| `docs/superpowers/specs/2026-10-02-settings-profile-ownership-design.md`, `docs/superpowers/plans/2026-10-02-settings-profile-ownership.md` | `ui-requirements.md`, `workflows.md`, `android-runtime.md`, `security-privacy.md`, `verification-matrix.md` | Approved profile ownership, settings-set selection/dependency policies, service-owned live snapshots, recoverable migration and secret-binding authority. Requirements `UI-SETUP-009`, `UI-PROFILE-003`, `WF-SETTINGS-OWNERSHIP-001`, `WF-SETTINGS-DEPENDENCY-001`, `ANDROID-CONFIG-001`, `SEC-SECRETS-002` and `SEC-IMPORT-006` remain subject to implementation evidence review. |
| `docs/superpowers/plans/2026-06-17-formal-specification-system.md` | all formal specification files | Defines the formal spec tree and tracking rules. |

## RC20 Change Impact

Proposed against the [Actions baseline](https://github.com/holubp/rtkcollector/commit/5b05d255ec3351b65864cc85de0edbc942ff3fbd).
Sources: [recording and setup](../superpowers/specs/2026-12-27-m8t-recording-and-profile-order-design.md),
[switching](../superpowers/specs/2026-12-27-ntrip-switching-design.md) and
[T1-T22 with the independent review index](../superpowers/plans/2026-12-27-rc20.md#independent-plan-review-2026-12-27).
These are planned owners and acceptance cases, **not executed tests**.
The capability inventory covers existing files, not proposed class names.

| Scope and owner | Requirement revisions | Required evidence, including review cases |
| --- | --- | --- |
| RC20-1/3, T2 native bridge and solution mapper | WF-SOLUTION-001, WF-RTKLIB-001 | `utcOnceAndEnuAtFix`; two leap offsets, non-diagonal ENU, missing covariance |
| RC20-2/5, T3 display, mock and alarm consumers | WF-SOLUTION-001, ANDROID-MOCK-003/004 | `independentWinners`, `noBundleOnHuawei29`; A1 `rtklibOnlyAndAutoPublishWithoutDeviceFixAcrossReconnect` and T21 `switchUnderBackpressure` |
| T4-5 profile journal, writers and postprocessor | SEC-IMPORT-003, SESSION-RTKLIB-001, SESSION-UM980-REPLAY-001 | `preferencesAreAtomicAndPortable`, `publishOnlyOwnedFormats`; v1/v2/v3 and rollback |
| RC20-4, T6-7 file owners and finalization | ARCH-WRITER-002/003/004, ANDROID-ALARM-005, ANDROID-RECORDING-001 | `firstDirtyWriteSetsDeadline`, `openWriterDeadProducer`; B6 `stopDoesNotWaitForPosToCloseRaw`, `pendingCloseIsNotFinalized` |
| T8 service and session storage | ARCH-RAW-001/004, ARCH-CORR-001, SESSION-FILES-001 | `neverOpensObservations`; B1 `queuedReadCannotCrossSourceBoundary` and T17 replay byte comparison |
| T9 workflow validation, migrations and presets | WF-ROVER-RTKLIB-001, WF-BUILTIN-SETTINGS-001, WF-PROFILE-FILTER-001 | `m8tMatrixAndRepairTwice`; B5 `fullRefreshPreservesSameIdIntent` |
| RC20-ORDER, T10-11 order store and picker | UI-ORDER-001, SEC-IMPORT-003 | `visibleSlotsOnly`, `reorderDoesNotSelect`; A2 `failedSaveDoesNotForgetAnswer` plus T18 pending receipt |
| RC20-HOME, T12 dashboard | UI-DEVICE-001 | `titleAndControlsNeverOverlap`; pinned Home A, actual P30 Pro and accessibility |
| SW-SELECT, T13 setup authority | WF-SETTINGS-DEPENDENCY-001, UI-PROFILE-003, UI-SETUP-002 | `temporaryDoesNotCreateProfile`; fixed caster vs fixed source, restart and expiry |
| SW-CACHE, T14 client and credential store | ANDROID-DISCOVERY-002, SEC-NTRIP-OWNER-001 | `lastGoodTableWins`; A3 `rotatedOwnerNeverDialsStaleEndpoint` and T18 rollback |
| SW-LIVE, T15 RTCM verifier | ANDROID-CORRECTION-005, WF-ROVER-NTRIP-001 | `requiresCurrentObservation`; B3 `onlyAdmittedFramesSurviveProbe`, B4 `handshakeDoesNotFreezeRoverTime` |
| SW-REPLAY, T16-17 capture index and solver | SESSION-SEGMENTS-001/002, SESSION-UM980-REPLAY-001 | `boundaryLedgerSurvivesPackAndInterruption`, `matchesIndependentRunsAcrossMidnight`; B1-B3 `verifyPhysicalDialsAndProbeRanges`, `replayMatchesAdmittedBytes` |
| SW-LIVE, T18 service authority | ANDROID-CONFIG-001, ANDROID-CORRECTION-005, SEC-NTRIP-OWNER-001 | B2 `eachSocketOwnsOneGeneration`; B4/A2/A3 `rollbackAndStopHaveOneOwner` |
| SW-POS, T19 foreground UI | ANDROID-DISCOVERY-001, PLAY-PERM-001 | `roverFirstAndLocalOnly`; denial, mocked fixes, no egress or storage |
| SW-UI, T20 Compose and T21 rendering | UI-SWITCH-001 | `saveIsNotSwitch`, paired A screenshots, deliberate 3 dp negative control |

Unchanged constraints to retest: ARCH-RAW-002/003, ARCH-TX-001,
ARCH-WRITER-001, RX-UBLOX-M8T-001, RX-UBLOX-RTKLIB-001, WF-TEMPBASE-002,
WF-SETTINGS-OWNERSHIP-001, ANDROID-CAPTURE-001, ANDROID-SERVICE-001,
ANDROID-STORAGE-001, ANDROID-STATE-002, ANDROID-ALARM-001/003/004,
ANDROID-MOCK-001/002, ANDROID-CORRECTION-001..004, SESSION-META-001,
SESSION-NMEA-001, SESSION-RTCM-001, SESSION-ARCHIVE-004, UI-STOP-001,
UI-DASH-001/002/004/005/006, UI-SETUP-003/005/006/009, UI-PROFILE-001/002,
SEC-IMPORT-002/005/006, SEC-SECRETS-001/002 and SEC-NTRIP-TLS-001..003.
ANDROID-MOCK-002 stays informative. No new Android permission is granted
by this draft. T21 must update operator, privacy, session-format and Play
guidance with implementation. PLAY-DISCLOSURE-001 and the independent
PLAY-DATA-001 publication blocker remain in effect. T22 requires the final
independent audit and separate device evidence.
## Post-RC21 Draft Bindings

| Design slice | Requirement IDs | Expected evidence and owner |
| --- | --- | --- |
| Cause, live snapshot, defaults and migration | ANDROID-ALARM-001/002/010 | Alarm policy/evidence and settings/store, service integration; hosted fresh/stale fixes, solver progress, last writer, per-direction phase/recovery/attempt/wait, both flavors and legacy mute readiness; operator checks with both base modes. |
| Episode effects, timing, isolation and privacy | ANDROID-ALARM-003..009/011 | Alarm controller, dispatch, player/platform, UI and foreground service; hosted cancellation/priority/privacy/byte equality/failure injection, exact-source review, device checks including offline speech, watchdogs, lock-screen/watch, DND/mute and Bluetooth. |
| Home overlay | UI-DASH-006..008 | Home dashboard, error visibility, preferences and Advanced settings owners; hosted paired reference and Compose renders and numeric anchors, physical actions/insets/large text, independent scroll and pinned occurrence review. |
| Build identity | ANDROID-DIAGNOSTICS-006 | App Gradle and Advanced settings; hosted candidate APK/AAB contents and Copy allowlist, trusted signing preservation when authorized, installed UI/copy comparison. |

Neighboring clauses checked and retained: ARCH-RAW-001,
ANDROID-RECORDING-001, ANDROID-CONFIG-001, ANDROID-UPLOAD-001..005,
UI-DASH-001..005, UI-FIRMWARE-001, UI-UPLOAD-001/002,
SEC-DIAGNOSTICS-001 and PLAY-BUILD-001/002. The presentation move does not
change firmware suppression or upload telemetry; alarm settings are not
workflow patches, and no diagnostic, artifact, signing or CI gate is relaxed.

The capability map attaches new obligations to existing owners only. This
is future test/review scope, not a claim that those paths implement the draft.
The plan, design and visual target are classified as documentation; the
simulator provides comparison input, not runtime realization or a receipt.
Workflows and gate scripts retain their existing classifications and are
packaging/qualification evidence targets, not runtime mappings.

When product files arrive, add exact implementation mappings for the new
build-info reader, alarm defaults/tracker/evidence/cue/speech/editor,
warning settings/model/overlay and the integrating owners. Classify any
new tools/resources under the correct categories (including the identity
verifier and visual capture/comparison tools). Enroll actual hosted test,
manual and independent review artifacts against current digests; no approval
or receipt is carried forward by implication. Keep unrelated pending checks.

Approval checkpoint: present `human:holubp` with ANDROID-ALARM-001..011,
UI-DASH-006..008 and ANDROID-DIAGNOSTICS-006 (15 requirement digests) and the
single capability inventory digest. On an authorized GitHub-hosted run
for the exact draft, use `specification-review-context/review-context.json`
from Android CI, or run `python3 tools/specification/spec_check.py --root . --full --review-context`
on the hosted runner. Extract the listed IDs from `requirement_digests` and
`capability_inventory_digest` and retain the candidate SHA. Treat
`structural_findings` as blockers, not approvals. After an authorized
decision record only the exact bindings it covers; regenerate context for
final source mappings and obtain approval for any changed inventory as required.
The checker may compute `stale` for pre-draft receipts bound to old text or
sources and report missing receipts for new obligations. The draft keeps
`not-run` as the pending assessment and does not update receipt or semantic
review records to make qualification pass.

## RC23 Checkpoint 01 Draft Bindings

| Checkpoints | Requirement IDs | Planned implementation and exact-source evidence |
| --- | --- | --- |
| 02-04: warning controls and reset | UI-DASH-006..008, UI-SETUP-001 | `DashboardWarnings`, `DashboardWarningOverlay`, `AlarmWarningMapping`, `HomeDashboard`, `ProfileScreens`; `DashboardWarningsTest`, `WarningOverlayRenderTest`, `ReorderControlsTest`. Hosted browser reference and actual Compose/native PNG+JSON pairs under `rc23/<viewport>/<state>` from `tools/capture_alarm_reference.py` and `tools/compare_alarm_anchors.py`; exact-SHA visual report, retained RC20/RC22 comparisons, separate device gestures/blur. |
| 05-09: coverage, repeats, privacy and retention | ANDROID-DIAGNOSTICS-001/002/004/005, SEC-DIAGNOSTICS-001 | `DiagnosticPolicy`, `DiagnosticsRedaction`, `RuntimeDiagnostics`, `SessionDiagnostics`, `DiagnosticsStore`, `DiagnosticsZipExporter` and owning UI/service boundaries; `docs/diagnostic-coverage.md`, `OperatorDiagnosticTest`, `DiagnosticRepeatsTest`, `DiagnosticsRedactionTest`, `DiagnosticsStoreTest`, `DiagnosticsZipExporterTest`, `OperatorUiCoverageTest`, `BackgroundDiagnosticCoverageTest`. Hosted canaries, simultaneous faults and export during rotation; device sharing and level disclosure. |
| 10-13: USB rate and stream proof | ANDROID-USB-002..004, ANDROID-ALARM-001 | `CaptureRuntime`, `RecordingHealthMonitor`, `FirmwareProtocol`, `RecordingStartupOwner`, `RecordingForegroundService`; `ReceiverStreamPolicyTest`, `ReceiverVerificationTapTest`, `Um980LinkNegotiatorTest`, `ReceiverRecoveryTraceTest`, `RecordingServiceStateUsbRecoveryTest`. Generated stale/invalid, sparse, no-fix, early retry and one-session traces; separate real startup and powered reattach, u-blox and RTCM base evidence. |
| 14-15: receiver and position speech | ANDROID-ALARM-001..005/011 | `AlarmSettingsStore`, `RecordingAlarmEvidence`, `RecordingAlarmPolicy`, `RecordingAlarmController`, `AlarmCueQueue`, `AlarmEffectsRuntime`; hosted `AlarmSettingsStoreTest`, `AlarmSettingsRenderTest`, `RecordingAlarmPolicyTest`, `RecordingAlarmControllerTest`, `AlarmCueQueueTest`, `RecordingAlarmServiceTest`. Repeat detach with the same Ack before proof, fresh incident after proof, fake-clock grace and playback races, private phrase export exclusion and device offline audio checks. |
| 06/16: evidence lineage | ANDROID-DIAGNOSTICS-003/005, SESSION-FILES-001, ANDROID-ALARM-005/011 | `SessionDiagnostics`, `RecordingForegroundService`, `RecoveryTimeline` and player callbacks; `RecoveryTimelineTest`, `SessionDiagnosticsTest`, `SessionDiagnosticsIsolationTest` and `RecordingAlarmIsolationTest`. Verify stop/close events, independent loss counters, reconstruction and unknown timing. |
| 17: recording overhead | ANDROID-DIAGNOSTICS-001, ANDROID-ALARM-005, SESSION-FILES-001 | `DiagnosticCaptureLoadTest` and `tools/compare_diagnostic_load.py` in the required hosted `android.yml` Kotlin job; preserve exact-SHA samples under `app/build/reports/rc23-load/`, comparator result and isolation assertions. Host measurements are not hardware assertions. |

Retest without changing UI-STOP-001, UI-DEVICE-001, ANDROID-SERVICE-003,
ANDROID-CAPTURE-001, ANDROID-RECORDING-001, ANDROID-ALARM-006..010 and
ARCH-RAW-001..003: preserve Start/Stop ownership, UI presence vs proof,
fatal storage behavior, no-raw receipt accounting, independent RTKLIB,
mock, base and NTRIP behavior, and session-finalization semantics.
ANDROID-DIAGNOSTICS-006 and PLAY-BUILD-002 remain unchanged. The design and
plan are documentation only. Existing owner mappings are not realization
claims; when new product, asset and tool files land, classify/map exact
paths and enroll evidence on the resulting digests. Neither reference
inputs nor workflow scripts alone are passing receipts.

For approval, the 20 changed requirements are the three USB, six alarm,
five diagnostics, four UI, one security and one session ID above. On the
authorized exact draft SHA, use the Android workflow's
`specification-review-context/review-context.json` artifact or run
`python3 tools/specification/spec_check.py --root . --full --review-context`
on the GitHub-hosted runner. Verify run head SHA and
`observed_head_commit`. Extract `requirement_digests` for exactly the
20 IDs and `capability_inventory_digest`, inspect `structural_findings`,
then request those bindings from `human:holubp` together. Reject incomplete
or stale context. Existing approvals and receipts remain untouched; new
bindings require an explicit owner decision and actual applicable evidence.
