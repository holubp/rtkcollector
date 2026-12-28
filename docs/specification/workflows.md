# Workflow Requirements

## Rover Workflows

### WF-ROVER-001: Plain Rover Recording

Status: Normative

Plain rover recording MUST use receiver role `ROVER`, no correction source and
no correction targets. It SHOULD request raw observations where the selected
receiver supports them.

Verification:
- Automated: workflow validator tests.
- Manual: start plain rover without NTRIP and confirm no NTRIP connection opens.

Provenance: AGENTS.md; docs/workflows.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-06-rtkcollector-workflow-design.md

Evidence obligations: EV-WF-ROVER-001-AUTO, EV-WF-ROVER-001-MANUAL

### WF-ROVER-NTRIP-001: Rover With NTRIP To Receiver

Status: Normative

Rover + NTRIP MUST run Android as the NTRIP client, receive RTCM correction
bytes, record them under ARCH-CORR-001, transmit admitted correction bytes
unchanged to the receiver and keep its internal solution separate from
in-phone solutions.

Verification:
- Automated: NTRIP client/request/routing tests.
- Manual: EUREF/CORS mountpoint session reaches receiver RTK float/fix.

Provenance: AGENTS.md; docs/workflows.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-06-rtkcollector-workflow-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-WF-ROVER-NTRIP-001-AUTO, EV-WF-ROVER-NTRIP-001-MANUAL

### WF-ROVER-RTKLIB-001: Rover With NTRIP To RTKLIB

Status: Normative

Rover + RTKLIB MUST run Android as the NTRIP client when the selected RTKLIB
profile requires live RTCM3 corrections. The correction target MAY be RTKLIB
only. Record corrections when enabled and feed admitted corrections to
RTKLIB. A phone-only route MUST NOT transmit RTCM
bytes to the receiver.

Verification:
- Automated: workflow classification and active recording configuration tests.
- Manual: u-blox M8T RAWX/SFRBX recording with an EUREF/CORS mountpoint starts
  RTKLIB without sending RTCM corrections to receiver TX.

Provenance: AGENTS.md; docs/workflows.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-06-rtkcollector-workflow-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-WF-ROVER-RTKLIB-001-AUTO, EV-WF-ROVER-RTKLIB-001-MANUAL

## Base Workflows

### WF-TEMPBASE-001: Temporary Base Is Coordinate Determination

Status: Normative

Temporary-base recording is a stationary coordinate-determination workflow. It
MAY determine coordinates from RTK against another base, PPP, static
post-processing or fallback averaging. It MUST NOT be treated as equivalent to
fixed-base operation until a coordinate is accepted.

Verification:
- Automated: workflow validator and base-coordinate state tests.
- Manual: temporary-base session can accept an averaged/current coordinate and
  transition toward fixed-base use.

Provenance: AGENTS.md; docs/workflows.md; docs/base-calibration-workflow.md; docs/superpowers/specs/2026-06-28-base-workflow-upload-and-profile-cleanup-design.md; docs/superpowers/specs/2026-07-06-device-filter-and-fixed-base-handoff-design.md

Evidence obligations: EV-WF-TEMPBASE-001-AUTO, EV-WF-TEMPBASE-001-MANUAL

### WF-TEMPBASE-002: Temporary Base Averaging Survives NTRIP Source Changes

Status: Normative

Temporary-base coordinate averaging MUST NOT stop solely because the upstream
NTRIP caster or mountpoint changes. Averaging remains tied to the stationary
local receiver, selected solution and required fix class; if those conditions
remain valid, changing the correction source is an advisory event only.

Verification:
- Automated: coordinate averaging controller tests.
- Manual: temporary-base session can continue averaging after switching between
  two NTRIP mountpoints.

Provenance: AGENTS.md; docs/workflows.md; docs/base-calibration-workflow.md; docs/superpowers/specs/2026-06-28-base-workflow-upload-and-profile-cleanup-design.md; docs/superpowers/specs/2026-07-06-device-filter-and-fixed-base-handoff-design.md

Evidence obligations: EV-WF-TEMPBASE-002-AUTO, EV-WF-TEMPBASE-002-MANUAL

### WF-TEMPBASE-HEIGHT-001: Temporary Base Candidate Preserves Height Semantics

Status: Normative

Temporary-base coordinate actions that prepare fixed-base operation MUST carry
the available height semantics explicitly. Ellipsoidal height MUST remain
available for dashboard and mock-location use when reported by the receiver.
UM980/N4 fixed-base command generation MUST use accepted MSL altitude and MUST
NOT silently substitute ellipsoidal height for the `MODE BASE` altitude field.

Verification:
- Automated: dashboard base-coordinate candidate tests.
- Review: UM980 `MODE BASE` generation uses MSL altitude only.

Provenance: AGENTS.md; docs/workflows.md; docs/base-calibration-workflow.md; docs/superpowers/specs/2026-06-28-base-workflow-upload-and-profile-cleanup-design.md; docs/superpowers/specs/2026-07-06-device-filter-and-fixed-base-handoff-design.md

Evidence obligations: EV-WF-TEMPBASE-HEIGHT-001-AUTO, EV-WF-TEMPBASE-HEIGHT-001-REVIEW

### WF-FIXEDBASE-001: Fixed Base Requires Accepted Coordinate

Status: Normative

Fixed-base operation MUST require an accepted base coordinate from manual entry,
imported base-position file or accepted temporary-base result. It MUST NOT start
from an unaccepted temporary-base session.

Verification:
- Automated: workflow validator and start-preflight tests.
- Manual: fixed-base UI shows the exact coordinate before start.

Provenance: AGENTS.md; docs/workflows.md; docs/base-calibration-workflow.md; docs/superpowers/specs/2026-06-28-base-workflow-upload-and-profile-cleanup-design.md; docs/superpowers/specs/2026-07-06-device-filter-and-fixed-base-handoff-design.md

Evidence obligations: EV-WF-FIXEDBASE-001-AUTO, EV-WF-FIXEDBASE-001-MANUAL

### WF-FIXEDBASE-002: Fixed Base Must Not Run Rover Mode Commands

Status: Normative

Fixed-base operation MUST NOT start with a receiver command profile that later
sets the receiver to rover mode.

Verification:
- Automated: active recording configuration validation tests.
- Review: generated fixed-base command injection cannot be followed by
  `MODE ROVER`.

Provenance: AGENTS.md; docs/workflows.md; docs/base-calibration-workflow.md; docs/superpowers/specs/2026-06-28-base-workflow-upload-and-profile-cleanup-design.md; docs/superpowers/specs/2026-07-06-device-filter-and-fixed-base-handoff-design.md

Evidence obligations: EV-WF-FIXEDBASE-002-AUTO, EV-WF-FIXEDBASE-002-REVIEW

### WF-FIXEDBASE-003: Fixed Base Profile Must Match Accepted UM980 Coordinate

Status: Normative

Fixed-base command-profile materialisation and fixed-base start preflight MUST
only use UM980/Unicore command profiles. The selected command profile MUST
contain a visible `MODE BASE <lat> <lon> <msl-altitude>` line whose latitude,
longitude and MSL altitude match the selected accepted base coordinate within
tight command-format tolerances. Survey-style `MODE BASE TIME ...` does NOT
satisfy this requirement.

Verification:
- Automated: fixed-base command validator tests.
- Review: fixed-base start preflight rejects non-UM980 profiles, `MODE BASE
  TIME`, and accepted-coordinate drift from the visible command profile.

Provenance: AGENTS.md; docs/workflows.md; docs/base-calibration-workflow.md; docs/superpowers/specs/2026-06-28-base-workflow-upload-and-profile-cleanup-design.md; docs/superpowers/specs/2026-07-06-device-filter-and-fixed-base-handoff-design.md

Evidence obligations: EV-WF-FIXEDBASE-003-AUTO, EV-WF-FIXEDBASE-003-REVIEW

### WF-FIXEDBASE-004: Fixed Base Command Materialisation Is Explicit

Status: Normative

Fixed-base coordinate acceptance MUST NOT silently replace or inject `MODE BASE`
commands at recording start. The user MUST first choose whether to use the
current coordinate or an available averaged coordinate, then choose a fixed-base
settings set whose effective command profile already contains `MODE BASE`.
The chosen settings set is the target or template for fixed-base operation; the
temporary-base settings set used to determine the coordinate MUST NOT be assumed
as the fixed-base output profile. If the chosen settings set or its command
profile is immutable, the app MUST derive a new timestamped settings set and,
where needed, a new command profile. If both are editable, the app MAY update
the selected settings set in place. In all cases, only the `MODE BASE` line is
replaced with `MODE BASE <lat> <lon> <msl-altitude>`; all other command lines,
including RTCM output lines, MUST remain unchanged. The final confirmation MUST
describe whether the app will derive a new set or update in place. Cancel before
final confirmation MUST leave settings sets and command profiles unchanged.

Verification:
- Automated: fixed-base profile selection, handoff planner, materialiser and
  command validator tests.
- Review: dashboard Base action opens coordinate choice, fixed-base settings
  set choice and final confirmation; start preflight uses the selected command
  profile as-is.

Provenance: AGENTS.md; docs/workflows.md; docs/base-calibration-workflow.md; docs/superpowers/specs/2026-06-28-base-workflow-upload-and-profile-cleanup-design.md; docs/superpowers/specs/2026-07-06-device-filter-and-fixed-base-handoff-design.md

Evidence obligations: EV-WF-FIXEDBASE-004-AUTO, EV-WF-FIXEDBASE-004-REVIEW

### WF-PROFILE-FILTER-001: Device Filter Scopes Profile Selection

Status: Normative

The app MUST provide a persistent profile device filter with at least `Any`,
`UM980` and `u-blox M8T`. The filter MUST apply to settings-set selectors,
init/shutdown profile selectors and device-console init-profile selection.
The selected active profile MAY remain visible outside the filter so users can
understand the current state. `Any` MUST preserve broad power-user behaviour.

For workflows the M8T filter MUST offer only Plain rover and Rover: NTRIP → RTKLIB.
UM980 and Any retain full workflow choices. Show and flag an incompatible
current choice on Home and in Menu, without switching or bypassing Start
validation. Use these and Rover: NTRIP → Receiver and Rover: NTRIP →
Receiver + RTKLIB consistently for the existing four rover IDs. No upload
or receiver-side RTK is implied by phone-only RTKLIB.

Verification:
- Automated: profile device filter and profile-list row tests.
- Review: Home and Menu Device selector changes visible profile choices without
  deleting current selections.

Provenance: AGENTS.md; docs/workflows.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-20-active-setup-rtklib-and-profile-compatibility-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-WF-PROFILE-FILTER-001-AUTO, EV-WF-PROFILE-FILTER-001-REVIEW

### WF-UPLOAD-UI-001: Upload Selector Is Base-Workflow Scoped

Status: Normative

The main dashboard Upload selector MUST be available for workflows that can act
as a base and publish RTCM. Rover-only workflows MUST NOT show missing upload as
an error state; the Upload tile SHOULD be disabled or marked not needed.

Verification:
- Automated: dashboard status tests.
- Review: plain-rover and rover-with-NTRIP dashboard show upload as not needed,
  while fixed-base and temporary-base workflows allow explicit upload selection.

Provenance: AGENTS.md; docs/workflows.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-06-rtkcollector-workflow-design.md

Evidence obligations: EV-WF-UPLOAD-UI-001-AUTO, EV-WF-UPLOAD-UI-001-REVIEW

### WF-BUILTIN-SETTINGS-001: Built-In Rover Settings Require Explicit NTRIP Selection

Status: Normative

Ordinary built-in rover and base settings sets MUST NOT enable NTRIP source upload by
default. The dedicated UM980 temporary-base casting template stages a user
selected upload profile for handoff but MUST NOT send it to the temporary
recording runtime. Start in temporary mode requires the configured correction
source and designated upload profile; it does not require an accepted
coordinate. The user may accept the current fix or a stable average through
Base. That explicit handoff MUST stop temporary recording, transfer the
staged upload choice to the fixed base without overriding locked settings,
and apply the accepted coordinate to the fixed-base command profile. An
explicit subsequent Start, subject to all fixed-base and uploader preflight
checks, is required before transmission. Applying the template MUST NOT
start recording or transmission. Every built-in rover settings set MUST have no NTRIP source-upload
profile selected. A settings set MAY reference an NTRIP correction-download
caster where the workflow uses corrections, but the built-in `UM980 rover +
NTRIP` settings set MUST NOT contain a fixed correction mountpoint. Selecting or
loading that built-in MUST NOT silently materialise the last active mountpoint;
the user MUST explicitly select or type a mountpoint before Start.

An explicit selection MUST be represented as an active selection separate from
the built-in settings-set defaults and owning mountpoint profile. Users MAY copy
the built-in to create an editable named settings set with a predefined
mountpoint. User-created copies MUST NOT be reset to built-in defaults during
migration.

Provide four consistently named, copyable `u-blox M8T` factory settings sets:
Plain rover, Plain rover + Mock GPS, Rover + RTKLIB, and
Rover + RTKLIB + Mock GPS. Their applied setup choices MUST NOT be locked
by the factory settings sets. The RTKLIB sets MUST activate rover-rtklib, single-frequency
kinematic phone-only corrections. Use M8T USB 1 Hz RAWX, SFRBX and NAV-PVT,
not an implicit 5 Hz or UM980 baud change. Require compatible serial settings.
All four retain raw RX; the two RTKLIB sets also retain corrections and
prefer a fresh RTKLIB position on screen with fresh onboard fallback. Only the two Mock GPS sets enable mock by default
at 1 Hz, preferring RTKLIB when it is enabled. Keep RTKLIB solution-only
storage available as explicit recording-output choices, with and without
Mock GPS. Keep existing saved solution-only sets. No factory set
selects a source uploader. Require explicit selection
of a mountpoint on fresh activation or Re-apply of RTKLIB presets; no fixed
station, passwords or borrowed last choice. Editor return and restart are
not fresh activation; respect per-set and ask-every-time rules.

Migration MUST be idempotent and preserve valid user choices, copies, locks,
IDs, caster ownership and credentials. Repair plain-rover defaults only on
the known ublox-m8t-rover-rtklib ID with M8T identity, enabled RTKLIB and
known legacy defaults. Repair the M8T rover-rtklib SET_SPECIFIC plus chooser
conflict with enabled RTKLIB to specific changeable activation. Never infer
intent from a name or dormant reference, convert legacy raw to no-raw or
overwrite user-select or leave-current intent. Identify ambiguous conflicts
before Start. If a legacy row specifies chooser intent but omits the workflow
option policy, restore choose-once; do not override an explicit option policy
in that case. When an imported workflow is no longer supported, require an
explicit workflow choice using a consistent chooser policy. Refreshing built-ins MUST preserve operator choices even on
same-ID user-owned sets; protected built-in content remains authoritative.
When a user-owned row occupies the old factory RTKLIB preset ID, provide a
distinct factory identity without renaming or rewriting the user-owned row or
its selected profiles. Offer opt-in UM980 dual-engine rover and Mock GPS
settings plus Recommended/Max-5/Max-15 command profiles. Do not silently
switch the default receiver configuration or apply a hardware fallback.

Verification:
- Automated: activate all four and the explicit solution-only choices through Start, run migration twice, include
  partial and edited same-ID sets, locks, permissions and fresh activation.
- Automated: built-in settings-set and profile-store migration tests.
- Manual: selecting `UM980 rover + NTRIP` shows Mountpoint unresolved and Upload
  as `Off` until the user explicitly chooses a mountpoint.

Provenance: AGENTS.md; docs/workflows.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-20-active-setup-rtklib-and-profile-compatibility-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-WF-BUILTIN-SETTINGS-001-AUTO, EV-WF-BUILTIN-SETTINGS-001-MANUAL

### WF-SETTINGS-OWNERSHIP-001: Settings Sets Own Defaults And Selection Policy

Status: Normative

A settings set MUST own workflow activation intent, receiver-capability
identity, profile defaults, selection policies and the enabled state of
optional source upload. It MUST NOT store shadow copies or field overlays for
values owned by command, USB/baud, caster, mountpoint, source-upload,
recording-output, RTKLIB, solution-policy, storage or accepted-coordinate
profiles. Each profile MUST own its complete declared content. The receiver
capability identity MUST be explicit and consistent across receiver command
validation, driver selection, RTKLIB routing and UI; a Device filter MUST NOT
replace that identity.

Coordinate selection MUST resolve from the settings-set default and its active
selection policy; an unrelated remembered global coordinate MUST NOT silently
supersede the set default. Editing a coordinate profile MUST NOT rewrite a
command profile. An idle set with a coordinate/`MODE BASE` mismatch MUST show
the disagreement and Start MUST reject it until explicit handoff or profile
editing repairs the mismatch. Running sessions retain the validated coordinate
snapshot.

Verification:
- Automated: ownership/resolution, receiver identity consistency, coordinate
  selection and command-coordinate mismatch tests.
- Review: serialized settings sets contain references/policies rather than
  owner-field copies; all runtime consumers use the resolved identity.
- Manual: shared coordinate edit, explicit fixed-base handoff and Start reject.

Provenance: AGENTS.md; docs/superpowers/plan-status.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md

Evidence obligations: EV-WF-SETTINGS-OWNERSHIP-001-AUTO, EV-WF-SETTINGS-OWNERSHIP-001-REVIEW, EV-WF-SETTINGS-OWNERSHIP-001-MANUAL

### WF-SETTINGS-DEPENDENCY-001: Correction Source Owns Its Caster Reference

Status: Normative

The effective correction caster MUST be derived from the selected mountpoint
profile's caster reference or a validated temporary reference to that same
kind of whole caster owner. A settings set MAY constrain selectable
mountpoints to one caster identity; that constraint MUST filter choices and
MUST NOT override a mountpoint's caster. A fixed mountpoint already fixes its
caster, and contradictory independent fixed constraints MUST be rejected.
Caster identity MUST use profile identity, not host, account or mountpoint-name
guessing. A mismatch MUST be shown and MUST NOT trigger caster substitution or
fallback. Selecting a correction source MUST NOT rewrite settings-set defaults.

An inactive optional profile that is absent or stale MUST NOT block Start solely
for that reason; enabling the option MUST validate the whole dependency. Upload
selection policy MUST govern the pair `(enabled, profile reference)`, so a
fixed upload cannot be partially changed. An upload profile's `enabledByDefault`
is a creation suggestion, not runtime authority. `Off`, no profile chosen,
disabled and not applicable MUST remain distinct states.

Discovery MUST support a per-set temporary source (caster ID and revision,
exact mountpoint and complete validated policy), not a profile overlay,
cache dependency or implicit Save. Persist an opaque choice ID and caster
reference, not the owner's credentials, endpoint or cached row. Restore
against the remapped owner ID, not a profile guessed from the name.
Persist until replaced or Re-apply,
subject to fixed constraints, fresh activation and ask-every-time expiry.
Revalidate changed or missing owners, never substitute credentials. Only
eligible download routes may select. A fixed caster restricts both scopes;
a fixed mountpoint cannot be bypassed. Idle Select sets next Start without
a stream. Save creates or reuses a complete matching profile independently,
resolving ambiguity explicitly; it never activates or reconnects.

Verification:
- Automated: identity collisions, restart, locks, save twice, activation,
  failed Start and Re-apply from both pickers, inapplicable upload routes.
- Automated: source/caster identity, same-host distinct-account, duplicate
  mountpoint-name, fixed/unlocked, contradictory restriction and inactive
  dependency tests.
- Review: NTRIP resolution contains no endpoint/name fallback; upload locks
  cover both enablement and profile reference.
- Manual: filtered source selection, mismatch repair and inactive optional
  profile start.

Provenance: AGENTS.md; docs/superpowers/plan-status.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-WF-SETTINGS-DEPENDENCY-001-AUTO, EV-WF-SETTINGS-DEPENDENCY-001-REVIEW, EV-WF-SETTINGS-DEPENDENCY-001-MANUAL

### WF-REPLAY-001: Replay/Test Does Not Control A Live Receiver

Status: Normative

A replay/test workflow MUST use an empty receiver command plan and MUST NOT
open a live receiver-control path merely to exercise parsers, quality monitors
or workflow validation. Replay-derived telemetry and failures MUST remain
advisory and MUST NOT be represented as a live byte-exact receiver recording.

Verification:
- Automated: workflow validator and dry-run/replay command-plan tests.
- Review: replay/test activation cannot send init, shutdown or correction bytes
  to a receiver transport.

Provenance: AGENTS.md; docs/workflows.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-06-rtkcollector-workflow-design.md

Evidence obligations: EV-WF-REPLAY-001-AUTO, EV-WF-REPLAY-001-REVIEW

## Future In-Phone Solution

### WF-SOLUTION-001: Device And RTKLIB Solutions Stay Separately Selectable

Status: Normative

When both receiver-internal and RTKLIB solution sources are available, the app
MUST keep them distinguishable in session artifacts, dashboard monitoring and
mock-location source selection. Automatic best-solution selection MAY be the
default, but users MUST be able to select device-only, RTKLIB-only or disabled
solution output policies where the relevant engine exists.
An explicit RTKLIB-preferred screen policy MUST use a fresh usable solver
position first, then a fresh usable receiver position and return to solver
output when it becomes usable. Strict RTKLIB-only MUST NOT fall back.

RTKLIB MUST convert GPST to UTC once at the native solution boundary with
leap seconds for display, alarms, status, GGA, UTC exports and mock. Retain
GPST observation identity and native GPST POS; label scales. Do not shift
existing UTC or widen freshness. Convert symmetric ECEF covariance (XX,
YY, ZZ, XY, YZ, ZX) to local ENU at this fix exactly once. Use H =
sqrt(EE + NN), V = sqrt(UU) in metres. Clear invalid or absent estimates;
keep receiver and POS component meanings. The dashboard MUST take source,
time, coordinates, fix and accuracy atomically from one eligible epoch or
clear them. Independent engine and satellite status are not a fix.
For an RTKLIB position, show latitude and longitude error as the north and
east standard deviations of that epoch, not copies of aggregate H. Show
ellipsoidal height and MSL altitude separately; derive the latter with
RTKLIB's GGA geoid model, independent of which output files are enabled.

RTKLIB preferred mock MUST choose attributable fresh RTKLIB first, then
a fresh receiver solution, automatically returning to RTKLIB. With neither,
publish nothing. Neither receiver fix nor mock health is a prerequisite for
RTKLIB. Show actual mock source separately. Fallback MUST NOT change saved
tracks, main-engine display or fix-loss arming. Reconnect invalidates old
proof; delayed mock calls cannot delay either producer.

Verification:
- Automated: interleave distinct epochs, missing fields, two leap offsets,
  midnight and reconnect. At (0,0), diagonal ECEF (4,9,16) gives H=5,V=2;
  check off-diagonal rotation independently and reject invalid covariance.
- Automated: best-solution selector and recording tick-policy tests.
- Review: session metadata records screen and mock-location source policy.

Provenance: AGENTS.md; docs/workflows.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-06-rtkcollector-workflow-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-WF-SOLUTION-001-AUTO, EV-WF-SOLUTION-001-REVIEW

### WF-RTKLIB-001: In-Phone RTKLIB Is An Optional Engine

Status: Normative

Only validated RTKLIB workflows require real-time RTKLIB. It MUST remain a separate solution engine from receiver-internal solution and MUST
NOT become part of the raw capture path.

RTKLIB-EX integration MUST use the library API through an in-process native
adapter, not RTKLIB command-line tools. Live processing MUST be forward-only.
Forward/backward or combined processing belongs to offline/post-processing.
The RTKLIB-EX source used by Android builds MUST be pinned to an exact
reviewed upstream commit; automatic tracking of upstream HEAD, tags or moving
branches is not acceptable for reproducible field builds.

RTKLIB input routing MUST be explicit and format-aware. Receiver profiles MUST
declare candidate RTKLIB rover-input formats, and the RTKLIB engine capability
model MUST declare which formats can be consumed directly. Direct RTKLIB-EX
routes SHOULD be used before converter routes when the direct route preserves
the receiver data. Converter routes are allowed only when named explicitly.

Route expectations:

- u-blox RAWX/SFRBX SHOULD route directly to RTKLIB-EX `input_ubx` when the
  selected profile emits those messages.
- Unicore/UM980 OBSVMB SHOULD route directly to RTKLIB-EX `input_unicore` when
  the selected profile emits OBSVMB.
- Unicore/UM980 OBSVMCMPB MUST NOT be treated as direct RTKLIB-compatible input
  unless the RTKLIB-EX capability model explicitly declares direct support;
  otherwise it requires a named converter or a focused decoder update.
- RTCM3 correction/base-observation streams SHOULD route directly to
  RTKLIB-EX `input_rtcm3`.
- NMEA, BESTNAV, ADRNAV, PPPNAV and NAV-PVT are solution/monitoring data, not
  RTKLIB raw-observation input.

Live RTKLIB real-time processing MUST preserve RTKLIB's rover/base observation
synchronisation semantics. The preferred implementation is RTKLIB's `rtksvr_t`
server using app-fed in-memory streams. A custom native loop MAY be used only
if automated replay tests prove it combines rover observations, base RTCM
observations, ephemeris, base position and correction age equivalently to
RTKLIB's server loop. A native loop MUST NOT solve each rover epoch against
only the most recently decoded single RTCM observation message.

RTKLIB processing MUST remain lazy and advisory. If RTKLIB is disabled by the
validated workflow/profile, no RTKLIB native library may be loaded, no RTKLIB
worker may be started and no RTKLIB memory buffers may be allocated.

Verification:
- Review: non-RTKLIB workflows remain independent of native startup.
- Automated: RTKLIB input route tests cover direct u-blox, direct Unicore,
  named converter/shim Unicore compact observations and RTCM3 corrections.

Provenance: AGENTS.md; docs/workflows.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-06-rtkcollector-workflow-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-WF-RTKLIB-001-AUTO, EV-WF-RTKLIB-001-REVIEW
