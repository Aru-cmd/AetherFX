# Spec 05 — Fase 5 Endgame: AE 2.5D, Vector/Mask, Tier-3 High-End & Interop `.ffx`/`.xml` (Sprint 15–18 / v1.0)

> **Parent Index:** [plan_index.md](plan_index.md)
> **Referensi Lokal:** `Open-Motion` (`UIController` L22226 untuk 2.5D Touchpad & Vector Editor, `XMLBridge` L31672, `AMNativeSceneImporter` L31754) di [reference_codebases.md](reference_codebases.md).

---

## Sprint 15 — 2.5D Space, Camera Layer & Full-Bleed Transform Touchpad

### 15.1. 2.5D Perspective & Z-Depth Engine (`crates/render-plan`)
- **Active Camera Resolution:** Cari layer `LayerSource::Camera25D` teratas yang aktif di `time_us`; jika tidak ada tetapi ada layer dengan `is_3d_layer == true`, gunakan default perspective camera (`fov = 39.6°`, setara lensa 50mm standar AE!).
- **Matrix Pipeline:**
  - `view_proj = perspective_rh(fov_rad, aspect, near=1.0, far=20000.0) * camera_world_mat.inverse()`
  - Layer `is_3d_layer == true` menggunakan `mvp = view_proj * layer_world_mat` + **Z-depth sorting / depth buffer** dalam contiguous 3D block (persis aturan AE: layer 2D memecah urutan Z-sorting 3D!).
  - Layer `is_3d_layer == false` tetap memakai proyeksi orthographic 2D.
- **Space Mode:** Mendukung transformasi gizmo dalam koordinat **`WORLD`** maupun **`LOCAL`** (penting saat layer diputar di sumbu X/Y lalu digeser!).

### 15.2. Full-Bleed 2.5D Transform Touchpad (`feature-motion`)
Mengacu ergonomi teruji `Open-Motion` (`STATUS.md` — Transform Inspector full-bleed touchpad redesign):
- Panel touchpad luas (~240dp) di bagian bawah sehingga jari tidak menutupi preview.
- Floating pills independen untuk **Position X / Y / Z** dan **Rotation X / Y / Z** (ketuk pill untuk lock/isolate 1 sumbu, atau drag bebas X+Y berpasangan).
- Rail ikon 4-tombol kiri/kanan + menu `•••` (`WORLD/LOCAL`, Curve Editor, Separate Dimensions toggle, Reset).
- Long-press pada angka untuk input numerik presisi.

---

## Sprint 16 — Vector Shapes, Bezier Pen Masking & Track Matte

### 16.1. Rust `crates/vector-geo` (Berbasis Crate `lyon`)
```rust
pub struct BezierVertex {
    pub pos: [f32; 2],
    pub handle_in: [f32; 2],   // Relatif terhadap pos
    pub handle_out: [f32; 2],
}
pub struct VectorPath {
    pub vertices: AnimatableProperty<Vec<BezierVertex>>, // Animatable morphing path!
    pub closed: bool,
    pub trim_start: AnimatableProperty<f32>,             // 0.0..1.0 (Trim Paths ala AE!)
    pub trim_end: AnimatableProperty<f32>,
    pub trim_offset: AnimatableProperty<f32>,
}
```
- **Tessellation di Rust (`lyon_tessellation`):** Mengubah path kurva Bezier (termasuk bentuk parametrik Rectangle, Rounded Rect, Ellipse, Star, Polygon, Stroke Dash/Trim-Path, dan **Shape Repeater dasar** — `copies`, `offset`, `transform per copy`, `start/end opacity` ala AE!) menjadi vertex/index mesh segitiga → di-upload ke VBO `Gles3Executor` → **tajam sempurna di zoom berapa pun tanpa pecah!**
- **Eksplisit di Luar Scope v1.0 (`v1.x/v2.0`, `ADR-008`):** Shape modifiers lanjutan (*Merge Paths, Offset Paths, Wiggle Paths*), 3D Lighting & Shadows penuh, Full JS Expressions (`QuickJS`), dan AI On-Device.
- **Touch Vector Pen Editor UI:** Tambah titik anchor, tarik Bezier handle simetris/broken, insert titik di segmen kurva, buka/tutup path.

### 16.2. Bezier Masking & Track Matte
- **Layer Masks (`Vec<MaskPath>`):**
  - Tiap mask punya `mode: MaskMode (Add, Subtract, Intersect)`, `inverted: bool`, `feather_px: AnimatableProperty<f32>`, `opacity: AnimatableProperty<f32>`, `expansion_px`.
  - Render mask ke `mask_fbo` single-channel (`R8`) → jika `feather_px > 0`, jalankan separable Gaussian blur pada `mask_fbo` → kalikan alpha layer dengan `mask_fbo`.
- **Track Matte (`Layer.track_matte`):**
  - `None`, `AlphaMatte(matte_layer_id)`, `AlphaInverted`, `LumaMatte`, `LumaInverted`.
  - Di `render-plan`: render `matte_layer` ke `aux_fbo` (tidak digambar langsung ke kanvas utama), lalu pass `aux_fbo` ke `aux_tex_id` saat compositing layer target.

---

## Sprint 17 — Temporal Motion Blur & Tier-3 High-End Unlocks

### 17.1. Temporal Motion Blur (Shutter Angle)
- Aktif per-layer (`layer.motion_blur_enabled`) & global comp toggle (`comp.shutter_angle_deg = 180.0`, `comp.shutter_phase_deg = -90.0`).
- Jumlah sample $N$ adaptif mengikuti `CapabilityFlags.tier`:
  - **Tier 1:** $N = 4$ (preview) / $N = 8$ (export)
  - **Tier 2:** $N = 8$ (preview) / $N = 16$ (export)
  - **Tier 3:** $N = 16$ (preview) / $N = 32$ (export)
- Algoritma di `render-plan`: untuk frame pada `t`, hitung jendela shutter $\Delta T = \frac{\text{shutter\_angle}}{360} \cdot \frac{1}{\text{fps}}$. Evaluasi transform layer (dan kamera) pada $N$ titik waktu $t_k \in [t - \Delta T/2, t + \Delta T/2]$, render dan akumulasi rata-rata (`weight = 1/N`) di FBO akumulasi. Skip otomatis jika velocity transform $= 0$ (hemat GPU!).

### 17.2. Tier-3 High-End Auto-Unlock Modules (`CapabilityFlags.tier == 3 || force_unlock_override == 1`)
1. **16-bit Float HDR Color Pipeline (`RGBA16F`):** `FboPool` memakai format `GL_RGBA16F` (`use_fp16_fbo = 1`) sehingga Deep Glow, Exposure, dan Curves 100% bebas color banding.
2. **GLES 3.2 Compute Shader / Vulkan Backend (`platform-hal/render_hal/vulkan`):**
   - **Optical Flow / Frame Interpolation (Twixtor-style):** Pyramid Lucas-Kanade / dense optical flow di Compute Shader menghasilkan vector field gerak antar frame $F_t \to F_{t+1}$ untuk slow-motion 10% super mulus.
   - **GPU Particle System:** Compute shader simulasi 10.000–50.000 partikel (Sparks, Rain, Snow, Embers, Confetti) dengan fisika gravitasi & wind.
3. **4K 60fps Multi-Stream & HEVC 10-bit Export** (ketika `MediaCodecList` melaporkan profil `HEVCProfileMain10`).
4. **Cross-Tier Graceful Degradation Matrix (Wajib Teruji):**

| Fitur di Project (dibuat di Tier 3) | Perilaku saat Dibuka di HP Tier 1 (Android 9) |
| :--- | :--- |
| `RGBA16F` HDR Pipeline | Otomatis turun ke `RGBA8` + tone-map ringan |
| Motion Blur 32 samples | Otomatis clamp ke 4 samples (preview) / 8 samples (export) |
| Compute Optical Flow | Preview fallback ke *Frame Blending*; export bisa pilih *CPU fallback (lambat)* atau *Frame Blend* |
| GPU Particle System | Clamp max particle count (`50.000 → 2.000` vertex instancing) |
| 4K 60fps Video Clips | Otomatis tawarkan generate Smart Proxy 540p |

---

## Sprint 18 — Best-Effort AE `.ffx` RIFX Parser, Mini Expression Evaluator & AM `.xml` Importer (`v1.0`)

### 18.1. AE `.ffx` RIFX Binary Parser (`crates/project-io/src/ae_ffx/`, `ADR-008`)
> [!NOTE]
> **Ekspektasi Jujur (Best-Effort Import):** Format biner `.ffx` Adobe tidak memiliki spesifikasi publik resmi (berbasis reverse-engineering komunitas), dan `wiggle()` maupun plugin pihak ketiga tidak dapat 100% identik bit-for-bit dengan Adobe After Effects. Target v1.0 adalah **best-effort import yang aman (0 crash), akurat pada transform/keyframe/built-in AE effects, serta graceful placeholder pada fitur tak dikenal**.

Format `.ffx` adalah file **Big-Endian RIFX / IFF** (magic header `RIFX` + `Egg!`). Parser ditulis 100% safe Rust (memakai cursor bounded slice — **zero panic / zero OOB read** pada file rusak!):

1. **Chunk Walker (`rifx.rs`):**
   - Parse hirarki chunk: `RIFX` → `Egg!` → `LIST` (`ADBE` / `tdgp` property group / `tdbs` property stream / `parT` effect param table).
   - Ekstrak chunk daun:
     - `tdmn`: Canonical `MatchName` ASCII string (misal `"ADBE Transform Group"`, `"ADBE Motion Tile"`, `"S_Shake"`).
     - `cdat`: Static value (IEEE-754 big-endian `f64` array).
     - `ldat`: Array biner keyframe (timestamp dalam frame/ticks, nilai, flags temporal/spatial, `out_speed`, `out_influence`, `in_speed`, `in_influence`, spatial tangents).
     - `utf8`: Source code **AE Expression** (jika ada).
     - `fnam` / `tdb4`: Nama custom & metadata dimensi (*Separated Dimensions* flag!).
2. **Direct Mapping ke Canonical Model (`mapper.rs`):**
   - Cocokkan `tdmn` ke `effect-registry` (`ae_match_name`).
   - Konversi unit otomatis:
     - `ADBE Scale`: bagi `100.0` (`100% → 1.0`).
     - `ADBE Opacity`: bagi `100.0` (`100% → 1.0`).
     - `ADBE Position` / `ADBE Position_0..2`: map langsung ke `PositionProp::Combined` atau `PositionProp::Separated`.
     - `ldat` Temporal Ease → simpan langsung sebagai `InterpolationType::AeTemporalEase` (zero precision loss!).
3. **3rd-Party Plugin Mapping Table (`plugin_compat.rs`):**
   - `S_Shake` → `distort.shake` (konversi `Amplitude`, `Frequency`, `Z Dist`, `Shift Speed`, `Wrap X/Y` → mirror tile).
   - `S_BlurMoCurves` → `distort.motion_tile` + `blur.zoom` + `transform` (konversi `Z Dist`, `Rotate`, `Shift X/Y`, `Reflect`).
   - `S_Glow` / `Deep Glow` → `light.deep_glow` (konversi `Brightness`, `Radius`, `Threshold`, `Exposure`).
   - `Twixtor` / `Twixtor Pro` → `time_remap` + Tier-3 `Optical Flow` (atau Frame Blend fallback di Tier 1).
   - Plugin tak dikenal → buat `EffectInstance { is_unsupported_placeholder: true, ae_match_name: Some(name) }` + tampilkan toast/badge kuning informatif tanpa membatalkan import!

### 18.2. Mini AE Expression Evaluator (`crates/animation/src/ae_expr.rs`)
Parser & evaluator ekspresi mini pure-Rust (zero JS runtime overhead di v1, deterministik & sandboxed):
- **Fungsi & Variabel yang Didukung:**
  - Variabel built-in: `time` (detik), `value` (nilai keyframe dasar), `index` (index layer), `thisComp.width`, `thisComp.height`, `thisComp.frameDuration`.
  - Operasi matematika standar: `+ - * / % ^`, `Math.sin/cos/abs/floor/ceil/round/min/max/pow/sqrt`.
  - **`wiggle(freq, amp [, octaves, amp_mult, t])`**: Deterministic Perlin/Simplex 1D noise (berbasis `layer_id` + `prop_id` seed sehingga preview & export 100% konsisten!).
  - **`loopOut("cycle" | "pingpong" | "offset" | "continue")`** & **`loopIn(...)`**.
  - **`linear(t, tMin, tMax, val1, val2)`**, **`ease(...)`**, **`clamp(v, min, max)`**.
  - **Effect Control Linking:** `effect("Slider Control")("Slider")` (dan Checkbox/Angle/Point/Color Control) pada layer yang sama maupun layer lain (`thisComp.layer("Null 1").effect("...")("...")`).
- Jika ekspresi terlalu kompleks (misal loop JS panjang / regex) → tandai `expression_unsupported = true` dan pakai nilai keyframe statis dengan badge peringatan (slot siap diisi full `QuickJS`/`Boa` di v2.0!).

### 18.3. AM `.xml` Project/Preset Importer (`crates/project-io/src/am_xml/`)
- Menggunakan `quick-xml` (pure Rust, cepat & streaming) mengacu mapping `Open-Motion` (`XMLBridge` L31672 & `AMNativeSceneImporter` L31754):
  - Parse `<scene>`, `<shape>`, `<image>`, `<video>`, `<text>`, `<embedScene>` (→ `Precomp`), `<nullobj>`, `<camera>`, `<property>` (keyframe + `easing="cubicBezier ..."`), `<effect id="com.alightcreative.effects...">`, dan `<parent>`.
  - Upcast 100% langsung ke Canonical AE-Superset Model kita.

### 18.4. Verification Gate Sprint 15–18 (Exit Fase 5 / Rilis `v1.0`)
- [ ] **Tes 2.5D & Vector:** Komposisi 2.5D dengan 1 Camera bergerak + 10 layer 3D + 2 Vector Shape dengan Trim-Path & Shape Repeater + 1 animated Bezier Mask + 1 Luma Track Matte + Motion Blur ter-render 100% WYSIWYG antara preview dan export MP4.
- [ ] **Tes AE `.ffx` (Best-Effort):** Minimal **10 fixture `.ffx` open/synthetic** (termasuk `Separated Dimensions`, `Motion Tile`, `Gaussian Blur`, `wiggle()`, `loopOut()`, `Slider Control`, `S_Shake`, dan 1 plugin asing) lolos `cargo test` & render sukses di Android tanpa crash.
- [ ] **Tes AM `.xml`:** Minimal **5 fixture `.xml` Alight Motion** (termasuk nested group, parenting, curve easing, & efek populer) berhasil di-import dan di-render akurat.
- [ ] **Tes Cross-Tier:** Project Tier 3 (`RGBA16F` + Optical Flow + 32x Motion Blur + 4K) dibuka di **ASUS ZenFone Max Pro M1 (Android 9, Tier 1)** → terbuka tanpa crash dengan *graceful degradation* otomatis.
- [ ] **Audit GPL v3.0 & Clean-Room:** `LICENSE` & `THIRD_PARTY_NOTICES.md` lengkap dan seluruh shader terverifikasi 100% clean-room (`ADR-002`).
