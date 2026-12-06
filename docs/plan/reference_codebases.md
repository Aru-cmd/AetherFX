# Reference Codebases Guide (LibreCuts & Open-Motion)

Dokumen ini menjadi peta acuan cepat ke dua repositori open-source yang sudah di-clone lokal di folder `scratch/` percakapan ini, supaya saat masuk ke setiap fase implementasi kita tahu persis **file & baris mana yang perlu dicek**, **apa yang diambil**, dan **apa yang tidak boleh ditiru**.

> [!CAUTION]
> **ATURAN WAJIB CLEAN-ROOM (ADR-002):**
> `Open-Motion` mencantumkan audit 315 definisi efek dari APK Alight Motion 5.0.273 (proprietary). **DILARANG menyalin kode GLSL shader dari `Open-Motion` ke AetherFX** karena label GPL tidak melegalisasi kode proprietary pihak ketiga.
> Gunakan `Open-Motion` **HANYA** sebagai referensi **UX mobile, nama/kategori efek populer, parameter UI, dan pola optimasi arsitektur** (FBO cache, adaptive preview, template slots). Seluruh shader AetherFX wajib ditulis **100% clean-room**.

### Cara Mengambil Clone Referensi Lokal (Pinned Commit SHA)
Jalankan `bash scripts/fetch_references.sh` — script akan meng-clone ke `third_party/reference/` (sudah di-gitignore) tepat pada commit SHA terkunci agar nomor baris di bawah selalu akurat:
- **LibreCuts:** `a510390371fae96f0b44b833c941213bba8f3570` → `third_party/reference/LibreCuts`
- **Open-Motion:** `4fc967517492d4d84dbfa431c9f11695bdaec537` → `third_party/reference/Open-Motion`

---

## 1. LibreCuts (`tharunbirla/LibreCuts`)
- **Upstream:** `https://github.com/tharunbirla/LibreCuts`
- **Lisensi:** **MIT License** (kompatibel penuh dengan proyek GPL v3 kita; tetap cantumkan atribusi di `THIRD_PARTY_NOTICES.md` jika mengadaptasi kode).
- **Peran sebagai Acuan:** *Android-native NLE utilities, background services, media/file picker, proxy generation, audio waveform/beat analysis, SRT subtitle parsing.*

### File Kunci yang Layak Dicek

| Area / Fitur | File Lokal | Apa yang Dipelajari / Diadaptasi |
| :--- | :--- | :--- |
| **Background Export Service** | [ExportService.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/services/ExportService.kt) | Pola Foreground Service Android (notification progress, wake/cancel handling) untuk render jangka panjang |
| **Proxy Video Generator** | [ProxyGenerationService.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/services/ProxyGenerationService.kt) | Alur pembuatan proxy scrubbing resolusi rendah di background untuk footage berat/reverse |
| **Audio Waveform & Beat** | [AudioWaveformExtractor.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/utils/AudioWaveformExtractor.kt) & [AudioAnalyzer.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/utils/AudioAnalyzer.kt) | Ekstraksi peak waveform & analisis audio untuk beat markers di timeline |
| **Subtitle `.srt` Parser** | [SubtitleParser.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/utils/SubtitleParser.kt) | Parsing file `.srt` lokal menjadi daftar cue timed untuk text layer |
| **Local Font Manager** | [FontManager.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/utils/FontManager.kt) | Scanning & manajemen file font `.ttf`/`.otf` lokal di Android |
| **Media & File Picker** | [MediaPickerBottomSheet.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/customviews/MediaPickerBottomSheet.kt) & [CustomFileExplorerBottomSheet.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/customviews/CustomFileExplorerBottomSheet.kt) | Pola UX pemilih media/file lokal ramah Android Scoped Storage (API 28+) |
| **Timeline & Trim Gestures** | [TrackTrimView.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/customviews/TrackTrimView.kt) & [TimeRulerView.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/customviews/TimeRulerView.kt) | Interaksi sentuh trim handle & skala ruler timeline |
| **FFmpeg Hardware Fallback** | [FFmpegRenderEngine.kt](../../third_party/reference/LibreCuts/app/src/main/java/com/tharunbirla/librecuts/services/FFmpegRenderEngine.kt) | Cek pola fallback `h264_mediacodec` → software encoding & deteksi error log FFmpeg |

> [!WARNING]
> **Jangan Ditiru dari LibreCuts:**
> - God Activity 9.000 baris (`VideoEditingActivity.kt`)
> - Flat data model `VideoProject(sourceUri, operations)` (`EditOperation.kt`)
> - Dual-pipeline Preview ExoPlayer+Views vs Export FFmpeg filtergraph

---

## 2. Open-Motion (`Hada45/Open-Motion`)
- **Upstream:** `https://github.com/Hada45/Open-Motion`
- **Lisensi:** **GNU GPL v3.0** (selaras dengan lisensi GPL v3 proyek kita — wajib menyertakan atribusi eksplisit di `THIRD_PARTY_NOTICES.md` & header file untuk shader/algoritma yang diadaptasi).
- **Peran sebagai Acuan:** *Core motion graphics engine (AM/AE 2D+2.5D), katalog 269+ GLSL raster shaders, FBO caching, Adaptive Preview Scale, Bézier Graph Editor, 2.5D Transform Touchpad, Template Media Slots, AM XML/Link Importer.*

### Dokumen & Simbol Kunci di `Open-Motion`

| Area / Fitur | Lokasi Lokal | Catatan Acuan |
| :--- | :--- | :--- |
| **Peta Arsitektur & Status** | [ARCHITECTURE.md](../../third_party/reference/Open-Motion/ai-contributors/ARCHITECTURE.md) & [STATUS.md](../../third_party/reference/Open-Motion/ai-contributors/STATUS.md) | Benchmark performa WebGL2, catatan FBO static cache, adaptive preview scale, & daftar 315 efek AM |
| **Animation & Bezier Engine** | [index.html#L10303](../../third_party/reference/Open-Motion/index.html#L10303) (`class AnimationEngine`) | Evaluasi keyframe, kurva cubic Bézier, copy/paste easing, & preset kurva |
| **Undo / Redo History** | [index.html#L10954](../../third_party/reference/Open-Motion/index.html#L10954) (`class HistoryManager`) | Pola snapshot & transaction history untuk operasi timeline & keyframe |
| **WebGL2 GPU Renderer & Shaders** | [index.html#L14345](../../third_party/reference/Open-Motion/index.html#L14345) (`class Renderer`) | FBO ping-pong, static layer cache, repeat/echo render order, 2.5D camera/parenting, & GLSL shaders |
| **Timeline & Stacked Keyframes** | [index.html#L16742](../../third_party/reference/Open-Motion/index.html#L16742) (`class TimelineController`) | Sticky ruler, multi-select keyframe nudge/duplicate, & gesture zoom/scrub |
| **Transform Touchpad & UI** | [index.html#L22226](../../third_party/reference/Open-Motion/index.html#L22226) (`class UIController`) | Desain full-bleed 2.5D Transform Touchpad (X/Y/Z axis drag) & Template Media Slots |
| **AM XML & Link Importer** | [index.html#L31672](../../third_party/reference/Open-Motion/index.html#L31672) (`XMLBridge`, `AMNativeSceneImporter`, `AMLinkPackageImporter`) | Parsing XML proyek Alight Motion, mapping parameter efek, & nested groups |
| **Effect Stack & 315-Effect Catalog** | [index.html#L55434](../../third_party/reference/Open-Motion/index.html#L55434) (`OMSEffectsPanel239`) & `assets/effect-thumbs/` | Schema parameter efek AM, organisasi kategori efek, & referensi visual thumbnail efek (CC0) |

> [!WARNING]
> **Jangan Ditiru dari Open-Motion:**
> - Menumpuk 66.000+ baris kode & monkey-patch beruntun di dalam 1 file tunggal (`index.html`).
> - Bergantung pada runtime Browser/PWA untuk NLE durasi panjang.

---

## 3. Mapping Acuan per Fase Roadmap

| Fase | Referensi Utama yang Dicek Sebelum Coding |
| :--- | :--- |
| **Fase 1 (MVP Vertical Slice)** | `Open-Motion` (`AnimationEngine`, `Renderer` FBO ping-pong + 10 shader inti) & `LibreCuts` (`ExportService.kt`, `TrackTrimView.kt`, `TimeRulerView.kt`) |
| **Fase 2 (KineMaster NLE & Audio)** | `LibreCuts` (`ProxyGenerationService.kt`, `AudioWaveformExtractor.kt`, `AudioAnalyzer.kt`, `SubtitleParser.kt`, `FontManager.kt`, `MediaPickerBottomSheet.kt`) |
| **Fase 3 (Alight Motion Core)** | `Open-Motion` (`Renderer` static layer cache & adaptive scale, `OMSEffectsPanel239` katalog shader GLSL, `TimelineController` stacked keyframes & easing presets) |
| **Fase 4 (CapCut Presets & Templates)** | `Open-Motion` (Template Editor replaceable media slots & `.omproj` ZIP bundle integrity) |
| **Fase 5 (AE 2.5D, Vector & AM XML)** | `Open-Motion` (`UIController` 2.5D Touchpad & Vector Path Editor, `XMLBridge` / `AMNativeSceneImporter` untuk adapter XML) |
