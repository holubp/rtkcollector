# Session Format

Alarm transitions may add a `recording-alarm-state` essential event containing
category identifiers only. Alarm payloads must not expose coordinates,
credentials, sound-provider contents or private paths. Settings are global
preferences; no markers are added to `receiver-rx.raw` or correction streams.

## Folder Layout

```text
session/
  session.json
  receiver-rx.raw
  tx-to-receiver.raw
  tx-to-receiver-generation-N.raw  attempted TX on a reopened physical USB connection, when present
  correction-input.raw
  correction-input.rtcm3
  correction-input.rtcm3.sha256 optional, verified mirror of correction-input.raw
  correction-segments.jsonl    optional, versioned physical correction connection index
  recorded-exports.zip optional, verified original sidecars
  base-caster-upload.rtcm3 optional, fixed-base/base upload stream
  events.jsonl
  quality-live.jsonl
  quality-replayed.jsonl optional, offline observations grouped by source
  receiver-solution.nmea optional, derived from receiver RX
  receiver-solution.original.nmea optional, filesystem original before replay
  receiver-solution.jsonl optional, derived from receiver RX
  receiver-ppp-solution.jsonl optional
  rtklib-solution.nmea optional, V2 RTKLIB-EX output
  rtklib-solution.pos optional, V2 RTKLIB-EX output
  rtklib-postprocessed-forward.nmea optional, completed-session RTKLIB forward output
  rtklib-postprocessed-forward.pos optional, completed-session RTKLIB forward output
  rtklib-postprocessed-combined.nmea optional, completed-session RTKLIB forward/backward output
  rtklib-postprocessed-combined.pos optional, completed-session RTKLIB forward/backward output
  rtklib-um980-3f.nmea optional, full tuned combined output, unfiltered
  rtklib-um980-3f.pos optional, full tuned combined LLH output, UTC
  rtklib-um980-3f-decisions.csv optional, one decision per tuned epoch
  rtklib-um980-3f-screened.pos optional, accepted UTC POS rows only
  rtklib-um980-3f-screened.gpx optional, segmented horizontal track
  rtklib-status.jsonl optional, V2 RTKLIB-EX diagnostics
  init-script.txt
  receiver-profile.json
  base-position.json optional
  rtcm-extracted.rtcm3 optional
```

## `session.json`

### Current Experimental V1 Fields

Current V1 writes these top-level `session.json` fields:

- `appVersion`
- `exportStorage`, `pppNmeaGgaQuality` (when recorded)
- `androidDeviceModel`
- `androidVersion`
- `receiverDriverId`
- `usbVid`
- `usbPid`
- `baudRate`
- `mode`: `ROVER`, `FIXED_BASE`, `TEMPORARY_BASE_PREPARATION` or
  `REPLAY_TEST`
- `startedAt`
- `stoppedAt`
- `stopReason`, `stopOutcome`, `stopCorrelationId`, `stopContributingReasons`
- `diagnosticDroppedRecords`, `diagnosticWriteFailures`
- `sessionUuid`
- `linkedBaseSessionUuid`
- `workflowId`
- `workflowName`
- `receiverRole`
- `um980ProfileId`
- `commandProfileId`
- `usbBaudProfileId`
- `ntripCasterProfileId`
- `ntripMountpointProfileId`
- `recordingPolicyId`
- `rtklibProfileId`
- `rtklibEnabled`
- `rtklibPreset`
- `rtklibSnapshotId`
- `rtklibRoutePlan`
- `rtklibValidationSummary`
- `rtklibOutputNmea`
- `rtklibOutputPos`
- `rtklibFrequencyCount`
- `rtklibServerCycleMillis`
- `rtklibServerBufferBytes`
- `rtklibSolutionBufferBytes`
- `solutionPolicyProfileId`
- `solutionScreenPolicy`
- `solutionMockPolicy`
- `storageProfileId`
- `storageKind`
- `coordinateSource`
- `baseCoordinateId`
- `baseCoordinateName`
- `baseCoordinateMethod`
- `baseCasterUploadEnabled`
- `baseCasterUploadHost`
- `baseCasterUploadPort`
- `baseCasterUploadMountpoint`
- `baseCasterUploadUsernamePresent`
- `baseCasterUploadSecretRef`
- `baseCasterUploadFinalStatus`
- `validationSummary`
- `expectedArtifacts`
- `ntrip`, when NTRIP correction download was configured

The `ntrip` object stores redacted metadata only: caster host, caster port,
mountpoint, username presence, GGA upload status, secret reference, protocol and
final status. It must not contain passwords, tokens or raw credentials. NTRIP
passwords, tokens and raw credentials must never appear in `session.json`; only
secret references or redacted metadata are allowed. The raw stream must be
stored only in `receiver-rx.raw`; app timestamps and markers belong in sidecar
files.

Workflow identifier fields mirror the validated `WorkflowSpec` described in
[Workflows](workflows.md), but the complete workflow model is not yet serialized
as a structured object.

### Planned Workflow Metadata

The workflow model also defines fields that should be added when the session
metadata writer is upgraded:

- `receiverIdentification`
- `workflowSpecVersion`
- `correctionSource`
- `correctionTargets`
- `solutionEngines`
- `baseContext`
- `basePositionCandidateGeneration`
- `recordingExpectations`
- `qualityMonitoringExpectations`
- `workflowValidationAtStart`
- `serialParameters`
- `antenna`

Until those fields are emitted by the app, downstream tools must treat them as
planned metadata and must not require them for V1 session parsing. Planned
`solutionEngines` metadata should distinguish the normal receiver in-device
solution from receiver PPP solution and from future RTKLIB real-time solution.
Temporary-base preparation sessions should record raw observations at `>= 1 Hz`
where supported, record normal device solution and record receiver PPP solution
where supported.

When RTKLIB-EX real-time processing is enabled in V2, session metadata must
record whether RTKLIB was enabled, the selected RTKLIB profile id, preset,
RTKLIB-EX snapshot id once native code is bundled, forward-only route plan,
receiver input route, correction input route and enabled output artifacts.
RTKLIB solution artifacts are derived/advisory outputs and must stay separate
from receiver-derived `receiver-solution.nmea` and `receiver-solution.jsonl`.
The real-time user-facing RTKLIB outputs are `rtklib-solution.nmea` and
`rtklib-solution.pos`; optional diagnostics belong in `rtklib-status.jsonl`.
Native RTKLIB POS uses GPST; synthetic live POS also uses the native GPST
epoch when supplied. NMEA and live solution timestamps used by the dashboard
and mock location are UTC. Native mock provenance retains the rover input
epoch separately in GPST.
Completed-session postprocessing may add `rtklib-postprocessed-forward.nmea`,
`rtklib-postprocessed-forward.pos`, `rtklib-postprocessed-combined.nmea` and
`rtklib-postprocessed-combined.pos`. These files are shareable only after an
explicit postprocessing action has generated them. For filesystem-backed
sessions, that action calls the native RTKLIB-EX library path: `convrnx()` for
receiver/correction conversion and `postpos()` for the selected forward or
forward/backward solution mode. The RTCM3 conversion uses the first recorded
rover observation as the reference for week-relative timestamps, never the
date of replay. The converted base RINEX header still supplies the reference
position. An observation header alone is not an observation epoch.

All UM980 file conversions rescan after damaged frames and still require
valid CRCs. Each replay starts fresh RMC course history. The explicit UM980
3F replay uses three frequency slots even when the saved preset uses one.
The new POS files use UTC, unlike the existing
GPST files. Decisions include the original quality code, satellite count,
base age, estimated horizontal standard deviation, receiver type and age,
horizontal difference and reason. Missing or conflicting receiver evidence
cannot support a point. An out-of-order BESTNAVB history invalidates all
matches (`unordered_reference`). Only completed rover sessions qualify;
the postprocessor holds the session maintenance lease. When the original
receiver JSONL is packed, replay streams it from `recorded-exports.zip`
and checks its length and CRC before publishing. A deduplicated RTCM3
mirror resolves to the digest-verified raw corrections. Neither operation
requires restoring or rewriting the originals. Zero accepted rows leave the
full files and CSV but no screened files. A GPX segment ends on any
rejection or time gap over 500 ms. A POS
file has no segment boundaries. The GPS coordinates in all of these
derived files are sensitive and are included when sharing the session ZIP.

The current configuration metadata fields are `rtklibProfileId`,
`rtklibEnabled`, `rtklibPreset`, `rtklibOutputNmea` and `rtklibOutputPos`.
These fields must not contain NTRIP passwords, tokens or other secrets.

Experimental V1 writes `receiver-rx.raw`, `tx-to-receiver.raw`,
`correction-input.raw`, `correction-input.rtcm3`, `events.jsonl`,
`quality-live.jsonl` and selected derived solution sidecars as separate
append-only artifacts. Receiver RX is the authoritative raw capture. Receiver TX
audits attempted init commands, shutdown commands and RTCM correction bytes
before the USB write; an audited attempt does not prove delivery. The initial
connection uses `tx-to-receiver.raw`; later physical connections append to
`tx-to-receiver-generation-N.raw` in physical generation order. Keep all TX
parts with the recording. Separate parts allow reinitialization without waiting
for an old connection's audit to finish. Correction input records the NTRIP byte stream before
receiver injection; `correction-input.rtcm3` is a same-byte RTCM3-named copy for
downstream tools that expect an RTCM3 extension. The canonical correction input
is `correction-input.raw`; the `.rtcm3` mirror is best-effort where storage
permits.

When an indexed recording retains correction inputs, `correction-segments.jsonl`
has one ordered begin, decision, and end per physical connection, including
failed or cancelled connections. Its records use opaque source references and
half-open byte offsets into the observed RX and correction streams. Decisions
identify the exact admitted probe frames and the continuous suffix; rejected
bytes stay in the raw capture but are excluded from replay. New end records
also record `liveProbeFrames` and `liveSuffixEnd` for published connections.
These bound replay when Stop or handover fences routing during a raw append:
the stored correction cursor still covers every captured byte, and only the
delivered probe prefix and continuous admitted suffix are replayable. Older
end records without these fields retain their original semantics. An index includes
a `cancel-unpublished` record if a planned admission was written
but never released. In that case the connection is replayed as cancelled;
earlier and later verified connections remain usable. The final metadata
binds the authoritative RX, correction, and index sizes and SHA-256 digests.
The mirror cannot substitute for an unverified correction input, and a torn or
changed index must not lead to replay as one combined base.
When correction inputs are intentionally omitted, session events retain only
the dial generation, opaque source reference, begin/decision/end and observed
byte counters. They contain no correction payload, probe frames or credentials
and cannot be used as a replay index.

`receiver-solution.nmea` and
solution JSONL files are advisory exports derived from the RX stream and may be
disabled by recording policy; parser/export failure must not stop raw
recording. Direct NMEA sharing offers only non-empty NMEA artifacts that already
exist for the selected session: receiver in-device `receiver-solution.nmea`,
real-time `rtklib-solution.nmea`, and any generated RTKLIB postprocessed NMEA
files. Sharing creates temporary `.nmea` copies for Android send-to workflows;
it must not regenerate, reinterpret or modify the authoritative
`receiver-rx.raw` stream.
When derived NMEA is generated from binary or structured receiver telemetry, UTC
fields should preserve sub-second precision available in the source solution,
and binary/noise fragments must not be copied into the NMEA sidecar. The
recording-output profile controls how converged receiver PPP is mapped into the
GGA quality field for generated NMEA. V1 allows `2`, `5` or `9`, defaults to
`2`, and must not emit `4` for PPP unless a future parser can explicitly prove
PPP-AR/PPP-RTK integer-fixed status.

For stopped sessions, the app may regenerate `receiver-solution.nmea` from
`receiver-rx.raw` on explicit user request. This operation uses only the best
available receiver/in-device solution for the receiver family, replaces only the
receiver-derived NMEA sidecar when at least one sentence is produced, and must
leave `receiver-rx.raw`, `tx-to-receiver.raw`, correction input, RTKLIB
artifacts and session metadata unchanged. Filesystem-backed storage and SAF
document-tree storage should both expose this workflow; SAF implementations
must use stream-based reads and writes because document URIs are not filesystem
paths.

Fixed-base and temporary-base workflows that upload generated RTCM to an
external NTRIP caster write valid extracted RTCM3 upload candidates to
`base-caster-upload.rtcm3` before offering them to the bounded upload queue.
The artifact can include queue-dropped candidates and therefore does not
necessarily represent bytes offered to or sent to the caster. CRC-invalid
candidate frames are never written to this RTCM3 stream. Invalid-frame
events record `reason: "invalid-rtcm-crc"`, `messageType` (or null),
`frameBytes` (including header and CRC), and `rxOffsetBytes` (a zero-based
offset in `receiver-rx.raw`, or null if unprovable), subject to the bounded
event queue. They do not duplicate the frame payload. To recover the bytes,
read `frameBytes` bytes at the recorded offset in the original raw receiver
stream. Previously recorded session files are not rewritten.
If the independent audit owner
cannot accept or append a valid frame, it is not offered for upload; the
receiver recording remains independent. This file is separate from `receiver-rx.raw`,
`tx-to-receiver.raw`, `correction-input.raw` and `rtcm-extracted.rtcm3` so that
downstream tools can distinguish receiver output, app-to-receiver input,
upstream correction intake and base-caster publication. The related
`baseCasterUpload*` session metadata is redacted: it may include host, port,
mountpoint, username-present flag, secret reference and final status, but must
not include the caster upload password or token.

`storageKind` records whether the session used app-private storage or a SAF
tree. For SAF sessions, the UI-displayed session location may be a document URI
rather than a filesystem path. SAF tree URIs are profile/runtime routing data;
they are not credentials, but exports should avoid treating them as portable
paths because they are Android-provider specific.

Runtime NTRIP changes are represented as redacted `events.jsonl` entries, not
as markers in `receiver-rx.raw`. Future structured exports such as GPX must be
finalised with best-effort closing syntax; failure to finalise them is a
sidecar error and does not invalidate raw RX.

## Essential Lifecycle Evidence

New recordings retain Minimal lifecycle events in `events.jsonl` independently
of optional app logging. Version 1 lifecycle records contain `schemaVersion`,
`sessionId`, `type`, `severity`, ISO `timestamp`, `timestampMillis`,
process-monotonic `elapsedRealtimeMillis`, sanitized `message` and evidence-loss
counters. Stop events include a `correlationId`. Other existing event schemas
remain valid in the same JSONL file; consumers must tolerate both.

Startup-stage records add `stage`, `stageElapsedMillis`, `startupGeneration`,
`processId` and `processInstanceId` where available. Elapsed time is monotonic
within that startup; the random instance ID lasts only for the current process.
The same identity on UI-attachment records distinguishes Activity recreation
from a new process. Early stages before session writers exist are retained in
the bounded essential app journal rather than inserted into raw capture.
Failure records can add `artifact`, `operation`, `exceptionClass` and
`causeClasses` (at most four cause classes, with cycle protection). These are
bounded, redacted metadata, not stack traces or receiver payloads. Message-less
exceptions still retain their class. Diagnostic loss does not abort raw cleanup.
`cleanupFailures` can summarize at most four partial-open cleanup failures with
their artifact, operation and exception class, bounded to the same attribute
limit. Deliberate cancellation does not hide a genuine late storage/open error.

Receiver recovery adds `recovery-*` events. Match their recording generation
(`ownerId`) and interruption sequence (`incidentId`), then subtract
`elapsedRealtimeMillis` within the same process, not wall-clock timestamps.
`recovery-access-granted`, `recovery-rate-verified` and
`recovery-commands-complete` establish different parts of startup; none is
proof that the configured data stream resumed. `recovery-first-rx` includes
bytes that may be corrupt, `recovery-first-valid-stream` is checked receiver
data, and `recovery-first-selected-fix` is the first usable selected position.
An observations-only profile need not produce the last event.

Speech queued, requested or ready does not prove that the user heard it.
`recovery-player-started` is the player receipt, not a measurement of actual
audibility. Cue phase, alarm episode revision and playback attempt distinguish
different cues for the same interruption. Missing or dropped diagnostics mean
unknown timing; they are not proof that no data or audio was produced. To
measure recording gaps, compare valid epochs in retained raw or solution
artifacts separately from alarm timestamps. See the
[reconnect checklist](android-background-operation.md#rc23-reconnect-field-check).

The additive stop summary in `session.json` distinguishes `FINALIZED`,
`EVIDENCE_INCOMPLETE` and `CLOSE_FAILED`. `stopReason` retains the initiator
(`USER`, `START_FAILURE`, `RAW_STORAGE_FAILURE`, `SERVICE_DESTROYED`);
`stopContributingReasons` is a comma-separated list of later causes, not an
overwrite of the initiator. Normal user stops are not errors. Counts are
session-local and do not assert that every event reached durable storage.

Absent finalization after an abrupt process loss means incomplete with unknown
cause, not a diagnosed Android kill. Historical sessions are not retroactively
given stop evidence. Session events follow session archive/delete lifetime and
are unaffected by optional app-log caps, retention or deletion.

## Session Archives

### Optional verified export packing

`session.json` records the requested `exportStorage` and effective
`pppNmeaGgaQuality`. Older output profiles default to FULL. The presence
of packed files, not a policy field, determines what can be restored.
Only FINALIZED, USER-stopped UM980 filesystem sessions are eligible.
No automatic conversion is applied to existing sessions or SAF trees.

STANDARD stores non-empty `receiver-solution.jsonl`,
`receiver-ppp-solution.jsonl` and `quality-live.jsonl` entries in
`recorded-exports.zip`. ESSENTIAL also includes `receiver-solution.nmea`.
The session lease excludes other maintenance while packing or restoring.
The app compares expanded entries against the originals before removing
loose copies. Restore stages only allowlisted entries, checks their
digests and refuses to replace conflicting files. Full session archives
include the pack unchanged.

A matching `correction-input.rtcm3` can be represented by
`correction-input.raw` and `correction-input.rtcm3.sha256` (32 binary
digest bytes). Verify the SHA-256 before copying the raw file to the RTCM3
name or passing it to the solver. Different mirrors are kept separately.
Packing never targets RX, TX, raw correction input, metadata, events, base
coordinates, caster upload evidence or RTKLIB files. Incomplete sessions
can have export records absent from raw data. Do not treat replay counts
as evidence that the original files are disposable.

**Rebuild JSON** marks each recovered row with `"replayed":true`. This
marker is absent from the live writer and legacy recordings. Rebuilt
BESTNAVB rows cannot corroborate points for the screened RTKLIB track.

### Whole-session archives

Session archives are storage-management artifacts, not live recording folders.
The Android app may create temporary share ZIPs in app cache; these are intended
only for Android send-to workflows and should be removed on a best-effort basis
through delayed cleanup after sharing and before later share attempts. Sharing
multiple selected sessions creates one temporary ZIP per session rather than one
combined multi-session archive. Direct NMEA shares are also temporary cache
artifacts, not session archives. The legacy temporary name `<session>.nmea`
is preserved when sharing only `receiver-solution.nmea`; RTKLIB and multi-source
shares use explicit source suffixes such as `<session>-rtklib-realtime.nmea`.

A permanent archive is a maximum-compression ZIP stored next to the session
folder in configured filesystem storage. Archiving must verify the ZIP before
removing the original folder. Restoring must extract the ZIP to a session folder,
verify that expected session artifacts are present and remove the ZIP only after
the restore succeeds. Active recording sessions must not be archived, restored
or deleted.

## `base-position.json`

`base-position.json` is the canonical serialization for accepted base
coordinates used by fixed-base workflows. Users do not need to hand-create this
file before using the app: the UI can create accepted coordinates manually,
import them from JSON, or promote temporary-base RTK/PPP/average candidates.
When fixed-base recording starts, the accepted coordinate is written into the
session as `base-position.json`.

Required fields:

- `latitudeDegrees`
- `longitudeDegrees`
- `heightMeters`
- `ecefXMeters`
- `ecefYMeters`
- `ecefZMeters`
- `frame`
- `epoch`
- `method`: `manual-known-point`, `static-RTK`, `PPP-static`,
  `receiver-PPP`, `long-average`, `receiver-survey-in`,
  `external-base-position-json` or `unknown`
- `durationSeconds`
- `horizontalUncertaintyMeters`
- `verticalUncertaintyMeters`
- `antennaHeightMeters`
- `antennaReferencePoint`
- `sourceSessionReference`
