#include "android_export_runner.hpp"
#include "android_media_manager.hpp"
#include "hal/ffmpeg_media.hpp"
#include "hal/gles3_executor.hpp"

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <android/log.h>
#include <android/native_window.h>
#include <fcntl.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>
#include <media/NdkMediaMuxer.h>
#include <unistd.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <unordered_set>
#include <vector>

#ifndef EGL_RECORDABLE_ANDROID
#define EGL_RECORDABLE_ANDROID 0x3142
#endif

#define EXP_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AetherExport", __VA_ARGS__)
#define EXP_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AetherExport", __VA_ARGS__)

namespace aether::android {

namespace {

using EglPresentationTimeFn = EGLBoolean (*)(EGLDisplay, EGLSurface, EGLnsecsANDROID);

struct CallbackBridge {
    JNIEnv* env = nullptr;
    jobject obj = nullptr;
    jmethodID mid_progress = nullptr;
    jmethodID mid_cancelled = nullptr;
    int last_pct = -1;

    bool init(JNIEnv* jni_env, jobject cb_obj) {
        env = jni_env;
        obj = cb_obj;
        if (!env || !obj) return false;
        jclass cls = env->GetObjectClass(obj);
        if (!cls) return false;
        mid_progress = env->GetMethodID(cls, "onProgress", "(III)V");
        mid_cancelled = env->GetMethodID(cls, "isCancelled", "()Z");
        env->DeleteLocalRef(cls);
        return mid_progress != nullptr && mid_cancelled != nullptr;
    }

    void report(int pct, int cur_frame, int total_frames) {
        if (!env || !obj || !mid_progress) return;
        const int clamped = std::clamp(pct, 0, 100);
        if (clamped == last_pct && cur_frame < total_frames) return;
        last_pct = clamped;
        env->CallVoidMethod(obj, mid_progress, clamped, cur_frame, total_frames);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    bool is_cancelled() {
        if (!env || !obj || !mid_cancelled) return false;
        const jboolean res = env->CallBooleanMethod(obj, mid_cancelled);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        return res != JNI_FALSE;
    }
};

struct PendingMuxSample {
    bool is_video = true;
    std::vector<uint8_t> data;
    AMediaCodecBufferInfo info{};
};

struct HwExportResult {
    bool hardware_setup_failed = false;
    bool cancelled = false;
    bool ok = false;
    std::string error;
};

uint32_t choose_video_bitrate(uint32_t w, uint32_t h, uint32_t fps) {
    const uint64_t pixels_per_sec = static_cast<uint64_t>(w) * h * fps;
    if (pixels_per_sec >= 1920ULL * 1080ULL * 50ULL) return 18'000'000u;
    if (pixels_per_sec >= 1920ULL * 1080ULL * 24ULL) return 12'000'000u;
    if (pixels_per_sec >= 1280ULL * 720ULL * 24ULL) return 8'000'000u;
    return 4'500'000u;
}

/// Ensures any reversed video clip gets a temporary high-bitrate full-export-res All-Intra (-g 1)
/// source file during export (spec_03 §7.2), while forward clips stay strictly on original_uri.
void ensure_export_reverse_intra_caches(
    AndroidMediaManager& media_mgr,
    const ActiveVideoRequest* reqs,
    size_t count,
    uint32_t export_short_edge,
    const std::string& base_mp4_path,
    std::unordered_set<uint64_t>& prepared_assets,
    std::vector<std::string>& temp_files
) {
    for (size_t i = 0; i < count; ++i) {
        if (reqs[i].is_reversed == 0) continue;
        const uint64_t akey = reqs[i].asset_key56 & 0x00FFFFFFFFFFFFFFULL;
        if (!prepared_assets.insert(akey).second) continue;

        const int orig_fd = media_mgr.open_source_fd(akey, false);
        if (orig_fd < 0) continue;

        const std::string rev_path = base_mp4_path + ".rev_" + std::to_string(akey) + ".mp4";
        const uint32_t target_edge = std::clamp(export_short_edge, 540u, 2160u);
        if (aether::hal::generate_all_intra_proxy_fd(orig_fd, rev_path, target_edge, 16u)) {
            media_mgr.bind_override_path(akey, rev_path);
            temp_files.push_back(rev_path);
            EXP_LOGI("Prepared export high-bitrate reverse intra cache: %s", rev_path.c_str());
        } else {
            std::remove(rev_path.c_str());
        }
    }
}

HwExportResult try_hardware_export(
    JavaVM* jvm,
    const ExportRequest& req,
    CallbackBridge& cb
) {
    HwExportResult result{};

    const uint32_t w = std::max<uint32_t>(16u, req.width & ~1u);
    const uint32_t h = std::max<uint32_t>(16u, req.height & ~1u);
    const uint32_t fps = std::clamp(req.fps, 1u, 120u);
    const int64_t dur_us = std::max<int64_t>(req.duration_us, 100'000);
    const uint32_t total_frames = static_cast<uint32_t>(
        std::max<int64_t>(1, (dur_us * static_cast<int64_t>(fps) + 999'999LL) / 1'000'000LL)
    );
    const uint32_t video_bitrate = choose_video_bitrate(w, h, fps);
    constexpr uint32_t kAudioSr = 48'000;
    constexpr uint32_t kAudioBitrate = 192'000;
    constexpr size_t kAudioChunkFrames = 1024;

    AMediaCodec* v_enc = nullptr;
    AMediaCodec* a_enc = nullptr;
    ANativeWindow* enc_window = nullptr;
    AMediaMuxer* muxer = nullptr;
    int mux_fd = -1;
    bool muxer_started = false;
    ssize_t v_track = -1;
    ssize_t a_track = -1;

    EGLDisplay display = EGL_NO_DISPLAY;
    EGLConfig config = nullptr;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface enc_surface = EGL_NO_SURFACE;
    aether::hal::Gles3Executor executor;
    std::unique_ptr<AndroidMediaManager> media_mgr;
    std::unordered_set<uint64_t> hw_rev_prepared;
    std::vector<std::string> hw_rev_temp_files;

    auto cleanup = [&]() {
        if (display != EGL_NO_DISPLAY && enc_surface != EGL_NO_SURFACE && context != EGL_NO_CONTEXT) {
            if (eglMakeCurrent(display, enc_surface, enc_surface, context)) {
                if (media_mgr) media_mgr->release_gl_resources();
                executor.shutdown();
            }
        }
        media_mgr.reset();
        for (const auto& f : hw_rev_temp_files) {
            std::remove(f.c_str());
        }
        hw_rev_temp_files.clear();
        if (display != EGL_NO_DISPLAY) {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if (enc_surface != EGL_NO_SURFACE) eglDestroySurface(display, enc_surface);
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
            // NEVER eglTerminate(EGL_DEFAULT_DISPLAY) on Android!
        }
        eglReleaseThread();

        if (v_enc) {
            AMediaCodec_stop(v_enc);
            AMediaCodec_delete(v_enc);
        }
        if (a_enc) {
            AMediaCodec_stop(a_enc);
            AMediaCodec_delete(a_enc);
        }
        if (enc_window) {
            ANativeWindow_release(enc_window);
        }
        if (muxer) {
            if (muxer_started) {
                AMediaMuxer_stop(muxer);
            }
            AMediaMuxer_delete(muxer);
        }
        if (mux_fd >= 0) {
            ::close(mux_fd);
        }
    };

    // 1. Configure Hardware H.264 Surface Encoder
    v_enc = AMediaCodec_createEncoderByType("video/avc");
    if (!v_enc) {
        result.hardware_setup_failed = true;
        cleanup();
        return result;
    }
    AMediaFormat* vfmt = AMediaFormat_new();
    AMediaFormat_setString(vfmt, AMEDIAFORMAT_KEY_MIME, "video/avc");
    AMediaFormat_setInt32(vfmt, AMEDIAFORMAT_KEY_WIDTH, static_cast<int32_t>(w));
    AMediaFormat_setInt32(vfmt, AMEDIAFORMAT_KEY_HEIGHT, static_cast<int32_t>(h));
    AMediaFormat_setInt32(vfmt, AMEDIAFORMAT_KEY_COLOR_FORMAT, 0x7F000789);  // COLOR_FormatSurface
    AMediaFormat_setInt32(vfmt, AMEDIAFORMAT_KEY_BIT_RATE, static_cast<int32_t>(video_bitrate));
    AMediaFormat_setInt32(vfmt, AMEDIAFORMAT_KEY_FRAME_RATE, static_cast<int32_t>(fps));
    AMediaFormat_setInt32(vfmt, AMEDIAFORMAT_KEY_I_FRAME_INTERVAL, 1);

    const media_status_t v_cfg =
        AMediaCodec_configure(v_enc, vfmt, nullptr, nullptr, AMEDIACODEC_CONFIGURE_FLAG_ENCODE);
    AMediaFormat_delete(vfmt);
    if (v_cfg != AMEDIA_OK || AMediaCodec_createInputSurface(v_enc, &enc_window) != AMEDIA_OK ||
        !enc_window || AMediaCodec_start(v_enc) != AMEDIA_OK) {
        EXP_LOGE("HW H.264 AMediaCodec setup failed (%d) — switching to software fallback", v_cfg);
        result.hardware_setup_failed = true;
        cleanup();
        return result;
    }

    // 2. Configure AAC Audio Encoder
    a_enc = AMediaCodec_createEncoderByType("audio/mp4a-latm");
    if (!a_enc) {
        result.hardware_setup_failed = true;
        cleanup();
        return result;
    }
    AMediaFormat* afmt = AMediaFormat_new();
    AMediaFormat_setString(afmt, AMEDIAFORMAT_KEY_MIME, "audio/mp4a-latm");
    AMediaFormat_setInt32(afmt, AMEDIAFORMAT_KEY_SAMPLE_RATE, static_cast<int32_t>(kAudioSr));
    AMediaFormat_setInt32(afmt, AMEDIAFORMAT_KEY_CHANNEL_COUNT, 2);
    AMediaFormat_setInt32(afmt, AMEDIAFORMAT_KEY_BIT_RATE, static_cast<int32_t>(kAudioBitrate));
    AMediaFormat_setInt32(afmt, AMEDIAFORMAT_KEY_AAC_PROFILE, 2);  // AACObjectLC
    AMediaFormat_setInt32(afmt, AMEDIAFORMAT_KEY_MAX_INPUT_SIZE, 16384);

    const media_status_t a_cfg =
        AMediaCodec_configure(a_enc, afmt, nullptr, nullptr, AMEDIACODEC_CONFIGURE_FLAG_ENCODE);
    AMediaFormat_delete(afmt);
    if (a_cfg != AMEDIA_OK || AMediaCodec_start(a_enc) != AMEDIA_OK) {
        EXP_LOGE("HW AAC AMediaCodec setup failed (%d) — switching to software fallback", a_cfg);
        result.hardware_setup_failed = true;
        cleanup();
        return result;
    }

    // 3. Create Dedicated Recordable EGL Context for ExportThread
    display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) {
        result.hardware_setup_failed = true;
        cleanup();
        return result;
    }
    constexpr EGLint kRecAttribs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_RECORDABLE_ANDROID, 1,
        EGL_NONE,
    };
    EGLint num_cfg = 0;
    if (!eglChooseConfig(display, kRecAttribs, &config, 1, &num_cfg) || num_cfg < 1) {
        result.hardware_setup_failed = true;
        cleanup();
        return result;
    }
    constexpr EGLint kCtxAttribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    context = eglCreateContext(display, config, EGL_NO_CONTEXT, kCtxAttribs);
    enc_surface = eglCreateWindowSurface(display, config, enc_window, nullptr);
    if (context == EGL_NO_CONTEXT || enc_surface == EGL_NO_SURFACE ||
        !eglMakeCurrent(display, enc_surface, enc_surface, context)) {
        EXP_LOGE("Export EGL surface setup failed (err=0x%x)", eglGetError());
        result.hardware_setup_failed = true;
        cleanup();
        return result;
    }

    auto egl_presentation_time = reinterpret_cast<EglPresentationTimeFn>(
        eglGetProcAddress("eglPresentationTimeANDROID")
    );

    const ShaderCatalogSlice catalog = engine_get_shader_catalog();
    if (!executor.initialize(catalog)) {
        result.error = "Failed to initialize Gles3Executor shaders for export";
        cleanup();
        return result;
    }

    // Create a second global ref for AndroidMediaManager since it deletes its own ref on teardown
    JNIEnv* env = cb.env;
    jobject provider_ref_for_mgr = req.asset_provider_global
                                       ? env->NewGlobalRef(req.asset_provider_global)
                                       : nullptr;
    const CapabilityFlags caps = engine_get_capabilities(req.engine);
    const uint32_t hw_slots =
        caps.max_hw_decoders > 2 ? static_cast<uint32_t>(caps.max_hw_decoders - 2) : 1u;
    // Export ALWAYS disables 540p preview proxies (spec_03 §7.2) so output uses full original quality.
    media_mgr = std::make_unique<AndroidMediaManager>(jvm, provider_ref_for_mgr, hw_slots, false);

    for (uint64_t img_key : req.image_asset_keys) {
        media_mgr->ensure_image_asset_loaded(img_key, 4096);
    }

    // 4. Open AMediaMuxer MP4 output
    mux_fd = ::open(req.temp_mp4_path.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (mux_fd < 0) {
        result.error = "Failed to open temporary MP4 output file";
        cleanup();
        return result;
    }
    muxer = AMediaMuxer_new(mux_fd, AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4);
    if (!muxer) {
        result.hardware_setup_failed = true;
        cleanup();
        return result;
    }

    std::vector<PendingMuxSample> pending_samples;
    auto maybe_start_muxer = [&]() {
        if (!muxer_started && v_track >= 0 && a_track >= 0) {
            if (AMediaMuxer_start(muxer) == AMEDIA_OK) {
                muxer_started = true;
                for (const auto& s : pending_samples) {
                    AMediaMuxer_writeSampleData(
                        muxer,
                        static_cast<size_t>(s.is_video ? v_track : a_track),
                        s.data.data(),
                        &s.info
                    );
                }
                pending_samples.clear();
            }
        }
    };

    bool v_eos_seen = false;
    bool a_eos_seen = false;

    auto drain_codec = [&](AMediaCodec* codec, bool is_video, bool wait_eos) {
        AMediaCodecBufferInfo info{};
        for (int spin = 0; spin < (wait_eos ? 300 : 12); ++spin) {
            const ssize_t out_idx =
                AMediaCodec_dequeueOutputBuffer(codec, &info, wait_eos ? 10'000 : 0);
            if (out_idx == AMEDIACODEC_INFO_TRY_AGAIN_LATER) {
                if (!wait_eos) break;
                if ((is_video && v_eos_seen) || (!is_video && a_eos_seen)) break;
                continue;
            }
            if (out_idx == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
                AMediaFormat* out_fmt = AMediaCodec_getOutputFormat(codec);
                if (out_fmt) {
                    if (is_video && v_track < 0) {
                        v_track = AMediaMuxer_addTrack(muxer, out_fmt);
                    } else if (!is_video && a_track < 0) {
                        a_track = AMediaMuxer_addTrack(muxer, out_fmt);
                    }
                    AMediaFormat_delete(out_fmt);
                    maybe_start_muxer();
                }
                continue;
            }
            if (out_idx >= 0) {
                size_t buf_size = 0;
                uint8_t* data =
                    AMediaCodec_getOutputBuffer(codec, static_cast<size_t>(out_idx), &buf_size);
                const bool is_cfg = (info.flags & AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG) != 0;
                const bool is_eos = (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0;

                if (data && info.size > 0 && !is_cfg) {
                    if (muxer_started) {
                        AMediaMuxer_writeSampleData(
                            muxer,
                            static_cast<size_t>(is_video ? v_track : a_track),
                            data,
                            &info
                        );
                    } else {
                        PendingMuxSample p{};
                        p.is_video = is_video;
                        p.info = info;
                        p.info.offset = 0;
                        p.data.assign(data + info.offset, data + info.offset + info.size);
                        pending_samples.push_back(std::move(p));
                    }
                }
                AMediaCodec_releaseOutputBuffer(codec, static_cast<size_t>(out_idx), false);
                if (is_eos) {
                    if (is_video) v_eos_seen = true;
                    else a_eos_seen = true;
                    break;
                }
            }
        }
    };

    // Audio pump helper (pulls lock-free 48kHz stereo PCM from Rust audio-dsp)
    int64_t total_audio_frames_fed = 0;
    const int64_t target_audio_frames =
        (dur_us * static_cast<int64_t>(kAudioSr) + 999'999LL) / 1'000'000LL;
    bool audio_input_eos = false;
    std::vector<float> audio_f32(kAudioChunkFrames * 2, 0.0f);
    std::vector<int16_t> audio_i16(kAudioChunkFrames * 2, 0);

    auto pump_audio_up_to = [&](int64_t target_time_us, bool finish_all) {
        while (!audio_input_eos) {
            const int64_t cur_audio_us = (total_audio_frames_fed * 1'000'000LL) / kAudioSr;
            if (!finish_all && cur_audio_us > target_time_us + 150'000) {
                break;
            }
            const ssize_t in_idx = AMediaCodec_dequeueInputBuffer(a_enc, finish_all ? 5'000 : 0);
            if (in_idx < 0) {
                drain_codec(a_enc, false, false);
                if (!finish_all) break;
                continue;
            }
            if (total_audio_frames_fed >= target_audio_frames) {
                AMediaCodec_queueInputBuffer(
                    a_enc, static_cast<size_t>(in_idx), 0, 0,
                    static_cast<uint64_t>(cur_audio_us), AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM
                );
                audio_input_eos = true;
                break;
            }
            const size_t chunk = static_cast<size_t>(
                std::min<int64_t>(kAudioChunkFrames, target_audio_frames - total_audio_frames_fed)
            );
            engine_mix_audio_pcm(req.engine, cur_audio_us, kAudioSr, chunk, audio_f32.data());
            for (size_t i = 0; i < chunk * 2; ++i) {
                const float clamped = std::clamp(audio_f32[i], -1.0f, 1.0f);
                audio_i16[i] = static_cast<int16_t>(std::lround(clamped * 32767.0f));
            }
            size_t cap = 0;
            uint8_t* dst = AMediaCodec_getInputBuffer(a_enc, static_cast<size_t>(in_idx), &cap);
            const size_t byte_len = std::min(cap, chunk * 2 * sizeof(int16_t));
            if (dst && byte_len > 0) {
                std::memcpy(dst, audio_i16.data(), byte_len);
            }
            AMediaCodec_queueInputBuffer(
                a_enc, static_cast<size_t>(in_idx), 0, byte_len,
                static_cast<uint64_t>(cur_audio_us), 0
            );
            total_audio_frames_fed += static_cast<int64_t>(chunk);
            drain_codec(a_enc, false, false);
        }
    };

    // 5. Deterministic Frame Render Loop (exact WYSIWYG RenderPlan, is_export = 1)
    ActiveVideoRequest video_reqs[16]{};
    for (uint32_t frame_idx = 0; frame_idx < total_frames; ++frame_idx) {
        if (cb.is_cancelled()) {
            result.cancelled = true;
            cleanup();
            std::remove(req.temp_mp4_path.c_str());
            return result;
        }

        const int64_t t_us = (static_cast<int64_t>(frame_idx) * 1'000'000LL) / fps;
        const size_t v_count = engine_collect_active_video_requests(
            req.engine, t_us, video_reqs, 16
        );
        const size_t clamped_v = std::min<size_t>(v_count, 16);
        ensure_export_reverse_intra_caches(
            *media_mgr, video_reqs, clamped_v, std::min(w, h), req.temp_mp4_path,
            hw_rev_prepared, hw_rev_temp_files
        );
        media_mgr->prepare_video_frames(video_reqs, clamped_v, true);

        RenderPlanSlice plan = engine_plan_frame(req.engine, t_us, w, h, 1);
        executor.execute(plan, w, h, media_mgr.get());
        engine_free_plan(plan);

        if (egl_presentation_time) {
            egl_presentation_time(
                display, enc_surface, static_cast<EGLnsecsANDROID>(t_us) * 1000LL
            );
        }
        if (!eglSwapBuffers(display, enc_surface)) {
            EXP_LOGE("Export eglSwapBuffers failed at frame %u (err=0x%x)", frame_idx, eglGetError());
            result.hardware_setup_failed = (frame_idx == 0);
            result.error = "EGL swap failed during hardware export";
            cleanup();
            return result;
        }

        drain_codec(v_enc, true, false);
        pump_audio_up_to(t_us, false);
        drain_codec(a_enc, false, false);

        const int pct = static_cast<int>(((frame_idx + 1) * 98ULL) / total_frames);
        cb.report(pct, static_cast<int>(frame_idx + 1), static_cast<int>(total_frames));
    }

    // 6. Signal EOS & Drain Remaining Video + Audio Packets
    AMediaCodec_signalEndOfInputStream(v_enc);
    pump_audio_up_to(dur_us, true);
    for (int round = 0; round < 200 && (!v_eos_seen || !a_eos_seen); ++round) {
        if (!v_eos_seen) drain_codec(v_enc, true, true);
        if (!a_eos_seen) drain_codec(a_enc, false, true);
        maybe_start_muxer();
    }

    result.ok = muxer_started;
    if (!result.ok) {
        result.hardware_setup_failed = true;
        result.error = "Hardware muxer never received both A/V tracks";
    }
    cleanup();
    if (result.ok) {
        cb.report(100, static_cast<int>(total_frames), static_cast<int>(total_frames));
        EXP_LOGI("Hardware WYSIWYG MP4 export succeeded (%ux%u @ %ufps, %u frames)",
                 w, h, fps, total_frames);
    }
    return result;
}

std::string run_software_fallback_export(
    JavaVM* jvm,
    const ExportRequest& req,
    CallbackBridge& cb
) {
    const uint32_t w = std::max<uint32_t>(16u, req.width & ~1u);
    const uint32_t h = std::max<uint32_t>(16u, req.height & ~1u);
    const uint32_t fps = std::clamp(req.fps, 1u, 120u);
    const int64_t dur_us = std::max<int64_t>(req.duration_us, 100'000);
    const uint32_t total_frames = static_cast<uint32_t>(
        std::max<int64_t>(1, (dur_us * static_cast<int64_t>(fps) + 999'999LL) / 1'000'000LL)
    );
    constexpr uint32_t kAudioSr = 48'000;

    EXP_LOGI("Starting FFmpeg libx264+AAC software fallback export (%ux%u @ %ufps)", w, h, fps);

    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) {
        return "Software fallback: eglInitialize failed";
    }
    constexpr EGLint kPbufCfg[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_NONE,
    };
    EGLConfig config = nullptr;
    EGLint num_cfg = 0;
    if (!eglChooseConfig(display, kPbufCfg, &config, 1, &num_cfg) || num_cfg < 1) {
        eglReleaseThread();
        return "Software fallback: eglChooseConfig failed";
    }
    constexpr EGLint kPbufAttribs[] = {EGL_WIDTH, 16, EGL_HEIGHT, 16, EGL_NONE};
    constexpr EGLint kCtxAttribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    EGLSurface pbuf = eglCreatePbufferSurface(display, config, kPbufAttribs);
    EGLContext ctx = eglCreateContext(display, config, EGL_NO_CONTEXT, kCtxAttribs);
    if (pbuf == EGL_NO_SURFACE || ctx == EGL_NO_CONTEXT || !eglMakeCurrent(display, pbuf, pbuf, ctx)) {
        if (pbuf != EGL_NO_SURFACE) eglDestroySurface(display, pbuf);
        if (ctx != EGL_NO_CONTEXT) eglDestroyContext(display, ctx);
        eglReleaseThread();
        return "Software fallback: EGL pbuffer context creation failed";
    }

    aether::hal::Gles3Executor executor;
    std::unique_ptr<AndroidMediaManager> media_mgr;
    aether::hal::SoftwareMp4Exporter exporter;
    std::string err;

    std::unordered_set<uint64_t> sw_rev_prepared;
    std::vector<std::string> sw_rev_temp_files;

    auto cleanup = [&]() {
        if (media_mgr) media_mgr->release_gl_resources();
        media_mgr.reset();
        for (const auto& f : sw_rev_temp_files) {
            std::remove(f.c_str());
        }
        sw_rev_temp_files.clear();
        executor.shutdown();
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        eglDestroySurface(display, pbuf);
        eglDestroyContext(display, ctx);
        eglReleaseThread();
    };

    if (!executor.initialize(engine_get_shader_catalog())) {
        cleanup();
        return "Software fallback: shader init failed";
    }

    jobject provider_ref = req.asset_provider_global
                               ? cb.env->NewGlobalRef(req.asset_provider_global)
                               : nullptr;
    // Software export also bypasses 540p preview proxies (spec_03 §7.2)
    media_mgr = std::make_unique<AndroidMediaManager>(jvm, provider_ref, 1u, false);
    for (uint64_t img_key : req.image_asset_keys) {
        media_mgr->ensure_image_asset_loaded(img_key, 4096);
    }

    if (!exporter.open(
            req.temp_mp4_path, w, h, fps, choose_video_bitrate(w, h, fps), kAudioSr, 192'000
        )) {
        cleanup();
        return "Software fallback: failed to open FFmpeg MP4 exporter";
    }

    std::vector<uint8_t> rgba(static_cast<size_t>(w) * h * 4);
    std::vector<float> audio_f32(2048 * 2);
    int64_t audio_frames_written = 0;
    const int64_t total_audio_frames =
        (dur_us * static_cast<int64_t>(kAudioSr) + 999'999LL) / 1'000'000LL;

    ActiveVideoRequest video_reqs[16]{};
    for (uint32_t frame_idx = 0; frame_idx < total_frames; ++frame_idx) {
        if (cb.is_cancelled()) {
            exporter.abort();
            std::remove(req.temp_mp4_path.c_str());
            cleanup();
            return "CANCELLED";
        }
        const int64_t t_us = (static_cast<int64_t>(frame_idx) * 1'000'000LL) / fps;
        const size_t v_count = engine_collect_active_video_requests(
            req.engine, t_us, video_reqs, 16
        );
        const size_t clamped_v = std::min<size_t>(v_count, 16);
        ensure_export_reverse_intra_caches(
            *media_mgr, video_reqs, clamped_v, std::min(w, h), req.temp_mp4_path,
            sw_rev_prepared, sw_rev_temp_files
        );
        media_mgr->prepare_video_frames(video_reqs, clamped_v, true);

        RenderPlanSlice plan = engine_plan_frame(req.engine, t_us, w, h, 1);
        executor.execute(plan, 0, 0, media_mgr.get());
        engine_free_plan(plan);

        // Read directly from CompTargetFbo (slot 0) and flip bottom-up OpenGL FBO rows top-down
        const uint32_t fbo = executor.fbo_handle(0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glPixelStorei(GL_PACK_ALIGNMENT, 4);
        glReadPixels(0, 0, static_cast<GLsizei>(w), static_cast<GLsizei>(h),
                     GL_RGBA, GL_UNSIGNED_BYTE, rgba.data());
        glBindFramebuffer(GL_FRAMEBUFFER, 0);

        if (!exporter.write_video_frame_rgba(rgba.data(), static_cast<int>(w * 4), true)) {
            err = "Software fallback: libx264 frame encode failed";
            break;
        }

        // Write corresponding audio slice
        const int64_t target_af = std::min<int64_t>(
            total_audio_frames,
            ((static_cast<int64_t>(frame_idx + 1) * static_cast<int64_t>(kAudioSr)) / fps)
        );
        while (audio_frames_written < target_af) {
            const size_t chunk = static_cast<size_t>(
                std::min<int64_t>(2048, target_af - audio_frames_written)
            );
            const int64_t a_us = (audio_frames_written * 1'000'000LL) / kAudioSr;
            engine_mix_audio_pcm(req.engine, a_us, kAudioSr, chunk, audio_f32.data());
            if (!exporter.write_audio_pcm_f32(audio_f32.data(), chunk)) {
                err = "Software fallback: AAC encode failed";
                break;
            }
            audio_frames_written += static_cast<int64_t>(chunk);
        }
        if (!err.empty()) break;

        const int pct = static_cast<int>(((frame_idx + 1) * 98ULL) / total_frames);
        cb.report(pct, static_cast<int>(frame_idx + 1), static_cast<int>(total_frames));
    }

    if (err.empty()) {
        if (!exporter.finish()) {
            err = "Software fallback: failed to finalize MP4 trailer";
        } else {
            cb.report(100, static_cast<int>(total_frames), static_cast<int>(total_frames));
        }
    } else {
        exporter.abort();
        std::remove(req.temp_mp4_path.c_str());
    }

    cleanup();
    return err;
}

}  // namespace

std::string run_wysiwyg_export(JavaVM* jvm, ExportRequest& req) {
    JNIEnv* env = nullptr;
    bool attached = false;
    if (jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (jvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            attached = true;
        }
    }

    std::string out_error;
    if (!env || !req.engine) {
        out_error = "Invalid JVM or EngineHandle for export";
    } else {
        CallbackBridge cb{};
        cb.init(env, req.callback_global);

        const HwExportResult hw = try_hardware_export(jvm, req, cb);
        if (hw.cancelled) {
            out_error = "CANCELLED";
        } else if (hw.ok) {
            out_error.clear();
        } else if (hw.hardware_setup_failed) {
            std::remove(req.temp_mp4_path.c_str());
            out_error = run_software_fallback_export(jvm, req, cb);
        } else {
            out_error = hw.error.empty() ? "Hardware export failed" : hw.error;
        }
    }

    if (env) {
        if (req.asset_provider_global) {
            env->DeleteGlobalRef(req.asset_provider_global);
            req.asset_provider_global = nullptr;
        }
        if (req.callback_global) {
            env->DeleteGlobalRef(req.callback_global);
            req.callback_global = nullptr;
        }
    }
    if (req.engine) {
        engine_destroy(req.engine);
        req.engine = nullptr;
    }
    if (attached) {
        jvm->DetachCurrentThread();
    }
    return out_error;
}

}  // namespace aether::android
