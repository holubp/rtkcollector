# RTKLIB Completed-Session Regeneration Design

## Goal

Add an explicit completed-session action that calls the native RTKLIB-EX library
to regenerate postprocessed RTKLIB outputs from already recorded artifacts.

This is separate from real-time RTKLIB. It must not run during recording, must
not touch the raw receiver capture path, and must only create derived advisory
artifacts.

## Inputs

For a filesystem-backed session directory, regeneration requires:

- `receiver-rx.raw` for rover receiver bytes;
- `correction-input.rtcm3` for base/correction RTCM3 bytes;
- `session.json` metadata for RTKLIB route/preset/frequency hints.

The first implementation is filesystem-only because RTKLIB `convrnx()` and
`postpos()` operate on local file paths. SAF sessions remain share/archive
compatible, but postprocessing requires a later cache-copy implementation.

## Native Processing

The app must call RTKLIB-EX library functions directly:

1. `convrnx()` converts rover raw bytes to RINEX observation/navigation files.
2. `convrnx()` converts RTCM3 correction bytes to base observation/navigation
   files.
3. `postpos()` computes the requested solution.

The RTKLIB input list must preserve rover/base receiver ordering:

1. rover observation file;
2. base observation file;
3. rover navigation files;
4. base navigation files.

Temporary RINEX files are implementation details and must be removed after the
operation, even when postprocessing fails.

## Outputs

Forward-only postprocessing writes:

- `rtklib-postprocessed-forward.nmea`
- `rtklib-postprocessed-forward.pos`

Forward/backward postprocessing writes:

- `rtklib-postprocessed-combined.nmea`
- `rtklib-postprocessed-combined.pos`

Outputs are written through temporary files and moved into place only when both
NMEA and POS outputs are non-empty.

## UI

The recorded-sessions screen exposes `Regenerate RTKLIB` for completed
filesystem-backed sessions. Pressing it opens a compact chooser:

- `Forward only`
- `Forward + backward`

After generation, existing `Share NMEA` source selection offers only the
postprocessed NMEA files that actually exist.

## Constraints

- Do not run RTKLIB postprocessing on the foreground-service raw recording path.
- Do not load or call native RTKLIB unless the user explicitly requests this
  regeneration action.
- Do not overwrite receiver-derived NMEA.
- Do not commit user debug recordings from `samples/`.

## 2026-12-12: UM980 screened replay

**Goal:** Recover intact observations and provide an explicit, conservative
UM980 replay track without deleting or changing original evidence.

**Architecture:** Patch the pin-checked offline decoder, and route one new
session action to a local RTKLIB-EX option set. Join UTC POS and receiver
JSONL in time order; publish the derived files as one rollback group.

**Tech Stack:** CMake, C/C++, JNI, Kotlin/JVM, Compose.

**Spec:** docs/specification/session-artifacts.md, SESSION-UM980-REPLAY-001;
RX-UM980-RTKLIB-001 and SESSION-RTKLIB-001.

### Checkpoints

- [x] Native: reproduce skipped valid epochs after CRC damage and short
  reads in tools/test_rtklib_native_build_files.py; update CMakeLists.txt
  and rtklib_bridge.cpp. Check against the tested three-frequency profile.
- [x] Session: exercise the new mode, GPX boundaries, missing evidence,
  timestamp and numeric validation and failure rollback in app JVM tests;
  update RTKLIB request and session artifact models and postprocessor.
- [x] UI: expose the opt-in action and outcome in Sessions, label unfiltered
  sharing and document how to obtain the GPX from the session ZIP.
- [x] Verify: native tests, local JNI replay against private measurements,
  app test compilation and focused preservation regressions. See the plan
  tracker for results and outstanding field checks. Require the repository
  regression gate before push.

**Review focus:** CRC resync at EOF, preserving older modes, all original
inputs, in-device solutions and monitoring metadata through ZIP export,
per-session RMC course history, late conflicting references, breaking
segments and retiring stale output.
