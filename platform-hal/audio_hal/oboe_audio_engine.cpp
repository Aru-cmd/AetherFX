#include "hal/oboe_audio_engine.hpp"

#include <algorithm>
#include <cstring>

#ifdef AETHER_HAS_OBOE
#include <android/log.h>
#include <oboe/Oboe.h>
#define AUDIO_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AetherAudioHAL", __VA_ARGS__)
#define AUDIO_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AetherAudioHAL", __VA_ARGS__)
#endif

namespace aether::hal {

#ifdef AETHER_HAS_OBOE

struct OboeAudioEngine::Impl final
    : public oboe::AudioStreamDataCallback,
      public oboe::AudioStreamErrorCallback {
    const EngineHandle* engine = nullptr;
    std::shared_ptr<oboe::AudioStream> stream;

    std::atomic<bool> playing{false};
    std::atomic<bool> stream_healthy{false};
    std::atomic<int64_t> loop_duration_us{10'000'000};
    std::atomic<int64_t> master_clock_us{0};

    // Lock-free seek handoff (writer stores pending_seek_us then increments seek_seq)
    std::atomic<int64_t> pending_seek_us{0};
    std::atomic<uint64_t> seek_seq{0};

    // Audio-thread-exclusive timing state (zero locks, zero drift from integer rounding)
    uint64_t applied_seek_seq = 0;
    int64_t anchor_us = 0;
    int64_t rendered_frames = 0;
    int32_t sample_rate = 48'000;

    explicit Impl(const EngineHandle* eng) : engine(eng) {}

    bool open_and_start() {
        close_stream();

        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Output)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(oboe::SharingMode::Shared)
            ->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(oboe::ChannelCount::Stereo)
            ->setSampleRate(48'000)
            ->setDataCallback(this)
            ->setErrorCallback(this);

        const oboe::Result open_res = builder.openStream(stream);
        if (open_res != oboe::Result::OK || !stream) {
            AUDIO_LOGE("Oboe openStream failed: %s", oboe::convertToText(open_res));
            stream_healthy.store(false, std::memory_order_release);
            return false;
        }

        sample_rate = stream->getSampleRate() > 0 ? stream->getSampleRate() : 48'000;
        const oboe::Result start_res = stream->requestStart();
        if (start_res != oboe::Result::OK) {
            AUDIO_LOGE("Oboe requestStart failed: %s", oboe::convertToText(start_res));
            close_stream();
            return false;
        }

        stream_healthy.store(true, std::memory_order_release);
        AUDIO_LOGI(
            "Oboe Master Clock active: sr=%dHz, framesPerBurst=%d, api=%s",
            sample_rate,
            stream->getFramesPerBurst(),
            stream->getAudioApi() == oboe::AudioApi::AAudio ? "AAudio" : "OpenSLES"
        );
        return true;
    }

    void close_stream() {
        stream_healthy.store(false, std::memory_order_release);
        if (stream) {
            stream->stop();
            stream->close();
            stream.reset();
        }
    }

    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream* oboe_stream,
        void* audio_data,
        int32_t num_frames
    ) override {
        auto* out = static_cast<float*>(audio_data);
        if (!out || num_frames <= 0) {
            return oboe::DataCallbackResult::Continue;
        }

        // Apply pending lock-free seek if requested by UI/Render thread
        const uint64_t seq = seek_seq.load(std::memory_order_acquire);
        if (seq != applied_seek_seq) {
            anchor_us = std::max<int64_t>(0, pending_seek_us.load(std::memory_order_relaxed));
            rendered_frames = 0;
            applied_seek_seq = seq;
            master_clock_us.store(anchor_us, std::memory_order_relaxed);
        }

        if (!playing.load(std::memory_order_relaxed) || !engine) {
            std::memset(out, 0, static_cast<size_t>(num_frames) * 2 * sizeof(float));
            return oboe::DataCallbackResult::Continue;
        }

        const int64_t loop_dur =
            std::max<int64_t>(loop_duration_us.load(std::memory_order_relaxed), 100'000);
        const int64_t sr = std::max<int64_t>(sample_rate, 8'000);

        int32_t remaining = num_frames;
        int32_t out_offset_frames = 0;

        while (remaining > 0) {
            int64_t cur_us = anchor_us + (rendered_frames * 1'000'000LL) / sr;
            if (cur_us >= loop_dur) {
                anchor_us = cur_us % loop_dur;
                rendered_frames = 0;
                cur_us = anchor_us;
            }

            const int64_t us_until_loop = loop_dur - cur_us;
            const int64_t max_frames_before_wrap =
                std::max<int64_t>(1, (us_until_loop * sr + 999'999LL) / 1'000'000LL);
            const int32_t chunk_frames = static_cast<int32_t>(
                std::min<int64_t>(remaining, max_frames_before_wrap)
            );

            engine_mix_audio_pcm(
                engine,
                cur_us,
                static_cast<uint32_t>(sr),
                static_cast<size_t>(chunk_frames),
                out + static_cast<size_t>(out_offset_frames) * 2
            );

            rendered_frames += chunk_frames;
            out_offset_frames += chunk_frames;
            remaining -= chunk_frames;
        }

        // Compute hardware-latency-compensated audible master clock (clamped to [0..150ms])
        int64_t latency_us = 0;
        const auto latency_res = oboe_stream->calculateLatencyMillis();
        if (latency_res) {
            const double clamped_ms = std::clamp(latency_res.value(), 0.0, 150.0);
            latency_us = static_cast<int64_t>(clamped_ms * 1000.0);
        }

        int64_t written_us = anchor_us + (rendered_frames * 1'000'000LL) / sr;
        int64_t audible_us = written_us - latency_us;
        if (audible_us < 0) {
            audible_us = (audible_us % loop_dur + loop_dur) % loop_dur;
        } else {
            audible_us %= loop_dur;
        }
        master_clock_us.store(audible_us, std::memory_order_relaxed);

        return oboe::DataCallbackResult::Continue;
    }

    void onErrorAfterClose(oboe::AudioStream*, oboe::Result error) override {
        AUDIO_LOGE("Oboe stream error (%s) — attempting auto-restart", oboe::convertToText(error));
        if (error == oboe::Result::ErrorDisconnected) {
            open_and_start();
        } else {
            stream_healthy.store(false, std::memory_order_release);
        }
    }
};

#else

struct OboeAudioEngine::Impl {
    std::atomic<int64_t> clock_us{0};
    explicit Impl(const EngineHandle*) {}
    bool open_and_start() { return false; }
    void close_stream() {}
};

#endif

OboeAudioEngine::OboeAudioEngine(const EngineHandle* engine)
    : impl_(std::make_unique<Impl>(engine)) {}

OboeAudioEngine::~OboeAudioEngine() {
    stop();
}

bool OboeAudioEngine::start() {
    return impl_->open_and_start();
}

void OboeAudioEngine::stop() {
    impl_->close_stream();
}

void OboeAudioEngine::set_playing(bool playing) noexcept {
#ifdef AETHER_HAS_OBOE
    impl_->playing.store(playing, std::memory_order_relaxed);
#else
    (void)playing;
#endif
}

void OboeAudioEngine::seek_to(int64_t time_us) noexcept {
    const int64_t clamped = time_us >= 0 ? time_us : 0;
#ifdef AETHER_HAS_OBOE
    impl_->pending_seek_us.store(clamped, std::memory_order_relaxed);
    impl_->master_clock_us.store(clamped, std::memory_order_relaxed);
    impl_->seek_seq.fetch_add(1, std::memory_order_release);
#else
    impl_->clock_us.store(clamped, std::memory_order_relaxed);
#endif
}

void OboeAudioEngine::set_loop_duration_us(int64_t duration_us) noexcept {
#ifdef AETHER_HAS_OBOE
    impl_->loop_duration_us.store(std::max<int64_t>(duration_us, 100'000), std::memory_order_relaxed);
#else
    (void)duration_us;
#endif
}

int64_t OboeAudioEngine::get_master_clock_us() const noexcept {
#ifdef AETHER_HAS_OBOE
    return impl_->master_clock_us.load(std::memory_order_relaxed);
#else
    return impl_->clock_us.load(std::memory_order_relaxed);
#endif
}

bool OboeAudioEngine::is_stream_healthy() const noexcept {
#ifdef AETHER_HAS_OBOE
    return impl_->stream_healthy.load(std::memory_order_acquire);
#else
    return false;
#endif
}

}  // namespace aether::hal
