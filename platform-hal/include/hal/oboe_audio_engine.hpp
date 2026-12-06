#pragma once

#include "engine_ffi.h"

#include <atomic>
#include <cstdint>
#include <memory>

namespace aether::hal {

/// Lock-free Google Oboe Audio Master Clock (ADR-003, spec_03 §6.2).
/// Real-time callback pulls mixed 48kHz stereo PCM from Rust `engine_mix_audio_pcm`
/// with zero mutexes, zero heap allocations, and hardware latency compensation.
class OboeAudioEngine {
public:
    explicit OboeAudioEngine(const EngineHandle* engine);
    ~OboeAudioEngine();

    OboeAudioEngine(const OboeAudioEngine&) = delete;
    OboeAudioEngine& operator=(const OboeAudioEngine&) = delete;

    bool start();
    void stop();

    void set_playing(bool playing) noexcept;
    void seek_to(int64_t time_us) noexcept;
    void set_loop_duration_us(int64_t duration_us) noexcept;

    /// Returns hardware-latency-compensated master clock playhead in microseconds.
    int64_t get_master_clock_us() const noexcept;
    bool is_stream_healthy() const noexcept;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}  // namespace aether::hal
