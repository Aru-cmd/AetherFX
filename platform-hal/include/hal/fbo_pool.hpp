#pragma once

#include <cstdint>
#include <vector>

namespace aether::hal {

inline constexpr uint32_t kScreenFboSlot = 0xFFFFFFFFu;

struct FboSlotMeta {
    uint32_t fbo_id = 0;
    uint32_t tex_id = 0;
    uint32_t width = 0;
    uint32_t height = 0;
    bool fp16 = false;
    bool valid = false;
};

/// Pure bookkeeping FBO slot spec reusable across GLES3 and unit tests.
class FboSlotTable {
public:
    bool needs_reallocate(uint32_t slot, uint32_t w, uint32_t h, bool fp16) const noexcept {
        if (slot >= slots_.size()) return true;
        const auto& s = slots_[slot];
        return !s.valid || s.width != w || s.height != h || s.fp16 != fp16;
    }

    void ensure_capacity(uint32_t count) {
        if (slots_.size() < count) {
            slots_.resize(count);
        }
    }

    FboSlotMeta& at(uint32_t slot) { return slots_.at(slot); }
    const FboSlotMeta& at(uint32_t slot) const { return slots_.at(slot); }
    size_t size() const noexcept { return slots_.size(); }
    void clear() noexcept { slots_.clear(); }

private:
    std::vector<FboSlotMeta> slots_;
};

}  // namespace aether::hal
