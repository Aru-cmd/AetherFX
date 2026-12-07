#pragma once

#include "engine_ffi.h"
#include "hal/decoder_pool.hpp"
#include "hal/ffmpeg_media.hpp"
#include "hal/gles3_executor.hpp"

#include <GLES3/gl3.h>
#include <jni.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>

#include <cstdint>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

namespace aether::android {

/// Owns GL_TEXTURE_2D image assets & per-layer video decoders driven by the Active Window
/// (`playhead ± 2.5s`) LRU `DecoderPoolScheduler` (Zero-Copy AMediaCodec OES with automatic
/// orientation-safe FFmpeg SoftwareVideoDecoder fallback) on a single owning EGL thread.
class AndroidMediaManager final : public aether::hal::IExternalResourceProvider {
public:
    AndroidMediaManager(
        JavaVM* jvm,
        jobject asset_provider_global_ref,
        uint32_t max_hw_slots,
        bool prefer_proxy = true
    );
    ~AndroidMediaManager() override;

    AndroidMediaManager(const AndroidMediaManager&) = delete;
    AndroidMediaManager& operator=(const AndroidMediaManager&) = delete;

    void set_max_hw_slots(uint32_t max_hw_slots) noexcept;

    /// Marks any active/prewarmed decoder bound to `asset_key56` for clean reopen (e.g. proxy ready).
    void invalidate_asset(uint64_t asset_key56) noexcept;

    /// Binds a local file path override for `asset_key56` (used by Export for high-bitrate reverse intra cache).
    void bind_override_path(uint64_t asset_key56, std::string local_path);

    /// Opens an independent POSIX fd for `asset_key56` (respecting override paths or `prefer_proxy`).
    int open_source_fd(uint64_t asset_key56, bool use_proxy);

    /// Uploads premultiplied RGBA8 pixels for an image asset on the owning EGL thread.
    bool upload_asset_rgba(
        uint64_t asset_key56,
        uint32_t width,
        uint32_t height,
        uint32_t stride_bytes,
        const void* pixels
    );

    /// Decodes an image asset on demand via MediaAssetProvider.decodeImageBitmap (used by Export).
    bool ensure_image_asset_loaded(uint64_t asset_key56, int max_edge);

    /// Schedules evictions, prewarming, and frame decodes prior to `Gles3Executor::execute`.
    void prepare_video_frames(
        const ActiveVideoRequest* reqs,
        size_t count,
        bool exact_frame
    );

    /// Releases all GL textures, AMediaCodec instances, and SurfaceTextures (call on EGL thread!).
    void release_gl_resources();

    // aether::hal::IExternalResourceProvider
    uint32_t resolve_asset_texture(uint64_t asset_key56) override;
    aether::hal::ResolvedVideoResource resolve_video_layer(uint64_t layer_key56) override;

private:
    struct VideoSlot {
        uint64_t asset_key56 = 0;
        bool using_hw_oes = false;
        bool valid_frame = false;
        int64_t last_pts_us = -1;
        uint32_t gl_tex_id = 0;
        float st_matrix[16] = {
            1.0f, 0.0f, 0.0f, 0.0f,
            0.0f, 1.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 1.0f, 0.0f,
            0.0f, 0.0f, 0.0f, 1.0f,
        };

        // Hardware zero-copy path (AMediaExtractor + AMediaCodec -> OesSurfaceBridge)
        AMediaExtractor* extractor = nullptr;
        AMediaCodec* codec = nullptr;
        ANativeWindow* surface_window = nullptr;
        jobject oes_bridge_global = nullptr;
        jfloatArray st_jarray_global = nullptr;
        int extractor_fd = -1;
        bool input_eos = false;

        // Software fallback path (FFmpeg SoftwareVideoDecoder -> GL_TEXTURE_2D)
        aether::hal::SoftwareVideoDecoder sw_decoder;
        std::vector<uint8_t> sw_rgba;
        uint32_t sw_w = 0;
        uint32_t sw_h = 0;
    };

    JNIEnv* get_jni_env();
    int open_asset_fd_jni(uint64_t asset_key56, bool use_proxy);
    bool open_video_slot(VideoSlot& slot, uint64_t asset_key56, bool allow_hw);
    bool open_hw_decoder(VideoSlot& slot, uint64_t asset_key56);
    bool open_sw_decoder(VideoSlot& slot, uint64_t asset_key56);
    void advance_hw_slot(VideoSlot& slot, int64_t target_time_us, bool exact_frame);
    void advance_sw_slot(VideoSlot& slot, int64_t target_time_us);
    void destroy_video_slot(VideoSlot& slot);

    JavaVM* jvm_ = nullptr;
    jobject provider_global_ = nullptr;
    bool prefer_proxy_ = true;
    aether::hal::DecoderPoolScheduler pool_scheduler_;

    std::unordered_map<uint64_t, std::string> override_paths_;
    std::unordered_map<uint64_t, GLuint> asset_textures_;
    std::unordered_map<uint64_t, std::unique_ptr<VideoSlot>> video_slots_;
};

/// Caches JNI class & method IDs for OesSurfaceBridge and MediaAssetProvider at JNI_OnLoad.
bool init_media_manager_jni_cache(JNIEnv* env);

}  // namespace aether::android
