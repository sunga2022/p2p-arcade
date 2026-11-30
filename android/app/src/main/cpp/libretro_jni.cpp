#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>
#include <cstdint>
#include <cstddef>
#include <cstdarg>
#include <cstring>
#include <string>
#include <vector>
#include <mutex>

#define LOG_TAG "LibretroJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// --- Minimal standard libretro ABI definitions ---
enum retro_pixel_format {
    RETRO_PIXEL_FORMAT_0RGB1555 = 0,
    RETRO_PIXEL_FORMAT_XRGB8888 = 1,
    RETRO_PIXEL_FORMAT_RGB565   = 2
};

#define RETRO_ENVIRONMENT_GET_CAN_DUPE          3
#define RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY  9
#define RETRO_ENVIRONMENT_SET_PIXEL_FORMAT     10
#define RETRO_ENVIRONMENT_GET_LOG_INTERFACE    27
#define RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY   31

#define RETRO_DEVICE_JOYPAD 1
#define RETRO_DEVICE_ID_JOYPAD_B      0
#define RETRO_DEVICE_ID_JOYPAD_Y      1
#define RETRO_DEVICE_ID_JOYPAD_SELECT 2
#define RETRO_DEVICE_ID_JOYPAD_START  3
#define RETRO_DEVICE_ID_JOYPAD_UP     4
#define RETRO_DEVICE_ID_JOYPAD_DOWN   5
#define RETRO_DEVICE_ID_JOYPAD_LEFT   6
#define RETRO_DEVICE_ID_JOYPAD_RIGHT  7
#define RETRO_DEVICE_ID_JOYPAD_A      8
#define RETRO_DEVICE_ID_JOYPAD_X      9
#define RETRO_DEVICE_ID_JOYPAD_L     10
#define RETRO_DEVICE_ID_JOYPAD_R     11

struct retro_game_info {
    const char *path;
    const void *data;
    size_t      size;
    const char *meta;
};

struct retro_game_geometry {
    unsigned base_width;
    unsigned base_height;
    unsigned max_width;
    unsigned max_height;
    float    aspect_ratio;
};

struct retro_system_timing {
    double fps;
    double sample_rate;
};

struct retro_system_av_info {
    struct retro_game_geometry geometry;
    struct retro_system_timing timing;
};

typedef void (*retro_log_printf_t)(int level, const char *fmt, ...);
struct retro_log_callback {
    retro_log_printf_t log;
};

typedef bool (*retro_environment_t)(unsigned cmd, void *data);
typedef void (*retro_video_refresh_t)(const void *data, unsigned width, unsigned height, size_t pitch);
typedef void (*retro_audio_sample_t)(int16_t left, int16_t right);
typedef size_t (*retro_audio_sample_batch_t)(const int16_t *data, size_t frames);
typedef void (*retro_input_poll_t)(void);
typedef int16_t (*retro_input_state_t)(unsigned port, unsigned device, unsigned index, unsigned id);

// Core function pointers
struct CoreApi {
    void *handle = nullptr;
    void (*init)(void) = nullptr;
    void (*deinit)(void) = nullptr;
    void (*reset)(void) = nullptr;
    void (*run)(void) = nullptr;
    size_t (*serialize_size)(void) = nullptr;
    bool (*serialize)(void *data, size_t size) = nullptr;
    bool (*unserialize)(const void *data, size_t size) = nullptr;
    bool (*load_game)(const struct retro_game_info *game) = nullptr;
    void (*unload_game)(void) = nullptr;
    void (*get_system_av_info)(struct retro_system_av_info *info) = nullptr;
    void (*set_environment)(retro_environment_t) = nullptr;
    void (*set_video_refresh)(retro_video_refresh_t) = nullptr;
    void (*set_audio_sample)(retro_audio_sample_t) = nullptr;
    void (*set_audio_sample_batch)(retro_audio_sample_batch_t) = nullptr;
    void (*set_input_poll)(retro_input_poll_t) = nullptr;
    void (*set_input_state)(retro_input_state_t) = nullptr;
};

static std::mutex g_core_mutex;
static CoreApi g_core;
static bool g_game_loaded = false;
static enum retro_pixel_format g_pixel_format = RETRO_PIXEL_FORMAT_RGB565;
static std::string g_system_dir;
static std::string g_save_dir;

static int g_input_mask[2] = {0, 0};
static bool g_suppress_audio = false;

static std::vector<uint32_t> g_video_buf;
static unsigned g_video_w = 0;
static unsigned g_video_h = 0;

static std::vector<int16_t> g_audio_buf;
static double g_sample_rate = 44100.0;
static double g_fps = 60.0;

// ArcadeInput bitmask constants matching ArcadeInput.kt
static constexpr int BIT_UP    = 1 << 0;
static constexpr int BIT_DOWN  = 1 << 1;
static constexpr int BIT_LEFT  = 1 << 2;
static constexpr int BIT_RIGHT = 1 << 3;
static constexpr int BIT_A     = 1 << 4;
static constexpr int BIT_B     = 1 << 5;
static constexpr int BIT_C     = 1 << 6;
static constexpr int BIT_D     = 1 << 7;
static constexpr int BIT_COIN  = 1 << 8;
static constexpr int BIT_START = 1 << 9;
static constexpr int BIT_E     = 1 << 10;
static constexpr int BIT_F     = 1 << 11;

static void retro_log_cb(int level, const char *fmt, ...) {
    va_list args;
    va_start(args, fmt);
    __android_log_vprint(level >= 3 ? ANDROID_LOG_ERROR : ANDROID_LOG_INFO, "FBNeoCore", fmt, args);
    va_end(args);
}

static bool cb_environment(unsigned cmd, void *data) {
    switch (cmd) {
        case RETRO_ENVIRONMENT_GET_CAN_DUPE:
            if (data) *(bool *)data = true;
            return true;
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
            if (data) {
                g_pixel_format = *(enum retro_pixel_format *)data;
                return true;
            }
            return false;
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
            if (data) *(const char **)data = g_system_dir.c_str();
            return true;
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
            if (data) *(const char **)data = g_save_dir.c_str();
            return true;
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
            if (data) ((struct retro_log_callback *)data)->log = retro_log_cb;
            return true;
        default:
            return false;
    }
}

static void cb_video_refresh(const void *data, unsigned width, unsigned height, size_t pitch) {
    if (!data || width == 0 || height == 0) return;

    g_video_w = width;
    g_video_h = height;
    g_video_buf.resize(static_cast<size_t>(width) * height);

    const auto *src_bytes = static_cast<const uint8_t *>(data);
    for (unsigned y = 0; y < height; ++y) {
        uint32_t *dst_row = &g_video_buf[static_cast<size_t>(y) * width];
        if (g_pixel_format == RETRO_PIXEL_FORMAT_XRGB8888) {
            const auto *src_row = reinterpret_cast<const uint32_t *>(src_bytes + y * pitch);
            for (unsigned x = 0; x < width; ++x) {
                dst_row[x] = 0xFF000000u | (src_row[x] & 0x00FFFFFFu);
            }
        } else if (g_pixel_format == RETRO_PIXEL_FORMAT_RGB565) {
            const auto *src_row = reinterpret_cast<const uint16_t *>(src_bytes + y * pitch);
            for (unsigned x = 0; x < width; ++x) {
                uint16_t p = src_row[x];
                uint32_t r = ((p >> 11) & 0x1Fu) * 255u / 31u;
                uint32_t g = ((p >> 5) & 0x3Fu) * 255u / 63u;
                uint32_t b = (p & 0x1Fu) * 255u / 31u;
                dst_row[x] = 0xFF000000u | (r << 16) | (g << 8) | b;
            }
        } else { // 0RGB1555
            const auto *src_row = reinterpret_cast<const uint16_t *>(src_bytes + y * pitch);
            for (unsigned x = 0; x < width; ++x) {
                uint16_t p = src_row[x];
                uint32_t r = ((p >> 10) & 0x1Fu) * 255u / 31u;
                uint32_t g = ((p >> 5) & 0x1Fu) * 255u / 31u;
                uint32_t b = (p & 0x1Fu) * 255u / 31u;
                dst_row[x] = 0xFF000000u | (r << 16) | (g << 8) | b;
            }
        }
    }
}

static void cb_audio_sample(int16_t left, int16_t right) {
    if (g_suppress_audio) return;
    if (g_audio_buf.size() < 16384) {
        g_audio_buf.push_back(left);
        g_audio_buf.push_back(right);
    }
}

static size_t cb_audio_sample_batch(const int16_t *data, size_t frames) {
    if (g_suppress_audio || !data || frames == 0) return frames;
    size_t samples = frames * 2;
    if (g_audio_buf.size() + samples <= 32768) {
        g_audio_buf.insert(g_audio_buf.end(), data, data + samples);
    }
    return frames;
}

static void cb_input_poll(void) {}

static int16_t cb_input_state(unsigned port, unsigned device, unsigned /*index*/, unsigned id) {
    if (port > 1 || device != RETRO_DEVICE_JOYPAD) return 0;
    int mask = g_input_mask[port];
    switch (id) {
        case RETRO_DEVICE_ID_JOYPAD_UP:     return (mask & BIT_UP)    ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_DOWN:   return (mask & BIT_DOWN)  ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_LEFT:   return (mask & BIT_LEFT)  ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_RIGHT:  return (mask & BIT_RIGHT) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_B:      return (mask & BIT_A)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_A:      return (mask & BIT_B)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_Y:      return (mask & BIT_C)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_X:      return (mask & BIT_D)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_L:      return (mask & BIT_E)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_R:      return (mask & BIT_F)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_SELECT: return (mask & BIT_COIN)  ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_START:  return (mask & BIT_START) ? 1 : 0;
        default: return 0;
    }
}

static void unload_internal() {
    if (g_game_loaded && g_core.unload_game) {
        g_core.unload_game();
        g_game_loaded = false;
    }
    if (g_core.deinit) {
        g_core.deinit();
    }
    if (g_core.handle) {
        dlclose(g_core.handle);
    }
    g_core = CoreApi{};
    g_video_buf.clear();
    g_audio_buf.clear();
    g_video_w = 0;
    g_video_h = 0;
}

#define LOAD_SYM(field, name) \
    g_core.field = reinterpret_cast<decltype(g_core.field)>(dlsym(g_core.handle, name)); \
    if (!g_core.field) { LOGE("Missing symbol %s", name); unload_internal(); return JNI_FALSE; }

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeLoadCore(
        JNIEnv *env, jobject /*thiz*/, jstring jCorePath, jstring jSystemDir, jstring jSaveDir) {
    std::lock_guard<std::mutex> lock(g_core_mutex);
    unload_internal();

    const char *corePath = env->GetStringUTFChars(jCorePath, nullptr);
    const char *sysDir = env->GetStringUTFChars(jSystemDir, nullptr);
    const char *savDir = env->GetStringUTFChars(jSaveDir, nullptr);
    g_system_dir = sysDir ? sysDir : "";
    g_save_dir = savDir ? savDir : "";

    LOGI("Opening libretro core: %s", corePath);
    g_core.handle = dlopen(corePath, RTLD_LAZY);
    env->ReleaseStringUTFChars(jCorePath, corePath);
    env->ReleaseStringUTFChars(jSystemDir, sysDir);
    env->ReleaseStringUTFChars(jSaveDir, savDir);

    if (!g_core.handle) {
        LOGE("dlopen failed: %s", dlerror());
        return JNI_FALSE;
    }

    LOAD_SYM(init, "retro_init");
    LOAD_SYM(deinit, "retro_deinit");
    LOAD_SYM(reset, "retro_reset");
    LOAD_SYM(run, "retro_run");
    LOAD_SYM(serialize_size, "retro_serialize_size");
    LOAD_SYM(serialize, "retro_serialize");
    LOAD_SYM(unserialize, "retro_unserialize");
    LOAD_SYM(load_game, "retro_load_game");
    LOAD_SYM(unload_game, "retro_unload_game");
    LOAD_SYM(get_system_av_info, "retro_get_system_av_info");
    LOAD_SYM(set_environment, "retro_set_environment");
    LOAD_SYM(set_video_refresh, "retro_set_video_refresh");
    LOAD_SYM(set_audio_sample, "retro_set_audio_sample");
    LOAD_SYM(set_audio_sample_batch, "retro_set_audio_sample_batch");
    LOAD_SYM(set_input_poll, "retro_set_input_poll");
    LOAD_SYM(set_input_state, "retro_set_input_state");

    g_core.set_environment(cb_environment);
    g_core.set_video_refresh(cb_video_refresh);
    g_core.set_audio_sample(cb_audio_sample);
    g_core.set_audio_sample_batch(cb_audio_sample_batch);
    g_core.set_input_poll(cb_input_poll);
    g_core.set_input_state(cb_input_state);
    g_core.init();

    LOGI("Libretro core initialized successfully");
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeLoadGame(
        JNIEnv *env, jobject /*thiz*/, jstring jRomPath) {
    std::lock_guard<std::mutex> lock(g_core_mutex);
    if (!g_core.handle || !g_core.load_game) return JNI_FALSE;

    const char *romPath = env->GetStringUTFChars(jRomPath, nullptr);
    struct retro_game_info info{};
    info.path = romPath;
    info.data = nullptr;
    info.size = 0;
    info.meta = nullptr;

    bool ok = g_core.load_game(&info);
    env->ReleaseStringUTFChars(jRomPath, romPath);

    if (ok) {
        g_game_loaded = true;
        struct retro_system_av_info av{};
        g_core.get_system_av_info(&av);
        g_sample_rate = av.timing.sample_rate > 8000.0 ? av.timing.sample_rate : 44100.0;
        g_fps = av.timing.fps > 10.0 ? av.timing.fps : 60.0;
        LOGI("Loaded ROM: %ux%u @ %.2f fps, audio %.0f Hz",
             av.geometry.base_width, av.geometry.base_height, g_fps, g_sample_rate);
    } else {
        LOGE("retro_load_game returned false");
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeRunFrame(
        JNIEnv * /*env*/, jobject /*thiz*/, jint p1Mask, jint p2Mask, jboolean suppressAudio) {
    std::lock_guard<std::mutex> lock(g_core_mutex);
    if (!g_game_loaded || !g_core.run) return;
    g_input_mask[0] = p1Mask;
    g_input_mask[1] = p2Mask;
    g_suppress_audio = (suppressAudio == JNI_TRUE);
    g_core.run();
    g_suppress_audio = false;
}

JNIEXPORT jint JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeGetVideoWidth(JNIEnv *, jobject) {
    return static_cast<jint>(g_video_w);
}

JNIEXPORT jint JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeGetVideoHeight(JNIEnv *, jobject) {
    return static_cast<jint>(g_video_h);
}

JNIEXPORT jdouble JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeGetSampleRate(JNIEnv *, jobject) {
    return g_sample_rate;
}

JNIEXPORT jint JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeCopyVideoBuffer(
        JNIEnv *env, jobject /*thiz*/, jintArray dstArray) {
    std::lock_guard<std::mutex> lock(g_core_mutex);
    if (g_video_buf.empty()) return 0;
    jsize dstLen = env->GetArrayLength(dstArray);
    jsize count = static_cast<jsize>(g_video_buf.size());
    if (count > dstLen) count = dstLen;
    env->SetIntArrayRegion(dstArray, 0, count, reinterpret_cast<const jint *>(g_video_buf.data()));
    return count;
}

JNIEXPORT jint JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeDrainAudio(
        JNIEnv *env, jobject /*thiz*/, jshortArray dstArray) {
    std::lock_guard<std::mutex> lock(g_core_mutex);
    if (g_audio_buf.empty()) return 0;
    jsize dstLen = env->GetArrayLength(dstArray);
    jsize count = static_cast<jsize>(g_audio_buf.size());
    if (count > dstLen) count = dstLen;
    env->SetShortArrayRegion(dstArray, 0, count, g_audio_buf.data());
    g_audio_buf.erase(g_audio_buf.begin(), g_audio_buf.begin() + count);
    return count;
}

JNIEXPORT jbyteArray JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeSaveState(JNIEnv *env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_core_mutex);
    if (!g_game_loaded || !g_core.serialize_size || !g_core.serialize) return nullptr;
    size_t sz = g_core.serialize_size();
    if (sz == 0) return nullptr;
    std::vector<uint8_t> buf(sz);
    if (!g_core.serialize(buf.data(), sz)) return nullptr;
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(sz));
    if (arr) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(sz), reinterpret_cast<const jbyte *>(buf.data()));
    }
    return arr;
}

JNIEXPORT jboolean JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeLoadState(
        JNIEnv *env, jobject /*thiz*/, jbyteArray jState) {
    std::lock_guard<std::mutex> lock(g_core_mutex);
    if (!g_game_loaded || !g_core.unserialize || !jState) return JNI_FALSE;
    jsize sz = env->GetArrayLength(jState);
    if (sz <= 0) return JNI_FALSE;
    std::vector<uint8_t> buf(static_cast<size_t>(sz));
    env->GetByteArrayRegion(jState, 0, sz, reinterpret_cast<jbyte *>(buf.data()));
    bool ok = g_core.unserialize(buf.data(), static_cast<size_t>(sz));
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeReset(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_core_mutex);
    if (g_game_loaded && g_core.reset) g_core.reset();
}

JNIEXPORT void JNICALL
Java_com_p2parcade_app_emu_LibretroBridge_nativeUnload(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_core_mutex);
    unload_internal();
}

} // extern "C"
