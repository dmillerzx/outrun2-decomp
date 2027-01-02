#include <android/log.h>
#include <SDL.h>
#include <SDL_vulkan.h>
#include <algorithm>
#include <atomic>
#include <cctype>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <string>
#include <vector>
#include <memory>
#include <chrono>
#include <mutex>
#include <thread>
#include <unistd.h>
#include <pthread.h>
#include <dirent.h>

#include "runtime/game_host.hpp"
#include "platform/pc_input_devices.hpp"
#include "platform/pc_network.hpp"
#include "platform/pc_scene_renderer.hpp"
#include "platform/native_runtime.hpp"
#include "platform/retail_asset_store.hpp"
#include "setup_display.hpp"
#include "pack_http.hpp"
#include "controls_config.hpp"
#include "system/exe_image.hpp"
#include "system/files.hpp"
#include "system/network_bsd.hpp"
#include "system/setup_screen.hpp"
#include "enhancements/cd_switcher.hpp"
#include "enhancements/gpu_backend.hpp"
#include "enhancements/frame_rate.hpp"
#include "enhancements/music_wav.hpp"
#include "enhancements/texture_packs.hpp"
#include "enhancements/tweaks.hpp"
#include "enhancements/vibration.hpp"
#include "enhancements/video.hpp"
#include "enhancements/pad_layout.hpp"
#include "platform/music_stream.hpp"
#include <sys/system_properties.h>
#include "audio.hpp"
#include "renderer.hpp"
#include "render/vulkan/vk_api.hpp"
#include "render/vulkan/vk_context.hpp"
#include "render/vulkan/vk_d3d9.hpp"
#include <jni.h>
#include <SDL_haptic.h>
#include <SDL_system.h>

#define LOG_TAG "OutRun2006-Android"

namespace rt = outrun::runtime;

namespace {

static std::mutex g_log_mutex;
static std::FILE* g_log_file = nullptr;
static std::string g_log_path;

static void write_log_line(int prio, const char* tag, const char* fmt, ...) {
    char buf[2048];
    va_list args;
    va_start(args, fmt);
    std::vsnprintf(buf, sizeof(buf), fmt, args);
    va_end(args);
    __android_log_print(prio, tag, "%s", buf);
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_file) {
        std::fprintf(g_log_file, "[%s] %s\n", tag, buf);
        std::fflush(g_log_file);
    }
}

#define LOGI(...) write_log_line(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) write_log_line(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static void open_persistent_log(const std::string& ext_dir) {
    if (ext_dir.empty()) {
        return;
    }
    outrun::platform::make_directory(ext_dir);
    std::lock_guard<std::mutex> lock(g_log_mutex);
    g_log_path = ext_dir + "/outrun2006.log";
    if (!g_log_file) {
        g_log_file = std::fopen(g_log_path.c_str(), "wb");
    }
}

static std::string g_controls_path;
static std::string g_options_path;
static std::string g_active_pad_name;
static std::mutex g_controls_mutex;
static std::mutex g_options_mutex;
static std::atomic<bool> g_controls_reload{false};
static std::atomic<int> g_current_aa{int(outrun::enhancements::Antialiasing::Off)};
static std::atomic<int> g_pending_aa{-1};

static std::string resolve_options_path() {
    const auto& p = outrun::enhancements::tweaks_options_path();
    if (!p.empty()) return p;
    std::lock_guard<std::mutex> lock(g_options_mutex);
    return g_options_path;
}

static void persist_option(const char* key, const std::string& value) {
    const std::string path = resolve_options_path();
    if (path.empty()) return;
    std::lock_guard<std::mutex> lock(g_options_mutex);
    outrun::enhancements::write_options(path, {{key, value}});
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeGetControlsPath(JNIEnv* env, jclass) {
    std::lock_guard<std::mutex> lock(g_controls_mutex);
    return env->NewStringUTF(g_controls_path.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeGetActivePadName(JNIEnv* env, jclass) {
    std::lock_guard<std::mutex> lock(g_controls_mutex);
    return env->NewStringUTF(g_active_pad_name.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeReloadControls(JNIEnv*, jclass) {
    g_controls_reload.store(true, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeRadioSkip(JNIEnv*, jclass, jint delta) {
    outrun::enhancements::cd_switcher_request_step(static_cast<int>(delta));
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeSetGyroSteer(JNIEnv*, jclass, jfloat steer) {
    outrun::enhancements::set_gyro_steering_axis(static_cast<float>(steer));
}

extern "C" JNIEXPORT jintArray JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeGetWave3Config(JNIEnv* env, jclass) {
    jint vals[10];
    vals[0] = static_cast<jint>(outrun::enhancements::tweak_dynamic_camera());
    vals[1] = outrun::enhancements::tweak_on(outrun::enhancements::Tweak::Vibration) ? 1 : 0;
    vals[2] = static_cast<jint>(outrun::enhancements::tweak_vibration_strength());
    vals[3] = static_cast<jint>(outrun::enhancements::tweak_haptic_gear());
    vals[4] = static_cast<jint>(outrun::enhancements::tweak_haptic_drift());
    vals[5] = static_cast<jint>(outrun::enhancements::tweak_haptic_impact());
    vals[6] = static_cast<jint>(outrun::enhancements::tweak_haptic_surface());
    vals[7] = outrun::enhancements::tweak_gyro_steering() ? 1 : 0;
    vals[8] = static_cast<jint>(outrun::enhancements::tweak_gyro_deadzone());
    vals[9] = static_cast<jint>(outrun::enhancements::tweak_gyro_sensitivity());
    jintArray out = env->NewIntArray(10);
    if (out) {
        env->SetIntArrayRegion(out, 0, 10, vals);
    }
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeSetDynamicCamera(JNIEnv*, jclass, jint mode) {
    const unsigned m = (mode >= 0 && mode <= 2) ? static_cast<unsigned>(mode) : 0u;
    outrun::enhancements::set_tweak_dynamic_camera(m);
    const auto& path = outrun::enhancements::tweaks_options_path();
    if (!path.empty()) {
        outrun::enhancements::write_options(path, {{"dynamic_camera", outrun::enhancements::dynamic_camera_key(m)}});
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeSetHaptics(JNIEnv*, jclass, jboolean masterOn, jint masterPct,
                                                     jint gearPct, jint driftPct, jint impactPct, jint surfacePct) {
    const bool on = (masterOn == JNI_TRUE);
    const unsigned master = static_cast<unsigned>(std::clamp<int>(masterPct, 0, 100));
    const unsigned gear = static_cast<unsigned>(std::clamp<int>(gearPct, 0, 100));
    const unsigned drift = static_cast<unsigned>(std::clamp<int>(driftPct, 0, 100));
    const unsigned impact = static_cast<unsigned>(std::clamp<int>(impactPct, 0, 100));
    const unsigned surface = static_cast<unsigned>(std::clamp<int>(surfacePct, 0, 100));
    if (!on) {
        outrun::enhancements::vibration_stop();
    }
    outrun::enhancements::set_tweak(outrun::enhancements::Tweak::Vibration, on);
    outrun::enhancements::set_tweak_vibration_strength(master);
    outrun::enhancements::set_tweak_haptic_gear(gear);
    outrun::enhancements::set_tweak_haptic_drift(drift);
    outrun::enhancements::set_tweak_haptic_impact(impact);
    outrun::enhancements::set_tweak_haptic_surface(surface);
    const auto& path = outrun::enhancements::tweaks_options_path();
    if (!path.empty()) {
        outrun::enhancements::write_options(path, {
            {"vibration", on ? "1" : "0"},
            {"vibration_strength", std::to_string(master)},
            {"haptic_gear", std::to_string(gear)},
            {"haptic_drift", std::to_string(drift)},
            {"haptic_impact", std::to_string(impact)},
            {"haptic_surface", std::to_string(surface)},
        });
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeSetGyroConfig(JNIEnv*, jclass, jboolean enabled,
                                                        jint deadzoneDeg, jint sensitivity) {
    const bool on = (enabled == JNI_TRUE);
    const unsigned dz = static_cast<unsigned>(std::clamp<int>(deadzoneDeg, 0, 20));
    const unsigned sens = static_cast<unsigned>(std::clamp<int>(sensitivity, 10, 100));
    outrun::enhancements::set_tweak_gyro_steering(on);
    outrun::enhancements::set_tweak_gyro_deadzone(dz);
    outrun::enhancements::set_tweak_gyro_sensitivity(sens);
    const auto& path = outrun::enhancements::tweaks_options_path();
    if (!path.empty()) {
        outrun::enhancements::write_options(path, {
            {"gyro_steering", on ? "1" : "0"},
            {"gyro_deadzone", std::to_string(dz)},
            {"gyro_sensitivity", std::to_string(sens)},
        });
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeGetAntialiasingKey(JNIEnv* env, jclass) {
    const auto aa = static_cast<outrun::enhancements::Antialiasing>(
        g_current_aa.load(std::memory_order_acquire));
    return env->NewStringUTF(outrun::enhancements::antialiasing_key(aa));
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeSetAntialiasingKey(JNIEnv* env, jclass, jstring jkey) {
    std::string key = "off";
    if (jkey) {
        const char* utf = env->GetStringUTFChars(jkey, nullptr);
        if (utf) {
            key = utf;
            env->ReleaseStringUTFChars(jkey, utf);
        }
    }
    outrun::enhancements::Antialiasing aa = outrun::enhancements::Antialiasing::Off;
    if (!outrun::enhancements::parse_antialiasing(key, aa)) {
        aa = outrun::enhancements::Antialiasing::Off;
    }
    const char* canonical = outrun::enhancements::antialiasing_key(aa);
    g_current_aa.store(static_cast<int>(aa), std::memory_order_release);
    g_pending_aa.store(static_cast<int>(aa), std::memory_order_release);
    persist_option("antialiasing", canonical);
    LOGI("[vk-video] Android UI set antialiasing=%s (pending live apply)", canonical);
    return env->NewStringUTF(canonical);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeGetArcadeConfig(JNIEnv* env, jclass) {
    jint vals[3];
    vals[0] = outrun::enhancements::tweak_on(outrun::enhancements::Tweak::SteeringCurveBypass) ? 1 : 0;
    vals[1] = outrun::enhancements::tweak_on(outrun::enhancements::Tweak::ArcadeHud) ? 1 : 0;
    vals[2] = outrun::enhancements::arcade_hud_available() ? 1 : 0;
    jintArray out = env->NewIntArray(3);
    if (out) {
        env->SetIntArrayRegion(out, 0, 3, vals);
    }
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeSetSteeringCurveBypass(JNIEnv*, jclass, jboolean enabled) {
    const bool on = (enabled == JNI_TRUE);
    outrun::enhancements::set_tweak(outrun::enhancements::Tweak::SteeringCurveBypass, on);
    persist_option("steering_curve_bypass", on ? "1" : "0");
    LOGI("[input] Android UI set steering_curve_bypass=%d (live)", int(on));
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeSetArcadeHud(JNIEnv*, jclass, jboolean enabled) {
    const bool on = (enabled == JNI_TRUE);
    outrun::enhancements::set_tweak(outrun::enhancements::Tweak::ArcadeHud, on);
    persist_option("arcade_hud", on ? "1" : "0");
    LOGI("[hud] Android UI set arcade_hud=%d (available=%d, live)", int(on), int(outrun::enhancements::arcade_hud_available()));
}

static void android_show_now_playing_toast(const std::string& label) {
    JNIEnv* env = reinterpret_cast<JNIEnv*>(SDL_AndroidGetJNIEnv());
    jobject activity = reinterpret_cast<jobject>(SDL_AndroidGetActivity());
    if (!env || !activity) return;
    jclass cls = env->GetObjectClass(activity);
    jmethodID mid = cls ? env->GetStaticMethodID(cls, "showNowPlayingToast", "(Ljava/lang/String;)V") : nullptr;
    if (mid) {
        jstring jlabel = env->NewStringUTF(label.c_str());
        env->CallStaticVoidMethod(cls, mid, jlabel);
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (jlabel) env->DeleteLocalRef(jlabel);
    }
    if (cls) env->DeleteLocalRef(cls);
    env->DeleteLocalRef(activity);
}

static void android_sync_gyro_from_options() {
    JNIEnv* env = reinterpret_cast<JNIEnv*>(SDL_AndroidGetJNIEnv());
    jobject activity = reinterpret_cast<jobject>(SDL_AndroidGetActivity());
    if (!env || !activity) return;
    jclass cls = env->GetObjectClass(activity);
    jmethodID mid = cls ? env->GetStaticMethodID(cls, "syncGyroFromOptions", "(ZII)V") : nullptr;
    if (mid) {
        const jboolean en = outrun::enhancements::tweak_gyro_steering() ? JNI_TRUE : JNI_FALSE;
        const jint dz = static_cast<jint>(outrun::enhancements::tweak_gyro_deadzone());
        const jint sens = static_cast<jint>(outrun::enhancements::tweak_gyro_sensitivity());
        env->CallStaticVoidMethod(cls, mid, en, dz, sens);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    if (cls) env->DeleteLocalRef(cls);
    env->DeleteLocalRef(activity);
}

static SDL_GameController* s_active_controller = nullptr;
static SDL_Haptic* s_active_haptic = nullptr;

static void trigger_android_haptics(float left_motor, float right_motor, bool force_stop = false) {
    static bool s_haptics_active = false;
    const float max_intensity = std::max(left_motor, right_motor);
    const bool want_active = (max_intensity > 0.01f) && !force_stop;
    if (!want_active && !s_haptics_active && !force_stop) {
        return;
    }
    s_haptics_active = want_active;

    const Uint16 left_u16 = want_active ? static_cast<Uint16>(std::clamp(int(left_motor * 65535.0f), 0, 65535)) : 0;
    const Uint16 right_u16 = want_active ? static_cast<Uint16>(std::clamp(int(right_motor * 65535.0f), 0, 65535)) : 0;

    if (s_active_controller) {
        SDL_GameControllerRumble(s_active_controller, left_u16, right_u16, want_active ? 50 : 0);
    }
    if (s_active_haptic) {
        if (want_active) {
            SDL_HapticRumblePlay(s_active_haptic, max_intensity, 50);
        } else {
            SDL_HapticRumbleStop(s_active_haptic);
        }
    }

    // Direct JNI actuation to SDLControllerManager
    JNIEnv* env = reinterpret_cast<JNIEnv*>(SDL_AndroidGetJNIEnv());
    if (env) {
        static jclass s_mgr_class = nullptr;
        static jmethodID s_haptic_run_mid = nullptr;
        static jmethodID s_haptic_stop_mid = nullptr;
        if (!s_mgr_class) {
            jclass local = env->FindClass("org/libsdl/app/SDLControllerManager");
            if (local) {
                s_mgr_class = reinterpret_cast<jclass>(env->NewGlobalRef(local));
                env->DeleteLocalRef(local);
                s_haptic_run_mid = env->GetStaticMethodID(s_mgr_class, "hapticRun", "(IFI)V");
                s_haptic_stop_mid = env->GetStaticMethodID(s_mgr_class, "hapticStop", "(I)V");
            }
        }
        if (s_mgr_class) {
            if (want_active && s_haptic_run_mid) {
                env->CallStaticVoidMethod(s_mgr_class, s_haptic_run_mid, 999999, max_intensity, 50);
            } else if (s_haptic_stop_mid) {
                env->CallStaticVoidMethod(s_mgr_class, s_haptic_stop_mid, 999999);
            }
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
    }

    static int s_log_haptic_interval = 0;
    if (want_active && max_intensity > 0.05f && ++s_log_haptic_interval % 60 == 1) {
        LOGI("Haptic vibration active: L=%.2f R=%.2f max=%.2f", left_motor, right_motor, max_intensity);
    }
}

static int s_pfd[2];
static pthread_t s_log_thr;
static void* log_thread_func(void*) {
    ssize_t rdsz;
    char buf[2048];
    while ((rdsz = read(s_pfd[0], buf, sizeof(buf) - 1)) > 0) {
        if (buf[rdsz - 1] == '\n') --rdsz;
        buf[rdsz] = 0;
        __android_log_print(ANDROID_LOG_INFO, "OutRun2006-Decomp", "%s", buf);
        std::lock_guard<std::mutex> lock(g_log_mutex);
        if (g_log_file) {
            std::fprintf(g_log_file, "[OutRun2006-Decomp] %s\n", buf);
            std::fflush(g_log_file);
        }
    }
    return nullptr;
}

static void redirect_stdout_to_logcat() {
    setvbuf(stdout, nullptr, _IONBF, 0);
    setvbuf(stderr, nullptr, _IONBF, 0);
    if (pipe(s_pfd) == 0) {
        dup2(s_pfd[1], 1);
        dup2(s_pfd[1], 2);
        pthread_create(&s_log_thr, nullptr, log_thread_func, nullptr);
        pthread_detach(s_log_thr);
    }
}

class AndroidPresenter final : public rt::Presenter {
public:
    explicit AndroidPresenter(outrun::ps5_runtime::Ps5Renderer& r, rt::GameHost& host, outrun::platform::NativeRuntimeContext& context)
        : r_(r), host_(host), context_(context) {}
    bool set_start_loading_scene(std::uint32_t scene) override { return outrun::ps5_runtime::ps5_renderer_set_start_loading_scene(r_, scene); }
    bool set_start_loading_visible(bool v) override { return outrun::ps5_runtime::ps5_renderer_set_start_loading_visible(r_, v); }
    bool set_frontend_visible(bool v) override { return outrun::ps5_runtime::ps5_renderer_set_frontend_visible(r_, v); }
    bool set_frontend_glyphs(const std::vector<outrun::platform::FrontendGlyph>& g) override { return outrun::ps5_runtime::ps5_renderer_set_frontend_glyphs(r_, g); }
    bool set_frontend_images(const std::vector<outrun::platform::FrontendListImage>& i) override { return outrun::ps5_runtime::ps5_renderer_set_frontend_images(r_, i); }
    bool set_frontend_icons(const std::vector<outrun::platform::FrontendWindowIcon>& i) override { return outrun::ps5_runtime::ps5_renderer_set_frontend_icons(r_, i); }
    bool set_frontend_token(std::uint32_t t) override { return outrun::ps5_runtime::ps5_renderer_set_frontend_token(r_, t); }
    bool set_frontend_overlay(std::uint32_t t, float f) override { return outrun::ps5_runtime::ps5_renderer_set_frontend_overlay(r_, t, f); }
    bool set_frontend_game_backdrop(bool v) override { return outrun::ps5_runtime::ps5_renderer_set_frontend_game_backdrop(r_, v); }
    bool set_movie_frame(const std::uint8_t* rgba, std::uint32_t w, std::uint32_t h) override { return outrun::ps5_runtime::ps5_renderer_set_movie_frame(r_, rgba, w, h); }
    bool set_pc_scene(std::function<void()> scene) override { return outrun::ps5_runtime::ps5_renderer_set_pc_scene(r_, std::move(scene)); }
    bool draw() override {
        if (g_android_paused_.load(std::memory_order_acquire) ||
            !g_android_surface_ready_.load(std::memory_order_acquire)) {
            return true;
        }
        const int pending_aa = g_pending_aa.exchange(-1, std::memory_order_acq_rel);
        if (pending_aa >= 0) {
            if (auto* vb = outrun::enhancements::video_backend()) {
                auto next = vb->current();
                next.antialiasing = static_cast<outrun::enhancements::Antialiasing>(pending_aa);
                vb->apply(next);
                const auto applied = vb->current().antialiasing;
                g_current_aa.store(static_cast<int>(applied), std::memory_order_release);
                LOGI("[vk-video] Live applied antialiasing=%s", outrun::enhancements::antialiasing_key(applied));
            }
        }
        host_.widescreen = outrun::ps5_runtime::g_widescreen;
        // Enforce 60.0 Hz frame pacing (16.666 ms per frame) to prevent game logic fast-forward
        using clock = std::chrono::steady_clock;
        static auto target_time = clock::now();
        const auto now = clock::now();
        if (now < target_time) {
            std::this_thread::sleep_for(target_time - now);
        }
        // Pace slightly ahead of 60 Hz (16.0 ms) so VK_PRESENT_MODE_FIFO_KHR vsync
        // locks cleanly at 60.0 FPS without sleep jitter stealing GPU/acquire margin.
        target_time = std::max(clock::now(), target_time + std::chrono::nanoseconds(16000000));

        if (g_android_paused_.load(std::memory_order_acquire) ||
            !g_android_surface_ready_.load(std::memory_order_acquire)) {
            return true;
        }

        auto result = outrun::ps5_runtime::ps5_renderer_draw(r_);
        if (!result) {
            const auto err = outrun::ps5_runtime::ps5_renderer_pc_error(r_);
            if (++draw_count_ % 120 == 0) {
                LOGI("[Presenter::draw] transient surface/swapchain unavailable (%s); maintaining host simulation", err.c_str());
            }
            // On mobile Android, sleep/wake and shade transitions destroy ANativeWindow.
            // Never return false to game_host, which permanently latches render_failed=true.
            return true;
        }
        if (++draw_count_ % 120 == 0) {
            const auto stats = outrun::ps5_runtime::ps5_renderer_stats(r_);
            const auto& start = context_.start_mode;
            LOGI("[Presenter::draw] res=%d frame=%u stats: f=%u l=%u fe=%u | mode=%u start_act=%d stage=%u own_stg=%u miss=0x%x own_miss=0x%x fault=0x%x ('%s') waits=%u",
                 int(result), draw_count_, stats.frames, stats.loading_frames,
                 stats.frontend_frames,
                 context_.mode_state.current,
                 int(start.active),
                 start.stage,
                 start.scene_owner_stage,
                 start.last_missing_service,
                 start.scene_owner_missing_service,
                 start.scene_owner_fault,
                 start.scene_owner_fault_reason.c_str(),
                 start.gate_waits);
        }

        return true;
    }
    bool frontend_animation_complete() const override { return outrun::ps5_runtime::ps5_renderer_stats(r_).frontend_animation_complete; }
    void scene_to_frame() override { outrun::ps5_runtime::ps5_renderer_scene_to_frame(r_); }
    void cycle_pc_diagnostic() override {}
    void disable_pc_specialised_shaders() override {}
    static std::atomic<bool> g_android_paused_;
    static std::atomic<bool> g_android_surface_ready_;
    static std::atomic<bool> g_android_quit_;
private:
    outrun::ps5_runtime::Ps5Renderer& r_;
    [[maybe_unused]] rt::GameHost& host_;
    outrun::platform::NativeRuntimeContext& context_;
    unsigned draw_count_{0};
};
std::atomic<bool> AndroidPresenter::g_android_paused_{false};
std::atomic<bool> AndroidPresenter::g_android_surface_ready_{true};
std::atomic<bool> AndroidPresenter::g_android_quit_{false};

class AndroidAudioOutput final : public rt::AudioOutput {
public:
    bool open(std::string& e) override {
        std::lock_guard<std::mutex> lock(mutex_);
        const bool start_paused = AndroidPresenter::g_android_paused_.load(std::memory_order_acquire) ||
                                  !AndroidPresenter::g_android_surface_ready_.load(std::memory_order_acquire);
        paused_.store(start_paused, std::memory_order_release);
        if (!audio_.open(e)) return false;
        if (start_paused) audio_.pause(true);
        return true;
    }
    bool submit(const std::vector<std::int16_t>& pcm, std::string& e) override {
        std::lock_guard<std::mutex> lock(mutex_);
        if (paused_.load(std::memory_order_acquire)) return true;
        return audio_.submit(pcm, e);
    }
    void pause(bool paused) {
        std::lock_guard<std::mutex> lock(mutex_);
        paused_.store(paused, std::memory_order_release);
        audio_.pause(paused);
    }
    void close() override {
        std::lock_guard<std::mutex> lock(mutex_);
        paused_.store(true, std::memory_order_release);
        audio_.close();
    }
    std::uint64_t submitted_frames() const override {
        std::lock_guard<std::mutex> lock(mutex_);
        return audio_.submitted_frames();
    }
    std::size_t queued_frames() const override {
        std::lock_guard<std::mutex> lock(mutex_);
        return audio_.queued_frames();
    }
private:
    mutable std::mutex mutex_;
    outrun::ps5_runtime::Ps5Audio audio_;
    std::atomic<bool> paused_{false};
};

static std::mutex g_lifecycle_mutex;
static outrun::ps5_runtime::Ps5Renderer* g_active_renderer = nullptr;
static AndroidAudioOutput* g_active_audio = nullptr;

static bool android_file_exists(const std::string& path) {
    std::FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) {
        return false;
    }
    std::fclose(f);
    return true;
}

static bool directory_has_exe(const std::string& dir) {
    for (const auto& name : outrun::platform::directory_names(dir)) {
        if (name.size() >= 4) {
            std::string tail = name.substr(name.size() - 4);
            for (char& c : tail) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
            if (tail == ".exe") {
                return true;
            }
        }
    }
    return false;
}

static std::string read_saved_game_path(const std::string& ext_dir) {
    if (ext_dir.empty()) {
        return {};
    }
    std::FILE* f = std::fopen((ext_dir + "/game_path.txt").c_str(), "rb");
    if (!f) {
        return {};
    }
    char buf[1024]{};
    std::string out;
    if (std::fgets(buf, sizeof(buf), f)) {
        out = buf;
    }
    std::fclose(f);
    while (!out.empty() && (out.back() == '\n' || out.back() == '\r' || out.back() == ' ' || out.back() == '\t')) {
        out.pop_back();
    }
    return out;
}

static std::vector<std::string> build_candidate_paths(const std::string& ext_dir) {
    std::vector<std::string> candidates;
    auto push_unique = [&](const std::string& p) {
        if (p.empty()) return;
        std::string clean = p;
        while (clean.size() > 1 && clean.back() == '/') clean.pop_back();
        if (std::find(candidates.begin(), candidates.end(), clean) == candidates.end()) {
            candidates.push_back(clean);
        }
    };

    push_unique(read_saved_game_path(ext_dir));
    const bool isolated_test = !ext_dir.empty() && android_file_exists(ext_dir + "/.isolated_test");
    if (!isolated_test) {
        if (DIR* dir = opendir("/storage")) {
            while (struct dirent* ent = readdir(dir)) {
                const std::string name(ent->d_name);
                if (name == "." || name == ".." || name == "emulated" || name == "self") {
                    continue;
                }
                push_unique("/storage/" + name + "/ROMs/ports/outrun2006");
            }
            closedir(dir);
        }
        push_unique("/storage/emulated/0/ROMs/ports/outrun2006");
        push_unique("/sdcard/ROMs/ports/outrun2006");
    }
    push_unique(ext_dir);
    if (!isolated_test) {
        push_unique("/sdcard/Android/data/org.outrun2.c2c/files");
    }
    return candidates;
}

static bool select_game_directory(const std::string& ext_dir, std::string& out_dir, std::vector<std::string>& checked_paths) {
    checked_paths = build_candidate_paths(ext_dir);
    for (const auto& path : checked_paths) {
        const bool has_cache = android_file_exists(path + "/" + outrun::platform::ExeImageCacheName);
        if (outrun::platform::retail_asset_store_is_game_root(path) && (has_cache || directory_has_exe(path))) {
            out_dir = path;
            return true;
        }
    }
    for (const auto& path : checked_paths) {
        if (outrun::platform::retail_asset_store_is_game_root(path)) {
            out_dir = path;
            return true;
        }
    }
    for (const auto& path : checked_paths) {
        if (android_file_exists(path + "/" + outrun::platform::ExeImageCacheName) || directory_has_exe(path)) {
            out_dir = path;
            return true;
        }
    }
    out_dir.clear();
    return false;
}

static bool android_has_all_files_access() {
    JNIEnv* env = reinterpret_cast<JNIEnv*>(SDL_AndroidGetJNIEnv());
    jobject activity = reinterpret_cast<jobject>(SDL_AndroidGetActivity());
    if (!env || !activity) {
        return true;
    }
    jclass cls = env->GetObjectClass(activity);
    jmethodID mid = cls ? env->GetStaticMethodID(cls, "hasAllFilesAccess", "()Z") : nullptr;
    bool granted = true;
    if (mid) {
        granted = env->CallStaticBooleanMethod(cls, mid) == JNI_TRUE;
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    if (cls) env->DeleteLocalRef(cls);
    env->DeleteLocalRef(activity);
    return granted;
}

static std::string android_show_startup_prompt(const std::string& title, const std::string& message, bool show_grant_storage) {
    JNIEnv* env = reinterpret_cast<JNIEnv*>(SDL_AndroidGetJNIEnv());
    jobject activity = reinterpret_cast<jobject>(SDL_AndroidGetActivity());
    if (!env || !activity) {
        return "EXIT";
    }
    jclass cls = env->GetObjectClass(activity);
    jmethodID mid = cls ? env->GetStaticMethodID(cls, "showStartupPrompt", "(Ljava/lang/String;Ljava/lang/String;Z)Ljava/lang/String;") : nullptr;
    std::string out = "EXIT";
    if (mid) {
        jstring jtitle = env->NewStringUTF(title.c_str());
        jstring jmsg = env->NewStringUTF(message.c_str());
        jstring jres = reinterpret_cast<jstring>(env->CallStaticObjectMethod(cls, mid, jtitle, jmsg, show_grant_storage ? JNI_TRUE : JNI_FALSE));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        } else if (jres) {
            const char* chars = env->GetStringUTFChars(jres, nullptr);
            if (chars) {
                out = chars;
                env->ReleaseStringUTFChars(jres, chars);
            }
            env->DeleteLocalRef(jres);
        }
        if (jtitle) env->DeleteLocalRef(jtitle);
        if (jmsg) env->DeleteLocalRef(jmsg);
    }
    if (cls) env->DeleteLocalRef(cls);
    env->DeleteLocalRef(activity);
    return out;
}

// Onscreen touch controls (OutRunActivity.nativeSetTouch). Low 16 bits = rt::Pad* mask,
// bit 62 = overlay visible (acts as a connected pad).
static std::atomic<std::uint64_t> g_touch_state{0};
constexpr std::uint64_t kTouchActiveBit = 1ull << 62;

} // namespace

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeSetTouch(JNIEnv*, jclass, jlong mask) {
    g_touch_state.store(static_cast<std::uint64_t>(mask), std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeOnActivityPaused(JNIEnv*, jclass, jboolean paused) {
    const bool is_paused = (paused == JNI_TRUE);
    AndroidPresenter::g_android_paused_.store(is_paused, std::memory_order_release);
    std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
    if (g_active_audio) {
        const bool should_pause_audio = is_paused ||
            !AndroidPresenter::g_android_surface_ready_.load(std::memory_order_acquire) ||
            AndroidPresenter::g_android_quit_.load(std::memory_order_acquire);
        g_active_audio->pause(should_pause_audio);
    }
    if (g_active_renderer) {
        LOGI("Activity %s: %s Vulkan presentation", is_paused ? "paused" : "resumed", is_paused ? "pausing" : "resuming");
        outrun::ps5_runtime::ps5_renderer_android_set_paused(*g_active_renderer, is_paused);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeOnSurfaceDestroyed(JNIEnv*, jclass) {
    AndroidPresenter::g_android_surface_ready_.store(false, std::memory_order_release);
    AndroidPresenter::g_android_paused_.store(true, std::memory_order_release);
    std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
    if (g_active_audio) {
        g_active_audio->pause(true);
    }
    if (g_active_renderer) {
        LOGI("Surface destroying: synchronously releasing Vulkan swapchain and surface");
        outrun::ps5_runtime::ps5_renderer_android_release_surface(*g_active_renderer);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeOnSurfaceReady(JNIEnv*, jclass) {
    AndroidPresenter::g_android_surface_ready_.store(true, std::memory_order_release);
    std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
    if (g_active_renderer) {
        LOGI("Surface ready: scheduling clean Vulkan swapchain recreate");
        outrun::ps5_runtime::ps5_renderer_android_surface_ready(*g_active_renderer);
    }
    if (g_active_audio &&
        !AndroidPresenter::g_android_paused_.load(std::memory_order_acquire) &&
        !AndroidPresenter::g_android_quit_.load(std::memory_order_acquire)) {
        g_active_audio->pause(false);
    }
}

extern "C" int SDL_main(int argc, char* argv[]) {
    (void)argc;
    (void)argv;
    const char* ext_cstr = SDL_AndroidGetExternalStoragePath();
    const std::string ext_dir = (ext_cstr && *ext_cstr) ? std::string(ext_cstr) : std::string("/sdcard/Android/data/org.outrun2.c2c/files");
    open_persistent_log(ext_dir);
    redirect_stdout_to_logcat();

    LOGI("==========================================");
    LOGI("OutRun 2006 Coast 2 Coast - Android Native");
    LOGI("==========================================");
    if (!g_log_path.empty()) {
        LOGI("Persistent log path: %s", g_log_path.c_str());
    }

    rt::product() = {"OutRun 2006 Coast 2 Coast", "outrun2006.log"};
    outrun::platform::native_network_set_platform(outrun::platform::pc_network_bsd_platform());
    outrun::android_runtime::pack_http_install();
    AndroidPresenter::g_android_quit_.store(false, std::memory_order_release);

    // Handle Android pause/resume and Vulkan surface lifecycle explicitly from OutRunActivity
    // instead of letting SDL_PumpEvents deadlock SDLThread during pause transitions.
    SDL_SetHint(SDL_HINT_ANDROID_BLOCK_ON_PAUSE, "0");
    SDL_SetHint(SDL_HINT_ANDROID_BLOCK_ON_PAUSE_PAUSEAUDIO, "0");

    if (SDL_Init(SDL_INIT_VIDEO | SDL_INIT_AUDIO | SDL_INIT_GAMECONTROLLER | SDL_INIT_HAPTIC) < 0) {
        LOGE("Failed to initialize SDL: %s", SDL_GetError());
        android_show_startup_prompt("Initialization Error", std::string("SDL initialization failed: ") + SDL_GetError(), false);
        return 1;
    }

    SDL_DisplayMode dm{};
    int target_w = 1920;
    int target_h = 1080;
    if (SDL_GetCurrentDisplayMode(0, &dm) == 0 && dm.w > 0 && dm.h > 0) {
        target_w = std::min(1920, std::max(dm.w, dm.h));
        target_h = std::min(1080, std::min(dm.w, dm.h));
    }

    SDL_Window* window = SDL_GL_GetCurrentWindow();
    if (!window) {
        window = SDL_GetWindowFromID(1);
    }
    if (!window) {
        window = SDL_CreateWindow(
            "OutRun 2006 Coast 2 Coast",
            SDL_WINDOWPOS_CENTERED,
            SDL_WINDOWPOS_CENTERED,
            target_w,
            target_h,
            SDL_WINDOW_SHOWN | SDL_WINDOW_FULLSCREEN | SDL_WINDOW_VULKAN
        );
    }

    if (!window) {
        LOGE("Failed to create or acquire SDL window: %s", SDL_GetError());
        android_show_startup_prompt("Window Error", std::string("Failed to create Vulkan window: ") + SDL_GetError(), false);
        SDL_Quit();
        return 1;
    }

    int draw_w = target_w;
    int draw_h = target_h;
    SDL_Vulkan_GetDrawableSize(window, &draw_w, &draw_h);
    if (draw_w > 0 && draw_h > 0) {
        target_w = std::min(1920, draw_w);
        target_h = std::min(1080, draw_h);
    }
    LOGI("Created Vulkan fullscreen window (%dx%d)", target_w, target_h);
    outrun::render::vulkan::set_android_window(window);
    outrun::enhancements::set_vibration_output([](float low, float high) {
        if (AndroidPresenter::g_android_paused_.load(std::memory_order_acquire) ||
            !AndroidPresenter::g_android_surface_ready_.load(std::memory_order_acquire)) {
            trigger_android_haptics(0.0f, 0.0f, true);
            return;
        }
        trigger_android_haptics(low, high);
    });

    // Gamepad controller detection
    SDL_GameController* controller = nullptr;
    for (int i = 0; i < SDL_NumJoysticks(); ++i) {
        if (SDL_IsGameController(i)) {
            controller = SDL_GameControllerOpen(i);
            if (controller) {
                const char* cname = SDL_GameControllerName(controller);
                LOGI("Connected GameController: %s", cname ? cname : "(unknown)");
                outrun::platform::native_pc_input_set_pad_name(cname);
                {
                    std::lock_guard<std::mutex> lock(g_controls_mutex);
                    g_active_pad_name = cname ? cname : "";
                }
                s_active_controller = controller;
                break;
            }
        }
    }

    if (s_active_controller && !s_active_haptic) {
        SDL_Joystick* joy = SDL_GameControllerGetJoystick(s_active_controller);
        if (joy) {
            s_active_haptic = SDL_HapticOpenFromJoystick(joy);
        }
    }
    if (!s_active_haptic && SDL_NumHaptics() > 0) {
        s_active_haptic = SDL_HapticOpen(0);
    }
    if (s_active_haptic) {
        if (SDL_HapticRumbleInit(s_active_haptic) < 0) {
            LOGI("SDL_HapticRumbleInit not supported: %s", SDL_GetError());
            SDL_HapticClose(s_active_haptic);
            s_active_haptic = nullptr;
        } else {
            LOGI("Initialized SDL Haptic device: %s", SDL_HapticName(SDL_HapticIndex(s_active_haptic)));
        }
    }

    rt::GameHost diag{};
    AndroidAudioOutput audio;
    {
        std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
        g_active_audio = &audio;
    }
    struct ActiveAudioGuard {
        ~ActiveAudioGuard() {
            std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
            g_active_audio = nullptr;
        }
    } active_audio_guard;
    diag.audio_output = &audio;
    diag.save_directory = rt::home() + "/SaveGame";
    diag.widescreen = true; // Default to 16:9 widescreen

    auto start_time = std::chrono::steady_clock::now();
    diag.movie_clock_reset = [&start_time] { start_time = std::chrono::steady_clock::now(); };
    diag.movie_clock_read = [&start_time](bool& paused) {
        paused = false;
        return std::chrono::duration<double>(std::chrono::steady_clock::now() - start_time).count();
    };

    static outrun::android_runtime::ControlsConfig g_controls;
    g_controls.init_defaults(rt::PadA, rt::PadB, rt::PadX, rt::PadY, rt::PadL, rt::PadR,
                             rt::PadPlus, rt::PadMinus, rt::PadUp, rt::PadDown, rt::PadLeft, rt::PadRight);
    static std::uint64_t last_held = 0;
    diag.read_pad = [&controller, &audio] {
        if (g_controls_reload.exchange(false, std::memory_order_acq_rel) && !g_controls_path.empty()) {
            std::string pad_name;
            {
                std::lock_guard<std::mutex> lock(g_controls_mutex);
                pad_name = g_active_pad_name;
            }
            const bool loaded = g_controls.load_or_create(
                g_controls_path, rt::PadA, rt::PadB, rt::PadX, rt::PadY, rt::PadL, rt::PadR,
                rt::PadPlus, rt::PadMinus, rt::PadUp, rt::PadDown, rt::PadLeft, rt::PadRight,
                pad_name.empty() ? nullptr : pad_name.c_str());
            LOGI("Reloaded controls config %s (%s, deadzone=%d%% trig=%d%% swap=%d invX=%d invY=%d active=%s)",
                 g_controls_path.c_str(), loaded ? "loaded" : "created defaults",
                 g_controls.stick_deadzone_pct, g_controls.trigger_threshold_pct,
                 int(g_controls.swap_sticks), int(g_controls.invert_left_x), int(g_controls.invert_left_y),
                 g_controls.active_profile_path.c_str());
        }
        static std::uint64_t held_keys = 0;
        static std::uint64_t tap_keys = 0;
        auto map_scancode = [](SDL_Scancode sc) -> std::uint64_t {
            return g_controls.map_scancode(sc);
        };
        auto process_events = [&]() {
            SDL_Event ev;
            while (SDL_PollEvent(&ev)) {
                if (ev.type == SDL_QUIT || ev.type == SDL_APP_TERMINATING) {
                    LOGI("Quit event received (type=0x%x): stopping audio and exiting runtime", ev.type);
                    AndroidPresenter::g_android_quit_.store(true, std::memory_order_release);
                    trigger_android_haptics(0.0f, 0.0f, true);
                    audio.pause(true);
                } else if (ev.type == SDL_APP_WILLENTERBACKGROUND || ev.type == SDL_APP_DIDENTERBACKGROUND ||
                           ev.type == SDL_APP_WILLENTERFOREGROUND || ev.type == SDL_APP_DIDENTERFOREGROUND) {
                    // Handled synchronously via OutRunActivity JNI lifecycle callbacks so queued
                    // SDL events can never race ANativeWindow teardown or overwrite live resume state.
                } else if (ev.type == SDL_CONTROLLERDEVICEREMOVED && controller) {
                    SDL_Joystick* joy = SDL_GameControllerGetJoystick(controller);
                    if (joy && SDL_JoystickInstanceID(joy) == ev.cdevice.which) {
                        LOGI("GameController disconnected (instance=%d)", ev.cdevice.which);
                        trigger_android_haptics(0.0f, 0.0f, true);
                        if (s_active_haptic) {
                            SDL_HapticClose(s_active_haptic);
                            s_active_haptic = nullptr;
                        }
                        SDL_GameControllerClose(controller);
                        controller = nullptr;
                        s_active_controller = nullptr;
                        {
                            std::lock_guard<std::mutex> lock(g_controls_mutex);
                            g_active_pad_name.clear();
                        }
                    }
                } else if (ev.type == SDL_KEYDOWN) {
                    const auto bit = map_scancode(ev.key.keysym.scancode);
                    held_keys |= bit;
                    tap_keys |= bit;
                } else if (ev.type == SDL_KEYUP) {
                    held_keys &= ~map_scancode(ev.key.keysym.scancode);
                }
            }
        };
        SDL_PumpEvents();
        process_events();
        const auto is_suspended = []() {
            return AndroidPresenter::g_android_paused_.load(std::memory_order_acquire) ||
                   !AndroidPresenter::g_android_surface_ready_.load(std::memory_order_acquire);
        };
        if (is_suspended() && !AndroidPresenter::g_android_quit_.load(std::memory_order_acquire)) {
            trigger_android_haptics(0.0f, 0.0f, true);
            audio.pause(true);
            while (is_suspended() && !AndroidPresenter::g_android_quit_.load(std::memory_order_acquire)) {
                SDL_Delay(20);
                SDL_PumpEvents();
                process_events();
            }
            if (!AndroidPresenter::g_android_quit_.load(std::memory_order_acquire)) {
                audio.pause(false);
            }
        }
        rt::PadSnapshot p{};
        p.quit_requested = AndroidPresenter::g_android_quit_.load(std::memory_order_acquire);
        if (p.quit_requested) {
            return p;
        }

        // Dynamic controller re-detection if disconnected or initialized late
        if (!controller) {
            for (int i = 0; i < SDL_NumJoysticks(); ++i) {
                if (SDL_IsGameController(i)) {
                    controller = SDL_GameControllerOpen(i);
                    if (controller) {
                        const char* cname = SDL_GameControllerName(controller);
                        LOGI("Dynamically connected GameController: %s", cname ? cname : "(unknown)");
                        outrun::platform::native_pc_input_set_pad_name(cname);
                        {
                            std::lock_guard<std::mutex> lock(g_controls_mutex);
                            g_active_pad_name = cname ? cname : "";
                        }
                        g_controls_reload.store(true, std::memory_order_release);
                        s_active_controller = controller;
                        if (!s_active_haptic) {
                            SDL_Joystick* joy = SDL_GameControllerGetJoystick(s_active_controller);
                            if (joy) s_active_haptic = SDL_HapticOpenFromJoystick(joy);
                            if (!s_active_haptic && SDL_NumHaptics() > 0) s_active_haptic = SDL_HapticOpen(0);
                            if (s_active_haptic && SDL_HapticRumbleInit(s_active_haptic) < 0) {
                                SDL_HapticClose(s_active_haptic);
                                s_active_haptic = nullptr;
                            }
                        }
                        break;
                    }
                }
            }
        }

        std::uint64_t held = 0;

        if (controller) {
            p.connected = true;

            // Stick reading with Hall Effect deadzone + smooth rescaled response curve
            auto apply_stick_curve = [](int16_t v, int16_t deadzone) -> int16_t {
                const int32_t av = std::abs(int32_t(v));
                if (av < deadzone) return 0;
                const float norm = std::min(1.0f, float(av - deadzone) / float(32767 - deadzone));
                const float curved = norm * (0.55f + 0.45f * norm * norm);
                const int32_t mag = std::clamp(int32_t(std::lround(curved * 32767.0f)), 0, 32767);
                return int16_t(v < 0 ? -mag : mag);
            };
            const int16_t deadzone_raw = g_controls.deadzone_raw();
            const int16_t lx = apply_stick_curve(SDL_GameControllerGetAxis(controller, SDL_CONTROLLER_AXIS_LEFTX), deadzone_raw);
            const int16_t ly = apply_stick_curve(SDL_GameControllerGetAxis(controller, SDL_CONTROLLER_AXIS_LEFTY), deadzone_raw);
            const int16_t rx = apply_stick_curve(SDL_GameControllerGetAxis(controller, SDL_CONTROLLER_AXIS_RIGHTX), deadzone_raw);
            const int16_t ry = apply_stick_curve(SDL_GameControllerGetAxis(controller, SDL_CONTROLLER_AXIS_RIGHTY), deadzone_raw);
            if (g_controls.swap_sticks) {
                p.left.x = rx;
                p.left.y = ry;
                p.right.x = lx;
                p.right.y = ly;
            } else {
                p.left.x = lx;
                p.left.y = ly;
                p.right.x = rx;
                p.right.y = ry;
            }
            if (g_controls.invert_left_x) p.left.x = int16_t(-p.left.x);
            if (g_controls.invert_left_y) p.left.y = int16_t(-p.left.y);

            const bool nintendo_pad = outrun::enhancements::pad_layout_nintendo();
            for (const auto& pb : g_controls.pad_buttons) {
                if (pb.button == SDL_CONTROLLER_BUTTON_INVALID) continue;
                if (!SDL_GameControllerGetButton(controller, pb.button)) continue;
                std::uint64_t bit = pb.pad_bit;
                if (nintendo_pad && pb.face_button) {
                    if (bit == rt::PadA) bit = rt::PadB;
                    else if (bit == rt::PadB) bit = rt::PadA;
                    else if (bit == rt::PadX) bit = rt::PadY;
                    else if (bit == rt::PadY) bit = rt::PadX;
                }
                held |= bit;
            }
            if (SDL_Joystick* joy = SDL_GameControllerGetJoystick(controller)) {
                const Uint8 hat = SDL_JoystickGetHat(joy, 0);
                if (hat & SDL_HAT_UP) held |= rt::PadUp;
                if (hat & SDL_HAT_DOWN) held |= rt::PadDown;
                if (hat & SDL_HAT_LEFT) held |= rt::PadLeft;
                if (hat & SDL_HAT_RIGHT) held |= rt::PadRight;
            }
            if (SDL_GameControllerGetButton(controller, SDL_CONTROLLER_BUTTON_LEFTSTICK)) held |= rt::PadStickL;
            if (SDL_GameControllerGetButton(controller, SDL_CONTROLLER_BUTTON_RIGHTSTICK)) held |= rt::PadStickR;

            // Analog triggers with configurable threshold (default 25%)
            const int16_t trig_thresh = g_controls.trigger_threshold_raw();
            int16_t trig_l = SDL_GameControllerGetAxis(controller, SDL_CONTROLLER_AXIS_TRIGGERLEFT);
            int16_t trig_r = SDL_GameControllerGetAxis(controller, SDL_CONTROLLER_AXIS_TRIGGERRIGHT);
            if (trig_l > trig_thresh) held |= rt::PadZL;
            if (trig_r > trig_thresh) held |= rt::PadZR;
        }

        const std::uint64_t key_bits = held_keys | tap_keys;
        tap_keys = 0;
        if (key_bits) {
            p.connected = true;
            held |= key_bits;
        }

        // Onscreen touch overlay
        const std::uint64_t touch = g_touch_state.load(std::memory_order_relaxed);
        if (touch & kTouchActiveBit) {
            p.connected = true;
            held |= (touch & 0xFFFFull);
        }

        p.held = held;
        p.down = held & ~last_held;
        p.up = ~held & last_held;
        if (p.down) {
            LOGI("Pad button down: 0x%llx", (unsigned long long)p.down);
        }
        last_held = held;
        return p;
    };

    // Enable persistent Vulkan pipeline cache in app-private internal storage
    if (!std::getenv("OR2_PS5_VK_CACHE")) {
        const char* internal_dir = SDL_AndroidGetInternalStoragePath();
        const std::string vk_cache_dir = (internal_dir && *internal_dir) ? std::string(internal_dir) : ext_dir;
        const std::string vk_cache_path = vk_cache_dir + "/vulkan-pipelines.cache";
        setenv("OR2_PS5_VK_CACHE", vk_cache_path.c_str(), 1);
        {
            char heart_prop[PROP_VALUE_MAX] = {};
            if (__system_property_get("debug.or2.heart", heart_prop) > 0 && heart_prop[0] == '1') {
                setenv("OR2_HEART_DEBUG", "1", 1);
                LOGI("OR2_HEART_DEBUG=1 enabled via debug.or2.heart");
            }
        }
        // Apply optional in-app Conservative-Mobile / Mali debug override (from Power Menu -> Display / Diagnostics)
        {
            const std::string cm_path = vk_cache_dir + "/conservative_mobile.txt";
            if (std::FILE* cf = std::fopen(cm_path.c_str(), "rb")) {
                char cm_buf[16] = {};
                if (std::fgets(cm_buf, sizeof(cm_buf), cf)) {
                    if (cm_buf[0] == '1') {
                        setenv("OR2_CONSERVATIVE_MOBILE", "1", 1);
                        LOGI("[vk-init] OR2_CONSERVATIVE_MOBILE=1 (in-app override)");
                    } else if (cm_buf[0] == '0') {
                        setenv("OR2_CONSERVATIVE_MOBILE", "0", 1);
                        LOGI("[vk-init] OR2_CONSERVATIVE_MOBILE=0 (in-app override)");
                    }
                }
                std::fclose(cf);
            }
        }
        LOGI("Vulkan pipeline cache path: %s", vk_cache_path.c_str());

        // Configure optional AdrenoTools custom Vulkan driver (Turnip / PanVK) with crash-guard auto-fallback.
        const std::string driver_cfg = vk_cache_dir + "/gpu_driver.txt";
        const std::string sentinel_path = vk_cache_dir + "/gpu_driver_loading.sentinel";
        if (std::FILE* sf = std::fopen(sentinel_path.c_str(), "rb")) {
            std::fclose(sf);
            std::remove(sentinel_path.c_str());
            std::remove(driver_cfg.c_str());
            LOGE("[vk-adrenotools] Previous custom driver launch failed before first present; auto-reverted to System Default Vulkan");
        } else if (std::FILE* df = std::fopen(driver_cfg.c_str(), "rb")) {
            char line_dir[1024] = {};
            char line_so[256] = {};
            char line_name[256] = {};
            std::fgets(line_dir, sizeof(line_dir), df);
            std::fgets(line_so, sizeof(line_so), df);
            std::fgets(line_name, sizeof(line_name), df);
            std::fclose(df);
            auto trim_eol = [](char* s) {
                size_t n = std::strlen(s);
                while (n > 0 && (s[n - 1] == '\n' || s[n - 1] == '\r')) s[--n] = '\0';
            };
            trim_eol(line_dir);
            trim_eol(line_so);
            trim_eol(line_name);
            std::string hook_dir;
            if (JNIEnv* env = reinterpret_cast<JNIEnv*>(SDL_AndroidGetJNIEnv())) {
                jobject act = static_cast<jobject>(SDL_AndroidGetActivity());
                if (act) {
                    jclass act_cls = env->GetObjectClass(act);
                    jmethodID get_info = env->GetMethodID(act_cls, "getApplicationInfo", "()Landroid/content/pm/ApplicationInfo;");
                    jobject app_info = get_info ? env->CallObjectMethod(act, get_info) : nullptr;
                    if (app_info) {
                        jclass info_cls = env->GetObjectClass(app_info);
                        jfieldID fid = env->GetFieldID(info_cls, "nativeLibraryDir", "Ljava/lang/String;");
                        jstring jdir = fid ? static_cast<jstring>(env->GetObjectField(app_info, fid)) : nullptr;
                        if (jdir) {
                            const char* utf = env->GetStringUTFChars(jdir, nullptr);
                            if (utf) {
                                hook_dir = utf;
                                env->ReleaseStringUTFChars(jdir, utf);
                            }
                            env->DeleteLocalRef(jdir);
                        }
                        env->DeleteLocalRef(info_cls);
                        env->DeleteLocalRef(app_info);
                    }
                    env->DeleteLocalRef(act_cls);
                    env->DeleteLocalRef(act);
                }
            }
            if (line_dir[0] && line_so[0] && !hook_dir.empty()) {
                LOGI("[vk-adrenotools] Configuring custom driver '%s' (%s) hookDir=%s", line_name[0] ? line_name : line_so, line_so, hook_dir.c_str());
                outrun::render::vulkan::android_configure_custom_driver(
                    hook_dir.c_str(), line_dir, line_so, sentinel_path.c_str());
            } else {
                LOGE("[vk-adrenotools] Ignoring incomplete custom driver config (%s)", driver_cfg.c_str());
            }
        }
    }

    for (;;) {
        std::string retail_root;
        std::vector<std::string> checked_paths;
        const bool has_storage = android_has_all_files_access();
        if (!select_game_directory(ext_dir, retail_root, checked_paths)) {
            std::string msg = "No OutRun 2006 Coast 2 Coast (Steam PC) installation was found.\n\n";
            if (!has_storage) {
                msg += "All Files Access is currently disabled. Tap 'All Files Access' to allow scanning MicroSD and ROM folders, or tap 'Choose Folder' to select your OutRun 2006 folder.\n\n";
            } else {
                msg += "Copy your Steam PC OutRun 2006 folder (OR2006C2C.EXE + Cars, Stage, Media, Scripts, Sprite) to one of these paths or tap 'Choose Folder':\n";
            }
            for (const auto& p : checked_paths) {
                msg += "- " + p + "\n";
            }
            if (!g_log_path.empty()) {
                msg += "\nLog: " + g_log_path;
            }
            LOGE("No game folder found (has_all_files_access=%d)", int(has_storage));
            if (android_show_startup_prompt("Game Files Not Found", msg, !has_storage) != "RETRY") {
                break;
            }
            continue;
        }

        rt::home() = retail_root;
        bool root_writable = false;
        {
            const std::string probe = retail_root + "/.or2_write_test";
            if (std::FILE* pf = std::fopen(probe.c_str(), "wb")) {
                std::fclose(pf);
                std::remove(probe.c_str());
                root_writable = true;
            }
        }
        auto load_startup_controls = [&](const std::string& path) {
            std::string pad_name;
            {
                std::lock_guard<std::mutex> lock(g_controls_mutex);
                g_controls_path = path;
                pad_name = g_active_pad_name;
            }
            const bool loaded = g_controls.load_or_create(
                path, rt::PadA, rt::PadB, rt::PadX, rt::PadY, rt::PadL, rt::PadR,
                rt::PadPlus, rt::PadMinus, rt::PadUp, rt::PadDown, rt::PadLeft, rt::PadRight,
                pad_name.empty() ? nullptr : pad_name.c_str());
            LOGI("Controls config %s (%s, deadzone=%d%% trig=%d%% swap=%d invX=%d invY=%d active=%s)",
                 path.c_str(), loaded ? "loaded" : "created defaults",
                 g_controls.stick_deadzone_pct, g_controls.trigger_threshold_pct,
                 int(g_controls.swap_sticks), int(g_controls.invert_left_x), int(g_controls.invert_left_y),
                 g_controls.active_profile_path.c_str());
        };
        if (root_writable || ext_dir.empty()) {
            outrun::enhancements::texture_packs_set_launch_folder(retail_root);
            diag.save_directory = retail_root + "/SaveGame";
            diag.options_path = retail_root + "/options.ini";
            load_startup_controls(retail_root + "/controls.ini");
        } else {
            bool has_ext_packs = false;
            if (DIR* pdir = opendir((ext_dir + "/packs").c_str())) {
                closedir(pdir);
                has_ext_packs = true;
            }
            bool has_root_packs = false;
            if (!has_ext_packs) {
                if (DIR* pdir = opendir((retail_root + "/packs").c_str())) {
                    closedir(pdir);
                    has_root_packs = true;
                }
            }
            outrun::enhancements::texture_packs_set_launch_folder(has_root_packs ? retail_root : ext_dir);
            diag.save_directory = ext_dir + "/SaveGame";
            diag.options_path = ext_dir + "/options.ini";
            load_startup_controls(ext_dir + "/controls.ini");
            if (!android_file_exists(diag.options_path) && android_file_exists(retail_root + "/options.ini")) {
                if (std::FILE* src = std::fopen((retail_root + "/options.ini").c_str(), "rb")) {
                    if (std::FILE* dst = std::fopen(diag.options_path.c_str(), "wb")) {
                        char buf[4096];
                        std::size_t n = 0;
                        while ((n = std::fread(buf, 1, sizeof(buf), src)) > 0) {
                            std::fwrite(buf, 1, n, dst);
                        }
                        std::fclose(dst);
                    }
                    std::fclose(src);
                }
            }
            LOGI("Game root is read-only; storing options.ini and SaveGame in %s", ext_dir.c_str());
        }
        LOGI("Selected game root: %s (writable=%d)", retail_root.c_str(), int(root_writable));

        bool retry_requested = false;
        try {
            // Prepare OR2006C2C.EXE -> OR2006C2C.cache on first launch (or load existing cache)
            {
                outrun::ps5_runtime::SetupDisplay setup_display;
                auto setup = setup_display.platform();
                setup.keep_running = [] {
                    SDL_PumpEvents();
                    return true;
                };
                std::string setup_err;
                const bool ready = outrun::platform::exe_setup_prepare(retail_root, ext_dir, setup, &setup_err);
                setup_display.close();
                if (!ready) {
                    LOGE("EXE setup failed in %s: %s", retail_root.c_str(), setup_err.c_str());
                    std::string msg = "Could not verify OR2006C2C.EXE from:\n" + retail_root + "\n\n" + setup_err +
                                      "\n\nPlace your unmodified Steam PC OR2006C2C.EXE (962,560 bytes, pinned SHA-256) or generated OR2006C2C.cache inside the game folder. Retail disc, cracked, or other-version executables are not supported.\n\nTap 'Choose Folder' to pick another directory.";
                    if (!g_log_path.empty()) msg += "\n\nLog: " + g_log_path;
                    if (android_show_startup_prompt("OR2006C2C.EXE Setup Error", msg, !has_storage) == "RETRY") {
                        retry_requested = true;
                        continue;
                    }
                    break;
                }
            }
            LOGI("EXE image prepared and loaded into memory!");

            auto context_owner = std::make_unique<outrun::platform::NativeRuntimeContext>();
            auto& context = *context_owner;
            diag.runtime = &context;

            outrun::platform::RetailAssetStore retail{};
            std::string retail_error;
            LOGI("Opening retail asset store at: %s", retail_root.c_str());
            if (!outrun::platform::retail_asset_store_open(retail, retail_root, &retail_error)) {
                LOGE("Failed to open retail asset store: %s", retail_error.c_str());
                std::string msg = "Missing PC game asset folders in:\n" + retail_root + "\n\n" + retail_error +
                                  "\n\nEnsure Cars/, Scripts/, Stage/, and Sprite/ from your Steam OutRun 2006 copy are present.";
                if (!g_log_path.empty()) msg += "\n\nLog: " + g_log_path;
                if (android_show_startup_prompt("Game Assets Missing", msg, !has_storage) == "RETRY") {
                    retry_requested = true;
                    continue;
                }
                break;
            }

            auto data_owner = std::make_unique<rt::GameData>();
            auto& data = *data_owner;
            std::uint32_t fail_code = 0;
            const char* fail_phase = nullptr;
            LOGI("Loading OutRun 2006 game assets from: %s", retail_root.c_str());
            if (!rt::load_game_data(context, retail, retail_root, data,
                [](const std::string& line) {
                    LOGI("AssetLoader: %s", line.c_str());
                }, fail_code, fail_phase, retail_error)) {
                LOGE("Failed to load game assets (phase %s, code %u): %s",
                     fail_phase ? fail_phase : "?", fail_code, retail_error.c_str());
                std::string msg = "Asset load failed in:\n" + retail_root + "\n(" +
                                  (fail_phase ? std::string(fail_phase) : std::string("load")) + "): " + retail_error;
                if (!g_log_path.empty()) msg += "\n\nLog: " + g_log_path;
                if (android_show_startup_prompt("Asset Load Error", msg, !has_storage) == "RETRY") {
                    retry_requested = true;
                    continue;
                }
                break;
            }
            LOGI("Game assets loaded successfully!");

            // Options > Settings enhancement rows: 16:9 / 4:3, 3D resolution, MSAA / FXAA.
            // Auto-detect default aspect from the device's physical screen (4:3 on Retroid Nova,
            // 16:9 on RP5 and widescreen handhelds), while allowing manual override in-game or via options.ini.
            const int long_edge = std::max(draw_w, draw_h);
            const int short_edge = std::min(draw_w, draw_h);
            const float device_aspect = (short_edge > 0) ? (float(long_edge) / float(short_edge)) : (16.0f / 9.0f);
            const bool default_widescreen = (device_aspect >= 1.55f);
            outrun::enhancements::VideoSettings video_start{};
            video_start.widescreen = default_widescreen;
            video_start.aspect_screen = default_widescreen;
            video_start.resolution = outrun::enhancements::resolution_at(1080, default_widescreen);
            video_start.antialiasing = outrun::enhancements::Antialiasing::Off;
            video_start.frame_rate = 60;
            const std::string options_path = diag.options_path.empty() ? (retail_root + "/options.ini") : diag.options_path;
            {
                std::lock_guard<std::mutex> lock(g_options_mutex);
                g_options_path = options_path;
            }
            if (std::FILE* opt_f = std::fopen(options_path.c_str(), "rb")) {
                char line[512]{};
                while (std::fgets(line, sizeof(line), opt_f)) {
                    std::string s(line);
                    while (!s.empty() && (s.back() == '\n' || s.back() == '\r')) s.pop_back();
                    if (s.empty() || s[0] == '#' || s[0] == ';') continue;
                    const auto eq = s.find('=');
                    if (eq == std::string::npos) continue;
                    std::string k = s.substr(0, eq);
                    std::string v = s.substr(eq + 1);
                    while (!k.empty() && (k.back() == ' ' || k.back() == '\t')) k.pop_back();
                    while (!v.empty() && (v.front() == ' ' || v.front() == '\t')) v.erase(v.begin());
                    (void)outrun::enhancements::GpuVideoBackend::parse_option(k, v, video_start);
                }
                std::fclose(opt_f);
            }
            outrun::enhancements::GpuVideoBackend video(options_path, video_start);
            video.set_output_aspect(device_aspect);
            {
                outrun::enhancements::VideoSettings default_video{};
                default_video.widescreen = default_widescreen;
                default_video.aspect_screen = default_widescreen;
                default_video.resolution = outrun::enhancements::resolution_at(1080, default_widescreen);
                default_video.antialiasing = outrun::enhancements::Antialiasing::Off;
                default_video.frame_rate = 60;
                video.set_default_settings(default_video);
            }

            outrun::ps5_runtime::Ps5Renderer renderer{};
            std::string renderer_error;
            if (!outrun::ps5_runtime::ps5_renderer_initialize(renderer, nullptr, renderer_error, &data.start_loading, nullptr, nullptr, nullptr)) {
                LOGE("Renderer initialization failed: %s", renderer_error.c_str());
                std::string msg = "Vulkan renderer initialization failed:\n" + renderer_error;
                if (!g_log_path.empty()) msg += "\n\nLog: " + g_log_path;
                if (android_show_startup_prompt("Vulkan Renderer Error", msg, false) == "RETRY") {
                    retry_requested = true;
                    continue;
                }
                break;
            }
            struct ActiveRendererGuard {
                outrun::ps5_runtime::Ps5Renderer& r;
                explicit ActiveRendererGuard(outrun::ps5_runtime::Ps5Renderer& renderer_ref) : r(renderer_ref) {
                    std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
                    g_active_renderer = &r;
                    if (!AndroidPresenter::g_android_surface_ready_.load(std::memory_order_acquire)) {
                        outrun::ps5_runtime::ps5_renderer_android_release_surface(r);
                    } else if (AndroidPresenter::g_android_paused_.load(std::memory_order_acquire)) {
                        outrun::ps5_runtime::ps5_renderer_android_set_paused(r, true);
                    }
                }
                ~ActiveRendererGuard() {
                    {
                        std::lock_guard<std::mutex> lock(g_lifecycle_mutex);
                        if (g_active_renderer == &r) {
                            g_active_renderer = nullptr;
                        }
                    }
                    if (r.impl) {
                        outrun::ps5_runtime::ps5_renderer_shutdown(r);
                    }
                }
            } active_renderer_guard(renderer);

            if (auto* vk = outrun::ps5_runtime::ps5_renderer_api_device(renderer)) {
                video.set_msaa_available(vk->msaa_available(2), vk->msaa_available(4));
                video.set_smaa_available(true, [&renderer](bool on) {
                    outrun::ps5_runtime::ps5_renderer_set_smaa(renderer, on);
                });
                video.set_transparency_sample_available(vk->transparency_sample_available());
                LOGI("[vk-video] msaa2=%d msaa4=%d smaa1x=1 transparency_sample=%d active_aa=%s res=%ux%u wide=%d",
                     int(vk->msaa_available(2)), int(vk->msaa_available(4)),
                     int(vk->transparency_sample_available()),
                     outrun::enhancements::antialiasing_key(video.current().antialiasing),
                     video.current().resolution.width, video.current().resolution.height,
                     int(video.current().widescreen));
            }

            video.attach([&renderer, &video](std::uint32_t w, std::uint32_t h, bool wide, unsigned msaa, bool fxaa) {
                g_current_aa.store(static_cast<int>(video.current().antialiasing), std::memory_order_release);
                outrun::ps5_runtime::ps5_renderer_set_video(renderer, w, h, wide, msaa, fxaa);
            });
            g_current_aa.store(static_cast<int>(video.current().antialiasing), std::memory_order_release);
            outrun::enhancements::set_video_backend(&video, "android");
            diag.widescreen = video.current().widescreen;

            if (!rt::bind_frontend_timing(context.event_function36.frontend_sprites, data) ||
                !outrun::ps5_runtime::ps5_renderer_attach_frontend_sprites(renderer, context.event_function36.frontend_sprites)) {
                LOGE("Failed to attach frontend sprites!");
                if (android_show_startup_prompt("Renderer Error", "Failed to attach frontend sprites.", false) == "RETRY") {
                    retry_requested = true;
                    continue;
                }
                break;
            }

            if (auto* pc_device = outrun::ps5_runtime::ps5_renderer_pc_device(renderer)) {
                rt::attach_pc_scene(diag, context, retail, *pc_device);
                outrun::ps5_runtime::ps5_renderer_set_pc_sprites(renderer, true);
                outrun::ps5_runtime::ps5_renderer_set_pc_text(renderer, true);
            }

            AndroidPresenter presenter(renderer, diag, context);
            diag.presenter = &presenter;

            rt::RuntimeBinding binding{};
            if (!rt::bind_runtime(diag, context, binding)) {
                LOGE("Failed to bind runtime!");
                if (android_show_startup_prompt("Runtime Error", "Failed to bind native runtime services.", false) == "RETRY") {
                    retry_requested = true;
                    continue;
                }
                break;
            }
            // Sync persisted Wave 3 options (gyro steering off by default -> zero sensor registration)
            // and install the mid-race "Now Playing" radio skip HUD toast callback.
            android_sync_gyro_from_options();
            const std::string sound_root = retail_root;
            outrun::enhancements::set_cd_switcher_notify([sound_root](int track, const std::string& label) {
                std::string text = label;
                if (const char* name = outrun::platform::music_track_name_771ad8(static_cast<unsigned>(track))) {
                    for (const auto& custom : outrun::enhancements::music_custom_names(name)) {
                        if (android_file_exists(sound_root + "/Sound/" + custom) ||
                            android_file_exists(sound_root + "/sound/" + custom)) {
                            const bool is_flac = custom.size() >= 5 && custom.compare(custom.size() - 5, 5, ".flac") == 0;
                            text += is_flac ? " [FLAC]" : " [WAV]";
                            break;
                        }
                    }
                }
                android_show_now_playing_toast(text);
            });

            rt::FrontendSession fe{};
            const char* fe_phase = nullptr;
            std::string fe_error;
            if (!rt::open_frontend(diag, context, retail, &data.fonts, fe, fe_phase, fe_error)) {
                LOGE("Failed to open frontend: %s", fe_error.c_str());
                std::string msg = "Failed to open frontend (" + std::string(fe_phase ? fe_phase : "?") + "): " + fe_error;
                if (!g_log_path.empty()) msg += "\n\nLog: " + g_log_path;
                if (android_show_startup_prompt("Frontend Error", msg, false) == "RETRY") {
                    retry_requested = true;
                    continue;
                }
                break;
            }

            (void)outrun::ps5_runtime::ps5_renderer_set_frontend_visible(renderer, false);

            LOGI("Starting native OutRun 2006 runtime engine loop!");
            const auto rc = outrun::platform::run_native_runtime(context, binding.services);
            LOGI("Runtime loop completed with return code: %u (render_failed=%d audio_open=%d movie_err=%s music_err=%s)",
                 rc, int(diag.render_failed), int(diag.audio_open), diag.movie_error.c_str(), diag.music_error.c_str());

            rt::close_frontend(diag, context, fe);
            outrun::enhancements::set_video_backend(nullptr);
            break;
        } catch (const std::exception& e) {
            LOGE("Unhandled C++ exception during startup/runtime: %s", e.what());
            std::string msg = std::string("Unexpected error:\n") + e.what();
            if (!g_log_path.empty()) msg += "\n\nLog: " + g_log_path;
            if (android_show_startup_prompt("Runtime Exception", msg, false) == "RETRY") {
                retry_requested = true;
                continue;
            }
            break;
        } catch (...) {
            LOGE("Unhandled unknown exception during startup/runtime");
            std::string msg = "Unexpected fatal error during startup.";
            if (!g_log_path.empty()) msg += "\n\nLog: " + g_log_path;
            if (android_show_startup_prompt("Runtime Exception", msg, false) == "RETRY") {
                retry_requested = true;
                continue;
            }
            break;
        }
        if (!retry_requested) {
            break;
        }
    }

    trigger_android_haptics(0.0f, 0.0f, true);
    audio.close();
    diag.audio_output = nullptr;

    if (s_active_haptic) {
        SDL_HapticClose(s_active_haptic);
        s_active_haptic = nullptr;
    }
    if (controller) {
        SDL_GameControllerClose(controller);
    }
    SDL_DestroyWindow(window);
    SDL_Quit();

    return 0;
}
