# Lossless UM980 exports and RC

Baseline: 7f0c83f (RC14 plus the compact observation decoder).
Scope: lossless recording branch. The owner assigned integration with the
separate RTKLIB work and publication to the RTKLIB release task. Do not tag
or publish this branch independently. RC15 notes here cover this branch's
contribution only.

- [x] RX-UM980-001 / RX-UM980-PROFILES-001: resynchronise mixed streams,
  test CRC failures and split frames, change just four built-ins to 3 3.
- [x] SESSION-FILES-001 / SESSION-META-001: serialize whole quality rows,
  retain output options and choose Full, Standard or Essential. Keep existing
  profiles Full. Do not change raw recording, live engine or shutdown timing.
- [x] SESSION-NMEA-001 / SESSION-RTCM-001 / SESSION-ARCHIVE-003: verify
  compressed exports against originals before unlink, provide exact restore
  and missing-file replay, guard damaged/active sessions. Test interrupted
  writes, corruption, conflicts and archive round trips.
- [x] Replay private recordings locally. Compare with independently framed
  records. Audit the changes and run all locally supported JVM suites.
- [x] Record capability inventory approval (2026-12-12-lossless-exports).
- [x] Integrate the screened RTKLIB and lossless branches with one session
  lease. Cover direct packed replay, original recovery and a damaged CRC.
- [ ] Release gates: validate the combined scope, run pre-push checks and
  hosted Android CI. Verify the stable-signed APK, hashes and source commit.
  Record outcomes in the [RC15 release](https://github.com/holubp/rtkcollector/releases/tag/v1.0-RC15)
  after the immutable tag exists. Hardware checks remain separate.

Evidence: One failed-close sample had more output than persisted raw input.
Different live producers interleave quality rows. Raw replay alone cannot
justify deleting those originals. Use a verified lossless representation;
keep postprocessing separate from the live RTKLIB solution.

Tests reproduced spliced quality rows and a valid text suffix hidden by a
false prefix. Independent CRC-framed counts across four local samples:
86,511 / 85,167 / 76,333 / 89,502 BESTNAVB. The third recording has a
truncated frame header before the final valid solution: the replay parser
must finish at actual EOF, not at a USB read boundary. The last recording
has CLOSE_FAILED and is deliberately left unpacked.

All 36 selected file hashes matched after Essential packing and restore.
The three clean captures saved 355,588,596 of 547,495,458 tested bytes.
This is not a guaranteed ratio or a reduction in peak recording space.
The failed close saved zero bytes. The local Termux app task and all eleven
pure JVM module test tasks passed (1,576 tests). A regression reproduced
the second replay taking the original NMEA name; the repair verifies a
repeat against scratch output and preserves both the replay and the pack.
Independent follow-up review cleared the repair. No device, SAF provider,
release signing or hosted build result is implied by these checks.
