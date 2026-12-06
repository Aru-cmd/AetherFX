# Third-Party Notices & Attributions

AetherFX is licensed under the **GNU General Public License v3.0 (GPL-3.0)**.
This project references or integrates the following open-source projects and libraries:

## Reference Codebases (Design / UX Inspection Only — Clean-Room Policy)
1. **Open-Motion** (`https://github.com/Hada45/Open-Motion`, pinned ref `4fc96751`)
   - License: GNU General Public License v3.0 (GPL-3.0)
   - Usage (per `docs/DECISIONS.md` ADR-002): Architectural & UX reference only (FBO static caching concepts, adaptive preview scaling, 2.5D touchpad ergonomics, template media slots, AM XML interop). **No GLSL shaders or proprietary assets are copied from Open-Motion; all AetherFX shaders are written clean-room.**
2. **LibreCuts** (`https://github.com/tharunbirla/LibreCuts`, pinned ref `a5103903`)
   - License: MIT License
   - Usage: Reference for Android-native NLE workflows, Foreground `ExportService`, background proxy generation, local media/font picking, `.srt` subtitle parsing, and audio waveform/beat analysis.

## Core Libraries & Dependencies
- **glam** (MIT / Apache-2.0) — SIMD math (`Mat4`, `Vec2/3/4`) for Rust Core.
- **serde / serde_json** (MIT / Apache-2.0) — Native `.aefx` / `.aefxpreset` serialization.
- **arc-swap** (MIT / Apache-2.0) — Lock-free atomic snapshot sharing for Render & Audio threads (Sprint 03+).
- **Mozilla UniFFI** (MPL-2.0) — Kotlin ↔ Rust bindings for UI Edit/Read API (Sprint 03+).
- **parking_lot** (MIT / Apache-2.0) — Synchronization primitives for non-realtime writer path.
- **uuid** (MIT / Apache-2.0) — Unique identifiers for Scene Graph entities.
- **lyon** (MIT / Apache-2.0) — Vector Bezier path tessellation (Fase 5).
- **FFmpeg 6.1.2** (GNU GPL v3.0) — Demuxing, muxing, audio resampling (`libswresample`), software codec fallback (`libavcodec`, `libswscale`), and proxy generation (Sprint 06+).
- **x264** (GNU GPL v2+ / GPL v3 compatible) — Software H.264 fallback encoder for WYSIWYG MP4 export when hardware `AMediaCodec` is unavailable (Sprint 06+).
- **Google Oboe 1.9.0** (Apache-2.0) — Low-latency Android audio I/O & Master Clock via AAudio / OpenSL ES (Sprint 06+).
- **signalsmith-stretch** (MIT) — Pitch-preserving audio time-stretch for speed ramps (Fase 4).
- **FreeType & HarfBuzz** (FTL / MIT) — GPU text shaping & glyph rasterization (Fase 2+).
