# Superpowers Plan Status

Last reviewed: 2027-01-01

## RC23 warnings, diagnostics and receiver recovery

**Completion target extended 2027-01-01:** verify public GitHub prerelease
`v1.0-RC23` and its stable-key APK after qualification (task 18). No Play
submission. Release readiness alone does not close this goal.

**In progress (development branch).** The owner approved the [design](specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md)
at `afd7312f` on top of `v1.0-RC22` (`a66f7e23`). The
[18-task plan](plans/2026-12-31-rc23-recovery-diagnostics-warnings.md)
has owner-approved contracts at 855dd8a6, 11/18 completed. One-tap individual and bulk warning
controls, matching icons and circular reset, app-wide Verbose coverage,
Debug-only disclosure, rotation and measured recording overhead are required
alongside verified USB recovery and context-aware alarm speech. The plan
holds the checkpoint ledger. The [binding run](https://github.com/holubp/rtkcollector/actions/runs/53096134245)
returned zero structural findings. This is not semantic or release qualification.
Warning-state tests passed in both variants at 5a6a9f2c; warning controls and reset tests passed both JVM variants at 60c988c4; paired visual verification passed at 7017ea65 (160 RC23 pairs and retained prior checks); the bounded receiver tap and capture tests passed at that SHA; Task 05 has a
[source inventory](../diagnostic-coverage.md), not verified coverage.
Task 10 has a demonstrated pre-fix assertion failure and passing regression
suites for receiver stream classification and silence/corruption timing.
Task 12 likewise has pre-fix assertion failures and passing hosted tests for
the configured UM980 baud negotiation, including late boot and cancelled writes.
Task 14's alarm phrase editors, migration and exclusion from portable backups
passed scoped hosted tests in both distributions; delivery remains open.
Task 06's repeat aggregation, idle timer and Stop ordering, and Task 07's
retention, immutable export and snapshot counters passed their hosted suites
for both distributions.
Task 16's recovery timeline passes the [two hosted suites at
`b4a265ce`](https://github.com/holubp/rtkcollector/actions/runs/53202430892):
two incidents, wall-clock rollback, separate player callbacks, and exact
raw capture with isolated diagnostic and audio paths. This is not a
hardware or acoustic result.
The [first complete timed workload](https://github.com/holubp/rtkcollector/actions/runs/53108205143)
found a 3,211,410 bytes/s median Verbose allocation increase against the
1 MiB/s budget. 93ceb136 reduces export copies and duplicate parsing; the
[hosted retest](https://github.com/holubp/rtkcollector/actions/runs/53151038553)
passed the ordinary Kotlin suites and reduced the increase to 1,365,273 bytes/s;
that retest still failed the allocation limit. The unchanged comparator
[passed at 7c799acd](https://github.com/holubp/rtkcollector/actions/runs/53153695545):
638,125 bytes/s of median Verbose allocation overhead against a 1 MiB/s limit,
with all 15 timed trials and six fault cases in the artifact. The aggregate
and final candidate still need qualification.
No device result or release is claimed.

## Post-RC21 alarms and warnings

**In progress.** The owner approved the [design](specs/2026-12-30-post-rc21-alarms-design.md)
at `d0883b1`, including beep-first playback and both base modes.
The [16-task implementation plan](plans/2026-12-30-post-rc21-alarms.md)
is in execution. See the [interactive visual reference](specs/references/post-rc21-alarms.html).
Task 1's formal contract and draft capability inventory are owner-approved.
Hosted structural checks are clean on the approved contract checkpoint.
Build identity passed both JVM distribution suites and hosted Sideload APK,
Google Play AAB and debug packaging checks on its development checkpoint.
Alarm defaults, migration and effect fences passed independent review and
hosted Kotlin regressions on their combined development checkpoint.
The directional NTRIP incident tracker and pure warning model passed scoped
review and hosted tests; they are integrated on the development branch.
Transfer and recording-health producers, managed playback, alarm settings
and the native warning overlay are integrated on the development branch.
Independent review found recording-status, effect isolation, caster identity,
settings revocation and cleanup issues. The integrated `a65fddfe` checkpoint
also addresses the later findings on delayed previews, retired NTRIP warnings
and warning scroll anchors. Exact-source independent review, hosted
qualification and stable-key packaging are still pending. Earlier Compose
captures and the browser reference were compared; the final paired comparison
is a hosted gate, and hardware blur and Bluetooth routing are separate device
checks. No RC22 release or Play upload at this checkpoint.

## RC21 field fixes

**In progress.** The owner approved the revised station-band design: show observed,
previously observed and advertised bands distinctly, with no background
candidate-stream probes. See the [RC21 checklist](plans/2026-12-28-rc21-field-fixes.md)
for that change and the RC20 caster, USB and UI follow-up. The independent
Astra xhigh plan review added regression gates for stale consent, USB at
open, incomplete RTCM observations, refresh publication and picker actions.
The owner approved all six exact requirement digests under
`2026-12-28-rc21-field-fixes`. The development branch
`codex/rc21-field-fixes` starts with `fb4b575`: requirement approvals,
RC21 signing dispatch/version code 21, and an intentionally red station-carrier
fixture. [Actions run 52383482272](https://github.com/holubp/rtkcollector/actions/runs/52383482272)
confirmed the expected test-first compilation failure. Subsequent commits
implemented advertised carrier metadata, typed editor/discovery refresh,
redacted diagnostics and USB compatibility. Kotlin, native, both release
variants and the visual jobs passed at `6221666`; assurance did not.
Revision-bound correction-password consent and accepted-generation station
band history were then implemented. The newer code compiled and 1,605 of
1,606 hosted unit tests passed on `6768be0`.
The no-band details sheet was 40 dp too tall; the correction places the
unreported status inside the existing GNSS row and retains the original
geometry and raster checks. The newest checkpoint also includes Home and
picker badges, guarded reset, and explicit unlisted-mountpoint advice.
Next: hosted requalification, complete the capability map and request its
approval, final independent safety audit, then exact-SHA signing and
publication. Hardware smoke tests and a real in-place RC20 upgrade are not
claimed. No assurance or release gate is waived.
Use the [published RC20 signing record](https://github.com/holubp/rtkcollector/releases/download/v1.0-RC20/rtkcollector-v1.0-RC20-sideload-release.apk.signing.txt)
as the update-compatibility identity check: certificate SHA-256
`d8047f43b2748198ae69ff773be13d3aa11c8ac36159dd4e6768a3ac2db3e329`.
Compare the actual candidate APK certificate in the hosted signing job and
the public asset checksum after upload. The release tag is still absent.
On `4d21e96`, [Actions run 52389582294](https://github.com/holubp/rtkcollector/actions/runs/52389582294)
passed Kotlin and the independent visual comparison, including the corrected
no-band station detail. It still has a draft assurance failure; no later
commit inherits these results as release evidence.
Astra xhigh held `7de85e1` for editor revision/failure atomicity, USB N4
identification, station freshness and MSM decoding, typed diagnostic
serialization, early picker taps and dropdown factory identity. Fixes are
integrated, and the later picker/cache and factory-identity findings are
closed. Astra xhigh passed full source semantics at `c6cc2fa`, scope
`sha256:821a2a62fdc7da56eaa870f0b18e0ef2eb3cea13cf4fdefc4d6518f818f5cb54`.
[Hosted CI for that source](https://github.com/holubp/rtkcollector/actions/runs/52397485934)
passed native tests, the test-compilation gate, both variants' debug unit
tests, the visual comparison, debug APK assembly and both release variants.
This result is separate from aggregate qualification of the final release
candidate. The owner approved the map
`sha256:d1ea08e4c38e9e06bb4aafe09ffb1289b29b69691474b04a36dea9e7a3fe637e`
under `2026-12-29-rc21-capability-map`. Pending receipts were rebound, not promoted;
final assurance metadata review, exact aggregate CI, signing and public
asset verification remain open.

## RC20 public-release field follow-up (2026-12-28)

**In progress.** The owner authorized completing and publicly releasing a
stable-signed RC20 after verification. See the [field follow-up checklist](plans/2026-12-28-rc20-field-follow-up.md)
for the scope, private-evidence findings, regressions and outstanding gates.
The prior field-test APK at `40d5d96` was an Actions artifact only. Its green
qualification does not verify subsequent fixes or authorize a Google Play
publication. The earlier RC20 no-publication statements below are historical.

## RC20 integration (2026-12-27)

**In progress (verification and integration fixes).** Both designs at `2deb917` were approved for planning. The
[22-task implementation plan](plans/2026-12-27-rc20.md) now incorporates
the six blockers and three amendments from the independent plan review.
The [review index](plans/2026-12-27-rc20.md#independent-plan-review-2026-12-27)
maps each to its tasks and required regression cases. Inline execution was
requested. The owner directed GitHub Actions-only qualification. Dedicated
development pushes can run red; integration and release require successful
CI for the exact candidate. The owner approved the Actions-only contract
and documentation inventory at `4d34dd3`. The [Actions baseline](https://github.com/holubp/rtkcollector/actions/runs/52156108702)
passed at `5b05d25`. The owner authorized drafting the
[RC20 proposal](../specification/conflict-review.md#rc20-contract-proposal)
on `codex/rc20-contract-review`. The owner separately approved the
[34 exact requirement digests](../specification/source-ledger.md#rc20-requirement-digests)
at `f4f733a` (`2026-12-27-rc20-contracts`). The owner authorized execution
through verification on dedicated development branches, including the scope
of necessary capability-map changes in advance. The [exact inventory binding](../specification/source-ledger.md#rc20-requirement-digests)
records Codex's scope check and digest, not a personal inspection of that
digest by the owner. No integration merge, tag or release is authorized.
See [T1 change impact](../specification/traceability.md#rc20-change-impact).
Capability-map binding, implementation, the final independent Astra xhigh
safety review, GitHub Actions, native visual comparisons and hardware runs
are separate gates. No RC20 release is authorized by design approval.

Development is on `codex/rc20-implementation`. The solver-boundary,
dashboard/Mock GPS, v3 settings, replay-format, M8T presets, profile-order
and compact header changes are present. The live handover and ranking
checkpoints passed the hosted Kotlin and native jobs at
[`0a7ed0b`](https://github.com/holubp/rtkcollector/actions/runs/52185505394)
and [`20a6f66`](https://github.com/holubp/rtkcollector/actions/runs/52185992747).
The [`ee43924` development run](https://github.com/holubp/rtkcollector/actions/runs/52191368224)
passed 1,470 app tests per build variant, with none skipped or failed. It
includes the real-socket rejected switch/restoration case, queued Mock GPS
withdrawal on solver retirement, and canonical caster binding. Its 37 native
tests include independent bidirectional RTKLIB solutions using separately
converted RTCM bases with a known 4 m ECEF displacement. This validates the
numeric native fixture, not every Android replay and interruption path.
That run also passed debug APK packaging and both release-variant jobs;
it did not pass the full specification assurance gate.

The [`b92ffb7` development run](https://github.com/holubp/rtkcollector/actions/runs/52191644340)
passed its Kotlin and native jobs, the pinned browser reference and the
paired switching-row comparison at 360 and 412 dp in both themes. The
comparison checks the number, order, height and horizontal bounds of visible
rows and rejects a deliberately perturbed fixture. Its 32 native Home captures
cover 320/360/412/760/840 dp. Typography, additional screenshot baselines,
physical P30 Pro and full field acceptance remain separate from these checks.

At [`f93eb0a`](https://github.com/holubp/rtkcollector/actions/runs/52196965659)
all 12 recording matrix cases passed in each Android variant, including
switching NTRIP sources while Mock GPS publication was blocked. That run
produced the candidate-specific debug APK for optional field testing.
At [`5297a50`](https://github.com/holubp/rtkcollector/actions/runs/52198208447)
the native fixture also returned to A after solving against B and retained
the expected epochs, solution quality, satellite counts and coordinate.
At [`5a72cd0`](https://github.com/holubp/rtkcollector/actions/runs/52198956433)
the Play unit-test artifact confirms the four list raster cases and the
two-caster credential rotation case. The latter run still failed its
older settings-import and sheet test fixtures.

The [first integrated audit candidate](https://github.com/holubp/rtkcollector/actions/runs/52201429295)
at `354f09f` passed 1,502 tests per Android variant, the 545 core/receiver
and 37 native cases, visual comparison and package checks. Its full
specification gate failed, and independent Astra xhigh identified ten
implementation and verification issues. It is not a field candidate.

The post-audit branch isolates slow advisory files and retired USB TX,
preserves cancelled handover provenance, binds temporary sources to their
caster revision, validates corresponding POS/NMEA epochs before replacement
and compares the current-source inset with the accepted browser reference.
Additional cases exercise archive/restore input equality and a pending
proof after caster rotation. The [post-audit development check](https://github.com/holubp/rtkcollector/actions/runs/52212582747)
at `3fd641e` was an intermediate checkpoint. The next independent Astra
xhigh review found additional defects, so even the later
[`0a9f0e7` run](https://github.com/holubp/rtkcollector/actions/runs/52215764045)
is not a qualification result. Its XML confirms 1,523 tests passed per
Android variant and 548 core/receiver tests, without skips. The 37 native
tests, paired visual comparison and all three APK/bundle jobs passed.
Full assurance did not pass.

At [`d2ad6c8`](https://github.com/holubp/rtkcollector/actions/runs/52219826109),
both variants passed 1,527 tests each, with 549 core/receiver and 37 native
tests. The paired visual and packaging jobs passed, but the independent
Astra xhigh review rejected qualification on eight remaining ownership,
archive-input and presentation paths.

The next repair round separates physical reconnect from blocked TX audits,
including two successive attachments, and makes raw Stop independent of
writer cleanup. Initial TX, the indexed correction files and the optional
mirror have separate ownership. Mixed-frame receiver replies, complete
converted navigation fields, cache publication and reorder scope are covered
by additional regressions. Intermediate Android runs passed the two-attachment,
acknowledgement and presentation isolation cases; confirm the entire set on
the current candidate. Pending receipt digests were refreshed from hosted
context without promoting unrun evidence or changing the Play publication blocker.
See the [named evidence and open cases](plans/2026-12-27-rc20.md#executed-evidence-and-open-cases).
Exact qualification, independent semantic review and physical hardware
acceptance remain open.

The [next development run at `7e3c4ce`](https://github.com/holubp/rtkcollector/actions/runs/52228855173)
passed 1,539 tests per Android variant, 550 core/receiver tests, 37 native
tests, the paired visual comparison and all package jobs. It covers RTCM
split across USB promotion: raw and local extraction remain complete, but
only a fully live frame enters the upload audit. Native validation rejects
an embedded NUL in converted navigation; a separate app test preserves prior
POS and NMEA on middle-segment navigation failure. The specification gate
and independent review did not qualify that commit.

Subsequent repairs initiate failed-start cleanup on physical USB detach
even while an initial TX audit is blocked, and separate durable profile
exports and recovery snapshots from an in-flight presentation order. The
final transition to Recording is fenced by USB identity. Request reply
framing and RTCM upload eligibility now fail closed on lost attribution
without discarding raw input. The [field-check handoff](plans/2026-12-27-rc20.md#field-check-handoff)
still requires the exact reviewed candidate, physical P30 Pro/M8T/UM980
checks and controlled caster/SAF observations. None of these development
commits is a release.

The [hosted replay check at `51c7f0b`](https://github.com/holubp/rtkcollector/actions/runs/52234199032/job/161528651286)
uses generated USB-format rover and RTCM bytes derived from the pinned public
RTKLIB fixture. Normal session writers retain three chronological A/B/A
intervals; prior to and after archive restore, Android replay stages those
exact rover and admitted base bytes, excluding an unadmitted frame. The real
host RTKLIB conversion and solver reproduced all 119 independently solved
POS epochs in both runs. Corrupt retained input did not invoke the solver
or replace the last valid result. This checks same-capture host replay, not
Android JNI, live hardware timing or the separate locked-screen field trial.
The [verification at `695de21`](https://github.com/holubp/rtkcollector/actions/runs/52237237250)
also reproduced all 238 native NMEA records, and passed 1,547 JVM tests
per Android variant plus 551 core and receiver tests, without skips or
failures. The regression cases require valid replay epochs before replacing
prior files and preserve diagnostics for legitimately rejected screened
positions. They do not upgrade field or review evidence.
The [isolated Reorder verification at `ee7416e`](https://github.com/holubp/rtkcollector/actions/runs/52238143395/job/161541170237)
passed all four Reorder UI cases in both Android variants. At 320 by 400 dp
and 1.8x font scale, the two sort actions, Cancel and Save have separate
48 dp targets above the list and do not move when the list scrolls. A
separate case verifies Close and access to Stop during a pending save.

## Manual NTRIP switching (RC20)

**M8T field follow-up (2026-12-28): in progress.** The field operator reported
that phone fallback did not acquire independently, switching opened on All
casters, the source strip implied a handover when none was active, and the
Position card lacked RTKLIB altitude and axis errors. The follow-up also
compacts the Home Mock GPS control. The supplied session confirms RTKLIB
accuracy was available and its GGA altitude and geoid fields were absent.
The fixes need fresh hosted qualification and a device retest. No private
session or runtime archive is part of the checkout or CI fixtures.
An upgraded install also exposed a missing built-in solution-policy dependency
in settings export. The fix supplements missing canonical policy/solver IDs
on read without changing saved profiles or weakening portable-backup checks.
The caster editors now distinguish saved and replacement passwords. Explicit
reveal reads only the committed profile and uses a time-limited protected
dialog; hosted verification and the device retest are pending.
Four consistently named M8T factory sets supersede the five-set layout.
The solution-only outputs remain explicit opt-ins, and stored solution-only
sets remain available as saved sets. Legacy chooser policies are normalized
without changing unrelated profile choices.
The eight field archives retained their declared receiver and correction bytes.
An independent audit found RTCM monitor undercounting after a damaged prefix
and native message totals presented as rover epochs; the follow-up fixes
framing recovery and separates the diagnostic counters. These changes do not
alter how raw receiver or correction bytes are saved.

**In progress.** [Switching design](specs/2026-12-27-ntrip-switching-design.md)
and [accepted visual reference, revised A](specs/references/rc20-ntrip-switching.html).
The operator chose the compact list with constellation labels, independent
Save and details before switching. The operator also chose independent
RTKLIB regeneration per accepted base segment, assembled in time order
without filling gaps. Track SW-UI, SW-POS, SW-CACHE, SW-SELECT, SW-LIVE and
SW-REPLAY separately. Android screenshot comparisons against the pinned
reference are required before release. The interactive preview is not Android
evidence. Plan tasks 13-20 cover discovery, selection, handover and replay.
No new GGA transmission or automatic roaming.

## M8T recording, Home status, list ordering and RC19 field follow-up (2026-12-27)

**Implemented, not field-tested.** The [RC20 design](specs/2026-12-27-m8t-recording-and-profile-order-design.md)
covers M8T workflow selection, recording presets and solution outputs.
[RC20-HOME](specs/2026-12-27-m8t-recording-and-profile-order-design.md#compact-home-status-rc20-home)
uses [accepted header A](specs/references/rc20-home-status.html): keep the
logo and replace the text badge beside Mock GPS with a fixed-width icon.
Native visual comparisons and the P30 Pro overlap check remain pending.
[RC20-ORDER](specs/2026-12-27-m8t-recording-and-profile-order-design.md#profile-and-workflow-ordering-rc20-order)
extends drag and alphabetical reordering to all ten profile families plus
workflows, from Menu and Home even during recording. Shared display orders
must round-trip separately from configuration arrays, with no change to
recording, current or next setup, or service state. Five additional checks
cover RTKLIB time conversion, consistent
dashboard fixes, local accuracy estimates, buffered solution loss and optional
Mock GPS satellite extras. The dashboard failure was reproduced on RC19.
The cause of the Huawei system restart is unconfirmed. Plan tasks 2-12 cover
the recording and presentation changes. The P30 Pro run remains pending.

## Mock GPS lifecycle and live rate changes (2026-12-26)

**In progress.** [Design](specs/2026-12-26-mock-gps-lifecycle-design.md) and
[plan](plans/2026-12-26-mock-gps-lifecycle.md) approved. The owner approved the
formal requirements and the updated capability inventory at digest
`72b887b5...`, including the two added parser relations. The service
and dashboard are implemented in the work branch. Cached API 33 service tests
reproduced the RC18 duplicate add and passed on the updated service, including
RAWX playback with a fake native backend and a blocked mock-provider call.
Astra xhigh passed the epoch/covariance and Off-to-On replay repairs. Both
receiver-route replay regressions reproduced on the prior code and pass on
the update. APK assembly waits for unit tests in CI. Current assurance,
hosted API 29 and native checks, plus layout and device checks, remain.
At this checkpoint RC19 was not yet published.

## USB presence and read-only firmware (2026-12-26)

**Implemented, not field-tested.** [Plan](plans/2026-12-26-receiver-firmware.md).
Check the idle badge on USB changes and the offline query on real UM980 and
u-blox hardware. Compare a confirmed UM980 against the third-party listing
only on request; flashing is outside 1.0.

## RC17 field follow-up (2026-12-26)

**Implemented, not field-tested.** Align the init profile highlight with the
effective selection and keep name suffixes visible. Device console uses an
explicit host baud, both startup phases, exclusive receiver ownership and
bounded live rendering. Acknowledging a receiver loss dismisses its notification
across reinitialisation replies without disabling recovery or future alarms.
Check the console and silent-profile sequence on real UM980 hardware before
promoting a new candidate.

## 1.0 GitHub release preparation

**In progress.** Stage RC18 as version 1.0 (19), keeping optional external
GNSS mock output discoverable in both non-debuggable release variants.
RC17 was published at 4353346. RC18 includes the field fixes at 24beb57 and
USB presence and firmware at 06b15a6. Require Android and tag CI, two signed
builds, and verification of all six assets before GitHub prerelease.
The [RC18 checklist](../releases/1.0-RC18.md) requires device acceptance
before the final tag. Stable publication remains pending.
Play enrollment and PLAY-DATA-001 remain separate; no Play approval is implied.

## RC16 session browser, replay and EUREF-IP (2026-12-12)

**Implemented, not field-tested.** See the
[operator checks](../specification/ui-requirements.md#rc16-operator-acceptance-checks)
and [EUREF-IP setup](../user-workflows.md#set-up-euref-ip). Sessions separates
primary actions from a collapsible group and uses lifecycle evidence for
status. RTKLIB reports each pass from its time callbacks. The download
example supplies no account or station. Check short-screen layouts, long
replay and a user-authorized stream on a device.

## UM980 screened replay (2026-12-12)

**Implemented, not field-tested.** See the dated addendum in
[completed-session regeneration](specs/2026-06-23-rtklib-completed-session-regeneration-design.md).
The older modes retain their solver settings. All offline Unicore conversions
can recover intact frames following a corrupt length or CRC. Postprocessing
resets low-speed RMC course history between recordings.

The optional three-frequency mode leaves full diagnostics separate from a
strict horizontal track. Local JNI + JVM replay of three finalized sessions:

| Recording (UTC start) | Full POS | Kept fixed | Kept float | GPX segments |
| --- | ---: | ---: | ---: | ---: |
| Nov 21 13:35 | 5,719 | 0 | 0 | 0 |
| Nov 21 15:22 | 5,109 | 169 | 0 | 37 |
| Nov 22 13:22 | 7,107 | 2,085 | 106 | 221 |

Both Nov 21 selections match the separately screened, resynchronized
experiments. An October session marked CLOSE_FAILED was refused for the
new mode. This is coverage and agreement with the same receiver, not an
independent measurement of accuracy. No private inputs or tracks are bundled.

Regression checks: generated native decoder and RMC tests, session lease,
rollback, late conflicting evidence and preservation of original inputs,
receiver solutions, metadata, events and quality files through replay and ZIP
sharing. On Android, repeat with a stopped UM980 rover recording with raw
observations and corrections, compare original files after sharing, inspect
GPX gaps and confirm the no-points result clears prior screened files.

## Lossless recording exports

**Implemented, not field-tested.** [Checkpoints](plans/2026-12-12-lossless-exports.md).
The failed-close sample rules out treating raw replay as a universal backup.
The Full default keeps the old layout. After a successful UM980 stop, opt-in
Standard and Essential pack the original sidecars in app storage. Test USB
COM1 acceptance of the four revised profiles, packing while backgrounded,
low storage, Android directory sync, SAF provider behaviour and sharing on
a real phone. No private captures or credentials are part of the test suite.

RC15 integration: replay owns one session lease and reads packed receiver
evidence in place. Check Standard and Essential replay before and after
Restore exports; a corrupt pack must not retire an earlier valid track.
Rebuild JSON marks derived rows so they cannot substitute for live
BESTNAVB history. Comparing packed and loose screening against the same
native solutions reproduced the same tracks and decisions. All 60 original
files in four local sessions matched the restored and shared bytes,
including receiver solutions, raw input, metadata and quality history.

## RC14 follow-up: RTKLIB regeneration

**Implemented, not field-tested.** Baseline `9df33a8` produced no rover
observations on five local UM980 compact recordings in both modes. Decode
24-byte OBSVMCMPB records in the pinned Unicore shim and seed RTCM conversion
with the first rover observation instead of the replay week. Raw input and
solver settings are unchanged. The native host tests cover file and live
decoding, invalid frames and RINEX conversion with a synthetic RTCM base.

Local JNI replay: forward and combined each gave matching POS and valid GGA
counts of 8,285 (October 31), 196 (November 1) and 7,085 (November 22).
The November 22 input contained 7,107 CRC-valid OBSVMCMPB frames. POS times
and GGA UTC matched; all 28,340 NMEA checksums passed. The two October 25
sessions now yield observations but no positions; their converted navigation
data covered just one and two satellites. No coordinates or recordings are
committed. Check regeneration and sharing on an installed Android build;
these counts do not validate position accuracy or field performance.

## Recording and credential safety audit

Baseline RC13 (3977105). **Implemented, not field-tested**. Repairs keep the approved recording
ownership, explicit transport selection and export consent model.

| Scope | Implementation and checks | Remaining verification |
| --- | --- | --- |
| ARCH-RAW-001..004, ARCH-WRITER-001..003 | Direct RX writes, isolated sidecar buffering, bounded shutdown command admission; SessionWritersTest covers exact tails and interruption. | Kill during high-rate capture; compare app-private and SAF byte sequences. |
| ANDROID-CAPTURE-001, ANDROID-STATE-002, ANDROID-USB-001..004 | Coalesced dashboard, parser progress fence, full-duplex USB retirement, identity and baud recovery. AdvisoryFanoutTest, ReceiverRecoveryOwnershipTest, StateBroadcastRateLimiterTest and maintenance probe tests. | Soak UM980/FTDI and u-blox with a hub reset, quiet intervals, deliberate Stop and delayed provider. Check raw bytes and alarm recovery, including background reconnect. |
| SEC-SECRETS-001/002, SEC-SETTINGS-001 | Non-prefilled password edits, endpoint matching, no implicit device transfer, expiring read-only settings shares. NtripCredentialEditTest and SettingsBackupSharePolicyTest. | Verify Android Keystore loss, OEM transfer and recipient access across process death. |
| SEC-IMPORT-001..006 | Original validated input retained through preview; restore preflight, anonymous routes and password re-entry after partial failures. SettingsImportModelsTest and LegacyProfileMigrationPlannerTest. | Transfer synthetic accounts between two installations, with and without passwords, legacy overrides and revoked SAF grants. |

Follow-up review covers separate shutdown TX ownership, permission denial
across ambiguous enumeration, processed input time versus parser lag, distinct
loss/recovery snapshots, anonymous sources with dormant unreadable secrets and
credential restore across Activity recreation and finish. A JVM halt without close or
flush preserved all 1,244,006 synthetic bytes in the app-private writer test.
Local JVM coverage includes cancellation racing USB submission, cross-endpoint
completion, timeouts, lost advisory chunks and anonymous live source changes.
The Termux suite covers additional detach cases: a pending completion, a
completion arriving during cancellation, a delayed completion after cancel
returns and an unresponsive cancellation callback. Android-only service and import tests
are compile-checked locally; run those on a clean host. On hardware, compare
the raw sequence at full data rate while correction TX and USB detach overlap;
verify no stale data from the old handle is attributed to the next session.
Use numbered synthetic receiver streams and disposable test accounts. No
field, power-loss, provider or publication claim follows from local JVM tests.

## Previous release notes

Current Stop-dialog follow-up: **Implemented, not field-tested; updated RC12
published.** Owner-approved replacement source `fa4c779`, stable build41534929128,
APK checksum `ab8f11ab...`. Full CI41532859489 passed 2,869 JVM tests / 360 suites
with no failures/errors/skips, 30 native tests, both lint checks, assembly and
signing smoke. Downloaded reports verify all 72 service cases per variant and
192 fully visible button observations across SDK33/35, phases/directions and
narrow/wide layouts, retaining the 12dp gap. Actual downloaded stable signature,
manifest/ABIs/16KiB alignment, packed styles and both source archives (738 files
each) were verified, then public release state checked. Production changes are
only four style items; service, USB recovery, alarms, authorization and countdown
logic are unchanged. Both resource regressions have RED/GREEN evidence; the
comprehensive diagnostic and focused Sol-high review confirmed/corrected native
bottom-baseline clipping without dropping assertions or extending phase timing.
Earlier failed fixture checks and prior source/APK identities remain in the
plan/release history. Physical-device appearance/font-scale/USB/audio checks
remain pending, and the old RC11 initiating touch/control remains unproven.

This tracker summarises implementation status for the larger Superpowers plans.
It is intentionally separate from the historical step-by-step plan files so
agents can update status without rewriting old execution notes.

This file is the GitHub-tracked cross-agent status source. When a user,
reviewer or another agent suggests a status correction, validate the correction
against repository evidence before changing this file.

Status meanings:

- `Done`: functionality is present in code/docs and no specific open work is
  known beyond normal regression testing.
- `Implemented, not field-tested`: first implementation is present, but real
  hardware/provider or broader field validation is still needed.
- `Open`: planned or discussed, but not yet implemented end to end.
- `In progress`: current work exists, but the implementation is incomplete or
  not yet settled.

| Area | Related plan(s) | Status | Notes |
| --- | --- | --- | --- |
| Compact satellite-bar visibility repair | `2026-06-25-satellite-monitor-bars-completion.md`, 2026-11-05 repair checkpoint | Implemented, not field-tested | Box borders now depend on the measured pixel budget; narrow bars retain their colored fill and gaps without outlines. Frequency columns reflow only when borderless boxes would be too thin, using actual label measurements and density-aware rounding. All 17 focused model tests pass, including 75 density/font/width combinations; production sideload Kotlin compilation passed. Independent scoped review found no blockers. Counts, colors, detailed screen and capture/service code are unchanged. Final publication gates remain enforced; real phone appearance in both themes remains unverified. |
| Recording Stop confirmation and Advanced settings | `2026-11-01-recording-stop-confirmation.md`; `2026-11-01-recording-stop-confirmation-design.md`; `2026-11-01-stop-confirmation-timer-repair-design.md` | Implemented, not field-tested | Shared session-bound confirmation, configurable 2/10-second countdowns, Advanced settings, bounded provenance and lifecycle/navigation cancellation are implemented. Current owner-approved RC12 replacement is source fa4c779, stable build41534929128; old/new history is in docs/releases/1.0-RC12.md. Centered filled actions now have a 12dp gap and explicit alignment preventing native baseline clipping. CI41532859489 passed 2,869 JVM tests, all 72 service cases per variant and resource-applied SDK33/35 layout matrices, 30 native tests, both lint checks, assembly and signing smoke. Local gate passed 1,507 JVM tests. Downloaded APK signature/manifest/ABIs/alignment/packed styles and both source archives were verified before publication. Independent Sol reviews found no blockers; source production delta is four style items with recording/USB/alarm/auth/timing code unchanged. Physical-device appearance/font-scale/USB/audio and the old RC11 initiating trigger remain unproven. |
| P30 Pro recording startup and finalization safety | `2026-11-01-p30pro-recording-safety.md`; `2026-11-01-p30pro-recording-safety-design.md` | Implemented, not field-tested | RC11 published 2026-11-01 with stable-signed GitHub-built APK; tag/runtime source `54c34fc`. Sol-high and supplementary Astra-high reviews closed all concrete findings. Full local gate passed 1,484 JVM results/196 suites; host CI `41303130604` passed 2,769 tests/354 suites with zero failures/errors/skips, 30 native checks, both variants, lint and assembly. Main CI `41303993708` and stable APK build `41304029992` also passed. Downloaded APK checksum, source binding, exact stable signer/v2/v3, package/version/code, both ARM ABIs and native alignment verified. See `docs/releases/1.0-RC11.md` for links/hash. Physical P30/vendor/SAF validation and precise historical kill/exception identity remain unproven; no device or unenrolled evidence receipt is marked passing. |
| RC10 specification assurance reconciliation | `2026-10-30-rc10-specification-assurance.md` | Implemented, not field-tested | Model 6 tooling, templates and CI are integrated. Owner approved 49 revised/new digests and the capability inventory, retaining 107 prior approvals: 160 requirements/156 normative, 313 honest receipts and 236 mapped runtime files. Full independent audit reconciled 713 paths/736 pairs with no unresolved source findings; its exact attestation is committed in runtime source `279294b`. Full local pre-push passed for that tree, including strict assurance and 1,444 tests/193 suites. Pending evidence was not promoted to passing receipts. GitHub event/provider checks and other manual obligations retain their recorded maturity. Owner-authored work is exempt from GitHub protection/second-reviewer requirements, not local/audit/CI/signing gates; no remote protection or universal enforced-compliance claim. Exact published-tag CI/signing results belong in GitHub checks and the RC10 release record. |
| RC10 USB recovery and alarm audibility | `2026-10-30-background-usb-recovery.md`, `2026-10-30-muted-alarm-warning.md`; ANDROID-USB-002, ANDROID-ALARM-009 | Implemented, not field-tested | Runtime source `279294b` includes the RC9 retry-sleep crash repair, service USB permission recovery, dead-handle gating, epoch fences, muted-audio warnings, protocol-clock correction and all independently closed audit repairs. Full local gate: 1,444 tests/193 suites, zero failures/errors/skips in executed tests. Three Robolectric classes compile locally and execute in clean-host CI. Native/build fault suite: 30 tests; final targeted RTKLIB suite: 39 tests. Version RC10/code 11; RC9 unchanged. Publication requires exact-tag host CI, stable signing and independent APK verification, recorded in GitHub. Device/default-USB/vendor/SAF/Compose/alarm field checks remain unexecuted rather than claimed complete. |
| Recording alarms (RC9) | `2026-10-29-recording-alarms-design.md`, `2026-10-29-alarm-bluetooth-routing-design.md`, `2026-10-29-recording-alarms.md` | Implemented, not field-tested | Astra review/re-review closed all eight findings and CI-discovered repairs. Clean local gate: 1,341 tests/192 suites. CI 41018587649: 2,470 tests/346 suites, both variants/full release lint/native assembly/signing checks passed at 1bab0d2. RC9 published after stable build 41019722166 and independent checksum/signature/package/ABI/permissions checks; see docs/releases/1.0-RC9.md. Owner-approved RC9-only strict-gate deferral is not a strict-checker pass. Android/watch/Bluetooth and cable-pull field checks remain unexecuted. |
| Battery-optimisation settings shortcut | Bounded approved design; `UI-DASH-006` | Implemented, not field-tested | The warning has a Fix it action in compact and rail layouts. Opens standard battery settings with app-details fallback and a manual-settings message if both are unavailable; Activity resume rechecks exemption without changing recording state. Focused tests were red before implementation and green afterward. Checked-in pre-push session `76559` passed on 2026-10-03: 1215 tests across 164 suites, zero failures/errors/skips, production and all JVM test sources compiled. Independent requested Sol-medium review found no blocking code/spec issue; its evidence-wording correction is incorporated (simulated fallback tests do not prove Android intent resolution). On 2026-10-03 the owner instructed release of this follow-up as the next RC; RC7 uses version code 8 and checked-in release gates, with strict-framework integration still deferred. RC7 workflow results and APK/checksum/signing receipt on GitHub are the authoritative publication evidence; see `docs/releases/1.0-RC7.md`. Device settings, return refresh and layout checks remain pending. |
| Settings/profile ownership consistency | `2026-10-02-settings-profile-ownership.md` | Implemented, not field-tested | Original-scope implementation and independent Sol-high audit are complete. Final checked-in pre-push gate passed on 2026-10-03: 1212 tests across 164 suites, no failures/errors/skips; production and all app JVM test sources compiled. Clean-host CI run `37113929234` passed both distribution variants, native assembly and signing checks for `f480c6d`; its XML reports contain 2145 test executions across 284 suites with zero failures/errors/skips. The initial CI run caught an outdated Robolectric cache assertion, corrected to verify generated ASK IDs without changing production behavior. RC6 source on main and the release tag is `f480c6d`, version code 7; the GitHub RC6 release is the authoritative APK/checksum/signing-receipt record (release build run `37114265604`). Review fixes cover journaled migration repair, session-owned initial and accepted-live ASK cleanup, shared receiver baud validation, command-phase/secret submission preservation and read/write SAF authority. On 2026-10-03 the owner explicitly authorized RC6 release with checked-in gates, deferring integration of the separate uncommitted strict assurance framework until after owner validation; this is a release-specific exception, not a passing strict-checker claim. Android/receiver validation remains pending as listed in the RC6 release notes. Review-supplement proposals remain unapproved extensions. |
| Stable sideload signing | `2026-09-29-stable-sideload-signing.md` | Implemented, not field-tested | Owner confirms independent backup outside GitHub. Stable-key RC4 release runs `36850174366` and `36850525062` passed; both downloaded APKs verified with identical checksum and pinned signer. RC5 release run `36913195652` passed; the downloaded APK checksum and single pinned signer were independently verified (see RC5 plan). An RC4-to-RC5 in-place device update is still untested. |
| Branding and logos | `2026-06-11-logo-branding-assets.md` | Done | Source logos, generator, Android launcher assets and rectangular badge assets are in place. |
| NTRIP/correction robustness | `2026-06-07-profiled-recording-fixes.md`, `2026-06-12-field-hardening-settings-telemetry.md` | Done | NTRIP v2-style client behaviour, mountpoint handling, correction recording, reconnect/auth policy and explicit terminal state for callback failures are implemented. False replacement results enter a visible degraded retry state that clears when connection work starts. Bounded shutdown retains the reconnect coordinator through join or final quiescent release, deactivates and drains correction callbacks, retains unconfirmed workers for retry and defers session-writer finalisation until intake stops. Correction callbacks and upload paths remain isolated from byte-exact receiver capture; keep field-regression testing with real casters. |
| NTRIP TLS completion | `2026-09-25-ntrip-rc4.md` | Implemented, not field-tested | RC4 implements system-trusted TLS and explicit plaintext in both variants for correction, sourcetable and source upload; legacy unsafe TLS remains blocked. Compact metadata replaces build-policy messages in the error area. Local/full-host variant tests, debug assembly and independent review pass. Owner reports successful TLS and plaintext connections with the GitHub RC4 APK; RC3 also covered TLS sourcetable retrieval and plaintext correction intake. Remaining field scope is changed UI/failure behavior, additional paths not specifically reported and Play-variant testing, not repeating successful TLS connection evidence. The `v1.0-RC4` tag points to `e6dd75fb0e41e6333f9978d4a64f1e80edd27d8b`; original release run `36151439279` APK checksum was verified (`093dbed781a817bbfa93d8845c8eb73709870913ab2dd3a2e4e0d4497160c711`). Stable-key re-release verified in runs `36850174366` and `36850525062`; see sideload signing row. Play publication remains blocked by the plaintext-sensitive-data policy conflict. |
| USB access and older Android handling | `2026-06-12-usb-access-permission.md`, `2026-06-12-field-hardening-settings-telemetry.md` | Done | Start/USB access paths and stale-permission diagnostics are implemented. Huawei/vendor Android remains a recommended manual smoke test. |
| Receiver protocol health recovery | `2026-06-21-receiver-protocol-health-recovery.md` | Implemented, not field-tested | Protocol-level bytes-without-valid-frame detection, degraded USB session events and reconnect hooks are implemented for UM980/Unicore, u-blox and generic NMEA receiver families. Needs long-running hardware validation with the bad-stream condition. |
| Persistent receiver writes | `2026-06-12-persistent-receiver-writes.md` | Implemented, not field-tested | Explicit warned `SAVECONFIG` flows and target-baud persistence support are implemented. Raw writer failures during startup, reconnect and persistent maintenance are classified as fatal storage failures rather than USB retries. Hardware and storage-provider verification remain important. |
| Device console | `2026-06-14-device-console.md` | Done | Idle-only device console source and tests are present, including connect/disconnect, command input and output-buffer behaviour. |
| App logs and performance monitoring | `2026-10-26-tiered-diagnostics-design.md`, `2026-10-26-tiered-diagnostics.md`; historical `2026-06-21-diagnostics-share-logs-design.md` | Implemented, not field-tested | Persistent Minimal/Verbose/Debug, configurable initial 10 MB cap, essential events, recovery evidence and stop provenance implemented. Independent review findings repaired; checked-in Termux pre-push gate passed with 1,245 tests, zero failures/errors/skips. Human:holubp approved the ARCH-WRITER-002 diagnostic-tail exception and RC8-specific use of checked-in gates plus GitHub CI on 2026-10-26; strict-framework integration remains separate. Clean-host CI/release evidence is recorded on the RC8 GitHub release when published. Android layout/lifecycle and high-rate receiver validation remain unexecuted. Performance monitoring stays independent. |
| Session export, NMEA export, archive/restore and error expiry | `2026-06-11-session-browser-archive.md`, `2026-06-14-session-nmea-export-error-expiry-and-dashboard-overflow.md` | Implemented, not field-tested | ZIP and NMEA share, archive and delete operations recheck active-session state under an operation lease; verified archive/restore/delete, bounded path-safe extraction, partial-share cleanup, rollback-safe NMEA replacement/re-export and dashboard error expiry are implemented. Android provider, lifecycle and real-session regression testing remain open. |
| u-blox M8T support and Android mock provider | `2026-06-13-ublox-m8t-and-mock-provider.md`, `2026-06-16-pr-1-ublox-mock-provider-integration.md`, `2026-06-22-rtklib-card-and-ublox-dop-monitoring.md`, `2026-06-22-mock-provider-api-maximization.md` | Implemented, not field-tested | UBX framing/parser/profile code, NAV-PVT/NAV-SAT/NAV-DOP monitoring, solution arbitration and mock-location adapter exist with tests. M8T field recordings from 2026-06-22 validate plain 1 Hz recording, 5 Hz raw/NAV monitoring, NTRIP outage recovery and USB disconnect/reconnect recovery at the session level. Mock altitude uses ellipsoidal height, and the adapter publishes available vertical accuracy and MSL altitude through API-gated Android `Location` fields. Satellite counts are exposed as best-effort extras; full `GnssStatus` remains unavailable through Android's public mock-location API. Mock-provider field behaviour still needs Android live validation using a solution source that actually produces fresh positions; the RTKLIB-only M8T field run exposed an RTKLIB publication/output gap rather than a mock API limitation. |
| SAF storage feature equivalence | `2026-06-08-field-test-hardening.md`, `2026-06-11-session-browser-archive.md`, `2026-06-14-session-nmea-export-error-expiry-and-dashboard-overflow.md` | Implemented, not field-tested | SAF browsing/actions, archive/restore/delete, bounded archive verification and rollback-safe NMEA re-export are present. Storage profiles use the Android folder picker with persisted write permission, while imported SAF URI text is sanitised and requires local reselection. Needs provider-level validation across common Android document providers. |
| PPP status and UM980 PPPNAV handling | `2026-06-11-um980-rtk-monitoring-and-editor-input.md` | Implemented, not field-tested | PPPNAV parsing and dashboard mapping distinguish unavailable telemetry, not started/no convergence, converging and converged states. Continue field regression with live PPP sessions. |
| Temporary-base to fixed-base workflow | `2026-06-16-base-workflow-coordinate-actions.md`, `2026-06-18-base-rtcm-ntrip-caster-upload.md`, `2026-06-28-dashboard-upload-fixed-base-gap-closure.md`, `2026-07-06-device-filter-and-fixed-base-handoff.md` | Implemented, not field-tested | Coordinate copying/averaging, accepted-coordinate persistence, manual/imported coordinates and fixed-base transition exist. Accepted base coordinates keep ellipsoidal height, MSL altitude and geoid separation distinct; UM980 fixed-base command generation requires MSL altitude. Dashboard Base now asks whether to use current or averaged coordinates, offers only fixed-base settings sets whose command profile contains `MODE BASE`, derives immutable settings/profile targets, updates editable targets in place only after final confirmation, stops recording and leaves Start/Upload under user control. Needs real UM980 base workflow field validation. |
| Base RTCM NTRIP caster upload | `2026-06-17-base-rtcm-ntrip-caster-upload-design.md`, `2026-06-18-base-rtcm-ntrip-caster-upload.md`, `2026-06-27-ntrip-caster-upload-monitor-and-safety.md`, `2026-06-28-dashboard-upload-fixed-base-gap-closure.md` | Implemented, not field-tested | Upload profiles, start validation, minimum RTCM command sanity checks, bounded upload controller, `base-caster-upload.rtcm3`, redacted metadata/events, upload monitor visibility, retry/safety/watchdog enforcement, RTCM-rate telemetry and main-screen Off/Profile upload selection are implemented. Needs live caster/base hardware validation. |
| Built-in UM980 command profiles | `2026-06-08-integrated-v1-usability-and-um980-telemetry.md`, `2026-06-11-um980-rtk-monitoring-and-editor-input.md` | Implemented, not field-tested | Protected built-in profiles exist for UM980 multi-Hz binary RTK+PPP, ASCII RTK+PPP variants and base use, with migration from legacy user profiles. Hardware validation remains required. |
| In-phone RTKLIB real-time solution | `2026-06-06-rtkcollector-v1-workflows.md`, `2026-06-19-rtklib-ex-realtime-mvp.md`, `2026-06-19-rtklib-ex-native-and-obsvmcmpb-completion.md`, `2026-06-21-rtklib-rtksvr-native-backend.md`, `2026-06-22-rtklib-card-and-ublox-dop-monitoring.md`, `2026-06-22-rtklib-solution-output-and-mock.md`, `2026-06-23-rtklib-completed-session-regeneration-design.md`, `2026-06-25-satellite-monitor-bars-completion.md` | In progress | RTKLIB-EX routing/API foundation, bounded worker, app-side profiles/settings references, UM980 OBSVMB RTKLIB command profile, separate session artifacts, route/snapshot metadata, local pinned-checkout automation, native JNI bridge/build glue, NMEA/POS native output plumbing, named OBSVMCMPB decoder shim, UM980 sample-readiness tooling and dashboard RTKLIB card with solution lat/lon/ellipsoidal-height/H-V accuracy are implemented. The JNI bridge now uses RTKLIB `rtksvr_t` memory-buffer stream processing, reports solution timestamps as Unix/wall-clock milliseconds for freshness checks and exports bounded per-satellite/per-frequency usage for satellite-monitor bars. Kotlin maps fresh RTKLIB snapshots into `SolutionCandidate(engine=RTKLIB_REALTIME)` and synthesizes minimal RTKLIB NMEA/POS rows when native solution text streams are empty. Completed filesystem sessions can request native RTKLIB-EX postprocessing through `convrnx()` plus `postpos()` and write forward or forward/backward NMEA/POS artifacts. Satellite-monitor bars now aggregate explicit UM980/u-blox rover observations, RTCM MSM base visibility and RTKLIB/in-device solution usage while keeping partial frequency inference visible. Local Termux has no valid runnable NDK for proving the native `.so`; Android Studio/CI native build and real replay/field validation remain required. UM980 parser tests and replay with actual OBSVMCMPB/BESTSATB frames now validate BESTSATB Satellite System enum handling, split Satellite ID fallback and monitor-key normalisation across GPS, GLONASS, Galileo and BeiDou. Completed-session postprocessing still needs host native build validation and a fresh field replay check. |
| Active setup, RTKLIB/profile compatibility and solution policy | `2026-06-20-active-setup-rtklib-and-profile-compatibility.md`, `2026-07-06-device-filter-and-fixed-base-handoff.md`, `2026-10-01-locked-active-setup-rc5.md` | In progress | Active setup policy/resolver, settings-set JSON persistence, profile compatibility checks, solution policy profiles, RTKLIB/solution-policy menu entries, split screen/mock source selection and session metadata fields are implemented. Remembered RTKLIB profiles remain inactive for non-RTKLIB workflows; an RTKLIB-only screen/mock policy conflicts with inactive RTKLIB and must be reported rather than coerced to device-internal. RC5 Home selectors now derive fixed/disabled state from settings-set policy, show a lock symbol, and Start uses the same effective values; local and clean-host tests and the signed RC5 release passed, while compact/rail device smoke testing remains. Persistent Device filtering, compact modified `+` markers, Re-apply, seven configuration selectors plus the Sessions shortcut (eight Home actions total), remembered folding with forced expansion for invalid configuration, a direct Home Sessions shortcut to the existing Recent sessions and sharing screen, a dedicated top-level Sessions group and upload-not-needed behavior are implemented but need UI smoke testing. Built-in rover settings require explicit correction mountpoint selection and never retain source-upload configuration; copied settings sets may retain user-defined mountpoints. Remaining work: profile grouping/reordering UI, compact per-option policy selector polish and broader field review. |
| Google Play readiness | `2026-06-14-google-play-readiness.md`, `2026-07-08-google-play-readiness-execution-design.md`, `2026-09-25-ntrip-rc4.md` | In progress | Privacy policy, Play checklist, foreground-service permissions, backup-share cleanup and profile restore are implemented. RC4 allows explicitly selected plaintext NTRIP in both variants; Google Play User Data policy requires cryptography for sensitive transmissions, so Play submission is blocked pending authoritative policy clearance or an approved contract change. Other gates include real TLS correction/source upload, signed release AAB on Windows Android Studio, Console review and Android field smoke tests. |
| Formal specification system | `2026-06-17-formal-specification-system.md` | Done | Canonical `docs/specification/` requirements, templates, traceability, verification matrix and checker are present and separated from user-facing documentation and Superpowers history. |
