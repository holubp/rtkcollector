# RTKLIB-EX Patch Policy

Local RTKLIB-EX patches must be small, reviewable and documented here before
they are used by the Android native build.

Each patch entry should record:

- upstream commit hash;
- patch filename;
- reason for the patch;
- affected RTKLIB-EX files/functions;
- whether the patch is Android build glue or solver behaviour;
- validation performed against u-blox and UM980 replay data.

Solver-behaviour patches require extra review because they can affect RTK
results. Android build-system patches should stay separate from solver changes.

## UM980 compact observations (RX-UM980-RTKLIB-001)

The named `rtkcollector-obsvmcmp-shim` in `app/src/main/cpp/CMakeLists.txt`
generates `unicore_obsvmcmp.c` from `src/rcv/unicore.c` at
`8dfabc9a106b2e74c069bc80f0d7743f314e6ab4`. This is a receiver decoder
adaptation, not a change to the positioning algorithm. Both file and stream
input must verify the frame CRC and decode message 138 as **24-byte** records
before sharing the OBSVMB satellite, signal and epoch handling. Message 12
retains its 40-byte layout. Never rewrite a session or the upstream checkout.

Reference: Unicore N4 Commands and Logs R1.4, section 7.3.4, tables 7-57 to
7-59. As in the pinned RTKLIB `decode_rangecmpb`, resolve the compact ADR
rollover against code range at the individual signal frequency, including the
GLONASS channel. Validate the generated decoder with synthetic frames and
replay completed sessions separately; a message-ID dispatch check alone
cannot establish observation availability. The u-blox decoder is not patched.

For postprocessing, `rtklib_bridge.cpp` uses the rover RINEX conversion's
first observation time as `trtcm` when converting the recorded RTCM3 file.
MSM times alone do not identify the recording week. This uses RTKLIB's
public API without changing RTCM decoding or the live correction stream.

In the pinned file reader `input_unicoref`, a short read, oversized length
or failed CRC returns the file cursor to just after the rejected sync word.
This lets the next scan find a complete frame inside the damaged span,
including at EOF. Valid frames (including those rejected for payload
semantics) are consumed once. The byte-at-a-time live reader is unchanged.

The generated, pin-checked `solution.c` makes RMC course memory local to
the current thread. The bridge resets it before each postprocessing run.
This keeps the upstream low-speed course hold within the recording instead
of reporting another session's final bearing at the next cold start.

The opt-in UM980 combined rover profile sets local processing options in
`rtklib_bridge.cpp`, not global config files or new solver algorithms.
It uses GPS/Galileo/BeiDou, continuous ambiguity resolution, 28/35 degree
position/ambiguity masks and a 0.003 m signal-strength weight at 52 dB-Hz.
The native UTC output remains unfiltered; the app screens a separate track.
Test the generated decoder with `tools/test_rtklib_native_build_files.py`
and verify the standard u-blox and saved-profile paths remain independent.
