# Third-Party Notices & Attributions

AetherFX is licensed under the **GNU General Public License v3.0 (GPL-3.0)**.
This project references, adapts, or integrates the following open-source projects and libraries:

## Reference & Adapted Codebases
1. **Open-Motion** (`https://github.com/Hada45/Open-Motion`)
   - License: GNU General Public License v3.0 (GPL-3.0)
   - Usage: Architectural reference for WebGL2/GLES shader catalog, FBO static caching, adaptive preview scaling, 2.5D transform touchpad ergonomics, template media slots, and Alight Motion XML/effect parity. Any ported GLSL shaders include explicit file-level GPL-3.0 attribution headers.
2. **LibreCuts** (`https://github.com/tharunbirla/LibreCuts`)
   - License: MIT License
   - Usage: Reference for Android-native NLE workflows, Foreground `ExportService`, background proxy generation, local media/font picking, `.srt` subtitle parsing, and audio waveform/beat analysis.

## Core Libraries & Dependencies
- **glam** (MIT / Apache-2.0) — SIMD math (`Mat4`, `Vec2/3/4`) for Rust Core.
- **serde / serde_json** (MIT / Apache-2.0) — Native project & preset serialization.
- **parking_lot** (MIT / Apache-2.0) — High-performance synchronization primitives.
- **uuid** (MIT / Apache-2.0) — Unique identifiers for Scene Graph entities.
- **lyon** (MIT / Apache-2.0) — Vector Bezier path tessellation (Fase 5).
- **FFmpeg** (GNU GPL v3.0) — Demuxing, muxing, software codec fallback, proxy generation (Fase 1+).
- **Google Oboe** (Apache-2.0) — Low-latency Android audio I/O via AAudio (Fase 1+).
- **FreeType & HarfBuzz** (FTL / MIT) — GPU text shaping & glyph rasterization (Fase 2+).
