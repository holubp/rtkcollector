# Google Play Release Runbook

This is the operational runbook for publishing RtkCollector through Google
Play. It complements, rather than replaces, the release source documents:

- [docs/play-publication.md](docs/play-publication.md) is the app-specific
  declaration checklist.
- [PRIVACY.md](PRIVACY.md) is the privacy-policy source text.
- [docs/specification/publication-readiness.md](docs/specification/publication-readiness.md)
  contains the normative publication requirements.

Use the current wording in Play Console as the final authority. Google changes
Console fields and policy requirements independently of this repository.

## Scope And Current Preconditions

RtkCollector is an external USB GNSS receiver application. It records receiver
data locally and can connect to user-configured NTRIP casters. It does not use
advertising, analytics, crash-reporting or an RtkCollector-operated backend.

Do **not** upload the debug APK attached to a GitHub release. Google Play
requires a release-signed Android App Bundle (`.aab`), not a debug-signed APK.

Before starting, resolve these repository-specific prerequisites:

1. Work from a clean, reviewed commit that is aligned with `origin/main`.
   Do not build from a dirty checkout or from a branch that is behind the
   intended release commit.
2. Set a new, monotonically increasing `versionCode` and the intended
   `versionName` in `app/build.gradle.kts`. Google Play will reject a bundle
   whose version code has already been uploaded for `org.rtkcollector.app`.
3. Tag and record the exact source commit that produced the bundle.
4. Review `PRIVACY.md`, `SECURITY.md`, `docs/play-publication.md`, and
   `docs/third-party-licenses.md` against that exact build.
5. Before an upload, publish a privacy-policy web page at a public, active,
   non-geo-fenced, non-PDF URL. It must identify the app or the Play developer
   entity, include a privacy contact method, and be reachable without login.
   The repository `PRIVACY.md` is source text, not by itself a Play-ready URL.
6. Ensure the app itself exposes the same privacy policy by link or text. This
   is a separate Play requirement; do not assume that a store-listing link is
   sufficient.

### NTRIP Transport Gate

Both variants default to TLS with Android system trust and hostname verification
for correction, sourcetable and source-upload routes. Users can explicitly select
plaintext NTRIP/TCP in either variant; this exposes credentials and optional GGA
position. Invalid/untrusted TLS is unsupported and TLS failure never falls back
to plaintext. Play Data safety answers must describe this optional transmission
accurately. Do not submit until the exact Play build has
passed full-host flavor tests, real TLS correction and source-upload checks,
signed-AAB validation and Data safety review. Do not claim all NTRIP transfers
are encrypted when the user may select plaintext.

**Play policy blocker:** Google's [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311)
includes authentication information and device location among personal and
sensitive data and requires modern cryptography for their transmission. The
[Data safety guidance](https://support.google.com/googleplay/android-developer/answer/10787469)
requires the encryption declaration to cover all applicable off-device data.
The app's optional plaintext credentials/GGA may therefore prevent Play approval;
answering "No" to encryption does not itself waive the User Data policy.
Do not submit the Play AAB until this policy conflict is resolved through
authoritative Play review or a changed Play transport policy. This does not
affect source or debug-sideload releases, which retain their own test, CI and
signing gates.

## 1. Create And Verify The Developer Account

1. Go to [Play Console](https://play.google.com/console/) using the Google
   account that should own RtkCollector.
2. Accept the Developer Distribution Agreement and Play Console terms.
3. Pay the one-time USD 25 registration fee.
4. Select the account type deliberately:
   - Choose **Personal** for an individual author/hobbyist account.
   - Choose **Organization** only when publishing for an organization or
     business. Google requires organization verification and normally a D-U-N-S
     number.
5. Complete the requested identity, contact, and payments-profile verification.
   Use contact information that will remain controlled by the account owner.
   For a personal account, complete Play Console device verification when
   prompted using the account owner's eligible physical Android device. For an
   organization, complete the requested website, identity, organization and
   payments-profile verification using information that matches the legal
   entity; obtain a D-U-N-S number when the Console requires one.
6. Enable strong security on the Google account, including two-step
   verification, and keep account-owner recovery information current.
7. In Play Console, add only trusted users with the minimum role necessary.
   Keep account ownership separate from routine release work where practical.

Account type is not a cosmetic choice. A personal account created after
2023-11-13 must complete Play's closed-testing requirement before production
access is enabled.

## 2. Obtain The Qualified Actions Build

1. Use **Android / Kotlin Bootstrap** on GitHub Actions for the exact reviewed
   release commit. Require the successful `build` aggregate, not just a
   green packaging job. Keep the SHA, run URL and reports. The hosted jobs
   use JDK 21, the pinned RTKLIB-EX snapshot and a clean Android build.
2. Check both test source sets, all JVM suites, specification assurance,
   security checks, native tests, both flavors' lint and APK checks, and
   the Google Play `:app:validateGooglePlayReleaseBundle` step. It builds
   the unsigned bundle and checks for RTKLIB on both supported ABIs.
3. The qualification bundle identifies itself as development and is not the
   release bundle to sign. For an authorized release, download the release
   staging artifact and extract it into an empty directory on the trusted
   signing machine. Set the exact validated tag and qualified source SHA from
   that release record. Keep the matching reviewed dispatcher revision of
   `tools/verify_build_identity.py` on the signing machine.

   ```powershell
   $ReleaseTag = "REPLACE_WITH_EXACT_RELEASE_TAG"
   $QualifiedSha = "REPLACE_WITH_QUALIFIED_SOURCE_SHA"
   $ReleaseLabel = if ($ReleaseTag -eq "development") { "development" } else { $ReleaseTag.Substring(1) }
   $StagedAab = Resolve-Path ".\rtkcollector-$ReleaseTag-googleplay-unsigned.aab"
   Get-Content .\googleplay.sha256
   Get-FileHash $StagedAab -Algorithm SHA256
   Get-FileHash .\aab-identity.json -Algorithm SHA256
   ```

   Compare both computed hashes with their entries in `googleplay.sha256` and
   stop on any mismatch. Verify the same staged file before signing:

   ```powershell
   python .\verify_build_identity.py verify --expected .\aab-identity.json --archive $StagedAab --kind aab --label $ReleaseLabel --sha $QualifiedSha --flavor googlePlay --build-type release
   ```

   Stop if verification fails. Never substitute a qualification bundle,
   workstation build, debug APK or artifact from another SHA.
4. Verify `applicationId = "org.rtkcollector.app"` in `app/build.gradle.kts`.
   Confirm the actual signed manifest separately in Step 4.

## 3. Create And Protect The Upload Key

GitHub sideload signing uses a persistent distribution key; see
[Stable Sideload Signing](docs/sideload-signing.md). This is not the Play upload
key and does not automatically enroll a Play app-signing key. Decide whether
Play should use that same distribution identity before initial enrollment;
otherwise moving between sideload and Play installs requires a reinstall.

Google Play App Signing is required for a new Play app. Google then signs
the APKs delivered to users. Use a separate **upload key** to authenticate
uploads. Signing the existing artifact is a manual owner action, not a build.

1. On a trusted machine with a JDK, locate the existing upload keystore and
   confirm its certificate fingerprint against your Play registration.
2. Only for first enrollment, if a new upload key is needed, use
   `keytool -genkeypair -keystore play-upload.p12 -storetype PKCS12 -alias upload -keyalg RSA -keysize 3072 -validity 10000`.
   Enter a strong password at the interactive prompt.
3. Inspect the upload certificate with
   `keytool -list -v -keystore play-upload.p12 -alias upload` and record its SHA-256.
4. Store the keystore and its recovery information outside the repository, in
   encrypted storage with an independently recoverable backup. Store passwords
   in a password manager. Never commit a `.jks`, `.keystore`, passwords,
   `key.properties`, or signing configuration containing secrets.
5. Keep the upload key separate from any GitHub/debug signing material. A lost
   upload key can be reset through Play Console; careless key handling still
   delays releases.

Keep the Play upload key out of GitHub Actions and out of the repository.

## 4. Sign And Verify The Qualified AAB

1. Use the verified unsigned file from Step 2. Do not rebuild it. Use the
   actual path to your upload keystore and its alias in place of the examples.
2. [Sign the existing bundle](https://developer.android.com/build/building-cmdline)
   as a separate file using the JDK, entering passwords at the prompt:

   ```powershell
   jarsigner -keystore C:\Secure\play-upload.p12 -signedjar rtkcollector-play-signed.aab $StagedAab upload
   ```

3. Inspect the signature and compare its certificate fingerprint with the
   registered upload certificate. Stop if signing, identity or verification
   fails. Keep the signed SHA-256 separately from the unsigned checksum.

   ```powershell
   $bundle = Resolve-Path .\rtkcollector-play-signed.aab
   jarsigner -verify -verbose -certs $bundle
   keytool -printcert -jarfile $bundle
   Get-FileHash $bundle -Algorithm SHA256
   ```

   After signing, without providing the upload key or its passwords to the
   verifier, compare the embedded record with the staged expected record using
   the trusted dispatcher tool using the same label and qualified SHA:

   ```powershell
   python .\verify_build_identity.py verify --expected .\aab-identity.json --archive $bundle --kind aab --label $ReleaseLabel --sha $QualifiedSha --flavor googlePlay --build-type release
   ```

   Stop if the record is missing or differs. This check is separate from
   certificate verification and does not upload the bundle.

4. Inspect the exact signed file with a trusted `bundletool` JAR. Retain the
   output, confirm the package is `org.rtkcollector.app`, and verify version
   code, permissions and manifest. Upload this file to Internal testing;
   use Play-delivered APKs for device testing. Do not swap artifacts.

   ```powershell
   java -jar C:\Tools\bundletool.jar validate --bundle=$bundle
   java -jar C:\Tools\bundletool.jar dump manifest --bundle=$bundle
   ```

5. Verify 16 KB page-size compatibility in the final native artifacts and run a
   release APK generated from the signed AAB on an Android 15+ 16 KB-page-size
   device or emulator. Exercise an RTKLIB-enabled route, not only app startup.
   The CMake configuration and the presence of `.so` files are not sufficient
   evidence of final-package compatibility.
6. Test the generated release APKs on at least one Android 13+ physical device
   and one Android 15+ physical device. The required manual checks are:
   - deny and allow notification permission, confirming that recording never
     silently continues without a foreground notification;
   - plain rover recording with a supported external USB receiver;
   - rover recording with NTRIP corrections;
   - session archive sharing;
   - settings backup export/import, including the default no-password export;
   - background/screen-off recording and reconnect behaviour;
   - a long-running USB recording test on Android 15+, verifying that capture
     uses `connectedDevice`, not time-limited `dataSync`; test USB detach/reconnect
     with visual/acoustic alarms, and terminal alarm Stop/acknowledgement. Verify
     raw data preservation and that alarm delivery never blocks finalization.
7. Preserve the AAB's SHA-256, source commit, version code, version name,
   signing certificate fingerprint, test devices, and test outcome in the
   release record.

An AAB cannot be installed directly. Install an APK set generated from it, or
use the Internal testing track, to test the same Play-delivery path.

## 5. Create The Play App

1. In Play Console choose **All apps > Create app**.
2. Enter the public app name, default language, app/game type, free/paid
   setting, and required declarations. Start as **free** unless a paid-business
   decision has been made; a free app cannot later be changed to paid.
3. Upload the verified signed AAB to **Internal testing** first. Complete the
   required Play App Signing enrollment and retain both upload and app-signing
   certificate fingerprints.
4. Complete the store listing with truthful material:
   - concise and full descriptions that say RtkCollector requires a compatible
     external USB GNSS receiver;
   - screenshots made from the actual shipped build, showing the real
     receiver/NTRIP workflow rather than mock data;
   - app icon, feature graphic, category, contact email, and support URL;
   - the public privacy-policy URL from the preconditions above.
5. Do not promise survey-grade accuracy, universal receiver compatibility,
   encryption for sideload compatibility modes, or phone-internal-GNSS support.
   The listing must match the actual release build and hardware limitations.

## 6. Complete App Content And Data Safety

Use `docs/play-publication.md` as the source inventory, then re-check every
answer against the uploaded AAB and its dependencies. Do not reuse answers from
an older release without review.

For this app, explicitly review these facts in the current Data safety form:

| App behaviour | Required review point |
| --- | --- |
| Receiver-derived precise position | Stored locally in session artifacts; optionally transmitted to a user-selected NTRIP caster as GGA for VRS. This is off-device collection when enabled. |
| Android phone position | Optional foreground-only fallback on the NTRIP switching screen. Approximate first; an explicit retry can request Precise. The phone fix is used locally for distance ranking and is never retained or transmitted. |
| NTRIP username and password | Stored locally; transmitted to the selected caster for authentication. This is off-device collection when enabled. |
| USB receiver identifiers and configuration | Stored locally in settings/session metadata for functionality. |
| Session ZIPs and settings backups | Shared only when the user explicitly invokes Android sharing. Plaintext-password export is opt-in. |
| Analytics, ads, crash reporting | None are intentionally included; re-check the final dependency graph. |
| Network security | TLS uses normal system trust and hostname verification; explicit plaintext is available in both variants and exposes credentials and optional GGA position. Invalid TLS is unsupported. Real caster and shipped-bundle validation remain publication gates. |
| Firmware | USB version lookup is offline. Optional **Check firmware archive** requests a public UM980 listing over HTTPS. Review GitHub request metadata (including IP) in Data safety. No firmware version, serial number, position or credentials are sent. |

Treat transmission to an external NTRIP provider as **collection** in Data
Safety whenever the user enables it, including when the provider is a third
party. Mark the collection optional only if NTRIP/GGA is genuinely opt-in.
Assess the separate sharing question using the current Console definitions and
the actual caster relationship; a user-initiated transfer may affect that
answer, but never removes the collection disclosure. Keep the answer consistent
with the privacy policy and the exact shipped transport.

Complete all other App content declarations truthfully:

1. **App access:** there is no RtkCollector account login. Explain that a
   compatible USB receiver and optional NTRIP credentials are needed for
   hardware-specific flows. Give reviewers a reusable non-production test
   endpoint and credentials, or a genuinely accessible public test stream, for
   every authenticated flow needed to review the release. Include concise setup
   steps and a short video; do not provide private or production credentials.
2. **Ads:** declare no ads, unless the shipped build changes.
3. **Content rating:** complete the questionnaire based on actual app content.
4. **Target audience and content:** select the real intended audience; do not
   market the app to children.
5. **Permissions and foreground services:** confirm the release manifest only
   requests `INTERNET`, the normal connected-device eligibility permission
   `CHANGE_NETWORK_STATE`, notification, wake-lock, `ACCESS_MOCK_LOCATION` for
   external receiver output, and
   `connectedDevice|mediaPlayback` foreground-service capabilities described in
   `docs/play-publication.md`. Complete the required foreground-service
   declaration for both types before review: declared type, user-facing core
   use case, why it cannot be deferred or interrupted, and a short video showing
   user-initiated USB recording with its persistent foreground notification,
   configured acoustic recording alarms and their automatic recovery/Stop.
   Document optional external GPS output in the listing and reviewer notes.
   With a USB receiver, select RtkCollector under Developer options > Select
   mock location app, enable Mock GPS, and confirm fresh fixes in a compatible
   second app. Confirm that stopping removes the provider and that denying
   mock access leaves receiver recording intact. Test the Play-delivered build.

## 7. Test Through Google Play

1. Use Internal testing for the first installation and smoke test. It is fast,
   but it does not satisfy the production-access requirement for new personal
   accounts.
2. Create a Closed testing track after app setup is complete. Add testers via
   an email list or Google Group and give them the opt-in link.
3. For a personal developer account created after 2023-11-13, retain at least
   **12 testers continuously opted in for 14 consecutive days** before applying
   for production access. A tester who opts out and opts in again restarts their
   own continuous period.
4. Ask testers to use their own compatible hardware where possible and capture
   structured feedback: Android/device version, receiver model, USB adapter,
   workflow, NTRIP behaviour, recording start/stop, session sharing, and any
   crash or raw-data concern.
5. Monitor the Play pre-launch report, Android vitals, policy messages, and
   tester feedback. Fix confirmed issues in a new version code and re-run the
   complete release process.
6. When eligible, select **Apply for production access** in Play Console and
   answer the questions about testing, app design, and production readiness
   honestly.

## 8. Production Rollout And Every Update

1. Create a Production release only after production access, required App
   content, Data safety, privacy policy, listing, and testing are all complete.
2. Promote the same verified AAB that completed testing. Upload a new version
   code only when the artifact changes; then repeat the complete validation and
   testing path for that new artifact. Prepare concise release notes.
3. For the first production release, select the intended countries/regions and
   complete the initial production rollout. Use staged rollout controls for
   later production updates, then watch Android vitals and incoming reports
   before increasing reach.
4. For every update, repeat the release validation, native-library check,
   privacy/Data safety review, permission/foreground-service review, and
   release-device smoke tests. Changing an NTRIP transport, a data export path,
   a dependency, a permission, or an external service can change Play answers.

## Release Record Template

Keep this alongside the release tag or in the release notes:

```text
Source commit:
Git tag:
versionName / versionCode:
AAB SHA-256:
Upload certificate SHA-256:
RTKLIB-EX snapshot commit:
Android Studio / AGP / NDK versions:
Repository gate log:
Signed-AAB validation and manifest check:
16 KB native-package and device test:
Devices and Android versions tested:
Manual workflow results:
Play track and rollout date:
Data safety / App content reviewer:
```

## Authoritative References

Reviewed 2026-09-23. Re-check these before a real upload:

- [Create and set up an app](https://support.google.com/googleplay/android-developer/answer/9859152)
- [Account types and verification](https://support.google.com/googleplay/android-developer/answer/13634885)
- [Testing requirements for new personal accounts](https://support.google.com/googleplay/android-developer/answer/14151465)
- [Prepare an app for review](https://support.google.com/googleplay/android-developer/answer/9859455)
- [Google Play User Data policy and Data safety](https://support.google.com/googleplay/android-developer/answer/10144311)
- [Complete the Data safety form](https://support.google.com/googleplay/android-developer/answer/10787469)
- [Declare app permissions](https://support.google.com/googleplay/android-developer/answer/9214102)
- [Foreground service declarations and review material](https://support.google.com/googleplay/android-developer/answer/13392821)
- [Android App Signing](https://developer.android.com/studio/publish/app-signing)
- [Build an Android App Bundle](https://developer.android.com/build/build-for-release)
- [Foreground service timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout)
- [Support 16 KB page sizes](https://developer.android.com/guide/practices/page-sizes)
- [Staged production rollouts](https://support.google.com/googleplay/android-developer/answer/6346149)
