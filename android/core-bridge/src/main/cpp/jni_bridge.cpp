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
#include <cstring>
#include <mutex>
#include <thread>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AetherJNI", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AetherJNI", __VA_ARGS__)

namespace {

struct NativeSession {
    EngineHandle* engine = nullptr;
    aether::hal::Gles3Executor executor;

    std::mutex surface_mutex;
    ANativeWindow* window = nullptr;
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    EGLConfig config = nullptr;
    uint32_t width = 0;
    uint32_t height = 0;

    std::atomic<bool> running{false};
    std::atomic<float> measured_fps{0.0f};
    std::thread render_thread;

    void destroy_egl_surface_locked() {
        if (display != EGL_NO_DISPLAY) {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if (surface != EGL_NO_SURFACE) {
                eglDestroySurface(display, surface);
                surface = EGL_NO_SURFACE;
            }
        }
    }

    void destroy_egl_locked() {
        executor.shutdown();
        destroy_egl_surface_locked();
        if (display != EGL_NO_DISPLAY) {
            if (context != EGL_NO_CONTEXT) {
                eglDestroyContext(display, context);
                context = EGL_NO_CONTEXT;
            }
            eglTerminate(display);
            display = EGL_NO_DISPLAY;
        }
        if (window) {
            ANativeWindow_release(window);
            window = nullptr;
        }
    }

    bool init_egl_for_window_locked(ANativeWindow* win) {
        if (display == EGL_NO_DISPLAY) {
            display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
            if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) {
                LOGE("eglInitialize failed");
                return false;
            }
            constexpr EGLint kAttribs[] = {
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
            if (!eglChooseConfig(display, kAttribs, &config, 1, &num_cfg) || num_cfg < 1) {
                LOGE("eglChooseConfig failed");
                return false;
            }
            constexpr EGLint kCtxAttribs[] = {
                EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL_NONE
            };
            context = eglCreateContext(display, config, EGL_NO_CONTEXT, kCtxAttribs);
            if (context == EGL_NO_CONTEXT) {
                LOGE("eglCreateContext failed");
                return false;
            }
        }
        destroy_egl_surface_locked();
        surface = eglCreateWindowSurface(display, config, win, nullptr);
        if (surface == EGL_NO_SURFACE) {
            LOGE("eglCreateWindowSurface failed");
            return false;
        }
        if (!eglMakeCurrent(display, surface, surface, context)) {
            LOGE("eglMakeCurrent failed");
            return false;
        }
        return executor.initialize();
    }

    void start_loop() {
        running.store(true);
        render_thread = std::thread([this]() {
            const auto start_tp = std::chrono::steady_clock::now();
            auto fps_window_start = start_tp;
            uint32_t frames_in_window = 0;

            while (running.load()) {
                bool drew_frame = false;
                {
                    std::lock_guard<std::mutex> lock(surface_mutex);
                    if (window != nullptr && width > 0 && height > 0) {
                        if (surface == EGL_NO_SURFACE) {
                            init_egl_for_window_locked(window);
                        }
                        if (surface != EGL_NO_SURFACE) {
                            const auto now = std::chrono::steady_clock::now();
                            const auto elapsed = std::chrono::duration_cast<std::chrono::microseconds>(
                                now - start_tp
                            ).count();
                            RenderPlanSlice plan = engine_plan_frame(engine, elapsed, width, height, 0);
                            executor.execute(plan, width, height);
                            engine_free_plan(plan);
                            eglSwapBuffers(display, surface);
                            drew_frame = true;
                        }
                    }
                }
                if (drew_frame) {
                    ++frames_in_window;
                    const auto now = std::chrono::steady_clock::now();
                    const auto win_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                        now - fps_window_start
                    ).count();
                    if (win_ms >= 500) {
                        measured_fps.store(
                            static_cast<float>(frames_in_window) * 1000.0f / static_cast<float>(win_ms)
                        );
                        frames_in_window = 0;
                        fps_window_start = now;
                    }
                } else {
                    std::this_thread::sleep_for(std::chrono::milliseconds(16));
                }
            }
            std::lock_guard<std::mutex> lock(surface_mutex);
            destroy_egl_locked();
        });
    }

    void stop_loop() {
        running.store(false);
        if (render_thread.joinable()) {
            render_thread.join();
        }
    }
};

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeCreate(JNIEnv*, jobject) {
    auto* session = new NativeSession();
    session->engine = engine_create();
    session->start_loop();
    LOGI("AetherFX NativeSession created");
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
    std::lock_guard<std::mutex> lock(session->surface_mutex);
    session->destroy_egl_surface_locked();
    if (session->window) {
        ANativeWindow_release(session->window);
        session->window = nullptr;
    }
    if (jsurface) {
        session->window = ANativeWindow_fromSurface(env, jsurface);
        session->width = static_cast<uint32_t>(width);
        session->height = static_cast<uint32_t>(height);
    }
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeResizeSurface(
    JNIEnv*, jobject, jlong ptr, jint width, jint height
) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    std::lock_guard<std::mutex> lock(session->surface_mutex);
    session->width = static_cast<uint32_t>(width);
    session->height = static_cast<uint32_t>(height);
}

JNIEXPORT void JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeDetachSurface(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return;
    // Synchronous barrier: guarantees EGLSurface & ANativeWindow are released before returning to Android!
    std::lock_guard<std::mutex> lock(session->surface_mutex);
    session->destroy_egl_surface_locked();
    if (session->window) {
        ANativeWindow_release(session->window);
        session->window = nullptr;
    }
    session->width = 0;
    session->height = 0;
}

JNIEXPORT jfloat JNICALL
Java_id_ryzaru_effect_bridge_EngineSession_nativeGetFps(JNIEnv*, jobject, jlong ptr) {
    auto* session = reinterpret_cast<NativeSession*>(ptr);
    if (!session) return 0.0f;
    return session->measured_fps.load();
}

}  // extern "C"
