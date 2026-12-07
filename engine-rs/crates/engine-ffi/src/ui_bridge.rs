use std::sync::Arc;

use aether_animation::{AnimatableProperty, InterpolationType, Keyframe};
use aether_core_types::{Rational, TimeUs};
use aether_effect_registry::{all_effects, instantiate_default_effect};
use aether_history::{EditCommand, EditDomainError, HistoryManager};
use aether_scene_model::{
    uuid_to_key56, AssetKind, EffectParamValue, Layer, LayerSource, MediaAsset, PositionProp,
    Project, TextAlign, TransformComponent, VideoColorSpace, VideoTransferFunc,
    AEFX_SCHEMA_VERSION,
};
use thiserror::Error;
use uuid::Uuid;

use crate::core::EngineCore;
use crate::EngineHandle;

#[derive(Debug, Error, uniffi::Error)]
pub enum EditError {
    #[error("invalid UUID: {value}")]
    InvalidUuid { value: String },
    #[error("edit failed: {reason}")]
    Domain { reason: String },
}

impl From<EditDomainError> for EditError {
    fn from(err: EditDomainError) -> Self {
        Self::Domain {
            reason: err.to_string(),
        }
    }
}

#[uniffi::export(with_foreign)]
pub trait StateChangeCallback: Send + Sync {
    fn on_state_changed(&self, state_version: i64);
}

#[derive(Debug, Clone, Copy, uniffi::Record)]
pub struct Vec3Dto {
    pub x: f32,
    pub y: f32,
    pub z: f32,
}

impl Vec3Dto {
    fn from_arr(v: [f32; 3]) -> Self {
        Self {
            x: v[0],
            y: v[1],
            z: v[2],
        }
    }

    fn into_arr(self) -> [f32; 3] {
        [self.x, self.y, self.z]
    }
}

#[derive(Debug, Clone, Copy, uniffi::Record)]
pub struct RgbaDto {
    pub r: f32,
    pub g: f32,
    pub b: f32,
    pub a: f32,
}

impl RgbaDto {
    fn into_arr(self) -> [f32; 4] {
        [self.r, self.g, self.b, self.a]
    }
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum UiInterpolation {
    Hold,
    Linear,
    CubicBezier {
        out_x: f32,
        out_y: f32,
        in_x: f32,
        in_y: f32,
    },
    AeTemporalEase {
        out_speed: f64,
        out_influence: f64,
        in_speed: f64,
        in_influence: f64,
    },
}

impl From<UiInterpolation> for InterpolationType {
    fn from(val: UiInterpolation) -> Self {
        match val {
            UiInterpolation::Hold => Self::Hold,
            UiInterpolation::Linear => Self::Linear,
            UiInterpolation::CubicBezier {
                out_x,
                out_y,
                in_x,
                in_y,
            } => Self::CubicBezier {
                out_x,
                out_y,
                in_x,
                in_y,
            },
            UiInterpolation::AeTemporalEase {
                out_speed,
                out_influence,
                in_speed,
                in_influence,
            } => Self::AeTemporalEase {
                out_speed,
                out_influence,
                in_speed,
                in_influence,
            },
        }
    }
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum UiEditCommand {
    SetCompMagnetic {
        comp_id: String,
        magnetic: bool,
    },
    AddSolidLayer {
        comp_id: String,
        name: String,
        track_index: i32,
        in_point_us: i64,
        out_point_us: i64,
        color: RgbaDto,
    },
    AddTextLayer {
        comp_id: String,
        text: String,
        track_index: i32,
        in_point_us: i64,
        out_point_us: i64,
        font_size: f32,
        color: RgbaDto,
    },
    AddMediaPlaceholderLayer {
        comp_id: String,
        name: String,
        is_video: bool,
        track_index: i32,
        in_point_us: i64,
        out_point_us: i64,
    },
    AddAudioClipLayer {
        comp_id: String,
        name: String,
        track_index: i32,
        in_point_us: i64,
        out_point_us: i64,
    },
    AddAdjustmentLayer {
        comp_id: String,
        name: String,
        track_index: i32,
        in_point_us: i64,
        out_point_us: i64,
    },
    SetLayerSpeed {
        comp_id: String,
        layer_id: String,
        speed: f64,
    },
    SetLayerReversed {
        comp_id: String,
        layer_id: String,
        reversed: bool,
    },
    SetLayerVisibility {
        comp_id: String,
        layer_id: String,
        visible: bool,
    },
    DeleteLayer {
        comp_id: String,
        layer_id: String,
    },
    MoveLayer {
        comp_id: String,
        layer_id: String,
        new_track_index: i32,
        new_in_point_us: i64,
    },
    TrimLayer {
        comp_id: String,
        layer_id: String,
        new_in_point_us: i64,
        new_out_point_us: i64,
    },
    SplitLayer {
        comp_id: String,
        layer_id: String,
        split_time_us: i64,
    },
    DuplicateLayer {
        comp_id: String,
        layer_id: String,
    },
    SetLayerPosition {
        comp_id: String,
        layer_id: String,
        position: Vec3Dto,
        keyframe_time_us: Option<i64>,
        easing: UiInterpolation,
    },
    SetLayerScale {
        comp_id: String,
        layer_id: String,
        scale: Vec3Dto,
        keyframe_time_us: Option<i64>,
        easing: UiInterpolation,
    },
    SetLayerRotation {
        comp_id: String,
        layer_id: String,
        rotation: Vec3Dto,
        keyframe_time_us: Option<i64>,
        easing: UiInterpolation,
    },
    SetLayerOpacity {
        comp_id: String,
        layer_id: String,
        opacity: f32,
        keyframe_time_us: Option<i64>,
        easing: UiInterpolation,
    },
    SetSeparatedPosition {
        comp_id: String,
        layer_id: String,
        separated: bool,
    },
    RemoveKeyframe {
        comp_id: String,
        layer_id: String,
        property_name: String,
        keyframe_id: String,
    },
    AddLayerEffect {
        comp_id: String,
        layer_id: String,
        effect_type_id: String,
    },
    RemoveLayerEffect {
        comp_id: String,
        layer_id: String,
        effect_id: String,
    },
    SetLayerEffectEnabled {
        comp_id: String,
        layer_id: String,
        effect_id: String,
        enabled: bool,
    },
    SetLayerEffectFloatParam {
        comp_id: String,
        layer_id: String,
        effect_id: String,
        param_name: String,
        value: f32,
        keyframe_time_us: Option<i64>,
        easing: UiInterpolation,
    },
    ReorderLayerEffect {
        comp_id: String,
        layer_id: String,
        from_index: i32,
        to_index: i32,
    },
    RemoveLayerEffectKeyframe {
        comp_id: String,
        layer_id: String,
        effect_id: String,
        param_name: String,
        keyframe_id: String,
    },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EffectParamDto {
    pub name: String,
    pub label: String,
    pub default_value: f32,
    pub min_value: f32,
    pub max_value: f32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EffectCatalogEntryDto {
    pub effect_type_id: String,
    pub display_name: String,
    pub ae_match_name: Option<String>,
    pub category: String,
    pub pass_count: i32,
    pub params: Vec<EffectParamDto>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EffectParamValueDto {
    pub name: String,
    pub value: f32,
    pub keyframe_count: i32,
    pub keyframes: Vec<KeyframeSummaryDto>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EffectInstanceSummaryDto {
    pub effect_id: String,
    pub effect_type_id: String,
    pub ae_match_name: Option<String>,
    pub enabled: bool,
    pub params: Vec<EffectParamValueDto>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TimelineLayerSummary {
    pub layer_id: String,
    pub name: String,
    pub layer_kind: String,
    pub asset_key56: Option<i64>,
    pub reversed: bool,
    pub track_index: i32,
    pub in_point_us: i64,
    pub out_point_us: i64,
    pub visible: bool,
    pub locked: bool,
    pub keyframe_times_us: Vec<i64>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TimelineReadModel {
    pub state_version: i64,
    pub comp_id: String,
    pub comp_name: String,
    pub width: i32,
    pub height: i32,
    pub fps_num: i32,
    pub fps_den: i32,
    pub duration_us: i64,
    pub magnetic_primary_track: bool,
    pub can_undo: bool,
    pub can_redo: bool,
    pub layers: Vec<TimelineLayerSummary>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct KeyframeSummaryDto {
    pub keyframe_id: String,
    pub time_us: i64,
    pub interp_kind: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LayerInspectorReadModel {
    pub state_version: i64,
    pub layer_id: String,
    pub name: String,
    pub layer_kind: String,
    pub asset_key56: Option<i64>,
    pub track_index: i32,
    pub visible: bool,
    pub reversed: bool,
    pub source_width: i32,
    pub source_height: i32,
    pub blend_mode_index: i32,
    pub position_separated: bool,
    pub intrinsic_width: f32,
    pub intrinsic_height: f32,
    pub speed: f64,
    pub anchor: Vec3Dto,
    pub position: Vec3Dto,
    pub scale: Vec3Dto,
    pub rotation: Vec3Dto,
    pub opacity: f32,
    pub position_keyframes: Vec<KeyframeSummaryDto>,
    pub scale_keyframes: Vec<KeyframeSummaryDto>,
    pub rotation_keyframes: Vec<KeyframeSummaryDto>,
    pub opacity_keyframes: Vec<KeyframeSummaryDto>,
    pub effects: Vec<EffectInstanceSummaryDto>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct MediaImportSpec {
    pub comp_id: String,
    pub uri: String,
    pub display_name: String,
    pub kind: String,
    pub track_index: i32,
    pub in_point_us: i64,
    pub duration_us: i64,
    pub width: i32,
    pub height: i32,
    pub color_space: i32,
    pub transfer_func: i32,
    pub has_audio: bool,
    pub rotation_deg: i32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct RegisteredAssetDto {
    pub asset_id: String,
    pub asset_key56: i64,
    pub layer_id: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct AssetBindingDto {
    pub asset_id: String,
    pub asset_key56: i64,
    pub uri: String,
    pub kind: String,
    pub has_audio: bool,
    pub width: i32,
    pub height: i32,
}

#[derive(uniffi::Object)]
pub struct AetherEngine {
    pub(crate) core: Arc<EngineCore>,
}

#[uniffi::export]
impl AetherEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            core: Arc::new(EngineCore::new()),
        })
    }

    /// Creates a C-ABI `*mut EngineHandle` sharing the exact same `Arc<EngineCore>` for
    /// C++ RenderHAL (`NativeSession`). Must be released via `engine_destroy`.
    pub fn create_render_handle(&self) -> i64 {
        let handle = Box::new(EngineHandle {
            core: Arc::clone(&self.core),
        });
        Box::into_raw(handle) as usize as i64
    }

    pub fn get_state_version(&self) -> i64 {
        self.core.snapshot.load().state_version
    }

    pub fn get_root_comp_id(&self) -> String {
        self.core.snapshot.load().project.root_comp_id.to_string()
    }

    pub fn list_effect_catalog(&self) -> Vec<EffectCatalogEntryDto> {
        all_effects()
            .iter()
            .map(|def| EffectCatalogEntryDto {
                effect_type_id: def.effect_type_id.to_owned(),
                display_name: def.display_name.to_owned(),
                ae_match_name: def.ae_match_name.map(str::to_owned),
                category: def.category.as_str().to_owned(),
                pass_count: i32::from(def.pass_count),
                params: def
                    .params
                    .iter()
                    .map(|p| EffectParamDto {
                        name: p.name.to_owned(),
                        label: p.label.to_owned(),
                        default_value: p.default_value,
                        min_value: p.min_value,
                        max_value: p.max_value,
                    })
                    .collect(),
            })
            .collect()
    }

    pub fn begin_transaction(&self, label: String) {
        self.core.editor.lock().history.begin_transaction(label);
    }

    pub fn commit_transaction(&self) -> i64 {
        let result = self.core.mutate(|ctrl| {
            ctrl.history.commit_transaction();
            Ok(())
        });
        result.unwrap_or_else(|_| self.get_state_version())
    }

    pub fn cancel_transaction(&self) -> Result<i64, EditError> {
        self.core.mutate(|ctrl| {
            ctrl.history.cancel_transaction(&mut ctrl.project)?;
            Ok(())
        })
    }

    pub fn undo(&self) -> Result<i64, EditError> {
        self.core.mutate(|ctrl| {
            ctrl.history.undo(&mut ctrl.project)?;
            Ok(())
        })
    }

    pub fn redo(&self) -> Result<i64, EditError> {
        self.core.mutate(|ctrl| {
            ctrl.history.redo(&mut ctrl.project)?;
            Ok(())
        })
    }

    pub fn dispatch_command(&self, cmd: UiEditCommand) -> Result<i64, EditError> {
        self.core.mutate(|ctrl| {
            let domain_cmd = translate_ui_command(&ctrl.project, cmd)?;
            ctrl.history.execute(&mut ctrl.project, domain_cmd)?;
            Ok(())
        })
    }

    pub fn import_media_layer(
        &self,
        spec: MediaImportSpec,
    ) -> Result<RegisteredAssetDto, EditError> {
        let comp_uuid = parse_uuid(&spec.comp_id)?;
        let asset_id = Uuid::new_v4();
        let asset_key56 = uuid_to_key56(asset_id) as i64;
        let kind = match spec.kind.as_str() {
            "video" => AssetKind::Video,
            "image" => AssetKind::Image,
            "audio" => AssetKind::Audio,
            other => {
                return Err(EditDomainError::PropertyError(format!(
                    "unsupported media kind: {other}"
                ))
                .into());
            }
        };

        let dur_us = spec.duration_us.max(100_000);
        let in_us = spec.in_point_us.max(0);
        let out_us = in_us.saturating_add(dur_us);

        let mut created_layer_id = Uuid::nil();
        self.core.mutate(|ctrl| {
            let comp = ctrl
                .project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let comp_w = comp.width.max(1) as f32;
            let comp_h = comp.height.max(1) as f32;

            let asset_w = (spec.width > 0).then_some(spec.width as u32);
            let asset_h = (spec.height > 0).then_some(spec.height as u32);
            let asset = MediaAsset {
                id: asset_id,
                uri: spec.uri,
                display_name: spec.display_name.clone(),
                kind,
                duration_us: Some(TimeUs(dur_us)),
                width: asset_w,
                height: asset_h,
                color_space: VideoColorSpace::from_u8(spec.color_space.clamp(0, 2) as u8),
                transfer_func: VideoTransferFunc::from_u8(spec.transfer_func.clamp(0, 2) as u8),
                has_audio: spec.has_audio,
                rotation_deg: spec.rotation_deg,
            };

            let (source, track_index) = match kind {
                AssetKind::Video => (
                    LayerSource::Video {
                        asset_id,
                        source_in_us: TimeUs::ZERO,
                        speed: 1.0,
                        reversed: false,
                    },
                    spec.track_index.max(0),
                ),
                AssetKind::Image => (LayerSource::Image { asset_id }, spec.track_index.max(0)),
                AssetKind::Audio => (
                    LayerSource::Audio {
                        asset_id,
                        source_in_us: TimeUs::ZERO,
                        speed: 1.0,
                        muted: false,
                    },
                    spec.track_index.min(-1),
                ),
                AssetKind::Font => (LayerSource::NullObject, 1),
            };

            let mut layer = Layer::new(
                spec.display_name,
                source,
                track_index,
                TimeUs(in_us),
                TimeUs(out_us),
            );
            if matches!(kind, AssetKind::Video | AssetKind::Image) {
                let lw = asset_w.unwrap_or(comp.width).max(1) as f32;
                let lh = asset_h.unwrap_or(comp.height).max(1) as f32;
                let fit = (comp_w / lw).min(comp_h / lh);
                let mut tr = TransformComponent::at_position([comp_w * 0.5, comp_h * 0.5, 0.0]);
                tr.anchor.static_value = [lw * 0.5, lh * 0.5, 0.0];
                tr.scale.static_value = [fit, fit, 1.0];
                layer.transform = tr;
            }
            created_layer_id = layer.id;

            ctrl.history.execute(
                &mut ctrl.project,
                EditCommand::AddAssetLayer {
                    comp_id: comp_uuid,
                    asset,
                    layer: Box::new(layer),
                    insert_index: None,
                },
            )?;
            Ok(())
        })?;

        Ok(RegisteredAssetDto {
            asset_id: asset_id.to_string(),
            asset_key56,
            layer_id: created_layer_id.to_string(),
        })
    }

    pub fn list_project_assets(&self) -> Vec<AssetBindingDto> {
        let snap = self.core.snapshot.load();
        snap.project
            .assets
            .assets
            .values()
            .map(|a| AssetBindingDto {
                asset_id: a.id.to_string(),
                asset_key56: uuid_to_key56(a.id) as i64,
                uri: a.uri.clone(),
                kind: match a.kind {
                    AssetKind::Video => "video",
                    AssetKind::Image => "image",
                    AssetKind::Audio => "audio",
                    AssetKind::Font => "font",
                }
                .to_owned(),
                has_audio: a.has_audio,
                width: a.width.unwrap_or(0) as i32,
                height: a.height.unwrap_or(0) as i32,
            })
            .collect()
    }

    pub fn reset_project(&self, width: i32, height: i32, fps_num: i32, fps_den: i32) -> i64 {
        self.create_project(
            "Untitled Project".to_owned(),
            width,
            height,
            fps_num,
            fps_den,
            RgbaDto {
                r: 0.0,
                g: 0.0,
                b: 0.0,
                a: 1.0,
            },
            true,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub fn create_project(
        &self,
        name: String,
        width: i32,
        height: i32,
        fps_num: i32,
        fps_den: i32,
        bg_color: RgbaDto,
        magnetic_primary_track: bool,
    ) -> i64 {
        let w = ((width.clamp(16, 4096) as u32) & !1u32).max(16);
        let h = ((height.clamp(16, 4096) as u32) & !1u32).max(16);
        let fps = Rational {
            num: i64::from(fps_num.clamp(1, 240)),
            den: i64::from(fps_den.max(1)),
        };
        let title = if name.trim().is_empty() {
            "Untitled Project".to_owned()
        } else {
            name.trim().to_owned()
        };
        self.core.audio_store.clear_all();
        self.core
            .mutate(|ctrl| {
                let mut project = Project::new_default(title, w, h, fps);
                let root_id = project.root_comp_id;
                if let Some(comp) = project.composition_mut(root_id) {
                    comp.background_color = bg_color.into_arr();
                    comp.magnetic_primary_track = magnetic_primary_track;
                }
                ctrl.project = project;
                ctrl.history = HistoryManager::default();
                Ok(())
            })
            .unwrap_or_else(|_| self.get_state_version())
    }

    pub fn get_project_title(&self) -> String {
        self.core.snapshot.load().project.name.clone()
    }

    pub fn set_project_title(&self, title: String) -> i64 {
        let clean = title.trim().to_owned();
        if clean.is_empty() {
            return self.get_state_version();
        }
        self.core
            .mutate(|ctrl| {
                ctrl.project.name = clean;
                Ok(())
            })
            .unwrap_or_else(|_| self.get_state_version())
    }

    pub fn export_project_aefx_json(&self) -> Result<String, EditError> {
        let snap = self.core.snapshot.load();
        serde_json::to_string_pretty(&*snap.project).map_err(|err| EditError::Domain {
            reason: format!("serialize .aefx failed: {err}"),
        })
    }

    pub fn load_project_aefx_json(&self, aefx_json: String) -> Result<i64, EditError> {
        let parsed: Project =
            serde_json::from_str(&aefx_json).map_err(|err| EditError::Domain {
                reason: format!("invalid .aefx json: {err}"),
            })?;
        if parsed.schema_version == 0 || parsed.schema_version > AEFX_SCHEMA_VERSION {
            return Err(EditError::Domain {
                reason: format!(
                    "unsupported .aefx schema_version: {}",
                    parsed.schema_version
                ),
            });
        }
        if parsed.root_composition().is_none() {
            return Err(EditError::Domain {
                reason: "project missing root composition".to_owned(),
            });
        }
        self.core.audio_store.clear_all();
        self.core.mutate(|ctrl| {
            ctrl.project = parsed;
            ctrl.history = HistoryManager::default();
            Ok(())
        })
    }

    pub fn get_timeline_snapshot(&self, comp_id: String) -> Result<TimelineReadModel, EditError> {
        let uuid = parse_uuid(&comp_id)?;
        let snap = self.core.snapshot.load();
        let comp = snap
            .project
            .composition(uuid)
            .ok_or(EditDomainError::CompNotFound(uuid))?;

        let layers = comp
            .layers
            .iter()
            .map(|layer| {
                let (asset_key56, reversed) = match &layer.source {
                    LayerSource::Video {
                        asset_id, reversed, ..
                    } => (Some(uuid_to_key56(*asset_id) as i64), *reversed),
                    LayerSource::Image { asset_id } | LayerSource::Audio { asset_id, .. } => {
                        (Some(uuid_to_key56(*asset_id) as i64), false)
                    }
                    _ => (None, false),
                };
                TimelineLayerSummary {
                    layer_id: layer.id.to_string(),
                    name: layer.name.clone(),
                    layer_kind: layer.source.kind_label().to_owned(),
                    asset_key56,
                    reversed,
                    track_index: layer.track_index,
                    in_point_us: layer.in_point_us.0,
                    out_point_us: layer.out_point_us.0,
                    visible: layer.visible,
                    locked: layer.locked,
                    keyframe_times_us: collect_layer_keyframe_times_comp(layer),
                }
            })
            .collect();

        Ok(TimelineReadModel {
            state_version: snap.state_version,
            comp_id: comp.id.to_string(),
            comp_name: comp.name.clone(),
            width: comp.width as i32,
            height: comp.height as i32,
            fps_num: comp.fps.num as i32,
            fps_den: comp.fps.den as i32,
            duration_us: comp.effective_duration_us().0,
            magnetic_primary_track: comp.magnetic_primary_track,
            can_undo: snap.can_undo,
            can_redo: snap.can_redo,
            layers,
        })
    }

    pub fn get_layer_inspector(
        &self,
        layer_id: String,
        time_us: i64,
    ) -> Result<LayerInspectorReadModel, EditError> {
        let uuid = parse_uuid(&layer_id)?;
        let snap = self.core.snapshot.load();
        let (comp, layer) = snap
            .project
            .find_layer(uuid)
            .ok_or(EditDomainError::LayerNotFound(uuid))?;

        let local_t = layer.comp_to_local_time(TimeUs(time_us));
        let tr = &layer.transform;
        let (intrinsic_width, intrinsic_height) = match &layer.source {
            LayerSource::Solid { width, height, .. } => {
                ((*width).max(1) as f32, (*height).max(1) as f32)
            }
            LayerSource::Image { asset_id } | LayerSource::Video { asset_id, .. } => {
                let asset = snap.project.assets.get(*asset_id);
                let w = asset.and_then(|a| a.width).unwrap_or(comp.width).max(1) as f32;
                let h = asset.and_then(|a| a.height).unwrap_or(comp.height).max(1) as f32;
                (w, h)
            }
            LayerSource::Text { .. } => (comp.width as f32 * 0.6, comp.height as f32 * 0.15),
            LayerSource::Audio { .. } | LayerSource::NullObject | LayerSource::Camera25D { .. } => {
                (120.0, 120.0)
            }
            _ => (comp.width as f32, comp.height as f32),
        };
        let speed = match &layer.source {
            LayerSource::Video { speed, .. } | LayerSource::Audio { speed, .. } => *speed,
            _ => 1.0,
        };
        let (asset_key56, reversed, source_width, source_height) = match &layer.source {
            LayerSource::Video {
                asset_id, reversed, ..
            } => {
                let asset = snap.project.assets.get(*asset_id);
                (
                    Some(uuid_to_key56(*asset_id) as i64),
                    *reversed,
                    asset.and_then(|a| a.width).unwrap_or(0) as i32,
                    asset.and_then(|a| a.height).unwrap_or(0) as i32,
                )
            }
            LayerSource::Image { asset_id } => {
                let asset = snap.project.assets.get(*asset_id);
                (
                    Some(uuid_to_key56(*asset_id) as i64),
                    false,
                    asset.and_then(|a| a.width).unwrap_or(0) as i32,
                    asset.and_then(|a| a.height).unwrap_or(0) as i32,
                )
            }
            LayerSource::Audio { asset_id, .. } => {
                (Some(uuid_to_key56(*asset_id) as i64), false, 0, 0)
            }
            _ => (None, false, 0, 0),
        };

        let position_keyframes = match &tr.position {
            PositionProp::Combined(prop) => summarize_keyframes(layer, prop.keyframes()),
            PositionProp::Separated { x, y, z } => {
                let mut out = summarize_keyframes(layer, x.keyframes());
                out.extend(summarize_keyframes(layer, y.keyframes()));
                out.extend(summarize_keyframes(layer, z.keyframes()));
                out.sort_by_key(|k| k.time_us);
                out
            }
        };

        Ok(LayerInspectorReadModel {
            state_version: snap.state_version,
            layer_id: layer.id.to_string(),
            name: layer.name.clone(),
            layer_kind: layer.source.kind_label().to_owned(),
            asset_key56,
            track_index: layer.track_index,
            visible: layer.visible,
            reversed,
            source_width,
            source_height,
            blend_mode_index: i32::from(layer.blend_mode as u8),
            position_separated: tr.position.is_separated(),
            intrinsic_width,
            intrinsic_height,
            speed,
            anchor: Vec3Dto::from_arr(tr.anchor.evaluate(local_t)),
            position: Vec3Dto::from_arr(tr.position.evaluate(local_t)),
            scale: Vec3Dto::from_arr(tr.scale.evaluate(local_t)),
            rotation: Vec3Dto::from_arr(tr.rotation.evaluate(local_t)),
            opacity: tr.opacity.evaluate(local_t),
            position_keyframes,
            scale_keyframes: summarize_keyframes(layer, tr.scale.keyframes()),
            rotation_keyframes: summarize_keyframes(layer, tr.rotation.keyframes()),
            opacity_keyframes: summarize_keyframes(layer, tr.opacity.keyframes()),
            effects: layer
                .effects
                .iter()
                .map(|fx| EffectInstanceSummaryDto {
                    effect_id: fx.id.to_string(),
                    effect_type_id: fx.effect_type_id.clone(),
                    ae_match_name: fx.ae_match_name.clone(),
                    enabled: fx.enabled,
                    params: fx
                        .params
                        .iter()
                        .filter_map(|(k, v)| match v {
                            EffectParamValue::Float(prop) => Some(EffectParamValueDto {
                                name: k.clone(),
                                value: prop.evaluate(local_t),
                                keyframe_count: prop.keyframes().len() as i32,
                                keyframes: summarize_keyframes(layer, prop.keyframes()),
                            }),
                            _ => None,
                        })
                        .collect(),
                })
                .collect(),
        })
    }

    pub fn register_state_listener(&self, cb: Arc<dyn StateChangeCallback>) {
        self.core.register_listener(cb);
    }

    pub fn clear_state_listeners(&self) {
        self.core.clear_listeners();
    }
}

fn parse_uuid(raw: &str) -> Result<Uuid, EditError> {
    Uuid::parse_str(raw).map_err(|_| EditError::InvalidUuid {
        value: raw.to_owned(),
    })
}

fn interp_label(interp: InterpolationType) -> &'static str {
    match interp {
        InterpolationType::Hold => "hold",
        InterpolationType::Linear => "linear",
        InterpolationType::CubicBezier { .. } => "cubic_bezier",
        InterpolationType::AeTemporalEase { .. } => "ae_temporal_ease",
    }
}

fn summarize_keyframes<T>(layer: &Layer, kfs: &[Keyframe<T>]) -> Vec<KeyframeSummaryDto> {
    kfs.iter()
        .map(|kf| KeyframeSummaryDto {
            keyframe_id: kf.id.to_string(),
            time_us: layer.local_to_comp_time(kf.time_us).0,
            interp_kind: interp_label(kf.interp).to_owned(),
        })
        .collect()
}

fn collect_layer_keyframe_times_comp(layer: &Layer) -> Vec<i64> {
    let tr = &layer.transform;
    let mut times: Vec<i64> = Vec::new();
    for kf in tr.anchor.keyframes() {
        times.push(layer.local_to_comp_time(kf.time_us).0);
    }
    match &tr.position {
        PositionProp::Combined(prop) => {
            for kf in prop.keyframes() {
                times.push(layer.local_to_comp_time(kf.time_us).0);
            }
        }
        PositionProp::Separated { x, y, z } => {
            for kf in x.keyframes() {
                times.push(layer.local_to_comp_time(kf.time_us).0);
            }
            for kf in y.keyframes() {
                times.push(layer.local_to_comp_time(kf.time_us).0);
            }
            for kf in z.keyframes() {
                times.push(layer.local_to_comp_time(kf.time_us).0);
            }
        }
    }
    for kf in tr.scale.keyframes() {
        times.push(layer.local_to_comp_time(kf.time_us).0);
    }
    for kf in tr.rotation.keyframes() {
        times.push(layer.local_to_comp_time(kf.time_us).0);
    }
    for kf in tr.opacity.keyframes() {
        times.push(layer.local_to_comp_time(kf.time_us).0);
    }
    for fx in &layer.effects {
        for val in fx.params.values() {
            if let EffectParamValue::Float(prop) = val {
                for kf in prop.keyframes() {
                    times.push(layer.local_to_comp_time(kf.time_us).0);
                }
            }
        }
    }
    times.sort_unstable();
    times.dedup();
    times
}

fn translate_ui_command(
    project: &aether_scene_model::Project,
    cmd: UiEditCommand,
) -> Result<EditCommand, EditError> {
    match cmd {
        UiEditCommand::SetCompMagnetic { comp_id, magnetic } => Ok(EditCommand::SetCompMagnetic {
            comp_id: parse_uuid(&comp_id)?,
            magnetic,
        }),
        UiEditCommand::AddSolidLayer {
            comp_id,
            name,
            track_index,
            in_point_us,
            out_point_us,
            color,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let solid_w = (comp.width / 2).max(1);
            let solid_h = solid_w;
            let mut layer = Layer::new(
                name,
                LayerSource::Solid {
                    color: color.into_arr(),
                    width: solid_w,
                    height: solid_h,
                },
                track_index,
                TimeUs(in_point_us),
                TimeUs(out_point_us),
            );
            let mut tr = TransformComponent::at_position([
                comp.width as f32 * 0.5,
                comp.height as f32 * 0.5,
                0.0,
            ]);
            tr.anchor.static_value = [solid_w as f32 * 0.5, solid_h as f32 * 0.5, 0.0];
            layer.transform = tr;
            Ok(EditCommand::AddLayer {
                comp_id: comp_uuid,
                layer: Box::new(layer),
                insert_index: None,
            })
        }
        UiEditCommand::AddTextLayer {
            comp_id,
            text,
            track_index,
            in_point_us,
            out_point_us,
            font_size,
            color,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let box_w = comp.width as f32 * 0.6;
            let box_h = comp.height as f32 * 0.15;
            let mut layer = Layer::new(
                if text.is_empty() {
                    "Text".to_owned()
                } else {
                    text.clone()
                },
                LayerSource::Text {
                    content: text,
                    font_id: None,
                    font_size: font_size.max(8.0),
                    color: color.into_arr(),
                    align: TextAlign::Center,
                    stroke: None,
                    shadow: None,
                },
                track_index,
                TimeUs(in_point_us),
                TimeUs(out_point_us),
            );
            let mut tr = TransformComponent::at_position([
                comp.width as f32 * 0.5,
                comp.height as f32 * 0.5,
                0.0,
            ]);
            tr.anchor.static_value = [box_w * 0.5, box_h * 0.5, 0.0];
            layer.transform = tr;
            Ok(EditCommand::AddLayer {
                comp_id: comp_uuid,
                layer: Box::new(layer),
                insert_index: None,
            })
        }
        UiEditCommand::AddMediaPlaceholderLayer {
            comp_id,
            name,
            is_video,
            track_index,
            in_point_us,
            out_point_us,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let asset_id = Uuid::new_v4();
            let source = if is_video {
                LayerSource::Video {
                    asset_id,
                    source_in_us: TimeUs::ZERO,
                    speed: 1.0,
                    reversed: false,
                }
            } else {
                LayerSource::Image { asset_id }
            };
            let mut layer = Layer::new(
                name,
                source,
                track_index,
                TimeUs(in_point_us),
                TimeUs(out_point_us),
            );
            let mut tr = TransformComponent::at_position([
                comp.width as f32 * 0.5,
                comp.height as f32 * 0.5,
                0.0,
            ]);
            tr.anchor.static_value = [comp.width as f32 * 0.5, comp.height as f32 * 0.5, 0.0];
            layer.transform = tr;
            Ok(EditCommand::AddLayer {
                comp_id: comp_uuid,
                layer: Box::new(layer),
                insert_index: None,
            })
        }
        UiEditCommand::AddAudioClipLayer {
            comp_id,
            name,
            track_index,
            in_point_us,
            out_point_us,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let _ = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = Layer::new(
                name,
                LayerSource::Audio {
                    asset_id: Uuid::new_v4(),
                    source_in_us: TimeUs::ZERO,
                    speed: 1.0,
                    muted: false,
                },
                track_index.min(-1),
                TimeUs(in_point_us),
                TimeUs(out_point_us),
            );
            Ok(EditCommand::AddLayer {
                comp_id: comp_uuid,
                layer: Box::new(layer),
                insert_index: None,
            })
        }
        UiEditCommand::AddAdjustmentLayer {
            comp_id,
            name,
            track_index,
            in_point_us,
            out_point_us,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let _ = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = Layer::new(
                name,
                LayerSource::Adjustment,
                track_index.max(1),
                TimeUs(in_point_us),
                TimeUs(out_point_us),
            );
            Ok(EditCommand::AddLayer {
                comp_id: comp_uuid,
                layer: Box::new(layer),
                insert_index: None,
            })
        }
        UiEditCommand::SetLayerSpeed {
            comp_id,
            layer_id,
            speed,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let clamped = speed.clamp(0.1, 8.0);
            let mut new_source = layer.source.clone();
            match &mut new_source {
                LayerSource::Video { speed: s, .. } | LayerSource::Audio { speed: s, .. } => {
                    *s = clamped;
                }
                _ => {}
            }
            Ok(EditCommand::UpdateLayerSource {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_source: Box::new(new_source),
            })
        }
        UiEditCommand::SetLayerReversed {
            comp_id,
            layer_id,
            reversed,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut new_source = layer.source.clone();
            if let LayerSource::Video { reversed: r, .. } = &mut new_source {
                *r = reversed;
            }
            Ok(EditCommand::UpdateLayerSource {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_source: Box::new(new_source),
            })
        }
        UiEditCommand::SetLayerVisibility {
            comp_id,
            layer_id,
            visible,
        } => Ok(EditCommand::SetLayerVisibility {
            comp_id: parse_uuid(&comp_id)?,
            layer_id: parse_uuid(&layer_id)?,
            visible,
        }),
        UiEditCommand::DeleteLayer { comp_id, layer_id } => Ok(EditCommand::DeleteLayer {
            comp_id: parse_uuid(&comp_id)?,
            layer_id: parse_uuid(&layer_id)?,
        }),
        UiEditCommand::MoveLayer {
            comp_id,
            layer_id,
            new_track_index,
            new_in_point_us,
        } => Ok(EditCommand::MoveLayer {
            comp_id: parse_uuid(&comp_id)?,
            layer_id: parse_uuid(&layer_id)?,
            new_track_index,
            new_in_point_us: TimeUs(new_in_point_us),
        }),
        UiEditCommand::TrimLayer {
            comp_id,
            layer_id,
            new_in_point_us,
            new_out_point_us,
        } => Ok(EditCommand::TrimLayer {
            comp_id: parse_uuid(&comp_id)?,
            layer_id: parse_uuid(&layer_id)?,
            new_in_point_us: TimeUs(new_in_point_us),
            new_out_point_us: TimeUs(new_out_point_us),
        }),
        UiEditCommand::SplitLayer {
            comp_id,
            layer_id,
            split_time_us,
        } => Ok(EditCommand::SplitLayer {
            comp_id: parse_uuid(&comp_id)?,
            layer_id: parse_uuid(&layer_id)?,
            split_time_us: TimeUs(split_time_us),
            new_right_layer_id: Uuid::new_v4(),
        }),
        UiEditCommand::DuplicateLayer { comp_id, layer_id } => Ok(EditCommand::DuplicateLayer {
            comp_id: parse_uuid(&comp_id)?,
            layer_id: parse_uuid(&layer_id)?,
            new_layer_id: Uuid::new_v4(),
        }),
        UiEditCommand::SetLayerPosition {
            comp_id,
            layer_id,
            position,
            keyframe_time_us,
            easing,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut tr = layer.transform.clone();
            let pos_arr = position.into_arr();
            let interp: InterpolationType = easing.into();
            match &mut tr.position {
                PositionProp::Combined(prop) => {
                    if let Some(t_comp) = keyframe_time_us {
                        let local_t = layer.comp_to_local_time(TimeUs(t_comp));
                        prop.upsert_keyframe(Keyframe::new(local_t, pos_arr, interp));
                    } else {
                        prop.static_value = pos_arr;
                    }
                }
                PositionProp::Separated { x, y, z } => {
                    if let Some(t_comp) = keyframe_time_us {
                        let local_t = layer.comp_to_local_time(TimeUs(t_comp));
                        x.upsert_keyframe(Keyframe::new(local_t, pos_arr[0], interp));
                        y.upsert_keyframe(Keyframe::new(local_t, pos_arr[1], interp));
                        z.upsert_keyframe(Keyframe::new(local_t, pos_arr[2], interp));
                    } else {
                        x.static_value = pos_arr[0];
                        y.static_value = pos_arr[1];
                        z.static_value = pos_arr[2];
                    }
                }
            }
            Ok(EditCommand::UpdateTransform {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_transform: Box::new(tr),
            })
        }
        UiEditCommand::SetLayerScale {
            comp_id,
            layer_id,
            scale,
            keyframe_time_us,
            easing,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut tr = layer.transform.clone();
            let arr = scale.into_arr();
            if let Some(t_comp) = keyframe_time_us {
                let local_t = layer.comp_to_local_time(TimeUs(t_comp));
                tr.scale
                    .upsert_keyframe(Keyframe::new(local_t, arr, easing.into()));
            } else {
                tr.scale.static_value = arr;
            }
            Ok(EditCommand::UpdateTransform {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_transform: Box::new(tr),
            })
        }
        UiEditCommand::SetLayerRotation {
            comp_id,
            layer_id,
            rotation,
            keyframe_time_us,
            easing,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut tr = layer.transform.clone();
            let arr = rotation.into_arr();
            if let Some(t_comp) = keyframe_time_us {
                let local_t = layer.comp_to_local_time(TimeUs(t_comp));
                tr.rotation
                    .upsert_keyframe(Keyframe::new(local_t, arr, easing.into()));
            } else {
                tr.rotation.static_value = arr;
            }
            Ok(EditCommand::UpdateTransform {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_transform: Box::new(tr),
            })
        }
        UiEditCommand::SetLayerOpacity {
            comp_id,
            layer_id,
            opacity,
            keyframe_time_us,
            easing,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut tr = layer.transform.clone();
            let clamped = opacity.clamp(0.0, 1.0);
            if let Some(t_comp) = keyframe_time_us {
                let local_t = layer.comp_to_local_time(TimeUs(t_comp));
                tr.opacity
                    .upsert_keyframe(Keyframe::new(local_t, clamped, easing.into()));
            } else {
                tr.opacity.static_value = clamped;
            }
            Ok(EditCommand::UpdateTransform {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_transform: Box::new(tr),
            })
        }
        UiEditCommand::SetSeparatedPosition {
            comp_id,
            layer_id,
            separated,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut tr = layer.transform.clone();
            tr.position = if separated {
                tr.position.to_separated(TimeUs::ZERO)
            } else {
                tr.position.to_combined(TimeUs::ZERO)
            };
            Ok(EditCommand::UpdateTransform {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_transform: Box::new(tr),
            })
        }
        UiEditCommand::RemoveKeyframe {
            comp_id,
            layer_id,
            property_name,
            keyframe_id,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let kf_uuid = parse_uuid(&keyframe_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut tr = layer.transform.clone();
            let removed = match property_name.as_str() {
                "position" => match &mut tr.position {
                    PositionProp::Combined(prop) => prop.remove_keyframe_by_id(kf_uuid).is_some(),
                    PositionProp::Separated { x, y, z } => {
                        x.remove_keyframe_by_id(kf_uuid).is_some()
                            || y.remove_keyframe_by_id(kf_uuid).is_some()
                            || z.remove_keyframe_by_id(kf_uuid).is_some()
                    }
                },
                "scale" => tr.scale.remove_keyframe_by_id(kf_uuid).is_some(),
                "rotation" => tr.rotation.remove_keyframe_by_id(kf_uuid).is_some(),
                "opacity" => tr.opacity.remove_keyframe_by_id(kf_uuid).is_some(),
                "anchor" => tr.anchor.remove_keyframe_by_id(kf_uuid).is_some(),
                other => {
                    return Err(EditDomainError::PropertyError(format!(
                        "unknown property: {other}"
                    ))
                    .into());
                }
            };
            if !removed {
                return Err(EditDomainError::PropertyError(format!(
                    "keyframe {kf_uuid} not found on {property_name}"
                ))
                .into());
            }
            Ok(EditCommand::UpdateTransform {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_transform: Box::new(tr),
            })
        }
        UiEditCommand::AddLayerEffect {
            comp_id,
            layer_id,
            effect_type_id,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let effect = instantiate_default_effect(&effect_type_id).ok_or_else(|| {
                EditDomainError::PropertyError(format!("unknown effect type: {effect_type_id}"))
            })?;
            let mut new_effects = layer.effects.clone();
            new_effects.push(effect);
            Ok(EditCommand::UpdateEffects {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_effects,
            })
        }
        UiEditCommand::RemoveLayerEffect {
            comp_id,
            layer_id,
            effect_id,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let fx_uuid = parse_uuid(&effect_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut new_effects = layer.effects.clone();
            let before = new_effects.len();
            new_effects.retain(|e| e.id != fx_uuid);
            if new_effects.len() == before {
                return Err(
                    EditDomainError::PropertyError(format!("effect {fx_uuid} not found")).into(),
                );
            }
            Ok(EditCommand::UpdateEffects {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_effects,
            })
        }
        UiEditCommand::SetLayerEffectEnabled {
            comp_id,
            layer_id,
            effect_id,
            enabled,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let fx_uuid = parse_uuid(&effect_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut new_effects = layer.effects.clone();
            let fx = new_effects
                .iter_mut()
                .find(|e| e.id == fx_uuid)
                .ok_or_else(|| {
                    EditDomainError::PropertyError(format!("effect {fx_uuid} not found"))
                })?;
            fx.enabled = enabled;
            Ok(EditCommand::UpdateEffects {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_effects,
            })
        }
        UiEditCommand::SetLayerEffectFloatParam {
            comp_id,
            layer_id,
            effect_id,
            param_name,
            value,
            keyframe_time_us,
            easing,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let fx_uuid = parse_uuid(&effect_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut new_effects = layer.effects.clone();
            let fx = new_effects
                .iter_mut()
                .find(|e| e.id == fx_uuid)
                .ok_or_else(|| {
                    EditDomainError::PropertyError(format!("effect {fx_uuid} not found"))
                })?;
            let entry = fx.params.entry(param_name.clone()).or_insert_with(|| {
                EffectParamValue::Float(AnimatableProperty::new_static(
                    param_name.clone(),
                    None,
                    value,
                ))
            });
            match entry {
                EffectParamValue::Float(prop) => {
                    if let Some(t_comp) = keyframe_time_us {
                        let local_t = layer.comp_to_local_time(TimeUs(t_comp));
                        prop.upsert_keyframe(Keyframe::new(local_t, value, easing.into()));
                    } else {
                        prop.static_value = value;
                    }
                }
                _ => {
                    return Err(EditDomainError::PropertyError(format!(
                        "effect param {param_name} is not float"
                    ))
                    .into());
                }
            }
            Ok(EditCommand::UpdateEffects {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_effects,
            })
        }
        UiEditCommand::ReorderLayerEffect {
            comp_id,
            layer_id,
            from_index,
            to_index,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut new_effects = layer.effects.clone();
            if from_index < 0
                || to_index < 0
                || from_index as usize >= new_effects.len()
                || to_index as usize >= new_effects.len()
            {
                return Err(EditDomainError::PropertyError(format!(
                    "effect index out of bounds: {from_index} -> {to_index}"
                ))
                .into());
            }
            let item = new_effects.remove(from_index as usize);
            new_effects.insert(to_index as usize, item);
            Ok(EditCommand::UpdateEffects {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_effects,
            })
        }
        UiEditCommand::RemoveLayerEffectKeyframe {
            comp_id,
            layer_id,
            effect_id,
            param_name,
            keyframe_id,
        } => {
            let comp_uuid = parse_uuid(&comp_id)?;
            let layer_uuid = parse_uuid(&layer_id)?;
            let fx_uuid = parse_uuid(&effect_id)?;
            let kf_uuid = parse_uuid(&keyframe_id)?;
            let comp = project
                .composition(comp_uuid)
                .ok_or(EditDomainError::CompNotFound(comp_uuid))?;
            let layer = comp
                .layer_by_id(layer_uuid)
                .ok_or(EditDomainError::LayerNotFound(layer_uuid))?;
            let mut new_effects = layer.effects.clone();
            let fx = new_effects
                .iter_mut()
                .find(|e| e.id == fx_uuid)
                .ok_or_else(|| {
                    EditDomainError::PropertyError(format!("effect {fx_uuid} not found"))
                })?;
            let removed = match fx.params.get_mut(&param_name) {
                Some(EffectParamValue::Float(prop)) => {
                    prop.remove_keyframe_by_id(kf_uuid).is_some()
                }
                _ => false,
            };
            if !removed {
                return Err(EditDomainError::PropertyError(format!(
                    "keyframe {kf_uuid} not found on effect param {param_name}"
                ))
                .into());
            }
            Ok(EditCommand::UpdateEffects {
                comp_id: comp_uuid,
                layer_id: layer_uuid,
                new_effects,
            })
        }
    }
}
