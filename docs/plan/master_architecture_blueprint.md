# Master Architecture Blueprint & Roadmap
## Open-Source 3-in-1 Video Editor & Motion Graphics Studio (CapCut + KineMaster + AM/AE 2D+2.5D)

> [!IMPORTANT]
> **Prinsip Utama Arsitektur:** Jangan bangun 3 aplikasi berbeda dalam 1 APK. Bangun **1 Unified Scene Graph + 1 GPU Render Engine kelas After Effects (2D + 2.5D)**, lalu hadirkan **KineMaster** sebagai *NLE Multi-Track & Audio Backbone*, **Alight Motion** sebagai *Deep Motion Inspector*, dan **CapCut** sebagai *Magnetic Mode + 1-Tap Preset/Template Layer* di atas engine yang sama.

---

## 1. Ringkasan Keputusan Arsitektur (Locked)

| Dimensi | Keputusan Final | Alasan Teknis |
| :--- | :--- | :--- |
| **Target Platform** | Android-first (**Min SDK 28 / Android 9+**), Core Engine cross-platform ready | API 28+ menjamin `AMediaCodec`, `AHardwareBuffer`, OpenGL ES 3.0, dan `AAudio/Oboe` stabil; **Rust Core (`cargo-ndk -p 28`)** 100% aman di Android 9+ dan siap di-port ke Desktop/iOS/WASM |
| **Strategi Codebase** | **Clean Start** (repo baru dari nol) | Menghindari tech debt God Activity 9k baris (LibreCuts) dan 66k baris single-file `index.html` (Open-Motion) |
| **Lisensi** | **GNU GPL v3.0** | 100% gratis & open-source selamanya; legal mengadaptasi shader/algoritma dari `Open-Motion` (dengan atribusi penuh) & memakai `FFmpeg` GPL |
| **Core Engine (Hybrid)** | **Rust Core** (Cargo workspace) + **Thin C++20 Platform HAL** (CMake + `cbindgen` C-ABI) | **Best of both worlds buat app berat sekelas AE:** seluruh otak kompleks (Scene Graph, Timeline, Bezier, Render Planner, Undo-Redo, Audio DSP, Serializer) 100% memory-safe & bebas data race di **Rust**; hardware glue (`RenderHAL`, `AMediaCodec`, `FFmpeg`, `Oboe`) tetap tipis & direct di **C++20** tanpa FFI friction |
| **Graphics Backend** | **`RenderHAL` (C++) → OpenGL ES 3.0** (base) + **GLES 3.2 / Vulkan** (Tier High-End) | Rust Render Planner menyusun *flat `RenderCommand` list* (data-oriented, zero GL call di Rust); C++ `RenderHAL` mengeksekusinya di GLES 3.0 (Android 9+) atau GLES 3.2/Vulkan (Tier 3) |
| **Hardware Tiering** | **`DeviceCapabilityProbe` (Auto Tier 1 / 2 / 3 + Override)** | Fitur berat (Optical Flow, 16-bit HDR, 4K60, GPU Particles, 3D Lighting) otomatis muncul hanya di HP yang mampu, tanpa mengorbankan stabilitas HP Android 9 |
| **Media & Audio** | **`AMediaCodec`** (zero-copy HW decode/encode) + **`FFmpeg`** (demux/mux/fallback) + **Google Oboe** | Video panjang hemat RAM/baterai, codec lengkap (MKV/HEVC/VP9/GIF), Oboe (C++) menarik buffer audio langsung dari **Rust Audio DSP** |
| **UI Layer (Android)** | **Kotlin + Jetpack Compose** + Custom Canvas / `SurfaceView` | Reaktif, modular, mudah di-maintain dibanding XML Views; gesture timeline & graph editor tetap native 60/120Hz |
| **UX Model** | **Unified Timeline + Progressive Depth** + Toggle **Magnetic Mode** | Layar utama bersih ala CapCut/KM; tap layer/Motion buka penuh ala AM/AE tanpa memecah mental model user |
| **Fokus Endgame (v1)** | **2D + 2.5D Motion Graphics & NLE Pro** | Fokus jadi pengganti sempurna CapCut+KM+AM (2.5D camera, pre-comp, parenting, vector/mask, motion blur, time remap); 3D Lighting, Expressions & AI disiapkan slot-nya untuk v2+ |
| **Workflow & CI** | **Solo Dev (AI-assisted)** + Android Studio PC + **GitHub Actions CI** | `cargo test` untuk Rust Core jalan hitungan detik di Linux CI; `cargo-ndk` + CMake + Gradle build APK otomatis di GitHub Actions |

---

## 2. Arsitektur Sistem Tingkat Tinggi

Seluruh aplikasi dibagi menjadi **4 lapisan terisolasi dengan batas kontrak yang tegas**. Seluruh otak aplikasi berada di **Rust Core Engine** (zero dependensi Android, 100% memory-safe & bisa langsung `cargo test` di Linux/macOS/Windows), sedangkan **Thin C++20 HAL** hanya mengurus eksekusi hardware (GPU, MediaCodec/FFmpeg, Oboe) lewat kontrak **C-ABI yang digenerate otomatis oleh `cbindgen`**.

```mermaid
flowchart TD
    subgraph UI["Android UI Layer (Kotlin + Jetpack Compose)"]
        TIMELINE["Unified Timeline Canvas (Magnetic / Free Mode)"]
        VIEWPORT["Preview Viewport (SurfaceView + Touch Gizmos)"]
        INSPECTOR["Progressive Inspector (Quick Tools / AM FX / Bezier Graph / 2.5D Touchpad)"]
        PRESET["Preset & Template Browser (CapCut-style 1-Tap & Replaceable Slots)"]
        STORE["State & Command Bus (MVI / Undo-Redo Bridge)"]
    end

    subgraph BRIDGE["JNI + C-ABI Boundary (Thin C++20 + cbindgen)"]
        JNI["EngineSession JNI (Opaque Handles + Flat Command Buffers)"]
    end

    subgraph CORE["Cross-Platform Core Engine (Pure Rust — Memory & Thread Safe)"]
        MODEL["Scene Graph & Document Model (Project -> Comp -> Layer Tree -> Property)"]
        ANIM["Animation & Keyframe Evaluator (Cubic Bezier / Hold / Speed Graph)"]
        PLANNER["Compositor & Render Graph Planner (Dirty Hash + FBO Cache Plan + Motion Blur)"]
        FX["Effect & Shader Registry (Shader Metadata + Parameter Schema + Blend/Matte)"]
        VEC["Vector Bezier Path & Tessellator (lyon / Mask Geometry)"]
        AUDIO["Pure Audio DSP & Mixer Graph (Multi-track Mix, Envelopes, Ducking, Peaks)"]
        CMD["Transaction & History Manager (Immutable/Delta Undo-Redo)"]
        IO["Serializer & Importers (serde Native Bundle + Template Slots + AM XML Adapter)"]
    end

    subgraph HAL["Thin C++20 Platform & Hardware HAL (Android NDK)"]
        RHAL["RenderHAL (Executes Rust RenderCommand Buffer on GLES 3.0 / GLES 3.2 / Vulkan)"]
        MHAL["MediaHAL (Android AMediaCodec Zero-Copy + FFmpeg Demux/Mux/Fallback)"]
        AHAL["AudioHAL (Google Oboe / AAudio pulling PCM from Rust Audio DSP)"]
        PROBE["DeviceCapabilityProbe (RAM, GPU, FP16, MediaCodec -> CapabilityFlags)"]
    end

    UI --> BRIDGE
    BRIDGE --> CORE
    CORE -->|"Flat C-ABI RenderCommand & PCM Buffers"| HAL
    PROBE -.->|"CapabilityFlags"| CORE
    RHAL -.->|"Shared EGL Surface / Direct Render"| VIEWPORT
    MHAL -.->|"Hardware Encoder Surface"| RHAL
```

> [!TIP]
> **Kunci WYSIWYG 100% & Zero Crash:** Preview di layar (`SurfaceView`) dan Export Video (`AMediaCodec` input `Surface`) sama-sama meminta **Rust Render Planner** menyusun `RenderPlan(compId, timeUs)` yang 100% deterministik, lalu **C++ `RenderHAL`** mengeksekusi command buffer yang sama persis ke target Surface. Tidak ada lagi dual-pipeline seperti LibreCuts, dan state multithreading kompleks aman di bawah jaminan borrow checker Rust.

---

## 3. Struktur Modul Repository (Clean Modular Monorepo — Hybrid Rust + C++)

Struktur ini memisahkan **Pure Rust Core** (test cepat via `cargo test`) dan **Thin C++20 HAL + Android UI**:

```text
project-root/
├── engine-rs/                       # Pure Rust Cargo Workspace (cross-platform, zero Android deps)
│   ├── Cargo.toml
│   ├── crates/
│   │   ├── core-types/              # Time (Rational/Microseconds), Mat4 (glam), CapabilityFlags
│   │   ├── scene-model/             # Project, Composition, Layer Tree, Property, Keyframe, Asset
│   │   ├── animation/               # Cubic Bezier solver, PropertyEvaluator, TimeRemap, Retiming
│   │   ├── history/                 # Command pattern Undo/Redo + Transaction snapshots
│   │   ├── render-plan/             # Scene traversal, 2.5D Camera Mat4, Dirty Hash, RenderCommand IR
│   │   ├── effect-registry/         # Effect catalog, parameter schema, shader ID mapping
│   │   ├── vector-geo/              # Bezier path editing & tessellation (lyon), mask meshes
│   │   ├── audio-dsp/               # Multi-track mixer, envelopes, ducking, waveform peak gen
│   │   ├── project-io/              # serde Native .proj/.bundle ZIP, Template Slots, AM XML adapter
│   │   └── engine-ffi/              # Minimal C-ABI surface + cbindgen.toml -> generates engine_ffi.h
│   └── shaders/                     # Shared GLSL shader library (.frag/.vert/.comp + GPLv3 AM ports)
│
├── platform-hal/                    # Thin C++20 Hardware & OS Abstraction (CMake, reusable for Desktop)
│   ├── CMakeLists.txt
│   ├── include/                     # Generated engine_ffi.h + HAL interfaces
│   ├── render_hal/
│   │   ├── gles3/                   # OpenGL ES 3.0/3.2 executor (FBO pool, OES textures, Compute)
│   │   └── vulkan/                  # (Tier 3 High-End) Vulkan 1.1+ executor
│   ├── media_hal/                   # Active Window Decoder Pool (AMediaCodec + FFmpeg demux/mux)
│   ├── audio_hal/                   # Google Oboe (AAudio) callback -> pulls PCM from Rust audio-dsp
│   └── text_hal/                    # FreeType + HarfBuzz glyph atlas rasterizer to GPU texture
│
├── android/                         # Android Native App (Min SDK 28, Kotlin + Jetpack Compose)
│   ├── app/
│   ├── core-bridge/                 # JNI glue (Kotlin <-> C++ HAL <-> Rust Core) + DeviceCapabilityProbe
│   ├── feature-editor/              # Viewport, Gizmos, Unified Timeline, Toolbars
│   ├── feature-motion/              # Bezier Graph Editor, 2.5D Touchpad, FX Stack, Vector Pen
│   ├── feature-presets/             # CapCut-style 1-Tap Presets, Transitions, Template Slots
│   ├── feature-export/              # Foreground ExportService, Hardware/SW fallback, Progress
│   └── feature-projects/            # Home Dashboard, Local Media Picker, Bundle Import/Export
│
├── .github/workflows/
│   ├── rust-core-ci.yml             # cargo test + clippy + cbindgen check on Ubuntu (<1 min!)
│   ├── hal-ci.yml                   # C++20 HAL host build + ASan/UBSan checks
│   └── android-build.yml            # cargo-ndk + CMake + Gradle build APK (arm64-v8a + armeabi-v7a)
├── LICENSE                          # GNU GPL v3.0
└── THIRD_PARTY_NOTICES.md           # Atribusi eksplisit Open-Motion (GPLv3), FFmpeg, Oboe, lyon, dll.
```

---

## 4. Data Model: Unified Scene Graph (NLE + AE dalam 1 Model)

Untuk menampung **KineMaster** (durasi panjang & track rapi), **CapCut** (magnetic/preset/template), dan **AM/AE** (nested comp, parenting, keyframe universal), semua elemen direpresentasikan sebagai **Composition → Layer Tree**:

```mermaid
classDiagram
    class Project {
        +UUID id
        +String name
        +AssetRegistry assets
        +List~Composition~ compositions
        +UUID rootCompId
        +List~TemplateSlot~ templateSlots
    }

    class Composition {
        +UUID id
        +int width
        +int height
        +Rational fps
        +int64 durationUs
        +bool magneticPrimaryTrack
        +List~Layer~ layers
        +List~Marker~ beatMarkers
    }

    class Layer {
        +UUID id
        +LayerType type
        +int trackIndex
        +UUID parentLayerId
        +int64 startTimeUs
        +int64 inPointUs
        +int64 outPointUs
        +bool is3DLayer
        +BlendMode blendMode
        +TrackMatteConfig trackMatte
        +TransformComponent transform
        +AnimatableProperty~float~ opacity
        +AnimatableProperty~double~ timeRemap
        +List~MaskPath~ masks
        +List~EffectInstance~ effects
    }

    class AnimatableProperty~T~ {
        +String propId
        +Option~String~ aeMatchName
        +T staticValue
        +Option~String~ expression
        +List~Keyframe~ keyframes
        +evaluate(timeUs) T
    }

    class Keyframe {
        +int64 timeUs
        +Value value
        +EasingType easing
        +Vec2 outHandle
        +Vec2 inHandle
        +Option~Vec3~ spatialInTangent
        +Option~Vec3~ spatialOutTangent
    }

    class EffectInstance {
        +UUID id
        +String effectTypeId
        +Option~String~ aeMatchName
        +bool enabled
        +bool isUnsupportedPlaceholder
        +Map~String, AnimatableProperty~ params
    }

    Project "1" *-- "*" Composition
    Composition "1" *-- "*" Layer
    Layer "1" *-- "*" EffectInstance
    Layer "1" *-- "*" AnimatableProperty
    EffectInstance "1" *-- "*" AnimatableProperty
    AnimatableProperty "1" *-- "*" Keyframe
```

### Detail Penting di Data Model:
1. **Waktu selalu dalam `int64_t` Microseconds (`us`) atau `Rational`**, BUKAN `float` detik — agar pemotongan frame-accurate di 24/25/30/60fps tidak pernah mengalami *floating-point drift* pada video panjang 30 menit.
2. **`LayerType` yang didukung sejak awal:**
   - `VIDEO`, `IMAGE`, `AUDIO`, `TEXT`, `VECTOR_SHAPE`, `SOLID`
   - `PRECOMP` (merujuk ke `Composition` lain — mendukung nesting & retiming!)
   - `NULL_OBJECT` (transform-only buat parenting/rigging ala AM/AE)
   - `ADJUSTMENT` (menerapkan effect stack-nya ke semua layer di bawahnya)
   - `CAMERA_2_5D` (proyeksi perspektif untuk semua layer dengan `is3DLayer = true`)
3. **Slot Masa Depan (v2+) & AE-Superset sejak Hari Pertama:**
   - Transform sudah pakai **`Mat4` 3D** (Position X/Y/Z, Anchor X/Y/Z, Scale X/Y/Z, Rotation X/Y/Z) dan mendukung **Separated Dimensions** (`Position` gabungan maupun terpisah `X / Y / Z`).
   - `AnimatableProperty` sudah membawa field opsional `expression: Option<String>` + `ae_match_name`, dan `Keyframe` mendukung **Temporal Ease** (Cubic Bezier & konverter AE `speed/influence`) serta **Spatial Bezier Tangents** (jalur gerak melengkung di kanvas).
4. **Template & Preset (Porsi CapCut):**
   - **1-Tap Preset** hanyalah JSON fragment berisi kumpulan `Keyframe` relatif (`0.0..1.0` terhadap durasi layer) + `EffectInstance` yang disuntikkan ke layer target.
   - **Template Slot** menandai `AssetId` tertentu sebagai replaceable (mengambil ide sukses dari `Open-Motion`: ganti 1 foto/video di slot, otomatis mengganti semua klip yang merujuk ke slot itu dengan timing & keyframe tetap utuh!).

---

## 4.5. AE-Superset Canonical Core & Kompatibilitas Preset AE (`.ffx`)

Sistem kita **BUKAN** tiruan 100% Alight Motion — melainkan **AE-Superset Canonical Core (Hub-and-Spoke)** yang otaknya sejajar/superset terhadap After Effects + NLE, sementara UI mobile & katalog shadernya mengambil ergonomi terbaik dari CapCut, KineMaster, dan Open-Motion/AM:

```mermaid
flowchart LR
    FFX["Preset AE (.ffx RIFX Binary)"] -->|"Minimal Adapter (Direct Map + 3rd-Party Shader Translate)"| CORE["Canonical Rust Core (AE-Superset + NLE)"]
    AMXML["Project / Preset AM (.xml)"] -->|"Upcast Adapter (Loss-Free Subset)"| CORE
    NATIVE["Native Preset / CapCut Template (.json/.bundle)"] -->|"Direct Native"| CORE
    CORE --> GPU["Unified GPU RenderHAL (GLES 3.0 / 3.2 / Vulkan)"]
```

### 4 Syarat Eksplisit untuk Load Preset AE (`.ffx`)
1. **`MatchName` Kanonis & Konversi Unit (`effect-registry`):** Setiap properti & efek memiliki `ae_match_name` (misal `"ADBE Transform Group"`, `"ADBE Motion Tile"`, `"ADBE Gaussian Blur 2"`, `"ADBE Turbulent Displace"`, `"ADBE Glo2"`, `"ADBE Slider Control"`) + konverter unit (scale `%` vs rasio, derajat, pixel kanvas).
2. **Temporal + Spatial Keyframe & Separated Dimensions (`animation`):** Konverter matematis **AE Temporal Ease (`speed` + `influence 0.1–100%`) ↔ Cubic Bezier**, dukungan **Spatial Tangents** pada `Position`, serta dukungan **Separated Dimensions** (`X/Y/Z Position` terpisah).
3. **Pemetaan Plugin Pihak Ketiga AE (`Sapphire`, `Deep Glow`, `BCC`, `Twixtor`):** Karena `.ffx` tidak memuat binary `.aex`, adapter memetakan `matchName` plugin populer (misal `S_Shake`, `S_BlurMoCurves`, `Deep Glow`) ke **shader open-source padanan buatan kita** dengan rumus konversi parameter; plugin tak dikenal dimuat aman sebagai *disabled placeholder* tanpa crash.
4. **Expression Controls & Mini AE Expression Evaluator:** Menyediakan kontrol standar (`Slider`, `Checkbox`, `Angle`, `Point`, `Color Control`) dan **Mini Evaluator Rust** yang aman untuk pola ekspresi `.ffx` paling umum (`wiggle()`, `time`, `loopOut()`, `linear()/ease()`, `clamp()`, link `Slider Control`), sebelum full JS engine (`QuickJS`/`Boa`) di v2+.

---

## 5. Unified GPU Render & Media Pipeline (Tahan Video Panjang + Efek Berat)

Agar tidak OOM/lag di HP Android 9 mid-range (RAM 4–6GB), pipeline render menggabungkan kekuatan **NLE streaming** dan **compositor caching**:

```mermaid
sequenceDiagram
    participant Clock as Playback/Export Clock
    participant Decoder as MediaHAL (AMediaCodec Pool)
    participant Comp as Rust Render Planner
    participant Cache as FBO & Static Layer Cache
    participant GL as C++ RenderHAL (GLES 3.0 / Vulkan)
    participant Out as SurfaceView / Encoder Surface

    Clock->>Comp: Request frame at timeUs (previewScale or 1.0 export)
    Comp->>Comp: Cull inactive layers (out of [inPoint, outPoint])
    Comp->>Decoder: Fetch active video frames (Zero-Copy EGLImage/OES Texture)
    Comp->>Cache: Check layer contentHash(timeUs, props, effects)
    alt Static / Unchanged Layer
        Cache-->>Comp: Reuse cached FBO texture (0 shader passes!)
    else Dirty Layer
        Comp->>GL: Upload/bind source texture + apply Masks & Effect Stack (Ping-Pong FBO)
        GL-->>Cache: Store if reusable
    end
    Comp->>GL: Composite visible layers bottom-to-top (Blend Modes + 2.5D Camera Mat4)
    opt Motion Blur Enabled
        Comp->>GL: Multi-sample temporal accumulation (Shutter Angle)
    end
    GL->>Out: Blit final frame (eglSwapBuffers / PresentationTimeUs)
```

### 5 Teknik Optimasi Wajib untuk HP Android 9+:
1. **Active Window Decoder Pool:** Hanya klip video dalam jendela `±2 detik` dari playhead yang memegang instance `AMediaCodec` aktif (Android lawas sering punya batas cuma 4–8 hardware decoder bersamaan!). Klip di luar jendela otomatis di-pause/release dan hanya menampilkan thumbnail cache di timeline.
2. **Zero-Copy Video Texture:** Decode langsung dari `AMediaCodec` ke `SurfaceTexture` (`GL_TEXTURE_EXTERNAL_OES`) atau `AHardwareBuffer` — **0 kali `glReadPixels`** dan **0 kali copy CPU↔GPU** per frame.
3. **FBO Pool & Static Layer Cache (pelajaran emas dari Open-Motion):**
   - Pre-alokasi pool FBO (hindari alokasi/dealokasi FBO tiap frame).
   - Hitung hash parameter layer di `timeUs`; jika layer statis (misal teks/gambar/efek yang tidak berubah antar-frame), reuse FBO hasil render sebelumnya (**0 shader pass**).
4. **Adaptive Preview Resolution:** Saat scrubbing cepat atau FPS turun di bawah target, otomatis turunkan backing resolution preview (`1080p → 720p → 540p`), dan langsung balik tajam saat pause atau export.
5. **Smart Proxy & Audio Peak Cache:** Untuk footage berat (4K/HEVC high-bitrate atau reverse playback), tawarkan background proxy low-res 540p all-intra (terinspirasi `ProxyGenerationService` LibreCuts) supaya scrubbing terasa instan seperti butter.

---

## 5.5. Hardware Capability Tiering & Dynamic Feature Gating

Agar HP Android 9 entry-level tetap stabil **sekaligus** HP flagship/high-end bisa memaksimalkan fitur kelas berat ala AE, aplikasi menjalankan **`DeviceCapabilityProbe`** saat startup (hasil di-cache di penyimpanan lokal). Deteksi berbasis **fakta hardware & driver real**, bukan tebak-tebakan merk HP.

```mermaid
flowchart LR
    PROBE["DeviceCapabilityProbe (Startup)"] -->|"RAM, GLES/Vulkan, FP16, Compute, MediaCodec Instances"| FLAGS["CapabilityFlags Struct (Rust Core + C++ HAL + UI)"]
    FLAGS --> ENGINE["Engine Runtime Limits (Decoder Pool, Preview Scale, Color Depth, Blur Samples)"]
    FLAGS --> UI["Dynamic Feature Gating (Show/Hide/Badge Fitur High-End)"]
    OVERRIDE["Advanced Settings: Force Unlock Override"] -.->|"Optional Power-User Bypass + Warning"| FLAGS
```

### Matriks Tier Perangkat & Fitur yang Terbuka Otomatis

| Parameter / Fitur | Tier 1 — Entry / Android 9–10 (`<=4GB RAM`, GLES 3.0) | Tier 2 — Mid-Range (`6–8GB RAM`, GLES 3.1/3.2) | Tier 3 — High-End / Flagship (`>=8GB RAM`, GLES 3.2 / Vulkan 1.1+ & FP16) |
| :--- | :--- | :--- | :--- |
| **GPU Render Backend** | OpenGL ES 3.0 | OpenGL ES 3.1 / 3.2 | OpenGL ES 3.2 Compute / **Vulkan 1.1+** |
| **Color Pipeline** | 8-bit RGBA (`RGBA8`) | 8-bit default (16-bit opsional) | **16-bit Float HDR (`RGBA16F`)** — glow & grading bebas banding |
| **Parallel Video Decoders** | Max 3 aktif (LRU pool) | Max 5–6 aktif | **8+ aktif (multi-stream 4K 60fps)** |
| **Adaptive Preview Scale** | 540p (auto turun saat scrub) | 720p – 1080p | **Full 1080p / 1440p 60fps** |
| **Motion Blur Samples** | 4–8 samples | 8–16 samples | **16–32 samples (smooth cinema blur)** |
| **Fitur Eksklusif Auto-Unlock** | Core 2D + 2.5D ringan | + Multi-pass heavy shaders | **+ Optical Flow (Twixtor), GPU Particle System, 3D Lighting & Shadows, High-Bitrate 4K60/10-bit Export** |

> [!TIP]
> **Aturan Emas Kompatibilitas Project Lintas-HP:** Kalau user membuka project yang dibuat di HP Tier 3 pada HP Tier 1, project **TIDAK BOLEH gagal buka / crash**. Engine tetap membaca seluruh data model-nya, lalu menerapkan **graceful degradation** (misal 16-bit HDR otomatis turun ke 8-bit, Motion Blur 32x turun ke 4x, efek Compute-only menampilkan badge peringatan/fallback CPU saat export).

---

## 6. Strategi 3-in-1 UX: Unified Timeline + Progressive Depth

Cara agar pemula CapCut tidak kewalahan, editor KineMaster betah di video 10 menit, dan editor AM/AE punya kontrol penuh:

```mermaid
flowchart LR
    MAIN["Main Editor Screen (Bersih & Cepat)"]
    MAIN -->|"Magnetic ON"| CC["Gaya CapCut: Auto-ripple, 1-Tap Transition, 1-Tap Animation Preset, Auto-Beat, Template Slots"]
    MAIN -->|"Magnetic OFF"| KM["Gaya KineMaster: Free Multi-Track NLE, Presisi Trim/Split, Audio Mixer/Ducking/Voiceover"]
    MAIN -->|"Tap Layer -> Motion/FX"| AM["Gaya Alight Motion / AE: Keyframe Diamond, Bezier Curve Editor, Effect Stack Bebas, 2.5D Touchpad, Mask/Vector, Pre-comp"]
```

### Aturan Desain UI:
- **Viewport Atas (~45% layar):** `SurfaceView` GPU langsung + overlay gizmo sentuh (drag/pinch/rotate, snap guides, titik anchor, handle kurva Bezier vektor).
- **Timeline Bawah (~45% layar):**
  - **Sticky Time Ruler** + Beat Markers + Playhead presisi frame.
  - **Toggle Magnetic Track (ikon magnet)** untuk track utama.
  - **Track Audio khusus** dengan waveform real-time & keyframe volume envelope.
  - **Breadcrumb Pre-comp** di atas timeline (`Main Comp > Intro Group > Logo`) supaya pindah masuk/keluar pre-comp cuma 1 tap.
- **Contextual Bottom Sheet (Progressive Depth):**
  - Saat tidak ada layer dipilih: tombol global (**Add Media, Audio, Text, Shape, Adjustment, Camera, Template**).
  - Saat layer dipilih: rail cepat (**Split, Trim, Speed, 1-Tap Anim, Effects, Transform, Mask, Blend, Group/Pre-comp**).
  - Masuk ke **Transform**: **Full-Bleed Touchpad** (inspirasi `Open-Motion`: geser jempol luas tanpa jari nutupin preview, X/Y/Z axis lock, tombol diamond keyframe + Curve Editor 1 tap).

---

## 7. Strategi Lisensi & Atribusi (GPL v3.0 Clean Governance)

Karena kita memilih **GNU GPL v3.0**:
- **Boleh diadaptasi dengan atribusi eksplisit di `THIRD_PARTY_NOTICES.md` + header file:**
  - Katalog GLSL fragment shader & definisi parameter dari **`Hada45/Open-Motion`** (GPL v3.0) — di-port rapi menjadi file `.frag` modular & teruji, bukan salin-tempel `index.html`.
  - **`FFmpeg` (GPL v3)** untuk demuxer/muxer, fallback software codec (`libx264`/`libx265`), reverse proxy, dan format eksotis.
- **Library Permisif (kompatibel GPL v3):**
  - **Google Oboe** (Apache 2.0) untuk audio engine.
  - **LibreCuts** (MIT) sebagai referensi UX/Android SAF/MediaPicker/ExportService.
  - **stb / FreeType / HarfBuzz** (MIT/FTL) untuk rendering teks multi-bahasa & font `.ttf`/`.otf` tajam langsung ke tekstur GPU (jauh lebih akurat daripada `drawtext` FFmpeg!).

---

## 8. Master Roadmap: Fase 0 → v1.0 (Vertical Slice Strategy)

Setiap fase menghasilkan **deliverable yang bisa di-compile, di-test, dan dipakai nyata** — bukan kerja berbulan-bulan tanpa hasil visual.

### Fase 0 — Pondasi Repo, Hybrid Build System & CI (~1–2 Minggu)
- [ ] Setup monorepo Hybrid (`engine-rs/` Cargo workspace + `cbindgen` C-ABI + `platform-hal/` CMake C++20 + `android/` Gradle Kotlin Compose, `minSdk = 28`).
- [ ] Setup **GitHub Actions CI**: `rust-core-ci.yml` (`cargo test` + `clippy` + `cbindgen` verify di Ubuntu <1 menit), `hal-ci.yml` (C++20 ASan/UBSan), dan `android-build.yml` (`cargo-ndk` + CMake + Gradle build APK `arm64-v8a`).
- [ ] Implementasi `DeviceCapabilityProbe` dasar di Android JNI → kirim struct `CapabilityFlags` lewat C-ABI ke Rust Core.
- [ ] Implementasi end-to-end **Rust `RenderPlan` → C-ABI → C++ `RenderHAL` (OpenGL ES 3.0)** minimal (clear color, textured quad, FBO ping-pong) tampil di `SurfaceView` Android.
- [ ] Implementasi JNI `EngineSession` lifecycle (surface create/resize/destroy aman tanpa memory leak).

### Fase 1 — MVP v0.1: "Vertical Slice Hybrid" (~4–6 Minggu)
*Membuktikan jiwa 3-in-1 berjalan end-to-end di atas Hybrid Rust Core + C++ HAL:*
- [ ] **Rust Scene Graph & Animation Crates:** `Project`, `Composition`, `Layer` (Video, Image, Text, Audio), `TransformComponent` (`glam::Mat4`), `AnimatableProperty` + **Cubic Bezier Keyframe Evaluator** + `HistoryManager` (Undo/Redo).
- [ ] **C++ MediaHAL & AudioHAL:** Hardware `AMediaCodec` zero-copy video decode (`OES` texture) + FFmpeg demux/mux + **Oboe** audio callback menarik PCM dari **Rust `audio-dsp`** sinkron dengan master clock.
- [ ] **Unified Timeline v1:** Multi-track horizontal, trim, split, drag layer, toggle **Magnetic Mode**, waveform audio dasar, Undo/Redo.
- [ ] **10 GPU Shader Effects Inti:** Brightness/Contrast/Saturation, Gaussian/Box Blur, Glow, Chroma Key, Tiles/Mirror, Vignette, Chromatic Aberration, Displacement/Shake, Sharpen, Color LUT.
- [ ] **Export WYSIWYG v1:** Rust Render Planner + C++ `RenderHAL` render frame-by-frame langsung ke `AMediaCodec` hardware H.264/HEVC encoder (dengan fallback FFmpeg) di Foreground `ExportService`.

### Fase 2 — v0.3: Porsi KineMaster & Stabilitas Video Panjang (~4–5 Minggu)
- [ ] **Active Window Decoder Pool** (aman untuk 50+ klip & video 15+ menit tanpa crash decoder limit Android 9).
- [ ] **Smart Proxy Generator** (background 540p all-intra untuk footage 4K/reverse) + **Audio Studio Dasar** (multi-track mixer, volume keyframe envelope, fade in/out, audio ducking, voiceover, beat markers).
- [ ] **Text Engine Pro:** FreeType + HarfBuzz rasterizer ke tekstur GPU (custom `.ttf`/`.otf`, stroke, shadow, spacing, multi-line align, import `.srt` subtitle).
- [ ] **Project Save/Load** format native + `.bundle` ZIP export/import media.

### Fase 3 — v0.5: Porsi Alight Motion Core (~5–7 Minggu)
- [ ] **Full Bezier Graph Editor UI:** Value & Speed curve presets, copy/paste easing, custom curve library.
- [ ] **Effect Stack Penuh:** Stack bebas berurutan, semua parameter effect bisa di-keyframe, adaptasi bertahap **50–100+ GLSL shader populer** (beracuan katalog `Open-Motion`: Oscillate, Swing, Turbulent Displace, Wave Warp, Directional/Radial/Zoom Blur, Exposure/Gamma, Stripes, Fractal Warp, dll.).
- [ ] **Compositing Pro:** **Pre-comp (Group/Nesting)** + breadcrumb navigation, **Parenting & Null Object**, **Adjustment Layer**, **Blend Modes** lengkap (Multiply, Screen, Overlay, Add, Difference, dll.).
- [ ] **FBO Static Layer Cache & Adaptive Preview Scale** untuk proyek puluhan/ratusan layer tetap mulus.

### Fase 4 — v0.7: Porsi CapCut (Speed, Presets & Templates) (~3–4 Minggu)
- [ ] **1-Tap Preset Engine:** Animasi In/Out/Combo, Transisi antar-klip (GPU dual-input transitions), Filter packs, Text animation presets — semua di-generate sebagai data asli engine (tetap bisa diedit manual di Graph Editor!).
- [ ] **Template Mode (Replaceable Media Slots):** Tandai slot media, user tinggal ganti foto/video untuk langsung jadi konten.
- [ ] **Time Remapping & Speed Curve Presets** (Montage, Hero, Bullet, Jump Cut) dengan frame blending.

### Fase 5 — v1.0: AE 2D+2.5D Polish, High-End Tier Unlock & Interop (~4–6 Minggu)
- [ ] **2.5D Transform & Camera Layer:** Perspective projection, Z-depth sorting, Full-Bleed 2.5D Transform Touchpad (X/Y/Z axis lock).
- [ ] **Vector Shapes, Bezier Masking (Pen Tool) & Track Matte** (Alpha / Inverted Alpha / Luma Matte).
- [ ] **Motion Blur** (Shutter Angle multi-sample pada layer bergerak/kamera, sample count adaptif per Device Tier).
- [ ] **Tier 3 High-End Unlocks:** 16-bit Float (`RGBA16F`) color pipeline, Compute Shader effects (Optical Flow / GPU Particles), 4K60 multi-stream, + toggle *Force Unlock Override* di Advanced Settings.
- [ ] **AM XML & AE `.ffx` Preset Importers (Adapter Modules di `project-io`):** Parser biner RIFX `.ffx` (dengan `ae_match_name` registry, Mini AE Expression Evaluator, & pemetaan shader padanan untuk plugin populer) serta importer proyek/preset XML Alight Motion.

---

## 9. Risiko Teknis Terbesar & Mitigasi Sejak Awal

> [!WARNING]
> **1. Batas Hardware Decoder Android 9–11:** Banyak chipset lawas (Helio/Exynos/Snapdragon seri 4xx–6xx) cuma kuat membuka 3–6 instance `MediaCodec` video secara paralel.
> **Mitigasi:** Wajib bangun **Decoder Pool dengan LRU eviction** + fallback otomatis ke FFmpeg software decode jika `AMediaCodec` melempar `ERROR_INSUFFICIENT_RESOURCES`.

> [!WARNING]
> **2. Sync Audio-Video saat Scrubbing & Speed Ramp:** Audio glitch/desync sering bikin editor terasa "murahan".
> **Mitigasi:** Jadikan **Audio Clock (Oboe)** sebagai *Master Clock* saat playback normal; saat scrubbing manual, mutekan stream kontinu dan gunakan audio scrub snippet pendek + frame seek akurat.

> [!WARNING]
> **3. Compile Time NDK, Rust Cross-Compile & FFmpeg di Solo Dev:** Compile FFmpeg dari source tiap build bakal makan waktu berjam-jam, dan build Rust `cargo-ndk` tanpa cache juga bisa lambat di CI.
> **Mitigasi:** Gunakan **prebuilt FFmpeg static/shared binaries (`.a`/`.so`)** yang di-cache di GitHub Releases, plus **`Swatinem/rust-cache`** di GitHub Actions CI sehingga iterasi harian Rust Core (`cargo test`) cuma butuh beberapa detik dan APK build cuma ~2–3 menit.

---

> [!NOTE]
> - **Peta Referensi Lokal (LibreCuts & Open-Motion):** **[reference_codebases.md](file:///data/data/com.termux/files/home/.gemini/antigravity-cli/brain/7402c0aa-fa52-44be-91c9-a01868be9bba/reference_codebases.md)**
> - **Rencana Eksekusi Detail Fase 0 → v1.0:** **[execution_plan_phase0_to_v1.md](file:///data/data/com.termux/files/home/.gemini/antigravity-cli/brain/7402c0aa-fa52-44be-91c9-a01868be9bba/execution_plan_phase0_to_v1.md)**
> - Blueprint ini siap direview; setelah disetujui, kita langsung eksekusi **Fase 0: Scaffolding Monorepo Hybrid (Rust Core + `cbindgen` + Thin C++20 HAL GLES3 + Android Compose + GitHub Actions CI)**.
