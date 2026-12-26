# Mock GPS Lifecycle Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Keep Android mock GPS working across live rate changes and recover safely from USB, permission and provider interruptions without risking receiver recording.

**Architecture:** RecordingForegroundService owns one active controller lease. A process-scoped serial worker orders Android calls across service instances; an independent latest-fix feed carries observation provenance. The UI shows accepted configuration separately from actual output and pending cleanup.

**Tech Stack:** Kotlin, Android LocationManager/AppOps, bounded JVM scheduling, Compose, JUnit, Robolectric, existing GitHub Actions.

**Spec:** [Approved option B](../specs/2026-12-26-mock-gps-lifecycle-design.md), design commit `d139d71`, RC18 code `a39d690`. Read both the design and this plan. No release or tag changes.

## Global Constraints

- Default Off; when enabled default 1 Hz. Only 1, 2, 5 and 10 Hz (1000/500/200/100 ms). Reject unsupported live choices.
- Maximum age 5,000 ms. No invented fixes, timestamps, fields, phone fallback or change to source policy. Ellipsoidal altitude; preserve API-gated fields.
- Service owns recording. No mock Android calls, disk I/O, waits, parser work or retries on USB/UI threads. Keep RX byte-exact and append before advisory processing.
- No receiver commands, profile schema, alarm, manifest, native solver, distribution or release changes. Keep logs sanitised and transition-only. Never track private captures.
- One transient retry after one second while eligible. No automatic reset of an unknown registration. Opening Stop confirmation is not Stop.

## Review Focus

1. A previously blocked add finishes after the next Start: old cleanup must precede new acquisition (T2).
2. A settings receipt goes missing after a successful change: no double apply or phantom profile (T4).
3. A late RTKLIB callback follows reconnect: no old position, even with fresh correction traffic (T3).
4. Android permission returns while Off after failed removal: cleanup without turning GPS back on (T2/T5).
5. Slow input, alternating sources and a wall-clock jump: no replay, fake rate or stale age (T3/T5).

---

## Execution and checkpoints

Root aliases below: `A=app/src/main/kotlin/org/rtkcollector/app`, `T=app/src/test/kotlin/org/rtkcollector/app`; paths after A/ or T/ are relative to them. New test files use the matching package. Run in order. At each task commit just its named paths, update the corresponding checklist and record SHA, failing/passing evidence and next step in the execution ledger. Never claim an unexecuted check. Resume by comparing HEAD, diff and ledger before repeating work.

For each **app test** step use a compatible Linux host with this command, replacing CLASS with the named test class (repeat `--tests` for several). Use a real Gradle test run, not a dry run. Prefer hosted checks for Android; do not rely on Termux native tools. If no compatible host before push, use focused pure JVM fixtures for red/green where possible, record missing Android execution explicitly and require hosted verification in T6. Do not bypass the pre-push gate to obtain CI.

```sh
sh gradlew :app:testSideloadDebugUnitTest --tests '*CLASS' --no-parallel
```

### Task 1: Establish the contract and regression

**Files:** `docs/specification/{android-runtime.md,ui-requirements.md,verification-matrix.md,capability-map.json,traceability.md,source-ledger.md}`, `docs/superpowers/plan-status.md`, `T/recording/MockGpsServiceTest.kt` (new).
**Interfaces:** Existing service Start, `RecordingSetupBridge.stageMockUpdate`, `ACTION_UPDATE_MOCK_LOCATION`, state broadcasts and Stop.

- [ ] Review ANDROID-MOCK-001/003/004, ANDROID-CONFIG-001, UI-DASH-004 and PLAY-PERM-001. Extend only affected contracts: monotonic interval, separate status, lifecycle, recovery, isolation, freshness. Map evidence and classify design/plan. Mark Open, then In progress on implementation. Obtain digest-bound human approval of changed requirements/map; design approval is not that approval.
- [ ] Add an API 29 service regression using the startup fixture in `T/recording/RecordingAlarmServiceTest.kt` and a test-only location adapter/shadow rejecting a second GPS add while registered. Drive accepted 1 -> 5 -> 1 updates, valid new fixes, then Stop. Assert:
```kotlin
@Test fun rateChangeRetainsGpsUntilStop() { /* drive the sequence above */
    assertEquals(1, gps.addCalls)
    assertEquals(listOf(1, 5, 1), acceptedRates)
    assertTrue(publishedAfterEachChange)
    assertEquals(1, gps.successfulRemovals)
    assertFalse(gps.registered)
}
```
- [ ] Run app test MockGpsServiceTest on RC18 code. Expect repeated add or lost output; do not count a build failure or a permissive Robolectric shadow as reproduction. If unavailable, replay RC18's add/add sequence on the T2 fake and defer the service result to CI.
- [ ] Run `python3 tools/check_spec_requirements.py docs/specification` (no structural errors). Commit contracts separately; keep the regression with T4 until green.

### Task 2: Serialise provider ownership, cleanup and recovery

**Files:** Create `A/mocklocation/{MockGpsController,MockGpsPlatform,AndroidMockGpsPlatform,MockGpsRecoveryStore}.kt`; reuse `A/mocklocation/MockLocationPublisher.kt`. Create `T/mocklocation/{FakeMockGpsPlatform,MockGpsControllerTest,MockGpsRecoveryStoreTest}.kt`.
**Interfaces:** `MockGpsPlatform : MockLocationSink` exposes `authorized(): Boolean` and `add()`, `enable()`, `disable()`, `remove()` returning Unit, reporting errors by exception. `MockGpsRequest(sessionId: String, revision: Long, enabled: Boolean, rateHz: Int)`. `MockGpsController.request(value: MockGpsRequest): Boolean` is nonblocking admission, not Android success; `retire(sessionId: String): Unit`; `recover(token: Long, confirmedReset: Boolean): Unit`. Inject monotonic clock, serial scheduler, marker store and `(MockGpsStatus) -> Unit`. Status carries session/revision, phase, nullable interval/age in ms and nullable single-use recovery token.

- [ ] Write fake-clock tests (both reject-duplicate and replace-existing platforms), with barriers rather than sleeps:
```kotlin
@Test fun oldBlockedAddThenStopAndRestart() { /* release old add after new request */
    assertEquals(listOf("add:A", "disable:A", "remove:A", "add:B", "enable:B"), gps.calls)
    assertEquals(1, gps.maxConcurrentCalls)
}
@Test fun revokedDuringCleanupThenRetryWhileOff() {
    assertEquals(0, enablesAfterOff)
    assertFalse(store.pending)
}
```
- [ ] Add assertions for one add across rate churn, idempotent repeats, enable failure after add, disable exception still followed by removal, blocked publish/removal, permission loss, retry at 1000 not 999 ms, exhausted retry, service recreation and late callbacks. With marker, without marker on duplicate, on cancellation or stale confirmation assert zero unconfirmed removals. Check marker write failure prevents acquisition; ordinary denial offers no reset.
- [ ] Run MockGpsControllerTest and MockGpsRecoveryStoreTest. Expect missing controller/ownership transitions.
- [ ] Implement one application-context serial owner, no retained service references. Coalesce desired state and ticks, but preserve retirement barriers across Off/On. Invalidate synchronously; check session, lease and revision before calls/results. A stale successful add must be accounted for. A rate change during add adopts the registration if still wanted. No concurrent replacement worker when blocked.
- [ ] Move Android setup from the service into the adapter using the same provider properties and sink. Check own mock app authorisation before setup and publishes. Separate denial, possible duplicate (authorised valid GPS add rejected), transient failure and cleanup failure; never parse translated messages. Retry only the failed eligible operation, not a healthy registration. After exhaustion require Off/On or new Start; retry cleanup on explicit action or next authorised activation.
- [ ] Store only a pending flag atomically in `noBackupFilesDir` before add. Clear on definite non-registration or retirement, not ambiguous failure. Preserve uncertainty across restart. Gate the design's two reset cases on fresh confirmation, current authorisation and unchanged request. Remove only test GPS; reacquire at most once if still enabled and recording. No automatic takeover or repeated reset.
- [ ] Re-run both tests and MockLocationPublisherTest; expect PASS including ellipsoidal height and optional fields. Commit `Isolate mock GPS registration and recovery from capture`.

### Task 3: Qualify fresh observations and schedule output

**Files:** `core/capture/src/main/kotlin/org/rtkcollector/core/capture/AdvisoryFanout.kt`, `core/capture/src/test/kotlin/org/rtkcollector/core/capture/AdvisoryFanoutTest.kt`, new `A/mocklocation/{MockFixFeed,MockRoverEpochs}.kt`, `A/mocklocation/MockGpsController.kt`, new `T/mocklocation/{MockFixFeedTest,MockRoverEpochsTest}.kt`, `T/mocklocation/MockGpsControllerTest.kt`.
**Interfaces:** Add optional generation supplier `() -> Long` and per-chunk callback `(Long, Long) -> Unit` (generation, receipt elapsed ms) to AsyncAdvisoryFanout. `MockFixFeed.disconnect(): Unit`, `generation(): Long`, `offer(candidate: SolutionCandidate, generation: Long, receivedMs: Long, epoch: Long): Unit`, `select(nowMs: Long): BestSolutionSnapshot?`, `published(snapshot: BestSolutionSnapshot): Unit`. Feed scoped to session and mock policy. Tie parsed observations to a validated frame epoch where available, otherwise a source-local sequence on ingestion (never tick time). `MockRoverEpochs.record(frame: ByteArray, generation: Long, receivedMs: Long): Unit`, `receipt(epochMs: Long, generation: Long): Long?`.

- [ ] Add queue and feed tests: block parser across disconnect, inject stale partial frame and late solution, then new valid data. Assert:
```kotlin
@Test fun lateRoverSolutionIsNotNewUsbInput() {
    assertNull(epochs.receipt(oldEpoch, restored))
    assertEquals(newReceipt, epochs.receipt(newEpoch, restored))
}
@Test fun slowInputAtFiveHz() {
    assertEquals(listOf(0L, 1000L, 2000L), successfulTimes)
    assertEquals(1000L, status.intervalMs)
}
```
- [ ] Pin 5000 ms accepted, 5001 stale, invalid fix rejected, A/B/A deduplication, same coordinates at a new epoch accepted, UTC clock jump, RTKLIB_ONLY without native fix, AUTO_BEST with different screen source, queued corrections and week rollover. For each supported rate assert spacing and no catch-up burst after stalled work.
- [ ] Run `sh gradlew :core:capture:test --tests '*AdvisoryFanoutTest' --no-parallel` and the three named app tests. Expect missing generation/freshness checks.
- [ ] Stamp chunks at enqueue, not callback. On generation boundary discard partial parser state before consuming new input. Invalidate old offers immediately; preserve queue bounds, gap accounting and writer ordering. Do not mutate raw bytes.
- [ ] Use validated UM980 observation and UBX RAWX frames from the existing stream parsers. Match rover week/time-of-week to the native solution epoch in `app/src/main/cpp/rtklib_bridge.cpp:solution_time_millis` on the same time scale, allowing only demonstrated rounding (test fixtures for each route). Keep a bounded current-generation 5 s lookup. Reject unknown, ambiguous or old matches; never infer origin from callback time, correction bytes or the latest global RX offset.
- [ ] Select via existing BestSolutionSelector and mock policy on temporary candidates keyed by elapsed receipt time. Restore the selected original Android time in the snapshot before mapping; never emit elapsed time or raw GPST as Unix UTC. Keep monotonic age. Keep per-source successful observation high-water marks across rescheduling. Schedule one next opportunity, revalidate freshness before retry, update metrics only on successful current calls. Reset interval samples on change, interruption or failure. Stale calls cannot update UI or replay a fix already sent.
- [ ] Repeat tests; expect PASS. Commit `Bind mock fixes to live receiver epochs and monotonic cadence`.

### Task 4: Integrate service, live settings and USB lifecycle

**Files:** `A/recording/{RunningSetupConfiguration,RecordingSetupBridge,RecordingForegroundService,RecordingServiceState,BestSolutionTickLogic}.kt`; matching `T/recording/{RunningSetupConfigurationTest,RecordingSetupBridgeTest,MockGpsServiceTest,RecordingAlarmServiceTest,BestSolutionTickLogicTest}.kt`.
**Interfaces:** Extend `acceptMock(token: String?, admit: (RunningSetupSnapshot) -> Boolean): SetupBridgeReceipt?` and `updateMock(request: SetupPatchRequest, output: RecordingPolicyProfile, admit: (RunningSetupSnapshot) -> Boolean): SetupPatchResult` with a final nonblocking callback. Preserve old call sites via a default accepting lambda for model tests, never omit service admission. Use T2 request and T3 feed; expose immutable MockGpsStatus separately from best-solution display fields.

- [ ] Extend the T1 regression for repeated/rapid changes, failed admission, rejected locked/obsolete session, repeated token, denied Android setup after acceptance and lost receipt. Assert:
```kotlin
@Test fun rejectedAdmissionPreservesSnapshot() {
    assertTrue(running.updateMock(request, output) { false } is SetupPatchResult.Rejected)
    assertEquals(before, running.snapshot())
}
@Test fun deniedAfterAcceptanceDoesNotStopCapture() {
    assertTrue(receipt.accepted)
    assertEquals("NOT_PERMITTED", state.mockLocationState)
    assertArrayEquals(input, recordedRx)
}
```
- [ ] Add barrier tests for startup rollback, Stop dialog versus confirmed Stop, destruction, stale session cleanup, USB read failure/stall, slow binder and full reconnect. Require continuing raw append and independent Stop while provider work blocks; compare RX bytes before and after release. Run the five app classes; expect red against RC18.
- [ ] Call admission exactly once inside applyPatch after validation/revision calculation, before assigning active. Reject on refusal. Preserve idempotent request receipts and independent source updates. Defer platform calls and status delivery outside bridge locks.
- [ ] Wire Start, updateMockLocation, shutdown, startup failure and onDestroy into the controller. Stop scheduling via startBestSolutionTicker; remove duplicate setup/teardown, counters and old publish decisions. Keep screen selection and alarms independent; remove mock writes from `applyBestSolutionDisplayDelta`. Preserve existing dashboard data and throttle routine broadcasts.
- [ ] Connect buildAdvisoryFanout and RTKLIB snapshot intake to T3. Fence at first loss/stall, reopen only for the new RX generation; don't treat reconnection alone as a fix. Handle late snapshot-before-frame ordering by matching again on the next sample. Keep RTKLIB lazy.
- [ ] Carry scoped mock status, rate, interval, age, recovery token and sanitised transition reason via the existing app-private state path. Preserve unrelated lastError. Keep pending cleanup observable while idle through the process owner without restarting recording.
- [ ] Re-run the five classes and RecordingForegroundServiceTest; require green including T1. Commit `Apply live mock settings without re-registering GPS`.

### Task 5: Make real output and recovery visible

**Files:** `A/ui/MainActivity.kt`, `A/ui/dashboard/{DashboardModels,DashboardServiceMapper,HomeDashboard}.kt`, `T/ui/dashboard/{DashboardServiceMapperTest,DashboardStateTest}.kt`, `T/recording/MockGpsServiceTest.kt`, `docs/{user-workflows,android-background-operation}.md`.
**Interfaces:** Consume T4 status and RecordingSetupBridge.current()/result(). Add `recoveryToken: Long?` to MockGpsDashboardState. Replace string-based enabled inference. Add `onMockRecovery: (Long, Boolean) -> Unit` to Home, routing to T2 recover only after validation; do not dispatch a new Start.

- [ ] Pin display output with distinct screen and mock ages; test missed acknowledgement, recreated Activity, hidden selectors, Off with cleanup pending, stale confirmation and cancellation.
```kotlin
@Test fun slowInputShowsActualCadence() {
    assertEquals(5, state.mockGps.rateHz)
    assertEquals("Published 1.0 Hz | last 1000 ms | age 120 ms", state.fix.mockLocation)
}
@Test fun unrelatedErrorSurvivesRecovery() {
    assertEquals(usbError, after.lastError)
    assertNull(after.mockGps.recoveryToken)
}
```
- [ ] Run the three T5 app classes; expect wrong measured status or missing action.
- [ ] In updateMockGpsSelection preserve locks and next-Start behaviour. Show pending; reconcile session, revision and receipt before committing an active selection or offering retry/discard. Never activate a derived profile solely because it was saved.
- [ ] Show accepted rate on chip, mock outcome on Fix. Hide interval until two successes and when no longer current. Distinguish waiting, permission guidance, provider failure and pending cleanup, even when Off. Offer **Retry cleanup** for known ownership; **Reset mock GPS** only for T2 recovery cases, with warning about another app's test GPS and Cancel as safe exit. Revalidate token on action. Document limits of downstream delivery and recovery in operator and background docs.
- [ ] Re-run T5 tests; require PASS. Commit `Show requested and published mock GPS rates and scoped recovery actions`.

### Task 6: Verify integration and record field evidence

**Files:** `docs/specification/verification-matrix.md`, `docs/superpowers/plan-status.md`, applicable evidence receipts and semantic review under `docs/specification/`. Use existing `.github/workflows/android.yml` and `spec-compliance.yml`.

- [ ] Independently review full diff from a39d690 against each design section. Inspect all add/remove/publish call sites, queue limits, service ownership, byte preservation, log privacy, false success, stale session and blocked-call behaviour. Repair and rerun affected tests.
- [ ] Run `git diff --check a39d690`, `python3 tools/specification/spec_check.py --root . --full --summary-json` and `sh scripts/pre_push_check.sh` before any push. Require no diff errors, no blocking assurance findings and “Pre-push checks passed.” Resolve missing approvals/evidence explicitly. No skipping gates or assuming generated inputs exist.
- [ ] On authorised branch push verify hosted CI at the exact SHA: both debug JVM suites (including service regression), both Kotlin compilations, native checks and both release assemblies. Check that the core capture test actually ran; run its targeted command separately on a compatible host if necessary. Record run links and test counts. CI does not validate real mock delivery.
- [ ] On Android 10 P30 Pro and modern Android, note APK SHA, device/OS, receiver profile, actual USB baud and solution cadence. Select RtkCollector as mock app; use independent GPS listener with mock flag and timestamps. With changing fixes run 1 -> 5 -> 1 Hz, 2/10 Hz and rapid changes. Check advancing timestamps, no extra add, slow 1 Hz input, no apparent downstream rate guarantee.
- [ ] Verify USB loss/reconnect, permission revocation/restoration, Off/On, Stop cancellation, confirmed Stop, fresh Start and restart after interrupted cleanup on a test device. Check reset cancellation first. Compare listener/provider state before and after normal cleanup, settings persistence, complete raw capture and readable export. Keep private evidence outside Git.
- [ ] Record findings per requirement and device. Keep “Implemented, not field-tested” until real-device checks pass; failed behaviour reopens work. Update tracker/evidence in a scoped commit, recheck gates on final SHA. Do not tag, publish or advance 1.0.
