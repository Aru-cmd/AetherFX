#pragma once

#include "engine_ffi.h"
#include "hal/fbo_pool.hpp"

#include <cstdint>

namespace aether::hal {

/// Executes a flat RenderPlanSlice produced by Rust Core on OpenGL ES 3.0+.
class Gles3Executor {
public:
    Gles3Executor() = default;
    ~Gles3Executor();

    Gles3Executor(const Gles3Executor&) = delete;
    Gles3Executor& operator=(const Gles3Executor&) = delete;

    bool initialize();
    void shutdown();

    /// Executes all RenderCommands in `plan` on the currently bound EGLContext.
    void execute(const RenderPlanSlice& plan, uint32_t surface_w, uint32_t surface_h);

private:
    bool ensure_fbo(uint32_t slot, uint32_t w, uint32_t h, bool fp16);
    void release_fbos();

    FboSlotTable fbos_;
    uint32_t quad_vao_ = 0;
    uint32_t quad_vbo_ = 0;
    uint32_t base_program_ = 0;
    bool initialized_ = false;
};

}  // namespace aether::hal
