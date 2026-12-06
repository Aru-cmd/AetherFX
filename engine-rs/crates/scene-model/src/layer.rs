use std::collections::BTreeMap;

use aether_animation::AnimatableProperty;
use aether_core_types::TimeUs;
use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::transform::{PositionProp, TransformComponent};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum TextAlign {
    Left,
    #[default]
    Center,
    Right,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TextStroke {
    pub color: [f32; 4],
    pub width: f32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TextShadow {
    pub color: [f32; 4],
    pub offset: [f32; 2],
    pub blur_radius: f32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct VectorVertex {
    pub pos: [f32; 2],
    pub in_tangent: [f32; 2],
    pub out_tangent: [f32; 2],
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct VectorPath {
    pub closed: bool,
    pub vertices: Vec<VectorVertex>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub enum Paint {
    Solid([f32; 4]),
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct StrokeStyle {
    pub color: [f32; 4],
    pub width: f32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum MaskMode {
    #[default]
    Add,
    Subtract,
    Intersect,
    Difference,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct MaskPath {
    pub id: Uuid,
    pub name: String,
    pub mode: MaskMode,
    pub inverted: bool,
    pub path: VectorPath,
    pub feather: AnimatableProperty<f32>,
    pub opacity: AnimatableProperty<f32>,
    pub expansion: AnimatableProperty<f32>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum TrackMatteMode {
    #[default]
    None,
    Alpha,
    AlphaInverted,
    Luma,
    LumaInverted,
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
pub struct TrackMatteConfig {
    pub mode: TrackMatteMode,
    pub matte_layer_id: Option<Uuid>,
}

/// Canonical 14 blend modes matching `RenderCommand::blend_mode` (`0..=13`).
#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum LayerBlendMode {
    #[default]
    Normal = 0,
    Multiply = 1,
    Screen = 2,
    Overlay = 3,
    Darken = 4,
    Lighten = 5,
    ColorDodge = 6,
    ColorBurn = 7,
    HardLight = 8,
    SoftLight = 9,
    Difference = 10,
    Exclusion = 11,
    Add = 12,
    Subtract = 13,
}

impl LayerBlendMode {
    pub fn from_u8(val: u8) -> Option<Self> {
        match val {
            0 => Some(Self::Normal),
            1 => Some(Self::Multiply),
            2 => Some(Self::Screen),
            3 => Some(Self::Overlay),
            4 => Some(Self::Darken),
            5 => Some(Self::Lighten),
            6 => Some(Self::ColorDodge),
            7 => Some(Self::ColorBurn),
            8 => Some(Self::HardLight),
            9 => Some(Self::SoftLight),
            10 => Some(Self::Difference),
            11 => Some(Self::Exclusion),
            12 => Some(Self::Add),
            13 => Some(Self::Subtract),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub enum EffectParamValue {
    Float(AnimatableProperty<f32>),
    Vec2(AnimatableProperty<[f32; 2]>),
    Vec3(AnimatableProperty<[f32; 3]>),
    Color(AnimatableProperty<[f32; 4]>),
    Bool(bool),
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EffectInstance {
    pub id: Uuid,
    pub effect_type_id: String,
    pub ae_match_name: Option<String>,
    pub enabled: bool,
    pub is_unsupported_placeholder: bool,
    pub params: BTreeMap<String, EffectParamValue>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub enum LayerSource {
    Video {
        asset_id: Uuid,
        source_in_us: TimeUs,
        speed: f64,
        reversed: bool,
    },
    Image {
        asset_id: Uuid,
    },
    Audio {
        asset_id: Uuid,
        source_in_us: TimeUs,
        speed: f64,
        muted: bool,
    },
    Text {
        content: String,
        font_id: Option<Uuid>,
        font_size: f32,
        color: [f32; 4],
        align: TextAlign,
        stroke: Option<TextStroke>,
        shadow: Option<TextShadow>,
    },
    Solid {
        color: [f32; 4],
        width: u32,
        height: u32,
    },
    VectorShape {
        paths: Vec<VectorPath>,
        fill: Option<Paint>,
        stroke: Option<StrokeStyle>,
    },
    Precomp {
        comp_id: Uuid,
        collapse_transforms: bool,
    },
    NullObject,
    Adjustment,
    Camera25D {
        fov_deg: AnimatableProperty<f32>,
        point_of_interest: Option<Box<PositionProp>>,
    },
}

impl LayerSource {
    pub fn kind_label(&self) -> &'static str {
        match self {
            Self::Video { .. } => "video",
            Self::Image { .. } => "image",
            Self::Audio { .. } => "audio",
            Self::Text { .. } => "text",
            Self::Solid { .. } => "solid",
            Self::VectorShape { .. } => "vector_shape",
            Self::Precomp { .. } => "precomp",
            Self::NullObject => "null",
            Self::Adjustment => "adjustment",
            Self::Camera25D { .. } => "camera_25d",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Layer {
    pub id: Uuid,
    pub name: String,
    pub source: LayerSource,
    /// `0` = Primary Spine Track, `> 0` = overlay tracks above spine, `< 0` = audio tracks below.
    pub track_index: i32,
    /// Optional Magnetic Mode anchor to a Primary Spine layer (`track_index == 0`).
    pub anchored_to_layer_id: Option<Uuid>,
    /// Optional transform hierarchy parent layer.
    pub parent_layer_id: Option<Uuid>,
    pub visible: bool,
    pub locked: bool,
    pub is_3d_layer: bool,
    /// Origin of layer-local `t = 0` on the composition timeline.
    pub start_time_us: TimeUs,
    /// Inclusive visible start on the composition timeline.
    pub in_point_us: TimeUs,
    /// Exclusive visible end on the composition timeline.
    pub out_point_us: TimeUs,
    pub blend_mode: LayerBlendMode,
    pub track_matte: TrackMatteConfig,
    pub transform: TransformComponent,
    pub time_remap: Option<AnimatableProperty<f64>>,
    pub masks: Vec<MaskPath>,
    pub effects: Vec<EffectInstance>,
}

impl Layer {
    pub fn new(
        name: impl Into<String>,
        source: LayerSource,
        track_index: i32,
        in_point_us: TimeUs,
        out_point_us: TimeUs,
    ) -> Self {
        Self {
            id: Uuid::new_v4(),
            name: name.into(),
            source,
            track_index,
            anchored_to_layer_id: None,
            parent_layer_id: None,
            visible: true,
            locked: false,
            is_3d_layer: false,
            start_time_us: in_point_us,
            in_point_us,
            out_point_us,
            blend_mode: LayerBlendMode::Normal,
            track_matte: TrackMatteConfig::default(),
            transform: TransformComponent::default(),
            time_remap: None,
            masks: Vec::new(),
            effects: Vec::new(),
        }
    }

    #[inline]
    pub fn is_active_at(&self, comp_time_us: TimeUs) -> bool {
        self.visible && self.in_point_us <= comp_time_us && comp_time_us < self.out_point_us
    }

    #[inline]
    pub fn duration_us(&self) -> TimeUs {
        TimeUs((self.out_point_us.0 - self.in_point_us.0).max(0))
    }

    #[inline]
    pub fn comp_to_local_time(&self, comp_time_us: TimeUs) -> TimeUs {
        TimeUs(comp_time_us.0 - self.start_time_us.0)
    }

    #[inline]
    pub fn local_to_comp_time(&self, local_time_us: TimeUs) -> TimeUs {
        TimeUs(self.start_time_us.0 + local_time_us.0)
    }
}
