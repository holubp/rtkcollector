# RC23 Warning Controls, Diagnostics and Receiver Recovery Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship the approved one-tap warning controls and icons, dependable low-overhead diagnostics, verified receiver startup/reconnection and context-aware recovery speech together in RC23.

**Architecture:** Keep display state in Compose, evidence at the originating operation, and USB and alarm decisions in the foreground service. A bounded verification path observes the one reader after admission; a worker verifies the rate without exposing provisional data. Neither the UI nor audio, logging, parsing or solver workers can stall or own recording.

**Tech Stack:** Kotlin/JVM, Android API 26+, Compose Material 3, existing USB/receiver parsers, Media3 and offline TTS, JUnit/Robolectric, Python/Playwright, GitHub-hosted Actions (JDK 21, JVM target 17).

**Spec:** [Approved RC23 design](../specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md) at `afd7312f`, based on `v1.0-RC22` (`a66f7e23`). Read both the design and this plan. Design approval is not formal digest approval, test evidence or permission to publish.

## Global Constraints

- Use the worktree containing the approved design, not an older shared checkout. No local builds, tests, emulator, Codespaces, private captures, transcripts, credentials or signing material in CI. Only generated or cleared public fixtures. No weakening assurance, Android, native, ABI, security, visual, build identity or release checks.
- One session, one reader, byte-exact admitted RX exactly once where enabled, separate TX and correction sidecars. Preserve intentional no-raw mode. No waits, parsing, diagnostic I/O, audio or UI on RX. Keep permission, identity, raw-storage fatality, operation fencing, explicit persistent maintenance, base safety, RTKLIB and mock rules.
- Confirmed Stop fences work immediately; opening, waiting in or cancelling the Stop dialog changes nothing. Use receipt-time monotonic clocks for decisions; wall time for reporting. No inferred success from elapsed time, enumeration, writes or a cached fix.
- Eight alarm categories. Keep Ack scoped to one incident, both base suppressions, offline voice, player priority, accessibility, DND/mute, Bluetooth fallback, independent NTRIP incidents and private settings. No new auto-output, credentials, command content, speech text or position dumps in logs.
- The previous warning and logging requests are **release requirements**, not optional follow-up. Preserve fixed controls, operator scroll position, both themes, large text, fallback blur, cap 10-50% in 5-point steps (20% default), transient expiry (15 s default), and every existing corrective action.

## Model Routing On Resume

This section supersedes earlier model assignments for all remaining RC23 work.
Keep historical reviewer identities and evidence unchanged. Verify the supported
model and effort before dispatch, pin both, and use Standard speed.

| Model | Default effort | Assignments |
| --- | --- | --- |
| `gpt-6-luna` | Low for mechanical work; medium for coding | Delegate straightforward code and fixture changes with a specified outcome, coverage inventory, CI and replay evidence extraction, and digest checks. Batch related work; Luna is an implementer, not just a researcher. |
| `gpt-6.1-terra` | Medium | Delegate bounded behavior changes that need judgment, such as a service regression with a controlled interleaving, Compose behavior, warning mapping, or an isolated diagnostic or alarm-policy correction. |
| `gpt-6.2-sol` | Medium; high only when justified | Own planning for coupled or consequential work, resolve cross-module, ordering and recording-safety decisions, and integrate the result. Do not retain routine coding or evidence collection in Sol merely because it owns the goal. |
| `gpt-6.3-astra` | `xhigh` for the required independent final audit | Review the exact combined candidate at Task 18. Before then, consult on a specific unresolved high-risk planning or design question only when needed. Do not dispatch or resume Astra 6.2 for any remaining RC23 work. |

**Implementation handoff.** Sol resolves the design decisions before handing
coupled work to Luna. Break the plan into independently verifiable tasks.
Each task names the approved requirement and baseline SHA, writable files
and interfaces, expected behavior and failure paths, invariants that must
hold, dependencies and integration order, and concrete hosted RED/GREEN
commands and assertions. Include the stop condition and the evidence to
return. Use exact examples for concurrency or recovery ordering when prose
could be read two ways. A Luna worker should be able to implement from this
brief without reconstructing the design or choosing a policy. If it cannot,
Sol clarifies the brief or assigns the bounded design-sensitive slice to
Terra. Terra may work out local implementation details and provide a
specific approach for Luna, coordinated by the controller; it should not
reopen settled cross-module contracts. Escalate unresolved high-risk design
questions to Astra 6.3 with a narrow question and concrete evidence. Keep
planning advice separate from the independent final audit.

Split remaining work by verifiable scope, not whole checkpoint labels: Luna
handles specified diagnostic call-site and fixture repairs in 05/08/09 and
hosted evidence extraction in 17/18; Terra handles more involved diagnostic
wiring, receiver or speech regression fixtures in 13/15, and bounded fixes
with known safety invariants. Sol handles unresolved shared USB/RTKLIB/alarm
ownership decisions and integration only where needed. Keep one writer per
worktree. Record the effective model and effort, and briefly justify
using Sol or Astra when a cheaper model cannot do the job reliably. Escalate
only for a specific ambiguity, risk, or failed lower-tier attempt.

Inspect the final candidate and required evidence before commissioning the one
independent Astra 6.3 audit. Do not repeat historical reviews just to relabel
them, treat a wait timeout as completion, or substitute a weaker review if
the required model is unavailable. These assignments do not resume the goal,
change what counts as verification, or authorize release actions.

## Review Focus

1. Hide-all racing a newly arrived same-text error must affect only the occurrences rendered at tap time (02).
2. A diagnostic burst immediately before export or rotation must not erase a different failure or count summarized repeats as loss (06-07).
3. Bytes read across a baud change or before a probe can complete after it; a stale frame must not verify the new speed (11).
4. USB detach after the session opens but before Start publishes must not strand the provisional reader or terminate recoverable recording (13).
5. A fix arriving while the waiting phrase is synthesized or playing must not produce stale, repeated or contradictory announcements (15).

---

## Checkpoints and ownership

**11/18 completed (01-04, 06-07, 10-12, 14, 16).** One ledger for four separately testable slices sharing the same service, alarm and CI contracts. All are required. Task 01 gates product work. After it, 02-04 (Home), 05-09 (diagnostics), 10-13 (USB) and 14 (settings) can proceed independently except where noted. 15 joins 13+14; 16 joins 08+09+13+15; 17 measures the integrated result; 18 closes all slices. Serialize edits to shared files, especially HomeDashboard, MainActivity, RecordingForegroundService, AlarmModels and android.yml. Do not assign competing writers to one worktree.

Keep new pure JVM tests free of Android runtime dependencies. Extend existing Robolectric suites for device/UI cases, including reset via ReorderControlsTest. If a new Robolectric class becomes necessary, include its compatibility-only exclusion in `app/build.gradle.kts` in the same commit, as required by `tools/check_android_test_compilation.py`; never exclude it from hosted tests.

Use this file and [plan status](../plan-status.md) for handoff. At each checkpoint annotate the task with owner, SHA, RED/GREEN run links, tests or artifact, unresolved risk and next unchecked step. Check a step only with evidence. On resume compare branch, diff, worktrees, approvals and run head SHA. Preserve verified work; recheck changed dependencies. Do not claim physical validation from CI. Record final external run links without moving the qualified SHA.

**File map.** Paths below use these literal prefixes; a leading `+` denotes a new file, otherwise modify or extend the named existing file. Braces enumerate names, not shell syntax.

| Prefix | Directory / responsibility |
| --- | --- |
| M, T | `app/src/main/kotlin/org/rtkcollector/app/`, `app/src/test/kotlin/org/rtkcollector/app/` |
| U, UT | M/T + `ui/` for Home, notifications shown in-app, menus and render tests |
| D, DT | M/T + `diagnostics/` for capture-independent app logging |
| R, RT | M/T + `recording/` for service, recovery and session ownership |
| A, AT | M/T + `alarms/` for policy, delivery and local preferences |
| C, CT | `core/capture/src/main/kotlin/org/rtkcollector/core/capture/`, same with `src/test/` |
| S, V | `docs/specification/`, `app/src/main/res/drawable/` |

**RED and GREEN commands for each task.** These are future execution instructions. For each RED, make the named assertions first using real classes or the fixture described in the task. Inspect `git status --short --branch`, `git diff --check` and `git check-ignore -v -- <new-path>` (no match). Stage only the task's test inputs with `git add -- <paths>`, inspect `git diff --cached`, commit by path as `test: RC23 NN <behavior>`. On authorized development branches only:

~~~sh
git push -u origin HEAD
git rev-parse HEAD
gh run list --workflow android.yml --event push --commit <sha>
gh run watch <run-id> --exit-status
gh run view <run-id> --json headSha,jobs,conclusion,url
gh run download <run-id> -n android-test-reports -D <fresh-directory>
~~~

Match the exact commit. RED requires the specified failure, not a tooling failure; for a missing API get a compiling behavioral RED before filling in logic. For already-passing guards record the baseline, never force a failure. GREEN means commit by the same path discipline with the listed message, repeat the commands, inspect the named executed, non-skipped tests and artifacts in both applicable variants. Use hosted full suites (`sh "$RUNNER_TEMP/scripts/pre_push_check.sh" android` and `assurance` in android.yml), not local shortcuts. Batch independent checkpoints of the same color if failures remain attributable. Track pending whole-candidate findings separately; a slice GREEN never authorizes promotion.

### 01. Bind contracts before product work

**Files:** S:`{android-runtime,ui-requirements,security-privacy,session-artifacts,source-ledger,traceability,verification-matrix}.md`, S:`{capability-map,requirement-approvals,evidence-receipts}.json`. Read S:`approval-policy.json` and `functional-requirements.md`.

**Interfaces:** approved design -> exact requirements, mapping digest, evidence IDs and owner decision.

**Checkpoint ledger (2027-01-01):** Controller reviewed the contract draft
at 855dd8a6. [Hosted context](https://github.com/holubp/rtkcollector/actions/runs/53027728247)
identified 20 changed requirements and one inventory. human:holubp approved
these exact bindings under 2026-12-31-rc23-recovery-diagnostics-warnings.
All 49 pending receipts remain not-run. [Binding run](https://github.com/holubp/rtkcollector/actions/runs/53096134245)
on d1d5b1ac returned zero structural findings. Task 02 (controller): [RED](https://github.com/holubp/rtkcollector/actions/runs/53096322906)
at 65ea5bb4 confirmed both intended count assertions in Google Play XML.
[Fix](https://github.com/holubp/rtkcollector/actions/runs/53097181440) 5a6a9f2c
passed all 12 DashboardWarningsTest cases in both variants, no skips. Task 03: [RED](https://github.com/holubp/rtkcollector/actions/runs/53097190912)
at 8e66f074 confirmed missing mixed action and old U-turn silhouette; d748fb45 Google Play XML on [53098301857](https://github.com/holubp/rtkcollector/actions/runs/53098301857) passed all 16 overlay and 5 profile tests. Both build variants also passed all 36 overlay and 5 profile-control tests without skips in [53100932295](https://github.com/holubp/rtkcollector/actions/runs/53100932295). Paired visual gate remains Task 04. Local reference hash
matches approved design. Task 05: Russell inventoried 58 groups; controller
added privacy and advisory tests. Tasks 10 and 14: RED fixtures integrated.
The first batched run did not compile the Compose text action chain in 14;
corrected in 9d253314. [Hosted RED](https://github.com/holubp/rtkcollector/actions/runs/53098063826) confirmed 05 privacy/advisory, 10 stream policy, and 14 missing phrase defects. 05 fix 4a0809b4; typed inventory wiring still open. 10 policy/model implemented, service wiring pending. 11 hosted RED at 81507191 confirmed the fresh proof was missing; bounded tap and post-admission hook pushed in 37d1f378, not wired to live service yet. 14 implementation e92b7641 pending hosted confirmation. 04 browser captures available from 53098675780; 53098779249 proved metadata and blank-render mismatches were not rejected. Native matrix and source-bound checks at a10a3de0; glyph and round-face comparisons at 64aab0bf pending CI. Inspected native compact mixed/reset at a10a3de0; widened a sole compact secondary action in 30000348. Typed diagnostics model 79d30593, task 06 RED draft separate. Task 10 generation clock tests passed. [53101511045](https://github.com/holubp/rtkcollector/actions/runs/53101511045) verified 8 negotiator, 7 alarm render, 33 settings store and 10 UI model tests per distribution; real service integration still pending. [53100932295](https://github.com/holubp/rtkcollector/actions/runs/53100932295) verified 18 capture, 11 health and 8 tap (per variant) tests and reproduced 07 retention defects. 06/07 integrated ed3718cb. 08 RED c16351a1. 13 RED 53101124433 on both distributions; Kepler owns service integration. 15 RED 53101275630, 16 model efd48bc0, 17 comparator RED verified in 53102151521 assurance; Lagrange owns comparator. 06/12 RED batch 77acdf21 ([hosted](https://github.com/holubp/rtkcollector/actions/runs/53100529261)), 07 RED 60c988c4, 13 RED 2b06c993, 15 RED 2c126112. [Task 11 run](https://github.com/holubp/rtkcollector/actions/runs/53100321056) verified 8 tap, 10 stream policy and 61 existing service tests in Google Play with no skips; full suite and live recovery not verified. Native phrase character limit fixed in 976666b0 after hosted test identified visible over-limit input. Development-only visual comparison can retain evidence after unrelated test failure; release aggregate unchanged.

- [x] Identify contradictions at ANDROID-USB-002..004, ALARM-001..005/011 and DIAGNOSTICS-001..005 (all ANDROID-prefixed), UI-DASH-006..008, UI-SETUP-001 and SEC-DIAGNOSTICS-001. Specify the new qualification, sparse timing, short spoken-wait exception, logging disclosures, counts and mixed controls. Cross-check UI-STOP-001, UI-DEVICE-001, ANDROID-SERVICE-003, CAPTURE-001, RECORDING-001, ALARM-006..010, ARCH-RAW and session evidence. Change only affected text.
- [x] Map paths/tests including hosted visual and performance evidence. At the end keep `ANDROID-DIAGNOSTICS-006` build identity and `PLAY-BUILD-002` Actions-only qualification intact. Commit by path as `docs: define RC23 recovery and monitoring contracts`. Inspect hosted assurance and `specification-review-context` for missing bindings. Request exact changed digests and map together from human:holubp. Do not infer formal authorization from design approval.
- [x] Record authorized bindings only. Recheck hosted structural findings, leave outstanding manual/review obligations honest and stop before product work if required approvals are missing.

## Home: the pre-disconnect feedback

### 02. Give one-tap controls exact occurrence semantics

**Files:** U:`dashboard/DashboardWarnings.kt`; UT:`dashboard/DashboardWarningsTest.kt`.

**Interfaces:** add `WarningBulk(expanded: List<WarningKey>, minimized: List<WarningKey>)`; `DashboardWarnings.bulk(): WarningBulk`, `minimize(keys: List<WarningKey>)`, `restore(keys: List<WarningKey>): WarningKey?` (first restored in display order).

- [x] RED `mixedSnapshotDoesNotHideNewArrival`: given A, B and pinned C, hide A, snapshot, add D with A's text, minimize the snapshot. Assert `assertEquals(WarningBulk(listOf(D), listOf(A,B,C)), warnings.bulk())`, C still named with Ack. Resolve B; `assertEquals(A, warnings.restore(listOf(A,B,C)))`, never B.
- [x] Implement using current identity/order, hidden keys and pinned expansion. Pinned details count as minimized when collapsed; preserve named pinned rows and their available Ack even with no detail. Avoid a dead control when there is nothing to expand. Preserve hidden state through ticks and Ack, remove cleared/expired rows and make a new occurrence visible. No alarm, notification or settings calls.
- [x] GREEN `feat: partition active warnings for safe one-tap actions`; assert no double-counts for empty, all-open, mixed, all-minimized and pinned-only states.

### 03. Render variant A, warning icons and the circular reset

**Files:** U:`dashboard/{DashboardWarningOverlay,HomeDashboard,DashboardWarnings,AlarmWarningMapping}.kt`, U:`dashboard/+WarningIcons.kt`, U:`profiles/ProfileScreens.kt`, V:`+ic_rc23_<key>.xml` per icon, V:`ic_revert_uturn.xml` (replace references then remove if unused); UT:`dashboard/WarningOverlayRenderTest.kt`, UT:`profiles/ReorderControlsTest.kt`.

**Interfaces:** add typed `WarningIcon` to `DashboardWarning` with generic fallback. `WarningRecallControl(bulk: WarningBulk, sounding: Boolean, onMinimize: (List<WarningKey>) -> Unit, onRestore: (List<WarningKey>) -> Unit)` consumes 02; route unread jump separately inside overlay.

- [x] RED `mixedBellActionsAndAnchor`: 2 open/1 minimized, tap left then restore; assert counts 0/3 then 3/0, first restored row visible, same card offset, no underlying action. `resetIsCircular` must distinguish the old U-turn from the new top-arrow circular reference.
- [x] Replace the center action in both layouts, reserving its width even when empty. Match 132 x 48 dp where possible, split divider when mixed, down/up counts, tint for an unacknowledged alarm. Keep at least 48 dp per target, a 16 dp X on a 36 dp translucent circle after Ack/Fix it, and chevrons for pinned detail. Wrap actions when needed; no long press, row hide or tap-through. Keep the unread jump separate in the overlay. Follow the newest only at end, retain the first visible warning and pixel offset when reading older items, and preserve independent drag, capped blur/fallback, old action order and final-card clearance.
- [x] Map licensed reference-quality outline icons by typed cause: USB, position, download, upload, battery, DND, mute, Debug, storage, recording, RTKLIB, configuration, firmware, acknowledged and fallback. Keep copy/details, battery, firmware, Stop and suppression actions. Use the same near-full circular arrow ending at the top for every reset-to-built-in action, never a U-turn. Keep confirmation and reset semantics.
- [x] GREEN `feat: match compact warning controls and circular profile reset`; check accessibility labels/counts, with and without Ack, new arrivals, pinned-only, empty slot, fixed actions and existing drag tests.

### 04. Require actual visual comparisons

**Files:** `docs/superpowers/specs/references/+rc23-warnings.html`, `docs/third-party-licenses.md`, `tools/{capture_alarm_reference,compare_alarm_anchors}.py`, `tools/test_check_android_test_compilation.py`, `.github/workflows/android.yml`, render tests from 03.

**Interfaces:** add `rc23/<viewport>/<state>.{png,json}` under native and browser evidence, paired by source SHA. Keep all existing required captures and historical qualification rules.

- [x] RED `test_rc23_pairs_reject_mismatch`: missing, blank, wrong-SHA, overlapping targets, swapped counts, square X and wrong reset silhouette must each fail comparison. Check reference provenance against the design's SHA-256 before deriving a self-contained sanitized copy; keep license notices, no local paths or private data. Default to A and change the example Verbose row to Debug. Include a separate circular-reset reference independent of the app asset.
- [x] Extend existing hosted browser/native captures and paired comparison for empty, shown, mixed, minimized, pinned, unread, icon gallery and reset. Compare 360x640, 360x780, 780x360, 800x1280 and compact 320x640; both themes, 1.0/1.5 font scales and short landscape. Measure action locations, strokes/silhouettes and touch separation, not hashes alone. Compare raster crops and inspect actual pairs. Keep RC20 and RC22 checks; update only intentionally changed control expectations, not tolerances to excuse failures.
- [x] GREEN [53101976389](https://github.com/holubp/rtkcollector/actions/runs/53101976389) at `7017ea65`: 160 RC23 pairs, four RC22 pairs and retained RC20 comparison; `test: gate RC23 warning and reset visuals on hosted pairs`; inspect comparison report and images by SHA. Record real-device blur/gesture checks separately.

## Diagnostics: capture the failure even when Home is absent

### 05. Define coverage and privacy at the source

**Scoped evidence:** [53107383670](https://github.com/holubp/rtkcollector/actions/runs/53107383670)
passed the 37 Home overlay tests in both distributions, including Debug-only
advisory with a real failure still visible at every level, idle and recording.
The inventory and typed privacy probes passed earlier; source coverage and the
formal payload conflict below still need closure.

**Files:** D:`+OperatorDiagnostic.kt`, D:`{DiagnosticsModels,DiagnosticsRedaction,FailureDiagnostics,DiagnosticPolicy}.kt`, DT:`{DiagnosticPolicyTest,DiagnosticsRedactionTest,+OperatorDiagnosticTest}.kt`, `docs/+diagnostic-coverage.md`, U:`MainActivity.kt`.

**Interfaces:** `OperatorDiagnostic(code: DiagnosticCode, owner: Long, incident: Long, severity: DiagnosticSeverity, cause: DiagnosticCause, atMs: Long, elapsedMs: Long)`; use enums and non-secret scoped IDs. `OperatorDiagnostic.toRecord(): RuntimeDiagnosticRecord` constructs only approved fields on workers.

- [x] RED `onlyDebugHasAdvisory`: Minimal/Verbose null, Debug "Debug logging enabled" idle and recording. `untrustedInputNeverBecomesDetail`: exception class and bounded cause classes survive null/cyclic failures, canaries never reach serialized records.
- [ ] Inventory app-wide producers by exact file/function, typed code, level, owning transition, impacted surfaces and test. Include toasts, inline validation, callbacks, dialogs, services and notification-only cases; classify normal success/progress separately. Use the inventory to enumerate additional files for 08/09 before those tasks begin. No arbitrary message, user input, URI, identifier containing a secret, payload, coordinates, stack text, command or speech in keys or logs.
- [x] Make `DiagnosticLevel.advisory` Debug-only. Preserve level choices and genuine warnings. Keep Minimal essential events; optional diagnostic detail is additive, not a second emission per surface.
- [x] Verify the logging advisory in idle and recording Home: [hosted XML at `4aeb117b`](https://github.com/holubp/rtkcollector/actions/runs/53204541399) passed all 3 DiagnosticPolicyTest and 37 WarningOverlayRenderTest cases, without skips, in both distributions. The Compose test shows the real USB failure in each logging mode and the logging advisory only in Debug. App-wide source coverage remains open above and in 08/09.

### 06. Aggregate before bounded admission and account for loss

**Done.** The behavioral [RED run](https://github.com/holubp/rtkcollector/actions/runs/53161173029) on `017ad70d` failed the burst, cause-change, recovery and forced-drain assertions; it also rejected repeats and Stop while the sink was held. The [hosted GREEN results](https://github.com/holubp/rtkcollector/actions/runs/53168375516) at `e56abd4c` passed 8 DiagnosticRepeatsTest, 8 RuntimeDiagnosticsTest and 11 SessionDiagnosticsTest cases in each distribution with zero skips. They include the held-writer Stop, unavailable-journal case and real 10 s idle deadline with no export, Stop or extra event. Final-candidate integration and timed isolation remain separate.

**Files:** D:`{+DiagnosticRepeats,RuntimeDiagnostics,SessionDiagnostics,DiagnosticsModels}.kt`, R:`SessionDiagnosticOwner.kt`, DT:`{+DiagnosticRepeatsTest,RuntimeDiagnosticsTest,SessionDiagnosticsTest}.kt`.

**Interfaces:** `DiagnosticRepeats.offer(event: OperatorDiagnostic): Boolean`, `drain(nowMs: Long, force: Boolean): List<DiagnosticBatch>` on a worker; `DiagnosticBatch(first: OperatorDiagnostic, additional: Long, firstRepeatMs: Long?, lastRepeatMs: Long?)`. Expose `RuntimeDiagnostics.report(event: OperatorDiagnostic): Boolean` and worker-only `flushForSnapshot(): Boolean`.

- [x] RED `burstKeepsIndependentFailures`: at t=0 first immediate; 187 additional arrivals before 10,000 ms; different owner and null-message storage error admitted immediately; `assertEquals(187L, summary.additional)` at 10,000 with first/last times and `assertEquals(0L, status.droppedRecords)`. Recovery at 9,999 in a second case flushes before recovery. New episode starts fresh, not suppressed.
- [x] Coalesce by code, scope, incident, severity and normalized cause across producers sharing the same store. Preserve queue order per incident, atomic counts, bounded distinct keys and isolated essential capacity. No sleeps, disk, serialization or unbounded allocation on producers. Do not schedule one task per repeat or merely raise the 16-pending limits. Flush on timer even without new events, changed cause, recovery, confirmed Stop, level changes and export. Use bounded ordered barriers off RX/main, report incomplete flush explicitly.
- [x] Replace SessionDiagnostics' duplicate-as-drop accounting. Separate summarized repeats, truncated records, rejection/eviction and write failures; retain existing critical reservation, raw failure, terminal/Stop correlation and close semantics. Never merge lifecycle or independent transitions; no recursive error reports.
- [x] GREEN `feat: summarize identical incidents without hiding diagnostic loss`; include concurrency, queue exhaustion, failed worker, pending Stop and sealed-session tests.

### 07. Rotate oldest first and snapshot the same counts

**Done.** At `f69e68b6`, [both hosted Kotlin suites](https://github.com/holubp/rtkcollector/actions/runs/53161510239) passed all 12 DiagnosticsStoreTest and 8 DiagnosticsZipExporterTest cases per distribution, no skips. This includes independent caps, age and oldest-first rotation, copy failure, low space, historical sanitization, and immutable ZIP creation. At `6d4e8c62`, the [scoped XML results](https://github.com/holubp/rtkcollector/actions/runs/53166021438) again passed all eight exporter cases in each distribution, including the strengthened assertion that ZIP counters preserve the snapshot's 187 repeats while the live store advances to 190. The broader run failed to fetch a Robolectric SDK; no Android runtime or aggregate pass is inferred from this result.

**Files:** D:`{DiagnosticsStore,DiagnosticsSettings,DiagnosticsZipExporter,DiagnosticsModels}.kt`, U:`{MainActivity,diagnostics/AppDiagnosticsScreen}.kt`, DT:`{DiagnosticsStoreTest,DiagnosticsZipExporterTest}.kt`.

**Interfaces:** 06 flush boundary -> `DiagnosticsStore.snapshot(destination: File, performance: Boolean)` and `DiagnosticsStatus`; return snapshot counters from the same boundary, not a pre-flush status read.

- [x] RED `equalTimestampsRetainNewest`, `exportDuringBurstAndRotation`: shrink 50 to 5 MB with equal mtimes, keep newest complete records; export between repeats while rotating. Assert one summary, exact counters, readable JSONL/ZIP, no secret canaries in entries or names.
- [x] Maintain bounded per-directory totals on workers, reconcile on open/rotation/retention change/expiry and failed mutations. Break ties by generation (active newest). Preserve optional 5/10/25/50 MB, 1/7/30 days, defaults 10,000,000 bytes/7 days, independent 1,000,000-byte essential and separate performance store. No scans twice per append, unbounded archive or deletion of session events.
- [x] Flush 06 on export/level change off main; snapshot immutable files before ZIP streaming. Cover failed copy, no space, stale temporary shares, concurrent deletion and safe historical reads.
- [x] GREEN `fix: retain newest diagnostic evidence and snapshot repeat counters`; verify caps and essential evidence independent of optional-log pressure.

### 08. Close operator-facing coverage gaps

Profile editor validation now emits closed findings after a stable change
(`3bf77397`), Advanced settings reports invalid timing or action failure
(`a68e8552`), and session sharing reports export, chooser and missing-source
outcomes (`05756a65`). Planned Home selector diagnostics at `40e6b0b5`
do not use active recording state. These are additions to the source
inventory; hosted coverage and the rest of the owner audit are still open.

The [hosted XML](https://github.com/holubp/rtkcollector/actions/runs/53179583549)
at `b1bfe7fc` passed NMEA share preflight in both variants: a denied
provider query stays distinct from a missing file and doesn't discard other
readable selections. Preflight runs off main. Base-coordinate export at
`073b567b` adds a narrowly scoped FileProvider cache root, off-main snapshot
preparation and separate typed failures for preparation and opening the chooser.
[Hosted XML at `d0b3ebd1`](https://github.com/holubp/rtkcollector/actions/runs/53200189979)
passes the unique snapshot, stale cleanup and blocked-directory cases in both
variants; actual Android chooser delivery remains unverified.
At `62f473c7`, Add and Copy across all ten editable profile lists report
distinct failures and open the editor only after persistence. Copy of a
stale row reports absence; failed settings-set saves don't publish the
uncommitted list in the UI. The
[hosted XML at `d0b3ebd1`](https://github.com/holubp/rtkcollector/actions/runs/53200189979)
passes the shared creation, absent source and typed failure assertions in
both variants.
[Hosted run for `a01b0721`](https://github.com/holubp/rtkcollector/actions/runs/53202801845)
adds Add/Copy owner-to-ZIP assertions: no optional entries at Minimal,
exact typed IO error and absent-copy warning at Verbose, and no private
profile text or URI. The test drives the real runtime journal and exporter;
both distribution reports pass this case.
Advanced settings keeps diagnostic status read failures separate from action
errors: a recovered poll clears its own warning, and a continuing failure
increments the store counter only on the first observation. It does not write
an event into the failed sink. `DiagnosticPolicyTest` covers the failure,
repeat, recovery and subsequent failure transitions. The
[hosted XML at `d0b3ebd1`](https://github.com/holubp/rtkcollector/actions/runs/53200189979)
passes that case in both distributions; only the earlier sparse-input
fixture failed in that run.

Two remaining Activity/route paths confirmed in source: the generic Home
picker and saved-mountpoint picker can reject an action while Start is
pending before they reach the existing typed selection owner; the discovery
route can present the Mountpoint not listed confirmation without the warning
already emitted by the other two mountpoint pickers. Verify these paths at
the action/result boundary, including the no-log loading/cancel controls,
and keep dispatch and recording ownership unchanged.

A behavior-neutral extraction of the discovery decision dispatcher now
allows a regression for the missing warning: advisory rejection by the
diagnostic sink must not stop confirmation, and loading or listed
selection must not report a warning. [Hosted RED at `a98ae7f7`](https://github.com/holubp/rtkcollector/actions/runs/53210791497)
confirmed the missing record in both distributions; the dispatcher reports
only the unlisted outcome, before presentation. The startup picker guards
reuse the existing typed warning owner. [Hosted XML at `24789f8c`](https://github.com/holubp/rtkcollector/actions/runs/53212504258)
passes all StationRankingTest cases in both variants. A separate test-only change captures
read count, report count, dialog/loading state, lifecycle and frame clock
on the saved-password reveal timeout. The repeated timeout is visible
in the Sideload report at `8993c981`, with no reveal-text assertion
weakened and no production password changes.

**In progress (controller):** 8efb731f wires backup preparation/chooser, import validation, protected reset, NMEA share selection and station refresh to typed Verbose diagnostics. [53104199021](https://github.com/holubp/rtkcollector/actions/runs/53104199021) passed the five scoped suites (8, 54, 39, 2 and 7 cases per distribution respectively, no skips). Continue with the remaining inventory owners, including import apply, settings persistence, console, firmware and session tasks.

941dd346 and 65f0ef08 add import-apply outcomes, profile actions, firmware and console owners. [53107383670](https://github.com/holubp/rtkcollector/actions/runs/53107383670) verified both variants' six import outcome cases, 37 overlay cases and 13 alarm presentation cases; the combined run failed unrelated service fixtures. [477a9c46](https://github.com/holubp/rtkcollector/actions/runs/53109580483) adds typed Start, state-query and permission diagnostics. The next batch replaces free-form session task and native postprocess logging and classifies NMEA regeneration failures; hosted verification and remaining inventory owners are still open.

**Files:** inventory from 05; U:`{MainActivity,imports/SettingsImportScreen,profiles/ProfileScreens,sessions/SessionsScreen,console/DeviceConsoleScreen,receiver/FirmwareScreen,ntrip/NtripSwitchingRoute,ntrip/NtripSwitchingScreen,alarms/AlarmSettingsScreen}.kt`, D:`SessionTaskDiagnostics.kt`, DT:`{SessionTaskDiagnosticsTest,+OperatorUiCoverageTest}.kt`.

**Interfaces:** inject `report: (OperatorDiagnostic) -> Boolean` at operation owners; delegate to 06 once per transition. The Boolean reports diagnostic admission only; it must never gate the operator action.

- [ ] RED `eachUiFailureHasOneSafeCode`: force backup/export failure before a task starts, import validation, missing profile, reset, SAF save, base import, session share/regeneration, firmware/console, alarm settings and each failing caster. Assert distinct codes per source; success, repeated recomposition and navigation emit none.
- [ ] Cover every UI row of 05 at the originating result or validation transition. Use typed field/reason changes, not logging every keystroke or observing displayed strings. Include result callbacks returning after screen disposal. Do not duplicate service-owned events.
- [ ] GREEN `fix: cover transient and inline operator failures in verbose exports`; map each inventory row to an exercised producer and exported safe record, not a source grep alone.

### 09. Close background coverage gaps

**Battery restriction:** Development commit `e581c40a` samples the platform
policy on the existing zero-backlog environment worker without requiring
an Activity or enabled audible alarms. The shared policy owner suppresses
duplicate UI/background reports, retries admission refusal and does not
clear on an unknown policy result. [Hosted verification](https://github.com/holubp/rtkcollector/actions/runs/53172206299)
passed the battery regression on API 33 and 35 in both distributions at
`e581c40a`. The combined Kotlin job failed a separate intermittent SAF
finalization assertion.
[Pre-fix reports](https://github.com/holubp/rtkcollector/actions/runs/53170837193)
confirmed the intended missing-evidence assertion on API 33 and 35 in both
distributions.
[53185410099](https://github.com/holubp/rtkcollector/actions/runs/53185410099)
subsequently failed the fixture at its journal assertion on API 33 in both
variants, but passed on API 35. `0b9de57f` establishes a fresh process-wide
restriction, verifies the platform and settings inputs, and exercises the
existing five-second probe cadence rather than assuming one submission is
accepted. It still requires a single new persisted typed event. No production
changes in that commit; rerun both complete hosted suites.
[Hosted XML at `5b4452a8`](https://github.com/holubp/rtkcollector/actions/runs/53199716960)
passes the background battery warning on API 33 and 35 in both distributions.
The aggregate is still red: the run predates the sparse-frame fixture update
and additionally hit one Sideload saved-password reveal timeout.

Notification diagnostics at `8aefcfea` retry a refused report when the
same background failure is observed again, using the original incident and
timestamp. An accepted report deduplicates; recovery retires the incident.
[Hosted XML at `d0b3ebd1`](https://github.com/holubp/rtkcollector/actions/runs/53200189979)
passes the sink-refusal, deduplication and recovery test in both variants.

The initial Mock GPS request can fail at `beginMockSession` when the
optional observer did not start. The dashboard synthesizes Unavailable but
the normal observer that logs it is absent. [Behavioral RED checkpoint
`a01b0721`](https://github.com/holubp/rtkcollector/actions/runs/53202801845)
extends the service isolation fixture to require exactly one exported typed
warning for enabled Mock GPS, none for Off, no raw failure text and unchanged
receiver recording. Both distributions reproduced the missing warning
on API 29/33 while navigation and byte checks passed. The repair reports
at initial request admission only when Mock GPS is enabled and no observer
exists. Existing observation still owns backend failures when available.
[Hosted GREEN at `4aeb117b`](https://github.com/holubp/rtkcollector/actions/runs/53204541399):
both Kotlin suites passed. Their XML shows the enabled/Off check passed
on API 29/33 in both variants, including byte-exact recording and no leak
of the observer exception text.

The [loopback RED at `8e17e111`](https://github.com/holubp/rtkcollector/actions/runs/53205423888)
showed no operation-level diagnostic after proof rejection, both when the
old source was restored and when its owner had changed. Both variants
passed successful handover and deliberate Stop controls. The service now
reports the typed outcome only after it accepts the rejection receipt,
independently of transport errors and without using the operator message.
Both returned/rejected proof cases, success and deliberate Stop controls
passed in the [hosted XML at `8993c981`](https://github.com/holubp/rtkcollector/actions/runs/53209114161):
18 Rc20RecordingMatrixTest cases per distribution, no skips. The full run
still failed the Sideload saved-password reveal fixture.

The approved RTCM reference also has a stronger service check: through
recording, advisory routing and finalization, verify a split invalid frame
is present at the offset recorded in `events.jsonl`, but is absent from both
RTCM outputs. The pre-promotion quarantine and subsequent valid-frame
checks remain. Both variants reached the offset assertion at `24789f8c`
but found null: the existing fixture installed its fake uploader after the
TX open barrier, after the advisory pipeline had already been created. The
fixture now installs it before Start, as the real setup does before creating
that pipeline; no product change or relaxed assertion. The
[hosted run at `deadfe3d`](https://github.com/holubp/rtkcollector/actions/runs/53214315656)
passed the integrated raw-reference assertion on API 33 and 35 in both
variants, as well as native, paired visual, and all three packaging jobs.
The aggregate held on assurance; this is not newer-source qualification.

Scoped Astra xhigh review of `8993c981` confirmed that rejected RTCM no
longer duplicates payload bytes, and that uncertain ranges are not turned
into raw offsets. It found a distinct pre-dial gap: a fresh competing source
request can be rejected by `prepareSource` while proof is pending, but the
service only publishes the receipt. A replay uses that same receipt and must
not produce an extra diagnostic. [Hosted RED candidate at `20ff9cd1`](https://github.com/holubp/rtkcollector/actions/runs/53209902818)
tests both through the real loopback service fixture. Both hosted suites
reproduced the exact `Fresh pre-dial rejection needs one diagnostic`
assertion (expected 1, got 0). The bridge now distinguishes a fresh terminal
rejection from a cached receipt while synchronized. The service emits
one typed Verbose warning for the former unless Stop is in progress,
without changing receipt publication or dialing. [Hosted XML at `24789f8c`](https://github.com/holubp/rtkcollector/actions/runs/53212504258)
passes all 18 Rc20RecordingMatrixTest cases in both variants. Exact-source
review and the combined release gate are still required.

**Formal conflict (revision approved, implementation pending):** The old CORR-UPLOAD-001
requires exact invalid RTCM bytes as Base64 in `events.jsonl`; SEC-DIAGNOSTICS-001
forbids payloads in session events. On 2027-01-01 human:holubp chose
raw-file references for rejected RTCM and approved CORR-UPLOAD-001 revision
`sha256:8f7a6417605203870939a8a8012bc65a33f77fc6f2d7f6cc242f900b34dbc1e5`
under decision `2027-01-01-rc23-rejected-rtcm-raw-reference`.
The original raw bytes stay in `receiver-rx.raw`; the event carries the
reason, message type when known, length and a proved zero-based offset, or
an explicit unavailable indicator. The old approval and evidence remain
historical; implementation and privacy verification are not yet closed.
Solution-only recording already disallows caster upload.
The [hosted RED candidate at `c7f39a23`](https://github.com/holubp/rtkcollector/actions/runs/53207092074)
removes the old exception from the test expectation; the production writer
still accepts Base64 until the fix. Its hosted assurance context recognizes
both exact approvals. All remaining structural findings are evidence or
matrix bindings, not missing approvals or unmapped code.
Both Kotlin variants reproduced the legacy Base64 emission at the expected
assertion. The repair removes the Base64 exception from event admission
and serialization. It tracks contiguous admitted offsets on the advisory
worker only for raw-enabled upload sessions, writes a numeric reference
or explicit null, and leaves routing and raw capture unchanged. The
companion tests use a real split RTCM frame and cover gaps, receiver
changes, missing admission, out-of-range and offsets above 4 GiB.
The [same hosted XML](https://github.com/holubp/rtkcollector/actions/runs/53209114161)
passes all 6 BaseCasterUploadFrameRouterTest and 11 SessionDiagnosticsTest
cases, without skips, in both distributions. This is scoped GREEN only.

After exact approval: drive the existing router, journal and upload tests
from generated mixed/invalid frames. Require split-frame ranges to resolve
to the original contiguous admitted RX bytes; reject guessed references
after a gap, generation change or absent admission. Require no payload in
serialized events and no invalid frame in the audit or queue. Compute
references in the advisory owner, not the USB capture path. Keep existing
bounded admission and exact raw assertions. Then update the session-format
and NTRIP documentation to match the verified format.

**Files:** inventory from 05; R:`{RecordingForegroundService,RecordingNotificationRuntime,TransferAlarmEvidence}.kt`, A:`{AlarmEffectsRuntime,AlarmAudioReporting}.kt`, M:`mocklocation/MockGpsController.kt`, U:`{receiver/FirmwareHomeAdvisory,alarms/AlarmAudibilityWarningState}.kt`, DT:`+BackgroundDiagnosticCoverageTest.kt`, RT:`SessionDiagnosticsIsolationTest.kt`.

**Interfaces:** same 06 sink; stable typed cause and source revision per producer, not an overlay subscriber.

- [ ] RED `noActivityStillExplainsFailure`: trigger background USB, permission, writer, solution, mock, NTRIP both directions, RTKLIB, speech/playback and notification failures. Assert separate directional evidence, no doubles on Home return and no raw data disclosure.
- [ ] Finish 05 inventory including battery, firmware, DND/mute and setup advisories when actually detected. Keep optional extra Debug detail guarded before construction. Cover logged recovery, background terminal failure and unavailable diagnostic storage.
- [ ] GREEN `fix: retain redacted service and advisory failures without Home`; require no unclassified warning/error row and verify existing UX, alarms and recording continue with a failing sink.

## USB: verify communication without sacrificing recording

### 10. Separate readiness, stream and fix evidence

**Complete:** [53151038553](https://github.com/holubp/rtkcollector/actions/runs/53151038553)
passed all 11 stream-policy cases in each distribution and all 11 shared
health-monitor cases, including the independent corrections watchdog.
The [isolated pre-fix replay](https://github.com/holubp/rtkcollector/actions/runs/53156193743)
at `61054aa5` compiled and failed the expected stream-policy assertions,
including `sparseIsNotCorrupt`, base RTCM and navigation/maintenance separation.
Hardware and integrated recovery remain separately required in Tasks 13 and 18.

**Files:** R:`+ReceiverStreamPolicy.kt`, C:`RecordingHealthMonitor.kt`, RT:`+ReceiverStreamPolicyTest.kt`, CT:`RecordingHealthMonitorTest.kt`.

**Interfaces:** `streamPolicy(family: String, commands: List<String>, mode: SessionMode): ReceiverStreamPolicy` from validated configuration. Expose `accepts(kind: StreamKind): Boolean`, `silenceMs: Long`, `opaque: Boolean`, `expectsPosition: Boolean`. Extend existing health monitor with a defaulted silence threshold and a monotonic unresolved-incident clock.

- [x] RED `sparseIsNotCorrupt`: 30 s periodic-only output permits 60 s silence, mixed 20 Hz + 30 s uses ordinary 10 s; 15 s continuous invalid traffic still fails. At 14,999 ms reopen, fail at 15,000, not 29,999. Parser backlog alone is not corruption.
- [x] Classify checked UM980 binary/ASCII, UBX, NMEA, observations-only and base RTCM outputs; exclude maintenance responses, GGA sent to caster and unrelated secondary traffic. Explicit no-fix navigation proves stream only. Use fastest recognized required periodic stream with `max(10_000, 2 * periodMs)`; unknown cadence on known framed families keeps RC22 validation. Only genuinely opaque byte capture can use protected sustained RX. No script mutation or new required fields.
- [x] GREEN `feat: classify receiver stream proof and sparse silence budgets`; cover imported, empty, renamed and on-change-only scripts; preserve correction watchdog independence.

### 11. Observe provisional reads safely

**Files:** C:`CaptureRuntime.kt`, R:`{+ReceiverVerificationTap,ReceiverRecoveryOwnership}.kt`, CT:`CaptureRuntimeTest.kt`, RT:`+ReceiverVerificationTapTest.kt`. Use C:`RoverAdmission.kt` and M:`receiver/FirmwareProtocol.kt`.

**Interfaces:** add optional pre-read token supplier and post-append hook `(Long, RxAdmission, Long, ByteArray) -> Unit` (attempt, admission, monotonic receipt, bytes) for **both** normal and provisional reads. `ReceiverVerificationTap.arm(generation: Long, attempt: Long, firstOffset: Long)`, `offer(attempt: Long, admission: RxAdmission, receivedMs: Long, bytes: ByteArray)`, `close()`. Define `enum class RateProof { VERIFIED, ABSENT, INCONCLUSIVE }` here; publish it via an attempt-owned bounded mailbox for 12, never a general callback into the service.

- [x] RED `provisionalReadOnlyReachesVerificationAfterAppend`: first record raw, then tap, no normal fanout; disabled raw still advances admission. `lateReadCannotAnswerNewProbe`: old read completes after arm, split sync crosses boundary, dropped chunk, stale valid packet and embedded VERSION text all fail. Require `assertNotEquals(RateProof.VERIFIED, staleProof)` and `assertContentEquals(input, savedRx)` on raw-enabled paths.
- [x] Snapshot attempt before transport read. After successful raw append or intentional no-raw admission, offer to a bounded, non-waiting worker before the provisional early return. Tag by session-scoped owner, handle generation, monotonic attempt and admission cursor. Reset framing across holes; reject obsolete, untrusted or overflowed proof. Loss of verification capacity means unknown, not receiver corruption. No retained session writers, second USB reader, parser or blocking callbacks on RX.
- [x] GREEN [53101976389](https://github.com/holubp/rtkcollector/actions/runs/53101976389): 18 capture tests and 9 tap tests on both distribution variants where applicable; service wiring in 13. `feat: verify provisional input without publishing it as live data`; test worker stall, saturation, throw, Stop, physical replacement and fatal append failure, RX/TX bytes unchanged.

### 12. Verify only the two configured UM980 rates

**Complete:** [53100529261](https://github.com/holubp/rtkcollector/actions/runs/53100529261)
executed the pre-fix suite and failed the expected negotiation assertions,
including missed first switch and at-target startup. The ordinary suites in
[53156181764](https://github.com/holubp/rtkcollector/actions/runs/53156181764)
passed all 10 negotiation, five baud transition and four firmware protocol
cases per variant without skips. This includes delayed boot and cancellation
while an init write is blocked. Device behavior remains separately required
by Tasks 13 and 18.

**Files:** R:`{+Um980LinkNegotiator,Um980BaudTransition}.kt`, M:`receiver/FirmwareProtocol.kt`, RT:`{+Um980LinkNegotiatorTest,Um980BaudTransitionTest}.kt`, T:`receiver/FirmwareProtocolTest.kt`.

**Interfaces:** `Um980LinkNegotiator.runAttempt(plan: Um980BaudTransitionPlan, port: LinkPort, current: () -> Boolean): LinkResult` on initialization worker. Port binds 11 and TX owner: `checkRate(baud: Int, timeoutMs: Long): RateProof`, `send(stage: String, commands: List<String>)`, `switchHost(baud: Int)`, `drain()`. Results: configured, retry, cancelled; propagate fatal storage/invalid plan. Rate proof: verified, absent, inconclusive.

- [x] RED `missedFirstSwitchRecoversBeforeWatchdog`: 230400 -> 921600, ignore first switch, pass corrupt bytes, recheck both rates before resending. Require `assertTrue(firstRetryMs in 1L..14_999L)` on responsive I/O. `alreadyAtTargetStillInitializes`: no duplicate switch, init and mode run in order.
- [x] Prefer fresh validated passive evidence. For an authorized UM980 transition only, use the existing read-only framed `FirmwareProtocol.forFamily("um980")` VERSIONA query/decoder with a 1,500 ms single reply budget when needed. Arm on the pre-wire boundary, reject echoes, stale/partial/invalid replies and model mismatch. Do not use the maintenance substring heuristic. No probe on unrelated devices, no profile edits or persistent changes.
- [x] If at initial rate, preserve init -> configured device switch -> existing 500 ms settling -> non-purging host change -> recorded drain -> target proof -> mode/log commands. If target already verified, omit only redundant switch steps. Verify quiet pre-log profiles without requiring navigation. Cancel between stages, retry paced via existing owner, no blind replay on an unverified port. Keep single-rate and explicit persistent procedures distinct.
- [x] GREEN `feat: verify UM980 readiness and operating baud adaptively`; fake both rates, delayed boot, same baud, quiet receiver, wrong model, blocked write, delayed parser and cancellation at every boundary.

### 13. Keep one stoppable session across startup and reconnect

**Scoped Astra re-review of `6eca88b7`:** Open findings: retain the IN ticket
while native cancellation is outstanding; distinguish a checked, historical
interval break from fresh recovery; retain selected-source fixes even when
secondary navigation or observations also arrive; use frame-start receiver
receipt for position freshness, completion for stream evidence; latch first
RX and first qualified stream without watchdog races and resolve equal-clock
loss only with a proven byte boundary; keep alarm RTKLIB receipts for the
configured interval without extending Android mock freshness. No new blocker
found in consent guidance or managed focus construction.
[Pre-fix service tests](https://github.com/holubp/rtkcollector/actions/runs/53172623628)
at `8392558c` failed at the intended byte-admission and corruption assertions,
on API 33 and 35 in both distributions. `5c2c5771` separates the historical break from active
recovery; `e9ddd6e7` keeps polling the owned USB ticket beyond the normal
retirement interval if cancel is still executing. Green evidence is pending.
Subsequent fixes separate the alarm retention window from Mock GPS
(`ccbd7d97`), retain selected receiver source and first-byte age (`9a3f21d4`),
and anchor same-handle recovery to its first proven receipt (`00f0d4a9`).
[Hosted results at `3413bf42`](https://github.com/holubp/rtkcollector/actions/runs/53173174895)
passed the delayed-IN and interrupted-corruption tests after both fixes, on
API 33 and 35 for Sideload and Google Play. They reproduced the 5 s RTKLIB
alarm receipt cap in both variants before `ccbd7d97`. This is not qualification
of the subsequent recovery-proof and diagnostics changes.
[Reports at `d78c8cd6`](https://github.com/holubp/rtkcollector/actions/runs/53173514532)
passed the RTKLIB delayed-fix regression on both API levels and distributions,
including alarm expiry at the original observation deadline. The only test
failures in that run were the expected pre-fix mixed BESTNAV/GGA assertions.
At `9a3f21d4`, [both variants](https://github.com/holubp/rtkcollector/actions/runs/53173956674)
passed all 148 service test cases, including both mixed-message orders.
The [next split-frame suite](https://github.com/holubp/rtkcollector/actions/runs/53175108102)
passed the stale/pre-loss position cases; a separate RTKLIB fixture could
advance a synthetic deadline before the reducer processed the receipt.
That fixture now waits for the actual reduction and advisory receipt.
Promotion now claims a still-fresh, still-owned verifier result (`42156553`).
The RTKLIB join also rechecks when the parser indexes the observation after
the native result (`a15a4cc4`), without waiting or adding a capture consumer.

**Scoped Astra closure at `3d9ee6fd`:** RTKLIB alarm receipt retention and
the native-first join are closed in source, not on hardware. Five findings
remain: false/throwing native cancel can still lose a late IN completion;
provisional checked frames must break corruption without clearing an alarm;
claim must fence against already-admitted newer reports and distinguish first
stream from freshest checked stream; an evicted frame-start receipt must
invalidate older same-source position proof; same-handle boundary and first
receipt must be latched atomically (including the opaque stream milestone).
For provisional corruption, [pre-fix](https://github.com/holubp/rtkcollector/actions/runs/53179568160)
at `09cd3faa` and [post-fix](https://github.com/holubp/rtkcollector/actions/runs/53179583549)
at `b1bfe7fc` failed and passed respectively on API 33 and 35 in both variants.
Both combined runs still failed unrelated Mock GPS and credential test fixtures.
Next: confirm other results and repair the USB
cancel outcome without allowing replacement to displace an owned buffer or
making Stop depend on an unbounded native wait.
The receipt-eviction regression feeds a full newer BESTNAV no-fix one byte
at a time in each verifier mode. [Pre-fix](https://github.com/holubp/rtkcollector/actions/runs/53179839295)
at `8d21967a` and [post-fix](https://github.com/holubp/rtkcollector/actions/runs/53179911273)
at `625cdd72` failed and passed respectively in both variants. The fix records newer source and offset without
inventing a timestamp or presenting an older solution as current.
The [pre-fix](https://github.com/holubp/rtkcollector/actions/runs/53180108581)
at `7b2bf150` and [post-fix](https://github.com/holubp/rtkcollector/actions/runs/53180243976)
at `8b860234` cover an admitted newer fix/no-fix and freshness from the
latest checked frame while retaining the first stream milestone. The
initializer waits up to 500 ms against a fixed prefix; the USB ownership
fence rechecks the prefix without waiting. All three post-fix checks passed
in both variants' XML; this does not cover the newer fault/suffix cases below.
Reports from [53178419625](https://github.com/holubp/rtkcollector/actions/runs/53178419625)
failed on both distributions in the correction-solver reflection fixture
(obsolete constructor) and the saved-password dialog test (wait unsynchronized
with Compose). Both corrected fixtures passed in [53180445204](https://github.com/holubp/rtkcollector/actions/runs/53180445204)
in both variants (Mock GPS on APIs 29 and 33); the aggregate qualification
and its separate assurance job did not pass.
At `a057e41a`, the receiver admission CAS binds the same-handle recovery
boundary to each read, including ones whose append finishes after the
watchdog updates. A delayed pre-boundary read at the same clock tick cannot
qualify. Opaque-stream recovery emits the milestone at the sustained receipt.
[Hosted checks](https://github.com/holubp/rtkcollector/actions/runs/53180838467)
are pending. No new reader, parser or blocking call runs on raw capture.
Failed native cancellation now keeps the ticket and its buffer while any
other endpoint or cancel call could still be using the handle. When all are
quiescent, the completion owner makes a final drain and closes the native
connection before relinquishing an uncancelled request. A failed close can
retry without allowing another owner. [Service pre-fix](https://github.com/holubp/rtkcollector/actions/runs/53181080963)
at `69e87846` and [post-fix](https://github.com/holubp/rtkcollector/actions/runs/53181264376)
at `2894936c` cover the late-IN ownership regression. The post-fix XML
passed both distributions on API 33 and 35 and the throwing-cancel/transient
close case; an unrelated initial SAF audit fixture failed on API 33.
Scoped Astra review of the five repairs was requested at that
commit; no exact final review or hardware validation is implied.
**Scoped Astra follow-up at `2894936c`:** Provisional corruption continuity,
receipt eviction and atomic same-handle admission are closed in source.
Do not promote: native queue closure still needs to wait for submission
return even after a completion is visible, and both cancel outcomes need
registration until completion or definitive close. Promotion also needs
to reject proof before a more recent confirmed fault and to carry a
position admitted after the prepared prefix through promotion exactly once.
The two remaining groups still require repair, hosted regressions, and
independent verification.
Native close ordering now treats either cancel result as nonterminal and
waits for OUT submission to return even when its completion was reaped.
[Pre-fix](https://github.com/holubp/rtkcollector/actions/runs/53182468318)
at `3158ccdc` and [post-fix](https://github.com/holubp/rtkcollector/actions/runs/53182509501)
at `3e922fdd` reproduce and pass respectively on API 33 and 35 in both
variants, with exact raw bytes and no early replacement. The post-fix
combined lane failed the unrelated altitude-less base export fixtures.
At `e43b1502`, a confirmed provisional protocol fault fences the claim by
the checked byte boundary. A frame must begin at or after that boundary:
neither appended noise nor a still-young older proof can clear the alarm.
The initializer checks it before preparing promotion and again under ownership
at claim. [Hosted evidence](https://github.com/holubp/rtkcollector/actions/runs/53182799109)
is pending. At `5ce9b6c1` the same reader seals the last provisional byte
at its first live read; the existing verifier can deliver newer position
evidence once to the watchdog, with original position receipt and a newer-live
evidence guard. It expires after 2 seconds and never gates raw capture or feeds
RTKLIB or Mock GPS. The [hosted run](https://github.com/holubp/rtkcollector/actions/runs/53183416354)
includes tests for a report split across claim, one-time consumption, expiry
and same-clock ordering in the alarm policy. Scoped Astra re-review requested;
neither review nor hosted tests imply physical validation.
**Scoped Astra review at `5ce9b6c1`:** Both USB retirement traces are closed
in source. Receiver promotion still needs own verified corruption before the
watchdog consumes it, first post-fault timing, source-specific live no-fix
ordering, and a frame split at the actual provisional/live boundary.
`8e4443f8` adds the verifier's own checked-byte fault cursor and latches
the first qualified post-fault receipt separately from latest freshness.
[Hosted checks](https://github.com/holubp/rtkcollector/actions/runs/53184230091)
are pending. Next: ensure a newer live no-fix supersedes the same source
without using solver or other-source timestamps as a blanket veto; complete
the split frame only in the bounded alarm tap.
`d882cc38` advances the live watermark for checked device reports by
source and completed read offset even when the candidate or its first-byte
time is absent. RTKLIB does not advance this receiver watermark. At
`78d7cad0`, a bounded alarm-only tail can finish a frame whose first byte
was provisional. Frames starting live are excluded from the handoff; raw
and ordinary advisory routing are unchanged. The regression splits BESTNAV
at the actual seal and adds new live GGA in the same read. [Hosted checks](https://github.com/holubp/rtkcollector/actions/runs/53184809064)
include both repairs and corrected base export fixtures (`f816023a` supplies
the required altitude; the earlier failure happened before cache or delivery).
The Mock GPS isolation fixture at `e43b1502` also observed a stale
provisional stream-wait message once recording was live. At `b836c363`,
the verified receiver cleanup and initial RECORDING publication use one
visible state change. [Hosted validation](https://github.com/holubp/rtkcollector/actions/runs/53185195396)
includes an ownership fixture that inspects the verified state passed to the
startup publication and compares the resulting raw artifact. Kotlin, native,
visual, debug APK and both release variants passed; assurance and the
aggregate did not.
**Scoped Astra review at `78d7cad0`:** The old proof racing the watchdog
and live no-fix versus unrelated RTKLIB ordering are closed in source.
Still open: checked corruption must not advance into an undecided frame
prefix; an over-deadline tail must not produce recovery speech even when
decoded before the next watchdog tick; correlate the first valid post-fault
frame with the current communication incident, not the pre-fault initialization
attempt. The hosted checks and field tests are separate from this source review.
At `b5d7a212`, the watchdog and verifier use the decided protocol cursor
rather than the end of a read that still holds a partial frame. The handoff
rejects input at or beyond its deadline by original receipt, and promotion
uses the recorded incident owning the qualified first-stream receipt.
[Hosted XML](https://github.com/holubp/rtkcollector/actions/runs/53199137259)
passes the tail deadline, intervening-incident journal and corruption replay
cases in both distributions. The full Kotlin job failed the earlier battery
fixture on API 33 and the sparse-partial fixture on API 33/35 in both
variants. The latter was waiting for a nonzero invalid count from an undecided
prefix. The revised fixture waits for the processed cursor, expects zero
confirmed corruption, and checks raw bytes and no reopen; hosted validation
is pending. The prior `78d7cad0` run passed both Kotlin suites, timed load,
native, visual, debug APK and both release variants; assurance still failed.
The later diagnostics-tier run failed the separate background-battery
fixture on API 33 in both variants; do not treat that run as a full pass.
The [rerun at `5b4452a8`](https://github.com/holubp/rtkcollector/actions/runs/53199716960)
includes the improved battery fixture. Astra's follow-up on `b5d7a212`
closed the receipt deadline and incident binding in source, but found that
the initializer could rearm the decoder while it still held the first
post-fault frame header. That discards verification evidence, not recorded
bytes. The [behavioral RED checkpoint at `dd78ebe6`](https://github.com/holubp/rtkcollector/actions/runs/53200456828)
uses the initializer's extracted, otherwise unchanged promotion loop with
a tail delivered during its wait. Both hosted report XMLs failed at the
expected promotion assertion after checking the retained frame header.
The repair preserves the intact decoder while eligibility is pending and
rearms only on lost continuity, using the existing bounded waits on the
initializer. The paired overflow fixture requires a genuine rearm and the
original receipt of the next valid frame. Recheck Stop/ownership and exact
raw continuity in hosted tests; hardware validation remains independent.
[Combined fix run at `b4a265ce`](https://github.com/holubp/rtkcollector/actions/runs/53202430892)
passed both full Kotlin suites, including the split-frame, genuine continuity
gap, sparse-frame and password-dialog cases (executed XML in both variants).
Timed load and the final exact-candidate gate are separate.
At this SHA, both release variants, debug APK, native, visual comparison
and timed load also passed. The aggregate still failed assurance at this
pre-approval source revision.
Astra rechecked `b4a265ce` and closed the split-frame finding in source:
the existing attempt remains intact, a stale witness cannot promote, expiry
and ownership are rechecked at claim, and the initializer waits without
adding work to byte-exact capture. This is not the final candidate audit
or physical evidence.

**In progress (Kepler, controller):** c51bf9e7 integrates provisional, one-reader startup/reconnect and typed alarm/position hooks. 2afb13fa fixes a constructor-order mismatch. The ordinary suites in [53108205143](https://github.com/holubp/rtkcollector/actions/runs/53108205143) passed after 59d41190 corrected the three service fixtures; the combined run failed the separate allocation gate. c432a6a5 preserves one acknowledgement across provisional re-detach. The replay now tests each observed invalid-byte count against the 15 s deadline, a late frame from the old attempt and fresh no-fix recovery. Actual receiver field checks and independent review remain open.

**Files:** R:`{RecordingForegroundService,RecordingStartupOwner,ReceiverRecoveryOwnership,RecordingServiceState}.kt`, A:`RecordingAlarmEvidence.kt`, RT:`{RecordingStartupOwnerTest,ReceiverRecoveryOwnershipTest,RecordingServiceStateUsbRecoveryTest,RecordingForegroundServiceTest,+ReceiverRecoveryTraceTest}.kt`, AT:`RecordingAlarmEvidenceTest.kt`.

**Interfaces:** 10-12 consumed by `initializeRecording`, `tryReconnectUsb` and the existing capture loop. Add `ReceiverAlarmRecovery.streamVerified(receivedAt: Long): Boolean`; reopened handle, verified rate, verified stream and position remain separate.

- [ ] RED `detachDuringAdmittedStartKeepsLease`: detach after opening session, recover twice, assert one session/reader/writer set and one startup publication. `corruptionNeverClearsConnection`: replay generated 66,470 and 71,487 invalid-byte intervals over 15 s, never clear at 10 s. Follow with valid no-fix, then fix or Stop.
- [ ] Preserve preflight, device/permission validation and fatal failure paths. Replace unconditional STARTING detach failure **only** after authorized open/session admission. Retire startupUsbRx before provisional handoff; ensure `assertEquals(1, sessionOpenCount)` and `assertEquals(1, maxSimultaneousReaders)`; reject late initialization by lease and read revision. Transfer the one-time startup continuation to the current verified handle; never republish from the stale first revision. A transient failure remains initializing/degraded and stoppable. Retain the reader and recorder; no second solver, intake or upload. Do not wait for proof on captureLoop or under runtimeLock. Preserve single TX admission, consent pacing, per-generation audit and cancellation-close. Keep the 15 s deadline monitored on a service-owned timer even in the startup/provisional branches which skip normal loop health checks.
- [ ] Wire provisional verification even when no init TX is needed. Publish negotiated transport separately from stream health. Apply 10 on fresh receipt without relying on selected screen engine. Keep loss during invalid traffic, count unresolved time including retries, diagnose observer failure separately. Emit actual staged status, not "reconnected" on command completion. Gate correction writes on ownership; preserve already-running network intake. Never open upload without existing safety conditions.
- [ ] GREEN `fix: preserve admitted recording through verified USB recovery`; test timeout, consent denial, wrong device, simultaneous console/correction TX, stopped and open Stop dialog, recovery during background operation, unrelated base/rover/RTKLIB paths, shutdown and real storage failures.

## Alarm delivery and evidence

### 14. Persist and edit the two new receiver phrases

**Complete:** [53101511045](https://github.com/holubp/rtkcollector/actions/runs/53101511045) verified 7 native editor/preview and 10 UI-model tests per distribution at the phrase editor checkpoint. [53103867068](https://github.com/holubp/rtkcollector/actions/runs/53103867068) verified 36 store tests per distribution without skips, including local round trip and backup exclusion on API 26, 27 and 33. Preview display strings are redacted; the alarm diagnostics model carries identifiers and delivery state, not the custom phrases. Actual spoken delivery and hardware evidence remain Tasks 15/16/18.

**Files:** A:`{AlarmDefaults,AlarmModels,AlarmSettingsStore}.kt`, U:`alarms/{AlarmCategoryEditor,AlarmSettingsScreen,AlarmSettingsUiModel,AlarmPreview}.kt`, AT:`{AlarmSettingsStoreTest,AlarmSettingsUiModelTest}.kt`, UT:`alarms/AlarmSettingsRenderTest.kt`.

**Interfaces:** extend the snapshot with `communicationFailureText: String` and `waitingForPositionText: String` under CONNECTION_LOST only. No ninth category.

- [x] RED `oldSnapshotPreservesCustomSpeech`: legacy and v1 absence default to "GPS receiver communication failed. Attempting recovery." and "GPS receiver reconnected. Waiting for position." without overwriting existing phrases or toggles.
- [x] Add independent standard editors, 180-character limit, blank/default, reset and preview, preserving local-only storage and revision fences. Keep global voice/rate, category switches, both base suppressions, expand/collapse, existing future-version rejection and exclusion from profile exports.
- [x] GREEN `feat: customize communication failure and waiting phrases`; verify round trips, migration, previews, unavailable voice, large text and no text in export/logs.

### 15. Speak the right recovery once

**In progress (Nash, controller):** e45fd406 integrates typed cue identities, first accepted playback notification, deadline cancellation and position follow-up policy. [53104685282](https://github.com/holubp/rtkcollector/actions/runs/53104685282) passed 17 cue-queue and 31 alarm-policy cases per distribution with no skips. Recheck after the integrated receiver/fix adapter and telemetry from Tasks 13/16, including actual playback outcomes and hardware.

At `0f1ab661`, [hosted test reports](https://github.com/holubp/rtkcollector/actions/runs/53170176942)
show 138 RecordingAlarmServiceTest cases in each distribution with zero
failures, errors or skips. This includes checked position suppressing the
same-handle waiting cue and correction-handover commit fencing tentative
RTKLIB positions, each on API 33 and 35. This is not a device-audibility or
whole-candidate assurance result.

**Files:** A:`{RecordingAlarmEvidence,RecordingAlarmPolicy,RecordingAlarmController,AlarmModels,AlarmCuePolicy,AlarmCueQueue,AlarmEffectsRuntime,AlarmNotificationPublisher,AlarmStateBroadcaster}.kt`, R:`RecordingForegroundService.kt`, U:`dashboard/AlarmWarningMapping.kt`, AT:`{RecordingAlarmPolicyTest,RecordingAlarmControllerTest,AlarmCueQueueTest,AlarmEffectsRuntimeTest}.kt`, RT:`RecordingAlarmServiceTest.kt`.

**Interfaces:** keep `RecordingAlarmEvidence.CONNECTION` identity fixed. Extend `AlarmCommand.CauseRaised` with `receiverFault: ReceiverFault? = null` (DISCONNECTED or UNDECODABLE) and `CauseRecovered` with `positionExpected: Boolean = false` for receiver recovery. Carry fault into AlarmRow, notification and Home mapping without changing action tokens. Reconcile with `AlarmCommand.Position` from the current selected-engine generation before dispatch; never infer state from strings. Key waiting delivery by episode plus playback attempt; distinguish queued, started and played using existing completion fences.

- [ ] RED `oneIncidentAcrossRetryAndCauseChanges`, `fixAt4999And5000`, `fixDuringSynthesisOrPlayback`: assert exact ordered cues, one Ack target, no repeated loss and no fictitious position incident. After delivered waiting and fix at 4,999 ms, `assertEquals(listOf("Position acquired again."), followUp)`; before dispatch `assertEquals(listOf("GPS receiver reconnected."), recoveryPhrases)` instead.
- [ ] Disconnect immediately or raise communication failure on task 10's persistent invalid-stream deadline. Update detail without new sound/revision invalidating Ack. On verified stream remove live effects; announce only when eligible (warning played or Ack, speech and recovery enabled). Use ordinary recovery with fresh position or none expected, otherwise the new waiting phrase. Never reuse stale positions or announce ordinary Start.
- [ ] Recheck before audio dispatch, replace stale pending words, invalidate late callbacks. After prior fix restart 1-60 s grace (default 5 s). If waiting played, suppress only duplicate loss speech, not the position notification or configured beep. Close that spoken wait once with the position recovery phrase even inside grace, honoring position speech/recovery settings. If fix arrives mid-playback, reconcile on completion, never overlap or double-announce. Do not synthesize follow-up when cancelled, never armed, stopped or disconnected again.
- [ ] GREEN `fix: tie receiver speech and acknowledgement to verified recovery`; exercise all eight categories, independent failures, relaunch, generation retirement, no-fix startup, active RTKLIB and mock, terminal failure, DND/mute, Bluetooth and both base modes.

### 16. Make the field timeline reconstructible

**Complete (automated checkpoint):** [Both hosted suites at `b4a265ce`](https://github.com/holubp/rtkcollector/actions/runs/53202430892)
pass the two-interruption Minimal/Debug replay on API 29/33, the wall-clock
rollback and synthesis/result ordering cases, the blocked journal/audio
isolation cases, and the intervening incident's first verified stream.
The physical and acoustic measurements remain mandatory in Task 18.
2afb13fa wires capture and alarm milestones into the live service and session
journal. 14b86633 adds applied-alarm evidence, owner-bound playback attempt
identifiers and cancellation.

The [hosted replay at `6ac18ffa`](https://github.com/holubp/rtkcollector/actions/runs/53176143216)
passed both distributions on API 29/33. It reconstructs two service
recovery attempts under Robolectric from Minimal and session events, including completed
playback on the first, cancellation at confirmed Stop on the second, no
invented fix or player start, and unchanged receiver bytes. Both
distributions also passed the timeline, storage-isolation and audio-isolation
suites. This is a simulated delivery callback, not acoustic or hardware
evidence. The optional diagnostic-level changes still need hosted verification.
At `1a2feef9` the same live fixture also runs at Debug and asserts that
the two interruptions' provisional phases are in optional runtime logs
only, with essential stage and exact raw assertions unchanged.
[Hosted verification](https://github.com/holubp/rtkcollector/actions/runs/53185410099)
executed and passed both named Minimal and Debug cases on API 29 and 33
in both distributions (test report XML); the combined job failed the
separate battery test on API 33. The exact candidate and physical checks
remain open.

**Files:** D:`{DiagnosticsModels,SessionDiagnostics,+RecoveryTimeline}.kt`, R:`RecordingForegroundService.kt`, A:`{AlarmEffectsRuntime,AlarmClipPlayback,Media3AlarmClip}.kt`, DT:`+RecoveryTimelineTest.kt`, RT:`{RecordingAlarmIsolationTest,SessionDiagnosticsIsolationTest}.kt`.

**Interfaces:** `RecoveryTimeline.mark(stage: RecoveryStage, generation: Long, attempt: Long, elapsedMs: Long)` -> 06 bounded evidence with session correlation, wall and monotonic time. No raw fields or speech content.

- [x] RED `minimalCanExplainBothInterruptions`: reconstruct access, rate attempt/result, command completion, first RX, first valid stream, first selected fix, alarm onset/Ack/clear, player start/outcome from Minimal and capture milestones from session events. Missing fix at Stop stays unknown. Simulate wall-clock jump.
- [x] Wire stages at their owners (13, 15, player callbacks), not at UI refresh. Separate queue, synthesis, player-confirmed start, finish, failure and cancellation; unknown start stays unknown. No claim about physical insertion or acoustic output. Verbose adds retry timing and cause, Debug adds bounded stage detail. Never retain writers after seal.
- [x] GREEN `feat: correlate receiver recovery and speech delivery evidence`; require no duplicate first milestones, no logging at every fix and no effect on RX with unavailable audio or diagnostic worker.

### 17. Quantify logging overhead and recording isolation

**In progress (controller):** 077f315a implements the fail-closed comparator; 4d38aa71 adds the deterministic schedule, independent fingerprints and frame checks, passed in both variants on [53103867068](https://github.com/holubp/rtkcollector/actions/runs/53103867068). The two held-sink/storage-fault tests passed in both variants on [53104685282](https://github.com/holubp/rtkcollector/actions/runs/53104685282). f93a0ae4 adds the timed producer and required hosted comparison; 2afb13fa fixes a compile-target file API mismatch.

[53108205143](https://github.com/holubp/rtkcollector/actions/runs/53108205143) reached the timed step after the ordinary Kotlin suites passed with the recovery fixture updates from 59d41190. The timed artifact contains all 15 trials and six fault files. The unchanged comparator rejected the candidate: median Verbose allocation rate was 3,211,410 bytes/s above Minimal versus the 1,048,576 bytes/s limit. Compare allocation in the export of primed journals first (250 KB Minimal, 2.5 MB Verbose/Debug); retain rotation/export load, redaction and every acceptance limit.

[53151038553](https://github.com/holubp/rtkcollector/actions/runs/53151038553) measured 1,365,273 bytes/s above Minimal after removing duplicate export parsing and encoding (93ceb136); the unchanged allocation gate still failed.

[53153695545](https://github.com/holubp/rtkcollector/actions/runs/53153695545) passed the unchanged comparator at `7c799acd` with strict streaming export parsing. The SHA-bound artifact includes 15 timed trials, six fault cases and the comparison. Verbose paired median deltas: append p99 -1,082 ns, inter-read p99 +7,014 ns, CPU +0.10 percentage points, allocation +638,125 bytes/s. Debug allocation was +638,154 bytes/s. This qualifies the measured slice, not the aggregate at this SHA, a later candidate, or physical-device performance.

[53161510239](https://github.com/holubp/rtkcollector/actions/runs/53161510239)
at `f69e68b6` passed the 15 trials and six fault cases with the production
receiver-verification hooks active and all 98,880 expected RX bytes checked
in every trial. Verbose paired median deltas: append p99 -10,460 ns,
inter-read p99 -21,124 ns, CPU +0.05 percentage points and allocation
+637,095 bytes/s (+637,161 for Debug). Both release variants, debug APK,
native replay and visual checks passed. Assurance did not pass. Rerun after
the receiver recovery fixes; this does not prove device-level overhead.

[53173956674](https://github.com/holubp/rtkcollector/actions/runs/53173956674)
passed at `9a3f21d4` after the receiver source and first-byte age fixes.
The SHA-bound report contains 15 normal trials and six fault cases.
Paired Verbose medians: append p99 +3,577 ns, inter-read p99 -747 ns,
CPU +0.05 percentage points and allocation +638,324 bytes/s
(+637,991 for Debug). The Kotlin lane passed; the assurance lane did not.
Repeat the gate on the exact final candidate.

[53180838467](https://github.com/holubp/rtkcollector/actions/runs/53180838467)
passed the Kotlin lane, native and visual comparison at `a057e41a`.
The unchanged timed comparator again accepted 15 trials and six fault
cases with 98,880 checked receiver bytes per trial. Verbose paired median
deltas were append p99 -2,614 ns, inter-read p99 -166 ns, CPU +0.05 percentage
points and allocation +638,088 bytes/s (Debug +637,584 bytes/s). Assurance
did not pass; this predates the final cancellation and position handoff
changes.

The [timed gate at `b4a265ce`](https://github.com/holubp/rtkcollector/actions/runs/53202430892)
passed with the split-frame receiver fix. The SHA-bound comparison has
15 trials and six fault cases; every trial checked 98,880 receiver bytes
and every fault case preserved them with no diagnostic waits or stalls.
Verbose paired median deltas: append p99 +59 ns, inter-read p99 -17,801 ns,
CPU effectively unchanged, and allocation +638,838 bytes/s. Debug overhead
was +638,292 bytes/s. The required limits were unchanged. This verifies the
measurement at that SHA, not the current release candidate or phone behavior.

[The next timed run at `4aeb117b`](https://github.com/holubp/rtkcollector/actions/runs/53204541399)
also passed the unchanged gate after the Mock GPS diagnostics fix.
All 15 trials and six fault cases are present, with 98,880 receiver bytes
per trial. Verbose paired median deltas: append p99 -2,285 ns, inter-read
p99 -4,069 ns, CPU +0.65 percentage points and allocation +638,146 bytes/s.
Debug allocation was +637,970 bytes/s. No diagnostic waits or stalls were
reported in the fault cases.

The [next complete timed comparison at `deadfe3d`](https://github.com/holubp/rtkcollector/actions/runs/53214315656)
also passed the same thresholds with 15 trials and six fault cases. Verbose
paired medians were append p99 -672 ns, inter-read p99 -1,479 ns, CPU +0.10
percentage points and allocation +638,046 bytes/s. Debug allocation was
+637,024 bytes/s. Changes to diagnostic export and recovery after this SHA
require an exact-source rerun; these are not device measurements.

**Files:** RT:`+DiagnosticCaptureLoadTest.kt`, DT:`+DiagnosticLoadFixture.kt`, `tools/+compare_diagnostic_load.py`, `tools/test_check_android_test_compilation.py`, `.github/workflows/android.yml`.

**Interfaces:** real capture/admission and diagnostics paths with synthetic transport and clocked load -> per-mode JSON samples under `app/build/reports/rc23-load/`; `python3 tools/compare_diagnostic_load.py app/build/reports/rc23-load` on hosted runner. Bind inputs, run order and results to candidate SHA.

- [ ] RED `test_load_gate_fails_closed`: missing measurements, zero denominator without absolute floor, changed byte digest, unreported loss, producer waiting for logger, and each budget excursion fail. Exercise reader progress while the diagnostics sink is deliberately held, independently of timing comparisons.
- [ ] Generate deterministic 20 Hz BESTNAVB, 2 Hz observations and 1 Hz mixed RTCM input, interleaved TX, 10 distinct actionable incidents/s plus 100 repeats/s. After warmup, use five paired 20 s runs per level, rotating order on one runner, identical byte schedules and 5 ms/diagnostic sink delay. Include timed export, rotation and a separate overload/failing-storage case. Run the timed matrix once in the existing required kotlin-tests job with `sh gradlew :app:testSideloadDebugUnitTest --tests org.rtkcollector.app.recording.DiagnosticCaptureLoadTest --rerun-tasks --no-parallel` and `RC23_TIMED_LOAD=1`, after full-suite report and native visual artifact uploads. Require the report path and comparator to succeed, including release qualification. Keep the existing eight-job aggregate intact. The ordinary suites always exercise the deterministic isolation assertions; the timed step is mandatory for RC23 on Actions, never silently skipped when measurements are missing. Preserve prior source rebuild eligibility only by reviewed exact tag/SHA policy, never a branch or missing-file bypass. Use monotonic capture timestamps, process CPU, JVM thread allocation counters and queue/loss metrics; no emulator or hardware inference.
- [ ] Require identical SHA-256 and lengths by RX/TX/correction stream, no diagnostic waits or stalls, zero missed distinct incidents under normal load, exact repeat totals, bounded queues and explicit overflow on overload. Report per trial and paired medians for all levels. Set Verbose minus Minimal limits before measurement: p99 append latency +2 ms, p99 inter-read gap +5 ms, CPU +5 percentage points of one core, allocation rate +1 MiB/s. Publish maxima too. Debug must pass correctness/isolation; report its costs separately. Missing samples or regressions block; diagnose noise without selecting the best trial.
- [ ] GREEN `test: measure bounded diagnostics under concurrent capture`; archive raw measurements, comparison, and fault-injection results. Require successful comparison in the aggregate and inspect the first real device evidence separately.

### 18. Qualify the combined RC23 candidate

**Independent source verdict for `6455423d`: changes required.** Astra xhigh
reviewed the full RC22-to-RC23 delta and confirmed the pre-dial rejection
fix. The hosted context had no structural findings; that is not a semantic
pass. Keep all six findings open until their behavioral checks and independent
re-review. Do not tag or sign while a blocker remains.

- [ ] P1, USB: if provisional proof expires or predates the fault, bound
  the opportunity to finish a retained frame, then retire that handle.
  Exercise no-tail recovery, one session and reader, and byte-exact RX.
- [ ] P1, Home: the admitted cold Start must expose session-bound Stop
  before stream verification. Exercise Home opening, dismissal and
  confirmed dispatch, not only an already-confirmed service intent.
- [ ] P1, export: synthesize an RC22 essential fallback with rejected
  RTCM payload and a private exception path. Project legacy records onto
  safe typed evidence, check Minimal export and preserve the original.
- [ ] P2, USB guidance: emit one typed essential record at ambiguous
  recovery, without Home or private device identifiers.
- [ ] P2, USB stalls: preserve first occurrence, incident-keyed repeats
  and recovery flush in the production service path.
- [ ] P2, Home: test production-generated occurrence keys across warning
  recovery and reappearance; use the approved Debug icon in production.

The independent implementation dispatch for the UI slice was rejected by
the tool's thread limit; handle the repair inline rather than bypassing
the limit. Hosted CI and independent exact-candidate review remain required.

The [hosted RED at `fdf642a0`](https://github.com/holubp/rtkcollector/actions/runs/53215198124)
confirmed expired proof was still treated as usable at the silence boundary,
and the real Home action was disabled for an admitted STARTING session, in
both variants. The watchdog now uses eligible proof or a nonextendable 500 ms
processing/tail window, sampled on the existing watchdog; raw admission is
unchanged. Home carries a session-bound Stop target independently of
verified recording, and the authority refuses opening against a stale owner.
The tests cover continued split proof, no-tail retirement, and Home opening,
cancel and confirmed dispatch. Combined hosted results remain pending.

The [Minimal export RED at `78e9038b`](https://github.com/holubp/rtkcollector/actions/runs/53214958491)
failed exactly on the legacy payload field in both distributions; other
hosted Kotlin tests passed. The repair projects recognized event codes,
typed fields and performance numbers off the export worker, without
copying retained free-form text or modifying originals. It adds a second
Debug-runtime test with an unknown field and private exception path.
[Scoped hosted GREEN at `9fb65537`](https://github.com/holubp/rtkcollector/actions/runs/53217109393):
all ten DiagnosticsZipExporterTest cases passed in both variants, with
no skips. Other unfixed review probes kept the aggregate red, so the
combined timed load gate and follow-up review remain open.

[Hosted RED at `573e4737`](https://github.com/holubp/rtkcollector/actions/runs/53215823281)
confirmed all three remaining findings in both distributions: no essential
ambiguity warning, separate journal warnings for one stall, and recycled
Home keys plus the wrong Debug glyph. The recovery path now emits a typed
ambiguity warning on the stage transition. The service uses the same
interruption owner for app/session stall aggregation and receiver recovery;
the test follows the health monitor's actual 10-second sampling interval.
The Home producers allocate a new occurrence on reappearance and use the
Debug glyph. Recheck all repairs through the combined hosted run and Astra.

**Follow-up source verdict at `9758f504`: changes required.** The stale-proof
hang and legacy payload counterexamples are closed in source, but qualification
still requires the following independent boundary cases:

- [ ] P1: give the first split frame the same bounded chance to complete
  after corruption even when no previous frame has produced a witness.
  Prove the timely tail and expiry if the tail never arrives.
- [ ] P1: an action rendered as Stop for session A must never become Stop
  for B or a new Start after a state delivery and before the next render.
  Bind the rendered command and keep atomic service owner validation.
- [ ] P2: don't retire active stall diagnostic keys just because a watchdog
  sample arrives after the 10-second summary boundary. Capture the old
  interruption at recovery, including replacement-handle promotion.
- [ ] P2: retain a real typed session close-failure assessment in a Minimal
  ZIP while keeping message/path/payload exclusions.
- [ ] P2: preserve the absent-receiver guidance as its own Minimal
  transition without private device identity.
- [ ] P2: use per-occurrence identity for DND/mute advisories as well as
  USB, battery and Debug warnings.

**Assurance checkpoint, not a release candidate approval.** The
[GitHub review context](https://github.com/holubp/rtkcollector/actions/runs/53178419625)
for `3d9ee6fd31200b192b2f0407d7c5c7526f3cf544` binds scope
`sha256:c39b993779746292eea145d88ce25482c4b66b344cb2bc1e61ba0801df502110`.
Its 468 findings comprise one stale map approval, 315 stale implementation
receipt bindings, four stale supporting receipt bindings and 148 stale matrix
rows. All 319 affected receipts are already `not-run`; none of the 68 other
receipts, including the blocked `PLAY-DATA-001` review, require a digest refresh
at this SHA. This is a count and state check, not an update to evidence.
Map approval remains pending for
`sha256:88452112a95a2564144f57411342ea1689fc6c69036eb31622fc1af8f1c76b55`.
The RTCM payload contract conflict in Task 09 is independent. Recompute these
bindings after the final product changes; neither a refresh nor scoped
Astra closure replaces exact-candidate semantic review or physical evidence.

**In progress (controller):** [53105567313](https://github.com/holubp/rtkcollector/actions/runs/53105567313) rejected the absent RC23 selector and version binding as intended while the stale-SHA guard passed. e0f232f0 adds RC23 identity and scoped operator guidance. No signing dispatch, tag or release.

**Independent audit (Astra xhigh, `a5fe4fd7`): hold promotion.**
Resolve and re-review these findings against the follow-up candidate:

- [ ] Detach must cancel a blocked IN request even when the capture thread has
  not returned. Preserve a late successful partial completion in raw exactly
  once, without proving a new attachment from the retired generation.
  `85c6cad3` passed the held-IN regression on [53158486103](https://github.com/holubp/rtkcollector/actions/runs/53158486103)
  in both variants and both SDK fixtures; independent re-review remains.
- [ ] A lone maintenance reply or partial frame before legitimate sparse
  silence must not mature into a 15-second invalid-traffic incident.
  `1ec345a3` implements receipt-based adjudication. CI rejected the synthetic
  30-second UM980 command at startup; the service regression now uses a valid
  1 Hz profile while the policy regression still covers sparse timing.
- [ ] A usable fix in the provisional proof frame must reach the selected
  position/alarm path before deciding whether to say waiting for position.
- [ ] Fresh committed RTKLIB fixes must reach position alarms on a monotonic
  receipt clock without dashboard delivery.
- [ ] Stop immediately after publishing RECORDING must not retire a qualified
  port before its configured graceful shutdown commands.
- [ ] Final metadata write failure must report incomplete finalization without
  discarding raw or raising a new alarm after deliberate Stop.
- [ ] Permission first observed as granted must not consume the one request
  permitted for that attachment.
- [ ] An exception thrown by native audio focus acquisition must report the
  typed focus failure; existing forwarding tests do not exercise acquisition.
- [ ] Timed capture fixture must exercise the verification hooks used by the
  service; previous hosted results omit that work.

Follow-up implementations with validation pending: proof-frame fix `80a8ce2b`,
RTKLIB receipt `e53d0679`, Stop ordering and metadata `101483ae`, USB consent
and focus `142f735a`, and verification in the timed workload `5bb7a1e8`.

Later verification at [`4aeb117b`](https://github.com/holubp/rtkcollector/actions/runs/53204541399):
both distribution reports contain 160 RecordingAlarmServiceTest cases and
44 AlarmPlatformTest cases without skips or failures. The named assertions
include confirmed Stop sending shutdown before retiring USB, metadata
failure retaining exception class and correlation, partial input within the
silence window not reopening USB, and Android audio focus request
construction throwing on API 26/27/33. These satisfy the hosted checks for
those repair cases at that source, not the independent final or device gate.

**Independent repair audit (Astra xhigh, `c72aac79`): hold promotion.**
The verification hooks are now present in the timed workload. A passing run
does not resolve the following source findings:

- [ ] Keep old USB read tickets and buffers through retirement. Reproduce a
  failed native wait followed by a positive completion after the 250 ms drain,
  with no usable replacement, and assert byte-exact capture without stale proof.
  [Transport RED run](https://github.com/holubp/rtkcollector/actions/runs/53162735179)
  at `68f242f3`. Repair `e2344899` passed the exact-once raw service
  regression with replacement access withheld in [53166436483](https://github.com/holubp/rtkcollector/actions/runs/53166436483)
  (both distributions, API 33/35). Hardware and independent re-review remain.
- [ ] Preserve position evidence separately from the last qualifying frame in
  a read. Replay BESTNAVB followed by observations in one read, and a
  same-handle recovery while loss is set. Assert the real cue and grace deadline.
  [Mixed-read RED](https://github.com/holubp/rtkcollector/actions/runs/53162511729)
  at `0c5fce3a` and [scoped GREEN](https://github.com/holubp/rtkcollector/actions/runs/53166021438)
  at `6d4e8c62` verified both distributions. The separate same-handle
  fixture at `e56abd4c` acknowledges the loss before testing the cue, as
  recovery speech is intentionally suppressed for an unheard, unacknowledged alarm.
- [x] Bind RTKLIB alarm fixes to rover-input generation and receipt, without
  changing mock delivery. Hold an old feed across detach and no-fix replacement
  promotion; reject that result for alarms. Exercise accepted and rejected
  correction handover with position output.
  [Old-input USB handoff RED run](https://github.com/holubp/rtkcollector/actions/runs/53163309886)
  at `60bd5db4`, followed by [focused GREEN](https://github.com/holubp/rtkcollector/actions/runs/53166436483)
  after `7d043e6c` in both distributions on API 33/35. The fixture verifies
  the old result is rejected and a fresh observation opens the position path
  with Mock GPS off. The [hosted XML at `1a2feef9`](https://github.com/holubp/rtkcollector/actions/runs/53185410099)
  also passes `tentativeCorrectionSolverFixNeedsCommittedHandover` on API
  33/35 in both distributions: rejected ownership must not supply a fix;
  committed ownership can accept it with the matching rover receipt either
  before or after the native result. The unrelated battery failure still
  prevented an aggregate pass.
- [ ] Preserve the confirmed invalid-byte receipt interval through delayed
  watchdog consumption. Assert the 15-second deadline under continuous
  invalid traffic and retain the sparse/partial no-false-alarm test.
  [Behavioral RED](https://github.com/holubp/rtkcollector/actions/runs/53163309886)
  at `60bd5db4`, and [focused GREEN](https://github.com/holubp/rtkcollector/actions/runs/53166436483)
  after `bfbd6260` in both distributions on API 33/35.
- [x] If consent was requested and granted then revoked on the same attachment,
  retain the one-dialog limit and show reconnect guidance when no request is pending.
- [x] Include audio-focus request construction in the typed focus failure
  boundary. Exercise the platform-facing failure, not only the injected
  acquisition callback.
  [53166436483](https://github.com/holubp/rtkcollector/actions/runs/53166436483)
  reproduced both focus and consent failures. `17a7bb6a` implements both
  repairs. The [hosted XML at `1a2feef9`](https://github.com/holubp/rtkcollector/actions/runs/53185410099)
  passes revoked-access coverage on API 33/35 and Android focus construction
  coverage on API 26/27/33 in both distributions.

**Files:** `docs/{android-background-operation,user-workflows,session-format,diagnostic-coverage}.md`, `docs/superpowers/plan-status.md`, S:`{verification-matrix.md,capability-map.json,evidence-receipts.json,semantic-review.json}`, `app/build.gradle.kts`, `.github/workflows/release-debug-apk.yml`, `tools/{test_sign_sideload_apk,test_check_android_test_compilation}.py`.

**Interfaces:** accepted 01-17 -> one exact source commit, hosted evidence, independent assessment, hardware record and verified public GitHub prerelease. Owner scope extension, 2027-01-01: release readiness alone is not completion. Preserve all qualification gates. No Google Play submission.

The [hosted assurance context at `b4a265ce`](https://github.com/holubp/rtkcollector/actions/runs/53202430892)
found one unmapped implementation, `BasePositionShare.kt`, in addition to
stale approval and evidence. The inventory now maps the helper to
`WF-FIXEDBASE-001` and `WF-TEMPBASE-HEIGHT-001`, alongside its existing
serialization model. The resulting canonical inventory digest is
`sha256:f44158d94ecb7ef0d6c2e831224c0c10c9d8f6ce15381afa22484764266c38f2`;
this replaces the previously requested `88452112...` inventory scope.
human:holubp approved this exact inventory on 2027-01-01 (decision
`2027-01-01-rc23-capability-map`). The
[hosted context at `8e17e111`](https://github.com/holubp/rtkcollector/actions/runs/53205423888)
confirms that digest, with zero map approval or unmapped implementation
findings. Its only requirement approval finding is the proposed
CORR-UPLOAD-001 digest. The 321 distinct stale receipts (317 implementation,
four supporting and two overlapping requirement digest findings) are all
`not-run`; 149 matrix rows were stale. The
[hosted context at `8993c981`](https://github.com/holubp/rtkcollector/actions/runs/53209114161)
confirms no approval or coverage drift. The 323 affected digest fields
were rebound from this context; all receipt states, artifact references
and timestamps are unchanged. Recheck the computed matrix in hosted
assurance and repeat affected bindings if production changes. The existing
Play data review receipt is still blocked. Draft operator release notes
are in [1.0-RC23.md](../../releases/1.0-RC23.md); they do not assert
qualification or publication.

After the two NTRIP decision repairs, the [hosted context at `24789f8c`](https://github.com/holubp/rtkcollector/actions/runs/53212504258)
shows the same approved inventory, 205 changed implementation bindings
and 95 dependent matrix findings. Refresh those 205 `not-run` digests
without changing any evidence state, artifact or timestamp. The updated
diagnostic inventory distinguishes known verified owners from pending
hosted and device evidence. Re-run hosted assurance for the new snapshot.

The [hosted Kotlin suite at `9758f504`](https://github.com/holubp/rtkcollector/actions/runs/53217984875)
passed the compilation gate and both complete app test suites. The follow-up
Astra review held promotion on narrower cases. The
[regression batch at `d79dc522`](https://github.com/holubp/rtkcollector/actions/runs/53219180561)
reproduced the exact behavioral failures in both hosted suites: a first split frame with no earlier witness, a stale Home Stop/Start,
late stall repeats, historical recovery ZIP projection, loss of all matching
USB devices, and distinct recurring audibility warnings. Follow-up repairs
publish pending verification progress independently of stream proof, bind
receiver diagnostics to the incident at the read fence, retain active stall
runs until a terminal boundary, and keep stale Home actions inactive. A
service fixture checks timely tail versus deadline, complete raw bytes and
matching stall/recovery correlation on both paths. These follow-up results
remain pending; rebind assurance only after the code is verified.

Astra xhigh verified four follow-up fixes at `d7b24aef` and held promotion
for two boundary cases: a tail received after the proof deadline could win
before the watchdog sampled, and saturation could prevent journal owner
retirement. The [hosted regression at `675b5f2f`](https://github.com/holubp/rtkcollector/actions/runs/53220707457)
covers both. The repair enforces the original qualifying frame receipt at
the promotion fence as well as the watchdog, and retires diagnostic keys
even when the terminal record is rejected, preserving admitted repeat counts.
Stop requested and recording stopped now have distinct event codes.
Independent re-review and exact-source CI are still pending.

The [hosted XML at `d7b24aef`](https://github.com/holubp/rtkcollector/actions/runs/53220104676)
passes the first six regressions in both suites and the service split-tail
cases on API 33 and 35. Astra xhigh cleared saturated-journal retirement and
the original +501 ms trace in source at `6c00a82c`, but identified three
combined-fault/decoder-ordering cases. The
[regression at `2e686cda`](https://github.com/holubp/rtkcollector/actions/runs/53221348332)
covers a prefix predating simultaneous silence and corruption, unchecked
backlog after a timely frame, and a later frame after timely silence
recovery. The repair uses the strictest offset of simultaneous faults,
retains the first qualifying receipt for that watchdog offset in the
decoder snapshot, and may qualify the already checked prefix. New checked
faults and lost decoder continuity still invalidate proof. A failed
claim cannot consume a verifier with its bounded grace still open.
Combined hosted tests and independent review remain pending.

The [hosted RED at `675b5f2f`](https://github.com/holubp/rtkcollector/actions/runs/53220707457)
reproduced both the expired-tail promotion and the saturated Stop defect
in both build variants (USB service API 33 and 35). Astra xhigh cleared the
three combined proof cases at `db8b6b12`; the next two findings were a
failed claim racing with timely proof and an older position behind queued
input. The shared receipt-based decision passed source follow-up at
`82c2dcf8`. A separate final position boundary was found: expiry with a
queued frame tail. The
[new regression at `41e10516`](https://github.com/holubp/rtkcollector/actions/runs/53222574140)
checks both an unchecked prefix and a decoded-but-retained prefix.
At claim, a retained pre-boundary prefix is insufficient position evidence;
at expiry or the byte cap, discard the unresolved advisory instead of
publishing it. Live stream promotion and capture are not gated on this work.
Hosted results and same-source review remain pending.

The independent full review of `c7b91503` (949 paths, 180 requirements and
1,163 pairs; scope `sha256:13eccfc305ae528136877966453600e461f4118138cdeec212dbfc489f8d9df6`)
closed the provisional handoff source findings but did not attest release
compliance. It found malformed UBX navigation qualifying USB, an acknowledged
disconnect not updating to undecodable data, a saturated session journal
retaining recovered stall keys, missing Stop fallback ZIP codes, a missing
Home coordinate-copy warning, and insufficient visual placement checks.
Development-branch RED runs:
[1e644ac5](https://github.com/holubp/rtkcollector/actions/runs/53224048886),
[f3e44ead](https://github.com/holubp/rtkcollector/actions/runs/53224301999) and
[bb70cb16](https://github.com/holubp/rtkcollector/actions/runs/53224531285).
The prior paired geometry shows mixed footer actions displaced by up to
225 px on wide viewports. Center the real warning controls, and compare
their position within the footer plus the unread control's panel/viewport
anchors. Re-review the production fixes and rerun the full source scope;
do not carry forward a passing attestation or change evidence states.

Astra's repair review at `609643cd` closed session-repeat retirement and
coordinate-copy evidence. Four deterministic follow-ups remain covered by
the [regressions at `4f2563e0`](https://github.com/holubp/rtkcollector/actions/runs/53225535004):
oversized NAV-PVT, two detach-to-corruption transitions before recovery,
final caster-upload counters in a fallback archive, and individual footer
actions displaced by symmetric dilation. Use exact supported UBX navigation
wire sizes without filtering raw data; track the reported alarm cause
separately from unresolved protocol health; project only typed upload state
and bounded numeric counters; compare each action center with the reference
as well as the group center. Continue to require exact hosted and review
results before qualification.

The full source audit of `84866e72` retained the earlier closures but
found that the shared verifier still accepted a checksum and message ID as
proof for short RAWX, Unicore observations, NMEA and RTCM. After accounting
for this broader cause, use counted UBX/Unicore record sizes, supported
ASCII sentence shapes, and complete RTCM masks and bodies in the bounded
observer. Correct the earlier header-only RTCM test fixture. Structurally
complete empty epochs and full no-fix sentences remain valid stream proof
without certifying a position. Every rejected frame still belongs to the
raw recording. Tests are on [e303f1f5](https://github.com/holubp/rtkcollector/actions/runs/53226743316);
require exact CI and independent source review for the resulting repair.

Astra's scoped source review at `e384c877` cleared the counted UBX
RAW/RAWX and legacy/MSM RTCM bodies, but found remaining partial BESTNAV,
ASCII observation fields, short NMEA version variants, and constellation
subframe lengths. It also exposed the old 4,096-byte Unicore ceiling for
valid dense observations. The [regression at `77042962`](https://github.com/holubp/rtkcollector/actions/runs/53227837842)
checks those layouts and a valid split 103-record observation. Use the
Unicore N4 R1.4 BESTNAV wire sizes and the
[u-blox M8 subframe data formats](https://cdn.sparkfun.com/assets/learn_tutorials/8/6/9/u-blox8-M8_ReceiverDescrProtSpec__UBX-13003221__Public.pdf#page=47)
for operational proof. Keep the existing size bound for other Unicore
messages; allow only recognized, aligned observation layouts through the
larger bounded framing path. Evidence and release gates are unchanged.

Astra's exact `17848d00` follow-up found valid BESTNAVA rejected on its
text datum, corrupt observation counts withholding later messages, and
active NMEA without coordinates accepted. The
[regression at `4cff6ef6`](https://github.com/holubp/rtkcollector/actions/runs/53228566669)
uses the N4 manual's example, a complete no-fix record, split contradictory
OBSVMB/OBSVMCMPB headers before valid BESTNAVB, and paired active/void NMEA.
Require typed position and velocity fields, reject an observation length/count
contradiction as soon as both fields arrive, and distinguish valid no-fix
sentences from incomplete active positions. The shared framing rule does not
affect the byte-exact capture path. CI and independent review remain required.

The aggregate review at `17df0e32` closed those three cases but exposed a
live-publisher bypass and false resynchronization inside a complete
checksummed envelope. The [regression at `cafe9a6a`](https://github.com/holubp/rtkcollector/actions/runs/53229447389)
drives five-field BESTNAVA into the live service after a no-fix report,
then supplies a full computed report and checks the raw recording. It also
places a complete navigation frame inside the payload of a count-invalid
but checksummed OBSVMB envelope. Use one wire-layout check for live position
admission and recovery; consume the complete envelope without treating
embedded bytes as navigation or its invalid observation count as proof.
The early count check still prevents an incomplete contradictory header from
withholding later navigation. CI and independent review are pending.

Astra's `ff2452d2` follow-up closed the live publisher finding but reproduced
interior promotion when the outer CRC straddled USB reads. The
[split regression at `0f9a9618`](https://github.com/holubp/rtkcollector/actions/runs/53230120370)
checks every two-part split and byte-at-a-time receipt for both observation
types. The manual's 16-bit length and 32-bit count give no smaller documented
limit for both types. The earlier immediate-salvage assertion on a
65,524-byte declaration was withdrawn by the reviewer: that prefix cannot
distinguish a real following frame from an unfinished outer envelope.
Quarantine the declared extent using a bounded counter, including across
same-handle advisory gaps, and count admitted invalid traffic on its original
receipt timeline. Fresh proof may arrive beyond the extent or on a new
handle, never merely at a timeout. No input bytes are removed from raw
capture. Require CI and independent review on the repaired candidate.

The `866b3d9c` run passed both Android unit suites, native replay and the
timed recording-load gate. The source review still found that a same-handle
rearm or promotion could forget a decided exclusion and that a valid frame
plus an invalid suffix in one read delayed the fault clock. The
[regression at `74c201ec`](https://github.com/holubp/rtkcollector/actions/runs/53233095341)
checks these cases, including exact raw bytes through live promotion.
Carry decided exclusions as an absolute end offset per physical handle and
measure the valid frame's actual end separately from its invalid suffix.
Still open: explicitly fence live position evidence when promotion occurs
before the predecessor has decided a partial frame; an already-published
exclusion alone cannot close that race. Do not treat this candidate as
qualified until that handoff and independent review pass.

The [held-verifier regression at `735ee0f0`](https://github.com/holubp/rtkcollector/actions/runs/53233440694)
promotes from a complete no-fix followed by 26 bytes of the outer header,
then drives the live parser ahead of the verifier. On an undecided decoder
handoff, keep bounded immutable position metadata and require the continuous
verifier to confirm the same source and exact frame range on the same physical
handle. Drain on the live path or health tick, including with no next read.
An exact match establishes a shared boundary for normal live publication;
expiry, overflow or a dropped input never establishes one. Do not publish
speculative live framing exclusions, candidate timestamps or mock provenance.
No waiting, allocation or protocol work is added to raw capture. Await exact
CI and independent review before qualification.

The independent review of `483174fd` found a common ownership problem:
newly armed provisional and live parsers can disagree with the continuous
framer on a top-level boundary. Exact matching of position candidates alone
still leaves derived exports, rover clock and attribution, u-blox handoff,
and pending fix order exposed. Do not extend the candidate-matching design;
the reviewer recommends one framer for each physical handle instead. This
changes the implementation strategy, not the approved contracts or gates.
Current [RED traces at `4fb6e702`](https://github.com/holubp/rtkcollector/actions/runs/53234788337)
distinguish the nested and genuine navigation, test live export and a false
long nested header, and arm across an undecided envelope.

1. Make one post-append verifier offer carry the existing pre-read attempt,
   origin and mock stamp, effective live eligibility, admission offsets and
   elapsed receipt. Keep the current byte and item bounds and do not add
   another read, clock call, wait or byte copy in capture.
2. Frame once on the current continuous verifier worker. Retain the physical
   decoder across arming and promotion. Report top-level frames in wire
   order with both first and completing admission/receipt. Separate layout,
   expected stream, rate, position and maintenance reply checks. Arm/rearm
   changes eligible evidence, never the parser's byte boundary.
3. Use those decisions in the provisional claim and a separately bounded,
   ordered live delivery lane. Frames starting before the live cut may
   complete the existing bounded alarm-only handoff, never normal exports
   or mock publication. Replace stale live/provisional framers and matching
   queue. Preserve checked byte order even when a first receipt is evicted.
   Keep native rover byte admission and the RTCM caster audit path unchanged.
4. Verify the alternate lane orders, nested UBX and OBS, last-frame delivery
   without a further read, output/input saturation, Stops and replacement
   handles. Separately report raw receipt, framing and live processing times.
   Repeat prior regressions and full-load checks in Actions and obtain the
   exact source verdict before touching assurance receipts or promoting.

First integration checkpoint: the post-append hook now passes existing stamp
and origin, the continuous tap emits wire-ordered top-level framed reads,
and production provisional attempts consume those decisions on the same
worker without a second input mailbox or raw-byte copy. The stand-alone rate
and proof fixtures still exercise their own bounded decoder. The live
derived consumers have not yet moved; the candidate remains unqualified.

[Run 53235621220](https://github.com/holubp/rtkcollector/actions/runs/53235621220)
reproduced the false live export and missing genuine successor in both Android
distributions; native and visual comparison passed. The second integration
removes the speculative live framers and position matching gate. Live outputs
consume the continuous framer's wire-ordered records with first-byte receipt
and ownership. A separate decoded mailbox shares the existing serialized
advisory worker and writer shutdown barrier so receiver telemetry state has
no second writer. Its overflow is distinct from raw input or verifier loss.
Raw-byte RTKLIB and RTCM caster admission retain their existing code paths.
Exact hosted and independent results, full-load dispatcher coverage, and the
remaining hardware cases are pending.

The timed load fixture now drives the checked-output mailbox and its
BESTNAV/NMEA and observation handlers at the existing production schedule.
It counts eligible frames and reports decision and live-delivery latency
from each original completing read, independently from append and
inter-read timings. The comparator rejects missing or reordered timing
evidence, more than 32 provisional reads in a trial, p99 above 250 ms, or
an individual lag above one second. These are hosted qualification bounds,
not observed field timings. The existing five-pair resource limits, raw
stream equality and fault evidence remain mandatory.

The `f14416d6` source review closed the contiguous nested-frame cases but
identified gap resynchronization, evicted attempt ownership, old completion
times and read-time Mock GPS lease defects. Preserve a declared UBX/Unicore
enclosure across a dropped verifier read; if no boundary is known, do not
relabel undecided bytes as valid or corrupt. Retain the pending frame's
attempt ownership independently of timestamp retention, veto an older
position on a checked untimed no-fix, and date stream proofs from the
original completing receipt. A checked Mock GPS candidate cannot borrow
a later setting lease, and late processing still retires its device epoch.
Added the 129th-offer, byte-at-a-time, late bad-CRC, and delayed/admitted-Off
lease tests. Verify these on the exact candidate before qualification.

The `f14416d6` hosted XML passes the nested/genuine UM980 service traces in
both distributions and SDK fixtures. Its failures include a native-first
fixture invoking the removed live parser; feed the same checked observation
and preserve that fixture's native/receipt order assertions. Track the
unrelated saved-password UI timeout separately; do not treat the suite as
green. The `c44b2c30` source follow-up closed the Mock lease issue.
An unrecoverable framing gap during configured startup now triggers the
existing paced provisional reopen without attributing corruption or closing
the raw session. A newer checked but unattributable position can veto
older evidence without proving recovery, and a delayed invalid suffix
uses the original contiguous receipt interval. Tests cover a real mailbox
overflow and same-session reopen, untimed no-fix, delayed suffix timing,
and nested u-blox handoff. Hosted qualification and exact review remain open.

Independent Astra review of `f1ee2984` declined aggregate attestation.
`471bba32` carries the physical verifier's corruption boundary into the
startup claim and drops decision-time substitution for an evicted receipt.
Its two regressions are in [Actions run 53260417418](https://github.com/holubp/rtkcollector/actions/runs/53260417418).
`0a42b96f` treats post-gap bytes inside an already rejected envelope as
invalid, but starts a new receipt interval at the first newly observed byte.
The actual 129th-offer regression and the plausible-envelope counterexample
are in [Actions run 53260604961](https://github.com/holubp/rtkcollector/actions/runs/53260604961).
`689cbca1` reports lost receiver solutions after an active framing gap and
paces a same-session reopen only when a recoverable receiver output is the
last solution-only path. It leaves raw capture and viable RTKLIB paths in
place. [Actions run 53260944976](https://github.com/holubp/rtkcollector/actions/runs/53260944976)
includes the raw-mode overflow and temporary-output health regressions.
Runs on `471bba32` and `0a42b96f` hit Kotlin's nullable inference in the
corruption interval; neither verified the new tests. `422cac56` fixes the
typing and adds the no-raw M8T service trace: stop the solver, overflow the
active verifier, reopen on the same session, and save a new receiver fix.
[Actions run 53261162605](https://github.com/holubp/rtkcollector/actions/runs/53261162605)
passed native and reference visuals. Full Kotlin results are pending.
Astra's scoped re-review asked for three follow-ups: break a corruption
interval on a valid but untimed frame without granting freshness, discard
old corruption duration across observer gaps without clearing alarms, and
serialize solution-only USB retirement with RTKLIB replacement admission.
The map adds the 24 framing links plus three solution-health links from
that review. The owner approved those 27 described additions in conversation;
the recorder binds that scope to the resulting exact digest
`sha256:a622ce11d01c5dd47696d84bb3baba888cc7e2a18485722f37279519a4f95339`.
This is not approval of any test result, release evidence, or unrelated mapping.

**Hosted checkpoint (2027-01-02).** At `d284e276`,
[53262470707](https://github.com/holubp/rtkcollector/actions/runs/53262470707)
passed 2,178 tests per distribution, native, paired visuals, both release
variant jobs and debug packaging; assurance was red. Its 15 timed trials
and six injected-fault trials checked 98,880 receiver bytes per trial.
Median Verbose allocation was +635,382 B/s and CPU +0.75 percentage points;
no diagnostic waits or missing raw bytes were observed while the sink was
held. This is predecessor, synthetic-load evidence only.

The archive-identity and required-gates regressions passed the repository
contract lane. The settings-import and invalid-transfer ZIP assertions passed
both JVM suites at [02340edf](https://github.com/holubp/rtkcollector/actions/runs/53264768981).
Newer USB, solver and established-transfer ZIP cases still need their own
hosted results. The saved-password reveal and Mock GPS startup intermittent
failures have test-only probes at `ace86183` and `da4dd14b`; the original
assertions and deadlines are preserved. [53268355952](https://github.com/holubp/rtkcollector/actions/runs/53268355952)
at `da4dd14b` passed native and reference visuals and has zero structural
assurance findings. The uploaded XML contains 2,183 unit tests per Android
distribution and 585 module tests, with no failures, errors or skips.
The SHA-bound load report also passed all 15 trials and six injected-fault
cases, with zero diagnostic waits: median Verbose allocation was +636,619 B/s
and CPU +0.75 percentage points; maximum decoded-frame delivery was 3 ms in
Verbose versus 9 ms in Minimal. Exact semantic review and device evidence
remain separate gates. No full checkpoint completion is inferred from this
update.

The [timed workload at `ca71a172`](https://github.com/holubp/rtkcollector/actions/runs/53267865810)
passed all 15 trials and six injected-fault cases. The candidate-bound report
records a median Verbose allocation increase of 635,528 B/s and CPU increase
of 0.15 percentage points; maximum decoded-frame delivery took 2 ms in
Verbose versus 6 ms in Minimal. The six cases reported zero diagnostic waits
and preserved the 98,880 receiver, 630 TX and 530 correction bytes. This is
the predecessor's synthetic workload, not current-source or device evidence.

The candidate adds two previously untested integration assertions without
changing production code: `stopWhileCandidateWaitsForProofCancelsWithoutRestorationOrRawLoss`
now checks the exported Verbose ZIP for one typed rejection and no duplicate
receipt or private marker. `checkedFixDuringStartedReceiverWaitingProducesOneFollowUpAfterCompletion`
checks the service's owned playback callbacks and a verified receiver fix:
no premature follow-up, one cue on completion, and no effect from a late
duplicate callback. Both changes require hosted verification; the latter
does not substitute for audible playback on hardware.

**Exact independent review (2027-01-02): HOLD.** Astra 6.3 xhigh reviewed
`175a5545ddc213ea0491a71d3597251074df2720` using [the full hosted
context](https://github.com/holubp/rtkcollector/actions/runs/53271217870/artifacts/18455435001),
scope `sha256:dbb8c2ff8a7d7d031c7a0667384ce3a20d0d9fdd9d67c55ab997eb9ec68f8d28`:
949 paths, 180 requirements, 1,190 trace pairs, no structural findings.
Do not enroll an attestation from this HOLD. The same run's XML confirms
the new ZIP assertion once per distribution and the checked-fix callback
case on both configured SDKs in each distribution, with no case failures
or skips. These tests do not close the separate findings below.

The follow-up Astra 6.3 xhigh review of `2bfd3908` closed eight of the nine
findings in source but also returned HOLD. The remaining USB logging
finding covered cold-start promotion, a solution-only reopen, and repeated
provisional read failures. The follow-up repair emits typed verification on
promotion without requiring an active alarm, tracks solution-only reopening
as a diagnostic incident, and attributes read failures to the USB owner.
Verified evidence also retires superseded USB incidents for that owner,
without affecting newer incidents or other sources. This repair needs
hosted regression evidence and another exact independent review.

The [hosted visual comparison for `2bfd3908`](https://github.com/holubp/rtkcollector/actions/runs/53276896669)
passed with the corrected Storage reference glyph. The Kotlin job in that
run did not pass: the Google Play fixture for an unreadable saved password
reported the lookup failure once but timed out waiting for the dialog to
replace its loading text with the failure message. The cause is not yet
known; the follow-up compares immediate and deliberately gated reads.
`1c369d50` adds service-level regression cases for startup, provisional
read failure, and solution-only reopen; those cases need a hosted run.

The [next hosted run for `c524e632`](https://github.com/holubp/rtkcollector/actions/runs/53279213514)
passed all four new USB diagnostics cases in both distributions, including
API 33 and 35 for the two provisional cases. Its full specification context
has zero structural findings; the independent semantic result remains
pending. The original password test passed in both distributions. The new
gated experiment failed to observe initial loading, before releasing the
lookup, so it did not reproduce or explain the original failure. One
existing sideload detach test timed out waiting for replacement proof.
The next candidate drops only the failed experimental test, retaining the
original password behavior and privacy assertions. It enriches the existing
detach test's failure output with non-sensitive scalar state, without
changing the deadline or raw-byte assertions. Neither timeout establishes
a production root cause; no production code was changed for either one.

1. **P1 In repair:** Gate provisional positions at every claim's current
   admitted cursor and retained frame boundary, including ordinary startup
   or reconnect. Do not delay stream publication for a position. Test a
   newer split no-fix behind an earlier checked fix.
2. **P1 In repair (Terra, integrated):** Recheck ordinary receiver recovery
   wording at claim and immediately before the first PCM write. An accepted
   write keeps its playback/completion ownership across expiry. Freshness
   refreshes the current snapshot without republishing effects or the
   dashboard; test the queued and started cases at 20 Hz-equivalent updates.
3. **P1 In repair:** Start the VERSIONA budget before wire send; require
   attempt-bound complete reply receipt before its deadline, independently
   of when the initializer polls.
4. **P1 In repair:** Use the lifecycle settings snapshot in diagnostic
   producers and add a real recorder reconnect probe for preference reads.
5. **P2 In repair:** Emit typed position loss, acknowledgement and recovery
   at the alarm decision owner, including a loss originating at a Tick.
   The no-Home service test checks the Verbose export and raw byte parity.
6. **P2 In repair:** Reconnect failures use the original USB incident owner
   and retire on verified recovery. Extend the hosted dialog/USB service
   fixture to assert exported first/repeat records and exact raw continuation.
7. **P2 In repair (Terra, integrated):** The shared log-delete generation
   fences deferred runtime, repeat, timer, performance and session-fallback
   writes without acquiring file locks on producers. Session journal
   records and their own repeat summaries remain intact. Deferred tests
   cover pre-delete work, new work after Delete, and shared store instances.
8. **P2 In repair (Luna, integrated):** Preserve typed baud-switch, host-baud
   and RX-drain stages in the redacted ZIP. Startup cleanup and finalization
   share a writer issue allowlist before journal admission.
9. **P2 In repair (Luna, integrated):** Match the footer bell and chevrons
   for full and split controls; compare 13 icon families and those footer
   glyphs in the real Compose/browser evidence. Extend the reference symbol
   library for Download, Upload and Storage without changing the mockup
   controls; the candidate reference SHA-256 is `49c37a57…b2428`.

Next: integrate the four scoped repair paths, close the five P2 findings,
then verify the entire repair delta on GitHub Actions and obtain independent
re-review. Real device evidence remains unrun.

The [first executable repair run](https://github.com/holubp/rtkcollector/actions/runs/53274255369)
observed two API 29 failures in the waiting-cue fixture, one per distribution.
The test advanced the clock after posting playback start without awaiting its
policy reduction. The next fixture awaits both initial position arming and
the exact started ticket; the sound and no-duplicate-speech assertions stay.
The [combined source review context](https://github.com/holubp/rtkcollector/actions/runs/53275448523/artifacts/18456152779)
at `e6980d2c` supplied 155 new implementation digests for existing not-run
receipts. Their states and the Play blocker did not change.
The [first paired run with all glyphs](https://github.com/holubp/rtkcollector/actions/runs/53274853924/job/164989400844)
rejected a blank browser glyph. Its hosted screenshot showed that Storage's
SVG symbol reused the dashboard Storage field's ID. The reference now uses
an unambiguous symbol ID and the comparator traces non-visible pixels to
the fixture, glyph and render side. Contrast and silhouette gates are unchanged.

The [development debug artifact for `b4a265ce`](https://github.com/holubp/rtkcollector/actions/runs/53202430892/artifacts/18427833996)
was built by Actions; both manifest files passed `sha256sum -c SHA256SUMS`
and the source file matches the run SHA. APK SHA-256:
`80ebf8472334aab30f67af31061eb951b35b9bee7fc5b1d003986ecb10071b77`.
This verifies the field-check artifact path only. It is not the final
candidate, has a debug signature and has not been installed or field-tested.

The [RC23 reconnect field check](../../android-background-operation.md#rc23-reconnect-field-check)
defines split recovery/speech measurements and how to reconcile loss. The
development-branch debug artifact is separate from signed upgrade validation.
No field case has been marked passed.

- [ ] RED: extend release selector/identity cases for exact `v1.0-RC23`, versionCode 23 if still next, main-dispatched matching source only. Reject tag-ref, branch, suffix/newline and stale SHA variants, and require visual and performance evidence. Keep historical release cases.
- [ ] Update versionCode and every selector, build-label, expected-code and signing comparison for RC23 without changing package, stable key, versionName strategy, release trust boundary or unrelated Play policy. Explain X vs Ack, bulk counts, Debug-only disclosure, retention, recovery wording and limits in operator docs. Keep build time/version visible. GREEN `chore: prepare RC23 identity and operator guidance`.
- [ ] Have one independent `gpt-6.3-astra` reviewer at `xhigh` and Standard speed review the exact candidate's full delta against approved design and formal contracts, especially single-reader integrity, no startup deadlock, alarm timing, overload, redaction, visual fidelity and cancellation. Repair and rerun affected tests. Reconcile all mappings, approvals and digest-bound evidence; do not invent receipts or change unrelated blockers. Use `specification-review-context` and hosted `python3 tools/specification/spec_check.py --root . --full --summary-json`. Require zero blocking findings.
- [ ] Require same-SHA `android.yml` aggregate `build` including assurance, both JVM distribution suites, native replay, release lint, APK/AAB identity, debug build, RC20/RC22 and RC23 paired visuals, and 17. Check reports for missing/skipped cases. Keep documentation-only status updates from invalidating the evidence by moving HEAD unnoticed.
- [ ] Field checklist on an authorized candidate: UM980 230400/921600 cold power cycle and powered cable reconnect twice, reattach during initialization, Stop dialog open/confirm, background and locked screen, u-blox and RTCM base, offline audio with/without Bluetooth, real overlay gestures and blur. Record actual times from access to first valid frame, fix and speech plus raw/observation gaps. Require no false recovery or duplicate alarms, working independent Ack, correct byte counts and no preventable 15 s invalid-data wait on responsive hardware. Keep unrun items explicit; no public promotion until required evidence and authority exist.
- [ ] Record reviewed SHA, open risks, hosted run URLs and device results. Follow the protected release process for RC23 only. Requalify any changed source. Use the normal stable-key Actions workflow, verify installed label/time and RC22 upgrade, APK signature and checksums. Do not waive gates or replace an existing tag.
- [ ] Publish `v1.0-RC23` as a public GitHub prerelease with release notes, signed sideload release APK, SHA-256 sidecar, signing report, RTKLIB-EX license, source archive and checksums. Verify the public release is not a draft, the tag resolves to the qualified commit, and every public download matches its verified artifact. Record URL, commit, signing workflow run and APK SHA-256 in the handoff. A workflow run or draft alone is not publication.
