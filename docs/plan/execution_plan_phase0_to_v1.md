# [SUPERSEDED — ARCHIVE] Master Execution Plan: Fase 0 → v1.0

> [!WARNING]
> **DOKUMEN ARSIP (SUPERSEDED):** Jangan gunakan dokumen ini sebagai acuan aktif atau estimasi kalender (estimasi minggu di bawah terlalu optimis untuk solo dev).
> Gunakan dokumen aktif berikut sebagai sumber kebenaran tunggal:
> - **Status & Tracker Aktif:** [`../MILESTONES.md`](../MILESTONES.md) (`docs/milestones.json`)
> - **Keputusan Arsitektur (ADR):** [`../DECISIONS.md`](../DECISIONS.md)
> - **Spec Teknis Detail:** [`plan_index.md`](plan_index.md) → `spec_01` s.d. `spec_05`

---

Dokumen awal (arsip):
- Arsitektur di **[master_architecture_blueprint.md](master_architecture_blueprint.md)**
- Peta kode acuan di **[reference_codebases.md](reference_codebases.md)**

```mermaid
flowchart LR
    P0["Fase 0: Pondasi Hybrid + CI (1-2 mgg)"] --> P1["Fase 1 (v0.1): Vertical Slice 3-in-1 (4-6 mgg)"]
    P1 --> P2["Fase 2 (v0.3): KineMaster NLE & Audio (4-5 mgg)"]
    P2 --> P3["Fase 3 (v0.5): Alight Motion Core & Shaders (5-7 mgg)"]
    P3 --> P4["Fase 4 (v0.7): CapCut Presets & Templates (3-4 mgg)"]
    P4 --> P5["Fase 5 (v1.0): AE 2.5D, Vector, Tier-3 & .ffx/.xml (4-6 mgg)"]
```

> [!IMPORTANT]
> **Aturan Eksekusi Solo Dev (AI-Assisted):**
> 1. Jangan pernah melompat ke fase berikutnya sebelum **Verification Gate** fase berjalan 100% hijau.
> 2. Semua logika baru (math, timeline, bezier, history, parser, render planner) **wajib punya `cargo test` di host Linux** sebelum menyentuh JNI/Android.
> 3. Setiap adaptasi shader/algoritma dari `Open-Motion` (GPL v3) atau utilitas `LibreCuts` (MIT) wajib dicatat di `THIRD_PARTY_NOTICES.md`.

---

## FASE 0 — Pondasi Monorepo Hybrid, C-ABI & CI Pipeline
**Target Durasi:** 1–2 Minggu | **Milestone:** *Hello GPU Frame dari Rust → C++ RenderHAL → Android SurfaceView (API 28+)*

### 0.1. Scaffolding Monorepo & Build System
- **Root:** `LICENSE` (GPL v3.0), `THIRD_PARTY_NOTICES.md`, `README.md`, `.gitignore`.
- **`engine-rs/` (Cargo Workspace):**
  - `crates/core-types`: `TimeUs(i64)`, `Rational { num: i64, den: i64 }`, `Mat4` (`glam`), `CapabilityFlags` (`#[repr(C)]`), `DeviceTier` (`Entry`, `MidRange`, `HighEnd`).
  - `crates/render-plan`: Definisi IR `RenderCommand` (`#[repr(C)]`: `Clear`, `BindFbo`, `DrawQuad`, `ApplyEffectPass`, `BlitToScreen`).
  - `crates/engine-ffi`: `cdylib`/`staticlib` mengekspor C-ABI minimal (`engine_create`, `engine_destroy`, `engine_set_capabilities`, `engine_plan_frame`, `engine_free_plan`) + `cbindgen.toml` untuk auto-generate `platform-hal/include/engine_ffi.h`.
- **`platform-hal/` (CMake C++20):**
  - `render_hal/gles3/`: `EglContext`, `Gles3Device`, `FboPool`, `ShaderProgram`, dan `Gles3Executor` (membaca flat array `RenderCommand` dari Rust dan mengeksekusinya di OpenGL ES 3.0).
- **`android/` (Gradle Kotlin + Jetpack Compose, `minSdk = 28`, `targetSdk = 35`):**
  - `core-bridge/`: Integrasi Gradle `cargo-ndk` (`-t arm64-v8a -t armeabi-v7a -p 28`) + CMake + JNI `EngineSession`.
  - `DeviceCapabilityProbe.kt` + C++ probe: deteksi RAM (`ActivityManager`), versi GLES (`glGetString`), `EXT_color_buffer_float`, `GL_MAX_TEXTURE_SIZE`, dan `MediaCodecList` `maxSupportedInstances` → bangun `CapabilityFlags` → kirim ke Rust Core.
  - `app/`: Layar tes tunggal berisi `SurfaceView` + overlay debug bar menampilkan `DeviceTier`, FPS render, dan tombol ganti warna/animasi test quad dari Rust.

### 0.2. Kontrak C-ABI Inti (Terkunci di Fase 0)
```c
// Auto-generated oleh cbindgen dari engine-rs/crates/engine-ffi
typedef struct {
    uint8_t  tier;                 // 1 = Entry, 2 = MidRange, 3 = HighEnd
    uint8_t  gles_major;           // 3
    uint8_t  gles_minor;           // 0, 1, 2
    uint8_t  has_vulkan_1_1;       // 0/1 (verified non-blacklisted)
    uint8_t  has_fp16_fbo;         // EXT_color_buffer_float
    uint8_t  has_compute_shader;   // GLES 3.1+ / Vulkan
    uint16_t max_texture_size;     // e.g. 4096, 8192, 16384
    uint16_t max_hw_decoders;      // hasil probe MediaCodec
    uint32_t total_ram_mb;
    uint8_t  force_unlock_override;// dari Advanced Settings
} CapabilityFlags;
```

### 0.3. GitHub Actions CI
- `.github/workflows/rust-core-ci.yml`: `cargo fmt --check`, `cargo clippy -- -D warnings`, `cargo test --workspace`, dan validasi `cbindgen` up-to-date (<1 menit di Ubuntu).
- `.github/workflows/hal-ci.yml`: Compile C++20 host unit test dengan `-fsanitize=address,undefined`.
- `.github/workflows/android-build.yml`: Install Android NDK + `cargo-ndk` + `Swatinem/rust-cache` → build Debug APK `arm64-v8a` & upload artifact.

### Verification Gate Fase 0
- [ ] `cargo test` & `clippy` hijau di GitHub Actions.
- [ ] APK Debug ter-install & jalan di perangkat/emulator **Android 9 (API 28)** tanpa crash.
- [ ] `SurfaceView` merender animasi quad 60fps yang dihitung oleh **Rust `render-plan`** dan digambar oleh **C++ `Gles3Executor`**.
- [ ] Rotate layar / minimize / resume app 20x berturut-turut: **0 memory leak & 0 EGL crash**.
- [ ] Debug HUD menampilkan hasil `DeviceCapabilityProbe` akurat (`Tier 1/2/3`, RAM, GLES version, `max_hw_decoders`).

---

## FASE 1 — MVP v0.1: "Vertical Slice Hybrid" (Jiwa 3-in-1 Berjalan End-to-End)
**Target Durasi:** 4–6 Minggu | **Milestone:** *Edit video nyata (trim/split/audio + keyframe Bezier + 10 efek GPU) dan Export MP4 WYSIWYG di HP*

### 1.1. Rust Core (`engine-rs/`)
- **`crates/scene-model`:**
  - `Project`, `AssetRegistry`, `Composition` (dengan `magnetic_primary_track: bool`), `Layer` (`Video`, `Image`, `Text`, `Audio`, `Solid`).
  - `TransformComponent` memakai `glam::Mat4` + dukungan **Separated Dimensions** (`PositionVec3` vs `PositionX/Y/Z` terpisah).
  - `AnimatableProperty<T>` dengan field `ae_match_name: Option<String>` dan `expression: Option<String>` (siap sejak hari 1).
- **`crates/animation`:**
  - Solver **Cubic Bezier** (Newton-Raphson / bisect presisi tinggi) + konverter **AE Temporal Ease (`speed`, `influence`) ↔ Bezier** + `SpatialTangent` opsional pada `Position`.
  - Unit test akurasi interpolasi di batas ujung, hold keyframe, dan kurva overshoot (`y < 0` atau `y > 1`).
- **`crates/history`:**
  - Command pattern Undo/Redo (`AddLayer`, `SplitLayer`, `TrimLayer`, `SetKeyframe`, `AddEffect`, `ReorderLayer`, `ToggleMagneticRipple`) dengan transaction batching saat drag slider.
- **`crates/effect-registry`:**
  - Registry dengan `effect_id` + `ae_match_name` + schema parameter terketik (`Float`, `Vec2`, `Color`, `Bool`, `Enum`).
  - **10 Shader Efek GPU Inti:**
    1. `Brightness / Contrast / Saturation` (`ADBE Brightness & Contrast 2`)
    2. `Gaussian Blur` (2-pass separable H+V, `ADBE Gaussian Blur 2`)
    3. `Glow` (`ADBE Glo2`)
    4. `Chroma Key` (`ADBE Keylight` / `ColorKey`)
    5. `Motion Tile / Mirror` (`ADBE Motion Tile`)
    6. `Vignette`
    7. `Chromatic Aberration / RGB Split`
    8. `Transform Shake / Displace`
    9. `Sharpen` (`ADBE Sharpen`)
    10. `Color LUT / Exposure` (`ADBE Exposure2`)
- **`crates/audio-dsp`:**
  - Lock-free ring buffer / deterministic mixer multi-track (volume, mute, trim in/out, resampler linear/sinc) yang bisa ditarik per-buffer (`render_pcm(time_us, frames, out_ptr)`).
- **`crates/render-plan`:**
  - Layer culling (`[in_point, out_point]`), transform matrix hierarchy, ping-pong FBO assignment untuk effect stack, dan output `RenderCommand` buffer.

### 1.2. Thin C++20 Platform HAL (`platform-hal/`)
- **`media_hal/`:**
  - Prebuilt FFmpeg binaries (cached di GitHub Releases) untuk demuxing MP4/MKV/MOV/MP3/WAV/AAC + muxing MP4 output.
  - Android **`AMediaCodec` Zero-Copy Video Decoder** → `SurfaceTexture` (`GL_TEXTURE_EXTERNAL_OES`) dengan konversi warna YUV→RGBA langsung di shader `Gles3Executor`.
  - Android **`AMediaCodec` Hardware Video Encoder** (`H.264` / `HEVC`) menerima input langsung dari EGL `Surface` yang sama dengan preview (**100% WYSIWYG**), dengan fallback otomatis ke FFmpeg software `libx264` jika hardware encoder gagal.
- **`audio_hal/`:**
  - **Google Oboe (AAudio API 28+)** stream output sebagai **Master Clock** saat playback, memanggil `rust_audio_render_pcm()` di real-time audio callback.

### 1.3. Android UI (`android/`)
- **`feature-editor`:**
  - `ViewportCanvas`: `SurfaceView` + touch gizmo dasar (drag, pinch scale, 2-finger rotate, snap-to-center guides).
  - `UnifiedTimeline`: Compose Canvas 60fps — sticky time ruler, multi-track horizontal, trim handle kiri/kanan, tombol **Split**, tombol **Toggle Magnetic Mode**, tombol **Undo/Redo**, playhead scrubbing.
  - `QuickInspector` (Progressive Depth v1): Transform numeric + tombol diamond **Add/Remove Keyframe** + pemilihan preset kurva easing dasar + **Effect Stack** 10 shader inti.
- **`feature-export`:**
  - Foreground `ExportService` (mengacu pola `LibreCuts/ExportService.kt`): pilih resolusi (720p/1080p), FPS (30/60), bitrate, notifikasi progress bar, dan tombol cancel aman.

### Referensi Kode Fase 1
- Cek `Open-Motion` (`AnimationEngine` L10303, `Renderer` L14345 untuk ping-pong FBO & shader inti).
- Cek `LibreCuts` (`ExportService.kt`, `TrackTrimView.kt`, `TimeRulerView.kt`, `FFmpegRenderEngine.kt` untuk pola fallback encoder).

### Verification Gate Fase 1 (v0.1)
- [ ] Bisa import 2 video + 1 gambar + 1 musik lokal, trim/split (mode Magnetic ON & OFF), tambah keyframe posisi/scale pakai kurva Bezier, tumpuk 3 efek GPU, lalu export ke MP4.
- [ ] **Tes WYSIWYG:** Frame preview di `t = 2.5s` identik secara visual dengan frame `t = 2.5s` pada hasil export MP4.
- [ ] Audio dan video tetap sinkron (`drift < 30ms`) pada klip berdurasi 3 menit.
- [ ] `cargo test` mencakup seluruh solver Bezier, Undo/Redo, dan `RenderPlan` determinism.

---

## FASE 2 — v0.3: Porsi KineMaster (NLE Video Panjang, Audio Studio & Text Pro)
**Target Durasi:** 4–5 Minggu | **Milestone:** *Daily-driver NLE stabil untuk video 10–30 menit & multi-track audio serius*

### 2.1. Stabilitas Video Panjang & Decoder Pool
- **`platform-hal/media_hal`:**
  - **Active Window Decoder Pool (LRU):** Batasi jumlah instance `AMediaCodec` aktif sesuai `CapabilityFlags.max_hw_decoders` (misal max 3 di Tier 1, 6 di Tier 2, 8+ di Tier 3). Klip dalam jendela `±2 detik` pre-warm; klip di luar jendela otomatis di-release tanpa stutter.
  - **FFmpeg Software Fallback Decoder:** Jika `AMediaCodec` melempar `ERROR_INSUFFICIENT_RESOURCES` atau format tak didukung hardware (misal ProRes/GIF/VP9 lawas), seamless fallback ke FFmpeg decoder.
- **Smart Proxy Service (`feature-editor` + `media_hal`):**
  - Background worker membuat proxy 540p all-intra (keyframe tiap frame) untuk video 4K/high-bitrate atau klip yang di-**Reverse** (mengacu pola `LibreCuts/ProxyGenerationService.kt`). Preview pakai proxy, export otomatis switch ke file original!

### 2.2. Audio Studio Pro (`crates/audio-dsp` + `audio_hal`)
- Multi-track audio tanpa batas (BGM, SFX, Voiceover) dengan:
  - **Volume Envelope** (keyframe volume mulus langsung di track audio).
  - **Fade In / Fade Out**, **Audio Ducking** otomatis (turunkan BGM saat track voiceover aktif).
  - **Voiceover Recorder** (via Oboe input stream).
  - **Peak Waveform Cache & Auto Beat Marker** (mengacu `LibreCuts/AudioWaveformExtractor.kt` & `AudioAnalyzer.kt`, ditulis deterministik di Rust `audio-dsp`).
  - **Audio-Only Export (`.mp3` / `.m4a`)** & **Extract Audio dari Video**.

### 2.3. Text Engine Pro & Subtitles (`platform-hal/text_hal` + `crates/project-io`)
- **FreeType + HarfBuzz GPU Text Renderer:** Render teks langsung ke tekstur GPU (support font lokal `.ttf`/`.otf`, multi-line align, letter/line spacing, stroke/outline, drop shadow, gradient fill, emoji & aksara non-Latin rapi — jauh lebih tajam & cepat daripada `drawtext` FFmpeg).
- **Subtitle `.srt` Importer** (mengacu `LibreCuts/SubtitleParser.kt`) → otomatis membuat track text layer yang bisa diedit/dianimasikan penuh.

### 2.4. Native Project Persistence & Bundle (`crates/project-io`)
- Format proyek native **`.omx` / `.proj` (JSON/MessagePack via `serde`)** + **Project Bundle (`.zip`)** yang membungkus semua media + font dengan verifikasi checksum agar bisa dipindah antar HP tanpa *missing media*.
- **Auto-Save & Crash Recovery** (simpan delta history tiap 10 detik).
- **Local Media Picker & Font Manager** (mengacu `LibreCuts/MediaPickerBottomSheet.kt` & `FontManager.kt`).

### Verification Gate Fase 2 (v0.3)
- [ ] **Stress Test KineMaster:** Project durasi **15 menit** berisi **40 klip video** + **4 track audio** + **SRT subtitle** bisa di-scrub lancar & di-export penuh sampai 100% di HP **Tier 1 (Android 9, RAM 4GB)** tanpa OOM / `MediaCodec` crash.
- [ ] Save project → close app → reopen project → 100% state (keyframe, audio envelope, font, efek) kembali identik.

---

## FASE 3 — v0.5: Porsi Alight Motion Core (Deep Motion & Shader Powerhouse)
**Target Durasi:** 5–7 Minggu | **Milestone:** *Editor motion graphics mobile kelas berat dengan Graph Editor, Pre-comp, Parenting, & 60–100+ Shader GPU*

### 3.1. Full Bezier Graph Editor & Keyframe Pro
- **Rust `crates/animation`:**
  - Evaluasi **Value Graph** & **Speed Graph** (turunan pertama `dv/dt` dihitung analitik/numerik akurat).
  - **Easing Preset Library** + Copy/Paste Curve antar pasangan keyframe + Multi-select keyframe (nudge frame, scale timing/stretch, duplicate, reverse keyframes).
- **Android `feature-motion`:**
  - Layar penuh **Interactive Bezier Graph Editor** (handle drag mulus 60/120Hz, overshoot visual bounds, stacked keyframes per frame ala `Open-Motion`).

### 3.2. Compositing Pro (`crates/scene-model` + `crates/render-plan`)
- **Pre-Composition (Group / Nesting):** Pilih beberapa layer → *Pre-compose* → jadi `LayerType::Precomp` yang merujuk ke `Composition` anak, lengkap dengan **Breadcrumb Navigation** (`Main > Group 1 > Text`) dan dukungan **Retiming** pada Precomp.
- **Parenting & Null Object:** Hirarki parent-child tak terbatas (`world_mat = parent_world_mat * local_mat`) dengan deteksi siklus otomatis di Rust.
- **Adjustment Layer:** Render semua layer di bawahnya ke intermediate FBO, jalankan Effect Stack milik Adjustment Layer, lalu lanjutkan compositing layer di atasnya.
- **Blend Modes Lengkap (GLSL):** Normal, Multiply, Screen, Overlay, Darken, Lighten, Color Dodge, Color Burn, Hard Light, Soft Light, Difference, Exclusion, Add (Linear Dodge), Subtract.

### 3.3. Katalog Efek GPU (60–100+ Shaders) & Optimasi Render
- Adaptasi bertahap (dengan atribusi GPL v3 eksplisit) dari katalog **`Open-Motion`** (`OMSEffectsPanel239` & `Renderer`) menjadi file `.frag` modular & teruji di `engine-rs/shaders/`:
  - **Distortion / Warp:** Oscillate, Swing, Turbulent Displace, Wave Warp, Pinch/Bulge, Swirl, Tiles (Mirror/Offset), Fractal Warp, Bend Warp, Polar Coordinates.
  - **Blur:** Directional Blur, Radial/Spin Blur, Zoom Blur, Lens Blur, Box/Gaussian Blur.
  - **Color & Light:** Hue/Saturation, Curves, Exposure/Gamma, Tint, Threshold, Posterize, Rays / Light Sweep, Deep Glow (multi-pass exponential), Vignette, Halftone.
  - **Procedural / Matte:** Stripes, Grid, Block Noise, Luma Key, Wipe (Linear/Radial/Jaws), Repeat & Echo.
- **FBO Static Layer Cache & Adaptive Preview Scale:**
  - Rust `render-plan` menghitung `u64` content hash tiap layer di `timeUs` (aset + transform + nilai properti ter-evaluasi + efek). Jika hash sama dengan frame sebelumnya, kirim `ReuseCachedFbo` → **0 shader pass!**
  - Jika frame time melampaui budget (`>16.6ms` untuk 60fps), `RenderHAL` otomatis menurunkan backing scale preview (`100% → 75% → 50%`) saat playback/scrubbing, dan kembali `100%` saat pause/export.

### Verification Gate Fase 3 (v0.5)
- [ ] Project AM-style dengan **30+ layer bertumpuk**, nested Pre-comp 3 level, Null Object parenting, Adjustment Layer + 5 shader efek, berjalan **>=30–60fps** saat preview di HP Tier 2 (dengan Static Cache & Adaptive Preview aktif).
- [ ] Headless GL pixel regression test untuk seluruh 60+ shader (output warna & alpha diverifikasi tidak menghasilkan `NaN`/artifact hitam).

---

## FASE 4 — v0.7: Porsi CapCut (Kecepatan 1-Klik, Transitions & Templates)
**Target Durasi:** 3–4 Minggu | **Milestone:** *Workflow editing cepat ala CapCut yang 100% non-destruktif dan bisa diedit mendalam di Graph Editor*

### 4.1. 1-Tap Preset & Macro Engine (`crates/project-io` + `feature-presets`)
- **Non-Destructive Preset Injection:** Setiap preset CapCut-style (Animasi *In / Out / Combo*, *Text Kinetic Animation*, *Camera Shake Pack*, *Color Grade Pack*) adalah paket JSON deklaratif yang menyuntikkan keyframe relatif (`0.0..1.0` durasi klip) & `EffectInstance` asli ke layer.
- Karena hasil suntikannya adalah data engine asli, user bisa **1-tap pakai preset** lalu langsung buka **Bezier Graph Editor** untuk mengoprek detailnya!

### 4.2. Dual-Input GPU Transitions
- Transisi antar 2 klip bersebelahan di track yang sama (*Crossfade, Whip Pan/Slide Blur, Zoom In/Out, Glitch, Light Leak, Radial Wipe, Spin, Burn*) dieksekusi oleh shader dual-input (`uTexFrom`, `uTexTo`, `uProgress`) dengan kurva easing yang bisa diedit.

### 4.3. Template Mode (Replaceable Media Slots)
- Mengacu ide sukses `Open-Motion` (`Template Editor media slots`):
  - Creator dapat menandai `AssetId` tertentu sebagai `TemplateSlot` (misal *"Foto 1"*, *"Foto 2"*, *"Musik"*).
  - User yang membuka template cukup men-tap slot → pilih foto/video dari galeri → **semua klip & Pre-comp yang merujuk ke slot tersebut otomatis terganti** dengan timing, crop, efek, dan keyframe tetap 100% utuh!

### 4.4. Time Remapping & Speed Curve Presets
- Evaluasi kurva waktu non-linear (`AnimatableProperty<TimeRemap>`) di `crates/animation` + preset kurva cepat ala CapCut (*Montage, Hero, Bullet, Jump Cut, Flash In/Out*) lengkap dengan pitch-preserving audio stretch atau auto-mute opsional.

### Verification Gate Fase 4 (v0.7)
- [ ] User bisa membuat edit lengkap berdurasi 30 detik (potong sesuai beat + 5 transisi GPU + animasi teks 1-tap + speed ramp) dalam **< 2 menit** tanpa menyentuh Graph Editor manual, lalu tetap bisa mengedit kurva keyframe-nya secara manual jika mau.
- [ ] Template dengan 15 klip & 3 media slot berhasil diganti medianya dalam 3 tap + Undo/Redo 100% konsisten.

---

## FASE 5 — v1.0: AE 2D+2.5D Endgame, Tier-3 High-End Unlocks & Interop (`.ffx` + `.xml`)
**Target Durasi:** 4–6 Minggu | **Milestone:** *Rilis v1.0 — AE Mobile 2D+2.5D sejati dengan Auto-Unlock Flagship & kompatibilitas preset komunitas*

### 5.1. 2.5D Space, Camera Layer & Full-Bleed Touchpad
- **`LayerType::Camera25D`:** FOV, Position X/Y/Z, Point of Interest / Rotation X/Y/Z, Depth-of-Field blur opsional (Tier 2/3).
- Z-depth sorting untuk semua layer dengan `is_3d_layer = true` + dukungan `WORLD / LOCAL` axis space.
- **Full-Bleed 2.5D Transform Touchpad** (mengacu ergonomi `Open-Motion` `UIController` L22226): area drag jempol luas tanpa menghalangi preview, pill X/Y/Z axis lock independen, & toggle Curve Editor cepat.

### 5.2. Vector Shapes, Bezier Pen Tool, Masking & Track Matte
- **`crates/vector-geo` (pakai crate Rust `lyon`):**
  - Bentuk parametrik (Rectangle, Rounded Rect, Ellipse, Star, Polygon) + **Freehand Bezier Vector Path** (anchor, handle in/out, open/closed path, fill/stroke/dash/trim-path animation!).
  - **Bezier Masking (Pen Tool)** pada layer video/gambar/precomp (mode *Add, Subtract, Intersect*, Invert, Animated Path & Feather).
  - **Track Matte:** *Alpha Matte, Alpha Inverted, Luma Matte, Luma Inverted* antar layer bertetangga.

### 5.3. Motion Blur (Shutter Angle) & Tier 3 High-End Unlocks
- **Temporal Motion Blur:** Multi-sample accumulation pada layer bergerak & kamera (`Shutter Angle 0°–360°`, `Shutter Phase`). Jumlah sample otomatis mengikuti `DeviceCapabilityProbe` (**4–8x di Tier 1**, **8–16x di Tier 2**, **16–32x di Tier 3**).
- **Tier 3 (Flagship) Auto-Unlock Modules:**
  - **16-bit Float HDR Pipeline (`RGBA16F`):** Glow & color grading bebas color banding.
  - **GLES 3.2 Compute Shader / Vulkan Backend (`platform-hal/render_hal/vulkan`):**
    - **Optical Flow / Frame Interpolation (Twixtor-style)** untuk slow-motion ultra mulus.
    - **GPU Particle System** (sparks, rain, snow, embers).
  - **Multi-Stream 4K 60fps** & **HEVC 10-bit Export**.
  - **Advanced Settings:** Toggle *Force Unlock Override* (dengan peringatan) + **Graceful Degradation** teruji saat proyek Tier 3 dibuka di HP Tier 1.

### 5.4. Ecosystem Interop: AE `.ffx` & AM `.xml` Importers (`crates/project-io`)
- **AE `.ffx` RIFX Binary Parser (`ae_ffx/`):**
  - Parse chunk RIFX/IFF (`Egg!`, `LIST`, `tdgp`, `tdbs`, `ldat`, `cdat`, `utf8`) secara aman di Rust.
  - Direct map ke Canonical AE-Superset Model lewat `ae_match_name` registry (`Transform`, `Separated Dimensions`, `Temporal Speed/Influence`, `Spatial Tangents`, Built-in AE Effects, Expression Controls `Slider/Checkbox/Angle/Color`).
  - **Mini AE Expression Evaluator di Rust:** Evaluasi aman untuk `wiggle()`, `time`, `loopOut()`, `linear()/ease()`, `clamp()`, dan referensi `effect("Slider Control")("Slider")`.
  - **3rd-Party Plugin Mapping Table:** Terjemahkan preset populer (`S_Shake`, `S_BlurMoCurves`, `S_Glow`, `Deep Glow`, `Twixtor`) ke shader padanan open-source kita + *safe disabled placeholder* untuk plugin tak dikenal.
- **AM `.xml` Project/Preset Importer (`am_xml/`):**
  - Mengacu struktur mapping `Open-Motion` (`XMLBridge` L31672 & `AMNativeSceneImporter` L31754), upcast langsung ke Canonical Model kita.

### Verification Gate Fase 5 (v1.0 Release)
- [ ] **Tes AE `.ffx`:** 10 preset `.ffx` komunitas (shake, zoom blur, text bounce, color grade, wiggle expression) berhasil di-import tanpa crash; efek built-in & padanan aktif, efek tak dikenal muncul sebagai placeholder rapi.
- [ ] **Tes AM `.xml`:** Proyek XML Alight Motion (termasuk nested group, parenting, dan efek umum) berhasil di-import dan di-render akurat.
- [ ] **Tes Cross-Tier:** Proyek Tier 3 (16-bit HDR + 24x Motion Blur + 4K) dibuka di HP Tier 1 Android 9 → terbuka tanpa crash dengan *graceful degradation* otomatis.
- [ ] Seluruh dokumentasi atribusi (`LICENSE` GPL v3.0 + `THIRD_PARTY_NOTICES.md`) terverifikasi bersih sebelum rilis publik pertama.

---

## Ringkasan Timeline & Deliverable

| Fase | Versi | Estimasi | Fokus Utama |
| :--- | :--- | :--- | :--- |
| **Fase 0** | `v0.0-alpha` | 1–2 Minggu | Monorepo Hybrid (Rust + `cbindgen` + C++20 GLES3 + Compose), `DeviceCapabilityProbe`, CI |
| **Fase 1** | `v0.1` | 4–6 Minggu | Vertical Slice 3-in-1 (Scene Graph, Bezier, 10 Shaders, MediaCodec/Oboe, WYSIWYG Export) |
| **Fase 2** | `v0.3` | 4–5 Minggu | KineMaster NLE Backbone (Decoder Pool, Proxy, Audio Studio, FreeType/HarfBuzz Text, `.bundle`) |
| **Fase 3** | `v0.5` | 5–7 Minggu | Alight Motion Core (Graph Editor, Pre-comp, Parenting/Null, Adjustment, Blend, 60–100+ Shaders, FBO Cache) |
| **Fase 4** | `v0.7` | 3–4 Minggu | CapCut Layer (1-Tap Presets, Dual-Input Transitions, Replaceable Template Slots, Speed Curves) |
| **Fase 5** | `v1.0` | 4–6 Minggu | AE 2.5D Camera/Touchpad, Vector/Mask/Matte, Motion Blur, Tier-3 High-End Unlocks, **`.ffx` & `.xml` Importers** |
| **Total** | **`v1.0`** | **~21–30 Minggu** | *(Dengan rilis usable bertahap sejak minggu ke-6!)* |
