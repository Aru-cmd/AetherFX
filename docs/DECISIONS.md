# AetherFX Architecture Decision Records (ADR)

Dokumen ini mengunci seluruh keputusan arsitektur penting agar tidak terjadi *drift* atau pengulangan diskusi lintas sesi (termasuk setelah `/compact`).

---

## ADR-001 — Hybrid Architecture: Pure Rust Core + Thin C++20 Platform HAL
- **Status:** Accepted
- **Keputusan:** Seluruh domain logic (`scene-model`, `animation`, `history`, `render-plan`, `effect-registry`, `vector-geo`, `audio-dsp`, `project-io`) ditulis dalam **Pure Rust** (zero dependensi Android). Eksekusi hardware (`RenderHAL` GLES 3.0/3.2/Vulkan, `MediaHAL` AMediaCodec+FFmpeg, `AudioHAL` Oboe, `TextHAL` FreeType+HarfBuzz) ditulis dalam **Thin C++20**.
- **Scope Cross-Platform:** Rust Core 100% portable; `platform-hal` saat ini berfokus pada Android (Min SDK 28). Target Desktop/iOS membutuhkan implementasi `platform-hal` baru di masa depan.

## ADR-002 — Clean-Room Shader Policy (Anti-DMCA)
- **Status:** Accepted (Mandatory)
- **Konteks:** `Open-Motion` mencantumkan audit 315 efek dari APK Alight Motion proprietary; melabelinya GPL tidak melegalisasi salinan kode proprietary.
- **Keputusan:** **DILARANG keras menyalin GLSL shader dari Open-Motion.** Seluruh shader GLSL di `engine-rs/shaders/` wajib ditulis **100% clean-room** dari rumus matematika/grafis standar publik. `Open-Motion` hanya digunakan sebagai acuan **UX mobile, daftar nama efek populer, parameter, dan perilaku visual**. Importer format `.xml` (interoperabilitas) tetap legal.

## ADR-003 — Lock-Free Concurrency (`arc-swap`) & Kotlin ↔ Rust Bridge (`UniFFI` + `cbindgen`)
- **Status:** Accepted (Wajib diterapkan mulai Sprint 03)
- **Konteks:** Callback real-time Oboe audio melarang mutex/blocking, sehingga `RwLock` tidak boleh dibaca dari audio thread.
- **Keputusan:**
  1. **Immutable Snapshot (`arc-swap`):** Setiap mutasi edit di Rust menghasilkan `Arc<ProjectSnapshot>` baru dan melakukan atomic swap. **Render Thread** dan **Oboe Audio Thread** membaca snapshot lewat `load()` secara **100% lock-free / wait-free**.
  2. **UI Bridge (Kotlin ↔ Rust):** Gunakan **Mozilla UniFFI** untuk generate binding Kotlin otomatis bagi seluruh Edit Command API, Read-Model Timeline/Inspector, dan state change callback.
  3. **Hot-Path HAL Bridge (Rust ↔ C++):** Pertahankan **C-ABI `cbindgen`** (dengan `[enum] prefix_with_name = true` dan `diff -u` wajib di CI) khusus untuk `RenderPlanSlice` 60fps dan buffer PCM 48kHz.

## ADR-004 — Typed Resource Handle & Single Shader Registry
- **Status:** Accepted
- **Keputusan:**
  1. `RenderCommand::source_handle` & `aux_handle` memakai **Typed 64-bit Handle**: 8-bit teratas = `ResourceKind` (`Solid=0`, `FboSlot=1`, `AssetTexture=2`, `ExternalOes=3`, `TextGlyph=4`), 56-bit terbawah = ID resource. Menghilangkan ambiguitas namespace FBO vs Texture.
  2. **Single Source of Truth Shader:** Seluruh file `.frag`/`.vert` di `engine-rs/shaders/` didaftarkan lewat tabel `shader_id` tunggal di Rust (`include_str!` / manifest asset), diekspos ke C++ `ShaderCache` saat init agar tidak ada shader dobel hardcode di C++.

## ADR-005 — Native File Extensions & Schema Versioning
- **Status:** Accepted
- **Keputusan:** Gunakan ekstensi resmi milik AetherFX (tidak meminjam `.omproj` milik Open-Motion):
  - **`.aefx`** — File proyek native AetherFX (JSON dengan field wajib `schema_version: u32` + tabel migrasi versi).
  - **`.aefxpkg`** — Portable ZIP bundle berisi `project.aefx`, `media/`, `fonts/`, dan `manifest.json` (SHA-256 checksum).
  - **`.aefxpreset`** — File preset 1-tap / template shareable (JSON).

## ADR-006 — Color Space, Premultiplied Alpha & HDR Input Tone-Mapping
- **Status:** Accepted
- **Keputusan:**
  - Seluruh compositing dan FBO menggunakan **Premultiplied Alpha** (mencegah halo hitam pada blur/glow/teks).
  - **Tier 1–2:** Working color space `sRGB RGBA8` (hemat bandwidth GPU di Android 9).
  - **Tier 3 (High-End):** Working color space **Linear `RGBA16F`**, dengan konversi `sRGB → Linear` saat sampling dan `Linear → sRGB` saat present/export SDR.
  - **Input Video YUV & HDR:** Shader OES/YUV wajib menerima matriks konversi standar (`BT.601`, `BT.709`, `BT.2020`) sesuai metadata FFmpeg/MediaCodec. Input **HDR10 / HLG** dari kamera HP modern otomatis melewati **Reinhard/ACES Filmic Tone-Mapping** ke SDR saat proyek berada di mode SDR (mencegah warna pudar/washed-out).

## ADR-007 — Android 15 (`targetSdk 35`) Platform Compliance & 16 KB Page Alignment
- **Status:** Accepted
- **Keputusan:**
  - **Min SDK:** `28` (Android 9), **Target SDK:** `35` (Android 15).
  - **16 KB Page Size Alignment:** Semua native library (`libaether_engine_ffi.so`, `libaether_jni.so`, prebuilt FFmpeg) wajib di-link dengan `-Wl,-z,max-page-size=16384` (syarat wajib perangkat Android 15+ & Play Store).
  - **Foreground Export Service:** Wajib mendeklarasikan `android:foregroundServiceType="mediaProcessing"` (API 35+) dengan fallback `dataSync` pada API 28–34, serta izin `POST_NOTIFICATIONS` pada API 33+.
  - **Scoped Storage & Media Permissions:** Gunakan Android Photo Picker / SAF (`ACTION_OPEN_DOCUMENT`) sebagai jalur utama; izin baca adaptif (`READ_EXTERNAL_STORAGE` API 28–32, `READ_MEDIA_VIDEO/IMAGES/AUDIO` API 33+, partial access `READ_MEDIA_VISUAL_USER_SELECTED` API 34+).

## ADR-008 — Realistic Scope, Milestone Cadence & AE `.ffx` Expectations
- **Status:** Accepted
- **Keputusan:**
  - **Tanpa janji kalender palsu:** Estimasi minggu dihapus dari roadmap; progres diukur murni per Sprint & Verification Gate di `docs/milestones.json`. Target kepuasan menengah pertama: **`v0.3` (editor harian stabil di HP Tier 1)**.
  - **Scope Fitur Motion v1.0:** **Text Animator per-karakter (Range Selector)** MASUK ke Fase 3 (`S11`), dan **Shape Repeater dasar** MASUK ke Fase 5 (`S16`). Fitur Shape lanjutan (*Merge/Offset/Wiggle Paths*), 3D Lighting penuh, Full JS Expressions (`QuickJS`), dan AI On-Device secara eksplisit **di luar scope v1.0 (masuk v1.x/v2.0)**.
  - **AE `.ffx` Importer:** Didefinisikan jujur sebagai **best-effort import** (karena RIFX `.ffx` berbasis reverse-engineering dan `wiggle()`/plugin pihak ketiga tidak bisa identik 100% bit-for-bit dengan Adobe After Effects).

## ADR-009 — Audio Time-Stretch, Distribution & Testing Matrix
- **Status:** Accepted
- **Keputusan:**
  - **Audio Time-Stretch (Speed Ramp pitch-preserving):** Menggunakan **`signalsmith-stretch`** (MIT, header-only C++20, ringan & kualitas studio).
  - **Distribusi Utama:** **GitHub Releases + Obtainium** sejak `v0.1` (mengizinkan prebuilt FFmpeg GPLv3 di CI). Play Store disiapkan untuk `v1.0`; recipe build-from-source khusus F-Droid disiapkan di `v1.0+`.
  - **Automated GPU Shader CI:** Menggunakan **Mesa `llvmpipe` (EGL surfaceless)** pada Ubuntu GitHub Actions runner untuk kompilasi GLES 3.0 & pixel sanity regression tests.
  - **Device Test Matrix:**
    - **Primary Reference Device (Tier 1):** **ASUS ZenFone Max Pro M1** (Snapdragon 636, Adreno 509, **Android 9 / API 28**) — benchmark nyata untuk stabilitas entry-level, Vulkan blacklist Adreno 5xx, dan decoder pool limit.
    - **Tier 2 & Tier 3 Verification:** Android Emulator (API 34/35) + community alpha testers saat rilis `v0.1`/`v0.3`.
  - **Single Tracker:** **`docs/milestones.json`** (via `scripts/milestone.py`) adalah **satu-satunya** tracker status proyek. `docs/plan/execution_plan_phase0_to_v1.md` berstatus *superseded* (arsip ringkasan awal).
  - **Tech Debt Fase 0 Tercatat:** `jni_bridge.cpp` saat ini memakai mutex polling loop dan `glGetUniformLocation` per-frame (wajar untuk smoke test M0); wajib di-upgrade menjadi dedicated command queue + cached uniform locations pada **Sprint 04**.

## ADR-010 — Pro-Studio NLE UI/UX Architecture & Anti-AI-Slop Design System
- **Status:** Accepted (Mandatory)
- **Konteks:** UI `v0.1.0` sebelumnya berfungsi sebagai shell verifikasi engine (langsung masuk layar edit, tombol teks Material3 standar, simbol Unicode/emoji). Untuk editor video & motion graphics serius, alur kerja & bahasa visual harus presisi, lega, dan bebas estetika generik.
- **Keputusan:**
  1. **App Navigation Hub:** Entry point aplikasi adalah **Home Hub** (3 tab: `Projects`, `Presets`, `Settings`) dengan aksi utama **`New Project`** (sheet multi-rasio `9:16`, `16:9`, `1:1`, `4:5`, `21:9`, `Custom`; resolusi `720p`/`1080p`/`4K`; FPS `24/25/30/60`; warna background) serta **`Import .aefx`**, bukan langsung membuka layar editing kosong.
  2. **Editor Ergonomics:** Layar `EditorScreen` memakai **Top Studio Bar ringkas** (`Back` auto-save + slot Breadcrumb Pre-comp + `Undo/Redo` + `Export`), **Viewport luas**, **Transport Strip terpisah** (`Timecode`, `Play/Pause`, `Magnetic`), **UnifiedTimeline**, dan **Contextual Bottom Action Dock (`56dp`) + Collapsible Tool Panel** yang hanya muncul saat user membuka tool tertentu.
  3. **Zero Emoji & Custom Geometric Vector Icons:** **DILARANG keras** menggunakan emoji atau simbol teks Unicode (`▶`, `⏸`, `↶`, `↷`, `✕`, `↑`, `↓`, `◆`, `◇`, `●`, `✨`, dsb.) di seluruh komponen UI aplikasi. Seluruh ikon wajib berupa `ImageVector` geometris custom yang tajam (`StudioIcons.kt`).
  4. **Anti-AI-Slop Aesthetic:** Gunakan palet dark-graphite netral (`#090A0D`–`#1B1F27`) dengan custom `ColorScheme` yang menimpa ungu default Material3, border hairline `1dp`, radius sudut teknikal `4dp–8dp`, tanpa gradien neon ungu-pink, tanpa kartu glassmorphism berlebihan, dan tanpa copywriting gimmick.

## ADR-011 — Optional BYOK (Bring Your Own Key) Cloud API Adapter (`feature-ai`)
- **Status:** Accepted
- **Konteks:** `ADR-008` mengecualikan *On-Device Heavy AI* (bobot model ratusan MB/GB) dari `v1.0` agar APK tetap ramping dan stabil di perangkat Tier 1 RAM 3 GB. Namun otomasi berbasis API eksternal yang ringan (auto-caption, preset/motion JSON assistant) sangat bernilai bila bersifat 100% opsional tanpa vendor lock-in.
- **Keputusan:**
  1. **Zero-Bloat BYOK Adapter:** Dukung adapter HTTP ringan dengan protokol standar (**OpenAI-Compatible** `Base URL + API Key + Model` yang mencakup OpenAI, Groq, OpenRouter, DeepSeek, Mistral, hingga Ollama self-hosted; serta **Google Gemini** native endpoint).
  2. **Isolasi Keamanan & Privasi:** API Key wajib dienkripsi lokal menggunakan **Android Keystore (`AES/GCM/NoPadding`)** dan **DILARANG** pernah diserialisasi ke dalam file `.aefx`, `.aefxpkg`, atau `.aefxpreset`. Bila fitur dinonaktifkan/key kosong, tidak ada permintaan jaringan, tidak ada banner promosi, dan seluruh editor bekerja 100% offline.
  3. **Rust Validation & 1-Tap Undo:** Seluruh output dari API adapter (mis. cue subtitle `.srt` atau batch perintah/preset JSON) wajib melewati validasi schema deterministik di Rust dan dieksekusi sebagai **1 transaksi `HistoryManager`** sehingga selalu bisa dibatalkan dengan 1× `Undo`.
