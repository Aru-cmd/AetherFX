# Spec 04 — Fase 3–4: Alight Motion Core, 100+ Shaders, FBO Cache & CapCut Presets/Templates (Sprint 10–14)

> **Parent Index:** [plan_index.md](plan_index.md)
> **Referensi Lokal:** `Open-Motion` (`AnimationEngine` L10303, `Renderer` L14345, `TimelineController` L16742, `OMSEffectsPanel239` L55434, `STATUS.md`) di [reference_codebases.md](reference_codebases.md).

---

## Sprint 10 — Full Bezier Graph Editor & Keyframe Pro (`feature-motion`)

### 10.1. Matematika Value Graph & Speed Graph (`crates/animation`)
- **Value Graph:** Plot $v(t)$ langsung terhadap waktu; handle Bezier mengontrol bentuk nilai dan mendukung overshoot ($y < 0, y > 1$ untuk efek bounce/elastic).
- **Speed Graph (ala AE):** Plot $|dv/dt|$ terhadap waktu; untuk segmen Bezier $B(u) = (B_x(u), B_y(u))$, kecepatan sesaat dihitung analitik:
  $$\text{speed}(u) = \frac{B'_y(u)}{B'_x(u)} \cdot \frac{\Delta v}{\Delta t}$$
  - Drag handle di Speed Graph otomatis meng-update `AeTemporalEase(out_speed, out_influence, in_speed, in_influence)` atau `CubicBezier` handles secara real-time!
- **Multi-Select Keyframe Operations (di `crates/history`):**
  - `NudgeKeyframes(ids, delta_frames)` (±1 frame atau ±5 frame)
  - `ScaleKeyframeTiming(ids, anchor_time_us, factor)` (stretch/compress animasi proporsional — ala `Alt+Drag` di AE!)
  - `ReverseKeyframes(ids)` (membalik urutan nilai & mirror easing handle)
  - `CopyCurve / PasteCurve` + **Custom Curve Preset Library** (disimpan lokal di JSON).

### 10.2. Interactive Graph Editor UI (Compose Canvas 60/120fps)
- Mode Switcher: **Value Graph** vs **Speed Graph** + **Stacked Keyframes per Frame** (mengacu `Open-Motion` `TimelineController` L16742 agar di layar HP 390px tetap bersih).
- Grid bantu, tombol preset kurva 1-tap (*Linear, Ease In/Out, Expo In/Out, Back Overshoot, Bounce, Elastic*), dan haptic feedback halus saat handle snap ke `0% / 50% / 100%`.

---

## Sprint 11 — Compositing Pro: Pre-comp, Parenting, Adjustment & 14 Blend Modes

### 11.1. Pre-Composition (Group / Nesting + Retiming)
- **Command `PrecomposeLayers(layer_ids, name)`:**
  1. Buat `Composition` baru (`child_comp`) dengan durasi mencakup bounding time layer terpilih.
  2. Pindahkan `layer_ids` ke `child_comp` (sesuaikan `in_point`/`out_point` lokal).
  3. Sisipkan 1 `LayerSource::Precomp { comp_id: child_comp.id }` di komposisi induk pada posisi & durasi semula.
  4. Semua dalam **1 atomic Undo transaction**.
- **Evaluasi di `crates/render-plan`:**
  - Recursive render dengan batas kedalaman aman (`MAX_COMP_DEPTH = 16`, cegah infinite cycle `Comp A -> Comp B -> Comp A` di `scene-model`).
  - `child_time_us = evaluate_time_remap(precomp_layer, parent_time_us - precomp_layer.in_point_us)` → otomatis mendukung **Pre-comp Speed Ramp & Retiming**!
  - Audio di dalam `child_comp` ikut di-flatten & di-retiming oleh `crates/audio-dsp` (termasuk nested audio gain!).
- **UI Breadcrumb:** Bar tipis di atas timeline: `Main Comp  ›  Intro Group  ›  TextFX` — tap mana saja untuk langsung pindah konteks.

### 11.2. Parenting & Null Object
- `Layer.parent_layer_id: Option<Uuid>`.
- Resolusi transformasi dunia (di `crates/render-plan`):
  - Topological sort / memoized DFS dengan deteksi siklus (`Err(CycleDetected)` saat set parent).
  - `world_matrix(L) = world_matrix(parent(L)) * local_matrix(L)`.
  - **`LayerSource::NullObject`:** Tidak merender pixel apa pun, tetapi berpartisipasi penuh dalam `world_matrix` (tulang punggung camera rig & shake rig di AM/AE!).

### 11.3. Adjustment Layer & 14 Blend Modes (GLSL)
- **Adjustment Layer (`LayerSource::Adjustment`):**
  - Saat `render-plan` bertemu Adjustment Layer aktif, FBO komposisi saat ini (`comp_fbo`) dibekukan sebagai input `uTex0` untuk seluruh Effect Stack milik Adjustment Layer (termasuk Masking/Opacity-nya!), lalu hasilnya di-blend balik ke `comp_fbo` sebelum lanjut ke layer di atasnya.
- **14 Blend Modes (`shaders/core/composite_blend.frag`):**
  - `0: Normal`, `1: Multiply`, `2: Screen`, `3: Overlay`, `4: Darken`, `5: Lighten`, `6: ColorDodge`, `7: ColorBurn`, `8: HardLight`, `9: SoftLight`, `10: Difference`, `11: Exclusion`, `12: Add (LinearDodge)`, `13: Subtract`.
  - Seluruh compositing menggunakan **Premultiplied Alpha** (`rgb * a`) agar pinggiran teks, blur, dan glow tidak pernah memunculkan halo hitam!

### 11.4. Text Animator Per-Karakter / Range Selector (`ADR-008`)
- Dibangun langsung di atas glyph layout **HarfBuzz + FreeType (`TextHAL`)**: setiap glyph membawa index `(char_idx, word_idx, line_idx)` dan bounding quad.
- **Range Selector (`Start %`, `End %`, `Offset %`, `Mode: Char / Word / Line`, `Ramp Shape: Square / Ramp Up / Ramp Down / Triangle / Smooth`):**
  - Menggerakkan properti per-glyph (`Position`, `Scale`, `Rotation`, `Opacity`, `Tracking`) menggunakan 1 instanced quad draw call di GPU (60fps mulus bahkan pada teks panjang!).
  - Memenuhi kebutuhan utama editor AM/CapCut/AE untuk kinetic typography.

---

## Sprint 12 — Katalog 60–100+ Clean-Room GLSL Shaders & Effect Browser

### 12.1. Kebijakan Clean-Room Shader & CI GPU Testing (`ADR-002`, `ADR-009`)
> [!CAUTION]
> **DILARANG menyalin kode GLSL dari `Open-Motion`** (karena indikasi asal-usulnya dari APK Alight Motion proprietary).
1. Gunakan katalog `Open-Motion` **HANYA** untuk referensi daftar efek populer, penamaan parameter UI, dan kategori browser.
2. Tulis ulang seluruh shader **100% clean-room** dari rumus matematika grafis standar ke `engine-rs/shaders/<kategori>/<nama>.frag` mengikuti standar `#version 300 es` + `uParams[4]` (`ADR-004`).
3. **Automated GPU CI (`Mesa llvmpipe`):** Di GitHub Actions Ubuntu, jalankan headless **EGL surfaceless + Mesa `llvmpipe`** (GLES 3.0 software renderer) untuk verifikasi kompilasi seluruh 60+ shader + pixel sanity regression test (0 `NaN`/alpha leak).

### 12.2. Target Gelombang Katalog Efek (Fase 3 — 60+ Efek Inti AM/AE)
- **Distortion & Warp (16):** Oscillate, Swing, Turbulent Displace (`ADBE Turbulent Displace`), Wave Warp (`ADBE Wave Warp`), Pinch/Bulge (`ADBE Bulge`), Swirl/Twirl (`ADBE Twirl`), Fractal Warp, Bend Warp, Polar Coordinates (`ADBE Polar Coordinates`), Tiles Mirror/Offset (`ADBE Motion Tile`), Lens Distortion, Spherize, Ripple, Block Displace, Mirror, Flip.
- **Blur & Motion (10):** Gaussian Blur (`ADBE Gaussian Blur 2`), Box Blur (`ADBE Box Blur2`), Directional Blur (`ADBE Motion Blur`), Radial/Spin Blur (`ADBE Radial Blur`), Zoom Blur, Lens Blur, Unsharp Mask (`ADBE Unsharp Mask2`), Sharpen, Motion Trail/Echo, Pixelate/Mosaic (`ADBE Mosaic`).
- **Color, Light & Glow (18):** Brightness/Contrast, Exposure/Gamma (`ADBE Exposure2`), Hue/Saturation (`ADBE HUE SATURATION`), Curves (`ADBE CurvesCustom`), Levels, Vibrance, Temperature/Tint, Color Balance, Channel Remap (`ADBE Shift Channels`), Invert (`ADBE Invert`), Threshold, Posterize, Fill/Tint (`ADBE Fill`, `ADBE Tint`), Glow (`ADBE Glo2`), Deep Glow (multi-pass exponential), Rays/Light Sweep (`CC Light Sweep`), Drop Shadow (`ADBE Drop Shadow`), Outline/Border.
- **Matte, Key & Procedural (12):** Chroma Key, Luma Key (`ADBE Luma Key`), Linear Wipe (`ADBE Linear Wipe`), Radial Wipe (`ADBE Radial Wipe`), Jaws Wipe, Stripes, Grid, Checkerboard, Block Noise, Halftone Dots, Vignette, Scanlines/CRT.
- **Expression Controls (5 — non-rendering, untuk rigging & `.ffx`):** `Slider Control` (`ADBE Slider Control`), `Checkbox Control`, `Angle Control`, `Point Control`, `Color Control`.

### 12.3. Effect Browser UI
- Fullscreen Effect Browser dengan kategori tab + search bar + **pre-rendered WebP thumbnails** (mengacu ide `Open-Motion/assets/effect-thumbs/` yang ringan ~1MB total) + Favorites + Inline Color Picker & Canvas Eyedropper.

---

## Sprint 13 — FBO Static Layer Cache & Adaptive Preview Scale (`v0.5`)

### 13.1. Static Layer FBO Cache (`crates/render-plan` + `Gles3Executor`)
- Di setiap frame `t`, `render-plan` menghitung `layer_content_hash: u64` (menggunakan `xxhash` / `ahash`) dari:
  - `layer_id`, `asset_frame_pts` (untuk gambar/teks/solid = konstanta!), semua nilai properti efek & mask hasil evaluasi di `t`, `render_width`, `render_height`.
- Jika `layer_content_hash` cocok dengan slot cache FBO di GPU:
  - `render-plan` **melewati seluruh effect stack layer tersebut** dan langsung emit `DrawTexturedQuad(source_tex_id = cached_fbo_slot)` → **0 shader pass!** (Di benchmark `Open-Motion`, ini memangkas waktu frame hingga 3–5× lipat!).
- Cache dibatasi memory budget per Tier (Tier 1: max 48MB VRAM, Tier 2: 96MB, Tier 3: 192MB) dengan LRU eviction.

### 13.2. Adaptive Preview Scale Controller
- `RenderThread` mencatat moving-average `frame_render_ms` (jendela 8 frame terakhir):
  - Jika `is_scrubbing || frame_render_ms > budget_ms * 1.15`: turunkan scale (`1.0 → 0.75 → 0.50`).
  - Jika `paused` selama `> 150ms` atau `frame_render_ms < budget_ms * 0.6` selama 20 frame berturut-turut: naikkan scale kembali ke `1.0`.
  - Saat `is_export == 1`: scale **selalu terkunci `1.0`**.

---

## Sprint 14 — CapCut Speed Layer: 1-Tap Presets, Transitions, Templates & Speed Curves (`v0.7`)

### 14.1. Non-Destructive 1-Tap Preset Schema (`.aefxpreset`, `ADR-005`)
```json
{
  "preset_id": "anim.in.zoom_bounce",
  "category": "AnimationIn",
  "default_duration_ms": 400,
  "tracks": [
    {
      "property": "transform.scale",
      "keyframes": [
        { "t_norm": 0.0, "val": [0.2, 0.2, 1.0], "bezier": [0.16, 1.0, 0.3, 1.25] },
        { "t_norm": 1.0, "val": [1.0, 1.0, 1.0], "bezier": [0.0, 0.0, 1.0, 1.0] }
      ]
    }
  ],
  "effects": [
    { "effect_id": "blur.zoom", "keyframes": { "strength": [{ "t_norm": 0.0, "val": 0.35 }, { "t_norm": 1.0, "val": 0.0 }] } }
  ]
}
```
- User klik 1 kali → preset disuntikkan sebagai keyframe & efek asli di layer (tercatat dengan tag `source_preset_id` agar mudah diganti/direset, tapi tetap 100% bisa diedit di Bezier Graph Editor!).

### 14.2. Dual-Input GPU Transitions
- Model `Transition { clip_a_id, clip_b_id, duration_us, shader_id, easing }` di `Composition`.
- Selama jendela overlap `[cut_time - dur/2, cut_time + dur/2]`, `render-plan` merender Clip A ke `fbo_a`, Clip B ke `fbo_b`, lalu memanggil `RunEffectPass(source=fbo_a, aux=fbo_b, progress=eased_p)` dengan 15+ shader transisi (*Crossfade, Whip Slide Blur, Zoom In/Out Blur, Spin, Glitch, Burn, Light Leak, Radial Wipe, Luma Dissolve, Split*).

### 14.3. Replaceable Template Media Slots (`feature-presets`)
- `Project.template_slots: Vec<TemplateSlot { slot_id, label, asset_id, aspect_hint }>`.
- Command `ReplaceTemplateSlot(slot_id, new_uri)`: mengganti `Asset` yang direferensikan `slot_id` secara atomik → semua klip di seluruh komposisi & pre-comp yang menggunakan aset tersebut otomatis berubah tanpa merusak trim, keyframe, atau efek (teruji Undo/Redo!).

### 14.4. Time Remapping & Speed Curve Presets
- `Layer.time_remap: Option<AnimatableProperty<f64>>` (memetakan timeline time → source media time).
- 6 preset cepat ala CapCut (*Montage, Hero, Bullet, Jump Cut, Flash In, Flash Out*) + editor kurva speed interaktif 5-titik.
- **Pitch-Preserving Audio Time-Stretch (`ADR-009`):** Menggunakan **`signalsmith-stretch`** (MIT, header-only C++20) di audio pipeline saat speed ≠ 1.0x (dengan opsi *Preserve Pitch ON/OFF* atau auto-mute).

### 14.5. Verification Gate Sprint 10–14 (Exit Fase 3–4 / `v0.7`)
- [ ] Project 30 layer + 3 level Precomp + Parenting Null + Adjustment Layer + Text Animator per-karakter + 5 shader berjalan mulus dengan FBO Static Cache aktif (`0` shader pass pada layer statis).
- [ ] Seluruh 60+ clean-room shader lulus automated **Mesa `llvmpipe` (EGL surfaceless)** GL compile & pixel sanity test di GitHub Actions CI.
- [ ] Template 15 klip / 3 media slot terganti dalam 3 tap + Undo/Redo lolos 100%.
- [ ] Edit 30 detik gaya CapCut (beat snap + 5 transisi + preset `.aefxpreset` teks + speed ramp pitch-preserved) selesai < 2 menit dan hasil export 100% WYSIWYG.
