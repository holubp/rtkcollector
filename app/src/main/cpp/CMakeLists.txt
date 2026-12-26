cmake_minimum_required(VERSION 3.22)

project(rtkcollector_rtklib LANGUAGES C CXX)

set(RTKLIB_ROOT "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/rtklib-ex/upstream")
set(RTKLIB_SRC "${RTKLIB_ROOT}/src")
set(RTKLIB_GENERATED_DIR "${CMAKE_CURRENT_BINARY_DIR}/generated")
file(MAKE_DIRECTORY "${RTKLIB_GENERATED_DIR}")

file(READ "${RTKLIB_SRC}/rcv/unicore.c" RTKCOLLECTOR_UNICORE_SOURCE)
string(REPLACE "\r\n" "\n" RTKCOLLECTOR_UNICORE_SOURCE "${RTKCOLLECTOR_UNICORE_SOURCE}")
string(SHA256 RTKCOLLECTOR_UNICORE_SHA256 "${RTKCOLLECTOR_UNICORE_SOURCE}")
if(NOT RTKCOLLECTOR_UNICORE_SHA256 STREQUAL "8946440dc7dcb2f5c4961260ba3274f47af2e16b909263660d14de10baa4772b")
    message(FATAL_ERROR "RTKLIB unicore.c normalized source SHA256 mismatch; review the OBSVMCMPB adaptation")
endif()

# Share the pinned decoder's CRC/time, signal selection, lock and epoch handling.
# Only the wire layout and compressed ADR reconstruction differ (N4 R1.4 7.3.4).
function(rtkcollector_patch_unicore before after)
    string(FIND "${RTKCOLLECTOR_UNICORE_SOURCE}" "${before}" offset)
    if(offset EQUAL -1)
        message(FATAL_ERROR "Missing pinned Unicore decoder patch anchor: ${before}")
    endif()
    string(REPLACE "${before}" "${after}" adapted "${RTKCOLLECTOR_UNICORE_SOURCE}")
    set(RTKCOLLECTOR_UNICORE_SOURCE "${adapted}" PARENT_SCOPE)
endfunction()

rtkcollector_patch_unicore(
    "#define ID_OBSVM       12      /* Observation of the Master Antenna */"
    "#define ID_OBSVM       12      /* Observation of the Master Antenna */\n#define ID_OBSVMCMP    138     /* Compact observation of the Master Antenna (RtkCollector shim) */"
)
rtkcollector_patch_unicore(
    "case ID_OBSVM: return decode_obsvmb(raw);"
    "case ID_OBSVM:\n    case ID_OBSVMCMP: return decode_obsvmb(raw);"
)
rtkcollector_patch_unicore([=[    int nobs = U4(p);
    if (nobs == 0) return 0;
    if (raw->len < HLEN + 4 + nobs * 40) {
        trace(2, "unicore obsvmb length error: len=%d nobs=%d\n", raw->len, nobs);
        return -1;
    }]=] [=[    const int compact = U2(raw->buff + 4) == ID_OBSVMCMP;
    const int stride = compact ? 24 : 40;
    if (raw->len < HLEN + 4) return -1;
    const int available = raw->len - HLEN - 4;
    if (U4(p) > (uint32_t)(available / stride)) return -1;
    const int nobs = (int)U4(p);
    if (compact && available != nobs * stride) return -1;
    if (nobs == 0) return 0;
    int decoded = 0;]=])
rtkcollector_patch_unicore("i++, p += 40" "i++, p += stride")
rtkcollector_patch_unicore("uint32_t trk_stat = U4(p + 36);" "uint32_t trk_stat = U4(p + (compact ? 0 : 36));")
rtkcollector_patch_unicore("prn = U2(p + 2);" "prn = compact ? U1(p + 17) : U2(p + 2);")
rtkcollector_patch_unicore([=[        gfrq = U2(p) + 1; /* GLONASS FCN+8 */
        psr = R8(p + 4);
        adr = R8(p + 12);
        dop = R4(p + 24);
        snr = U2(p + 28) / 100.0;
        lockt = R4(p + 32);]=] [=[        if (compact) {
            const uint32_t d = U4(p + 4) & 0x0FFFFFFF;
            dop = ((int32_t)(d ^ 0x08000000) - 0x08000000) / 256.0;
            psr = ((U4(p + 7) >> 4) + U1(p + 11) * 268435456.0) / 128.0;
            lockt = (U4(p + 18) & 0x1FFFFF) / 32.0;
            snr = 20.0 + ((U2(p + 20) >> 5) & 31);
            gfrq = (U1(p + 21) >> 2) + 1; /* FCN+7 on wire, FCN+8 in RTKLIB */
            if (sys == SYS_GLO && gfrq > 14) continue;
            freq = code2freq(sys, (uint8_t)code, gfrq - 8);
            if (freq <= 0.0) continue;
            /* Restore whole 2^23 cycle rolls before the common L = -adr. */
            adr = I4(p + 12) / 256.0;
            const double roll = 8388608.0;
            adr = clock && psr > 0.0
                ? adr - roll * round((psr * freq / CLIGHT + adr) / roll)
                : 0.0;
        } else {
            gfrq = U2(p) + 1;
            psr = R8(p + 4);
            adr = R8(p + 12);
            dop = R4(p + 24);
            snr = U2(p + 28) / 100.0;
            lockt = R4(p + 32);
        }]=])
rtkcollector_patch_unicore("freq = sat2freq(sat, (uint8_t)code, &raw->nav);"
    "if (!compact) freq = sat2freq(sat, (uint8_t)code, &raw->nav);")
rtkcollector_patch_unicore("adr -= glo_bias * freq / CLIGHT;"
    "if (!compact || (clock && plock && psr > 0.0)) adr -= glo_bias * freq / CLIGHT;")
rtkcollector_patch_unicore("lli = lockt - raw->lockt[sat - 1][idx] + 0.05 <= tt ? LLI_SLIP : 0;"
    "lli = (!compact || lockt < 2097151.0 / 32.0) && lockt - raw->lockt[sat - 1][idx] + 0.05 <= tt ? LLI_SLIP : 0;")
rtkcollector_patch_unicore([=[            if (rcvstds) {]=] [=[            decoded = 1;
            if (rcvstds && compact) {
                static const double psrstd[16] = {
                    0.050,0.075,0.113,0.169,0.253,0.380,0.570,0.854,
                    1.281,2.375,4.750,9.500,19.000,38.000,76.000,152.000
                };
                raw->obs.data[index].Pstd[idx] = psrstd[p[16] & 15];
                raw->obs.data[index].Lstd[idx] = ((p[16] >> 4) + 1) / 512.0;
            } else if (rcvstds) {]=])
rtkcollector_patch_unicore([=[    return 1;
}


/* decode Unicore message]=] [=[    return decoded;
}


/* decode Unicore message]=])
# File replay only: a truncated frame can otherwise consume the next valid
# sync word. Restart just after the rejected sync; never seek on live input.
rtkcollector_patch_unicore([=[    if (fread(raw->buff + 3, 7, 1, fp) < 1) return -2;
    raw->nbyte = 10;

    if ((raw->len = U2(raw->buff + 6) + HLEN) > MAXRAWLEN - 4) {
        trace(2, "unicore length error: len=%d\n", raw->len);
        raw->nbyte = 0;
        return -1;
    }
    if (fread(raw->buff + 10, raw->len - 6, 1, fp) < 1) return -2;
    raw->nbyte = 0;

    return decode_unicore(raw);]=] [=[    fpos_t after_sync;
    if (fgetpos(fp, &after_sync) != 0) return -2;
    raw->nbyte = 0;
    if (fread(raw->buff + 3, 7, 1, fp) == 1) {
        raw->len = U2(raw->buff + 6) + HLEN;
        if (raw->len <= MAXRAWLEN - 4 &&
            fread(raw->buff + 10, raw->len - 6, 1, fp) == 1) {
            int result = decode_unicore(raw);
            if (result != -1 || rtk_crc32(raw->buff, raw->len) == U4(raw->buff + raw->len))
                return result;
        }
    }
    if (ferror(fp) || fsetpos(fp, &after_sync) != 0) return -2;
    return -1;]=])
file(WRITE "${RTKLIB_GENERATED_DIR}/unicore_obsvmcmp.c" "${RTKCOLLECTOR_UNICORE_SOURCE}")

# Keep RTKLIB's low-speed RMC hold within one processing run. Upstream
# otherwise reuses the last course of another recording or worker.
file(READ "${RTKLIB_SRC}/solution.c" solution_source)
string(REPLACE "\r\n" "\n" solution_source "${solution_source}")
string(SHA256 solution_hash "${solution_source}")
if(NOT solution_hash STREQUAL "b7002e3ebc1cc09db96ff8c6617ad7e6d3260f42d7a31757837968fa1e16d067")
    message(FATAL_ERROR "RTKLIB solution.c normalized source SHA256 mismatch; review RMC course isolation")
endif()
set(course_anchor [=[extern int outnmea_rmc(uint8_t *buff, const sol_t *sol)
{
    static double dirp=0.0;]=])
string(FIND "${solution_source}" "${course_anchor}" course_offset)
if(course_offset EQUAL -1)
    message(FATAL_ERROR "Missing pinned RMC course anchor")
endif()
string(REPLACE "${course_anchor}" [=[static _Thread_local double dirp;
void rtkcollector_reset_rmc_course(void) { dirp=0.0; }
extern int outnmea_rmc(uint8_t *buff, const sol_t *sol)
{]=] solution_source "${solution_source}")
file(WRITE "${RTKLIB_GENERATED_DIR}/solution.c" "${solution_source}")

# Expose the actual pass direction to the existing progress callback.
# The sorted stream can include a slightly earlier base time within DTTOL.
file(READ "${RTKLIB_SRC}/postpos.c" postpos_source)
string(REPLACE "\r\n" "\n" postpos_source "${postpos_source}")
string(SHA256 postpos_hash "${postpos_source}")
if(NOT postpos_hash STREQUAL "8a22266474adfbc912065379ccc0fdc87c89913e9aedd521bdd4dfda84885b97")
    message(FATAL_ERROR "RTKLIB postpos.c normalized source SHA256 mismatch; review pass reporting")
endif()
string(REPLACE "settime(time);" [=[extern void rtkcollector_replay_time(gtime_t, int);
        rtkcollector_replay_time(time, reverse);]=] postpos_source "${postpos_source}")
file(WRITE "${RTKLIB_GENERATED_DIR}/postpos.c" "${postpos_source}")

# RC10_PINNED_SERVER_ADAPTATION_BEGIN
# RTKLIB-EX 8dfabc9a106b2e74c069bc80f0d7743f314e6ab4 only.
# Keep the upstream checkout immutable; normalize Windows autocrlf before pin checks.
file(READ "${RTKLIB_SRC}/rtksvr.c" RTKCOLLECTOR_RTKSVR_SOURCE)
string(REPLACE "\r\n" "\n" RTKCOLLECTOR_RTKSVR_SOURCE "${RTKCOLLECTOR_RTKSVR_SOURCE}")
string(SHA256 RTKCOLLECTOR_RTKSVR_SHA256 "${RTKCOLLECTOR_RTKSVR_SOURCE}")
if(NOT RTKCOLLECTOR_RTKSVR_SHA256 STREQUAL "e1685aa9c990a3df672770dcaa122e1f4bbdec191f07b40f793a727e1d5e8b5b")
    message(FATAL_ERROR "RTKLIB rtksvr.c normalized source SHA256 mismatch; review the pinned server adaptation")
endif()

function(rtkcollector_patch_server expected before after)
    string(LENGTH "${RTKCOLLECTOR_RTKSVR_SOURCE}" original_length)
    string(REPLACE "${before}" "" without_anchor "${RTKCOLLECTOR_RTKSVR_SOURCE}")
    string(LENGTH "${without_anchor}" stripped_length)
    string(LENGTH "${before}" anchor_length)
    math(EXPR anchor_count "(${original_length} - ${stripped_length}) / ${anchor_length}")
    if(NOT anchor_count EQUAL expected)
        message(FATAL_ERROR "RTKLIB rtksvr.c anchor count mismatch: expected ${expected}, found ${anchor_count}")
    endif()
    string(REPLACE "${before}" "${after}" adapted "${RTKCOLLECTOR_RTKSVR_SOURCE}")
    set(RTKCOLLECTOR_RTKSVR_SOURCE "${adapted}" PARENT_SCOPE)
endfunction()

rtkcollector_patch_server(1 [=[/* rtk server thread ---------------------------------------------------------*/]=] [=[
/* State publication is shared by start, stop, worker exit and telemetry. */
static int rtkcollector_server_running(rtksvr_t *svr)
{
    int running;
    rtksvrlock(svr);
    running=svr->state;
    rtksvrunlock(svr);
    return running;
}
static void rtkcollector_server_state(rtksvr_t *svr, int state)
{
    rtksvrlock(svr);
    svr->state=state;
    rtksvrunlock(svr);
}
/* rtk server thread ---------------------------------------------------------*/]=])
rtkcollector_patch_server(1 [=[        init_raw(svr->raw+i,formats[i]);
        init_rtcm(svr->rtcm+i);]=] [=[        if (!init_raw(svr->raw+i,formats[i])||!init_rtcm(svr->rtcm+i)) {
            sprintf(errmsg,"rtk server decoder allocation error");
            return 0;
        }]=])
rtkcollector_patch_server(1 [=[      trace(1, "rtksvrthread: obsd_t alloc failed\n");
      return 0;]=] [=[      trace(1, "rtksvrthread: obsd_t alloc failed\n");
      goto rtkcollector_worker_cleanup;]=])
# Only start may publish running; a delayed worker must never undo Stop.
rtkcollector_patch_server(1 "    svr->state=1;\n" "")
rtkcollector_patch_server(1 "for (cycle=0;svr->state;cycle++)" "for (cycle=0;rtkcollector_server_running(svr);cycle++)")
rtkcollector_patch_server(1 "    free(data);\n" "rtkcollector_worker_cleanup:\n    rtkcollector_server_state(svr,0);\n    free(data);\n")
rtkcollector_patch_server(1 "    /* create rtk server thread */" "    rtkcollector_server_state(svr,1);\n    /* create rtk server thread */")
rtkcollector_patch_server(1 [=[        sprintf(errmsg,"thread create error\n");]=] [=[        rtkcollector_server_state(svr,0);
        sprintf(errmsg,"thread create error\n");]=])
rtkcollector_patch_server(1 "    svr->state=0;" "    rtkcollector_server_state(svr,0);")
rtkcollector_patch_server(1 "if (svr->state)" "if (rtkcollector_server_running(svr))")
rtkcollector_patch_server(4 "!svr->state" "!rtkcollector_server_running(svr)")
# Passive mock provenance. Neither hook changes decoder buffers, solver inputs,
# return handling, or the legacy solution. Both run under the server lock.
rtkcollector_patch_server(1 [=[        if (ret==1) {
            if (fobs<MAXOBSBUF) fobs++; else svr->prcout++;]=] [=[        if (ret==1) {
            if (index==0 && fobs<MAXOBSBUF) {
                extern void rtkcollector_mock_rover_frame(rtksvr_t *, int, uint32_t, int);
                const raw_t *raw=svr->raw;
                int length=0;
                if (svr->format[0]==STRFMT_UBX && raw->len>=24 &&
                    raw->buff[2]==0x02 && raw->buff[3]==0x15) length=raw->len;
                if (svr->format[0]==STRFMT_UNICORE && raw->len>=28 && raw->buff[5]==0 &&
                    raw->buff[8]==0 && raw->buff[9]==160 &&
                    (raw->buff[4]==12 || raw->buff[4]==138)) length=raw->len+4;
                rtkcollector_mock_rover_frame(svr,fobs,svr->stream[0].inb-svr->nb[0]+i+1,length);
            }
            if (fobs<MAXOBSBUF) fobs++; else svr->prcout++;]=])
rtkcollector_patch_server(1 [=[            rtkpos(&svr->rtk,obs.data,obs.n,&svr->nav);]=] [=[
            extern void rtkcollector_mock_rover_solved(rtksvr_t *, int, int);
            const int solved=rtkpos(&svr->rtk,obs.data,obs.n,&svr->nav);
            rtkcollector_mock_rover_solved(svr,i,solved);]=])
file(WRITE "${RTKLIB_GENERATED_DIR}/rtksvr.c" "${RTKCOLLECTOR_RTKSVR_SOURCE}")
# RC10_PINNED_SERVER_ADAPTATION_END

# MOCK_PINNED_STREAM_BEGIN
# Observe the existing ring write under its stream lock. The sticky legacy
# error state cannot distinguish recovery, and a full-count write can overrun.
file(READ "${RTKLIB_SRC}/stream.c" mock_stream)
string(REPLACE "\r\n" "\n" mock_stream "${mock_stream}")
string(SHA256 mock_stream_hash "${mock_stream}")
if(NOT mock_stream_hash STREQUAL "eae4039c6f4fdbc9f7296640e74a0e13f046ccc7ced65a79de7ef2f6d59f5c39")
    message(FATAL_ERROR "RTKLIB stream.c normalized source SHA256 mismatch; review mock provenance")
endif()
string(REPLACE [=[extern int strwrite(stream_t *stream, uint8_t *buff, int n)]=] [=[
typedef void (*rtkcollector_write_observer)(void *, uint32_t, int, int);
static int rtkcollector_strwrite(stream_t *stream, uint8_t *buff, int n,
    rtkcollector_write_observer observe, void *context)]=] mock_stream "${mock_stream}")
string(REPLACE [=[    int ns,tt;]=] [=[    int ns,tt,room=0;
    uint32_t first=0;]=] mock_stream "${mock_stream}")
string(REPLACE [=[        case STR_MEMBUF  : ns=writemembuf((membuf_t *)stream->port,buff,n,msg); break;]=] [=[
        case STR_MEMBUF: {
            membuf_t *ring=(membuf_t *)stream->port;
            if (observe) {
                int pending=ring->wp-ring->rp;
                if (pending<0) pending+=ring->bufsize;
                /* inb counts only delivered bytes, including any held by the decoder. */
                first=stream->inb+pending;
                room=ring->bufsize-pending;
            }
            ns=writemembuf(ring,buff,n,msg);
            break;
        }]=] mock_stream "${mock_stream}")
string(REPLACE [=[    strunlock(stream);
    return ns;
}
/* get stream status]=] [=[    /* Writing the last slot catches rp and empties the ring. */
    if (observe) observe(context,first,ns,ns==n&&ns<room);
    strunlock(stream);
    return ns;
}
extern int strwrite(stream_t *stream, uint8_t *buff, int n)
{
    return rtkcollector_strwrite(stream,buff,n,NULL,NULL);
}
extern int rtkcollector_write_membuf_observed(stream_t *stream, uint8_t *buff, int n,
    rtkcollector_write_observer observe, void *context)
{
    return rtkcollector_strwrite(stream,buff,n,observe,context);
}
/* get stream status]=] mock_stream "${mock_stream}")
file(WRITE "${RTKLIB_GENERATED_DIR}/stream.c" "${mock_stream}")
# MOCK_PINNED_STREAM_END

add_library(
    rtkcollector_rtklib
    SHARED
    rtklib_bridge.cpp
    "${RTKLIB_SRC}/datum.c"
    "${RTKLIB_SRC}/ephemeris.c"
    "${RTKLIB_SRC}/geoid.c"
    "${RTKLIB_SRC}/ionex.c"
    "${RTKLIB_SRC}/lambda.c"
    "${RTKLIB_SRC}/options.c"
    "${RTKLIB_SRC}/pntpos.c"
    "${RTKLIB_GENERATED_DIR}/postpos.c"
    "${RTKLIB_SRC}/ppp.c"
    "${RTKLIB_SRC}/ppp_ar.c"
    "${RTKLIB_SRC}/preceph.c"
    "${RTKLIB_SRC}/rcvraw.c"
    "${RTKLIB_SRC}/rinex.c"
    "${RTKLIB_SRC}/rtcm.c"
    "${RTKLIB_SRC}/rtcm2.c"
    "${RTKLIB_SRC}/rtcm3.c"
    "${RTKLIB_SRC}/rtcm3e.c"
    "${RTKLIB_SRC}/rtkcmn.c"
    "${RTKLIB_SRC}/rtkpos.c"
    "${RTKLIB_GENERATED_DIR}/rtksvr.c"
    "${RTKLIB_SRC}/sbas.c"
    "${RTKLIB_SRC}/sofa.c"
    "${RTKLIB_GENERATED_DIR}/solution.c"
    "${RTKLIB_GENERATED_DIR}/stream.c"
    "${RTKLIB_SRC}/tides.c"
    "${RTKLIB_SRC}/tle.c"
    "${RTKLIB_SRC}/trace.c"
    "${RTKLIB_SRC}/convrnx.c"
    "${RTKLIB_SRC}/rcv/binex.c"
    "${RTKLIB_SRC}/rcv/crescent.c"
    "${RTKLIB_SRC}/rcv/javad.c"
    "${RTKLIB_SRC}/rcv/novatel.c"
    "${RTKLIB_SRC}/rcv/nvs.c"
    "${RTKLIB_SRC}/rcv/rt17.c"
    "${RTKLIB_SRC}/rcv/septentrio.c"
    "${RTKLIB_SRC}/rcv/skytraq.c"
    "${RTKLIB_SRC}/rcv/swiftnav.c"
    "${RTKLIB_SRC}/rcv/ublox.c"
    "${RTKLIB_GENERATED_DIR}/unicore_obsvmcmp.c"
)

target_include_directories(
    rtkcollector_rtklib
    PRIVATE
    "${RTKLIB_SRC}"
)

target_compile_definitions(
    rtkcollector_rtklib
    PRIVATE
    ENAGLO
    ENAGAL
    ENAQZS
    ENACMP
    NFREQ=3
    NEXOBS=3
)

target_compile_features(rtkcollector_rtklib PRIVATE cxx_std_17)

find_library(log-lib log)
target_link_libraries(rtkcollector_rtklib PRIVATE ${log-lib})

target_link_options(
    rtkcollector_rtklib
    PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)
