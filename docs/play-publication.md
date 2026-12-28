# Google Play Publication Checklist

This checklist is the source document for Play Console publication declarations.
It must be reviewed before every Play release.

## Current Intended Release Status

Prepare 1.0 on [GitHub](sideload-signing.md#stage-and-publish-github-10)
independently of Google Play. A verified GitHub APK is not a Play bundle.
**Play submission is blocked by [PLAY-DATA-001](specification/publication-readiness.md#play-data-001-data-safety-claims-must-be-truthful-per-build).**
Do not upload the current build to a Play track pending resolution.

1. Decide the update identity before Play App Signing enrollment. For in-place
   updates of `org.rtkcollector.app` across both channels, provide the existing
   app signing key to Play and use a separate upload key. A different signing
   certificate with the same package name prevents normal cross-channel
   upgrades. Do not select a Google-generated key by accident.
2. Obtain authoritative clearance for the plaintext transfers or separately
   approve and implement a revised transport contract for the Play variant.
   Keep the GitHub variant independent. Publish the privacy policy, make it
   accessible in the app, and review the exact variant's disclosures.
3. Use a Play version code above the installed GitHub version for an upgrade
   (for example 19 after 18, if unused). Follow [GPLAY.md](../GPLAY.md) to
   build and validate a signed `googlePlayRelease` AAB, including native
   libraries and 16 KB compatibility. Verify an installed Play build,
   not just the AAB or the GitHub APK, before promoting to production.
4. Complete listing, review access for USB hardware, Data safety, foreground
   service declarations, and any required closed test. Newer personal
   accounts must meet the [testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)
   before applying for production access.

RtkCollector remains experimental GNSS field-recording software. Store listing text
must say that hardware support and receiver commands are experimental and that
users must validate recordings before operational use.

## Play Data Safety Draft

Declare the following data handling based on current V1 behaviour:

- Optional UM980 archive check: user-initiated HTTPS request for the public
  GitHub directory. Assess request metadata such as IP address separately.
  Version queries work offline. No serial number, firmware version, position
  or credentials are sent to the archive. External links open in the browser.

- Android phone location: optional foreground-only fallback for ranking
  stations when the NTRIP switching screen is open without a fresh rover fix.
  The phone fix is not stored, sent to casters, used for GGA, or included in
  settings backups or logs. Requests approximate location first; a user-
  initiated retry can request Precise. Ordinary recording does not request
  either permission.
- Precise location: processed locally from external receiver streams; stored in
  user-controlled session files; optionally transmitted to the selected NTRIP
  caster if GGA upload is enabled. Uploaded RTCM can also include the
  precise base position, independently of rover GGA.
  With the user's mock-app selection and Mock GPS enabled, Android can
  also deliver precise fixes to other location apps on the same device
  while recording. This does not require network access. Assess this
  on-device transfer separately from NTRIP under the current Data safety rules.
- Files and docs: user-created session files, session archives and settings
  backups can be shared through Android share targets selected by the user.
  Settings export excludes passwords unless explicitly selected. An opted-in
  export is plaintext; a five-minute limit on opening the temporary share
  cannot erase a recipient's copies. Automatic backup and device transfer are
  excluded in the app configuration.
- Device or other IDs: USB VID/PID, receiver identification and profile IDs are
  stored in session metadata/settings for app functionality.
- Personal info/User IDs: NTRIP username may be stored locally and transmitted
  to the selected NTRIP caster for authentication. Configured credentials
  can be sent when refreshing mountpoints, even before recording starts.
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
  device location. Resolve this plaintext publication risk before submission;
  an accurate Data safety answer alone may not satisfy the policy.
- Data deletion: users can delete local sessions and archives in the app.
- No advertising or analytics SDKs are included.

## Privacy Policy

The Play listing must link to a public, active, non-geofenced web version of
[PRIVACY.md](../PRIVACY.md) with a privacy contact. Provide the policy text
or a working link in the app too. Test both without authentication.

## Permission Rationale

- `ACCESS_MOCK_LOCATION`: in both release distributions, the release overlay
  makes the external GNSS provider discoverable in Android Developer options.
  The lint exception applies to this declaration only. The user must select
  the app there and enable Mock GPS. The permission does not read the phone's
  location or authorize publishing on its own. Disclose this feature in the
  listing: "Optionally share the attached GNSS receiver's position with other
  location apps through Android's mock GPS provider while recording."
  Verify the picker, opt-in and teardown on the Play-installed app.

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

1. Require the successful GitHub Actions `build` aggregate for the exact SHA,
   including the diff, full specification and security checks.
2. Confirm both distribution compilations and the complete JVM suites ran.
3. Check native tests and both release APK and lint results.
4. Use the Actions-validated Google Play AAB, sign that same file with the
   upload key and verify the signed artifact per [GPLAY.md](../GPLAY.md).
   Never submit a sideload bundle.
5. Install the release build on at least one Android 13+ device and verify
   notification permission flow before Play upload.
6. Verify a plain rover recording, rover + NTRIP recording, session ZIP share
   and settings backup import/export. Include real TLS correction intake and
   TLS source upload with compatible casters. Test password-free and consented
   password restore to a fresh installation, including an expired share URI.
7. Confirm `third-party-licenses.md`, `../PRIVACY.md`, `../SECURITY.md` and
   Play Data safety answers match the shipped build.
