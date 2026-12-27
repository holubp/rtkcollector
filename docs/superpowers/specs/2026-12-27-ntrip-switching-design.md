# NTRIP switching: nearby correction sources

2026-12-27 | RC20 design for review | Baseline: v1.0-RC19

The operator accepted **revised A**. The decisions below complement the
[M8T recording design](2026-12-27-m8t-recording-and-profile-order-design.md).
They are not approval of a normative revision, implementation or release.

## Intent

Find a nearby physical reference station without knowing its mountpoint
name. Compare eligible sources from the current correction caster or all
configured correction casters. Choose one deliberately before Start or during
a recording. Never stop USB recording to browse or switch. Distance is a
discovery aid, not a guarantee of correction quality, availability or RTK fix.

This changes correction **download** only. Do not select or edit a base
uploader. No automatic station selection, roaming, allow/deny lists, maps,
new GGA transmission, VRS generation or NEAR support. Restoring the previous
source on a failed manual handover is the only automatic change in target.
Keep future GGA and network-service work separate.

## Approaches and decisions

| Choice | Decision and trade-off |
|---|---|
| Layout | Revised A: compact rows with constellations and an independent Save, details before switching. Original A hid too much; B showed everything but fitted fewer stations and permitted direct switching. |
| Discovery | Separate local cache, not station metadata written into caster profiles. A refresh cannot edit a profile, invalidate a live selection or inflate backups. |
| Lifetime | Remember the active choice without filling the profile library. Save is explicit. Clearing at Stop or app exit would force rediscovery. |
| Refresh | Show cached results immediately and refresh missing or stale data after 24 hours, with manual refresh. Avoid rereading every caster on every visit or requiring manual updates only. |
| Handover | Close the old stream first. Reconnect to it on failure. No simultaneous correction streams, no leaving a failed new selection as the only target. A brief correction gap is possible. |
| Offline regeneration | A: solve each accepted base segment independently and assemble one chronological result with gaps. Export-only support was rejected because switching should not cost the operator in-app postprocessing. |
| Station type | Separate identified virtual/network services from physical stations. They have no reliable physical distance to rank; do not hide them or pretend their advertised coordinates are the baseline. |

## Accepted visual reference (SW-UI)

[Open the offline comparison](references/rc20-ntrip-switching.html).
Its SHA-256 is `ced49dab6dbaf4312eb4055cc5d985fcf699d7a6703471a3624a95e1588dab5c`.
The original is deliberately preserved, including the rejected alternative
and [icon credits](references/rc20-ntrip-switching-icons.txt). Only the
content of **A, #screen0** is the visual target. Use its Recording, Before
recording, Refresh casters, Failed switch and No rover fix scenarios, in
light and dark modes. Do not ship the browser controls, sample data, mock
timers, frame, B or a WebView. Use native Compose with the same visual
hierarchy. The Home picker and Saved profiles scenarios illustrate distance
placement, not replacements for the existing screens.

- Menu -> **NTRIP switching**. Compact app bar with Back, title, REC or Idle,
  and refresh icon. A full-width status strip shows the actual current or
  next source, caster, distance if known, and state. Green means connected;
  idle and pending are distinct. Temporary describes storage, not link health.
- Two equal joined segments, **Current caster** and **All casters**. Position
  source and age on the left, cache age on the right, then the checkbox
  **Allow using device position as fallback**. Inline progress and notices
  go above the scrollable list. Keep the list usable while refreshing.
- A quiet header shows physical station count and ascending distance. Use
  edge-to-edge rows with hairline separators, not spaced cards. Row line 1:
  bold mountpoint and blue right-aligned distance with smaller km. Line 2:
  caster, place and country when known. Line 3: compact labelled colour
  chips in GPS, GAL, GLO, BDS order, then any additional advertised systems
  and RTCM version. Show only advertised systems. Missing metadata is unknown,
  not zero. Never imply these are satellites currently used in a solution.
- Keep a separate trailing bookmark column behind a short vertical divider:
  outline icon over **Save**, checked icon over **Saved**. Its tap must
  never open details, activate a source or disconnect the caster. A saved
  mark is not a delete action. Highlight the active row with green fill,
  check, state text and left accent. Colour alone is not a status signal.
- Tap elsewhere on a row for a bottom sheet with station identity, distance,
  difference from the current station when both are known, format, systems,
  Save/Saved, and Cancel plus **Switch now** (recording) or **Select** (idle).
  The current station offers Close, not a redundant reconnect. Back or
  dismissal changes no selection. Give unsupported services a distinct,
  expandable **Virtual & network services** section below the ranked list.

### Visual fidelity is a release check

The reference CSS, including its compact breakpoint, governs appearance.
At normal font scale use one reference CSS px as one Android dp for geometry
and one sp for text. Starting dimensions from the accepted row:

| Element | Standard | Narrow (reference viewport up to 395 px) |
|---|---|---|
| Row text inset, top/bottom | 15 dp left, 13 right, 8/9 vertical | 11 left, 9 right, 8 vertical |
| Mountpoint / distance / km | 15 / 16 / 12 sp | 14 / 15 / 12 sp |
| Locality / system / format | 12 / 10.5 / 11 sp | 12 / 10 / 11 sp |
| Chips: minimum width / gap / corner | 33 / 4 / 4 dp | 30 / 3 / 4 dp |
| Bookmark rail / icon / label | 62 dp / 20 dp / 12 sp | 55 dp / 20 dp / 12 sp |

Use the reference light and dark palette pairs from `.sys-GPS`, `.sys-GAL`,
`.sys-GLO`, `.sys-BDS`, active and saved styles. Preserve the soft backgrounds,
legible foregrounds, small gaps, weight contrast and tabular distance column.
Do not let theme defaults introduce tall Material chips, extra row padding,
inset cards, all-caps labels or a third action column. Preserve accessible
48 dp touch targets without enlarging the glyphs. At larger font scales or
with long names, allow wrapping and taller rows rather than clipping, hiding
systems or making Save inaccessible.

Before RC20 release:

1. Use the pinned reference's reset Recording scenario: All casters, seven
   physical rows, CPAR active, CPAR/TUBO/ZNOJ saved, Rover 1 s, fallback off,
   top of list. Match its strings, order and sample distances. Render the
   actual Compose screen and the reference at font scale 1 in both themes.
   At browser zoom 100%, viewports of 378 x 832 and 430 x 932 CSS px give
   360 x 720 and 412 x 820 inner content respectively (exclude the 1 px
   frame). Compare those content sizes in Android dp after system insets.
   Verify measured bounds, wait for fonts and layout, and freeze the fixture
   clock. Also capture the first unsaved row's sheet, Save, active row,
   mid-refresh, fallback, idle and failed-switch scenarios.
2. Keep side-by-side captures and measured comparisons tied to the candidate
   commit in review evidence. Compare status strip, controls, list start,
   first three rows, active and saved states, chip colours, distance alignment,
   sheet and progress/error states. For the standard fixture at matched
   bounds, require the same number of fully visible rows, row height and
   key horizontal anchors within 2 dp, and matching palette tokens. Review
   typography and optical balance visually; font rasterisation is not a
   reason to demand identical screenshot pixels.
3. Exercise narrow portrait, landscape, tablet, large system text, long
   mountpoints and independent screen-reader actions. Do not copy reference
   clipping or cramped hit areas. Include a native screenshot regression
   check using the reviewed native baseline. A passing semantics test alone
   is insufficient. Fix mismatches before release; seek explicit review of
   intentional deviations, never regenerate the reference to match the code.

Connection truth takes precedence over simulated text. During handover keep
the same geometry but show the blue pending strip and mark the former row
**Previous**, not green or **Connected**. Show **Restoring** during rollback.
If restoration fails, use the inline error style and mark the previous
selection **Disconnected**. Compare these extra native states against the
accepted pending/notice styles and review them explicitly before baselining.

## Position and distance (SW-POS)

Use a fresh, valid external-rover solution, including an eligible on-phone
RTKLIB solution, independent of Mock GPS enablement. Follow the active source
and freshness rules. Do not use previous-session dashboard coordinates or
open USB, start RTKLIB or start recording just to browse.

The fallback checkbox defaults off. Only when opted in and a rover fix is
unavailable may a visible discovery/selection screen use fresh, non-mock
phone location. Request foreground location only when needed. Approximate
location suffices; label it and show source and age. No background permission,
tracking, silent use of stale fixes or accepting RtkCollector's own mock output.
On denial, unavailable provider or expiry, keep manual selection usable.
Stop phone updates when no longer needed, on leaving the screen or on opt-out.
Never use the phone position for GGA, recording, mock output, averaging,
station metadata, logs, network queries or backup.

Use one position snapshot for a ranking pass. Compute geodesic distance
locally in kilometres, sort on unrounded distance and break ties consistently
by caster identity and exact mountpoint. Treat advertised positions as
approximate; prefer known valid coordinates for the same station and caster.
Do not assign a bogus zero distance for invalid or missing positions.
Refresh distances while visible without moving a target under a finger or
retargeting an open sheet. With neither source, show **Position unavailable**
and access to saved mountpoints, not an unranked recommendation list.
In the regular Home Mountpoint picker and mountpoint management list, show
a small right-aligned km value when both positions are known. Respect the
shared [saved-profile display order](2026-12-27-m8t-recording-and-profile-order-design.md#profile-and-workflow-ordering-rc20-order)
and ordinary actions. Omit unknown distances. Distance updates never reorder
saved profiles. The discovery list remains distance-ranked with no reorder
controls. Saving a discovered station must not change its distance rank.

## Discovery and refresh (SW-CACHE)

Cache by committed caster profile identity and a revision of the connection
configuration; never combine accounts sharing a host. Store structured
station rows separately from settings, passwords, user selections and
session artifacts. Reuse existing sourcetable transport, endpoint/credential
checks and bounded reads, respecting the configured NTRIP protocol, TLS or
explicit plaintext. No automatic downgrade. Keep plaintext indicators and
security warnings on applicable rows and details even though the fixture
uses trusted endpoints. Never contact an uploader for discovery.

- Parse STR fields for exact mountpoint, place, country, format/version,
  advertised systems, station coordinates and NMEA/network flags. Handle
  malformed rows, duplicates, unknown flags, longitude conventions and
  incomplete responses. Retain the last good cache on truncation or failure.
  An NMEA requirement alone is not evidence that a station is virtual.
  Mark GGA-required services unavailable for switching; do not send a
  position. Show known VRS/NEAR services separately with no invented km.
  Keep unrankable sources accessible through ordinary manual controls.
- Preserve saved and typed sources when absent from the table. Include
  eligible saved physical stations with known coordinates. Deduplicate the
  same caster ID and exact name without merging different profile policies.
  Retain distinct caster identities even for identical mountpoint names.
- On opening or changing scope, show available data immediately; update only
  missing or at least 24-hour-old tables in scope. Manual refresh overrides
  age. Show cache age, current caster, ordinal/total, progress bar, discovered
  count, per-caster failures and **Cancel**. Preserve completed results;
  cancellation stops outstanding discovery only. No stream probes, parallel
  correction logins or receiver interaction. Avoid unbounded concurrency,
  blocking the UI or retry storms. One failed caster must not hide others.
- Invalidate on endpoint, account, credential binding, transport or protocol
  change, deletion or incompatible restore. Reject late results for superseded
  revisions. Never refresh by editing an active caster or profile. Support
  legacy name-only lists until refreshed; never infer coordinates from names.

## Selection and persistence (SW-SELECT)

Use the same validated setup for Home, Menu and Start. Only eligible
correction-download workflows can switch. While recording the running
service snapshot owns eligibility and locks; pending next-Start edits do not.
A fixed mountpoint cannot be bypassed. A fixed caster filters both scopes,
not every mountpoint on that caster. If no current caster is resolved, offer
All casters without guessing a current one. Browsing never selects a source.

Use the whole owning caster with its existing identity, secret binding,
transport and protocol. A temporary choice is a complete validated source
reference, not an overlay and not a visible saved profile. Persist it per
settings set independently of the discovery cache. It survives Stop and app
restart until replaced or Re-apply resets it. Preserve explicit ask-every-time
and built-in fresh-activation rules; never resurrect a forbidden selection.
Missing or changed dependencies require revalidation, not silent substitution.
Save creates or reuses a complete matching profile without editing its owner,
changing the active setup, causing reconnect or duplicating entries.
An idle Select resolves the choice for next Start, with no stream opened and
no speculative connection or rollback. Saving and selecting are independent.
Apply the handover below to both ranked and ordinary live selections.
Manually entered or saved sources need not be listed in a sourcetable.

## Recording handover (SW-LIVE)

Use the same safe live handover for the switcher and ordinary mountpoint
selection. Keep correction routing to receiver, RTKLIB or both unchanged.
Do not change the USB session, init/shutdown sequence, writer ownership,
mock policy or averaging scope. A source change alone never resets averaging.
Reacquiring RTK can take time; a new fixed solution is not the switch criterion.

1. Preflight eligibility, credentials, format, locks and the expected session
   and revision before disruption. Reject stale or concurrent requests.
   Keep the previous accepted source and selection. Show the candidate as
   pending. The service owns the attempt even if the screen is closed.
2. Quiesce the old correction stream before connecting the new one. Use
   bounded cancellation and retain ownership if shutdown is incomplete.
   Never overlap streams or admit late bytes or state from a former attempt.
   Clear obsolete station, baseline and correction age on source boundaries.
   Fence queued and in-flight TX, solver input, RTCM assembly and callbacks
   by source generation. Drain or retire old work before routing new data.
   Start a clean RTKLIB base/ambiguity context on handover and restoration;
   invalidate stale solver candidates without stopping raw capture. Do not
   reset receiver firmware, re-run init or claim a hardware reset. Retain
   native fix provenance and show the new baseline as unknown until fresh
   data supports it. A route that cannot isolate old work must stay degraded
   rather than mix inputs or announce a successful switch.
3. Verify fresh, complete CRC-valid RTCM3 correction data attributable to the
   candidate, not an HTTP success, random bytes, partial frame or old data.
   On success acknowledge the new source, update Home and remember the choice
   only after service acceptance. Lost acknowledgements must reconcile without
   launching duplicate switches. Persist against the originating settings
   set and expected selection revision only. A later edit, Re-apply or set
   change wins for next Start; never overwrite it with a late receipt. Show
   the service's actual live selection separately when they differ.
   A later stall follows normal reconnect rules.
4. On rejection, handshake or connection failure, unusable data or bounded
   verification timeout after disconnect, cancel the candidate and automatically
   reconnect to the preceding source once. Show the failed target and a
   redacted reason. Say **Restored** only after valid corrections resume.
   If restoration fails, report degraded corrections and retain the previous
   selection; ordinary bounded recovery may retry that source only. No
   ping-pong, silent third choice or repeated authentication failures.
5. Confirmed Stop supersedes both attempts. Quiesce before finalising, reject
   late results after Stop/restart and never revive a previous recording.
   Separate network failure from USB failure. Preserve exact correction
   bytes where recording policy requires them, including candidate input;
   never inject rejected probe bytes into a solver or receiver. Record
   redacted attempt, boundary, outcome and rollback events with stream offsets
   so downstream consumers can distinguish sources and rejected segments.
   In no-raw mode retain metadata only for these inputs. Never bridge partial
   frames, reuse previous-base solver state as current or silently regenerate
   across incompatible correction sources.

## Regeneration after switching bases (SW-REPLAY)

Keep the existing Regenerate RTKLIB action for eligible raw-enabled sessions.
The operator gets one chronological result per selected format, not a set of
files to stitch together. Show the number of segments processed, skipped
intervals and reasons. A switch is not grounds to disable regeneration.
Solution-only sessions still cannot regenerate. Do not relax the existing
input, completion, receiver or mode eligibility checks.

1. Retain a durable, redacted record of source generations, decisions and
   boundaries, including the initial stream. Associate each with its exact
   correction byte range and the corresponding rover observation interval.
   Record the start of a probe separately from acceptance so earlier setup
   frames from that same successful connection can be used. Keep the index
   with the original input through recovery, packing, sharing and restore.
   It must not depend on diagnostic logging, current profiles or a live cache.
2. Verify boundaries against the original inputs before solving. Exclude
   failed, cancelled and unconfirmed attempts, even if they contain valid
   frames. A successful rollback starts a new segment even when returning to
   the same station. Never combine intervals by mountpoint name or station
   ID alone. Preserve the existing single-base path for legacy sessions with
   no indication of switching. If a necessary boundary cannot be verified,
   report the ambiguity and preserve previous results rather than guessing.
3. Use a fresh solver for each accepted segment. Pair rover and base
   observations by GNSS epoch within that segment. Derive the reference
   position from that segment's verified base data and converted RINEX
   header, never from discovery coordinates or another segment. Rover
   navigation data may be reused where valid. Never carry base observations,
   ambiguities, filter state or course history across a boundary. Run both
   directions of a combined solution inside each segment, not across the
   assembled track. Apply the same isolation to screened UM980 replay.
4. Merge by full observation epoch, with a single owner at each boundary.
   Preserve sub-second precision, time scales, quality and satellite counts.
   Never interpolate, duplicate a boundary epoch, substitute a receiver fix
   or fill an outage from another base. A verified span with insufficient
   observations or no usable reference position is a reported gap. Start a
   new GPX track segment at every source boundary, even for adjacent epochs.
   Preserve screening thresholds, session-wide reference checks and the
   per-candidate decisions. Do not concatenate headers or compare clock
   strings without dates.
5. Hold one maintenance lease and stage all requested outputs under the
   app-wide format preference. Publish only after all segments have been
   accounted for. Distinguish legitimate gaps from a failed job: corruption,
   cancellation, processing or storage failure must not publish a partial
   replacement. Preserve prior outputs on failure, including when there are
   no solver results. Retain the existing successful empty-screening rule
   for derived tracks only. Keep original artifacts, including rejected
   input bytes and the boundary record, byte-exact and leave unselected
   files untouched.

## Engineering proposals for review

These are proposed defaults, not separately approved requirements:

- Initially use All casters as in the mockup, subject to locks. Scope changes
  do not change the selected source. Resolve ambiguous existing saved profiles
  by explicit choice, never by label. The optional phone fallback preference
  is local to the device; require a fresh non-mock fix no older than 30 s.
- Restrict recommendations to compatible RTCM3 streams in this version.
  Start one 20 s monotonic verification window when starting the candidate
  connection, including negotiation. Use a bounded probe and a valid observation
  frame from that new connection, not station-description messages alone.
  Reject replayed callbacks and observations outside the route's supported
  age and epoch window, accounting for GNSS time scales and rollover.
  Do not require a fixed rover solution. Apply the same proof to restoration
  and both live pickers. Admit buffered valid setup and observation frames in
  original order on acceptance, honour normal protection/backoff and give
  rollback its own bounded attempt. Defer replacement if the previous worker
  is still live.
- The builder chooses cache storage, coroutine/thread structure, geodesic
  library, boundary record encoding, exact recompute cadence, Android test
  framework and CI sharding.
  Keep all network, cache, location and ranking work off the capture path.

## Verification and approval boundary

Before implementation reconcile the formal contract, capability map and
verification matrix. Review at least WF-SETTINGS-OWNERSHIP-001,
WF-SETTINGS-DEPENDENCY-001, WF-BUILTIN-SETTINGS-001, WF-TEMPBASE-002,
WF-ROVER-NTRIP-001, WF-ROVER-RTKLIB-001, UI-PROFILE-003, UI-SETUP-002/009,
ANDROID-CONFIG-001, ANDROID-CORRECTION-001..004, ANDROID-MOCK-001,
ARCH-CORR-001, ARCH-TX-001, SESSION-FILES-001, SESSION-META-001,
SESSION-NMEA-001, SESSION-RTCM-001, SESSION-RTKLIB-001,
SESSION-UM980-REPLAY-001, SESSION-ARCHIVE-004,
SEC-NTRIP-TLS-001..003, SEC-SECRETS-001/002, SEC-IMPORT-002/003,
PLAY-PERM-001, PLAY-DATA-001 and PLAY-DISCLOSURE-001. Specify the new
temporary-reference exception, service acknowledgement, optional foreground
location, visual checks and segmented replay explicitly. Update privacy, Play and operator
documentation and obtain applicable digest-bound approvals separately.

Track each SW section above separately. Use generated fixtures and fake
casters in hosted CI, not private recordings, accounts or public caster tests:

- SW-UI: visual checks above plus independent bookmark, sheet cancel and
  switch actions, both themes, progress, failure, no fix and locked controls.
- SW-POS: reference distances, ties, moving rover, expiry, no fix, opt-in,
  denial, mock rejection, local-only fallback and independent saved-picker
  ordering before and after a filtered reorder during recording.
- SW-CACHE: mixed services, malformed/incomplete tables, stale and cancelled
  refreshes, identity changes, same-name sources and failure isolation.
- SW-SELECT: both scopes, fixed options, saved/temporary identity, no duplicate
  saves, idle Start agreement, restart, Re-apply and ask-every-time.
- SW-LIVE: staged and accepted state, fragmented RTCM, bad CRC, timeout,
  refused credentials, TLS failure, failed restoration, Stop races and
  reconnect. Verify byte-exact RX, correction provenance, M8T no-injection,
  UM980 routing, no-raw rules, no stale base state, averaging and mock
  continuity. Verify on hardware separately; record missing evidence honestly.
- SW-REPLAY: compare a two-base session against independent single-segment
  runs with different reference coordinates. Include A -> B -> A and a
  failed switch followed by restoration of A. Check rejected bytes are
  retained but never solved, exact epoch ownership across midnight, gaps,
  GPX breaks, forward/combined and screened modes, and all format choices.
  Exercise packed and restored sessions, interrupted handover, missing base
  data, corrupt boundaries, cancellation or failure in the last segment,
  legacy single-base replay and unchanged input and prior-output hashes.

This draft does not certify Android visuals, field behaviour or release readiness.
