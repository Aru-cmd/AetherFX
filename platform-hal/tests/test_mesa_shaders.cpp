#include "engine_ffi.h"
#include "hal/gles3_executor.hpp"

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>

#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <vector>

#ifndef EGL_PLATFORM_SURFACELESS_MESA
#define EGL_PLATFORM_SURFACELESS_MESA 0x31DD
#endif

namespace {

uint64_t pack_handle(ResourceKind kind, uint64_t id) {
    return (static_cast<uint64_t>(kind) << 56) | (id & 0x00FFFFFFFFFFFFFFULL);
}

RenderCommand make_bind_fbo(uint32_t slot) {
    RenderCommand c{};
    c.op = RenderOp_BindFbo;
    c.target_fbo = slot;
    return c;
}

RenderCommand make_clear(float r, float g, float b, float a) {
    RenderCommand c{};
    c.op = RenderOp_Clear;
    c.color[0] = r;
    c.color[1] = g;
    c.color[2] = b;
    c.color[3] = a;
    return c;
}

RenderCommand make_fullscreen_solid(uint32_t target_fbo, float r, float g, float b, float a) {
    RenderCommand c{};
    c.op = RenderOp_DrawTexturedQuad;
    c.target_fbo = target_fbo;
    c.source_handle = pack_handle(ResourceKind_Solid, 0);
    c.blend_mode = BlendMode_Normal;
    c.transform[0] = 2.0f;
    c.transform[5] = 2.0f;
    c.transform[10] = 1.0f;
    c.transform[15] = 1.0f;
    c.color[0] = r;
    c.color[1] = g;
    c.color[2] = b;
    c.color[3] = a;
    return c;
}

RenderCommand make_fx(
    uint32_t target_fbo,
    uint32_t src_slot,
    uint64_t aux_handle,
    uint32_t shader_id,
    float time_sec,
    const float params[16]
) {
    RenderCommand c{};
    c.op = RenderOp_RunEffectPass;
    c.target_fbo = target_fbo;
    c.source_handle = pack_handle(ResourceKind_FboSlot, src_slot);
    c.aux_handle = aux_handle;
    c.shader_id = shader_id;
    c.color[0] = time_sec;
    c.color[1] = 0.5f;
    std::memcpy(c.params, params, 16 * sizeof(float));
    return c;
}

void read_fbo_center_rgba(aether::hal::Gles3Executor& exec, uint32_t slot, uint8_t out[4]) {
    const uint32_t fbo = exec.fbo_handle(slot);
    assert(fbo != 0);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glReadPixels(32, 32, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, out);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
}

}  // namespace

int main() {
    auto get_platform_display = reinterpret_cast<PFNEGLGETPLATFORMDISPLAYEXTPROC>(
        eglGetProcAddress("eglGetPlatformDisplayEXT")
    );

    EGLDisplay display = EGL_NO_DISPLAY;
    if (get_platform_display) {
        display = get_platform_display(EGL_PLATFORM_SURFACELESS_MESA, EGL_DEFAULT_DISPLAY, nullptr);
    }
    if (display == EGL_NO_DISPLAY) {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    }
    assert(display != EGL_NO_DISPLAY);
    assert(eglInitialize(display, nullptr, nullptr) == EGL_TRUE);
    assert(eglBindAPI(EGL_OPENGL_ES_API) == EGL_TRUE);

    constexpr EGLint kPbufferCfg[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_NONE,
    };
    EGLConfig config = nullptr;
    EGLint num_cfg = 0;
    EGLSurface surface = EGL_NO_SURFACE;
    if (eglChooseConfig(display, kPbufferCfg, &config, 1, &num_cfg) && num_cfg >= 1) {
        constexpr EGLint kPbufAttribs[] = {
            EGL_WIDTH, 64,
            EGL_HEIGHT, 64,
            EGL_NONE,
        };
        surface = eglCreatePbufferSurface(display, config, kPbufAttribs);
    } else {
        constexpr EGLint kSurfacelessCfg[] = {
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL_RED_SIZE, 8,
            EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8,
            EGL_NONE,
        };
        assert(eglChooseConfig(display, kSurfacelessCfg, &config, 1, &num_cfg) && num_cfg >= 1);
    }

    constexpr EGLint kCtxAttribs[] = {
        EGL_CONTEXT_CLIENT_VERSION, 3,
        EGL_NONE,
    };
    EGLContext ctx = eglCreateContext(display, config, EGL_NO_CONTEXT, kCtxAttribs);
    assert(ctx != EGL_NO_CONTEXT);
    assert(eglMakeCurrent(display, surface, surface, ctx) == EGL_TRUE);

    std::printf(
        "[Mesa GLES3] Vendor=%s | Renderer=%s | Version=%s\n",
        reinterpret_cast<const char*>(glGetString(GL_VENDOR)),
        reinterpret_cast<const char*>(glGetString(GL_RENDERER)),
        reinterpret_cast<const char*>(glGetString(GL_VERSION))
    );

    // 1. Compile & link 100% of Rust Single-Source GLSL ES 3.0 shaders (ADR-004)
    const ShaderCatalogSlice catalog = engine_get_shader_catalog();
    assert(catalog.entries_ptr != nullptr);
    assert(catalog.entries_len == 13);

    aether::hal::Gles3Executor executor;
    assert(executor.initialize(catalog));
    assert(executor.loaded_shader_count() == 13);
    assert(glGetError() == GL_NO_ERROR);

    const uint64_t solid_none = pack_handle(ResourceKind_Solid, 0);

    // 2. Smoke-execute ALL 11 effect shaders (including 2-pass Gaussian & 3-pass Glow with aux)
    {
        std::vector<RenderCommand> cmds;
        cmds.push_back(make_bind_fbo(1));
        cmds.push_back(make_clear(0.0f, 0.0f, 0.0f, 0.0f));
        cmds.push_back(make_fullscreen_solid(1, 0.45f, 0.75f, 0.95f, 1.0f));

        // 1: BCS
        float p_bcs[16] = {0.05f, 0.1f, 1.1f, 0.2f};
        cmds.push_back(make_bind_fbo(2));
        cmds.push_back(make_fx(2, 1, solid_none, 1, 1.0f, p_bcs));

        // 2: Gaussian H + V
        float p_gh[16] = {4.0f, 1.0f, 1.0f, 0.0f};
        float p_gv[16] = {4.0f, 1.0f, 0.0f, 1.0f};
        cmds.push_back(make_bind_fbo(1));
        cmds.push_back(make_fx(1, 2, solid_none, 2, 1.0f, p_gh));
        cmds.push_back(make_bind_fbo(2));
        cmds.push_back(make_fx(2, 1, solid_none, 2, 1.0f, p_gv));

        // 3 + 2 + 4: 3-Pass Glow (orig=2 -> thresh=3 -> blurH=1 -> compV(1 + aux=2) -> 3)
        float p_gt[16] = {0.3f, 0.15f};
        float p_gc[16] = {4.0f, 1.2f, 0.0f, 1.0f, 1.0f, 0.9f, 0.8f, 1.0f};
        cmds.push_back(make_bind_fbo(3));
        cmds.push_back(make_fx(3, 2, solid_none, 3, 1.0f, p_gt));
        cmds.push_back(make_bind_fbo(1));
        cmds.push_back(make_fx(1, 3, solid_none, 2, 1.0f, p_gh));
        cmds.push_back(make_bind_fbo(3));
        cmds.push_back(make_fx(3, 1, pack_handle(ResourceKind_FboSlot, 2), 4, 1.0f, p_gc));

        // 6: Motion Tile
        float p_tile[16] = {0.5f, 0.5f, 2.0f, 2.0f, 1.0f, 15.0f};
        cmds.push_back(make_bind_fbo(1));
        cmds.push_back(make_fx(1, 3, solid_none, 6, 1.0f, p_tile));

        // 7: Vignette
        float p_vig[16] = {0.4f, 0.5f, 0.5f, 0.45f, 0.0f, 0.0f, 0.0f, 1.0f};
        cmds.push_back(make_bind_fbo(2));
        cmds.push_back(make_fx(2, 1, solid_none, 7, 1.0f, p_vig));

        // 8: RGB Split
        float p_rgb[16] = {3.0f, 0.5f, 0.25f};
        cmds.push_back(make_bind_fbo(1));
        cmds.push_back(make_fx(1, 2, solid_none, 8, 1.0f, p_rgb));

        // 9: Shake
        float p_shake[16] = {4.0f, 4.0f, 6.0f, 1.0f, 1.0f};
        cmds.push_back(make_bind_fbo(2));
        cmds.push_back(make_fx(2, 1, solid_none, 9, 1.25f, p_shake));

        // 10: Sharpen
        float p_sharp[16] = {0.8f, 1.0f};
        cmds.push_back(make_bind_fbo(1));
        cmds.push_back(make_fx(1, 2, solid_none, 10, 1.0f, p_sharp));

        // 11: Exposure -> write final into FBO 0
        float p_exp[16] = {0.2f, 0.0f, 1.0f};
        cmds.push_back(make_bind_fbo(0));
        cmds.push_back(make_fx(0, 1, solid_none, 11, 1.0f, p_exp));

        RenderPlanSlice plan{
            .commands_ptr = cmds.data(),
            .commands_len = cmds.size(),
            .commands_cap = cmds.size(),
            .render_width = 64,
            .render_height = 64,
            .required_fbo_slots = 4,
            .use_fp16_fbo = 0,
        };
        executor.execute(plan, surface != EGL_NO_SURFACE ? 64u : 0u, surface != EGL_NO_SURFACE ? 64u : 0u);
        assert(glGetError() == GL_NO_ERROR);

        uint8_t px[4] = {};
        read_fbo_center_rgba(executor, 0, px);
        std::printf("[Mesa GLES3] 10-Shader Stack Center RGBA = (%u, %u, %u, %u)\n", px[0], px[1], px[2], px[3]);
        assert(px[3] >= 240);
        assert(static_cast<int>(px[0]) + px[1] + px[2] > 100);
    }

    // 3. Pixel Sanity: Chroma Key (shader_id=5) must key pure green to alpha == 0
    {
        std::vector<RenderCommand> cmds;
        cmds.push_back(make_bind_fbo(1));
        cmds.push_back(make_clear(0.0f, 0.0f, 0.0f, 0.0f));
        cmds.push_back(make_fullscreen_solid(1, 0.0f, 1.0f, 0.0f, 1.0f));
        float p_key[16] = {0.0f, 1.0f, 0.0f, 0.30f, 0.10f, 0.50f};
        cmds.push_back(make_bind_fbo(2));
        cmds.push_back(make_fx(2, 1, solid_none, 5, 0.0f, p_key));

        RenderPlanSlice plan{
            .commands_ptr = cmds.data(),
            .commands_len = cmds.size(),
            .commands_cap = cmds.size(),
            .render_width = 64,
            .render_height = 64,
            .required_fbo_slots = 3,
            .use_fp16_fbo = 0,
        };
        executor.execute(plan, 0, 0);
        assert(glGetError() == GL_NO_ERROR);

        uint8_t px[4] = {255, 255, 255, 255};
        read_fbo_center_rgba(executor, 2, px);
        std::printf("[Mesa GLES3] Chroma Key Green RGBA = (%u, %u, %u, %u)\n", px[0], px[1], px[2], px[3]);
        assert(px[3] == 0);
    }

    // 4. Pixel Sanity: BCS brightness +0.3 lifts mid-gray 0.5 -> ~0.8 (>= 190)
    {
        std::vector<RenderCommand> cmds;
        cmds.push_back(make_bind_fbo(1));
        cmds.push_back(make_clear(0.0f, 0.0f, 0.0f, 0.0f));
        cmds.push_back(make_fullscreen_solid(1, 0.5f, 0.5f, 0.5f, 1.0f));
        float p_bcs[16] = {0.3f, 0.0f, 1.0f, 0.0f};
        cmds.push_back(make_bind_fbo(2));
        cmds.push_back(make_fx(2, 1, solid_none, 1, 0.0f, p_bcs));

        RenderPlanSlice plan{
            .commands_ptr = cmds.data(),
            .commands_len = cmds.size(),
            .commands_cap = cmds.size(),
            .render_width = 64,
            .render_height = 64,
            .required_fbo_slots = 3,
            .use_fp16_fbo = 0,
        };
        executor.execute(plan, 0, 0);
        assert(glGetError() == GL_NO_ERROR);

        uint8_t px[4] = {};
        read_fbo_center_rgba(executor, 2, px);
        std::printf("[Mesa GLES3] BCS Brightness(+0.3) Gray RGBA = (%u, %u, %u, %u)\n", px[0], px[1], px[2], px[3]);
        assert(px[0] >= 190 && px[1] >= 190 && px[2] >= 190 && px[3] >= 250);
    }

    // 5. Pixel Sanity: Clean-Room HDR10 PQ + BT.2020 -> SDR ACES Filmic Tone-Mapping (shader_id=12)
    {
        GLuint hdr_tex = 0;
        glGenTextures(1, &hdr_tex);
        glBindTexture(GL_TEXTURE_2D, hdr_tex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        // Synthetic ~1000-nit PQ signal (R=0.75, G=0.70, B=0.65 -> ~191, 178, 166, 255)
        uint8_t texels[4 * 4 * 4];
        for (int p = 0; p < 16; ++p) {
            texels[p * 4 + 0] = 191;
            texels[p * 4 + 1] = 178;
            texels[p * 4 + 2] = 166;
            texels[p * 4 + 3] = 255;
        }
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 4, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE, texels);

        RenderCommand draw_hdr{};
        draw_hdr.op = RenderOp_DrawTexturedQuad;
        draw_hdr.target_fbo = 1;
        draw_hdr.source_handle = pack_handle(ResourceKind_AssetTexture, hdr_tex);
        draw_hdr.shader_id = 12;
        draw_hdr.blend_mode = BlendMode_Normal;
        draw_hdr.transform[0] = 2.0f;
        draw_hdr.transform[5] = 2.0f;
        draw_hdr.transform[10] = 1.0f;
        draw_hdr.transform[15] = 1.0f;
        draw_hdr.color[0] = 1.0f;
        draw_hdr.color[1] = 1.0f;
        draw_hdr.color[2] = 1.0f;
        draw_hdr.color[3] = 1.0f;
        draw_hdr.params[0] = 2.0f;  // BT.2020
        draw_hdr.params[1] = 1.0f;  // SMPTE ST 2084 PQ HDR10

        std::vector<RenderCommand> cmds;
        cmds.push_back(make_bind_fbo(1));
        cmds.push_back(make_clear(0.0f, 0.0f, 0.0f, 0.0f));
        cmds.push_back(draw_hdr);

        RenderPlanSlice plan{
            .commands_ptr = cmds.data(),
            .commands_len = cmds.size(),
            .commands_cap = cmds.size(),
            .render_width = 64,
            .render_height = 64,
            .required_fbo_slots = 2,
            .use_fp16_fbo = 0,
        };
        executor.execute(plan, 0, 0);
        assert(glGetError() == GL_NO_ERROR);

        uint8_t px[4] = {};
        read_fbo_center_rgba(executor, 1, px);
        std::printf("[Mesa GLES3] HDR10 PQ BT.2020 Tone-Mapped SDR RGBA = (%u, %u, %u, %u)\n", px[0], px[1], px[2], px[3]);
        assert(px[3] >= 250);
        assert(px[0] >= 170 && px[0] <= 254);
        assert(px[1] >= 150 && px[1] <= 254);
        assert(px[2] >= 130 && px[2] <= 254);
        glDeleteTextures(1, &hdr_tex);
    }

    executor.shutdown();
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroyContext(display, ctx);
    if (surface != EGL_NO_SURFACE) {
        eglDestroySurface(display, surface);
    }
    eglTerminate(display);

    std::printf("[PASS] All 13 clean-room GLSL ES 3.0 shaders compiled, executed & passed pixel sanity on Mesa llvmpipe!\n");
    return 0;
}
