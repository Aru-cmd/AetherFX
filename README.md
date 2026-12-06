# AetherFX

**AetherFX** (`id.ryzaru.effect`) adalah aplikasi **Open-Source 3-in-1 Video Editor & Motion Graphics Studio** untuk Android (**Min SDK 28 / Android 9+**) yang menyatukan porsi terbaik:
- **KineMaster** — tulang punggung NLE multi-track yang stabil untuk video panjang & audio studio serius
- **Alight Motion / After Effects (2D + 2.5D)** — AE-Superset Scene Graph, Bezier Value & Speed Graph Editor, Pre-comp, Parenting/Null, Adjustment Layer, 100+ GPU Shaders, Vector/Mask/Track Matte, Motion Blur, & kompatibilitas preset `.ffx`/`.xml`
- **CapCut** — Magnetic Mode toggle, 1-Tap Non-Destructive Presets, Dual-Input GPU Transitions, & Replaceable Template Media Slots

## Arsitektur Inti (Hybrid Rust + Thin C++20 HAL)
- **`engine-rs/` (Pure Rust):** Otak cross-platform 100% memory-safe & thread-safe (Scene Graph, Timeline/Bezier Math, Render Graph Planner, Undo-Redo History, Vector `lyon`, Pure Audio DSP, Project Serializer, AE `.ffx` & AM `.xml` Importers) dengan C-ABI auto-generated via `cbindgen`.
- **`platform-hal/` (Thin C++20 NDK):** Eksekusi hardware zero-overhead (`RenderHAL` GLES 3.0/3.2 + Tier-3 Vulkan, `MediaHAL` `AMediaCodec` Zero-Copy + `FFmpeg`, `AudioHAL` Google Oboe, `TextHAL` FreeType/HarfBuzz).
- **`android/` (Kotlin + Jetpack Compose):** UI modern *Unified Timeline + Progressive Depth* + `DeviceCapabilityProbe` (Auto-Tier 1/2/3).

## Dokumentasi & Pelacakan Progres
- **Milestone Dashboard (Single Tracker):** [`docs/MILESTONES.md`](docs/MILESTONES.md) (update otomatis lewat `python3 scripts/milestone.py status`)
- **Architecture Decision Records (ADR):** [`docs/DECISIONS.md`](docs/DECISIONS.md)
- **Log Progres:** [`docs/PROGRESS_LOG.md`](docs/PROGRESS_LOG.md)
- **Master Plan & Spec Modular:** [`docs/plan/plan_index.md`](docs/plan/plan_index.md)

## Lisensi
Didistribusikan di bawah lisensi **GNU General Public License v3.0 (GPL-3.0)**. Lihat [`LICENSE`](LICENSE) dan [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
