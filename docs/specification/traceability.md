# Traceability

This file maps Superpowers design history and existing docs to the formal
specification. Superpowers files remain useful rationale, but formal
requirements live under `docs/specification/`.

| Source | Formal spec destination | Notes |
| --- | --- | --- |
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
