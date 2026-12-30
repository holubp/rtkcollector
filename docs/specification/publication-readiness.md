# Publication Readiness Requirements

This file contains requirements for Google Play and similar public Android
release channels. These requirements complement the runtime, security and
workflow specifications; they do not weaken recording architecture rules.

Installed build identity and evidence for the stamped APK/AAB record are
specified in [ANDROID-DIAGNOSTICS-006](android-runtime.md#android-diagnostics-006-immutable-installed-build-information).
That record is additional to native-library qualification, exact-candidate CI
and signing evidence; it does not authorize promotion or replace those gates.

### RELEASE-SIGN-001: Stable Sideload Update Identity

Status: Normative

Coverage kind: process

Published GitHub sideload APKs MUST use a persistent owner-provisioned signing
key, independent of runner-generated Android debug certificates. Publication
MUST fail if signing credentials or the pinned public certificate SHA-256 are
absent, if signing/verification fails, or if the final APK does not have exactly
one signer matching that pin. Source APK inputs and immutable source tags MUST
remain unchanged. Current reviewed signing tooling MAY re-sign an APK rebuilt
from an older approved source tag; its workflow commit and final certificate
and checksum MUST be available for independent artifact verification.

One exception is authorized by owner decision
`2026-11-02-rc12-owner-approved-replacement`: `v1.0-RC12` MAY be replaced once
from source `d56d5d26905c3543bf1e05c7b2e5b7182861c616` to verified source
`d1313d1ce90dabc6c47e4afb14ce8481a40f312c` for the Stop-dialog follow-up.
The prior and replacement source identities, APK checksums and rebuild/signing
receipts MUST remain recorded in release history. This exception MUST retain
the stable signing identity and all artifact-verification gates, and MUST NOT
authorize replacement of other tags or further RC12 source changes.

A subsequent explicit owner request, decision
`2026-11-02-rc12-button-separation-rerelease`, authorizes one additional RC12
replacement from `d1313d1ce90dabc6c47e4afb14ce8481a40f312c` with the verified
Stop-dialog button-spacing follow-up. The exact successor source commit MUST
be recorded in release history before publication. The same stable signing,
history and verification obligations apply. This authorization is limited to
that spacing fix, its tests and assurance/release records; it grants no further
tag replacements or unrelated runtime changes.

Private keystores/passwords MUST NOT enter Git, public release assets, logs or
command arguments. Temporary decoded keystores MUST be removed on ordinary
exits and catchable cancellation. Uncatchable termination (SIGKILL or host
failure) MUST rely on destruction of the ephemeral runner; private signing
material MUST NOT be retained in caches or uploaded as artifacts.
The owner MUST have a recoverable independent backup before publication. There
MUST NOT be a fallback to ephemeral signing or automatic key regeneration.
Users changing signing identities MUST be warned that a reinstall is required
and app-owned data must be exported first. Stable signing MUST NOT imply that a
debug build is a production build or that Google Play key enrollment is done.

Verification:
- Automated: `tools/test_sign_sideload_apk.py`; clean-host CI.
- Manual: downloaded checksum/signature match pinned public certificate across
  independent CI runs; a higher-version APK updates on Android without data loss.
- Owner: independently recoverable key backup before publication.

Traceability:
- Source: user decisions "start stable release key" (2026-09-26) and re-release
  with stable key (2026-09-29).
- Source: `docs/sideload-signing.md`.
- Source: owner selected option 2, explicitly replacing the existing RC12 tag
  and APK as a one-off exception (2026-11-02).
- Source: owner explicitly requested separated Stop-dialog buttons and another
  RC12 rerelease (2026-11-02).

Provenance: AGENTS.md; docs/superpowers/plan-status.md; docs/superpowers/plans/2026-10-30-rc10-specification-assurance.md

Evidence obligations: EV-RELEASE-SIGN-001-AUTO, EV-RELEASE-SIGN-001-MANUAL, EV-RELEASE-SIGN-001-OWNER

## Publication Disclosure

### PLAY-DISCLOSURE-001: Privacy Policy And Play Checklist Are Release Sources

Status: Normative

Coverage kind: documentation

Every Google Play release MUST have repository-tracked privacy and publication
checklist sources. The Play listing, Data safety answers, foreground-service
declarations and permission declarations MUST be derived from those sources and
reviewed against the shipped APK/AAB.

Rationale:
Publication statements must match the actual app build, not stale planning
documents.

Applies to:
- Google Play listing and release preparation.
- `PRIVACY.md`.
- `docs/play-publication.md`.

Verification:
- Review: privacy policy and Play checklist exist and match current code.
- Manual: compare Play Console answers with `docs/play-publication.md` before
  upload.

Traceability:
- Source: `docs/superpowers/plans/2026-06-14-google-play-readiness.md`.
- Source: `docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md`.

Provenance: AGENTS.md; PRIVACY.md; docs/play-publication.md; docs/third-party-licenses.md; docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md

Evidence obligations: EV-PLAY-DISCLOSURE-001-REVIEW, EV-PLAY-DISCLOSURE-001-MANUAL

### PLAY-DATA-001: Data Safety Claims Must Be Truthful Per Build

Status: Normative

Both build variants MUST permit explicitly selected plaintext correction download,
sourcetable fetch and source upload. TLS MUST use normal system trust and hostname
verification. Imported or stale unsafe TLS profiles MUST be blocked until the user
selects a supported transport. The app MUST never downgrade failed TLS to plaintext.
Data safety answers MUST reflect that the shipped `googlePlayRelease` AAB can send
credentials and optional GGA position without encryption when plaintext is selected.
Because [Google Play's User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311)
requires modern cryptography for personal
and sensitive data in transit, Play publication MUST remain blocked until the
plaintext-credential/GGA policy conflict is resolved by an authoritative Play
decision or a separately approved change of the Play transport contract. An
accurate Data safety declaration alone MUST NOT be treated as policy clearance.

Rationale:
NTRIP deployments commonly use cleartext TCP. False blanket encryption claims
or an incorrect release variant would be a publication compliance failure.

Applies to:
- NTRIP correction download.
- NTRIP source upload.
- Play Data safety answers.

Verification:
- Automated/build: both flavor unit tests and compiles on a full Android host;
  inspect the exact `:app:bundleGooglePlayRelease` artifact and policy paths.
- Manual: verify TLS correction intake and source upload with real compatible
  casters; compare Play Data safety answers with that shipped build.

Traceability:
- Source: `docs/ntrip-and-corrections.md`.
- Source: `docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md`.
- Source: `docs/superpowers/specs/2026-09-23-ntrip-tls-design.md`.

Provenance: AGENTS.md; PRIVACY.md; docs/play-publication.md; docs/third-party-licenses.md; docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md

Evidence obligations: EV-PLAY-DATA-001-REVIEW, EV-PLAY-DATA-001-MANUAL, EV-PLAY-DATA-001-AUTO

## Permissions And Manifest

### PLAY-PERM-001: Release Manifest Uses Only Release-Justified Permissions

Status: Normative

The main release manifest MUST contain only permissions needed by shipped
release functionality and documented in the publication checklist. Debug-only
permissions MUST remain outside the main manifest. Both sideload and Google
Play releases MUST declare `ACCESS_MOCK_LOCATION` in the release overlay
so users can select RtkCollector as the external GNSS mock provider. Only
this declaration may suppress the MockLocation lint check. It MUST NOT grant
itself authorization: publishing requires Android's user selection and
enabled recording-scoped mock output. Denial MUST NOT interrupt raw recording.

Optional nearby-station ranking MAY request foreground coarse location under
ANDROID-DISCOVERY-001 and foreground precise location only after an explicit
eligible retry. No background location permission for ranking. Document
opt-in, local-only processing and denial
in operator, privacy and Play materials before shipping; it does not change
GGA or resolve the separate PLAY-DATA-001 publication blocker.

Rationale:
Mock output is an intentional operator feature, not a test injection.
The Android mock-app picker checks the declaration separately from the
user-controlled authorization. Other release permissions still need review.

Applies to:
- `app/src/main/AndroidManifest.xml`.
- `app/src/debug/AndroidManifest.xml`.
- `app/src/release/AndroidManifest.xml`.
- `docs/play-publication.md`.

Verification:
- Automated: verify both distribution release manifests, the narrow lint
  exception and absence of an application-level debug flag.
- Review: permission list matches documented rationale.
- Manual: Google Play pre-launch/report checks. Verify clean-install picker
  visibility, opt-in, denial, teardown and uninterrupted capture on both builds.

Traceability:
- Source: `docs/superpowers/plans/2026-06-14-google-play-readiness.md`.

Provenance: AGENTS.md; PRIVACY.md; docs/play-publication.md; docs/third-party-licenses.md; docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-PLAY-PERM-001-AUTO, EV-PLAY-PERM-001-REVIEW, EV-PLAY-PERM-001-MANUAL

### PLAY-NOTIFICATION-001: Recording Must Not Silently Start Without Visible Notification

Status: Normative

On Android versions that require runtime notification permission for foreground
service notifications, the app MUST handle notification permission before or
during recording start so that recording does not silently run without a visible
foreground-service notification. Permission denial MUST produce a user-visible
blocked or degraded start state rather than an invisible recording.

Rationale:
The recording service is long-running field software and its foreground
notification is part of Android background-operation safety.

Applies to:
- Recording start UI.
- `RecordingForegroundService`.
- Android 13+ notification permission flow.

Verification:
- Automated: permission policy tests where practical.
- Manual: deny notification permission on Android 13+ and confirm recording
  does not silently start without a foreground notification.

Traceability:
- Source: `docs/android-background-operation.md`.
- Source: `docs/superpowers/plans/2026-06-14-google-play-readiness.md`.

Provenance: AGENTS.md; PRIVACY.md; docs/play-publication.md; docs/third-party-licenses.md; docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md

Evidence obligations: EV-PLAY-NOTIFICATION-001-AUTO, EV-PLAY-NOTIFICATION-001-MANUAL

### PLAY-FGS-001: Foreground Service Type And Rationale Are Publication-Ready

Status: Normative

Every foreground service type used by the release manifest MUST have a
Play-facing rationale that describes the user-initiated recording or correction
routing work it supports. The app MUST NOT declare foreground service types
that are not used by release behaviour.

Rationale:
Foreground service declarations are reviewed by Android and Google Play.

Applies to:
- `app/src/main/AndroidManifest.xml`.
- Recording service declaration.
- `docs/play-publication.md`.

Verification:
- Review: manifest service types match service behaviour and publication
  rationale.
- Manual: release checklist review before Play upload.

Traceability:
- Source: `docs/superpowers/plans/2026-06-14-google-play-readiness.md`.

Provenance: AGENTS.md; PRIVACY.md; docs/play-publication.md; docs/third-party-licenses.md; docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md

Evidence obligations: EV-PLAY-FGS-001-REVIEW, EV-PLAY-FGS-001-MANUAL

## Secrets, Imports And Sharing

### PLAY-SECRETS-001: Settings Backup Sharing Handles Plaintext Password Risk

Status: Normative

Settings backup export MUST exclude plaintext passwords by default. If the user
explicitly includes plaintext passwords, the filename and UI MUST make that
risk visible, and temporary cache files used for sharing MUST be removed on a
best-effort basis after sharing.

Rationale:
Settings backups can contain operational credentials and are often shared
through third-party Android targets.

Applies to:
- Settings backup export.
- FileProvider cache.
- Security and user workflow documentation.

Verification:
- Automated: settings backup model and share-policy tests.
- Manual: export settings with and without plaintext passwords and inspect
  shared filenames/cache behaviour.

Traceability:
- Source: `docs/superpowers/plans/2026-06-14-google-play-readiness.md`.
- Source: `docs/superpowers/specs/2026-06-12-android-json-settings-import-design.md`.

Provenance: AGENTS.md; PRIVACY.md; docs/play-publication.md; docs/third-party-licenses.md; docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md

Evidence obligations: EV-PLAY-SECRETS-001-AUTO, EV-PLAY-SECRETS-001-MANUAL

### PLAY-IMPORT-001: External JSON Import Remains Explicit And Validated

Status: Normative

No settings-import entry point may auto-import settings. The app MUST accept
settings import through Android content/share intents, not broad browsable
`file:` view intents. Whether opened from the in-app picker or an external
intent, the app MUST validate the settings backup structure, show a confirmation
summary, warn about plaintext passwords and refuse writes while recording
before writing profiles or secrets.

Rationale:
External files are untrusted input and can arrive from broad Android share
targets.

Applies to:
- Settings import intent handling.
- Settings import confirmation UI.

Verification:
- Automated: import intent reader, manifest and validation tests.
- Manual: open valid and invalid JSON backups from Android Files/share targets.

Traceability:
- Source: `docs/superpowers/specs/2026-06-12-android-json-settings-import-design.md`.
- Source: `docs/superpowers/plans/2026-06-14-google-play-readiness.md`.

Provenance: AGENTS.md; PRIVACY.md; docs/play-publication.md; docs/third-party-licenses.md; docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md

Evidence obligations: EV-PLAY-IMPORT-001-AUTO, EV-PLAY-IMPORT-001-MANUAL

## Release Build And Licences

### PLAY-BUILD-001: Release Build Must Include Required Native Libraries

Status: Normative

Google Play release AAB/APK builds MUST fail rather than silently omitting
required native libraries such as the RTKLIB native backend when a workflow or
shipped feature depends on them.

A clean automated native build MUST provision the exact RTKLIB-EX commit
recorded in `third_party/rtklib-ex/snapshot.json`. It MUST NOT depend on the
ignored `third_party/rtklib-ex/upstream/` checkout already existing on a
developer machine.

Rationale:
Google Play builds must not differ from tested local functionality by missing
native backends.

Applies to:
- Gradle release tasks.
- RTKLIB native build integration.

Verification:
- Automated: release build input validation and AAB library-entry checks.
- Automated: clean CI provisions the pinned RTKLIB-EX snapshot before native
  debug assembly.
- Manual: full release AAB build on Windows Android Studio or CI.

Traceability:
- Source: `app/build.gradle.kts`.
- Source: `docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md`.

Provenance: AGENTS.md; PRIVACY.md; docs/play-publication.md; docs/third-party-licenses.md; docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md

Evidence obligations: EV-PLAY-BUILD-001-AUTO, EV-PLAY-BUILD-001-MANUAL

### PLAY-BUILD-002: GitHub Actions Qualification Before Integration And Release

Status: Normative

Dedicated development and testing branches MAY be pushed before checks pass,
including failing regression tests. Automated tests and builds MUST run on
GitHub-hosted Actions runners, never on a tablet and without a Codespaces
dependency. Development pushes and pull requests MUST trigger CI. Integration
(including main) and release MUST require successful CI for the exact candidate.
Missing, pending, skipped, cancelled, failed or stale checks MUST NOT qualify.
Release signing and publication MUST wait for successful qualification of the
selected source commit. A development push does not authorize either action.

A clean checkout MUST compile the app JVM and instrumentation test source sets
through the standard compatibility aliases and run the complete JVM suite,
including Robolectric and both distribution variants. Production compilation
or Gradle dry-runs alone MUST NOT qualify. Test sources, resources, fixtures
and gate scripts MUST be tracked; include ignored files in the contributor
input inventory. CI MUST reject untracked test inputs in its checkout and
start from clean Gradle outputs. Retained constrained-host exclusion lists
MUST match the exact Robolectric test classes and JVM-module task lists MUST
cover every test-bearing module; constrained runs cannot replace CI.

All specification, regression, native, formatting, security, signing and
release-variant checks MUST remain blocking for promotion. Pending specification
approval MUST NOT prevent independent compilation and regression feedback.
Trusted-base checks and owner review remain mandatory for external PRs.

CI MUST execute unit tests before independent native APK assembly. A missing
native source checkout or native compiler failure MUST NOT cause the test step
to be skipped. CI MUST retain machine-readable test results and readable test
reports even when tests fail, and failed-test logs MUST include full exception
details.

Rationale:
Missing test dependencies and stale test APIs have repeatedly reached shared
branches when only production compilation or Gradle task selection was checked.

Applies to:
- Contributor and agent development branches, integration and release.
- Android CI and Gradle compatibility aliases.

Verification:
- Automated: `tools/test_check_android_test_compilation.py` and
  `tools/test_sign_sideload_apk.py`.
- Automated: `.github/workflows/android.yml` runs the full-host gate, checks
  every required job and retains reports on failure.
- Automated: `.github/workflows/release-debug-apk.yml` qualifies the selected
  SHA before signing.

Traceability:
- Source: `tools/check_android_test_compilation.py`.
- Source: `.github/workflows/android.yml`.

Provenance: AGENTS.md; PRIVACY.md; docs/play-publication.md; docs/third-party-licenses.md; docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md

Evidence obligations: EV-PLAY-BUILD-002-AUTO

### PLAY-LICENSE-001: Third-Party Licence Documentation Matches Release Dependencies

Status: Normative

Before every Play release, third-party licence documentation MUST be reviewed
against the release dependency graph and native source bundle obligations.
Runtime dependencies, test/build dependencies relevant to source distribution,
and RTKLIB-EX licence/source-offer obligations MUST be documented.

Rationale:
RtkCollector is GPL-3.0-or-later and release artifacts include third-party
Android and native components.

Applies to:
- `docs/third-party-licenses.md`.
- Release checklist.

Verification:
- Automated: Gradle dependency report captured on release host where practical.
- Review: licence document covers current release dependency graph.
- Manual: release checklist confirms licence review.

Traceability:
- Source: `docs/superpowers/plans/2026-06-14-google-play-readiness.md`.

Provenance: AGENTS.md; PRIVACY.md; docs/play-publication.md; docs/third-party-licenses.md; docs/superpowers/specs/2026-07-08-google-play-readiness-execution-design.md

Evidence obligations: EV-PLAY-LICENSE-001-REVIEW, EV-PLAY-LICENSE-001-MANUAL, EV-PLAY-LICENSE-001-AUTO
