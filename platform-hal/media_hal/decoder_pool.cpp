#include "hal/decoder_pool.hpp"

#include <algorithm>
#include <unordered_set>

namespace aether::hal {

namespace {
constexpr uint64_t kKey56Mask = 0x00FFFFFFFFFFFFFFULL;
}  // namespace

uint32_t compute_hw_decoder_pool_capacity(uint32_t max_hw_decoders) noexcept {
    if (max_hw_decoders <= 1u) {
        return 1u;
    }
    const int budget = static_cast<int>(max_hw_decoders) - 1;
    return static_cast<uint32_t>(std::clamp(budget, 2, 12));
}

DecoderPoolScheduler::DecoderPoolScheduler(uint32_t hw_capacity, uint32_t max_sw_slots)
    : hw_capacity_(std::clamp(hw_capacity, 1u, 12u)),
      max_sw_slots_(std::clamp(max_sw_slots, 1u, 16u)) {}

void DecoderPoolScheduler::set_hw_capacity(uint32_t hw_capacity) noexcept {
    hw_capacity_ = std::clamp(hw_capacity, 1u, 12u);
}

void DecoderPoolScheduler::invalidate_asset(uint64_t asset_key56) noexcept {
    const uint64_t masked = asset_key56 & kKey56Mask;
    for (auto& [layer_key, slot] : slots_) {
        (void)layer_key;
        if (slot.asset_key56 == masked) {
            slot.dirty_reopen = true;
            slot.prewarm_decoded = false;
        }
    }
}

void DecoderPoolScheduler::reset() noexcept {
    slots_.clear();
    tick_ = 0;
}

FrameDecoderSchedule DecoderPoolScheduler::schedule(const ActiveVideoRequest* reqs, size_t count) {
    ++tick_;
    FrameDecoderSchedule out{};
    if (!reqs || count == 0) {
        out.evicted_layers.reserve(slots_.size());
        for (const auto& [layer_key, slot] : slots_) {
            (void)slot;
            out.evicted_layers.push_back(layer_key);
        }
        slots_.clear();
        return out;
    }

    // 1. Collect unique layer keys currently inside the playhead ±2.5s active window.
    std::vector<ActiveVideoRequest> unique_reqs;
    unique_reqs.reserve(count);
    std::unordered_set<uint64_t> window_keys;
    window_keys.reserve(count * 2);
    for (size_t i = 0; i < count; ++i) {
        ActiveVideoRequest r = reqs[i];
        r.layer_key56 &= kKey56Mask;
        r.asset_key56 &= kKey56Mask;
        if (window_keys.insert(r.layer_key56).second) {
            unique_reqs.push_back(r);
        }
    }

    // 2. Evict all tracked slots that moved outside the window (IDLE -> release codec immediately).
    for (auto it = slots_.begin(); it != slots_.end();) {
        if (window_keys.find(it->first) == window_keys.end()) {
            out.evicted_layers.push_back(it->first);
            it = slots_.erase(it);
        } else {
            ++it;
        }
    }

    // 3. Assign HW vs SW backend budgets deterministically:
    //    `unique_reqs` arrives prioritized: ACTIVE (is_prewarm=0) first, then closest PREWARMING.
    //    If an existing HW slot is outside the top `hw_capacity_` requests, demote/evict it LRU-first
    //    so higher-priority ACTIVE clips can immediately claim the freed HW slot.
    uint32_t hw_assigned = 0;
    uint32_t sw_assigned = 0;
    uint32_t sw_prewarm_assigned = 0;
    bool prewarm_decode_budget_used = false;

    // First pass: determine target backend for each request in priority order.
    struct PlannedTarget {
        ActiveVideoRequest req;
        ClipDecodeState state;
        DecoderBackendKind backend;
    };
    std::vector<PlannedTarget> targets;
    targets.reserve(unique_reqs.size());

    for (const auto& req : unique_reqs) {
        const bool is_active = (req.is_prewarm == 0);
        const ClipDecodeState state = is_active ? ClipDecodeState::Active : ClipDecodeState::Prewarming;

        DecoderBackendKind chosen = DecoderBackendKind::None;
        if (hw_assigned < hw_capacity_) {
            chosen = DecoderBackendKind::HardwareOes;
            ++hw_assigned;
        } else if (is_active) {
            if (sw_assigned < max_sw_slots_) {
                chosen = DecoderBackendKind::SoftwareGl2D;
                ++sw_assigned;
            }
        } else {
            // Limit background SW prewarm to at most 1 slot to guard Tier-1 RAM/CPU.
            if (sw_prewarm_assigned < 1u && sw_assigned < max_sw_slots_) {
                chosen = DecoderBackendKind::SoftwareGl2D;
                ++sw_assigned;
                ++sw_prewarm_assigned;
            }
        }
        targets.push_back(PlannedTarget{req, state, chosen});
    }

    // Evict any previously tracked window layer that didn't get a backend slot this tick
    // (e.g., a far Prewarming clip when pool is saturated by Active clips).
    std::unordered_set<uint64_t> kept_keys;
    kept_keys.reserve(targets.size() * 2);
    for (const auto& t : targets) {
        if (t.backend != DecoderBackendKind::None) {
            kept_keys.insert(t.req.layer_key56);
        }
    }
    for (auto it = slots_.begin(); it != slots_.end();) {
        if (kept_keys.find(it->first) == kept_keys.end()) {
            out.evicted_layers.push_back(it->first);
            it = slots_.erase(it);
        } else {
            ++it;
        }
    }

    // Second pass: if any layer is being demoted from HW -> SW or switching assets, emit
    // demotions/reopens cleanly and schedule `out.slot_plans` with demotions BEFORE promotions
    // so MediaHAL frees old AMediaCodec instances BEFORE calling AMediaCodec_createDecoderByType!
    std::vector<SlotExecutionPlan> demote_first;
    std::vector<SlotExecutionPlan> normal_plans;
    normal_plans.reserve(targets.size());

    for (const auto& t : targets) {
        if (t.backend == DecoderBackendKind::None) {
            continue;
        }
        const uint64_t lkey = t.req.layer_key56;
        auto it = slots_.find(lkey);
        const bool is_new = (it == slots_.end());
        TrackedSlot& slot = slots_[lkey];

        const bool asset_changed = !is_new && (slot.asset_key56 != t.req.asset_key56);
        const bool backend_changed = !is_new && (slot.backend != t.backend);
        const bool demoting_hw =
            !is_new && (slot.backend == DecoderBackendKind::HardwareOes) &&
            (t.backend != DecoderBackendKind::HardwareOes);
        const bool reopen = is_new || asset_changed || backend_changed || slot.dirty_reopen;

        bool decode_now = false;
        if (t.state == ClipDecodeState::Active) {
            decode_now = true;
            slot.last_used_tick = tick_;
        } else {
            // Amortize prewarm decoding to at most 1 clip per frame to avoid multi-clip frame hitches.
            const bool needs_prewarm_decode =
                reopen || !slot.prewarm_decoded || (slot.last_decoded_time_us != t.req.media_time_us);
            if (needs_prewarm_decode && !prewarm_decode_budget_used) {
                decode_now = true;
                prewarm_decode_budget_used = true;
                slot.last_used_tick = tick_;
            } else if (is_new) {
                slot.last_used_tick = tick_;
            }
        }

        slot.asset_key56 = t.req.asset_key56;
        slot.state = t.state;
        slot.backend = t.backend;
        if (reopen) {
            slot.dirty_reopen = false;
            slot.prewarm_decoded = false;
            slot.last_decoded_time_us = -1;
        }

        SlotExecutionPlan plan{};
        plan.layer_key56 = lkey;
        plan.asset_key56 = t.req.asset_key56;
        plan.media_time_us = t.req.media_time_us;
        plan.state = t.state;
        plan.desired_backend = t.backend;
        plan.is_reversed = (t.req.is_reversed != 0);
        plan.reopen_required = reopen;
        plan.should_decode_now = decode_now;

        if (demoting_hw) {
            demote_first.push_back(plan);
        } else {
            normal_plans.push_back(plan);
        }
    }

    out.slot_plans.reserve(demote_first.size() + normal_plans.size());
    out.slot_plans.insert(out.slot_plans.end(), demote_first.begin(), demote_first.end());
    out.slot_plans.insert(out.slot_plans.end(), normal_plans.begin(), normal_plans.end());
    return out;
}

void DecoderPoolScheduler::notify_open_result(
    uint64_t layer_key56,
    DecoderBackendKind actual_backend
) noexcept {
    const auto it = slots_.find(layer_key56 & kKey56Mask);
    if (it == slots_.end()) {
        return;
    }
    if (actual_backend == DecoderBackendKind::None) {
        slots_.erase(it);
    } else {
        it->second.backend = actual_backend;
    }
}

void DecoderPoolScheduler::notify_decoded(uint64_t layer_key56, int64_t decoded_time_us) noexcept {
    const auto it = slots_.find(layer_key56 & kKey56Mask);
    if (it == slots_.end()) {
        return;
    }
    it->second.last_decoded_time_us = decoded_time_us;
    if (it->second.state == ClipDecodeState::Prewarming) {
        it->second.prewarm_decoded = true;
    }
}

ClipDecodeState DecoderPoolScheduler::layer_state(uint64_t layer_key56) const noexcept {
    const auto it = slots_.find(layer_key56 & kKey56Mask);
    return it != slots_.end() ? it->second.state : ClipDecodeState::Idle;
}

DecoderBackendKind DecoderPoolScheduler::layer_backend(uint64_t layer_key56) const noexcept {
    const auto it = slots_.find(layer_key56 & kKey56Mask);
    return it != slots_.end() ? it->second.backend : DecoderBackendKind::None;
}

}  // namespace aether::hal
