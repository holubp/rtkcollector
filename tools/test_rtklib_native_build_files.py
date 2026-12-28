from pathlib import Path
import hashlib
import os
import shutil
import subprocess
import textwrap

import pytest


REPO_ROOT = Path(__file__).resolve().parents[1]


def test_app_cmake_builds_pinned_rtklib_without_command_line_apps():
    cmake = (REPO_ROOT / "app/src/main/cpp/CMakeLists.txt").read_text(encoding="utf-8")

    assert "rtkcollector_rtklib" in cmake
    assert "rtklib_bridge.cpp" in cmake
    assert "${RTKLIB_SRC}/rcvraw.c" in cmake
    assert "${RTKLIB_SRC}/rtkpos.c" in cmake
    assert "${RTKLIB_SRC}/rtksvr.c" in cmake
    assert "${RTKLIB_SRC}/solution.c" in cmake
    assert "${RTKLIB_SRC}/postpos.c" in cmake
    assert '"${RTKLIB_GENERATED_DIR}/postpos.c"' in cmake.split("add_library(", 1)[1]
    assert "rtkcollector_replay_time(time, reverse);" in cmake
    assert "${RTKLIB_SRC}/convrnx.c" in cmake
    assert "${RTKLIB_SRC}/rcv/novatel.c" in cmake
    assert "${RTKLIB_SRC}/rcv/swiftnav.c" in cmake
    assert "app/consapp" not in cmake


def test_generated_unicore_decodes_compact_stream_and_file(tmp_path):
    """Exercise the actual generated receiver, not just its message-ID switch."""
    import struct
    import zlib

    src = _pinned_native_sources()
    # Pin the numeric sample to the same checkout as the solver. No private inputs.
    rinex = src.parent / "test/data/rinex"
    for source, target in (("07590920.05o", "sample-rover.obs"),
                           ("30400920.05o", "sample-base.obs"),
                           ("07590920.05n", "sample.nav")):
        (tmp_path / target).write_bytes((rinex / source).read_bytes())
    cmake = (REPO_ROOT / "app/src/main/cpp/CMakeLists.txt").read_text(encoding="utf-8")
    assert '"${RTKLIB_GENERATED_DIR}/unicore_obsvmcmp.c"' in cmake.split("add_library(", 1)[1]
    # Use the app's complete pinned C source list, generated adaptations and flags.
    # The host executable runs the bridge's conversion helpers without Java/Android.
    cmake = cmake.split("find_library(log-lib", 1)[0].replace(
        'set(RTKLIB_SRC "${RTKLIB_ROOT}/src")', f'set(RTKLIB_SRC [=[{src.resolve().as_posix()}]=])'
    ).replace("add_library(", "add_executable(").replace("    SHARED\n    rtklib_bridge.cpp", "    decode.cpp")
    (tmp_path / "CMakeLists.txt").write_text(
        cmake + textwrap.dedent(r"""
            file(APPEND "${RTKLIB_GENERATED_DIR}/rtksvr.c" [=[
            int rtkcollector_test_decode_rover(rtksvr_t *svr) { return decoderaw(svr,0); }
            ]=])
            target_link_libraries(rtkcollector_rtklib PRIVATE m pthread)
        """), encoding="utf-8"
    )

    def frame(message, payload, tow=100000):
        header = bytearray(24)
        header[:3] = bytes.fromhex("aa44b5")
        struct.pack_into("<HH", header, 4, message, len(payload))
        struct.pack_into("<BHI", header, 9, 160, 2400, tow)
        body = header + payload
        return body + struct.pack("<I", zlib.crc32(body, 0xffffffff) ^ 0xffffffff)

    def compact(track, prn, distance, phase, doppler, channel=0, lock=321):
        # N4 R1.4 table 7-57. Pack independently from the C byte offsets.
        bits = (track | (int(doppler * 256) & 0xfffffff) << 32
                | int(distance * 128) << 60 | (int(-phase * 256) & 0xffffffff) << 96
                | 0x31 << 128 | prn << 136 | lock << 144 | 25 << 165 | channel << 170)
        return bits.to_bytes(24, "little")

    gps = compact(0x1400, 5, 24500000.125, 128747251.25, -234.5)
    glo = compact(0x11400, 46, 22000000.5, 117478000.5, 125.25, 5)
    full = struct.pack("<HHddHHfHHfI", 0, 5, 24500000.125, -128747251.25, 0, 0,
                       -234.5, 4500, 0, 10.0, 0x1400)
    valid = frame(138, struct.pack("<I", 2) + gps + glo)
    # GPS 31 L2 from the N4 manual's OBSVMCMP example: nine 2^23 cycle rolls.
    odd_roll = bytes.fromhex("431c380562a20030e916b20965478889431fc01560030000")
    saturated = compact(0x1400, 5, 24500000, 128747251, 50, lock=0x1fffff)
    broken = valid.copy()
    broken[-1] ^= 1
    (tmp_path / "frames.bin").write_bytes(
        valid + frame(12, struct.pack("<I", 1) + full, 100500)
        + frame(138, struct.pack("<I", 2) + gps)
        + frame(138, struct.pack("<I", 0x40000001) + gps)
        + frame(138, b"\x01") + broken
        + frame(138, struct.pack("<I", 0))
        + frame(138, struct.pack("<I", 1) + compact(0x1000, 5, 24500000, 0, 50), 101000)
        + frame(138, struct.pack("<I", 1) + odd_roll, 101500)
        + frame(138, struct.pack("<I", 1) + saturated, 102000)
        + frame(138, struct.pack("<I", 1) + saturated, 102500)
        + frame(138, struct.pack("<I", 1) + gps, 103000)
        + frame(138, struct.pack("<I", 1) + compact(0x10400, 46, 22000000, 1, 50, 5), 103500)
    )
    (tmp_path / "rover.raw").write_bytes(valid)
    rawx_payload = bytearray(48)
    struct.pack_into("<dH", rawx_payload, 0, 604799.9989, 2399)
    rawx_payload[11] = rawx_payload[13] = 1  # numMeas and version
    struct.pack_into("<ddf", rawx_payload, 16, 24500000.125, 128747251.25, -234.5)
    rawx_payload[37] = 5  # GPS PRN
    rawx_payload[42] = 45  # C/N0
    rawx_payload[46] = 7  # pseudorange, phase and half cycle valid
    def rawx(tow, week):
        struct.pack_into("<dH", rawx_payload, 0, tow, week)
        body = b"\x02\x15" + struct.pack("<H", len(rawx_payload)) + rawx_payload
        ck_a = ck_b = 0
        for byte in body:
            ck_a = (ck_a + byte) & 255
            ck_b = (ck_b + ck_a) & 255
        return b"\xb5\x62" + body + bytes((ck_a, ck_b))

    (tmp_path / "rawx.bin").write_bytes(rawx(604799.9989, 2399) + rawx(1.0, 2400))
    # The damaged length swallows the next good header, even at EOF.
    (tmp_path / "damaged.raw").write_bytes(valid[:31] + valid)
    (tmp_path / "short.raw").write_bytes(frame(138, bytes(300))[:31] + valid)
    (tmp_path / "bad-length.raw").write_bytes(valid[:3] + valid)
    (tmp_path / "surround.raw").write_bytes(
        valid + broken + valid[:31] + frame(138, struct.pack("<I", 1) + gps, 101000)
    )
    (tmp_path / "l2only.raw").write_bytes(frame(138, struct.pack("<I", 1) + odd_roll))
    bridge = _bridge()
    run = bridge.split("static bool run_postpos_output(", 1)[1]
    assert 0 < run.find("rtkcollector_reset_rmc_course();") < run.index("int status = postpos(")
    helpers = bridge[bridge.index("#include <algorithm>"):bridge.index("struct NativeResult")] + (
        bridge[bridge.index("static void configure_postprocess_options("):bridge.index("static void release_failed_server_start(")]
    ) + _c_function(bridge, "static long long mock_time_millis(") + "}\n"
    harness = tmp_path / "decode.cpp"
    observer = textwrap.dedent(r"""
        using jobject = void *;
        using jmethodID = void *;
        struct JNIEnv {
            int calls = 0, stage = -1, percent = -1;
            bool ExceptionCheck() { return false; }
            void CallVoidMethod(jobject, jmethodID, int phase, int value) {
                ++calls; stage = phase; percent = value;
            }
        };
    """)
    provenance = bridge[bridge.index("struct NativeResult {"):bridge.index("template <typename T>")]
    provenance += bridge[bridge.index("struct MockInputRun {"):bridge.index("struct RtklibEngineHandle {")]
    provenance += textwrap.dedent(r"""
        struct RtklibEngineHandle {
            rtksvr_t server{};
            MockProvenance mock{};
            NativeResult latest;
            uint64_t decoded_rover_epochs = 0, decoded_correction_messages = 0;
        };
        static RtklibEngineHandle engine;
        static MockProvenance *lookup_mock_provenance(rtksvr_t *server) {
            return server == &engine.server ? &engine.mock : nullptr;
        }
        extern "C" int rtkcollector_test_decode_rover(rtksvr_t *);
    """)
    for signature in (
        "static std::string fix_class_for(", "static std::string double_to_string(",
        "static std::string long_to_string(", "static long long solution_time_millis(",
        "static bool local_accuracy(", "static void update_result_from_server(",
        "static int write_mock_stamped_rover(", 'extern "C" void rtkcollector_mock_rover_frame(',
        'extern "C" void rtkcollector_mock_rover_solved(',
    ):
        provenance += _c_function(bridge, signature)
    harness.write_text(observer + helpers + provenance + textwrap.dedent(r"""
        #include <assert.h>
        static raw_t raw;
        static obsd_t observations[MAXOBS];
        extern "C" int rtkcollector_write_membuf_observed(
            stream_t *, uint8_t *, int, void (*)(void *, uint32_t, int, int), void *);
        struct RingWrite { uint32_t first; int written; int contiguous; };
        static void note_write(void *ctx, uint32_t first, int written, int contiguous) {
            *static_cast<RingWrite *>(ctx) = {first, written, contiguous};
        }
        static void check_ring_boundary() {
            stream_t stream{};
            strinit(&stream);
            assert(stropen(&stream, STR_MEMBUF, STR_MODE_RW, "8"));
            uint8_t data[9]{};
            RingWrite note{};
            assert(strwrite(&stream, data, 5) == 5 && strread(&stream, data, 2) == 2);
            // Three unread plus five newly written fills the ring and discards both.
            assert(rtkcollector_write_membuf_observed(&stream, data, 5, note_write, &note) == 5);
            assert(note.first == 5 && note.written == 5 && !note.contiguous);
            assert(strread(&stream, data, 8) == 0 && strstat(&stream, nullptr) < 0);
            assert(rtkcollector_write_membuf_observed(&stream, data, 4, note_write, &note) == 4);
            assert(note.first == 2 && note.written == 4 && note.contiguous);
            assert(strread(&stream, data, 8) == 4 && strstat(&stream, nullptr) < 0); // Sticky error.
            assert(rtkcollector_write_membuf_observed(&stream, data, 9, note_write, &note) == 8);
            assert(note.first == 6 && note.written == 8 && !note.contiguous);
            assert(rtkcollector_write_membuf_observed(&stream, data, 3, note_write, &note) == 3);
            assert(note.first == 6 && note.written == 3 && note.contiguous);
            strclose(&stream);
        }
        static void check_current_covariance() {
            auto &sol = engine.server.rtk.sol;
            sol.stat = SOLQ_FIX;
            sol.ns = 8;
            engine.server.nmsg[SERVER_STREAM_ROVER][0] = 8;
            engine.server.nmsg[SERVER_STREAM_ROVER][1] = 21;
            engine.server.nmsg[SERVER_STREAM_BASE][0] = 7;
            engine.server.nmsg[SERVER_STREAM_BASE][1] = 13;
            engine.server.nmsg[SERVER_STREAM_BASE][9] = 3;
            // Inject successive solver outcomes; exercise the real construction
            // shared by native feed and snapshot, copying latest on every step.
            engine.mock = {};
            engine.mock.solved.generation = 1;
            auto update = [&](int tow, float x, float y, float z, const char *h, const char *v) {
                sol.time = gpst2time(2400, tow);
                const int height = tow - 100;
                sol.rr[0] = RE_WGS84 + height;
                sol.rr[1] = sol.rr[2] = 0.0;
                sol.qr[0] = x; sol.qr[1] = y; sol.qr[2] = z;
                engine.mock.solved_epoch = mock_time_millis(sol.time);
                NativeResult result = engine.latest;
                result.nmea = "current NMEA";
                result.pos = "current POS";
                update_result_from_server(&engine, &result);
                assert(result.state == "RUNNING" && result.fix_class == "RTK_FIXED");
                assert(result.h_acc_m == h && result.v_acc_m == v);
                assert(engine.decoded_rover_epochs == 8);
                assert(engine.decoded_correction_messages == 20);
                assert(result.base_observation_messages == "7");
                assert(result.lat_deg == "0" && result.lon_deg == "0");
                assert(result.height_m == std::to_string(height));
                const double position[] = {0, 0, static_cast<double>(height)};
                assert(std::fabs(std::stod(result.msl_height_m) - height + geoidh(position)) < 1e-8);
                if (*h) {
                    assert(std::stod(result.north_std_m) == std::sqrt(z));
                    assert(std::stod(result.east_std_m) == std::sqrt(y));
                } else {
                    assert(result.north_std_m.empty() && result.east_std_m.empty());
                }
                assert(result.satellites_used == "8" && result.mock_generation == "1");
                assert(result.gpst_millis == std::to_string(mock_time_millis(sol.time)));
                assert(result.mock_rover_epoch == result.gpst_millis);
                assert(result.timestamp_millis == std::to_string(mock_time_millis(gpst2utc(sol.time))));
                assert(result.mock_solution_utc == result.timestamp_millis);
                assert(result.nmea == "current NMEA" && result.pos == "current POS");
                engine.latest = result;
            };
            const auto nan = std::numeric_limits<float>::quiet_NaN();
            const auto inf = std::numeric_limits<float>::infinity();
            update(100, 4, 9, 16, "5", "2");
            update(101, 16, 0, 36, "6", "4");
            update(102, 49, 16, 9, "5", "7");
            update(103, 9, 16, nan, "", "");
            update(104, 9, inf, 64, "", "");
            update(105, 9, 16, inf, "", "");
            update(106, nan, 16, 81, "", "");
        }
        static void check_upstream_gap() {
            FILE *file = fopen("rawx.bin", "rb");
            uint8_t frames[112]{}, buffer[128]{};
            assert(file && fread(frames, 1, sizeof(frames), file) == sizeof(frames));
            fclose(file);
            auto &svr = engine.server;
            assert(rtksvrinit(&svr));
            auto *rover = svr.stream;
            svr.buff[0] = buffer;
            svr.buffsize = sizeof(buffer);
            svr.format[0] = STRFMT_UBX;
            svr.rtk.opt.mode = PMODE_KINEMA;
            svr.rtk.opt.outsingle = 0;
            assert(init_raw(svr.raw, STRFMT_UBX));
            auto decode = [&](uint8_t *bytes, int size, bool gap_before) {
                assert(write_mock_stamped_rover(&engine, bytes, size, 1, gap_before) == size);
                svr.nb[0] = strread(rover, buffer, sizeof(buffer));
                assert(svr.nb[0] == size && !memcmp(buffer, bytes, size));
                return rtkcollector_test_decode_rover(&svr);
            };
            for (const bool gap : {false, true}) {
                assert(stropen(rover, STR_MEMBUF, STR_MODE_RW, "256"));
                engine.mock = {};
                assert(decode(frames, 23, false) == 0);
                // In the gap case an intervening read was dropped upstream. The
                // bytes reaching the real decoder still form a valid same-epoch
                // RAWX frame, with adjacent ring offsets and the same generation.
                assert(decode(frames + 23, 33, gap) == 1);
                assert(mock_time_millis(svr.obs[0][0].data[0].time) == 1767484799999LL);
                svr.rtk.sol.stat = SOLQ_FIX; // Simulate solve success; decoder and frame hook are real.
                rtkcollector_mock_rover_solved(&svr, 0, 1);
                assert(engine.mock.solved.generation == (gap ? 0 : 1));
                assert(decode(frames + 56, 56, false) == 1);
                rtkcollector_mock_rover_solved(&svr, 0, 1);
                assert(engine.mock.solved.generation == 1 && engine.mock.solved_epoch == 1767484801000LL);
                strclose(rover);
            }
            check_current_covariance();
            free_raw(svr.raw);
            rtksvrfree(&svr);
        }
        static void check_progress() {
            JNIEnv env;
            gtime_t a = gpst2time(2400, 100), b = timeadd(a, 100);
            {
                ReplayProgress progress(&env, &env, &env);
                progress.begin(2);
                settspan(a, a);
                rtkcollector_replay_time(a, 0);
                assert(env.percent == -1);
                settspan(a, b);
                rtkcollector_replay_time(timeadd(a, 50), 0);
                assert(env.stage == 2 && env.percent == 50);
                // A slightly earlier base timestamp is still a forward pass.
                rtkcollector_replay_time(timeadd(a, 50 - DTTOL / 2), 0);
                assert(env.stage == 2 && env.percent == 50);
                rtkcollector_replay_time(b, 0);
                assert(env.percent == 100);
                rtkcollector_replay_time(timeadd(b, -25), 1);
                assert(env.stage == 3 && env.percent == 25);
                rtkcollector_replay_time(a, 1);
                assert(env.percent == 100);
                progress.begin(4);
                assert(env.stage == 4 && env.percent == -1);
                settspan(a, b);
                rtkcollector_replay_time(a, 0);
                assert(env.stage == 4 && env.percent == 0);
            }
            int calls = env.calls;
            rtkcollector_replay_time(b, 0);
            assert(env.calls == calls && !active_progress);
        }
        // Encode GPS L1 observations from the pinned public RINEX using the
        // RXM-RAWX layout consumed by the pinned RTKLIB u-blox decoder.
        static void write_fixture_rawx() {
            obs_t obs{}; nav_t nav{}; sta_t sta{};
            assert(readrnx("sample-rover.obs", 1, "", &obs, &nav, &sta) > 0);
            FILE *out = fopen("paired-solver-rover.ubx", "wb");
            assert(out);
            int begin = 0, epochs = 0;
            while (begin < obs.n) {
                const gtime_t time = obs.data[begin].time;
                int end = begin;
                while (end < obs.n && std::fabs(timediff(obs.data[end].time, time)) < DTTOL) ++end;
                std::vector<uint8_t> payload(16, 0);
                int week = 0;
                const double tow = time2gpst(time, &week);
                // RTCM 1019 expands its 10-bit week using the host clock.
                // Align the fixture with the same era resolution on any host.
                week = adjgpsweek(week % 1024);
                std::memcpy(payload.data(), &tow, sizeof(tow));
                payload[8] = week & 255; payload[9] = (week >> 8) & 255;
                payload[13] = 1;
                for (int i = begin; i < end; ++i) {
                    const auto &o = obs.data[i];
                    int prn = 0;
                    if (satsys(o.sat, &prn) != SYS_GPS || o.P[0] == 0.0 || o.L[0] == 0.0) continue;
                    const size_t offset = payload.size();
                    payload.resize(offset + 32, 0);
                    std::memcpy(payload.data() + offset, &o.P[0], sizeof(double));
                    std::memcpy(payload.data() + offset + 8, &o.L[0], sizeof(double));
                    std::memcpy(payload.data() + offset + 16, &o.D[0], sizeof(float));
                    payload[offset + 21] = static_cast<uint8_t>(prn);
                    payload[offset + 24] = 0xff; payload[offset + 25] = 0xff;
                    payload[offset + 26] = 45;
                    payload[offset + 30] = 7;
                    ++payload[11];
                }
                if (payload[11]) {
                    assert(payload.size() <= 65535);
                    std::vector<uint8_t> frame{0xb5, 0x62, 0x02, 0x15,
                        static_cast<uint8_t>(payload.size() & 255), static_cast<uint8_t>(payload.size() >> 8)};
                    frame.insert(frame.end(), payload.begin(), payload.end());
                    uint8_t a = 0, b = 0;
                    for (size_t i = 2; i < frame.size(); ++i) { a += frame[i]; b += a; }
                    frame.push_back(a); frame.push_back(b);
                    assert(fwrite(frame.data(), frame.size(), 1, out) == 1);
                    ++epochs;
                }
                begin = end;
            }
            assert(epochs >= 3 && fclose(out) == 0);
            free(obs.data); freenav(&nav, 0xff);
        }
        // Mirrors the production strict-segment conversion and solve sequence.
        static bool solve_staged(const std::string &rover, const std::string &base,
                                 const std::string &pos, std::string *error) {
            RinexConversionOutput r{}, b{};
            if (!convert_raw_to_rinex(STRFMT_UBX, 1, rover, pos + ".rover", {}, &r, error) ||
                !r.first_epoch.time || !r.last_epoch.time) return false;
            if (!convert_raw_to_rinex(STRFMT_RTCM3, 1, base, pos + ".base", r.first_epoch,
                                      &b, error, r.first_epoch, r.last_epoch) || !b.first_epoch.time ||
                read_rinex_reference(b.observation) != RinexReference::PRESENT ||
                (r.navigation.empty() && b.navigation.empty())) return false;
            std::vector<std::string> inputs{r.observation, b.observation};
            inputs.insert(inputs.end(), r.navigation.begin(), r.navigation.end());
            inputs.insert(inputs.end(), b.navigation.begin(), b.navigation.end());
            const auto format = pos.size() >= 5 && pos.compare(pos.size() - 5, 5, ".nmea") == 0 ? SOLF_NMEA : SOLF_LLH;
            return run_postpos_output(inputs, "ROVER_KINEMATIC_RTK", 1, SOLTYPE_COMBINED,
                                      format, pos, error);
        }
        static void check_independent_base_solves() {
            obs_t measurements{};
            nav_t navigation{};
            sta_t station{};
            assert(readrnx("sample-base.obs", 1, "", &measurements, &navigation, &station) > 0);
            assert(measurements.n > 10 && norm(station.pos, 3) > 6300000);
            const auto first = measurements.data[0].time;
            const auto last = measurements.data[measurements.n - 1].time;
            const double shift = 4.0;
            write_fixture_rawx();
            obs_t unused{}; nav_t ephemerides{}; sta_t unused_station{};
            assert(readrnx("sample.nav", 1, "", &unused, &ephemerides, &unused_station) > 0);
            for (int run = 0; run < 3; ++run) {
                // The third conversion is a new physical session at A after running B.
                const int base = run % 2;
                static rtcm_t caster;
                assert(init_rtcm(&caster));
                caster.staid = base + 1;
                std::copy(station.pos, station.pos + 3, caster.sta.pos);
                caster.sta.pos[1] += base * shift;
                const std::string prefix = "paired-solver-base-" + std::to_string(run);
                const std::string raw_path = prefix + ".rtcm3";
                const std::string shifted_path = prefix + ".shifted.rtcm3";
                FILE *out = fopen(raw_path.c_str(), "wb");
                FILE *shifted = fopen(shifted_path.c_str(), "wb");
                assert(out && shifted && gen_rtcm3(&caster, 1005, 0, 0));
                assert(fwrite(caster.buff, caster.nbyte, 1, out) == 1);
                assert(fwrite(caster.buff, caster.nbyte, 1, shifted) == 1);
                for (int i = 0; i < ephemerides.n; ++i) {
                    const eph_t &eph = ephemerides.eph[i];
                    if (satsys(eph.sat, nullptr) != SYS_GPS) continue;
                    caster.ephsat = eph.sat;
                    caster.nav.eph[eph.sat - 1] = eph;
                    assert(gen_rtcm3(&caster, 1019, 0, 0));
                    assert(fwrite(caster.buff, caster.nbyte, 1, shifted) == 1);
                }
                int begin = 0;
                while (begin < measurements.n) {
                    caster.time = measurements.data[begin].time;
                    caster.obs.n = 0;
                    int end = begin;
                    while (end < measurements.n && std::fabs(timediff(measurements.data[end].time, caster.time)) < DTTOL) {
                        assert(caster.obs.n < MAXOBS);
                        obsd_t observation = measurements.data[end++];
                        observation.SNR[0] = 45;
                        caster.obs.data[caster.obs.n++] = observation;
                    }
                    assert(end > begin && gen_rtcm3(&caster, 1074, 0, 0));
                    assert(fwrite(caster.buff, caster.nbyte, 1, out) == 1);
                    assert(fwrite(caster.buff, caster.nbyte, 1, shifted) == 1);
                    begin = end;
                }
                assert(fclose(out) == 0);
                assert(fclose(shifted) == 0);
                free_rtcm(&caster);
                RinexConversionOutput paired{};
                std::string error;
                assert(convert_raw_to_rinex(STRFMT_RTCM3, 1, raw_path, prefix, first,
                                            &paired, &error, timeadd(first, -.01), timeadd(last, .01)));
                assert(read_rinex_reference(paired.observation) == RinexReference::PRESENT);
                const auto pos = prefix + ".pos";
                if (!run_postpos_output({"sample-rover.obs", paired.observation, "sample.nav"},
                                        "ROVER_KINEMATIC_RTK", 1, SOLTYPE_COMBINED, SOLF_LLH, pos, &error)) {
                    fprintf(stderr, "%s: %s\n", prefix.c_str(), error.c_str());
                    assert(false);
                }
                if (!solve_staged("paired-solver-rover.ubx", shifted_path, prefix + ".raw.pos", &error)) {
                    fprintf(stderr, "%s raw: %s\n", prefix.c_str(), error.c_str());
                    assert(false);
                }
            }
            free(unused.data); freenav(&ephemerides, 0xff);
            free(measurements.data);
            freenav(&navigation, 0xff);

            struct Epoch {
                std::string time;
                int quality;
                int satellites;
                double east_axis;
            };
            const auto epochs = [](const char *path) {
                std::ifstream pos(path);
                std::vector<Epoch> out;
                std::string row;
                while (std::getline(pos, row)) {
                    if (row.empty() || row[0] == '%') continue;
                    double llh[3]{}, ecef[3]{};
                    int quality{}, satellites{};
                    assert(std::sscanf(row.c_str(), "%*s %*s %lf %lf %lf %d %d",
                                       llh, llh + 1, llh + 2, &quality, &satellites) == 5);
                    if (quality != SOLQ_FIX && quality != SOLQ_FLOAT) continue;
                    llh[0] *= D2R;
                    llh[1] *= D2R;
                    pos2ecef(llh, ecef);
                    out.push_back({row.substr(0, 23), quality, satellites, ecef[1]});
                }
                return out;
            };
            const auto first_base = epochs("paired-solver-base-0.pos");
            const auto second_base = epochs("paired-solver-base-1.pos");
            const auto restored_base = epochs("paired-solver-base-2.pos");
            assert(first_base.size() >= 3 && first_base.size() == restored_base.size());
            for (size_t i = 0; i < first_base.size(); ++i) {
                const auto &a = first_base[i];
                const auto &restored = restored_base[i];
                assert(a.time == restored.time && a.quality == restored.quality &&
                       a.satellites == restored.satellites && std::fabs(a.east_axis - restored.east_axis) < .001);
            }
            std::vector<double> shifts;
            for (const auto &a : first_base) {
                for (const auto &b : second_base) {
                    if (a.time == b.time) shifts.push_back(b.east_axis - a.east_axis);
                }
            }
            // Same measurements but different base coordinates must produce a corresponding
            // ECEF displacement. Reject standalone fixes or a solver reusing the old base.
            assert(shifts.size() >= 3);
            std::sort(shifts.begin(), shifts.end());
            assert(std::fabs(shifts[shifts.size() / 2] - shift) < 1.0);
            const auto raw_a = epochs("paired-solver-base-0.raw.pos");
            const auto raw_b = epochs("paired-solver-base-1.raw.pos");
            const auto raw_restored = epochs("paired-solver-base-2.raw.pos");
            if (raw_a.size() < 3 || raw_a.size() != raw_restored.size()) {
                fprintf(stderr, "raw fix/float counts A=%zu B=%zu A2=%zu\n",
                        raw_a.size(), raw_b.size(), raw_restored.size());
                for (const char *name : {"paired-solver-base-0.raw.pos",
                                         "paired-solver-base-0.raw.pos.base.nav"}) {
                    std::ifstream in(name);
                    std::string line;
                    fprintf(stderr, "first lines of %s:\n", name);
                    for (int i = 0; i < 30 && std::getline(in, line); ++i)
                        fprintf(stderr, "%s\n", line.c_str());
                }
            }
            assert(raw_a.size() >= 3 && raw_a.size() == raw_restored.size());
            for (size_t i = 0; i < raw_a.size(); ++i) {
                assert(raw_a[i].time == raw_restored[i].time && raw_a[i].quality == raw_restored[i].quality &&
                       raw_a[i].satellites == raw_restored[i].satellites &&
                       std::fabs(raw_a[i].east_axis - raw_restored[i].east_axis) < .001);
            }
            shifts.clear();
            for (const auto &a : raw_a) for (const auto &b : raw_b)
                if (a.time == b.time) shifts.push_back(b.east_axis - a.east_axis);
            assert(shifts.size() >= 3);
            std::sort(shifts.begin(), shifts.end());
            assert(std::fabs(shifts[shifts.size() / 2] - shift) < 1.0);
        }
        static void check_conversion() {
            assert(inspect_observations("never-produced.obs") == RinexObservations::ABSENT);
            assert(inspect_observations(".") == RinexObservations::UNREADABLE);
            {
                std::ofstream malformed("truncated-test.obs");
                malformed << std::string(60, ' ') << "RINEX VERSION / TYPE\n";
            }
            assert(inspect_observations("truncated-test.obs") == RinexObservations::UNREADABLE);
            {
                std::ofstream truncated("truncated-epoch-test.obs");
                truncated << std::string(60, ' ') << "RINEX VERSION / TYPE\n";
                truncated << std::string(60, ' ') << "END OF HEADER\n";
                truncated << "> 2026 12 28 00 00 00.0000000  0  1\n";
            }
            assert(inspect_observations("truncated-epoch-test.obs") == RinexObservations::UNREADABLE);
            assert(inspect_navigation("never-produced.nav") == RinexObservations::ABSENT);
            assert(inspect_navigation(".") == RinexObservations::UNREADABLE);
            {
                std::ofstream truncated("truncated-body-test.nav");
                truncated << std::string(60, ' ') << "RINEX VERSION / TYPE\n";
                truncated << std::string(60, ' ') << "END OF HEADER\n";
                truncated << "G01 2026 12 28 00 00 00" << std::string(57, ' ') << '\n';
            }
            assert(inspect_navigation("truncated-body-test.nav") == RinexObservations::UNREADABLE);
            for (const bool complete : {true, false}) {
                const std::string name = complete ? "complete-glonass.nav" : "short-final-glonass.nav";
                const std::string field = " 1.000000000000D+00";
                assert(field.size() == 19);
                {
                    std::ofstream gn(name);
                    gn << std::string(60, ' ') << "RINEX VERSION / TYPE\n";
                    gn << std::string(60, ' ') << "END OF HEADER\n";
                    gn << "R01 2026 12 28 00 00 00" << field << field << field << '\n';
                    for (int i = 0; i < 3; ++i) {
                        gn << "    " << field;
                        if (complete || i != 2) gn << field << field << field;
                        gn << '\n';
                    }
                }
                assert(inspect_navigation(name) ==
                       (complete ? RinexObservations::PRESENT : RinexObservations::UNREADABLE));
            }
            {
                const std::string field = " 1.000000000000D+05";
                auto damaged = field;
                damaged[15] = '\0';
                assert(complete_navigation_fields(field, 0, 1));
                assert(!complete_navigation_fields(damaged, 0, 1));
                {
                    std::ofstream gn("embedded-nul-glonass.nav", std::ios::binary);
                    gn << std::string(60, ' ') << "RINEX VERSION / TYPE\n";
                    gn << std::string(60, ' ') << "END OF HEADER\n";
                    gn << "R01 2026 12 28 00 00 00" << field << field << field << '\n';
                    gn << "    " << field << field << field << field << '\n';
                    gn << "    " << field << damaged << field << field << '\n';
                    gn << "    " << field << field << field << field << '\n';
                }
                assert(inspect_navigation("embedded-nul-glonass.nav") == RinexObservations::UNREADABLE);
            }
            // Same thread, two sessions: hold course only within the first one.
            sol_t position{};
            position.stat = SOLQ_FLOAT;
            position.time = gpst2time(2400, 100);
            position.rr[0] = 6378137.0;
            position.rr[4] = 2.0;
            uint8_t rmc[1024]{};
            outnmea_rmc(rmc, &position);
            position.rr[4] = 0.0;
            outnmea_rmc(rmc, &position);
            assert(std::strstr((const char *)rmc, ",0.00,90.00,"));
            rtkcollector_reset_rmc_course();
            outnmea_rmc(rmc, &position);
            assert(std::strstr((const char *)rmc, ",0.00,0.00,"));
            std::string error;
            RinexConversionOutput rover{}, base{};
            assert(convert_raw_to_rinex(STRFMT_UNICORE, 1, "rover.raw", "rover", {}, &rover, &error));
            assert(timediff(rover.first_epoch, gpst2time(2400, 100)) == 0);
            for (const char *name : {"damaged.raw", "short.raw", "bad-length.raw"}) {
                RinexConversionOutput recovered{};
                assert(convert_raw_to_rinex(STRFMT_UNICORE, 1, name, name, {}, &recovered, &error));
                assert(timediff(recovered.first_epoch, rover.first_epoch) == 0);
            }
            RinexConversionOutput surrounding{};
            assert(convert_raw_to_rinex(STRFMT_UNICORE, 1, "surround.raw", "surround",
                                        {}, &surrounding, &error));
            prcopt_t p{};
            solopt_t s{};
            configure_postprocess_options("UM980_SCREENED", 3, SOLTYPE_COMBINED, SOLF_LLH, &p, &s);
            assert(p.nf == 3 && p.navsys == (SYS_GPS|SYS_GAL|SYS_CMP));
            assert(p.refpos == POSOPT_RINEX && p.rovpos == POSOPT_SINGLE);
            assert(p.modear == ARMODE_CONT && p.bdsmodear && !p.glomodear);
            assert(p.elmin == 28*D2R && p.elmaskar == 35*D2R && p.minlock == 15);
            assert(p.err[6] == 0.003 && p.err[5] == 52 && !p.snrmask.ena[0]);
            assert(p.intpref && p.niter == 2 && s.times == TIMES_UTC && !s.maxsolstd);
            configure_postprocess_options("ROVER_KINEMATIC_RTK", 1, SOLTYPE_COMBINED, SOLF_LLH, &p, &s);
            assert(p.nf == 1 && (p.navsys & SYS_GLO) && s.times == TIMES_GPST);
            static rtcm_t caster;
            assert(init_rtcm(&caster));
            caster.time = rover.first_epoch;
            caster.obs.n = 1;
            caster.obs.data[0] = raw.obs.data[0];
            assert(gen_rtcm3(&caster, 1074, 0, 0));
            FILE *fp = fopen("base.rtcm3", "wb");
            assert(fp && fwrite(caster.buff, caster.nbyte, 1, fp) == 1);
            fclose(fp);
            free_rtcm(&caster);
            assert(convert_raw_to_rinex(STRFMT_RTCM3, 1, "base.rtcm3", "base", rover.first_epoch, &base, &error));
            assert(timediff(base.first_epoch, rover.first_epoch) == 0);
            assert(read_rinex_reference(base.observation) == RinexReference::MISSING);
            assert(read_rinex_reference("unreadable-reference.obs") == RinexReference::UNREADABLE);
            // Same receiver epoch, two distinct base references generated by the pinned encoder.
            for (int id = 1; id <= 2; ++id) {
                assert(init_rtcm(&caster));
                caster.time = rover.first_epoch;
                caster.staid = id;
                caster.sta.pos[0] = 6378137.0;
                caster.sta.pos[1] = id * 300.0;
                caster.obs.n = 1;
                caster.obs.data[0] = raw.obs.data[0];
                std::string path = "strict-base-" + std::to_string(id);
                FILE *paired = fopen((path + ".rtcm3").c_str(), "wb");
                assert(paired && gen_rtcm3(&caster, 1005, 0, 0));
                assert(fwrite(caster.buff, caster.nbyte, 1, paired) == 1);
                assert(gen_rtcm3(&caster, 1074, 0, 0));
                assert(fwrite(caster.buff, caster.nbyte, 1, paired) == 1);
                fclose(paired);
                free_rtcm(&caster);
                RinexConversionOutput scoped{};
                assert(convert_raw_to_rinex(STRFMT_RTCM3, 1, path + ".rtcm3", path,
                                            rover.first_epoch, &scoped, &error,
                                            timeadd(rover.first_epoch, -.01), timeadd(rover.first_epoch, .01)));
                assert(timediff(scoped.first_epoch, rover.first_epoch) == 0);
                assert(read_rinex_reference(scoped.observation) == RinexReference::PRESENT);
                std::ifstream header(scoped.observation);
                std::string row;
                double x{}, y{}, z{};
                while (std::getline(header, row)) {
                    if (row.size() >= 79 && row.compare(60, 19, "APPROX POSITION XYZ") == 0) {
                        assert(std::sscanf(row.c_str(), "%lf %lf %lf", &x, &y, &z) == 3);
                        break;
                    }
                }
                assert(std::fabs(y - id * 300.0) < .001);
                RinexConversionOutput excluded{};
                assert(!convert_raw_to_rinex(STRFMT_RTCM3, 1, path + ".rtcm3", path + "-excluded",
                                             rover.first_epoch, &excluded, &error,
                                             timeadd(rover.first_epoch, 5), timeadd(rover.first_epoch, 7)));
            }
            assert(!run_postpos_output({rover.observation, base.observation}, "ROVER_KINEMATIC_RTK",
                                       1, SOLTYPE_COMBINED, SOLF_NMEA, "empty.nmea", &error));
            assert(error.find("no nav data") != std::string::npos);
            assert(error.find("found observations") == std::string::npos);
            RinexConversionOutput filtered{};
            assert(!convert_raw_to_rinex(STRFMT_UNICORE, 1, "l2only.raw", "filtered", {}, &filtered, &error));
            assert(convert_raw_to_rinex(STRFMT_UNICORE, 2, "l2only.raw", "l2", {}, &filtered, &error));
            reset_rtklib_messages();
            for (int i = 0; i < 1000; i++) showmsg("processing : %d Q=0", i);
            showmsg("error : no nav data");
            assert(current_rtklib_messages() == "error : no nav data");
        }
        static int next(FILE *fp, int stream) {
            if (!stream) return input_unicoref(&raw, fp);
            int result = 0;
            long start = ftell(fp);
            do {
                int b = fgetc(fp);
                assert(b != EOF);
                result = input_unicore(&raw, b);
            } while (raw.nbyte || ftell(fp) - start < 3);
            return result;
        }
        int main(int argc, char **argv) {
            if (argc == 5 && std::strcmp(argv[1], "solve-staged") == 0) {
                std::string error;
                if (!solve_staged(argv[2], argv[3], argv[4], &error)) {
                    fprintf(stderr, "staged solve failed: %s\n", error.c_str());
                    return 1;
                }
                return 0;
            }
            if (argc != 1) {
                fprintf(stderr, "usage: %s [solve-staged rover.ubx base.rtcm3 output.pos-or-nmea]\n", argv[0]);
                return 2;
            }
            check_progress();
            check_ring_boundary();
            check_upstream_gap();
            check_independent_base_solves();
            FILE *rawx = fopen("rawx.bin", "rb");
            assert(rawx);
            raw.obs.data = observations;
            int decoded = 0;
            for (int i = 0; i < 56; i++) decoded = input_ubx(&raw, fgetc(rawx));
            fclose(rawx);
            assert(decoded == 1 && raw.obs.n == 1);
            assert(mock_time_millis(raw.obs.data[0].time) == 1767484799999LL);
            for (int stream = 0; stream <= 1; stream++) {
                FILE *fp = fopen("frames.bin", "rb");
                assert(fp);
                memset(&raw, 0, sizeof(raw));
                memset(observations, 0, sizeof(observations));
                raw.obs.data = observations;
                strcpy(raw.opt, "-RCVSTDS");
                assert(next(fp, stream) == 1 && raw.obs.n == 2);
                obsd_t *g = raw.obs.data, *r = g + 1;
                assert(mock_time_millis(g->time) == 1767484900000LL);
                assert(mock_time_millis(gpst2utc(g->time)) == 1767484882000LL);
                assert(g->sat == satno(SYS_GPS,5) && g->code[0] == CODE_L1C);
                assert(g->P[0] == 24500000.125 && g->L[0] == 128747251.25);
                assert(g->D[0] == -234.5 && g->SNR[0] == 45);
                assert(g->Pstd[0] == 0.075f && g->Lstd[0] == 4.0/512);
                assert(raw.lockt[g->sat-1][0] == 321.0/32);
                assert(r->sat == satno(SYS_GLO,9) && raw.nav.glo_fcn[8] == 6);
                assert(r->P[0] == 22000000.5 && r->L[0] == 117478000.5 && r->D[0] == 125.25);
                if (!stream) check_conversion();
                assert(next(fp, stream) == 1 && raw.obs.n == 1);
                assert(mock_time_millis(g->time) == 1767484900500LL);
                assert(g->P[0] == 24500000.125 && g->L[0] == 128747251.25 && g->D[0] == -234.5);
                for (int j = 0; j < 4; j++) assert(next(fp, stream) == -1);
                assert(next(fp, stream) == 0);
                assert(next(fp, stream) == 1 && raw.obs.n == 1);
                assert(g->P[0] == 24500000 && g->L[0] == 0 && g->D[0] == 0);
                assert(next(fp, stream) == 1 && g->sat == satno(SYS_GPS,31));
                assert(g->code[NFREQ+1] == CODE_L2S);
                assert(g->P[NFREQ+1] == 20333277.1484375 && g->L[NFREQ+1] == 83261368.60546875);
                assert(next(fp, stream) == 1 && !(g->LLI[0] & LLI_SLIP));
                assert(next(fp, stream) == 1 && !(g->LLI[0] & LLI_SLIP));
                assert(next(fp, stream) == 1 && (g->LLI[0] & LLI_SLIP));
                strcpy(raw.opt, "-GLOBIAS=0.25");
                assert(next(fp, stream) == 1 && g->sat == satno(SYS_GLO,9));
                assert(g->P[0] == 0 && g->L[0] == 0 && g->D[0] == 50);
                assert(fgetc(fp) == EOF);
                fclose(fp);
            }
        }
    """), encoding="utf-8")
    build = tmp_path / "build"
    subprocess.run(["cmake", "-S", str(tmp_path), "-B", str(build), "-DCMAKE_C_COMPILER=clang",
                    "-DCMAKE_CXX_COMPILER=clang++", "-DCMAKE_BUILD_TYPE=Debug"], check=True, timeout=60)
    subprocess.run(["cmake", "--build", str(build), "-j2"], check=True, timeout=180)
    subprocess.run([str(build / "rtkcollector_rtklib")], cwd=tmp_path, check=True, timeout=20)
    cli_pos = tmp_path / "cli-staged.pos"
    subprocess.run([str(build / "rtkcollector_rtklib"), "solve-staged",
                    str(tmp_path / "paired-solver-rover.ubx"),
                    str(tmp_path / "paired-solver-base-0.shifted.rtcm3"), str(cli_pos)],
                   cwd=tmp_path, check=True, timeout=20)
    def solution_rows(path):
        rows = {}
        for line in path.read_text(encoding="ascii").splitlines():
            if not line or line.startswith("%"):
                continue
            fields = line.split()
            if int(fields[5]) not in (1, 2):
                continue
            key = fields[0], fields[1][:8]
            rows[key] = tuple(map(float, fields[2:5]))
        return rows
    cli_rows = solution_rows(cli_pos)
    reference_rows = solution_rows(tmp_path / "paired-solver-base-0.raw.pos")
    common = cli_rows.keys() & reference_rows.keys()
    assert len(common) >= 3
    for epoch in common:
        actual, expected = cli_rows[epoch], reference_rows[epoch]
        assert abs(actual[0] - expected[0]) < 0.00001
        assert abs(actual[1] - expected[1]) < 0.00001
        assert abs(actual[2] - expected[2]) < 1.0
    surrounded = (tmp_path / "surround.obs").read_text(encoding="ascii").splitlines()
    assert [float(line.split()[6]) for line in surrounded if line.startswith("> ")] == [40.0, 41.0]
    assert sum(line.startswith("G05") and "24500000.125" in line for line in surrounded) == 2
    for kind in ("rover", "base"):
        obs = (tmp_path / f"{kind}.obs").read_text(encoding="ascii").splitlines()
        assert any(line.startswith("> ") for line in obs)
        assert any(line.startswith("G05") and "24500000." in line for line in obs)


def test_native_bridge_exports_expected_jni_symbols():
    bridge = (REPO_ROOT / "app/src/main/cpp/rtklib_bridge.cpp").read_text(encoding="utf-8")

    for symbol in (
        "nativeRtklibVersion",
        "nativeRtklibCreate",
        "nativeRtklibStart",
        "nativeRtklibFeed",
        "nativeRtklibSnapshot",
        "nativeRtklibPostprocess",
        "nativeRtklibStop",
        "nativeRtklibDestroy",
    ):
        assert f"Java_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_{symbol}" in bridge


def test_native_postprocess_uses_rtklib_library_calls_without_cli_shellout():
    bridge = (REPO_ROOT / "app/src/main/cpp/rtklib_bridge.cpp").read_text(encoding="utf-8")

    assert "convrnx(" in bridge
    assert "postpos(" in bridge
    assert "SOLTYPE_FORWARD" in bridge
    assert "SOLTYPE_COMBINED" in bridge
    assert "inputs.push_back(rover_rinex.observation);" in bridge
    assert "inputs.push_back(base_rinex.observation);" in bridge
    assert "system(" not in bridge
    assert "popen(" not in bridge


def test_native_postprocess_dates_rtcm_from_recorded_rover_observations():
    # Unseeded RTCM MSM falls back to the week of replay, not the week of capture.
    bridge = _bridge()
    convert = bridge.split("static bool convert_raw_to_rinex(", 1)[1].split(
        "static bool run_postpos_output(", 1
    )[0]
    assert convert.index("configure_rinex_options(") < convert.index("rnxopt.trtcm = reference_time;")
    assert convert.index("rnxopt.trtcm = reference_time;") < convert.index("convrnx(")
    assert convert.index("convrnx(") < convert.index("output->first_epoch = rnxopt.tstart;")
    post = _entrypoint(bridge, "Postprocess")
    base = post.split("bool base_ok = convert_raw_to_rinex(", 1)[1].split(");", 1)[0]
    assert "STRFMT_RTCM3" in base and "rover_rinex.first_epoch" in base
    assert post.index("!rover_rinex.first_epoch.time") < post.index("bool base_ok")


def test_native_postprocess_uses_converted_base_rinex_reference_position():
    bridge = (REPO_ROOT / "app/src/main/cpp/rtklib_bridge.cpp").read_text(encoding="utf-8")
    postprocess_options = bridge.split("static void configure_postprocess_options(", maxsplit=1)[1]
    postprocess_options = postprocess_options.split("static void configure_rinex_options(", maxsplit=1)[0]

    assert "prcopt->refpos = POSOPT_RINEX;" in postprocess_options
    assert "prcopt->refpos = POSOPT_RTCM;" not in postprocess_options


def test_native_live_rtklib_keeps_rtcm_reference_position():
    bridge = (REPO_ROOT / "app/src/main/cpp/rtklib_bridge.cpp").read_text(encoding="utf-8")
    live_options = bridge.split("static void configure_options(", maxsplit=1)[1]
    live_options = live_options.split("static void configure_postprocess_options(", maxsplit=1)[0]

    assert "engine->prcopt.refpos = POSOPT_RTCM;" in live_options
    assert "engine->prcopt.refpos = POSOPT_RINEX;" not in live_options


def test_native_bridge_defines_rtklib_postprocessing_callbacks():
    bridge = (REPO_ROOT / "app/src/main/cpp/rtklib_bridge.cpp").read_text(encoding="utf-8")

    assert 'extern "C" int showmsg' in bridge
    assert 'extern "C" void settspan' in bridge
    # The pinned replacement carries the solver's actual pass direction.
    cmake = (REPO_ROOT / "app/src/main/cpp/CMakeLists.txt").read_text(encoding="utf-8")
    assert 'string(REPLACE "settime(time);"' in cmake
    assert 'rtkcollector_replay_time(time, reverse);' in cmake
    assert 'extern "C" void rtkcollector_replay_time(gtime_t time, int reverse)' in bridge


def test_native_postprocess_preserves_rtklib_messages_in_failure_details():
    bridge = (REPO_ROOT / "app/src/main/cpp/rtklib_bridge.cpp").read_text(encoding="utf-8")

    assert "#include <cstdarg>" in bridge
    assert "thread_local std::string rtklib_show_messages" in bridge
    assert "std::vsnprintf" in bridge
    assert "rtklib_show_messages.clear()" in bridge
    assert '"RTKLIB postpos failed for "' in bridge
    assert "status=" in bridge
    assert "rtklib_show_messages" in bridge


def test_native_postprocess_does_not_pass_null_convrnx_outputs():
    bridge = (REPO_ROOT / "app/src/main/cpp/rtklib_bridge.cpp").read_text(encoding="utf-8")

    assert "outputs[i] = nullptr" not in bridge
    assert "convrnx(format, &rnxopt, input.c_str(), outputs.data())" in bridge


def test_native_bridge_guards_jni_inputs_before_dereferencing():
    bridge = (REPO_ROOT / "app/src/main/cpp/rtklib_bridge.cpp").read_text(encoding="utf-8")

    assert "class ScopedUtfChars" in bridge
    assert "if (!preset_chars.ok() || !rover_chars.ok() || !correction_chars.ok())" in bridge
    assert "!receiver_rx_chars.ok()" in bridge
    assert "!output_nmea_chars.ok() || !output_pos_chars.ok()" in bridge
    assert "if (!bytes)" in bridge


def _bridge():
    return (REPO_ROOT / "app/src/main/cpp/rtklib_bridge.cpp").read_text(encoding="utf-8")


def _entrypoint(bridge, name):
    return bridge.split(f"RtklibNativeBridgeKt_nativeRtklib{name}(", 1)[1].split(
        'extern "C" JNIEXPORT', 1
    )[0]


def test_native_handles_are_non_recycled_ids_not_dereferenceable_addresses():
    bridge = _bridge()
    assert "reinterpret_cast<RtklibEngineHandle *>" not in bridge
    assert "reinterpret_cast<intptr_t>(engine)" not in bridge
    registry = bridge.split("static std::mutex engine_registry_mutex;", 1)[1].split(
        "static std::string fix_class_for", 1
    )[0]
    assert "std::shared_ptr<RtklibEngineHandle>" in registry
    assert "std::numeric_limits<jlong>::max()" in registry
    assert "next_engine_id++" in registry
    assert "if (handle <= 0)" in registry
    assert "engine_registry.find(handle)" in registry
    assert "engine_registry.erase" in registry
    assert "rtksvr" not in registry
    assert "register_engine(std::make_shared<RtklibEngineHandle>())" in _entrypoint(bridge, "Create")


def test_native_entrypoints_share_lifetime_and_exclude_destroy_before_engine_access():
    bridge = _bridge()
    access = bridge.split("class EngineAccess", 1)[1].split("static std::string fix_class_for", 1)[0]
    assert "find_engine(handle)" in access
    assert "std::unique_lock<std::mutex>(engine_->mutex)" in access
    assert "!engine_->destroyed" in access
    assert access.index("std::shared_ptr<RtklibEngineHandle> engine_;") < access.index(
        "std::unique_lock<std::mutex> lock_;"
    )
    for name in ("Start", "Feed", "Snapshot", "Stop"):
        entry = _entrypoint(bridge, name)
        assert entry.index("EngineAccess access(handle);") < entry.index("auto *engine = access.get();")
        assert "if (!engine)" in entry
    destroy = _entrypoint(bridge, "Destroy")
    assert destroy.index("take_engine(handle)") < destroy.index("lock(engine->mutex)")
    assert destroy.index("engine->destroyed = true;") < destroy.index("release_rtklib_state(engine.get())")
    assert "delete engine" not in destroy
    assert "RtklibEngineHandle::~RtklibEngineHandle()" in bridge
    start = _entrypoint(bridge, "Start")
    assert "ScopedServerStart rollback(engine);" in start
    assert "rollback.commit();" in start


def test_jni_allocations_and_exceptions_have_scoped_failure_cleanup():
    bridge = _bridge()
    assert "class ScopedLocalRef" in bridge
    assert "if (value_) env_->DeleteLocalRef(value_);" in bridge
    assert '"java/lang/OutOfMemoryError"' in bridge
    assert "catch (const std::bad_alloc &)" in bridge
    for name in ("Version", "Create", "Start", "Feed", "Snapshot", "Postprocess", "Stop", "Destroy"):
        entry = _entrypoint(bridge, name)
        assert "env->ExceptionCheck()" in entry or "new_java_string(env," in entry
        assert "catch (...)" in entry
        assert "translate_native_exception(env);" in entry
    utf = bridge.split("class ScopedUtfChars", 1)[1].split("struct RtklibEngineHandle", 1)[0]
    assert "value_ && !env_->ExceptionCheck()" in utf
    assert "env_->ReleaseStringUTFChars(value_, chars_)" in utf
    result = bridge.split("static jobjectArray to_java_result", 1)[1].split("}  // namespace", 1)[0]
    assert "ScopedLocalRef<jclass>" in result
    assert "ScopedLocalRef<jobjectArray>" in result
    assert "ScopedLocalRef<jstring>" in result
    assert "jni_allocation_ok(env, string_class.get())" in result
    assert "jni_allocation_ok(env, array.get())" in result
    assert "jni_allocation_ok(env, item.get())" in result
    assert result.index("jni_allocation_ok(env, item.get())") < result.index("SetObjectArrayElement")
    assert "return array.release();" in result
    feed = _entrypoint(bridge, "Feed")
    length_check = feed.split("GetArrayLength(bytes);", 1)[1]
    assert length_check.index("if (env->ExceptionCheck())") < length_check.index("std::vector<uint8_t>")
    assert "if (length > 0)" in feed
    assert "int written = length > 0\n" in bridge
    region = feed.split("GetByteArrayRegion", 1)[1]
    assert region.index("if (env->ExceptionCheck())") < region.index("feed_server_bytes")
    # This bridge returns String/String[] only; the audit's NewObject claim is not applicable.
    assert "NewObject(" not in bridge


def test_rtklib_message_allocation_failure_does_not_unwind_through_c_resources():
    bridge = _bridge()
    callback = bridge.split('extern "C" int showmsg(', 1)[1].split('extern "C" void settspan', 1)[0]
    assert "catch (const std::bad_alloc &)" in callback
    assert "rtklib_message_allocation_failed = true;" in callback
    assert "return 1;" in callback
    assert bridge.count("if (rtklib_message_allocation_failed) throw std::bad_alloc();") == 2


def test_native_boundary_preserves_downstream_disabled_sentinels_and_stop_join():
    bridge = _bridge()
    assert 'outputs[i] = buffers[i].data();' in bridge
    assert 'outputs[i] = nullptr' not in bridge
    assert 'const char *rcvopts[3] = {"", "", ""};' in bridge
    assert 'const char *cmds[3] = {nullptr, nullptr, nullptr};' in bridge
    postpos = bridge.split("int status = postpos(", 1)[1].split(");", 1)[0]
    assert 'output.c_str(),\n        "",\n        ""' in postpos
    stop = _entrypoint(bridge, "Stop")
    assert stop.index("rtksvrstop(&engine->server, cmds)") < stop.index("engine->server_started = false")
    release = bridge.split("static void release_rtklib_state(", 1)[1].split(
        "static void drain_stream_to_string", 1
    )[0]
    assert release.index("rtksvrstop(") < release.index("rtksvrfree(")


def test_native_registry_invalid_stale_double_destroy_and_concurrent_ownership(tmp_path):
    """Compile the actual registry/guard/destroy code with an instrumented engine, not RTKLIB."""
    compiler = shutil.which("clang++") or shutil.which("c++")
    if compiler is None:
        pytest.skip("A C++17 compiler is required for the isolated handle ownership test")
    bridge = _bridge()
    assert "static std::mutex engine_registry_mutex;" in bridge
    registry = bridge.split("static std::mutex engine_registry_mutex;", 1)[1].split(
        "static std::string fix_class_for", 1
    )[0]
    destroy = bridge[bridge.index('extern "C" JNIEXPORT void JNICALL\nJava_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_nativeRtklibDestroy'):]
    source = textwrap.dedent(r"""
        #include <atomic>
        #include <cassert>
        #include <cstdint>
        #include <future>
        #include <limits>
        #include <memory>
        #include <mutex>
        #include <stdexcept>
        #include <thread>
        #include <unordered_map>
        #include <utility>
        using jlong = long long;
        using jclass = void *;
        #define JNIEXPORT
        #define JNICALL
        struct JNIEnv { bool ExceptionCheck() { return false; } };
        static std::atomic<int> releases{0}, destructions{0};
        struct RtklibEngineHandle {
            std::mutex mutex;
            bool destroyed = false, initialized = true;
            ~RtklibEngineHandle() { ++destructions; }
        };
        static void release_rtklib_state(RtklibEngineHandle *engine) {
            if (engine->initialized) { engine->initialized = false; ++releases; }
        }
        static void translate_native_exception(JNIEnv *) { assert(false); }
        static std::mutex engine_registry_mutex;
    """) + registry + destroy + textwrap.dedent(r"""
        int main() {
            JNIEnv env;
            auto destroy = [&](jlong id) {
                Java_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_nativeRtklibDestroy(&env, nullptr, id);
            };
            for (jlong invalid : {0LL, -1LL, 42LL, std::numeric_limits<jlong>::max()}) {
                assert(!EngineAccess(invalid).get());
                destroy(invalid);
            }
            auto owner = std::make_shared<RtklibEngineHandle>();
            std::weak_ptr<RtklibEngineHandle> weak = owner;
            jlong old = register_engine(owner);
            owner.reset();
            std::thread closer;
            {
                EngineAccess active(old);
                assert(active.get());
                closer = std::thread([&] { destroy(old); });
                // Removal must precede waiting for this instance's mutex.
                while (find_engine(old)) std::this_thread::yield();
                assert(!weak.expired());
                assert(releases == 0);
                assert(!EngineAccess(old).get());
                destroy(old);  // Concurrent double destroy must not wait on active.
                jlong other = register_engine(std::make_shared<RtklibEngineHandle>());
                assert(other != old);
                { EngineAccess unrelated(other); assert(unrelated.get()); }
                destroy(other);  // An unrelated instance must progress while active is locked.
                assert(releases == 1);
            }
            closer.join();
            assert(weak.expired());
            assert(releases == 2 && destructions == 2);
            destroy(old);
            assert(releases == 2);
            // An owner acquired before removal but waiting on the mutex must not revive it.
            jlong next = register_engine(std::make_shared<RtklibEngineHandle>());
            assert(next != old);
            auto borrowed = find_engine(next);
            destroy(next);
            { std::lock_guard<std::mutex> lock(borrowed->mutex); assert(borrowed->destroyed); }
            assert(!EngineAccess(next).get());
            borrowed.reset();
            // Never wrap/recycle IDs, even at signed jlong exhaustion.
            next_engine_id = static_cast<uint64_t>(std::numeric_limits<jlong>::max());
            jlong last = register_engine(std::make_shared<RtklibEngineHandle>());
            assert(last == std::numeric_limits<jlong>::max());
            bool exhausted = false;
            try { register_engine(std::make_shared<RtklibEngineHandle>()); }
            catch (const std::overflow_error &) { exhausted = true; }
            assert(exhausted);
            destroy(last);
        }
    """)
    harness = tmp_path / "native_handle_ownership.cpp"
    harness.write_text(source, encoding="utf-8")
    executable = tmp_path / "native_handle_ownership"
    subprocess.run([compiler, "-std=c++17", "-pthread", "-Wall", "-Wextra", "-Werror",
                    str(harness), "-o", str(executable)], check=True, timeout=60)
    subprocess.run([str(executable)], check=True, timeout=15)


def test_native_jni_allocation_failure_releases_locals_and_preserves_pending_exception(tmp_path):
    """Run actual JNI adapter helpers against a checked fault-injecting JNI test double."""
    compiler = shutil.which("clang++") or shutil.which("c++")
    if compiler is None:
        pytest.skip("A C++17 compiler is required for isolated JNI allocation tests")
    bridge = _bridge()
    assert "class ScopedLocalRef" in bridge
    helpers = bridge[bridge.index("template <typename T>"):bridge.index("struct MockInputRun {")]
    native_result = bridge[bridge.index("struct NativeResult"):bridge.index("template <typename T>")]
    to_java = bridge[bridge.index("static jobjectArray to_java_result"):bridge.index("}  // namespace", bridge.index("static jobjectArray to_java_result"))]
    number = bridge[bridge.index("static std::string long_to_string"):bridge.index("static long long solution_time_millis")]
    source = textwrap.dedent(r"""
        #include <cassert>
        #include <cstdint>
        #include <cstring>
        #include <new>
        #include <sstream>
        #include <string>
        #include <utility>
        struct Object { bool live = false; };
        using jobject = Object *;
        using jclass = jobject;
        using jstring = jobject;
        using jobjectArray = jobject;
        constexpr int SOLUTION_FIELD_COUNT = 24;
        struct JNIEnv {
            Object objects[64];
            int calls = 0, live = 0, fail_at = 0, sets = 0, utf_calls = 0, utf_releases = 0;
            int utf_fail_at = 0, set_fail_at = -1;
            bool failure_throws = true;
            const char *exception = nullptr;
            bool ExceptionCheck() { return exception != nullptr; }
            jobject allocate() {
                assert(!exception);
                if (++calls == fail_at) {
                    if (failure_throws) exception = "original allocation exception";
                    return nullptr;
                }
                assert(calls < 64);
                objects[calls].live = true;
                ++live;
                return &objects[calls];
            }
            jclass FindClass(const char *) { return allocate(); }
            jstring NewStringUTF(const char *value) { assert(value); return allocate(); }
            jobjectArray NewObjectArray(int count, jclass type, jobject) {
                assert(count == SOLUTION_FIELD_COUNT && type && type->live && !exception);
                return allocate();
            }
            void DeleteLocalRef(jobject object) {
                assert(object && object->live);
                object->live = false;
                --live;
            }
            void SetObjectArrayElement(jobjectArray array, int index, jstring item) {
                assert(array && array->live && item && item->live && !exception && index < SOLUTION_FIELD_COUNT);
                ++sets;
                if (index == set_fail_at) exception = "original array element exception";
            }
            int ThrowNew(jclass type, const char *message) {
                assert(type && type->live && !exception);
                exception = message;
                return 0;
            }
            const char *GetStringUTFChars(jstring value, void *) {
                assert(value && !exception);
                if (++utf_calls == utf_fail_at) { exception = "original UTF exception"; return nullptr; }
                return "test";
            }
            void ReleaseStringUTFChars(jstring value, const char *chars) {
                assert(value && chars);  // This release is legal while an exception is pending.
                ++utf_releases;
            }
        };
        struct RtklibEngineHandle {
            uint64_t decoded_rover_epochs = 0, decoded_correction_messages = 0;
        };
    """) + native_result + helpers + number + to_java + textwrap.dedent(r"""
        int main() {
            NativeResult result;
            for (bool throws : {false, true}) {
                // FindClass, NewObjectArray and every NewStringUTF allocation.
                for (int fail_at = 1; fail_at <= SOLUTION_FIELD_COUNT + 2; ++fail_at) {
                    JNIEnv env;
                    env.fail_at = fail_at;
                    env.failure_throws = throws;
                    assert(!to_java_result(&env, nullptr, result));
                    assert(env.ExceptionCheck() && env.live == 0);
                    if (throws) assert(!std::strcmp(env.exception, "original allocation exception"));
                }
            }
            JNIEnv success;
            jobjectArray array = to_java_result(&success, nullptr, result);
            assert(array && success.live == 1 && success.sets == SOLUTION_FIELD_COUNT && !success.ExceptionCheck());
            success.DeleteLocalRef(array);
            assert(success.live == 0);
            for (int index = 0; index < SOLUTION_FIELD_COUNT; ++index) {
                JNIEnv set_failure;
                set_failure.set_fail_at = index;
                assert(!to_java_result(&set_failure, nullptr, result));
                assert(set_failure.live == 0 && set_failure.sets == index + 1);
                assert(!std::strcmp(set_failure.exception, "original array element exception"));
            }
            JNIEnv pending;
            pending.exception = "keep me";
            assert(!jni_input_error(&pending, "must not replace exception"));
            assert(!to_java_result(&pending, nullptr, result));
            assert(pending.calls == 0 && !std::strcmp(pending.exception, "keep me"));
            try { throw std::bad_alloc(); } catch (...) { translate_native_exception(&pending); }
            assert(pending.calls == 0 && !std::strcmp(pending.exception, "keep me"));
            Object input;
            JNIEnv utf;
            utf.utf_fail_at = 2;
            {
                ScopedUtfChars first(&utf, &input);
                ScopedUtfChars failed(&utf, &input);
                ScopedUtfChars skipped(&utf, &input);
                assert(!first.ok() && !failed.ok() && !skipped.ok());
                assert(utf.utf_calls == 2);
            }
            assert(utf.utf_releases == 1 && !std::strcmp(utf.exception, "original UTF exception"));
            JNIEnv oom;
            try {
                ScopedUtfChars chars(&oom, &input);
                assert(chars.ok());
                throw std::bad_alloc();
            } catch (...) { translate_native_exception(&oom); }
            assert(oom.utf_releases == 1 && oom.ExceptionCheck() && oom.live == 0);
        }
    """)
    harness = tmp_path / "jni_allocation_failures.cpp"
    harness.write_text(source, encoding="utf-8")
    executable = tmp_path / "jni_allocation_failures"
    subprocess.run([compiler, "-std=c++17", "-Wall", "-Wextra", "-Werror",
                    str(harness), "-o", str(executable)], check=True, timeout=60)
    subprocess.run([str(executable)], check=True, timeout=15)


def test_native_failed_start_rolls_back_actual_adapter_allocations(tmp_path):
    """Exercise actual adapter rollback with fault-injected downstream ownership states.

    The doubles model pinned rtksvrstart allocation order and decoder self-cleanup;
    they are not a replacement for testing the pinned RTKLIB implementation.
    """
    compiler = shutil.which("clang++") or shutil.which("c++")
    if compiler is None:
        pytest.skip("A C++17 compiler is required for the partial-start cleanup test")
    bridge = _bridge()
    cleanup_begin = ("static void release_failed_server_start(" if "static void release_failed_server_start(" in bridge
                     else "static void release_rtklib_state(")
    cleanup = bridge[bridge.index(cleanup_begin):
                     bridge.index("static void drain_stream_to_string(")]
    # Interpose only adapter deallocations so the ledger can detect double frees.
    cleanup = cleanup.replace("std::free(", "tracked_free(")
    source = textwrap.dedent(r"""
        #include <cassert>
        #include <cstdlib>
        #include <cstdint>
        #include <future>
        #include <memory>
        #include <new>
        #include <thread>
        #include <unordered_set>
        constexpr int MAXSTRRTK = 8;
        struct raw_t { void *owned[6]{}; };
        struct rtcm_t { void *owned[3]{}; void *dgps = nullptr; };
        struct stream_t { void *port = nullptr; };
        struct rtksvr_t {
            uint8_t *buff[3]{}, *pbuf[3]{}, *sbuf[2]{};
            int nb[3]{}, npb[3]{}, nsb[2]{};
            raw_t raw[3];
            rtcm_t rtcm[3];
            stream_t stream[MAXSTRRTK];
            void *nav = nullptr;
        };
        struct RtklibEngineHandle {
            rtksvr_t server;
            bool server_initialized = false, server_started = false, server_start_pending = false;
            uint64_t decoded_rover_epochs = 1, decoded_correction_messages = 1;
            ~RtklibEngineHandle();
        };
        static std::unordered_set<void *> owned;
        static int calls = 0, fail_at = 0, frees = 0, joins = 0, raw_frees = 0;
        static bool worker_active = false;
        static void unregister_mock_provenance(RtklibEngineHandle *) { assert(!worker_active); }
        static void *allocate() {
            if (++calls == fail_at) return nullptr;
            auto *p = std::malloc(1);
            assert(p && owned.insert(p).second);
            return p;
        }
        static void tracked_free(void *p) {
            assert(!worker_active);
            if (p) { assert(owned.erase(p) == 1); ++frees; std::free(p); }
        }
        static void free_raw(raw_t *raw) {
            ++raw_frees;
            for (auto &p : raw->owned) { tracked_free(p); p = nullptr; }
        }
        static void free_rtcm(rtcm_t *rtcm) {
            for (auto &p : rtcm->owned) { tracked_free(p); p = nullptr; }
            // dgps aliases server nav: the decoder must not free it.
        }
        static void strclose(stream_t *stream) {
            tracked_free(stream->port); stream->port = nullptr;
        }
        static void rtksvrfree(rtksvr_t *server) {
            tracked_free(server->nav);  // Pinned free does not null its owned pointers.
        }
        static void worker_cleanup(rtksvr_t *s) {
            for (auto &stream : s->stream) strclose(&stream);
            for (int i = 0; i < 3; ++i) {
                tracked_free(s->buff[i]); s->buff[i] = nullptr;
                tracked_free(s->pbuf[i]); s->pbuf[i] = nullptr;
                free_raw(s->raw + i); free_rtcm(s->rtcm + i);
            }
            for (auto &p : s->sbuf) { tracked_free(p); p = nullptr; }
        }
        static void rtksvrstop(rtksvr_t *s, const char **cmds) {
            assert(cmds && !cmds[0] && !cmds[1] && !cmds[2] && worker_active);
            std::promise<void> exit;
            auto ready = exit.get_future();
            std::thread worker([&] { worker_active = false; worker_cleanup(s); exit.set_value(); });
            ready.wait();
            worker.join();
            ++joins;
        }
    """) + cleanup + textwrap.dedent(r"""
        static void initialize(RtklibEngineHandle *engine) {
            calls = 0; fail_at = 0;
            engine->server.nav = allocate();
            engine->server_initialized = true;
        }
        static bool start(rtksvr_t *s, int stream_failure, bool thread_failure) {
            for (int i = 0; i < 3; ++i) {
                s->buff[i] = static_cast<uint8_t *>(allocate());
                if (!s->buff[i]) return false;
                s->pbuf[i] = static_cast<uint8_t *>(allocate());
                if (!s->pbuf[i]) return false;
                for (auto &p : s->raw[i].owned) {
                    p = allocate();
                    if (!p) { free_raw(s->raw + i); break; }
                }
                for (auto &p : s->rtcm[i].owned) {
                    p = allocate();
                    if (!p) { free_rtcm(s->rtcm + i); break; }
                }
                s->rtcm[i].dgps = s->nav;
            }
            for (auto &p : s->sbuf) {
                p = static_cast<uint8_t *>(allocate());
                if (!p) return false;
            }
            for (int i = 0; i < MAXSTRRTK; ++i) {
                s->stream[i].port = allocate();
                if (i == stream_failure || !s->stream[i].port) {
                    // A partially opened failed stream may still own resources.
                    for (int j = 0; j < i; ++j) strclose(s->stream + j);
                    return false;
                }
            }
            if (thread_failure) {
                for (auto &stream : s->stream) strclose(&stream);
                return false;
            }
            worker_active = true;
            return true;
        }
        static void assert_released(RtklibEngineHandle *engine) {
            assert(owned.empty());
            assert(!engine->server_initialized && !engine->server_started && !engine->server_start_pending);
            assert(!engine->decoded_rover_epochs && !engine->decoded_correction_messages);
            int count = frees;
            release_rtklib_state(engine);
            assert(frees == count);
        }
        int main() {
            // Every allocation boundary, including decoder failures ignored by pinned start.
            for (int failure = 43; failure >= 1; --failure) {
                auto engine = std::make_unique<RtklibEngineHandle>();
                initialize(engine.get());
                calls = 0; fail_at = failure;
                {
                    ScopedServerStart rollback(engine.get());
                    engine->server_start_pending = true;
                    if (start(&engine->server, -1, false)) {
                        engine->server_started = true;
                        engine->server_start_pending = false;
                    }
                }
                assert_released(engine.get());
            }
            for (int failure = 0; failure < MAXSTRRTK; ++failure) {
                RtklibEngineHandle engine;
                initialize(&engine);
                { ScopedServerStart rollback(&engine); engine.server_start_pending = true;
                  assert(!start(&engine.server, failure, false)); }
                assert_released(&engine);
            }
            { RtklibEngineHandle engine; initialize(&engine);
              { ScopedServerStart rollback(&engine); engine.server_start_pending = true;
                assert(!start(&engine.server, -1, true)); }
              assert_released(&engine); }
            // Exceptions before downstream start and after successful thread creation.
            for (bool after_start : {false, true}) {
                RtklibEngineHandle engine;
                initialize(&engine);
                try {
                    ScopedServerStart rollback(&engine);
                    if (after_start) {
                        engine.server_start_pending = true;
                        assert(start(&engine.server, -1, false));
                        engine.server_started = true;
                        engine.server_start_pending = false;
                    }
                    throw std::bad_alloc();
                } catch (const std::bad_alloc &) {}
                assert_released(&engine);
            }
            // Explicit normal stop followed by destroy must not free worker allocations again.
            { RtklibEngineHandle engine; initialize(&engine);
              { ScopedServerStart rollback(&engine); engine.server_start_pending = true;
                assert(start(&engine.server, -1, false)); engine.server_started = true;
                engine.server_start_pending = false; rollback.commit(); }
              const char *cmds[3] = {nullptr, nullptr, nullptr};
              rtksvrstop(&engine.server, cmds); engine.server_started = false;
              int worker_frees = raw_frees;
              release_rtklib_state(&engine); assert_released(&engine);
              assert(raw_frees == worker_frees); }
            // Failed rtksvrinit has already freed its allocations; the flag stays false.
            { RtklibEngineHandle engine; release_rtklib_state(&engine); assert_released(&engine); }
            assert(joins > 0 && owned.empty());
        }
    """)
    harness = tmp_path / "native_partial_start.cpp"
    harness.write_text(source, encoding="utf-8")
    executable = tmp_path / "native_partial_start"
    subprocess.run([compiler, "-std=c++17", "-pthread", "-Wall", "-Wextra", "-Werror",
                    str(harness), "-o", str(executable)], check=True, timeout=60)
    subprocess.run([str(executable)], check=True, timeout=15)
    start = _entrypoint(bridge, "Start")
    assert start.index("engine->server_start_pending = true;") < start.index("if (!rtksvrstart(")
    success = start.split("engine->server_started = true;", 1)[1]
    assert success.index("engine->server_start_pending = false;") < success.index("engine->latest =")


def _server_cmake_block():
    cmake = (REPO_ROOT / "app/src/main/cpp/CMakeLists.txt").read_text(encoding="utf-8")
    return cmake.split("# RC10_PINNED_SERVER_ADAPTATION_BEGIN", 1)[1].split(
        "# RC10_PINNED_SERVER_ADAPTATION_END", 1
    )[0]


def test_ci_runs_generated_native_fault_tests_after_provisioning_before_assembly():
    workflow = (REPO_ROOT / ".github/workflows/android.yml").read_text(encoding="utf-8")
    provision = workflow.index("name: Provision pinned RTKLIB-EX source")
    native_tests = workflow.index("name: Test native boundaries and startup recovery")
    assembly = workflow.index("name: Assemble debug bootstrap")
    assert provision < native_tests < assembly
    block = workflow[native_tests:workflow.index("      - name:", native_tests)]
    for required in ("pytest==9.1.1", "command -v cmake", "command -v clang",
                     "command -v clang++", "RTKCOLLECTOR_NATIVE_TEST_SOURCE_DIR",
                     "tools/test_rtklib_native_build_files.py",
                     "tools/test_rtklib_native_server_backend.py"):
        assert required in block


def _pinned_native_sources():
    override = os.environ.get("RTKCOLLECTOR_NATIVE_TEST_SOURCE_DIR")
    src = Path(override) if override else REPO_ROOT / "third_party/rtklib-ex/upstream/src"
    required = ("rtksvr.c", "rtklib.h", "rcvraw.c", "rtcm.c")
    missing = [name for name in required if not (src / name).is_file()]
    if missing:
        if override:
            pytest.fail(f"Incomplete explicit pinned native test source directory: {missing}")
        pytest.skip("Provision the pinned RTKLIB checkout to run generated-C native tests")
    return src


def _generate_server(tmp_path, content, block=None):
    cmake = shutil.which("cmake")
    if cmake is None:
        pytest.skip("CMake is required to test the production native source adaptation")
    tmp_path.mkdir(parents=True, exist_ok=True)
    src = tmp_path / "src"
    generated = tmp_path / "generated"
    src.mkdir(exist_ok=True)
    generated.mkdir(exist_ok=True)
    (src / "rtksvr.c").write_bytes(content)
    script = tmp_path / "adapt.cmake"
    script.write_text(
        f'set(RTKLIB_SRC [=[{src.as_posix()}]=])\n'
        f'set(RTKLIB_GENERATED_DIR [=[{generated.as_posix()}]=])\n'
        + (_server_cmake_block() if block is None else block), encoding="utf-8"
    )
    result = subprocess.run([cmake, "-P", str(script)], capture_output=True, text=True, timeout=30)
    assert (src / "rtksvr.c").read_bytes() == content  # Never mutate the upstream input.
    return result, generated / "rtksvr.c"


def test_server_cmake_compiles_only_the_pin_checked_generated_server():
    cmake = (REPO_ROOT / "app/src/main/cpp/CMakeLists.txt").read_text(encoding="utf-8")
    block = _server_cmake_block()
    assert 'string(REPLACE "\\r\\n" "\\n"' in block
    assert block.index('string(REPLACE "\\r\\n" "\\n"') < block.index("string(SHA256")
    assert "e1685aa9c990a3df672770dcaa122e1f4bbdec191f07b40f793a727e1d5e8b5b" in block
    library_sources = cmake.split("add_library(", 1)[1].split("target_include_directories(", 1)[0]
    assert '"${RTKLIB_GENERATED_DIR}/rtksvr.c"' in library_sources
    assert '"${RTKLIB_SRC}/rtksvr.c"' not in library_sources
    assert '"${RTKCOLLECTOR_RTKSVR_SOURCE}"' in block


@pytest.mark.parametrize("line_ending", [b"\n", b"\r\n"], ids=["LF", "Windows-CRLF"])
def test_server_cmake_normalizes_pinned_checkout_and_preserves_c_semicolons(tmp_path, line_ending):
    original = (_pinned_native_sources() / "rtksvr.c").read_bytes().replace(b"\r\n", b"\n")
    result, generated = _generate_server(tmp_path, original.replace(b"\n", line_ending))
    assert result.returncode == 0, result.stdout + result.stderr
    adapted = generated.read_bytes()
    assert b"\r" not in adapted
    assert b"if (!init_raw(svr->raw+i,formats[i])||!init_rtcm(svr->rtcm+i))" in adapted
    assert b"goto rtkcollector_worker_cleanup;" in adapted
    assert b"for (cycle=0;rtkcollector_server_running(svr);cycle++)" in adapted
    assert adapted.count(b"rtkcollector_server_state(svr,1);") == 1
    assert b"rtkcollector_worker_cleanup:\n    rtkcollector_server_state(svr,0);\n    free(data);" in adapted
    lock = b"rtksvrlock(svr);\n            extern void rtkcollector_mock_rover_solved"
    assert lock in adapted
    assert (b"const int solved=rtkpos(&svr->rtk,obs.data,obs.n,&svr->nav);\n"
            b"            rtkcollector_mock_rover_solved(svr,i,solved);\n"
            b"            rtksvrunlock(svr);") in adapted
    assert b"raw->buff[2]==0x02 && raw->buff[3]==0x15" in adapted
    assert b"(raw->buff[4]==12 || raw->buff[4]==138)) length=raw->len+4;" in adapted


def test_server_cmake_rejects_real_pin_drift(tmp_path):
    original = (_pinned_native_sources() / "rtksvr.c").read_bytes()
    result, generated = _generate_server(tmp_path, original + b"\n/* unintended drift */\n")
    assert result.returncode != 0
    assert "normalized source SHA256 mismatch" in result.stderr
    assert not generated.exists()


@pytest.mark.parametrize("copies", [0, 2])
def test_server_cmake_rejects_missing_or_duplicate_anchor_even_after_hash_gate(tmp_path, copies):
    original = (_pinned_native_sources() / "rtksvr.c").read_bytes().replace(b"\r\n", b"\n")
    anchor = b"    svr->state=1;\n"
    assert original.count(anchor) == 1
    changed = original.replace(anchor, anchor * copies)
    # Isolate the independent anchor-count gate; production retains its exact pin SHA.
    block = _server_cmake_block().replace(hashlib.sha256(original).hexdigest(),
                                        hashlib.sha256(changed).hexdigest())
    result, generated = _generate_server(tmp_path, changed, block)
    assert result.returncode != 0
    assert "anchor count mismatch" in result.stderr
    assert not generated.exists()


def _c_function(source, signature):
    begin = source.index(signature)
    return source[begin:source.index("\n}", begin) + 2] + "\n"


def test_native_result_resets_copied_accuracy_before_assigning_current_covariance():
    """Source gate for the two callers that start from the previous result."""
    update = _c_function(_bridge(), "static void update_result_from_server(")
    for field in ("h_acc_m", "v_acc_m", "north_std_m", "east_std_m", "msl_height_m"):
        assert f"result->{field}.clear();" in update, f"copied {field} can survive missing covariance"
        assert update.index(f"result->{field}.clear();") < update.index(f"result->{field} =")


@pytest.mark.parametrize("case", ["utc", "enu"])
def test_native_solution_projection_uses_pinned_rtklib(tmp_path, case):
    """Run the actual bridge projection against RTKLIB's time and coordinate math."""
    src = _pinned_native_sources()
    cc = shutil.which("clang") or shutil.which("cc")
    cxx = shutil.which("clang++") or shutil.which("c++")
    assert cc and cxx, "C and C++ compilers are required"
    bridge = _bridge()
    source = textwrap.dedent(r"""
        #include <cassert>
        #include <cmath>
        #include <limits>
        #include <sstream>
        #include <string>
        #include "rtklib.h"
    """)
    if case == "utc":
        if "static long long mock_time_millis(" in bridge:
            source += _c_function(bridge, "static long long mock_time_millis(")
        source += _c_function(bridge, "static long long solution_time_millis(")
        source += textwrap.dedent(r"""
            int main() {
                const double modern[] = {2026, 12, 27, 0, 0, 0.125};
                const double older[] = {2016, 1, 1, 0, 0, 0.375};
                const double rollover[] = {2026, 12, 26, 23, 59, 59.9998};
                sol_t sol{};
                assert(solution_time_millis(&sol) == 0);
                sol.time = utc2gpst(epoch2time(modern));
                assert(solution_time_millis(&sol) == 1798329600125LL);
                sol.time = utc2gpst(epoch2time(older));
                assert(solution_time_millis(&sol) == 1451606400375LL);
                sol.time = utc2gpst(epoch2time(rollover));
                assert(solution_time_millis(&sol) == 1798329600000LL);
            }
        """)
    else:
        source += _c_function(bridge, "static std::string double_to_string(")
        if "static bool local_accuracy(" in bridge:
            source += _c_function(bridge, "static bool local_accuracy(")
        update = _c_function(bridge, "static void update_result_from_server(")
        projection = update[update.index("    result->h_acc_m.clear();"):]
        source += textwrap.dedent(r"""
            struct Accuracy { std::string h_acc_m, v_acc_m, north_std_m, east_std_m; };
            static void calculate(const sol_t &sol, const double *pos, Accuracy *result) {
                (void)pos;
        """) + projection
        source += textwrap.dedent(r"""
            int main() {
                Accuracy result{"old-h", "old-v", "old-north", "old-east"};
                sol_t sol{};
                const double equator[] = {0, 0, 0};
                sol.qr[0] = 4;
                sol.qr[1] = 9;
                sol.qr[2] = 16;
                calculate(sol, equator, &result);
                assert(std::fabs(std::stod(result.h_acc_m) - 5) < 1e-9);
                assert(std::fabs(std::stod(result.v_acc_m) - 2) < 1e-9);
                assert(std::stod(result.north_std_m) == 4 && std::stod(result.east_std_m) == 3);
                const double rotated[] = {0, PI / 4, 0};
                sol.qr[3] = 2;
                calculate(sol, rotated, &result);
                assert(std::fabs(std::stod(result.h_acc_m) - std::sqrt(20.5)) < 1e-9);
                assert(std::fabs(std::stod(result.v_acc_m) - std::sqrt(8.5)) < 1e-9);
                assert(std::stod(result.north_std_m) == 4);
                assert(std::fabs(std::stod(result.east_std_m) - std::sqrt(4.5)) < 1e-9);
                sol.qr[3] = 7; // Not positive semidefinite.
                calculate(sol, rotated, &result);
                assert(result.h_acc_m.empty() && result.v_acc_m.empty());
                sol.qr[3] = std::numeric_limits<float>::quiet_NaN();
                calculate(sol, rotated, &result);
                assert(result.h_acc_m.empty() && result.v_acc_m.empty());
                sol.qr[3] = 0;
                calculate(sol, equator, &result);
                assert(!result.h_acc_m.empty() && !result.v_acc_m.empty());
                sol = sol_t{};
                calculate(sol, equator, &result);
                assert(result.h_acc_m.empty() && result.v_acc_m.empty());
                assert(result.north_std_m.empty() && result.east_std_m.empty());
            }
        """)
    fixture = tmp_path / "projection.cpp"
    fixture.write_text(source, encoding="utf-8")
    upstream = tmp_path / "rtkcmn.o"
    binary = tmp_path / "projection"
    subprocess.run([cc, "-O1", "-ffunction-sections", "-fdata-sections", "-I", str(src),
                    "-c", str(src / "rtkcmn.c"), "-o", str(upstream)], check=True, timeout=60)
    subprocess.run([cxx, "-std=c++17", "-I", str(src), str(fixture), str(upstream),
                    "-Wl,--gc-sections", "-pthread", "-lm", "-o", str(binary)], check=True, timeout=60)
    result = subprocess.run([str(binary)], capture_output=True, text=True, timeout=10)
    assert result.returncode == 0, result.stderr


@pytest.mark.parametrize("line_ending", [b"\n", b"\r\n"], ids=["LF", "Windows-CRLF"])
def test_mock_stream_cmake_observes_ring_inside_original_write_lock(tmp_path, line_ending):
    cmake = shutil.which("cmake")
    if cmake is None:
        pytest.skip("CMake is required for pinned stream source generation")
    cmake_source = (REPO_ROOT / "app/src/main/cpp/CMakeLists.txt").read_text(encoding="utf-8")
    assert '"${RTKLIB_GENERATED_DIR}/stream.c"' in cmake_source.split("add_library(", 1)[1]
    block = cmake_source.split("# MOCK_PINNED_STREAM_BEGIN", 1)[1].split("# MOCK_PINNED_STREAM_END", 1)[0]
    source = tmp_path / "stream.c"
    original = (_pinned_native_sources() / "stream.c").read_bytes().replace(b"\r\n", b"\n")
    source.write_bytes(original.replace(b"\n", line_ending))
    output = tmp_path / "generated"
    output.mkdir()
    script = tmp_path / "stream.cmake"
    script.write_text(
        f'set(RTKLIB_SRC "{tmp_path.as_posix()}")\nset(RTKLIB_GENERATED_DIR "{output.as_posix()}")\n' + block,
        encoding="utf-8",
    )
    subprocess.run([cmake, "-P", str(script)], check=True, timeout=30)
    generated = (output / "stream.c").read_text(encoding="utf-8")
    assert generated.count("int ns,tt,room=0;") == 1
    impl = _c_function(generated, "static int rtkcollector_strwrite(")
    assert (impl.index("strlock(stream);") < impl.index("first=stream->inb+pending;") <
            impl.index("ns=writemembuf(ring,buff,n,msg);") <
            impl.index("observe(context,first,ns,ns==n&&ns<room);") < impl.rindex("strunlock(stream);"))
    assert "rtkcollector_strwrite(stream,buff,n,NULL,NULL)" in generated
    assert source.read_bytes() == original.replace(b"\n", line_ending)
    writer = _c_function(_bridge(), "static int write_mock_stamped_rover(")
    assert "rtksvrlock" not in writer


def test_native_mock_provenance_whole_frame_and_retained_result_guards(tmp_path):
    """Exercise the actual sidecar logic independently of Binder and GNSS inputs."""
    compiler = shutil.which("clang++") or shutil.which("c++")
    if not compiler:
        pytest.skip("C++17 required for the native provenance fixture")
    src = _pinned_native_sources()
    bridge = _bridge()
    state = bridge.split("struct MockInputRun {", 1)[1].split("struct RtklibEngineHandle", 1)[0]
    source = textwrap.dedent(r"""
        #include <algorithm>
        #include <array>
        #include <cassert>
        #include <cmath>
        #include <limits>
        #include "rtklib.h"
        struct MockInputRun {
    """) + state + textwrap.dedent(r"""
        static MockProvenance mock;
        static MockProvenance *lookup_mock_provenance(rtksvr_t *) { return &mock; }
        static bool stream_locked;
        extern "C" void strlock(stream_t *) { assert(!stream_locked); stream_locked = true; }
        extern "C" void strunlock(stream_t *) { assert(stream_locked); stream_locked = false; }
    """)
    for signature in (
        "static long long mock_time_millis(", 'extern "C" void rtkcollector_mock_rover_frame(',
        'extern "C" void rtkcollector_mock_rover_solved(',
    ):
        source += _c_function(bridge, signature)
    source += textwrap.dedent(r"""
        int main() {
            static rtksvr_t server{};
            server.buffsize = 65536;
            server.rtk.opt.mode = PMODE_KINEMA;
            server.rtk.sol.stat = SOLQ_FIX;
            obsd_t observation{};
            observation.rcv = 1;
            observation.time = {1700000000, 0.1239};
            server.rtk.sol.time = {1700000000, 0.1041}; // Clock-corrected, not the rover epoch.
            server.obs[0][0].data = &observation;
            server.obs[0][0].n = 1;
            MockWriteContext initial{mock.input, 2};
            observe_mock_write(&initial, 20, 80, 1);
            rtkcollector_mock_rover_frame(&server, 0, 90, 72); // Begins in old generation.
            rtkcollector_mock_rover_solved(&server, 0, 1);
            assert(!mock.solved.generation && !mock.solved_epoch);
            observation.time.time++;
            rtkcollector_mock_rover_frame(&server, 0, 98, 56);
            rtkcollector_mock_rover_solved(&server, 0, 1);
            assert(mock.solved.generation == 2 && mock.solved_epoch == 1700000001124LL);
            assert(mock_time_millis(server.rtk.sol.time) == 1700000000104LL);
            rtkcollector_mock_rover_solved(&server, 0, 1); // Duplicate/replayed rover epoch.
            assert(!mock.solved.generation && !mock.solved_epoch);
            observation.time.time++;
            rtkcollector_mock_rover_solved(&server, 0, 0); // Solver retained its positive stat.
            assert(!mock.solved.generation);
            observation.time.time++;
            server.rtk.opt.outsingle = 1;
            rtkcollector_mock_rover_solved(&server, 0, 1); // Unproven fallback/retained result.
            assert(!mock.solved.generation);
            server.rtk.opt.outsingle = 0;
            observation.time.time++;
            rtkcollector_mock_rover_frame(&server, 0, 99, 56); // Already decoded before gap.
            observe_mock_write(&initial, 100, 8, 0); // Overflow/short write.
            rtkcollector_mock_rover_solved(&server, 0, 1);
            assert(mock.solved.generation == 2 && mock.solved.gap != read_mock_input(&server, mock).gap);
            observation.time.time++;
            MockWriteContext restored{mock.input, 3};
            observe_mock_write(&restored, 99, 32, 1); // inb cursor at proven post-gap boundary.
            rtkcollector_mock_rover_frame(&server, 0, 130, 56);
            rtkcollector_mock_rover_solved(&server, 0, 1);
            assert(!mock.solved.generation); // Completes with old partial bytes.
            observation.time.time++;
            observe_mock_write(&restored, 131, 32, 1);
            rtkcollector_mock_rover_frame(&server, 0, 162, 56);
            rtkcollector_mock_rover_solved(&server, 0, 1);
            assert(mock.solved.generation == 3 && mock.solved.gap == read_mock_input(&server, mock).gap);
            observation.time.time++;
            MockWriteContext wrap{mock.input, 4};
            observe_mock_write(&wrap, UINT32_MAX-31, 64, 1);
            rtkcollector_mock_rover_frame(&server, 0, 32, 56);
            rtkcollector_mock_rover_solved(&server, 0, 1);
            assert(mock.solved.generation == 4);
        }
    """)
    harness = tmp_path / "mock_provenance.cpp"
    harness.write_text(source, encoding="utf-8")
    executable = tmp_path / "mock_provenance"
    subprocess.run([compiler, "-std=c++17", "-Wall", "-Wextra", "-Werror", "-I", str(src),
                    str(harness), "-o", str(executable)], check=True, timeout=60)
    subprocess.run([str(executable)], check=True, timeout=15)


def test_generated_server_fault_cleanup_stop_ordering_and_failed_native_telemetry(tmp_path):
    """Compile production CMake output control paths, pinned decoders, and actual C++ rollback.

    GNSS computation and stream I/O are doubles. Actual pthreads use deterministic
    gates, not sleeps, to place Stop before worker entry and OOM before telemetry.
    """
    cc, cxx = shutil.which("clang") or shutil.which("cc"), shutil.which("clang++") or shutil.which("c++")
    if not cc or not cxx:
        pytest.skip("C and C++17 compilers are required for generated native control tests")
    src = _pinned_native_sources()
    result, generated = _generate_server(tmp_path, (src / "rtksvr.c").read_bytes())
    assert result.returncode == 0, result.stdout + result.stderr
    adapted = generated.read_text(encoding="utf-8")
    bridge = _bridge()
    rollback = bridge[bridge.index("static void release_failed_server_start("):
                      bridge.index("static void drain_stream_to_string(")]
    rollback = rollback.replace("std::free(", "test_free(")
    observe = _c_function(bridge, "static bool observe_server_failure(")
    for entry in ("Feed", "Snapshot"):
        assert "observe_server_failure(engine, &result)" in (
            _entrypoint(bridge, entry) if entry == "Snapshot" else
            bridge.split("static NativeResult feed_server_bytes", 1)[1].split("static jobjectArray", 1)[0]
        )
    c_source = textwrap.dedent(r"""
        #include "rtklib.h"
        #include <assert.h>
        #define MIN_INT_RESET 30000
        extern void *test_malloc(size_t);
        extern void *test_calloc(size_t,size_t);
        extern void test_free(void *);
        extern int test_create(pthread_t *,const pthread_attr_t *,void *(*)(void *),void *);
        extern int test_join(pthread_t,void **);
        #define malloc test_malloc
        #define calloc test_calloc
        #define free test_free
        #define pthread_create test_create
        #define pthread_join test_join
        const prcopt_t prcopt_default={0};
        const solopt_t solopt_default={0};
        void rtkinit(rtk_t *r,const prcopt_t *o) { memset(r,0,sizeof(*r)); r->opt=*o; }
        void rtkfree(rtk_t *r) { (void)r; }
        void strinitcom(void) {}
        gtime_t timeget(void) { gtime_t t={0}; return t; }
        gtime_t utc2gpst(gtime_t t) { return t; }
        gtime_t gpst2utc(gtime_t t) { return t; }
        gtime_t timeadd(gtime_t t,double d) { (void)d; return t; }
        void timeset(gtime_t t) { (void)t; }
        uint32_t tickget(void) { return 1000; }
        gtime_t strgettime(stream_t *s) { (void)s; return timeget(); }
        void strsync(stream_t *a,stream_t *b) { (void)a; (void)b; }
        int strwrite(stream_t *s,uint8_t *b,int n) { (void)s; (void)b; return n; }
        int strread(stream_t *s,uint8_t *b,int n) { (void)s; (void)b; (void)n; return 0; }
        void strsendcmd(stream_t *s,const char *c) { (void)s; assert(!c); }
        extern void test_sleepms(int n);
        void sleepms(int n) { test_sleepms(n); }
        int init_rt17(raw_t *r) { (void)r; assert(0); return 0; }
        int init_sbf(raw_t *r) { (void)r; assert(0); return 0; }
        void free_rt17(raw_t *r) { (void)r; assert(0); }
        void free_sbf(raw_t *r) { (void)r; assert(0); }
        void strinit(stream_t *s) { memset(s,0,sizeof(*s)); }
        int stream_failure=-1, stream_calls=0, decode_calls=0;
        typedef struct { void *buffer; } port_t;
        int stropen(stream_t *s,int type,int mode,const char *path) {
            (void)path; int index=stream_calls++; s->type=type; s->mode=mode;
            if (index==stream_failure) return 0;
            if (type==STR_NONE) return 1;
            assert(type==STR_MEMBUF);
            port_t *p=malloc(sizeof(*p)); if (!p) return 0;
            if (!(p->buffer=malloc(4096))) { free(p); return 0; }
            s->port=p; return 1;
        }
        void strclose(stream_t *s) {
            if (s->port) { port_t *p=s->port; free(p->buffer); free(p); } s->port=NULL;
        }
        static void writesolhead(stream_t *s,const solopt_t *o,const prcopt_t *p) { (void)s; (void)o; (void)p; }
        static void writesol(rtksvr_t *s,int i) { (void)s; (void)i; }
        static void periodic_cmd(int c,const char *cmd,stream_t *s) { (void)c; (void)cmd; (void)s; }
        static void send_nmea(rtksvr_t *s,uint32_t *t) { (void)s; (void)t; }
        static void corr_phase_bias(obsd_t *o,int n,const nav_t *v) { (void)o; (void)n; (void)v; assert(0); }
        static void decodefile(rtksvr_t *s,int i) { (void)s; (void)i; assert(0); }
        static int decoderaw(rtksvr_t *s,int i) { assert(s->nb[i]==0); ++decode_calls; return 0; }
        int pntpos(const obsd_t *o,int n,const nav_t *v,const prcopt_t *p,sol_t *s,double *a,ssat_t *t,char *m) {
            (void)o;(void)n;(void)v;(void)p;(void)s;(void)a;(void)t;(void)m; assert(0); return 0;
        }
        int rtkpos(rtk_t *r,const obsd_t *o,int n,const nav_t *v) { (void)r;(void)o;(void)n;(void)v; assert(0); return 0; }
        void rtkcollector_mock_rover_solved(rtksvr_t *s,int i,int ok) { (void)s;(void)i;(void)ok; assert(0); }
    """)
    for filename, signatures in (
        ("rcvraw.c", ("extern int init_raw(", "extern void free_raw(")),
        ("rtcm.c", ("extern int init_rtcm(", "extern void free_rtcm(")),
    ):
        content = (src / filename).read_text(encoding="utf-8")
        for signature in signatures:
            c_source += _c_function(content, signature)
    c_source += "\n".join(line for line in adapted.splitlines()
                          if line.startswith(("extern void rtksvrlock  (", "extern void rtksvrunlock("))) + "\n"
    for signature in ("static int rtkcollector_server_running(", "static void rtkcollector_server_state("):
        c_source += _c_function(adapted, signature)
    worker = adapted[adapted.index("/* rtk server thread ---"):]
    c_source += worker[:worker.index("\n}") + 2] + "\n"
    for signature in ("extern int rtksvrinit(", "extern void rtksvrfree(", "extern int rtksvrstart(", "extern void rtksvrstop("):
        c_source += _c_function(adapted, signature)
    c_file = tmp_path / "generated_server_control.c"
    c_file.write_text(c_source, encoding="utf-8")
    native_result = bridge[bridge.index("struct NativeResult"):bridge.index("template <typename T>")]
    cpp_source = textwrap.dedent(r"""
        #include <cassert>
        #include <cerrno>
        #include <condition_variable>
        #include <cstring>
        #include <cstdlib>
        #include <cstdint>
        #include <cstdio>
        #include <memory>
        #include <mutex>
        #include <string>
        #include <unordered_set>
        extern "C" {
        #include "rtklib.h"
        extern int stream_failure,stream_calls,decode_calls;
        }
        static std::mutex allocation_mutex, schedule_mutex;
        static std::condition_variable schedule;
        static std::unordered_set<void *> owned;
        static int calls=0,fail_at=0,creates=0,joins=0;
        static bool fail_thread=false,fail_worker=false,permit=false,exited=false;
        static bool entered_cycle=false,release_cycle=false;
        static void *(*body)(void *);
        static void *argument;
        static rtksvr_t *active;
        extern "C" void *test_malloc(size_t size) {
            std::lock_guard<std::mutex> lock(allocation_mutex);
            if (++calls==fail_at) return nullptr;
            void *p=std::malloc(size); assert(p && owned.insert(p).second); return p;
        }
        extern "C" void *test_calloc(size_t n,size_t size) {
            if (fail_worker) return nullptr;
            auto *p=test_malloc(n*size); if (p) std::memset(p,0,n*size); return p;
        }
        extern "C" void test_free(void *p) {
            std::lock_guard<std::mutex> lock(allocation_mutex);
            if (p) { assert(owned.erase(p)==1); std::free(p); }
        }
        extern "C" void test_sleepms(int) {
            std::unique_lock<std::mutex> lock(schedule_mutex);
            entered_cycle=true; schedule.notify_all();
            schedule.wait(lock,[]{return release_cycle;});
        }
        static void *delayed_body(void *) {
            { std::unique_lock<std::mutex> lock(schedule_mutex); schedule.wait(lock,[]{return permit;}); }
            void *result=body(argument);
            { std::lock_guard<std::mutex> lock(schedule_mutex); exited=true; }
            schedule.notify_all(); return result;
        }
        extern "C" int test_create(pthread_t *t,const pthread_attr_t *a,void *(*fn)(void *),void *arg) {
            ++creates; if (fail_thread) return EAGAIN;
            body=fn; argument=arg; return pthread_create(t,a,delayed_body,nullptr);
        }
        extern "C" int test_join(pthread_t t,void **result) {
            ++joins; assert(active);
            rtksvrlock(active); assert(active->state==0); rtksvrunlock(active);
            { std::lock_guard<std::mutex> lock(schedule_mutex); permit=release_cycle=true; }
            schedule.notify_all(); return pthread_join(t,result);
        }
    """) + native_result + textwrap.dedent(r"""
        struct RtklibEngineHandle {
            rtksvr_t server{};
            bool server_initialized=false,server_started=false,server_start_pending=false;
            uint64_t decoded_rover_epochs=0,decoded_correction_messages=0;
            NativeResult latest;
            ~RtklibEngineHandle();
        };
        static void unregister_mock_provenance(RtklibEngineHandle *) {}
    """) + rollback + observe + textwrap.dedent(r"""
        static void reset() {
            assert(owned.empty()); calls=fail_at=creates=joins=0;
            stream_failure=-1; stream_calls=decode_calls=0;
            fail_thread=fail_worker=permit=exited=entered_cycle=release_cycle=false; active=nullptr;
        }
        static bool initialize(RtklibEngineHandle *e) {
            if (!rtksvrinit(&e->server)) return false;
            e->server_initialized=true; active=&e->server; return true;
        }
        static int start(RtklibEngineHandle *e,int raw_format=STRFMT_UBX) {
            int strs[8]={STR_MEMBUF,STR_MEMBUF,STR_NONE,STR_MEMBUF,STR_MEMBUF,STR_NONE,STR_NONE,STR_NONE};
            const char *paths[8]={"4096","4096","","4096","4096","","",""};
            int formats[3]={raw_format,STRFMT_RTCM3,STRFMT_RTCM3};
            const char *cmds[3]={nullptr,nullptr,nullptr},*opts[3]={"","",""};
            double pos[3]={}; prcopt_t opt{}; solopt_t sol[2]{}; char error[2048]{};
            e->server_start_pending=true;
            int ok=rtksvrstart(&e->server,1,4096,strs,paths,formats,0,cmds,cmds,opts,0,0,pos,&opt,sol,nullptr,error);
            if (ok) { e->server_started=true; e->server_start_pending=false; }
            return ok;
        }
        static void clean(RtklibEngineHandle *e) {
            release_rtklib_state(e);
            assert(owned.empty() && !e->server_initialized && !e->server_start_pending && !e->server_started);
            int count=joins; release_rtklib_state(e); assert(joins==count && owned.empty());
        }
        int main() {
            reset(); auto e=std::make_unique<RtklibEngineHandle>();
            assert(initialize(e.get())); int init_allocations=calls;
            calls=0; fail_thread=true; assert(!start(e.get())); int start_allocations=calls;
            assert(creates==1 && joins==0 && e->server.state==0); clean(e.get());
            for (int failure=1;failure<=init_allocations;++failure) {
                reset(); e=std::make_unique<RtklibEngineHandle>(); fail_at=failure;
                assert(!initialize(e.get())); clean(e.get()); assert(creates==0 && joins==0);
            }
            for (int format : {STRFMT_UBX,STRFMT_UNICORE}) {
                for (int failure=1;failure<=start_allocations;++failure) {
                    reset(); e=std::make_unique<RtklibEngineHandle>(); assert(initialize(e.get()));
                    calls=0; fail_at=failure; assert(!start(e.get(),format));
                    assert(creates==0 && joins==0); clean(e.get());
                }
            }
            for (int failure=0;failure<8;++failure) {
                reset(); e=std::make_unique<RtklibEngineHandle>(); assert(initialize(e.get()));
                stream_failure=failure; assert(!start(e.get())); assert(creates==0); clean(e.get());
            }
            // Stop precedes the worker body; join's gate then releases it. No resurrection or decoding.
            for (int repeat=0;repeat<20;++repeat) {
                reset(); e=std::make_unique<RtklibEngineHandle>(); assert(initialize(e.get()));
                assert(start(e.get())); assert(e->server.state==1);
                NativeResult before; assert(!observe_server_failure(e.get(),&before));
                clean(e.get()); assert(joins==1 && e->server.state==0 && decode_calls==0);
            }
            // Stop also terminates an already-running worker at the next locked state check.
            reset(); e=std::make_unique<RtklibEngineHandle>(); assert(initialize(e.get())); assert(start(e.get()));
            { std::lock_guard<std::mutex> lock(schedule_mutex); permit=true; } schedule.notify_all();
            { std::unique_lock<std::mutex> lock(schedule_mutex); schedule.wait(lock,[]{return entered_cycle;}); }
            NativeResult running; assert(!observe_server_failure(e.get(),&running));
            clean(e.get()); assert(joins==1 && e->server.state==0 && decode_calls==3);
            // Worker-local OOM occurs before telemetry: cleanup, FAILED status, one join only.
            reset(); e=std::make_unique<RtklibEngineHandle>(); assert(initialize(e.get()));
            fail_worker=true; assert(start(e.get()));
            NativeResult initially_running; assert(!observe_server_failure(e.get(),&initially_running));
            { std::lock_guard<std::mutex> lock(schedule_mutex); permit=true; } schedule.notify_all();
            { std::unique_lock<std::mutex> lock(schedule_mutex); schedule.wait(lock,[]{return exited;}); }
            NativeResult failed;
            assert(observe_server_failure(e.get(),&failed));
            assert(failed.state=="FAILED" && !failed.error.empty() && e->latest.state=="FAILED");
            assert(joins==1 && owned.empty() && !e->server_started);
            assert(!observe_server_failure(e.get(),&failed)); clean(e.get()); assert(joins==1);
            std::printf("PASS generated C: %d init failures, 2 x %d start failures before thread launch, "
                        "8 stream failures, thread-create failure, 20 stop-before-body orderings, "
                        "stop while running, worker calloc failure -> FAILED with single join\n",init_allocations,start_allocations);
        }
    """)
    cpp_file = tmp_path / "generated_server_adapter.cpp"
    cpp_file.write_text(cpp_source, encoding="utf-8")
    defines = ["-DENAGLO", "-DENAGAL", "-DENAQZS", "-DENACMP", "-DNFREQ=3", "-DNEXOBS=3"]
    subprocess.run([cc, "-std=c11", *defines, "-I", str(src), "-fsyntax-only", str(generated)], check=True, timeout=60)
    obj = tmp_path / "generated_server_control.o"
    subprocess.run([cc, "-std=c11", *defines, "-I", str(src), "-c", str(c_file), "-o", str(obj)], check=True, timeout=60)
    executable = tmp_path / "generated_server_adapter"
    subprocess.run([cxx, "-std=c++17", "-pthread", "-Wall", "-Wextra", "-Werror", *defines,
                    "-I", str(src), str(cpp_file), str(obj), "-o", str(executable)], check=True, timeout=60)
    result = subprocess.run([str(executable)], check=True, capture_output=True, text=True, timeout=30)
    print(result.stdout)
