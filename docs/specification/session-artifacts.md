# Session Artifact Requirements

## Lossless storage acceptance checks

For SESSION-FILES-001, SESSION-RTCM-001 and SESSION-ARCHIVE-003, check that
optional packing applies only after successful finalization. Compare every
packed entry to the corresponding original before retiring the loose copy.
Only a byte-identical correction mirror can be represented by its raw input
and digest. Keep raw RX, TX, correction input, events, metadata, base and
upload evidence, and live RTKLIB artifacts independent. A failed close,
unverified copy or missing input is not permission to discard an export.
Check restoration from Sessions without overwriting existing files. Distinguish
exact restoration from offline decoding, which cannot infer the interleaving
of independently produced quality rows.

## Session Files

### SESSION-FILES-001: Required Artifact Separation

Status: Normative

Sessions MUST distinguish receiver RX, app TX to receiver, correction input,
events, quality logs, generated solution exports and metadata as separate
artifacts.

Session events MUST retain the capture milestones defined in
ANDROID-DIAGNOSTICS-003 separately from RX, TX and correction payloads.
For new evidence, distinguish summarized repeats from actual truncation,
admission loss and write failures. Preserve critical-event admission and
historical counters as recorded; do not reinterpret older drop counts.

For the ARCH-RAW-001 exception, setup and session details MUST show
"No raw data · Cannot regenerate". Metadata MUST identify policy, formats,
source policy, received vs persisted counts, drops, interruptions and
actual artifacts. Discovery, recovery, ZIP, sharing and SAF MUST preserve
unique files, distinguish omission from damage, and disable regeneration
requiring missing inputs. Never synthesize observations from solutions.

The mock-enabled no-raw preset MUST independently save valid receiver
NAV-PVT positions as receiver-solution.nmea (GGA) throughout; do not invent
missing fixes. The non-mock no-raw preset defaults to RTKLIB files only.
The recording-output profile's receiver export flag controls this even on
copies. Live chip, permission, fallback and POS-only selection MUST NOT
change it. Preview actual outputs before Start.

Verification:
- Automated: copies with inverted mock enablement, invalid NAV-PVT, no
  corrections, reopen, packed and SAF sharing; compare artifact bytes.
- Automated: session writer and artifact model tests.
- Automated: session diagnostic milestones and repeat/loss accounting
  without altering payload bytes, including incomplete diagnostic tails.
- Manual: completed session contains expected files for selected recording
  outputs.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md; docs/superpowers/plans/2026-12-27-rc20.md; docs/superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md

Evidence obligations: EV-SESSION-FILES-001-AUTO, EV-SESSION-FILES-001-MANUAL

### SESSION-META-001: Session Metadata Records Workflow Context

Status: Normative

`session.json` SHOULD record workflow, receiver, correction-source, artifact,
solution-policy and validation context without embedding secret values. When a
solution policy profile is active, metadata SHOULD include the selected profile
identifier plus the screen and mock-location source policies.

Verification:
- Automated: session metadata writer tests.
- Review: metadata fields align with `docs/session-format.md`.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md

Evidence obligations: EV-SESSION-META-001-AUTO, EV-SESSION-META-001-REVIEW

## Generated Exports

### SESSION-NMEA-001: Generated NMEA Preserves Sub-Second UTC

Status: Normative

Generated `receiver-solution.nmea` MUST preserve sub-second UTC where source
telemetry provides it. It MUST NOT copy binary/noise fragments that merely look
like dollar-prefixed NMEA lines. Regeneration of NMEA for completed sessions
MUST update only `receiver-solution.nmea` from the receiver/in-device solution.
It MUST NOT overwrite RTKLIB real-time or postprocessed NMEA artifacts.

Verification:
- Automated: UM980 NMEA exporter/re-exporter tests; receiver-family NMEA
  regeneration tests; source-aware NMEA sharing tests.
- Manual: compare generated NMEA against known high-rate recording.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md

Evidence obligations: EV-SESSION-NMEA-001-AUTO, EV-SESSION-NMEA-001-MANUAL

### SESSION-RTCM-001: NTRIP RTCM Is Exportable

Status: Normative

When NTRIP correction recording is enabled, the session MUST retain correction
input bytes in a form usable by downstream post-processing tools.

Verification:
- Automated: correction-input raw/RTCM3 extraction tests.
- Manual: replay correction stream through the downstream pipeline.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md

Evidence obligations: EV-SESSION-RTCM-001-AUTO, EV-SESSION-RTCM-001-MANUAL

## Archive And Restore

### SESSION-ARCHIVE-001: Destructive Session Actions Reject Active Recording

Status: Normative

Archive and delete operations MUST reject the session currently owned by the
recording service at the operation boundary. They MUST NOT rely only on cached
Activity or dashboard state. The active session MUST remain protected across
Activity recreation while recording continues.

Verification:
- Automated: active-session registry tests and archive/delete entry-point
  tests for filesystem and SAF locations.
- Manual: recreate the Activity during recording and confirm the current
  session cannot be archived or deleted.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md

Evidence obligations: EV-SESSION-ARCHIVE-001-AUTO, EV-SESSION-ARCHIVE-001-MANUAL

### SESSION-ARCHIVE-004: Destructive Operations Lease The Session Atomically

Status: Normative

Archive and delete MUST acquire an atomic destructive-operation lease that
checks the session is inactive while acquiring the lease. Recording activation
MUST perform the corresponding lease check under the same registry
synchronisation. A destructive operation MUST retain its lease through the
destructive boundary, so activation cannot race between an initial inactive
check and source deletion.

Verification:
- Automated: `ActiveRecordingSessionRegistryTest` activation-at-delete-boundary
  test and filesystem/SAF destructive-operation tests.
- Review: all filesystem and SAF archive/delete entry points acquire the lease
  before destructive work.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md

Evidence obligations: EV-SESSION-ARCHIVE-004-AUTO, EV-SESSION-ARCHIVE-004-REVIEW

### SESSION-SHARE-001: Temporary Shares Reject Active Sessions At Execution

Status: Normative

Temporary ZIP and copied NMEA share exports MUST recheck the selected session
against the service-owned active-session registry inside the export operation,
immediately before opening source artifacts. They MUST NOT rely only on cached
browser capabilities or Activity state, and MUST reject rather than expose a
partial snapshot of an active recording.
Failed single-file or multi-file share preparation MUST remove temporary and
already-created cache outputs from that operation before reporting failure.

Verification:
- Automated: filesystem share tests and SAF share entry-point source tests.
- Manual: queue a share while recording starts and confirm no partial share is
  produced.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md

Evidence obligations: EV-SESSION-SHARE-001-AUTO, EV-SESSION-SHARE-001-MANUAL

### SESSION-ARCHIVE-002: Source Deletion Requires Content Verification

Status: Normative

Archiving MUST delete the source session only after the destination archive has
been reopened and verified against the source file set and contents. Restoring
MUST delete the source archive only after every restored file has been reopened
and verified against archive contents. Any verification or provider failure
MUST retain the authoritative source and may remove only newly created partial
output.

Verification:
- Automated: archive corruption, truncated-copy and restore verification tests.
- Manual: SAF provider failure test retains the original session or archive.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md

Evidence obligations: EV-SESSION-ARCHIVE-002-AUTO, EV-SESSION-ARCHIVE-002-MANUAL

### SESSION-ARCHIVE-003: Archive Import Is Bounded And Path-Safe

Status: Normative

Session ZIP inspection and restore MUST reject unsafe or duplicate paths and
MUST enforce explicit limits for entry count, path depth, per-entry expanded
bytes, cumulative expanded bytes and expansion ratio. SAF restore MUST preserve
safe nested paths or reject them before writing; it MUST NOT flatten different
entries onto the same basename.

Verification:
- Automated: traversal, duplicate-entry, excessive-depth, entry-count,
  expanded-size and compression-ratio tests.
- Review: filesystem and SAF restore use the same bounded archive policy.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md

Evidence obligations: EV-SESSION-ARCHIVE-003-AUTO, EV-SESSION-ARCHIVE-003-REVIEW

### SESSION-NMEA-002: SAF NMEA Replacement Is Rollback-Safe

Status: Normative

Regenerating `receiver-solution.nmea` through SAF MUST retain the previous valid
export until a non-empty replacement has been fully written and verified. A
provider rename, read, write or verification failure MUST surface an error and
MUST NOT report successful replacement after deleting the previous export.

Verification:
- Automated: replacement-state/helper tests and SAF action source review.
- Manual: provider without rename support preserves the old export on fallback
  failure.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md

Evidence obligations: EV-SESSION-NMEA-002-AUTO, EV-SESSION-NMEA-002-MANUAL

### SESSION-RTKLIB-001: RTKLIB Outputs Are Separate Advisory Artifacts

Status: Normative

When RTKLIB-EX real-time processing is enabled, RTKLIB-derived user-facing
solution output MUST be stored separately from receiver-derived solution output.
Advanced settings MUST offer RTKLIB output format: NMEA only, POS only,
NMEA + POS (default). Snapshot once at Start or regeneration for all
receivers and modes. Publish only selected live files (rtklib-solution.nmea,
rtklib-solution.pos) and their selected replay equivalents. Legacy profile
flags MUST NOT override this global choice or remain exposed as controls.
Format MUST NOT disable computation, change mock, receiver exports or
requested GPX. Stage and verify selected results before transactional
replacement; preserve prior results on cancellation or failure, never touch
unselected prior files, and identify actual results. Optional diagnostics
MAY be stored in `rtklib-status.jsonl`. These artifacts MUST NOT replace or modify
`receiver-rx.raw`, `correction-input.raw`, `receiver-solution.nmea` or
`receiver-solution.jsonl`. Completed-session RTKLIB postprocessing MAY create
additional artifacts such as `rtklib-postprocessed-forward.nmea` and
`rtklib-postprocessed-combined.nmea`. When completed-session postprocessing
converts RTCM3 correction input to base-station RINEX before calling RTKLIB
`postpos()`, it MUST use the converted base RINEX header as the reference
position source. If native real-time RTKLIB text output is unavailable and the
app synthesizes a minimal GGA sentence from a solution snapshot, it MUST NOT
write ellipsoidal height into the NMEA GGA mean-sea-level altitude field or
claim a zero geoid separation. These artifacts MUST be shared only when they
already exist and MUST NOT be implied by the receiver NMEA regeneration action.

Verification:
- Automated: workflow artifact validation and RTKLIB output writer tests.
- Manual: compare all format choices on UM980 and M8T live and replay;
  verify unselected prior results and independent tracks remain intact.

Provenance: AGENTS.md; docs/session-format.md; docs/architecture.md; docs/superpowers/specs/2026-06-11-session-browser-archive-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-SESSION-RTKLIB-001-AUTO, EV-SESSION-RTKLIB-001-MANUAL

### SESSION-UM980-REPLAY-001: Screened UM980 Rover Replay

Status: Normative

Completed filesystem UM980 kinematic sessions may explicitly request
three-frequency combined GPS/Galileo/BeiDou replay. Recover intact binary
frames after corrupt lengths or CRC failures without accepting invalid CRCs
or changing the capture. Publish the selected tuned NMEA and/or UTC POS separately
from saved-profile runs. Screening MAY use private temporary POS regardless
of publication format. Clean intermediates on every exit. NMEA only MUST
NOT publish or retire either POS. Preserve requested GPX and report each
candidate's screening decision.
Offline NMEA generation starts each recording with fresh RMC course
history; a low-speed epoch must not inherit another recording's course.
Regeneration, including failure, retry and an empty selection, preserves
all original RX, TX, correction, receiver solution, metadata, event,
quality and live diagnostic files byte for byte, including in ZIP shares.
Screened replay reads the original solution in either loose or packed
form, without restoring it first. Validate packed entry length and CRC
before publishing. A corrupt pack must not retire a previous track.
Resolve a deduplicated correction mirror only against the verified raw
input. Hold one session maintenance lease throughout replay.
Distinguish reconstructed JSON rows from live exports. Rebuilding missing
JSON from raw receiver data must not supply new screening evidence.

For the horizontal GPX, require Q1 or Q2, at least eight satellites,
absolute correction age at most one second, positive north/east sigmas
with root-sum-square at most 0.05 m, and an exact UTC BESTNAVB computed
NARROW_INT or PSRDIFF reference aged 0-5 s within 0.25 m. Reject invalid
or missing evidence, reject duplicate reference epochs, and publish no
track if BESTNAVB time runs backward, even after the last candidate.
Break segments on rejection or gaps over 0.5 s;
do not fill gaps, replace positions or promote floats. A successful empty
screening MUST retire only this invocation's requested derived tracks,
not diagnostic files.
No solver result is a failed job, not successful empty screening.

Verification:
- Automated: native file recovery and option tests; session replay, screening
  and artifact publication tests.
- Manual: run the optional mode on a stopped UM980 session and inspect the
  shared ZIP, including a run with no eligible positions.

Provenance: docs/superpowers/specs/2026-06-23-rtklib-completed-session-regeneration-design.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-SESSION-UM980-REPLAY-001-AUTO, EV-SESSION-UM980-REPLAY-001-MANUAL

### SESSION-SEGMENTS-001: Verifiable Correction Boundaries

Status: Normative

For new sessions retaining corrections the service MUST keep version 1
`correction-segments.jsonl` independently of logging. Record ordered
sequence, opaque source, monotonic generation, begin, decision, end,
outcome and absolute RX/correction offsets for every physical dial,
including zero-byte failures, compatibility retries, reconnect and rollback.
Use actual capture-linearized offsets, not delayed counters. Stamp each RX
read at receipt with its half-open acceptance-to-retirement interval or no
generation. Retain the exact transition offset. Never assign
earlier queued observations to a later generation. No USB waits for journal
IO. A journal failure blocks admission, not independent receiver capture.

Record ordered disjoint complete admitted frame ranges within
[begin.correctionEnd, resumeAt) and the once-only tail starting at resumeAt.
Require begin.correctionEnd <= resumeAt <= decision.correctionEnd <=
end.correctionEnd. No probe means empty ranges and resume at begin.
Never admit rejected, cancelled or unconfirmed attempts. Flush decisions
before routing. Bind input and index lengths and SHA-256 digests in metadata;
preserve even excluded bytes, index and metadata through closure, recovery,
packing, sharing and restore. For omitted inputs keep only redacted counters
and transitions, no probe or payload on disk.

Verification:
- Automated: compare exact dial IDs and admitted byte ranges on fragmented
  reads, delayed queues, retries, rejected proof, corruption and restoration.
- Manual: inspect interrupted and shared sessions with diagnostics minimized.

Provenance: docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-SESSION-SEGMENTS-001-AUTO, EV-SESSION-SEGMENTS-001-MANUAL

### SESSION-SEGMENTS-002: Independent Replay By Accepted Segment

Status: Normative

Eligible raw sessions MUST regenerate one chronological result per selected
format. Verify index, authoritative inputs or exact lossless reconstruction,
ordered offsets, admission ranges and complete frames before solving. Reject
ambiguity rather than using a short mirror or borrowing another base.
Legacy single-base replay requires no evidence of switching. Pair complete
single-owner rover observations with admitted base frames by full GNSS epoch
and interval, resolving rollover from the capture. Drop ambiguous crossing
frames with a reported gap. Only valid rover navigation may be shared.

Use fresh solver, base RINEX reference, assembly, filter, ambiguity and course
state per accepted generation even on restoration. Run both directions and
screening inside segments. Preserve session-wide reference checks. Merge
subsecond epochs once with quality and satellite counts, single headers
and GPX breaks at each boundary. No interpolation or receiver substitution.
Report processed spans and verified gaps including missing references. Use the
authoritative raw stream or its verified lossless restoration, never a
best-effort mirror. Under
one maintenance lease publish atomically only after all spans are accounted
for. Corruption, cancellation, processing/storage failure or no solver result
MUST preserve inputs and prior outputs. Keep the successful empty-screening
rule distinct.

Verification:
- Automated: compare A-B-A and A-failed B-restored A with independent
  runs over midnight, packed and loose, damaged ranges and final move failure.
- Manual: compare shared results and original hashes across modes.

Provenance: docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-SESSION-SEGMENTS-002-AUTO, EV-SESSION-SEGMENTS-002-MANUAL
