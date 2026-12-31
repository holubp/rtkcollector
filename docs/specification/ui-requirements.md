# UI Requirements

## RC16 operator acceptance checks

For UI-SETUP-007 and SESSION-ARCHIVE-001, open Sessions on a short
landscape screen. Share ZIP, Share NMEA and Delete are directly available
when eligible. Other operations starts collapsed, expands in place and
keeps bulk selection, regeneration, recovery, archive and restore reachable.
Only the live recording is labelled Recording. Distinguish archived, stopped,
unfinalized and failed-close sessions without guessing a stop reason.

For SESSION-RTKLIB-001, check single and batch regeneration. Keep the
session number and phase visible, report measured progress within solver
passes, and distinguish unmeasured stages from completed work. Reporting
does not change processing, recording, or artifact publication.

For WF-SETTINGS-DEPENDENCY-001 and SEC-SECRETS-001, an opt-in EUREF-IP
example fills only a blank download caster, uses system-trusted TLS on
port 443, and requires the operator's own credentials. Do not copy a
password, silently select a mountpoint or enable source upload.

## Dashboard

### UI-DEVICE-001: Home USB Presence

Status: Normative

Home MUST replace the state text between Mock GPS and Menu with a non-action
icon, tooltip and accessible name. In priority order: Recording (red ring
and dot), Starting (blue arc), Ready (supported serial USB device present, green circled
check), USB receiver disconnected (amber separated plug). Use reference A
light/dark pairs, 22 dp glyph, 32 dp fixed square and 8 dp corners. Preserve
logo and full RtkCollector title. Neither state nor subtitle may shift
controls. When narrow, ellipsize only the subtitle, use an accessible Menu
icon, shorten Mock GPS to Mock retaining rate/Off, pending and lock, then
wrap controls to a second line. Never overlap text or hit targets.
Refresh presence on USB attach, detach, setup change and app resume,
without opening USB or prompting for permission. STARTING and RECORDING MUST
take priority; unplugging MUST NOT imply that the service stopped.
The idle presence icon MUST be independent of the selected setup or Device
filter. It does not assert that a device matches the selected recording profile
or has granted USB permission; Start MUST still validate both independently.
Explain a definite receiver/profile mismatch on Home and reject it before
sending commands or making startup connections. The service MUST revalidate
the actual USB attachment before sending commands, including after permission
or replug. Native u-blox is incompatible with UM980 commands. An adapter
without known receiver identity is unverified, not incompatible. Do not
probe receivers or open an extra USB reader to classify them.

Verification:
- Automated: matching, missing and busy badge state tests.
- Automated: native header captures at 320/360/412 dp, both themes, compact
  and rail, 100-150% fonts, long subtitle and all states vs Home A.
- Manual: P30 Pro title and controls; unplug, reconnect and resume.

Provenance: Operator request and approved design docs/superpowers/specs/2026-12-26-receiver-firmware-design.md; docs/superpowers/plans/2026-12-27-rc20.md; docs/superpowers/specs/references/rc20-home-status.html (A), sha256:1be34543c87cc55b4e8fda79733e21cef097b980fcef098e24f1c035bba47f2b

Evidence obligations: EV-UI-DEVICE-001-AUTO, EV-UI-DEVICE-001-MANUAL

### UI-FIRMWARE-001: Read-Only Firmware Inspection

Status: Normative

Developer tools MUST offer Firmware. Get firmware version MUST issue only an
explicit offline, bounded, exclusive idle query at the selected host baud and
show the result beneath it. Validate Unicore UM980 VERSIONA and u-blox M8T,
M8P and F9P UBX-MON-VER replies. Generic or unknown devices MUST NOT be sent
proprietary probes. Do not change receiver configuration, write session data,
compete with recording or show stale results after device changes.

For confirmed UM980 only, Check firmware archive MAY fetch the public UM980
directory only on request, with no receiver identifiers or firmware version
sent. Compare only unambiguous same-series package builds. Show the archive
link and UPrecise guidance without claiming compatibility. No firmware
download, installation or flashing in 1.0.
After a successful explicit archive check finds a newer same-series UM980
build, Home MUST show a firmware advisory in the warning area, with the
compatibility caveat. Scope the evidence to the current USB connection; never
show it after identity or connection changes. Dismiss temporarily or suppress
future advisories for the exact installed version. Showing or dismissing the
advisory MUST NOT query the receiver or the network or affect recording.

Verification:
- Automated: query ownership and cleanup, protocol validation, archive selection.
- Manual: real receiver checks at current host baud, offline and archive failure.

Provenance: Operator request and approved design docs/superpowers/specs/2026-12-26-receiver-firmware-design.md

Evidence obligations: EV-UI-FIRMWARE-001-AUTO, EV-UI-FIRMWARE-001-MANUAL

### UI-STOP-001: Deliberate Session-Bound Stop Confirmation

Status: Normative

Explicit recording Stop controls MUST open a shared confirmation without
interrupting recording. Confirmation MUST be disabled initially (default 2
seconds), then enabled for a separate window (default 10 seconds). Both phases
MUST display a per-second countdown inside the confirmation button. App-wide
Advanced settings MUST persist integer delays of 1-60 seconds and windows of
1-120 seconds, rejecting invalid edits and preserving logging controls.
Timeout, Cancel, Back, outside dismissal, backgrounding, navigation and Activity
recreation MUST leave recording running. Service acceptance MUST enforce
monotonic deadlines, one-use authorization and matching recording/startup owner.
Already-confirmed fixed-base transitions retain their own confirmation; automatic
failure cleanup remains immediate. Opening confirmation MUST NOT acknowledge alarms.
Essential diagnostics MUST distinguish confirmed controls, fixed-base transitions
and terminal alarm actions without credentials or coordinates; diagnostic failure
MUST NOT affect capture or authorize Stop. Advanced settings replaces the existing
logging/performance screen title and menu entry without removing its controls.
The dialog MUST be centered in its application window and both action buttons
MUST have visible filled backgrounds: the confirmation action in color and
Cancel in neutral gray. The filled action buttons MUST be visually separated by
a gap in both side-by-side and stacked layouts, including right-to-left layouts.
Disabled confirmation MUST remain visibly filled and
distinguishable from enabled confirmation. During either countdown phase,
receiver RX capture, USB disconnection/reconnection, position-loss detection,
alarm delivery/recovery and normal session maintenance MUST remain active
exactly as during ordinary recording; opening the dialog MUST NOT pause,
suspend, acknowledge or otherwise change those service-owned operations.

Verification:
- Automated: policy boundaries, replay/stale owner, lifecycle dismissal, settings
  persistence, centered/filled action presentation, service authorization and
  dialog-open capture/USB recovery/position-alarm regression tests.
- Manual: countdown/button accessibility and background behaviour on Android.

Provenance: docs/superpowers/specs/2026-11-01-recording-stop-confirmation-design.md; human:holubp approval in conversation; explicit centered/filled/non-interfering dialog adjustments requested 2026-11-02

Evidence obligations: EV-UI-STOP-001-AUTO, EV-UI-STOP-001-MANUAL

### UI-DASH-001: Recording Controls Remain Reachable

Status: Normative

Start/Stop, Menu and core runtime actions MUST remain reachable in portrait and
landscape layouts, including devices with navigation bars and tablets with
hardware keyboards.

Verification:
- Manual: phone portrait, tablet landscape and navigation-bar layout checks.
- Review: controls are not buried inside vertically scrollable telemetry
  content.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-DASH-001-REVIEW, EV-UI-DASH-001-MANUAL

### UI-DASH-003: Portrait Monitoring Cards Avoid Content Clipping

Status: Normative

When live-monitoring cards cannot fit their content cleanly in two columns, the
portrait dashboard MUST use a single-column monitoring layout while preserving
the fixed top selectors and bottom runtime controls.

Verification:
- Manual: phone portrait and small-screen portrait dashboard checks.
- Review: dashboard layout selection depends on available width/orientation,
  not on recorded value length.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-DASH-003-REVIEW, EV-UI-DASH-003-MANUAL

### UI-DASH-002: Dashboard Values Must Not Jump Layout

Status: Normative

Live telemetry updates MUST NOT cause dashboard cards to resize or jump in a way
that disrupts operation.

Verification:
- Manual: live UM980 session with high-rate position updates.
- Review: fixed/minimum card dimensions and compact formatting.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-DASH-002-REVIEW, EV-UI-DASH-002-MANUAL

### UI-DASH-004: Mock GPS Control Is A First-Class Dashboard Chip

Status: Normative

The dashboard MUST expose Android mock-location output as a compact rectangular
icon control near the recording state chip, with a bottom-right rate label.
Keep the target glyph centered with the lock and rate badges overlaid at their
corners on legible translucent backgrounds.
Show a small MOCK label in the upper-left corner without overlapping the
centered target, lock, pending state or OFF/rate. Preserve the touch target
and accessible name at narrow widths and enlarged text sizes.
The control MUST show `OFF` or the selected
publish frequency and MUST allow the user to select only supported fixed rates
without opening a full profile editor. Event-marker placeholders MUST NOT be
shown as active controls until event marking is implemented.

The chip MUST show the accepted setting, distinct from pending changes and
actual output. The Fix card MUST show the latest mock outcome and mock-source
age and, when available, measured successful-call rate and interval. It MUST
distinguish waiting for a fresh fix, permission required, provider failure and
incomplete cleanup; a cleanup warning MUST remain visible when Off. Resolve
only the corresponding mock issue, not unrelated errors. Provide retry or
discard for rejected patches and reconcile missing acknowledgements before
retry. Provide cleanup retry and the confirmed reset path required by
ANDROID-MOCK-003; cleanup alone MUST NOT enable GPS.

Verification:
- Automated: dashboard state/action tests and profile/config rate tests.
- Manual: top chip can switch between Off, `1 Hz`, `2 Hz`, `5 Hz` and `10 Hz`
  before recording and during recording.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-DASH-004-AUTO, EV-UI-DASH-004-MANUAL

### UI-DASH-005: Dashboard Labels And Units Are Consistent

Status: Normative

Dashboard fields with the same semantics MUST use the same labels and unit
formatting across cards. Horizontal/vertical accuracy estimates SHOULD be
presented as `Acc H/V`; latitude/longitude component estimates SHOULD be
presented as `Err lat` and `Err lon`; satellites MUST state that values are
`used / in view`. The dashboard MUST offer dynamic distance units
(`m`/`cm`/`mm`) and static metre display for distance-like accuracy/error
fields.

Verification:
- Automated: dashboard formatter and layout preference tests.
- Manual: live dashboard review in portrait and landscape.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-DASH-005-AUTO, EV-UI-DASH-005-MANUAL

### UI-DASH-006: Recording Reliability Warnings Stay In The Alert Area

Status: Normative

Home MUST present active alarms, reliability warnings (including battery
optimisation), and actionable errors in one floating warning overlay at the
bottom of the monitoring area above fixed controls, in compact and rail
layouts. Keep normal configuration and transport metadata in their existing
surfaces. Preserve battery, firmware, logging, DND/mute, USB, mock, NTRIP,
storage, terminal and other existing actions, including copy/details and
explicit suppression. Combine duplicates by typed cause without dropping
actions or diagnostic reasons. Use matching licensed outline icons from
typed causes for receiver, position, download, upload, battery, DND, mute,
Debug, storage, recording, RTKLIB, configuration and firmware; use a generic
fallback and an identifiable silenced cue for acknowledged alarms. Do not
rely on color or icon alone. Do not displace or obscure the title, app
icon, Menu, Start/Stop or other fixed actions. Setup locks and Stop
confirmation retain their existing semantics.

When the battery-optimisation warning is visible, its strip MUST provide a
`Fix it` action that opens Android's battery-optimisation settings, falling back
to this app's details settings when the first screen is unavailable or denied.
If neither screen opens, the UI MUST explain that settings must be opened
manually rather than crash. The app MUST recheck its optimisation exemption on
return to the foreground and hide the warning when exempt. The action MUST NOT
change power settings automatically, request an exemption automatically, or
start/stop recording. Manufacturer-specific restrictions remain outside the
standard exemption check.

Verification:
- Review: both layouts keep the overlay separate from scrolling dashboard
  content, preserve existing warning actions and leave fixed actions reachable.
- Automated: `RecordingPermissionModelTest` verifies the pure launch-order and
  fallback policy with simulated successful/unavailable settings destinations.
  Hosted overlay renders verify both layouts and action geometry.
- Manual: while idle with battery optimisation enabled, inspect phone portrait
  and landscape layouts, use `Fix it`, change exemption and return; confirm the
  warning refreshes and settings navigation does not change recording state.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-UI-DASH-006-REVIEW, EV-UI-DASH-006-MANUAL, EV-UI-DASH-006-AUTO

### UI-NTRIP-001: Transport Metadata Does Not Masquerade As Status

Status: Normative

The dashboard MUST keep transport metadata separate from operational status and
errors. A selected plaintext route MUST show a compact accessible `PLAINTEXT`
tag near its correction or upload profile, without an error banner or popup.
The profile editor MUST show a persistent warning near plaintext credentials,
mentioning GGA position when GGA upload is enabled. Normal TLS or build-variant
descriptions MUST NOT populate the operational error/status area. These UI states
MUST survive routine updates and Activity recreation.

Verification:
- Automated: `DashboardServiceMapperTest`, `NtripSecurityDisclosureTest` and
  `ProfileEditorModelsTest`.
- Manual: inspect selected TLS and plaintext profiles before and during a
  recording, including a plaintext caster with GGA upload enabled.

Provenance: AGENTS.md; docs/user-workflows.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-UI-NTRIP-001-AUTO, EV-UI-NTRIP-001-MANUAL

### UI-SATMON-001: Compact Satellite Card Uses Main Engine

Status: Normative

During recording, the dashboard SHOULD expose a compact `Satellites` card for
satellite-frequency monitoring when monitor state is available or explicitly
unavailable. The card MUST stay with the active main solution engine and MUST
NOT expose an engine switch on the main dashboard.

Verification:
- Automated: satellite monitor dashboard model tests.
- Manual: dashboard visual review in portrait and landscape.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-23-satellite-frequency-monitor-design.md

Evidence obligations: EV-UI-SATMON-001-AUTO, EV-UI-SATMON-001-MANUAL

### UI-SATMON-002: Compact Satellite Card Groups Constellation Then Frequency

Status: Normative

The compact `Satellites` card MUST group first by constellation and then by
frequency band. Each frequency cell MUST show rover (`R`) and base (`B`) rows
with right-aligned `used/visible` counts.

Verification:
- Automated: satellite monitor dashboard model tests.
- Manual: dashboard visual review with telemetry-capable command profiles.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-23-satellite-frequency-monitor-design.md

Evidence obligations: EV-UI-SATMON-002-AUTO, EV-UI-SATMON-002-MANUAL

### UI-SATMON-003: Boxed Bars Encode Visible And Used Counts

Status: Normative

The compact `Satellites` card MUST render boxed horizontal bars for rover and
base rows. Lower-saturation boxes represent visible satellites. Higher
saturation boxes represent satellites used by the active main engine. Used
boxes MUST be drawn as a saturated prefix inside the visible total.

Verification:
- Automated: `SatelliteMonitorDashboardModelsTest` boxed segment tests.
- Manual: dashboard visual review.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-23-satellite-frequency-monitor-design.md

Evidence obligations: EV-UI-SATMON-003-AUTO, EV-UI-SATMON-003-MANUAL

### UI-SATMON-004: Source Freshness Labels Are Learnable

Status: Normative

The compact `Satellites` card MUST label source freshness dots as `R`, `B` and
`S`, meaning rover observations, base correction observations and selected
solution usage. The card MUST include an information affordance explaining
these labels and the `used/visible` boxed-bar semantics.

Verification:
- Manual: dashboard help review.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-23-satellite-frequency-monitor-design.md

Evidence obligations: EV-UI-SATMON-004-MANUAL

### UI-SATMON-005: Satellite Card Has Light Default And Optional Dark Style

Status: Normative

The compact satellite card MUST follow the normal light dashboard colour scheme
by default. Dashboard layout settings MUST provide a binary switch for applying
the approved dark satellite-card colour scheme without changing the rest of the
application theme.

Verification:
- Automated: dashboard layout preference tests.
- Manual: dashboard visual review in light and satellite-card dark modes.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-23-satellite-frequency-monitor-design.md

Evidence obligations: EV-UI-SATMON-005-AUTO, EV-UI-SATMON-005-MANUAL

### UI-SATMON-006: Detailed Satellite Monitor Supports Grouping Switch

Status: Normative

Tapping the compact `Satellites` card SHOULD open a detailed `Satellite
monitor` screen. The detailed screen MUST default to frequency-band primary
grouping and MUST provide a slider switch to view constellation-primary
grouping with frequency bands nested underneath. This detailed grouping switch
MUST NOT change the compact dashboard grouping, which remains constellation
first and frequency second.

Verification:
- Automated: satellite monitor dashboard model grouping tests.
- Manual: detailed screen visual review in both grouping modes.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-23-satellite-frequency-monitor-design.md

Evidence obligations: EV-UI-SATMON-006-AUTO, EV-UI-SATMON-006-MANUAL

### UI-BASE-001: Base Coordinate Actions Are Compact And Explicit

Status: Normative

Dashboard base-coordinate actions MUST keep coordinate copy, averaging and
fixed-base acceptance compact while making the selected coordinate source and
height semantics explicit. A temporary-base average MUST NOT be stopped merely
because the user changes NTRIP caster or mountpoint profiles within the same
recording.

Verification:
- Automated: dashboard state tests for base candidate generation.
- Manual: temporary-base dashboard review in portrait and landscape.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-BASE-001-AUTO, EV-UI-BASE-001-MANUAL

### UI-UPLOAD-001: Caster Upload Card Is Visible When Enabled

Status: Normative

When caster upload is configured and enabled for the active workflow, the Home
dashboard MUST show a dedicated compact `Caster upload` card outside the rover
correction card, including before recording starts. The card may remain compact
while recording and should be reachable in portrait and landscape layouts.

Verification:
- Automated: dashboard visibility/model tests for upload card.
- Manual: screenshot review shows card visible before session start and during
  active recording.

Provenance: AGENTS.md; docs/user-workflows.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-UI-UPLOAD-001-AUTO, EV-UI-UPLOAD-001-MANUAL

### UI-UPLOAD-002: Upload Monitor Surfaces State, Errors, Retry and Throughput

Status: Normative

The upload card and detailed upload monitor MUST show:

- uploader state and last error or safety-stop reason,
- retry mode, delay and failure/limit status,
- uploaded and dropped bytes,
- current bitrate,
- total valid RTCM upload rate in Hz,
- per-RTCM-message-type upload rates, and
- safety status (enabled, forced and thresholds).

Tapping the card MUST open a detailed upload monitor screen with the same
monitoring categories.

Verification:
- Automated: dashboard state and mapper tests for upload telemetry fields.
- Manual: detailed upload monitor shows state/retry/volume/bitrate/RTCM rates and
  stop reason.

Provenance: AGENTS.md; docs/user-workflows.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-UI-UPLOAD-002-AUTO, EV-UI-UPLOAD-002-MANUAL

## Profile Editors

### UI-SETUP-001: Active Settings Set Is Visible In Settings

Status: Normative

The settings hub MUST show the currently active settings set and current
workflow near the top of the menu. Activating a settings set MUST be separate
from editing a settings-set profile.
Home MUST retain the settings-set display name while recording and distinguish
modified sets from built-in labels. Both the Home settings chooser and the
settings list MUST distinguish built-in and modified rows and allow a confirmed
reset of a built-in row's local overrides. Reset MUST clear both persisted local
overrides and applied choices for that set only; it MUST NOT change an active
recording. Every reset-to-built-in action MUST use a near-full circular arrow
with the arrowhead at the top, not a U-turn; retain confirmations and reset
semantics. Menu management actions MUST be visually identifiable buttons.

Verification:
- Automated: active setup resolver, settings-set persistence, reset controls
  and paired hosted reset silhouette comparison against an independent target.
- Manual: settings hub review before and during recording.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-UI-SETUP-001-AUTO, EV-UI-SETUP-001-MANUAL

### UI-SETUP-002: Settings Set Options Have Explicit Application Policy

Status: Normative

Major settings-set options SHOULD declare how they apply to the live active
setup: default and user-changeable, locked, empty and remembered after user
selection, or empty and required every time. User selections made from the main
dashboard are transient active-setup choices and MUST NOT silently rewrite the
settings-set profile. Every `LOCKED` option MUST use the settings-set value for
both the displayed active setup and recording start. Legacy local field overlays
are migration inputs only. Home selectors for locked options MUST show the effective value,
visibly identify it with a lock symbol, expose "fixed" in accessibility text,
and be disabled in compact and rail layouts;
indirect selection routes MUST NOT bypass the lock. A changeable workflow
chosen after settings-set activation MUST remain the workflow used at Start;
Start MUST NOT silently reapply the set's activation default. Changing or
copying an editable settings set remains the way to change a fixed value.
The Home `Mountpoint` selector represents the `NTRIP_MOUNTPOINT` policy only:
a fixed caster alone MUST NOT lock it. When the caster is fixed, the selector
MUST allow only saved or temporary sources belonging to that caster and
MUST NOT change the caster through mountpoint selection. A fixed mountpoint
MUST prevent changes from both ordinary and ranked selectors.
The active set's lock state MUST remain authoritative through a recording;
switching, deleting or re-applying that set MUST NOT silently unlock live
NTRIP or mock-location controls. A fixed base coordinate MUST have a stored
coordinate reference, and fixed-base handoff MUST update that reference
to the accepted coordinate when it replaces the base command.

Verification:
- Automated: active setup resolver, effective-settings and dashboard selector
  tests, including stale overrides, workflow selection before Start and locked
  source selection from saved and temporary rows.
- Manual: activate settings set, inspect fixed Home controls in compact and
  rail layouts, override changeable selectors and restart app.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-UI-SETUP-002-AUTO, EV-UI-SETUP-002-MANUAL

### UI-SETUP-009: Active Setup Policies Resolve Consistently

Status: Normative

Home, Menu and recording Start MUST consume one validated active-setup
resolution for effective selections, provenance, applicability, locks and
validation problems. A screen-specific fallback or a second Start-only
selection rule MUST NOT change the resolved profile graph. Remembered
choose-once selections MUST be isolated by settings-set identity. Ask-every-time
choices MUST not survive into another recording after stop, failed Start or
process restart/recovery. The current explicit valid choice MUST take
precedence over an older remembered choice when policy permits replacement.
An explicit fixed constraint conflict MUST fail validation instead of forcing
selection of another dependency.

Re-applying a settings set MUST restore its defined starting selections,
including workflow activation, without changing application-global
preferences or editing referenced profiles. Choose-once selections MUST be
remembered until changed or reset; a failed Start MUST NOT erase them.
Inapplicable optional selections MUST NOT prompt or block Start; `Off`, `None`,
not chosen and not applicable MUST remain distinguishable. Workflow activation
intent, including leave-current-workflow-unchanged, MUST remain separate from
selection policy. A changeable workflow selected after activation MUST remain
effective at Start. The modified marker MUST represent active-selection
differences from the applied set, not dormant override-object presence.

Verification:
- Automated: active-setup resolver tests for policies, failed Start/stop, set
  isolation, Re-apply, workflow activation, applicability, Off/None and modified
  state.
- Review: Home, Menu and Start call-site audit against the shared resolved
  result.
- Manual: restart/recovery and policy-selection smoke tests.

Provenance: AGENTS.md; docs/superpowers/plan-status.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md

Evidence obligations: EV-UI-SETUP-009-AUTO, EV-UI-SETUP-009-REVIEW, EV-UI-SETUP-009-MANUAL

### UI-SETUP-003: Dashboard Setup Strip Keeps Essential Selectors

Status: Normative

The dashboard setup strip MUST expose Device, Settings, Workflow, Mountpoint,
Profiles, Upload, Storage and Sessions actions, in that order. The first seven
are active-configuration selectors. Sessions is a navigation shortcut to the
existing Recent sessions and sharing screen and MUST NOT participate in setup
validation. `Profiles` selects the active init/shutdown profile. `Mountpoint`
MUST provide direct access to NTRIP correction-download selection before
recording starts. The Upload selector MUST list an explicit `Off` row first and
MUST apply `Off` as a real disabled state for NTRIP source upload. Selecting or
disabling source upload from this strip MUST NOT silently rewrite unrelated
settings-set profile fields.

Verification:
- Automated: dashboard mountpoint/upload selector, dashboard layout and session
  action tests.
- Review: compact two-column layout ends with `Storage | Sessions`; existing
  session-browser protections remain authoritative.
- Manual: dashboard selector review with no upload profile and with a configured
  upload profile.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-SETUP-003-AUTO, EV-UI-SETUP-003-MANUAL, EV-UI-SETUP-003-REVIEW

### UI-SETUP-004: NTRIP Source Upload Credentials Are Role-Specific

Status: Normative

NTRIP source-upload v1 UI MUST make clear that the username is not used by the
classic `SOURCE <password> /mountpoint` request. Switching between source-upload
v1 and v2 MUST NOT delete the username field value, so users can return to v2
without retyping it.

Verification:
- Automated: caster upload profile/editor tests where practical.
- Manual: source-upload profile editor review.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-SETUP-004-AUTO, EV-UI-SETUP-004-MANUAL

### UI-SETUP-005: Device Filter Controls Are Visible And Context-Preserving

Status: Normative

The active Device filter MUST be exposed as a clearly clickable selector
wherever it appears as a profile-filter control. The Home dashboard setup strip
MUST place Device before Settings, Workflow, Mountpoint, Profiles, Upload and
Storage because the selected Device filter constrains the compatible options
shown by other profile selectors. The Settings screen MUST also expose the
active Device filter as a button-like control, not as plain status text.

Opening the Device selector from Settings MUST keep the user in the Settings
context after selection or dismissal. Selecting a Device filter from Settings
MUST NOT unexpectedly return to the Home dashboard.

Verification:
- Automated: dashboard setup-item ordering tests.
- Review: Settings hub uses a button-style Device control.
- Manual: open Settings, select Device `Any`, `UM980` or `u-blox M8T`, and
  confirm the app remains in Settings after the selector closes.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-SETUP-005-AUTO, EV-UI-SETUP-005-REVIEW, EV-UI-SETUP-005-MANUAL

### UI-SETUP-006: Out-Of-Filter Active Profiles Are Preserved And Warned

Status: Normative

Applying a Device filter MUST NOT silently clear, replace or hide the currently
active settings set or init/shutdown profile when that active item is outside
the filter. Instead, selectors MUST keep the active out-of-filter item visible
and marked as outside the active Device filter until the user chooses a
compatible replacement or switches Device back to `Any`.

The Home dashboard MUST highlight the affected setup tile when the active
settings set or init/shutdown profile is outside the selected Device filter.
The Settings screen MUST show the same mismatch near the active settings set
and init/shutdown profile controls. Once the user selects compatible items, the
warning MUST clear without requiring app restart.

Verification:
- Automated: profile-row model tests for outside-filter warning tone and
  dashboard status tests for incompatibility flags.
- Manual: select a u-blox profile, switch Device to `UM980`, confirm the active
  profile remains visible with a warning, then select a compatible UM980 profile
  and confirm the warning clears.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-SETUP-006-AUTO, EV-UI-SETUP-006-MANUAL

### UI-SETUP-007: Sessions Have A Dedicated Top-Level Group

Status: Normative

The Settings screen MUST expose a dedicated top-level `Sessions` group directly
below `Active setup`. That group MUST contain the `Recent sessions and sharing`
action so routine session review remains prominent without mixing recorded-data
operations into active configuration. The action MUST retain the existing
session-browser behaviour and active-session protections.

Verification:
- Automated: Settings hub source-structure test.
- Manual: open Settings and reach recent sessions from the dedicated `Sessions`
  group immediately below `Active setup`.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-SETUP-007-AUTO, EV-UI-SETUP-007-MANUAL

### UI-SETUP-008: Dashboard Setup Selectors Are Foldable And Self-Revealing

Status: Normative

The seven dashboard setup selectors and the Sessions shortcut MUST be grouped
under a foldable `Active setup` header in both compact and rail layouts. All
eight actions MUST fold together. The default preference for a new installation
MUST be expanded. A user-triggered expanded or collapsed preference MUST be
persisted across app recreation and process restart.

Automatic expansion MUST remain driven only by the existing active-configuration
errors. The effective section state MUST be expanded whenever the active
configuration needs attention. This includes a missing settings set, workflow,
required NTRIP mountpoint, init/shutdown profile or storage profile; SAF storage
awaiting folder selection; an enabled base-upload configuration whose upload
profile is unresolved or which is enabled outside a base workflow; and active
profiles that are incompatible with the selected Device filter. An invalid
enabled upload MUST remain selectable so the user can turn it off. `Upload: Off`
MUST remain valid and MUST NOT force expansion when upload is not enabled. Forced
expansion MUST NOT overwrite the remembered user preference; once all setup
issues are fixed, the section MUST return to that preference.

Verification:
- Automated: dashboard setup-attention, effective-expansion and preference
  default tests.
- Review: compact and rail layouts share the same effective expansion policy.
- Manual: collapse, restart, trigger/fix each setup warning and confirm the
  remembered collapsed preference returns after correction.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-SETUP-008-AUTO, EV-UI-SETUP-008-REVIEW, EV-UI-SETUP-008-MANUAL

### UI-KEYBOARD-002: Editable One-Line Profile Fields Use Shared Native Editor

Status: Normative

Editable one-line profile and settings text fields SHOULD use the shared native
Android-backed text-field behaviour. Hardware-keyboard arrows MUST stay inside
the active text field; Tab and Shift+Tab MAY be used for cross-field traversal.
Read-only display fields and dropdown anchors MAY continue to use Compose
read-only text fields.

Verification:
- Automated: compile-time coverage through profile screens.
- Manual: profile rename, settings edit, mountpoint edit and base-coordinate
  rename keyboard smoke test.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-KEYBOARD-002-AUTO, EV-UI-KEYBOARD-002-MANUAL

### UI-PROFILE-002: Profile Activation Is Separate From Editing

Status: Normative

Profile list screens MUST distinguish activation from editing. Profile
references that are constrained by receiver family or workflow compatibility
MUST be selectable from controlled lists instead of free-text identifiers.
Profile-selection dialogs MUST remain scrollable when the available built-in
and user profile list exceeds the visible dialog area.
Leaving an editor with unsaved changes MUST require an explicit discard decision;
unchanged content MUST NOT prompt. Dirty-state comparison MUST distinguish
different field/value boundaries, including multiline command text, rather than
using ambiguous concatenation or changing active settings implicitly.

Verification:
- Automated: profile compatibility tests where practical.
- Manual: settings/profile screens show Activate/Edit/Rename as distinct
  actions; long profile selectors can scroll to all entries.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-PROFILE-002-AUTO, EV-UI-PROFILE-002-MANUAL

### UI-PROFILE-003: Profile References Preserve Owner Content

Status: Normative

A reference MUST select its owning profile intact and MUST NOT overlay or
override fields owned by that profile. Changing an active selection MUST replace
the complete profile reference. Editing a shared user-owned profile MUST be an
explicit edit of that profile, MUST identify affected settings sets, and MUST
confirm the impact where the edit changes their next-Start configuration.
Built-in profiles remain view-only and copyable. Fixing a reference MUST lock
its identity, not freeze a historical copy of its content. An explicit profile
edit MUST refresh affected idle preflight/Home state without requiring set
reactivation; an already-running session MUST retain its validated snapshot
except for separately specified live updates.

Explicit discovery selection MAY use the complete temporary source in
WF-SETTINGS-DEPENDENCY-001 without creating a saved profile. Otherwise
convenience edits that originate outside an owning profile editor, including
typed mountpoints and mock-output controls, MUST create or reuse a complete
matching derived user profile and select it explicitly. They MUST NOT silently
mutate a referenced profile, create repeated profiles from refresh callbacks,
or reuse a shared derived profile based only on its name.

Verification:
- Automated: profile ownership, built-in protection, affected-set and
  derived-profile identity/reuse tests.
- Review: profile editor and settings-set save call sites do not write
  owner fields through references.
- Manual: shared-profile edit, typed mountpoint and mock-output workflows.

Provenance: AGENTS.md; docs/superpowers/plan-status.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-UI-PROFILE-003-AUTO, EV-UI-PROFILE-003-REVIEW, EV-UI-PROFILE-003-MANUAL

### UI-PROFILE-001: Built-In Profiles Are Viewable And Copyable

Status: Normative

Built-in app-distributed profiles MUST be viewable in profile screens, MUST NOT
be directly editable, and MUST offer a copy path for user-modified variants.
Use one consistent factory badge across Home, editable-profile pickers and
profile menus. Base the badge on the displayed effective profile, not its
parent settings set. Distinguish built-in, custom, locked and modified states.
Use an accessible U-turn arrow for authorized revert against a known baseline;
label and confirm whole-settings-set reset as such. Badge and revert
presentation MUST NOT change active or next setup or recording state.

Verification:
- Automated: profile protection tests where practical.
- Manual: built-in command-profile screen shows View/read-only behaviour and a
  copy action.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-PROFILE-001-AUTO, EV-UI-PROFILE-001-MANUAL

### UI-KEYBOARD-001: Multiline Command Editors Preserve Hardware Keyboard Semantics

Status: Normative

Multiline init/shutdown command editors MUST allow hardware-keyboard arrow keys
and arrow-key modifier combinations to move within the text field. Tab and
Shift+Tab MAY move between fields, but arrow keys MUST NOT be used for
cross-field focus traversal while a multiline command field is active. Field
cursor/selection position SHOULD be restored when returning to a field through
Tab or Shift+Tab.

Verification:
- Manual: Bluetooth/hardware keyboard editing in init/shutdown command screens.
- Review: command editor does not intercept arrow keys for field traversal.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-KEYBOARD-001-REVIEW, EV-UI-KEYBOARD-001-MANUAL

### UI-STORAGE-001: SAF Storage Uses Android Folder Picker

Status: Normative

Selected Android folder storage profiles MUST obtain their tree URI through the
Android system folder picker and MUST persist read/write URI permission before
recording. Users MUST NOT be required to type document-tree URIs manually.

Verification:
- Manual: create/edit storage profile with Selected Android folder.
- Review: profile editor treats the tree URI as display-only routing data.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-STORAGE-001-REVIEW, EV-UI-STORAGE-001-MANUAL

### UI-CONSOLE-001: Device Console Is Idle-Only And Session-Isolated

Status: Normative

The device console MUST be disabled while recording is active and MUST NOT
compete with the foreground service for the USB receiver. Console commands MAY
be sent only through an explicitly selected receiver and baud profile while the
app is idle. Starting, STOPPING and finalization MUST NOT be treated as idle
while the service still owns the receiver/session. Console connect and send MUST
recheck that ownership, not rely only on a cached UI running flag.
Console output MUST remain temporary and MUST NOT be inserted into
recording session artifacts or represented as authoritative receiver capture.

Verification:
- Automated: device-console controller/model tests and recording-state gating
  tests.
- Manual: open the console while idle, then confirm it cannot be opened or used
  during recording and that no session artifacts are created.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-14-device-console-design.md

Evidence obligations: EV-UI-CONSOLE-001-AUTO, EV-UI-CONSOLE-001-MANUAL

## Documentation Separation

### UI-DOCS-001: User Documentation Is Separate From Formal Specs

Status: Normative

Coverage kind: documentation

User-facing docs MUST explain workflows in task-oriented language for new users
and power users. Formal specs MUST remain separate and may use precise
requirements language.

Verification:
- Review: user docs do not become requirement matrices; formal specs do not
  become tutorials.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-08-compose-dashboard-ui-design.md; docs/superpowers/specs/2026-06-10-app-wide-ui-tidy-design.md

Evidence obligations: EV-UI-DOCS-001-REVIEW

### UI-DASH-007: Warning Occurrences, Hide, Recall And Acknowledgement

Status: Normative

Empty or explicitly absent errors MUST NOT appear. Key messages by stable
occurrence, not mutable text, refresh ticks or retry number. Transient nonfatal
errors expire after the configured presentation interval (15 seconds default);
active alarms and current persistent advisories do not expire. When the
underlying condition clears, remove both visible and hidden instances.

Keep Ack and corrective actions before the independent right-side close
control, with at least 48 dp accessible targets and no overlap or tap-through.
Use a 16 dp X in a 36 dp translucent circular face; do not use row-wide or
long-press hide. Ack targets the episode and leaves its condition identifiable
(ANDROID-ALARM-004). X minimizes only its occurrence; it MUST NOT acknowledge,
silence, dismiss a notification, alter settings or cancel an operation. Expiry
is presentation only. Keep minimized state across refresh and Ack; new
occurrences are visible. Pinned fatal and solution-only latches use a chevron
for detail and retain a named indication and available Ack when collapsed.
Ack does not remove a latch. Persistent advisories stay active and recallable
while minimized without changing their predicates or actions.

Partition active occurrences into expanded and minimized counts; collapsed
pinned details count as minimized. In the fixed center bell control, show
down/count to minimize all expanded or up/count to restore all minimized.
In mixed state show both, down on the left and up on the right, with a divider and
distinct accessible action labels and counts. Use a 132 x 48 dp pill where
space permits, with at least 48 dp per target and an unacknowledged alarm
indication. With no occurrences leave the slot empty without moving adjacent
controls. Bulk actions MUST apply only to identities presented at tap time
that are still applicable, never a later same-text occurrence.

Verification:
- Automated: same-text arrival after bulk snapshot, mixed partition counts,
  expiry, hide vs Ack, recovery, pinned-only and accessible action geometry.
- Review: verify separation from runtime actions and stale token rejection.
- Manual: Ack and hide independently, recall a persistent advisory and check
  fatal indication, notification independence and recovery.

Provenance: existing DashboardErrorVisibility implementation and tests; docs/android-background-operation.md; docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-UI-DASH-007-AUTO, EV-UI-DASH-007-REVIEW, EV-UI-DASH-007-MANUAL

### UI-DASH-008: Stable Dashboard And Warning Scroll Anchors

Status: Normative

Persist Warning area height in Advanced settings at 10-50% in five-point
steps, default 20%. Cap the overlay against inset-safe usable app height and
available monitoring space above fixed controls. In short landscape allow a
minimum usable row only within that free space. Grow only to contents;
overflow scrolls within the overlay. Use local background blur with a light
translucent tint (roughly 50% white), a legible dark equivalent and a
higher-opacity non-blur fallback. Do not blur text or the whole dashboard,
or use color alone to convey severity, Ack or recovery.

Message changes MUST NOT remeasure or re-key the dashboard viewport or change
its visible item and offset. Provide stable end clearance independent of
warning count so the last card can be revealed without moving fixed controls.
Append new messages at the bottom, following the newest only when already
there. Preserve the visible warning anchor when reading earlier messages
across unrelated changes, with a count and jump-to-latest action inside
the overlay, separate from the center control. On recall, reveal the first
restored occurrence in display order without shifting the dashboard. Inside
drags scroll messages; outside drags scroll cards. Overlay gestures MUST
NOT tap through.

Verification:
- Automated: persisted bounds/defaults, short-landscape cap, independent
  anchors/gestures, last-card reach and fixed control geometry across compact,
  tall and wide screens, insets, themes and large fonts. Compare paired
  variant A reference and actual Compose renders on hosted CI per SHA, with
  empty, shown, mixed, minimized, pinned, unread, icon and reset states.
  Compare geometry, separated actions and icon silhouettes at 320x640,
  360x640, 360x780, 780x360 and 800x1280, both themes and 1.0/1.5 font scales.
- Review: check anchor identity and preserved RC20 visual gates; the simulator
  is a target, not Android execution evidence.
- Manual: inspect both orientations, keyboard/insets, enlarged text, fallback
  legibility and independent scrolling during warning bursts.

Provenance: docs/superpowers/specs/2026-12-30-post-rc21-alarms-design.md; docs/superpowers/specs/references/post-rc21-alarms.html; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-UI-DASH-008-AUTO, EV-UI-DASH-008-REVIEW, EV-UI-DASH-008-MANUAL

### UI-ORDER-001: Independent Profile And Workflow Display Order

Status: Normative

Menu and corresponding Home pickers MUST offer Reorder (top-right up/down
icon) even during recording, without enabling a locked selector. Persist
separate stable-ID orders for settings sets, commands, correction casters,
saved mountpoints, uploads, USB/baud, recording outputs, RTKLIB, solution
policies, storage and workflows. Share each across views including console,
editors and base handoff. Exclude Device, history, temporary sources and
distance-ranked discovery. Never reorder source arrays, backups or defaults.

In a draft replace row actions with right drag handles; retain names, lock
and current markers. Show A-Z and Z-A icons, Cancel and Save in a reachable
header. Support handle-only drag before or after either stable case-insensitive
display-name sort, edge scroll and keyboard and accessibility move actions.
The rest of the row scrolls. Only visible eligible slots may move.
Sort on names without status or distances. Neither sorting nor dragging
may select a row. All eleven orders are independent; use workflow IDs for
workflows. In every filtered view, reject Save if the filter, order, list
or eligible IDs changed. Ordinary telemetry is not a list change. Pin Off
first and pin other placeholders and excluded rows. Built-ins can move,
not change.
Cancel, dismiss and Back discard. Save MUST atomically reject stale or
invalid permutations and preserve the last good order on failure. Preserve
survivors by ID; append new IDs in canonical order. Never activate, issue a
service update, change revisions, locks, modified markers, pending receipts,
active setup, next Start, fallback, permission target or recording.

Verification:
- Automated: all families, filtered slots, stable ties then drag, restart,
  export/import, pending switch and failed Save while recording.
- Manual: touch, keyboard and accessibility in Home and Menu.

Provenance: docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-UI-ORDER-001-AUTO, EV-UI-ORDER-001-MANUAL

### UI-SWITCH-001: Nearby Station Selection

Status: Normative

Menu > NTRIP switching MUST follow revised A (#screen0) in the reference
below, natively in both themes. Show Back, REC/Idle, refresh, actual source
and state strip, joined Current caster / All casters (default Current caster within
locks), position and cache age, Allow using device position as fallback,
progress bar with caster, ordinal, count, Cancel and failures. With no
resolved caster offer All without guessing. Keep rows usable during refresh.
Display each caster failure even without a position. Caster settings MUST
allow disabling inclusion in All casters. All casters mode MUST offer a
shortcut to change these same caster preferences with checkboxes. Keep the
current caster checked and non-editable in the shortcut.

Use compact separated rows, right-aligned km, locality, advertised GPS,
GAL, GLO, BDS then extras and RTCM version. Highlight the connected row
with an accent, check and state text. A separate trailing Save/Saved
bookmark never selects, deletes or opens details. Tapping the rest of the
row opens a bottom sheet with identity, distance
and difference when known, format, systems, Save, Cancel and Select (idle)
or Switch now (recording). Current offers Close. Dismissal does nothing.
Distinguish temporary, connected, pending, Previous, Restoring and
Disconnected without color alone. Green means actually connected; use
Previous during handover and Disconnected on failed restoration. Otherwise
label the selected but disconnected live source Current source. Separate
Virtual & network services in an expandable section outside the ranking.
Preserve plaintext tags and eligibility. No automatic roaming.

Show all supported bands observed in the connected stream, otherwise the
last observed bands with their age, otherwise bands explicitly advertised
by the caster. Label these sources distinctly. Use constellation-specific
band names in details when known. Do not claim that unlisted bands are
absent, infer bands from constellation or MSM message type alone, or use
band metadata to change station eligibility or order. When there is no
credible band evidence, show "Not reported" in details.

Use the existing row geometry for entries without band information. Keep
band information compact on rows and allow a full breakdown in details.
For saved mountpoints absent from the last applicable complete sourcetable,
explain what is missing and offer Refresh and Use anyway if the mountpoint
is otherwise valid. An absent, failed or stale table is not proof of an
invalid mountpoint. Block selection only for an actual configuration or
workflow incompatibility and explain how to remedy it.

At 100% font use A's geometry, palette and typography with the 395 dp
breakpoint. Require equal fully visible row counts and row heights and
horizontal anchors within 2 dp at matched bounds. Keep independent accessible
48 dp targets and wrap enlarged text instead of clipping.

Verification:
- Automated: paired native and reference captures at 360x720 and 412x820
  usable dp, frozen seven-row fixture, both themes, progress, save, sheet,
  no position, failure and restoration. Verify regression rejects 3 dp drift.
- Manual: compare typography, landscape, large text and screen-reader actions.

Provenance: docs/superpowers/plans/2026-12-27-rc20.md; docs/superpowers/specs/references/rc20-ntrip-switching.html (#screen0), sha256:ced49dab6dbaf4312eb4055cc5d985fcf699d7a6703471a3624a95e1588dab5c

Evidence obligations: EV-UI-SWITCH-001-AUTO, EV-UI-SWITCH-001-MANUAL
