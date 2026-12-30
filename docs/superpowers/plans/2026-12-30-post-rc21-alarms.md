# Post-RC21 Alarms, Monitoring and Build Identity Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Identify the installed build, distinguish eight independent alarm types, speak incidents and recoveries in order and keep the monitoring viewport still as warnings change.

**Architecture:** The foreground service produces bounded typed evidence. A single policy owner tracks incidents and issues revocable notification and audio work to isolated workers; Compose only renders rows and sends targeted actions. The release packaging job stamps an allowlisted build record independently of recording.

**Tech Stack:** Kotlin/JVM, Android API 26+, Compose Material 3, Android TextToSpeech, existing Media3 and audio routing, JUnit/Robolectric, Python, Gradle and GitHub Actions.

**Spec:** [Approved design at d0883b1](../specs/2026-12-30-post-rc21-alarms-design.md) and [interactive visual target](../specs/references/post-rc21-alarms.html). Read both before execution. Design approval is not approval of formal digests, code, integration or publication.

## Global Constraints

- Baseline `v1.0-RC21` (`a5dc3a4`). Begin from the design + plan commits, not a stale local `main`. Reconcile later changes before editing. Only authorized development-branch pushes; never promote automatically.
- Automated checks and builds **only on GitHub-hosted Actions**. Host JDK 21, bytecode 17; preserve both distributions, SDK floor 26, both ARM ABIs, IDE aliases, native pin, stable signing, security, assurance and visual gates. No local Gradle, tests, emulator, Codespaces, private captures or secrets.
- Preserve byte-exact RX and separate TX/correction artifacts. Observe after append or approved receipt accounting only. Never block capture, commands, solver, routing, service control or shutdown on alarm work, UI, Binder, storage or audio. Do not retain writers. No changes to retry, safety, GGA, positioning, mock, USB recovery or recording behavior.
- Exact eight labels, warning/recovery strings and priorities: [design table](../specs/2026-12-30-post-rc21-alarms-design.md#menu--alarms). No network synthesis, arbitrary error text, DND/volume overrides or unbounded retries. Use session monotonic time, not UTC, for alarms.
- Same behavior in both distributions; preserve locks, Stop confirmation, fixed controls, both themes, large text and keyboard editing. No release number reserved or bumped here.

## Review Focus

1. **Network flaps and late callbacks after an in-place login change:** Ack survives retries, stale evidence cannot clear a different mountpoint (Tasks 4-5).
2. **Last solution writer dies at the same time as the solver:** one latched warning, never two announcements or a false recovery (Task 6).
3. **Two Ack taps in one service tick and notification actions from yesterday:** only the intended incidents go quiet (Tasks 7-8).
4. **TTS completes after Stop or a Bluetooth change during a preview:** no late sound, lost first/last tone, duplicate playback or writer retention (Tasks 9-11, 15).
5. **Last card visible, keyboard or system insets change while warnings arrive:** dashboard and warning history keep their separate anchors (Tasks 13-14).

---

## Execution and checkpoints

Checkpoint: **1/16** tasks complete. The owner approved the formal contract and draft capability map. [Hosted run 52725503517](https://github.com/holubp/rtkcollector/actions/runs/52725503517) at `df4ee91` reported no structural findings in its review context. Full qualification is still pending. A RED or GREEN label in an unchecked step identifies an expected result.

One ordered checklist, three reviewable slices: **build identity** (2), **incident management and playback** (3-12), **monitoring** (13-14). Task 1 gates product work. Task 2 is behaviorally independent of 3-12, but serialize workflow edits in 2, 3 and 14; 13 consumes 8 and 12; 14 consumes 13; 15-16 qualify the combined candidate. One writer for shared files. Do not run competing edits to the service, alarm models or CI YAML.

Paths below are relative to the repository unless prefixed:

| Prefix | Directory and responsibility |
| --- | --- |
| A / AT | `app/src/main/kotlin/org/rtkcollector/app/alarms/` / `app/src/test/kotlin/org/rtkcollector/app/alarms/`: pure policy, controller, stores and effects |
| R / RT | `app/src/main/kotlin/org/rtkcollector/app/recording/` / `app/src/test/kotlin/org/rtkcollector/app/recording/`: service owners and integration |
| U / UT | `app/src/main/kotlin/org/rtkcollector/app/ui/` / `app/src/test/kotlin/org/rtkcollector/app/ui/`: screen contracts, controls and renders |
| C / CT | `core/correction/src/main/kotlin/org/rtkcollector/core/correction/` / `core/correction/src/test/kotlin/org/rtkcollector/core/correction/`: transfer evidence only |
| S | `docs/specification/`: formal requirements and traceability |

Use this file as the execution ledger. At every checkpoint mark the completed steps, record the test name, commit, run URL, result, remaining blocker and next unchecked step beside the task. Record results for earlier SHAs as historical, not proof for a new one. Keep [plan status](../plan-status.md) in sync. On resume compare the ledger to Git, worktrees, Actions runs and changed files; do not redo verified work without a reason.

### Hosted cycle for every RED and GREEN below

Use `git status --short --branch`, `git diff --check` and `git check-ignore -v -- <new test path>` (no match expected). Stage only the task files, review `git diff --cached`, commit by those explicit paths, then push the checkpoint to the authorized `codex/**` branch. RED is a **test-only commit**; GREEN is its **implementation commit**. The commands below run on the controller only to publish and inspect Actions, never to run tests. Use the actual printed SHA, matching run ID and a fresh destination in place of bracketed parameters:

```sh
git push -u origin HEAD
git rev-parse HEAD
gh run list --workflow android.yml --commit <printed-sha> --event push
gh run watch <matching-run-id> --exit-status
gh run view <matching-run-id> --json headSha,jobs,conclusion,url
gh run download <matching-run-id> -n android-test-reports -D <unique-report-directory>
```

- **RED:** verify the named test failed for the expected reason in the matching report/log, not infrastructure. For an entirely new interface the precise unresolved new symbol may be the first RED; get a behavioral failing assertion with a minimal compiling shell before filling in logic. Never treat an unrelated compile error as proof.
- **GREEN:** require actual execution of every named test, zero failed/skipped target cases and no new regression. Inspect both app variants and the affected core suites. On Actions `sh "$RUNNER_TEMP/scripts/pre_push_check.sh" android` and `sh gradlew :app:testGooglePlayDebugUnitTest :app:testSideloadDebugUnitTest :app:compileGooglePlayDebugKotlin :app:compileSideloadDebugKotlin --no-parallel` cover app tests. Assurance runs `sh "$RUNNER_TEMP/scripts/pre_push_check.sh" assurance` and `python3 tools/specification/spec_check.py --root . --full --summary-json`. Missing targeted reports are not a pass.
- For any GREEN, stage the listed production and test files and commit with the message in the task before pushing; checkpoint repairs separately. A task GREEN is not promotion. Record pending digest/semantic-review findings separately; keep every gate enabled. Batch compatible tests into one hosted run per color only when their evidence stays attributable. Diagnose runner failures before retry. No tag, signing dispatch, merge or release in this plan.

### Task 1: Bind the formal contract

**Files:** S:`android-runtime.md`, `ui-requirements.md`, `publication-readiness.md`, `security-privacy.md`, `source-ledger.md`, `traceability.md`, `verification-matrix.md`, `capability-map.json`, `requirement-approvals.json`, `evidence-receipts.json`. Review S:`functional-requirements.md` and `approval-policy.json`; do not change governance.

**Interfaces:** approved design -> exact normative digests, owner decision and mapped evidence obligations. This is a documentation gate, not a Kotlin cycle.

- [x] Reconcile ANDROID-ALARM-001..009 with the table, recovery, deadlines and effective settings. Assign ANDROID-ALARM-010 to directional evidence and -011 to offline speech, cancellation and privacy. Update UI-DASH-006/007 for placement, hidden vs acknowledged, recall and persistent exceptions. Add UI-DASH-008 for the height/anchor contract and ANDROID-DIAGNOSTICS-006 for App information.
- [x] Cross-check ARCH-RAW-001, ANDROID-RECORDING-001, ANDROID-CONFIG-001, ANDROID-UPLOAD-001..005, UI-DASH-001..005, UI-FIRMWARE-001, UI-UPLOAD-001/002, SEC-DIAGNOSTICS-001 and PLAY-BUILD-001/002. Keep intact protections; revise only contradictory text, record provenance, expected auto/manual/review evidence and map all changed paths including the visual reference.
- [x] Commit by path as `docs: define post-RC21 alarm and build evidence contracts`. Use the hosted assurance output and `specification-review-context` artifact to identify stale/missing bindings. No manufactured receipts or automatic approval carry-forward.
- [x] Present the exact changed requirement and capability inventory digests in one batch to `human:holubp`. Record only authorized decisions, keep missing evidence Needs review, and confirm the hosted checker recognizes the bindings. Stop before product work without approval. Rebind a changed final inventory only with applicable authorization.

#### Task 1 checkpoint: contract approved

Decision: `2026-12-30-post-rc21-alarm-contracts`, approved by `human:holubp`
against draft `e6d64c9`. The same response authorized the GitHub RC22 release
goal, superseding the initial publication limit once all promotion, review
and signing gates are satisfied. It did not authorize a Play upload.
These are the changed normative digests and the draft capability inventory.
Computed with the repository's parser and canonical digest routines; this
is identity extraction, not checker qualification. Implementation paths
added later must be mapped and the final inventory bound to an authorized
decision. Unexecuted evidence stays Needs review.

| Scope | Exact digest |
| --- | --- |
| ANDROID-ALARM-001 | `sha256:8edfae3093582ffedced184f99d94b34a905570fcb05973761b1252c1a5a80e9` |
| ANDROID-ALARM-002 | `sha256:2e1525f7e9d046d1e8d7e7a495c4d845f7a65d9c41a519e133d2b60ff9abbc10` |
| ANDROID-ALARM-003 | `sha256:c62b2e96a5541e68209085409799c92734dda159dc64c6b0ed975c6ef16e4b84` |
| ANDROID-ALARM-004 | `sha256:656dc86fd7f66adcb65e05177aa267e77262707010ea64803fd8f2ab447db481` |
| ANDROID-ALARM-005 | `sha256:4fb20d61a0e1a73ec8b733bd769494a0127c663f995fdaa5100d77272fb055d9` |
| ANDROID-ALARM-006 | `sha256:77d99a4587fd218c2b3c08b9c23013953ef10c66908bdef5857ed7c22a084d52` |
| ANDROID-ALARM-007 | `sha256:30c5b65d06855b8d395004d6d5c8f9b115197c774e3342b2b0cba4337531b0db` |
| ANDROID-ALARM-008 | `sha256:4dbc32795d665653ff5e53a3755c91110855fd732cb6d642b35729aed78f0cae` |
| ANDROID-ALARM-009 | `sha256:d63cf2e41a73d66ae5cfc470226fd7e41d64ae79242cf2f91006dc4d7164dfaa` |
| ANDROID-ALARM-010 | `sha256:12ce2826825008ddcaa415ad79e172a1d8cd6d55406008afcec7446f1d237445` |
| ANDROID-ALARM-011 | `sha256:9cda66201db2f753855f648c82aed721c011c21992681dc654abeb2d38261943` |
| ANDROID-DIAGNOSTICS-006 | `sha256:8c74e13fbf38f6c3f652971cede00cce797f7aeaf0b013fcbc72627dbd93e56a` |
| Capability inventory | `sha256:2e40403139f4953f38e321127f8149d4cda184ad3b137c3687819f05795b63c6` |
| UI-DASH-006 | `sha256:57c49510808ae236b160a5618183171449cf41da09d3de571c68c504b4bf8fe8` |
| UI-DASH-007 | `sha256:7409d7a67348790144211fea67a4276cff312fc6eea0a2c2d41bacb8e2ed07fe` |
| UI-DASH-008 | `sha256:b51212ced08e428417ffed8e442494cf94dcfd93712632fff3fa222b97fd5103` |

### Task 2: Immutable build information

**Files:** modify `app/build.gradle.kts`, `.github/workflows/android.yml`, `.github/workflows/release-debug-apk.yml`, `scripts/pre_push_check.sh`, U:`diagnostics/AppDiagnosticsScreen.kt`; create `tools/verify_build_identity.py`, `tools/test_verify_build_identity.py`, U:`diagnostics/AppBuildInfo.kt`, UT:`diagnostics/AppBuildInfoTest.kt`.

**Interfaces:** validated packaging environment `RTK_BUILD_LABEL`, `RTK_BUILD_SHA`, `RTK_BUILD_UTC` -> generated `assets/rtk-build.json` with label, revision and UTC; `AppBuildInfo.read(context: Context): AppBuildInfo`, `copyText(): String` add installed version code and distribution from BuildConfig. No network or broad diagnostics access.

- [ ] RED tests: `sameVersionCodeDistinctLabels` checks `assertEquals(listOf("1.0-RC19", "1.0-RC20"), builds.map { it.label })` with both version codes set to 20; `copyIsAllowlisted` expects exactly label, code, UTC, short revision and distribution. Test absent metadata in development, malformed UTC/SHA, unexpected tag and incorrect APK/AAB contents. Add the Python suite to the required assurance set.
- [ ] Confirm RED using hosted cycle: missing/incorrect metadata, not missing SDK.
- [ ] Add a cache-input-aware generated asset per variant. Stamp UTC once immediately before final packaging; use checked-out source SHA, not workflow-dispatch SHA. Strip only the validated leading `v` for releases. Untagged qualification and development use an explicit development identity; retain honest unknowns outside packaging. Verify both flavors, including Google Play bundle generation. Never infer an RC from version code, relax the dispatch allowlist, change historic tag behavior or silently restamp at signing.
- [ ] Render App information and Copy in Advanced settings. Verify `assets/rtk-build.json` in APK and `base/assets/rtk-build.json` in AAB against packaging inputs before handoff; ensure signed output preserves it in the trusted signing workflow without running candidate code with secrets. Test with synthetic ZIP fixtures and unsigned CI outputs; preserve historic releases predating this feature.
- [ ] GREEN: `feat: show verified candidate identity in Advanced settings`. Require both suites and both `release-variant` jobs. Evidence from a real signed release remains pending until separately authorized.

### Task 3: Migrate category preferences and project effective settings

**Files:** modify `tools/generate_alarm_sounds.py`, `tools/test_generate_alarm_sounds.py`, `.github/workflows/android.yml`, A:`AlarmModels.kt`, `AlarmSettingsStore.kt`, `AlarmNotificationPublisher.kt`, `AlarmAudioPlayer.kt`, U:`alarms/AlarmSettingsUiModel.kt`; create A:`AlarmDefaults.kt`; extend AT:`AlarmSettingsStoreTest.kt`, `AlarmSettingsUiModelTest.kt`. Add `app/src/main/res/raw/alarm_double_low.wav` and `app/src/main/res/raw/alarm_double_medium.wav`.

**Interfaces:** preserve the original three enum IDs and notification mappings. Append `RTKLIB_FAILED`, `DOWNLOAD_START_FAILED`, `DOWNLOAD_INTERRUPTED`, `UPLOAD_START_FAILED`, `UPLOAD_INTERRUPTED`. Add `AlarmCategorySettings` fields `repeat, speech, speakOnRecovery: Boolean`, `warningText, recoveryText: String`, `delaySeconds: Int?`. `AlarmSettingsSnapshot.effective(mode: SessionMode): AlarmSettingsSnapshot` is a pure projection, never saved over user choices. Retain the three constructor arguments for existing category settings callers; migrate exhaustive `when` expressions in the same commit.

- [ ] RED: `factoryMatrix` compares the eight ordered rows and exact phrase pairs against independent literals from the design, not production defaults. `legacyMutedUpgradeTwice` checks `assertEquals(firstRead, secondRead)` and expects five split categories to inherit visual/acoustic flags, no surprise speech for mutes, no reset of old sounds, position delay or Bluetooth. `temporaryAndFixedDoNotMutateRover` covers both base modes. `legacyMuteWhileStoreLoads` must observe zero premature tones or speech before the persisted snapshot is ready.
- [ ] Confirm RED: three rows instead of eight, or missing fields, in hosted tests.
- [ ] Define explicit priority independent of enum ordinal. Set visual, sound, speech and recovery on; Repeat for the first three only. Keep the existing position delay as single source (5 s, 1-60); directional delays 30/15 s initial/established, shared stable 10 s, all network fields 1-120. Add global voice ID, rate 1.0 (0.5-2.0 step 0.1), Bluetooth off, disable base speech on and base beeps off. Project only for `TEMPORARY_BASE_PREPARATION` and `FIXED_BASE`. Retain old category IDs/ordinals; make exhaustive branches compile.
- [ ] Add `DOUBLE_LOW` (440 Hz) and `DOUBLE_MEDIUM` (660 Hz) double-pulse clips to the existing deterministic 22,050 Hz generator and `builtinUri`. Generate both on the hosted assurance runner into a temporary directory, not the checkout; archive those two outputs, retrieve them for the tracked resource commit and compare their bundled bytes in the required Python tests. Verify two 180 ms pulses and the existing pause. Keep the original single and triple files byte-identical.
- [ ] Version the private `rtkcollector-alarms` snapshot. Perform a serialized one-time legacy upgrade off capture threads, validate each field independently, preserve sound URI restrictions and private text, never expand backup/session schemas. Reject invalid rate values and recover malformed fields without erasing others. Carry state through startup; do not emit provisional enabled outputs before the service's existing settings-ready gate.
- [ ] GREEN: `feat: migrate eight independent alarm preferences`; verify old and new fixtures in both distributions.

### Task 4: Directional NTRIP state machine

**Files:** create A:`NtripAlarmTracker.kt`, AT:`NtripAlarmTrackerTest.kt`. No sockets, clocks or Android services in this class.

**Interfaces:** `NtripAlarmTracker(direction: TransferDirection)` per session and direction (DOWNLOAD/UPLOAD). `accept(event: TransferEvidence, settings: AlarmSettingsSnapshot): List<TransferChange>` and `tick(nowMs: Long, settings: AlarmSettingsSnapshot): List<TransferChange>`. Evidence has logical source generation, attempt, elapsed ms, kind (enable, retry, payload, disconnect, rejection, wait, eligible, retire) and a typed reason, never credentials. Changes expose `category: AlarmCategory` and identify source, phase and Raise, Pause, ResumeRepeats, Recover or Retire.

- [ ] RED `initialThenInterrupted`: enable at 0, no alarm at 29,999 ms, initial at 30,000. Payload at 31 s, failure at 39, fresh continuous data at 41..51: clear initial only at 51; no new alarm through 65,999 ms, interrupted at 66 s. Mirror upload. Test 1/120 s bounds and immediate definitive auth/TLS/nonretryable denial in each phase. Exercise the following assertion pattern with per-direction test fixtures:

```kotlin
assertTrue(tracker.tick(29_999L, defaults).isEmpty())
assertEquals(initialCategory, tracker.tick(30_000L, defaults).single().category)
assertTrue(tracker.tick(30_001L, defaults).isEmpty())
```

- [ ] Verify hosted RED; a successful TCP handshake is not a payload.
- [ ] Track first success, last positive progress, explicit failure, wait and stable window per direction. Never-flowed and established are mutually exclusive. Recovery requires fresh progress at/after the interval without a stale gap or failed attempt. Exclude wait time. Re-arm pending timers after waits, retain raised IDs through flaps, resume only eligible repeats after grace. Replacement retires silently. No recovery on ordinary first success.
- [ ] GREEN: `feat: track directional transfer incidents and stable recovery`. Include `staleAttemptCannotHeal`, `singlePayloadDoesNotProveStability` and `independentDirections`.

### Task 5: Feed authoritative transfer events

**Files:** modify C:`NtripCasterUploadController.kt`, R:`RecordingForegroundService.kt`, `CorrectionHandover.kt`, A:`RecordingAlarmEvidence.kt`, `AlarmModels.kt`, `RecordingAlarmController.kt`, `RecordingAlarmPolicy.kt`; create R:`TransferAlarmEvidence.kt` and RT:`TransferAlarmEvidenceTest.kt`; extend CT:`NtripCasterUploadControllerTest.kt`, RT:`CorrectionHandoverDialTest.kt`, `RecordingAlarmServiceTest.kt`.

**Interfaces:** C publishes `UploadProgress(attempt: Long, kind: UploadProgressKind)` to an optional nonblocking observer (eligible, dialing, flushed, waiting, rejection, outage, retired). R maps to Task 4's events. Add typed hints at the transfer owner when a route is explicitly waiting, never infer missing prerequisites from localized text. `AlarmCommand.Transfer(generation: Long, event: TransferEvidence)` is consumed by the existing policy owner. Give every new command an elapsed time and bounded mailbox policy.

- [ ] RED `uploadProofFollowsFlush` rejects queued bytes, handshake, failed write/flush and watchdog waits as proof; `downloadProofIsNotUsbTx` accepts current-generation corrections despite subsequent receiver TX error. Test a failed candidate probe, successful replacement, retry with new credentials, retired callbacks and relative ordering before/after commit.
- [ ] Verify RED in correction and app suites: RC21 incorrectly uses the shared corrections cause or UI snapshot.
- [ ] Feed download activation and typed rejection before `LatestNtripStatusDelivery` conflation, progress after current ingress acceptance in `routeCorrectionBytes`, and intentional retirement at accepted source changes only. Never count GGA, probe traffic, cached counters or unrelated TX. Keep receiver TX/protocol failures as separate actionable local diagnostics. Do not send new GGA or probe a caster.
- [ ] Observe upload when eligible data starts, on actual successful write **and flush** and at typed failures/waits in the worker. Use monotonic receipt times in the app. No data capture, network or blocking observer work; isolate observer exceptions. Preserve watchdog, retry and safety logic verbatim. Replace polling-based CORRECTIONS/UPLOAD alarm raises and clears, not their ordinary status UI.
- [ ] Distinguish logical selection from physical dial IDs. New source, host, port or mountpoint retires; reconnect or same-endpoint auth/transport refresh preserves Ack. Stored edits alone do nothing. Ignore late source/attempt events. Keep rejection, wait, generation changes and gap boundaries even if progress is coalesced; never fabricate continuous recovery across a lost boundary. Fail conservatively on overflow.
- [ ] GREEN: `feat: derive NTRIP alarms from accepted transfers`. `ackWaitRetry` retains Ack during USB wait; `ggaWaitVersusIndependentOutage` suppresses only known prerequisite silence, not independent network failure.

### Task 6: Separate receiver, positioning, processing and recording causes

**Files:** modify A:`RecordingAlarmEvidence.kt`, `RecordingAlarmPolicy.kt`, `AlarmModels.kt`, R:`RecordingForegroundService.kt`; consume R:`SolutionRecordingHealth.kt`; extend AT:`RecordingAlarmEvidenceTest.kt`, `RecordingAlarmPolicyTest.kt`, RT:`SolutionRecordingHealthTest.kt`, `RecordingAlarmServiceTest.kt`.

**Interfaces:** `AlarmCommand.Begin` gains `mode: SessionMode` from `sessionModeFrom` on validated Start. `SolverAlarmEvidence.observe(workerId: Long, snapshot: RtklibEngineSnapshot, lastPathLost: Boolean): SolverTransition` returns NONE, FAILED, RESUMED or SUBSUMED. Use Task 3's effective settings throughout, including terminal delivery.

- [ ] RED `noPositionAtStart`, `receiverRecoveryStartsFreshGrace`, `workerRunningIsNotProgress`, `solverAndLastWriterFailOnce`: assert no false position alarm on acquisition or valid downgrade, independent outages remain visible, and one permanent saving latch with no solver echo. A stale worker snapshot must not clear failure.
- [ ] Verify hosted RED for the current shared failure bucket and state-only recovery.
- [ ] Keep qualified post-reopen RX and existing stall thresholds. Track fresh selected engine evidence only. Preserve existing independent incidents, delay derivative position loss while receiver is missing and restart grace at qualified return; suppress only proven dependent transfer waits. No mock/phone or dashboard tick evidence.
- [ ] Assess output viability before publishing solver failure, for raw and solution-only modes. Trigger RTKLIB only on enabled worker failure/unexpected exit. Require fresh decoded rover progress or new solution epoch on the current running worker since failure; baseline replacements separately. Keep partial file diagnostics and latch `Recording failed: no positions are being saved` on last permanent solution loss until confirmed Stop. No raw fallback, fresh-fix clear, or accidental solver activation.
- [ ] GREEN: `fix: distinguish solver, receiver and recorder failures`. Assert terminal escalation supersedes Ack; normal Stop with late close failure records the integrity problem without new sound.

### Task 7: Episode identity, Ack and bounded audio intents

**Files:** modify A:`AlarmModels.kt`, `RecordingAlarmPolicy.kt`, `RecordingAlarmController.kt`, `AlarmEffectDispatcher.kt`; create A:`AlarmCueQueue.kt`, AT:`AlarmCueQueueTest.kt`; extend AT:`RecordingAlarmControllerTest.kt`, `RecordingAlarmPolicyTest.kt`, `AlarmEffectDispatcherTest.kt`.

**Interfaces:** keep `AlarmEpisodeId(generation, cause, revision)` unique across source replacements. Add source-generation binding to transfer incidents. `AlarmCueId(episode: AlarmEpisodeId, phase: CuePhase)` identifies FIRST_SOUND, WARNING, RECOVERY or REPEAT. `AlarmCueQueue.reconcile(state: AlarmDesiredState): Unit`, `next(nowMs: Long): AlarmCueId?`, `complete(id: AlarmCueId, attempt: Long, played: Boolean): Unit`. `AlarmCueQueue.claim(id: AlarmCueId): Long?` atomically marks an eligible cue in-flight and supplies its attempt token. Commands and callbacks carry generation and this token; recovery eligibility is retained independently of the visible row.

- [ ] RED `ackTwoEpisodesOneTick`, `blockedNotificationKeepsBothOneShots`, `sameCategoryNewEpisodeRejectsOldAck`: expect exactly the named IDs affected and every still-relevant onset retained. Test a recovered episode followed by the same fault before recovery speech.
- [ ] Confirm RED in hosted controller/effect tests. RC21 coalesces Ack by category and renders a single audio selection.
- [ ] Union valid targeted IDs within the bounded pending Ack command. Never acknowledge by label or category. Preserve terminal/Stop priority and explicit detach boundaries under saturation. Keep the 32-cause bound; prune superseded intents, with at most one initial sequence and one eligible recovery per live cause. Do not append tick events to an unbounded queue.
- [ ] Publish immutable active rows including acknowledged/waiting status and revocable pending cues. Keep independent notification and audio lanes. Carry pending work until consumed or invalidated, not just the latest winning sound. Reconcile delivered warning/acknowledged IDs with health so a recovery is spoken once only for a spoken or acknowledged episode; suppress normal first success and source retirement. Invalidate stale attempts by generation, cause revision and playback token even after row removal.
- [ ] GREEN: `feat: retain targeted acknowledgements and bounded alarm cues`; verify invalidation despite delayed workers and concurrent updates.

### Task 8: Episode-scoped Home and Android notification actions

**Files:** modify A:`AlarmModels.kt`, `AlarmNotificationPublisher.kt`, `AlarmStateBroadcaster.kt`, R:`RecordingForegroundService.kt`, U:`MainActivity.kt`, `alarms/AlarmUiState.kt`. Extend AT:`AlarmPlatformTest.kt`, `AlarmStateBroadcasterTest.kt`, `AlarmUiStateTest.kt` and RT:`RecordingAlarmServiceTest.kt`.

**Interfaces:** Shared model in A:`AlarmModels.kt`: `AlarmRow(token: String, category: AlarmCategory, detail: String, acknowledged: Boolean, waiting: Boolean, terminal: Boolean)`. Broadcast one bounded, redacted rows snapshot with generation and monotonic presentation revision. `AlarmUiState.accept(next: AlarmUiState): AlarmUiState` rejects stale snapshots. `acknowledge(generation: Long, token: String)` sends one validated ID.

- [ ] RED `ackDownloadLeavesReceiverAudible`, `stalePendingIntentCannotCancelReplacement`, `deniedNotificationsStillShowHome` and `sameGenerationOlderRevisionIgnored`. Include re-entry/state replay and distinct channels/IDs for all eight without changing the prior three channel IDs.
- [ ] Confirm RED: the current Home action targets the full token list.
- [ ] Use the same typed payload for live broadcasts and initial replay, including the service state intent path. Increment presentation revision for delivery-only changes too. Validate generation, current row revision and token at the service. Remove blanket Ack; target one incident from Home or its immutable explicit notification action. Keep acknowledged state visible on Home, suppress re-alerting and remove resolved notifications. Keep terminal Stop separate. Preserve quiet recorder status and last-output latch.
- [ ] Use static private-safe messages/icons with no channel audio. No exception, phrase, URI, location or credential content in public notifications, diagnostics or broadcast identifiers. Missing permission or broken notification service cannot suppress audio. Retain the current Home container until Task 14.
- [ ] GREEN: `fix: acknowledge exactly one incident from Home or notification`; verify lock/watch eligibility separately from physical delivery.

### Task 9: Make every sound one controllable pattern

**Files:** modify A:`AlarmAudioPlayer.kt`, `AlarmClipPlayback.kt`, `Media3AlarmClip.kt`, `AlarmPlaybackProgress.kt`, `AlarmAudioReporting.kt`; extend AT:`AlarmClipOwnerTest.kt`, `AlarmPlaybackProgressTest.kt`, `AlarmRoutingPolicyTest.kt`, `AlarmNativeBoundaryTest.kt`.

**Interfaces:** `AlarmClipOwner` owns at most one clip. `ClipRequest(uri: Uri, preferBluetooth: Boolean, builtIn: Boolean, attempt: Long)` -> `AlarmClipPlayback.play()`, `poll(now: Long): AlarmClipStatus`, `stop()`. Report completion or failure once per attempt, not auto-replay.

- [ ] RED `completePatternDoesNotLoop`, `systemClipEndsOnce`, `disconnectBeforeFirstFrame`, `disconnectAfterEndCannotReplay`, `cancelDuringPreparation` and `invalidCustomSoundUsesCategoryDefault`. Check first and last pulses, stale route callbacks, unavailable speakers and no device change when Bluetooth preference is off.
- [ ] Verify RED: current player contains its own loop; a one-shot must not restart on a later tick.
- [ ] Separate one-clip delivery from scheduling, using the existing controlled player and non-network data sources for resource, approved content and private speech files. Preserve source, route, preparation, playback and drain order. With Bluetooth off retain normal OS routing; with it on, confirm actual route, fall back immediately to speaker and remember rejected devices until a real change. Do not equate preference with success. Avoid double pauses for bundled sounds. Resolve failed custom clips via the category's default, including both double patterns; never substitute a beep for a failed speech-only request. Preserve bounded focus/release behavior. Keep the existing repeat policy as a caller until Task 11.
- [ ] GREEN: `refactor: play one bounded verified alarm clip at a time`; require routing, media, native ownership and completion tests to pass, not relaxed first/last pulse assertions.

### Task 10: Offline speech rendering

**Files:** create A:`AlarmSpeechRenderer.kt`, `AndroidAlarmSpeech.kt`, AT:`AlarmSpeechRendererTest.kt`; modify `app/src/main/AndroidManifest.xml`, `tools/test_alarm_manifest.py`; extend AT:`AlarmPlatformTest.kt`.

**Interfaces:** `OfflineVoice(id: String, localeTag: String, label: String)` identifies engine and voice. `AlarmSpeechRenderer.voices(deliver: (List<OfflineVoice>) -> Unit)`, `prepare(attempt: Long, text: String, voiceId: String?, rate: Float, done: (SpeechResult) -> Unit)`, `cancel(attempt: Long)` and `close()` are nonblocking. Result is an owned, disposable private clip or a typed unavailable/failed result.

- [ ] RED fake engine: `networkAndUninstalledVoicesExcluded`, `removedVoiceUsesOnlyCompatibleOfflineDefault`, `blockedInitDoesNotBlockTone`, `lateFileAfterCancelDisposed`, `callbackFromOldAttemptIgnored`. Verify query declaration only, unchanged permissions and no spoken text in log, extra, exception, artifact name or exported settings.
- [ ] Verify RED in hosted Android and Python assurance tests.
- [ ] Declare only the [TTS service intent query](https://developer.android.com/reference/android/speech/tts/TextToSpeech). Filter [Voice](https://developer.android.com/reference/android/speech/tts/Voice) by local installation, no network requirement and compatible locale; verify the selected voice before passing text. No installs, engine fallback to online voices or direct `speak`. Show missing saved voice even if using a compatible local default. Prefer app language for a new selection.
- [ ] On a bounded worker use asynchronous `synthesizeToFile` with unique IDs, private disposable audio and progress listener, never on a service or player loop. One active synthesis, one replaceable pending request, independent 3 s readiness deadline; fail closed on rejection, timeout, invalid file or oversized result (4 MiB cap). Ignore late results, dispose even on failure, prune abandoned files only in the dedicated cache. Do not wait on engine teardown or create more workers after a hang.
- [ ] GREEN: `feat: render offline alarm speech with cancellation and private cleanup`. Verify default phrase lengths at 0.5x and no device-specific voice assumed in CI.

### Task 11: Integrate beep-first scheduling and foreground lifetime

**Files:** modify A:`AlarmCueQueue.kt`, `RecordingAlarmController.kt`, `RecordingAlarmPolicy.kt`, `AlarmAudioPlayer.kt`, `AlarmAudioPolicy.kt`, `AlarmEffectsRuntime.kt`, `AlarmPlaybackDeadline.kt`, `AlarmForegroundPolicy.kt`, `AlarmAudioReporting.kt`, `AlarmModels.kt`, R:`RecordingForegroundService.kt`. Extend AT:`AlarmCueQueueTest.kt`, `AlarmEffectsRuntimeTest.kt`, `AlarmPlaybackDeadlineTest.kt`, `AlarmForegroundPolicyTest.kt`, RT:`RecordingAlarmServiceTest.kt`.

**Interfaces:** Task 7 cues -> Task 9 clip or Task 10 synthesis -> `AlarmCommand.CueFinished(generation: Long, cue: AlarmCueId, attempt: Long, played: Boolean, nowElapsedMillis: Long)`. Carry cue identity through admission, deadline, playback reports and completion; never use a sound URI as identity.

- [ ] RED trace assertions in a fake clock/player: `assertEquals(listOf("triple","disconnect speech","network double","network speech","triple"), played.take(5))` for independent simultaneous receiver and network faults. Verify speech-only, tone-only, Once, Ack during first clip, stable recovery after Ack, no unsolicited first success, failed speech with working repeats, failed sound with working speech, and terminal preemption.
- [ ] Verify RED: the old single winner cannot deliver this trace.
- [ ] Serialize complete patterns then warning once, other ready warnings by priority, then eligible recovery phrases, then only the highest unacknowledged repeat. Allow synthesis off-thread; a not-ready voice cannot block initial tones. Never overlap playback. On failed first sound advance to speech; if TTS fails, continue eligible tones. Do not retry a failing voice at every tick. Gate every transition on current eligibility including settings, source, Stop and attempt. Lose obsolete previews and stale recoveries. A new failure invalidates its old recovery. Never replay a one-shot on a preference write.
- [ ] Replace the legacy sound-only lifetime decision in `alarmKeepsAlive`, `handleAlarmDesired`, foreground policy and reports. Retain the 30,000 ms pending focus ceiling across retries; no endless rearming on cue changes. A terminal one-shot or speech-only alert gives up the audio shell when done, while visual evidence remains. Stop fences all effects before writer waits. No old command can stop a new recording.
- [ ] GREEN: `feat: serialize audible alarms without delaying recording or Stop`. Check blocked synthesis, focus denial, stale completion and terminal exit traces.

Task 11 managed playback checkpoint (base `615566c`, isolated `rc22-managed-alarm-playback`):
the service's real Begin selects managed cues; the process audio Looper owns one finite clip and one
offline preparation receipt. Service-owned cue/attempt deadlines and notification retirement remain
independent. Preview handoff: `AlarmAudioPlayer.preview(category, sound)` and
`previewPhrase(text, voiceId, rate)`; Task 12 UI dispatch belongs to the controller. Preserve the
convergence branch's scoped `AlarmPresentationStore` confirmed Stop fence when integrating service hunks.
Added ordered trace, failure/Stop/terminal, deferred speech disposal, and route incarnation/drain/readiness
regressions. Sources only: no local execution, no hosted run, no receipt or approval advanced. Next run
both hosted distributions and assurance on the integrated SHA; review recorder isolation and perform
physical speaker/Bluetooth and offline/unsupported TTS qualification before claiming completion.

- A: `AlarmAudioPlayer.kt`, `AlarmAudioPolicy.kt`, `AlarmAudioReporting.kt`, `AlarmClipPlayback.kt`,
  `AlarmCuePolicy.kt`, `AlarmCueQueue.kt`, `AlarmEffectDispatcher.kt`, `AlarmEffectsRuntime.kt`,
  `AlarmForegroundPolicy.kt`, `AlarmModels.kt`, `AlarmPlaybackDeadline.kt`, `AlarmPlaybackProgress.kt`,
  `AlarmSpeechRenderer.kt`, `Media3AlarmClip.kt`, `RecordingAlarmController.kt`, `RecordingAlarmPolicy.kt`.
- R: `RecordingForegroundService.kt`. No UI paths changed.
- AT: `AlarmCueQueueTest.kt`, `AlarmEffectsRuntimeTest.kt`, `AlarmForegroundPolicyTest.kt`,
  `AlarmNativeBoundaryTest.kt`, `AlarmPlaybackDeadlineTest.kt`, `AlarmPlaybackProgressTest.kt`,
  `AlarmSpeechRendererTest.kt`. RT: `RecordingAlarmServiceTest.kt`.

### Task 12: Alarms screen and audibility

**Files:** modify U:`alarms/AlarmSettingsScreen.kt`, `alarms/AlarmSettingsUiModel.kt`, `alarms/AlarmAudibilityWarningState.kt`, `MainActivity.kt`, A:`AlarmDndWarning.kt`, `AlarmAudioPlayer.kt`; create U:`alarms/AlarmCategoryEditor.kt`, UT:`alarms/AlarmSettingsRenderTest.kt`; extend AT:`AlarmSettingsUiModelTest.kt`, `AlarmDndWarningTest.kt`.

**Interfaces:** `AlarmPreview` is a sealed sound or phrase request taking the current offline voice and rate. `AlarmSettingsUiModel.update(category: AlarmCategory, value: AlarmCategorySettings): AlarmSettingsSnapshot`; `AlarmCategoryEditor(category: AlarmCategory, settings: AlarmCategorySettings, expanded: Boolean, onExpanded: (Boolean) -> Unit, onChange: (AlarmCategorySettings) -> Unit, onPreview: (AlarmPreview) -> Unit)`. Preview uses Task 11 arbitration and an explicit temporary request, not a live incident.

- [ ] RED `expandCollapseAllEight`, `previewDoesNotAlterLiveState`, `rateDelayBoundsAndPhraseReset` and `speechOnlyDnd`. Test fully suppressed base, temporary base, phone rotation, terminal workflow snapshot and changes to a pending next setup.
- [ ] Verify hosted RED in Compose/Robolectric and policy tests.
- [ ] Match the reference: global offline voice and sample, rate, Bluetooth, both base switches and shared stability control; per-row summary, independent visual/sound/speech switches, sound picker and preview, Once/Repeat, warning and recovery editors with preview/reset and preserved dependent recovery toggle. Use app editing conventions, 180-character bound, blank restores default. Controls remain reachable at large fonts; Expand all/Collapse all never change choices.
- [ ] Derive audibility from the running workflow's effective settings, not pending setup. Show confirmed mute before weaker DND advice, include speech-only and omit advisories for deliberate suppression. Persist explicit alarm changes outside the hot path, cancel disabled outputs immediately; no profile rewrite. Previews never cancel or suppress a live alarm.
- [ ] GREEN: `feat: configure and preview independent sounds and speech`. Capture narrow and wide settings renders for Task 14.

### Task 13: Stable message identity and adjustable height

**Files:** create U:`dashboard/DashboardWarnings.kt`, `app/src/main/kotlin/org/rtkcollector/app/settings/WarningAreaSettings.kt`, UT:`dashboard/DashboardWarningsTest.kt`; modify U:`diagnostics/AppDiagnosticsScreen.kt`, `dashboard/DashboardErrorVisibility.kt`; extend UT:`dashboard/DashboardErrorVisibilityTest.kt`.

**Interfaces:** `WarningKey(owner: Long, source: String, occurrence: Long)`; `DashboardWarning(key: WarningKey, title: String, detail: String?, ackToken: String?, pinned: Boolean, actions: List<WarningAction>)`. `WarningAction` distinguishes Ack, Hide, Copy, FixIt, firmware actions and terminal Stop. Expose ordered `visible: List<DashboardWarning>`, `activeCount: Int` and `hiddenCount: Int`. `DashboardWarnings.update(current: List<DashboardWarning>): Unit`, `hide(key: WarningKey)`, `restoreHidden()`; `warningCapPx(usableHeight: Int, availableHeight: Int, rowHeight: Int, percent: Int): Int`.

- [ ] RED `hideIsNotAck`, `hiddenDoesNotReturnOnTick`, `sameTextNewEpisodeIsVisible`, `fatalAndLastSavingLatchStayNamed`, `nonfatalExpiresAtConfiguredBoundary`. Assert `warningCapPx(800,600,52,20) == 160`, `warningCapPx(320,200,52,10) == 52` and cap never exceeds available height.
- [ ] Confirm RED using hosted tests.
- [ ] Persist Warning area height in Advanced settings (10..50%, step 5%, default 20%). Measure inset-safe app height, clamp to free area above controls, allow one usable row in short landscape. The list grows only to content. Keep fixed maximum end clearance independent of warning count.
- [ ] Identity is per occurrence, not changing text, timestamps or retry number. Drop absent keys, retain order across updates, expose active count including hidden rows. X never invokes Ack or actions. Only collapse pinned details; preserve critical names. Keep 15 s default transient expiry separate from incident state; do not extend expiry on recomposition.
- [ ] GREEN: `feat: model recallable dashboard warnings and height preference`.

### Task 14: Overlay, gestures and visual evidence

**Files:** modify U:`dashboard/HomeDashboard.kt`, `MainActivity.kt`, `receiver/FirmwareHomeAdvisory.kt`, `.github/workflows/android.yml`; create U:`dashboard/DashboardWarningOverlay.kt`, UT:`dashboard/WarningOverlayRenderTest.kt`, `tools/capture_alarm_reference.py`, `tools/compare_alarm_anchors.py`. Reuse UT:`dashboard/HomeHeaderRenderTest.kt` rendering conventions and the approved reference, without replacing RC20 checks.

**Interfaces:** `DashboardWarningOverlay(rows: List<DashboardWarning>, activeCount: Int, hiddenCount: Int, onRecall: () -> Unit, capPx: Int, onAction: (WarningKey, WarningAction) -> Unit, modifier: Modifier)` consumes Task 13 with Task 8 tokens. Anchor results: viewport, control bounds, first visible key + offset, overlay bounds, last-card reach and button bounds.

- [ ] RED `midScrollBurst`, `readHistoryWhileRecovering`, `dragCannotClickThrough`, `lastCardWithInsets`, `restoreAndAckOnlyOne`. Assert the dashboard item and pixel offset are unchanged through insertion, removal and hiding, history anchor survives unrelated changes, latest jumps only by request when reading older items. Verify no obscured fixed controls at 320x640, 360x780, 780x360 and 800x1280 dp and large text.
- [ ] Verify hosted RED: the existing inline `DashboardAlerts` changes the dashboard extent.
- [ ] Replace both inline placements with a sibling overlay above the compact or rail controls, leaving Menu/Start/Stop fixed. Keep dashboard scroll state outside the warning subtree. Preserve battery Fix it and recheck, firmware actions, DND/mute, logging, USB, mock, NTRIP, storage, transient copy/detail and terminal actions. Keep transport metadata out. Deduplicate underlying and alarm rows by typed cause without dropping actions.
- [ ] Match the reference's local background blur and roughly 50% light tint. On supported hardware reuse a [recorded graphics layer](https://developer.android.com/develop/ui/compose/graphics/draw/modifiers) clipped and translated under the panel only; no per-frame bitmap copies, second dashboard composition or blurring text. Use higher-opacity theme fallback on older/unsupported devices. Preserve legible labels, separate right-aligned Ack then X targets, bell recall, unread jump and independent drag with no click-through.
- [ ] Extend existing hosted visual-reference, native upload and comparison steps with separate alarm paths. Capture deterministic simulator states (light geometry), actual Compose renders (both themes and large fonts), and assert the numeric anchors above. Require nonempty captures and explicit comparison failures; archive paired images by exact SHA. Keep all RC20 artifacts and required job dependencies intact.
- [ ] GREEN: `feat: overlay scrollable warnings without moving monitoring cards`. Inspect the paired images and gesture assertions; a simulator screenshot alone does not count.

### Task 15: Cross-path safety and failure injection

**Files:** extend RT:`RecordingAlarmIsolationTest.kt`, `RecordingAlarmServiceTest.kt`, AT:`AlarmEffectDispatcherTest.kt`, `AlarmPlatformTest.kt`; create RT:`AlarmFieldScenarioTest.kt`. Repair only the failing owner identified in Tasks 3-14.

**Interfaces:** drive the production controller, evidence adapters, effect boundary and service hooks with a fake elapsed clock, synthetic byte stream, fake worker, delayed callbacks and blocked provider doubles. No live caster, test-only policy clone or private field evidence.

- [ ] Add `captureOutlivesBlockedEffects`, `reconnectWithStopDialogOpen`, `saturationDoesNotSwallowStopOrTerminal`, `noEffectsAfterStopAndRestart` and `customPhraseNeverExported`. Include blocked notification, preference read, TTS initialization/completion and player release separately and together. Run raw and explicit solution-only workflows with and without RTKLIB.
- [ ] Execute on hosted Actions. Compare faults against an identical control: `assertContentEquals(expectedRx, actualRx)`, same correction payload sequence and TX routing, same solver input count and progression, no duplicate writers, no unexpected drops, no recovery speech after confirmed Stop. Prove successful close **before** releasing blocked fakes using barriers, not elapsed-time benchmarks.
- [ ] Exercise the complete outage: Initial denial, retry, stable flow, outage, directed Ack, USB loss, continued correct recording ownership, recovery and a second genuine outage. Recreate UI, cancel and confirm Stop, simulate foreground denial/process restart. Check typed cause and pending/active/suppressed outputs at each transition. Use diagnostics canaries and inspect backup, error and notification payloads.
- [ ] Record any failing trace before a focused repair. If already green do not introduce a contrived failure. Re-run affected safety cases and complete suites on any repair. Commit `test: prove alarm failures cannot own or interrupt capture`.

### Task 16: Operator guidance and qualification

**Files:** update `docs/user-workflows.md`, `docs/android-background-operation.md`, `PRIVACY.md`, `docs/superpowers/plan-status.md` and S:`verification-matrix.md`, `capability-map.json`, `evidence-receipts.json`, `semantic-review.json` only with authorized, current evidence. Record the manual checklist in `docs/android-background-operation.md`.

**Interfaces:** combined candidate SHA, exact scope, verified reports and independent review -> truthful implementation and manual validation status. This checkpoint does not create release assets.

- [ ] Document Ack vs X, bell recall, protection of recording, eight defaults and delays, both base modes, offline voice availability and privacy, DND/Bluetooth limits, adjustable area and copying App information. State explicitly that a missing network does not imply raw recording stopped.
- [ ] From a clean development snapshot, review `git diff --stat v1.0-RC21...HEAD`, the full path delta and ignored test inputs. Get independent code and semantic review against the design, especially service isolation, triggered simultaneous failures, projection of active mode, secret-free artifacts and cancellation. Repair/retest affected findings. Do not copy stale attestations or mark physical checks passed based on simulation.
- [ ] Commit by path as `docs: document alarm workflows and record verified coverage`. Require fresh approval for unapproved changed digest bindings. Preserve unrelated manual gaps and existing publication blockers. Keep final SHA/run URLs in the handoff so logging the evidence does not move the tested commit.
- [ ] Require exact-HEAD hosted `build` success: assurance including security and specification, kotlin-tests including both flavors, visual-reference, visual-comparison, native, both release-variant entries (including Play bundle validation) and debug-apk. Inspect job conclusions, test reports, linked source SHA, render pairs and embedded identity. No stale, skipped, pending or failed lane counts.
- [ ] Record manual evidence separately on the actual candidate: install/upgrade over RC21; check App information; lock screen and paired watch; offline speech/absent voice; volume zero and DND; Bluetooth first/last pulses, drop to speaker and return; sustained recording during real USB and network outages; temporary and fixed base suppression; compact portrait/landscape, blur/fallback, drag and large text. Record build, device, OS, expected vs observed and sanitized outcome. Never send private captures to Actions.
- [ ] Report unperformed physical checks as **Implemented, not field-tested** only after implementation and hosted verification, otherwise **In progress** or **Open** as appropriate. Do not claim physical delivery, sign, integrate, tag or publish without the separate applicable authorization.
