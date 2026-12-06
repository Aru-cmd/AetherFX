use std::collections::BTreeMap;

use aether_animation::AnimatableProperty;
use aether_core_types::TimeUs;
use aether_scene_model::{EffectInstance, EffectParamValue};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

// Single Source of Truth Shader IDs (ADR-004)
pub const SHADER_ID_BASE_QUAD: u32 = 0;
pub const SHADER_ID_COLOR_BCS: u32 = 1;
pub const SHADER_ID_GAUSSIAN_BLUR: u32 = 2;
pub const SHADER_ID_GLOW_THRESHOLD: u32 = 3;
pub const SHADER_ID_GLOW_COMPOSITE: u32 = 4;
pub const SHADER_ID_CHROMA_KEY: u32 = 5;
pub const SHADER_ID_MOTION_TILE: u32 = 6;
pub const SHADER_ID_VIGNETTE: u32 = 7;
pub const SHADER_ID_RGB_SPLIT: u32 = 8;
pub const SHADER_ID_SHAKE: u32 = 9;
pub const SHADER_ID_SHARPEN: u32 = 10;
pub const SHADER_ID_EXPOSURE: u32 = 11;
pub const SHADER_ID_VIDEO_TONEMAP: u32 = 12;

const COMMON_QUAD_VERT: &str = include_str!("../../../shaders/common_quad.vert");
const BASE_QUAD_FRAG: &str = include_str!("../../../shaders/base_quad.frag");
const FULLSCREEN_FX_VERT: &str = include_str!("../../../shaders/fullscreen_fx.vert");

const COLOR_BCS_FRAG: &str = include_str!("../../../shaders/color_bcs.frag");
const BLUR_GAUSSIAN_FRAG: &str = include_str!("../../../shaders/blur_gaussian.frag");
const LIGHT_GLOW_THRESHOLD_FRAG: &str = include_str!("../../../shaders/light_glow_threshold.frag");
const LIGHT_GLOW_COMPOSITE_FRAG: &str = include_str!("../../../shaders/light_glow_composite.frag");
const KEY_CHROMA_FRAG: &str = include_str!("../../../shaders/key_chroma.frag");
const DISTORT_MOTION_TILE_FRAG: &str = include_str!("../../../shaders/distort_motion_tile.frag");
const COLOR_VIGNETTE_FRAG: &str = include_str!("../../../shaders/color_vignette.frag");
const DISTORT_RGB_SPLIT_FRAG: &str = include_str!("../../../shaders/distort_rgb_split.frag");
const DISTORT_SHAKE_FRAG: &str = include_str!("../../../shaders/distort_shake.frag");
const BLUR_SHARPEN_FRAG: &str = include_str!("../../../shaders/blur_sharpen.frag");
const COLOR_EXPOSURE_FRAG: &str = include_str!("../../../shaders/color_exposure.frag");
const VIDEO_TONEMAP_FRAG: &str = include_str!("../../../shaders/video_tonemap.frag");

#[derive(Debug, Clone, Copy)]
pub struct ShaderProgramSource {
    pub shader_id: u32,
    pub vert_src: &'static str,
    pub frag_src: &'static str,
}

static SHADER_PROGRAMS: [ShaderProgramSource; 13] = [
    ShaderProgramSource {
        shader_id: SHADER_ID_BASE_QUAD,
        vert_src: COMMON_QUAD_VERT,
        frag_src: BASE_QUAD_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_COLOR_BCS,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: COLOR_BCS_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_GAUSSIAN_BLUR,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: BLUR_GAUSSIAN_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_GLOW_THRESHOLD,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: LIGHT_GLOW_THRESHOLD_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_GLOW_COMPOSITE,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: LIGHT_GLOW_COMPOSITE_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_CHROMA_KEY,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: KEY_CHROMA_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_MOTION_TILE,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: DISTORT_MOTION_TILE_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_VIGNETTE,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: COLOR_VIGNETTE_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_RGB_SPLIT,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: DISTORT_RGB_SPLIT_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_SHAKE,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: DISTORT_SHAKE_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_SHARPEN,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: BLUR_SHARPEN_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_EXPOSURE,
        vert_src: FULLSCREEN_FX_VERT,
        frag_src: COLOR_EXPOSURE_FRAG,
    },
    ShaderProgramSource {
        shader_id: SHADER_ID_VIDEO_TONEMAP,
        vert_src: COMMON_QUAD_VERT,
        frag_src: VIDEO_TONEMAP_FRAG,
    },
];

pub fn all_shader_programs() -> &'static [ShaderProgramSource] {
    &SHADER_PROGRAMS
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum EffectCategory {
    Color,
    Blur,
    Light,
    Keying,
    Distort,
}

impl EffectCategory {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Color => "color",
            Self::Blur => "blur",
            Self::Light => "light",
            Self::Keying => "keying",
            Self::Distort => "distort",
        }
    }
}

#[derive(Debug, Clone, Copy)]
pub struct EffectParamSpec {
    pub name: &'static str,
    pub label: &'static str,
    pub default_value: f32,
    pub min_value: f32,
    pub max_value: f32,
}

#[derive(Debug, Clone, Copy)]
pub struct EffectDef {
    pub effect_type_id: &'static str,
    pub display_name: &'static str,
    pub ae_match_name: Option<&'static str>,
    pub category: EffectCategory,
    pub pass_count: u8,
    pub params: &'static [EffectParamSpec],
}

static BCS_PARAMS: [EffectParamSpec; 4] = [
    EffectParamSpec {
        name: "brightness",
        label: "Brightness",
        default_value: 0.0,
        min_value: -1.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "contrast",
        label: "Contrast",
        default_value: 0.0,
        min_value: -1.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "saturation",
        label: "Saturation",
        default_value: 1.0,
        min_value: 0.0,
        max_value: 3.0,
    },
    EffectParamSpec {
        name: "vibrance",
        label: "Vibrance",
        default_value: 0.0,
        min_value: -1.0,
        max_value: 1.0,
    },
];

static GAUSSIAN_PARAMS: [EffectParamSpec; 2] = [
    EffectParamSpec {
        name: "radius_px",
        label: "Blur Radius",
        default_value: 12.0,
        min_value: 0.0,
        max_value: 200.0,
    },
    EffectParamSpec {
        name: "repeat_edge_pixels",
        label: "Repeat Edges",
        default_value: 1.0,
        min_value: 0.0,
        max_value: 1.0,
    },
];

static GLOW_PARAMS: [EffectParamSpec; 7] = [
    EffectParamSpec {
        name: "threshold",
        label: "Threshold",
        default_value: 0.35,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "radius_px",
        label: "Glow Radius",
        default_value: 24.0,
        min_value: 0.0,
        max_value: 200.0,
    },
    EffectParamSpec {
        name: "intensity",
        label: "Intensity",
        default_value: 1.25,
        min_value: 0.0,
        max_value: 5.0,
    },
    EffectParamSpec {
        name: "tint_r",
        label: "Tint R",
        default_value: 1.0,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "tint_g",
        label: "Tint G",
        default_value: 1.0,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "tint_b",
        label: "Tint B",
        default_value: 1.0,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "tint_a",
        label: "Tint A",
        default_value: 1.0,
        min_value: 0.0,
        max_value: 1.0,
    },
];

static CHROMA_PARAMS: [EffectParamSpec; 6] = [
    EffectParamSpec {
        name: "key_r",
        label: "Key R",
        default_value: 0.0,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "key_g",
        label: "Key G",
        default_value: 1.0,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "key_b",
        label: "Key B",
        default_value: 0.0,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "similarity",
        label: "Similarity",
        default_value: 0.32,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "smoothness",
        label: "Smoothness",
        default_value: 0.1,
        min_value: 0.001,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "spill_suppress",
        label: "Spill Suppress",
        default_value: 0.5,
        min_value: 0.0,
        max_value: 1.0,
    },
];

static MOTION_TILE_PARAMS: [EffectParamSpec; 6] = [
    EffectParamSpec {
        name: "tile_center_x",
        label: "Tile Center X",
        default_value: 0.5,
        min_value: -2.0,
        max_value: 3.0,
    },
    EffectParamSpec {
        name: "tile_center_y",
        label: "Tile Center Y",
        default_value: 0.5,
        min_value: -2.0,
        max_value: 3.0,
    },
    EffectParamSpec {
        name: "output_width",
        label: "Output Width",
        default_value: 1.0,
        min_value: 0.1,
        max_value: 5.0,
    },
    EffectParamSpec {
        name: "output_height",
        label: "Output Height",
        default_value: 1.0,
        min_value: 0.1,
        max_value: 5.0,
    },
    EffectParamSpec {
        name: "mirror_edges",
        label: "Mirror Edges",
        default_value: 1.0,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "phase_deg",
        label: "Phase (deg)",
        default_value: 0.0,
        min_value: -360.0,
        max_value: 360.0,
    },
];

static VIGNETTE_PARAMS: [EffectParamSpec; 7] = [
    EffectParamSpec {
        name: "amount",
        label: "Amount",
        default_value: 0.5,
        min_value: -1.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "midpoint",
        label: "Midpoint",
        default_value: 0.5,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "roundness",
        label: "Roundness",
        default_value: 0.5,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "feather",
        label: "Feather",
        default_value: 0.45,
        min_value: 0.01,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "color_r",
        label: "Color R",
        default_value: 0.0,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "color_g",
        label: "Color G",
        default_value: 0.0,
        min_value: 0.0,
        max_value: 1.0,
    },
    EffectParamSpec {
        name: "color_b",
        label: "Color B",
        default_value: 0.0,
        min_value: 0.0,
        max_value: 1.0,
    },
];

static RGB_SPLIT_PARAMS: [EffectParamSpec; 3] = [
    EffectParamSpec {
        name: "strength_px",
        label: "Strength (px)",
        default_value: 10.0,
        min_value: 0.0,
        max_value: 100.0,
    },
    EffectParamSpec {
        name: "angle_rad",
        label: "Angle (rad)",
        default_value: 0.0,
        min_value: -std::f32::consts::PI,
        max_value: std::f32::consts::PI,
    },
    EffectParamSpec {
        name: "radial_falloff",
        label: "Radial Falloff",
        default_value: 0.0,
        min_value: 0.0,
        max_value: 1.0,
    },
];

static SHAKE_PARAMS: [EffectParamSpec; 5] = [
    EffectParamSpec {
        name: "amp_x_px",
        label: "Amp X (px)",
        default_value: 18.0,
        min_value: 0.0,
        max_value: 200.0,
    },
    EffectParamSpec {
        name: "amp_y_px",
        label: "Amp Y (px)",
        default_value: 18.0,
        min_value: 0.0,
        max_value: 200.0,
    },
    EffectParamSpec {
        name: "freq_hz",
        label: "Frequency (Hz)",
        default_value: 6.0,
        min_value: 0.0,
        max_value: 30.0,
    },
    EffectParamSpec {
        name: "seed",
        label: "Seed",
        default_value: 1.0,
        min_value: 0.0,
        max_value: 1000.0,
    },
    EffectParamSpec {
        name: "motion_tile_mirror",
        label: "Mirror Edges",
        default_value: 1.0,
        min_value: 0.0,
        max_value: 1.0,
    },
];

static SHARPEN_PARAMS: [EffectParamSpec; 2] = [
    EffectParamSpec {
        name: "amount",
        label: "Amount",
        default_value: 0.75,
        min_value: 0.0,
        max_value: 3.0,
    },
    EffectParamSpec {
        name: "radius_px",
        label: "Radius (px)",
        default_value: 1.0,
        min_value: 0.25,
        max_value: 10.0,
    },
];

static EXPOSURE_PARAMS: [EffectParamSpec; 3] = [
    EffectParamSpec {
        name: "exposure_ev",
        label: "Exposure (EV)",
        default_value: 0.0,
        min_value: -10.0,
        max_value: 10.0,
    },
    EffectParamSpec {
        name: "offset",
        label: "Offset",
        default_value: 0.0,
        min_value: -0.5,
        max_value: 0.5,
    },
    EffectParamSpec {
        name: "gamma",
        label: "Gamma",
        default_value: 1.0,
        min_value: 0.1,
        max_value: 4.0,
    },
];

static CORE_EFFECTS: [EffectDef; 10] = [
    EffectDef {
        effect_type_id: "color.bcs",
        display_name: "Brightness & Contrast",
        ae_match_name: Some("ADBE Brightness & Contrast 2"),
        category: EffectCategory::Color,
        pass_count: 1,
        params: &BCS_PARAMS,
    },
    EffectDef {
        effect_type_id: "blur.gaussian",
        display_name: "Gaussian Blur",
        ae_match_name: Some("ADBE Gaussian Blur 2"),
        category: EffectCategory::Blur,
        pass_count: 2,
        params: &GAUSSIAN_PARAMS,
    },
    EffectDef {
        effect_type_id: "light.glow",
        display_name: "Glow",
        ae_match_name: Some("ADBE Glo2"),
        category: EffectCategory::Light,
        pass_count: 3,
        params: &GLOW_PARAMS,
    },
    EffectDef {
        effect_type_id: "key.chroma",
        display_name: "Chroma Key",
        ae_match_name: Some("ADBE Color Key"),
        category: EffectCategory::Keying,
        pass_count: 1,
        params: &CHROMA_PARAMS,
    },
    EffectDef {
        effect_type_id: "distort.motion_tile",
        display_name: "Motion Tile",
        ae_match_name: Some("ADBE Motion Tile"),
        category: EffectCategory::Distort,
        pass_count: 1,
        params: &MOTION_TILE_PARAMS,
    },
    EffectDef {
        effect_type_id: "color.vignette",
        display_name: "Vignette",
        ae_match_name: None,
        category: EffectCategory::Color,
        pass_count: 1,
        params: &VIGNETTE_PARAMS,
    },
    EffectDef {
        effect_type_id: "distort.rgb_split",
        display_name: "RGB Split",
        ae_match_name: None,
        category: EffectCategory::Distort,
        pass_count: 1,
        params: &RGB_SPLIT_PARAMS,
    },
    EffectDef {
        effect_type_id: "distort.shake",
        display_name: "Shake",
        ae_match_name: Some("S_Shake"),
        category: EffectCategory::Distort,
        pass_count: 1,
        params: &SHAKE_PARAMS,
    },
    EffectDef {
        effect_type_id: "blur.sharpen",
        display_name: "Sharpen",
        ae_match_name: Some("ADBE Sharpen"),
        category: EffectCategory::Blur,
        pass_count: 1,
        params: &SHARPEN_PARAMS,
    },
    EffectDef {
        effect_type_id: "color.exposure",
        display_name: "Exposure",
        ae_match_name: Some("ADBE Exposure2"),
        category: EffectCategory::Color,
        pass_count: 1,
        params: &EXPOSURE_PARAMS,
    },
];

pub fn all_effects() -> &'static [EffectDef] {
    &CORE_EFFECTS
}

pub fn find_effect_by_id(effect_type_id: &str) -> Option<&'static EffectDef> {
    CORE_EFFECTS
        .iter()
        .find(|def| def.effect_type_id == effect_type_id)
}

pub fn find_effect_by_ae_match_name(ae_match_name: &str) -> Option<&'static EffectDef> {
    CORE_EFFECTS
        .iter()
        .find(|def| def.ae_match_name == Some(ae_match_name))
}

pub fn instantiate_default_effect(effect_type_id: &str) -> Option<EffectInstance> {
    let def = find_effect_by_id(effect_type_id)?;
    let mut params = BTreeMap::new();
    for spec in def.params {
        params.insert(
            spec.name.to_owned(),
            EffectParamValue::Float(AnimatableProperty::new_static(
                spec.name,
                None,
                spec.default_value,
            )),
        );
    }
    Some(EffectInstance {
        id: Uuid::new_v4(),
        effect_type_id: def.effect_type_id.to_owned(),
        ae_match_name: def.ae_match_name.map(str::to_owned),
        enabled: true,
        is_unsupported_placeholder: false,
        params,
    })
}

#[derive(Debug, Clone)]
pub enum PlannedEffectTopology {
    /// Standard 1-pass or multi-pass sequential ping-pong chain (e.g. BCS, Gaussian H+V).
    Sequential(Vec<PlannedEffectPass>),
    /// 3-pass Glow pipeline: Threshold (orig -> C) -> Blur H (C -> B) -> Blur V + Add orig (B + aux=orig -> C).
    Glow3Pass {
        threshold: PlannedEffectPass,
        blur_h: PlannedEffectPass,
        composite_v: PlannedEffectPass,
    },
}

#[derive(Debug, Clone, Copy)]
pub struct PlannedEffectPass {
    pub shader_id: u32,
    pub params: [f32; 16],
}

fn eval_f32(effect: &EffectInstance, name: &str, local_time_us: TimeUs, default: f32) -> f32 {
    match effect.params.get(name) {
        Some(EffectParamValue::Float(prop)) => prop.evaluate(local_time_us),
        Some(EffectParamValue::Bool(b)) => {
            if *b {
                1.0
            } else {
                0.0
            }
        }
        _ => default,
    }
}

/// Evaluates an `EffectInstance` at `local_time_us`, scaling pixel-based radii by
/// `render_scale = render_width / comp_width` so adaptive 540p preview matches 1080p export.
pub fn plan_effect_instance(
    effect: &EffectInstance,
    local_time_us: TimeUs,
    render_scale: f32,
) -> Option<PlannedEffectTopology> {
    if !effect.enabled || effect.is_unsupported_placeholder {
        return None;
    }
    let scale = render_scale.max(0.05);

    match effect.effect_type_id.as_str() {
        "color.bcs" => {
            let mut p = [0.0f32; 16];
            p[0] = eval_f32(effect, "brightness", local_time_us, 0.0);
            p[1] = eval_f32(effect, "contrast", local_time_us, 0.0);
            p[2] = eval_f32(effect, "saturation", local_time_us, 1.0);
            p[3] = eval_f32(effect, "vibrance", local_time_us, 0.0);
            Some(PlannedEffectTopology::Sequential(vec![PlannedEffectPass {
                shader_id: SHADER_ID_COLOR_BCS,
                params: p,
            }]))
        }
        "blur.gaussian" => {
            let radius = eval_f32(effect, "radius_px", local_time_us, 12.0) * scale;
            let repeat = eval_f32(effect, "repeat_edge_pixels", local_time_us, 1.0);
            let mut ph = [0.0f32; 16];
            ph[0] = radius;
            ph[1] = repeat;
            ph[2] = 1.0;
            ph[3] = 0.0;
            let mut pv = [0.0f32; 16];
            pv[0] = radius;
            pv[1] = repeat;
            pv[2] = 0.0;
            pv[3] = 1.0;
            Some(PlannedEffectTopology::Sequential(vec![
                PlannedEffectPass {
                    shader_id: SHADER_ID_GAUSSIAN_BLUR,
                    params: ph,
                },
                PlannedEffectPass {
                    shader_id: SHADER_ID_GAUSSIAN_BLUR,
                    params: pv,
                },
            ]))
        }
        "light.glow" => {
            let threshold = eval_f32(effect, "threshold", local_time_us, 0.35);
            let radius = eval_f32(effect, "radius_px", local_time_us, 24.0) * scale;
            let intensity = eval_f32(effect, "intensity", local_time_us, 1.25);
            let tint_r = eval_f32(effect, "tint_r", local_time_us, 1.0);
            let tint_g = eval_f32(effect, "tint_g", local_time_us, 1.0);
            let tint_b = eval_f32(effect, "tint_b", local_time_us, 1.0);
            let tint_a = eval_f32(effect, "tint_a", local_time_us, 1.0);

            let mut p_thresh = [0.0f32; 16];
            p_thresh[0] = threshold;
            p_thresh[1] = 0.15;

            let mut p_h = [0.0f32; 16];
            p_h[0] = radius;
            p_h[1] = 1.0;
            p_h[2] = 1.0;
            p_h[3] = 0.0;

            let mut p_comp = [0.0f32; 16];
            p_comp[0] = radius;
            p_comp[1] = intensity;
            p_comp[2] = 0.0;
            p_comp[3] = 1.0;
            p_comp[4] = tint_r;
            p_comp[5] = tint_g;
            p_comp[6] = tint_b;
            p_comp[7] = tint_a;

            Some(PlannedEffectTopology::Glow3Pass {
                threshold: PlannedEffectPass {
                    shader_id: SHADER_ID_GLOW_THRESHOLD,
                    params: p_thresh,
                },
                blur_h: PlannedEffectPass {
                    shader_id: SHADER_ID_GAUSSIAN_BLUR,
                    params: p_h,
                },
                composite_v: PlannedEffectPass {
                    shader_id: SHADER_ID_GLOW_COMPOSITE,
                    params: p_comp,
                },
            })
        }
        "key.chroma" => {
            let mut p = [0.0f32; 16];
            p[0] = eval_f32(effect, "key_r", local_time_us, 0.0);
            p[1] = eval_f32(effect, "key_g", local_time_us, 1.0);
            p[2] = eval_f32(effect, "key_b", local_time_us, 0.0);
            p[3] = eval_f32(effect, "similarity", local_time_us, 0.32);
            p[4] = eval_f32(effect, "smoothness", local_time_us, 0.1);
            p[5] = eval_f32(effect, "spill_suppress", local_time_us, 0.5);
            Some(PlannedEffectTopology::Sequential(vec![PlannedEffectPass {
                shader_id: SHADER_ID_CHROMA_KEY,
                params: p,
            }]))
        }
        "distort.motion_tile" => {
            let mut p = [0.0f32; 16];
            p[0] = eval_f32(effect, "tile_center_x", local_time_us, 0.5);
            p[1] = eval_f32(effect, "tile_center_y", local_time_us, 0.5);
            p[2] = eval_f32(effect, "output_width", local_time_us, 1.0);
            p[3] = eval_f32(effect, "output_height", local_time_us, 1.0);
            p[4] = eval_f32(effect, "mirror_edges", local_time_us, 1.0);
            p[5] = eval_f32(effect, "phase_deg", local_time_us, 0.0);
            Some(PlannedEffectTopology::Sequential(vec![PlannedEffectPass {
                shader_id: SHADER_ID_MOTION_TILE,
                params: p,
            }]))
        }
        "color.vignette" => {
            let mut p = [0.0f32; 16];
            p[0] = eval_f32(effect, "amount", local_time_us, 0.5);
            p[1] = eval_f32(effect, "midpoint", local_time_us, 0.5);
            p[2] = eval_f32(effect, "roundness", local_time_us, 0.5);
            p[3] = eval_f32(effect, "feather", local_time_us, 0.45);
            p[4] = eval_f32(effect, "color_r", local_time_us, 0.0);
            p[5] = eval_f32(effect, "color_g", local_time_us, 0.0);
            p[6] = eval_f32(effect, "color_b", local_time_us, 0.0);
            p[7] = 1.0;
            Some(PlannedEffectTopology::Sequential(vec![PlannedEffectPass {
                shader_id: SHADER_ID_VIGNETTE,
                params: p,
            }]))
        }
        "distort.rgb_split" => {
            let mut p = [0.0f32; 16];
            p[0] = eval_f32(effect, "strength_px", local_time_us, 10.0) * scale;
            p[1] = eval_f32(effect, "angle_rad", local_time_us, 0.0);
            p[2] = eval_f32(effect, "radial_falloff", local_time_us, 0.0);
            Some(PlannedEffectTopology::Sequential(vec![PlannedEffectPass {
                shader_id: SHADER_ID_RGB_SPLIT,
                params: p,
            }]))
        }
        "distort.shake" => {
            let mut p = [0.0f32; 16];
            p[0] = eval_f32(effect, "amp_x_px", local_time_us, 18.0) * scale;
            p[1] = eval_f32(effect, "amp_y_px", local_time_us, 18.0) * scale;
            p[2] = eval_f32(effect, "freq_hz", local_time_us, 6.0);
            p[3] = eval_f32(effect, "seed", local_time_us, 1.0);
            p[4] = eval_f32(effect, "motion_tile_mirror", local_time_us, 1.0);
            Some(PlannedEffectTopology::Sequential(vec![PlannedEffectPass {
                shader_id: SHADER_ID_SHAKE,
                params: p,
            }]))
        }
        "blur.sharpen" => {
            let mut p = [0.0f32; 16];
            p[0] = eval_f32(effect, "amount", local_time_us, 0.75);
            p[1] = eval_f32(effect, "radius_px", local_time_us, 1.0) * scale;
            Some(PlannedEffectTopology::Sequential(vec![PlannedEffectPass {
                shader_id: SHADER_ID_SHARPEN,
                params: p,
            }]))
        }
        "color.exposure" => {
            let mut p = [0.0f32; 16];
            p[0] = eval_f32(effect, "exposure_ev", local_time_us, 0.0);
            p[1] = eval_f32(effect, "offset", local_time_us, 0.0);
            p[2] = eval_f32(effect, "gamma", local_time_us, 1.0);
            Some(PlannedEffectTopology::Sequential(vec![PlannedEffectPass {
                shader_id: SHADER_ID_EXPOSURE,
                params: p,
            }]))
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn all_13_clean_room_shaders_start_with_gles3_version_directive() {
        let progs = all_shader_programs();
        assert_eq!(progs.len(), 13);
        for (idx, p) in progs.iter().enumerate() {
            assert_eq!(p.shader_id, idx as u32);
            assert!(
                p.vert_src.starts_with("#version 300 es"),
                "shader {} vert missing #version 300 es",
                p.shader_id
            );
            assert!(
                p.frag_src.starts_with("#version 300 es"),
                "shader {} frag missing #version 300 es",
                p.shader_id
            );
            assert!(
                p.frag_src.contains("precision highp float;"),
                "shader {} frag missing precision qualifier",
                p.shader_id
            );
        }
    }

    #[test]
    fn all_10_core_effects_register_canonical_ae_match_names_and_instantiate() {
        assert_eq!(all_effects().len(), 10);
        assert_eq!(
            find_effect_by_ae_match_name("ADBE Gaussian Blur 2")
                .unwrap()
                .effect_type_id,
            "blur.gaussian"
        );
        assert_eq!(
            find_effect_by_ae_match_name("ADBE Glo2")
                .unwrap()
                .effect_type_id,
            "light.glow"
        );
        assert_eq!(
            find_effect_by_ae_match_name("S_Shake")
                .unwrap()
                .effect_type_id,
            "distort.shake"
        );

        for def in all_effects() {
            let inst = instantiate_default_effect(def.effect_type_id).unwrap();
            let topo = plan_effect_instance(&inst, TimeUs::ZERO, 1.0).unwrap();
            match topo {
                PlannedEffectTopology::Sequential(passes) => {
                    assert_eq!(passes.len(), usize::from(def.pass_count));
                }
                PlannedEffectTopology::Glow3Pass { .. } => {
                    assert_eq!(def.pass_count, 3);
                }
            }
        }
    }

    #[test]
    fn resolution_independent_blur_scales_radius_linearly_for_540p_preview() {
        let inst = instantiate_default_effect("blur.gaussian").unwrap();
        let full = plan_effect_instance(&inst, TimeUs::ZERO, 1.0).unwrap();
        let half = plan_effect_instance(&inst, TimeUs::ZERO, 0.5).unwrap();
        let (
            PlannedEffectTopology::Sequential(f_passes),
            PlannedEffectTopology::Sequential(h_passes),
        ) = (full, half)
        else {
            panic!("expected sequential gaussian passes");
        };
        assert!((f_passes[0].params[0] - 12.0).abs() < 1e-5);
        assert!((h_passes[0].params[0] - 6.0).abs() < 1e-5);
        assert!((h_passes[1].params[0] - 6.0).abs() < 1e-5);
    }
}
