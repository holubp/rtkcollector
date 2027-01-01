# Functional Requirements

## Capture Architecture

### ARCH-RAW-001: Receiver RX Raw Stream Is Authoritative

Status: Normative

Raw storage is the default, including upgrades, imports and missing policy
fields. Only an explicit recording-output choice on a validated u-blox M8T
live phone-only RTKLIB rover route MAY omit both RX and correction storage.
Before permission requests, USB or network use and again at service
admission, require an enabled solver, M8T RAWX/SFRBX profile, command TX
audit, no correction TX or upload and no contradictory or unknown policy.
A legacy false flag alone never requests omission. In solution-only mode
the service MUST NOT create, spool, mirror or subsequently delete either
input. It MUST still count actual bytes and assign monotonic stream offsets
before bounded advisory delivery; saved length is not receipt or USB health.
Preserve separate command TX, monitoring, recovery, provenance and Stop.
Never change storage policy mid-session. Raw append, durability and raw
write failure obligations apply whenever raw storage is enabled.

In raw mode the app MUST record receiver-originated bytes into
`receiver-rx.raw` without inserting timestamps, markers, parsed fields or app metadata.

Rationale:
The raw receiver stream is the source of truth for replay, diagnostics and
post-processing.

Verification:
- Automated: compare raw bytes and deadlines; verify no input creation or
  disk staging on both storage backends, legacy imports and reconnect.
- Manual: replay a known byte stream and compare output bytes.
- Review: parser, UI, NTRIP and RTKLIB paths must not write into
  `receiver-rx.raw`.

Provenance: AGENTS.md; docs/architecture.md; docs/session-format.md; docs/android-background-operation.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ARCH-RAW-001-AUTO, EV-ARCH-RAW-001-REVIEW, EV-ARCH-RAW-001-MANUAL

### ARCH-RAW-002: Advisory Failures Must Not Stop Raw Capture

Status: Normative

Parser, UI, NTRIP, quality-monitor and future RTKLIB failures MUST NOT stop or
mutate raw recording while transport and storage still function.

Verification:
- Automated: parser-failure isolation test.
- Manual: run recording with malformed mixed stream and confirm raw file grows.
- Review: capture loop does not wait on advisory consumers.

Provenance: AGENTS.md; docs/architecture.md; docs/session-format.md; docs/android-background-operation.md

Evidence obligations: EV-ARCH-RAW-002-AUTO, EV-ARCH-RAW-002-REVIEW, EV-ARCH-RAW-002-MANUAL

### ARCH-RAW-003: Raw Storage Failure Is Fatal And Distinct From USB Failure

Status: Normative

If opening, appending or flushing `receiver-rx.raw` fails during recording
startup, USB reconnect, or persistent receiver maintenance, the service MUST
report `STORAGE/FATAL` and stop the recording through normal writer
finalisation. It MUST NOT classify that failure as USB transport degradation or
retry USB with the same failed writer. Already written session artifacts MUST
be retained.

Verification:
- Automated: `RawRecordingDurabilityTest` failure-disposition tests.
- Review: service startup, reconnect and persistent-maintenance failure paths.
- Manual: storage-full or revoked-provider test reports storage failure and
  preserves the partial session.

Provenance: AGENTS.md; docs/architecture.md; docs/session-format.md; docs/android-background-operation.md

Evidence obligations: EV-ARCH-RAW-003-AUTO, EV-ARCH-RAW-003-REVIEW, EV-ARCH-RAW-003-MANUAL

### ARCH-RAW-004: Raw Writes Have A Bounded Flush Window

Status: Normative

When raw storage is enabled, `receiver-rx.raw` MUST be flushed independently after at
most 256 KiB of unflushed receiver data or two seconds with unflushed receiver
data, whichever occurs first, so abrupt process termination cannot leave the
entire session tail only in an application buffer. A raw flush failure is
governed by `ARCH-RAW-003`. Routine raw flushing MUST NOT require flushing
advisory sidecars. Before recovery from a USB read failure starts, any buffered
receiver RX bytes MUST receive an immediate raw-only flush attempt; recovery
MUST stop as `STORAGE/FATAL` if that flush fails.

Verification:
- Automated: raw flush policy boundary tests and receiver-only flush tests.
- Manual: process-termination smoke test confirms loss is bounded by the
  documented flush policy.

Provenance: AGENTS.md; docs/architecture.md; docs/session-format.md; docs/android-background-operation.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ARCH-RAW-004-AUTO, EV-ARCH-RAW-004-MANUAL

### ARCH-TX-001: App TX Is Recorded Separately

Status: Normative

Commands and correction bytes transmitted from RtkCollector to the receiver MUST
NOT be written into `receiver-rx.raw`. They MUST be recorded in
`tx-to-receiver.raw` or an explicitly documented TX artifact.

Verification:
- Automated: session artifact writer tests.
- Review: all serial write paths pass through TX recording or documented
  exceptions.

Provenance: AGENTS.md; docs/architecture.md; docs/session-format.md; docs/android-background-operation.md

Evidence obligations: EV-ARCH-TX-001-AUTO, EV-ARCH-TX-001-REVIEW

### ARCH-CORR-001: Correction Input Is Recorded Separately

Status: Normative

When correction storage is enabled, NTRIP correction payload MUST be
recorded once, byte-exact in `correction-input.raw` before routing,
including rejected probes. Preserve an explicit custom omission and
ARCH-RAW-001's exception; disclose unavailable replay, never silently
enable input files. Other correction inputs SHOULD be retained separately
where enabled. Only admitted bytes may reach any correction target.

Verification:
- Automated: NTRIP runtime/session writer tests.
- Manual: rover + NTRIP session contains usable RTCM3 correction stream.

Provenance: AGENTS.md; docs/architecture.md; docs/session-format.md; docs/android-background-operation.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ARCH-CORR-001-AUTO, EV-ARCH-CORR-001-MANUAL

### ARCH-WRITER-001: Session Finalisation Is Failure-Isolated

Status: Normative

Normal and failed recording shutdown MUST attempt to flush and close every
opened session artifact even when one stream fails. Receiver RX MUST be
prioritised, each failure MUST identify the actual artifact, and a sidecar
failure MUST NOT prevent later streams from being finalised.

Verification:
- Automated: injected stream-close failure test confirms all streams are
  attempted and the report names the failing artifact.
- Review: app-private and SAF writer implementations use equivalent failure
  isolation semantics.

Provenance: AGENTS.md; docs/architecture.md; docs/session-format.md; docs/android-background-operation.md

Evidence obligations: EV-ARCH-WRITER-001-AUTO, EV-ARCH-WRITER-001-REVIEW

### ARCH-WRITER-003: Cancellation Preserves Accepted Bytes

Status: Normative

Intentional Stop and worker cancellation MUST NOT close a session's raw file
through thread interruption. With functional storage, finalization MUST preserve
all raw-mode receiver bytes successfully accepted before producer quiescence and MUST
retain ownership until writer users have exited. Genuine storage failures MUST
remain explicit. This does not guarantee survival of unflushed bytes after
process kill, power loss or genuine storage failure.

Verification:
- Automated: interruption-safe production append streams, older Android channel
  negative control, exact buffered-tail bytes and concurrent shutdown tests.
- Review: capture, startup, correction and maintenance cancellation ownership.
- Manual: app-private and SAF deliberate Stop preserve the receiver-data tail.

Provenance: docs/superpowers/specs/2026-11-01-p30pro-recording-safety-design.md; docs/superpowers/plans/2026-11-01-p30pro-recording-safety.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ARCH-WRITER-003-AUTO, EV-ARCH-WRITER-003-REVIEW, EV-ARCH-WRITER-003-MANUAL

### ARCH-WRITER-002: Finalisation Waits For Writer-Using Workers

Status: Normative

Before closing or releasing each writer, recording shutdown MUST stop or
deactivate every capture, correction-callback, persistent receiver-command,
advisory, RTKLIB and caster-upload worker that can access that writer. It MUST
wait for confirmed termination when callback deactivation alone cannot exclude
future writer access. A timeout or failed termination confirmation MUST be
reported as a finalisation failure and MUST NOT be treated as proof that the
writers are no longer in use. USB shutdown MUST cover both the published
transport and any replacement transport being opened during reconnect, and the
capture thread MUST remain part of the finalisation barrier until it has exited.
A new recording MUST NOT start while finalisation of the previous session's
capture or non-diagnostic writer-using workers is still in progress. An isolated
essential diagnostic worker MAY finish its old session event stream after raw
and other artifacts have closed, provided it retains an exclusive old-session
writer lease, cannot access the new session, and blocks sharing, deletion and
other maintenance of the old session until its close attempt completes. The
service MUST use a bounded wait for that diagnostic tail and report incomplete
evidence rather than claim successful finalisation. Failed diagnostic worker
startup MUST NOT close events before producer shutdown/sealing. This diagnostic
exception was approved by human:holubp on 2026-10-26 for tiered diagnostics.

An isolated solution owner MUST have exclusive access to its own file.
After producer quiescence signal all drains; an outstanding solution close
MUST NOT delay healthy RX, TX or correction closure. Keep one per-session
lease through every pending close including startup rollback, diagnostics
and final metadata. Timeout is not success: report incomplete, deny reuse,
maintenance, sharing and new Start while non-diagnostic closes are pending.
No second close, late promotion of a timed-out session to complete, or
mutation of another session is permitted.

Worker interruption used to request shutdown MUST be handled
as expected control flow and MUST NOT escape as an uncaught process-terminating
exception.

Verification:
- Automated: `AdvisoryFanoutTest`, `NtripCasterUploadControllerTest`,
  `RtklibWorkerTest` and existing writer close tests.
- Review: service stop ordering and worker ownership.

Provenance: AGENTS.md; docs/architecture.md; docs/session-format.md; docs/android-background-operation.md; docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ARCH-WRITER-002-AUTO, EV-ARCH-WRITER-002-REVIEW

### CORR-UPLOAD-001: Caster Upload Uses RTCM3 Frames Only

Status: Normative

Base upload MUST send only valid RTCM3 frames extracted from `receiver-rx.raw` to
the caster upload pipeline. Non-RTCM payloads, including OBSVM/OBSVMCMPB/BESTSAT
and NMEA records, MUST NOT be uploaded. Validity is a precondition for upload;
invalid RTCM MUST NOT enter `base-caster-upload.rtcm3` or the upload queue.
The originally recorded bytes MUST remain unchanged in `receiver-rx.raw`.
Subject to bounded event delivery, the dropped-frame event in `events.jsonl`
MUST record the rejection reason, RTCM message type when known, and frame byte
length. When continuity proves the complete frame's source range, the event
MUST include its zero-based offset in `receiver-rx.raw`. Otherwise it MUST
explicitly indicate that the offset is unavailable, without guessing.
The event MUST NOT include frame contents in any encoding. Valid frames
remain in the upload audit even when the bounded queue drops them.

Verification:
- Automated: `BaseCasterUploadFrameRouterTest` valid/invalid/queue-drop coverage,
  source offset for frames split across contiguous reads, rejection of
  unproven ranges after an input gap or receiver change, payload-free event
  serialization, and `NtripCasterUploadControllerTest`.
- Manual: replay session with mixed OBSVM/RTCM confirms only RTCM bytes are offered
  to upload.

Provenance: AGENTS.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-17-base-rtcm-ntrip-caster-upload-design.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md; docs/superpowers/plans/2026-12-31-rc23-recovery-diagnostics-warnings.md

Evidence obligations: EV-CORR-UPLOAD-001-AUTO, EV-CORR-UPLOAD-001-MANUAL

### CORR-UPLOAD-002: Caster Upload Is Isolated From Receiver Capture

Status: Normative

Caster upload MUST be advisory and downstream from byte-exact raw recording. Upload
shall consume receiver data only after bytes have been written to `receiver-rx.raw`.
Upload failures, backoff and safety stops MUST NOT stop, delay or mutate
`receiver-rx.raw` while USB transport and storage are functional.

Verification:
- Automated: uploader-controller tests and service call-site review.
- Manual: live upload outage while recording keeps `receiver-rx.raw` growing and
  upload state degrades only.

Provenance: AGENTS.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-17-base-rtcm-ntrip-caster-upload-design.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-CORR-UPLOAD-002-AUTO, EV-CORR-UPLOAD-002-MANUAL

### CORR-UPLOAD-003: Caster Upload Monitor Is Always Discoverable When Configured

Status: Normative

When caster upload is configured and enabled, the runtime and dashboard state must
expose upload monitor fields before and during recording. The monitor MUST show at
least current state, retry status, last error, uploaded/dropped bytes, upload
bitrate, valid RTCM frame rate and per-RTCM-type rates.

Verification:
- Automated: dashboard state/model mapper tests.
- Manual: home dashboard and detailed upload monitor show upload telemetry.

Provenance: AGENTS.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-17-base-rtcm-ntrip-caster-upload-design.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-CORR-UPLOAD-003-AUTO, EV-CORR-UPLOAD-003-MANUAL

### CORR-UPLOAD-004: Caster Upload Uses Bounded Retry Policy

Status: Normative

The uploader retry policy MUST be explicit and bounded. The app MUST support
fixed-reconnect and adaptive-reconnect modes with bounded delays. Fixed reconnect
delay MUST be at least `10s`.

Verification:
- Automated: upload policy and controller retry tests.
- Manual: network interruption reproduces capped bounded reconnect in logs/monitor.

Provenance: AGENTS.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-17-base-rtcm-ntrip-caster-upload-design.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-CORR-UPLOAD-004-AUTO, EV-CORR-UPLOAD-004-MANUAL

### CORR-UPLOAD-005: Caster Upload Safety Is Enforced and Bounded

Status: Normative

When safety is enabled (or RTK2go host-enforced), caster upload MUST:

- stop after consecutive failure limit is exceeded;
- stop when a post-connect no-RTCM watchdog expires;
- stop when bitrate exceeds configured sustained bitrate limit over the configured
  window; and
- stop when per-session uploaded volume exceeds configured MB cap.

Safety stop reasons MUST be surfaced in monitor state and final upload status.

Verification:
- Automated: upload controller tests covering retry limit, no-data watchdog, bitrate
  cap and session cap.
- Review: service runtime path maps controller stop reasons to persisted redacted
  session metadata and state.

Provenance: AGENTS.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-17-base-rtcm-ntrip-caster-upload-design.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-CORR-UPLOAD-005-AUTO, EV-CORR-UPLOAD-005-REVIEW

### CORR-UPLOAD-006: RTK2go Hosts Must Enforce Safety

Status: Normative

When the uploader host is RTK2go, safety rules MUST be enforced regardless of user
selection. This includes enabling bitrate/session-volume caps and session watchdog
logic where applicable. Non-RTK2go hosts MAY keep safety disabled by default.

Verification:
- Automated: RTK2go host unit coverage and active-config mapping tests.
- Review: runtime extras and service config show `safetyForced` and selected host.

Provenance: AGENTS.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-17-base-rtcm-ntrip-caster-upload-design.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-CORR-UPLOAD-006-AUTO, EV-CORR-UPLOAD-006-REVIEW

### CORR-UPLOAD-007: Credentials Are Redacted From Upload Metadata

Status: Normative

Runtime upload metadata and diagnostics must not include credentials. Passwords,
tokens and full secret values MUST be redacted before writing upload events,
session metadata, and exported artifacts.

Verification:
- Automated: session metadata/event redaction tests where available.
- Manual: confirm session metadata and events omit plaintext credentials.

Provenance: AGENTS.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-17-base-rtcm-ntrip-caster-upload-design.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-CORR-UPLOAD-007-AUTO, EV-CORR-UPLOAD-007-MANUAL

### CORR-UPLOAD-008: Classic V1 Source Upload Uses NtripServer Syntax

Status: Normative

When a caster upload profile selects NTRIP v1 source upload, the app MUST send
classic NtripServer syntax exactly as a source/upload role, not an NTRIP client
download request. The request MUST start with `SOURCE <source-password>
/<mountpoint>` using CRLF line endings, MUST send a `Source-Agent` header, and
MUST NOT include `GET`, `POST`, an `HTTP/1.x` suffix, `Authorization`, or the
username in the source line. The upload MUST require an `ICY 200 OK` response
before streaming RTCM bytes.

The mountpoint MUST be normalised to one leading slash and no trailing slash.
Mountpoints containing whitespace, CR/LF, tabs, `HTTP/` syntax, or embedded
slashes beyond the leading slash MUST be rejected before connecting.

Verification:
- Automated: `NtripCasterUploadClientTest` classic v1 source request, mountpoint
  normalisation/rejection, fake caster success and negative-response coverage.
- Manual: BKG Professional NtripCaster accepts `/UM980BASE` source upload and
  logs an accepted source, not an NTRIP client/listener request.

Provenance: AGENTS.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-17-base-rtcm-ntrip-caster-upload-design.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-CORR-UPLOAD-008-AUTO, EV-CORR-UPLOAD-008-MANUAL

### CORR-UPLOAD-009: V2 Source Upload Uses HTTP POST Syntax

Status: Normative

When a caster upload profile selects NTRIP v2 source upload, the app MUST send
an HTTP-style source/upload request, not classic NTRIP v1 `SOURCE` syntax and
not an NTRIP client download request. The request MUST start with `POST
/<mountpoint> HTTP/1.1`, include `Host`, `User-Agent`, `Ntrip-Version:
Ntrip/2.0`, `Content-Type: gnss/data`, `Connection: close`,
`Transfer-Encoding: chunked`, and Basic `Authorization` when credentials are
configured. After an HTTP 200 response, the app MUST stream the RTCM source body
using HTTP chunked transfer framing.

The mountpoint safety rules from `CORR-UPLOAD-008` also apply to v2 source
upload.

Verification:
- Automated: `NtripCasterUploadClientTest` v2 request rendering, mountpoint
  normalisation/rejection, fake caster success, chunked streaming and negative
  response coverage.
- Manual: NTRIP v2-capable caster logs an accepted source for the requested
  mountpoint.

Provenance: AGENTS.md; docs/ntrip-and-corrections.md; docs/superpowers/specs/2026-06-17-base-rtcm-ntrip-caster-upload-design.md; docs/superpowers/specs/2026-06-27-ntrip-caster-upload-monitor-and-safety-design.md

Evidence obligations: EV-CORR-UPLOAD-009-AUTO, EV-CORR-UPLOAD-009-MANUAL

## Product Boundaries

### PRODUCT-NONGOAL-001: No GIS Application Scope

Status: Normative

The app MUST NOT introduce maps, shapefiles, GIS editing, field-feature
collection or cartographic survey project-management dependencies.

Verification:
- Review: dependency and UI review for every feature branch.

Provenance: AGENTS.md; README.md; docs/product-requirements.md; docs/supported-receivers.md

Evidence obligations: EV-PRODUCT-NONGOAL-001-REVIEW

### PRODUCT-USB-001: External USB Receiver Scope Is Explicit

Status: Normative

RtkCollector currently targets external USB GNSS receivers. Features that
display receiver, correction, RTKLIB or satellite-monitoring state MUST NOT
imply Android internal GNSS is a supported receiver input unless a future
specification explicitly adds that workflow.

Verification:
- Review: user-facing copy and UI labels avoid Android internal GNSS input
  claims.

Provenance: AGENTS.md; README.md; docs/product-requirements.md; docs/supported-receivers.md

Evidence obligations: EV-PRODUCT-USB-001-REVIEW

### PRODUCT-RX-001: Receiver Support Claims Distinguish Validated And Experimental Devices

Status: Normative

User-facing receiver support claims MUST identify UM980 and u-blox M8T as the
current primary focus. M8P and compatible F9P-class devices MAY be described as
experimental where generic USB, NMEA/RTCM, UBX or M8T-like paths can apply, but
the app and documentation MUST NOT claim author-tested precise-positioning
support for receiver families that have not received hardware validation.

Verification:
- Review: `README.md`, `docs/supported-receivers.md`, profile labels and release
  notes use consistent support language.
- Manual: inspect the supported-device guidance in the release candidate.

Provenance: AGENTS.md; README.md; docs/product-requirements.md; docs/supported-receivers.md

Evidence obligations: EV-PRODUCT-RX-001-REVIEW, EV-PRODUCT-RX-001-MANUAL

## Satellite Monitoring

### SATMON-ARCH-001: Satellite Monitor Is Advisory

Status: Normative

Satellite-monitor UI, parser, aggregation and selected-engine usage failures
MUST NOT stop, alter or delay byte-exact receiver recording, app-to-receiver TX
capture, correction input capture, NTRIP routing, RTKLIB workers or session
writers.

Verification:
- Automated: satellite monitor model/UI tests where practical.
- Review: satellite monitor call sites run after raw byte persistence and
  remain advisory.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-23-satellite-frequency-monitor-design.md

Evidence obligations: EV-SATMON-ARCH-001-AUTO, EV-SATMON-ARCH-001-REVIEW

### SATMON-STATE-001: Satellite Source Semantics Stay Separate

Status: Normative

Satellite monitoring MUST keep rover-observed, base-present and
selected-solution-used states separate. Missing source data MUST be displayed as
unsupported, unavailable or stale rather than inferred from another source.

Verification:
- Automated: satellite monitor model tests.
- Manual: receiver/caster smoke tests for supported profiles.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-23-satellite-frequency-monitor-design.md

Evidence obligations: EV-SATMON-STATE-001-AUTO, EV-SATMON-STATE-001-MANUAL

### SATMON-PROFILE-001: Satellite Telemetry Capability Is Explicit

Status: Normative

Command profiles MUST declare whether they support satellite telemetry and, if
they do, which receiver/protocol telemetry family they enable. Satellite
monitoring MUST use that declared capability instead of inferring support from
profile names, receiver family strings or command-script text. Profiles without
declared telemetry support MUST show an explicit unsupported state rather than
referring to a hidden or unavailable monitor profile.

Verification:
- Automated: command-profile JSON/default-profile tests.
- Manual: built-in telemetry-capable profiles show a supported waiting state
  while unsupported profiles show an explicit unsupported state.

Provenance: AGENTS.md; docs/user-workflows.md; docs/superpowers/specs/2026-06-23-satellite-frequency-monitor-design.md

Evidence obligations: EV-SATMON-PROFILE-001-AUTO, EV-SATMON-PROFILE-001-MANUAL

### CORR-UPLOAD-010: UM980 Base Upload Requires Position And Observation Output

Status: Normative

UM980 base-upload preflight MUST require a command profile with RTCM1005 or
RTCM1006 base-position output and at least one supported MSM observation output.
A monitoring-only script MUST NOT be presented as an upload-capable base script.
Missing prerequisites MUST be actionable configuration errors rather than an
authenticated upload that silently sends no useful base observations. This
preflight MUST NOT mutate receiver recording bytes or bypass RTCM frame filtering.

Verification:
- Automated: RtcmBaseOutputSanityTest and base upload configuration validation tests.

Provenance: approved temporary-to-fixed-base upload-capable profile workflow; docs/user-workflows.md; existing Um980RtcmBaseOutputSanity implementation and tests.

Evidence obligations: EV-CORR-UPLOAD-010-AUTO

### CORR-REFERENCE-001: RTCM Reference Positions Are Decoded From Valid Frames

Status: Normative

Reference-station monitoring MUST decode station IDs and signed ECEF coordinates
from validated RTCM3 1005/1006 frames using their specified field widths and
scales. Truncated, CRC-invalid or unrelated frames MUST NOT produce a station
position. Derived geodetic coordinates MUST use the same reference coordinates;
antenna height from 1006 MUST remain separately identifiable. This parser is
advisory and MUST NOT alter or delay recorded or routed correction bytes.

Verification:
- Automated: Rtcm3ReferenceStationParserTest with independent coordinate expectations.

Provenance: approved base-station position monitoring and RTCM parsing work; docs/ntrip-and-corrections.md; existing parser and tests.

Evidence obligations: EV-CORR-REFERENCE-001-AUTO

### ARCH-WRITER-004: Bounded Independent Solution Writers

Status: Normative

Each live solution destination, including the receiver track, MUST have one
serial owner and a nonblocking, complete-record queue of at most 256 KiB
pending payload or any stricter existing limit. Report backlog, drops and
failures independently. On healthy storage flush at 256 KiB or 2,000 ms
from first dirty write, whichever comes first, even on silence. Serialize
writes, timer flush and final drain. A slow destination MUST NOT block raw
durability, USB, RTKLIB, mock, healthy writers or orderly closure of other
files. This is not a power-loss guarantee or per-fix disk sync.

Verification:
- Automated: controlled time, quiet input, overflow, stalled POS and Stop.
- Manual: interrupt private and SAF sessions, reopen and inspect complete
  epochs, flush tails and acknowledged bytes independently of raw RX.

Provenance: docs/superpowers/plans/2026-12-27-rc20.md

Evidence obligations: EV-ARCH-WRITER-004-AUTO, EV-ARCH-WRITER-004-MANUAL
