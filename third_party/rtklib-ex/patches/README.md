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
