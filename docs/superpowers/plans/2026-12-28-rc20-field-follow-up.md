# RC20 field follow-up and release checklist

Baseline: signed development artifact from `40d5d96`. Keep the prior APK
available for comparison. This checklist is not normative approval.

1. **Discovery and authentication** (SEC-NTRIP-TLS-001, SEC-NTRIP-OWNER-001,
   ANDROID-DISCOVERY-001/002, UI-SWITCH-001). Reproduce the legacy transport
   gate, give an actionable message, make explicit confirmation straightforward
   even when choosing the displayed mode, and preserve the committed owner and
   saved credential. Exercise username-only plaintext sourcetable and
   corrections with fake casters in CI. Show every caster failure even without
   position. Diagnose foreground phone fallback without weakening mock checks.
   Add persistent per-caster inclusion, enabled by default, to each caster
   editor. An All casters-only shortcut opens the same settings as a list of
   caster checkboxes. The current caster is always included and its checkbox
   is locked; any saved exclusion applies again once it stops being current.
   Exclusion affects only All casters results and requests;
   leave current/saved/live paths, credentials and routing unchanged. Test
   excluding and restoring a mirror while a correction stream is live.
2. **Dashboard** (UI-DASH-004 and setup requirements). Center the Mock GPS
   target and keep corner badges legible. Test neutral inapplicable Mountpoint
   and Upload tiles for plain rover, and Upload for a corrections-only rover,
   both idle and recording. Display descriptive setup names before and during
   recording, with a distinct modification marker. Show idle USB presence
   independently of the Device filter and saved setup while retaining strict,
   setup-specific preflight and explicit multi-device selection.
3. **Settings sets** (WF-BUILTIN-SETTINGS-001 and profile editor requirements).
   Distinguish built-ins, local copies and overrides in Menu and the compact
   Home picker; provide visible management buttons and a compact accessible
   reset action. Test reset with active and inactive factory rows, both
   persisted overrides and local applied choices. Compare legacy M8T
   dependencies before restoring any factory entry hidden by an ID collision.
   Do not discard user settings or infer behavior from names. Clarify the
   actual Mock GPS and RTKLIB settings when loading a modified set.
4. **Receiver positions and UM980 built-ins** (WF-SOLUTION-001 and receiver
   requirements). Verify supported onboard M8T solutions before RTKLIB
   produces a usable fix, without changing raw capture or mock routing by
   accident. Replay UM980 startup navigation to distinguish telemetry latency
   from presentation. Review the exported recommend, max-5 and max-15 command
   profiles for portable defaults. Keep the current default; no silent
   dynamic switchover. Specify UM980 rover NTRIP plus RTKLIB, temporary base
   using corrections plus source upload where valid, and Mock GPS variants.
   Do not embed local coordinates, caster endpoints or credentials.
5. **Firmware and diagnostics** (UI-FIRMWARE-001 and logging requirements).
   Warn on Home only with known UM980 version and confirmed newer applicable
   firmware. Dismiss temporarily or suppress for the installed firmware
   version, without a new unsolicited network query or recording-path work.
   Capture sanitized user-visible operation failures, including failed export,
   in verbose logs without logging secret or location values.
6. **Release**. Resolve affected normative requirements and bind approvals,
   capability map and evidence. Run GitHub Actions-only tests/builds (both
   variants, targeted regressions, full qualification and visual checks).
   Obtain independent Astra xhigh final review of exact input; fix and
   revalidate findings. Verify stable signing identity, installable APK and
   published checksum/commit. Publish a GitHub prerelease only after the
   publication and integration gates are satisfied. Keep any irreducible
   hardware checks narrow and report them separately.

Decision: the dedicated temporary-base casting template stages a user-selected
upload profile. The temporary rover receives corrections and can record or
average on site without an accepted coordinate and without sending anything
to the upload caster. On explicit acceptance, Base prepares the fixed-base
profile, carries the uploader, stops temporary recording and returns to Home.
The user must then press Start. The final choice supersedes the earlier idea
of transmitting directly from temporary-base mode. Ordinary built-ins keep
upload off.

Decision: approximate phone location remains the default fallback. Offer an
explicit Precise retry only while eligible foreground acquisition has not
produced a fix, and never transmit or retain that location.

## Evidence and checkpoint

- Thirteen field sessions finalized with matching received/saved counters:
  12,152,192 receiver bytes; 2,577,085 correction bytes. No reported capture
  write failure or diagnostics drop. Two M8T RTKLIB sessions produced status
  and output; this is not independent position-accuracy evidence.
- The diagnostic ZIP records two setup-specific USB start rejections between
  the M8T and UM980 sessions. It does not show a mid-recording disconnect.
- M8T emitted onboard DGPS fixes from the beginning of both RTKLIB trials.
  The UM980 plain-rover session had 2,624 initial BESTNAVB insufficient-
  observation records. The first valid SINGLE fix was at 14:01:42.050 UTC,
  about 134 seconds into the recording; the LED state does not establish a
  valid position before then.
- Affected plaintext entries use regular system trust but retain the legacy
  transport-choice guard. Sourcetable discovery fails before a network dial;
  reading a saved password does not authorize the transport. Keep the guard
  until the user explicitly confirms a supported choice.
- The no-position screen displayed only the first caster problem. Secondary
  problems were inside the position-dependent list. A Compose regression
  covers two caster failures without position.
- First development patch adds actionable transport-resolution errors, keeps
  the legacy guard, and adds a username-only regression. It also removes
  generic missing-value colors from the inapplicable mountpoint/upload cases,
  centers the Mock GPS target, preserves the recording settings label and
  marks modified names with `(+)`, makes profile management actions outlined,
  checks attached serial candidates for the idle presence indicator, and
  records sanitized settings-export failure in verbose diagnostics. These
  changes await GitHub CI and review.
- Export and screenshot show legacy M8T copies and a user-owned settings row
  occupying the factory RTKLIB preset ID. Installing a default solely when
  its ID is missing cannot supply both the factory choice and the user copy.
  The two surprising Mock GPS choices came from independent applied recording
  outputs that overrode their saved defaults. Older sets also use a custom
  bridge baud and a 5 Hz init profile. Preserve those configurations; the 5 Hz
  command profile already ships as an explicit option and should not replace
  the 1 Hz native USB factory defaults.
- The Unicore N4 1.4 manual documents the two reliability thresholds (4 is
  supported), CN0THD, MMPL, PVTALG and the ANTIJAM build requirement (UM980
  Build10110 or later). New profiles retain 2 Hz compressed observations and
  20 Hz BESTNAV. Keep them opt-in and retain the original configuration.
- Private logs, commands and backup remain out of Git and hosted CI. Use
  synthetic fixtures and document separately what the field evidence cannot
  establish.
- Hosted run 52319779797 compiled successfully and found a regression
  fixture issue: the test replaced the whole caster list, so its follow-up
  read also migrated a missing default, incrementing the setup revision.
  Keep the default in the fixture; the assertion that discovery-only edits
  preserve both revisions remains unchanged. Assurance was not qualified.
- Hosted run 52321306647 passed the corrected inclusion test and surfaced a
  migration case where an older preset label coexists with the new solution
  policy. Preserve the existing exact-shape migration under both policy labels.
  Firmware and active phone-fallback changes are subsequent; test them in the
  next hosted run rather than reusing earlier results.
- Hosted run 52323798345 found a compile error in the obsolete status callback
  on the AndroidX location listener. Remove that override and retest.
