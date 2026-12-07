# AetherFX — Milestone & Sprint Tracker

> **Package ID:** `id.ryzaru.effect` | **Min SDK:** `28 (Android 9+)` | **License:** `GPL-3.0`
> **Active Focus:** Milestone **`M2`** · Sprint **`S07`**
> **Overall Sprints:** `[#####-----------] 33% (6/18)` · **Verification Gates:** `[#######---------] 44% (7/16)`

*(Auto-generated from `docs/milestones.json` via `python3 scripts/milestone.py render` — jangan edit manual.)*

---

## Ringkasan Milestone

| ID | Versi | Milestone | Sprints | Gates | Spec |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **M0** | `v0.0-alpha` | Pondasi Monorepo Hybrid, C-ABI, RenderHAL GLES3 & CI | `2/2` | `4/4` | [`spec_01_foundation_abi_hal.md`](plan/spec_01_foundation_abi_hal.md) |
| **M1** | `v0.1` | MVP Vertical Slice Hybrid (Jiwa 3-in-1 End-to-End) | `4/4` | `3/3` | [`spec_02_scene_graph_animation.md`](plan/spec_02_scene_graph_animation.md) |
| **M2** | `v0.3` | Porsi KineMaster (NLE Video Panjang, Audio Studio & Text Pro) | `0/3` | `0/2` | [`spec_03_media_audio_export.md`](plan/spec_03_media_audio_export.md) |
| **M3** | `v0.5` | Porsi Alight Motion Core (Graph Editor, Text Animator, Compositing & 60+ Clean-Room Shaders) | `0/4` | `0/2` | [`spec_04_motion_compositing_presets.md`](plan/spec_04_motion_compositing_presets.md) |
| **M4** | `v0.7` | Porsi CapCut (1-Tap .aefxpreset, Transitions, Templates & Speed Curves) | `0/1` | `0/2` | [`spec_04_motion_compositing_presets.md`](plan/spec_04_motion_compositing_presets.md) |
| **M5** | `v1.0` | AE 2D+2.5D Endgame, Tier-3 High-End Unlocks & Best-Effort Interop (.ffx / .xml) | `0/4` | `0/3` | [`spec_05_ae_25d_vector_tier3_interop.md`](plan/spec_05_ae_25d_vector_tier3_interop.md) |

---

## M0 (Fase 0 · `v0.0-alpha`) — Pondasi Monorepo Hybrid, C-ABI, RenderHAL GLES3 & CI
**Progress:** `[################] 100% (2/2)` · **Spec:** [`docs/plan/spec_01_foundation_abi_hal.md`](../docs/plan/spec_01_foundation_abi_hal.md)

### ✅ S01 — Monorepo Scaffolding, Rust Workspace, C-ABI & CI (`done`)
- [x] Init repo GPLv3, THIRD_PARTY_NOTICES, docs/plan, Milestone Tracker, ADR DECISIONS.md
- [x] Create Rust workspace: core-types, render-plan (Typed Resource Handle), engine-ffi + cbindgen
- [x] Create Thin C++20 platform-hal (RenderHAL GLES3 + FBO Pool + EGL)
- [x] Create Android Compose shell (id.ryzaru.effect, minSdk 28, 16KB aligned) + core-bridge
- [x] Setup GitHub Actions CI (rust-core-ci + cbindgen diff, hal-ci, android-build)

### ✅ S02 — C++20 GLES3 Executor, DeviceCapabilityProbe & SurfaceView Lifecycle (`done`)
- [x] Dedicated RenderThread + EGL_RECORDABLE_ANDROID context
- [x] FboPool zero-realloc + Gles3Executor executing Rust RenderCommand (prefixed enums + typed handles)
- [x] DeviceCapabilityProbe (RAM, GLES/Vulkan, FP16, MediaCodec -> Tier 1/2/3)
- [x] JNI EngineSession + synchronous SurfaceView lifecycle barrier
- [x] Debug HUD 60fps animated quad + Force Tier 3 Override verified on ASUS Max Pro M1 (Android 9)

**Verification Gates:**
- [x] **Gate M0.1:** cargo test & clippy hijau di GitHub Actions CI
- [x] **Gate M0.2:** cbindgen engine_ffi.h sinkron via CI diff -u (enum prefixed) & C++ ASan/UBSan test lulus
- [x] **Gate M0.3:** APK Debug (minSdk 28, 16KB page aligned) build sukses di GitHub Actions
- [x] **Gate M0.4:** SurfaceView 60fps + DeviceCapabilityProbe stabil 20x rotate/resume di ASUS Max Pro M1 (Android 9)

## M1 (Fase 1 · `v0.1`) — MVP Vertical Slice Hybrid (Jiwa 3-in-1 End-to-End)
**Progress:** `[################] 100% (4/4)` · **Spec:** [`docs/plan/spec_02_scene_graph_animation.md`](../docs/plan/spec_02_scene_graph_animation.md)

### ✅ S03 — Rust scene-model (AE-Superset), animation (Bezier/AE Ease), history, arc-swap & UniFFI (`done`)
- [x] scene-model: Project, Composition (Magnetic toggle), LayerSource, Mat4 + Separated Dimensions
- [x] animation: Cubic Bezier Newton-Raphson + AE Speed/Influence + Spatial Tangents
- [x] history: Command + Inverse Delta Undo/Redo + arc-swap Immutable Snapshot + Mozilla UniFFI UI bridge

### ✅ S04 — effect-registry (ae_match_name), render-plan & 10 Clean-Room Core GLSL Shaders (`done`)
- [x] effect-registry with canonical ae_match_name, typed param schema & single shader_id source (include_str!)
- [x] 10 Clean-Room GLSL 300 es shaders (BCS, Gaussian, Glow, ChromaKey, MotionTile, Vignette, RGBSplit, Shake, Sharpen, Exposure)
- [x] render-plan culling, Mat4 hierarchy, Typed Resource Handle & ping-pong FBO allocator + cached GL uniform locations

### ✅ S05 — UnifiedTimeline Compose v1, Viewport Gizmos & QuickInspector (`done`)
- [x] ViewportCanvas + touch drag/pinch/rotate gizmos + snap guides
- [x] UnifiedTimeline 60fps: sticky ruler, trim/split, Magnetic Mode toggle
- [x] QuickInspector: keyframe diamond, easing presets, 10 FX stack

### ✅ S06 — MediaHAL Zero-Copy + HDR Tone-Map, Oboe Audio Master Clock & WYSIWYG ExportService (`done`)
- [x] Prebuilt FFmpeg Android (16KB aligned) demux/mux + AMediaCodec Zero-Copy OES + HDR tone-map
- [x] Google Oboe Master Clock + Rust audio-dsp lock-free arc-swap PCM pull
- [x] Foreground ExportService (mediaProcessing FGS API 35): Surface-to-AMediaCodec H.264/HEVC + libx264 fallback

**Verification Gates:**
- [x] **Gate M1.1:** Edit 2 video + 1 gambar + 1 musik + keyframe Bezier + 3 FX + export MP4 sukses
- [x] **Gate M1.2:** Preview dan Export MP4 100% WYSIWYG secara visual
- [x] **Gate M1.3:** A/V sync drift < 30ms pada klip berdurasi 3 menit

## M2 (Fase 2 · `v0.3`) — Porsi KineMaster (NLE Video Panjang, Audio Studio & Text Pro)
**Progress:** `[----------------] 0% (0/3)` · **Spec:** [`docs/plan/spec_03_media_audio_export.md`](../docs/plan/spec_03_media_audio_export.md)

### ⬜ S07 — Active Window LRU Decoder Pool & Smart Proxy 540p (`pending`)
- [ ] LRU Decoder Pool per DeviceTier + FFmpeg software decoder fallback
- [ ] Filmstrip thumbnail cache & background Smart Proxy 540p all-intra + Reverse

### ⬜ S08 — Audio Studio Pro (Envelope, Ducking, Voiceover, Waveform & Beats) (`pending`)
- [ ] Volume Envelope keyframes, equal-power fade, automatic audio ducking
- [ ] Multi-res peak waveform cache, auto beat markers, Oboe voiceover recorder

### ⬜ S09 — TextHAL (FreeType+HarfBuzz+.srt) & Native Project .aefx/.aefxpkg ZIP (`pending`)
- [ ] FreeType + HarfBuzz GPU text texture renderer + local FontManager + .srt parser
- [ ] Native .aefx JSON (schema_version) + portable .aefxpkg ZIP + Auto-Save Crash Recovery + Home Hub Project Manager
- [ ] Optional BYOK API Adapter (ADR-011): Keystore-encrypted API key config + STT auto-caption & validated JSON command hook

**Verification Gates:**
- [ ] **Gate M2.1:** Stress test 15 menit (40 klip + 4 audio + SRT) lancar & export 100% di ASUS Max Pro M1 (Android 9, Tier 1)
- [ ] **Gate M2.2:** Export/Import .aefxpkg menjaga media, font, audio envelope & keyframe 100% identik

## M3 (Fase 3 · `v0.5`) — Porsi Alight Motion Core (Graph Editor, Text Animator, Compositing & 60+ Clean-Room Shaders)
**Progress:** `[----------------] 0% (0/4)` · **Spec:** [`docs/plan/spec_04_motion_compositing_presets.md`](../docs/plan/spec_04_motion_compositing_presets.md)

### ⬜ S10 — Full Bezier Graph Editor (Value & Speed Graph) & Multi-Keyframe Tools (`pending`)
- [ ] Analytic Speed Graph & Value Graph UI + stacked keyframes per frame
- [ ] Multi-select nudge/stretch/reverse + copy/paste easing + custom curve library

### ⬜ S11 — Compositing Pro: Pre-comp, Parenting/Null, Adjustment, Blend Modes & Text Animator (`pending`)
- [ ] Precomp nesting + breadcrumb nav + retiming + audio flattening
- [ ] Parenting/Null cycle-safe world_mat + Adjustment Layer + 14 Premultiplied Blend Modes
- [ ] Text Animator per-karakter (Range Selector: Char/Word/Line Position/Scale/Rotation/Opacity)

### ⬜ S12 — Katalog 60-100+ Clean-Room GLSL Shaders & Effect Browser (`pending`)
- [ ] Write & verify 60+ clean-room GLSL shaders (ADR-002) + 5 Expression Control effects
- [ ] Fullscreen Effect Browser with WebP thumbnails, search, favorites & color eyedropper

### ⬜ S13 — FBO Static Layer Cache & Adaptive Preview Scale Controller (`pending`)
- [ ] Content-hash FBO static cache (0 shader pass on static layers) + VRAM budget per Tier
- [ ] Adaptive preview scale (100% -> 75% -> 50%) with instant restore on pause/export

**Verification Gates:**
- [ ] **Gate M3.1:** 30+ layer + 3-level Precomp + Adjustment + Text Animator + 5 FX berjalan mulus dengan FBO Static Cache
- [ ] **Gate M3.2:** Seluruh 60+ clean-room shader lulus Mesa llvmpipe (EGL surfaceless) compile & pixel test di CI

## M4 (Fase 4 · `v0.7`) — Porsi CapCut (1-Tap .aefxpreset, Transitions, Templates & Speed Curves)
**Progress:** `[----------------] 0% (0/1)` · **Spec:** [`docs/plan/spec_04_motion_compositing_presets.md`](../docs/plan/spec_04_motion_compositing_presets.md)

### ⬜ S14 — 1-Tap .aefxpreset Engine, Dual-Input Transitions, Template Slots & Speed Curves (`pending`)
- [ ] Non-destructive .aefxpreset injection (In/Out/Combo/Text/Color)
- [ ] 15+ Dual-Input GPU Transitions + Replaceable Template Media Slots
- [ ] Time Remap, 6 CapCut-style Speed Curve presets & signalsmith-stretch pitch-preserving audio

**Verification Gates:**
- [ ] **Gate M4.1:** Edit 30 detik gaya CapCut selesai < 2 menit dan keyframe hasil preset tetap bisa diedit di Graph Editor
- [ ] **Gate M4.2:** Template 15 klip / 3 slot media terganti dalam 3 tap + Undo/Redo konsisten

## M5 (Fase 5 · `v1.0`) — AE 2D+2.5D Endgame, Tier-3 High-End Unlocks & Best-Effort Interop (.ffx / .xml)
**Progress:** `[----------------] 0% (0/4)` · **Spec:** [`docs/plan/spec_05_ae_25d_vector_tier3_interop.md`](../docs/plan/spec_05_ae_25d_vector_tier3_interop.md)

### ⬜ S15 — 2.5D Space, Camera Layer & Full-Bleed Transform Touchpad (`pending`)
- [ ] Perspective Camera25D + contiguous 3D Z-depth sorting + WORLD/LOCAL space
- [ ] Full-Bleed 2.5D Transform Touchpad with X/Y/Z axis isolation pills

### ⬜ S16 — Vector Shapes (lyon) + Shape Repeater, Bezier Pen Masking & Track Matte (`pending`)
- [ ] Rust vector-geo (lyon) parametric shapes, morphing paths, Trim Paths & Shape Repeater dasar
- [ ] Animated Bezier Masks (Add/Sub/Intersect + Feather) & Alpha/Luma Track Matte

### ⬜ S17 — Temporal Motion Blur & Tier-3 High-End Unlocks (HDR/Compute/Vulkan) (`pending`)
- [ ] Adaptive Shutter-Angle Temporal Motion Blur (4..32 samples per Tier)
- [ ] Tier-3 Unlocks: RGBA16F HDR, GLES 3.2 Compute / Vulkan Optical Flow & GPU Particles, 4K60, Cross-Tier Graceful Degradation

### ⬜ S18 — Best-Effort AE .ffx RIFX Parser, Mini Expression Evaluator & AM .xml Importer (`pending`)
- [ ] Safe Rust RIFX binary .ffx best-effort parser + ae_match_name mapper + 3rd-party plugin mapping (S_Shake, Deep Glow, Twixtor)
- [ ] Mini AE Expression Evaluator (wiggle, time, loopOut, linear/ease, Slider Control)
- [ ] AM .xml importer (quick-xml) + final GPL v3 & clean-room audit

**Verification Gates:**
- [ ] **Gate M5.1:** 2.5D Camera + Vector Trim-Path/Repeater + Animated Mask + Track Matte + Motion Blur 100% WYSIWYG
- [ ] **Gate M5.2:** 10 fixture AE .ffx (best-effort) & 5 fixture AM .xml berhasil di-import tanpa crash
- [ ] **Gate M5.3:** Project Tier-3 dibuka di ASUS Max Pro M1 (Android 9, Tier 1) lulus Graceful Degradation tanpa crash
