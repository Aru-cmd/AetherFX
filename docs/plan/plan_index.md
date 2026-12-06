# Master Plan Index & Compact-Proof Resume Protocol

> [!IMPORTANT]
> **Protokol Wajib Setelah `/compact` atau Sesi Baru:**
> 1. Baca file ini (**`plan_index.md`**) terlebih dahulu untuk mengetahui posisi Sprint aktif dan aturan invarians.
> 2. Baca **HANYA 1 file Spec** yang sesuai dengan Sprint yang sedang dikerjakan (jangan muat semua spec sekaligus agar hemat context window).
> 3. Cek **[reference_codebases.md](file:///data/data/com.termux/files/home/.gemini/antigravity-cli/brain/7402c0aa-fa52-44be-91c9-a01868be9bba/reference_codebases.md)** bila sprint memerlukan inspeksi `LibreCuts` atau `Open-Motion`.
> 4. Setelah menyelesaikan micro-task/sprint, **update status `[ ]` → `[x]` di file ini** sebelum lanjut.

---

## 1. Invarians Arsitektur (TIDAK BOLEH DILANGGAR DI SPRINT MANA PUN)

1. **Min SDK = 28 (Android 9+)** — semua API NDK/Kotlin wajib aman di API 28 (`cargo-ndk -p 28`, GLES 3.0 base, Oboe/AAudio).
2. **Hybrid Split Ketat:**
   - `engine-rs/` (**Pure Rust**): **0** dependensi Android/JNI/OpenGL. Semua logic, math, timeline, history, DSP, dan parser wajib bisa lulus `cargo test` di host Linux.
   - `platform-hal/` (**Thin C++20**): **Hanya** eksekusi hardware (`RenderHAL`, `MediaHAL`, `AudioHAL`, `TextHAL`, `DeviceCapabilityProbe`). Tidak boleh menyimpan state bisnis/project.
   - `android/` (**Kotlin + Jetpack Compose**): **Hanya** UI, gesture, permission, Foreground Service, dan mengirim Command ke Rust via JNI.
3. **100% WYSIWYG:** Preview (`SurfaceView`) dan Export (`AMediaCodec` Surface) wajib menggunakan **`RenderPlan` Rust + `RenderHAL` C++** yang sama persis.
4. **AE-Superset Canonical Core:** Waktu selalu `i64` Microseconds (`TimeUs`) / `Rational`, Transform pakai `Mat4` + `Separated Dimensions`, `AnimatableProperty` selalu punya `ae_match_name` + `expression` slot, dan `Keyframe` mendukung Temporal + Spatial tangents.
5. **Cross-Tier Safe:** Project dari HP Tier 3 (High-End) wajib tetap bisa dibuka di HP Tier 1 (Android 9) dengan *graceful degradation* tanpa crash.
6. **Lisensi GNU GPL v3.0:** Setiap adaptasi shader/kode dari `Open-Motion` (GPL v3) atau referensi `LibreCuts` (MIT) wajib dicatat di `THIRD_PARTY_NOTICES.md`.

---

## 2. Peta Dokumen Planning Modular

| Dokumen | Cakupan | Kapan Dibaca |
| :--- | :--- | :--- |
| **[master_architecture_blueprint.md](file:///data/data/com.termux/files/home/.gemini/antigravity-cli/brain/7402c0aa-fa52-44be-91c9-a01868be9bba/master_architecture_blueprint.md)** | Visi, diagram sistem 4-layer, UX 3-in-1, Device Tiering | Review gambaran besar |
| **[reference_codebases.md](file:///data/data/com.termux/files/home/.gemini/antigravity-cli/brain/7402c0aa-fa52-44be-91c9-a01868be9bba/reference_codebases.md)** | Lokasi clone lokal & simbol kunci `LibreCuts` & `Open-Motion` | Saat mengadaptasi shader / UX / service |
| **[spec_01_foundation_abi_hal.md](file:///data/data/com.termux/files/home/.gemini/antigravity-cli/brain/7402c0aa-fa52-44be-91c9-a01868be9bba/spec_01_foundation_abi_hal.md)** | **Sprint 01–02 (Fase 0):** Monorepo, C-ABI, `RenderCommand` IR, GLES3 HAL, `DeviceCapabilityProbe`, CI | Saat setup repo & pondasi |
| **[spec_02_scene_graph_animation.md](file:///data/data/com.termux/files/home/.gemini/antigravity-cli/brain/7402c0aa-fa52-44be-91c9-a01868be9bba/spec_02_scene_graph_animation.md)** | **Sprint 03–05 (Fase 1 Core):** Scene Graph Rust, Bezier/AE Ease, Undo/Redo, Render Planner, 10 Core Shaders | Saat bangun otak engine |
| **[spec_03_media_audio_export.md](file:///data/data/com.termux/files/home/.gemini/antigravity-cli/brain/7402c0aa-fa52-44be-91c9-a01868be9bba/spec_03_media_audio_export.md)** | **Sprint 06–09 (Fase 1–2 NLE):** MediaCodec Zero-Copy, LRU Decoder Pool, FFmpeg, Oboe Audio, FreeType Text, ExportService, `.bundle` | Saat bangun NLE, audio & export |
| **[spec_04_motion_compositing_presets.md](file:///data/data/com.termux/files/home/.gemini/antigravity-cli/brain/7402c0aa-fa52-44be-91c9-a01868be9bba/spec_04_motion_compositing_presets.md)** | **Sprint 10–14 (Fase 3–4 AM + CapCut):** Graph Editor, Precomp/Parenting/Adjustment/Blend, 60–100+ Shaders, FBO Cache, 1-Tap Presets, Transitions, Templates | Saat bangun fitur AM & CapCut |
| **[spec_05_ae_25d_vector_tier3_interop.md](file:///data/data/com.termux/files/home/.gemini/antigravity-cli/brain/7402c0aa-fa52-44be-91c9-a01868be9bba/spec_05_ae_25d_vector_tier3_interop.md)** | **Sprint 15–18 (Fase 5 Endgame):** 2.5D Camera & Touchpad, Vector/Mask/Track Matte (`lyon`), Motion Blur, Tier-3 HDR/Compute/Vulkan, **AE `.ffx` & AM `.xml` Importers** | Saat bangun fitur AE 2.5D & Interop |

---

## 3. Master Tracker — 18 Sprint (Fase 0 → v1.0)

### Fase 0 — Pondasi Hybrid & CI (`spec_01_foundation_abi_hal.md`)
- [ ] **Sprint 01:** Scaffolding Monorepo (`engine-rs/`, `platform-hal/`, `android/`), `core-types`, `render-plan` IR, `engine-ffi` + `cbindgen`, dan GitHub Actions CI (`rust-core-ci`, `hal-ci`, `android-build`).
- [ ] **Sprint 02:** C++20 `Gles3Device` / `FboPool` / `Gles3Executor`, `DeviceCapabilityProbe` (Tier 1/2/3), JNI `EngineSession` lifecycle, dan Debug SurfaceView 60fps di Android 9+.

### Fase 1 — MVP v0.1 Vertical Slice (`spec_02` + `spec_03`)
- [ ] **Sprint 03:** Rust `scene-model` (AE-Superset: `Project`, `Comp`, `Layer`, `Mat4`, Separated Dimensions) + `animation` (Cubic Bezier + AE Speed/Influence converter + Spatial Tangents) + `history` (Undo/Redo).
- [ ] **Sprint 04:** Rust `effect-registry` (`ae_match_name`) + `render-plan` (culling, Mat4 hierarchy, ping-pong FBO) + **10 Core GLSL Shaders** + Headless pixel test.
- [ ] **Sprint 05:** `UnifiedTimeline` Compose v1 (Magnetic toggle, trim/split/drag) + `ViewportCanvas` touch gizmos + `QuickInspector` (Keyframe diamond + 10 FX).
- [ ] **Sprint 06:** `MediaHAL` v1 (`AMediaCodec` Zero-Copy OES + FFmpeg demux/mux) + `AudioHAL` v1 (**Oboe** Master Clock + Rust `audio-dsp`) + **WYSIWYG Hardware ExportService** → **Rilis Internal `v0.1`**.

### Fase 2 — KineMaster NLE & Stabilitas Video Panjang (`spec_03`)
- [ ] **Sprint 07:** **Active Window LRU Decoder Pool** (per-tier limit) + FFmpeg software fallback + **Smart Proxy 540p all-intra** + Reverse playback.
- [ ] **Sprint 08:** **Audio Studio Pro** (Volume Envelope keyframes, Fade, Ducking, Voiceover Oboe input, Peak Waveform cache, Auto Beat Markers, Audio-only export).
- [ ] **Sprint 09:** **TextHAL** (FreeType + HarfBuzz GPU texture, custom `.ttf`/`.otf`, `.srt` importer) + **Native `.proj`/`.bundle` ZIP** + Auto-Save Crash Recovery + Local Media Picker → **Rilis `v0.3`**.

### Fase 3 — Alight Motion Core & Shader Powerhouse (`spec_04`)
- [ ] **Sprint 10:** **Full Bezier Graph Editor** (Value & Speed graph math + interactive Compose Canvas, presets, copy/paste curve, multi-select keyframe nudge/stretch/reverse).
- [ ] **Sprint 11:** **Compositing Pro** — Pre-comp (nesting + breadcrumb + retiming), Parenting & Null Object (cycle-safe), Adjustment Layer, & 14 Blend Modes GLSL.
- [ ] **Sprint 12:** **Katalog 60–100+ GLSL Shaders** (port modular GPL v3 beracuan `Open-Motion` + parameter animation penuh + Effect Browser dengan thumbnail).
- [ ] **Sprint 13:** **FBO Static Layer Cache** (content hash = 0 shader pass) + **Adaptive Preview Scale** (`100% → 75% → 50%`) + Memory Pressure monitor → **Rilis `v0.5`**.

### Fase 4 — CapCut Speed, Presets & Templates (`spec_04`)
- [ ] **Sprint 14:** **1-Tap Non-Destructive Preset Engine** (In/Out/Combo/Text/Color JSON macros), **Dual-Input GPU Transitions**, **Replaceable Template Media Slots**, & **Time Remap / Speed Curve Presets** → **Rilis `v0.7`**.

### Fase 5 — AE 2.5D Endgame, Tier-3 High-End & Interop (`spec_05`)
- [ ] **Sprint 15:** **2.5D Space & Camera Layer** (Perspective projection, Z-depth sorting, `WORLD/LOCAL` gizmos, Full-Bleed 2.5D Transform Touchpad ala `Open-Motion`).
- [ ] **Sprint 16:** **Vector Shapes, Bezier Pen Masking & Track Matte** (Rust `vector-geo` dengan `lyon`, trim-path, animated mask feather, Alpha/Luma Track Matte).
- [ ] **Sprint 17:** **Temporal Motion Blur** (adaptive shutter-angle samples per Tier) + **Tier-3 High-End Unlocks** (`RGBA16F` HDR, GLES 3.2 Compute / Vulkan backend, Optical Flow, GPU Particles, 4K60/10-bit, Force Override + Cross-Tier Graceful Degradation).
- [ ] **Sprint 18:** **AE `.ffx` RIFX Binary Parser** (`ae_match_name` + Mini AE Expression Evaluator `wiggle/time/loopOut/Slider` + 3rd-party plugin mapping `S_Shake`/`Deep Glow`) + **AM `.xml` Importer** + Final GPL v3 Audit → **Rilis `v1.0`**.
