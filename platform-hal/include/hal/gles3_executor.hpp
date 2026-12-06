#pragma once

#include "engine_ffi.h"
#include "hal/fbo_pool.hpp"

#include <cstddef>
#include <cstdint>
#include <unordered_map>

namespace aether::hal {

/// Resolved video texture binding supplied by MediaHAL before `Gles3Executor::execute`.
struct ResolvedVideoResource {
    bool valid = false;
    bool is_oes = false;
    uint32_t tex_id = 0;
    float st_matrix[16] = {
        1.0f, 0.0f, 0.0f, 0.0f,
        0.0f, 1.0f, 0.0f, 0.0f,
        0.0f, 0.0f, 1.0f, 0.0f,
        0.0f, 0.0f, 0.0f, 1.0f,
    };
};

/// Abstract external texture provider decoupling RenderHAL from MediaHAL / Android NDK.
class IExternalResourceProvider {
public:
    virtual ~IExternalResourceProvider() = default;
    virtual uint32_t resolve_asset_texture(uint64_t asset_key56) = 0;
    virtual ResolvedVideoResource resolve_video_layer(uint64_t layer_key56) = 0;
};

/// Pre-linked GLES 3.0 shader program with cached uniform locations (zero per-frame lookups).
struct CachedProgram {
    uint32_t program = 0;
    int32_t loc_mvp = -1;
    int32_t loc_tex0 = -1;
    int32_t loc_tex1 = -1;
    int32_t loc_tex_oes = -1;
    int32_t loc_use_tex = -1;
    int32_t loc_use_oes = -1;
    int32_t loc_st_matrix = -1;
    int32_t loc_color = -1;
    int32_t loc_resolution = -1;
    int32_t loc_time = -1;
    int32_t loc_progress = -1;
    int32_t loc_params = -1;
};

/// Executes a flat RenderPlanSlice produced by Rust Core on OpenGL ES 3.0+.
class Gles3Executor {
public:
    Gles3Executor() = default;
    ~Gles3Executor();

    Gles3Executor(const Gles3Executor&) = delete;
    Gles3Executor& operator=(const Gles3Executor&) = delete;

    /// Compiles and caches all GLSL ES 3.0 shaders provided by Rust Single Source of Truth (ADR-004).
    bool initialize(const ShaderCatalogSlice& catalog = ShaderCatalogSlice{nullptr, 0});
    void shutdown();

    /// Executes all RenderCommands in `plan` on the currently bound EGLContext.
    void execute(
        const RenderPlanSlice& plan,
        uint32_t surface_w,
        uint32_t surface_h,
        IExternalResourceProvider* provider = nullptr
    );

    size_t loaded_shader_count() const noexcept { return programs_.size(); }
    uint32_t fbo_handle(uint32_t slot) const noexcept;
    uint32_t fbo_texture_id(uint32_t slot) const noexcept;

private:
    bool ensure_fbo(uint32_t slot, uint32_t w, uint32_t h, bool fp16);
    void release_fbos();
    void release_programs();

    FboSlotTable fbos_;
    std::unordered_map<uint32_t, CachedProgram> programs_;
    uint32_t quad_vao_ = 0;
    uint32_t quad_vbo_ = 0;
    bool initialized_ = false;
};

}  // namespace aether::hal
