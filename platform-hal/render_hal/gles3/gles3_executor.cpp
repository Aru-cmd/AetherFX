#include "hal/gles3_executor.hpp"

#ifdef AETHER_HAS_GLES3
#include <GLES3/gl3.h>
#endif

namespace aether::hal {

namespace {
#ifdef AETHER_HAS_GLES3
constexpr const char* kQuadVert = R"(#version 300 es
precision highp float;
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
uniform mat4 uMvp;
out vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
}
)";

constexpr const char* kSolidOrTexFrag = R"(#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTex0;
uniform int uUseTexture;
uniform vec4 uColor;
uniform vec4 uParams[4];
void main() {
    if (uUseTexture != 0) {
        fragColor = texture(uTex0, vUv) * uColor;
    } else {
        float t = uParams[0].x;
        float glow = 0.85 + 0.15 * sin(t * 2.0 + vUv.x * 3.14159);
        fragColor = vec4(uColor.rgb * glow, uColor.a);
    }
}
)";

GLuint compile_shader(GLenum type, const char* src) {
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, nullptr);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        glDeleteShader(s);
        return 0;
    }
    return s;
}
#endif
}  // namespace

Gles3Executor::~Gles3Executor() {
    shutdown();
}

bool Gles3Executor::initialize() {
    if (initialized_) return true;
#ifdef AETHER_HAS_GLES3
    GLuint vs = compile_shader(GL_VERTEX_SHADER, kQuadVert);
    GLuint fs = compile_shader(GL_FRAGMENT_SHADER, kSolidOrTexFrag);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return false;
    }
    base_program_ = glCreateProgram();
    glAttachShader(base_program_, vs);
    glAttachShader(base_program_, fs);
    glLinkProgram(base_program_);
    glDeleteShader(vs);
    glDeleteShader(fs);

    GLint linked = 0;
    glGetProgramiv(base_program_, GL_LINK_STATUS, &linked);
    if (!linked) {
        glDeleteProgram(base_program_);
        base_program_ = 0;
        return false;
    }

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
    glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float),
                          reinterpret_cast<const void*>(2 * sizeof(float)));
    glBindVertexArray(0);
#endif
    initialized_ = true;
    return true;
}

void Gles3Executor::shutdown() {
    if (!initialized_) return;
    release_fbos();
#ifdef AETHER_HAS_GLES3
    if (quad_vbo_) glDeleteBuffers(1, &quad_vbo_);
    if (quad_vao_) glDeleteVertexArrays(1, &quad_vao_);
    if (base_program_) glDeleteProgram(base_program_);
#endif
    quad_vbo_ = 0;
    quad_vao_ = 0;
    base_program_ = 0;
    initialized_ = false;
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
    glTexImage2D(GL_TEXTURE_2D, 0, internal_fmt, static_cast<GLsizei>(w),
                 static_cast<GLsizei>(h), 0, GL_RGBA, pix_type, nullptr);

    glGenFramebuffers(1, &meta.fbo_id);
    glBindFramebuffer(GL_FRAMEBUFFER, meta.fbo_id);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, meta.tex_id, 0);
    // Only validate completeness on allocation (0 per-frame checks!)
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

void Gles3Executor::execute(const RenderPlanSlice& plan, uint32_t surface_w, uint32_t surface_h) {
    if (!initialized_ || !plan.commands_ptr || plan.commands_len == 0) return;

    const bool fp16 = plan.use_fp16_fbo != 0;
    for (uint32_t i = 0; i < plan.required_fbo_slots; ++i) {
        ensure_fbo(i, plan.render_width, plan.render_height, fp16);
    }

#ifdef AETHER_HAS_GLES3
    glEnable(GL_BLEND);
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA); // Premultiplied alpha

    for (size_t i = 0; i < plan.commands_len; ++i) {
        const auto& cmd = plan.commands_ptr[i];
        const uint8_t src_kind = static_cast<uint8_t>(cmd.source_handle >> 56);
        const uint64_t src_id = cmd.source_handle & 0x00FFFFFFFFFFFFFFULL;

        switch (cmd.op) {
            case RenderOp_BindFbo: {
                if (cmd.target_fbo == AETHER_SCREEN_FBO_SLOT) {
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
                glUseProgram(base_program_);
                glUniformMatrix4fv(glGetUniformLocation(base_program_, "uMvp"), 1, GL_FALSE, cmd.transform);
                glUniform4fv(glGetUniformLocation(base_program_, "uColor"), 1, cmd.color);
                glUniform4fv(glGetUniformLocation(base_program_, "uParams"), 4, cmd.params);
                const bool use_tex = (src_kind != ResourceKind_Solid);
                glUniform1i(glGetUniformLocation(base_program_, "uUseTexture"), use_tex ? 1 : 0);
                if (use_tex) {
                    GLuint gl_tex = 0;
                    if (src_kind == ResourceKind_FboSlot && src_id < fbos_.size() &&
                        fbos_.at(static_cast<uint32_t>(src_id)).valid) {
                        gl_tex = fbos_.at(static_cast<uint32_t>(src_id)).tex_id;
                    } else if (src_kind == ResourceKind_AssetTexture || src_kind == ResourceKind_TextGlyph) {
                        gl_tex = static_cast<GLuint>(src_id);
                    }
                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_2D, gl_tex);
                    glUniform1i(glGetUniformLocation(base_program_, "uTex0"), 0);
                }
                glBindVertexArray(quad_vao_);
                glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
                glBindVertexArray(0);
                break;
            }
            case RenderOp_BlitToOutput: {
                glBindFramebuffer(GL_FRAMEBUFFER, 0);
                glViewport(0, 0, static_cast<GLsizei>(surface_w), static_cast<GLsizei>(surface_h));
                if (src_kind == ResourceKind_FboSlot && src_id < fbos_.size() &&
                    fbos_.at(static_cast<uint32_t>(src_id)).valid) {
                    static constexpr float kIdentity[16] = {
                        2.0f, 0.0f, 0.0f, 0.0f,
                        0.0f, 2.0f, 0.0f, 0.0f,
                        0.0f, 0.0f, 1.0f, 0.0f,
                        0.0f, 0.0f, 0.0f, 1.0f,
                    };
                    static constexpr float kWhite[4] = {1.0f, 1.0f, 1.0f, 1.0f};
                    static constexpr float kZeroParams[16] = {};
                    glUseProgram(base_program_);
                    glUniformMatrix4fv(glGetUniformLocation(base_program_, "uMvp"), 1, GL_FALSE, kIdentity);
                    glUniform4fv(glGetUniformLocation(base_program_, "uColor"), 1, kWhite);
                    glUniform4fv(glGetUniformLocation(base_program_, "uParams"), 4, kZeroParams);
                    glUniform1i(glGetUniformLocation(base_program_, "uUseTexture"), 1);
                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_2D, fbos_.at(static_cast<uint32_t>(src_id)).tex_id);
                    glUniform1i(glGetUniformLocation(base_program_, "uTex0"), 0);
                    glBindVertexArray(quad_vao_);
                    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
                    glBindVertexArray(0);
                }
                break;
            }
            case RenderOp_RunEffectPass:
            default:
                break;
        }
    }
#else
    (void)surface_w;
    (void)surface_h;
#endif
}

}  // namespace aether::hal
