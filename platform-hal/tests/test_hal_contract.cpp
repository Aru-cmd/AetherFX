#include "engine_ffi.h"
#include "hal/fbo_pool.hpp"
#include "hal/gles3_executor.hpp"

#include <cassert>
#include <iostream>

int main() {
    // 1. Verify FFI struct sizes & layout sanity
    static_assert(sizeof(CapabilityFlags) >= 16, "CapabilityFlags ABI mismatch");
    static_assert(sizeof(RenderCommand) >= 160, "RenderCommand ABI mismatch");

    // 2. Verify FboSlotTable allocation & zero-realloc behavior
    aether::hal::FboSlotTable table;
    assert(table.needs_reallocate(0, 1080, 1920, false));
    table.ensure_capacity(2);
    table.at(0) = {.fbo_id = 1, .tex_id = 10, .width = 1080, .height = 1920, .fp16 = false, .valid = true};
    assert(!table.needs_reallocate(0, 1080, 1920, false));
    assert(table.needs_reallocate(0, 540, 960, false));   // Adaptive preview resize triggers realloc
    assert(table.needs_reallocate(0, 1080, 1920, true));  // FP16 toggle triggers realloc

    // 3. Verify stub Gles3Executor lifecycle & typed resource handles on host
    aether::hal::Gles3Executor exec;
    assert(exec.initialize());
    RenderCommand cmds[2]{};
    cmds[0].op = RenderOp_BindFbo;
    cmds[0].target_fbo = 0;
    cmds[1].op = RenderOp_Clear;
    cmds[1].source_handle = (static_cast<uint64_t>(ResourceKind_FboSlot) << 56) | 0ULL;
    assert((cmds[1].source_handle >> 56) == ResourceKind_FboSlot);
    RenderPlanSlice plan{
        .commands_ptr = cmds,
        .commands_len = 2,
        .commands_cap = 2,
        .render_width = 1080,
        .render_height = 1920,
        .required_fbo_slots = 1,
        .use_fp16_fbo = 0,
    };
    exec.execute(plan, 1080, 1920);
    exec.shutdown();

    std::cout << "[PASS] platform-hal C++20 contract & FBO pool tests passed!\n";
    return 0;
}
