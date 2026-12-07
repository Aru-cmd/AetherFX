#include "hal/decoder_pool.hpp"

#include <cassert>
#include <cstdio>

using aether::hal::ClipDecodeState;
using aether::hal::DecoderBackendKind;
using aether::hal::DecoderPoolScheduler;
using aether::hal::compute_hw_decoder_pool_capacity;

namespace {
ActiveVideoRequest make_req(
    uint64_t layer_key,
    uint64_t asset_key,
    int64_t media_time_us,
    bool is_prewarm,
    bool is_reversed = false
) {
    ActiveVideoRequest r{};
    r.layer_key56 = layer_key;
    r.asset_key56 = asset_key;
    r.media_time_us = media_time_us;
    r.is_prewarm = is_prewarm ? 1u : 0u;
    r.is_reversed = is_reversed ? 1u : 0u;
    return r;
}
}  // namespace

int main() {
    // 1. Hardware decoder budget per DeviceTier (spec_03 §7.1: clamp(max_hw - 1, 2, 12))
    assert(compute_hw_decoder_pool_capacity(1) == 1);
    assert(compute_hw_decoder_pool_capacity(3) == 2);   // Tier 1 (ZenFone Max Pro M1)
    assert(compute_hw_decoder_pool_capacity(4) == 3);   // Tier 2
    assert(compute_hw_decoder_pool_capacity(8) == 7);   // Tier 3
    assert(compute_hw_decoder_pool_capacity(16) == 12); // Clamped max 12

    // 2. Six simultaneous Active PiP layers on Tier 1 (hw_capacity = 2) -> 2 HW + 4 SW fallback
    DecoderPoolScheduler pool(2, 6);
    ActiveVideoRequest pip6[6] = {
        make_req(101, 1, 100'000, false),
        make_req(102, 2, 100'000, false),
        make_req(103, 3, 100'000, false),
        make_req(104, 4, 100'000, false),
        make_req(105, 5, 100'000, false),
        make_req(106, 6, 100'000, false),
    };
    auto sched6 = pool.schedule(pip6, 6);
    assert(sched6.evicted_layers.empty());
    assert(sched6.slot_plans.size() == 6);

    uint32_t hw_count = 0;
    uint32_t sw_count = 0;
    for (const auto& p : sched6.slot_plans) {
        assert(p.state == ClipDecodeState::Active);
        assert(p.reopen_required);
        assert(p.should_decode_now);
        if (p.desired_backend == DecoderBackendKind::HardwareOes) ++hw_count;
        if (p.desired_backend == DecoderBackendKind::SoftwareGl2D) ++sw_count;
        pool.notify_open_result(p.layer_key56, p.desired_backend);
        pool.notify_decoded(p.layer_key56, p.media_time_us);
    }
    assert(hw_count == 2);
    assert(sw_count == 4);

    // 3. Window eviction + Prewarming amortization (1 prewarm decode per frame) + cut promotion
    pool.reset();
    ActiveVideoRequest step1[3] = {
        make_req(201, 10, 500'000, false),       // ACTIVE -> HW slot 0
        make_req(202, 11, 0, true),              // PREWARM closest -> HW slot 1 (decoded on frame 1)
        make_req(203, 12, 2'000'000, true, true) // PREWARM next -> SW slot 0 (deferred to frame 2)
    };
    auto s1 = pool.schedule(step1, 3);
    assert(s1.slot_plans.size() == 3);
    assert(s1.slot_plans[0].layer_key56 == 201 && s1.slot_plans[0].should_decode_now);
    assert(s1.slot_plans[1].layer_key56 == 202 && s1.slot_plans[1].should_decode_now);
    assert(s1.slot_plans[2].layer_key56 == 203 && !s1.slot_plans[2].should_decode_now);
    for (const auto& p : s1.slot_plans) {
        pool.notify_open_result(p.layer_key56, p.desired_backend);
        if (p.should_decode_now) pool.notify_decoded(p.layer_key56, p.media_time_us);
    }

    // Frame 2: layer 202 already prewarmed -> layer 203 now gets amortized prewarm decode budget
    auto s2 = pool.schedule(step1, 3);
    assert(s2.slot_plans[1].layer_key56 == 202 && !s2.slot_plans[1].should_decode_now);
    assert(s2.slot_plans[2].layer_key56 == 203 && s2.slot_plans[2].should_decode_now);
    pool.notify_decoded(203, 2'000'000);

    // Frame 3: Playhead crosses cut into layer 202 (Prewarming -> Active) with ZERO reopen!
    ActiveVideoRequest cut_reqs[2] = {
        make_req(202, 11, 33'333, false),
        make_req(201, 10, 1'000'000, true),
    };
    auto s3 = pool.schedule(cut_reqs, 2);
    // Layer 203 left the window -> evicted cleanly
    assert(s3.evicted_layers.size() == 1 && s3.evicted_layers[0] == 203);
    assert(s3.slot_plans[0].layer_key56 == 202);
    assert(s3.slot_plans[0].state == ClipDecodeState::Active);
    assert(s3.slot_plans[0].desired_backend == DecoderBackendKind::HardwareOes);
    assert(!s3.slot_plans[0].reopen_required);

    // 4. Proxy ready invalidation triggers clean reopen on next schedule
    pool.invalidate_asset(11);
    auto s4 = pool.schedule(cut_reqs, 2);
    assert(s4.slot_plans[0].layer_key56 == 202 && s4.slot_plans[0].reopen_required);

    // 5. Demotion order: if layer 204 & 205 become Active, old HW Prewarming holders demote FIRST
    ActiveVideoRequest preempt[3] = {
        make_req(204, 14, 0, false),
        make_req(205, 15, 0, false),
        make_req(201, 10, 1'000'000, true),
    };
    auto s5 = pool.schedule(preempt, 3);
    assert(s5.evicted_layers.size() == 1 && s5.evicted_layers[0] == 202);
    // Layer 201 was HW and is being demoted to SW -> must appear BEFORE new HW opens (204/205)
    assert(s5.slot_plans[0].layer_key56 == 201);
    assert(s5.slot_plans[0].desired_backend == DecoderBackendKind::SoftwareGl2D);
    assert(s5.slot_plans[0].reopen_required);

    std::printf("[PASS] Active Window LRU DecoderPoolScheduler contract verified!\n");
    return 0;
}
