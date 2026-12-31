# Android Runtime Requirements

## Recording Runtime

### ANDROID-ALARM-009: Muted Alarm Audio Advisory

Status: Normative

While recording and an effective sound or speech output is enabled, Home MUST
warn that no audible alarm will be heard when the
alarm stream volume is known to be zero, the alarm stream is known muted, or
Android reports the total-silence interruption filter. The advisory MUST clear
when those conditions end and update on live settings/volume/filter changes.
Unknown readings MUST NOT be treated as zero or proof of audibility. Silent
ringer mode alone MUST NOT be interpreted as muted alarms. Other DND modes
retain the weaker ANDROID-ALARM-008 advisory rather than assuming total silence.
The stronger confirmed-silence warning MAY replace the weaker DND warning.
Platform reads MUST be isolated from capture and run only while Home is visible
and recording with effective sound or speech enabled. No sound, mute, DND, permission,
recording state or alarm-episode changes may be made by the advisory.

Verification: recording/effective sound and speech/volume/mute/filter truth tables, unknown and
recovery cases, host Android stream reads, and manual phone/headset checks.
Sources: Android AudioManager getStreamVolume/isStreamMute and NotificationManager
INTERRUPTION_FILTER_NONE API contracts.

Provenance: AGENTS.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md

Evidence obligations: EV-ANDROID-ALARM-009-REVIEW, EV-ANDROID-ALARM-009-AUTO, EV-ANDROID-ALARM-009-MANUAL

### ANDROID-ALARM-008: Do Not Disturb Advisory

Status: Normative

While recording is active and at least one effective sound or speech output is enabled,
the monitoring screen MUST show a persistent nonmodal advisory when Android Do
Not Disturb is enabled: audible alarms may not work. The advisory MUST update
when recording, effective settings or DND changes and disappear when any required
condition no longer holds. Visual-only alarm settings MUST NOT produce this
audible-alarm advisory. Unknown DND state MUST NOT be represented as confirmed
on or off. This is an environment advisory, not a recording or connection error.
Checking/displaying it MUST NOT alter DND, volume, recording or alarm episodes,
request DND-bypass permission, or perform platform queries on capture workers.
The confirmed-silence advisory in ANDROID-ALARM-009 may replace this weaker text.

Verification: complete recording/effective sound and speech/DND truth table, live monitoring
integration and manual DND changes during a recording.

Provenance: AGENTS.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md

Evidence obligations: EV-ANDROID-ALARM-008-REVIEW, EV-ANDROID-ALARM-008-AUTO, EV-ANDROID-ALARM-008-MANUAL

### ANDROID-ALARM-001: Trustworthy Loss Detection

Status: Normative

The service MUST classify the eight categories in ANDROID-ALARM-002 from
typed current-session evidence and elapsed monotonic time, not UI strings
or wall-clock timestamps.

- Recording interruption means actual unexpected recorder interruption,
  including terminal service or authoritative raw-writer failure. Individual
  sidecar or solution-output failures remain named diagnostics while capture
  or a viable solution-only path remains. Only verified resumption in the
  same recording clears a recoverable interruption. Decide viability before
  dispatching solver failure: under ANDROID-RECORDING-001 only permanent loss
  of the last viable output in solution-only mode raises one latched recording
  alarm; causal solver failure is detail, not a second audible alarm.
- Receiver loss means confirmed USB loss (immediate), silent RX stall or
  persistent undecodable communication under ANDROID-USB-002..004. Only
  qualified stream return clears it. A healthy stream with a local write
  failure remains a distinct diagnostic, not inferred USB or network loss.
- Position loss arms only after a fresh valid selected-engine position in
  this recording. Report loss after 5 seconds without fresh valid position
  by default (1-60 seconds); only a new valid position clears it. Fixed,
  float and standalone count. Initial acquisition, stale polling, mock,
  phone and previous-session data MUST NOT arm or refresh it. Suppress
  dependent position loss while receiver loss is active. Start a fresh normal
  position-loss grace period on qualified stream return if previously armed;
  stream return alone is not a valid fix
  and does not arm a never-acquired position alarm or clear a raised one.
- RTKLIB failure requires explicit failure or unexpected termination of
  an enabled live worker. Recovery requires the running current worker
  to advance its decoded rover epoch count or provide a new live solution
  epoch since failure, with its own baseline on replacement. RUNNING alone
  is not recovery; convergence, ordinary correction loss and offline
  regeneration are not failure. Monitoring MUST NOT start a solver.
- Directional NTRIP evidence is governed by ANDROID-ALARM-010. Keep
  independent faults visible together. Suppress only known downstream
  consequences, not independently observed network errors or rejections.

Verification: fake-clock policy and service evidence tests for first fix,
stale and downgraded fixes, qualified stream return and renewed position grace,
simultaneous independent/dependent faults, partial versus permanent last
output loss, and live solver failure/recovery. Review evidence ownership and viability order;
manually exercise acquisition, engine selection and USB reconnect.

Provenance: AGENTS.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-ALARM-001-REVIEW, EV-ANDROID-ALARM-001-AUTO, EV-ANDROID-ALARM-001-MANUAL

### ANDROID-ALARM-002: Independent Persistent Configuration

Status: Normative

Menu -> Alarms MUST persist independently of profiles, per category,
Visual notification, Acoustic alarm, Spoken notification and Speak on
recovery, all on for new installs. Recovery depends on speech without
overwriting its saved choice. Retain built-in patterns and the Android sound
picker with preview and Once/Repeat. Use exactly these ordered factory
categories and defaults (English text):

| Priority and category | Pattern | Warning | Recovery |
| --- | --- | --- | --- |
| 1. Recording interrupted | High triple, repeat | Recording interrupted. Check the recorder. | Recording has resumed. |
| 2. Receiver disconnected | High triple, repeat | GPS receiver disconnected. | GPS receiver reconnected. |
| 3. Position lost | Low single, repeat | Position lost. | Position acquired again. |
| 4. RTKLIB processing failed | Medium double, once | RTKLIB processing interrupted. | RTKLIB processing resumed. |
| 5. NTRIP download failed to start | Low double, once | Cannot connect to the NTRIP caster. | NTRIP corrections are now being received. |
| 6. NTRIP download interrupted | Low double, once | NTRIP corrections lost. | NTRIP corrections restored. |
| 7. NTRIP upload failed to start | Low double, once | Cannot start NTRIP upload. | NTRIP upload started successfully. |
| 8. NTRIP upload interrupted | Low double, once | NTRIP upload interrupted. | NTRIP upload resumed. |

Within category 2, add independent editable communication-failure and
waiting-for-position phrases, defaulting to "GPS receiver communication failed.
Attempting recovery." and "GPS receiver reconnected. Waiting for position."
Omitted fields MUST default independently without overwriting existing phrases,
category choices or other valid settings. Follow ANDROID-ALARM-011 for both.

Use compact collapsible rows with Expand all/Collapse all and effective
output/suppression summaries when collapsed. All controls MUST remain
reachable at enlarged font sizes. Expose the position delay, four separate
NTRIP delays, one shared NTRIP recovery interval and shared speech controls
(ANDROID-ALARM-001/010/011). Both base modes MUST independently suppress
warning and recovery speech by default (Disable TTS in base mode, on) and
optionally suppress all alarm sounds including system clips (Disable beeping
in base mode, off). Apply suppression from the validated running workflow,
including its terminal alert, never next-Start setup. Do not change saved
category choices, rover outputs or visual presentation. Previews are explicit
tests, not incidents, and cannot displace real alarms.

Live alarm edits MUST NOT restart recording or patch runtime workflow
configuration (ANDROID-CONFIG-001). Disable fences its output immediately;
editing a delay, phrase or sound MUST NOT create another episode or replay a
one-shot. Persist no live queues or Ack across sessions.

Migrate once off the capture path: preserve the original three IDs, visual
and acoustic choices, chosen sounds, position delay and Bluetooth preference.
Seed all five split categories from legacy interruption visual/acoustic flags
with their new sounds and Once. Start speech off for a legacy acoustic
opt-out for that category and its descendants; otherwise use new speech
defaults. Missing or invalid fields fall back independently without losing
valid choices. Do not emit provisional enabled outputs before settings load.

Verification: both-distribution factory and upgrade fixtures, repeated
read/restart, legacy mute before settings readiness, live edits, profiles,
both base modes and compact/large-text settings UI tests. Review migration
and isolation; manually exercise sound selection, previews and restart.

Provenance: AGENTS.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-ALARM-002-REVIEW, EV-ANDROID-ALARM-002-AUTO, EV-ANDROID-ALARM-002-MANUAL

### ANDROID-ALARM-003: Distinct And Private Outputs

Status: Normative

Each category MUST have distinct Android notification and notification channel
IDs, separate from quiet persistent recording status. Preserve the three
existing alarm channel IDs for their original categories. The notification
MUST be identifiable and silent, with its own episode-scoped Ack action.
Use static private-safe messages/icons (ANDROID-ALARM-011). Receiver detail
MUST distinguish disconnect from undecodable communication without changing
the receiver category, channel or incident's Ack target. Visual notifications,
sound and speech choices MUST operate independently subject to OS
permissions/settings, including normal lock-screen/watch delivery.
Missing permission or notification failure MUST NOT suppress audio. Home
condition text and Ack remain independent of filtering and audio arbitration
(UI-DASH-007). No duplicate channel audio or volume/DND bypass, full-screen
or exact-alarm permission.

One coordinator MUST serialize sound and speech. Play one full selected
pattern or clip first, then the warning phrase once, then sound-only repeats
if configured, using either directly if it is the only output. At pattern or
phrase boundaries choose the highest-priority ready warning from
ANDROID-ALARM-002; other warnings precede recovery phrases and both precede
routine repeats. Loop only the highest-priority eligible unacknowledged
repeating pattern, with a pause between complete patterns, never during
speech. Terminal interruption cancels obsolete effects immediately. A
preview MUST NOT delay a real alert. An unavailable or unplayable custom
clip falls back to the category default; if sound still fails, speech remains
eligible. Failed speech-only requests MUST NOT substitute a beep.

Verification: stable existing channel IDs, distinct per-category IDs, and
notification and ordered audio traces for simultaneous
one-shots, repeat priority, independent output failures, custom defaults,
previews and both Ack targets. Review permissions and public payloads;
manually check locked-screen/watch/settings delivery.

Provenance: AGENTS.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-ALARM-003-REVIEW, EV-ANDROID-ALARM-003-AUTO, EV-ANDROID-ALARM-003-MANUAL

### ANDROID-ALARM-004: Recovery And Stop Semantics

Status: Normative

Bind actions to session generation, cause, episode revision and logical
source generation where applicable. Ack on Home or in Android MUST silence
only that episode, cancel its pending warning and repeats, persist through
automatic retries and leave the condition identifiable until clear. Ignore
stale actions. Ack never silences another direction, later episode or terminal
escalation, and does not clear a persistent latch.

Receiver retries, cause changes and repeat detach after handle promotion but
before qualified stream return MUST preserve the same incident and Ack. A
detach after qualified stream return starts a fresh incident with a new Ack.

Verified recovery MUST stop that episode's sound, dismiss its notification
and remove its Home occurrence without requiring Ack. Leave other incidents
active. Permit one recovery phrase only if effective speech and recovery are
enabled, the warning was spoken or the episode was acknowledged, and no
newer failure invalidates it. Receiver recovery uses ordinary wording with a
fresh usable selected-engine position or when position is not expected;
otherwise it uses the waiting phrase. Re-evaluate before dispatch and
discard stale recovery on renewed failure. A stale cached position, mock
or phone fix does not qualify.

If waiting was actually played after a previously armed fix, suppress only
duplicate position-loss speech for that same gap, not its independent
notification, Ack or configured sound at grace expiry. A fresh usable fix
MUST close that spoken wait once with the position recovery phrase, even
before grace expiry, subject to effective position speech and recovery
settings. If a fix arrives while waiting is playing, reconcile on completion
without overlap or duplicate recovery. This is the sole exception for
unraised consequences: do not create a position incident just to speak it.
No follow-up for cancelled waiting, never-armed first acquisition, Stop or
renewed receiver failure. Ordinary first success, retirement, new Start and
recreation are not recovery.

Confirmed Stop MUST fence all effects before waiting for finalization; report
subsequent close failure in stop result and integrity evidence without another
alarm. Opening, timing out or cancelling confirmation MUST NOT silence
anything. Terminal failure supersedes obsolete incidents, survives their Ack
and never recovers on a later Start. Retain the terminal alert lifetime
(ANDROID-ALARM-006) without weakening persistent failure visibility.

Verification: policy/controller and service tests for targeted concurrent Ack,
repeat detach before proof and new detach after proof, stale callbacks/actions,
fix before dispatch, grace expiry and playback completion, recovery eligibility,
two outages, terminal escalation, Stop confirmation and post-Stop close failure.
Review token ownership and fences.

Provenance: AGENTS.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-ALARM-004-REVIEW, EV-ANDROID-ALARM-004-AUTO

### ANDROID-ALARM-005: Alarm Isolation

Status: Normative

Alarm detection MUST consume bounded advisory evidence after raw append or, for
ARCH-RAW-001's explicit omission only, after receiver receipt accounting.
A single service-owned policy MUST consume bounded typed evidence without
producer waits. Isolate notification, audio, synthesis, Binder, storage,
provider/preferences and serialization work from capture, correction
routing, receiver commands, solver, service control and finalization.
Separate bounded effect workers MUST tolerate blocking, rejection, exceptions
and missing callbacks. Notification state may conflate; audio MUST preserve
distinct eligible one-shots, coalesce duplicates, discard stale work first
and retain critical state under saturation. No unbounded queue or history.
Alarms MUST NOT issue commands, change retry, routing, USB recovery,
positioning or mock policy, stop/restart recording, alter RX/TX/correction
artifacts or retain session writers.

Recovery and speech evidence MUST be bounded and non-waiting at its owners.
Record actual player start separately from synthesis, queueing, completion,
failure and cancellation; unavailable diagnostic delivery MUST NOT delay
effects or recorder finalization.

Verification: review hot-path and writer ownership; hosted blocked-effect,
saturation, byte equality, route/solver progress and bounded shutdown tests;
manual sustained recording with USB/network loss and alarm delivery.

Provenance: AGENTS.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/plans/2026-12-27-rc20.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-ALARM-005-REVIEW, EV-ANDROID-ALARM-005-AUTO, EV-ANDROID-ALARM-005-MANUAL

### ANDROID-ALARM-006: Explicit Playback Lifetime

Status: Normative

Terminal audio MAY retain only a foreground/audio shell after capture
resources close; it MUST truthfully report recording stopped. Respect Android
foreground/focus restrictions; release when no eligible terminal audio work
remains. Ack, confirmed Stop, new accepted Start and permanent delivery
failure fence affected work; disabling sound or speech fences that output.
Pending focus recovery MUST have a 30-second ceiling, not a 30-second wait
before the next beep. Bound prepare, play, drain and release despite missing
callbacks; no indefinite pause, unbounded retry, resurrection after process
death or guaranteed delivery after a kill.

Verification: foreground/focus, callback/deadline, readiness and service
teardown tests; review resource ownership; manual Android device validation.

Provenance: AGENTS.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md

Evidence obligations: EV-ANDROID-ALARM-006-REVIEW, EV-ANDROID-ALARM-006-AUTO, EV-ANDROID-ALARM-006-MANUAL

### ANDROID-ALARM-007: Opt-In Bluetooth Routing And Speaker Fallback

Status: Normative

Alarms MUST provide an app-wide persistent Bluetooth-audio toggle, initially
off and defaulting off for older saved settings. Off MUST preserve normal
Android routing. On MUST request a connected usable Bluetooth audio output for
all sounds, speech and previews, verify actual rather than merely preferred
routing, and immediately request the phone speaker when Bluetooth disconnects
or cannot play. A failed/unavailable speaker MUST be an explicit audio delivery
failure, never silent success. A connected notification-only watch is not an
audio output; notification mirroring remains independent.

Bluetooth becoming usable again MUST permit automatic return without a new alarm
episode or duplicate playback, preserving first and last tones. Rejected
devices MUST NOT be retried on every tick or solely for another episode:
require a real device-availability change or explicit routing preference
change. Multiple eligible devices MUST be selected deterministically and the
current usable choice retained. Actual-route/fallback metadata MUST be separate
from generic errors; absence of connected Bluetooth alone is not a playback error.

Routing MUST be per-player, preserve SDK 26+, sound selection/fallback, focus,
preview arbitration, Stop/recovery fences and bounded resource ownership. It MUST
NOT change global communication/SCO/speakerphone mode, volume or DND. Device,
provider, decoder and playback work MUST remain isolated from recording,
correction routing and finalization. Tests MUST distinguish requested, confirmed
and rejected routes; physical delivery is not proved by a preference setter.

Verification: settings/route-policy/playback/isolation tests; SDK 26/27 and current
host checks; manual Bluetooth disconnect/reconnect, speaker fallback and routing.

Provenance: AGENTS.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md

Evidence obligations: EV-ANDROID-ALARM-007-REVIEW, EV-ANDROID-ALARM-007-AUTO, EV-ANDROID-ALARM-007-MANUAL

### ANDROID-ALARM-010: Directional NTRIP Transfer Evidence

Status: Normative

Track download and upload independently by session, logical endpoint
generation and current connection attempt. Use monotonic time. The first
activation of correction intake or first eligible upload attempt starts the
initial timer; automatic retries MUST NOT restart it. Disabled routes,
sourcetable lookup, planned pause, base preparation and upload awaiting
eligible RTCM MUST NOT raise a transfer alarm while intentionally waiting.

Qualifying progress is current-stream correction payload accepted by intake
or eligible RTCM after both successful write and flush on the accepted upload
connection. Upload success
does not prove rover delivery. A socket, header, GGA, heartbeat, queued frame
or reconnect alone does not count. After any qualifying progress, use the
established phase even across reconnects; measure sustained loss from the
last qualifying transfer while eligible, subject to the wait grace below.
Default initial and established delays are 30 and 15 seconds respectively,
configurable separately for each direction (1-120 seconds each).
Authentication, authorization, TLS validation or nonretryable connection
rejection MUST raise immediately in the applicable phase when a route is
expected to operate. Keep specific redacted configuration, safety and denial
reasons independently visible. Never alter retry, GGA, safety or TLS policy.

Keep the category of an already raised incident until it clears; at most
one phase is active per direction. Require a later qualifying transfer at
or after the shared stable recovery interval (default 10 seconds, 1-120),
with positive progress and no intervening failure or stale gap by existing
freshness/loss evidence. A flap restarts recovery qualification, not episode
identity, Ack or one-shots. Do not recover on a single payload then silence.

Suppress silence only for an explicitly known missing prerequisite or safety
suspension, not an independently observed protocol rejection or network
error. While waiting, show an existing incident as waiting, preserve Ack,
pause its sound and count neither loss nor recovery time. On eligibility,
give pending or repeat work the normal applicable delay anew. Only eligible
unacknowledged repeats may resume after that grace if still down; never
replay one-shots or warning speech. Restart recovery qualification from real
transfers. Re-evaluate other dependent causes with normal delay.

A committed source/destination or host/port/mountpoint change retires the
old generation, timers, Ack and work without recovery. A cancelled or failed
candidate probe does not replace it. Reauth or transport change on the same
endpoint, if already supported live, replaces the attempt but preserves
logical generation and Ack. Ignore obsolete attempt callbacks. Edits for next
Start have no live effect; this grants no new live patch or security authority.

Verification: hosted both-direction fake-clock phase/boundary tests, transfer
and attempt attribution including write success followed by flush failure,
stable/flapping recovery, waits and independent
failures, retirement and Ack across retries. Review RX/TX evidence and
handover isolation; manually exercise upload/download loss and recovery.

Provenance: docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/plans/2026-12-30-post-rc21-alarms.md

Evidence obligations: EV-ANDROID-ALARM-010-AUTO, EV-ANDROID-ALARM-010-REVIEW, EV-ANDROID-ALARM-010-MANUAL

### ANDROID-ALARM-011: Private Offline Speech And Cancellation

Status: Normative

Offer one shared installed offline voice selector, voice preview and rate
from 0.5 to 2.0 in 0.1 steps (default 1.0). Default to a compatible local
voice for the app language. If a selected voice disappears, show this and
allow reselection; use a compatible local fallback if available, otherwise
report speech unavailable. No automatic voice downloads or online synthesis.
Use the standard app text editor for independent warning and recovery
phrases, each plain text up to 180 characters with separate preview and
reset; blank restores the corresponding default. Never interpolate errors,
execute commands or evaluate templates.
Apply these same limits, preview, reset, persistence and privacy rules to the
two receiver variants in ANDROID-ALARM-002.

Synthesize off critical paths into bounded private temporary audio; play
only through the shared controlled player, not independent engine speech.
Dispose temporary audio on all outcomes including cancellation and stale
completion. Carry revocable cue identity through admission, deadline,
playback and completion (not sound URI); recheck session, episode, relevance,
Ack and effective settings at dispatch and completion. Re-evaluate waiting
vs ordinary recovery against current selected-engine evidence before
playback, discarding obsolete synthesis and callbacks. Bound synthesis time
and output size; unavailable, slow or failed TTS MUST NOT delay the first
pattern or indefinitely postpone repeats/other alerts. Drop stale results
and report delivery failure separately without private material.

No coordinates, private paths, credentials, raw errors or custom phrases in
public alarm notifications, diagnostics, broadcast identifiers or App
information copies. Keep private phrases out of session artifacts and
settings exports; do not broaden backup scope. SEC-DIAGNOSTICS-001 still
applies to any diagnostic output.

Verification: hosted offline selection, phrase/rate validation, bounded
private synthesis and cleanup, callback cancellation, mute/preview/base
races and privacy failure injection; review platform and export boundaries;
manually verify offline/unavailable speech and Bluetooth/speaker delivery.

Provenance: docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/plans/2026-12-30-post-rc21-alarms.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-ALARM-011-AUTO, EV-ANDROID-ALARM-011-REVIEW, EV-ANDROID-ALARM-011-MANUAL

### ANDROID-SERVICE-001: Foreground Service Owns Recording

Status: Normative

The foreground service MUST own recording, wake lock, transport access and
session writers. Activity and Compose UI MAY control and observe recording but
MUST NOT own the capture lifecycle.

Verification:
- Review: recording loop and writers live in service/runtime code.
- Manual: recording continues with screen off and app backgrounded.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-SERVICE-001-REVIEW, EV-ANDROID-SERVICE-001-MANUAL

### ANDROID-SERVICE-002: UI State Queries Respect Background Start Restrictions

Status: Normative

Activity or Compose requests for recording-service state MUST be initiated only
from a foreground Activity lifecycle state. Android or vendor background-start
rejections MUST be handled without terminating the app process. A failed UI
state refresh MUST NOT stop, restart or otherwise alter an active recording.

Verification:
- Automated: recording-service state-query helper tests.
- Review: Activity lifecycle and service-query call sites.
- Manual: background and restore the app while recording and while idle.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-SERVICE-002-AUTO, EV-ANDROID-SERVICE-002-REVIEW, EV-ANDROID-SERVICE-002-MANUAL

### ANDROID-SERVICE-003: Responsive Owned Startup

Status: Normative

Recording startup MUST perform blocking receiver and storage work off the Android
main thread while the foreground service retains generation-scoped ownership.
Stop MUST fence and wait for startup before finalizing its writers; canceled
startup MUST NOT publish active state or workers. Main-thread callbacks MUST NOT
wait for startup or cleanup. Foreground admission MUST precede blocking startup.

Verification:
- Automated: blocked initialization, late resource publication, worker launch
  failure, cancellation and service callback responsiveness tests.
- Review: startup ownership, main-thread admission and shutdown barrier.
- Manual: P30 Pro Start/Stop during initialization and background USB recovery.

Provenance: docs/superpowers/specs/2026-11-01-p30pro-recording-safety-design.md; docs/superpowers/plans/2026-11-01-p30pro-recording-safety.md

Evidence obligations: EV-ANDROID-SERVICE-003-AUTO, EV-ANDROID-SERVICE-003-REVIEW, EV-ANDROID-SERVICE-003-MANUAL

### ANDROID-CAPTURE-001: Capture Path Is Independent Of UI

Status: Normative

Raw capture MUST NOT depend on Activity lifecycle, Compose recomposition,
dashboard rendering, parser success, NTRIP state or future RTKLIB state.

Verification:
- Review: capture loop has no UI dependencies.
- Manual: background/minimised recording continues to grow `receiver-rx.raw`.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-CAPTURE-001-REVIEW, EV-ANDROID-CAPTURE-001-MANUAL

### ANDROID-DIAGNOSTICS-001: Diagnostics Do Not Block Recording

Status: Normative

Diagnostics MUST NOT perform disk I/O, serialization or waits on the raw receiver
capture path. Minimal lifecycle evidence MUST remain enabled independently of
optional Verbose/Debug logging and performance monitoring. Disabled optional
diagnostics MUST avoid message construction and metric aggregation. Diagnostic
failures MUST NOT stop recording or mutate raw session artifacts.
Diagnostic handoff MUST be bounded and non-waiting after capture admission;
maintenance, retention, snapshots and writes MUST NOT run on producers.

Hosted qualification MUST measure all three levels on identical paired RX,
TX and correction loads with slow diagnostic storage. Require equal stream
lengths and digests, no diagnostic waits or stalls, bounded queues, exact
repeat counts, no missed distinct incidents at normal load and explicit loss
under overload. Across five paired trials, Verbose minus Minimal paired
median limits are +2 ms p99 append latency, +5 ms p99 inter-read gap,
+5 percentage points of one core and +1 MiB/s allocation. Report trial
results and maxima, and Debug costs separately; Debug MUST pass the same
correctness and isolation checks. Missing results fail qualification.

Verification:
- Automated: disabled-state and blocked-sink isolation tests, and exact-SHA
  hosted load report and comparator under RC23 checkpoint 17.
- Review: service hooks are guarded and outside receiver byte loops.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-DIAGNOSTICS-001-AUTO, EV-ANDROID-DIAGNOSTICS-001-REVIEW

### ANDROID-DIAGNOSTICS-002: Persistent Levels And Bounded Optional Logs

Status: Normative

The app MUST offer cumulative Minimal, Verbose and Debug levels, persist the
selection, and keep performance monitoring independent. Missing/false legacy
runtime logging MUST migrate to Minimal; true MUST migrate to Verbose. Optional
logs MUST rotate within an operator-selected total cap, initially 10 MB
(10,000,000 bytes), and age limit, initially seven days. Size choices MUST include
5/10/25/50 MB and age choices 1/7/30 days. Changing these MUST NOT restart capture.
Minimal app evidence MUST use an independent bounded 1 MB journal; session events
MUST remain with the session and not be deleted by app-log maintenance.
Optional rotation MUST evict oldest first within the chosen limits, with
deterministic ties and bounded maintenance after limits shrink. Prefer the
active/newest records and keep export snapshots consistent during rotation.

Verification:
- Automated: diagnostics policy, settings, store and export tests.
- Manual: settings persistence, live edits and sharing during recording.

Provenance: AGENTS.md; docs/superpowers/plan-status.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-DIAGNOSTICS-002-AUTO, EV-ANDROID-DIAGNOSTICS-002-MANUAL

### ANDROID-DIAGNOSTICS-003: Stop Evidence And Honest Recovery

Status: Normative

Every new session MUST record essential lifecycle events independent of optional
logging, including explicit stop provenance and finalization outcome. Events MUST
carry a schema version, stable code, session identity, wall and process-monotonic
time, and stop correlation. Preserve initiating and contributing causes; duplicate
stops MUST NOT overwrite the initiator. Essential delivery MUST have independent
bounded capacity and observable drop/write-failure counts. Shutdown MUST drain
essential events before closing their writer without indefinite diagnostic waits.
Unverified finalization MUST NOT be represented as successful evidence. A session
with absent finalization MUST be assessed as incomplete with unknown cause unless
evidence establishes more; an active service session MUST NOT be called interrupted.

Minimal diagnostics MUST correlate USB access, rate attempt/result, command
completion, first admitted RX, first qualified stream and first usable selected
fix, receiver alarm onset/Ack/clear and actual playback start/outcome with
session generation, attempt where applicable, wall and monotonic time.
Record corresponding capture milestones in session events. Missing stages stay
unknown; USB access is not physical insertion and player start is not
confirmation of acoustic output. Verbose adds retry/cancellation timing and
classification; Debug adds bounded stage detail. Do not retain writers after seal.

Verification:
- Automated: stop context, event queue, recovery and service lifecycle tests.
- Manual: process termination, USB loss, repeated start/stop and Activity recreation.

Provenance: AGENTS.md; docs/superpowers/plan-status.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-DIAGNOSTICS-003-AUTO, EV-ANDROID-DIAGNOSTICS-003-MANUAL

### ANDROID-DIAGNOSTICS-004: Logging Disclosure And Privacy

Status: Normative

The main monitor MUST show a non-modal logging advisory only when Debug is
selected, including idle, with access to Advanced logging settings. Operational
failures stay visible at every level. SEC-DIAGNOSTICS-001 applies at every level.
Sharing MUST snapshot stable logs outside capture and expose level, version,
repeat totals and distinct truncation, admission loss and failed-write counts.
Deleting app logs MUST preserve session events and the selected logging level.

Verification:
- Automated: redaction, export, UI-model and maintenance isolation tests.
- Manual: light/dark, portrait/landscape and diagnostic failure presentation.

Provenance: AGENTS.md; docs/superpowers/plan-status.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-DIAGNOSTICS-004-AUTO, EV-ANDROID-DIAGNOSTICS-004-MANUAL

### ANDROID-DIAGNOSTICS-005: Bounded Failure Identity

Status: Normative

Essential diagnostics MUST identify startup stages and failure operations and
artifacts with session and process correlation. Failure records MUST preserve
allowlisted exception class and bounded safe cause-class information even for
null messages, respecting privacy, bounded delivery and recording isolation.

Verbose MUST retain every operator-facing warning/error at the originating
decision even without Home, including service and advisory failures, early
returns and failed callbacks. Maintain an auditable inventory of owner,
stable code, severity, redacted context, surfaces and test. Do not emit again
for UI refresh or each surface. Admit the first occurrence immediately;
aggregate only identical repeats by source/session, incident and normalized
cause/severity. Preserve distinct failures, transitions, recoveries and
essential lifecycle records. Report additional repeat counts and first/last
times at 10-second intervals and flush outstanding counts before a recovery,
cause change, Stop, level change or export snapshot, without producer waits.
Bound keys, records and queues; expose actual loss and write failures without
recursive logging. Count summaries separately from dropped records.

Verification:
- Automated: null-message, nested/cyclic-cause, redaction, inventory coverage,
  repeat/distinct burst, snapshot, bounded delivery and failure isolation tests.
- Review: startup, recorder-close and writer-finalization evidence call sites.
- Manual: Android 10 exported logs distinguish startup stages and process identity.

Provenance: docs/superpowers/specs/2026-11-01-p30pro-recording-safety-design.md; docs/superpowers/plans/2026-11-01-p30pro-recording-safety.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-DIAGNOSTICS-005-AUTO, EV-ANDROID-DIAGNOSTICS-005-REVIEW, EV-ANDROID-DIAGNOSTICS-005-MANUAL

### ANDROID-DIAGNOSTICS-006: Immutable Installed Build Information

Status: Normative

Menu -> Advanced settings -> App information MUST display and copy together
exactly the full installed release label, installed version code, final
packaging date and time in UTC, short source revision and distribution
(Sideload or Google Play). Copy MUST exclude paths, identities, settings,
credentials and other diagnostics. Read installed metadata offline, without
accessing runtime diagnostics or recording state.

The final candidate packaging job MUST stamp a single UTC time for the
artifact and embed it with the validated release label and actual checked-out
source revision. Preserve it across signing and publication. Do not derive
the release label from version code or substitute commit, signing, upload,
installation or device time. Untagged development or qualification artifacts
MUST identify themselves as development; unavailable or invalid metadata MUST
be shown honestly as unknown, not as a fabricated release identity.

Verify embedded identity against packaging inputs in the APK and AAB layouts
for their respective distributions before handoff; ensure signed artifacts
retain it without running candidate code with signing secrets. This changes
neither historic releases nor application identity, version-code progression,
ABI/SDK support, native provisioning, signing or release authorization
(PLAY-BUILD-001/002 and RELEASE-SIGN-001).

Verification: hosted both-distribution identity/copy tests, same code with
distinct labels, missing/malformed development metadata and synthetic invalid
APK/AAB fixtures; inspect actual candidate packages and signed preservation
when authorized. Review provenance and allowlist; manually compare installed
display and Copy to the artifact identity.

Provenance: docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/plans/2026-12-30-post-rc21-alarms.md

Evidence obligations: EV-ANDROID-DIAGNOSTICS-006-AUTO, EV-ANDROID-DIAGNOSTICS-006-REVIEW, EV-ANDROID-DIAGNOSTICS-006-MANUAL

### ANDROID-JNI-001: JNI And Native Boundaries Are Explicitly Sanitized

Status: Normative

Any JNI, NDK or other native-library boundary MUST validate all Java-provided
strings, arrays, handles and object allocation results before dereferencing or
passing them to C/C++ code. Native adapters MUST follow each downstream C API's
documented nullability contract exactly: use `NULL` only where that API
explicitly defines it as valid, and use empty strings or other sentinel values
where the API documents those instead. Native wrappers MUST prefer scoped or
RAII ownership for JNI resources, release acquired resources on every return
path, and return clear Java-facing errors for invalid inputs or unavailable
native resources rather than crashing the app process.

Verification:
- Automated: source-structure tests for JNI/native bridge nullability contracts
  and resource guards.
- Review: all JNI/native call sites document which pointer arguments may be
  null and which must be valid non-null sentinels.
- Manual: native features that call external libraries are exercised on a host
  or device with a working native build.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-JNI-001-AUTO, EV-ANDROID-JNI-001-REVIEW, EV-ANDROID-JNI-001-MANUAL

## USB

### ANDROID-USB-001: USB Permission And Open Access Are Separate Gates

Status: Normative

The app MUST treat Android USB permission and actual device-open success as
separate checks. If Android reports permission but opening fails, the user must
receive a clear actionable error.

Verification:
- Automated: USB permission decision model tests.
- Manual: Huawei/vendor Android USB smoke test.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-USB-001-AUTO, EV-ANDROID-USB-001-MANUAL

### ANDROID-USB-002: USB Reconnect Attempts Do Not Stop Recording Session State

Status: Normative

While recording remains intended on, USB disconnect/reconnect handling MUST
persistently retry reopening the configured receiver and required init sequencing,
with bounded pacing and without discarding session artifacts. Recoverable
enumeration, permission, reporting or open failures MUST NOT escape the capture
worker. Missing permission requires actionable consent guidance, not an automatic
recording stop. Stop MUST fence queued TX/re-init/promotion immediately and must
not block the service callback on TX or native shutdown. Normal transport
replacement, baud transitions, probes and correction writes MUST share one TX
admission rule; cancellation-close remains available to interrupt blocked IO.
Reconnected device identity MUST be published for subsequent detach detection.
Recovery MUST work without an Activity: the recording service requests missing
USB consent at most once per session/attachment, keeps retrying access without
repeated dialogs after denial, and rejects stale consent callbacks after Stop,
detach or a newer attachment/session. Permission and platform USB events MUST
read `UsbManager.EXTRA_DEVICE`, separately from app-specific Start payloads.
Grant/open alone MUST NOT clear loss alarms; qualified stream evidence under
ANDROID-USB-003/004 is required. While waiting, a dead handle MUST NOT
overwrite permission guidance with repeated read errors. Recovery-stage
changes MUST enter Minimal diagnostics.
Expected Stop interruption MUST NOT escape the capture thread and kill the app;
unexpected interruption while still active MUST not leave a silently dead worker.
Cold Start and reconnect for a validated UM980 baud transition MUST verify
readiness only at the configured initial and operating rates. Prefer fresh
checked passive evidence; when needed use only the authorized read-only
framed VERSIONA query, with a 1,500 ms single reply budget and matching
model. Reject stale, partial, echoed and mismatched proof. No baud sweep,
persistent command, new profile field or probing unrelated devices.
At the initial rate, preserve init, configured device switch, 500 ms settling,
non-purging host reconfiguration, recorded drain, target proof, then mode/log
commands. If already at the target, omit only redundant switch steps.
Recheck both allowed rates before replay; use bounded cancellable attempts
and paced retry, demonstrating a retry before 15 s with responsive I/O.

After authorized open/session admission, transient startup detach or readiness
failure MUST retain the same stoppable session, reader ownership and writers.
Fence stale continuations; publish startup once from the current verified
handle. Keep existing preflight, fatal storage and validated network/solver/
upload gates; keep already-running correction intake independent. Observe
provisional bytes only via a bounded non-waiting tap after byte-exact append
or explicit no-raw receipt admission; do not publish provisional data to the
normal live path. Use no second USB reader. Bind proof to session, attachment,
read generation, attempt and receipt boundary, including the pre-read token;
stale, spanning, dropped or overflowed proof cannot verify the attempt.

Verification:
- Automated: reconnect policy tests where practical.
- Automated: blocked TX/Stop/transition ordering and stale-promotion tests.
- Automated: Stop during retry sleep, active interruption, consent deduplication,
  stale callbacks and real platform USB extra extraction.
- Automated: generated stale-read, quiet startup, missed-switch and admitted
  startup detach traces; assert one reader/session, unchanged bytes and one
  continuation across retries.
- Manual: cold power-cycle and powered reattach at 230400/921600, including
  while initializing, background and Stop confirmation.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-USB-002-AUTO, EV-ANDROID-USB-002-MANUAL

### ANDROID-USB-003: Silent Receiver RX Stalls Are Degraded USB Failures

Status: Normative

During an active recording, repeated empty receiver reads MUST NOT be treated as
healthy raw recording indefinitely. If no receiver-originated bytes arrive for
the configured stall threshold, the foreground service MUST mark USB capture as
degraded, write a session event, keep already written artifacts, and attempt to
reopen the selected receiver and rerun the required receiver init/baud sequence.
Infer expected traffic from the validated workflow, family and recognized
configured outputs, not the profile name. Use max(10 s, two periods of the
fastest recognized required periodic stream) for known scheduled output;
unknown cadence on a known framed family keeps RC22 validation and timeouts.
Do not treat invalid traffic as scheduled silence. Recovery MUST satisfy
ANDROID-USB-004; UI, NTRIP and TX activity are not receiver evidence.

Verification:
- Automated: recording health monitor stall/recovery tests.
- Manual: long-running session with receiver disconnect/silence and reconnect.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-USB-003-AUTO, EV-ANDROID-USB-003-MANUAL

### ANDROID-USB-004: Receiver Protocol Stalls Are Degraded USB Failures

Status: Normative

Receiver bytes without fresh valid expected frames MUST NOT be treated as
healthy on known framed families. Require a checked UM980 binary/ASCII,
UBX, NMEA, observation or base RTCM frame as appropriate to the workflow.
A no-fix navigation frame can verify the stream, not position. Open, rate
proof, maintenance replies and command completion are not stream proof.
Only genuinely opaque byte capture may use protected sustained fresh RX.
For continuing confirmed invalid traffic reaching 15 s, the service MUST mark
USB capture as degraded, write a session event, keep recording raw bytes
byte-exactly, and attempt to reopen the selected receiver and rerun the
required receiver init/baud sequence. Measure unresolved monotonic receipt
time across retry/reopen, including admitted provisional startup; service
timing MUST NOT rely on normal fanout or restart at reopen. Parser failure,
backlog or verification capacity loss alone is not corruption. Invalid bytes MUST
NOT be written into `receiver-rx.raw` as metadata and MUST NOT stop the
recording session while storage and transport still accept bytes.

Verification:
- Automated: generated consecutive invalid windows, near-deadline reopen,
  stale frame, parser backlog, sparse stream, no-fix, raw-only and base cases;
  verify the provisional tap remains advisory.
- Manual: long-running UM980 binary session where USB keeps producing bytes but
  valid UM980 sync disappears.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-ANDROID-USB-004-AUTO, EV-ANDROID-USB-004-MANUAL

### ANDROID-CORRECTION-001: Correction Stream Stalls Are Reconnected Without Stopping Raw Capture

Status: Normative

When the selected workflow expects NTRIP or another correction stream, absence
of correction bytes beyond the configured stall threshold MUST put corrections
into a degraded state, write a session event and request reconnection where the
correction source supports it. This MUST NOT stop receiver raw recording while
USB capture and storage remain functional.

Verification:
- Automated: NTRIP reconnect tests for unexpected stream end and correction
  stall/recovery monitor tests.
- Manual: rover + NTRIP session with transient network/caster interruption.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-CORRECTION-001-AUTO, EV-ANDROID-CORRECTION-001-MANUAL

### ANDROID-CORRECTION-002: Correction Last-Update Display Uses Wall-Clock Time

Status: Normative

Dashboard correction last-update timestamps MUST be UTC wall-clock epochs.
Internal elapsed-realtime timestamps MAY be used for recentness and stall
detection, but MUST NOT be broadcast or rendered as correction last-update
wall-clock values.

Verification:
- Automated: dashboard service mapper rejects elapsed-realtime correction
  update values.
- Manual: rover + NTRIP dashboard last update stays near current UTC time
  during receiver RTCM telemetry updates.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-CORRECTION-002-AUTO, EV-ANDROID-CORRECTION-002-MANUAL

### ANDROID-CORRECTION-003: Correction Callback Failure Has Explicit State

Status: Normative

An exception while recording or routing received correction bytes MUST NOT
silently terminate the NTRIP worker while its last published state remains
`STREAMING`. The controller MUST publish an explicit failed or stopped state;
receiver raw recording MUST remain independent.

Verification:
- Automated: NTRIP runtime callback-exception test.
- Review: callback exceptions cannot escape the worker without a final state.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-CORRECTION-003-AUTO, EV-ANDROID-CORRECTION-003-REVIEW

### ANDROID-CORRECTION-004: NTRIP Shutdown Is Bounded And Confirmed

Status: Normative

Stopping, disabling or replacing NTRIP correction intake MUST deactivate new
callbacks without waiting indefinitely for callback code. Client cancellation
and worker join MUST use bounded waits. If callback quiescence or worker
termination is not confirmed, the controller MUST retain ownership so shutdown
can be retried; it MUST NOT discard a possibly live client or worker reference.
If replacement times out, the service MUST publish a non-streaming degraded
state and retry deliberately rather than presenting the requested configuration
as connected. Deferred replacement MUST use the correction-intake state rather
than overwrite an unrelated global error, and MUST transition out of that state
once replacement connection work starts. The service MUST retain ownership of any reconnect coordinator
until it has joined it or observed a quiescent self-release performed as that
coordinator's final state-accessing operation.
Recording finalisation MUST keep session writers open until NTRIP callbacks and
the correction worker and reconnect coordinator are confirmed unable to access
them.

Verification:
- Automated: blocked-callback and stubborn-client shutdown tests in
  `NtripRuntimeControllerTest`.
- Review: recording-service replacement handles a false controller result,
  scopes deferred status to correction intake, and finalisation retries unconfirmed
  coordinator and NTRIP shutdown.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-CORRECTION-004-AUTO, EV-ANDROID-CORRECTION-004-REVIEW

## Base Caster Upload

### ANDROID-UPLOAD-001: Upload Must Remain Advisory and Not Block Capture

Status: Normative

Caster upload MUST never read from or block raw capture paths. The upload path can
only process bytes already appended to `receiver-rx.raw`, and upload failures,
retries or safety stops MUST NOT stop, delay or mutate raw recording while USB
transport and storage remain functional.

Verification:
- Automated: service call-site review confirms upload starts from the raw capture
  runtime after writers are open.
- Manual: force upload outage while recording is active; `receiver-rx.raw` growth
  remains continuous.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-UPLOAD-001-AUTO, EV-ANDROID-UPLOAD-001-MANUAL

### ANDROID-UPLOAD-002: Upload Retry Policy Is Bounded and 10-Second Minimum

Status: Normative

Upload retries MUST be in configured fixed or adaptive mode with explicit minimum
bounds. Fixed reconnect delay MUST be `>=10s`. Adaptive initial delay MUST be
`>=10s`, and adaptive maximum delay MUST be at least the initial value.
Reconnect delays under ten seconds MUST be rejected at profile validation or
runtime mapping time.

Verification:
- Automated: profile validation tests and controller retry-schedule tests.
- Review: service/runtime policy mapping enforces lower bounds before controller
  start.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-UPLOAD-002-AUTO, EV-ANDROID-UPLOAD-002-REVIEW

### ANDROID-UPLOAD-003: Upload No-Data Watchdog and Safety Stops Are Explicit

Status: Normative

The upload runtime MUST stop upload as a terminal safety action only if post-connection
no-data watchdog expires without successful uploads, or if safety limits trigger.
Safety triggers include sustained bitrate and per-session volume thresholds. Safety
stop reasons MUST remain in upload monitor and final summary while keeping receiver
capture active.

Verification:
- Automated: upload controller tests for no-data watchdog and safety stop paths.
- Manual: offline caster and high-rate upload simulation show explicit safety stop
  reason.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-UPLOAD-003-AUTO, EV-ANDROID-UPLOAD-003-MANUAL

### ANDROID-UPLOAD-004: RTK2go Hosts Force Safety Rules

Status: Normative

When uploader host detection identifies RTK2go, safety rules MUST be forced and
non-disableable for that host. The runtime state MUST distinguish forced safety
from user-disabled safety.

Verification:
- Automated: mapping tests for RTK2go host detection and forced safety flag.
- Review: runtime policy payload carries forced safety state to service monitor.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-UPLOAD-004-AUTO, EV-ANDROID-UPLOAD-004-REVIEW

### ANDROID-UPLOAD-005: Upload Telemetry Uses Actual RTCM Frames

Status: Normative

Upload telemetry MUST be derived from frames that are actually offered for upload,
including uploaded bytes, dropped bytes, current bitrate, total RTCM upload rate,
and per-message rates. It MUST NOT be derived from configured command output
settings alone.

Verification:
- Automated: uploader controller snapshot tests and dashboard mapper tests.
- Manual: detailed monitor shows total and per-message rates while upload is
  active.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-UPLOAD-005-AUTO, EV-ANDROID-UPLOAD-005-MANUAL

## Storage

### ANDROID-STORAGE-001: SAF Tree Access Is Explicit And Persisted

Status: Normative

When a storage profile uses Android's Storage Access Framework, the app MUST
obtain the tree URI through the system folder picker, persist read/write access
where Android allows it, and verify that write access still exists before
starting recording. If SAF access is missing or revoked, recording MUST fail
with a storage-specific error before raw capture starts.

Verification:
- Manual: select a SAF folder, restart the app and start a recording.
- Review: service start path validates SAF write access before session writers
  are opened.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-STORAGE-001-REVIEW, EV-ANDROID-STORAGE-001-MANUAL

### ANDROID-CONFIG-001: Running Configuration Uses A Service-Owned Snapshot

Status: Normative

Recording Start MUST validate and hand the foreground service one immutable
resolved configuration snapshot. Profile-library edits, settings-set
re-application and changes to defaults MUST affect the next Start, not mutate a
running session. Only explicitly supported live-source and mock-output changes
may patch a running snapshot. Each patch MUST validate the active session
identity/revision and MUST NOT be applied to a later recording after stop or
restart. Live mock changes MUST derive from the running output configuration,
not unrelated pending edits.

For a live patch, pending and service-acknowledged state MUST be distinguishable.
The active selection MUST be committed only after acknowledgement. On failure,
the running snapshot MUST remain authoritative and the UI MUST offer retry or
discard without claiming that a merely saved derived profile is active. Retained
configuration MUST NOT be presented as proof that a network stream remains
connected; actual degraded/failed connection state is reported separately.
These configuration operations MUST NOT mutate or block byte-exact receiver
capture.

Live mock patches MUST reject unsupported rates, stale revisions, locks and
unschedulable changes without changing the accepted snapshot or schedule. A
lost acknowledgement MUST be reconciled with the service snapshot before retry.
An accepted enable remains selected if subsequent Android setup fails; that
failure MUST be reported separately. Off MUST take effect without waiting for
platform cleanup. Idle edits apply at the next Start.

Live source selection MUST use the same service-owned handover from both
pickers. The running snapshot determines eligibility. Validate session,
revision, owner, credentials, locks and format before disrupting the source.
Reject stale/concurrent requests; show pending separately. Only the service
may accept after verified admission, even if the screen closes. Persist the receipt only against the
originating set and expected selection revision. Reconcile lost receipts
without redial. Newer edits, Re-apply and set changes win for next Start;
show diverging live and next choices. Never change USB, init, writer,
averaging or mock policy merely for a handover. Confirmed Stop supersedes
every attempt; closing the UI does not.

Verification:
- Automated: concurrent edits, late receipts after restart, Stop at admission
  and rollback, failed reorder, lost acknowledgement and stale owner.
- Automated: snapshot immutability, permitted patch, session identity/revision,
  delayed patch after restart, acknowledgement/failure, unrelated pending edit
  and capture-independence tests.
- Review: Start and live-update service intents consume validated snapshots;
  library/default resolution is not rerun for an in-session patch.
- Manual: profile edit/Re-apply during recording and live source/mock update,
  failure and retry.

Provenance: AGENTS.md; docs/superpowers/plan-status.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ANDROID-CONFIG-001-AUTO, EV-ANDROID-CONFIG-001-REVIEW, EV-ANDROID-CONFIG-001-MANUAL

### ANDROID-STATE-001: Recording State Delivery Is App-Private

Status: Normative

Recording-service state and USB-permission result receivers MUST be registered
as non-exported on every supported Android version. Another application MUST
NOT be able to forge dashboard recording state, session paths, coordinates or
errors through the app's private broadcast actions.

Verification:
- Automated: receiver-registration source test or cross-UID instrumentation
  test on a pre-Android-13 API.
- Review: private dynamic receivers use the AndroidX non-exported contract on
  all supported APIs.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-STATE-001-AUTO, EV-ANDROID-STATE-001-REVIEW

## Mock Location

### ANDROID-MOCK-001: Mock Location Uses Ellipsoidal Height

Status: Normative

When Android mock-location publishing is enabled, `Location.altitude` MUST be
populated with the selected solution's ellipsoidal height, not orthometric/MSL
altitude. Mock-provider failure MUST NOT stop receiver recording.
The selected source policy MUST remain unchanged; the app MUST NOT substitute
phone GPS or fabricate positions, timestamps or fields during a gap.

Verification:
- Automated: mock-location mapper tests.
- Manual: compare mock altitude against dashboard ellipsoidal height.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-MOCK-001-AUTO, EV-ANDROID-MOCK-001-MANUAL

### ANDROID-MOCK-002: Satellite Status Is Best-Effort Metadata

Status: Informative

RtkCollector MAY attach satellite in-view/in-use counts as location extras
where available, but an ordinary Android app cannot inject full GNSS satellite
status or sky-position data for other apps through the public mock-location
API.

Verification:
- Review: user docs and UI do not promise synthetic `GnssStatus` injection.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md

Evidence obligations: EV-ANDROID-MOCK-002-REVIEW

### ANDROID-MOCK-004: Mock Location Uses Maximum Safe Public Location Fields

Status: Normative

When Android mock-location publishing is enabled, RtkCollector MUST populate
every public `Location` field that is supported on the running Android version
and available from the selected best solution. At minimum this includes
latitude, longitude, ellipsoidal altitude, timestamp, elapsed realtime,
horizontal accuracy, API-gated vertical accuracy and API-gated MSL altitude.
RtkCollector MUST NOT invent unavailable speed, bearing or accuracy values.
Unless omitted, satellite counts MAY be attached as best-effort extras under
common aliases. RtkCollector MUST NOT equate them to Android `GnssStatus`. Failure to apply an optional mock-location field MUST NOT stop
receiver recording.

Mock GPS settings MUST offer Omit satellite extras. Without an explicit
device-local override, omit on Huawei API 29 only. Persist either choice
locally, display that it applies at next mock start and when omitted pass no
extras bundle, even empty. Standard fields, in-app satellites, authorization
and freshness are unchanged. Platform stalls MUST NOT delay USB or RTKLIB.

Verification:
- Automated: inspect actual Location bundles and standard fields with both
  defaults and both overrides, upgrade, restart and a blocked provider.
- Manual: P30 Pro, 5 Hz M8T, live RTCM3, RTKLIB and mock, omitted extras,
  at least 30 minutes including locked screen; record restarts, cadence,
  continuity and tails separately, without inferring reboot causality.
- Automated: mock-location mapper tests.
- Review: Android sink uses API guards for version-specific setters.
- Manual: compare mock altitude, vertical accuracy and MSL altitude behaviour
  on a device where consumer apps expose these fields.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ANDROID-MOCK-004-AUTO, EV-ANDROID-MOCK-004-REVIEW, EV-ANDROID-MOCK-004-MANUAL

### ANDROID-MOCK-003: Mock Provider Publishing Is Observable

Status: Normative

When mock-location publishing is enabled, the runtime state SHOULD expose the
latest mock publish result and, after at least two successful publishes, the
monotonic interval between the last two successful mock-provider updates. This
monitoring MUST remain advisory and MUST NOT run on or block the raw receiver
capture path. Mock output defaults to Off except in explicitly selected mock-enabled
presets; when enabled its default is `1 Hz`.
The supported rates are `1 Hz`, `2 Hz`, `5 Hz` and `10 Hz`; unsupported live
choices MUST be rejected. Report the current outcome, measured successful-call
rate and interval, and source age separately from the accepted setting. Hide
rate until two successes in the current cadence and clear obsolete metrics on
cadence changes, interruption or failure. Failed calls MUST NOT advance success
metrics. Do not claim downstream delivery.

The service MUST own the active mock lease. A process-scoped serial worker MUST
order platform calls and scheduling across service instances, without calls,
disk I/O, waits, parser work or retries on the USB or UI threads. Work MUST be
bounded, obsolete ticks coalesced and catch-up bursts prevented. Rate changes
replace the schedule, not the registered provider, and MUST preserve the last
successfully published observation identity across rate changes. Healthy
reapplication is idempotent and preserves that identity. Track add
separately from enable and publication. Bind work to session, connection and
settings generations, invalidate obsolete work immediately, and recheck before
platform calls and applying results. Retire a late add before new acquisition;
old cleanup MUST NOT remove a newer registration. A blocked platform call MUST
finish before any other worker touches GPS, including after service recreation.

Publish only new valid source observations no older than 5,000 ms measured with
a monotonic clock, at most once per scheduled opportunity, without re-stamping
old positions. USB loss or
stall MUST immediately suspend publication and invalidate pre-loss observations,
including late parser results. Resume only on fresh post-reconnect input with
receiver connection provenance. RTKLIB output requires a new solution based on
a rover observation from the restored connection; correction traffic or callback
time alone is insufficient. If provenance is unavailable, wait for verified
fresh input; RTKLIB-only mode MUST NOT require a native receiver fix.

Off, confirmed Stop, startup rollback and service destruction MUST invalidate
publication and request idempotent cleanup; opening Stop confirmation is not
Stop. Attempt disable and removal independently even after partial setup, and
retain cleanup responsibility until removal succeeds or absence is established.
Cleanup MUST NOT block raw finalisation or a later recording, but acquisition
MUST wait for known retirement. Check mock-app authorisation on acquisition and
while publishing; denial or revocation stops publication, not recording. Do not
classify every platform exception as permission denial or change Developer options.
For transient failure, retry once after one second while still current and
authorised; then remain degraded until explicit Off/On or another authorised
Start. Apply the same bounded retry to cleanup without enabling GPS. Offer retry
cleanup while Off and on later authorised activation while ownership is tracked.

Before acquisition write a private non-backed-up pending-registration marker
without position or receiver data; clear it only on confirmed retirement or
definitive add failure. A prior-process marker MUST surface pending cleanup on
relaunch even when the accepted setting is Off. Process death does not establish
ownership. Never sweep GPS on startup. A prior-process marker requires confirmation before replacement
or removal. A valid authorised add rejected as a possible duplicate on older
Android is a possible conflict, not proof of ownership; ordinary permission
failures MUST NOT offer reset. For either recovery case offer a reset warning
that another app's test GPS provider may be removed; cancel does nothing. On
confirmation recheck authorisation, session and requested state, abort if changed,
and remove only test GPS. After removal or established absence reacquire once
only for a still-enabled recording; otherwise finish without acquisition. Do
not loop or reset system-wide. Report recovery failures without stopping capture.
Log sanitised state transitions and causes, never coordinates or per-fix events.

Verification:
- Automated: deterministic platform/clock and service tests for duplicate-add,
  rates, freshness, generations, cleanup, permission, recovery and RX isolation.
- Manual: enabled mock provider shows status/rate/last-interval on the Fix
  card during recording and the top dashboard chip shows Off or the selected
  rate.

Provenance: AGENTS.md; docs/android-background-operation.md; docs/architecture.md; docs/superpowers/specs/2026-06-17-recording-safe-telemetry-isolation-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ANDROID-MOCK-003-AUTO, EV-ANDROID-MOCK-003-MANUAL

### ANDROID-STATE-002: Routine Dashboard Delivery Is Bounded

Status: Normative

Routine dashboard snapshots MUST be throttled outside the authoritative raw
capture append path. Lifecycle, start, stop, reconnect and error transitions MUST
remain immediately publishable; routine throttling MUST NOT suppress them.
Settings/profile stores MUST NOT be read, migrated or normalized on each
high-rate receiver read or service-state delivery.

Verification:
- Automated: StateBroadcastRateLimiterTest and cached dashboard configuration tests.

Provenance: AGENTS.md Android Implementation Rules; docs/architecture.md; RC10 source-coverage reconciliation of existing recording behavior.

Evidence obligations: EV-ANDROID-STATE-002-AUTO

### ANDROID-CORRECTION-005: Verified Manual Handover

Status: Normative

Ranked and ordinary live selection MUST share the same service handover.
Allow at most one physical correction stream at a time. This does not
preclude independent sourcetable requests. Retire the old intake before
replacement, including before a protocol retry. Fence RTCM
assembly, queued RX, pending and in-flight TX, solver, callbacks, station,
age and baseline by connection generation, including retry and rollback.
Defer rather than mix inputs when an owner has not retired. Never reset
receiver firmware. Start a fresh base and ambiguity context. Clear stale
station, baseline, age and solver proof. Keep the previous selection but
not a green Connected claim during interruption.

A candidate or restoration gets one socket and one monotonic 20 s window
including negotiation; expire at 20,000 ms even in silence. Fail closed on
probe overflow above 256 KiB. Require a complete CRC-valid usable RTCM3
observation for this station, route and dial, not a header or metadata.
Validate body, cells, epoch, rollover and time scale. Re-evaluate the
current clocks, generation, owner and station before releasing any frames.
Reject stale, duplicate and replayed proof. Check UTC at decision and
independently a same-session,
same-USB-generation rover epoch with original monotonic age 0..5,000 ms if
available. Require observation age from -1,000 ms to the smaller of 15 s
and the configured route limit (15 s if unset) against each reference.
Ignore expired or foreign receiver clocks. No position fix is required;
neither phone fallback nor a frozen pre-handshake time is proof.

Revalidate admission with Stop and the deadline. Commit the boundary before
the success receipt or dispatch. A failed journal write MUST discard
pending data and prevent a success receipt. Route only admitted complete
setup and observation frames in order, then the remaining same-socket
suffix once. Keep the configured targets unchanged. On post-disruption
failure retire the candidate and, unless stopped, try the previous owner
once with identical proof and show a redacted reason. Report Restored only
on proof. Otherwise remain disconnected on the previous choice; bounded
ordinary recovery may target only that choice. No authentication loop,
automatic alternate station, protocol retry within a probe or downgrade.

Verification:
- Automated: fragmented, invalid, stale and mixed frames, clock boundaries,
  silent and slow handshakes, rollback, hung closure, Stop and delayed TX.
- Manual: controlled switch and failed rollback with both receiver families.

Provenance: docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ANDROID-CORRECTION-005-AUTO, EV-ANDROID-CORRECTION-005-MANUAL

### ANDROID-DISCOVERY-001: Local Position For Station Ranking

Status: Normative

While visible, ranking MUST prefer a fresh valid external-rover solution
including eligible RTKLIB, independent of mock. Never use a previous
session's position or start USB, a solver or recording to browse. Only
with device-local opt-in (default off) and no fresh rover position may
a visible discovery or selection screen request foreground coarse
location. Actively request updates without depending on another app.
When approximate acquisition has not delivered a fix, offer a user-initiated
precise retry. Never request precise location automatically or while the
normal fallback is ineligible. A denial MUST leave coarse fallback and
manual station selection available.
Wait for Mock GPS output and pending cleanup to be off before requesting
phone updates; do not change the Mock GPS setting. Reject mocked fixes
and elapsed ages outside 0..30 s. Suspend
immediately on rover return, opt-out, background or exit. Identify source,
approximation and age. Phone location MUST NOT be sent or used in GGA,
recordings, mock, station metadata, averaging, logging, backup or storage.

Use one snapshot per pass and compute geodesic distance locally in km.
Rank nearest first by unrounded distance, breaking ties by caster ID and
exact mountpoint. Prefer valid coordinates for that station and caster over
approximate advertised coordinates. Refresh while visible without retargeting
a gesture or open sheet. With no fix show Position unavailable and ordinary
manual selection, not unranked recommendations. Show known km right-aligned
in Home and Menu mountpoint lists without reordering; omit unknown distances.

Verification:
- Automated: ties, expiry, fallback denial, own mock rejection, lifecycle,
  unchanged network requests, no coordinates in logs, backups or metadata.
- Manual: grant approximate only, revoke and navigate away.

Provenance: docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ANDROID-DISCOVERY-001-AUTO, EV-ANDROID-DISCOVERY-001-MANUAL

### ANDROID-DISCOVERY-002: Revision-Bound Station Cache

Status: Normative

Discovery MUST reuse the selected download protocol, authenticated owner
and transport, never an uploader, stream probe or automatic downgrade.
Cache sanitized structured rows from complete responses atomically, in
private non-backed-up storage separate from settings, per caster ID and
revision. Never hash passwords into cache keys. Show cached rows first.
Refresh missing and at least 24-hour-old tables sequentially in scope or
manually on demand. Bound reads to 1 MiB, require successful complete
responses and retain prior good data on failure or cancellation. Continue
after an individual failure without automatic retry loops. Show per-caster
progress, failures and completed results;
Cancel stops discovery only. Reject late results and invalidate incompatible
entries on edit, rotation, deletion or restore.
The All casters inclusion preference defaults to included and persists through
backup and restore. Exclusion MUST affect only All casters discovery lookup
and results, with the current caster always included. It MUST NOT change
connection identity, credentials, the active or next setup, or the correction
stream. Current caster and direct saved mountpoint selection remain available.

Parse STR identity, place, country, advertised systems, format, valid
coordinates and network/NMEA flags defensively. Include known saved physical
stations even when absent from the table. Preserve manual access to typed,
unlisted and legacy sources. Deduplicate by caster ID and case-sensitive
mountpoint, never by name across accounts or different saved policies.
Rank only eligible physical RTCM3 sources. VRS/NEAR are
unranked and unavailable; GGA-required is unavailable, not proof of VRS.
No new GGA or automatic selection. Unknown is not zero.

Collect observed bands only from valid satellite/signal observations in the
already-connected correction stream. Keep a bounded, timestamped summary per
committed caster revision and exact case-sensitive physical mountpoint in
private, non-backed-up storage. Do not mix bands across sources or revisions,
including on switch, restore or reconnect. Persist only band summaries, not
observations, positions or credentials. Cache failures and saturation MUST
NOT block capture, corrections or discovery. Do not open candidate streams to
learn frequencies.

Verification:
- Automated: incomplete HTTP/chunked tables, duplicates, malformed fields,
  cancellation, age boundary, mixed success and stale credential revisions.
- Manual: compare both scopes and legacy lists with controlled casters.

Provenance: docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ANDROID-DISCOVERY-002-AUTO, EV-ANDROID-DISCOVERY-002-MANUAL

### ANDROID-RECORDING-001: Solution-Only Recording Failure

Status: Normative

Viability requires a usable writer and a producer still able to recover.
Report lost outputs individually. Temporary signal loss, pressure and
initial acquisition MUST NOT imply permanent loss. If every solution-only
output permanently fails, latch "Recording failed: no positions are being
saved" on Home and the ongoing notification. Trigger one interruption
episode under existing alarm settings. Acknowledge silences that episode;
a fresh fix, reconnect or UI restart neither clears nor repeats it.

Detach failed outputs. Service, USB, recovery, NTRIP, viable solver,
monitoring and authorized mock MUST continue until confirmed Stop, without
raw fallback or an unbounded queue. Keep session protection and preserve
partial files as incomplete even if metadata fails. This exception does
not override startup rejection, unrelated fatal faults or raw-mode storage
failure.

Verification:
- Automated: kill producer with open writer, lose only POS, then all paths;
  acknowledge, recreate UI, cancel Stop, reconnect, confirm Stop and reopen.
- Manual: verify ongoing notification and continued positioning after loss.

Provenance: docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ANDROID-RECORDING-001-AUTO, EV-ANDROID-RECORDING-001-MANUAL
