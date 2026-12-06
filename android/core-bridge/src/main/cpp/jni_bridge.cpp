#include "engine_ffi.h"
#include "hal/gles3_executor.hpp"

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <jni.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <thread>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AetherJNI", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AetherJNI", __VA_ARGS__)

namespace {

/**
 * Owns Rust EngineHandle, C++20 Gles3Executor, and a dedicated render_thread.
 * Invariant: 100% of EGL and OpenGL ES calls are strictly confined to render_thread,
 * and eglTerminate() is NEVER called on EGL_DEFAULT_DISPLAY (shared with Android HWUI).
 */
struct NativeSession {
    EngineHandle* engine = nullptr;
    aether::hal::Gles3Executor executor;

    // Shared synchronization state between Android UI thread and render_thread
    std::mutex state_mutex;
    std::condition_variable state_cv;
    std::condition_variable ack_cv;

    bool running = false;
    ANativeWindow* desired_window = nullptr;  // Ownership transferred to render_thread
    uint32_t desired_width = 0;
    uint32_t desired_height = 0;
    uint64_t desired_serial = 0;
    uint64_t applied_serial = 0;

    // Render-thread-only state (never touched from UI thread)
    ANativeWindow* active_window = nullptr;
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    EGLConfig config = nullptr;

    std::atomic<float> measured_fps{0.0f};
    std::thread render_thread;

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
                executor.shutdown();
            }
        }
        destroy_egl_surface_on_render_thread();
        if (display != EGL_NO_DISPLAY) {
            if (context != EGL_NO_CONTEXT) {
                // Destroying the EGLContext frees any remaining GL objects belonging to it.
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
        // Fallback for Android 9 drivers that reject ALPHA_SIZE=8 + EGL_RECORDABLE_ANDROID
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
        return executor.initialize();
    }

    void start_loop() {
        {
            std::lock_guard<std::mutex> lock(state_mutex);
            running = true;
        }
        render_thread = std::thread([this]() {
            const auto start_tp = std::chrono::steady_clock::now();
            auto fps_window_start = start_tp;
            uint32_t frames_in_window = 0;

            while (true) {
                uint32_t frame_w = 0;
                uint32_t frame_h = 0;
                bool surface_changed = false;

                {
                    std::unique_lock<std::mutex> lock(state_mutex);
                    state_cv.wait(lock, [this]() {
                        return !running
                            || applied_serial != desired_serial
                            || (active_window != nullptr && desired_width > 0 && desired_height > 0);
                    });

                    if (!running) {
                        break;
                    }

                    if (applied_serial != desired_serial) {
                        // Detach previous EGLSurface and release old ANativeWindow strictly on render_thread
                        destroy_egl_surface_on_render_thread();
                        if (active_window != nullptr) {
                            ANativeWindow_release(active_window);
                            active_window = nullptr;
                        }
                        active_window = desired_window;
                        desired_window = nullptr;
                        applied_serial = desired_serial;
                        surface_changed = true;
                        ack_cv.notify_all();
                    }

                    frame_w = desired_width;
                    frame_h = desired_height;
                }

                if (active_window == nullptr || frame_w == 0 || frame_h == 0) {
                    continue;
                }

                if (surface == EGL_NO_SURFACE || surface_changed) {
                    if (!init_egl_for_window_on_render_thread(active_window)) {
                        std::this_thread::sleep_for(std::chrono::milliseconds(32));
                        continue;
                    }
                }

                const auto now = std::chrono::steady_clock::now();
                const auto elapsed = std::chrono::duration_cast<std::chrono::microseconds>(
                    now - start_tp
                ).count();

                RenderPlanSlice plan = engine_plan_frame(engine, elapsed, frame_w, frame_h, 0);
                executor.execute(plan, frame_w, frame_h);
                engine_free_plan(plan);

                if (!eglSwapBuffers(display, surface)) {
                    const EGLint err = eglGetError();
                    LOGE("eglSwapBuffers failed (err=0x%x)", err);
                    if (err == EGL_BAD_SURFACE || err == EGL_BAD_NATIVE_WINDOW || err == EGL_CONTEXT_LOST) {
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

            std::lock_guard<std::mutex> lock(state_mutex);
            if (active_window != nullptr) {
                ANativeWindow_release(active_window);
                active_window = nullptr;
            }
            if (desired_window != nullptr) {
                ANativeWindow_release(desired_window);
                desired_window = nullptr;
            }
            applied_serial = desired_serial;
            ack_cv.notify_all();
        });
    }

    void stop_loop() {
        {
            std::lock_guard<std::mutex> lock(state_mutex);
            running = false;
        }
        state_cv.notify_all();
        if (render_thread.joinable()) {
            render_thread.join();
        }
    }

    void update_surface_sync(ANativeWindow* new_win, uint32_t w, uint32_t h) {
        std::unique_lock<std::mutex> lock(state_mutex);
        if (!running) {
            if (new_win != nullptr) {
                ANativeWindow_release(new_win);
            }
            return;
        }
        if (desired_window != nullptr) {
            ANativeWindow_release(desired_window);
        }
        desired_window = new_win;
        desired_width = w;
        desired_height = h;
        const uint64_t target_serial = ++desired_serial;
        state_cv.notify_one();
        // Synchronous barrier so surfaceDestroyed never returns while EGL still holds ANativeWindow.
        ack_cv.wait(lock, [this, target_serial]() {
            return !running || applied_serial >= target_serial;
        });
    }
};

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeCreate(
    JNIEnv*, jobject, jlong engine_handle_ptr
) {
    auto* session = new NativeSession();
    session->engine = engine_handle_ptr != 0
        ? reinterpret_cast<EngineHandle*>(static_cast<uintptr_t>(engine_handle_ptr))
        : engine_create();
    session->start_loop();
    LOGI("AetherFX NativeSession created (shared=%d)", engine_handle_ptr != 0 ? 1 : 0);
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
    return static_cast<jint>(engine_get_capabilities(session->engine).tier);
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeAttachSurface(
    JNIEnv* env, jobject, jlong ptr, jobject jsurface, jint width, jint height
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    ANativeWindow* win = jsurface ? ANativeWindow_fromSurface(env, jsurface) : nullptr;
    session->update_surface_sync(
        win,
        width > 0 ? static_cast<uint32_t>(width) : 0u,
        height > 0 ? static_cast<uint32_t>(height) : 0u
    );
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeResizeSurface(
    JNIEnv*, jobject, jlong ptr, jint width, jint height
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    {
        std::lock_guard<std::mutex> lock(session->state_mutex);
        session->desired_width = width > 0 ? static_cast<uint32_t>(width) : 0u;
        session->desired_height = height > 0 ? static_cast<uint32_t>(height) : 0u;
    }
    session->state_cv.notify_one();
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeDetachSurface(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    session->update_surface_sync(nullptr, 0u, 0u);
}

JNIEXPORT jfloat JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeGetFps(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return 0.0f;
    return session->measured_fps.load();
}

}  // extern "C"
