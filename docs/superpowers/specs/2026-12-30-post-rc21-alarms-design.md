# Post-RC21: alarms, stable monitoring and build identity

**Design for owner review, 2026-12-30.** Baseline: `v1.0-RC21` (`a5dc3a4`).
This describes the proposed product, not an implementation, a formal
requirement approval or a release decision.

An operator carrying a phone in a backpack needs to know whether the receiver,
recording, position, solver or just the mobile connection has failed. They
should be able to silence one outage for an entire journey through a coverage
gap without missing a different fault. Someone watching the dashboard should
not lose their place when a message appears. A field report should identify
the exact build without having to infer it from the download.

[Interactive reference: Home and Alarms](references/post-rc21-alarms.html).
Open the standalone file in a browser. Use its device sizes, orientation,
simulated faults, recovery, Ack, base modes and sound captions. The layout and
interaction are the visual target. Captions include the final beep-first choice.
The simulator uses synthetic data and accelerated time, not Android audio,
devices, storage or a working recorder. The rules below take precedence over
simulation shortcuts. Do not ship simulator controls in the app.

## Approaches

- **Selected A: one complete beep pattern, then voice, then repeats.** A familiar
  sound attracts attention immediately. Speech identifies the cause without
  competing with the tone. Speech first would give the explanation sooner
  if the engine were ready, but could delay the first audible warning.
- **Acknowledge this incident**, not a timed snooze or global mute. A long
  network outage stays quiet through retries; a new outage can alert again.
- **Blurred bottom overlay**, not an expanding list above the monitoring
  cards. This trades a small amount of temporarily covered content for a
  stable viewport. Dismissal, recall and independent scrolling make that
  content accessible. Flat translucency alone is less legible over live data.

The operator choices are reflected in the controls, defaults and behavior
below. Specific evidence boundaries, migration rules and implementation
constraints marked as design calls are proposals for review.

## What the operator can configure

### Menu > Alarms

Use the reference's compact collapsible rows, **Expand all** and **Collapse
all**. Show the effective output summary and any base-mode suppression without
expanding a row. The global controls and alarm list can sit side by side where
space permits. Keep every control reachable at larger font scales.

Each row has independent **Visual notification**, **Acoustic alarm** (sound,
preview, Once or Repeat), **Spoken notification** and **Speak on recovery**.
All four switches default on. The last switch depends on speech; retain its
value when speech is off. Reset and preview the warning and recovery texts
individually. Use the standard app text editor, allow up to 180 characters per
phrase, and restore the default for blank text. Phrases are plain text, never
commands, templates or data extracted from errors. Keep the Android sound
picker alongside the built-in patterns. A repeat is a whole pattern followed
by a pause, not an endlessly repeated spoken message.

| Priority and category | Default pattern | Warning | Recovery |
| --- | --- | --- | --- |
| 1. Recording interrupted | High triple, repeat | Recording interrupted. Check the recorder. | Recording has resumed. |
| 2. Receiver disconnected | High triple, repeat | GPS receiver disconnected. | GPS receiver reconnected. |
| 3. Position lost | Low single, repeat | Position lost. | Position acquired again. |
| 4. RTKLIB processing failed | Medium double, once | RTKLIB processing interrupted. | RTKLIB processing resumed. |
| 5. NTRIP download failed to start | Low double, once | Cannot connect to the NTRIP caster. | NTRIP corrections are now being received. |
| 6. NTRIP download interrupted | Low double, once | NTRIP corrections lost. | NTRIP corrections restored. |
| 7. NTRIP upload failed to start | Low double, once | Cannot start NTRIP upload. | NTRIP upload started successfully. |
| 8. NTRIP upload interrupted | Low double, once | NTRIP upload interrupted. | NTRIP upload resumed. |

One shared installed **offline voice** selector, voice preview and speech
rate (0.5 to 2.0 in 0.1 steps, default 1.0) apply to all eight. Offer only
voices that work without network synthesis. Default to an available local
voice appropriate to the app language. If the chosen voice disappears, show
that in Alarms, allow reselection and use a compatible local default if
available. If none works, report speech unavailable without affecting other
outputs. Do not download voices automatically or fall back to online TTS.

Keep **Prefer Bluetooth audio** (off by default). Under **Temporary and fixed
base** provide two persistent switches:

| Control | Default | Scope |
| --- | --- | --- |
| Disable TTS in base mode | On | Both warning and recovery speech |
| Disable beeping in base mode | Off | All alarm sounds, including selected system sounds |

Both apply to **temporary and fixed base**. Use the running session's validated
workflow, including for its terminal alert, never the setup edited for next
Start. They do not change a category's saved choices, hide warnings, suppress
Android notifications or affect rover operation. A temporary base can still
download corrections. A fixed base need not upload anything. Manual previews
are explicit tests, not automatic alerts, and cannot displace a real alarm.

### Menu > Advanced settings

- **Warning area height**: persisted 10-50% in five-point steps; default 20%.
- **App information**: full installed release label (for example
  `1.0-RC21`), version code, final build date and time in UTC, short source
  revision and distribution (Sideload or Google Play). Copy these fields
  together, without paths, identities, settings, credentials or other diagnostics.

Design call: supply the label from validated release metadata, not arithmetic
on version code. The RC21 release label is more specific than the manifest
version name. Stamp the final candidate packaging job once in UTC, embed it
in the artifact and retain it across signing and publication. Do not substitute
the commit, installation, signing, upload or phone time. In development show
an honest development identifier and mark unavailable fields unknown. Do not
change package identity, signing, version-code progression or release gates.

## What constitutes one incident

RC21's `RecordingAlarmEvidence` has distinct correction, upload and RTKLIB
causes under `RECORDING_INTERRUPTED`. Classify from typed evidence in the
foreground service, not notification strings, stale UI values or the status of
another subsystem. The following evidence and timing rules are design calls.

- **Recording**: actual unexpected recorder interruption, including terminal
  service or authoritative raw-writer failure. Keep RC21's output viability
  rules. Report a failed sidecar or individual solution output by name as
  a diagnostic, not another recording alarm while authoritative capture or
  a viable solution-only path remains. Keep the precise cause on screen.
  Never call a remote outage a stopped recorder. Only verified resumption of
  the affected operation in the same recording can mean "resumed". Terminal
  failure supersedes obsolete incidents, survives a previous Ack and never
  announces recovery on a later Start.
- **Solution-only exception** (`ANDROID-RECORDING-001`): if the last viable
  position output is permanently lost, raise one recording interruption and
  latch "Recording failed: no positions are being saved" on Home and the
  ongoing notification. A causal solver failure is detail, not a second
  audible alarm. Decide viability before dispatching that solver event.
  Neither Ack, a fix, reconnect nor UI recreation clears or repeats the latch.
  Continue unaffected activity until confirmed Stop. No raw fallback.
- **Receiver**: confirmed USB loss immediately, or the existing receiver RX
  stall detector. Retain the current reconnect and qualified post-reopen RX
  evidence, including protection against buffered command replies. Mere
  enumeration, NTRIP bytes and outgoing commands cannot clear it. A local
  receiver write/protocol failure with healthy RX remains a specific local
  workflow diagnostic; do not infer receiver disconnect or network loss.
- **Position**: arm after the first fresh valid selected engine position of
  this recording. Alert after 5 s without a new valid position (configurable
  1-60 s). A valid float or standalone fix still counts. Clear on fresh valid
  position. No alarm for initial acquisition, no arming from cached, mock,
  phone or previous-session data, and no refresh from polling a stale fix.
- **RTKLIB**: only an enabled live solver's explicit failure or unexpected
  termination. For recovery require the current worker to be running with
  fresh progress since failure: an advancing decoded rover epoch count or
  new live solution epoch. Use that worker's own baseline on replacement.
  Polling RUNNING alone is insufficient; no fix is required for processing.
  Waiting for convergence, ordinary correction loss and offline regeneration
  are not solver failures. Do not start a solver for monitoring.
- **NTRIP**: use two independent direction trackers, as below. A connection
  interruption is not an instruction to stop or restart the session.

### Download and upload, independently

Use elapsed time and a session plus logical source generation. Reconnecting
to the same source does not start a new generation. An intentional committed
source replacement retires the old generation, its timers, callbacks, pending
audio and acknowledgement without saying it recovered. A cancelled selection
or unsuccessful candidate probe does not replace the active source.
Design call: a new selected source/destination or changed host, port or
mountpoint starts a new logical generation. Reauthentication or a transport
change on the same endpoint, if applied live, replaces the connection attempt
but preserves the logical episode and Ack. Ignore old attempt callbacks.
Editing stored settings for the next run alone has no live effect. This
does not authorize new live edits or any security downgrade.

| Transition | Rule |
| --- | --- |
| Disabled or intentionally waiting | Disarmed. No alarm for a disabled route, sourcetable lookup, planned pause, initial base preparation or an upload still waiting for eligible RTCM. |
| Expected, never flowing | Start the initial timer on actual intake activation or the first eligible upload attempt. Alert after **30 s** without successful transfer, even across retries. |
| Flowed at least once | Only current-stream correction payload accepted by intake or eligible RTCM successfully written after upload acceptance counts. No socket, header, GGA, heartbeat, queued frame or reconnect alone qualifies. Outbound success does not prove a rover received it. |
| Established, flow interrupted | Alert after **15 s** of sustained loss measured from the last qualifying transfer while flow is expected. Never revert to initial on automatic reconnect. Do not classify missing receiver input or deliberate safety suspension as a caster failure. |
| Definitive rejection | Surface authentication, authorization, TLS validation or a nonretryable connection rejection immediately in the appropriate initial/interrupted category. Do not change retry, security or upload-safety policy. |
| Recovering after an alarm | Require **10 s** of healthy transfer before clearing. Use fresh progress through the window, not a single payload followed by silence. A new failure before stability restarts the healthy window, not the episode, its Ack or its one-shot effects. |

Expose four separate NTRIP delays and one shared stable recovery interval in
Alarms, each 1-120 s. Base the health check on the stream's existing
freshness/loss evidence and positive transfer progress; require a later
qualifying transfer at or after the recovery interval, with no intervening
failure or stale gap. An initial alarm stays initial until it clears; there
cannot be both phases active for one direction. No recovery announcement on
normal first success. A rejected login can recover only via real transfer,
not a retry tick. Keep specific redacted configuration, safety and denial
reasons visible independently of these timers.

### Related failures and Ack

Keep independent incidents visible together. Suppress only consequences of a
known upstream failure: receiver loss before dependent position loss, position
loss before a correction interruption *caused by* missing position, and no
upload alarm just because USB input vanished. An independently observed network
outage remains reportable even if the position is also lost. A protocol
rejection or network error is independent evidence. Suppress silence alone
only when the route is explicitly waiting on a known missing prerequisite
(for example, required GGA). Otherwise time out the missing transfer, state
what stopped without guessing why, and do not probe or send additional GGA.

Design call: when a route enters a known prerequisite or safety wait,
keep an already-raised incident visible as waiting, preserve Ack and pause
its sound. Do not count waiting time as transfer loss or stable recovery.
On eligibility, give pending, not-yet-raised conditions a fresh normal delay;
for raised ones resume only eligible unacknowledged repeats after that grace
if still down. Never replay a one-shot or warning phrase. Start recovery
qualification anew from real transfers. Re-evaluate other dependent causes
with their normal delay. Do not speak a recovery for a consequence that
was never raised.

**Ack** on Home or in the corresponding notification silences only that
episode, cancels its pending warning and repeats, and prevents re-alerts
through automatic retries. Keep the acknowledged condition identifiable on
Home until cleared. It never suppresses a later episode, another direction
or a terminal escalation. Do not require Ack for automatic recovery. When
enabled, one recovery phrase is still eligible after Ack. Use the existing
episode key (session generation, cause and revision), plus source generation
where applicable, for all actions. Ignore stale actions after recovery or
session replacement.

A deliberate confirmed Stop cancels all current and queued effects before
waiting for finalization. Keep a subsequently detected close failure visible
in the stop result and integrity evidence, without starting a new alarm.
Opening, timing out or cancelling the Stop dialog does not silence anything.
Stop, source retirement, new Start and process recreation are never
recoveries. Retain the existing terminal alert lifetime and truthful stopped
state, without retaining session writers or promising delivery after a kill.

## Playback and isolation

Use one audio coordinator. Keep notifications independent of audio arbitration
and of the persistent, quiet recording-service notification. Give each
category its own identifiable notification and episode-scoped action. Normal
Android notification permission, channel, lock-screen and watch settings
still apply. Do not duplicate the app's tone via channel audio.

1. For a newly raised eligible episode play one whole selected pattern or
   notification clip, then speak its warning **once**, then repeat only the
   sound when configured. With only one output enabled, use it directly.
2. Serialize all phrases and sounds. Between patterns or phrases, take the
   highest-priority ready warning from the table; service other pending
   warnings before recovery phrases and both before routine repeats. Only the
   highest-priority unacknowledged repeating pattern loops. Pause repeats
   during speech. A terminal interruption cancels obsolete work immediately.
   A preview never holds up a real alert.
3. Recheck session, episode, relevance, Ack and effective settings at dispatch
   and completion. On verified recovery stop that incident's sound, dismiss
   its notification and clear its row. Speak the recovery once only when
   speech and recovery are permitted, the warning was spoken or the episode
   was acknowledged, and no newer failure invalidates it. Drop stale speech
   rather than describing an old state. Never speak arbitrary exception text.
4. A missing, slow, failing or blocked TTS engine must not delay the first
   pattern or indefinitely postpone repeats or another alert. Skip an
   unavailable phrase, signal delivery failure separately and continue the
   other enabled outputs. Likewise an unplayable sound cannot suppress speech.
   No overlap, automatic unbounded retries or accumulated outage history.

Design calls for reliability:

- Extend the existing service-owned `RecordingAlarmPolicy` and evidence
  adapters. Feed bounded snapshots or events **after** authoritative raw
  append (receipt accounting for explicitly omitted raw recording). Neither
  UI nor a notification owns a recorder, network socket, solver or writer.
  Alarm handling must never issue a receiver command or change retry policy.
- Retain bounded, independent effect workers. Conflating latest notification
  state is useful, but a single latest `AlarmEffectDispatcher` audio slot
  cannot represent simultaneous one-shots. Keep bounded pending work per
  live episode with cancellation tokens, coalesce duplicates, discard stale
  work first and retain critical state even under saturation. No blocking
  producer waits, synthesis, player setup, preferences or provider I/O on USB,
  correction, solver, raw writer, service control or finalization paths.
- Route synthesized speech through the same controlled playback path as
  sounds, with isolated synthesis, limited time/size and disposal of any
  temporary private audio. Do not rely on an engine speaking independently
  over the player. Verify the actual Bluetooth route when requested; fall back
  immediately to the phone speaker on unusable Bluetooth and allow return on
  availability change. Preserve the first and last beep. Use normal Android
  routing with the preference off. No global route, volume or DND changes.
- Bound platform work, including missing callbacks. Retain the existing
  30-second ceiling on pending focus recovery, not a 30-second wait to
  start the next beep. Report confirmed mute distinctly from possible DND
  interference when effective sound **or speech** is enabled during recording.
  Do not warn about intentionally suppressed outputs. Do not add bypass
  permissions. No coordinates, paths, credentials, raw errors or custom
  phrases in public notifications, diagnostics or build-info copies.
- Persist preferences independently of receiver profiles. Apply explicit
  alarm edits without restarting recording. Disabling an output fences it
  immediately; editing a delay, phrase or sound must not create another
  incident or replay a one-shot. Do not persist live queues or Ack across
  sessions. Keep private phrases out of session files and settings exports.
- Migration proposal: retain the three existing category IDs, visual and
  acoustic choices, chosen sounds, position delay and Bluetooth preference.
  Seed the five split categories from the old interruption enablement flags
  with their new patterns and Once defaults. For an existing acoustic opt-out,
  also start speech off for that category and its descendants. Otherwise use
  the new speech defaults. Save the upgrade once; missing individual fields
  fall back independently without wiping other preferences.

## Home warning overlay

Use the approved floating panel at the bottom of the monitoring area, just
above fixed controls. Do not remeasure or re-key the dashboard list on message
changes. Menu, Start/Stop and other fixed actions remain visible and usable in
portrait and landscape, including the two-column rail layout. Avoid system
insets. The panel grows only to its contents and then scrolls independently.

- Cap at the configured percentage of usable app height, default **20%**.
  As in the simulator, allow a minimum single usable row in short landscape;
  never cover the fixed buttons. Provide enough end scroll reach to reveal the
  last card without changing the dashboard's offset as messages come and go.
- Prefer local background blur with a light translucent tint (roughly 50%
  white in light mode). Use a legible dark equivalent and a higher-opacity
  non-blur fallback where needed. Never blur the text or the entire dashboard.
  Color alone does not communicate severity, Ack or recovery.
- Append new messages at the bottom. Follow the newest when already there;
  when reading older messages preserve the visible anchor and show a count
  with a jump-to-latest action. Dragging inside the panel scrolls messages,
  outside scrolls the dashboard. No tap-through from an overlay gesture.
- End each row with **[Ack] [X]** on the right, or **[X]** for non-alarm or
  acknowledged rows. Use accessible names and separate touch targets. **X**
  hides this occurrence only. It never acknowledges, silences, dismisses an
  Android notification, changes a setting or cancels an operation. The bell
  shows the active count, including hidden rows, and restores hidden messages.
  Do not let routine status refresh reshow hidden rows. A new incident is visible.
- Design call: keep a named compact fatal indication visible even if its
  details are closed, with Ack when applicable. The solution-only failure
  latch also stays named, even after Ack. Retain current fatal state
  until cleared; do not expire active alarms. Keep existing expiry for
  transient nonfatal errors (15 s default), without altering runtime evidence.
  Clearing an underlying condition removes hidden and visible instances.
- Move the existing warning and error actions with their messages: battery
  **Fix it** and return recheck, firmware dismissal/suppression, logging,
  DND/mute, USB, mock, NTRIP, storage and other actionable problems. Preserve
  copy/details and explicit suppression where available. Do not move normal
  configuration or transport metadata into this panel. Keep the monitoring
  cards, setup locks and Stop confirmation semantics intact.

## Scope and evidence before shipment

No new recording, firmware, network routing, reconnection, positioning,
mock-provider or RTKLIB behavior. No cloud speech, automatic volume changes,
global snooze, alarm history service or new release authorization. Leave
class breakdown, bounded queue implementation, rendering technique, exact
sound frequencies, localized text resources and CI metadata plumbing to the
builder within these constraints.

Before implementation reconcile the formal contracts and verification matrix
in `docs/specification/`. Review `ANDROID-ALARM-001` through `009` (especially
defaults, Ack, routing and lifetime), `ANDROID-CONFIG-001`,
`ANDROID-RECORDING-001`, diagnostics and
upload requirements, `UI-DASH-001` through `007`, `UI-FIRMWARE-001`,
`UI-UPLOAD-001/002`, `ARCH-RAW-001` and `PLAY-BUILD-001/002`. In particular
replace the current above-card placement in `UI-DASH-006` and reconcile
persistent advisories with closable details. Add missing voice, direction,
privacy and build-identity coverage. Obtain required digest-bound approvals;
do not infer them from acceptance of this design. Update user documentation
and keep unexecuted checks distinct from passing results.

| Acceptance scenario | Required evidence |
| --- | --- |
| Long coverage gap, Ack, retries, unrelated USB failure, recovery and second outage | Deterministic service/policy tests: no repeated network alert, USB still alerts, recovery once, next outage armed. Exercise both directions, both phases, rejections, flapping, switches and intentional waits. |
| First fix, stale engine, fix downgrade, dependent failures, independent simultaneous faults, terminal failure | Fake-clock tests for identity, precedence, no false loss/recovery, directed Ack, no stale callbacks or overlap. Stop confirmation remains non-disruptive. |
| Partial output loss, solver loss with no remaining output, confirmed Stop with a close failure | Verify one latched alarm only where required, no false recovery on a fix or stale RUNNING and no post-Stop audio. |
| Upload outage acknowledged before a USB wait; missing GGA vs an independent connection error; same-endpoint credential retry | Preserve Ack through waits and attempts, require new proof of transfer and distinguish silence from explicit failure. |
| First beep, custom sound, speech-only, repeats, disabled/absent voice, blocked player, base switches | Ordered output traces and fault injection including saturation, missing callbacks, previews, changed settings and stop races. Verify raw byte equality, bounded shutdown, no effect on correction throughput or solver. |
| RC21 upgrade, new install, restart, profile switch | Store and UI tests cover defaults, mutes, editable text, voice, rate, both base modes, all eight rows, expand/collapse, private-data boundaries. |
| Scroll midway, inject many warnings, hide/recall, Ack and recover | Compare compact, tall and wide screens with the reference, both themes, large font, fixed controls, unchanged dashboard anchor, end-card access, independent drag, height limits and blur fallback. |
| Release and development builds | Check embedded identity and Copy against the actual candidate, revision and UTC build record in each distribution. Preserve signing and version checks. |
| Field behavior | Physical checks for lock screen/watch, offline voice, silent/DND, Bluetooth first/last tones, disconnect/speaker/return, USB recovery and network loss during sustained recording. |

Use GitHub Actions for automated tests, builds and existing assurance gates.
A browser simulation is not evidence of physical alarm delivery, recording
reliability or a passing Android build.
