# RC23: trustworthy receiver recovery, diagnostic coverage and warning controls

Design for review, 2026-12-31. Baseline: v1.0-RC22 (a66f7e23).
This is a product design, not a normative approval, implementation plan, CI result
or release authorization.

## Intent and scope

While mapping, the operator may hear the phone but cannot study it. A recovery
announcement must mean the receiver is communicating again. It must not promise
a position that is still missing. A field report should explain the gap even if
the operator never opened Home. Minimize warnings with one tap without affecting
anything the recorder is doing.

The four choices are context-aware recovery speech (B), adaptive use of the two
configured rates on Start and reconnect (B), the existing receiver alarm for
persistent undecodable communication (A), and aggregation of identical logging
repeats (A). Use the previously selected warning mockup A. Details identified
below as proposals can be adjusted before planning.

The private 31 December session showed two reopens with bytes but no valid UM980
frames. The alarm cleared after about 10 s of reads; the protocol watchdog
intervened after 15 s. Gaps between usable positions were 46.9 s and at least
35.2 s through the last recorded receiver epoch. A missed baud transition is
plausible, not proven. Avoid assuming a fixed boot time, diagnosing baud from a
byte histogram, promising a fix within a deadline or treating the recording as
a public fixture.

## Approaches

- A fixed startup pause delays already-ready receivers and can still be too short.
  A full baud sweep can talk to the wrong device or depart from explicit profiles.
  Instead, verify readiness and transition using only the allowed initial and
  operating rates. Keep the existing watchdog as a backstop, not the first retry.
- Independent generic recovery phrases can sound like "all clear" followed by
  "position lost". Describe the current state instead. A ninth alarm would need
  another settings group and could cause duplicate alerts. Keep one receiver
  episode, with cause-specific wording and separate position handling.
- Per-occurrence disk writes during a fault storm can starve other evidence.
  Record first, count identical repeats and preserve state changes. A single
  Home observer would miss background, transient and non-Home errors; capture
  at their owning boundaries.
- Whole-row tap or long press is less discoverable and can conflict with a drag
  or a corrective action. Keep explicit small close controls and one-tap bulk
  actions. Hiding is not acknowledgement.

## 1. Receiver communication

Keep service ownership, the selected receiver identity, USB consent rules,
validated command profiles, raw retention choices and the single serialized TX
path. Never use device enumeration, a successful open/write, a replayed command,
correction traffic or a stale parser result as proof of communication.

Preflight, consent, storage and safety gates are unchanged. Do not start a
session for an invalid configuration or unauthorized device. Once Start has
admitted a session and opened the receiver, a transient readiness/baud failure
keeps that same session open, visibly initializing or degraded, and stoppable.
Retry until verified or deliberately stopped, subject to existing terminal
failures. Never create a new session per attempt. Keep already-active intake
running. Start new network/solver work only at its existing validated gate;
do not block protocol verification waiting for an RTK solution or begin a
base upload merely because USB was opened.

| Evidence | Operator meaning |
| --- | --- |
| USB available, initializing | Link accessible; recovery still pending. No spoken recovery. |
| Correct rate confirmed, applying profile | Safe to continue configuration. Not proof the stream works. |
| Fresh valid expected stream | Receiver communicating. An explicit no-fix navigation frame qualifies. |
| Fresh usable position from the selected engine | Position available. No requirement for RTK fixed. |

For a configured UM980 transition, use the same policy for cold Start and for
each replacement handle. Bind evidence to this session, attachment, physical
read generation, baud attempt and receipt boundary. Carry a monotonic time
and byte boundary through asynchronous decoding. A split frame spanning a
boundary cannot prove the new rate.

- Try the configured initial rate and, if different, operating rate. Prefer
  passive fresh framed evidence. For an identified, authorized UM980 transition
  a bounded read-only check using the existing documented version query is
  proposed when silent. Require a matching framed response after the query;
  an echo, arbitrary ASCII or a buffered maintenance reply is insufficient.
  A reply can establish readiness but cannot clear a streaming alarm. No
  unconfigured periodic outputs, permanent baud writes, SAVE/RESET commands,
  broad search or new probes on arbitrary serial devices.
- If already at the operating rate, skip the redundant baud change, not the
  required initialization. Otherwise preserve pre-switch commands, configured
  device switch, required settling, non-purging host reconfiguration and
  recorded RX drain. Verify the resulting communication before relying on
  post-switch mode/log commands. A deliberately quiet pre-log receiver must
  not have to produce a navigation frame to be configured. Keep the separate
  persistent-baud maintenance procedure explicit.
- If verification fails, recheck both allowed rates before replaying a switch.
  Use bounded, cancellable attempts and paced retries while recording is
  intended. Proposal: use the existing 1.5 s reply budget for a single probe;
  demonstrate an early retry before the 15 s watchdog on a silent or corrupt
  transition with responsive transport. No busy loop or unbounded command
  replay. Do not equate slow scheduled output or an advisory parser backlog with
  a failed baud switch.
- After configuration, require a fresh valid expected receiver frame
  (e.g. BESTNAV, UBX navigation, raw observations for raw-only profiles,
  NMEA or valid base RTCM as appropriate). Accept evidence independently of
  screen, mock, TTS or solver activity. Use the validated profile to determine
  expected traffic. Retain the protected sustained-RX fallback for opaque
  byte-only capture with no known frame expectation. Do not require navigation
  or introduce baud negotiation in unrelated profiles.
- For existing and imported profiles, infer expectations from validated
  workflow, receiver family and recognized configured outputs, never a profile
  name. No new required field or rewriting scripts. For unknown cadence on a
  known framed family keep RC22 family validation and existing timeouts, not a
  new aggressive cadence guess. For explicitly sparse periodic-only output,
  allow at least two expected periods before declaring a missing scheduled
  message (including silence); do not infer sparse mode from a single slow
  message among faster ones. Positive evidence of an invalid stream is not
  scheduled silence. Absence of a fix is not communication failure.
- Do not let an intermediate reopen reset the unresolved failure deadline.
  Keep confirmed disconnect immediate, existing silent-RX handling, and the
  15 s protocol deadline for continuing undecodable traffic. On persistent
  confirmed protocol failure mark degraded, record a session event and keep
  retrying. Do not misclassify a known parser failure alone as a physical
  disconnect. Distinguish handle open, initialization sent and verified stream
  in messages; never announce a successful stream at command completion.

Record every admitted RX byte once, including transition garbage when raw is
enabled, without inserting metadata. Keep TX and correction sidecars separate.
Use the same reader and writer ownership throughout; no second reader for
probes, no waits on the reader for events only it can produce. Do not interleave
correction or console writes into a transition. Preserve correction intake and
all independent session outputs. Stop fences probes, TX, promotions, delayed
work and cues; merely opening Stop confirmation changes nothing.

## 2. What the operator hears

Use the receiver connection category, including its enabled outputs, sound,
repeat, Ack, offline voice, recovery controls and base-mode suppression. Preserve
custom phrases and existing settings. Offer the two new variants in that same
category, with the same edit, preview, reset, persistence and backup semantics.

| Situation | Default spoken phrase when eligible |
| --- | --- |
| Confirmed disconnection | GPS receiver disconnected. |
| Persistent invalid stream without an existing disconnect alarm | GPS receiver communication failed. Attempting recovery. |
| Verified return, positioning expected but not yet available | GPS receiver reconnected. Waiting for position. |
| Verified return with position, or position not expected | GPS receiver reconnected. |
| Previously lost position becomes usable | Position acquired again. |

One receiver incident across retries and cause changes. Update visible detail
without re-alerting or invalidating Ack. On real stream recovery remove that
warning, notification and repeating sound even when speech is disabled. Observe
existing recovery eligibility: warning spoken or acknowledged, recovery speech
enabled and still current. No routine Start success announcement. Re-evaluate
queued speech before playback: replace stale waiting wording if a fix arrives
while queued; discard stale recovery on renewed failure or Stop.

While disconnected suppress dependent position warnings. At verified stream
return restart the existing position grace period (default 5 s) only if a fix
had previously armed it. A new valid selected-engine fix, including live RTKLIB
where applicable, is required, not the last displayed position, phone fallback
or Mock GPS. Never arm on ordinary first acquisition. When waiting was already
spoken, skip redundant immediate "Position lost" speech for the same gap;
still raise the independent position alarm, visual warning and configured
repeating sound at expiry. Ack of receiver loss is not Ack of position loss.

Proposal for short gaps: if waiting was spoken after a previous fix, close that
spoken wait once with the position recovery phrase even if the fix beats the
grace timer. Respect position speech and recovery settings. Correlate with a
position alarm if one was raised; never double-speak recovery. No synthetic
position alarm, no new recovery for ordinary first acquisition, and no recovery
for a waiting phrase cancelled before playback. Explicitly reconcile this
exception with the RC22 rule about unraised consequences before implementation.

## 3. Diagnostics and performance

Verbose covers every operator-facing warning and error, not only what reaches
Home. Debug adds explanatory information; only Debug shows a logging-level
advisory on Home, including when idle. Keep level and retention controls in
Advanced settings. Real failures remain visible at every level.

- Inventory display and background producers; for each record owner, stable
  code, severity, redacted cause/context, output surfaces and coverage test.
  Include toasts, dialogs, inline validation, service/notification errors,
  firmware, USB/console, profiles, settings backup/export/import, SAF/storage,
  sessions/sharing/regeneration, NTRIP switching/refresh/download/upload, RTKLIB,
  Mock GPS, audio and warning advisories. Cover absent UI, early returns and
  failed callbacks. For example, audit MainActivity's folder-save, base import,
  missing-profile and reset failures, not just runSessionTask failures.
  Emit at the decision, not on recomposition, scroll, recall or notification
  refresh. Distinguish real warnings from routine status and successful actions.
- Preserve the independent Minimal essential journal and session events. Verbose
  exports include essential events; do not copy the same event per surface.
  Do not rely solely on short-lived on-screen text or a session ZIP for app
  errors. Never store credentials, arbitrary input, raw exception text,
  coordinates, commands, payloads, private URIs or custom speech as log detail.
  Prefer allowlisted codes, safe numeric context and sanitized failure classes.
- Aggregate by stable source/session, incident and normalized cause/severity,
  not just message text. Admit the first immediately. Proposal: every 10 s
  report additional repeats with count and first/last times; flush outstanding
  counts before recovery, changed cause, Stop, level change and export snapshot.
  Identical-looking new incidents start fresh. Never merge independent sources,
  distinct failures, transitions, recoveries or essential lifecycle records.
  Summaries are not dropped records. Bound keys, queues and records, protect
  critical evidence and account for real overflow/write failure without recursive
  logging. Never make capture wait for a flush, snapshot or log maintenance.
- At Minimal, retain stage changes: access, rate attempt and outcome, command
  completion, first RX, first verified frame, first usable fix, loss, Ack,
  alarm recovery and speech playback start/outcome per incident. Include wall
  time, monotonic receipt time and generation, without speech text. Keep the
  corresponding capture milestones in session events. Verbose adds retry and
  queue timing, failure classifications, cancellation and repeat summaries;
  Debug adds bounded stage-level detail. Unknown timing is not zero. Distinguish
  player start from physical audibility and USB access from physical insertion.
- Separate summarized repeats from real evidence loss in exports and counters.
  SessionDiagnostics currently counts some suppressed noncritical duplicates as
  drops. Preserve historical records and critical-event admission; distinguish
  repeats, truncation, admission loss and failed writes for new records rather
  than hiding loss or reinterpreting old sessions.
- Retain the 10 MB / 7 day optional defaults and existing choices, 1 MB essential
  journal and independent performance logging. Rotate oldest first within the
  configured budget, including tied timestamps and reduced limits. No unbounded
  stash. Preserve active/newest records preferentially. Session files are never
  pruned by app-log maintenance. Keep export snapshots consistent under rotation.
- RuntimeDiagnostics currently has separate 16-pending limits; aggregate before
  queue exhaustion, not by enlarging an unbounded queue. DiagnosticsStore
  currently lists/prunes twice per append. Avoid per-event directory scans,
  settings reads and serialization on producers; keep bounded maintenance on
  workers. Verify actual overhead rather than assuming a cap makes logging cheap.

## 4. Warning controls and icons

Match the approved RC23 warning simulator, variant A (small close button).
Local reference: `/storage/emulated/0/GitHub/rtkcollector/.superpowers/rc23-warnings-preview.html`
(default variant, no URL fragment), SHA-256
08565af0080532d73dcdd554cbeb1ef397aa604b17d2d040dfbd3d966e72f435.
Preserve a sanitized, licensed visual reference for hosted comparisons during
implementation. Simulator data and earlier example copy are not product policy:
use Debug, not the mockup's example Verbose warning.

    [unplug] Receiver connection lost          [Ack] [x]
    [battery] Battery optimisation ...      [Fix it] [x]
    [file] Raw recording disabled                    [v]

    [fixed action]     [2 v | bell 1 ^]     [fixed action]

The sketch shows control states, not replacements for existing fixed actions;
keep existing controls and their locations. The center action only occupies
the existing warning-control slot. With no occurrences leave it empty.

- Visual targets from the mockup: 16 dp X in a 36 dp translucent circular
  background aligned with the rounded action faces; separate hit areas at
  least 48 dp. A 132 by 48 dp center pill where space permits, tinted for
  an unacknowledged alarm, with a divider in mixed state. Reserve enough space
  for both actions without shifting the adjacent buttons. Keep the unread
  jump in the overlay, not as an alternate meaning of the center button.
- X minimizes one occurrence. Use a compact rounded close control styled like
  its neighbors, with an independent accessible hit target. No row-wide or
  long-press gesture needed. Keep applicable actions and Ack before X. A pinned
  row uses a chevron for details; it always retains its named indication and
  available Ack. Hiding never acknowledges, silences, dismisses notifications,
  stops recording or changes settings. Ack never hides the condition.
- All expanded: one bell with count and down chevron minimizes all. All minimized:
  count and up chevron restores all. Mixed: left minimizes the remaining expanded
  count, right restores the minimized count. Counts partition active occurrences;
  collapsed pinned details count as minimized. Preserve active-alarm indication.
  Apply to the occurrences presented when tapped; a new arrival must not be hidden
  by a stale action. Remove expired/resolved occurrences from both counts.
  Keep hidden state through routine refresh; new occurrences appear expanded.
- Keep the RC22 overlay cap, blur/fallback, independent scrolling, warning anchor,
  unread jump and fixed dashboard position. Restore to the first restored item.
  Provide distinct action names with counts, usable touch targets and no overlap
  or tap-through even at narrow widths, in landscape and with larger text.
- Use matching, licensed outline icons for USB disconnect, positioning, NTRIP
  (distinguish directions), battery, DND, muted audio, Debug, storage, recording,
  RTKLIB, configuration, firmware and remaining common warning families. Map
  from typed cause with a generic fallback. Acknowledged alarms have a silenced
  cue. Do not rely on color or icon alone. Use a genuine near-circular reset
  arrow with its arrowhead at the top in place of ic_revert_uturn wherever
  built-in overrides can be reset. Preserve confirmations and reset behavior.

## Evidence required before shipping

1. Use generated fixtures on GitHub Actions for the two recorded failure shapes,
   cold/warm starts, already-correct speed, delayed readiness, ignored switch,
   corrupt and stale buffered input, sparse traffic, no-fix, raw-only and base
   streams, unrelated USB devices, permission loss, simultaneous TX, Stop and
   repeated detach during every transition. Show early retry, no false recovery,
   byte and sidecar integrity, no duplicate writers and no callbacks after Stop.
2. Fake-clock alarm tests cover the eight existing categories, Ack and cancellation,
   grace boundaries, stale queued phrases, custom settings migration, independent
   outages, offline speech failure and base suppression. Keep audio off capture.
3. Exercise the warning/error inventory with redaction canaries, repeated and
   distinct bursts, bounded overload, retention, export while rotating, and
   unavailable disk. Compare Minimal, Verbose and Debug under identical sustained
   high-rate RX and correction loads with slow diagnostic storage. Publish actual
   RX gaps, bytes, writer latency/tails, CPU, allocations, queue high-water and
   loss counters. Require byte parity, no diagnostics-induced stalls or waits
   and no lost distinct incidents at the planned normal load. Establish numerical
   performance margins in the implementation plan before evaluating results.
4. Compare actual Compose renders with approved references including mixed
   counts, pinned rows, all icon families, reset arrow, light/dark, compact/tall
   portrait and short landscape. Exercise input, accessibility and scroll anchors.
5. Separately field-check real power-cycle and powered reconnect on UM980 at
   230400/921600, plus unchanged u-blox and base behavior. Report time to first
   valid stream separately from first fix and speech; do not infer hardware
   success from simulation. Keep private captures and logs off hosted CI.

Before implementation reconcile ANDROID-USB-002/003/004, ANDROID-ALARM-001/002/
003/004/005/011, ANDROID-DIAGNOSTICS-001/002/003/004, SEC-DIAGNOSTICS-001,
UI-DASH-006/007/008 and UI-SETUP-001 with the formal inventory, mapping,
approvals and evidence gates. In particular revise byte-only recovery for known
streams, the unraised-recovery rule if needed, logging disclosure and bell-count
semantics. No automatic transfer of evidence or approval. Leave command-level
implementation, queue data structures and test decomposition to the builder.
