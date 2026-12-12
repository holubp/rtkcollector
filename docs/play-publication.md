# Google Play Publication Checklist

This checklist is the source document for Play Console publication declarations.
It must be reviewed before every Play release.

## Current Intended Release Status

The current source candidate is `1.0-RC10`. Its GitHub source release may be
published before APK/AAB artifacts are attached. It is not ready for Play upload
until the signed release build and manual checks below have passed.

RtkCollector remains experimental GNSS field-recording software. Store listing text
must say that hardware support and receiver commands are experimental and that
users must validate recordings before operational use.

## Play Data Safety Draft

Declare the following data handling based on current V1 behaviour:

- Precise location: processed locally from external receiver streams; stored in
  user-controlled session files; optionally transmitted to the selected NTRIP
  caster if GGA upload is enabled.
- Files and docs: user-created session files, session archives and settings
  backups can be shared through Android share targets selected by the user.
  Settings export excludes passwords unless explicitly selected. An opted-in
  export is plaintext; a five-minute limit on opening the temporary share
  cannot erase a recipient's copies. Automatic backup and device transfer are
  excluded in the app configuration.
- Device or other IDs: USB VID/PID, receiver identification and profile IDs are
  stored in session metadata/settings for app functionality.
- Personal info/User IDs: NTRIP username may be stored locally and transmitted
  to the selected NTRIP caster for authentication.
- App info and performance: local recording status and error messages are shown
  in the app and session sidecars; no analytics SDK is present.

Security practice declarations:

- Encryption in transit: TLS uses Android system trust and hostname verification
  and is recommended. Explicit plaintext is also available in the Google Play
  variant and exposes credentials and optional GGA position. Invalid TLS is not
  supported and failed TLS never downgrades. Do not claim all NTRIP data is
  encrypted; verify the exact shipped variant before Play Console declarations.
  Google Play's [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311)
  requires modern cryptography when transmitting authentication information or
  device location. Resolve this RC4 plaintext publication risk before submission;
  an accurate Data safety answer alone may not satisfy the policy.
- Data deletion: users can delete local sessions and archives in the app.
- No advertising or analytics SDKs are included.

## Privacy Policy

The Play listing must link to the published version of
`../PRIVACY.md`.

## Permission Rationale

- `INTERNET`: connects to user-configured NTRIP casters.
- `CHANGE_NETWORK_STATE`: owner-approved normal-permission prerequisite for
  connected-device foreground eligibility after USB permission is revoked on
  detach. It requires no runtime permission prompt. The app does not invoke
  network-changing APIs; the declaration supports alarm type transitions while
  receiver reconnection continues.
- `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_CONNECTED_DEVICE`: keep
  user-started recording, receiver reconnect and correction routing active while
  interacting with the external GNSS receiver.
- `FOREGROUND_SERVICE_MEDIA_PLAYBACK`: permits configured recording alarm audio
  while backgrounded. This type is added only for acoustic alarm ownership;
  after unexpected recording termination, only the alarm shell may remain.
- `WAKE_LOCK`: keeps capture running while the screen is off.
- `POST_NOTIFICATIONS`: required on Android 13+ before starting recording when
  notification permission is still missing, so Android can show the foreground
  recording notification.
- USB host feature: communicates with attached GNSS receivers after Android USB
  permission is granted.

## Foreground Service Declaration

The foreground service is user initiated by pressing Start. It records receiver
data and may route NTRIP corrections to an attached receiver while the app is in
the background. The release manifest declares `connectedDevice|mediaPlayback`.
Capture uses only `connectedDevice`; acoustic alarms add `mediaPlayback` and a
terminal alarm retains no capture resources. The service does not use `dataSync`
as an indefinite recording or disconnected-receiver fallback. On Android 13+, the app requests notification
permission before recording when needed and does not start recording after a
denial. The notification must show recording state, receiver RX bytes and NTRIP
correction bytes.

The Play declaration and review video must cover both declared types, including
configured acoustic alarms, automatic recovery, acknowledgement and deliberate
Stop. Android restrictions still apply. Verify detached USB eligibility before
release; merely declaring `mediaPlayback` does not satisfy `connectedDevice`
prerequisites. The approved normal `CHANGE_NETWORK_STATE` declaration provides
the documented alternative qualifier even after USB detach; it is not a claim
that physical unplug/reconnect tests have run. See [Android foreground-service types](https://developer.android.com/develop/background-work/services/fgs/service-types).

## Release Validation

Before upload:

1. Run `git diff --check`.
2. Run both `:app:compileGooglePlayDebugKotlin` and
   `:app:compileSideloadDebugKotlin` sequentially on a supported host.
3. Run both flavor unit-test suites on a host where Android Gradle plugin
   native tools run.
4. Build a signed Google Play AAB with `:app:bundleGooglePlayRelease` on
   Windows Android Studio or CI; never submit a sideload bundle.
5. Install the release build on at least one Android 13+ device and verify
   notification permission flow before Play upload.
6. Verify a plain rover recording, rover + NTRIP recording, session ZIP share
   and settings backup import/export. Include real TLS correction intake and
   TLS source upload with compatible casters. Test password-free and consented
   password restore to a fresh installation, including an expired share URI.
7. Confirm `third-party-licenses.md`, `../PRIVACY.md`, `../SECURITY.md` and
   Play Data safety answers match the shipped build.
