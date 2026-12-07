#pragma once

#include "engine_ffi.h"

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace aether::hal {

struct ProbedMediaInfo {
    bool ok = false;
    bool has_video = false;
    bool has_audio = false;
    int64_t duration_us = 0;
    uint32_t width = 0;
    uint32_t height = 0;
    uint8_t color_space = 0;    // 0=BT.709, 1=BT.601, 2=BT.2020
    uint8_t transfer_func = 0;  // 0=SDR, 1=PQ HDR10, 2=HLG
    int32_t rotation_deg = 0;
};

/// Probes media container/stream metadata from an owned POSIX fd (takes ownership & closes fd).
ProbedMediaInfo probe_media_fd(int owned_fd);

/// Decodes the primary audio stream from an owned POSIX fd into 48kHz stereo i16 chunks,
/// streaming progressively into Rust `AudioAssetStore` via `engine_push_decoded_audio_chunk`.
/// Takes ownership of `owned_fd` and closes it upon completion or cancellation.
bool decode_audio_fd_to_engine(
    int owned_fd,
    const EngineHandle* engine,
    uint64_t asset_key56,
    const std::atomic<bool>* cancel_flag = nullptr
);

/// FFmpeg software video decoder fallback (used when HW AMediaCodec slots are full or unsupported).
class SoftwareVideoDecoder {
public:
    SoftwareVideoDecoder();
    ~SoftwareVideoDecoder();

    SoftwareVideoDecoder(const SoftwareVideoDecoder&) = delete;
    SoftwareVideoDecoder& operator=(const SoftwareVideoDecoder&) = delete;

    /// Takes ownership of `owned_fd` and prepares software decoding.
    bool open_fd(int owned_fd, uint32_t max_long_edge = 1920);
    void close();
    bool is_open() const noexcept;

    /// Decodes video frame at or closest prior to `target_time_us` into premultiplied-ready RGBA8 (A=255).
    bool decode_to_time(
        int64_t target_time_us,
        std::vector<uint8_t>& out_rgba,
        uint32_t& out_w,
        uint32_t& out_h
    );

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

/// Portable FFmpeg MP4 Exporter (libx264 / mpeg4 + AAC 48kHz stereo, +faststart).
/// Serves as both Android's automatic software export fallback and Linux CI integration target.
class SoftwareMp4Exporter {
public:
    SoftwareMp4Exporter();
    ~SoftwareMp4Exporter();

    SoftwareMp4Exporter(const SoftwareMp4Exporter&) = delete;
    SoftwareMp4Exporter& operator=(const SoftwareMp4Exporter&) = delete;

    bool open(
        const std::string& output_path,
        uint32_t width,
        uint32_t height,
        uint32_t fps,
        uint32_t video_bitrate = 8'000'000,
        uint32_t audio_sample_rate = 48'000,
        uint32_t audio_bitrate = 192'000
    );

    bool write_video_frame_rgba(
        const uint8_t* rgba_data,
        int src_stride,
        bool flip_vertical = true
    );

    bool write_audio_pcm_f32(const float* interleaved_lr, size_t num_frames);

    bool finish();
    void abort();

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

/// Callback invoked during background All-Intra proxy transcode. Return `false` to cancel.
using ProxyProgressFn = bool (*)(int progress_pct, void* user_data);

/// Transcodes a video stream from `owned_fd` into a fast-seek All-Intra (`-g 1`) MP4 proxy
/// with upright orientation baked in and short edge capped to `target_short_edge` (default 540p).
/// Takes ownership of `owned_fd` and closes it upon completion or cancellation.
bool generate_all_intra_proxy_fd(
    int owned_fd,
    const std::string& output_mp4_path,
    uint32_t target_short_edge = 540,
    uint32_t crf = 23,
    const std::atomic<bool>* cancel_flag = nullptr,
    ProxyProgressFn progress_cb = nullptr,
    void* progress_user_data = nullptr
);

struct ThumbnailStripResult {
    bool ok = false;
    uint32_t thumb_width = 0;
    uint32_t thumb_height = 0;
    uint32_t frame_count = 0;
    std::vector<uint8_t> rgba_frames;
};

/// Extracts up to `max_frames` evenly-spaced upright RGBA8 filmstrip thumbnails (`target_height` px)
/// from `owned_fd` for Timeline strip caching (spec_03 §7.1). Takes ownership of `owned_fd`.
ThumbnailStripResult extract_video_thumbnails_fd(
    int owned_fd,
    uint32_t max_frames = 8,
    uint32_t target_height = 90
);

}  // namespace aether::hal
