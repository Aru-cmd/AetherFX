#include "hal/ffmpeg_media.hpp"

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#ifdef AETHER_HAS_FFMPEG
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/display.h>
#include <libavutil/imgutils.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>
#include <libswscale/swscale.h>
}
#endif

#ifdef __ANDROID__
#include <android/log.h>
#define MEDIA_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AetherMediaHAL", __VA_ARGS__)
#define MEDIA_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AetherMediaHAL", __VA_ARGS__)
#else
#define MEDIA_LOGE(fmt, ...) std::fprintf(stderr, "[AetherMediaHAL ERROR] " fmt "\n", ##__VA_ARGS__)
#define MEDIA_LOGI(fmt, ...) std::fprintf(stdout, "[AetherMediaHAL] " fmt "\n", ##__VA_ARGS__)
#endif

namespace aether::hal {

namespace {

#ifdef AETHER_HAS_FFMPEG

constexpr int kIoBufSize = 32 * 1024;
constexpr size_t kAudioChunkFrames = 96'000;  // 2.0s @ 48kHz stereo

struct FdIoState {
    int fd = -1;
    int64_t pos = 0;
    int64_t size = -1;

    explicit FdIoState(int owned_fd) : fd(owned_fd) {
        if (fd >= 0) {
#ifdef __ANDROID__
            struct stat64 st {};
            if (fstat64(fd, &st) == 0 && st.st_size >= 0) {
                size = static_cast<int64_t>(st.st_size);
            }
#else
            struct stat st {};
            if (fstat(fd, &st) == 0 && st.st_size >= 0) {
                size = static_cast<int64_t>(st.st_size);
            }
#endif
        }
    }

    ~FdIoState() {
        if (fd >= 0) {
            ::close(fd);
            fd = -1;
        }
    }

    FdIoState(const FdIoState&) = delete;
    FdIoState& operator=(const FdIoState&) = delete;
};

int fd_read_packet(void* opaque, uint8_t* buf, int buf_size) {
    auto* st = static_cast<FdIoState*>(opaque);
    if (!st || st->fd < 0 || buf_size <= 0) {
        return AVERROR_EOF;
    }
    ssize_t n = 0;
    do {
#ifdef __ANDROID__
        n = ::pread64(st->fd, buf, static_cast<size_t>(buf_size), static_cast<off64_t>(st->pos));
#else
        n = ::pread(st->fd, buf, static_cast<size_t>(buf_size), static_cast<off_t>(st->pos));
#endif
    } while (n < 0 && errno == EINTR);

    if (n < 0) {
        return AVERROR(errno);
    }
    if (n == 0) {
        return AVERROR_EOF;
    }
    st->pos += n;
    return static_cast<int>(n);
}

int64_t fd_seek(void* opaque, int64_t offset, int whence) {
    auto* st = static_cast<FdIoState*>(opaque);
    if (!st || st->fd < 0) {
        return AVERROR(EINVAL);
    }
    if ((whence & AVSEEK_SIZE) != 0) {
        return st->size >= 0 ? st->size : AVERROR(ENOSYS);
    }
    int64_t next = st->pos;
    switch (whence & ~AVSEEK_FORCE) {
        case SEEK_SET:
            next = offset;
            break;
        case SEEK_CUR:
            next = st->pos + offset;
            break;
        case SEEK_END:
            if (st->size < 0) return AVERROR(ENOSYS);
            next = st->size + offset;
            break;
        default:
            return AVERROR(EINVAL);
    }
    if (next < 0) {
        return AVERROR(EINVAL);
    }
    st->pos = next;
    return st->pos;
}

struct ScopedAvInput {
    std::unique_ptr<FdIoState> io_state;
    AVIOContext* avio = nullptr;
    AVFormatContext* fmt_ctx = nullptr;

    ~ScopedAvInput() { close(); }

    bool open(int owned_fd) {
        close();
        if (owned_fd < 0) return false;
        io_state = std::make_unique<FdIoState>(owned_fd);

        auto* io_buf = static_cast<uint8_t*>(av_malloc(kIoBufSize));
        if (!io_buf) {
            close();
            return false;
        }
        avio = avio_alloc_context(
            io_buf, kIoBufSize, 0, io_state.get(), &fd_read_packet, nullptr, &fd_seek
        );
        if (!avio) {
            av_free(io_buf);
            close();
            return false;
        }

        fmt_ctx = avformat_alloc_context();
        if (!fmt_ctx) {
            close();
            return false;
        }
        fmt_ctx->pb = avio;
        fmt_ctx->flags |= AVFMT_FLAG_CUSTOM_IO;

        if (avformat_open_input(&fmt_ctx, "", nullptr, nullptr) < 0) {
            close();
            return false;
        }
        if (avformat_find_stream_info(fmt_ctx, nullptr) < 0) {
            close();
            return false;
        }
        return true;
    }

    void close() {
        if (fmt_ctx) {
            avformat_close_input(&fmt_ctx);
        }
        if (avio) {
            av_freep(&avio->buffer);
            avio_context_free(&avio);
        }
        io_state.reset();
    }
};

uint8_t map_color_space(AVColorSpace spc, AVColorPrimaries pri) {
    if (spc == AVCOL_SPC_BT2020_NCL || spc == AVCOL_SPC_BT2020_CL || pri == AVCOL_PRI_BT2020) {
        return 2;  // BT.2020
    }
    if (spc == AVCOL_SPC_SMPTE170M || spc == AVCOL_SPC_BT470BG) {
        return 1;  // BT.601
    }
    return 0;  // BT.709 default
}

uint8_t map_transfer_func(AVColorTransferCharacteristic trc) {
    if (trc == AVCOL_TRC_SMPTE2084) {
        return 1;  // PQ HDR10
    }
    if (trc == AVCOL_TRC_ARIB_STD_B67) {
        return 2;  // HLG
    }
    return 0;  // SDR
}

int32_t read_stream_rotation_deg(const AVStream* st) {
    if (!st || !st->codecpar) return 0;
    const uint8_t* matrix_data = nullptr;
#if LIBAVCODEC_VERSION_INT >= AV_VERSION_INT(60, 29, 100)
    const AVPacketSideData* sd = av_packet_side_data_get(
        st->codecpar->coded_side_data,
        st->codecpar->nb_coded_side_data,
        AV_PKT_DATA_DISPLAYMATRIX
    );
    if (sd && sd->size >= 9 * sizeof(int32_t)) {
        matrix_data = sd->data;
    }
#else
    matrix_data = av_stream_get_side_data(
        const_cast<AVStream*>(st), AV_PKT_DATA_DISPLAYMATRIX, nullptr
    );
#endif
    if (!matrix_data) return 0;
    const double theta = -av_display_rotation_get(reinterpret_cast<const int32_t*>(matrix_data));
    if (!std::isfinite(theta)) return 0;
    int32_t deg = static_cast<int32_t>(std::lround(theta));
    deg = ((deg % 360) + 360) % 360;
    if (deg >= 45 && deg < 135) return 90;
    if (deg >= 135 && deg < 225) return 180;
    if (deg >= 225 && deg < 315) return 270;
    return 0;
}

int64_t stream_duration_us(const AVFormatContext* fmt_ctx, const AVStream* st) {
    if (st && st->duration != AV_NOPTS_VALUE && st->duration > 0) {
        return av_rescale_q(st->duration, st->time_base, AVRational{1, 1'000'000});
    }
    if (fmt_ctx && fmt_ctx->duration != AV_NOPTS_VALUE && fmt_ctx->duration > 0) {
        return av_rescale_q(fmt_ctx->duration, AV_TIME_BASE_Q, AVRational{1, 1'000'000});
    }
    return 0;
}

#endif  // AETHER_HAS_FFMPEG

}  // namespace

ProbedMediaInfo probe_media_fd(int owned_fd) {
    ProbedMediaInfo info{};
#ifdef AETHER_HAS_FFMPEG
    ScopedAvInput input;
    if (!input.open(owned_fd)) {
        return info;
    }

    const int v_idx = av_find_best_stream(input.fmt_ctx, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    const int a_idx = av_find_best_stream(input.fmt_ctx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);

    if (v_idx >= 0) {
        const AVStream* vst = input.fmt_ctx->streams[v_idx];
        info.has_video = true;
        info.rotation_deg = read_stream_rotation_deg(vst);
        uint32_t w = vst->codecpar->width > 0 ? static_cast<uint32_t>(vst->codecpar->width) : 0u;
        uint32_t h = vst->codecpar->height > 0 ? static_cast<uint32_t>(vst->codecpar->height) : 0u;
        if (info.rotation_deg == 90 || info.rotation_deg == 270) {
            std::swap(w, h);
        }
        info.width = w;
        info.height = h;
        info.color_space = map_color_space(vst->codecpar->color_space, vst->codecpar->color_primaries);
        info.transfer_func = map_transfer_func(vst->codecpar->color_trc);
        info.duration_us = std::max(info.duration_us, stream_duration_us(input.fmt_ctx, vst));
    }

    if (a_idx >= 0) {
        const AVStream* ast = input.fmt_ctx->streams[a_idx];
        info.has_audio = true;
        info.duration_us = std::max(info.duration_us, stream_duration_us(input.fmt_ctx, ast));
    }

    if (info.duration_us <= 0 && input.fmt_ctx->duration != AV_NOPTS_VALUE &&
        input.fmt_ctx->duration > 0) {
        info.duration_us = av_rescale_q(
            input.fmt_ctx->duration, AV_TIME_BASE_Q, AVRational{1, 1'000'000}
        );
    }
    info.ok = info.has_video || info.has_audio;
#else
    if (owned_fd >= 0) {
        ::close(owned_fd);
    }
#endif
    return info;
}

bool decode_audio_fd_to_engine(
    int owned_fd,
    const EngineHandle* engine,
    uint64_t asset_key56,
    const std::atomic<bool>* cancel_flag
) {
#ifdef AETHER_HAS_FFMPEG
    if (!engine) {
        if (owned_fd >= 0) ::close(owned_fd);
        return false;
    }

    ScopedAvInput input;
    if (!input.open(owned_fd)) {
        return false;
    }

    const AVCodec* dec = nullptr;
    const int a_idx = av_find_best_stream(input.fmt_ctx, AVMEDIA_TYPE_AUDIO, -1, -1, &dec, 0);
    if (a_idx < 0 || !dec) {
        return false;
    }

    AVCodecContext* ctx = avcodec_alloc_context3(dec);
    if (!ctx) return false;

    bool ok = false;
    SwrContext* swr = nullptr;
    AVPacket* pkt = av_packet_alloc();
    AVFrame* frame = av_frame_alloc();

    do {
        if (!pkt || !frame) break;
        if (avcodec_parameters_to_context(ctx, input.fmt_ctx->streams[a_idx]->codecpar) < 0) break;
        if (avcodec_open2(ctx, dec, nullptr) < 0) break;

        AVChannelLayout out_layout{};
        av_channel_layout_default(&out_layout, 2);
        AVChannelLayout in_layout{};
        if (ctx->ch_layout.nb_channels > 0) {
            av_channel_layout_copy(&in_layout, &ctx->ch_layout);
        } else {
            av_channel_layout_default(&in_layout, 2);
        }

        constexpr int kTargetSr = 48'000;
        const int swr_rc = swr_alloc_set_opts2(
            &swr,
            &out_layout,
            AV_SAMPLE_FMT_S16,
            kTargetSr,
            &in_layout,
            ctx->sample_fmt,
            ctx->sample_rate > 0 ? ctx->sample_rate : kTargetSr,
            0,
            nullptr
        );
        av_channel_layout_uninit(&out_layout);
        av_channel_layout_uninit(&in_layout);
        if (swr_rc < 0 || !swr || swr_init(swr) < 0) break;

        std::vector<int16_t> staging;
        staging.reserve(kAudioChunkFrames * 2);
        bool first_chunk = true;
        std::vector<int16_t> scratch;

        auto flush_staging = [&]() {
            if (staging.empty()) return;
            engine_push_decoded_audio_chunk(
                engine,
                asset_key56,
                static_cast<uint32_t>(kTargetSr),
                staging.data(),
                staging.size(),
                first_chunk ? 1 : 0
            );
            first_chunk = false;
            staging.clear();
        };

        auto drain_decoder = [&]() {
            while (true) {
                const int r = avcodec_receive_frame(ctx, frame);
                if (r == AVERROR(EAGAIN) || r == AVERROR_EOF) break;
                if (r < 0) break;

                const int64_t delay = swr_get_delay(swr, ctx->sample_rate);
                const int64_t max_out = av_rescale_rnd(
                    delay + frame->nb_samples, kTargetSr, ctx->sample_rate, AV_ROUND_UP
                );
                if (max_out <= 0) continue;
                scratch.resize(static_cast<size_t>(max_out) * 2);
                uint8_t* out_ptrs[1] = {reinterpret_cast<uint8_t*>(scratch.data())};
                const int converted = swr_convert(
                    swr,
                    out_ptrs,
                    static_cast<int>(max_out),
                    const_cast<const uint8_t**>(frame->extended_data),
                    frame->nb_samples
                );
                if (converted > 0) {
                    staging.insert(
                        staging.end(),
                        scratch.begin(),
                        scratch.begin() + static_cast<ptrdiff_t>(converted * 2)
                    );
                    if (staging.size() >= kAudioChunkFrames * 2) {
                        flush_staging();
                    }
                }
            }
        };

        while (av_read_frame(input.fmt_ctx, pkt) >= 0) {
            if (cancel_flag && cancel_flag->load(std::memory_order_relaxed)) {
                av_packet_unref(pkt);
                break;
            }
            if (pkt->stream_index == a_idx) {
                if (avcodec_send_packet(ctx, pkt) >= 0) {
                    drain_decoder();
                }
            }
            av_packet_unref(pkt);
        }

        if (!(cancel_flag && cancel_flag->load(std::memory_order_relaxed))) {
            avcodec_send_packet(ctx, nullptr);
            drain_decoder();

            // Drain swresample buffered tail
            while (true) {
                scratch.resize(4096 * 2);
                uint8_t* out_ptrs[1] = {reinterpret_cast<uint8_t*>(scratch.data())};
                const int tail = swr_convert(swr, out_ptrs, 4096, nullptr, 0);
                if (tail <= 0) break;
                staging.insert(
                    staging.end(),
                    scratch.begin(),
                    scratch.begin() + static_cast<ptrdiff_t>(tail * 2)
                );
            }
            flush_staging();
            ok = !first_chunk;
        }
    } while (false);

    if (swr) swr_free(&swr);
    if (frame) av_frame_free(&frame);
    if (pkt) av_packet_free(&pkt);
    avcodec_free_context(&ctx);
    return ok;
#else
    (void)engine;
    (void)asset_key56;
    (void)cancel_flag;
    if (owned_fd >= 0) ::close(owned_fd);
    return false;
#endif
}

// ============================================================================
// SoftwareVideoDecoder
// ============================================================================

struct SoftwareVideoDecoder::Impl {
#ifdef AETHER_HAS_FFMPEG
    ScopedAvInput input;
    AVCodecContext* ctx = nullptr;
    SwsContext* sws = nullptr;
    AVPacket* pkt = nullptr;
    AVFrame* frame = nullptr;
    int video_stream_idx = -1;
    int32_t rotation_deg = 0;
    uint32_t scaled_w = 0;
    uint32_t scaled_h = 0;
    uint32_t out_w = 0;
    uint32_t out_h = 0;
    std::vector<uint8_t> pre_rot_rgba;
    int64_t last_pts_us = -1;
    bool open = false;
#endif
};

SoftwareVideoDecoder::SoftwareVideoDecoder() : impl_(std::make_unique<Impl>()) {}
SoftwareVideoDecoder::~SoftwareVideoDecoder() { close(); }

bool SoftwareVideoDecoder::is_open() const noexcept {
#ifdef AETHER_HAS_FFMPEG
    return impl_->open;
#else
    return false;
#endif
}

void SoftwareVideoDecoder::close() {
#ifdef AETHER_HAS_FFMPEG
    if (impl_->sws) {
        sws_freeContext(impl_->sws);
        impl_->sws = nullptr;
    }
    if (impl_->frame) av_frame_free(&impl_->frame);
    if (impl_->pkt) av_packet_free(&impl_->pkt);
    if (impl_->ctx) avcodec_free_context(&impl_->ctx);
    impl_->input.close();
    impl_->video_stream_idx = -1;
    impl_->rotation_deg = 0;
    impl_->scaled_w = 0;
    impl_->scaled_h = 0;
    impl_->out_w = 0;
    impl_->out_h = 0;
    impl_->pre_rot_rgba.clear();
    impl_->last_pts_us = -1;
    impl_->open = false;
#endif
}

bool SoftwareVideoDecoder::open_fd(int owned_fd, uint32_t max_long_edge) {
    close();
#ifdef AETHER_HAS_FFMPEG
    if (!impl_->input.open(owned_fd)) {
        return false;
    }
    const AVCodec* dec = nullptr;
    impl_->video_stream_idx =
        av_find_best_stream(impl_->input.fmt_ctx, AVMEDIA_TYPE_VIDEO, -1, -1, &dec, 0);
    if (impl_->video_stream_idx < 0 || !dec) {
        close();
        return false;
    }

    impl_->ctx = avcodec_alloc_context3(dec);
    impl_->pkt = av_packet_alloc();
    impl_->frame = av_frame_alloc();
    if (!impl_->ctx || !impl_->pkt || !impl_->frame) {
        close();
        return false;
    }

    if (avcodec_parameters_to_context(
            impl_->ctx, impl_->input.fmt_ctx->streams[impl_->video_stream_idx]->codecpar
        ) < 0) {
        close();
        return false;
    }
    impl_->ctx->thread_count = 2;
    if (avcodec_open2(impl_->ctx, dec, nullptr) < 0) {
        close();
        return false;
    }

    const uint32_t src_w = std::max(impl_->ctx->width, 2);
    const uint32_t src_h = std::max(impl_->ctx->height, 2);
    impl_->rotation_deg =
        read_stream_rotation_deg(impl_->input.fmt_ctx->streams[impl_->video_stream_idx]);
    const uint32_t long_edge = std::max(src_w, src_h);
    if (max_long_edge > 0 && long_edge > max_long_edge) {
        const double scale = static_cast<double>(max_long_edge) / static_cast<double>(long_edge);
        impl_->scaled_w =
            std::max<uint32_t>(2u, static_cast<uint32_t>(std::lround(src_w * scale)) & ~1u);
        impl_->scaled_h =
            std::max<uint32_t>(2u, static_cast<uint32_t>(std::lround(src_h * scale)) & ~1u);
    } else {
        impl_->scaled_w = src_w;
        impl_->scaled_h = src_h;
    }
    if (impl_->rotation_deg == 90 || impl_->rotation_deg == 270) {
        impl_->out_w = impl_->scaled_h;
        impl_->out_h = impl_->scaled_w;
    } else {
        impl_->out_w = impl_->scaled_w;
        impl_->out_h = impl_->scaled_h;
    }

    impl_->open = true;
    return true;
#else
    (void)max_long_edge;
    if (owned_fd >= 0) ::close(owned_fd);
    return false;
#endif
}

bool SoftwareVideoDecoder::decode_to_time(
    int64_t target_time_us,
    std::vector<uint8_t>& out_rgba,
    uint32_t& out_w,
    uint32_t& out_h
) {
#ifdef AETHER_HAS_FFMPEG
    if (!impl_->open || impl_->video_stream_idx < 0) {
        return false;
    }
    const AVStream* vst = impl_->input.fmt_ctx->streams[impl_->video_stream_idx];
    const int64_t clamped_target = std::max<int64_t>(0, target_time_us);

    const bool need_seek = (impl_->last_pts_us < 0) ||
                           (clamped_target < impl_->last_pts_us - 40'000) ||
                           (clamped_target > impl_->last_pts_us + 1'500'000);
    if (need_seek) {
        const int64_t ts = av_rescale_q(clamped_target, AVRational{1, 1'000'000}, vst->time_base);
        av_seek_frame(impl_->input.fmt_ctx, impl_->video_stream_idx, ts, AVSEEK_FLAG_BACKWARD);
        avcodec_flush_buffers(impl_->ctx);
        impl_->last_pts_us = -1;
    } else if (clamped_target <= impl_->last_pts_us + 15'000 && !out_rgba.empty()) {
        out_w = impl_->out_w;
        out_h = impl_->out_h;
        return true;
    }

    bool got_frame = false;
    int decoded_frames = 0;
    constexpr int kMaxDecodeSteps = 180;

    while (decoded_frames < kMaxDecodeSteps) {
        int r = avcodec_receive_frame(impl_->ctx, impl_->frame);
        if (r == AVERROR(EAGAIN)) {
            int read_rc = 0;
            bool sent = false;
            while ((read_rc = av_read_frame(impl_->input.fmt_ctx, impl_->pkt)) >= 0) {
                if (impl_->pkt->stream_index == impl_->video_stream_idx) {
                    avcodec_send_packet(impl_->ctx, impl_->pkt);
                    av_packet_unref(impl_->pkt);
                    sent = true;
                    break;
                }
                av_packet_unref(impl_->pkt);
            }
            if (!sent) {
                if (read_rc == AVERROR_EOF) {
                    avcodec_send_packet(impl_->ctx, nullptr);
                    continue;
                }
                break;
            }
            continue;
        }
        if (r < 0) {
            break;
        }

        ++decoded_frames;
        const int64_t raw_pts =
            impl_->frame->best_effort_timestamp != AV_NOPTS_VALUE
                ? impl_->frame->best_effort_timestamp
                : impl_->frame->pts;
        const int64_t pts_us =
            raw_pts != AV_NOPTS_VALUE
                ? av_rescale_q(raw_pts, vst->time_base, AVRational{1, 1'000'000})
                : clamped_target;
        impl_->last_pts_us = pts_us;

        if (pts_us + 20'000 >= clamped_target || decoded_frames == kMaxDecodeSteps) {
            impl_->sws = sws_getCachedContext(
                impl_->sws,
                impl_->frame->width,
                impl_->frame->height,
                static_cast<AVPixelFormat>(impl_->frame->format),
                static_cast<int>(impl_->scaled_w),
                static_cast<int>(impl_->scaled_h),
                AV_PIX_FMT_RGBA,
                SWS_BILINEAR,
                nullptr,
                nullptr,
                nullptr
            );
            if (!impl_->sws) break;

            if (impl_->rotation_deg == 0) {
                out_rgba.resize(static_cast<size_t>(impl_->out_w) * impl_->out_h * 4);
                uint8_t* dst_slices[1] = {out_rgba.data()};
                int dst_strides[1] = {static_cast<int>(impl_->out_w * 4)};
                sws_scale(
                    impl_->sws,
                    impl_->frame->data,
                    impl_->frame->linesize,
                    0,
                    impl_->frame->height,
                    dst_slices,
                    dst_strides
                );
            } else {
                const uint32_t sw = impl_->scaled_w;
                const uint32_t sh = impl_->scaled_h;
                impl_->pre_rot_rgba.resize(static_cast<size_t>(sw) * sh * 4);
                uint8_t* dst_slices[1] = {impl_->pre_rot_rgba.data()};
                int dst_strides[1] = {static_cast<int>(sw * 4)};
                sws_scale(
                    impl_->sws,
                    impl_->frame->data,
                    impl_->frame->linesize,
                    0,
                    impl_->frame->height,
                    dst_slices,
                    dst_strides
                );
                out_rgba.resize(static_cast<size_t>(impl_->out_w) * impl_->out_h * 4);
                const uint8_t* src = impl_->pre_rot_rgba.data();
                uint8_t* dst = out_rgba.data();
                for (uint32_t y = 0; y < sh; ++y) {
                    for (uint32_t x = 0; x < sw; ++x) {
                        uint32_t dx = x;
                        uint32_t dy = y;
                        if (impl_->rotation_deg == 90) {
                            dx = sh - 1u - y;
                            dy = x;
                        } else if (impl_->rotation_deg == 180) {
                            dx = sw - 1u - x;
                            dy = sh - 1u - y;
                        } else if (impl_->rotation_deg == 270) {
                            dx = y;
                            dy = sw - 1u - x;
                        }
                        const size_t si = (static_cast<size_t>(y) * sw + x) * 4u;
                        const size_t di = (static_cast<size_t>(dy) * impl_->out_w + dx) * 4u;
                        std::memcpy(dst + di, src + si, 4u);
                    }
                }
            }
            // Guarantee opaque alpha = 255 for video frames
            for (size_t i = 3; i < out_rgba.size(); i += 4) {
                out_rgba[i] = 255;
            }
            out_w = impl_->out_w;
            out_h = impl_->out_h;
            got_frame = true;
            break;
        }
    }
    return got_frame;
#else
    (void)target_time_us;
    (void)out_rgba;
    (void)out_w;
    (void)out_h;
    return false;
#endif
}

// ============================================================================
// SoftwareMp4Exporter
// ============================================================================

struct SoftwareMp4Exporter::Impl {
#ifdef AETHER_HAS_FFMPEG
    AVFormatContext* fmt_ctx = nullptr;
    AVStream* vstream = nullptr;
    AVStream* astream = nullptr;
    AVCodecContext* vctx = nullptr;
    AVCodecContext* actx = nullptr;
    SwsContext* sws = nullptr;
    AVFrame* vframe = nullptr;
    AVFrame* aframe = nullptr;
    AVPacket* pkt = nullptr;
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t fps = 30;
    int64_t next_vpts = 0;
    int64_t next_apts = 0;
    std::vector<uint8_t> flip_buf;
    std::vector<float> audio_fifo;
    bool open = false;

    bool drain_encoder(AVCodecContext* enc, AVStream* st) {
        while (true) {
            const int r = avcodec_receive_packet(enc, pkt);
            if (r == AVERROR(EAGAIN) || r == AVERROR_EOF) return true;
            if (r < 0) return false;
            av_packet_rescale_ts(pkt, enc->time_base, st->time_base);
            pkt->stream_index = st->index;
            const int wr = av_interleaved_write_frame(fmt_ctx, pkt);
            av_packet_unref(pkt);
            if (wr < 0) return false;
        }
    }

    bool encode_audio_block(const float* lr_interleaved, int nb_samples) {
        if (av_frame_make_writable(aframe) < 0) return false;
        aframe->nb_samples = nb_samples;
        aframe->pts = next_apts;
        next_apts += nb_samples;

        auto* ch0 = reinterpret_cast<float*>(aframe->data[0]);
        auto* ch1 = reinterpret_cast<float*>(aframe->data[1]);
        for (int i = 0; i < nb_samples; ++i) {
            ch0[i] = lr_interleaved[i * 2];
            ch1[i] = lr_interleaved[i * 2 + 1];
        }
        if (avcodec_send_frame(actx, aframe) < 0) return false;
        return drain_encoder(actx, astream);
    }

    void cleanup() {
        if (sws) {
            sws_freeContext(sws);
            sws = nullptr;
        }
        if (vframe) av_frame_free(&vframe);
        if (aframe) av_frame_free(&aframe);
        if (pkt) av_packet_free(&pkt);
        if (vctx) avcodec_free_context(&vctx);
        if (actx) avcodec_free_context(&actx);
        if (fmt_ctx) {
            if (!(fmt_ctx->oformat->flags & AVFMT_NOFILE) && fmt_ctx->pb) {
                avio_closep(&fmt_ctx->pb);
            }
            avformat_free_context(fmt_ctx);
            fmt_ctx = nullptr;
        }
        vstream = nullptr;
        astream = nullptr;
        audio_fifo.clear();
        flip_buf.clear();
        open = false;
    }
#endif
};

SoftwareMp4Exporter::SoftwareMp4Exporter() : impl_(std::make_unique<Impl>()) {}
SoftwareMp4Exporter::~SoftwareMp4Exporter() { abort(); }

bool SoftwareMp4Exporter::open(
    const std::string& output_path,
    uint32_t width,
    uint32_t height,
    uint32_t fps,
    uint32_t video_bitrate,
    uint32_t audio_sample_rate,
    uint32_t audio_bitrate
) {
    abort();
#ifdef AETHER_HAS_FFMPEG
    const uint32_t w = std::max<uint32_t>(16u, width & ~1u);
    const uint32_t h = std::max<uint32_t>(16u, height & ~1u);
    const uint32_t safe_fps = std::clamp(fps, 1u, 120u);

    if (avformat_alloc_output_context2(&impl_->fmt_ctx, nullptr, "mp4", output_path.c_str()) < 0 ||
        !impl_->fmt_ctx) {
        MEDIA_LOGE("avformat_alloc_output_context2 failed for %s", output_path.c_str());
        return false;
    }

    // 1. Video Encoder (prefer libx264, fallback to H.264 or MPEG4)
    const AVCodec* vcodec = avcodec_find_encoder_by_name("libx264");
    if (!vcodec) vcodec = avcodec_find_encoder(AV_CODEC_ID_H264);
    if (!vcodec) vcodec = avcodec_find_encoder(AV_CODEC_ID_MPEG4);
    if (!vcodec) {
        MEDIA_LOGE("No compatible video encoder found in FFmpeg");
        impl_->cleanup();
        return false;
    }

    impl_->vstream = avformat_new_stream(impl_->fmt_ctx, nullptr);
    impl_->vctx = avcodec_alloc_context3(vcodec);
    if (!impl_->vstream || !impl_->vctx) {
        impl_->cleanup();
        return false;
    }
    impl_->vctx->width = static_cast<int>(w);
    impl_->vctx->height = static_cast<int>(h);
    impl_->vctx->time_base = AVRational{1, static_cast<int>(safe_fps)};
    impl_->vctx->framerate = AVRational{static_cast<int>(safe_fps), 1};
    impl_->vctx->pix_fmt = AV_PIX_FMT_YUV420P;
    impl_->vctx->bit_rate = static_cast<int64_t>(video_bitrate);
    impl_->vctx->gop_size = static_cast<int>(safe_fps);
    impl_->vctx->max_b_frames = 0;
    if (impl_->fmt_ctx->oformat->flags & AVFMT_GLOBALHEADER) {
        impl_->vctx->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
    }
    if (std::strcmp(vcodec->name, "libx264") == 0) {
        av_opt_set(impl_->vctx->priv_data, "preset", "veryfast", 0);
        av_opt_set(impl_->vctx->priv_data, "profile", "high", 0);
    }
    if (avcodec_open2(impl_->vctx, vcodec, nullptr) < 0) {
        MEDIA_LOGE("Failed to open video encoder %s", vcodec->name);
        impl_->cleanup();
        return false;
    }
    if (avcodec_parameters_from_context(impl_->vstream->codecpar, impl_->vctx) < 0) {
        impl_->cleanup();
        return false;
    }
    impl_->vstream->time_base = impl_->vctx->time_base;

    // 2. Audio Encoder (AAC stereo 48kHz FLTP)
    const AVCodec* acodec = avcodec_find_encoder(AV_CODEC_ID_AAC);
    if (!acodec) {
        MEDIA_LOGE("AAC encoder not available in FFmpeg");
        impl_->cleanup();
        return false;
    }
    impl_->astream = avformat_new_stream(impl_->fmt_ctx, nullptr);
    impl_->actx = avcodec_alloc_context3(acodec);
    if (!impl_->astream || !impl_->actx) {
        impl_->cleanup();
        return false;
    }
    av_channel_layout_default(&impl_->actx->ch_layout, 2);
    impl_->actx->sample_rate = static_cast<int>(audio_sample_rate);
    impl_->actx->sample_fmt = AV_SAMPLE_FMT_FLTP;
    impl_->actx->bit_rate = static_cast<int64_t>(audio_bitrate);
    impl_->actx->time_base = AVRational{1, static_cast<int>(audio_sample_rate)};
    if (impl_->fmt_ctx->oformat->flags & AVFMT_GLOBALHEADER) {
        impl_->actx->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
    }
    if (avcodec_open2(impl_->actx, acodec, nullptr) < 0) {
        MEDIA_LOGE("Failed to open AAC audio encoder");
        impl_->cleanup();
        return false;
    }
    if (avcodec_parameters_from_context(impl_->astream->codecpar, impl_->actx) < 0) {
        impl_->cleanup();
        return false;
    }
    impl_->astream->time_base = impl_->actx->time_base;

    // 3. Allocate frames, packet & SwsContext
    impl_->vframe = av_frame_alloc();
    impl_->aframe = av_frame_alloc();
    impl_->pkt = av_packet_alloc();
    if (!impl_->vframe || !impl_->aframe || !impl_->pkt) {
        impl_->cleanup();
        return false;
    }
    impl_->vframe->format = impl_->vctx->pix_fmt;
    impl_->vframe->width = impl_->vctx->width;
    impl_->vframe->height = impl_->vctx->height;
    if (av_frame_get_buffer(impl_->vframe, 32) < 0) {
        impl_->cleanup();
        return false;
    }

    const int frame_samples = impl_->actx->frame_size > 0 ? impl_->actx->frame_size : 1024;
    impl_->aframe->format = impl_->actx->sample_fmt;
    av_channel_layout_copy(&impl_->aframe->ch_layout, &impl_->actx->ch_layout);
    impl_->aframe->sample_rate = impl_->actx->sample_rate;
    impl_->aframe->nb_samples = frame_samples;
    if (av_frame_get_buffer(impl_->aframe, 0) < 0) {
        impl_->cleanup();
        return false;
    }

    impl_->sws = sws_getContext(
        static_cast<int>(w),
        static_cast<int>(h),
        AV_PIX_FMT_RGBA,
        static_cast<int>(w),
        static_cast<int>(h),
        AV_PIX_FMT_YUV420P,
        SWS_BILINEAR,
        nullptr,
        nullptr,
        nullptr
    );
    if (!impl_->sws) {
        impl_->cleanup();
        return false;
    }

    if (!(impl_->fmt_ctx->oformat->flags & AVFMT_NOFILE)) {
        if (avio_open(&impl_->fmt_ctx->pb, output_path.c_str(), AVIO_FLAG_WRITE) < 0) {
            MEDIA_LOGE("avio_open failed for %s", output_path.c_str());
            impl_->cleanup();
            return false;
        }
    }

    AVDictionary* mux_opts = nullptr;
    av_dict_set(&mux_opts, "movflags", "+faststart", 0);
    const int hdr_rc = avformat_write_header(impl_->fmt_ctx, &mux_opts);
    av_dict_free(&mux_opts);
    if (hdr_rc < 0) {
        MEDIA_LOGE("avformat_write_header failed (%d)", hdr_rc);
        impl_->cleanup();
        return false;
    }

    impl_->width = w;
    impl_->height = h;
    impl_->fps = safe_fps;
    impl_->next_vpts = 0;
    impl_->next_apts = 0;
    impl_->open = true;
    return true;
#else
    (void)output_path;
    (void)width;
    (void)height;
    (void)fps;
    (void)video_bitrate;
    (void)audio_sample_rate;
    (void)audio_bitrate;
    return false;
#endif
}

bool SoftwareMp4Exporter::write_video_frame_rgba(
    const uint8_t* rgba_data,
    int src_stride,
    bool flip_vertical
) {
#ifdef AETHER_HAS_FFMPEG
    if (!impl_->open || !rgba_data) return false;
    if (av_frame_make_writable(impl_->vframe) < 0) return false;

    const uint8_t* src_ptr = rgba_data;
    int effective_stride = src_stride;
    if (flip_vertical) {
        const size_t row_bytes = static_cast<size_t>(impl_->width) * 4;
        impl_->flip_buf.resize(row_bytes * impl_->height);
        for (uint32_t y = 0; y < impl_->height; ++y) {
            const uint8_t* src_row = rgba_data + static_cast<size_t>(impl_->height - 1 - y) * src_stride;
            uint8_t* dst_row = impl_->flip_buf.data() + static_cast<size_t>(y) * row_bytes;
            std::memcpy(dst_row, src_row, row_bytes);
        }
        src_ptr = impl_->flip_buf.data();
        effective_stride = static_cast<int>(row_bytes);
    }

    const uint8_t* src_slices[1] = {src_ptr};
    int src_strides[1] = {effective_stride};
    sws_scale(
        impl_->sws,
        src_slices,
        src_strides,
        0,
        static_cast<int>(impl_->height),
        impl_->vframe->data,
        impl_->vframe->linesize
    );

    impl_->vframe->pts = impl_->next_vpts++;
    if (avcodec_send_frame(impl_->vctx, impl_->vframe) < 0) return false;
    return impl_->drain_encoder(impl_->vctx, impl_->vstream);
#else
    (void)rgba_data;
    (void)src_stride;
    (void)flip_vertical;
    return false;
#endif
}

bool SoftwareMp4Exporter::write_audio_pcm_f32(const float* interleaved_lr, size_t num_frames) {
#ifdef AETHER_HAS_FFMPEG
    if (!impl_->open || !interleaved_lr || num_frames == 0) return true;
    impl_->audio_fifo.insert(
        impl_->audio_fifo.end(), interleaved_lr, interleaved_lr + num_frames * 2
    );
    const size_t block_frames =
        static_cast<size_t>(impl_->actx->frame_size > 0 ? impl_->actx->frame_size : 1024);
    const size_t block_floats = block_frames * 2;

    size_t consumed = 0;
    while (impl_->audio_fifo.size() - consumed >= block_floats) {
        if (!impl_->encode_audio_block(
                impl_->audio_fifo.data() + consumed, static_cast<int>(block_frames)
            )) {
            return false;
        }
        consumed += block_floats;
    }
    if (consumed > 0) {
        impl_->audio_fifo.erase(
            impl_->audio_fifo.begin(), impl_->audio_fifo.begin() + static_cast<ptrdiff_t>(consumed)
        );
    }
    return true;
#else
    (void)interleaved_lr;
    (void)num_frames;
    return false;
#endif
}

bool SoftwareMp4Exporter::finish() {
#ifdef AETHER_HAS_FFMPEG
    if (!impl_->open) return false;

    bool ok = true;
    // Flush trailing audio FIFO (zero-padded to AAC frame_size)
    if (!impl_->audio_fifo.empty()) {
        const size_t block_frames =
            static_cast<size_t>(impl_->actx->frame_size > 0 ? impl_->actx->frame_size : 1024);
        impl_->audio_fifo.resize(block_frames * 2, 0.0f);
        ok = impl_->encode_audio_block(impl_->audio_fifo.data(), static_cast<int>(block_frames));
        impl_->audio_fifo.clear();
    }

    if (ok) {
        avcodec_send_frame(impl_->vctx, nullptr);
        ok = impl_->drain_encoder(impl_->vctx, impl_->vstream);
    }
    if (ok) {
        avcodec_send_frame(impl_->actx, nullptr);
        ok = impl_->drain_encoder(impl_->actx, impl_->astream);
    }
    if (ok) {
        ok = (av_write_trailer(impl_->fmt_ctx) >= 0);
    }

    impl_->cleanup();
    return ok;
#else
    return false;
#endif
}

void SoftwareMp4Exporter::abort() {
#ifdef AETHER_HAS_FFMPEG
    impl_->cleanup();
#endif
}

// ============================================================================
// Sprint 07: Smart Proxy 540p All-Intra (-g 1) Transcoder & Filmstrip Extractor
// ============================================================================

#ifdef AETHER_HAS_FFMPEG
namespace {
void rotate_rgba_upright(
    const uint8_t* src,
    uint32_t sw,
    uint32_t sh,
    int32_t rotation_deg,
    uint8_t* dst,
    uint32_t dw,
    uint32_t dh
) {
    (void)dh;
    if (rotation_deg == 0) {
        std::memcpy(dst, src, static_cast<size_t>(sw) * sh * 4u);
        return;
    }
    for (uint32_t y = 0; y < sh; ++y) {
        for (uint32_t x = 0; x < sw; ++x) {
            uint32_t dx = x;
            uint32_t dy = y;
            if (rotation_deg == 90) {
                dx = sh - 1u - y;
                dy = x;
            } else if (rotation_deg == 180) {
                dx = sw - 1u - x;
                dy = sh - 1u - y;
            } else if (rotation_deg == 270) {
                dx = y;
                dy = sw - 1u - x;
            }
            const size_t si = (static_cast<size_t>(y) * sw + x) * 4u;
            const size_t di = (static_cast<size_t>(dy) * dw + dx) * 4u;
            std::memcpy(dst + di, src + si, 4u);
        }
    }
}
}  // namespace
#endif

bool generate_all_intra_proxy_fd(
    int owned_fd,
    const std::string& output_mp4_path,
    uint32_t target_short_edge,
    uint32_t crf,
    const std::atomic<bool>* cancel_flag,
    ProxyProgressFn progress_cb,
    void* progress_user_data
) {
#ifdef AETHER_HAS_FFMPEG
    ScopedAvInput input;
    if (!input.open(owned_fd)) {
        return false;
    }

    const AVCodec* dec = nullptr;
    const int v_idx = av_find_best_stream(input.fmt_ctx, AVMEDIA_TYPE_VIDEO, -1, -1, &dec, 0);
    if (v_idx < 0 || !dec) {
        return false;
    }
    const AVStream* in_vst = input.fmt_ctx->streams[v_idx];
    const int32_t rot_deg = read_stream_rotation_deg(in_vst);
    const int64_t dur_us = std::max<int64_t>(stream_duration_us(input.fmt_ctx, in_vst), 1'000'000LL);

    AVCodecContext* dec_ctx = avcodec_alloc_context3(dec);
    if (!dec_ctx) return false;
    if (avcodec_parameters_to_context(dec_ctx, in_vst->codecpar) < 0) {
        avcodec_free_context(&dec_ctx);
        return false;
    }
    dec_ctx->thread_count = 2;
    if (avcodec_open2(dec_ctx, dec, nullptr) < 0) {
        avcodec_free_context(&dec_ctx);
        return false;
    }

    const uint32_t coded_w = std::max<uint32_t>(static_cast<uint32_t>(std::max(dec_ctx->width, 16)), 16u);
    const uint32_t coded_h = std::max<uint32_t>(static_cast<uint32_t>(std::max(dec_ctx->height, 16)), 16u);
    const uint32_t disp_w = (rot_deg == 90 || rot_deg == 270) ? coded_h : coded_w;
    const uint32_t disp_h = (rot_deg == 90 || rot_deg == 270) ? coded_w : coded_h;

    const uint32_t short_edge = std::min(disp_w, disp_h);
    const uint32_t capped_short = std::clamp(target_short_edge, 144u, 2160u);
    double scale = 1.0;
    if (short_edge > capped_short) {
        scale = static_cast<double>(capped_short) / static_cast<double>(short_edge);
    }

    const uint32_t scaled_coded_w =
        std::max<uint32_t>(16u, static_cast<uint32_t>(std::lround(coded_w * scale)) & ~1u);
    const uint32_t scaled_coded_h =
        std::max<uint32_t>(16u, static_cast<uint32_t>(std::lround(coded_h * scale)) & ~1u);
    const uint32_t out_w = (rot_deg == 90 || rot_deg == 270) ? scaled_coded_h : scaled_coded_w;
    const uint32_t out_h = (rot_deg == 90 || rot_deg == 270) ? scaled_coded_w : scaled_coded_h;

    AVFormatContext* out_fmt = nullptr;
    AVStream* out_vst = nullptr;
    AVCodecContext* enc_ctx = nullptr;
    SwsContext* sws_to_rgba = nullptr;
    SwsContext* sws_to_yuv = nullptr;
    AVPacket* in_pkt = av_packet_alloc();
    AVPacket* out_pkt = av_packet_alloc();
    AVFrame* dec_frame = av_frame_alloc();
    AVFrame* enc_frame = av_frame_alloc();

    bool ok = false;
    bool cancelled = false;

    do {
        if (!in_pkt || !out_pkt || !dec_frame || !enc_frame) break;
        if (avformat_alloc_output_context2(&out_fmt, nullptr, "mp4", output_mp4_path.c_str()) < 0 ||
            !out_fmt) {
            break;
        }

        const AVCodec* vcodec = avcodec_find_encoder_by_name("libx264");
        if (!vcodec) vcodec = avcodec_find_encoder(AV_CODEC_ID_H264);
        if (!vcodec) vcodec = avcodec_find_encoder(AV_CODEC_ID_MPEG4);
        if (!vcodec) break;

        out_vst = avformat_new_stream(out_fmt, nullptr);
        enc_ctx = avcodec_alloc_context3(vcodec);
        if (!out_vst || !enc_ctx) break;

        enc_ctx->width = static_cast<int>(out_w);
        enc_ctx->height = static_cast<int>(out_h);
        enc_ctx->pix_fmt = AV_PIX_FMT_YUV420P;
        // Millisecond timebase is valid across both libx264 and MPEG4 fallback (max 65535).
        enc_ctx->time_base = AVRational{1, 1000};
        enc_ctx->gop_size = 1;       // 100% All-Intra (-g 1) for instant O(1) reverse/scrubbing
        enc_ctx->keyint_min = 1;
        enc_ctx->max_b_frames = 0;
        enc_ctx->thread_count = 2;

        if (std::strcmp(vcodec->name, "libx264") == 0) {
            const std::string crf_str = std::to_string(std::clamp(crf, 12u, 32u));
            av_opt_set(enc_ctx->priv_data, "preset", "ultrafast", 0);
            av_opt_set(enc_ctx->priv_data, "tune", "fastdecode", 0);
            av_opt_set(enc_ctx->priv_data, "crf", crf_str.c_str(), 0);
        } else {
            enc_ctx->bit_rate = static_cast<int64_t>(out_w) * out_h * 12;
        }
        if (out_fmt->oformat->flags & AVFMT_GLOBALHEADER) {
            enc_ctx->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
        }

        if (avcodec_open2(enc_ctx, vcodec, nullptr) < 0) break;
        if (avcodec_parameters_from_context(out_vst->codecpar, enc_ctx) < 0) break;
        out_vst->time_base = enc_ctx->time_base;

        if (!(out_fmt->oformat->flags & AVFMT_NOFILE)) {
            if (avio_open(&out_fmt->pb, output_mp4_path.c_str(), AVIO_FLAG_WRITE) < 0) break;
        }
        AVDictionary* mux_opts = nullptr;
        av_dict_set(&mux_opts, "movflags", "+faststart", 0);
        const int hdr_rc = avformat_write_header(out_fmt, &mux_opts);
        av_dict_free(&mux_opts);
        if (hdr_rc < 0) break;

        enc_frame->format = AV_PIX_FMT_YUV420P;
        enc_frame->width = static_cast<int>(out_w);
        enc_frame->height = static_cast<int>(out_h);
        if (av_frame_get_buffer(enc_frame, 32) < 0) break;

        std::vector<uint8_t> pre_rot_rgba;
        std::vector<uint8_t> upright_rgba;
        if (rot_deg != 0) {
            pre_rot_rgba.resize(static_cast<size_t>(scaled_coded_w) * scaled_coded_h * 4u);
            upright_rgba.resize(static_cast<size_t>(out_w) * out_h * 4u);
            sws_to_yuv = sws_getContext(
                static_cast<int>(out_w),
                static_cast<int>(out_h),
                AV_PIX_FMT_RGBA,
                static_cast<int>(out_w),
                static_cast<int>(out_h),
                AV_PIX_FMT_YUV420P,
                SWS_FAST_BILINEAR,
                nullptr,
                nullptr,
                nullptr
            );
            if (!sws_to_yuv) break;
        }

        auto drain_enc = [&]() -> bool {
            while (true) {
                const int r = avcodec_receive_packet(enc_ctx, out_pkt);
                if (r == AVERROR(EAGAIN) || r == AVERROR_EOF) return true;
                if (r < 0) return false;
                av_packet_rescale_ts(out_pkt, enc_ctx->time_base, out_vst->time_base);
                out_pkt->stream_index = out_vst->index;
                const int wr = av_interleaved_write_frame(out_fmt, out_pkt);
                av_packet_unref(out_pkt);
                if (wr < 0) return false;
            }
        };

        int64_t last_pts_ms = -1;
        int last_reported_pct = -1;
        uint32_t encoded_frames = 0;

        auto process_decoded = [&]() -> bool {
            while (true) {
                const int r = avcodec_receive_frame(dec_ctx, dec_frame);
                if (r == AVERROR(EAGAIN) || r == AVERROR_EOF) return true;
                if (r < 0) return false;

                if (cancel_flag && cancel_flag->load(std::memory_order_relaxed)) {
                    cancelled = true;
                    return false;
                }

                if (av_frame_make_writable(enc_frame) < 0) return false;

                if (rot_deg == 0) {
                    sws_to_yuv = sws_getCachedContext(
                        sws_to_yuv,
                        dec_frame->width,
                        dec_frame->height,
                        static_cast<AVPixelFormat>(dec_frame->format),
                        static_cast<int>(out_w),
                        static_cast<int>(out_h),
                        AV_PIX_FMT_YUV420P,
                        SWS_FAST_BILINEAR,
                        nullptr,
                        nullptr,
                        nullptr
                    );
                    if (!sws_to_yuv) return false;
                    sws_scale(
                        sws_to_yuv,
                        dec_frame->data,
                        dec_frame->linesize,
                        0,
                        dec_frame->height,
                        enc_frame->data,
                        enc_frame->linesize
                    );
                } else {
                    sws_to_rgba = sws_getCachedContext(
                        sws_to_rgba,
                        dec_frame->width,
                        dec_frame->height,
                        static_cast<AVPixelFormat>(dec_frame->format),
                        static_cast<int>(scaled_coded_w),
                        static_cast<int>(scaled_coded_h),
                        AV_PIX_FMT_RGBA,
                        SWS_FAST_BILINEAR,
                        nullptr,
                        nullptr,
                        nullptr
                    );
                    if (!sws_to_rgba) return false;
                    uint8_t* rgba_slices[1] = {pre_rot_rgba.data()};
                    int rgba_strides[1] = {static_cast<int>(scaled_coded_w * 4u)};
                    sws_scale(
                        sws_to_rgba,
                        dec_frame->data,
                        dec_frame->linesize,
                        0,
                        dec_frame->height,
                        rgba_slices,
                        rgba_strides
                    );
                    rotate_rgba_upright(
                        pre_rot_rgba.data(),
                        scaled_coded_w,
                        scaled_coded_h,
                        rot_deg,
                        upright_rgba.data(),
                        out_w,
                        out_h
                    );
                    const uint8_t* up_slices[1] = {upright_rgba.data()};
                    int up_strides[1] = {static_cast<int>(out_w * 4u)};
                    sws_scale(
                        sws_to_yuv,
                        up_slices,
                        up_strides,
                        0,
                        static_cast<int>(out_h),
                        enc_frame->data,
                        enc_frame->linesize
                    );
                }

                const int64_t raw_pts =
                    dec_frame->best_effort_timestamp != AV_NOPTS_VALUE
                        ? dec_frame->best_effort_timestamp
                        : dec_frame->pts;
                int64_t pts_ms = last_pts_ms + 33;
                if (raw_pts != AV_NOPTS_VALUE) {
                    pts_ms = av_rescale_q(raw_pts, in_vst->time_base, AVRational{1, 1000});
                }
                if (pts_ms <= last_pts_ms) {
                    pts_ms = last_pts_ms + 1;
                }
                last_pts_ms = pts_ms;
                enc_frame->pts = pts_ms;
                enc_frame->pict_type = AV_PICTURE_TYPE_I;

                if (avcodec_send_frame(enc_ctx, enc_frame) < 0) return false;
                if (!drain_enc()) return false;
                ++encoded_frames;

                if (progress_cb) {
                    const int pct = static_cast<int>(
                        std::clamp<int64_t>((pts_ms * 1000LL * 99LL) / dur_us, 0, 99)
                    );
                    if (pct != last_reported_pct) {
                        last_reported_pct = pct;
                        if (!progress_cb(pct, progress_user_data)) {
                            cancelled = true;
                            return false;
                        }
                    }
                }
            }
        };

        bool loop_ok = true;
        while (av_read_frame(input.fmt_ctx, in_pkt) >= 0) {
            if (cancel_flag && cancel_flag->load(std::memory_order_relaxed)) {
                cancelled = true;
                av_packet_unref(in_pkt);
                break;
            }
            if (in_pkt->stream_index == v_idx) {
                if (avcodec_send_packet(dec_ctx, in_pkt) >= 0) {
                    if (!process_decoded()) {
                        av_packet_unref(in_pkt);
                        loop_ok = false;
                        break;
                    }
                }
            }
            av_packet_unref(in_pkt);
        }

        if (loop_ok && !cancelled) {
            avcodec_send_packet(dec_ctx, nullptr);
            loop_ok = process_decoded();
        }
        if (loop_ok && !cancelled && encoded_frames > 0) {
            avcodec_send_frame(enc_ctx, nullptr);
            if (drain_enc() && av_write_trailer(out_fmt) >= 0) {
                ok = true;
                if (progress_cb) {
                    progress_cb(100, progress_user_data);
                }
            }
        }
    } while (false);

    if (sws_to_rgba) sws_freeContext(sws_to_rgba);
    if (sws_to_yuv) sws_freeContext(sws_to_yuv);
    if (enc_frame) av_frame_free(&enc_frame);
    if (dec_frame) av_frame_free(&dec_frame);
    if (out_pkt) av_packet_free(&out_pkt);
    if (in_pkt) av_packet_free(&in_pkt);
    if (enc_ctx) avcodec_free_context(&enc_ctx);
    if (out_fmt) {
        if (!(out_fmt->oformat->flags & AVFMT_NOFILE) && out_fmt->pb) {
            avio_closep(&out_fmt->pb);
        }
        avformat_free_context(out_fmt);
    }
    avcodec_free_context(&dec_ctx);

    if (!ok) {
        std::remove(output_mp4_path.c_str());
    }
    return ok;
#else
    (void)output_mp4_path;
    (void)target_short_edge;
    (void)crf;
    (void)cancel_flag;
    (void)progress_cb;
    (void)progress_user_data;
    if (owned_fd >= 0) ::close(owned_fd);
    return false;
#endif
}

ThumbnailStripResult extract_video_thumbnails_fd(
    int owned_fd,
    uint32_t max_frames,
    uint32_t target_height
) {
    ThumbnailStripResult res{};
#ifdef AETHER_HAS_FFMPEG
    ScopedAvInput input;
    if (!input.open(owned_fd)) {
        return res;
    }

    const AVCodec* dec = nullptr;
    const int v_idx = av_find_best_stream(input.fmt_ctx, AVMEDIA_TYPE_VIDEO, -1, -1, &dec, 0);
    if (v_idx < 0 || !dec) {
        return res;
    }
    const AVStream* vst = input.fmt_ctx->streams[v_idx];
    const int32_t rot_deg = read_stream_rotation_deg(vst);
    const int64_t dur_us = std::max<int64_t>(stream_duration_us(input.fmt_ctx, vst), 100'000LL);

    AVCodecContext* ctx = avcodec_alloc_context3(dec);
    AVPacket* pkt = av_packet_alloc();
    AVFrame* frame = av_frame_alloc();
    SwsContext* sws = nullptr;

    do {
        if (!ctx || !pkt || !frame) break;
        if (avcodec_parameters_to_context(ctx, vst->codecpar) < 0) break;
        ctx->thread_count = 2;
        if (avcodec_open2(ctx, dec, nullptr) < 0) break;

        const uint32_t coded_w = std::max<uint32_t>(static_cast<uint32_t>(std::max(ctx->width, 2)), 2u);
        const uint32_t coded_h = std::max<uint32_t>(static_cast<uint32_t>(std::max(ctx->height, 2)), 2u);
        const uint32_t disp_w = (rot_deg == 90 || rot_deg == 270) ? coded_h : coded_w;
        const uint32_t disp_h = (rot_deg == 90 || rot_deg == 270) ? coded_w : coded_h;

        const uint32_t th = std::clamp(target_height, 32u, 180u) & ~1u;
        const double aspect = static_cast<double>(disp_w) / static_cast<double>(std::max(disp_h, 1u));
        const uint32_t tw =
            std::clamp<uint32_t>(static_cast<uint32_t>(std::lround(th * aspect)), 48u, 160u) & ~1u;

        const uint32_t scaled_w = (rot_deg == 90 || rot_deg == 270) ? th : tw;
        const uint32_t scaled_h = (rot_deg == 90 || rot_deg == 270) ? tw : th;

        const uint32_t count = std::clamp(max_frames, 1u, 16u);
        const size_t frame_bytes = static_cast<size_t>(tw) * th * 4u;
        res.rgba_frames.reserve(frame_bytes * count);

        std::vector<uint8_t> pre_rot(static_cast<size_t>(scaled_w) * scaled_h * 4u);
        std::vector<uint8_t> upright(frame_bytes);

        for (uint32_t idx = 0; idx < count; ++idx) {
            const int64_t target_us =
                (dur_us * static_cast<int64_t>(idx * 2u + 1u)) / static_cast<int64_t>(count * 2u);
            const int64_t ts = av_rescale_q(target_us, AVRational{1, 1'000'000}, vst->time_base);
            av_seek_frame(input.fmt_ctx, v_idx, ts, AVSEEK_FLAG_BACKWARD);
            avcodec_flush_buffers(ctx);

            bool got = false;
            int steps = 0;
            constexpr int kMaxThumbSteps = 60;
            while (!got && steps < kMaxThumbSteps) {
                const int r = avcodec_receive_frame(ctx, frame);
                if (r == AVERROR(EAGAIN)) {
                    bool sent = false;
                    int rrc = 0;
                    while ((rrc = av_read_frame(input.fmt_ctx, pkt)) >= 0) {
                        if (pkt->stream_index == v_idx) {
                            avcodec_send_packet(ctx, pkt);
                            av_packet_unref(pkt);
                            sent = true;
                            break;
                        }
                        av_packet_unref(pkt);
                    }
                    if (!sent) {
                        if (rrc == AVERROR_EOF) {
                            avcodec_send_packet(ctx, nullptr);
                            continue;
                        }
                        break;
                    }
                    continue;
                }
                if (r < 0) break;
                ++steps;

                sws = sws_getCachedContext(
                    sws,
                    frame->width,
                    frame->height,
                    static_cast<AVPixelFormat>(frame->format),
                    static_cast<int>(scaled_w),
                    static_cast<int>(scaled_h),
                    AV_PIX_FMT_RGBA,
                    SWS_FAST_BILINEAR,
                    nullptr,
                    nullptr,
                    nullptr
                );
                if (!sws) break;

                uint8_t* dst_slices[1] = {rot_deg == 0 ? upright.data() : pre_rot.data()};
                int dst_strides[1] = {static_cast<int>(scaled_w * 4u)};
                sws_scale(
                    sws,
                    frame->data,
                    frame->linesize,
                    0,
                    frame->height,
                    dst_slices,
                    dst_strides
                );
                if (rot_deg != 0) {
                    rotate_rgba_upright(
                        pre_rot.data(), scaled_w, scaled_h, rot_deg, upright.data(), tw, th
                    );
                }
                for (size_t b = 3; b < frame_bytes; b += 4) {
                    upright[b] = 255;
                }
                res.rgba_frames.insert(res.rgba_frames.end(), upright.begin(), upright.end());
                ++res.frame_count;
                got = true;
            }
        }

        if (res.frame_count > 0) {
            res.ok = true;
            res.thumb_width = tw;
            res.thumb_height = th;
        }
    } while (false);

    if (sws) sws_freeContext(sws);
    if (frame) av_frame_free(&frame);
    if (pkt) av_packet_free(&pkt);
    if (ctx) avcodec_free_context(&ctx);
    return res;
#else
    (void)max_frames;
    (void)target_height;
    if (owned_fd >= 0) ::close(owned_fd);
    return res;
#endif
}

}  // namespace aether::hal
