# RtkCollector

For installing or updating GitHub APKs, see [Stable Sideload Signing](docs/sideload-signing.md).
Changing from an earlier debug signing identity requires a reinstall; export
settings and recordings outside app-owned storage first.

RtkCollector is a GPL-3.0-or-later Android GNSS receiver companion for robust
byte-exact receiver recording, NTRIP correction intake, correction routing,
receiver control and temporary-base preparation workflows.

RtkCollector is built for external USB GNSS receivers. It is not a phone-GNSS
app and it is not a GIS app: there are no maps, shapefiles, feature forms or
survey project-management tools.

The practical focus is currently:

- Unicore UM980 / Unicore N4 family for in-device RTK/PPP rover and base
  workflows.
- u-blox M8T for raw/timing recording and RTKLIB/post-processing style
  workflows.

u-blox M8P and ZED-F9P-class receivers may work in the same broad USB,
NTRIP-to-receiver and raw-recording modes where their serial protocol is
compatible, but precise-positioning workflows on those devices are not
supported or field-tested by the author because the author does not currently
have access to those receivers.

## What You Can Use It For

RtkCollector is meant to cover three basic field patterns:

1. Plain rover recording: connect an external receiver and record its byte-exact
   output for later inspection or post-processing.
2. Rover with NTRIP: let Android connect to an NTRIP caster, record the
   correction stream, and forward RTCM corrections to the receiver while
   continuing to record the receiver stream.
3. Base setup: record data for a stationary temporary base, optionally compare
   or average positions while switching between several NTRIP mountpoints,
   accept or import a base coordinate, then run a fixed base that can publish
   RTCM corrections through a caster such as rtk2go for a rover to consume.

Start with [User Workflows](docs/user-workflows.md) for a practical guide.

For a rover in Europe, see [Set up EUREF-IP](docs/user-workflows.md#set-up-euref-ip).
The example fills in the TLS server, not a shared account. Register for
your own username and password and choose a suitable station.

To reduce storage after a clean UM980 recording, see
[Keeping UM980 recordings smaller](docs/user-workflows.md#keeping-um980-recordings-smaller).
Packing is optional. Restore the original exports in Sessions, or share
the recorded NMEA track directly.
Receiver status is summarised in
[Supported Receivers](docs/supported-receivers.md).

Essential lifecycle diagnostics are enabled for every new session.
Optional Verbose/Debug app logging has a persistent level and a user-settable
size cap, initially 10 MB, in Developer tools. See
[App Logs](docs/user-workflows.md#app-logs) for retention and sharing.

Menu -> Alarms configures independent visual and acoustic alerts for receiver
loss, loss of positioning after the first valid fix, and recording interruptions.
Settings and sound choices persist; recovery clears active alerts automatically,
and deliberate Stop silences them. See
[Recording Alarms](docs/user-workflows.md#recording-alarms) for Android and watch
delivery limitations.

If USB disconnects during recording, RtkCollector keeps the existing session and
retries connection. Approve USB access if Android asks; you may need to unlock
the phone. After denial, reconnect the receiver to request access again. A port
reopening alone does not silence the connection alarm: receiver bytes must resume.

Moving to another phone? Follow [Settings backup and restore](docs/user-workflows.md#settings-backup-import-and-export).
Passwords are omitted by default. Keep the old installation until the new
phone has connected to your casters and successfully recorded a test session.

Receiver preparation runs off the UI thread: **Starting** remains responsive to
**Stop**. The app waits for outstanding receiver/storage operations before
finalizing the files and admitting another recording. See
[Starting And Stopping Safely](docs/user-workflows.md#starting-and-stopping-safely).

Stop asks for confirmation: a disabled countdown (initially 2 seconds), then a
separate confirmation window (initially 10 seconds). Cancel or timeout keeps
recording running. Change both durations under **Advanced settings**, alongside
the existing logging and performance controls.

## Development Status

This repository is in experimental bootstrap status. The current code includes
specifications, pure Kotlin workflow/session/correction primitives, an Android
UI and experimental USB/NTRIP recording workflows. It is not yet a production
Android field application.

The Android UI now opens to an experimental Compose dashboard with compact
Position, Fix, NTRIP and Files cards, plus Menu and Start/Stop controls that are
kept outside scrolling content. The existing real-recording path remains
available for USB device permission, UM980 runtime commands, optional NTRIP
client settings, foreground-service recording, live byte counters and
stop/shutdown control. On local Termux, APK assembly may be blocked by the
Android Gradle Plugin invoking SDK native binaries such as `aapt2` that are not
usable on this Termux/Android host; use `:app:compileDebugKotlin` to validate
the Kotlin/UI code locally.

Current Android V1 focuses on USB receiver capture plus NTRIP client correction
intake/routing. The architecture keeps Bluetooth, TCP and file replay as
receiver-agnostic transport boundaries, but those transports are not publication
claims for the current Android app unless explicitly implemented and tested.

Formal contributor-facing requirements live in
[docs/specification](docs/specification/index.md). User workflow documentation
lives in [docs/user-workflows.md](docs/user-workflows.md). Superpowers specs and
plans are retained as design and implementation history under
[docs/superpowers](docs/superpowers/plan-status.md).

## Privacy And Publication Status

RtkCollector privacy handling and Play publication declarations are tracked in
[PRIVACY.md](PRIVACY.md) and [docs/play-publication.md](docs/play-publication.md).
Before any Google Play upload, use
[docs/play-publication.md](docs/play-publication.md) as the release checklist
for signing, privacy, Data safety, foreground service declarations, licence
inventory and manual field validation.

## Branding Assets

Source logo files live in `logos/`. Android launcher and compact badge assets
are generated from `logos/rtkcollector_logo.png` with:

```bash
python3 tools/generate_brand_assets.py
```

Generated launcher and badge assets are checked in so Android Studio and CI
builds do not depend on local image tooling.

Experimental u-blox M8T support configures UBX raw/timing output and can feed
receiver-derived positions into Android mock location while recording.

## Core Goals

- Keep the raw receiver capture path authoritative and byte-exact.
- Continue recording even if parsing, UI display, NTRIP, quality monitoring or
  receiver-specific decoding fails.
- Support USB serial GNSS receiver capture with bidirectional receiver command
  and correction injection.
- Provide receiver-agnostic driver boundaries for Unicore, u-blox and generic
  NMEA/RTCM devices.
- Produce session exports that downstream Python processing can consume.

## Non-Goals

RtkCollector is intentionally not a GIS application. It excludes maps,
shapefiles, GIS editing, field-feature collection and cartographic survey
project management.

## High-Level Architecture

The app architecture is designed as a service-first receiver data pipeline:

1. A receiver transport receives bytes.
2. A capture queue feeds an append-only raw recorder.
3. Session metadata, transmitted receiver commands and quality events are
   written to sidecar files.
4. Parsers and receiver drivers observe the stream only as advisory consumers.
5. Quality monitoring and UI state derive from advisory parser output.

Current Android V1 implements USB receiver capture plus NTRIP correction
intake/routing. Bluetooth, TCP and file replay remain architecture boundaries,
not current Android publication claims unless explicitly implemented and tested.
NTRIP caster profiles default to system-trusted TLS; explicitly selected
plaintext NTRIP/TCP is also supported for correction download, sourcetable
retrieval and base upload in both distribution variants. Plaintext exposes
credentials and optional GGA position to the network. Invalid TLS is not
accepted, and failed TLS never falls back to plaintext.

Settings sets select complete profiles and define which selections can change.
They do not replace a referenced caster's credentials or other profile fields.
Fixed selections show a lock; caster restrictions filter mountpoint choices.
See [Selections And Shared Profiles](docs/user-workflows.md#selections-and-shared-profiles)
for Re-apply, shared edits and recording-scoped changes.

The capture path must not depend on the Android Activity lifecycle, Compose,
NTRIP availability or parser success.

Workflow selection is modelled as validated `WorkflowSpec` instances that
compose receiver role, correction source/target, solution engines, base context,
base-position candidate generation, recorded artifacts and safety rules. See
[Workflows](docs/workflows.md) and [User Workflows](docs/user-workflows.md).
Version 1 covers receiver-side rover, NTRIP-to-receiver, temporary-base,
fixed-base and replay workflows. In-phone RTKLIB real-time solution is deferred
to version 2.

## Licence

RtkCollector is licensed under GPL-3.0-or-later. See [LICENSE](LICENSE) and
[NOTICE](NOTICE).
