#include "engine_ffi.h"
#include "hal/fbo_pool.hpp"
#include "hal/gles3_executor.hpp"

#include <cassert>
#include <cstring>
#include <iostream>

int main() {
    // 1. Verify FFI struct sizes & layout sanity
    static_assert(sizeof(CapabilityFlags) >= 16, "CapabilityFlags ABI mismatch");
    static_assert(sizeof(RenderCommand) >= 160, "RenderCommand ABI mismatch");
    static_assert(sizeof(ShaderSourceEntry) >= 24, "ShaderSourceEntry ABI mismatch");
    static_assert(sizeof(ShaderCatalogSlice) >= 8, "ShaderCatalogSlice ABI mismatch");

    // 2. Verify FboSlotTable allocation & zero-realloc behavior
    aether::hal::FboSlotTable table;
    assert(table.needs_reallocate(0, 1080, 1920, false));
    table.ensure_capacity(4);
    table.at(0) = {.fbo_id = 1, .tex_id = 10, .width = 1080, .height = 1920, .fp16 = false, .valid = true};
    assert(!table.needs_reallocate(0, 1080, 1920, false));
    assert(table.needs_reallocate(0, 540, 960, false));   // Adaptive preview resize triggers realloc
    assert(table.needs_reallocate(0, 1080, 1920, true));  // FP16 toggle triggers realloc

    // 3. Verify stub Gles3Executor lifecycle, ShaderCatalog registration & typed handles on host
    const char* dummy_vert = "#version 300 es\nvoid main(){}";
    const char* dummy_frag = "#version 300 es\nprecision highp float;out vec4 c;void main(){c=vec4(1.0);}";
    ShaderSourceEntry entries[2] = {
        {
            .shader_id = 0,
            .vert_ptr = reinterpret_cast<const uint8_t*>(dummy_vert),
            .vert_len = std::strlen(dummy_vert),
            .frag_ptr = reinterpret_cast<const uint8_t*>(dummy_frag),
            .frag_len = std::strlen(dummy_frag),
        },
        {
            .shader_id = 2,
            .vert_ptr = reinterpret_cast<const uint8_t*>(dummy_vert),
            .vert_len = std::strlen(dummy_vert),
            .frag_ptr = reinterpret_cast<const uint8_t*>(dummy_frag),
            .frag_len = std::strlen(dummy_frag),
        },
    };
    ShaderCatalogSlice catalog{.entries_ptr = entries, .entries_len = 2};

    aether::hal::Gles3Executor exec;
    assert(exec.initialize(catalog));
    assert(exec.loaded_shader_count() == 2);

    RenderCommand cmds[3]{};
    cmds[0].op = RenderOp_BindFbo;
    cmds[0].target_fbo = 0;
    cmds[1].op = RenderOp_Clear;
    cmds[2].op = RenderOp_RunEffectPass;
    cmds[2].target_fbo = 2;
    cmds[2].shader_id = 2;
    cmds[2].source_handle = (static_cast<uint64_t>(ResourceKind_FboSlot) << 56) | 1ULL;
    assert((cmds[2].source_handle >> 56) == ResourceKind_FboSlot);
    RenderPlanSlice plan{
        .commands_ptr = cmds,
        .commands_len = 3,
        .commands_cap = 3,
        .render_width = 1080,
        .render_height = 1920,
        .required_fbo_slots = 3,
        .use_fp16_fbo = 0,
    };
    exec.execute(plan, 1080, 1920);
    exec.shutdown();
    assert(exec.loaded_shader_count() == 0);

    std::cout << "[PASS] platform-hal C++20 contract, ShaderCatalog & FBO pool tests passed!\n";
    return 0;
}
