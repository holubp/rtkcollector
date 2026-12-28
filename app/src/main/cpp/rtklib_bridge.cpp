#include <jni.h>

#include <algorithm>
#include <array>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <limits>
#include <memory>
#include <mutex>
#include <new>
#include <sstream>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>
#include <sys/stat.h>

extern "C" {
#include "rtklib.h"
void rtkcollector_reset_rmc_course(void);
int rtkcollector_write_membuf_observed(
    stream_t *, uint8_t *, int, void (*)(void *, uint32_t, int, int), void *);
}

namespace {
thread_local std::string rtklib_show_messages;
thread_local bool rtklib_message_allocation_failed = false;

static void reset_rtklib_messages() {
    rtklib_show_messages.clear();
    rtklib_message_allocation_failed = false;
}

static std::string current_rtklib_messages() {
    return rtklib_show_messages;
}
}

extern "C" int showmsg(const char *format, ...) {
    if (rtklib_message_allocation_failed) return 1;
    if (!format || !*format) return 0;

    std::array<char, 2048> buffer{};
    va_list args;
    va_start(args, format);
    std::vsnprintf(buffer.data(), buffer.size(), format, args);
    va_end(args);

    // Per-epoch progress is not a failure diagnostic, even when Q=0.
    if (std::strncmp(buffer.data(), "processing :", 12) == 0 ||
        std::strncmp(buffer.data(), "scanning: ", 10) == 0) return 0;
    try {
        if (buffer[0] != '\0') {
            constexpr size_t max_messages = 8192;
            if (rtklib_show_messages.size() + 1 + std::strlen(buffer.data()) > max_messages) {
                rtklib_show_messages.clear();
            }
            if (!rtklib_show_messages.empty()) rtklib_show_messages.push_back('\n');
            rtklib_show_messages.append(buffer.data());
        }
    } catch (const std::bad_alloc &) {
        // Request a normal C-side abort so RTKLIB can release its resources first.
        rtklib_message_allocation_failed = true;
        return 1;
    }
    return 0;
}

namespace {
// RTKLIB calls its span and epoch hooks synchronously. Borrow JNI references only
// on this invocation's thread, and never publish live receiver activity.
struct ReplayProgress;
thread_local ReplayProgress *active_progress = nullptr;

struct ReplayProgress {
    JNIEnv *env;
    jobject observer;
    jmethodID update;
    ReplayProgress *previous;
    int stage = -1;
    int percent = -1;
    gtime_t start{};
    double span = 0;
    std::chrono::steady_clock::time_point next{};

    ReplayProgress(JNIEnv *e, jobject o, jmethodID m)
        : env(e), observer(o), update(m), previous(active_progress) {
        active_progress = observer ? this : nullptr;
    }
    ~ReplayProgress() { active_progress = previous; }
    ReplayProgress(const ReplayProgress &) = delete;
    ReplayProgress &operator=(const ReplayProgress &) = delete;

    void notify(int value) {
        if (!observer || env->ExceptionCheck()) return;
        percent = value;
        env->CallVoidMethod(observer, update, stage, value);
        if (env->ExceptionCheck()) observer = nullptr;
    }
    void begin(int phase) {
        stage = phase;
        span = 0;
        next = {};
        notify(-1); // No reliable denominator while converting or loading.
    }
};
}  // namespace

extern "C" void settspan(gtime_t start, gtime_t end) {
    if (!active_progress) return;
    active_progress->start = start;
    active_progress->span = timediff(end, start);
}

extern "C" void rtkcollector_replay_time(gtime_t time, int reverse) {
    auto *p = active_progress;
    if (!p || p->stage < 2 || !(p->span > 0)) return;
    double position = timediff(time, p->start) / p->span;
    if (!std::isfinite(position)) return;
    position = std::clamp(position, 0.0, 1.0);
    if (reverse && p->stage % 2 == 0) {
        ++p->stage;
        p->percent = -1;
        p->next = {};
    }
    const int value = static_cast<int>(100 * (reverse ? 1 - position : position));
    if (value <= p->percent) return;
    const auto now = std::chrono::steady_clock::now();
    if (now < p->next && value < 100) return;
    p->next = now + std::chrono::milliseconds(200);
    p->notify(value);
}

namespace {

constexpr int STREAM_ROVER = 0;
constexpr int STREAM_CORRECTION = 1;
constexpr int SERVER_STREAM_ROVER = 0;
constexpr int SERVER_STREAM_BASE = 1;
constexpr int SERVER_STREAM_NMEA = 3;
constexpr int SERVER_STREAM_POS = 4;
constexpr int RINEX_OUTPUT_FILE_COUNT = 9;
constexpr int MAX_SATELLITE_USAGE_ENTRIES = 96;

struct NativeResult {
    std::string state = "RUNNING";
    std::string warning;
    std::string error;
    std::string nmea;
    std::string pos;
    std::string fix_class;
    std::string timestamp_millis;
    std::string lat_deg;
    std::string lon_deg;
    std::string height_m;
    std::string h_acc_m;
    std::string v_acc_m;
    std::string satellites_used;
    std::string satellite_usage;
    std::string mock_generation;
    std::string mock_rover_epoch;
    std::string mock_solution_utc;
    std::string gpst_millis;
    std::string msl_height_m;
    std::string north_std_m;
    std::string east_std_m;
    std::string base_observation_messages;
};

template <typename T>
class ScopedLocalRef {
public:
    ScopedLocalRef(JNIEnv *env, T value) : env_(env), value_(value) {}
    ScopedLocalRef(const ScopedLocalRef &) = delete;
    ScopedLocalRef &operator=(const ScopedLocalRef &) = delete;
    ~ScopedLocalRef() {
        if (value_) env_->DeleteLocalRef(value_);
    }
    T get() const { return value_; }
    T release() { return std::exchange(value_, nullptr); }

private:
    JNIEnv *env_;
    T value_;
};

static void throw_java_exception(JNIEnv *env, const char *type, const char *message) {
    if (env->ExceptionCheck()) return;
    ScopedLocalRef<jclass> exception_class(env, env->FindClass(type));
    if (!exception_class.get() || env->ExceptionCheck()) return;
    env->ThrowNew(exception_class.get(), message);
}

static void translate_native_exception(JNIEnv *env) {
    // Called only from a JNI catch handler; never replace a pending Java exception.
    if (env->ExceptionCheck()) return;
    try {
        throw;
    } catch (const std::bad_alloc &) {
        throw_java_exception(env, "java/lang/OutOfMemoryError", "RTKLIB native allocation failed");
    } catch (...) {
        throw_java_exception(env, "java/lang/IllegalStateException", "RTKLIB native operation failed");
    }
}

static bool jni_allocation_ok(JNIEnv *env, jobject value) {
    if (env->ExceptionCheck()) return false;
    if (value) return true;
    throw_java_exception(env, "java/lang/OutOfMemoryError", "RTKLIB JNI allocation failed");
    return false;
}

static jstring new_java_string(JNIEnv *env, const char *value) {
    if (env->ExceptionCheck()) return nullptr;
    ScopedLocalRef<jstring> result(env, env->NewStringUTF(value));
    if (!jni_allocation_ok(env, result.get())) return nullptr;
    return result.release();
}

class ScopedUtfChars {
public:
    ScopedUtfChars(JNIEnv *env, jstring value) : env_(env), value_(value) {
        if (value_ && !env_->ExceptionCheck()) chars_ = env_->GetStringUTFChars(value_, nullptr);
    }

    ScopedUtfChars(const ScopedUtfChars &) = delete;
    ScopedUtfChars &operator=(const ScopedUtfChars &) = delete;

    ~ScopedUtfChars() {
        if (chars_) env_->ReleaseStringUTFChars(value_, chars_);
    }

    bool ok() const {
        return value_ != nullptr && chars_ != nullptr && !env_->ExceptionCheck();
    }

    const char *c_str() const {
        return chars_ ? chars_ : "";
    }

private:
    JNIEnv *env_;
    jstring value_;
    const char *chars_ = nullptr;
};

static jstring jni_input_error(JNIEnv *env, const char *message) {
    return new_java_string(env, message);
}

struct MockInputRun {
    uint32_t end = 0;
    uint32_t length = 0;
    uint64_t gap = 0;
    int64_t generation = 0;
};

struct MockFrameProof {
    uint64_t gap = 0;
    int64_t generation = 0;
};

struct MockProvenance {
    MockInputRun input; // Protected by the rover stream lock.
    // Decoder slots and solved metadata are protected by the server lock.
    std::array<MockFrameProof, MAXOBSBUF> decoded{};
    MockFrameProof solved;
    long long frontier = 0;
    long long solved_epoch = 0;
};

struct MockWriteContext {
    MockInputRun &run;
    int64_t generation;
    bool gap_before = false;
    bool observed = false;
};

static void observe_mock_write(void *opaque, uint32_t first, int written, int contiguous) {
    auto &write = *static_cast<MockWriteContext *>(opaque);
    write.observed = true;
    auto &run = write.run;
    if (write.gap_before || !contiguous) {
        ++run.gap;
        run.length = 0;
        run.generation = 0;
    }
    if (!contiguous) return;
    if (write.generation != run.generation || first != run.end) run.length = 0;
    run.generation = write.generation;
    run.end = first + written;
    run.length = static_cast<uint32_t>(std::min<uint64_t>(INT32_MAX, uint64_t{run.length} + written));
}

static MockInputRun read_mock_input(rtksvr_t *server, const MockProvenance &mock) {
    // Decode/snapshot can take server -> stream; the write observer takes stream only.
    strlock(server->stream);
    const auto run = mock.input;
    strunlock(server->stream);
    return run;
}

struct RtklibEngineHandle {
    std::mutex mutex;
    bool destroyed = false;
    rtksvr_t server{};
    prcopt_t prcopt{};
    solopt_t solopt[2]{};
    bool server_initialized = false;
    bool server_started = false;
    bool server_start_pending = false;
    bool output_nmea = true;
    bool output_pos = true;
    uint64_t decoded_rover_epochs = 0;
    uint64_t decoded_correction_messages = 0;
    MockProvenance mock;
    NativeResult latest;
    ~RtklibEngineHandle();
};

// Register before starting the server and erase only after join. Lookup never
// acquires an engine lock or retains a reference that could join its own worker.
static std::mutex mock_registry_mutex;
static std::unordered_map<rtksvr_t *, MockProvenance *> mock_registry;

static void register_mock_provenance(RtklibEngineHandle *engine) {
    engine->mock = {};
    std::lock_guard<std::mutex> lock(mock_registry_mutex);
    try {
        mock_registry.emplace(&engine->server, &engine->mock);
    } catch (const std::bad_alloc &) {
        // Optional provenance; the legacy solver still runs.
    }
}

static void unregister_mock_provenance(RtklibEngineHandle *engine) {
    std::lock_guard<std::mutex> lock(mock_registry_mutex);
    mock_registry.erase(&engine->server);
}

static MockProvenance *lookup_mock_provenance(rtksvr_t *server) {
    std::lock_guard<std::mutex> lock(mock_registry_mutex);
    const auto entry = mock_registry.find(server);
    return entry == mock_registry.end() ? nullptr : entry->second;
}

static long long mock_time_millis(gtime_t time) {
    if (time.time <= 0 || static_cast<uint64_t>(time.time) >=
        static_cast<uint64_t>(std::numeric_limits<long long>::max()) / 1000 ||
        !std::isfinite(time.sec) || time.sec < 0 || time.sec >= 1) return 0;
    return static_cast<long long>(time.time) * 1000LL + std::llround(time.sec * 1000.0);
}

}  // namespace

extern "C" void rtkcollector_mock_rover_frame(rtksvr_t *server, int slot, uint32_t end, int length) {
    auto *mock = lookup_mock_provenance(server);
    if (!mock || slot < 0 || slot >= MAXOBSBUF) return;
    mock->decoded[slot] = {};
    if (length <= 0) return;
    const auto run = read_mock_input(server, *mock);
    const uint32_t tail = run.end - end;
    if (run.generation <= 0 || static_cast<uint64_t>(tail) + length > run.length ||
        static_cast<uint64_t>(tail) > 2ULL * server->buffsize) return;
    mock->decoded[slot] = {run.gap, run.generation};
}

extern "C" void rtkcollector_mock_rover_solved(rtksvr_t *server, int slot, int solved) {
    auto *mock = lookup_mock_provenance(server);
    if (!mock || slot < 0 || slot >= MAXOBSBUF) return;
    mock->solved = {};
    mock->solved_epoch = 0;
    const obs_t &rover = server->obs[0][slot];
    if (rover.n <= 0 || !rover.data || rover.data[0].rcv != 1) return;
    const auto epoch = mock_time_millis(rover.data[0].time);
    if (epoch <= mock->frontier) return;
    mock->frontier = epoch;
    const auto &rtk = server->rtk;
    // In the pinned relative modes with outsingle disabled, rtkpos clears stat
    // before relpos; a positive stat can only come from this epoch's solution.
    if (!solved || !mock->decoded[slot].generation || rtk.opt.outsingle || rtk.sol.stat == SOLQ_NONE ||
        (rtk.opt.mode != PMODE_KINEMA && rtk.opt.mode != PMODE_STATIC &&
         rtk.opt.mode != PMODE_STATIC_START)) return;
    mock->solved = mock->decoded[slot];
    mock->solved_epoch = epoch;
}

namespace {

static std::mutex engine_registry_mutex;
static std::unordered_map<jlong, std::shared_ptr<RtklibEngineHandle>> engine_registry;
// IDs are never recycled, including after destruction or a failed insertion.
// Refuse exhaustion rather than wrapping into an earlier handle's generation.
static uint64_t next_engine_id = 1;

static jlong register_engine(std::shared_ptr<RtklibEngineHandle> engine) {
    std::lock_guard<std::mutex> lock(engine_registry_mutex);
    if (next_engine_id > static_cast<uint64_t>(std::numeric_limits<jlong>::max())) {
        throw std::overflow_error("RTKLIB native handle IDs exhausted");
    }
    const jlong handle = static_cast<jlong>(next_engine_id++);
    engine_registry.emplace(handle, engine);
    return handle;
}

static std::shared_ptr<RtklibEngineHandle> find_engine(jlong handle) {
    if (handle <= 0) return {};
    std::lock_guard<std::mutex> lock(engine_registry_mutex);
    auto it = engine_registry.find(handle);
    return it == engine_registry.end() ? nullptr : it->second;
}

static std::shared_ptr<RtklibEngineHandle> take_engine(jlong handle) {
    if (handle <= 0) return {};
    std::lock_guard<std::mutex> lock(engine_registry_mutex);
    auto it = engine_registry.find(handle);
    if (it == engine_registry.end()) return {};
    auto engine = std::move(it->second);
    engine_registry.erase(it);
    return engine;
}

class EngineAccess {
public:
    explicit EngineAccess(jlong handle)
        : engine_(find_engine(handle)),
          lock_(engine_ ? std::unique_lock<std::mutex>(engine_->mutex) : std::unique_lock<std::mutex>()) {}

    RtklibEngineHandle *get() const {
        return engine_ && !engine_->destroyed ? engine_.get() : nullptr;
    }

private:
    // Release the per-engine lock before releasing the last shared owner.
    std::shared_ptr<RtklibEngineHandle> engine_;
    std::unique_lock<std::mutex> lock_;
};

static std::string fix_class_for(int stat) {
    switch (stat) {
        case SOLQ_FIX: return "RTK_FIXED";
        case SOLQ_FLOAT: return "RTK_FLOAT";
        case SOLQ_DGPS: return "DGPS";
        case SOLQ_SINGLE: return "SINGLE";
        case SOLQ_PPP: return "PPP";
        case SOLQ_NONE: return "NONE";
        default: return "INVALID";
    }
}

static std::string double_to_string(double value) {
    if (!std::isfinite(value)) return "";
    std::ostringstream out;
    out.precision(12);
    out << value;
    return out.str();
}

static std::string long_to_string(long long value) {
    std::ostringstream out;
    out << value;
    return out.str();
}

static long long solution_time_millis(const sol_t *sol) {
    if (mock_time_millis(sol->time) == 0) return 0;
    return mock_time_millis(gpst2utc(sol->time));
}

static int rover_format_for(const char *format) {
    if (std::strcmp(format, "UBX_RXM_RAWX_SFRBX") == 0) return STRFMT_UBX;
    if (std::strcmp(format, "UNICORE_OBSVMB") == 0) return STRFMT_UNICORE;
    if (std::strcmp(format, "UNICORE_OBSVMCMPB") == 0) return STRFMT_UNICORE;
    return -1;
}

static int solution_type_for(const char *solution_type) {
    if (std::strcmp(solution_type, "FORWARD") == 0) return SOLTYPE_FORWARD;
    if (std::strcmp(solution_type, "FORWARD_BACKWARD") == 0) return SOLTYPE_COMBINED;
    if (std::strcmp(solution_type, "UM980_SCREENED") == 0) return SOLTYPE_COMBINED;
    return -1;
}

static int clamp_positive(int value, int minimum) {
    return std::max(value, minimum);
}

static void configure_options(RtklibEngineHandle *engine, const char *preset, int frequency_count) {
    engine->prcopt = prcopt_default;
    engine->prcopt.soltype = SOLTYPE_FORWARD;
    engine->prcopt.mode = std::strcmp(preset, "TEMPORARY_BASE_STATIC_RTK") == 0 ? PMODE_STATIC : PMODE_KINEMA;
    engine->prcopt.navsys = SYS_GPS | SYS_GLO | SYS_GAL | SYS_CMP | SYS_QZS;
    engine->prcopt.nf = std::max(1, std::min(3, frequency_count));
    engine->prcopt.refpos = POSOPT_RTCM;
    engine->prcopt.rovpos = POSOPT_POS_LLH;

    engine->solopt[0] = solopt_default;
    engine->solopt[0].posf = SOLF_NMEA;
    engine->solopt[0].times = TIMES_GPST;
    engine->solopt[0].timeu = 3;
    engine->solopt[0].outhead = 0;

    engine->solopt[1] = solopt_default;
    engine->solopt[1].posf = SOLF_LLH;
    engine->solopt[1].times = TIMES_GPST;
    engine->solopt[1].timeu = 3;
    engine->solopt[1].outhead = 0;
}

static void configure_postprocess_options(
    const char *preset,
    int frequency_count,
    int solution_type,
    int solution_format,
    prcopt_t *prcopt,
    solopt_t *solopt
) {
    *prcopt = prcopt_default;
    prcopt->soltype = solution_type;
    prcopt->mode = std::strcmp(preset, "TEMPORARY_BASE_STATIC_RTK") == 0 ? PMODE_STATIC : PMODE_KINEMA;
    prcopt->navsys = SYS_GPS | SYS_GLO | SYS_GAL | SYS_CMP | SYS_QZS;
    prcopt->nf = std::max(1, std::min(3, frequency_count));
    prcopt->refpos = POSOPT_RINEX;
    prcopt->rovpos = POSOPT_POS_LLH;

    *solopt = solopt_default;
    solopt->posf = solution_format;
    solopt->times = TIMES_GPST;
    solopt->timeu = 3;
    solopt->outhead = solution_format == SOLF_LLH ? 1 : 0;
    if (std::strcmp(preset, "UM980_SCREENED") == 0) {
        // Local options, never load the process-global RTKLIB config. Keep
        // the complete solution: uncertainty and reference checks run later.
        prcopt->navsys = SYS_GPS | SYS_GAL | SYS_CMP;
        prcopt->rovpos = POSOPT_SINGLE;
        prcopt->elmin = 28 * D2R;
        prcopt->elmaskar = 35 * D2R;
        prcopt->elmaskhold = 15 * D2R;
        prcopt->modear = ARMODE_CONT;
        prcopt->glomodear = 0;
        prcopt->bdsmodear = 1;
        prcopt->minlock = 15;
        prcopt->minfixsats = 6;
        prcopt->minfix = 30;
        prcopt->thresar[0] = 4;
        prcopt->thresar[1] = 0.1;
        prcopt->thresar[6] = 6;
        prcopt->maxinno[0] = 2;
        prcopt->maxinno[1] = 10;
        prcopt->niter = 2;
        prcopt->intpref = 1;
        prcopt->err[1] = prcopt->err[2] = 0.005;
        prcopt->err[6] = 0.003;
        prcopt->prn[3] = 3;
        prcopt->prn[4] = 1;
        // Match BESTNAVB UTC directly, using RTKLIB's leap-second table.
        solopt->times = TIMES_UTC;
    }
}

static void configure_rinex_options(rnxopt_t *rnxopt, int frequency_count) {
    std::memset(rnxopt, 0, sizeof(rnxopt_t));
    rnxopt->rnxver = 304;
    rnxopt->obstype = OBSTYPE_PR | OBSTYPE_CP | OBSTYPE_DOP | OBSTYPE_SNR;
    rnxopt->navsys = SYS_GPS | SYS_GLO | SYS_GAL | SYS_QZS | SYS_SBS | SYS_CMP | SYS_IRN;
    rnxopt->ttol = 0.005;
    rnxopt->freqtype = FREQTYPE_L1;
    if (frequency_count >= 2) rnxopt->freqtype |= FREQTYPE_L2;
    if (frequency_count >= 3) rnxopt->freqtype |= FREQTYPE_L3;
    for (int i = 0; i < RNX_NUMSYS; i++) {
        for (int j = 0; j < MAXCODE; j++) rnxopt->mask[i][j] = '1';
        rnxopt->mask[i][MAXCODE] = '\0';
    }
    std::strncpy(rnxopt->prog, "RtkCollector", sizeof(rnxopt->prog) - 1);
    std::strncpy(rnxopt->runby, "RtkCollector", sizeof(rnxopt->runby) - 1);
}

static bool file_non_empty(const std::string &path) {
    FILE *fp = std::fopen(path.c_str(), "rb");
    if (!fp) return false;
    std::fseek(fp, 0, SEEK_END);
    long size = std::ftell(fp);
    std::fclose(fp);
    return size > 0;
}

static std::string postprocess_work_path(const std::string &output_pos, const char *suffix) {
    return output_pos + suffix;
}

struct RinexConversionOutput {
    gtime_t first_epoch{};
    gtime_t last_epoch{};
    bool no_observations = false;
    std::string observation;
    std::vector<std::string> navigation;
    std::vector<std::string> generated_files;
};

enum class RinexReference { PRESENT, MISSING, UNREADABLE };

static RinexReference read_rinex_reference(const std::string &observation_file) {
    std::ifstream input(observation_file);
    if (!input) return RinexReference::UNREADABLE;
    std::string line;
    bool found_valid_position = false;
    while (std::getline(input, line)) {
        if (line.size() < 60) continue;
        if (line.compare(60, 13, "END OF HEADER") == 0) {
            return found_valid_position ? RinexReference::PRESENT : RinexReference::MISSING;
        }
        if (line.compare(60, 19, "APPROX POSITION XYZ") == 0) {
            double x{}, y{}, z{};
            found_valid_position = std::sscanf(line.c_str(), "%lf %lf %lf", &x, &y, &z) == 3 &&
                std::isfinite(x) && std::isfinite(y) && std::isfinite(z) && (x != 0.0 || y != 0.0 || z != 0.0);
        }
    }
    return RinexReference::UNREADABLE;
}

static const char *strict_segment_gap(const char *reason) {
    if (std::strcmp(reason, "rover") == 0) return "RTKCOLLECTOR_SEGMENT_GAP:No usable rover observations";
    if (std::strcmp(reason, "base") == 0) return "RTKCOLLECTOR_SEGMENT_GAP:No base observations paired with the rover interval";
    if (std::strcmp(reason, "reference") == 0) return "RTKCOLLECTOR_SEGMENT_GAP:No converted RINEX base reference";
    return "RTKCOLLECTOR_SEGMENT_GAP:No valid navigation messages";
}

enum class RinexObservations { PRESENT, ABSENT, UNREADABLE };

static RinexObservations rinex_path_status(const std::string &path) {
    struct stat status{};
    if (stat(path.c_str(), &status) != 0) {
        return errno == ENOENT ? RinexObservations::ABSENT : RinexObservations::UNREADABLE;
    }
    return S_ISREG(status.st_mode) ? RinexObservations::PRESENT : RinexObservations::UNREADABLE;
}

static bool rinex_satellite_line(const std::string &line) {
    return line.size() >= 3 && std::strchr("GREJSCI", line[0]) && line[0] != '\0' &&
        line[1] >= '0' && line[1] <= '9' && line[2] >= '0' && line[2] <= '9';
}

static RinexObservations inspect_observations(const std::string &path) {
    // The pinned RINEX 3 writer emits one complete fixed-width line per satellite.
    const auto status = rinex_path_status(path);
    if (status != RinexObservations::PRESENT) return status;
    std::ifstream input(path);
    std::string line;
    if (!std::getline(input, line) || line.find("RINEX VERSION / TYPE", 60) == std::string::npos) {
        return RinexObservations::UNREADABLE;
    }
    bool ended_header = false;
    bool found_epoch = false;
    std::array<int, 128> field_counts{};
    while (std::getline(input, line)) {
        if (!ended_header) {
            if (line.size() >= 79 && line.compare(60, 19, "SYS / # / OBS TYPES") == 0 && line[0] != ' ') {
                const auto system = static_cast<unsigned char>(line[0]);
                int count{};
                if (system >= field_counts.size() || std::sscanf(line.c_str() + 1, "%3d", &count) != 1 ||
                    count < 1 || count > MAXOBSTYPE || field_counts[system] != 0) return RinexObservations::UNREADABLE;
                field_counts[system] = count;
            }
            ended_header = line.find("END OF HEADER", 60) != std::string::npos;
            continue;
        }
        if (line.find_first_not_of(" \t\r") == std::string::npos) continue;
        int year{}, month{}, day{}, hour{}, minute{}, flag{}, count{};
        double seconds{};
        if (line.size() < 35 || line[0] != '>' ||
            std::sscanf(line.c_str() + 1, "%d%d%d%d%d%lf%d%d", &year, &month, &day, &hour, &minute,
                        &seconds, &flag, &count) != 8 || year < 1980 || month < 1 || month > 12 ||
            day < 1 || day > 31 || hour < 0 || hour > 23 || minute < 0 || minute > 59 ||
            !(seconds >= 0.0 && seconds < 61.0) || count < 0 || count > MAXOBS ||
            (flag != 0 && flag != 1 && flag != 5) || (flag != 5 && count == 0)) {
            return RinexObservations::UNREADABLE;
        }
        for (int i = 0; i < count; ++i) {
            if (!std::getline(input, line)) return RinexObservations::UNREADABLE;
            if (flag == 5) {
                if (line.find("COMMENT", 60) == std::string::npos) return RinexObservations::UNREADABLE;
                continue;
            }
            if (!rinex_satellite_line(line)) return RinexObservations::UNREADABLE;
            const auto system = static_cast<unsigned char>(line[0]);
            if (!field_counts[system] || line.size() < 3u + 16u * field_counts[system])
                return RinexObservations::UNREADABLE;
        }
        found_epoch |= flag == 0 || flag == 1;
    }
    return ended_header && found_epoch && input.eof() && !input.bad() ?
        RinexObservations::PRESENT : RinexObservations::UNREADABLE;
}

static bool complete_navigation_fields(const std::string &line, size_t start, size_t count) {
    constexpr size_t width = 19;
    if (line.size() < start + count * width) return false;
    for (size_t i = 0; i < count; ++i) {
        auto value = line.substr(start + i * width, width);
        if (value.find('\0') != std::string::npos) return false;
        std::replace(value.begin(), value.end(), 'D', 'E');
        char *end = nullptr;
        const double parsed = std::strtod(value.c_str(), &end);
        if (end == value.c_str() || !std::isfinite(parsed)) return false;
        while (*end == ' ') ++end;
        if (end != value.c_str() + width) return false;
    }
    return true;
}

static RinexObservations inspect_navigation(const std::string &path) {
    const auto status = rinex_path_status(path);
    if (status != RinexObservations::PRESENT) return status;
    std::ifstream input(path);
    std::string line;
    if (!std::getline(input, line) || line.find("RINEX VERSION / TYPE", 60) == std::string::npos)
        return RinexObservations::UNREADABLE;
    bool ended_header = false;
    bool found_record = false;
    while (std::getline(input, line)) {
        if (!ended_header) {
            ended_header = line.find("END OF HEADER", 60) != std::string::npos;
            continue;
        }
        if (line.find_first_not_of(" \t\r") == std::string::npos) continue;
        // The converter emits RINEX 3.04: GLONASS/SBAS have four lines, other systems eight.
        if (!rinex_satellite_line(line) || !complete_navigation_fields(line, 23, 3))
            return RinexObservations::UNREADABLE;
        const int continuation = line[0] == 'R' || line[0] == 'S' ? 3 : 7;
        for (int i = 0; i < continuation; ++i) {
            // The pinned RINEX writer emits two fields on the final GPS-like line
            // and four fields on all GLONASS/SBAS continuation lines.
            const size_t fields = continuation == 7 && i == 6 ? 2 : 4;
            if (!std::getline(input, line) || line.compare(0, 4, "    ") != 0 ||
                !complete_navigation_fields(line, 4, fields))
                return RinexObservations::UNREADABLE;
        }
        found_record = true;
    }
    return ended_header && found_record && input.eof() && !input.bad() ?
        RinexObservations::PRESENT : RinexObservations::UNREADABLE;
}

static bool convert_raw_to_rinex(
    int format,
    int frequency_count,
    const std::string &input,
    const std::string &prefix,
    gtime_t reference_time,
    RinexConversionOutput *output,
    std::string *error,
    gtime_t start = {},
    gtime_t end = {}
) {
    rnxopt_t rnxopt{};
    configure_rinex_options(&rnxopt, frequency_count);
    // RTCM MSM times need a week reference from the recording, not the replay clock.
    rnxopt.trtcm = reference_time;
    rnxopt.ts = start;
    rnxopt.te = end;
    std::array<std::string, RINEX_OUTPUT_FILE_COUNT> names = {
        prefix + ".obs",
        prefix + ".nav",
        prefix + ".gnav",
        prefix + ".hnav",
        prefix + ".qnav",
        prefix + ".lnav",
        prefix + ".cnav",
        prefix + ".inav",
        "",
    };
    std::array<std::array<char, 1024>, RINEX_OUTPUT_FILE_COUNT> buffers{};
    std::array<char *, RINEX_OUTPUT_FILE_COUNT> outputs{};
    for (int i = 0; i < RINEX_OUTPUT_FILE_COUNT; i++) {
        std::snprintf(buffers[i].data(), buffers[i].size(), "%s", names[i].c_str());
        outputs[i] = buffers[i].data();
        if (!names[i].empty()) std::remove(names[i].c_str());
    }

    reset_rtklib_messages();
    int status = convrnx(format, &rnxopt, input.c_str(), outputs.data());
    if (rtklib_message_allocation_failed) throw std::bad_alloc();
    if (status <= 0) {
        *error = "RTKLIB convrnx failed for " + input + " (status=" + std::to_string(status) + ")";
        std::string messages = current_rtklib_messages();
        if (!messages.empty()) *error += ": " + messages;
        return false;
    }

    for (int i = 0; i <= 7; i++) {
        if (rinex_path_status(names[i]) == RinexObservations::PRESENT) output->generated_files.push_back(names[i]);
    }
    output->first_epoch = rnxopt.tstart;
    output->last_epoch = rnxopt.tend;
    const auto observations = inspect_observations(names[0]);
    if (observations == RinexObservations::UNREADABLE) {
        *error = "RTKLIB could not read complete converted RINEX observations";
        return false;
    }
    output->no_observations = observations == RinexObservations::ABSENT;
    if (!output->no_observations) output->observation = names[0];
    else if (rnxopt.tstart.time) {
        *error = format == STRFMT_RTCM3 ? "RTKLIB base" : "RTKLIB rover";
        *error += " conversion produced no usable observation epochs. Check the recorded signals and frequency settings.";
    }
    for (int i = 1; i <= 7; i++) {
        const auto navigation = inspect_navigation(names[i]);
        if (navigation == RinexObservations::UNREADABLE) {
            *error = "RTKLIB could not read complete converted RINEX navigation";
            output->no_observations = false;
            return false;
        }
        if (navigation == RinexObservations::PRESENT) output->navigation.push_back(names[i]);
    }
    return !output->observation.empty();
}

static bool run_postpos_output(
    const std::vector<std::string> &inputs,
    const char *preset,
    int frequency_count,
    int solution_type,
    int solution_format,
    const std::string &output,
    std::string *error
) {
    prcopt_t prcopt{};
    solopt_t solopt{};
    filopt_t filopt{};
    configure_postprocess_options(preset, frequency_count, solution_type, solution_format, &prcopt, &solopt);
    if (active_progress) active_progress->begin(solution_format == SOLF_LLH ? 2 : 4);

    std::vector<const char *> input_ptrs;
    input_ptrs.reserve(inputs.size());
    for (const auto &path : inputs) input_ptrs.push_back(path.c_str());
    std::remove(output.c_str());

    gtime_t zero{};
    reset_rtklib_messages();
    rtkcollector_reset_rmc_course();
    int status = postpos(
        zero,
        zero,
        0.0,
        0.0,
        &prcopt,
        &solopt,
        &filopt,
        input_ptrs.data(),
        static_cast<int>(input_ptrs.size()),
        output.c_str(),
        "",
        ""
    );
    if (rtklib_message_allocation_failed) throw std::bad_alloc();
    if (status != 0 || !file_non_empty(output)) {
        std::string messages = current_rtklib_messages();
        if (!messages.empty()) {
            *error = "RTKLIB postpos failed: " + messages;
        } else if (status == 0) {
            *error = "RTKLIB produced no output. Check for overlapping rover and base observations, "
                     "satellite ephemerides, a base position and writable storage.";
        } else {
            *error = "RTKLIB postpos failed for " + output + " (status=" + std::to_string(status) + ")";
        }
        return false;
    }
    return true;
}

static void release_failed_server_start(rtksvr_t *server) {
    // Pinned rtksvrstart early returns skip the worker's cleanup; rtksvrfree
    // owns only nav/obs/rtk. No worker exists on this failed-start path.
    for (int i = 0; i < MAXSTRRTK; ++i) {
        if (server->stream[i].port) strclose(server->stream + i);
    }
    for (int i = 0; i < 3; ++i) {
        std::free(server->buff[i]); server->buff[i] = nullptr;
        std::free(server->pbuf[i]); server->pbuf[i] = nullptr;
        server->nb[i] = server->npb[i] = 0;
        // Decoder init failure may already have freed and nulled these fields.
        free_raw(server->raw + i);
        free_rtcm(server->rtcm + i);
    }
    for (int i = 0; i < 2; ++i) {
        std::free(server->sbuf[i]); server->sbuf[i] = nullptr;
        server->nsb[i] = 0;
    }
}

static void release_rtklib_state(RtklibEngineHandle *engine) {
    if (engine->server_started) {
        // rtksvrstop documents NULL command entries as "no command" and joins the worker.
        const char *cmds[3] = {nullptr, nullptr, nullptr};
        rtksvrstop(&engine->server, cmds);
        engine->server_started = false;
    }
    if (engine->server_initialized) {
        unregister_mock_provenance(engine);
        if (engine->server_start_pending) {
            release_failed_server_start(&engine->server);
            engine->server_start_pending = false;
        }
        rtksvrfree(&engine->server);
        engine->server_initialized = false;
    }
    engine->decoded_rover_epochs = 0;
    engine->decoded_correction_messages = 0;
}

RtklibEngineHandle::~RtklibEngineHandle() {
    release_rtklib_state(this);
}

class ScopedServerStart {
public:
    explicit ScopedServerStart(RtklibEngineHandle *engine) : engine_(engine) {}
    ScopedServerStart(const ScopedServerStart &) = delete;
    ScopedServerStart &operator=(const ScopedServerStart &) = delete;
    ~ScopedServerStart() { if (engine_) release_rtklib_state(engine_); }
    void commit() { engine_ = nullptr; }

private:
    RtklibEngineHandle *engine_;
};

static void drain_stream_to_string(stream_t *stream, std::string *target) {
    uint8_t buff[4096] = {0};
    while (true) {
        int n = strread(stream, buff, static_cast<int>(sizeof(buff)));
        if (n <= 0) break;
        target->append(reinterpret_cast<const char *>(buff), n);
    }
    if (!target->empty() && target->back() != '\n') {
        target->push_back('\n');
    }
}

static void drain_solution_streams(RtklibEngineHandle *engine, NativeResult *result) {
    if (engine->output_nmea) drain_stream_to_string(engine->server.stream + SERVER_STREAM_NMEA, &result->nmea);
    if (engine->output_pos) drain_stream_to_string(engine->server.stream + SERVER_STREAM_POS, &result->pos);
}

static bool observe_server_failure(RtklibEngineHandle *engine, NativeResult *result) {
    if (!engine->server_started) return false;
    rtksvrlock(&engine->server);
    const bool running = engine->server.state == 1;
    rtksvrunlock(&engine->server);
    if (running) return false;

    // server_started owns the join, not worker health. Join before releasing state.
    release_rtklib_state(engine);
    result->state = "FAILED";
    result->error = "RTKLIB server worker stopped";
    result->mock_generation.clear();
    result->mock_rover_epoch.clear();
    result->mock_solution_utc.clear();
    engine->latest = *result;
    return true;
}

static bool local_accuracy(const sol_t &sol, const double *pos, double &h, double &v, double &north, double &east) {
    const double xx = sol.qr[0], yy = sol.qr[1], zz = sol.qr[2];
    const double xy = sol.qr[3], yz = sol.qr[4], zx = sol.qr[5];
    const double ecef[] = {xx, xy, zx, xy, yy, yz, zx, yz, zz};
    for (double value : ecef) if (!std::isfinite(value)) return false;
    if (!std::isfinite(pos[0]) || !std::isfinite(pos[1]) ||
        xx < 0 || yy < 0 || zz < 0 || xx + yy + zz == 0 ||
        xy * xy > xx * yy || yz * yz > yy * zz || zx * zx > zz * xx) return false;
    // The full determinant matters even when all two-axis minors are valid.
    const double positive = xx * yy * zz + 2 * xy * yz * zx;
    const double negative = xx * yz * yz + yy * zx * zx + zz * xy * xy;
    if (negative - positive > 1e-12 * (std::abs(positive) + negative)) return false;

    double enu[9]{};
    covenu(pos, ecef, enu);
    const double horizontal = enu[0] + enu[4];
    if (!std::isfinite(horizontal) || !std::isfinite(enu[8]) || enu[0] < 0 || enu[4] < 0 || enu[8] < 0) return false;
    h = std::sqrt(horizontal);
    v = std::sqrt(enu[8]);
    north = std::sqrt(enu[4]);
    east = std::sqrt(enu[0]);
    return true;
}

static void update_result_from_server(RtklibEngineHandle *engine, NativeResult *result) {
    sol_t sol{};
    ssat_t satellite_status[MAXSAT]{};
    uint64_t rover_messages = 0;
    uint64_t base_messages = 0;

    rtksvrlock(&engine->server);
    const auto &mock = engine->mock;
    sol = engine->server.rtk.sol;
    const auto mock_generation = mock.solved.generation > 0 &&
        mock.solved.gap == read_mock_input(&engine->server, mock).gap ? mock.solved.generation : 0;
    const auto mock_epoch = mock.solved_epoch;
    std::memcpy(satellite_status, engine->server.rtk.ssat, sizeof(satellite_status));
    // RTKLIB update_obs increments category 0; category 9 counts decode errors.
    rover_messages = static_cast<uint64_t>(engine->server.nmsg[SERVER_STREAM_ROVER][0]);
    const auto base_observations = engine->server.nmsg[SERVER_STREAM_BASE][0];
    for (int i = 0; i < 9; i++) {
        base_messages += static_cast<uint64_t>(engine->server.nmsg[SERVER_STREAM_BASE][i]);
    }
    rtksvrunlock(&engine->server);

    engine->decoded_rover_epochs = rover_messages;
    engine->decoded_correction_messages = base_messages;
    result->base_observation_messages = long_to_string(base_observations);
    result->mock_generation.clear();
    result->mock_rover_epoch.clear();
    result->mock_solution_utc.clear();

    if (sol.stat <= SOLQ_NONE) return;

    double pos[3] = {0.0, 0.0, 0.0};
    ecef2pos(sol.rr, pos);
    result->fix_class = fix_class_for(sol.stat);
    const auto utc = solution_time_millis(&sol);
    const auto gpst = mock_time_millis(sol.time);
    result->timestamp_millis = long_to_string(utc);
    result->gpst_millis = gpst > 0 ? long_to_string(gpst) : "";
    if (mock_generation > 0 && mock_epoch > 0 && utc > 0) {
        result->mock_generation = long_to_string(mock_generation);
        result->mock_rover_epoch = long_to_string(mock_epoch);
        result->mock_solution_utc = result->timestamp_millis;
    }
    result->lat_deg = double_to_string(pos[0] * R2D);
    result->lon_deg = double_to_string(pos[1] * R2D);
    result->height_m = double_to_string(pos[2]);
    result->msl_height_m.clear();
    if (std::isfinite(pos[0]) && std::isfinite(pos[1]) && std::isfinite(pos[2])) {
        // Same geoid model and height conversion as RTKLIB's GGA writer.
        const double msl = pos[2] - geoidh(pos);
        if (std::isfinite(msl)) result->msl_height_m = double_to_string(msl);
    }
    result->satellites_used = long_to_string(sol.ns);
    result->satellite_usage.clear();
    int usage_entries = 0;
    for (int sat = 1; sat <= MAXSAT && usage_entries < MAX_SATELLITE_USAGE_ENTRIES; sat++) {
        char sat_id[8] = {0};
        satno2id(sat, sat_id);
        if (sat_id[0] == '\0') continue;
        const ssat_t &status = satellite_status[sat - 1];
        for (int freq = 0; freq < NFREQ && usage_entries < MAX_SATELLITE_USAGE_ENTRIES; freq++) {
            if (!status.vsat[freq]) continue;
            int code = status.code[freq][0] != CODE_NONE ? status.code[freq][0] : status.code[freq][1];
            if (code == CODE_NONE) continue;
            const char *obs_code = code2obs(static_cast<uint8_t>(code));
            if (!obs_code || obs_code[0] == '\0') continue;
            if (!result->satellite_usage.empty()) result->satellite_usage.push_back(';');
            result->satellite_usage.append(sat_id);
            result->satellite_usage.push_back(',');
            result->satellite_usage.append(obs_code);
            result->satellite_usage.push_back(',');
            if (status.snr_rover[freq] > 0.0f) {
                result->satellite_usage.append(double_to_string(status.snr_rover[freq]));
            }
            usage_entries++;
        }
    }
    // Both callers start from latest; covariance is optional and belongs to this solution.
    result->h_acc_m.clear();
    result->v_acc_m.clear();
    result->north_std_m.clear();
    result->east_std_m.clear();
    double h = 0, v = 0, north = 0, east = 0;
    if (local_accuracy(sol, pos, h, v, north, east)) {
        result->h_acc_m = double_to_string(h);
        result->v_acc_m = double_to_string(v);
        result->north_std_m = double_to_string(north);
        result->east_std_m = double_to_string(east);
    }
}

static int write_mock_stamped_rover(
    RtklibEngineHandle *engine, uint8_t *bytes, int length, int64_t generation, bool gap_before
) {
    auto *stream = engine->server.stream;
    MockWriteContext write{engine->mock.input, generation, gap_before};
    const int written = rtkcollector_write_membuf_observed(stream, bytes, length, observe_mock_write, &write);
    if (!write.observed) {
        strlock(stream);
        observe_mock_write(&write, 0, 0, 0);
        strunlock(stream);
    }
    return written;
}

static NativeResult feed_server_bytes(
    RtklibEngineHandle *engine, int stream_kind, const uint8_t *bytes, int length, int64_t generation, bool gap_before
) {
    NativeResult result = engine->latest;
    result.nmea.clear();
    result.pos.clear();
    result.warning.clear();
    result.error.clear();

    if (observe_server_failure(engine, &result) || !engine->server_started) {
        result.state = "FAILED";
        if (result.error.empty()) result.error = "RTKLIB server is not started";
        return result;
    }

    int stream_index = -1;
    if (stream_kind == STREAM_ROVER) {
        stream_index = SERVER_STREAM_ROVER;
    } else if (stream_kind == STREAM_CORRECTION) {
        stream_index = SERVER_STREAM_BASE;
    } else {
        result.warning = "RTKLIB received unknown stream kind";
        engine->latest = result;
        return result;
    }

    int written = length > 0
        ? (stream_kind == STREAM_ROVER
            ? write_mock_stamped_rover(engine, const_cast<uint8_t *>(bytes), length, generation, gap_before)
            : strwrite(engine->server.stream + stream_index, const_cast<uint8_t *>(bytes), length))
        : 0;
    if (written < length) {
        result.warning = "RTKLIB memory stream accepted fewer bytes than offered";
    }

    drain_solution_streams(engine, &result);
    update_result_from_server(engine, &result);
    result.state = result.error.empty() ? "RUNNING" : "FAILED";
    engine->latest = result;
    return result;
}

static jobjectArray to_java_result(JNIEnv *env, const RtklibEngineHandle *engine, const NativeResult &result) {
    if (env->ExceptionCheck()) return nullptr;
    std::string decoded_rover = long_to_string(static_cast<long long>(engine ? engine->decoded_rover_epochs : 0));
    std::string decoded_correction = long_to_string(static_cast<long long>(engine ? engine->decoded_correction_messages : 0));
    std::string values[] = {
        result.state,
        result.warning,
        result.error,
        result.nmea,
        result.pos,
        result.fix_class,
        result.timestamp_millis,
        result.lat_deg,
        result.lon_deg,
        result.height_m,
        result.h_acc_m,
        result.v_acc_m,
        result.satellites_used,
        decoded_rover,
        decoded_correction,
        result.satellite_usage,
        result.mock_generation,
        result.mock_rover_epoch,
        result.mock_solution_utc,
        result.gpst_millis,
        result.msl_height_m,
        result.north_std_m,
        result.east_std_m,
        result.base_observation_messages,
    };
    ScopedLocalRef<jclass> string_class(env, env->FindClass("java/lang/String"));
    if (!jni_allocation_ok(env, string_class.get())) return nullptr;
    constexpr int count = sizeof(values) / sizeof(values[0]);
    ScopedLocalRef<jobjectArray> array(env, env->NewObjectArray(count, string_class.get(), nullptr));
    if (!jni_allocation_ok(env, array.get())) return nullptr;
    for (int i = 0; i < count; i++) {
        ScopedLocalRef<jstring> item(env, new_java_string(env, values[i].c_str()));
        if (!jni_allocation_ok(env, item.get())) return nullptr;
        env->SetObjectArrayElement(array.get(), i, item.get());
        if (env->ExceptionCheck()) return nullptr;
    }
    return array.release();
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_nativeRtklibVersion(JNIEnv *env, jclass) try {
    return new_java_string(env, "RTKLIB-EX " PATCH_LEVEL);
} catch (...) {
    translate_native_exception(env);
    return nullptr;
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_nativeRtklibCreate(JNIEnv *env, jclass) try {
    if (env->ExceptionCheck()) return 0;
    return register_engine(std::make_shared<RtklibEngineHandle>());
} catch (...) {
    translate_native_exception(env);
    return 0;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_nativeRtklibStart(
    JNIEnv *env,
    jclass,
    jlong handle,
    jstring preset,
    jstring rover_format,
    jstring correction_format,
    jboolean output_nmea,
    jboolean output_pos,
    jint frequency_count,
    jint server_cycle_millis,
    jint server_buffer_bytes,
    jint solution_buffer_bytes
) try {
    if (env->ExceptionCheck()) return nullptr;
    EngineAccess access(handle);
    auto *engine = access.get();
    if (!engine) return new_java_string(env, "RTKLIB native handle is invalid or closed");

    release_rtklib_state(engine);
    ScopedServerStart rollback(engine);

    ScopedUtfChars preset_chars(env, preset);
    ScopedUtfChars rover_chars(env, rover_format);
    ScopedUtfChars correction_chars(env, correction_format);
    if (!preset_chars.ok() || !rover_chars.ok() || !correction_chars.ok()) {
        return jni_input_error(env, "RTKLIB native start received null or unavailable string input");
    }

    int raw_format = rover_format_for(rover_chars.c_str());
    std::string error;
    if (raw_format < 0) {
        error = std::string("Unsupported RTKLIB rover format: ") + rover_chars.c_str();
    } else if (std::strcmp(correction_chars.c_str(), "RTCM3") != 0) {
        error = std::string("Unsupported RTKLIB correction format: ") + correction_chars.c_str();
    } else {
        configure_options(engine, preset_chars.c_str(), frequency_count);
        engine->output_nmea = output_nmea == JNI_TRUE;
        engine->output_pos = output_pos == JNI_TRUE;
        if (!rtksvrinit(&engine->server)) {
            error = "RTKLIB server initialization failed";
        } else {
            engine->server_initialized = true;
        }
    }

    if (error.empty()) {
        int strs[8] = {
            STR_MEMBUF,
            STR_MEMBUF,
            STR_NONE,
            engine->output_nmea ? STR_MEMBUF : STR_NONE,
            engine->output_pos ? STR_MEMBUF : STR_NONE,
            STR_NONE,
            STR_NONE,
            STR_NONE,
        };
        int server_buffer = clamp_positive(server_buffer_bytes, 4096);
        int solution_buffer = clamp_positive(solution_buffer_bytes, 4096);
        std::string rover_path = std::to_string(server_buffer);
        std::string base_path = std::to_string(server_buffer);
        std::string nmea_path = std::to_string(solution_buffer);
        std::string pos_path = std::to_string(solution_buffer);
        const char *paths[8] = {
            rover_path.c_str(),
            base_path.c_str(),
            "",
            nmea_path.c_str(),
            pos_path.c_str(),
            "",
            "",
            "",
        };
        int formats[3] = {raw_format, STRFMT_RTCM3, STRFMT_RTCM3};
        const char *cmds[3] = {nullptr, nullptr, nullptr};
        const char *periodic_cmds[3] = {nullptr, nullptr, nullptr};
        const char *rcvopts[3] = {"", "", ""};
        double nmeapos[3] = {0.0, 0.0, 0.0};
        char errmsg[2048] = {0};

        engine->server_start_pending = true;
        register_mock_provenance(engine);
        if (!rtksvrstart(
                &engine->server,
                clamp_positive(server_cycle_millis, 1),
                server_buffer,
                strs,
                paths,
                formats,
                0,
                cmds,
                periodic_cmds,
                rcvopts,
                0,
                0,
                nmeapos,
                &engine->prcopt,
                engine->solopt,
                nullptr,
                errmsg)) {
            error = errmsg[0] ? errmsg : "RTKLIB server start failed";
        } else {
            engine->server_started = true;
            engine->server_start_pending = false;
            engine->latest = NativeResult{};
            engine->latest.state = "RUNNING";
            if (observe_server_failure(engine, &engine->latest)) error = engine->latest.error;
        }
    }

    if (error.empty()) {
        rollback.commit();
        return nullptr;
    }
    return new_java_string(env, error.c_str());
} catch (...) {
    translate_native_exception(env);
    return nullptr;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_nativeRtklibFeed(
    JNIEnv *env,
    jclass,
    jlong handle,
    jint stream_kind,
    jbyteArray bytes,
    jlong mock_generation,
    jboolean mock_gap_before
) try {
    if (env->ExceptionCheck()) return nullptr;
    EngineAccess access(handle);
    auto *engine = access.get();
    if (!engine) {
        NativeResult result;
        result.state = "FAILED";
        result.error = "RTKLIB native handle is invalid or closed";
        return to_java_result(env, nullptr, result);
    }
    if (!bytes) {
        NativeResult result;
        result.state = "FAILED";
        result.error = "RTKLIB native feed received null bytes";
        return to_java_result(env, engine, result);
    }
    jsize length = env->GetArrayLength(bytes);
    if (env->ExceptionCheck()) return nullptr;
    std::vector<uint8_t> buffer(static_cast<size_t>(length));
    if (length > 0) {
        env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte *>(buffer.data()));
        if (env->ExceptionCheck()) return nullptr;
    }
    NativeResult result = feed_server_bytes(
        engine, stream_kind, buffer.data(), length, std::max<jlong>(0, mock_generation), mock_gap_before == JNI_TRUE);
    return to_java_result(env, engine, result);
} catch (...) {
    translate_native_exception(env);
    return nullptr;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_nativeRtklibSnapshot(JNIEnv *env, jclass, jlong handle) try {
    if (env->ExceptionCheck()) return nullptr;
    EngineAccess access(handle);
    auto *engine = access.get();
    if (!engine) {
        NativeResult result;
        result.state = "STOPPED";
        result.warning = "RTKLIB native handle is invalid or closed";
        return to_java_result(env, nullptr, result);
    }
    NativeResult result = engine->latest;
    result.nmea.clear();
    result.pos.clear();
    if (engine->server_started && !observe_server_failure(engine, &result)) {
        drain_solution_streams(engine, &result);
        update_result_from_server(engine, &result);
        engine->latest = result;
    }
    return to_java_result(env, engine, result);
} catch (...) {
    translate_native_exception(env);
    return nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_nativeRtklibPostprocess(
    JNIEnv *env,
    jclass,
    jstring preset,
    jstring rover_format,
    jint frequency_count,
    jstring solution_type,
    jstring receiver_rx_raw,
    jstring correction_rtcm3,
    jstring output_nmea,
    jstring output_pos,
    jboolean write_nmea,
    jboolean write_pos,
    jboolean strict_segment,
    jobject observer
) try {
    if (env->ExceptionCheck()) return nullptr;
    ScopedUtfChars preset_chars(env, preset);
    ScopedUtfChars rover_chars(env, rover_format);
    ScopedUtfChars solution_type_chars(env, solution_type);
    ScopedUtfChars receiver_rx_chars(env, receiver_rx_raw);
    ScopedUtfChars correction_chars(env, correction_rtcm3);
    ScopedUtfChars output_nmea_chars(env, output_nmea);
    ScopedUtfChars output_pos_chars(env, output_pos);
    if (!preset_chars.ok() || !rover_chars.ok() || !solution_type_chars.ok() ||
        !receiver_rx_chars.ok() || !correction_chars.ok() ||
        !output_nmea_chars.ok() || !output_pos_chars.ok()) {
        return jni_input_error(env, "RTKLIB native postprocess received null or unavailable string input");
    }

    std::string error;
    int rover_format_id = rover_format_for(rover_chars.c_str());
    int solution_type_id = solution_type_for(solution_type_chars.c_str());
    jmethodID update = nullptr;
    if (observer) {
        ScopedLocalRef<jclass> type(env, env->GetObjectClass(observer));
        if (!type.get() || env->ExceptionCheck()) return nullptr;
        update = env->GetMethodID(type.get(), "update", "(II)V");
        if (!update || env->ExceptionCheck()) return nullptr;
    }
    ReplayProgress progress(env, observer, update);
    const bool screened = std::strcmp(solution_type_chars.c_str(), "UM980_SCREENED") == 0;
    const char *replay_preset = screened ? "UM980_SCREENED" : preset_chars.c_str();
    if (rover_format_id < 0) {
        error = std::string("Unsupported RTKLIB postprocess rover format: ") + rover_chars.c_str();
    } else if (solution_type_id < 0) {
        error = std::string("Unsupported RTKLIB postprocess solution type: ") + solution_type_chars.c_str();
    } else if ((!write_nmea && !write_pos) || (write_nmea && !*output_nmea_chars.c_str()) ||
               (write_pos && !*output_pos_chars.c_str())) {
        error = "RTKLIB postprocess requires a valid path for each selected output";
    } else if (screened && (!write_pos || rover_format_id != STRFMT_UNICORE || frequency_count != 3 ||
                           std::strcmp(preset_chars.c_str(), "ROVER_KINEMATIC_RTK") != 0)) {
        error = "UM980 screened replay requires a three-frequency Unicore rover";
    } else {
        std::vector<std::string> inputs;
        std::vector<std::string> generated_files;
        const std::string work_output(write_pos ? output_pos_chars.c_str() : output_nmea_chars.c_str());
        std::string rover_prefix = postprocess_work_path(work_output, ".rover");
        std::string base_prefix = postprocess_work_path(work_output, ".base");
        RinexConversionOutput rover_rinex{};
        RinexConversionOutput base_rinex{};

        progress.begin(0);
        bool rover_ok = convert_raw_to_rinex(
            rover_format_id,
            frequency_count,
            receiver_rx_chars.c_str(),
            rover_prefix,
            {},
            &rover_rinex,
            &error);
        generated_files.insert(
            generated_files.end(),
            rover_rinex.generated_files.begin(),
            rover_rinex.generated_files.end());
        if (!rover_ok || !rover_rinex.first_epoch.time) {
            if (strict_segment && rover_rinex.no_observations) {
                error = strict_segment_gap("rover");
            } else if (error.empty()) {
                error = "RTKLIB rover raw conversion produced no observations. Check receiver-rx.raw for ";
                error += rover_format_id == STRFMT_UBX ? "UBX RXM-RAWX" : "UM980 OBSVMB or OBSVMCMPB";
                error += " measurements. Position reports alone are not sufficient.";
            }
        } else {
            progress.begin(1);
            bool base_ok = convert_raw_to_rinex(
                STRFMT_RTCM3,
                frequency_count,
                correction_chars.c_str(),
                base_prefix,
                rover_rinex.first_epoch,
                &base_rinex,
                &error,
                strict_segment ? rover_rinex.first_epoch : gtime_t{},
                strict_segment ? rover_rinex.last_epoch : gtime_t{});
            generated_files.insert(
                generated_files.end(),
                base_rinex.generated_files.begin(),
                base_rinex.generated_files.end());

            const auto reference = strict_segment && base_ok ?
                read_rinex_reference(base_rinex.observation) : RinexReference::PRESENT;
            if (!base_ok || !base_rinex.first_epoch.time) {
                if (strict_segment && base_rinex.no_observations) error = strict_segment_gap("base");
                else if (error.empty()) error = "RTKLIB correction conversion produced no base observations";
            } else if (reference == RinexReference::MISSING) {
                error = strict_segment_gap("reference");
            } else if (reference == RinexReference::UNREADABLE) {
                error = "RTKLIB could not read the converted RINEX base observation header";
            } else if (strict_segment && rover_rinex.navigation.empty() && base_rinex.navigation.empty()) {
                error = strict_segment_gap("navigation");
            } else {
                inputs.push_back(rover_rinex.observation);
                inputs.push_back(base_rinex.observation);
                inputs.insert(inputs.end(), rover_rinex.navigation.begin(), rover_rinex.navigation.end());
                inputs.insert(inputs.end(), base_rinex.navigation.begin(), base_rinex.navigation.end());

                if (write_pos && !run_postpos_output(
                        inputs,
                        replay_preset,
                        frequency_count,
                        solution_type_id,
                        SOLF_LLH,
                        output_pos_chars.c_str(),
                        &error)) {
                    if (error.empty()) error = "RTKLIB POS postprocess failed";
                } else if (write_nmea && !run_postpos_output(
                        inputs,
                        replay_preset,
                        frequency_count,
                        solution_type_id,
                        SOLF_NMEA,
                        output_nmea_chars.c_str(),
                        &error)) {
                    if (error.empty()) error = "RTKLIB NMEA postprocess failed";
                }
            }
        }
        for (const auto &path : generated_files) std::remove(path.c_str());
    }

    if (error.empty()) return nullptr;
    return new_java_string(env, error.c_str());
} catch (...) {
    translate_native_exception(env);
    return nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_nativeRtklibStop(JNIEnv *env, jclass, jlong handle) try {
    if (env->ExceptionCheck()) return;
    EngineAccess access(handle);
    auto *engine = access.get();
    if (!engine) return;
    if (engine->server_started) {
        const char *cmds[3] = {nullptr, nullptr, nullptr};
        rtksvrstop(&engine->server, cmds);
        engine->server_started = false;
    }
    unregister_mock_provenance(engine);
    engine->latest.state = "STOPPED";
    engine->latest.mock_generation.clear();
    engine->latest.mock_rover_epoch.clear();
    engine->latest.mock_solution_utc.clear();
} catch (...) {
    translate_native_exception(env);
}

extern "C" JNIEXPORT void JNICALL
Java_org_rtkcollector_core_rtklib_RtklibNativeBridgeKt_nativeRtklibDestroy(JNIEnv *env, jclass, jlong handle) try {
    if (env->ExceptionCheck()) return;
    auto engine = take_engine(handle);
    if (!engine) return;
    std::lock_guard<std::mutex> lock(engine->mutex);
    engine->destroyed = true;
    release_rtklib_state(engine.get());
} catch (...) {
    translate_native_exception(env);
}
