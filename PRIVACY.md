# RtkCollector Privacy Policy

Recording alarm notifications use category/cause text rather than coordinates,
credentials or private recording paths. Android or a watch companion may mirror
them according to your settings. Sounds use bundled tones or Android's sound
provider; RtkCollector does not record microphone audio for alarms or upload
alarm settings automatically.

Optional alarm speech uses the Android text-to-speech engine with an installed
offline voice only. Custom phrases are kept in private app settings, separate
from session files and settings exports. Temporary speech audio is kept in
private app cache for playback and removed when no longer needed. There is no
online synthesis fallback.

Effective date: 2026-12-26

RtkCollector is an Android GNSS receiver companion for byte-exact receiver
recording, NTRIP correction intake, receiver control and temporary-base
preparation. The app is designed to operate locally on the user's Android
device. It does not include advertising, analytics SDKs, crash-reporting SDKs,
maps, shapefiles, GIS editing or field-feature collection.

## Data Processed By The App

RtkCollector can process and store:

- precise GNSS positions received from an attached receiver;
- receiver raw byte streams and derived solution logs;
- receiver identifiers, USB VID/PID, product names and serial/baud settings;
- NTRIP caster host, port, mountpoint, username and secret references;
- NTRIP passwords stored locally through Android Keystore-backed storage;
- user-created receiver command scripts, storage profiles and settings sets;
- session files, ZIP archives and settings backup JSON files selected by the user.

## Optional Android GPS Output

If you select RtkCollector as the mock location app in Android Developer
options and enable Mock GPS, the app provides fresh receiver-derived positions
to Android while recording. Other apps with location access can receive these
positions instead of the phone's GPS fix. Turn Mock GPS off or stop recording
to end this output. It does not require an NTRIP connection.

## Optional Phone Position

Nearby NTRIP stations are ranked locally. If no fresh external rover fix is
available, you can opt in to using approximate phone position on the NTRIP
switching screen. If Android does not deliver a fix, you can explicitly retry
with precise phone location. The optional foreground permissions are only
for that fallback. It does not collect position in the background, store
the phone fix, or send it to a caster, as GGA, in a log, or in a backup.
The caster receives only the ordinary sourcetable request, not the position
used to sort the list.

## Local Storage

Recording sessions are stored in the configured app-private folder or Android
Storage Access Framework location. Session metadata must not contain NTRIP
passwords or tokens. Receiver RX, app TX to receiver, correction input, events,
quality logs and derived solution files are stored as separate artifacts.

Essential lifecycle and stop diagnostics are retained locally with new sessions.
Optional Verbose/Debug app logs have a persistent, user-selected level and size
cap (initially 10 MB). These diagnostics are not automatically uploaded; sharing
requires an explicit user action. App-log ZIPs export recognized diagnostic
codes, timestamps and approved typed fields, including from earlier versions.
They do not copy retained free-form messages, private paths or raw payloads.
This does not rewrite the local logs or change what a session ZIP contains.
Recently shared app-log ZIPs can remain in private cache for a one-hour recipient grace,
with at most three retained copies; later sharing or log deletion removes expired
copies. Deleting app logs does not delete session evidence or recordings.

NTRIP passwords are stored locally and encrypted with Android Keystore-backed
AES-GCM where Android provides the required Keystore services. Android backup is
disabled for the app. The app also requests exclusion from automatic Android
device transfer. A saved password is not prefilled into the profile editor.

## Network Transfers

Reading the firmware version over USB works offline. If you choose **Check
firmware archive**, the app requests a public UM980 file listing from the
GitHub API over HTTPS. GitHub receives ordinary connection information such
as your IP address and the requested directory, not your receiver serial
number, installed version, GNSS position or NTRIP credentials. The comparison
is local. Opening the archive link separately uses your browser.

When the user enables NTRIP, RtkCollector connects to the configured caster and
mountpoint. The app sends NTRIP credentials to that caster when credentials are
configured. If GGA upload is enabled, the app may send the receiver-derived
rover position to the selected caster for NTRIP/VRS operation.

Both Google Play and sideload builds default to TLS with Android system trust
and hostname verification, and allow the user to select plaintext NTRIP/TCP
explicitly. The configured caster port is unchanged by the transport choice.
Plaintext does not encrypt credentials, source-upload authentication or optional
GGA position. Invalid/untrusted TLS is unsupported; a failed TLS connection
never falls back to plaintext.

RtkCollector does not operate an app backend service for sessions, credentials
or telemetry.

## Sharing And Export

Users may explicitly share session ZIPs, session files or settings backup JSON
files through Android's share sheet. Settings backup export can optionally
include plaintext NTRIP passwords. This option is off by default and should be
used only when transferring settings to a trusted device.
Plaintext-password backup filenames include `plaintext-passwords` in the name
(`rtkcollector-settings-plaintext-passwords-<epoch>.json`).

Settings backup share files are temporary cache artifacts. RtkCollector writes
them to app cache, marks plaintext-password backups in the filename, and then
limits new file opens to five minutes from creation and schedules best-effort
cleanup. The next launch also removes leftover plaintext shares. This cannot
revoke an already opened file or erase a recipient's copy. Delete exported
plaintext JSON once a transfer has been verified.

## Deletion And Retention

Users control retention by deleting sessions, archives and settings inside the
app or through Android storage tools. Removing the app removes app-private
storage on normal Android installations. Files stored in user-selected external
locations remain under the user's control.

## Permissions

RtkCollector uses:

- USB host access to communicate with GNSS receivers;
- Internet access for NTRIP caster connections and optional firmware archive checks;
- foreground service and wake lock access to keep recording active while the
  screen is off;
- notification permission on Android versions that require it for foreground
  service notifications.

The app does not request Android location permission for receiver-derived GNSS
positions from an external USB receiver.

## Contact

Report privacy or security concerns through the repository security process in
`SECURITY.md`.
