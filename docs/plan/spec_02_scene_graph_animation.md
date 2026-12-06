# Spec 02 — Fase 1 Core: AE-Superset Scene Graph, Animasi, 10 Shader Inti & Timeline UI v1 (Sprint 03–05)

> **Parent Index:** [plan_index.md](plan_index.md)
> **Referensi Lokal:** `Open-Motion` (`AnimationEngine` L10303, `HistoryManager` L10954, `Renderer` L14345) & `LibreCuts` (`TrackTrimView.kt`, `TimeRulerView.kt`) di [reference_codebases.md](reference_codebases.md).

---

## Sprint 03 — Rust `scene-model`, `animation`, & `history`

### 3.1. `crates/scene-model` (AE-Superset Canonical Schema)
Semua ID memakai `Uuid` (u128). Semua struct wajib `#[derive(Debug, Clone, Serialize, Deserialize)]`.

```rust
pub enum LayerSource {
    Video { asset_id: Uuid, source_in_us: TimeUs, speed: f64, reversed: bool },
    Image { asset_id: Uuid },
    Audio { asset_id: Uuid, source_in_us: TimeUs, speed: f64, muted: bool },
    Text { content: String, font_id: Option<Uuid>, font_size: f32, color: [f32; 4], align: TextAlign, stroke: Option<TextStroke>, shadow: Option<TextShadow> },
    Solid { color: [f32; 4], width: u32, height: u32 },
    VectorShape { paths: Vec<VectorPath>, fill: Option<Paint>, stroke: Option<StrokeStyle> },
    Precomp { comp_id: Uuid, collapse_transforms: bool },
    NullObject,
    Adjustment,
    Camera25D { fov_deg: AnimatableProperty<f32>, point_of_interest: Option<PositionProp> },
}

pub enum PositionProp {
    Combined(AnimatableProperty<[f32; 3]>),
    Separated {
        x: AnimatableProperty<f32>,
        y: AnimatableProperty<f32>,
        z: AnimatableProperty<f32>,
    },
}

pub struct TransformComponent {
    pub anchor: AnimatableProperty<[f32; 3]>,    // ADBE Anchor Point
    pub position: PositionProp,                  // ADBE Position / ADBE Position_0..2
    pub scale: AnimatableProperty<[f32; 3]>,     // Ratio (1.0 = 100% AE), ADBE Scale
    pub rotation: AnimatableProperty<[f32; 3]>,  // Degrees (X, Y, Z), ADBE Rotate X/Y/Z
    pub opacity: AnimatableProperty<f32>,        // 0.0..1.0, ADBE Opacity
}
```

- **Aturan Track & Magnetic Mode pada `Composition`:**
  - `track_index == 0` adalah **Primary Spine Track**.
  - Jika `composition.magnetic_primary_track == true` (Gaya CapCut): operasi `DeleteLayer`, `TrimLayer`, atau `InsertLayer` pada `track_index == 0` otomatis menjalankan **Ripple Pass** (menggeser semua klip berikutnya di track 0 agar tidak ada celah kosong; overlay di track `> 0` yang ter-anchor ke klip utama ikut bergeser).
  - Jika `false` (Gaya KineMaster/AM): semua klip bebas diletakkan di timestamp mana pun dengan gap bebas.

### 3.2. `crates/animation` (Keyframe & Easing Engine)
```rust
pub enum InterpolationType {
    Hold,
    Linear,
    CubicBezier { out_x: f32, out_y: f32, in_x: f32, in_y: f32 }, // Normalized 0..1 (x clamped 0..1, y unbounded for overshoot!)
    AeTemporalEase { out_speed: f64, out_influence: f64, in_speed: f64, in_influence: f64 }, // Direct AE .ffx fidelity
}

pub struct Keyframe<T> {
    pub id: Uuid,
    pub time_us: TimeUs,
    pub value: T,
    pub interp: InterpolationType,
    pub spatial_in_tangent: Option<[f32; 3]>,   // Untuk jalur gerak melengkung Position
    pub spatial_out_tangent: Option<[f32; 3]>,
}
```
- **Algoritma Evaluasi:**
  1. Keyframe selalu disimpan terurut berdasarkan `time_us` (binary search $O(\log N)$).
  2. Jika `time_us <= first.time_us` → kembalikan `first.value`; jika `>= last.time_us` → `last.value`.
  3. **Cubic Bezier Solver:** Cari parameter kurva $u \in [0, 1]$ dimana $B_x(u) = t_{norm}$ memakai **Newton-Raphson (max 8 iterasi, toleransi `1e-6`)** dengan fallback **Bisection (20 iterasi)** bila turunan $B'_x(u) \approx 0$ → lalu evaluasi $y = B_y(u)$. Mendukung overshoot ($y < 0$ atau $y > 1$).
  4. **AE Temporal Ease Converter:** Konversi exact dari `(out_speed, out_influence, in_speed, in_influence)` ke `CubicBezier` control points untuk interval $(\Delta t, \Delta v)$:
     - `p1.x = out_influence / 100.0`, `p1.y = (out_speed * dt * p1.x) / dv`
     - `p2.x = 1.0 - (in_influence / 100.0)`, `p2.y = 1.0 - (in_speed * dt * (1.0 - p2.x)) / dv`
     - Jika $|\Delta v| < 10^{-7}$, tangani langsung sebagai kurva 1D Hermite agar tidak pernah `NaN` / divide-by-zero!
  5. **Spatial Bezier Path (Position):** Jika `spatial_out_tangent` / `spatial_in_tangent` hadir, evaluasi posisi pada cubic Bezier 3D menggunakan panjang busur (*arc-length LUT 32-segmen*) agar kecepatan gerak mengikuti Temporal Ease secara akurat.
  6. **Expression Hook:** Jika `prop.expression.is_some()`, evaluasi dilakukan setelah nilai keyframe dasar (di Fase 1 pass-through; di Fase 5 memanggil Mini AE Expression Evaluator).

### 3.3. `crates/history` (Transaction Undo/Redo) & `ADR-003` Concurrency + UI Bridge
- Menggunakan pola **Command + Inverse Delta** (hemat memori dibanding deep-clone seluruh project di setiap geseran slider!).
- **Gesture Coalescing (`begin_transaction(label)` / `commit_transaction()`):** Saat user men-drag posisi layer atau slider blur 60 kali dalam 1 detik, seluruh update digabung menjadi **1 entry Undo**.
- Maksimal stack default: **100 langkah** (configurable).
- **Immutable Snapshot Publication (`arc-swap`):** Setelah setiap command diterapkan, engine menerbitkan `Arc<ProjectSnapshot>` baru secara atomik agar Render Thread dan Oboe Audio Thread membaca tanpa lock.
- **UI ↔ Rust Contract (`Mozilla UniFFI` — `ADR-003`):**
  - Seluruh API editing & read-model untuk Kotlin Jetpack Compose diekspos melalui **UniFFI** (tanpa menulis JNI boilerplate manual):
    - `dispatch_command(cmd: EditCommand) -> Result<StateVersion, EditError>`
    - `get_timeline_snapshot(comp_id: Uuid) -> TimelineReadModel` (daftar track, layer bounds, keyframe markers, magnetic flag, undo/redo availability)
    - `get_layer_inspector(layer_id: Uuid, time_us: i64) -> LayerInspectorReadModel`
    - `register_state_listener(cb: Box<dyn StateChangeCallback>)` → mendorong `StateVersion` baru ke Kotlin `StateFlow` agar Compose langsung recompose.

---

## Sprint 04 — `effect-registry`, `render-plan` & 10 Clean-Room Core GLSL Shaders

### 4.1. Standar Konvensi GLSL Shader (GLES 3.0 `#version 300 es`, Clean-Room `ADR-002` + Single Source `ADR-004`)
- **Clean-Room Policy:** Semua 10 shader inti (dan semua shader fase lanjutan) ditulis **100% dari nol** berdasarkan rumus grafis publik.
- **Single Source of Truth:** File `.frag`/`.vert` di `engine-rs/shaders/` di-embed via `include_str!` ke `effect-registry` dengan tabel `shader_id` tunggal; C++ `Gles3Executor` memuat source shader dari Rust saat init dan men-cache seluruh `GLint` uniform location (menghapus tech debt `glGetUniformLocation` per-frame dari Fase 0!).
- Setiap file shader **WAJIB** mengikuti kontrak uniform standar berikut:

```glsl
#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTex0;        // Input layer / ping-pong FBO
uniform sampler2D uTex1;        // Opsional: Transition clip B / Track Matte / Mask / LUT
uniform vec2 uResolution;       // Backing render width, height (px)
uniform float uTime;            // Detik lokal layer (untuk procedural noise/shake)
uniform float uProgress;        // 0.0..1.0 (untuk transition/preset)
uniform vec4 uParams[4];        // 16 float parameters packed (dari RenderCommand.params[0..15])
```

### 4.2. 10 Core Shader Efek (dengan `ae_match_name` terdaftar sejak Sprint 04)

| ID | Effect ID | `ae_match_name` | Passes | Parameter Inti (`uParams`) |
| :--- | :--- | :--- | :---: | :--- |
| 1 | `color.bcs` | `ADBE Brightness & Contrast 2` | 1 | brightness, contrast, saturation, vibrance |
| 2 | `blur.gaussian` | `ADBE Gaussian Blur 2` | 2 (H+V) | radius_px (auto-scale terhadap preview scale!), repeat_edge_pixels |
| 3 | `light.glow` | `ADBE Glo2` | 3 (thresh+H+V+add) | threshold, radius, intensity, tint_rgba |
| 4 | `key.chroma` | `ADBE Color Key` | 1 | key_color_rgb, similarity, smoothness, spill_suppress |
| 5 | `distort.motion_tile` | `ADBE Motion Tile` | 1 | tile_center_xy, output_w, output_h, mirror_edges, phase |
| 6 | `color.vignette` | *(native)* | 1 | amount, midpoint, roundness, feather, color_rgb |
| 7 | `distort.rgb_split` | *(native)* | 1 | strength, angle_rad, radial_falloff |
| 8 | `distort.shake` | `S_Shake` *(padanan awal)* | 1 | amp_x, amp_y, freq, seed, motion_tile_mirror |
| 9 | `blur.sharpen` | `ADBE Sharpen` | 1 | amount, radius |
| 10 | `color.exposure` | `ADBE Exposure2` | 1 | exposure_ev, offset, gamma |

> [!TIP]
> **Aturan Resolution-Independent Blur & Shake:** Semua efek berbasis pixel (`Gaussian Blur`, `Glow`, `Sharpen`) wajib mengalikan radius dengan rasio `render_width / comp_width` supaya saat **Adaptive Preview Scale** turun ke `540p`, tingkat blur terlihat **100% sama** seperti saat export `1080p`!

### 4.3. `crates/render-plan` (Pipeline Planner v1)
1. Kumpulkan semua layer aktif dimana `layer.in_point_us <= time_us < layer.out_point_us` dan `visible == true`.
2. Evaluasi `TransformComponent` di `time_us` (hitung `Mat4`: `Translate(pos) * RotateZ * RotateY * RotateX * Scale * Translate(-anchor)`).
3. Untuk tiap layer:
   - Jika punya `EffectInstance` aktif: alokasikan 2 slot FBO ping-pong (`slot A`, `slot B`), emit `DrawTexturedQuad` → loop `RunEffectPass` (untuk multi-pass seperti Gaussian Blur H+V, emit 2 `RunEffectPass`).
   - Composite hasil layer ke `CompTargetFbo` (bawah ke atas) dengan `blend_mode` dan `opacity`.
4. Emit `BlitToOutput` ke screen / encoder surface.

---

## Sprint 05 — Android UI v1 (`feature-editor` Compose)

### 5.1. `ViewportCanvas` + Touch Gizmo Controller
- `AndroidView` membungkus `SurfaceView` yang terhubung ke `EngineSession`.
- Layer transparan Compose `Canvas` di atasnya menggambar:
  - Bounding box layer terpilih + 4 sudut scale + handle rotasi + titik anchor.
  - Snap guides (garis magnet tengah X/Y & tepi kanvas saat drag dekat `±8dp`).
  - Gesture `detectTransformGestures` → konversi delta pixel layar ke koordinat komposisi → kirim command `UpdateLayerTransform` dalam 1 transaction!

### 5.2. `UnifiedTimeline` v1 (Compose Canvas 60fps)
- **Sticky Time Ruler** di atas (pinch horizontal untuk zoom `10px/s .. 600px/s`, tap/drag untuk scrub playhead).
- Track 0 (*Primary Spine*) + ikon toggle **Magnetic Mode** (`Magnet ON/OFF`).
- Track `1..N` (Video/Image/Text overlay) di atas track 0, dan Track Audio di bawah track 0.
- Trim handle kiri/kanan pada klip terpilih + tombol cepat **Split di Playhead**, **Delete**, **Duplicate**, **Undo/Redo**.

### 5.3. `QuickInspector` v1 (Progressive Depth)
- Bottom bar kontekstual:
  - Tidak ada seleksi: `[+ Media] [+ Audio] [+ Text] [+ Solid]`.
  - Layer terpilih: `[Split] [Transform] [Effects] [Opacity] [Speed] [Delete]`.
  - Masuk `Transform`: slider X/Y/Scale/Rotation + tombol **Diamond Keyframe (`◆`)** + **Quick Easing Picker** (Linear, Ease In, Ease Out, Ease In-Out, Overshoot).
  - Masuk `Effects`: daftar 10 shader inti, reorder drag, toggle on/off, dan tombol keyframe di setiap slider parameter!

### 5.4. Verification Gate Sprint 03–05
- [ ] `cargo test` meliputi: 20+ test Bezier & AE Speed/Influence (termasuk `dv = 0` & overshoot), test Magnetic Ripple vs Free Track, test Undo/Redo coalescing, dan test `RenderPlan` FBO ping-pong.
- [ ] Semua 10 shader GLSL lulus compile & render test di OpenGL ES 3.0 Android 9 tanpa error log.
- [ ] User bisa menambahkan gambar/solid/teks di HP, menggerakkan gizmo, memberi keyframe + kurva Bezier + 3 efek bertumpuk, dan melihat preview 60fps mulus.
