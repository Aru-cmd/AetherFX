#include "android_export_runner.hpp"
#include "android_media_manager.hpp"
#include "engine_ffi.h"
#include "hal/decoder_pool.hpp"
#include "hal/ffmpeg_media.hpp"
#include "hal/gles3_executor.hpp"
#include "hal/oboe_audio_engine.hpp"

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AetherJNI", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AetherJNI", __VA_ARGS__)

namespace {

JavaVM* g_jvm = nullptr;
constexpr int64_t kDefaultLoopDurationUs = 10'000'000;

struct SyncAck {
    std::mutex mutex;
    std::condition_variable cv;
    bool done = false;

    void signal() {
        {
            std::lock_guard<std::mutex> lock(mutex);
            done = true;
        }
        cv.notify_all();
    }

    void wait() {
        std::unique_lock<std::mutex> lock(mutex);
        cv.wait(lock, [this]() { return done; });
    }
};

enum class RenderCmdKind : uint8_t {
    AttachWindow,
    ResizeViewport,
    DetachWindow,
    SetPlayhead,
    SetPlaying,
    RequestRedraw,
    UploadAssetRgba,
    InvalidateAssetDecoder,
    ClearMediaResources,
    UpdateMaxHwSlots,
    Shutdown,
};

struct RenderThreadCmd {
    RenderCmdKind kind = RenderCmdKind::RequestRedraw;
    ANativeWindow* window = nullptr;  // Ownership transferred for AttachWindow
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t stride = 0;
    uint64_t asset_key56 = 0;
    std::vector<uint8_t> rgba_pixels;
    int64_t time_us = 0;
    bool playing = true;
    SyncAck* ack = nullptr;
};

/**
 * Owns Rust EngineHandle, C++20 Gles3Executor, AndroidMediaManager (Zero-Copy OES + Image Cache),
 * Google Oboe Master Clock, and a dedicated render_thread driven by RenderThreadCmd queue.
 * Invariant: 100% of EGL and OpenGL ES calls are strictly confined to render_thread,
 * and eglTerminate() is NEVER called on EGL_DEFAULT_DISPLAY (shared with Android HWUI).
 */
struct NativeSession {
    EngineHandle* engine = nullptr;
    aether::hal::Gles3Executor executor;
    std::unique_ptr<aether::android::AndroidMediaManager> media_mgr;
    std::unique_ptr<aether::hal::OboeAudioEngine> audio_engine;

    std::mutex queue_mutex;
    std::condition_variable queue_cv;
    std::deque<RenderThreadCmd> cmd_queue;
    bool thread_started = false;

    // Render-thread-only state (never touched from UI thread)
    ANativeWindow* active_window = nullptr;
    uint32_t surface_width = 0;
    uint32_t surface_height = 0;
    bool playing = true;
    bool needs_redraw = true;
    bool last_was_scrub = false;
    int64_t playhead_us = 0;

    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    EGLConfig config = nullptr;

    std::atomic<float> measured_fps{0.0f};
    std::atomic<int64_t> atomic_playhead_us{0};
    std::atomic<int64_t> atomic_loop_duration_us{kDefaultLoopDurationUs};
    std::atomic<bool> atomic_playing{true};
    std::atomic<bool> shutting_down{false};
    std::thread render_thread;

    void enqueue(RenderThreadCmd cmd) {
        {
            std::lock_guard<std::mutex> lock(queue_mutex);
            if (!thread_started) {
                if (cmd.window != nullptr) {
                    ANativeWindow_release(cmd.window);
                }
                if (cmd.ack != nullptr) {
                    cmd.ack->signal();
                }
                return;
            }
            if (cmd.kind == RenderCmdKind::RequestRedraw && !cmd_queue.empty() &&
                cmd_queue.back().kind == RenderCmdKind::RequestRedraw) {
                return;
            }
            cmd_queue.push_back(std::move(cmd));
        }
        queue_cv.notify_one();
    }

    void destroy_egl_surface_on_render_thread() {
        if (display != EGL_NO_DISPLAY) {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if (surface != EGL_NO_SURFACE) {
                eglDestroySurface(display, surface);
                surface = EGL_NO_SURFACE;
            }
        }
    }

    void destroy_egl_context_on_render_thread() {
        if (display != EGL_NO_DISPLAY && surface != EGL_NO_SURFACE && context != EGL_NO_CONTEXT) {
            if (eglMakeCurrent(display, surface, surface, context)) {
                if (media_mgr) media_mgr->release_gl_resources();
                executor.shutdown();
            }
        }
        destroy_egl_surface_on_render_thread();
        if (display != EGL_NO_DISPLAY) {
            if (context != EGL_NO_CONTEXT) {
                eglDestroyContext(display, context);
                context = EGL_NO_CONTEXT;
            }
            // NEVER call eglTerminate(EGL_DEFAULT_DISPLAY) on Android: HWUI shares it process-wide.
            display = EGL_NO_DISPLAY;
        }
        eglReleaseThread();
    }

    bool choose_egl_config_on_render_thread() {
        constexpr EGLint kRecordableAttribs[] = {
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RED_SIZE, 8,
            EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8,
            EGL_RECORDABLE_ANDROID, 1,
            EGL_NONE
        };
        EGLint num_cfg = 0;
        if (eglChooseConfig(display, kRecordableAttribs, &config, 1, &num_cfg) && num_cfg >= 1) {
            return true;
        }
        constexpr EGLint kFallbackAttribs[] = {
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RED_SIZE, 8,
            EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8,
            EGL_NONE
        };
        num_cfg = 0;
        if (eglChooseConfig(display, kFallbackAttribs, &config, 1, &num_cfg) && num_cfg >= 1) {
            LOGI("eglChooseConfig succeeded via standard EGL_WINDOW_BIT fallback");
            return true;
        }
        LOGE("eglChooseConfig failed (err=0x%x)", eglGetError());
        return false;
    }

    bool init_egl_for_window_on_render_thread(ANativeWindow* win) {
        if (display == EGL_NO_DISPLAY) {
            display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
            if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) {
                LOGE("eglInitialize failed (err=0x%x)", eglGetError());
                display = EGL_NO_DISPLAY;
                return false;
            }
            if (!choose_egl_config_on_render_thread()) {
                display = EGL_NO_DISPLAY;
                return false;
            }
            constexpr EGLint kCtxAttribs[] = {
                EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL_NONE
            };
            context = eglCreateContext(display, config, EGL_NO_CONTEXT, kCtxAttribs);
            if (context == EGL_NO_CONTEXT) {
                LOGE("eglCreateContext failed (err=0x%x)", eglGetError());
                display = EGL_NO_DISPLAY;
                return false;
            }
        }
        destroy_egl_surface_on_render_thread();
        surface = eglCreateWindowSurface(display, config, win, nullptr);
        if (surface == EGL_NO_SURFACE) {
            LOGE("eglCreateWindowSurface failed (err=0x%x)", eglGetError());
            return false;
        }
        if (!eglMakeCurrent(display, surface, surface, context)) {
            LOGE("eglMakeCurrent failed (err=0x%x)", eglGetError());
            destroy_egl_surface_on_render_thread();
            return false;
        }
        const ShaderCatalogSlice catalog = engine_get_shader_catalog();
        if (!executor.initialize(catalog)) {
            LOGE("Gles3Executor failed to compile Rust shader catalog (%zu shaders)", catalog.entries_len);
            return false;
        }
        return true;
    }

    void start_loop() {
        {
            std::lock_guard<std::mutex> lock(queue_mutex);
            thread_started = true;
        }
        if (audio_engine) {
            audio_engine->set_loop_duration_us(kDefaultLoopDurationUs);
            audio_engine->set_playing(true);
            audio_engine->start();
        }

        render_thread = std::thread([this]() {
            auto last_frame_tp = std::chrono::steady_clock::now();
            auto fps_window_start = last_frame_tp;
            uint32_t frames_in_window = 0;
            bool should_exit = false;
            ActiveVideoRequest video_reqs[24]{};

            while (!should_exit) {
                std::deque<RenderThreadCmd> batch;
                {
                    std::unique_lock<std::mutex> lock(queue_mutex);
                    const bool can_render_now =
                        active_window != nullptr && surface_width > 0 && surface_height > 0 &&
                        (playing || needs_redraw);
                    if (cmd_queue.empty() && !can_render_now) {
                        queue_cv.wait(lock, [this]() { return !cmd_queue.empty(); });
                    }
                    batch.swap(cmd_queue);
                }

                for (auto& cmd : batch) {
                    switch (cmd.kind) {
                        case RenderCmdKind::AttachWindow: {
                            destroy_egl_surface_on_render_thread();
                            if (active_window != nullptr) {
                                ANativeWindow_release(active_window);
                                active_window = nullptr;
                            }
                            active_window = cmd.window;
                            surface_width = cmd.width;
                            surface_height = cmd.height;
                            needs_redraw = true;
                            last_frame_tp = std::chrono::steady_clock::now();
                            if (active_window != nullptr && surface_width > 0 && surface_height > 0) {
                                init_egl_for_window_on_render_thread(active_window);
                            }
                            if (cmd.ack) cmd.ack->signal();
                            break;
                        }
                        case RenderCmdKind::ResizeViewport: {
                            surface_width = cmd.width;
                            surface_height = cmd.height;
                            needs_redraw = true;
                            break;
                        }
                        case RenderCmdKind::DetachWindow: {
                            destroy_egl_surface_on_render_thread();
                            if (active_window != nullptr) {
                                ANativeWindow_release(active_window);
                                active_window = nullptr;
                            }
                            surface_width = 0;
                            surface_height = 0;
                            needs_redraw = false;
                            if (cmd.ack) cmd.ack->signal();
                            break;
                        }
                        case RenderCmdKind::SetPlayhead: {
                            playhead_us = cmd.time_us >= 0 ? cmd.time_us : 0;
                            atomic_playhead_us.store(playhead_us, std::memory_order_relaxed);
                            if (audio_engine) audio_engine->seek_to(playhead_us);
                            last_was_scrub = !playing;
                            needs_redraw = true;
                            break;
                        }
                        case RenderCmdKind::SetPlaying: {
                            playing = cmd.playing;
                            atomic_playing.store(playing, std::memory_order_relaxed);
                            if (audio_engine) {
                                audio_engine->seek_to(playhead_us);
                                audio_engine->set_playing(playing);
                            }
                            last_frame_tp = std::chrono::steady_clock::now();
                            needs_redraw = true;
                            break;
                        }
                        case RenderCmdKind::RequestRedraw: {
                            needs_redraw = true;
                            break;
                        }
                        case RenderCmdKind::UploadAssetRgba: {
                            if (media_mgr && surface != EGL_NO_SURFACE && context != EGL_NO_CONTEXT &&
                                !cmd.rgba_pixels.empty()) {
                                media_mgr->upload_asset_rgba(
                                    cmd.asset_key56, cmd.width, cmd.height,
                                    cmd.stride, cmd.rgba_pixels.data()
                                );
                                needs_redraw = true;
                            }
                            break;
                        }
                        case RenderCmdKind::InvalidateAssetDecoder: {
                            if (media_mgr) {
                                media_mgr->invalidate_asset(cmd.asset_key56);
                                needs_redraw = true;
                            }
                            break;
                        }
                        case RenderCmdKind::ClearMediaResources: {
                            if (media_mgr && surface != EGL_NO_SURFACE && context != EGL_NO_CONTEXT) {
                                media_mgr->release_gl_resources();
                            }
                            playhead_us = 0;
                            atomic_playhead_us.store(0, std::memory_order_relaxed);
                            if (audio_engine) audio_engine->seek_to(0);
                            needs_redraw = true;
                            if (cmd.ack) cmd.ack->signal();
                            break;
                        }
                        case RenderCmdKind::UpdateMaxHwSlots: {
                            if (media_mgr) {
                                media_mgr->set_max_hw_slots(cmd.width);
                            }
                            break;
                        }
                        case RenderCmdKind::Shutdown: {
                            should_exit = true;
                            if (cmd.ack) cmd.ack->signal();
                            break;
                        }
                    }
                }

                if (should_exit || active_window == nullptr || surface_width == 0 ||
                    surface_height == 0 || (!playing && !needs_redraw)) {
                    continue;
                }

                if (surface == EGL_NO_SURFACE) {
                    if (!init_egl_for_window_on_render_thread(active_window)) {
                        std::this_thread::sleep_for(std::chrono::milliseconds(32));
                        continue;
                    }
                }

                const auto now = std::chrono::steady_clock::now();
                if (playing) {
                    if (audio_engine && audio_engine->is_stream_healthy()) {
                        // Google Oboe hardware audio clock is the Master Clock (spec_03 §6.2)
                        playhead_us = audio_engine->get_master_clock_us();
                        atomic_playhead_us.store(playhead_us, std::memory_order_relaxed);
                    } else {
                        const auto delta_us = std::chrono::duration_cast<std::chrono::microseconds>(
                            now - last_frame_tp
                        ).count();
                        const int64_t loop_dur = std::max<int64_t>(
                            atomic_loop_duration_us.load(std::memory_order_relaxed),
                            100'000
                        );
                        if (delta_us > 0 && delta_us < 250'000) {
                            playhead_us = (playhead_us + delta_us) % loop_dur;
                            atomic_playhead_us.store(playhead_us, std::memory_order_relaxed);
                        }
                    }
                }
                last_frame_tp = now;
                const bool exact_video = last_was_scrub && !playing;
                last_was_scrub = false;
                needs_redraw = false;

                if (media_mgr) {
                    // Active Window LRU Decoder Pool (±2.5s prewarm radius per spec_03 §7.1)
                    const size_t v_count = engine_collect_video_window_requests(
                        engine, playhead_us, 2'500'000, video_reqs, 24
                    );
                    media_mgr->prepare_video_frames(
                        video_reqs, std::min<size_t>(v_count, 24), exact_video
                    );
                }

                RenderPlanSlice plan =
                    engine_plan_frame(engine, playhead_us, surface_width, surface_height, 0);
                executor.execute(plan, surface_width, surface_height, media_mgr.get());
                engine_free_plan(plan);

                if (!eglSwapBuffers(display, surface)) {
                    const EGLint err = eglGetError();
                    LOGE("eglSwapBuffers failed (err=0x%x)", err);
                    if (err == EGL_BAD_SURFACE || err == EGL_BAD_NATIVE_WINDOW ||
                        err == EGL_CONTEXT_LOST) {
                        destroy_egl_surface_on_render_thread();
                    }
                    std::this_thread::sleep_for(std::chrono::milliseconds(16));
                    continue;
                }

                ++frames_in_window;
                const auto after_swap = std::chrono::steady_clock::now();
                const auto win_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                    after_swap - fps_window_start
                ).count();
                if (win_ms >= 500) {
                    measured_fps.store(
                        static_cast<float>(frames_in_window) * 1000.0f / static_cast<float>(win_ms)
                    );
                    frames_in_window = 0;
                    fps_window_start = after_swap;
                }
            }

            destroy_egl_context_on_render_thread();
            if (active_window != nullptr) {
                ANativeWindow_release(active_window);
                active_window = nullptr;
            }
            std::lock_guard<std::mutex> lock(queue_mutex);
            thread_started = false;
            while (!cmd_queue.empty()) {
                auto pending = std::move(cmd_queue.front());
                cmd_queue.pop_front();
                if (pending.window != nullptr) {
                    ANativeWindow_release(pending.window);
                }
                if (pending.ack != nullptr) {
                    pending.ack->signal();
                }
            }
        });
    }

    void stop_loop() {
        shutting_down.store(true, std::memory_order_release);
        if (audio_engine) {
            audio_engine->stop();
        }
        SyncAck ack;
        enqueue(RenderThreadCmd{.kind = RenderCmdKind::Shutdown, .ack = &ack});
        ack.wait();
        if (render_thread.joinable()) {
            render_thread.join();
        }
        media_mgr.reset();
        audio_engine.reset();
    }
};

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_jvm = vm;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK && env) {
        aether::android::init_media_manager_jni_cache(env);
    }
    return JNI_VERSION_1_6;
}

JNIEXPORT jlong JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeCreate(
    JNIEnv* env, jobject, jlong engine_handle_ptr, jobject asset_provider
) {
    aether::android::init_media_manager_jni_cache(env);
    auto* session = new NativeSession();
    session->engine = engine_handle_ptr != 0
        ? reinterpret_cast<EngineHandle*>(static_cast<uintptr_t>(engine_handle_ptr))
        : engine_create();

    jobject provider_ref = asset_provider ? env->NewGlobalRef(asset_provider) : nullptr;
    session->media_mgr =
        std::make_unique<aether::android::AndroidMediaManager>(g_jvm, provider_ref, 2u, true);
    session->audio_engine = std::make_unique<aether::hal::OboeAudioEngine>(session->engine);
    session->start_loop();
    LOGI("AetherFX NativeSession created (shared=%d, oboe=%d)",
         engine_handle_ptr != 0 ? 1 : 0,
         session->audio_engine->is_stream_healthy() ? 1 : 0);
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeDestroy(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    session->stop_loop();
    engine_destroy(session->engine);
    delete session;
    LOGI("AetherFX NativeSession destroyed");
}

JNIEXPORT jint JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeSetCapabilities(
    JNIEnv*, jobject, jlong ptr,
    jint gles_major, jint gles_minor, jboolean has_vulkan,
    jboolean has_fp16, jboolean has_compute, jint max_tex_size,
    jint max_hw_decoders, jint total_ram_mb, jboolean force_override
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session || !session->engine) return 1;
    CapabilityFlags flags{};
    flags.gles_major = static_cast<uint8_t>(gles_major);
    flags.gles_minor = static_cast<uint8_t>(gles_minor);
    flags.has_vulkan_1_1 = has_vulkan ? 1 : 0;
    flags.has_fp16_fbo = has_fp16 ? 1 : 0;
    flags.has_compute_shader = has_compute ? 1 : 0;
    flags.max_texture_size = static_cast<uint16_t>(max_tex_size);
    flags.max_hw_decoders = static_cast<uint16_t>(max_hw_decoders);
    flags.total_ram_mb = static_cast<uint32_t>(total_ram_mb);
    flags.force_unlock_override = force_override ? 1 : 0;

    engine_set_capabilities(session->engine, flags);
    const uint32_t hw_slots = aether::hal::compute_hw_decoder_pool_capacity(
        static_cast<uint32_t>(std::max(max_hw_decoders, 1))
    );
    session->enqueue(RenderThreadCmd{.kind = RenderCmdKind::UpdateMaxHwSlots, .width = hw_slots});
    session->enqueue(RenderThreadCmd{.kind = RenderCmdKind::RequestRedraw});
    return static_cast<jint>(engine_get_capabilities(session->engine).tier);
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeAttachSurface(
    JNIEnv* env, jobject, jlong ptr, jobject jsurface, jint width, jint height
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    ANativeWindow* win = jsurface ? ANativeWindow_fromSurface(env, jsurface) : nullptr;
    SyncAck ack;
    session->enqueue(RenderThreadCmd{
        .kind = RenderCmdKind::AttachWindow,
        .window = win,
        .width = width > 0 ? static_cast<uint32_t>(width) : 0u,
        .height = height > 0 ? static_cast<uint32_t>(height) : 0u,
        .ack = &ack,
    });
    ack.wait();
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeResizeSurface(
    JNIEnv*, jobject, jlong ptr, jint width, jint height
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    session->enqueue(RenderThreadCmd{
        .kind = RenderCmdKind::ResizeViewport,
        .width = width > 0 ? static_cast<uint32_t>(width) : 0u,
        .height = height > 0 ? static_cast<uint32_t>(height) : 0u,
    });
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeDetachSurface(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    SyncAck ack;
    session->enqueue(RenderThreadCmd{.kind = RenderCmdKind::DetachWindow, .ack = &ack});
    ack.wait();
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeSetPlaying(
    JNIEnv*, jobject, jlong ptr, jboolean playing
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    session->enqueue(RenderThreadCmd{
        .kind = RenderCmdKind::SetPlaying,
        .playing = playing != JNI_FALSE,
    });
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeSeekTo(
    JNIEnv*, jobject, jlong ptr, jlong time_us
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    session->enqueue(RenderThreadCmd{
        .kind = RenderCmdKind::SetPlayhead,
        .time_us = static_cast<int64_t>(time_us),
    });
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeRequestRedraw(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    session->enqueue(RenderThreadCmd{.kind = RenderCmdKind::RequestRedraw});
}

JNIEXPORT jfloat JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeGetFps(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return 0.0f;
    return session->measured_fps.load();
}

JNIEXPORT jlong JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeGetPlayheadUs(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return 0;
    return static_cast<jlong>(session->atomic_playhead_us.load(std::memory_order_relaxed));
}

JNIEXPORT jboolean JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeIsPlaying(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return JNI_FALSE;
    return session->atomic_playing.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeSetLoopDurationUs(
    JNIEnv*, jobject, jlong ptr, jlong duration_us
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    const int64_t clamped = duration_us >= 100'000 ? static_cast<int64_t>(duration_us) : 100'000;
    session->atomic_loop_duration_us.store(clamped, std::memory_order_relaxed);
    if (session->audio_engine) {
        session->audio_engine->set_loop_duration_us(clamped);
    }
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeUploadAssetBitmap(
    JNIEnv* env, jobject, jlong ptr, jlong asset_key56, jobject jbitmap
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session || !jbitmap) return;

    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, jbitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width == 0 || info.height == 0) {
        return;
    }
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, jbitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) {
        return;
    }
    RenderThreadCmd cmd{};
    cmd.kind = RenderCmdKind::UploadAssetRgba;
    cmd.asset_key56 = static_cast<uint64_t>(asset_key56);
    cmd.width = info.width;
    cmd.height = info.height;
    cmd.stride = info.stride;
    const size_t total_bytes = static_cast<size_t>(info.stride) * info.height;
    cmd.rgba_pixels.resize(total_bytes);
    std::memcpy(cmd.rgba_pixels.data(), pixels, total_bytes);
    AndroidBitmap_unlockPixels(env, jbitmap);

    session->enqueue(std::move(cmd));
}

JNIEXPORT jlongArray JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeProbeMediaFd(
    JNIEnv* env, jobject, jint owned_fd
) {
    const aether::hal::ProbedMediaInfo info = aether::hal::probe_media_fd(static_cast<int>(owned_fd));
    jlong values[9] = {
        info.ok ? 1LL : 0LL,
        info.has_video ? 1LL : 0LL,
        info.has_audio ? 1LL : 0LL,
        static_cast<jlong>(info.duration_us),
        static_cast<jlong>(info.width),
        static_cast<jlong>(info.height),
        static_cast<jlong>(info.color_space),
        static_cast<jlong>(info.transfer_func),
        static_cast<jlong>(info.rotation_deg),
    };
    jlongArray out = env->NewLongArray(9);
    if (out) {
        env->SetLongArrayRegion(out, 0, 9, values);
    }
    return out;
}

JNIEXPORT jboolean JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeDecodeAudioAssetFd(
    JNIEnv*, jobject, jlong engine_handle_ptr, jlong asset_key56, jint owned_fd
) {
    auto* eng = reinterpret_cast<EngineHandle*>(static_cast<uintptr_t>(engine_handle_ptr));
    if (!eng) {
        if (owned_fd >= 0) ::close(owned_fd);
        return JNI_FALSE;
    }
    const bool ok = aether::hal::decode_audio_fd_to_engine(
        static_cast<int>(owned_fd),
        eng,
        static_cast<uint64_t>(asset_key56),
        nullptr
    );
    engine_destroy(eng);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeClearMediaResources(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    SyncAck ack;
    session->enqueue(RenderThreadCmd{.kind = RenderCmdKind::ClearMediaResources, .ack = &ack});
    ack.wait();
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeInvalidateAssetDecoder(
    JNIEnv*, jobject, jlong ptr, jlong asset_key56
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    session->enqueue(RenderThreadCmd{
        .kind = RenderCmdKind::InvalidateAssetDecoder,
        .asset_key56 = static_cast<uint64_t>(asset_key56),
    });
}

JNIEXPORT jboolean JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeGenerateProxyFd(
    JNIEnv* env,
    jobject,
    jint owned_fd,
    jstring joutput_path,
    jint target_short_edge,
    jint crf,
    jobject jcallback
) {
    if (!joutput_path || owned_fd < 0) {
        if (owned_fd >= 0) ::close(static_cast<int>(owned_fd));
        return JNI_FALSE;
    }
    const char* utf = env->GetStringUTFChars(joutput_path, nullptr);
    std::string out_path = utf ? utf : "";
    if (utf) env->ReleaseStringUTFChars(joutput_path, utf);
    if (out_path.empty()) {
        ::close(static_cast<int>(owned_fd));
        return JNI_FALSE;
    }

    struct ProxyCbState {
        JNIEnv* env = nullptr;
        jobject cb = nullptr;
        jmethodID mid = nullptr;
    };
    ProxyCbState cb_state{env, jcallback, nullptr};
    aether::hal::ProxyProgressFn cb_fn = nullptr;
    if (jcallback) {
        jclass cls = env->GetObjectClass(jcallback);
        if (cls) {
            cb_state.mid = env->GetMethodID(cls, "onProgress", "(I)Z");
            env->DeleteLocalRef(cls);
        }
        if (cb_state.mid) {
            cb_fn = [](int pct, void* ud) -> bool {
                auto* st = static_cast<ProxyCbState*>(ud);
                const jboolean keep =
                    st->env->CallBooleanMethod(st->cb, st->mid, static_cast<jint>(pct));
                if (st->env->ExceptionCheck()) {
                    st->env->ExceptionClear();
                    return false;
                }
                return keep != JNI_FALSE;
            };
        }
    }

    const bool ok = aether::hal::generate_all_intra_proxy_fd(
        static_cast<int>(owned_fd),
        out_path,
        static_cast<uint32_t>(std::max(target_short_edge, 144)),
        static_cast<uint32_t>(std::clamp(crf, 12, 32)),
        nullptr,
        cb_fn,
        &cb_state
    );
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeExtractThumbnailsFd(
    JNIEnv* env,
    jobject,
    jint owned_fd,
    jint max_frames,
    jint target_height
) {
    if (owned_fd < 0) return nullptr;
    const auto strip = aether::hal::extract_video_thumbnails_fd(
        static_cast<int>(owned_fd),
        static_cast<uint32_t>(std::clamp(max_frames, 1, 16)),
        static_cast<uint32_t>(std::clamp(target_height, 32, 180))
    );
    if (!strip.ok || strip.rgba_frames.empty()) {
        return nullptr;
    }

    const size_t total_len = 12u + strip.rgba_frames.size();
    jbyteArray out = env->NewByteArray(static_cast<jsize>(total_len));
    if (!out) return nullptr;

    uint32_t header[3] = {strip.thumb_width, strip.thumb_height, strip.frame_count};
    env->SetByteArrayRegion(out, 0, 12, reinterpret_cast<const jbyte*>(header));
    env->SetByteArrayRegion(
        out,
        12,
        static_cast<jsize>(strip.rgba_frames.size()),
        reinterpret_cast<const jbyte*>(strip.rgba_frames.data())
    );
    return out;
}

JNIEXPORT jstring JNICALL
Java_id_ryzaru_effect_bridge_ExportBridge_nativeRunExport(
    JNIEnv* env,
    jobject,
    jlong engine_handle_ptr,
    jstring jtemp_mp4_path,
    jint export_width,
    jint export_height,
    jint fps,
    jlong duration_us,
    jlongArray jimage_keys,
    jobject jasset_provider,
    jobject jcallback
) {
    aether::android::init_media_manager_jni_cache(env);
    aether::android::ExportRequest req{};
    req.engine = reinterpret_cast<EngineHandle*>(static_cast<uintptr_t>(engine_handle_ptr));
    if (jtemp_mp4_path) {
        const char* utf = env->GetStringUTFChars(jtemp_mp4_path, nullptr);
        if (utf) {
            req.temp_mp4_path = utf;
            env->ReleaseStringUTFChars(jtemp_mp4_path, utf);
        }
    }
    req.width = export_width > 0 ? static_cast<uint32_t>(export_width) : 1080u;
    req.height = export_height > 0 ? static_cast<uint32_t>(export_height) : 1920u;
    req.fps = fps > 0 ? static_cast<uint32_t>(fps) : 30u;
    req.duration_us = duration_us > 0 ? static_cast<int64_t>(duration_us) : 1'000'000LL;
    if (jimage_keys) {
        const jsize len = env->GetArrayLength(jimage_keys);
        if (len > 0) {
            std::vector<jlong> tmp(static_cast<size_t>(len));
            env->GetLongArrayRegion(jimage_keys, 0, len, tmp.data());
            req.image_asset_keys.reserve(static_cast<size_t>(len));
            for (jlong k : tmp) {
                req.image_asset_keys.push_back(static_cast<uint64_t>(k));
            }
        }
    }
    req.asset_provider_global = jasset_provider ? env->NewGlobalRef(jasset_provider) : nullptr;
    req.callback_global = jcallback ? env->NewGlobalRef(jcallback) : nullptr;

    const std::string err = aether::android::run_wysiwyg_export(g_jvm, req);
    return err.empty() ? nullptr : env->NewStringUTF(err.c_str());
}

}  // extern "C"
