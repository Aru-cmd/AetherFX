#include "hal/gles3_executor.hpp"

#include <algorithm>
#include <cstdio>
#include <string>

#ifdef AETHER_HAS_GLES3
#include <GLES2/gl2ext.h>
#include <GLES3/gl3.h>
#ifndef GL_TEXTURE_EXTERNAL_OES
#define GL_TEXTURE_EXTERNAL_OES 0x8D65
#endif
#endif

#ifdef __ANDROID__
#include <android/log.h>
#define HAL_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AetherHAL", __VA_ARGS__)
#else
#define HAL_LOGE(fmt, ...) std::fprintf(stderr, "[AetherHAL ERROR] " fmt "\n", ##__VA_ARGS__)
#endif

namespace aether::hal {

namespace {
#ifdef AETHER_HAS_GLES3
GLuint compile_shader(GLenum type, const uint8_t* src_ptr, size_t src_len, uint32_t shader_id) {
    if (!src_ptr || src_len == 0) {
        HAL_LOGE("Empty shader source for shader_id=%u", shader_id);
        return 0;
    }
    GLuint s = glCreateShader(type);
    const auto* c_str = reinterpret_cast<const GLchar*>(src_ptr);
    const auto gl_len = static_cast<GLint>(src_len);
    glShaderSource(s, 1, &c_str, &gl_len);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        GLint log_len = 0;
        glGetShaderiv(s, GL_INFO_LOG_LENGTH, &log_len);
        std::string info(static_cast<size_t>(std::max(log_len, 1)), '\0');
        glGetShaderInfoLog(s, log_len, nullptr, info.data());
        HAL_LOGE(
            "GLSL compile failed (shader_id=%u, type=0x%x): %s",
            shader_id,
            static_cast<unsigned>(type),
            info.c_str()
        );
        glDeleteShader(s);
        return 0;
    }
    return s;
}

bool link_cached_program(const ShaderSourceEntry& entry, CachedProgram& out) {
    GLuint vs = compile_shader(GL_VERTEX_SHADER, entry.vert_ptr, entry.vert_len, entry.shader_id);
    GLuint fs = compile_shader(GL_FRAGMENT_SHADER, entry.frag_ptr, entry.frag_len, entry.shader_id);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return false;
    }

    GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glLinkProgram(prog);
    glDeleteShader(vs);
    glDeleteShader(fs);

    GLint linked = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &linked);
    if (!linked) {
        GLint log_len = 0;
        glGetProgramiv(prog, GL_INFO_LOG_LENGTH, &log_len);
        std::string info(static_cast<size_t>(std::max(log_len, 1)), '\0');
        glGetProgramInfoLog(prog, log_len, nullptr, info.data());
        HAL_LOGE("GLSL link failed (shader_id=%u): %s", entry.shader_id, info.c_str());
        glDeleteProgram(prog);
        return false;
    }

    out = CachedProgram{
        .program = prog,
        .loc_mvp = glGetUniformLocation(prog, "uMvp"),
        .loc_tex0 = glGetUniformLocation(prog, "uTex0"),
        .loc_tex1 = glGetUniformLocation(prog, "uTex1"),
        .loc_tex_oes = glGetUniformLocation(prog, "uTexOes"),
        .loc_use_tex = glGetUniformLocation(prog, "uUseTexture"),
        .loc_use_oes = glGetUniformLocation(prog, "uUseOes"),
        .loc_st_matrix = glGetUniformLocation(prog, "uStMatrix"),
        .loc_color = glGetUniformLocation(prog, "uColor"),
        .loc_resolution = glGetUniformLocation(prog, "uResolution"),
        .loc_time = glGetUniformLocation(prog, "uTime"),
        .loc_progress = glGetUniformLocation(prog, "uProgress"),
        .loc_params = glGetUniformLocation(prog, "uParams"),
    };

    // Bind distinct texture units at link time so sampler2D (0) and samplerExternalOES (2) never collide.
    glUseProgram(prog);
    if (out.loc_tex0 >= 0) glUniform1i(out.loc_tex0, 0);
    if (out.loc_tex1 >= 0) glUniform1i(out.loc_tex1, 1);
    if (out.loc_tex_oes >= 0) glUniform1i(out.loc_tex_oes, 2);
    glUseProgram(0);
    return true;
}

void apply_blend_mode(uint8_t mode) {
    switch (mode) {
        case BlendMode_Add:
            glBlendFunc(GL_ONE, GL_ONE);
            break;
        case BlendMode_Screen:
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_COLOR);
            break;
        case BlendMode_Multiply:
            glBlendFunc(GL_DST_COLOR, GL_ONE_MINUS_SRC_ALPHA);
            break;
        case BlendMode_Normal:
        default:
            // Premultiplied alpha SrcOver (ADR-006)
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            break;
    }
}

GLuint resolve_texture_handle(
    uint64_t handle,
    const FboSlotTable& fbos,
    IExternalResourceProvider* provider
) {
    const uint8_t kind = static_cast<uint8_t>(handle >> 56);
    const uint64_t id = handle & 0x00FFFFFFFFFFFFFFULL;
    if (kind == ResourceKind_FboSlot && id < fbos.size() &&
        fbos.at(static_cast<uint32_t>(id)).valid) {
        return fbos.at(static_cast<uint32_t>(id)).tex_id;
    }
    if (kind == ResourceKind_AssetTexture) {
        if (provider != nullptr) {
            return provider->resolve_asset_texture(id);
        }
        return static_cast<GLuint>(id);
    }
    if (kind == ResourceKind_TextGlyph) {
        return static_cast<GLuint>(id);
    }
    return 0;
}
#endif
}  // namespace

Gles3Executor::~Gles3Executor() {
    shutdown();
}

uint32_t Gles3Executor::fbo_handle(uint32_t slot) const noexcept {
    if (slot < fbos_.size() && fbos_.at(slot).valid) {
        return fbos_.at(slot).fbo_id;
    }
    return 0;
}

uint32_t Gles3Executor::fbo_texture_id(uint32_t slot) const noexcept {
    if (slot < fbos_.size() && fbos_.at(slot).valid) {
        return fbos_.at(slot).tex_id;
    }
    return 0;
}

bool Gles3Executor::initialize(const ShaderCatalogSlice& catalog) {
    if (initialized_) return true;

    if (catalog.entries_ptr && catalog.entries_len > 0) {
        for (size_t i = 0; i < catalog.entries_len; ++i) {
            const auto& entry = catalog.entries_ptr[i];
#ifdef AETHER_HAS_GLES3
            CachedProgram cached{};
            if (!link_cached_program(entry, cached)) {
                release_programs();
                return false;
            }
            programs_[entry.shader_id] = cached;
#else
            programs_[entry.shader_id] = CachedProgram{.program = entry.shader_id + 1u};
#endif
        }
    }

#ifdef AETHER_HAS_GLES3
    // Unit quad [-0.5..0.5] + UV [0..1]
    static constexpr float kQuadVerts[] = {
        -0.5f, -0.5f, 0.0f, 0.0f,
         0.5f, -0.5f, 1.0f, 0.0f,
        -0.5f,  0.5f, 0.0f, 1.0f,
         0.5f,  0.5f, 1.0f, 1.0f,
    };
    glGenVertexArrays(1, &quad_vao_);
    glGenBuffers(1, &quad_vbo_);
    glBindVertexArray(quad_vao_);
    glBindBuffer(GL_ARRAY_BUFFER, quad_vbo_);
    glBufferData(GL_ARRAY_BUFFER, sizeof(kQuadVerts), kQuadVerts, GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), nullptr);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(
        1, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float),
        reinterpret_cast<const void*>(2 * sizeof(float))
    );
    glBindVertexArray(0);
#endif
    initialized_ = true;
    return true;
}

void Gles3Executor::shutdown() {
    if (!initialized_) return;
    release_fbos();
    release_programs();
#ifdef AETHER_HAS_GLES3
    if (quad_vbo_) glDeleteBuffers(1, &quad_vbo_);
    if (quad_vao_) glDeleteVertexArrays(1, &quad_vao_);
#endif
    quad_vbo_ = 0;
    quad_vao_ = 0;
    initialized_ = false;
}

void Gles3Executor::release_programs() {
#ifdef AETHER_HAS_GLES3
    for (const auto& [id, prog] : programs_) {
        (void)id;
        if (prog.program) {
            glDeleteProgram(prog.program);
        }
    }
#endif
    programs_.clear();
}

bool Gles3Executor::ensure_fbo(uint32_t slot, uint32_t w, uint32_t h, bool fp16) {
    fbos_.ensure_capacity(slot + 1);
    if (!fbos_.needs_reallocate(slot, w, h, fp16)) {
        return true;
    }
    auto& meta = fbos_.at(slot);
#ifdef AETHER_HAS_GLES3
    if (meta.valid) {
        glDeleteFramebuffers(1, &meta.fbo_id);
        glDeleteTextures(1, &meta.tex_id);
        meta.valid = false;
    }
    glGenTextures(1, &meta.tex_id);
    glBindTexture(GL_TEXTURE_2D, meta.tex_id);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    GLint internal_fmt = fp16 ? GL_RGBA16F : GL_RGBA8;
    GLenum pix_type = fp16 ? GL_HALF_FLOAT : GL_UNSIGNED_BYTE;
    glTexImage2D(
        GL_TEXTURE_2D, 0, internal_fmt, static_cast<GLsizei>(w),
        static_cast<GLsizei>(h), 0, GL_RGBA, pix_type, nullptr
    );

    glGenFramebuffers(1, &meta.fbo_id);
    glBindFramebuffer(GL_FRAMEBUFFER, meta.fbo_id);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, meta.tex_id, 0);
    // Validate completeness only on allocation (0 per-frame checks).
    GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    if (status != GL_FRAMEBUFFER_COMPLETE) {
        glDeleteFramebuffers(1, &meta.fbo_id);
        glDeleteTextures(1, &meta.tex_id);
        meta = {};
        return false;
    }
#endif
    meta.width = w;
    meta.height = h;
    meta.fp16 = fp16;
    meta.valid = true;
    return true;
}

void Gles3Executor::release_fbos() {
#ifdef AETHER_HAS_GLES3
    for (size_t i = 0; i < fbos_.size(); ++i) {
        auto& m = fbos_.at(static_cast<uint32_t>(i));
        if (m.valid) {
            glDeleteFramebuffers(1, &m.fbo_id);
            glDeleteTextures(1, &m.tex_id);
        }
    }
#endif
    fbos_.clear();
}

void Gles3Executor::execute(
    const RenderPlanSlice& plan,
    uint32_t surface_w,
    uint32_t surface_h,
    IExternalResourceProvider* provider
) {
    if (!initialized_ || !plan.commands_ptr || plan.commands_len == 0) return;

    const bool fp16 = plan.use_fp16_fbo != 0;
    for (uint32_t i = 0; i < plan.required_fbo_slots; ++i) {
        ensure_fbo(i, plan.render_width, plan.render_height, fp16);
    }

#ifdef AETHER_HAS_GLES3
    const auto base_it = programs_.find(0);
    if (base_it == programs_.end()) {
        return;
    }
    const CachedProgram& base_prog = base_it->second;

    glBindVertexArray(quad_vao_);

    for (size_t i = 0; i < plan.commands_len; ++i) {
        const auto& cmd = plan.commands_ptr[i];
        const uint8_t src_kind = static_cast<uint8_t>(cmd.source_handle >> 56);
        const uint64_t src_id = cmd.source_handle & 0x00FFFFFFFFFFFFFFULL;

        switch (cmd.op) {
            case RenderOp_BindFbo: {
                if (cmd.target_fbo == kScreenFboSlot) {
                    glBindFramebuffer(GL_FRAMEBUFFER, 0);
                    glViewport(0, 0, static_cast<GLsizei>(surface_w), static_cast<GLsizei>(surface_h));
                } else if (cmd.target_fbo < fbos_.size() && fbos_.at(cmd.target_fbo).valid) {
                    const auto& m = fbos_.at(cmd.target_fbo);
                    glBindFramebuffer(GL_FRAMEBUFFER, m.fbo_id);
                    glViewport(0, 0, static_cast<GLsizei>(m.width), static_cast<GLsizei>(m.height));
                }
                break;
            }
            case RenderOp_Clear: {
                glClearColor(cmd.color[0], cmd.color[1], cmd.color[2], cmd.color[3]);
                glClear(GL_COLOR_BUFFER_BIT);
                break;
            }
            case RenderOp_DrawTexturedQuad: {
                glEnable(GL_BLEND);
                apply_blend_mode(cmd.blend_mode);

                const auto prog_it = programs_.find(cmd.shader_id);
                const CachedProgram& prog =
                    (prog_it != programs_.end()) ? prog_it->second : base_prog;

                glUseProgram(prog.program);
                if (prog.loc_mvp >= 0) {
                    glUniformMatrix4fv(prog.loc_mvp, 1, GL_FALSE, cmd.transform);
                }
                if (prog.loc_color >= 0) {
                    glUniform4fv(prog.loc_color, 1, cmd.color);
                }
                if (prog.loc_params >= 0) {
                    glUniform4fv(prog.loc_params, 4, cmd.params);
                }

                if (src_kind == ResourceKind_ExternalOes) {
                    ResolvedVideoResource vid{};
                    if (provider != nullptr) {
                        vid = provider->resolve_video_layer(src_id);
                    }
                    if (!vid.valid || vid.tex_id == 0) {
                        break;
                    }
                    if (prog.loc_use_oes >= 0) {
                        glUniform1i(prog.loc_use_oes, vid.is_oes ? 1 : 0);
                    }
                    if (prog.loc_st_matrix >= 0) {
                        glUniformMatrix4fv(prog.loc_st_matrix, 1, GL_FALSE, vid.st_matrix);
                    }
                    if (vid.is_oes) {
                        glActiveTexture(GL_TEXTURE0);
                        glBindTexture(GL_TEXTURE_2D, 0);
                        if (prog.loc_tex0 >= 0) glUniform1i(prog.loc_tex0, 0);

                        glActiveTexture(GL_TEXTURE2);
                        glBindTexture(GL_TEXTURE_EXTERNAL_OES, vid.tex_id);
                        if (prog.loc_tex_oes >= 0) glUniform1i(prog.loc_tex_oes, 2);
                    } else {
                        glActiveTexture(GL_TEXTURE0);
                        glBindTexture(GL_TEXTURE_2D, vid.tex_id);
                        if (prog.loc_tex0 >= 0) glUniform1i(prog.loc_tex0, 0);
                        if (prog.loc_tex_oes >= 0) glUniform1i(prog.loc_tex_oes, 2);
                    }
                    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
                    if (vid.is_oes) {
                        glActiveTexture(GL_TEXTURE2);
                        glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);
                        glActiveTexture(GL_TEXTURE0);
                    }
                    break;
                }

                static constexpr float kIdentity4[16] = {
                    1.0f, 0.0f, 0.0f, 0.0f,
                    0.0f, 1.0f, 0.0f, 0.0f,
                    0.0f, 0.0f, 1.0f, 0.0f,
                    0.0f, 0.0f, 0.0f, 1.0f,
                };
                if (prog.loc_use_oes >= 0) {
                    glUniform1i(prog.loc_use_oes, 0);
                }
                if (prog.loc_st_matrix >= 0) {
                    glUniformMatrix4fv(prog.loc_st_matrix, 1, GL_FALSE, kIdentity4);
                }

                const bool use_tex = (src_kind != ResourceKind_Solid);
                if (prog.loc_use_tex >= 0) {
                    glUniform1i(prog.loc_use_tex, use_tex ? 1 : 0);
                }
                if (use_tex) {
                    const GLuint gl_tex = resolve_texture_handle(cmd.source_handle, fbos_, provider);
                    if (gl_tex == 0) {
                        break;
                    }
                    if (prog.loc_tex0 >= 0) {
                        glActiveTexture(GL_TEXTURE0);
                        glBindTexture(GL_TEXTURE_2D, gl_tex);
                        glUniform1i(prog.loc_tex0, 0);
                    }
                }
                glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
                break;
            }
            case RenderOp_RunEffectPass: {
                const auto prog_it = programs_.find(cmd.shader_id);
                if (prog_it == programs_.end()) {
                    break;
                }
                const CachedProgram& prog = prog_it->second;

                // Full pixel overwrite into ping-pong FBO slot (must not blend onto stale pixels).
                glDisable(GL_BLEND);
                glUseProgram(prog.program);

                if (prog.loc_tex0 >= 0) {
                    const GLuint tex0 = resolve_texture_handle(cmd.source_handle, fbos_, provider);
                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_2D, tex0);
                    glUniform1i(prog.loc_tex0, 0);
                }
                if (prog.loc_tex1 >= 0) {
                    const GLuint tex1 = resolve_texture_handle(cmd.aux_handle, fbos_, provider);
                    glActiveTexture(GL_TEXTURE1);
                    glBindTexture(GL_TEXTURE_2D, tex1);
                    glUniform1i(prog.loc_tex1, 1);
                }
                if (prog.loc_resolution >= 0) {
                    glUniform2f(
                        prog.loc_resolution,
                        static_cast<float>(plan.render_width),
                        static_cast<float>(plan.render_height)
                    );
                }
                if (prog.loc_time >= 0) {
                    glUniform1f(prog.loc_time, cmd.color[0]);
                }
                if (prog.loc_progress >= 0) {
                    glUniform1f(prog.loc_progress, cmd.color[1]);
                }
                if (prog.loc_params >= 0) {
                    glUniform4fv(prog.loc_params, 4, cmd.params);
                }
                glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
                break;
            }
            case RenderOp_BlitToOutput: {
                if (surface_w == 0 || surface_h == 0) {
                    break;
                }
                glBindFramebuffer(GL_FRAMEBUFFER, 0);
                glDisable(GL_BLEND);
                glViewport(0, 0, static_cast<GLsizei>(surface_w), static_cast<GLsizei>(surface_h));
                glClearColor(0.04f, 0.05f, 0.07f, 1.0f);
                glClear(GL_COLOR_BUFFER_BIT);

                const GLuint gl_tex = resolve_texture_handle(cmd.source_handle, fbos_, provider);
                if (gl_tex != 0) {
                    // Aspect-fit letterbox viewport so composition is never stretched on any phone ratio
                    const float surf_aspect =
                        static_cast<float>(surface_w) / static_cast<float>(surface_h);
                    const float comp_aspect =
                        static_cast<float>(std::max(plan.render_width, 1u)) /
                        static_cast<float>(std::max(plan.render_height, 1u));
                    GLint vp_x = 0;
                    GLint vp_y = 0;
                    GLsizei vp_w = static_cast<GLsizei>(surface_w);
                    GLsizei vp_h = static_cast<GLsizei>(surface_h);
                    if (surf_aspect > comp_aspect + 1e-3f) {
                        vp_w = static_cast<GLsizei>(
                            std::max(1.0f, static_cast<float>(surface_h) * comp_aspect)
                        );
                        vp_x = (static_cast<GLint>(surface_w) - vp_w) / 2;
                    } else if (comp_aspect > surf_aspect + 1e-3f) {
                        vp_h = static_cast<GLsizei>(
                            std::max(1.0f, static_cast<float>(surface_w) / comp_aspect)
                        );
                        vp_y = (static_cast<GLint>(surface_h) - vp_h) / 2;
                    }
                    glViewport(vp_x, vp_y, vp_w, vp_h);

                    static constexpr float kFullscreenMvp[16] = {
                        2.0f, 0.0f, 0.0f, 0.0f,
                        0.0f, 2.0f, 0.0f, 0.0f,
                        0.0f, 0.0f, 1.0f, 0.0f,
                        0.0f, 0.0f, 0.0f, 1.0f,
                    };
                    static constexpr float kWhite[4] = {1.0f, 1.0f, 1.0f, 1.0f};

                    glUseProgram(base_prog.program);
                    if (base_prog.loc_mvp >= 0) {
                        glUniformMatrix4fv(base_prog.loc_mvp, 1, GL_FALSE, kFullscreenMvp);
                    }
                    if (base_prog.loc_color >= 0) {
                        glUniform4fv(base_prog.loc_color, 1, kWhite);
                    }
                    if (base_prog.loc_use_tex >= 0) {
                        glUniform1i(base_prog.loc_use_tex, 1);
                    }
                    if (base_prog.loc_tex0 >= 0) {
                        glActiveTexture(GL_TEXTURE0);
                        glBindTexture(GL_TEXTURE_2D, gl_tex);
                        glUniform1i(base_prog.loc_tex0, 0);
                    }
                    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
                }
                break;
            }
            default:
                break;
        }
    }

    glBindVertexArray(0);
#else
    (void)surface_w;
    (void)surface_h;
    (void)provider;
#endif
}

}  // namespace aether::hal
