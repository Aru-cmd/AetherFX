# AetherFX — Milestone & Sprint Tracker

> **Package ID:** `id.ryzaru.effect` | **Min SDK:** `28 (Android 9+)` | **License:** `GPL-3.0`
> **Active Focus:** Milestone **`M0`** · Sprint **`S02`**
> **Overall Sprints:** `[#---------------] 6% (1/18)` · **Verification Gates:** `[----------------] 0% (0/16)`

*(Auto-generated from `docs/milestones.json` via `python3 scripts/milestone.py render` — jangan edit manual.)*

---

## Ringkasan Milestone

| ID | Versi | Milestone | Sprints | Gates | Spec |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **M0** | `v0.0-alpha` | Pondasi Monorepo Hybrid, C-ABI, RenderHAL GLES3 & CI | `1/2` | `0/4` | [`spec_01_foundation_abi_hal.md`](plan/spec_01_foundation_abi_hal.md) |
| **M1** | `v0.1` | MVP Vertical Slice Hybrid (Jiwa 3-in-1 End-to-End) | `0/4` | `0/3` | [`spec_02_scene_graph_animation.md`](plan/spec_02_scene_graph_animation.md) |
| **M2** | `v0.3` | Porsi KineMaster (NLE Video Panjang, Audio Studio & Text Pro) | `0/3` | `0/2` | [`spec_03_media_audio_export.md`](plan/spec_03_media_audio_export.md) |
| **M3** | `v0.5` | Porsi Alight Motion Core (Graph Editor, Compositing & 60-100+ Shaders) | `0/4` | `0/2` | [`spec_04_motion_compositing_presets.md`](plan/spec_04_motion_compositing_presets.md) |
| **M4** | `v0.7` | Porsi CapCut (1-Tap Presets, Transitions, Templates & Speed Curves) | `0/1` | `0/2` | [`spec_04_motion_compositing_presets.md`](plan/spec_04_motion_compositing_presets.md) |
| **M5** | `v1.0` | AE 2D+2.5D Endgame, Tier-3 High-End Unlocks & Interop (.ffx / .xml) | `0/4` | `0/3` | [`spec_05_ae_25d_vector_tier3_interop.md`](plan/spec_05_ae_25d_vector_tier3_interop.md) |

---

## M0 (Fase 0 · `v0.0-alpha`) — Pondasi Monorepo Hybrid, C-ABI, RenderHAL GLES3 & CI
**Progress:** `[########--------] 50% (1/2)` · **Spec:** [`docs/plan/spec_01_foundation_abi_hal.md`](../docs/plan/spec_01_foundation_abi_hal.md)

### ✅ S01 — Monorepo Scaffolding, Rust Workspace, C-ABI & CI (`done`)
- [x] Init repo GPLv3, THIRD_PARTY_NOTICES, docs/plan, Milestone Tracker
- [x] Create Rust workspace: core-types, render-plan, engine-ffi + cbindgen
- [x] Create Thin C++20 platform-hal (RenderHAL GLES3 + FBO Pool + EGL)
- [x] Create Android Compose shell (id.ryzaru.effect, minSdk 28) + core-bridge
- [x] Setup GitHub Actions CI (rust-core-ci, hal-ci, android-build)

### 🚧 S02 — C++20 GLES3 Executor, DeviceCapabilityProbe & SurfaceView Lifecycle (`in_progress`)
- [ ] Dedicated RenderThread + EGL_RECORDABLE_ANDROID context
- [ ] FboPool zero-realloc + Gles3Executor executing Rust RenderCommand
- [ ] DeviceCapabilityProbe (RAM, GLES/Vulkan, FP16, MediaCodec -> Tier 1/2/3)
- [ ] JNI EngineSession + synchronous SurfaceView lifecycle barrier
- [ ] Debug HUD 60fps animated quad verified on Android 9+

**Verification Gates:**
- [ ] **Gate M0.1:** cargo test & clippy hijau di GitHub Actions CI
- [ ] **Gate M0.2:** cbindgen engine_ffi.h sinkron dan C++ ASan/UBSan test lulus
- [ ] **Gate M0.3:** APK Debug (minSdk 28) build sukses di GitHub Actions
- [ ] **Gate M0.4:** SurfaceView 60fps + DeviceCapabilityProbe stabil 20x rotate/resume di Android 9+

## M1 (Fase 1 · `v0.1`) — MVP Vertical Slice Hybrid (Jiwa 3-in-1 End-to-End)
**Progress:** `[----------------] 0% (0/4)` · **Spec:** [`docs/plan/spec_02_scene_graph_animation.md`](../docs/plan/spec_02_scene_graph_animation.md)

### ⬜ S03 — Rust scene-model (AE-Superset), animation (Bezier/AE Ease) & history (`pending`)
- [ ] scene-model: Project, Composition (Magnetic toggle), LayerSource, Mat4 + Separated Dimensions
- [ ] animation: Cubic Bezier Newton-Raphson + AE Speed/Influence + Spatial Tangents
- [ ] history: Command + Inverse Delta Undo/Redo with gesture transaction coalescing

### ⬜ S04 — effect-registry (ae_match_name), render-plan & 10 Core GLSL Shaders (`pending`)
- [ ] effect-registry with canonical ae_match_name & typed param schema
- [ ] 10 Core GLSL 300 es shaders (BCS, Gaussian, Glow, ChromaKey, MotionTile, Vignette, RGBSplit, Shake, Sharpen, Exposure)
- [ ] render-plan culling, Mat4 hierarchy & ping-pong FBO allocator

### ⬜ S05 — UnifiedTimeline Compose v1, Viewport Gizmos & QuickInspector (`pending`)
- [ ] ViewportCanvas + touch drag/pinch/rotate gizmos + snap guides
- [ ] UnifiedTimeline 60fps: sticky ruler, trim/split, Magnetic Mode toggle
- [ ] QuickInspector: keyframe diamond, easing presets, 10 FX stack

### ⬜ S06 — MediaHAL Zero-Copy, Oboe Audio Master Clock & WYSIWYG ExportService (`pending`)
- [ ] Prebuilt FFmpeg Android demux/mux + AMediaCodec Zero-Copy OES decode
- [ ] Google Oboe Master Clock + Rust audio-dsp lock-free PCM pull
- [ ] Foreground ExportService: Surface-to-AMediaCodec H.264/HEVC + libx264 fallback

**Verification Gates:**
- [ ] **Gate M1.1:** Edit 2 video + 1 gambar + 1 musik + keyframe Bezier + 3 FX + export MP4 sukses
- [ ] **Gate M1.2:** Preview dan Export MP4 100% WYSIWYG secara visual
- [ ] **Gate M1.3:** A/V sync drift < 30ms pada klip berdurasi 3 menit

## M2 (Fase 2 · `v0.3`) — Porsi KineMaster (NLE Video Panjang, Audio Studio & Text Pro)
**Progress:** `[----------------] 0% (0/3)` · **Spec:** [`docs/plan/spec_03_media_audio_export.md`](../docs/plan/spec_03_media_audio_export.md)

### ⬜ S07 — Active Window LRU Decoder Pool & Smart Proxy 540p (`pending`)
- [ ] LRU Decoder Pool per DeviceTier + FFmpeg software decoder fallback
- [ ] Filmstrip thumbnail cache & background Smart Proxy 540p all-intra + Reverse

### ⬜ S08 — Audio Studio Pro (Envelope, Ducking, Voiceover, Waveform & Beats) (`pending`)
- [ ] Volume Envelope keyframes, equal-power fade, automatic audio ducking
- [ ] Multi-res peak waveform cache, auto beat markers, Oboe voiceover recorder

### ⬜ S09 — TextHAL (FreeType+HarfBuzz+.srt) & Native Project .bundle ZIP (`pending`)
- [ ] FreeType + HarfBuzz GPU text texture renderer + local FontManager + .srt parser
- [ ] Native .omproj JSON + portable .bundle.zip + Auto-Save Crash Recovery

**Verification Gates:**
- [ ] **Gate M2.1:** Stress test 15 menit (40 klip + 4 audio + SRT) lancar & export 100% di HP Tier 1 Android 9
- [ ] **Gate M2.2:** Export/Import .bundle.zip menjaga media, font, audio envelope & keyframe 100% identik

## M3 (Fase 3 · `v0.5`) — Porsi Alight Motion Core (Graph Editor, Compositing & 60-100+ Shaders)
**Progress:** `[----------------] 0% (0/4)` · **Spec:** [`docs/plan/spec_04_motion_compositing_presets.md`](../docs/plan/spec_04_motion_compositing_presets.md)

### ⬜ S10 — Full Bezier Graph Editor (Value & Speed Graph) & Multi-Keyframe Tools (`pending`)
- [ ] Analytic Speed Graph & Value Graph UI + stacked keyframes per frame
- [ ] Multi-select nudge/stretch/reverse + copy/paste easing + custom curve library

### ⬜ S11 — Compositing Pro: Pre-comp, Parenting/Null, Adjustment & 14 Blend Modes (`pending`)
- [ ] Precomp nesting + breadcrumb nav + retiming + audio flattening
- [ ] Parenting/Null cycle-safe world_mat + Adjustment Layer + 14 Premultiplied Blend Modes

### ⬜ S12 — Katalog 60-100+ GLSL Shaders (Port GPLv3 Open-Motion) & Effect Browser (`pending`)
- [ ] Port & verify 60+ modular GLSL shaders + 5 Expression Control effects
- [ ] Fullscreen Effect Browser with WebP thumbnails, search, favorites & color eyedropper

### ⬜ S13 — FBO Static Layer Cache & Adaptive Preview Scale Controller (`pending`)
- [ ] Content-hash FBO static cache (0 shader pass on static layers) + VRAM budget per Tier
- [ ] Adaptive preview scale (100% -> 75% -> 50%) with instant restore on pause/export

**Verification Gates:**
- [ ] **Gate M3.1:** 30+ layer + 3-level Precomp + Adjustment + 5 FX berjalan mulus dengan FBO Static Cache
- [ ] **Gate M3.2:** Seluruh 60+ shader lulus automated GL compile & pixel sanity regression test

## M4 (Fase 4 · `v0.7`) — Porsi CapCut (1-Tap Presets, Transitions, Templates & Speed Curves)
**Progress:** `[----------------] 0% (0/1)` · **Spec:** [`docs/plan/spec_04_motion_compositing_presets.md`](../docs/plan/spec_04_motion_compositing_presets.md)

### ⬜ S14 — 1-Tap Preset Engine, Dual-Input Transitions, Template Slots & Speed Curves (`pending`)
- [ ] Non-destructive JSON preset injection (In/Out/Combo/Text/Color)
- [ ] 15+ Dual-Input GPU Transitions + Replaceable Template Media Slots
- [ ] Time Remap & 6 CapCut-style Speed Curve presets

**Verification Gates:**
- [ ] **Gate M4.1:** Edit 30 detik gaya CapCut selesai < 2 menit dan keyframe hasil preset tetap bisa diedit di Graph Editor
- [ ] **Gate M4.2:** Template 15 klip / 3 slot media terganti dalam 3 tap + Undo/Redo konsisten

## M5 (Fase 5 · `v1.0`) — AE 2D+2.5D Endgame, Tier-3 High-End Unlocks & Interop (.ffx / .xml)
**Progress:** `[----------------] 0% (0/4)` · **Spec:** [`docs/plan/spec_05_ae_25d_vector_tier3_interop.md`](../docs/plan/spec_05_ae_25d_vector_tier3_interop.md)

### ⬜ S15 — 2.5D Space, Camera Layer & Full-Bleed Transform Touchpad (`pending`)
- [ ] Perspective Camera25D + contiguous 3D Z-depth sorting + WORLD/LOCAL space
- [ ] Full-Bleed 2.5D Transform Touchpad with X/Y/Z axis isolation pills

### ⬜ S16 — Vector Shapes (lyon), Bezier Pen Masking & Track Matte (`pending`)
- [ ] Rust vector-geo (lyon) parametric shapes, morphing paths & Trim Paths
- [ ] Animated Bezier Masks (Add/Sub/Intersect + Feather) & Alpha/Luma Track Matte

### ⬜ S17 — Temporal Motion Blur & Tier-3 High-End Unlocks (HDR/Compute/Vulkan) (`pending`)
- [ ] Adaptive Shutter-Angle Temporal Motion Blur (4..32 samples per Tier)
- [ ] Tier-3 Unlocks: RGBA16F HDR, GLES 3.2 Compute / Vulkan Optical Flow & GPU Particles, 4K60, Cross-Tier Graceful Degradation

### ⬜ S18 — AE .ffx RIFX Parser, Mini Expression Evaluator & AM .xml Importer (`pending`)
- [ ] Safe Rust RIFX binary .ffx parser + ae_match_name mapper + 3rd-party plugin mapping (S_Shake, Deep Glow, Twixtor)
- [ ] Mini AE Expression Evaluator (wiggle, time, loopOut, linear/ease, Slider Control)
- [ ] AM .xml importer (quick-xml) + final GPL v3 attribution audit

**Verification Gates:**
- [ ] **Gate M5.1:** 2.5D Camera + Vector Trim-Path + Animated Mask + Track Matte + Motion Blur 100% WYSIWYG
- [ ] **Gate M5.2:** 10 preset AE .ffx nyata & 5 proyek AM .xml berhasil di-import tanpa crash
- [ ] **Gate M5.3:** Project Tier-3 dibuka di HP Tier-1 Android 9 lulus Graceful Degradation tanpa crash
