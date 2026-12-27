# Stable Sideload Signing

Android accepts an update only when the package name and signing identity match
the installed app, and its version code is not older. Windows Android Studio
debug builds reuse that machine's debug keystore. GitHub-hosted runners do not
provide a durable debug key: the earlier RC3 and RC4 APKs had different
certificates and therefore could not update one another.

## Release Contract

The GitHub sideload APK workflow stages only
non-debuggable development, RC17, RC18, RC19 and 1.0 builds with the same dedicated persistent sideload
key. Signing a debug build does **not** turn it into a production/Play build.
The workflow has no fallback to ephemeral debug signing.
It verifies the resulting signature against a pinned public SHA-256 fingerprint
before uploading the APK, checksum and public signing-certificate receipt.

Source tags stay immutable. When rebuilding an older tag, the source comes from
that tag and signing tooling comes from the immutable workflow-dispatch commit.
Replacing an existing release asset changes its APK checksum, not its source
tag. Record the new checksum, certificate and signing-tooling commit in the
release notes; the public `.signing.txt` receipt records both source/tooling
commits and the certificate fingerprint.

The owner explicitly approved one exception on 2026-11-02: replace RC12's
source tag and APK once, from `d56d5d2` to tested `d1313d1`, to include the Stop
dialog follow-up. The signing identity and verification gates are unchanged.
`docs/releases/1.0-RC12.md` records the old and replacement source/checksum/build
evidence. This is not permission to move other tags or replace RC12 again.

The owner subsequently requested another RC12 rerelease specifically for visible
Stop-dialog button separation. Decision
`2026-11-02-rc12-button-separation-rerelease` permits this one additional
replacement from `d1313d1`; record the exact verified successor and retain prior
source/checksum/build history. Stable-key and verification gates remain mandatory.
It is not a general permission to replace release tags.

The first installation with this new key requires uninstalling installations
signed with a Windows debug key or earlier ephemeral CI key. Export settings
and recordings to a safe location outside app-owned storage first; uninstalling
may delete app-owned sessions and preferences. Future APKs signed with the
stable key can update in place. Never regenerate the key to solve a CI failure.
Ordinary Windows Android Studio debug builds still use that machine's debug
key. To update a stable-key installation from a local APK, sign that APK with
the same dedicated keystore rather than the default Windows debug key.

## Owner Provisioning

The owner must decide how the key is generated and make an independently
recoverable backup **before publication**. Keep private key material and
passwords outside the repository, including ignored shared-storage folders.
Use protected storage, an encrypted offline backup, and a password manager.
GitHub secrets cannot be downloaded later and are not a recoverable backup.

Recommended Windows procedure (PowerShell, with the Java `keytool` on PATH):

```powershell
keytool -genkeypair -keystore "$env:USERPROFILE\RtkCollectorSigning\sideload.p12" -storetype PKCS12 -alias rtkcollector-sideload -keyalg RSA -keysize 4096 -validity 10000
keytool -list -v -keystore "$env:USERPROFILE\RtkCollectorSigning\sideload.p12" -alias rtkcollector-sideload
```

Create the private directory first, use the interactive password prompts, and
record the certificate SHA-256 fingerprint. PKCS12 normally uses the same
password for the store and private key. Back up the keystore and recovery
information independently; verify the backup can be opened with `keytool`.
Do not send keystores or passwords in chat.

Keep these as repository Actions secrets. This lets the owner stage approved
test builds with the same installation identity without a second reviewer or
a per-branch key. Only grant write access to people trusted with the signing
material: [repository secrets are within the trust boundary of writers](https://docs.github.com/en/actions/reference/security/secure-use).
Owner-only dispatch checks in the current workflow do not constrain other
workflow revisions. Never dispatch an old tag's workflow or sign a branch
whose code and workflow you have not reviewed.

| Name | Value |
| --- | --- |
| `SIDELOAD_KEYSTORE_BASE64` | Base64-encoded keystore bytes (base64 is not encryption) |
| `SIDELOAD_STORE_PASSWORD` | Keystore password |
| `SIDELOAD_KEY_PASSWORD` | Private key password |
| `SIDELOAD_KEY_ALIAS` | `rtkcollector-sideload`, or the alias actually created |

Configure the repository Actions **variable** `SIDELOAD_CERT_SHA256` with the
public certificate fingerprint as 64 hexadecimal digits, without colons. The
workflow requires all values and rejects a signature that does not match this
pin. Limit repository write access because approved workflows can use signing
secrets. Never print private values in shell tracing, logs or command arguments.
The helper cleans up on ordinary exits, SIGINT and SIGTERM, and stops its signer
process group. A forced SIGKILL or host failure cannot execute cleanup; release
signing must therefore remain on ephemeral CI runners, never cached or uploaded.

## Stage A Development APK

Push a reviewed `codex/*`, `dev/*` or `test/*` branch, including one checked
out in a linked worktree. Only the pushed commit is built. For example, from
the worktree, as the repository owner:

```sh
gh workflow run release-debug-apk.yml --ref "$(git branch --show-current)" -f tag=development -f expected_sha="$(git rev-parse HEAD)"
```

This manual dispatch uses the workflow at the specified branch commit and
rejects a branch that has moved to another SHA before selection. The complete
read-only qualification must succeed before packaging and signing. Download
the staged artifact identified by that SHA from the Actions run. Compare
the recorded source commit, signing certificate and checksum before installing.
No tag, GitHub release or Play submission is created. The APK uses the same
application ID and key as normal sideload builds, not a separate sandbox.
Back up field data first; a higher test version code may prevent downgrading.

## Verify A Release

1. Require the successful Actions `build` check on the exact commit before
   tagging. The current workflow resolves the tag once and runs the same
   full CI on that SHA without signing secrets. Only the qualified commit
   may proceed to the signing job; a changed tag or missing result blocks it.
2. Once this workflow is integrated, dispatch it **from main** with the
   supported tag and expected 40-character peeled source commit. RC16 and
   earlier lack the required release manifest and cannot qualify. Do not
   bypass current checks to rebuild a historical APK. The package runner
   hands off the APK, native source and license with a digest-bound manifest
   to a separate signing runner. Release artifacts are staged, never attached
   automatically.
   Verify the dispatch and source commits independently. Unknown tags fail;
   authorizing a new RC requires an explicit variant and version-code check.
3. Require a successful signing/verification step before release upload.
4. Download the APK, `.sha256` and `.signing.txt` assets independently.
5. Run `sha256sum -c <apk>.sha256` and Android SDK
   `apksigner verify --verbose --print-certs <apk>`.
6. Compare the certificate fingerprint to `SIDELOAD_CERT_SHA256` and the public
   signing receipt, then repeat in a separate workflow run to prove continuity.
7. On Android, verify a subsequent higher-version APK updates in place without
   losing settings or recordings. Never describe matching certificates alone
   as a completed device-update test.

## Field-test RC18 before GitHub 1.0

After checking Android CI on the release branch and specification CI on
the immutable candidate tag, run twice with its reviewed full commit:
`gh workflow run release-debug-apk.yml --ref main -f tag=v1.0-RC18 -f expected_sha=REVIEWED_SHA`.
This stages release assets only. Confirm the source receipt matches the
peeled tag and the tooling receipt matches the approved main commit.
Publish one verified set of six files as a GitHub **prerelease**, not as latest.
See the [device checklist](releases/1.0-RC18.md). Keep the selected APK and its
SHA-256 for promotion. Do not tag 1.0 or upload to Play during this step.

## Stage and publish GitHub 1.0

Use only a qualified commit carrying the current workflow. If code or
build inputs change, stage and test a new candidate before publication.

1. Require green CI on the candidate before integrating into `main`. Recheck Android and
   specification CI at the exact final commit. Confirm that the independent
   signing-key backup remains accessible and that `v1.0` is unused.
2. Dispatch `gh workflow run release-debug-apk.yml --ref main -f tag=v1.0 -f expected_sha=REVIEWED_SHA`.
   Here `v1.0` is a staging request, **not** an existing tag. The workflow
   checks out the dispatch SHA, builds `:app:assembleSideloadRelease`, checks
   the package, version, debug flag and both native ABIs, and stages the APK,
   SHA-256 and signing receipt as a workflow artifact. It does not publish.
3. Compare both receipt commits with the approved SHA. Repeat on the same
   commit and verify both signatures and checksums as above. Independently
   check the signed APK using `apkanalyzer manifest` (application-id
   `org.rtkcollector.app`, version-name `1.0`, version-code `20`, debuggable
   `false`). Test the exact publication APK over a backed-up matching-key
   RC17 installation and on a clean device. Check retained settings and
   recordings, USB record/reconnect/stop, NTRIP, export and RTKLIB replay.
   Verify Android's mock location picker, opt-in publishing and Stop teardown.
4. Only after acceptance, tag the verified SHA as `v1.0`. Use
   `docs/releases/1.0.md` for a draft GitHub release. Attach the exact tested
   APK, its checksum and receipt, plus all three `rtklib-ex-*` / `rtklib-ex.sha256`
   files from the same run. Check the source links,
   native source availability and the downloaded draft files, then publish
   as the latest stable release. Do not rebuild after testing, replace an RC
   tag, or repurpose an RC debug APK.

## Google Play Is Separate

This change does not enroll a key with Play or change the Play upload key.
Whether to supply this same app-signing key to Play is an explicit owner
decision. If Play uses a different app-signing key, switching between sideload
and Play installs with the same package name requires a reinstall. If matching
distribution identities are desired, supply the existing key during initial
Play App Signing enrollment; use a separate upload key for Play submissions.
See [Android signing guidance](https://developer.android.com/studio/publish/app-signing)
and [GitHub Actions secrets](https://docs.github.com/en/actions/concepts/security/secrets).
