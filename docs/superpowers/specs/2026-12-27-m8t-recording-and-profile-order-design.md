# RC20: M8T recording, RTKLIB output, list ordering and Home status

2026-12-27 | Design for review | Target: RC20 | Baseline: v1.0-RC19 (`9924166`)

This is a proposal, not a change to the approved recording contract. The
operator needs to know where corrections go, whether a session can be replayed,
and which position was saved when Mock GPS switched sources. Keep old sessions
readable. Do not change the UM980 capture defaults or introduce an M8T base
converter, automated receiver probing or a new release as part of this design.

## What the operator chooses

Offer five protected, inspectable and copyable **u-blox M8T** settings sets.
These are presets, not five new workflows. Each references the owning init,
USB, recording, solution and (where used) RTKLIB profiles by stable ID.

| Settings set suffix | Save rover observations | Save correction input | Live RTKLIB | Mock GPS |
|---|---|---|---|---|
| Raw recording | Yes | Not connected | Off | Off |
| Raw + RTKLIB | Yes | Yes | On | Off |
| Raw + RTKLIB + Mock GPS | Yes | Yes | On | On |
| RTKLIB (no raw) | No | No | On | Off |
| RTKLIB + Mock GPS (no raw) | No | No | On | On |

Use the existing safe 1 Hz M8T USB profile or its raw + status/mock variant
for Mock GPS. Both request RAWX, SFRBX and NAV-PVT. Do not implicitly switch
constellations or select the more intrusive 5 Hz script. Provide an explicit
M8T-compatible USB choice, not a UM980 baud switch. For a serial adapter
require the operator's compatible link settings rather than guessing a baud.
Use single-frequency kinematic RTKLIB. No built-in selects a source uploader,
caster credentials or a fixed mountpoint. Require explicit mountpoint selection
for a fresh activation of each RTKLIB built-in; never borrow the previous
caster or silently replace a selection when starting. Preserve user copies.
Use explicit selection or Re-apply of a built-in as fresh activation. Returning
from the profile editor or restoring the same active set after restart is not
a new activation: restore its valid explicit selection under the existing
per-set persistence rules. An ask-every-time choice never survives a failed
Start, Stop or restart. Selecting a different set and then reactivating a
built-in clears its mountpoint; copied presets follow their own policy.

Use one set of names on Home, in Settings, in activation prompts and at Start:

| Existing ID | Operator label | Correction destinations |
|---|---|---|
| `plain-rover` | Plain rover | None |
| `rover-ntrip` | Rover: NTRIP → Receiver | Receiver |
| `rover-rtklib` | Rover: NTRIP → RTKLIB | Phone RTKLIB only |
| `rover-ntrip-rtklib` | Rover: NTRIP → Receiver + RTKLIB | Both |

Keep the IDs and base workflows. Under the M8T filter offer only Plain rover
and Rover: NTRIP → RTKLIB. UM980 and Any retain their full choices. Keep an
incompatible current selection visible and marked, including in the menu;
do not silently change it. Filtering is not receiver detection or permission
to bypass validation. Upload is a separate base-only operation.

The four M8T RTKLIB presets must activate `rover-rtklib`, not plain rover.
Derive activation and selection policies as one consistent choice. Repair
recognized legacy M8T sets and partial migrations, including the old
`ublox-m8t-rover-rtklib` before a mountpoint is chosen. Preserve valid user
choices, locks, IDs, mountpoint ownership and credentials. Do not repurpose
a legacy ID for a preset that disables raw storage. Reapply and Start use
the same resolved settings that Home displays; name the offending option
if a real conflict remains.

Limit automatic plain-rover repair to the legacy ID above with M8T identity,
an enabled RTKLIB reference and the known old activation defaults. Also repair
the inconsistent M8T `rover-rtklib` + `SET_SPECIFIC` + chooser combination
left by the old migration, with an enabled RTKLIB reference: use specific,
changeable activation. Preserve locked selections. Do not infer this intent
from a display name, a mountpoint or a dormant RTKLIB reference alone.
Leave valid user-select and leave-current policies intact. Surface ambiguous
conflicts for editing and test migration twice for idempotence.

## Saving observations versus saving solutions

Keep byte-exact capture as the default. Existing/imported profiles and missing
new fields never opt into solution-only storage. Only an explicit, validated
M8T live RTKLIB-only route may use the new solution-only recording policy.
It is a recording-output choice, independent of Mock GPS, and not an extra
compact-export level. Reject incompatible combinations before USB or network
I/O. Show **No raw data · Cannot regenerate** in the selected setup and
session details. A copied set must retain this visible distinction.

- In raw mode append RX before advisory work, preserve corrections when used,
  keep TX separate and keep current durability, recovery and failure isolation.
  Never discard raw bytes because a solution exists.
- In solution-only mode read USB and NTRIP normally, with bounded in-memory
  delivery to the same decoders. Do not open, spool, mirror or subsequently
  delete receiver observations or correction input. Keep the existing separate
  app-command TX audit, not a second copy of either input. Never transmit
  downloaded corrections to the M8T in this route.
- Track bytes received and monotonic stream offsets independently of bytes
  saved. A file length of zero is not a USB stall or missing RTKLIB provenance.
  Retain service ownership, reconnect/re-init, alarms, progress and deliberate
  Stop behavior. Use the same session and invalidate stale candidates across
  reconnects. Never wait for Android location calls, Compose or RTKLIB on USB.
- Retain metadata, redacted diagnostic events and the requested solution files.
  Record the effective storage policy, output formats, source policy, drops,
  interruptions and actual files. Distinguish intentional omission from damage
  or a partial close in session discovery, recovery, ZIP, sharing and SAF.
  Disable operations needing absent inputs with the reason; never offer raw
  regeneration from the receiver NMEA track. Do not compact away unique files.

### The independent fallback track

For **M8T RTKLIB + Mock GPS (no raw)** save the receiver's own valid NAV-PVT
positions throughout the session as `receiver-solution.nmea`, using the
existing u-blox GGA exporter. This is a separate continuous reference, not
gap filling in an RTKLIB file. It starts with the first usable receiver fix,
not with a switch of the mock source. Do not require hardware NMEA output.
It must survive a missing RTKLIB solution, denied mock permission, disabling
the mock chip, and selection of **POS only** for RTKLIB. Never invent fixes
when NAV-PVT is invalid or absent. Indicate actual gaps and unavailable output.
Keep the non-mock solution-only preset RTKLIB-only by default. Raw profiles
retain their normal independent receiver export policy.

The resolved recording-output profile owns this track via its receiver NMEA
export flag, not the settings set's name, Mock GPS permission or live chip.
Copies inherit the flag. Changing mock enablement alone in either direction
never changes file selection. An explicit receiver export edit on an editable
copy applies to the next session. Show the effective outputs before Start.

For both mock presets, default to 1 Hz and **RTKLIB preferred**. Use fresh,
valid, attributable RTKLIB positions first, even if a receiver candidate is
also present; otherwise publish fresh M8T fixes. Switch back automatically.
If neither qualifies, publish nothing. Use the existing freshness, epoch,
ellipsoidal-height, reconnect and Android authorization rules. Do not silently
substitute AUTO_BEST (quality-ranked) or RTKLIB_ONLY. Preserve the existing
other source choices. Show the actual mock source separately from the RTKLIB
state. Screen, mock and file output are independent. Changing mock source
must never change the contents of either track.

If a requested writer or RTKLIB fails, report which output was lost and
retain all successful files. A live mock fix does not prove a file is being
written. Use RTKLIB as the main positioning engine in RTKLIB presets; a mock
fallback must not mask its loss. Preserve existing alarm settings and arming
rules. Waiting for the first fix, temporarily missing solutions, backpressure
or a recoverable USB/NTRIP outage never imply permanent writer failure.
Continue recovery. None of these changes relaxes raw-mode fatal storage rules.

### Recording failed, live positioning continues

In an active solution-only session a viable
path needs both a usable writer and a producer still able to recover within
this session. An open POS file does not count if RTKLIB has failed irreversibly.
As long as any path remains viable, continue recording with an explicit
degraded state for failed outputs, including if only receiver NMEA survives.

If every solution output has permanently failed, raise one recording-interruption
episode under the existing alarm settings. Do **not** stop the foreground
service or finalize the session because of this failure. Keep USB, NTRIP,
reconnection, monitoring, any functioning RTKLIB processing and enabled Mock
GPS running until deliberate Stop. Maintain the same source and freshness
rules. Detach failed outputs without blocking producers, buffering an unbounded
backlog or enabling raw storage. This is not a USB failure.

Show **Recording failed: no positions are being saved** on Home and in the
ongoing notification. Keep the actual live source and fix status separate.
Acknowledgement silences this episode, not the persistent failed state. Neither
a fresh fix nor a reconnect clears the failure or repeats the same alarm.
Keep Stop and session protections active. Only confirmed Stop ends this live
operation; cancelling or timing out the dialog changes nothing. Retain all
partial files and mark the recording incomplete. If final metadata cannot be
written, report that failure and never infer successful completion on reopen.
This exception does not bypass startup validation, unrelated fatal safety
conditions or raw-mode storage rules.

## One RTKLIB file preference

Advanced settings → RTKLIB output format: **NMEA only**, **POS only** or
**NMEA + POS** (default). Applies to all receivers, including UM980, for live,
forward, combined and screened regeneration. Remove per-profile controls and
runtime overrides. Snapshot the choice at Start or regeneration invocation;
edits take effect on the next job, not halfway through writing. Include the
preference in settings backup and transactional restore. Accept legacy profile
flags without letting them override the global preference. On upgrade or legacy
import without a global value, preserve an existing global choice, otherwise
default to both so no previously requested format is lost.

This controls RTKLIB files only. It never switches off a decoder, changes fix
selection, suppresses the receiver track or disables a requested GPX. A
regeneration uses the current preference, not the historical recording's.
Validate and publish only selected formats. Never overwrite or delete an
unselected prior result; identify what this run produced. Preserve transactional
replacement and rollback, including on cancellation and storage failure.
For screened UM980 GPX, use a temporary POS intermediate if necessary for
screening, do not publish either POS file in NMEA-only mode, and retain the
screening decisions and requested GPX. Apply empty-result retirement only to
outputs owned by this invocation. Clear temporary files on all exit paths.

## RC19 field findings and RC20 checks

The interrupted M8T recording contains 3,041 RTKLIB POS epochs: 1,878 float,
1,159 fixed and 4 DGPS. The missing dashboard fix did not mean the solver
had no solution. In an RC19 reproduction, a GPS-time timestamp interpreted as
UTC caused the screen to reject the RTKLIB fix while retaining receiver
accuracy. The separate mock path could still select RTKLIB. Correcting only
the timestamp restored the displayed fix. The following checks apply across
receiver types and storage policies wherever the affected path is active.

### RC20-1: One time scale at each boundary

Keep solver time and rover observation matching in their native time scales.
Convert GPST to UTC exactly once at the native solution boundary for UTC
consumers, using RTKLIB's leap-second conversion, not a constant subtraction.
Use that instant for dashboard selection, fix-loss evaluation, live GGA,
UTC status and exported UTC timestamps. Preserve monotonic receipt times,
mock observation identity and the already-correct mock UTC conversion.
Never widen freshness limits or substitute the phone clock to admit a fix.
Identify the time scale of POS output explicitly; preserve standard GPST
where specified. Do not shift existing UTC data or rewrite prior sessions.

**Check:** Replay generated epochs across UTC midnight and with two different
GPS-to-UTC offsets. At the incident date the offset is 18 seconds. Compare
screen, mock and files for the same observation, including forward, combined
and screened outputs. Verify stale, future and duplicate handling still works.

### RC20-2: One solution per displayed position

Update source, fix type, coordinates, time and Acc H/V together from the same
selected solution and epoch. Do not let NAV-PVT, GGA or BESTNAV overwrite
individual fields of an RTKLIB position, or vice versa. Clear unavailable
fields rather than retaining prior values. With no eligible fix, show no
current position or accuracy. Keep independent receiver, satellite, RTKLIB
engine and mock status visible; the mock source does not select the screen.

**Check:** Interleave distinct receiver and RTKLIB fixes, missing accuracy,
dropout, recovery and reconnect. Verify every displayed snapshot under
RTKLIB-only, receiver-only and automatic selection, including when mock
falls back but the screen must not. Check both fix labels and numeric values.

### RC20-3: Local horizontal and vertical uncertainty

For RTKLIB ECEF position covariance, reconstruct the full symmetric matrix
from `sol.qr` (XX, YY, ZZ, XY, YZ, ZX). Rotate it to east, north, up at this
fix's latitude and longitude before computing H = sqrt(EE + NN) and
V = sqrt(UU) in metres. These are estimates, not measured position errors.
Do not rotate local covariance twice or reinterpret receiver-reported accuracy.
Use consistent estimates wherever H/V are reported, including the dashboard,
status, solution exports and eligible mock fields. Preserve distinct POS
component semantics and Android validity rules. Never invent zero accuracy
or reuse the last estimate when covariance is absent or invalid.

**Check:** At latitude and longitude zero, diagonal ECEF variances of 4, 9
and 16 square metres give H = 5 m and V = 2 m. Also compare against an
independently rotated non-diagonal fixture away from the equator. Exercise
missing, non-finite and invalid variance inputs followed by a valid fix.

### RC20-4: Bound the buffered solution tail

After time alignment the interrupted POS and NMEA files ended about 19 and
13 seconds before the last raw observation. This does not establish how much
was lost to buffering. For each enabled live solution file, including the
independent receiver track, flush application buffers after 256 KiB or two
seconds from the first unflushed write, whichever comes first. Schedule the
deadline even if input falls silent. Serialize flushes with that file's writes
and final drain on Stop. Bound queues and isolate slow or failed destinations
from USB, raw flushing, the solver, mock publishing and other healthy outputs.
Report backlog, drops and failures separately. Apply the recording failure
rules above. This bounds application buffering on healthy storage, not OS or
SAF persistence after power loss; do not require a disk sync per fix.

**Check:** Use a controlled clock for both thresholds, idle input and Stop.
Block and fail individual writers. In raw and solution-only modes on private
storage and SAF, interrupt the app without Stop, reopen and compare the last
complete epochs with accepted writes and completed flushes. Preserve partial
files and incomplete status. Verify independent raw bytes and deadlines.

### RC20-5: Mock GPS compatibility without satellite extras

The P30 Pro report shows an Android system process failure while Huawei
location logging serialized a location bundle. It does not identify which
value or app caused it. Treat this as a compatibility precaution, not a
confirmed crash fix.

In Mock GPS settings offer **Omit satellite extras**. With no explicit choice,
default it on for Huawei Android 10 (API 29) and retain existing behavior
elsewhere. Persist a device-local override in either direction. Resolve it
outside the capture path and show when it will take effect (next mock start).
When on, pass no extras bundle, not even an empty one or alternative count
keys. Keep all supported standard location fields, source and rate rules,
and in-app satellite monitoring intact. When off, counts remain best effort.
No platform call or failure may block USB recording or RTKLIB.

**Check:** Inspect the submitted Android Location for both defaults, both
overrides, upgrade with no saved choice and restart. Compare standard fields
and in-app counts with identical fixes. Test a blocked or throwing sink.
Separately run the P30 Pro with extras omitted, M8T at 5 Hz, live RTKLIB,
corrections and Mock GPS for at least 30 minutes, including locked-screen
operation. Record mock cadence, system restarts, raw continuity and final
file tails. A successful run is device evidence, not proof of causation.

## Compact Home status (RC20-HOME)

The operator chose **A, Beside Mock GPS** in the [offline Home comparison](references/rc20-home-status.html)
(SHA-256 `1be34543c87cc55b4e8fda79733e21cef097b980fcef098e24f1c035bba47f2b`).
Use only the header strips in A as the visual reference, not the comparison
labels, controls or sizes outside them. Keep the launcher logo and full
**RtkCollector** name. B reclaimed width by removing the logo and was rejected.
Replace only the variable-width state badge **between Mock GPS and Menu**.
This is a non-actionable indicator, never another Start or Stop button.

| State and accessible name | Shape | Colour |
|---|---|---|
| USB receiver disconnected | Separated plug | Amber |
| Ready | Circled check | Green |
| Starting | Progress arc | Blue |
| Recording | Record dot inside a ring | Red |

Use the reference's light and dark colour pairs, 22 dp glyph in a fixed
32 dp square with 8 dp corners. Use distinct silhouettes, full accessibility
names and a tooltip. No visible status text in the strip. Changing state
alone must not shift the title, Mock GPS or Menu. Preserve the existing
precedence: Recording, then Starting, then idle USB presence. Ready does
not imply a position fix. Unplugging while recording must not suggest Stop;
keep disruption alarms and recording-failure messages independent and visible.
Do not open USB, request permission or change service behaviour for the icon.

The Huawei P30 Pro exposed an overlap between the old badge and app name.
Measure the available width after insets and reserve space for the full
title and controls. Only the workflow/profile subtitle may ellipsize. When
tight, use a labelled-for-accessibility Menu icon, then shorten Mock GPS to
Mock without losing Off/rate, pending or fixed state. If still too narrow,
put the action group on a second line rather than clipping or overlapping
the title. Keep touch targets distinct and all controls reachable. Apply
this to compact and rail layouts, not just one handset or screen width.

## Profile and workflow ordering (RC20-ORDER)

Make the same lists easy to navigate from Menu and Home without changing
what a profile does or which configuration will run. This replaces the
init-only proposal. Support **eleven independent display orders**:

| List | Display-order key |
|---|---|
| Settings sets | SETTINGS_SET |
| Init/shutdown profiles | COMMANDS |
| NTRIP correction casters | NTRIP_CASTER |
| Saved NTRIP mountpoints | NTRIP_MOUNTPOINT |
| NTRIP caster uploads | NTRIP_CASTER_UPLOAD |
| USB/baud profiles | USB_BAUD |
| Recording outputs | RECORDING_OUTPUTS |
| RTKLIB profiles | RTKLIB |
| Solution policies | SOLUTION_POLICY |
| Storage profiles | STORAGE |
| Workflows | WORKFLOW |

Offer reorder mode in Menu lists and the corresponding Home pickers,
including during recording. Use the same order wherever those choices are
displayed, including console, editor and base handoff pickers. Do not add
Home tiles for lists not already on Home. Preserve locked, disabled and
inapplicable selectors: their order can still be managed from Menu without
granting permission to change the selection. Built-ins can move but their
contents remain protected. Exclude the device filter, session history and
the distance-ranked [NTRIP discovery list](2026-12-27-ntrip-switching-design.md).
Only saved mountpoints participate, not temporary sources or cache entries.

### Interaction

Put a compact **up/down arrows** icon at top right with the accessible name
and tooltip **Reorder**. Keep Add and other normal controls distinct. Entering
reorder mode creates a draft, not a selection. Replace normal row actions
with a right-hand drag handle on each movable name row. Keep the name,
current-state marker and lock visible. Show **A-Z** and **Z-A** sort icons,
**Cancel** and **Save** in a reachable header. Use accessible labels, adequate
touch targets, edge auto-scroll, keyboard and accessibility move up/down
actions. Drag only by handle; the rest of the row still scrolls. Tapping or
dragging must never activate, edit, apply or switch anything in this mode.

Sort the draft once by displayed name, case-insensitively, without status
markers, badges or distances. Keep equal names in their prior relative
order in both directions. Sorting is not a permanent mode: the user can
immediately drag individual rows, then save that exact arrangement.
Cancel, Back or dismiss discards the draft. Save updates only that list's
display preference and returns to the list without selecting the moved row.

### Filtered slots and persistence

Pin **Off** first in the upload picker. Never sort or store it as a profile.
Other placeholders and out-of-filter active rows stay pinned, with
no handles. In a filtered view, drag and both sorts permute only slots of
visible, movable IDs in the full order. Example: `[M1, U1, M2, U2]` becomes
`[M2, U1, M1, U2]` after moving M2 above M1 under M8T. U1 and U2 keep their
exact slots. Apply the same rule to caster restrictions and workflow
eligibility. There is no separate order per filter or screen. Reject a
stale Save if the list, filter, eligible IDs or saved order changed while
editing. Reload rather than losing concurrent changes. Routine monitoring
and distance updates are not list changes.

Persist separate presentation-only lists of stable item IDs keyed by family.
Use workflow IDs for workflow rows, never translated names, list indices or
object references. Apply the permutation to a display copy only. Never sort
the underlying configuration arrays, workflow registry or backup profile
arrays. Their first entries can decide the default caster for a new
mountpoint, the USB permission fallback and the fallback settings set.
Selection, edits and callbacks must resolve by identity even after a reorder.

Start from existing display order when no preference exists. Validate that
a draft is a permutation of the eligible IDs. Save atomically, retaining
the last good order on failure. Preserve surviving IDs across renames,
restarts and built-in refreshes; drop removed IDs and append new or copied
items in deterministic original order. Include display orders explicitly
in transactional settings export/import. Legacy backups without these lists
must still load. Reject malformed or duplicate IDs before committing restore;
reconcile version differences without creating profiles from unknown IDs,
losing hidden items or transplanting an ID between families.

### Recording isolation

No reorder operation, including Save during recording, may issue a service
update, change a setup or selection revision, interfere with a pending live
switch, change the modified marker, reapply a set or change an active or
next-Start choice. Invalidate only the display order. Preserve validation,
locks, device and correction routing, fallback behaviour and the running
service snapshot. Do not enable settings import during recording.

## Alternatives and approval boundary

The operator chose filtered-slot reordering over switching to Any, explicit
destination labels over ambiguous workflow names, a single app preference
over per-profile overrides, and receiver fallback over suspending mock output
whenever RTKLIB is unavailable. The separate receiver file was chosen over
leaving the operator with only an unrecoverable RTKLIB gap. The operator chose
continued live positioning over automatic shutdown after loss of all solution
outputs so other apps can still use Mock GPS. Recording raw data
then deleting it is not equivalent to processing without storing it.

This design proposes the 1 Hz defaults, continuous receiver export in the
no-raw mock preset, migration defaults and failure handling above. Exact class
boundaries, accessible drag implementation and test fixture construction
are builder decisions. No new behavior is authorized by this draft.

Before implementation reconcile the formal contract and capability map,
especially ARCH-RAW-001..004, ARCH-CORR-001, ARCH-TX-001, ARCH-WRITER-001..003,
WF-ROVER-RTKLIB-001, WF-RTKLIB-001, WF-BUILTIN-SETTINGS-001,
WF-SETTINGS-OWNERSHIP-001, WF-SETTINGS-DEPENDENCY-001, WF-PROFILE-FILTER-001,
WF-SOLUTION-001,
RX-UBLOX-M8T-001, RX-UBLOX-RTKLIB-001, ANDROID-CAPTURE-001,
ANDROID-CONFIG-001, ANDROID-SERVICE-001, ANDROID-STORAGE-001,
ANDROID-ALARM-001/003/004/005, ANDROID-MOCK-001..004, ANDROID-STATE-002,
UI-STOP-001, UI-DEVICE-001, UI-DASH-001/002/004/005/006,
SESSION-FILES-001, SESSION-NMEA-001, SESSION-META-001, SESSION-RTKLIB-001,
SESSION-UM980-REPLAY-001, UI-SETUP-002/003/005/006/009, UI-PROFILE-001..003
and SEC-IMPORT-002/003/005.
Scope any raw exception explicitly; raw safety remains mandatory elsewhere.
Revise UI-DEVICE-001's literal idle badge text requirement for icon-only
presentation while retaining the presence, priority and refresh rules.
Update verification matrix, guidance and user docs; obtain required digest-bound
approvals separately. This design does not approve any test result or release.

## Acceptance evidence to collect

1. Exercise all five sets from selection through Start, including legacy,
   missing-mountpoint, contradictory-policy and incompatible-filter cases.
   Verify raw and RTCM bytes or their intentional absence, USB TX and metadata.
2. With distinct receiver and RTKLIB positions, interrupt and resume RTKLIB.
   Verify source switches, continuous independent GGA through the gap, no
   cross-contamination, stale-fix suppression, and no writes from mock callbacks.
   Repeat with denied/blocked mock calls, queue pressure, USB reconnect,
   writer failure, interrupted finalisation and loss of both sources. Exercise
   an irrecoverable engine with open files, one surviving writer versus none,
   and copies of both no-raw presets with mock enablement inverted.
   Fail the last writer while RTKLIB still produces positions: verify live
   mock delivery, persistent failure across acknowledgement, Activity recreation
   and reconnect, no repeated alarm for that episode, and no new raw files.
   Cancel Stop, then confirm Stop and verify partial files and incomplete
   status after reopening. Repeat a fatal raw-storage fault in raw mode and
   verify it still stops recording.
3. Check all three preferences on M8T and UM980 live and replay; test screened
   UM980 GPX, output rollback and unselected-file hashes. Verify no-raw sessions
   cannot regenerate, remain shareable and survive reopening without fake files.
4. RC20-ORDER: exercise every family and workflows through Menu and each
   corresponding Home picker. Verify shared order, isolated families, both
   case-insensitive stable sorts followed by drag, handle-only moves, edge
   scrolling, keyboard/accessibility, Cancel/Back, stale drafts, pinned Off,
   filtered and out-of-filter rows, built-in protection, restart, new and
   removed IDs and legacy/current/invalid backup round trips. Check saved
   mountpoint order is independent of distance-ranked discovery.
   Move each original first item to the end and compare canonical arrays,
   default caster, USB permission target, fallback settings, locks and
   resolved next Start before and after. During active capture and a pending
   source change, assert no reorder-induced service calls or revisions,
   no USB request/re-init, NTRIP reconnect, RTKLIB restart or mock change,
   unchanged active configuration and uninterrupted byte-exact recording.
5. Record a separate result for each RC20-1 through RC20-5 check above.
   Keep the P30 Pro run distinct from automated mock tests. Neither a
   successful mock call nor a decreasing Acc H/V proves the displayed fix
   or the saved track is correct.
6. RC20-HOME: compare native Android header captures against A at 320, 360
   and 412 dp in both themes. Include normal and enlarged text up to 150%,
   long profiles and Mock GPS off, 1 Hz, 10 Hz, fixed and pending. Assert
   the full title is visible, element and touch bounds do not overlap and
   status changes do not move adjacent controls. Check the four accessible
   names, USB attach/detach, setup change, resume and ongoing recording
   during unplug. Recheck the reported overlap on a P30 Pro at the device's
   actual display and font settings. Browser simulations do not prove this.
7. Run repository gates and clean-host CI with generated fixtures. Separately
   field-test M8T USB with a real RTCM3 mountpoint, mock permission changes
   and reconnect, and confirm UM980 raw recording remains byte-exact. Keep
   private recordings out of CI; report unexecuted device checks as such.
