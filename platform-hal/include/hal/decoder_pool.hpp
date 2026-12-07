#pragma once

#include "engine_ffi.h"

#include <cstddef>
#include <cstdint>
#include <unordered_map>
#include <vector>

namespace aether::hal {

/// Computes hardware AMediaCodec pool budget per spec_03 §7.1:
/// `clamp(max_hw_decoders - 1, 2, 12)` (reserving 1 slot for system / hardware encoder).
uint32_t compute_hw_decoder_pool_capacity(uint32_t max_hw_decoders) noexcept;

enum class ClipDecodeState : uint8_t {
    Idle = 0,
    Prewarming = 1,
    Active = 2,
    Evicted = 3,
};

enum class DecoderBackendKind : uint8_t {
    None = 0,
    HardwareOes = 1,
    SoftwareGl2D = 2,
};

struct SlotExecutionPlan {
    uint64_t layer_key56 = 0;
    uint64_t asset_key56 = 0;
    int64_t media_time_us = 0;
    ClipDecodeState state = ClipDecodeState::Idle;
    DecoderBackendKind desired_backend = DecoderBackendKind::None;
    bool is_reversed = false;
    bool reopen_required = false;
    bool should_decode_now = false;
};

struct FrameDecoderSchedule {
    std::vector<uint64_t> evicted_layers;
    std::vector<SlotExecutionPlan> slot_plans;
};

/**
 * Active Window (`playhead ± 2.5s`) LRU Decoder Pool Scheduler (spec_03 §7.1).
 *
 * Pure C++20 policy engine (zero Android/JNI dependencies, verified under ASan/UBSan on CI):
 * - Enforces hardware decoder slot budget per DeviceTier.
 * - Prioritizes `Active` layers over `Prewarming` layers and evicts farthest/LRU holders cleanly.
 * - Routes overflow active PiP layers (`active_count > hw_capacity`) to `SoftwareGl2D` fallback.
 * - Amortizes `Prewarming` decodes to at most 1 clip per render frame so 60fps preview stays smooth.
 */
class DecoderPoolScheduler {
public:
    explicit DecoderPoolScheduler(uint32_t hw_capacity = 2, uint32_t max_sw_slots = 6);

    void set_hw_capacity(uint32_t hw_capacity) noexcept;
    uint32_t hw_capacity() const noexcept { return hw_capacity_; }
    uint32_t max_sw_slots() const noexcept { return max_sw_slots_; }

    /// Marks all slots currently bound to `asset_key56` for clean reopen (e.g. when a 540p proxy finishes).
    void invalidate_asset(uint64_t asset_key56) noexcept;

    /// Clears all tracked slot metadata (call after releasing GL/codec resources).
    void reset() noexcept;

    /// Computes evictions, backend assignments (HW vs SW), and amortized prewarm actions for the frame.
    FrameDecoderSchedule schedule(const ActiveVideoRequest* reqs, size_t count);

    /// Records the actual backend opened by MediaHAL (e.g. if HW codec configure failed and fell back to SW).
    void notify_open_result(uint64_t layer_key56, DecoderBackendKind actual_backend) noexcept;

    /// Marks a prewarmed slot's target timestamp as decoded so subsequent frames skip redundant prewarm seeks.
    void notify_decoded(uint64_t layer_key56, int64_t decoded_time_us) noexcept;

    size_t tracked_slot_count() const noexcept { return slots_.size(); }
    ClipDecodeState layer_state(uint64_t layer_key56) const noexcept;
    DecoderBackendKind layer_backend(uint64_t layer_key56) const noexcept;

private:
    struct TrackedSlot {
        uint64_t asset_key56 = 0;
        ClipDecodeState state = ClipDecodeState::Idle;
        DecoderBackendKind backend = DecoderBackendKind::None;
        uint64_t last_used_tick = 0;
        int64_t last_decoded_time_us = -1;
        bool prewarm_decoded = false;
        bool dirty_reopen = false;
    };

    uint32_t hw_capacity_ = 2;
    uint32_t max_sw_slots_ = 6;
    uint64_t tick_ = 0;
    std::unordered_map<uint64_t, TrackedSlot> slots_;
};

}  // namespace aether::hal
