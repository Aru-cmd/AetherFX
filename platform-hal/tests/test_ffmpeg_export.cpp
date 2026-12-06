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

    std::remove(out_path.c_str());
    std::printf(
        "[PASS] FFmpeg MP4 Export + Probe + VideoDecode + AudioDecode verified (%ux%u, duration=%lld us, pcm_samples=%zu)!\n",
        probed.width,
        probed.height,
        static_cast<long long>(probed.duration_us),
        g_received_audio_samples.load()
    );
    return 0;
}
