# AetherFX Master Plan Index & Compact-Proof Resume Protocol

> [!IMPORTANT]
> **Protokol Wajib Setelah `/compact` atau Sesi Baru:**
> 1. Jalankan `python3 scripts/milestone.py status` (atau baca **[`../MILESTONES.md`](../MILESTONES.md)**) — **`docs/milestones.json` adalah satu-satunya tracker status proyek.**
> 2. Baca **[`../DECISIONS.md`](../DECISIONS.md)** (ADR-001 s.d. ADR-011) agar seluruh kontrak kunci tidak dilanggar.
> 3. Baca **HANYA 1 file Spec** yang sesuai dengan Sprint aktif (hemat context window).
> 4. Cek **[`reference_codebases.md`](reference_codebases.md)** bila sprint perlu acuan UX/arsitektur dari `LibreCuts` atau `Open-Motion` (ingat **ADR-002: dilarang copy GLSL dari Open-Motion!**).
> 5. Setelah selesai task/sprint, update status lewat `python3 scripts/milestone.py set <SXX> done --note "..."`.

---

## 1. Invarians Arsitektur (TIDAK BOLEH DILANGGAR DI SPRINT MANA PUN)

1. **Min SDK = 28 (Android 9+)**, **Target SDK = 35 (Android 15)** — Primary Reference Device: **ASUS ZenFone Max Pro M1 (Android 9)**. Semua native `.so` wajib 16 KB page-aligned (`-Wl,-z,max-page-size=16384`).
2. **Hybrid Split Ketat:**
   - `engine-rs/` (**Pure Rust**): **0** dependensi Android/JNI/OpenGL. Semua logic, math, timeline, history, DSP, dan parser wajib lulus `cargo test` di host Linux.
   - `platform-hal/` (**Thin C++20**): **Hanya** eksekusi hardware (`RenderHAL`, `MediaHAL`, `AudioHAL`, `TextHAL`). Tidak menyimpan state bisnis/project.
   - `android/` (**Kotlin + Jetpack Compose**): UI & lifecycle; membaca state & mengirim command ke Rust lewat **Mozilla UniFFI** (mulai S03), sementara hot-path 60fps/48kHz memakai **C-ABI `cbindgen`** (wajib lolos `diff -u` di CI).
3. **Lock-Free Real-Time Audio & Render (`ADR-003`):** Mutasi UI menghasilkan **`Arc<ProjectSnapshot>`** immutable (`arc-swap`); Render Thread & Oboe Audio Thread hanya melakukan lock-free `load()`.
4. **100% WYSIWYG & Clean-Room Shaders (`ADR-002`, `ADR-004`):** Preview & Export memakai `RenderPlan` + `RenderHAL` yang sama persis. Seluruh GLSL shader **100% ditulis clean-room** (tidak pernah copy dari Open-Motion), memakai Typed Resource Handle (`ResourceKind`) dan Premultiplied Alpha.
5. **Canonical File Formats (`ADR-005`):** `.aefx` (project), `.aefxpkg` (ZIP bundle), `.aefxpreset` (preset/template).
6. **Cross-Tier Safe:** Project dari HP Tier 3 wajib tetap terbuka di HP Tier 1 (ASUS Max Pro M1, Android 9) dengan *graceful degradation* tanpa crash.

---

## 2. Peta Dokumen Planning Modular

| Dokumen | Cakupan | Kapan Dibaca |
| :--- | :--- | :--- |
| **[`../MILESTONES.md`](../MILESTONES.md)** | **Single Source of Truth** status 6 Milestone (M0–M5), 18 Sprint, & Verification Gates | Selalu cek pertama |
| **[`../DECISIONS.md`](../DECISIONS.md)** | Architecture Decision Records (ADR-001 s.d. ADR-009) | Sebelum ubah kontrak arsitektur |
| **[`master_architecture_blueprint.md`](master_architecture_blueprint.md)** | Diagram 4-layer, UX 3-in-1, Device Tiering | Review gambaran besar |
| **[`reference_codebases.md`](reference_codebases.md)** | Pin commit SHA & peta acuan `LibreCuts` & `Open-Motion` (clean-room rules) | Saat butuh acuan UX / service |
| **[`spec_01_foundation_abi_hal.md`](spec_01_foundation_abi_hal.md)** | **M0 (S01–S02):** Monorepo, C-ABI `cbindgen`, Typed Handle, GLES3 HAL, `DeviceCapabilityProbe`, Android 15 compliance | Fase 0 / Pondasi |
| **[`spec_02_scene_graph_animation.md`](spec_02_scene_graph_animation.md)** | **M1 Core (S03–S05):** `arc-swap` Snapshot, UniFFI UI API, Scene Graph AE-Superset, Bezier/AE Ease, Undo/Redo, 10 Clean-Room Shaders | Fase 1 Core |
| **[`spec_03_media_audio_export.md`](spec_03_media_audio_export.md)** | **M1–M2 NLE (S06–S09):** MediaCodec Zero-Copy, HDR Tone-Map, LRU Decoder Pool, Oboe Lock-Free Audio, FreeType/HarfBuzz Text, `.aefx`/`.aefxpkg` | Fase 1–2 NLE |
| **[`spec_04_motion_compositing_presets.md`](spec_04_motion_compositing_presets.md)** | **M3–M4 AM + CapCut (S10–S14):** Graph Editor, **Text Animator (Range Selector)**, Precomp/Parenting/Adjustment/Blend, 60+ Clean-Room Shaders + Mesa `llvmpipe` CI, FBO Cache, `.aefxpreset`, Transitions, Templates, `signalsmith-stretch` | Fase 3–4 AM & CapCut |
| **[`spec_05_ae_25d_vector_tier3_interop.md`](spec_05_ae_25d_vector_tier3_interop.md)** | **M5 Endgame (S15–S18):** 2.5D Camera & Touchpad, Vector/Mask/Track Matte + **Shape Repeater** (`lyon`), Motion Blur, Tier-3 HDR/Compute/Vulkan, **Best-Effort AE `.ffx` & AM `.xml` Importers** | Fase 5 Endgame |
