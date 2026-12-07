#include "android_media_manager.hpp"

#include <GLES2/gl2ext.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <fcntl.h>
#include <media/NdkMediaFormat.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstring>

#ifndef GL_TEXTURE_EXTERNAL_OES
#define GL_TEXTURE_EXTERNAL_OES 0x8D65
#endif

#define MM_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AetherMediaMgr", __VA_ARGS__)
#define MM_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AetherMediaMgr", __VA_ARGS__)

namespace aether::android {

namespace {
struct MediaJniCache {
    jclass oes_bridge_cls = nullptr;
    jmethodID oes_ctor = nullptr;
    jmethodID oes_get_surface = nullptr;
    jmethodID oes_consume_pending = nullptr;
    jmethodID oes_await_and_update = nullptr;
    jmethodID oes_release = nullptr;

    jclass provider_cls = nullptr;
    jmethodID provider_open_fd = nullptr;
    jmethodID provider_open_fd_proxy = nullptr;
    jmethodID provider_decode_bitmap = nullptr;
    bool ready = false;
};

MediaJniCache g_jni{};

void clear_jni_exception(JNIEnv* env, const char* context) {
    if (env->ExceptionCheck()) {
        MM_LOGE("JNI exception during %s", context);
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}
}  // namespace

bool init_media_manager_jni_cache(JNIEnv* env) {
    if (g_jni.ready) return true;
    if (!env) return false;

    jclass local_oes = env->FindClass("id/ryzaru/effect/bridge/OesSurfaceBridge");
    if (!local_oes) {
        clear_jni_exception(env, "FindClass OesSurfaceBridge");
        return false;
    }
    g_jni.oes_bridge_cls = static_cast<jclass>(env->NewGlobalRef(local_oes));
    env->DeleteLocalRef(local_oes);

    g_jni.oes_ctor = env->GetMethodID(g_jni.oes_bridge_cls, "<init>", "(I)V");
    g_jni.oes_get_surface =
        env->GetMethodID(g_jni.oes_bridge_cls, "getSurface", "()Landroid/view/Surface;");
    g_jni.oes_consume_pending =
        env->GetMethodID(g_jni.oes_bridge_cls, "consumePendingFrame", "([F)Z");
    g_jni.oes_await_and_update =
        env->GetMethodID(g_jni.oes_bridge_cls, "awaitAndUpdate", "(I[F)Z");
    g_jni.oes_release = env->GetMethodID(g_jni.oes_bridge_cls, "release", "()V");

    jclass local_prov = env->FindClass("id/ryzaru/effect/bridge/MediaAssetProvider");
    if (!local_prov) {
        clear_jni_exception(env, "FindClass MediaAssetProvider");
        return false;
    }
    g_jni.provider_cls = static_cast<jclass>(env->NewGlobalRef(local_prov));
    env->DeleteLocalRef(local_prov);

    g_jni.provider_open_fd = env->GetMethodID(g_jni.provider_cls, "openAssetFd", "(J)I");
    g_jni.provider_open_fd_proxy = env->GetMethodID(g_jni.provider_cls, "openAssetFd", "(JZ)I");
    g_jni.provider_decode_bitmap = env->GetMethodID(
        g_jni.provider_cls, "decodeImageBitmap", "(JI)Landroid/graphics/Bitmap;"
    );

    g_jni.ready = g_jni.oes_ctor && g_jni.oes_get_surface && g_jni.oes_consume_pending &&
                  g_jni.oes_await_and_update && g_jni.oes_release && g_jni.provider_open_fd &&
                  g_jni.provider_open_fd_proxy && g_jni.provider_decode_bitmap;
    return g_jni.ready;
}

AndroidMediaManager::AndroidMediaManager(
    JavaVM* jvm,
    jobject asset_provider_global_ref,
    uint32_t max_hw_slots,
    bool prefer_proxy
)
    : jvm_(jvm),
      provider_global_(asset_provider_global_ref),
      prefer_proxy_(prefer_proxy),
      pool_scheduler_(std::clamp(max_hw_slots, 1u, 12u), 6u) {}

AndroidMediaManager::~AndroidMediaManager() {
    release_gl_resources();
    if (provider_global_) {
        if (JNIEnv* env = get_jni_env()) {
            env->DeleteGlobalRef(provider_global_);
        }
        provider_global_ = nullptr;
    }
}

void AndroidMediaManager::set_max_hw_slots(uint32_t max_hw_slots) noexcept {
    pool_scheduler_.set_hw_capacity(std::clamp(max_hw_slots, 1u, 12u));
}

void AndroidMediaManager::invalidate_asset(uint64_t asset_key56) noexcept {
    pool_scheduler_.invalidate_asset(asset_key56);
}

void AndroidMediaManager::bind_override_path(uint64_t asset_key56, std::string local_path) {
    const uint64_t masked = asset_key56 & 0x00FFFFFFFFFFFFFFULL;
    override_paths_[masked] = std::move(local_path);
    pool_scheduler_.invalidate_asset(masked);
}

JNIEnv* AndroidMediaManager::get_jni_env() {
    if (!jvm_) return nullptr;
    JNIEnv* env = nullptr;
    const jint status = jvm_->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (status == JNI_OK) {
        return env;
    }
    if (status == JNI_EDETACHED) {
        if (jvm_->AttachCurrentThreadAsDaemon(&env, nullptr) == JNI_OK) {
            return env;
        }
    }
    return nullptr;
}

int AndroidMediaManager::open_asset_fd_jni(uint64_t asset_key56, bool use_proxy) {
    if (!g_jni.ready || !provider_global_) return -1;
    JNIEnv* env = get_jni_env();
    if (!env) return -1;
    const jint fd = env->CallIntMethod(
        provider_global_,
        g_jni.provider_open_fd_proxy,
        static_cast<jlong>(asset_key56),
        use_proxy ? JNI_TRUE : JNI_FALSE
    );
    if (env->ExceptionCheck()) {
        clear_jni_exception(env, "openAssetFd(JZ)");
        return -1;
    }
    return static_cast<int>(fd);
}

int AndroidMediaManager::open_source_fd(uint64_t asset_key56, bool use_proxy) {
    const uint64_t masked = asset_key56 & 0x00FFFFFFFFFFFFFFULL;
    const auto it = override_paths_.find(masked);
    if (it != override_paths_.end() && !it->second.empty()) {
        const int fd = ::open(it->second.c_str(), O_RDONLY);
        if (fd >= 0) {
            return fd;
        }
    }
    return open_asset_fd_jni(masked, use_proxy);
}

bool AndroidMediaManager::upload_asset_rgba(
    uint64_t asset_key56,
    uint32_t width,
    uint32_t height,
    uint32_t stride_bytes,
    const void* pixels
) {
    if (!pixels || width == 0 || height == 0) return false;

    const uint64_t key = asset_key56 & 0x00FFFFFFFFFFFFFFULL;
    GLuint tex_id = 0;
    auto it = asset_textures_.find(key);
    if (it != asset_textures_.end()) {
        tex_id = it->second;
    } else {
        glGenTextures(1, &tex_id);
        asset_textures_[key] = tex_id;
    }

    glBindTexture(GL_TEXTURE_2D, tex_id);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

    const uint32_t row_pixels = stride_bytes >= width * 4 ? stride_bytes / 4 : width;
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glPixelStorei(GL_UNPACK_ROW_LENGTH, row_pixels != width ? static_cast<GLint>(row_pixels) : 0);
    glTexImage2D(
        GL_TEXTURE_2D,
        0,
        GL_RGBA8,
        static_cast<GLsizei>(width),
        static_cast<GLsizei>(height),
        0,
        GL_RGBA,
        GL_UNSIGNED_BYTE,
        pixels
    );
    glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
    glBindTexture(GL_TEXTURE_2D, 0);
    return true;
}

bool AndroidMediaManager::ensure_image_asset_loaded(uint64_t asset_key56, int max_edge) {
    const uint64_t key = asset_key56 & 0x00FFFFFFFFFFFFFFULL;
    if (asset_textures_.find(key) != asset_textures_.end()) {
        return true;
    }
    if (!g_jni.ready || !provider_global_) return false;
    JNIEnv* env = get_jni_env();
    if (!env) return false;

    jobject jbitmap = env->CallObjectMethod(
        provider_global_,
        g_jni.provider_decode_bitmap,
        static_cast<jlong>(key),
        static_cast<jint>(max_edge)
    );
    if (env->ExceptionCheck() || !jbitmap) {
        clear_jni_exception(env, "decodeImageBitmap");
        return false;
    }

    AndroidBitmapInfo info{};
    bool ok = false;
    if (AndroidBitmap_getInfo(env, jbitmap, &info) == ANDROID_BITMAP_RESULT_SUCCESS &&
        info.format == ANDROID_BITMAP_FORMAT_RGBA_8888) {
        void* pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, jbitmap, &pixels) == ANDROID_BITMAP_RESULT_SUCCESS &&
            pixels) {
            ok = upload_asset_rgba(key, info.width, info.height, info.stride, pixels);
            AndroidBitmap_unlockPixels(env, jbitmap);
        }
    }
    env->DeleteLocalRef(jbitmap);
    return ok;
}

bool AndroidMediaManager::open_hw_decoder(VideoSlot& slot, uint64_t asset_key56) {
    if (!g_jni.ready) return false;
    JNIEnv* env = get_jni_env();
    if (!env) return false;

    const int fd = open_source_fd(asset_key56, prefer_proxy_);
    if (fd < 0) return false;

    struct stat64 st {};
    const int64_t fsize = (fstat64(fd, &st) == 0 && st.st_size > 0) ? st.st_size : INT64_MAX;

    AMediaExtractor* extractor = AMediaExtractor_new();
    if (!extractor) {
        ::close(fd);
        return false;
    }
    if (AMediaExtractor_setDataSourceFd(extractor, fd, 0, fsize) != AMEDIA_OK) {
        AMediaExtractor_delete(extractor);
        ::close(fd);
        return false;
    }
    slot.extractor_fd = fd;
    slot.extractor = extractor;

    const size_t track_count = AMediaExtractor_getTrackCount(extractor);
    AMediaFormat* video_fmt = nullptr;
    const char* mime = nullptr;
    std::string mime_copy;
    for (size_t i = 0; i < track_count; ++i) {
        AMediaFormat* fmt = AMediaExtractor_getTrackFormat(extractor, i);
        if (!fmt) continue;
        if (AMediaFormat_getString(fmt, AMEDIAFORMAT_KEY_MIME, &mime) && mime &&
            std::strncmp(mime, "video/", 6) == 0) {
            mime_copy = mime;
            video_fmt = fmt;
            AMediaExtractor_selectTrack(extractor, i);
            break;
        }
        AMediaFormat_delete(fmt);
    }
    if (!video_fmt) {
        destroy_video_slot(slot);
        return false;
    }

    GLuint oes_tex = 0;
    glGenTextures(1, &oes_tex);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, oes_tex);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);
    slot.gl_tex_id = oes_tex;

    jobject local_bridge =
        env->NewObject(g_jni.oes_bridge_cls, g_jni.oes_ctor, static_cast<jint>(oes_tex));
    if (env->ExceptionCheck() || !local_bridge) {
        clear_jni_exception(env, "new OesSurfaceBridge");
        AMediaFormat_delete(video_fmt);
        destroy_video_slot(slot);
        return false;
    }
    slot.oes_bridge_global = env->NewGlobalRef(local_bridge);
    env->DeleteLocalRef(local_bridge);

    jfloatArray local_arr = env->NewFloatArray(16);
    slot.st_jarray_global = static_cast<jfloatArray>(env->NewGlobalRef(local_arr));
    env->DeleteLocalRef(local_arr);

    jobject jsurface = env->CallObjectMethod(slot.oes_bridge_global, g_jni.oes_get_surface);
    if (env->ExceptionCheck() || !jsurface) {
        clear_jni_exception(env, "OesSurfaceBridge.getSurface");
        AMediaFormat_delete(video_fmt);
        destroy_video_slot(slot);
        return false;
    }
    slot.surface_window = ANativeWindow_fromSurface(env, jsurface);
    env->DeleteLocalRef(jsurface);

    slot.codec = AMediaCodec_createDecoderByType(mime_copy.c_str());
    if (!slot.codec || !slot.surface_window ||
        AMediaCodec_configure(slot.codec, video_fmt, slot.surface_window, nullptr, 0) != AMEDIA_OK ||
        AMediaCodec_start(slot.codec) != AMEDIA_OK) {
        MM_LOGE("AMediaCodec HW decoder failed for mime=%s — falling back to FFmpeg SW", mime_copy.c_str());
        AMediaFormat_delete(video_fmt);
        destroy_video_slot(slot);
        return false;
    }

    AMediaFormat_delete(video_fmt);
    slot.using_hw_oes = true;
    slot.asset_key56 = asset_key56;
    slot.last_pts_us = -1;
    slot.input_eos = false;
    MM_LOGI(
        "Opened Zero-Copy AMediaCodec OES decoder for asset=%llu (%s, proxy=%d)",
        static_cast<unsigned long long>(asset_key56),
        mime_copy.c_str(),
        prefer_proxy_ ? 1 : 0
    );
    return true;
}

bool AndroidMediaManager::open_sw_decoder(VideoSlot& slot, uint64_t asset_key56) {
    const int fd = open_source_fd(asset_key56, prefer_proxy_);
    if (fd < 0) return false;
    const uint32_t max_edge = prefer_proxy_ ? 1280u : 2160u;
    if (!slot.sw_decoder.open_fd(fd, max_edge)) {
        return false;
    }

    GLuint tex2d = 0;
    glGenTextures(1, &tex2d);
    glBindTexture(GL_TEXTURE_2D, tex2d);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glBindTexture(GL_TEXTURE_2D, 0);

    slot.gl_tex_id = tex2d;
    slot.using_hw_oes = false;
    slot.asset_key56 = asset_key56;
    slot.last_pts_us = -1;
    MM_LOGI(
        "Opened FFmpeg SW video decoder fallback for asset=%llu (proxy=%d)",
        static_cast<unsigned long long>(asset_key56),
        prefer_proxy_ ? 1 : 0
    );
    return true;
}

bool AndroidMediaManager::open_video_slot(VideoSlot& slot, uint64_t asset_key56, bool allow_hw) {
    if (allow_hw && open_hw_decoder(slot, asset_key56)) {
        return true;
    }
    return open_sw_decoder(slot, asset_key56);
}

void AndroidMediaManager::advance_hw_slot(VideoSlot& slot, int64_t target_time_us, bool exact_frame) {
    if (!slot.codec || !slot.extractor || !slot.oes_bridge_global) return;
    JNIEnv* env = get_jni_env();
    if (!env) return;

    const int64_t clamped = std::max<int64_t>(0, target_time_us);
    const bool need_seek = (slot.last_pts_us < 0) ||
                           (clamped < slot.last_pts_us - 40'000) ||
                           (clamped > slot.last_pts_us + 1'500'000);
    if (need_seek) {
        AMediaExtractor_seekTo(slot.extractor, clamped, AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC);
        AMediaCodec_flush(slot.codec);
        slot.last_pts_us = -1;
        slot.input_eos = false;
    } else if (slot.valid_frame && clamped <= slot.last_pts_us + 16'000) {
        return;
    }

    bool rendered = false;
    const int max_iters = exact_frame ? 240 : 48;
    const int64_t dequeue_timeout_us = exact_frame ? 8'000 : 2'000;

    for (int iter = 0; iter < max_iters; ++iter) {
        if (!slot.input_eos) {
            const ssize_t in_idx = AMediaCodec_dequeueInputBuffer(slot.codec, 0);
            if (in_idx >= 0) {
                size_t buf_size = 0;
                uint8_t* buf = AMediaCodec_getInputBuffer(slot.codec, in_idx, &buf_size);
                const ssize_t sample_size =
                    buf ? AMediaExtractor_readSampleData(slot.extractor, buf, buf_size) : -1;
                if (sample_size < 0) {
                    AMediaCodec_queueInputBuffer(
                        slot.codec, in_idx, 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM
                    );
                    slot.input_eos = true;
                } else {
                    const int64_t pts = AMediaExtractor_getSampleTime(slot.extractor);
                    const uint32_t flags = AMediaExtractor_getSampleFlags(slot.extractor);
                    AMediaCodec_queueInputBuffer(
                        slot.codec, in_idx, 0, static_cast<size_t>(sample_size),
                        pts >= 0 ? static_cast<uint64_t>(pts) : 0u, flags
                    );
                    AMediaExtractor_advance(slot.extractor);
                }
            }
        }

        AMediaCodecBufferInfo info{};
        const ssize_t out_idx = AMediaCodec_dequeueOutputBuffer(slot.codec, &info, dequeue_timeout_us);
        if (out_idx >= 0) {
            const bool is_eos = (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0;
            const bool reached = (info.presentationTimeUs + 18'000 >= clamped) || is_eos ||
                                 (iter + 1 == max_iters);
            AMediaCodec_releaseOutputBuffer(slot.codec, out_idx, reached);
            slot.last_pts_us = info.presentationTimeUs;
            if (reached) {
                rendered = true;
                break;
            }
            if (is_eos) break;
        } else if (out_idx == AMEDIACODEC_INFO_TRY_AGAIN_LATER) {
            if (slot.input_eos) break;
        }
    }

    if (rendered) {
        jboolean updated = JNI_FALSE;
        if (exact_frame) {
            updated = env->CallBooleanMethod(
                slot.oes_bridge_global, g_jni.oes_await_and_update, 50, slot.st_jarray_global
            );
        } else {
            updated = env->CallBooleanMethod(
                slot.oes_bridge_global, g_jni.oes_consume_pending, slot.st_jarray_global
            );
        }
        if (env->ExceptionCheck()) {
            clear_jni_exception(env, "OesSurfaceBridge update");
        } else if (updated != JNI_FALSE) {
            env->GetFloatArrayRegion(slot.st_jarray_global, 0, 16, slot.st_matrix);
            slot.valid_frame = true;
        }
    } else if (!slot.valid_frame) {
        const jboolean updated = env->CallBooleanMethod(
            slot.oes_bridge_global, g_jni.oes_consume_pending, slot.st_jarray_global
        );
        if (!env->ExceptionCheck() && updated != JNI_FALSE) {
            env->GetFloatArrayRegion(slot.st_jarray_global, 0, 16, slot.st_matrix);
            slot.valid_frame = true;
        } else {
            clear_jni_exception(env, "OesSurfaceBridge consumePending");
        }
    }
}

void AndroidMediaManager::advance_sw_slot(VideoSlot& slot, int64_t target_time_us) {
    uint32_t w = 0;
    uint32_t h = 0;
    if (!slot.sw_decoder.decode_to_time(target_time_us, slot.sw_rgba, w, h) || w == 0 || h == 0) {
        return;
    }
    glBindTexture(GL_TEXTURE_2D, slot.gl_tex_id);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
    if (w != slot.sw_w || h != slot.sw_h) {
        glTexImage2D(
            GL_TEXTURE_2D, 0, GL_RGBA8, static_cast<GLsizei>(w), static_cast<GLsizei>(h),
            0, GL_RGBA, GL_UNSIGNED_BYTE, slot.sw_rgba.data()
        );
        slot.sw_w = w;
        slot.sw_h = h;
    } else {
        glTexSubImage2D(
            GL_TEXTURE_2D, 0, 0, 0, static_cast<GLsizei>(w), static_cast<GLsizei>(h),
            GL_RGBA, GL_UNSIGNED_BYTE, slot.sw_rgba.data()
        );
    }
    glBindTexture(GL_TEXTURE_2D, 0);
    slot.valid_frame = true;
    slot.last_pts_us = target_time_us;
}

void AndroidMediaManager::prepare_video_frames(
    const ActiveVideoRequest* reqs,
    size_t count,
    bool exact_frame
) {
    const auto schedule = pool_scheduler_.schedule(reqs, count);

    // 1. Evict slots that left the playhead ±2.5s Active Window first so HW slots are freed.
    for (uint64_t evicted_key : schedule.evicted_layers) {
        auto it = video_slots_.find(evicted_key);
        if (it != video_slots_.end()) {
            destroy_video_slot(*it->second);
            video_slots_.erase(it);
        }
    }

    // 2. Execute demotions, reopens, and decodes (demotions appear first in `slot_plans`).
    for (const auto& plan : schedule.slot_plans) {
        auto it = video_slots_.find(plan.layer_key56);
        if (plan.reopen_required || it == video_slots_.end()) {
            if (it != video_slots_.end()) {
                destroy_video_slot(*it->second);
                video_slots_.erase(it);
            }
            auto slot = std::make_unique<VideoSlot>();
            const bool allow_hw = (plan.desired_backend == aether::hal::DecoderBackendKind::HardwareOes);
            if (!open_video_slot(*slot, plan.asset_key56, allow_hw)) {
                pool_scheduler_.notify_open_result(
                    plan.layer_key56, aether::hal::DecoderBackendKind::None
                );
                continue;
            }
            const auto actual_backend = slot->using_hw_oes
                                            ? aether::hal::DecoderBackendKind::HardwareOes
                                            : aether::hal::DecoderBackendKind::SoftwareGl2D;
            pool_scheduler_.notify_open_result(plan.layer_key56, actual_backend);
            it = video_slots_.emplace(plan.layer_key56, std::move(slot)).first;
        }

        if (!plan.should_decode_now) {
            continue;
        }

        VideoSlot& slot = *it->second;
        const bool is_prewarm = (plan.state == aether::hal::ClipDecodeState::Prewarming);
        if (slot.using_hw_oes) {
            advance_hw_slot(slot, plan.media_time_us, exact_frame && !is_prewarm);
        } else {
            advance_sw_slot(slot, plan.media_time_us);
        }
        pool_scheduler_.notify_decoded(plan.layer_key56, plan.media_time_us);
    }
}

void AndroidMediaManager::destroy_video_slot(VideoSlot& slot) {
    if (slot.codec) {
        AMediaCodec_stop(slot.codec);
        AMediaCodec_delete(slot.codec);
        slot.codec = nullptr;
    }
    if (slot.extractor) {
        AMediaExtractor_delete(slot.extractor);
        slot.extractor = nullptr;
    }
    if (slot.extractor_fd >= 0) {
        ::close(slot.extractor_fd);
        slot.extractor_fd = -1;
    }
    if (slot.surface_window) {
        ANativeWindow_release(slot.surface_window);
        slot.surface_window = nullptr;
    }
    if (JNIEnv* env = get_jni_env()) {
        if (slot.oes_bridge_global) {
            if (g_jni.ready) {
                env->CallVoidMethod(slot.oes_bridge_global, g_jni.oes_release);
                clear_jni_exception(env, "OesSurfaceBridge.release");
            }
            env->DeleteGlobalRef(slot.oes_bridge_global);
            slot.oes_bridge_global = nullptr;
        }
        if (slot.st_jarray_global) {
            env->DeleteGlobalRef(slot.st_jarray_global);
            slot.st_jarray_global = nullptr;
        }
    }
    slot.sw_decoder.close();
    slot.sw_rgba.clear();
    if (slot.gl_tex_id != 0) {
        GLuint tid = slot.gl_tex_id;
        glDeleteTextures(1, &tid);
        slot.gl_tex_id = 0;
    }
    slot.valid_frame = false;
    slot.using_hw_oes = false;
}

void AndroidMediaManager::release_gl_resources() {
    for (auto& [k, slot] : video_slots_) {
        (void)k;
        if (slot) {
            destroy_video_slot(*slot);
        }
    }
    video_slots_.clear();
    pool_scheduler_.reset();

    for (auto& [k, tid] : asset_textures_) {
        (void)k;
        if (tid != 0) {
            glDeleteTextures(1, &tid);
        }
    }
    asset_textures_.clear();
}

uint32_t AndroidMediaManager::resolve_asset_texture(uint64_t asset_key56) {
    const auto it = asset_textures_.find(asset_key56 & 0x00FFFFFFFFFFFFFFULL);
    return it != asset_textures_.end() ? it->second : 0u;
}

aether::hal::ResolvedVideoResource AndroidMediaManager::resolve_video_layer(uint64_t layer_key56) {
    aether::hal::ResolvedVideoResource res{};
    const auto it = video_slots_.find(layer_key56 & 0x00FFFFFFFFFFFFFFULL);
    if (it == video_slots_.end() || !it->second || !it->second->valid_frame) {
        return res;
    }
    res.valid = true;
    res.is_oes = it->second->using_hw_oes;
    res.tex_id = it->second->gl_tex_id;
    std::memcpy(res.st_matrix, it->second->st_matrix, sizeof(res.st_matrix));
    return res;
}

}  // namespace aether::android
