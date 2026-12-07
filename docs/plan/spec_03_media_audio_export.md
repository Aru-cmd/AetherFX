# Spec 03 — Fase 1–2 NLE: MediaHAL, Audio Studio, Text Pro, Export WYSIWYG & Persistence (Sprint 06–09)

> **Parent Index:** [plan_index.md](plan_index.md)
> **Referensi Lokal:** `LibreCuts` (`ExportService.kt`, `ProxyGenerationService.kt`, `AudioWaveformExtractor.kt`, `AudioAnalyzer.kt`, `SubtitleParser.kt`, `FontManager.kt`, `MediaPickerBottomSheet.kt`) di [reference_codebases.md](reference_codebases.md).

---

## Sprint 06 — `MediaHAL` v1, `AudioHAL` v1 & WYSIWYG Export (`v0.1` MVP Release)

### 6.1. `platform-hal/media_hal` (Zero-Copy Video Pipeline)
- **Prebuilt FFmpeg Strategy:** Build script sekali jalan (`scripts/build_ffmpeg_android.sh`) untuk `arm64-v8a` & `armeabi-v7a` (GPL v3: `libavformat`, `libavcodec`, `libavutil`, `libswresample`, `libswscale`, `libx264`, `libx265`) di-cache sebagai artifact GitHub Release agar CI harian cuma butuh download prebuilt (~20MB, <5 detik).
- **Zero-Copy Decode Flow (Android 9+ / API 28+):**
  1. FFmpeg `AVFormatContext` membuka file lokal (`fd` dari Android SAF `ParcelFileDescriptor` — 100% aman Scoped Storage tanpa copy file raksasa!).
  2. Buat `ASurfaceTexture` / `SurfaceTexture` dengan `GL_TEXTURE_EXTERNAL_OES` pada EGLContext milik `RenderThread`.
  3. Feed NAL packet (`H.264` / `HEVC` / `VP9`) dari FFmpeg demuxer langsung ke `AMediaCodec_queueInputBuffer`.
  4. `AMediaCodec_releaseOutputBuffer(codec, idx, /*render=*/true)` → `updateTexImage()` + ambil `4x4` `STMatrix` untuk koreksi orientasi/crop video → langsung dipakai oleh `Gles3Executor` shader `oes_yuv_to_rgba.frag` (**0 CPU copy, 0 `glReadPixels`**).
- **Color Management & HDR Input Tone-Mapping (`ADR-006`):**
  - Baca metadata color space dari FFmpeg/MediaCodec (`BT.601`, `BT.709`, `BT.2020`, transfer `SDR` / `HLG` / `PQ HDR10`).
  - Footage kamera HP modern yang direkam dalam **HDR10/HLG** otomatis melewati shader **ACES/Reinhard Filmic Tone-Mapping** ke SDR saat proyek berada di mode SDR (mencegah warna pudar/washed-out!).
- **Android 15 Compliance & Permissions (`ADR-007`):**
  - `ExportService` mendeklarasikan `android:foregroundServiceType="mediaProcessing"` (API 35+, fallback `dataSync` API 28–34) + izin `POST_NOTIFICATIONS` (API 33+).
  - Media picker memakai Android Photo Picker / SAF sebagai jalur utama + izin media adaptif (`READ_EXTERNAL_STORAGE` API 28–32, `READ_MEDIA_*` API 33+, partial access API 34+).
  - Prebuilt FFmpeg `.so` wajib di-link dengan **16 KB page alignment** (`-Wl,-z,max-page-size=16384`).
- **Distribusi (`ADR-009`):** Channel utama rilis = **GitHub Releases + Obtainium** (mendukung prebuilt FFmpeg GPLv3); Play Store di `v1.0`; recipe build-from-source khusus F-Droid di `v1.0+`.
- **Audio Decode Track:** FFmpeg `avcodec` decode stream audio menjadi planar/interleaved `f32` `48000 Hz` stereo (via `libswresample`) masuk ke buffer yang bisa dibaca Rust `audio-dsp`.

### 6.2. `platform-hal/audio_hal` + `engine-rs/crates/audio-dsp` (Master Clock Sync)
- **Aturan Emas Sinkronisasi A/V:**
  - Saat **Playback Normal:** **Google Oboe (AAudio API 28+)** menjadi **Master Clock**. Setiap callback Oboe (`onAudioReady(audioData, numFrames)`) menarik PCM dari `rust_audio_render_pcm(playhead_us, numFrames, out)` dan memajukan atomic `master_clock_us`. Render thread membaca `master_clock_us` untuk meminta frame video yang tepat (drop frame video jika tertinggal; ulang frame jika terlalu cepat — audio **tidak pernah** stutter!).
  - Saat **Scrubbing Manual:** Pause stream Oboe kontinu; render thread langsung seek & render frame visual; opsional mainkan micro-scrub audio snippet 40ms saat jari berhenti sejenak.
- **Lock-Free Real-Time Safety:** Callback Oboe **DILARANG** melakukan heap allocation (`malloc`/`Vec::push`), mutex blocking, atau disk I/O. Semua audio chunk di-prefill oleh background `AudioLoaderThread` ke ring buffer lock-free (`rtrb` / `ringbuf` di Rust).

### 6.3. WYSIWYG Hardware Export Pipeline (`feature-export`)
1. `ExportService` (Android Foreground Service + notification progress bar + cancel button, mengacu `LibreCuts/ExportService.kt`) memulai `ExportSession` di background thread khusus.
2. Buat `AMediaCodec` encoder (`video/avc` H.264 atau `video/hevc` H.265) dan panggil `AMediaCodec_createInputSurface()` → dapatkan `ANativeWindow*`.
3. Attach `ANativeWindow*` sebagai `EGLSurface` kedua pada `EglContext` yang sama.
4. **Export Loop deterministik (`frame_idx = 0..total_frames`):**
   - `t_us = TimeUs::from_frame(frame_idx, export_fps)`
   - Pastikan semua video decoder aktif telah seek/decode persis ke frame `t_us` (mode synchronous exact-frame, bukan drop-frame preview!).
   - Panggil `engine_plan_frame(handle, t_us, export_w, export_h, /*is_export=*/1)` → `Gles3Executor` render ke `encoderSurface` → `eglPresentationTimeANDROID(display, surface, t_us * 1000)` → `eglSwapBuffers`.
   - Drain encoded NAL packets dari `AMediaCodec` ke FFmpeg `AVFormatContext` muxer.
5. Secara paralel, tarik PCM dari `rust_audio_render_pcm` dari `0..duration_us` → encode AAC (`192–320 kbps`) → mux ke MP4 yang sama.
6. **Automatic Software Fallback:** Jika `AMediaCodec` gagal configure/drain (kasus umum di chipset lawas pada resolusi aneh), otomatis fallback ke `libx264` FFmpeg dengan membaca PBO async (tanpa gagal export!).

---

## Sprint 07 — Active Window LRU Decoder Pool & Smart Proxy (Stabilitas Video Panjang)

### 7.1. Active Window Decoder Pool (`platform-hal/media_hal/decoder_pool.cpp`)
- **Batas Pool:** `pool_capacity = clamp(capabilities.max_hw_decoders - 1, 2, 12)` (sisakan 1 slot hardware codec untuk sistem/encoder!).
- **State Machine tiap Klip Video:**
  - `IDLE` (di luar `playhead ± 2.5s`): tidak memegang `AMediaCodec`, hanya thumbnail strip di disk cache.
  - `PREWARMING` (masuk `playhead ± 2.5s`): dialokasikan decoder dari pool & seek ke keyframe terdekat sebelum `in_point`.
  - `ACTIVE` (sedang di-play/scrub): memegang slot OES texture aktif.
  - `EVICTED` (saat pool penuh & klip baru masuk jendela): evict klip paling jauh dari playhead secara LRU; jika tetap penuh (misal 6 PiP serentak di Tier 1 yang cuma punya 3 HW decoder), klip ke-4..6 otomatis dialihkan ke **FFmpeg Software Decoder** (upload tekstur `GL_TEXTURE_2D` YUV) tanpa crash!
- **Thumbnail Filmstrip Cache:** Background thread mengekstrak thumbnail kecil (`160x90` JPEG/WebP) per interval zoom untuk `UnifiedTimeline` dan menyimpannya di cache app per hash aset.

### 7.2. Smart Proxy Generator & Reverse Playback
- Pemicu otomatis (atau manual 1-tap):
  - Klip beresolusi `> 1080p` pada HP Tier 1/2, ATAU
  - Klip diberi flag `reversed = true` (karena decode mundur pada H.264 inter-frame sangat lambat!).
- Output Proxy: `540p` H.264 **All-Intra (`-g 1`)** atau MJPEG ringan di cache project — scrubbing maju/mundur jadi instan `O(1)` per frame!
- Saat Export: `MediaHAL` otomatis mengganti source dari `proxy_path` kembali ke `original_uri` (untuk klip reverse, gunakan segmen reverse lossless/high-bitrate cache).

---

## Sprint 08 — Audio Studio Pro (`crates/audio-dsp` + `audio_hal`)

### 8.1. Fitur Audio DSP di Rust (`crates/audio-dsp`)
- **Volume Envelope:** `AnimatableProperty<f32>` (`0.0..2.0` / `0%..200%`, dB-mapped untuk fade natural) dievaluasi per-sample ramp (anti click/pop!).
- **Auto Fade In / Out:** Kurva *equal-power* / *S-curve*.
- **Audio Ducking:** Track bertanda `ducking_enabled = true` otomatis menurunkan gain (misal `-12 dB`, attack `80ms`, release `300ms`) ketika ada track bertanda `is_voiceover = true` aktif di timestamp yang sama.
- **Peak Waveform Extractor:** Hitung min/max RMS peak multi-resolusi (level mipmap `256 / 1024 / 4096 samples`) disimpan dalam file biner `.peaks` kecil agar timeline audio 30 menit bisa di-zoom instan 60fps.
- **Auto Beat Detection:** Spectral flux / energy onset detector deterministik di Rust → menghasilkan `Vec<BeatMarker>` di `Composition.beat_markers` (ditampilkan sebagai titik kuning di `UnifiedTimeline` + opsi *Snap to Beat*!).
- **Voiceover Recorder:** Oboe `Direction::Input` stream menulis WAV/PCM ke folder media project dan langsung membuat layer Audio baru di playhead.
- **Audio Tools:** Extract Audio dari video layer, Export Audio-Only (`.m4a`/`.mp3`).

---

## Sprint 09 — Text Engine Pro (`TextHAL`), Native `.proj`/`.bundle` & Local Picker (`v0.3`)

### 9.1. `platform-hal/text_hal` (FreeType + HarfBuzz GPU Text)
- Mengapa bukan FFmpeg `drawtext`? Karena `drawtext` tidak sinkron dengan preview GPU, tidak bisa kena shader/3D transform dengan mulus, dan bermasalah di ligature/emoji/RTL.
- Pipeline:
  1. **HarfBuzz** melakukan text shaping (kerning, ligature, Arabic/Devanagari/CJK, line wrapping, alignment).
  2. **FreeType** meraster glyph beresolusi tinggi (dengan supersampling 2x + outline stroke via `FT_Stroker` + drop shadow blur) ke bitmap RGBA.
  3. Upload ke `GL_TEXTURE_2D` yang di-cache berdasarkan hash `(text, font, size, color, stroke, shadow, spacing)`.
  4. Hasilnya masuk ke `Compositor` sebagai tekstur biasa → **bisa kena semua 100+ shader, 2.5D camera, masking, dan motion blur secara native!**
- **Font Manager:** Scan font bawaan app + folder custom font user (`.ttf`/`.otf`, mengacu `LibreCuts/FontManager.kt`).
- **Subtitle `.srt` Importer:** Parser `.srt` di Rust `project-io` (mengacu `LibreCuts/SubtitleParser.kt`) → batch-create `LayerSource::Text` dalam 1 transaction Undo.

### 9.2. Native Project Persistence & `.aefxpkg` ZIP (`crates/project-io`, `ADR-005`, `ADR-010`, `ADR-011`)
- **Format Native (`.aefx` — JSON versioned `schema_version = 1` + migration table):**
  - Menyimpan `Project`, `AssetRegistry` (dengan relative path + content SHA-256 + original URI), `Compositions`, `TemplateSlots`.
  - **Keamanan BYOK (`ADR-011`):** API key eksternal dari Settings disimpan terenkripsi di Android Keystore lokal dan **tidak pernah** ditulis ke `.aefx` / `.aefxpkg`.
- **Home Hub & Multi-Resolution Project Manager (`ADR-010`):**
  - Proyek lokal diindeks di `HomeScreen` (daftar proyek terakhir, rename/duplicate/delete, import `.aefx`, serta sheet pembuatan proyek baru lintas rasio `9:16`, `16:9`, `1:1`, `4:5`, `21:9`, `Custom` @ `720p/1080p/4K`, `24–60 FPS`).
- **Portable Bundle (`.aefxpkg` ZIP):** Membungkus `project.aefx` + `media/` + `fonts/` + `manifest.json` (verifikasi integritas ZIP + tolak bundle rusak, mengacu checklist `Open-Motion`).
- **Auto-Save & Crash Recovery:** Setiap `commit_transaction` menandai dirty; debounce 5 detik menulis atomic temp file → rename `autosave.aefx`.
- **Optional BYOK Cloud API Adapter (`ADR-011`):** Auto-caption audio (`16kHz` FFmpeg extract → STT endpoint) dan generator preset/subtitle berbasis JSON tervalidasi Rust (1 transaksi Undo), 100% opsional.

### 9.3. Verification Gate Sprint 06–09 (Exit Fase 2 / `v0.3`)
- [ ] **Stress Test 15 Menit (ASUS ZenFone Max Pro M1, Android 9, Tier 1):** 40 klip video + 4 track audio + 1 track voiceover + `.srt` subtitle → scrubbing mulus, 0 crash `MediaCodec`, export MP4 1080p selesai 100% dengan A/V drift `< 30ms`.
- [ ] Export `.aefxpkg` → hapus project lokal → import `.aefxpkg` di HP lain → seluruh media, font custom, audio envelope, dan keyframe kembali 100% identik.
- [ ] Reverse video 1080p otomatis membuat proxy 540p all-intra dan scrubbing mundur berjalan lancar.
- [ ] Footage HDR10/HLG dari kamera HP modern ter-tone-map normal (warna tidak pudar) saat preview & export SDR.
