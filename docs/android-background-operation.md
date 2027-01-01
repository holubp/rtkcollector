# Android Background Operation

## Reliability Alarms

Opt-in Bluetooth alarm routing uses local Media3 decoding and per-player
AudioTrack preferences on the alarm Looper, not communication/SCO or global
speakerphone changes. Actual output is checked before reporting a confirmed
route. Device loss/rejected routing selects the built-in speaker; failure to
confirm the speaker is an audio-delivery failure, not a recording failure.
Optional Media3 network-state monitoring is disabled and its manifest permission
removed. No Bluetooth pairing/connection-management permission is requested.

Alarms run independently of Activity/Compose and mock-location resampling.
Receiver reconnect does not prove position recovery: only newly decoded valid
position evidence clears position loss. Deliberate Stop fences late callbacks
before finalization. Alarm delivery, permission/provider failure or focus denial
must never stop/restart capture. Terminal audio lifetime cannot retain raw writers.

NTRIP alarms are separate for upload and download, and for initial failure and
interruption after flow. Receiver reconnect and input processing continue while
an alarm is active, while warnings are dismissed, or while Stop confirmation is
open. Speech uses an installed offline voice and private temporary audio; it
does not run on the receiver, recorder or solver worker.

### Device Validation

Record the exact APK release and source revision from **App information**, the
phone and OS, the expected result and the observed result. Keep private captures
out of CI. Check the following on an installed candidate:

- Upgrade from the previous signed release. Confirm App information and alarms
  retain expected existing settings.
- Test visual notifications with the screen locked and an eligible paired watch.
  Exercise DND and zero alarm volume, including preview and Home advisories.
- Use an installed offline voice with mobile data disabled. Check one warning
  and recovery phrase; then select an unavailable voice and check bounded failure
  without degrading tone or recording.
- Prefer Bluetooth, confirm the opening and final pulses, disconnect the output
  during an alarm, and check speaker fallback and the next Bluetooth connection.
- While recording, interrupt USB, download and upload separately and together.
  Confirm continued recording where the relevant input is still available,
  per-incident Ack, qualified recovery and a new alert on a new interruption.
- Open Stop confirmation during an interruption and cancel. Check recovery still
  works. Then confirm Stop and check there is no late tone or recovery phrase.
- Try both temporary and fixed base suppression. Check that rover settings carry
  over untouched.
- Check the warning panel in portrait, landscape and with large text. Confirm
  pinned actions, no click-through, separate warning scroll, fixed Start/Stop
  controls, and legible blur or older-device fallback.

### RC23 Reconnect Field Check

Use the hosted `rc23-field-debug-<source-sha>` artifact on a test device, not
over an existing stable-key installation. Check its `SHA256SUMS` and
`source-commit.txt`, and record the displayed build identity, Android version,
receiver model/firmware, USB bridge, baud profile and workflow. Debug-signature
testing does not prove an RC22-to-RC23 in-place upgrade. Record that check
separately using the exact stable-key release payload. Never uninstall a
production installation to run this checklist.

1. Start a raw-enabled UM980 recording with the 230400/921600 profile. Wait for
   a valid position. Detach and reconnect twice: once with the receiver powered
   independently and once with a cold power cycle. Note physical detach/attach
   on a stopwatch. Run one cycle with the app backgrounded and screen locked.
2. With the receiver absent, open Stop confirmation without confirming. Reattach
   and wait for recovery, then cancel. Repeat by reattaching during initialization.
   Expect one session and one receiver-loss incident through unsuccessful retries;
   one Ack covers that incident. With a responsive receiver, valid bytes can
   qualify before 15 seconds. No recovery on an open handle or command echo alone.
3. Check both recovery speech cases: fresh position already available when the
   cue starts, and receiver verified while no position is available. The latter
   may announce waiting, then position acquisition once. Confirm Stop during an
   interruption: no later recovery speech, and healthy artifacts close.
4. Repeat disconnect/recovery with a supported u-blox rover and a fixed RTCM
   base. Verify raw bytes keep saving where the input exists, take note of live
   RTKLIB and correction behavior if enabled, and check offline speech with
   speaker and Bluetooth fallback. Do not send test corrections to a public caster.
5. On the exact candidate, exercise warning hide/restore individually and in
   bulk, a new warning while scrolled, Ack independent of Hide, portrait and
   landscape, and readability both with and without blur. Verify the Debug
   advisory appears only in Debug, while real warnings remain visible in Verbose.

For each interruption, report receiver access, first RX, first valid stream,
first selected position and speech start as separate timestamps. In
`events.jsonl`, group the `recovery-*` milestones by `ownerId` and
`incidentId` and subtract `elapsedRealtimeMillis` within the recording.
Physical attachment comes from the stopwatch, not the access event.
`recovery-speech-ready` is not `recovery-player-started`; record whether
speech was actually heard separately. Do not invent timestamps for missing
or unobserved stages.

Use `session.json` and the uncompressed size of `receiver-rx.raw` to reconcile
received and saved byte counts. Compare time gaps separately in checked raw
observation epochs and in the derived solution: a gap in positions alone does
not prove USB or recording data loss. Keep the session ZIP and runtime logs
private and record only the redacted findings and artifact identities in
release evidence. Mark inaccessible or unrun cases explicitly.

Routine recording notifications use a bounded latest-snapshot delivery worker,
separate from USB capture. Stop invalidates pending reconnect/TX ownership before
dispatching teardown; normal receiver replacement and baud transitions exclude
correction writes. Recoverable reconnect failures remain paced retries in the
same session until Stop. Reopening a port does not reset protocol/correction
health or prove receiver-byte recovery.

Once the USB port and primary session storage are ready, the capture worker
can save bytes while initial or replacement receiver commands are still being
audited. Replacement transition bytes are raw only; startup keeps parser
framing without granting unpromoted reads authority over live solutions. A later
attachment can also capture while a detached port's audit is finishing; the
retired port cannot transmit. Stop can close the primary RX artifact after the
reader retires, and report a close failure, even if another producer still
holds a writer lease.

The optional correction RTCM3 mirror has its own bounded background writer.
Correction ingestion and replay indexing use the authoritative raw stream, not
the mirror. A lagging mirror can be incomplete without losing raw evidence.
Indexed correction intake opens its own storage and establishes the durable
boundary before dialing. A blocked index delays corrections, not raw USB RX;
the intended caster is rechecked after index I/O.

Screen-off/watch delivery, USB detach/reattach, DND/routes and foreground-type
transitions require device testing. Do not claim coverage after process death.

Recording is owned by a foreground service. Activity and UI code only control
and observe recording state.

Experimental V1 follows this rule with `RecordingForegroundService`: the service
opens USB, owns the capture loop, writes session artifacts, runs optional NTRIP,
holds the wake lock while recording and performs stop/shutdown cleanup.
Advisory parsing and RTCM extraction run behind a bounded queue; when the queue
is full, advisory bytes may be dropped but raw receiver recording continues.
Stop is idempotent. Repeated stop requests must not duplicate receiver shutdown
commands or surface expected thread cancellation as a user error. Raw writer
flush and close are prioritised over derived sidecar finalisation.

## Requirements

- A persistent notification must be visible while recording.
- A partial wake lock is allowed only while recording.
- Recording must survive screen off.
- Recording must survive the app being minimised.
- Files must be written in a crash-recoverable way.
- UI lifecycle and Compose must not own the capture path.
- Users receive an in-app warning when Android battery optimisation may affect
  long recordings. V1 warns but does not request battery-optimisation exemption
  automatically; users remain in control of vendor-specific battery settings.
  The warning's `Fix it` button opens Android battery-optimisation settings,
  falling back to RtkCollector's app-details settings if needed. Select the
  appropriate unrestricted/not-optimised option there, then return to the app;
  it rechecks the standard exemption and hides the warning when exempt. The
  button does not change settings or recording state itself. Manufacturers may
  impose additional background restrictions not covered by this standard check.

On Android 13 and newer, recording start must request notification permission
before foreground recording begins when that permission is still missing. If the
user denies it, recording does not start and the app explains that Android
needs notification permission to show the foreground recording notification.

Start failures must be reported before or at recording start with a specific
category such as USB, storage or NTRIP. A failed USB open, missing Android USB
permission, missing serial driver or unwritable storage target must not appear
to the user as a silent empty recording.

USB permission and access are separate gates. The UI may request Android USB
permission, but the foreground service must verify actual USB open/claim access
before session writers are opened. If Start requests permission, the user must
approve the Android dialog and press Start again; V1 does not auto-start
recording from the permission callback.

During an existing recording, the service requests missing USB permission once
per attachment, even if the Activity is absent. Approving access allows the
existing worker to reopen/reinitialize the receiver in the same session; it does
not create a new recording. Denial does not repeatedly reopen the dialog: reconnect
the receiver to try consent again. Android may require unlocking the screen to
approve access. Selecting RtkCollector as the default USB handler can simplify
this, but recovery must not depend on that choice. Late callbacks after Stop,
detach or a new session cannot resume capture or issue receiver commands.

While access is unavailable, the service preserves session files and keeps paced
recovery attempts active. Minimal diagnostics distinguish receiver absence,
permission pending/denied, reopening, awaiting receiver bytes and actual byte
recovery. Alarms do not clear merely because access was granted or a port opened.
Stop interruption during a retry wait is normal cancellation, never an uncaught
exception that may terminate the process.

Silent USB reads are not healthy recording. If the receiver produces no bytes
for the configured watchdog interval, the foreground service reports degraded
USB capture, writes a session event and attempts to reopen the selected receiver
and rerun the configured init/baud sequence. Successful NTRIP activity or serial
TX does not clear a USB RX-stall error; only actual receiver bytes or a
successful receiver reconnect does.

Mock-location publishing, when enabled, is owned by the same foreground service
as recording. It is not an Activity-owned feature and must stop when the
recording/session stops.

Off and confirmed Stop retire mock output without waiting for Android provider
cleanup to finish. Cleanup failures are reported independently of receiver
recording; a known registration can be retried while Off. A pending marker or
possible provider conflict requires explicit reset confirmation because the
test GPS provider could belong to another app. Process death cannot guarantee
cleanup, and Android or client apps may retain a last-known location. Diagnostic
events describe transitions and sanitised causes, not coordinates or per-fix
updates. The displayed measured cadence describes successful Android calls,
not delivery to clients.

## Limits

Receiver initialization runs on an owned startup worker, not Android's main
thread. The service establishes its foreground notification and `STARTING`
state before USB opening, storage opening and command delays. Stop cancels the
startup generation immediately; cleanup waits off-main for an outstanding open
or write to return. A wait timeout is not successful finalization: the app stays
in `STOPPING`, retains writer ownership and does not admit a second recording.

Intentional Stop does not interrupt capture or receiver-maintenance threads in
file IO. App-private append streams also tolerate an existing thread interrupt.
After every producer has exited, normal finalization preserves all raw bytes
successfully accepted with functional storage. This is not a promise that
unflushed buffers survive process kill, power loss or provider/storage failure.

Recording and idle persistent receiver maintenance use exclusive process-wide
connection admission. Maintenance cannot open a competing port during `STARTING`
or `STOPPING`, even if an Activity has stale state. A canceled late writer is
still retained for finalization; its close failures remain explicit. Advisory
and uploader shutdown do not interrupt writer-owning callbacks. A failed event
worker has an independent off-main cleanup fallback if service destruction has
already shut down its normal executor.

Minimal diagnostics retain explicit stop requests and service lifecycle evidence
without enabling Verbose/Debug logging. A deliberate user Stop is not an error.
Events are flushed by a dedicated worker; shutdown must release producers and
drain essential writes before closing the event stream. A delayed essential
writer retains only its event-stream ownership; the service waits up to 150 ms,
finalizes raw/other streams and releases recording state independently. A retained
writer lease prevents unsafe maintenance of that old session, not a new recording.
Successful stop metadata is committed only after the required close outcomes are
known; a late event tail does not retroactively claim success.
Log failures are best-effort diagnostics, not a reason to stop healthy capture.

On USB recovery, the recording service keeps the existing session and raw
writer while it verifies the new receiver handle. Bytes read during
initialization are retained when raw observations are enabled. Verification
consumes an advisory copy, so failure or backlog in the verifier is distinct
from receiver corruption. Receiver access, baud confirmation, command
completion and fresh stream proof are separate stages. A position fix is not
required to verify the stream and can arrive later. Device behavior can
differ between a powered cable reconnect and a receiver cold boot.

An Activity restart does not imply service interruption. Session completion
assessment checks service-owned active-session identity. After abrupt process
loss, absent finalization means incomplete with unknown cause, not a fabricated
user stop or diagnosed Android kill. Historical sessions are not rewritten.

Android cannot guarantee survival after:

- user force-stop;
- USB power loss or cable disconnect;
- phone shutdown;
- aggressive vendor task killing;
- storage removal or unrecoverable storage failure.
