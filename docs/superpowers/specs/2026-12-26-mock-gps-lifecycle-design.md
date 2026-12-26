# Mock GPS lifecycle and live rate changes

2026-12-26 | RC18 baseline a39d690 | Option B selected; design pending review.

## Intent and evidence

Changing the Mock GPS rate during recording must not freeze Android GPS or
compromise receiver capture. On the Android 10 P30 Pro, the last mock fix was
around 14:25 local, the service stopped at 15:16:57, and the later system dump
still showed a usable mock GPS provider. The runtime ZIP ended before RC18
installation. The precise platform exception was not captured.

RC18 re-adds GPS on every accepted live rate change. [Android 10 source](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-10.0.0_r1/services/core/java/com/android/server/LocationManagerService.java#L3238-L3295)
rejects an already mocked name. A setup failure drops the publisher reference;
RC18 then skips removal. This is a credible failure path, not proof of the
exact Huawei implementation. Test the behaviour, not exception wording.

## Approaches

- A: Patch the service's rate-change branch. Smallest change, but does not
  resolve cleanup after partial startup, process death or racing work.
- **B (selected):** One dedicated controller owned by RecordingForegroundService.
  Separate provider lifetime, scheduling and outcome reporting from recording.
  The extra boundary makes failure and race tests possible without hardware.
- C: A second Android service. Rejected: more lifecycles, permissions and
  inter-service races for an output that exists only during recording.

## Operator contract

Keep the existing Home chip, saved profiles, locks and live-change workflow.
Off remains the default. Enabled defaults to 1 Hz; supported rates are 1, 2,
5 and 10 Hz. Idle edits affect the next Start only. The running service accepts
validated session/revision patches against its own snapshot. Show pending
until the service accepts the new configuration and controller request.
Rejected patches (including stale, locked or unschedulable changes) preserve
the previous snapshot and schedule; offer retry or discard. Reconcile a lost
acknowledgement with the service snapshot before retrying. Only commit the
selection once acknowledged. My proposal: a valid Off-to-On request stays
selected even if Android subsequently denies setup. Show the failure, never
claim publication or silently revert the user's choice. Off takes effect
without waiting for Android cleanup.

The chip shows the accepted setting. The existing Fix card shows the latest
outcome, measured rate and interval, and age of the **mock source**, not a
different dashboard solution. Example for a slow receiver:

    Mock GPS 5 Hz
    Mock loc   Published 1.0 Hz | last 1000 ms | age 120 ms

Measure the last two successful outgoing calls using monotonic time. Do not
claim delivery to downstream apps. Hide the rate until two successes in the
current cadence, and clear obsolete metrics on changes, interruptions or
failure. Distinguish waiting for a fresh fix, permission required, provider
failure and incomplete cleanup. A cleanup warning remains visible even when
the chip says Off. Clear only the resolved mock issue, never another error.
Record state transitions and sanitised causes, not coordinates or per-fix logs.

## Lifecycle and isolation

- The service supplies session identity, accepted settings, stream availability
  and advisory solution snapshots. One serial worker owns platform calls and
  scheduling. No platform call, retry, disk access or wait on the USB capture
  or UI thread. Keep controller work bounded, coalesce obsolete ticks and
  prevent catch-up bursts. Do not let a queued rate change undo Off or Stop.
- When enabled and authorised, add and enable GPS once. Track registration
  separately from the publisher, including the interval after add but before
  enable. A rate-only change replaces the schedule, not the provider. Preserve
  the last successful fix identity across rescheduling. Reapplying the same
  setting is idempotent while healthy.
- Bind work to session, receiver connection and settings generations. Invalidate
  obsolete work immediately; recheck before platform calls and before applying
  results. A call already inside Android cannot be recalled. Retire a late
  registration and ignore late status. Never let old cleanup remove a newer
  registration, including across service recreation in the same process.
- Use the existing mock source policy, altitude mapping and 5,000 ms maximum
  age. Publish only a new valid source observation, at most once per scheduled
  opportunity. Never refresh an old position by re-stamping it. USB loss or
  stall immediately suspends output. Reject queued pre-loss observations,
  including late parser results. Resume only on fresh post-reconnect input.
  Carry the connection generation from receiver input to the selected fix.
  For RTKLIB, require a new solution based on a rover observation from the
  restored connection, not just a newly emitted result. Neither a correction
  nor the callback time proves freshness. If provenance is unavailable, wait
  for verified fresh input; never require a native fix in RTKLIB-only mode.
  Do not switch to the phone GPS or fabricate fixes during a gap. Android and
  clients may retain a last-known fix; the app cannot erase client caches.
- Off, confirmed Stop, startup rollback and service destruction invalidate
  publication and request idempotent cleanup. Opening a Stop dialog does not.
  Try disable and removal independently, even if publishing never succeeded.
  Keep cleanup responsibility until removal succeeds or absence is established.
  Never block raw finalisation or a later recording awaiting platform cleanup;
  defer new mock acquisition while known retirement is unresolved. A blocked
  call must finish before another worker can touch GPS, even after a restart
  of the service in the same process.

## Recovery boundaries

Check Android mock-app authorisation on acquisition and while publishing;
denial or revocation stops publication, not recording. Do not equate every
platform exception with denial. Never bypass user choice or automatically
change Developer options. A failed publish does not advance success metrics.
On a transient failure retry once after one second while still current and
authorised; then remain degraded until explicit Off/On or another authorised
Start. Apply the same bounded retry to failed cleanup without restarting GPS.
After that, show **Retry cleanup** even when Off. While the process still
tracks its registration, retry retirement on that action or the next
authorised activation, including after service recreation. If authorisation
is missing, explain how to restore it. A cleanup-only action never enables GPS.
If ownership becomes uncertain, use the confirmation path below instead.

Process death cannot guarantee cleanup. Keep a private non-backed-up pending
registration marker (no position or receiver data), written before acquisition
and cleared on confirmed retirement or definitive failure to add. It signals
possible interrupted work, not exclusive ownership. Show pending cleanup on
relaunch even if Off. Never perform a destructive startup sweep.

My proposed recovery policy:

- Normal authorised activation uses the platform's standard add operation,
  which [may replace an existing provider](https://developer.android.com/reference/android/location/LocationManager#addTestProvider(java.lang.String,%20android.location.provider.ProviderProperties)).
  Do not pre-emptively remove GPS. If a pending marker from an earlier process
  exists, require confirmation before attempting replacement or removal.
- On older Android, an authorised add with known valid GPS parameters may
  reject a duplicate, even for an RC18 orphan with no marker. Treat that
  rejection as a **possible** conflict, not proof of ownership. Do not rely
  on localised error text or offer reset for ordinary permission failures.
- For those two recovery cases, offer **Reset mock GPS**. Explain that this
  may remove another app's test GPS provider. Cancel leaves it untouched.
  On confirmation recheck authorisation, session and requested state; abort
  if they changed. Remove only the test GPS provider. After confirmed removal
  or absence, reacquire once only for a still-enabled recording; when Off or
  idle, finish cleanup without acquiring. No loop or system-wide reset. If
  recovery fails, report it. Recording continues throughout.

## Verification and scope

Extend the contracts for ANDROID-MOCK-001/003/004, ANDROID-CONFIG-001,
UI-DASH-004 and PLAY-PERM-001 as needed in the canonical specification and
matrix before implementation. This design does not confer formal approval.

- Deterministic fake platform and clock: emulate Android 10 duplicate failure
  and modern replacement semantics. Verify one registration, no removal on
  1 -> 5 -> 1 Hz or rapid supported changes, new cadence, no duplicate fixes
  for 1 Hz input, no stale metrics, and one successful retirement.
- Exercise Off/On, stop during blocked add, enable, publish and cleanup,
  partial setup, failed disable, revocation, retries, stale generations,
  duplicate after process restart with and without a marker, reset and cancel.
  Include cleanup retry while Off, permission restoration, service recreation
  and late RTKLIB output based on pre-loss input. Prove no later session is
  affected and receiver RX remains byte-exact.
- Service tests distinguish patch rejection from acknowledged enablement
  followed by Android denial. Cover USB loss/recovery, source switching,
  provider failures and teardown. Check both variants in hosted CI. Keep
  Android 10 behaviour explicit in the fake even if a test shadow differs.
- On the P30 Pro and a modern Android device, use a moving or changing
  external fix and an independent GPS listener. Verify both transitions,
  slow input, USB interruption, Off/On and Stop. Check GPS is no longer
  mocked after normal cleanup, settings survive restart, and raw recording
  and export remain intact. Record device results separately from CI.

No receiver command, profile-format, source selection, raw recording, alarm,
permission declaration, distribution or release changes. Leave class layout,
Android adapters and test fixture organisation to the implementation plan.
