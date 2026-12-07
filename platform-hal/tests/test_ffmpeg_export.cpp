#include "hal/ffmpeg_media.hpp"

#include <atomic>
#include <cassert>
#include <cmath>
#include <cstdio>
#include <fcntl.h>
#include <string>
#include <unistd.h>
#include <vector>

namespace {
std::atomic<size_t> g_received_audio_samples{0};
}

// Host C++ HAL test stub receiving chunks pushed by decode_audio_fd_to_engine.
extern "C" void engine_push_decoded_audio_chunk(
    const struct EngineHandle*,
    uint64_t,
    uint32_t sample_rate,
    const int16_t* samples_ptr,
    uintptr_t samples_len,
    uint8_t
) {
    assert(sample_rate == 48'000);
    if (samples_ptr && samples_len > 0) {
        g_received_audio_samples.fetch_add(samples_len, std::memory_order_relaxed);
    }
}

int main() {
    const std::string out_path = "/tmp/aether_ci_test_export.mp4";
    std::remove(out_path.c_str());

    constexpr uint32_t kW = 320;
    constexpr uint32_t kH = 240;
    constexpr uint32_t kFps = 30;
    constexpr uint32_t kFrames = 30;  // 1.0 second
    constexpr uint32_t kSr = 48'000;

    aether::hal::SoftwareMp4Exporter exporter;
    assert(exporter.open(out_path, kW, kH, kFps, 1'500'000, kSr, 128'000));

    std::vector<uint8_t> frame_rgba(kW * kH * 4, 255);
    std::vector<float> audio_chunk((kSr / kFps) * 2, 0.0f);

    for (uint32_t f = 0; f < kFrames; ++f) {
        const uint8_t r = static_cast<uint8_t>((f * 8) % 256);
        const uint8_t g = static_cast<uint8_t>(255 - ((f * 6) % 256));
        for (size_t i = 0; i < kW * kH; ++i) {
            frame_rgba[i * 4 + 0] = r;
            frame_rgba[i * 4 + 1] = g;
            frame_rgba[i * 4 + 2] = 180;
            frame_rgba[i * 4 + 3] = 255;
        }
        assert(exporter.write_video_frame_rgba(frame_rgba.data(), static_cast<int>(kW * 4), true));

        const size_t frames_per_tick = kSr / kFps;
        for (size_t s = 0; s < frames_per_tick; ++s) {
            const double t = static_cast<double>(f * frames_per_tick + s) / static_cast<double>(kSr);
            const float sample =
                0.25f * static_cast<float>(std::sin(2.0 * 3.141592653589793 * 440.0 * t));
            audio_chunk[s * 2 + 0] = sample;
            audio_chunk[s * 2 + 1] = sample;
        }
        assert(exporter.write_audio_pcm_f32(audio_chunk.data(), frames_per_tick));
    }
    assert(exporter.finish());

    // 1. Probe exported MP4 via fd to verify container, A/V streams, resolution & duration
    const int fd = ::open(out_path.c_str(), O_RDONLY);
    assert(fd >= 0);
    const aether::hal::ProbedMediaInfo probed = aether::hal::probe_media_fd(fd);
    assert(probed.ok);
    assert(probed.has_video);
    assert(probed.has_audio);
    assert(probed.width == kW);
    assert(probed.height == kH);
    assert(probed.duration_us >= 900'000);

    // 2. Verify SoftwareVideoDecoder decodes a frame cleanly back to RGBA
    const int fd2 = ::open(out_path.c_str(), O_RDONLY);
    assert(fd2 >= 0);
    aether::hal::SoftwareVideoDecoder decoder;
    assert(decoder.open_fd(fd2, 320));
    std::vector<uint8_t> decoded;
    uint32_t dec_w = 0;
    uint32_t dec_h = 0;
    assert(decoder.decode_to_time(500'000, decoded, dec_w, dec_h));
    assert(dec_w == kW && dec_h == kH);
    assert(decoded.size() == kW * kH * 4);
    decoder.close();

    // 3. Verify decode_audio_fd_to_engine streams 48kHz stereo PCM back cleanly
    g_received_audio_samples.store(0);
    const int fd3 = ::open(out_path.c_str(), O_RDONLY);
    assert(fd3 >= 0);
    const auto* dummy_engine = reinterpret_cast<const EngineHandle*>(0x1);
    assert(aether::hal::decode_audio_fd_to_engine(fd3, dummy_engine, 42u));
    assert(g_received_audio_samples.load() >= 40'000 * 2);

    // 4. Sprint 07: Verify Smart Proxy All-Intra (-g 1) generation + backward reverse seeking
    const std::string proxy_path = "/tmp/aether_ci_test_proxy_180p.mp4";
    std::remove(proxy_path.c_str());
    const int fd4 = ::open(out_path.c_str(), O_RDONLY);
    assert(fd4 >= 0);
    int last_pct = -1;
    auto progress_cb = [](int pct, void* ud) -> bool {
        *static_cast<int*>(ud) = pct;
        return true;
    };
    assert(aether::hal::generate_all_intra_proxy_fd(
        fd4, proxy_path, 180, 23, nullptr, progress_cb, &last_pct
    ));
    assert(last_pct == 100);

    const int pfd1 = ::open(proxy_path.c_str(), O_RDONLY);
    assert(pfd1 >= 0);
    const aether::hal::ProbedMediaInfo proxy_info = aether::hal::probe_media_fd(pfd1);
    assert(proxy_info.ok && proxy_info.has_video);
    assert(proxy_info.height == 180 && proxy_info.width == 240);

    // Backward frame-by-frame seek on All-Intra proxy
    const int pfd2 = ::open(proxy_path.c_str(), O_RDONLY);
    assert(pfd2 >= 0);
    aether::hal::SoftwareVideoDecoder rev_dec;
    assert(rev_dec.open_fd(pfd2, 320));
    for (int64_t t_us : {900'000LL, 600'000LL, 300'000LL, 0LL}) {
        std::vector<uint8_t> rev_rgba;
        uint32_t rw = 0;
        uint32_t rh = 0;
        assert(rev_dec.decode_to_time(t_us, rev_rgba, rw, rh));
        assert(rw == 240 && rh == 180);
        assert(rev_rgba.size() == 240u * 180u * 4u);
    }
    rev_dec.close();
    std::remove(proxy_path.c_str());

    // 5. Sprint 07: Verify Filmstrip Thumbnail Extractor (4 frames @ height=64)
    const int fd5 = ::open(out_path.c_str(), O_RDONLY);
    assert(fd5 >= 0);
    const auto strip = aether::hal::extract_video_thumbnails_fd(fd5, 4, 64);
    assert(strip.ok);
    assert(strip.frame_count == 4);
    assert(strip.thumb_height == 64);
    assert(strip.thumb_width >= 48 && strip.thumb_width <= 160);
    assert(strip.rgba_frames.size() ==
           static_cast<size_t>(strip.frame_count) * strip.thumb_width * strip.thumb_height * 4u);

    std::remove(out_path.c_str());
    std::printf(
        "[PASS] FFmpeg MP4 Export + Probe + VideoDecode + AudioDecode + All-Intra Proxy + Filmstrip verified (%ux%u, duration=%lld us, pcm=%zu, thumbs=%u@%ux%u)!\n",
        probed.width,
        probed.height,
        static_cast<long long>(probed.duration_us),
        g_received_audio_samples.load(),
        strip.frame_count,
        strip.thumb_width,
        strip.thumb_height
    );
    return 0;
}
