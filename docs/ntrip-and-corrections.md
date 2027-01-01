# NTRIP And Corrections

## Responsibilities

The NTRIP client manages caster connection, mountpoint selection,
authentication, optional GGA upload and RTCM byte stream receipt.

Experimental V1 implements an NTRIP client for receiving RTCM bytes. Depending
on workflow, those bytes may be transmitted to the receiver serial input,
offered to the RTKLIB worker, or both. The client sends NTRIP v2-style HTTP
requests by default and has a controlled v1 compatibility retry for caster
responses that indicate protocol-version incompatibility. Authentication and
authorization failures such as HTTP `401` and `403` are non-retryable field
errors, not reconnect loops. In code and artifacts the Android-to-receiver path
is called receiver TX. Base caster upload is separate and occurs from already-
recorded receiver bytes. Experimental V1 can also upload fixed-base RTCM to an
external NTRIP caster, but the app still does not administer or host a caster.

Some strict casters reject generic application-style `User-Agent` values even
when credentials and mountpoint are correct. Default stream and sourcetable
requests must identify RtkCollector as an NTRIP client, for example
`User-Agent: NTRIP RtkCollector/1.0-RC4`, while still sending
`Ntrip-Version: Ntrip/2.0` for V2 requests.

## Caster And Mountpoint Profiles

V1 separates reusable caster settings from reusable mountpoint settings. A
caster profile stores host, port, username, protocol policy, cached sourcetable
mountpoint names and a secret reference for the password. A mountpoint profile
references a caster profile and stores the selected mountpoint plus expected
correction characteristics.

The mountpoint owns the reference to its caster; that caster supplies its host,
port, account, secret binding, NTRIP version and transport unchanged. Settings
sets select complete profiles. An optional fixed caster restriction filters
which sources can be selected; it never overwrites a selected source's caster.
Profiles with the same host but different accounts remain distinct identities.
A missing or conflicting reference is reported rather than replaced using a
cached mountpoint name or another configured caster.

Typed source names create or reuse a complete user mountpoint profile with an
explicit caster reference. They do not overlay an existing source or edit its
caster. Shared profile edits are explicit and identify affected settings sets;
running sessions keep their accepted configuration until a supported live
source change is acknowledged by the foreground service. Source upload has its
own independent profile and does not borrow correction-download credentials.

The UI can fetch a caster sourcetable with an NTRIP v2 root request and cache
the `STR` mountpoint names on the caster profile. The user may select one of
those cached names or type a mountpoint directly. Typed mountpoints remain valid
when sourcetable fetching is unavailable, blocked by credentials or unsupported
by the caster.

Fetching caster mountpoints must update the cached list only. The current
mountpoint text changes only when the user types a new value or explicitly
selects an item from the fetched list.
Refresh uses the transport and TLS verification currently selected in the
editor. It does not save an edited endpoint or password; save the profile to
retain those changes. Legacy custom-CA profiles require an explicit supported
TLS verification choice before refresh or recording.

The last active NTRIP mountpoint profile may be remembered for selector
convenience, but it must not be silently assigned to a settings set. A built-in
rover-with-NTRIP setup starts without a fixed mountpoint and requires an
explicit selection or typed value before recording. NTRIP must only connect
when the selected workflow uses NTRIP corrections.

## Reconnect State Machine

The client should move through explicit states:

```text
idle -> resolving -> connecting -> authenticating -> streaming
streaming -> reconnect-wait -> connecting
streaming -> stopped
any error -> reconnect-wait or stopped
```

Reconnects should use bounded backoff and clear user-visible state. Stop during
reconnect delay is intentional cancellation and must not surface an
`InterruptedException` as an app error.

Authentication and authorisation failures (`401` and `403`) are terminal for
the active NTRIP attempt and must not be retried indefinitely. Network failures
are degraded retry states. In both cases, receiver recording continues unless
USB or raw storage fails.

If an established NTRIP stream ends unexpectedly or correction bytes stop
arriving while the active workflow expects corrections, the runtime treats this
as a degraded correction-stream failure and reconnects. This must not stop raw
receiver recording. Recovery is recorded only after correction bytes resume.

Manual nearby-source discovery uses cached structured sourcetables keyed by
the committed caster and credential revision. It sends no rover or phone
position. A live switch closes the previous physical connection before
probing a candidate, checks fresh complete observations before forwarding
them, and tries the previous source once on rejection. Each physical dial
gets a separate acquisition boundary. Retained raw correction bytes can
include rejected probe bytes, but those bytes are never routed or admitted
to segmented replay.

Caster upload retry policies are separate and explicit and must enforce a minimum
`10s` reconnect delay in fixed mode and adaptive initial delay.

## Correction Routing

- RTCM bytes from NTRIP must be validated enough to avoid obvious framing
  mistakes once the RTCM extractor exists.
- Base-upload worker input comes from valid RTCM3 frames only extracted from
  `receiver-rx.raw` after those bytes have been written. OBSVM/OBSVMCMPB,
  BESTSAT and NMEA telemetry are not uploaded.
- Correction age must be monitored.
- Serial TX injection must use a queue separate from raw receiver RX capture.
- All correction bytes received from NTRIP are written to `correction-input.raw`
  and, when correction input recording is enabled, to the same-byte
  `correction-input.rtcm3` file for downstream tools that expect an RTCM3
  extension. `correction-input.raw` is canonical; the `.rtcm3` mirror is
  best-effort where storage permits.
- All correction bytes sent to the receiver are also written to
  `tx-to-receiver.raw` before serial TX.
- Rover + RTKLIB workflows for raw-only receivers may set RTKLIB as the
  correction target without receiver TX injection. In that mode
  `correction-input.raw` still records the caster stream, while
  `tx-to-receiver.raw` must not grow from NTRIP correction bytes.
- NTRIP must not block raw capture.

## Base RTCM Caster Upload

NTRIP correction download and base RTCM upload are separate paths. Correction
download receives RTCM from a caster and can feed it to a rover receiver.
Caster upload is base-only: it publishes RTCM generated by a configured fixed
base receiver to an external caster such as a private server or rtk2go.

For NTRIP v1 source upload the app uses classic NtripServer/source syntax:
`SOURCE <source-password> /<mountpoint>`, followed by `Source-Agent` and a blank
line. It does not use the rover/client `GET` request, HTTP `POST`,
`Authorization`, or an `HTTP/1.x` suffix on the `SOURCE` line. The profile field
named Source password is the caster source password, such as a BKG
`encoder_password` or an authorised source-user password. The username field is
ignored by classic v1 source upload.

For NTRIP v2 source upload the app uses HTTP-style source syntax:
`POST /<mountpoint> HTTP/1.1`, `Ntrip-Version: Ntrip/2.0`, Basic
`Authorization` when credentials are configured, `Content-Type: gnss/data`, and
`Transfer-Encoding: chunked`. The username and source password fields are sent
only as HTTP Basic credentials in v2 mode.

Caster upload only sends RTCM frames extracted from the receiver RX stream after
`receiver-rx.raw` has already been written. Upload never reads from the NTRIP
download correction input. Valid extracted frames are written to
`base-caster-upload.rtcm3` before they are offered to a bounded non-blocking
upload queue. This artifact records valid RTCM upload candidates, including
queue-dropped frames; it is not necessarily the bytes offered to or sent to the
caster.
If the queue is full, the frame is dropped for upload and the raw recording
continues. CRC-invalid candidates never enter the RTCM3 upload artifact or
queue. The dropped-frame event gives the rejection reason, message type
when known, and frame length. If the receiver reads prove the exact range,
it also gives the zero-based offset in `receiver-rx.raw`. The app does not
copy the frame into the event log, and it reports an unknown offset rather
than guessing after an input gap.

Before upload can start, workflow validation and command-profile sanity checks
must confirm:

- the workflow is a base workflow with an accepted base coordinate;
- the receiver command profile configures fixed/base RTCM output;
- at least one base-position RTCM message such as `1005` or `1006` is expected;
- at least one RTCM MSM observation message is expected.

Network failures put upload into a degraded reconnect state while recording
continues. Reconnect waits follow the configured retry policy and enforce the
`>=10s` floor where required. Authentication or authorisation failures stop
upload retries until the configuration changes.

RTK2go host profiles force uploader safety rules. Upload stops for that host when
bitrate or session-volume safety limits are hit, and this state is surfaced as a
safety stop reason. Non-RTK2go hosts may enable equivalent safety manually.
High-rate RTCM upload sessions can consume significant mobile data and can trigger
public caster service limits; operators should consider this before enabling
always-on upload from metered links.

## Transport Security

New correction and source-upload profiles default to TLS with Android system
trust and hostname verification. The configured caster port remains in use;
TLS does not imply a fixed port. Use a caster endpoint whose certificate is
trusted by the device and whose DNS name or IP address matches the certificate.
Custom CA import is unsupported. Certificate, hostname and handshake failures
are reported as NTRIP connection failures without sending credentials, GGA or
RTCM before a successful handshake. There is no plaintext retry after a TLS
failure. Correction and upload failures remain advisory to receiver raw capture.

Both Google Play and sideload builds support explicitly selected plaintext TCP
for correction download, sourcetable fetch and source upload. Plaintext sends
NTRIP credentials and optional GGA position without encryption. Invalid or
untrusted TLS is not supported. Legacy plaintext and TLS choices remain explicit;
legacy unsafe TLS and Custom-CA profiles are disabled until the user chooses
normal TLS or plaintext. GGA
upload, when enabled, sends receiver-derived position to the configured caster
and must be disclosed as optional location transmission.

Upload state, uploaded bytes, dropped bytes, bitrate, RTCM frame rates (total and
per-message type), and final status are exposed through the service state and
redacted session metadata.

## Secrets

Caster passwords and other credentials must not be written to `session.json`,
logs, issue reports or test fixtures.

The UI may hold a runtime password long enough to build the NTRIP Basic
Authentication header. Session metadata stores redacted NTRIP metadata and
credential-presence flags only.

Only an explicit settings backup export may include plaintext credentials, and
only after user confirmation. That settings backup is separate from recording
session export and must be treated as secret material by the user.
