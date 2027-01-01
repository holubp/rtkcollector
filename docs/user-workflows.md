# User Workflows

## Starting And Stopping Safely

After **Start**, the app shows **Starting** while it opens the receiver and
storage and sends the selected profile. The controls remain responsive during
this preparation. **Stop** also cancels preparation; it does not leave a delayed
startup running in the background.

If a receiver or storage operation is slow to finish, the app remains
**Stopping** until it can safely release the session files. Wait for completion
before starting another recording. Existing files are preserved, and genuine
storage failures are reported. Deliberate Stop flushes accepted receiver bytes;
force-stopping the app, power loss or Android killing the process can still lose
bytes still in the receiver, USB, operating system or storage provider. A
completed raw append does not wait in an app buffer. A shutdown script that
takes longer than ten seconds is reported and no further commands are started.
Minimal logs retain startup stages and failure details without
requiring Verbose or Debug logging.

After a disconnect, reconnect the same receiver. If several identical USB
receivers are attached, the app uses the original serial number when available.
If it cannot identify the receiver, disconnect the others and grant access.
Without a serial number the app can distinguish attachments, not physical units.

RtkCollector V1 is an Android companion for external USB GNSS receivers. It
records the receiver byte stream, routes NTRIP corrections, helps configure
receiver-side rover/base workflows and keeps separate session files for later
inspection or post-processing.

It is not a phone-GNSS app and it is not a GIS app: there are no maps,
shapefiles, feature forms or survey-cartography project tools.

## Receiver Focus

The app is currently designed and tested around two receiver families:

- **Unicore UM980 / N4**: the main target for in-device RTK, PPP-aware rover
  monitoring, temporary-base preparation and fixed-base operation.
- **u-blox M8T**: the main target for raw/timing recording and RTKLIB or
  external post-processing workflows.

u-blox M8P and ZED-F9P-class receivers may work in similar USB recording,
NTRIP-to-receiver and raw-message modes if their profiles are configured
correctly. Precise positioning on those devices is not currently supported or
field-tested by the author because the author does not have access to those
devices. Treat them as experimental until somebody validates device-specific
profiles and field behaviour.

## First-Use Overview

RtkCollector is easiest to understand as three workflows.

### 1. Plain Rover

Use plain rover recording when you only want to capture what the receiver
outputs. It records the receiver stream without an upstream correction source
and does not open an NTRIP download or upload connection.

1. Connect the receiver by USB.
2. Select a receiver command profile.
3. Press Start.
4. Let the app record in the foreground service.
5. Press Stop and share or inspect the session.

This creates a session folder with `receiver-rx.raw` as the authoritative raw
receiver stream. Parser, dashboard or monitor failures must not stop that raw
recording while USB and storage still work.

### 2. Rover With NTRIP

Use rover with NTRIP when Android should act as the NTRIP client. This
downloads corrections from a caster and sends those correction bytes to the
receiver. It is separate from NTRIP source upload, which is only for base RTCM
publication.

1. Select a rover workflow and receiver profile.
2. Select or create an NTRIP caster profile.
3. Select or type the mountpoint.
4. Store credentials in the app. Passwords are not written to `session.json`.
5. Press Start.

The app records the receiver stream, records the incoming correction stream and
forwards RTCM corrections to the receiver. On UM980, the receiver computes its
own RTK solution; the app monitors that receiver-reported solution rather than
pretending to solve it on the phone.

#### Set up EUREF-IP

**You need your own account.** The example is for receiving corrections
on a rover, not for publishing a base. It supplies no password or station.

1. Open [BKG's registration form](https://register.rtcm-ntrip.org/cgi-bin/registration.cgi?mod=register).
   Verify your email with the code BKG sends, complete the requested details
   and apply for access. Wait for authorization. Use the NTRIP username and
   password you registered, not your Google account or the email code.
2. In RtkCollector open **Menu > Corrections > NTRIP casters > Add**.
   Tap **Use EUREF-IP example** before entering anything. This fills in
   `euref-ip.net`, port `443` and **TLS**. Leave TLS enabled. If the
   button is missing, use a new blank download caster, not **NTRIP caster
   upload** or an existing account.
3. Enter **Username** and **Password** and tap **Save**. Reopen the saved
   caster and tap **Refresh mountpoints from caster**. A mountpoint is the
   name of one stream. See the [EUREF-IP server's station map and stream
   table](https://euref-ip.net/home) to find a nearby RTCM3 station that
   supports your receiver's signals.
4. Open **Menu > Corrections > NTRIP mountpoints > Add**. Give the
   profile a name, choose **EUREF-IP** under **Caster profile**, select
   the stream under **Mountpoint**, then **Save**. Send a GGA position
   only if your chosen service requires it.
5. On the main screen select your rover with NTRIP setup and the saved
   mountpoint. Tap **Start** and check that incoming correction bytes
   increase. A list of streams alone does not confirm access to a stream.

If authentication fails, check authorization and re-enter your NTRIP
credentials in the caster profile before retrying. Do not send passwords
in a support request or distribute a settings backup containing passwords.

### 3. Temporary Or Fixed Base

Use base workflows when you want a local base near the rover.

For a **temporary base**, place a stationary receiver in a good open-sky
location and record enough data to determine its coordinate later. That
coordinate may come from RTK against another base, PPP/static processing,
receiver PPP where available, or lower-grade fallback averaging. If you average
the temporary-base position in the app, you may continue averaging after
changing upstream NTRIP caster or mountpoint, provided the local receiver has
not moved and the fix type remains valid.

For a **fixed base**, start only after you have accepted or imported a known
coordinate. The fixed-base command profile configures the receiver with that
coordinate. For UM980/N4, the generated `MODE BASE` command uses MSL altitude,
not ellipsoidal height. A fixed base can publish receiver-created RTCM
corrections through an NTRIP source-upload profile. Upload failure must be shown
in monitoring, but it must not stop local receiver recording. A common field
pattern is:

1. Determine or import the base coordinate.
2. Start the fixed-base workflow with RTCM output enabled.
3. Upload base RTCM to a caster such as rtk2go.
4. Configure the rover workflow to connect to that rtk2go mountpoint.
5. Keep both base and rover sessions recorded for traceability.

Base coordinates matter. A wrong base coordinate can produce a precise-looking
but wrong rover position, so record method, uncertainty, antenna height,
reference point, datum/frame and source session whenever possible.

The app ships with focused protected UM980 settings sets: plain rover, rover
with NTRIP, temporary base and fixed base. NTRIP source upload is off by
default, and every rover settings set has no source-upload profile selected.
The built-in `UM980 rover + NTRIP` set deliberately has no predefined
mountpoint: select or type one before Start. The app does not silently reuse the
last active mountpoint. Copy that built-in when you want a named editable set
with a predefined mountpoint. The Home dashboard `Upload` selector has an
explicit `Off` row; choose a source-upload profile only for base workflows that
should publish RTCM.

The Home `Active setup` area contains seven configuration selectors plus a
`Sessions` shortcut. All eight buttons fold together. In the two-column
layout, `Storage` and `Sessions` share the final row. `Sessions` opens
`Recent sessions and sharing`. The app remembers the folding choice. It
expands the section automatically when the selected workflow has an incomplete
setup, such as a missing required NTRIP mountpoint or storage folder, or an
enabled upload that is unavailable for the selected workflow. After the issue
is fixed, the section returns to the user's remembered expanded or folded
state.

## Screenshots To Capture

The user guide and Play listing would benefit from these screenshots:

1. Home screen before recording, showing Device, Settings, Workflow,
   Mountpoint, Profiles, Upload, Storage and Sessions actions.
2. USB permission/device selection flow.
3. Plain rover recording in progress, with Position/Fix/Files cards visible.
4. Rover with NTRIP recording in progress, with NTRIP state and correction byte
   counts visible.
5. Init/shutdown profile selector showing built-in UM980 and M8T profiles.
6. Command profile detail screen in read-only built-in mode.
7. Satellite monitor card during recording with a telemetry-capable profile.
8. Session list with completed recordings.
9. Share/export dialog for a completed session.
10. Fixed-base or caster-upload setup screen, if that workflow is visually ready
    enough for publication.

## Experimental V1 Android UI

The Android UI lets the user choose a workflow and receiver profile. The derived
workflow details and expected recording artifacts are shown before validation.
The Home screen uses a Compose dashboard that shows the effective session
configuration and live telemetry in compact cards: Position, Fix, NTRIP and
Files. When a caster-upload profile is enabled for the active workflow, a
compact `Caster upload` card is also shown. Detailed profile editing is reached
from Menu.
The dashboard configuration tiles are intentionally lean selectors: Workflow
selects the active workflow, Settings selects the active settings set, Device
filters profile selectors to `Any`, `UM980` or `u-blox M8T`, Mountpoint selects
the active NTRIP mountpoint profile, Profiles selects the active
init/shutdown profile, Upload selects `Off` or a configured NTRIP source-upload
profile for base workflows, and Storage selects a storage location profile. For
rover workflows, Upload is shown as not needed and is not a warning. Full
profile creation and editing belongs in Menu. If a settings set name is followed
by `+`, active selections differ from the applied settings set; use Re-apply in
Menu to restore its starting selections. This does not edit shared profiles or
reset layout, theme or the Device filter.
When a settings set fixes an option, its Home selector is greyed out and
marked with a lock symbol. The value shown there is the value used when recording starts;
Start does not silently restore an older workflow choice. Copy an immutable
settings set, or edit an editable one, to change its fixed values. The same
rule applies to a fixed base-coordinate selection in the Base coordinates list.
A caster restriction does not fix the mountpoint: the Home Mountpoint selector
stays available, but lists only profiles belonging to the restricted caster.
To choose a source from another caster, change the restriction in the settings
set. A mountpoint always uses its own caster profile unchanged; the app never
substitutes another endpoint or account with a similar mountpoint name.

### Selections And Shared Profiles

A profile owns its settings. For example, a caster profile owns its host, port,
account and transport; a mountpoint profile names that caster and the stream.
A settings set chooses complete profiles and decides which selections can
change. It does not replace individual fields inside those profiles.

The selection policies are:

- Default/changeable: start with the set's default, then keep your replacement
  selection until you change or reset it.
- Fixed: the selection has a lock symbol and cannot be changed from Home or an
  active selector in Menu.
- Choose once/remember: choose a profile once; the choice survives restart and
  a failed Start until you change or reset it.
- Ask every time: choose for this recording; stop, failed Start or process
restart clears the choice for the next recording.

An accepted live source or Mock GPS choice under Ask every time also belongs to
the current recording and clears when it stops. A separate choice prepared for
the next recording is retained, even if it selects the same profile.

An option that the workflow does not use does not demand a selection. Upload
`Off` is deliberate and is different from an enabled upload missing a profile.
Upload locking covers both the enabled state and the selected upload profile.
Selecting a solution source for Mock GPS does not itself enable publishing;
the recording-output profile controls publishing and its rate.

A lock fixes the selected profile's identity, not a private historical copy of
its contents. Editing a shared user profile identifies the affected settings
sets. After confirmation, idle Home shows what the next Start will use. Built-in
profiles remain read-only: copy one to customize it. Editing a shared coordinate
does not update `MODE BASE`; a mismatch must be repaired explicitly before Start.

Re-apply clears remembered choices for the current set, including choose-once
choices. Its workflow follows the set's activation rule; `Leave current workflow
unchanged` deliberately retains the current workflow. Other sets keep their
choices. A running recording keeps its service-owned configuration: profile
edits and re-application never silently change its receiver commands or outputs.

Typed mountpoints and quick Mock GPS changes use complete derived user profiles,
not hidden field replacements. Fixed selections still apply. Live source/mock
changes show pending state until the service acknowledges them; failed changes
can be retried or discarded. A saved profile is not proof that it is active or
that its caster connection succeeded. Local receiver recording stays independent.

It also provides the experimental real-recording controls:

- USB device refresh and Android USB permission request;
- command profiles for reusable init and shutdown scripts;
- USB/baud profiles for profile baud, post-profile serial baud and optional
  remembered USB identity;
- NTRIP caster and mountpoint profiles, including typed mountpoint entry and
  stored Keystore-backed passwords;
- NTRIP caster-upload profiles for base workflows that publish receiver-created
  RTCM to an external caster;
- recording policies for derived NMEA/JSONL exports, NTRIP correction input,
  optional remote-base raw observations where a source supports them, and an
  optional Android mock-location publisher (described below);
- dedicated caster upload monitoring in the home dashboard and full upload monitor;
- selectable PPP-to-GGA quality mapping for generated NMEA, defaulting to `2`
  with `5` and `9` available for compatibility with downstream consumers;
- storage profiles, with app-private storage as the default and Android SAF
  folder selection for user-visible session folders;
- manual fixed-base coordinates or pasted/imported `base-position.json`;
- foreground-service start/stop;
- live receiver RX, app TX to receiver, correction input and NTRIP state counters.

Command-profile editing keeps three phases separate: `Pre-baud init script`
runs before the serial baud change, `Post-baud runtime script` runs afterward,
and `Shutdown script` runs when stopping. Imported initialization commands remain
in their original phase; changing a profile name does not delete those commands.

The Position card is also an action surface. Tapping the displayed coordinate
opens copy choices for `geo:lat,lon`, `lat,lon`, `lat` and `lon`. In base
workflows, compact `Base` and `Avg` controls may appear next to the coordinate.
`Avg` starts a live coordinate and ellipsoidal-height average for the current
stationary receiver, and also preserves MSL altitude when the receiver reports
it. The average may continue while you switch between NTRIP
caster or mountpoint profiles, so the same temporary base can be compared
against several external bases. Averaging is valid only while the interpreted
fix type remains unchanged and the receiver continues reporting ellipsoidal
height. If the fix changes, the session changes, recording stops, or required
ellipsoidal height disappears, averaging stops and the app reports the reason.
This live average is field guidance, not a replacement for PPP/static RTK or an
accepted `base-position.json`.

`Base` starts the handoff from temporary-base coordinate determination to
fixed-base operation. If both an averaged coordinate and a current coordinate
are available, the app first asks which one to use. It then asks which
fixed-base settings set should be used as the target or template; only
fixed-base settings sets whose receiver command profile already contains
`MODE BASE` are offered. The selected settings set is normally a base/RTCM
output set, not the temporary-base RTK set that was used to determine the
coordinate. Built-in or otherwise immutable settings sets are derived into a
new timestamped settings set; editable settings sets can be updated in place.
The final confirmation shows exactly what will happen. Pressing Cancel before
the final confirmation leaves existing settings sets and command profiles
unchanged. Pressing OK stops any active recording before publishing the accepted
coordinate and the selected MSL altitude in the `MODE BASE` line, then switches to
Fixed base. Any choices required by the resulting settings set remain visible
before Start. Re-apply keeps the saved command and coordinate defaults, but
Choose-once and Ask policies still reset their selections as described above.
Upload is not enabled
automatically; choose it explicitly if this base should publish RTCM. For
UM980/N4, the generated `MODE BASE` command uses MSL altitude. Ellipsoidal
height and geoid separation remain recorded metadata for review, dashboard
display and mock-location semantics.

The Files card shows the active session location and recorded byte counts. Open
recent sessions from the Home `Sessions` shortcut, or from Menu > Sessions >
`Recent sessions and sharing`. It lists recordings in the configured app-private
storage with latest sessions first and separates the current session, completed
recordings and archived recordings. Active recordings cannot be shared,
archived, restored or deleted from this screen.

Android mock-location output is a recording-scoped option. When enabled, the
foreground recording service publishes the current best fresh RtkCollector
solution to Android's mock GPS provider. The app must be selected as the mock
location app in Android Developer options. Mock-provider failure degrades only
mock output; raw receiver recording continues. RtkCollector publishes latitude,
longitude, ellipsoidal height, horizontal accuracy, fix time and elapsed
realtime to Android's mock GPS provider. On Android versions whose public
`Location` API supports them, RtkCollector also publishes vertical accuracy and
MSL altitude when these are available from the selected best solution.
Satellite counts are attached as best-effort extras under common aliases, but
Android's public mock-location API does not allow an ordinary app to inject
full GNSS satellite status or satellite sky positions for other apps. The Fix
card shows compact mock-provider monitoring when mock output is enabled,
including publish state, effective publish rate, the millisecond interval
between the last two successful mock updates and the age of the selected
solution. The Home screen also has a compact Mock GPS icon next to the
recording-state icon. It shows `OFF` or the selected rate. Tapping it selects `Off` or a
fixed publish rate of `1 Hz`, `2 Hz`, `5 Hz` or `10 Hz`. The default is `Off`
unless the selected recording-output profile enables mock publishing; enabled
profiles default to `1 Hz` unless another supported rate is selected. This
monitor reports RtkCollector's publishing cadence; downstream apps may still
apply their own display smoothing or throttling.

The chip shows the accepted requested rate, an upper bound rather than a way to
increase the receiver's fix rate. The Fix card measures successful calls to
Android, not delivery to other apps; its age belongs to the mock source and its
interval appears only after two current successful publications. Auto Best and
RTKLIB-only policies can use a fresh RTKLIB solution even without a receiver
navigation fix. After USB loss or uncertain provenance, publishing waits for
fresh observations. Other apps may continue displaying a cached last-known fix.

Permission and provider failures do not stop recording. Restore RtkCollector as
the mock location app in Developer options when permission is required. Cleanup
may remain pending even when the chip is Off. **Retry cleanup** retries a known
registration without enabling GPS. **Reset mock GPS** is offered only for
uncertain ownership and requires confirmation because it may remove another
app's test GPS provider; Cancel leaves it untouched. Neither action stops
recording, and a reset while idle or Off does not start it.

Open **Sessions** and tick the recordings you want. Only the live session
shows **Recording**. **Stopped** means a stop was recorded. **Incomplete**
means there is no reliable finalization record; **Close failed** means a
writer did not close cleanly. Keep the originals and share a ZIP for
inspection before trying recovery or deletion.

**Share ZIP**, **Share NMEA** and **Delete** are always in the first
group. Delete still asks for confirmation. Expand **Other operations**
for group selection, regeneration, export recovery, archive and restore.
Scroll within the screen for more actions or recordings.
Sharing the full recording creates one temporary ZIP per selected session,
sends those ZIPs through the Android share sheet and leaves the original session
folders untouched. Users can also share the derived NMEA solution export
directly when any NMEA solution file exists for the selected session. The share
dialog offers only non-empty files that are already present: receiver solution
NMEA, RTKLIB real-time NMEA, and any RTKLIB postprocessed NMEA that the user has
generated earlier. Direct NMEA sharing creates temporary `.nmea` files in app
cache, sends those files through the Android share sheet and does not modify
the session folder. The same session list also offers an explicit `Regenerate
NMEA` action for stopped sessions; it regenerates only
`receiver-solution.nmea` from `receiver-rx.raw` using the receiver's in-device
solution and the currently selected PPP-to-GGA mapping, leaving
raw/correction/TX and RTKLIB artifacts unchanged.

Use **Other operations > Regenerate RTKLIB** for a stopped session in
app-private storage (restore an archive first). The progress area shows
the current session number and processing step. A moving bar means the
step has no known total. The percentage tracks the observation time span
of the **current pass**, not time remaining. It restarts for each direction
and output (POS and NMEA). Wait for screening and saving to finish before
sharing. Forward and Forward + backward both need raw rover
measurements, overlapping recorded RTCM base observations, a base position
and satellite ephemerides. A good position on the live screen is not enough:
NMEA and BESTNAV report results, not the measurements needed to recompute them.

For UM980, check that the recording profile actually emitted binary OBSVMB
or OBSVMCMPB. For u-blox, check for RXM-RAWX. Include navigation messages
in the recording, especially if your caster does not supply ephemerides.
If an older build reported no observations for a recording with OBSVMCMPB,
retry the original session with the updated decoder. You do not need to
change its recorded bytes. If observations are present but no positions are
produced, changing direction cannot replace missing navigation or base data.

**For a conservative UM980 track**, select stopped rover recordings, then
choose **Regenerate RTKLIB > UM980 3F + screened GPX**. This option uses
three frequencies, GPS, Galileo and BeiDou in both directions. It does not
change the saved profile or overwrite results from the other two modes.
The improved file decoder also applies when you rerun either older mode:
it can recover valid observations after a damaged frame. This does not
alter the live receiver or the recording. The new option requires a cleanly
stopped session; the older modes remain available for recovery.

With Standard or Essential storage you can run this directly on the
session folder. Leave `recorded-exports.zip` and the correction digest
in place. You do not need to use **Restore exports** before replay.

Use **Share ZIP** and open `rtklib-um980-3f-screened.gpx`. The app checks
both fixed and float positions against a simultaneous UM980 fix or DGPS
position. It keeps the RTKLIB coordinates, labels the points FIX or FLOAT
and leaves gaps instead of connecting questionable points. Agreement is
not proof of accuracy. A weak signal or missing BESTNAVB history can
leave no supported points. In that case there is no GPX, even if an older
run created one. See `rtklib-um980-3f-decisions.csv` in the ZIP for reasons.
The full POS and **Share NMEA** output are **unfiltered**, including points
that did not pass the checks.

Old temporary share ZIPs and NMEA files are cleaned up on later share attempts,
and newly shared temporary files are scheduled for delayed best-effort cleanup
because Android does not expose a reliable signal that the receiving app has
finished reading them. Archiving is a different operation: it creates a permanent
maximum-compression ZIP in session storage, verifies that the ZIP contains
session artifacts, then removes the original folder. Archived recordings are
marked in the list. Restore extracts an archive back to a session folder,
verifies the restored artifacts and removes the archive ZIP only after a
successful restore. Delete requires confirmation and can remove selected
completed folders or archive ZIPs.

Filesystem-backed app-private storage and SAF document-tree storage should offer
the same session-management workflow where Android's document provider supports
the required operations: browse sessions, share temporary ZIPs, share generated
NMEA, regenerate receiver NMEA, archive, restore and delete completed
recordings. SAF operations are stream-based and provider-dependent; failures
must be reported without mutating `receiver-rx.raw`. Start/Stop and Menu are
intended to stay outside scrollable content so they remain reachable in portrait
and landscape layouts.

The session screen delegates postprocessing to RTKLIB. It does not show
maps, load shapefiles, provide GIS editing or collect field features.

Receiver startup commands are represented as:

1. init sequence;
2. exactly one mode-specific sequence: rover, base-calibration or fixed-base.

Replay/test sessions use an empty receiver command plan. Shutdown commands are
optional and usually empty. They are modelled as a separate post-stop phase so
later receiver TX bytes can be logged without modifying the authoritative
receiver RX stream.

Runtime correction bytes are not command scripts. When implemented, they must
share the receiver TX path and be recorded separately from receiver RX.

Built-in init/shutdown command profiles open in view-only mode. Copy a built-in
profile before editing it. Multiline command fields use a native Android text
editor so hardware-keyboard arrows and modifier combinations navigate inside the
field; Tab and Shift+Tab move between fields and restore each field's cursor
position where possible. Editable one-line profile and settings fields use the
same native-editor behaviour for hardware arrow keys and Tab traversal.
Command profiles also declare whether they provide satellite telemetry for the
monitoring card. Use telemetry-capable built-ins, such as the UM980 and M8T
profiles, when satellite monitoring is required; copied user profiles should
keep the same telemetry setting only when their commands still enable the
documented receiver messages.

The current satellite-frequency monitor shows visible and used counts from the
available receiver, RTCM and RTKLIB telemetry. Its compact blue rover and yellow
base bars keep gaps between the satellite boxes. On narrow cards, the individual
box outlines disappear so they do not cover the colors. Wider bars retain their
outlines; frequency groups wrap into fewer columns if needed, including with
larger text. These layout adjustments do not change the visible/used counts.
Investigation of why some reported GLONASS L3, Galileo L6 and BeiDou L5/L7
signals remain visible but
not used is postponed until matching base and rover recordings are available.

While a real session is active, the foreground service owns capture. The
Activity only sends start/stop requests and observes service state.
During recording, only NTRIP mountpoint/caster updates are intended to apply
live. Workflow, receiver-command and storage profile switches are next-session
configuration changes and should be made after stopping the active recording.

Settings-set export must keep passwords redacted by default. Plaintext NTRIP
password export is allowed only through an explicit user option because exported
files are ordinary user-visible data.

## Experimental UM980 Recording

Use this only as an early field test path.

Recommended first test flow:

1. Connect the UM980/N4 through the known USB serial bridge.
2. Refresh USB devices and request Android USB permission.
3. Leave profile baud and serial baud at `230400` for the first capture.
4. Review the init and mode commands. The default profile is runtime-only and
   does not include `SAVECONFIG`.
5. Start recording without NTRIP and confirm `receiver-rx.raw` grows.
6. Stop recording and check the session folder path shown by the UI.
7. Repeat with NTRIP only after passive capture is stable.

If a receiver is connected but Android USB permission is missing, pressing Start
requests permission and does not create a recording session. Approve the Android
permission dialog, then press Start again. If Android reports permission granted
but the receiver cannot be opened, reconnect the receiver, close other serial
apps and retry USB access.

The built-in UM980 command profile `UM980 multi-Hz binary RTK+PPP` is the
recommended default. Built-in profiles are app-distributed, read-only in the UI
and synced on app update; copy one before editing it. This profile sends
binary receiver-solution, raw-observation, DOP, ephemeris and ionosphere/time
logs while avoiding high-rate NMEA chatter:

For UM980 continuous output logs, use only receiver-supported frequencies:
1, 2, 5, 10, 20 or 50 Hz. In command syntax this means periods such as `1`,
`0.5`, `0.2`, `0.1`, `0.05` or `0.02`. RtkCollector checks this when recording
starts and warns before starting if a continuous output uses an unsupported
period such as `0.25`.
The built-in binary profiles keep `OBSVMCMPB` at `0.5` seconds, or 2 Hz, so the
20 Hz `BESTNAVB` solution stream remains reliable.

Both binary and both ASCII UM980 rover profiles use `CONFIG RTK RELIABILITY 3 3`.
This raises the ADR reliability threshold from 1 to 3. The primary RTK
threshold stays at 3. To keep the previous setting, use a separately named
copy with `CONFIG RTK RELIABILITY 3 1`.

```text
UNLOG COM1
MODE ROVER SURVEY
CONFIG MMP ENABLE
CONFIG RTK TIMEOUT 120
CONFIG RTK RELIABILITY 3 3
CONFIG PPP ENABLE E6-HAS
CONFIG PPP DATUM WGS84
CONFIG PPP TIMEOUT 120
CONFIG PPP CONVERGE 15 30
VERSIONB
BESTNAVB COM1 0.05
ADRNAVB COM1 1
PPPNAVB COM1 1
RTKSTATUSB COM1 1
RTCMSTATUSB COM1 ONCHANGED
OBSVMCMPB COM1 0.5
STADOPB COM1 1
GPSEPHB COM1 300
GLOEPHB COM1 300
GALEPHB COM1 300
BDSEPHB COM1 300
BD3EPHB COM1 300
QZSSEPHB COM1 300
GPSIONB ONCHANGED
BDSIONB ONCHANGED
BD3IONB ONCHANGED
GALIONB ONCHANGED
GPSUTCB ONCHANGED
BDSUTCB ONCHANGED
BD3UTCB ONCHANGED
GALUTCB ONCHANGED
```

The built-in profile `UM980 multi-Hz ASCII RTK+PPP` is available for lower-risk
ASCII/PPP-oriented testing:

```text
CONFIG PPP ENABLE E6-HAS
CONFIG PPP DATUM WGS84
CONFIG PPP TIMEOUT 120
CONFIG PPP CONVERGE 15 30

MODE ROVER SURVEY
CONFIG RTK TIMEOUT 120
CONFIG RTK RELIABILITY 3 3

GNGGA 0.05
GNRMC 0.05
GNGST 0.05
GNGSV 1
GNGSA 1
GPGLL 1
GPGNS 1
GPGRS 30
PPPNAVA 1
ADRNAVA 1
RTKSTATUSA 1
RTCMSTATUSA ONCHANGED

TROPINFOA ONCHANGED
GPSIONB ONCHANGED
```

Additional built-ins include `UM980 1 Hz ASCII RTK+PPP` and `UM980 base config`.
They are also read-only and copyable. Fixed-base setup from the Position card
does not silently change built-ins. It offers a clear choice: choose a
`MODE BASE` profile to derive a new fixed-base profile from, or choose an
editable `MODE BASE` profile whose `MODE BASE` line should be overwritten.
Other lines in the chosen profile, including RTCM output messages, are left
unchanged. The generated UM980 command is
`MODE BASE <lat> <lon> <msl-altitude>`. Ellipsoidal height is not substituted
for the UM980 altitude field unless the coordinate source explicitly provides a
safe conversion. User changes to copied command scripts should remain
conservative and source-backed.

The normal recording start path sends runtime UM980 commands only. It does not
write receiver non-volatile memory. Persistent writes are explicit warned
maintenance actions:

- Menu > Init/shutdown scripts > Edit > Write init config persistently to device:
  sends the visible Init script, then `SAVECONFIG`, and requires the receiver's
  `response: OK` acknowledgement.
- Menu > USB device and baud > Edit > Write target baud persistently to device:
  sends `CONFIG COM1 <target baud>`, switches the host to the target baud when
  needed, verifies receiver communication, sends `CONFIG COM2 <target baud>`,
  `CONFIG COM3 <target baud>` and `SAVECONFIG`, and requires the receiver's
  `response: OK` acknowledgement for `SAVECONFIG`.

If recording is active, persistent writes use the foreground recording service's
existing receiver connection and are recorded in `tx-to-receiver.raw`. If
recording is not active, RtkCollector opens the selected USB receiver at the
USB/baud profile's initial receiver baud, verifies communication with the
receiver, and only then sends persistent commands. Normal recording startup and
shutdown never append `SAVECONFIG` automatically.

## Receiver Presence and Firmware

On Home, **DEV DISCN** means no matching USB serial receiver is visible.
Check the cable, power and USB/baud profile. **READY** means a matching
interface is present, not that the receiver has a fix or that the baud is
right. While recording, use the USB warnings and alarms to check interruptions.

1. Stop recording and connect just the receiver you want to check. Select
   the matching init/shutdown and USB/baud profiles.
2. Open **Menu > Developer tools > Firmware**. For a USB adapter confirm
   the receiver family: an adapter alone cannot identify the attached receiver.
   Native u-blox USB needs no baud selection. Other non-FTDI bridges use
   their existing speed. For FTDI, pick the current host speed:
   typically 921600 for a UM980 still powered after a high-rate recording
   or 230400 if it restarted at that initial rate. Use your actual profile.
3. Tap **Get firmware version**. Grant USB permission if prompted and tap
   again. Read the model and version below the button. No Internet is needed.
   The query uses VERSIONA for UM980 and UBX-MON-VER for u-blox M8T, M8P
   and F9P. A u-blox receiver may report only its software version. Generic
   NMEA/RTCM profiles have no supported query. A timeout does not change
   receiver settings: check the baud and that the port accepts that protocol.
4. For a confirmed UM980, **Check firmware archive** requests the public
   [UM980 listing](https://github.com/AlksSAV/gnss-firmware/tree/main/Firmware/Unicore/um980)
   from GitHub. It compares build numbers in the same release series only.
   A newer third-party listing does not establish compatibility. Confirm the
   correct image with your supplier and use UPrecise outside RtkCollector
   for any upgrade. RtkCollector does not download or flash firmware.
   When a newer build is listed for the connected receiver, the Home warning
   area also shows it. Dismiss it for this connection, or suppress the warning
   for that installed firmware version. The warning does not check the
   archive or query the receiver on its own.

## Device Console

The Device console is an idle-only manual receiver console. It is available
from Menu > Device console and is disabled while recording is active.

Use it for short diagnostics or maintenance commands:

1. Stop recording.
2. Open Menu > Device console.
3. Check the USB/baud profile and **Host baud**. The console starts with the
   active setup's target speed. For example, after a 230400 to 921600 recording
   use 921600 if the receiver is still powered. If the receiver has restarted at
   230400, select the initial speed instead. Disconnect before changing speed.
4. Tap Connect. This sets the host speed, without sending receiver commands.
5. Select the line ending, normally CRLF.
6. Type an ASCII receiver command and tap Send.
7. Optionally select an init/shutdown profile and tap **Send init**. It sends
   the pre-baud and runtime commands in order at the selected speed, not the
   shutdown script. ASCII profiles require a line ending. The console does not
   insert a baud change or save configuration.
   A USB write alone does not confirm the receiver accepted a command.
8. Tap Disconnect or leave the screen to close the USB connection.

Console output is temporary. It is not saved into session folders and does not
modify receiver recording artifacts. Non-printable bytes are shown as compact
hex markers so mixed binary/text receiver streams do not break the display.
The live view shows a short tail. Pause to browse earlier pages of retained
output while USB reading continues. **Copy page** copies the displayed page
without expanding the entire binary history. Resume to return to the newest bytes.

## Plain Rover Recording

Use this when you want a byte-exact receiver log without external corrections.

User flow:

1. Connect the receiver.
2. Select the receiver profile.
3. Start plain rover recording.
4. Leave the phone screen on or off; the foreground recording service owns the
   session.
5. Stop recording and export the session folder.

The session records the raw receiver stream, events, quality logs and the
receiver's in-device solution where available. Derived NMEA/JSONL solution
sidecars are produced from the receiver RX stream according to the selected
recording policy. Raw observations are requested where the receiver supports
them.

## Rover With NTRIP Fed To Receiver

Use this when Android should act as the NTRIP client and feed RTCM corrections
to a capable rover receiver.

User flow:

1. Select the rover receiver profile.
2. Select or edit an NTRIP caster profile and mountpoint profile. The mountpoint
   can be typed directly or selected from a cached/fetched caster sourcetable.
3. Store credentials as secret references; passwords are never written to
   `session.json`.
4. Start recording.
5. The app records receiver RX, selected correction input, TX bytes sent to the
   receiver, selected derived solution sidecars, quality events and NTRIP state.

The receiver's internal RTK float/fix solution is separate from any future
Android-side solution engine.

### NTRIP Transport

TLS with normal Android certificate trust and hostname verification is the
recommended default for correction download, caster sourcetable retrieval and
base source upload. A compatible caster may instead use explicitly selected
plaintext NTRIP/TCP in either Google Play or sideload builds. The profile editor
warns that plaintext sends credentials without encryption, and also GGA position
when GGA upload is enabled. The Home screen identifies the selected plaintext
route with a compact tag; this is configuration information, not an error.
Invalid or untrusted TLS is not supported. A failed TLS connection never retries
as plaintext. To use plaintext, select it deliberately in the profile settings.
Profiles saved before transport was an explicit setting require that one-time
choice before connecting; existing explicit choices are preserved.
EUREF port 443 is a known-good system-trusted TLS test endpoint; no special
EUREF behavior is required in the app.

### UM980 In-Device RTK Monitoring

For UM980/N4 V1 rover use, RtkCollector runs the NTRIP client externally and
feeds raw RTCM3 bytes to the receiver over COM1. The receiver computes its own
RTK solution. The dashboard separates:

- main receiver fix from BESTNAV/GGA;
- in-device PPP status from PPPNAV;
- in-device RTK status from ADRNAV/RTKSTATUS/RTCMSTATUS;
- future RTKLIB status, which remains disabled in V1.

The app does not use UM980 internal NTRIP-client commands in V1. RTCM bytes from
NTRIP are fed unchanged to the receiver input and are recorded separately from
the authoritative receiver RX stream.

The NTRIP caster editor includes a refresh action for the selected caster. It
connects to the caster sourcetable, replaces the cached mountpoint list on that
caster profile, and leaves the selected mountpoint profile unchanged until the
user selects or edits one.

To omit a mirror from nearby-station search, turn off **Include in All casters**
in its caster profile, or open **NTRIP switching > All casters > Casters** and
clear its checkbox. The current caster stays checked. Exclusion does not change
your current connection or remove any saved mountpoints.

If a legacy profile asks you to choose its transport, select **TLS** or
**Plaintext** in the caster editor and save, even if the hinted choice already
looks correct. A saved password does not confirm the transport. A username-only
correction caster can leave Password empty. Select **Send an empty password**
to explicitly use username-only authentication without using or deleting a
saved password. Plaintext sends credentials unencrypted and should be selected
only when needed.

If you correct the caster address or change its port or transport, the editor
can ask whether to use the saved password at the new destination. Verify the
address, account and transport in the confirmation. Back out to replace or
clear the password instead. Saving never switches a running correction stream.

The NTRIP mountpoint editor includes the same refresh action for the currently
selected caster, so a stale list can be updated without leaving the mountpoint
configuration screen. Choose a listed name or enter it manually. A name missing
from a current table remains editable and can be saved if it is otherwise valid.
When selecting an unlisted saved mountpoint, choose **Refresh** or **Use
anyway**. Not being listed does not prove a mountpoint is broken, and a stale or
missing table does not count as a rejection. Workflow locks and compatibility
checks still apply.

PPP status is shown only from explicit PPP receiver logs such as `PPPNAVB` or
`PPPNAVA`: no PPP log means `n/a`; PPP logs with insufficient observations mean
`PPP not started`; `PPP_CONVERGING` means `PPP converging`; and a converged PPP
position type means `PPP converged`. PPP convergence is not used to replace the
main receiver fix unless the receiver's main solution itself reports PPP.

### Live NTRIP Changes During Recording

Open **Settings > NTRIP switching**, or open **NTRIP switching** from the
Home mountpoint picker. The list starts on **Current caster**. Choose
**All casters** to search more broadly if your settings set allows it.
The list shows nearby physical
stations when a fresh external rover fix is available. You can explicitly
allow approximate phone position as a fallback. With Mock GPS off,
the app asks Android for location while the screen is visible. The app
uses it only for ranking and does not send it to any caster. Without a position, you
can still choose a saved mountpoint manually.
If approximate location is unavailable, **Retry with precise phone location**
lets you grant precise foreground access for ranking. You can decline and
continue with manual selection or approximate location when available.
If Android already grants precise access, the screen waits for this explicit
action before using it. To use approximate location instead, change the app's
location permission to Approximate in Android settings.

Tap a row for station details. **Save** bookmarks the source without
changing your recording or selection. **Select** changes the next
recording, and **Switch now** requests a live change. Advertised
constellations describe the station's stream, not satellites your receiver
is currently using. Virtual or network services that require GGA are not
available for this switch.

The band labels distinguish **Observed** on the connected stream, **Seen**
with the age of an earlier observation, and **Advertised** by the caster's
sourcetable. Details show the constellation-specific bands when known.
An unlisted band may still be available: the sourcetable's carrier field is
limited, and observations describe only the data the app actually received.
RtkCollector learns bands from the physical streams you use, without opening
extra station connections.

During recording, USB capture continues while the service closes the old
stream and checks the candidate. A failed check does not apply the new
selection; the service tries to restore the previous source and reports
whether it was restored. With retained corrections, the recording keeps
the original correction input and a source-boundary index. RTKLIB replay
uses only verified spans instead of treating all bytes as one base.

## Storage Profiles

### Keeping UM980 recordings smaller

Open **Menu > Recording outputs** and edit the output profile selected by
your settings set. Under **UM980 after Stop**, choose:

- **Full** (default): keep the individual files. This is also the behaviour
  for existing profiles, Android folder-picker storage and other receivers.
- **Standard**: after a clean stop, pack receiver and PPP JSON and the live
  quality log. Keep the receiver NMEA track ready as a separate file.
- **Essential**: pack the same exports and the receiver NMEA track.

Both compact options keep the original correction input instead of a second
identical RTCM3 copy. Recording itself still writes the full set of selected
files, so allow room for those files and temporary packing space. Packing
is a background task. If you interrupt it or storage is limited, extra
loose files can remain. A failed close leaves the recording unpacked.

In **Sessions**, select the stopped recording:

- **Share NMEA** can read the original track directly from the packed files.
  **Share ZIP** includes the packed file. For individual files on your PC,
  use **Restore exports** before sharing. Restoring needs free space.
- **Restore exports** recovers the recorded bytes, including the original
  order of the quality log. A different file with the same name is preserved.
- **Rebuild JSON** is for unpacked UM980 sessions. It can recover missing
  solution files from recorded navigation messages. Rebuilt rows are
  labelled as replayed and do not count as live evidence for a screened
  track. The separate
  `quality-replayed.jsonl` groups receiver data before corrections. It cannot
  reconstruct upload decisions or the exact timing of concurrent events.
- **Regenerate NMEA** rebuilds the receiver track from raw data. New sessions
  remember the PPP quality option. Existing tracks from incomplete recordings
  are protected because their last positions may not be present in raw data.
  If a regenerated track differs, the previous recording is kept. Restoring
  packed exports after regeneration places the original track in
  `receiver-solution.original.nmea` alongside the new track.
- **Regenerate RTKLIB** needs observations, navigation data and usable base
  corrections. Choose forward, forward/backward or (on eligible UM980
  rover sessions) a screened track. None replaces the receiver solution
  or the original live RTKLIB files.

### Storage locations

The default storage profile writes sessions under the app-private external
files directory. This is the safest first test path because `session.json` uses
the platform file API and can be replaced atomically.

To write into a visible user folder, choose a storage profile and tap
`Select Android folder`. Android shows the system folder picker and the app
persists read/write permission for that tree. The stored URI field is
display-only routing data, not a manually typed path. Recording start is blocked
if the selected SAF profile has no tree URI or if Android no longer reports a
persisted write permission. The app does not silently fall back to app-private
storage after the user selected SAF.

SAF sessions are created as new uniquely named folders. Receiver RX, receiver
TX, NTRIP correction input, events, quality logs and derived solution sidecars
are separate files in that folder. Raw receiver bytes remain in
`receiver-rx.raw`; metadata and parser-derived exports are sidecars.

## Temporary Base

Use this when you want to place a temporary base close to the rover, often with
better sky visibility than a distant permanent base. A stationary car roof in
open sky can be useful if the antenna mount is stable and multipath is
acceptable. The temporary base is a normal base-position determination
workflow: it records raw observations and in-device solutions so its coordinate
can be determined by RTK against another base, PPP, static post-processing, or
fallback averaging.

Temporary base is not the same as final fixed-base operation. It records the
data needed to produce one or more base-position candidates later.

With **UM980 temporary base + NTRIP + casting**, select the upstream
**Mountpoint** and the destination **Upload** profile before starting.
The first recording receives corrections only; it does not open the upload
connection. Wait for a suitable fix or use **Avg** once the position is stable.
Press **Base**, accept the current or averaged position and confirm the fixed-
base profile. The app stops the temporary recording and carries your upload
choice into the fixed-base setup. Review the setup and press **Start** again
to begin broadcasting from the accepted point.

Required recording behaviour:

- record the raw receiver byte stream unchanged;
- request raw observations at at least `1 Hz` where the receiver supports raw
  observations;
- always record the receiver's normal in-device solution;
- request and record receiver PPP solution separately where the receiver profile
  supports PPP;
- optionally feed CORS/EUREF/NTRIP corrections to the receiver.

Temporary base can use the same selected NTRIP caster and mountpoint profiles as
rover+NTRIP. This is intended for deriving the temporary base coordinate from a
CORS/EUREF/base correction stream. Plain rover recording remains NTRIP-off.

Base-position candidate preference:

1. static RTK against a known CORS/EUREF/local base;
2. PPP/static processing;
3. receiver in-device PPP solution;
4. long averaging of non-PPP in-device solution as fallback;
5. receiver survey-in where available and explicitly understood;
6. manual known point or external `base-position.json`.

Long averaging is fallback evidence. It is not equivalent to static RTK or PPP.
It should carry duration and uncertainty and should be used only when better
methods are unavailable.

The temporary-base dashboard can help capture an accepted coordinate in the
field. Use `Avg` only while the receiver is stationary and the fix type is
stable. You may keep averaging while changing NTRIP caster or mountpoint
profiles, for example to average or compare the same stationary receiver
against several nearby bases. Use `Base` only after deciding the shown or
averaged coordinate is good enough for the intended work; then choose a
`MODE BASE` profile to derive from or choose an editable `MODE BASE` profile
to update before starting fixed-base operation.

The app performs a start-time sanity check: a rover workflow must not run a
receiver command profile that sends `MODE BASE`. Temporary-base and other
base-style recordings may still use rover-mode receiver commands when the
purpose is to derive the base coordinate from another base, PPP or later
processing.

## Fixed Base From Accepted Coordinate

Use this only after a base-position candidate has been accepted or an external
known coordinate has been imported.

User flow:

1. Select a receiver profile that supports fixed-base mode.
2. Enter the accepted coordinate manually or import a base-position JSON file
   under **Menu > Base coordinates > Import**.
3. Verify frame/datum, epoch, antenna height and antenna reference point.
4. Choose which existing `MODE BASE` command profile should be used as the
   template for a new profile, or which editable `MODE BASE` profile should
   have only its `MODE BASE` line overwritten.
5. Start fixed-base operation.
6. Optionally select an NTRIP caster-upload profile if downstream publication
   is needed.
7. Record base status and RTCM output/extracted RTCM where supported.

For UM980/N4 fixed-base commands, latitude and longitude are geodetic degrees
and the third `MODE BASE` value is MSL altitude in metres. Do not paste an
ellipsoidal height into that field unless you have intentionally converted it
to the receiver's expected altitude reference. A `base-position.json` may carry
MSL altitude, ellipsoidal height and geoid separation separately so this choice
is reviewable later.

If you worked out the point in **Temporary base**, use **Base** on the
monitoring screen to accept the current or averaged position and prepare the
fixed base on this phone. No export or import is needed. To back up a saved
point or transfer it to another phone, open it under **Menu > Base coordinates**
and choose **Export JSON**. Android asks where to send or save the file. On
the other phone, use **Import** and review the coordinate before starting.

When caster upload is configured and enabled, the upload monitor shows live upload
state, last error/safety stop, retry mode/delay/failure count, upload bytes,
bitrate, total RTCM upload Hz and per-message RTCM rates.

For private or BKG-style NTRIP v1 source upload, choose the NTRIP v1 source
upload protocol. Enter the caster source password in Source password; this is
the BKG `encoder_password` or an authorised source-user password. The username
field is not used for classic v1 source upload. The app waits for `ICY 200 OK`
from the caster before sending base RTCM.

For NTRIP v2 source upload, the app uses HTTP `POST` source upload with chunked
transfer. In this mode the username and source password are used as HTTP Basic
credentials.

Only valid RTCM3 frames are uploaded. OBSVM/OBSVMCMPB/BESTSAT/NMEA lines are
not uploaded.

When caster upload is enabled, the selected command profile must emit minimum
RTCM base data. The app rejects upload start if the command script has no
base-position RTCM message or no MSM observation message. During recording,
valid RTCM extracted from receiver RX is written to `base-caster-upload.rtcm3`
before being offered to a bounded background uploader. The file can include
valid frames dropped by the upload queue, so it is not a record of bytes sent
to the caster. Caster outage or
authentication failure degrades only upload; `receiver-rx.raw` recording
continues. RTK2go upload profiles force safety rules, and reconnect delays below
10 seconds are rejected. High-rate RTCM upload and long sessions can quickly
consume mobile data and can hit public caster quotas.

CRC-invalid candidate frames are not written to the upload RTCM3 file or sent
to the caster. Their bytes are retained as Base64 in `events.jsonl` for audit.

A fixed base must not start directly from a temporary-base recording. The base
coordinate must be accepted first. The V1 UI rejects starts where manual
coordinates and imported `base-position.json` are both supplied.

## Replay/Test

Use replay/test sessions for deterministic parser, quality-monitor and workflow
tests. Replay does not require Android foreground-service or wake-lock semantics
because it is not live hardware recording.

## Settings Backup Import And Export

Settings backup export writes profiles, selected workflow/settings references
and optional NTRIP passwords to a JSON file selected through Android sharing.
Accepted base-coordinate records are transferred separately using
`base-position.json`; settings backup preserves their references, not the
coordinate library. When restoring a fixed-base setup on another device, also
import or recreate its accepted coordinate and check agreement with `MODE BASE`
before Start.
Plaintext password export is off by default and requires explicit user selection.
Settings backup share files are temporary cache artifacts and include redacted
or plaintext-password JSON in the filename; plaintext-exported backups are
marked with `-plaintext-passwords-<epoch>`. They are deleted on a best-effort
basis. Open the share within five minutes. A new app process may already
have removed a previous password share. Export again if necessary.

To move accounts to another phone:

1. Back up the destination's settings first. Import replaces the included
   profiles; their old passwords are not reused.
2. On the old phone, select **Include plaintext NTRIP passwords** only for
   a transfer you control. Anyone with the JSON can read these passwords.
   Otherwise plan to re-enter them. Android's device backup is not a way to
   transfer the app's Keystore key.
3. Open the JSON on the new phone, inspect the preview and confirm. Re-select
   Android folders, check the selected profile and test each connection.
   Delete all plaintext copies from both devices and the transfer service.

Password fields start empty even for saved accounts. Use **Show saved password**
to view it briefly, or leave the replacement field blank to keep it on the
same server and account. Enter a replacement
to repair an unreadable entry, or select **Clear saved password**. Changing
host, port, account or transport requires a replacement or explicit clearing.
Save changed caster settings before refreshing mountpoints.

Settings import is available through Android content/share intents. The app
accepts JSON content, validates structure and references, shows a preview, and
requires explicit confirmation before replacing profiles or importing plaintext
passwords. Import is blocked while recording is active.

New backups keep settings-set defaults, selection policies and active choices
separate. Old RC2-RC6 format-1 backups remain importable. Legacy field
customizations are preserved as derived profiles; values that a fixed policy
ignored remain recoverable rather than being activated silently. Ambiguous
caster relationships or old selection policies require review before that route
is used. The app does not guess where credentials should be sent.

Restore first publishes profiles without usable imported passwords. Only
after secure storage succeeds are those passwords activated. A failed
password restore can therefore leave profiles installed but needing password
entry. An interrupted change recovers a consistent committed graph. If storage,
Keystore access or folder permissions are unavailable, affected operations stay
blocked with an actionable message; the app does not silently replace your
configuration with defaults. Missing passwords can be supplied in their owning
profiles; unavailable SAF folders must be selected again with the folder picker.
For a settings set marked as needing migration review, stop recording, repair
its profile references and any missing credentials or folder access, then open
its settings-set editor and choose `Validate and apply migration repairs`.
The app validates the applicable configuration before saving the repair. Merely
changing a profile reference does not acknowledge an ambiguous legacy decision.
Unrelated or inactive recovery information is retained for later review.

For an older **u-blox M8T rover + RTKLIB** settings set, check the workflow
in the settings-set editor if Start reports conflicting workflow policies.
Choose **Select specific workflow, user can change** and set the workflow
to **Rover: NTRIP → RTKLIB**. Save and re-apply the set, then select your NTRIP
mountpoint on Home. Changing the workflow on Home alone does not repair
the settings set's activation policy.

The built-in **u-blox M8T** settings sets are **Plain rover**, **Plain rover +
Mock GPS**, **Rover + RTKLIB**, and **Rover + RTKLIB + Mock GPS**. All four
retain raw data and let you change the applied selections. For RTKLIB
without raw data, explicitly choose a **no raw** recording-output profile.
Corrections go to RTKLIB on the phone, not to the M8T. Select a
mountpoint on Home after activating or re-applying a built-in RTKLIB set.
Returning to the screen or restarting the app does not by itself clear a
remembered selection. Copy a preset to customize its choices.

Use the native USB profile for a compatible u-blox device. With a USB
serial bridge, select an explicit USB/baud profile compatible with your
receiver. A solution-only session saves no raw input for postprocessing.
Choose a raw preset if you want to regenerate a solution later. The saved
solution files can still be shared or archived.

Password export includes only credentials owned by committed profiles, never
temporary staging or orphan entries. Treat a plaintext-password backup as secret.

## Recording Alarms

Open **Menu -> Alarms** before going out. Expand one category or use **Expand
all** and **Collapse all**. Each category has separate notification, sound and
spoken-message controls. All three are enabled by default; change the sound,
whether it repeats, or either spoken phrase to suit your use.

| Alarm | Default sound | What it means |
| --- | --- | --- |
| Recording interrupted | High triple, repeating | Recording unexpectedly failed or was interrupted. In solution-only mode this includes permanently losing the last way to save positions. |
| Receiver disconnected | High triple, repeating | The USB receiver disconnected or stopped sending data. |
| Position lost | Low single, repeating | No fresh usable position since an earlier fix. RTK float and standalone positions are still positions. |
| RTKLIB processing failed | Medium double, once | The enabled live RTKLIB worker failed; this does not by itself mean raw recording stopped. |
| NTRIP download failed to start | Low double, once | No usable corrections have arrived yet, or the caster rejected the connection. |
| NTRIP download interrupted | Low double, once | A previously working correction download stopped receiving data. |
| NTRIP upload failed to start | Low double, once | An eligible configured upload has not started sending data, or the caster rejected the connection. |
| NTRIP upload interrupted | Low double, once | A previously working caster upload stopped sending data. |

Position loss waits **5 seconds** by default (adjustable from 1 to 60). NTRIP
uses separate initial and interruption delays (**30** and **15 seconds** by
default) and requires **10 seconds** of stable flow by default before announcing
recovery. Definitive authentication or TLS rejection can alert immediately.
Download and upload are independent. Being out of mobile coverage does not mean
raw receiver recording has stopped.

Choose a bundled pattern or an Android notification sound and use Preview.
The installed **offline voice** and speech rate apply to all categories. Rate
defaults to **1.0**, adjustable from 0.5 to 2.0. If an installed voice disappears,
you can select another; speech is unavailable if no compatible offline voice
works. The app does not download voices or send phrases for online synthesis.
Spoken alarms require Android 11 or later and an engine that can render to
the app's bounded private audio buffer. If speech is unavailable, tones and
visual warnings still work.
Both **temporary** and **fixed base** mute automatic speech by default. You can
change that separately from muting base alarm sounds, which are on by default.
These settings do not mute rover alarms, notifications or Home warnings.
**Use Bluetooth audio for alarms** is initially off. Turn it on to prefer a
connected Bluetooth audio output for alarms and previews. If it disconnects or
cannot carry the alarm, the app requests the phone speaker instead. It returns
to Bluetooth when an audio device becomes available again. The Alarms screen
shows the confirmed route, or that switching is still in progress. This does
not change other apps' audio routing, volume or Do Not Disturb. Test the chosen
sound with your headset before relying on it; Android/vendor routing and an
inaudible or muted headset cannot be fully detected by an app.

Preview is short and cannot interrupt a real alarm. Preferences are app-wide,
survive restarts and do not change when you select a settings set.
The visual switch controls Android notifications. Home still shows current
operational conditions and acknowledgement controls when those notifications
are disabled.

**Recovery automatically stops the relevant sound and removes its warning.**
Recovery speech, when enabled and applicable, is spoken once. When several
problems occur together, alarm sounds and phrases play in sequence rather than
over one another. Each new ready warning gets its opening sound before its
phrase; only the highest-priority eligible repeating sound repeats.

Use **Ack** on Home (or **Acknowledge** on the Android notification) to silence
that incident while it remains unresolved. It doesn't stop recording or silence
any other incident. **X** only hides a warning or collapses a critical warning's
details. The warning control at the bottom shows how many warnings are active
and lets you minimize or restore them together. When some are visible and some
are hidden, **Minimize** and **Restore** show how many each will affect. Neither
action acknowledges an alarm or stops its sound. You can scroll the warning panel
separately without moving the monitoring cards. Change **Warning area height**
in Advanced settings (**20%** by default, 10-50% in five-point steps).

USB access and receiver initialization do not mean the stream is back. The
app waits for fresh, valid messages expected by the recording profile. A
version reply can confirm the baud rate, but it does not prove that the configured
stream has returned. A valid no-fix navigation message can confirm communication.
With a raw-only profile, the expected observation frames can confirm it without a
navigation fix.

When communication returns and the current workflow expects a position, the
receiver can announce that it is waiting for one. The position alarm and recovery
are separate. The receiver waiting phrase and communication-failure phrase
can be changed in **Alarms → Receiver disconnected**. Another interruption can
sound again. Deliberately pressing **Stop**
silences alarms and clears their warnings. For an unexpected terminal stop,
**Stop alarm**, Acknowledge or a new accepted recording clears the outstanding
alarm; this does not restart recording automatically.

Allow notifications and the alarm channels in Android settings, and enable
RtkCollector mirroring in your watch's companion settings. Lock-screen/watch
visibility and watch sounds depend on those settings. Phone sound follows Android
volume, routing and Do Not Disturb rules; the app does not override them.
An unavailable saved sound falls back to a built-in alarm and is reported in
Alarms settings. If Android will not grant audio focus, playback retries are
bounded; allowed visual evidence remains. A foreground status notification may
still be required with visual alarms disabled. No app can guarantee an alarm
after Android kills or force-stops its process, or the phone powers off.
Raw capture does not wait for alarm delivery.

While recording, Home warns when Do Not Disturb is on and any acoustic alarm
is enabled: audible alarms may not work. It is an advisory, not a recording
failure, and clears when the condition ends. The app does not change DND or
volume. Check the phone and headset with a sound preview before relying on them.
If Android reports zero alarm volume, a muted alarm stream or DND total silence,
Home instead warns **No audible alarm will be heard**. Restore alarm volume or
adjust the phone's sound/DND settings; the warning clears automatically. Silent
ringer mode alone is not treated as muted alarms. Positive phone volume does not
guarantee audibility on a headset with its own volume controls. These checks never
change volume or DND and never pause recording.

During a USB interruption, leave recording on: RtkCollector keeps trying to
reopen and initialise the receiver, preserving the same session files. If Android
asks for USB permission again, approve it and wait for reconnection; do not start
a second recording. An opened port alone is not recovery: fresh, checked data
expected by the receiver profile must resume. The position alarm may remain
until a fresh usable position arrives.
Deliberate Stop cancels further recovery and queued receiver commands immediately;
file finalisation continues in the background. If shutdown commands cannot gain
access to a blocked USB writer, they are skipped rather than holding Stop open.
Do not disconnect storage while the app is still finalising the session.

## App Logs

Open **Menu -> Developer tools -> Advanced settings**.
**App information** shows the installed release, version code, packaging time
in UTC, short source revision and distribution. Copy those fields when reporting
an issue; the copy does not include credentials, settings or local file paths.

Minimal logging is always on: each new session keeps essential lifecycle and
stop evidence in its session ZIP, without enabling troubleshooting first.
Use **Verbose** to capture additional warnings and errors when investigating
a problem. Logs rotate oldest first within the chosen size and age limits.
Verbose does not add a Home warning. **Debug** captures additional detail and
does show a warning while enabled; turn it off when troubleshooting is complete.

### Preventing Accidental Stop

Pressing **Stop** asks for confirmation while recording continues. The Confirm
button first counts down a short disabled delay (initially **2 seconds**), then
becomes available for a separate **10-second** countdown. Press Confirm during
that second countdown to stop. Cancel, Back, timeout or moving the app into the
background leaves recording running. Returning requires a fresh confirmation.
The centered dialog has a filled confirmation button and a gray Cancel button.
Recording, USB disconnect/reconnect recovery and position-loss alarms continue
normally during both countdowns; opening the dialog does not silence alarms.

In **Advanced settings**, adjust **Stop confirmation delay** (1-60 seconds) and
**Stop confirmation timeout** (1-120 seconds), then press Save. Both values
persist across app restarts. Existing fixed-base handoff confirmations retain
their own stop-and-switch flow. Automatic failure cleanup is not delayed by a
confirmation dialog.

### Logging Controls

Choose **Verbose** for additional warnings and errors or **Debug** for internal
diagnostic detail. The choice survives app restarts. Only Debug shows the logging
advisory on Home; tapping its settings action opens logging settings. Choose
Minimal when finished to reduce extra storage and processing. Performance
monitoring is a separate switch.

The initial optional log cap is **10 MB**. Change it in logging settings to
5, 10, 25 or 50 MB; age retention can be 1, 7 or 30 days (initially seven).
The first limit reached removes the oldest optional logs. Changing a limit does
not restart recording. Essential session events stay with their session, outside
this optional cap. A separate small essential app journal covers startup failures
before a session can be created.

Use **Share app logs** for app-wide troubleshooting and Sessions to share a
recording with essential evidence. App logs may cover multiple sessions.
**Delete logs** clears app diagnostics, not recordings, session events or the
chosen level. Diagnostic loss counters show evidence that could not be kept.
Recently shared ZIP copies are protected from deletion for one hour so a share
recipient can open them, including after app-screen recreation. At most three
copies are retained; expired copies are cleaned on later sharing or log deletion.
Sharing reserves free storage before making temporary copies and may ask you to
free space first. The ZIP keeps recognized event codes, times, counts and safe
reason fields rather than copying the original messages. Unrecognized,
malformed or oversized records are replaced by an omission notice. The original
logs stay on the device unchanged.

Android process killing or failing storage can prevent the last event reaching
storage. Sessions without verified finalization are labelled incomplete with
unknown cause; the app does not guess why they stopped. Older sessions retain
their original evidence and may lack the new summary. Raw session recordings
still contain sensitive receiver data and positions; share only with intended
recipients.
If diagnostic storage stalls during Stop, raw recording can still finish; that
session remains protected from sharing/deletion until its event writer releases
it. A new recording can start meanwhile. Completion evidence stays conservatively
incomplete rather than being silently upgraded later.

## Live Stream Diagnostics

The main dashboard may show compact UM980 receive-frequency diagnostics such as
`Frequency BESTNAV/GGA/PPPNAV/ADRNAV/RTKSTATUS/OBSVM 20/1/1/1/1/4 Hz`. These
are observed message rates from the incoming receiver stream, not merely the
configured receiver output periods. A `-` means the app has not seen that message
type in the current window.

The UM980 mode shown on the dashboard is receiver-reported if such evidence is
available. Otherwise it is labelled as the mode commanded by the selected init
script.

## V2: In-Phone RTKLIB Real-Time

In-phone RTKLIB real-time solution is planned for version 2. V1 keeps the raw
recording and receiver-side workflows clean so RTKLIB can later be added as an
advisory solution engine without blocking capture.

## Key Risks

- Receiver-native raw observations may not convert to RTCM3 without a supported
  receiver-specific decoder.
- `1 Hz` raw observations are a minimum, not a guarantee of precise static
  positioning.
- Receiver PPP may need correction services, subscriptions or convergence time.
- Early or unconverged PPP positions can be misleading.
- Averaging non-PPP standalone fixes can be biased by metres.
- Moving the base closer to the rover improves baseline geometry but does not
  remove the need for a correct absolute base coordinate.
- A wrong base coordinate can produce precise-looking but wrong rover positions.
- Antenna height, antenna reference point, phase-centre assumptions, frame/datum
  and epoch metadata are part of the measurement, not optional notes.
- A car roof can give good open-sky visibility, but roof shape, rails, nearby
  objects and the antenna ground plane can introduce multipath.
