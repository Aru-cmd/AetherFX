use std::collections::VecDeque;

use aether_core_types::TimeUs;
use aether_scene_model::{
    EffectInstance, Layer, LayerBlendMode, LayerSource, LayerTimingChange, MediaAsset, Project,
    TransformComponent,
};
use thiserror::Error;
use uuid::Uuid;

pub const DEFAULT_MAX_HISTORY_ENTRIES: usize = 100;

#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum EditDomainError {
    #[error("composition not found: {0}")]
    CompNotFound(Uuid),
    #[error("layer not found: {0}")]
    LayerNotFound(Uuid),
    #[error("invalid trim range: in={in_us} must be >= 0 and < out={out_us}")]
    InvalidTrimRange { in_us: i64, out_us: i64 },
    #[error("invalid split point {split_us}: must be strictly inside ({in_us}, {out_us})")]
    InvalidSplitPoint {
        split_us: i64,
        in_us: i64,
        out_us: i64,
    },
    #[error("nothing to undo")]
    NothingToUndo,
    #[error("nothing to redo")]
    NothingToRedo,
    #[error("property error: {0}")]
    PropertyError(String),
}

#[derive(Debug, Clone)]
pub enum EditCommand {
    SetCompMagnetic {
        comp_id: Uuid,
        magnetic: bool,
    },
    UpsertAsset {
        asset: MediaAsset,
    },
    AddAssetLayer {
        comp_id: Uuid,
        asset: MediaAsset,
        layer: Box<Layer>,
        insert_index: Option<usize>,
    },
    AddLayer {
        comp_id: Uuid,
        layer: Box<Layer>,
        insert_index: Option<usize>,
    },
    DeleteLayer {
        comp_id: Uuid,
        layer_id: Uuid,
    },
    MoveLayer {
        comp_id: Uuid,
        layer_id: Uuid,
        new_track_index: i32,
        new_in_point_us: TimeUs,
    },
    TrimLayer {
        comp_id: Uuid,
        layer_id: Uuid,
        new_in_point_us: TimeUs,
        new_out_point_us: TimeUs,
    },
    SplitLayer {
        comp_id: Uuid,
        layer_id: Uuid,
        split_time_us: TimeUs,
        new_right_layer_id: Uuid,
    },
    DuplicateLayer {
        comp_id: Uuid,
        layer_id: Uuid,
        new_layer_id: Uuid,
    },
    UpdateTransform {
        comp_id: Uuid,
        layer_id: Uuid,
        new_transform: Box<TransformComponent>,
    },
    UpdateEffects {
        comp_id: Uuid,
        layer_id: Uuid,
        new_effects: Vec<EffectInstance>,
    },
    UpdateLayerSource {
        comp_id: Uuid,
        layer_id: Uuid,
        new_source: Box<LayerSource>,
    },
    SetLayerVisibility {
        comp_id: Uuid,
        layer_id: Uuid,
        visible: bool,
    },
    SetLayerBlendMode {
        comp_id: Uuid,
        layer_id: Uuid,
        blend_mode: LayerBlendMode,
    },
}

impl EditCommand {
    pub fn default_label(&self) -> &'static str {
        match self {
            Self::SetCompMagnetic { .. } => "Toggle Magnetic Track",
            Self::UpsertAsset { .. } => "Register Asset",
            Self::AddAssetLayer { .. } => "Import Media Layer",
            Self::AddLayer { .. } => "Add Layer",
            Self::DeleteLayer { .. } => "Delete Layer",
            Self::MoveLayer { .. } => "Move Layer",
            Self::TrimLayer { .. } => "Trim Layer",
            Self::SplitLayer { .. } => "Split Layer",
            Self::DuplicateLayer { .. } => "Duplicate Layer",
            Self::UpdateTransform { .. } => "Update Transform",
            Self::UpdateEffects { .. } => "Update Effects",
            Self::UpdateLayerSource { .. } => "Update Layer Source",
            Self::SetLayerVisibility { .. } => "Toggle Layer Visibility",
            Self::SetLayerBlendMode { .. } => "Set Blend Mode",
        }
    }
}

/// Symmetric inverse delta operation. Applying a `ReversibleOp` returns its exact inverse.
#[derive(Debug, Clone)]
pub enum ReversibleOp {
    SetCompMagnetic {
        comp_id: Uuid,
        magnetic: bool,
    },
    SetAsset {
        asset_id: Uuid,
        prev: Option<MediaAsset>,
    },
    InsertLayer {
        comp_id: Uuid,
        index: usize,
        layer: Box<Layer>,
    },
    RemoveLayer {
        comp_id: Uuid,
        layer_id: Uuid,
    },
    SetLayerTiming {
        comp_id: Uuid,
        layer_id: Uuid,
        start_time_us: TimeUs,
        in_point_us: TimeUs,
        out_point_us: TimeUs,
        track_index: i32,
    },
    SetLayerTransform {
        comp_id: Uuid,
        layer_id: Uuid,
        transform: Box<TransformComponent>,
    },
    SetLayerEffects {
        comp_id: Uuid,
        layer_id: Uuid,
        effects: Vec<EffectInstance>,
    },
    SetLayerSource {
        comp_id: Uuid,
        layer_id: Uuid,
        source: Box<LayerSource>,
    },
    SetLayerFlags {
        comp_id: Uuid,
        layer_id: Uuid,
        visible: bool,
        locked: bool,
        blend_mode: LayerBlendMode,
    },
}

impl ReversibleOp {
    fn apply(self, project: &mut Project) -> Result<Self, EditDomainError> {
        match self {
            Self::SetCompMagnetic { comp_id, magnetic } => {
                let comp = project
                    .composition_mut(comp_id)
                    .ok_or(EditDomainError::CompNotFound(comp_id))?;
                let prev = comp.magnetic_primary_track;
                comp.magnetic_primary_track = magnetic;
                Ok(Self::SetCompMagnetic {
                    comp_id,
                    magnetic: prev,
                })
            }
            Self::SetAsset { asset_id, prev } => {
                let old = match prev {
                    Some(asset) => project.assets.insert(asset),
                    None => project.assets.remove(asset_id),
                };
                Ok(Self::SetAsset {
                    asset_id,
                    prev: old,
                })
            }
            Self::InsertLayer {
                comp_id,
                index,
                layer,
            } => {
                let comp = project
                    .composition_mut(comp_id)
                    .ok_or(EditDomainError::CompNotFound(comp_id))?;
                let layer_id = layer.id;
                let clamped = index.min(comp.layers.len());
                comp.layers.insert(clamped, *layer);
                Ok(Self::RemoveLayer { comp_id, layer_id })
            }
            Self::RemoveLayer { comp_id, layer_id } => {
                let comp = project
                    .composition_mut(comp_id)
                    .ok_or(EditDomainError::CompNotFound(comp_id))?;
                let index = comp
                    .layer_index(layer_id)
                    .ok_or(EditDomainError::LayerNotFound(layer_id))?;
                let layer = Box::new(comp.layers.remove(index));
                Ok(Self::InsertLayer {
                    comp_id,
                    index,
                    layer,
                })
            }
            Self::SetLayerTiming {
                comp_id,
                layer_id,
                start_time_us,
                in_point_us,
                out_point_us,
                track_index,
            } => {
                let comp = project
                    .composition_mut(comp_id)
                    .ok_or(EditDomainError::CompNotFound(comp_id))?;
                let layer = comp
                    .layer_by_id_mut(layer_id)
                    .ok_or(EditDomainError::LayerNotFound(layer_id))?;
                let prev = Self::SetLayerTiming {
                    comp_id,
                    layer_id,
                    start_time_us: layer.start_time_us,
                    in_point_us: layer.in_point_us,
                    out_point_us: layer.out_point_us,
                    track_index: layer.track_index,
                };
                layer.start_time_us = start_time_us;
                layer.in_point_us = in_point_us;
                layer.out_point_us = out_point_us;
                layer.track_index = track_index;
                Ok(prev)
            }
            Self::SetLayerTransform {
                comp_id,
                layer_id,
                transform,
            } => {
                let comp = project
                    .composition_mut(comp_id)
                    .ok_or(EditDomainError::CompNotFound(comp_id))?;
                let layer = comp
                    .layer_by_id_mut(layer_id)
                    .ok_or(EditDomainError::LayerNotFound(layer_id))?;
                let prev = std::mem::replace(&mut layer.transform, *transform);
                Ok(Self::SetLayerTransform {
                    comp_id,
                    layer_id,
                    transform: Box::new(prev),
                })
            }
            Self::SetLayerEffects {
                comp_id,
                layer_id,
                effects,
            } => {
                let comp = project
                    .composition_mut(comp_id)
                    .ok_or(EditDomainError::CompNotFound(comp_id))?;
                let layer = comp
                    .layer_by_id_mut(layer_id)
                    .ok_or(EditDomainError::LayerNotFound(layer_id))?;
                let prev = std::mem::replace(&mut layer.effects, effects);
                Ok(Self::SetLayerEffects {
                    comp_id,
                    layer_id,
                    effects: prev,
                })
            }
            Self::SetLayerSource {
                comp_id,
                layer_id,
                source,
            } => {
                let comp = project
                    .composition_mut(comp_id)
                    .ok_or(EditDomainError::CompNotFound(comp_id))?;
                let layer = comp
                    .layer_by_id_mut(layer_id)
                    .ok_or(EditDomainError::LayerNotFound(layer_id))?;
                let prev = std::mem::replace(&mut layer.source, *source);
                Ok(Self::SetLayerSource {
                    comp_id,
                    layer_id,
                    source: Box::new(prev),
                })
            }
            Self::SetLayerFlags {
                comp_id,
                layer_id,
                visible,
                locked,
                blend_mode,
            } => {
                let comp = project
                    .composition_mut(comp_id)
                    .ok_or(EditDomainError::CompNotFound(comp_id))?;
                let layer = comp
                    .layer_by_id_mut(layer_id)
                    .ok_or(EditDomainError::LayerNotFound(layer_id))?;
                let prev = Self::SetLayerFlags {
                    comp_id,
                    layer_id,
                    visible: layer.visible,
                    locked: layer.locked,
                    blend_mode: layer.blend_mode,
                };
                layer.visible = visible;
                layer.locked = locked;
                layer.blend_mode = blend_mode;
                Ok(prev)
            }
        }
    }
}

#[derive(Debug, Clone)]
pub struct HistoryEntry {
    pub label: String,
    /// Inverse operations stored in forward-mutation order (undo iterates in reverse).
    ops: Vec<ReversibleOp>,
}

#[derive(Debug, Clone)]
pub struct HistoryManager {
    max_entries: usize,
    undo_stack: VecDeque<HistoryEntry>,
    redo_stack: Vec<HistoryEntry>,
    active_tx: Option<HistoryEntry>,
}

impl Default for HistoryManager {
    fn default() -> Self {
        Self::with_max_entries(DEFAULT_MAX_HISTORY_ENTRIES)
    }
}

impl HistoryManager {
    pub fn with_max_entries(max_entries: usize) -> Self {
        Self {
            max_entries: max_entries.max(1),
            undo_stack: VecDeque::new(),
            redo_stack: Vec::new(),
            active_tx: None,
        }
    }

    pub fn can_undo(&self) -> bool {
        !self.undo_stack.is_empty() || self.active_tx.as_ref().is_some_and(|tx| !tx.ops.is_empty())
    }

    pub fn can_redo(&self) -> bool {
        !self.redo_stack.is_empty()
    }

    pub fn undo_len(&self) -> usize {
        self.undo_stack.len()
    }

    pub fn redo_len(&self) -> usize {
        self.redo_stack.len()
    }

    /// Starts a coalesced gesture transaction (e.g., 60fps gizmo drag or slider scrub).
    pub fn begin_transaction(&mut self, label: impl Into<String>) {
        if self.active_tx.is_some() {
            self.commit_transaction();
        }
        self.active_tx = Some(HistoryEntry {
            label: label.into(),
            ops: Vec::new(),
        });
    }

    /// Commits the open gesture transaction as a single Undo entry (if non-empty).
    pub fn commit_transaction(&mut self) {
        if let Some(tx) = self.active_tx.take() {
            if !tx.ops.is_empty() {
                self.push_undo_entry(tx);
            }
        }
    }

    /// Rolls back all uncommitted operations in the open gesture transaction.
    pub fn cancel_transaction(&mut self, project: &mut Project) -> Result<(), EditDomainError> {
        if let Some(tx) = self.active_tx.take() {
            for op in tx.ops.into_iter().rev() {
                let _ = op.apply(project)?;
            }
        }
        Ok(())
    }

    /// Applies an `EditCommand` to `project` and records its inverse delta for Undo.
    pub fn execute(
        &mut self,
        project: &mut Project,
        cmd: EditCommand,
    ) -> Result<(), EditDomainError> {
        let label = cmd.default_label().to_owned();
        let ops = apply_command(project, cmd)?;
        if ops.is_empty() {
            return Ok(());
        }

        self.redo_stack.clear();

        if let Some(tx) = self.active_tx.as_mut() {
            coalesce_ops(&mut tx.ops, ops);
        } else {
            self.push_undo_entry(HistoryEntry { label, ops });
        }
        Ok(())
    }

    pub fn undo(&mut self, project: &mut Project) -> Result<(), EditDomainError> {
        self.commit_transaction();
        let entry = self
            .undo_stack
            .pop_back()
            .ok_or(EditDomainError::NothingToUndo)?;
        let mut redo_ops = Vec::with_capacity(entry.ops.len());
        for op in entry.ops.into_iter().rev() {
            redo_ops.push(op.apply(project)?);
        }
        self.redo_stack.push(HistoryEntry {
            label: entry.label,
            ops: redo_ops,
        });
        Ok(())
    }

    pub fn redo(&mut self, project: &mut Project) -> Result<(), EditDomainError> {
        let entry = self
            .redo_stack
            .pop()
            .ok_or(EditDomainError::NothingToRedo)?;
        let mut undo_ops = Vec::with_capacity(entry.ops.len());
        for op in entry.ops.into_iter().rev() {
            undo_ops.push(op.apply(project)?);
        }
        self.push_undo_entry(HistoryEntry {
            label: entry.label,
            ops: undo_ops,
        });
        Ok(())
    }

    fn push_undo_entry(&mut self, entry: HistoryEntry) {
        self.undo_stack.push_back(entry);
        while self.undo_stack.len() > self.max_entries {
            self.undo_stack.pop_front();
        }
    }
}

fn push_ripple_inverse_ops(
    ops: &mut Vec<ReversibleOp>,
    comp_id: Uuid,
    changes: Vec<LayerTimingChange>,
) {
    for ch in changes {
        ops.push(ReversibleOp::SetLayerTiming {
            comp_id,
            layer_id: ch.layer_id,
            start_time_us: ch.old_start_time_us,
            in_point_us: ch.old_in_point_us,
            out_point_us: ch.old_out_point_us,
            track_index: ch.old_track_index,
        });
    }
}

/// Coalesces repeated per-frame transform/timing deltas within an active gesture transaction
/// so 60 drag events keep only the single pre-gesture value in O(1) memory.
fn coalesce_ops(existing: &mut Vec<ReversibleOp>, incoming: Vec<ReversibleOp>) {
    if incoming.len() == 1 {
        match &incoming[0] {
            ReversibleOp::SetLayerTransform {
                comp_id, layer_id, ..
            } => {
                let already_captured = existing.iter().any(|op| {
                    matches!(
                        op,
                        ReversibleOp::SetLayerTransform {
                            comp_id: c,
                            layer_id: l,
                            ..
                        } if c == comp_id && l == layer_id
                    )
                });
                if already_captured {
                    return;
                }
            }
            ReversibleOp::SetLayerEffects {
                comp_id, layer_id, ..
            } => {
                let already_captured = existing.iter().any(|op| {
                    matches!(
                        op,
                        ReversibleOp::SetLayerEffects {
                            comp_id: c,
                            layer_id: l,
                            ..
                        } if c == comp_id && l == layer_id
                    )
                });
                if already_captured {
                    return;
                }
            }
            ReversibleOp::SetLayerSource {
                comp_id, layer_id, ..
            } => {
                let already_captured = existing.iter().any(|op| {
                    matches!(
                        op,
                        ReversibleOp::SetLayerSource {
                            comp_id: c,
                            layer_id: l,
                            ..
                        } if c == comp_id && l == layer_id
                    )
                });
                if already_captured {
                    return;
                }
            }
            ReversibleOp::SetLayerTiming {
                comp_id, layer_id, ..
            } => {
                let has_structural = existing.iter().any(|op| {
                    matches!(
                        op,
                        ReversibleOp::InsertLayer { .. } | ReversibleOp::RemoveLayer { .. }
                    )
                });
                let already_captured = !has_structural
                    && existing.iter().any(|op| {
                        matches!(
                            op,
                            ReversibleOp::SetLayerTiming {
                                comp_id: c,
                                layer_id: l,
                                ..
                            } if c == comp_id && l == layer_id
                        )
                    });
                if already_captured {
                    return;
                }
            }
            _ => {}
        }
    }
    existing.extend(incoming);
}

fn apply_command(
    project: &mut Project,
    cmd: EditCommand,
) -> Result<Vec<ReversibleOp>, EditDomainError> {
    match cmd {
        EditCommand::SetCompMagnetic { comp_id, magnetic } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            if comp.magnetic_primary_track == magnetic {
                return Ok(Vec::new());
            }
            let prev = comp.magnetic_primary_track;
            comp.magnetic_primary_track = magnetic;
            let mut ops = vec![ReversibleOp::SetCompMagnetic {
                comp_id,
                magnetic: prev,
            }];
            if magnetic {
                let changes = comp.apply_magnetic_ripple();
                push_ripple_inverse_ops(&mut ops, comp_id, changes);
            }
            Ok(ops)
        }
        EditCommand::UpsertAsset { asset } => {
            let asset_id = asset.id;
            let prev = project.assets.insert(asset);
            Ok(vec![ReversibleOp::SetAsset { asset_id, prev }])
        }
        EditCommand::AddAssetLayer {
            comp_id,
            asset,
            layer,
            insert_index,
        } => {
            if layer.in_point_us.0 < 0 || layer.out_point_us <= layer.in_point_us {
                return Err(EditDomainError::InvalidTrimRange {
                    in_us: layer.in_point_us.0,
                    out_us: layer.out_point_us.0,
                });
            }
            if project.composition(comp_id).is_none() {
                return Err(EditDomainError::CompNotFound(comp_id));
            }
            let asset_id = asset.id;
            let prev_asset = project.assets.insert(asset);

            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let layer_id = layer.id;
            let touches_spine = layer.track_index == 0;
            let idx = insert_index
                .unwrap_or(comp.layers.len())
                .min(comp.layers.len());
            comp.layers.insert(idx, *layer);

            let mut ops = vec![
                ReversibleOp::SetAsset {
                    asset_id,
                    prev: prev_asset,
                },
                ReversibleOp::RemoveLayer { comp_id, layer_id },
            ];
            if touches_spine && comp.magnetic_primary_track {
                let changes = comp.apply_magnetic_ripple();
                push_ripple_inverse_ops(&mut ops, comp_id, changes);
            }
            Ok(ops)
        }
        EditCommand::AddLayer {
            comp_id,
            layer,
            insert_index,
        } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            if layer.in_point_us.0 < 0 || layer.out_point_us <= layer.in_point_us {
                return Err(EditDomainError::InvalidTrimRange {
                    in_us: layer.in_point_us.0,
                    out_us: layer.out_point_us.0,
                });
            }
            let layer_id = layer.id;
            let touches_spine = layer.track_index == 0;
            let idx = insert_index
                .unwrap_or(comp.layers.len())
                .min(comp.layers.len());
            comp.layers.insert(idx, *layer);
            let mut ops = vec![ReversibleOp::RemoveLayer { comp_id, layer_id }];
            if touches_spine && comp.magnetic_primary_track {
                let changes = comp.apply_magnetic_ripple();
                push_ripple_inverse_ops(&mut ops, comp_id, changes);
            }
            Ok(ops)
        }
        EditCommand::DeleteLayer { comp_id, layer_id } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let index = comp
                .layer_index(layer_id)
                .ok_or(EditDomainError::LayerNotFound(layer_id))?;
            let removed = Box::new(comp.layers.remove(index));
            let touches_spine = removed.track_index == 0;
            let mut ops = vec![ReversibleOp::InsertLayer {
                comp_id,
                index,
                layer: removed,
            }];
            if touches_spine && comp.magnetic_primary_track {
                let changes = comp.apply_magnetic_ripple();
                push_ripple_inverse_ops(&mut ops, comp_id, changes);
            }
            Ok(ops)
        }
        EditCommand::MoveLayer {
            comp_id,
            layer_id,
            new_track_index,
            new_in_point_us,
        } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let clamped_in = TimeUs(new_in_point_us.0.max(0));
            let layer = comp
                .layer_by_id_mut(layer_id)
                .ok_or(EditDomainError::LayerNotFound(layer_id))?;
            let prev_track = layer.track_index;
            let prev_start = layer.start_time_us;
            let prev_in = layer.in_point_us;
            let prev_out = layer.out_point_us;

            let delta = clamped_in.0 - prev_in.0;
            layer.track_index = new_track_index;
            layer.start_time_us = TimeUs(prev_start.0 + delta);
            layer.in_point_us = clamped_in;
            layer.out_point_us = TimeUs(prev_out.0 + delta);

            let mut ops = vec![ReversibleOp::SetLayerTiming {
                comp_id,
                layer_id,
                start_time_us: prev_start,
                in_point_us: prev_in,
                out_point_us: prev_out,
                track_index: prev_track,
            }];
            if (prev_track == 0 || new_track_index == 0) && comp.magnetic_primary_track {
                let changes = comp.apply_magnetic_ripple();
                push_ripple_inverse_ops(&mut ops, comp_id, changes);
            }
            Ok(ops)
        }
        EditCommand::TrimLayer {
            comp_id,
            layer_id,
            new_in_point_us,
            new_out_point_us,
        } => {
            if new_in_point_us.0 < 0 || new_out_point_us <= new_in_point_us {
                return Err(EditDomainError::InvalidTrimRange {
                    in_us: new_in_point_us.0,
                    out_us: new_out_point_us.0,
                });
            }
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let layer = comp
                .layer_by_id_mut(layer_id)
                .ok_or(EditDomainError::LayerNotFound(layer_id))?;
            let prev_start = layer.start_time_us;
            let prev_in = layer.in_point_us;
            let prev_out = layer.out_point_us;
            let track_index = layer.track_index;

            // Slip-free trim keeps `start_time_us` anchored so keyframes stay frame-locked.
            layer.in_point_us = new_in_point_us;
            layer.out_point_us = new_out_point_us;

            let mut ops = vec![ReversibleOp::SetLayerTiming {
                comp_id,
                layer_id,
                start_time_us: prev_start,
                in_point_us: prev_in,
                out_point_us: prev_out,
                track_index,
            }];
            if track_index == 0 && comp.magnetic_primary_track {
                let changes = comp.apply_magnetic_ripple();
                push_ripple_inverse_ops(&mut ops, comp_id, changes);
            }
            Ok(ops)
        }
        EditCommand::SplitLayer {
            comp_id,
            layer_id,
            split_time_us,
            new_right_layer_id,
        } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let index = comp
                .layer_index(layer_id)
                .ok_or(EditDomainError::LayerNotFound(layer_id))?;
            let orig = comp.layers[index].clone();
            if split_time_us <= orig.in_point_us || split_time_us >= orig.out_point_us {
                return Err(EditDomainError::InvalidSplitPoint {
                    split_us: split_time_us.0,
                    in_us: orig.in_point_us.0,
                    out_us: orig.out_point_us.0,
                });
            }

            let left = &mut comp.layers[index];
            let prev_start = left.start_time_us;
            let prev_in = left.in_point_us;
            let prev_out = left.out_point_us;
            let track_index = left.track_index;
            left.out_point_us = split_time_us;

            let mut right = orig;
            right.id = new_right_layer_id;
            right.name = format!("{} (2)", right.name);
            right.in_point_us = split_time_us;
            comp.layers.insert(index + 1, right);

            Ok(vec![
                ReversibleOp::SetLayerTiming {
                    comp_id,
                    layer_id,
                    start_time_us: prev_start,
                    in_point_us: prev_in,
                    out_point_us: prev_out,
                    track_index,
                },
                ReversibleOp::RemoveLayer {
                    comp_id,
                    layer_id: new_right_layer_id,
                },
            ])
        }
        EditCommand::DuplicateLayer {
            comp_id,
            layer_id,
            new_layer_id,
        } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let index = comp
                .layer_index(layer_id)
                .ok_or(EditDomainError::LayerNotFound(layer_id))?;
            let mut copy = comp.layers[index].clone();
            copy.id = new_layer_id;
            copy.name = format!("{} Copy", copy.name);
            let touches_spine = copy.track_index == 0;
            comp.layers.insert(index + 1, copy);

            let mut ops = vec![ReversibleOp::RemoveLayer {
                comp_id,
                layer_id: new_layer_id,
            }];
            if touches_spine && comp.magnetic_primary_track {
                let changes = comp.apply_magnetic_ripple();
                push_ripple_inverse_ops(&mut ops, comp_id, changes);
            }
            Ok(ops)
        }
        EditCommand::UpdateTransform {
            comp_id,
            layer_id,
            new_transform,
        } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let layer = comp
                .layer_by_id_mut(layer_id)
                .ok_or(EditDomainError::LayerNotFound(layer_id))?;
            let prev = std::mem::replace(&mut layer.transform, *new_transform);
            Ok(vec![ReversibleOp::SetLayerTransform {
                comp_id,
                layer_id,
                transform: Box::new(prev),
            }])
        }
        EditCommand::UpdateEffects {
            comp_id,
            layer_id,
            new_effects,
        } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let layer = comp
                .layer_by_id_mut(layer_id)
                .ok_or(EditDomainError::LayerNotFound(layer_id))?;
            let prev = std::mem::replace(&mut layer.effects, new_effects);
            Ok(vec![ReversibleOp::SetLayerEffects {
                comp_id,
                layer_id,
                effects: prev,
            }])
        }
        EditCommand::UpdateLayerSource {
            comp_id,
            layer_id,
            new_source,
        } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let layer = comp
                .layer_by_id_mut(layer_id)
                .ok_or(EditDomainError::LayerNotFound(layer_id))?;
            let prev = std::mem::replace(&mut layer.source, *new_source);
            Ok(vec![ReversibleOp::SetLayerSource {
                comp_id,
                layer_id,
                source: Box::new(prev),
            }])
        }
        EditCommand::SetLayerVisibility {
            comp_id,
            layer_id,
            visible,
        } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let layer = comp
                .layer_by_id_mut(layer_id)
                .ok_or(EditDomainError::LayerNotFound(layer_id))?;
            let prev = ReversibleOp::SetLayerFlags {
                comp_id,
                layer_id,
                visible: layer.visible,
                locked: layer.locked,
                blend_mode: layer.blend_mode,
            };
            layer.visible = visible;
            Ok(vec![prev])
        }
        EditCommand::SetLayerBlendMode {
            comp_id,
            layer_id,
            blend_mode,
        } => {
            let comp = project
                .composition_mut(comp_id)
                .ok_or(EditDomainError::CompNotFound(comp_id))?;
            let layer = comp
                .layer_by_id_mut(layer_id)
                .ok_or(EditDomainError::LayerNotFound(layer_id))?;
            let prev = ReversibleOp::SetLayerFlags {
                comp_id,
                layer_id,
                visible: layer.visible,
                locked: layer.locked,
                blend_mode: layer.blend_mode,
            };
            layer.blend_mode = blend_mode;
            Ok(vec![prev])
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use aether_core_types::Rational;
    use aether_scene_model::{LayerSource, PositionProp};

    fn make_solid(name: &str, track: i32, in_ms: i64, out_ms: i64) -> Layer {
        Layer::new(
            name,
            LayerSource::Solid {
                color: [0.2, 0.5, 0.9, 1.0],
                width: 1080,
                height: 1920,
            },
            track,
            TimeUs::from_millis(in_ms),
            TimeUs::from_millis(out_ms),
        )
    }

    #[test]
    fn add_split_trim_delete_undo_redo_roundtrip() {
        let mut proj = Project::new_default("Hist", 1080, 1920, Rational::FPS_30);
        let comp_id = proj.root_comp_id;
        let mut hist = HistoryManager::default();

        let layer = make_solid("Base", 0, 0, 4_000);
        let base_id = layer.id;
        hist.execute(
            &mut proj,
            EditCommand::AddLayer {
                comp_id,
                layer: Box::new(layer),
                insert_index: None,
            },
        )
        .unwrap();
        assert_eq!(proj.composition(comp_id).unwrap().layers.len(), 1);

        let right_id = Uuid::new_v4();
        hist.execute(
            &mut proj,
            EditCommand::SplitLayer {
                comp_id,
                layer_id: base_id,
                split_time_us: TimeUs::from_millis(1_500),
                new_right_layer_id: right_id,
            },
        )
        .unwrap();
        {
            let comp = proj.composition(comp_id).unwrap();
            assert_eq!(comp.layers.len(), 2);
            assert_eq!(comp.layers[0].out_point_us, TimeUs::from_millis(1_500));
            assert_eq!(comp.layers[1].in_point_us, TimeUs::from_millis(1_500));
            assert_eq!(comp.layers[1].out_point_us, TimeUs::from_millis(4_000));
        }

        // Undo Split
        hist.undo(&mut proj).unwrap();
        {
            let comp = proj.composition(comp_id).unwrap();
            assert_eq!(comp.layers.len(), 1);
            assert_eq!(comp.layers[0].out_point_us, TimeUs::from_millis(4_000));
        }

        // Redo Split
        hist.redo(&mut proj).unwrap();
        assert_eq!(proj.composition(comp_id).unwrap().layers.len(), 2);

        // Trim right layer
        hist.execute(
            &mut proj,
            EditCommand::TrimLayer {
                comp_id,
                layer_id: right_id,
                new_in_point_us: TimeUs::from_millis(2_000),
                new_out_point_us: TimeUs::from_millis(3_500),
            },
        )
        .unwrap();
        assert_eq!(
            proj.composition(comp_id)
                .unwrap()
                .layer_by_id(right_id)
                .unwrap()
                .in_point_us,
            TimeUs::from_millis(2_000)
        );
        hist.undo(&mut proj).unwrap();
        assert_eq!(
            proj.composition(comp_id)
                .unwrap()
                .layer_by_id(right_id)
                .unwrap()
                .in_point_us,
            TimeUs::from_millis(1_500)
        );
    }

    #[test]
    fn magnetic_delete_and_undo_restores_exact_pre_ripple_positions() {
        let mut proj = Project::new_default("Mag", 1080, 1920, Rational::FPS_30);
        let comp_id = proj.root_comp_id;
        let mut hist = HistoryManager::default();

        hist.execute(
            &mut proj,
            EditCommand::SetCompMagnetic {
                comp_id,
                magnetic: true,
            },
        )
        .unwrap();

        let c1 = make_solid("C1", 0, 0, 2_000);
        let c1_id = c1.id;
        let c2 = make_solid("C2", 0, 2_000, 5_000);
        let c2_id = c2.id;
        let mut ov = make_solid("Overlay", 1, 2_500, 4_000);
        ov.anchored_to_layer_id = Some(c2_id);
        let ov_id = ov.id;

        for layer in [c1, c2, ov] {
            hist.execute(
                &mut proj,
                EditCommand::AddLayer {
                    comp_id,
                    layer: Box::new(layer),
                    insert_index: None,
                },
            )
            .unwrap();
        }

        // Delete C1 -> C2 ripples from [2s, 5s] to [0s, 3s], anchored overlay shifts 2.5s -> 0.5s
        hist.execute(
            &mut proj,
            EditCommand::DeleteLayer {
                comp_id,
                layer_id: c1_id,
            },
        )
        .unwrap();
        {
            let comp = proj.composition(comp_id).unwrap();
            assert_eq!(comp.layer_by_id(c2_id).unwrap().in_point_us, TimeUs::ZERO);
            assert_eq!(
                comp.layer_by_id(ov_id).unwrap().in_point_us,
                TimeUs::from_millis(500)
            );
        }

        // Undo Delete -> C1 restored, C2 returns to 2s, overlay returns to 2.5s
        hist.undo(&mut proj).unwrap();
        {
            let comp = proj.composition(comp_id).unwrap();
            assert!(comp.layer_by_id(c1_id).is_some());
            assert_eq!(
                comp.layer_by_id(c2_id).unwrap().in_point_us,
                TimeUs::from_millis(2_000)
            );
            assert_eq!(
                comp.layer_by_id(ov_id).unwrap().in_point_us,
                TimeUs::from_millis(2_500)
            );
        }

        // Redo Delete -> ripples back cleanly
        hist.redo(&mut proj).unwrap();
        {
            let comp = proj.composition(comp_id).unwrap();
            assert!(comp.layer_by_id(c1_id).is_none());
            assert_eq!(comp.layer_by_id(c2_id).unwrap().in_point_us, TimeUs::ZERO);
            assert_eq!(
                comp.layer_by_id(ov_id).unwrap().in_point_us,
                TimeUs::from_millis(500)
            );
        }
    }

    #[test]
    fn gesture_transaction_coalesces_60_updates_into_single_undo_entry() {
        let mut proj = Project::new_default("Coal", 1080, 1920, Rational::FPS_60);
        let comp_id = proj.root_comp_id;
        let mut hist = HistoryManager::default();

        let layer = make_solid("Quad", 1, 0, 5_000);
        let layer_id = layer.id;
        hist.execute(
            &mut proj,
            EditCommand::AddLayer {
                comp_id,
                layer: Box::new(layer),
                insert_index: None,
            },
        )
        .unwrap();
        assert_eq!(hist.undo_len(), 1);

        hist.begin_transaction("Drag Position");
        for step in 1..=60 {
            let mut tr = TransformComponent::at_position([step as f32 * 5.0, 0.0, 0.0]);
            tr.position = PositionProp::combined([step as f32 * 5.0, 0.0, 0.0]);
            hist.execute(
                &mut proj,
                EditCommand::UpdateTransform {
                    comp_id,
                    layer_id,
                    new_transform: Box::new(tr),
                },
            )
            .unwrap();
        }
        hist.commit_transaction();

        // Only 1 extra undo entry for all 60 drag events!
        assert_eq!(hist.undo_len(), 2);
        let pos_after = proj
            .composition(comp_id)
            .unwrap()
            .layer_by_id(layer_id)
            .unwrap()
            .transform
            .position
            .evaluate(TimeUs::ZERO);
        assert!((pos_after[0] - 300.0).abs() < 1e-4);

        // Single undo jumps straight back to X=0.0
        hist.undo(&mut proj).unwrap();
        let pos_undone = proj
            .composition(comp_id)
            .unwrap()
            .layer_by_id(layer_id)
            .unwrap()
            .transform
            .position
            .evaluate(TimeUs::ZERO);
        assert!((pos_undone[0] - 0.0).abs() < 1e-4);

        // Single redo jumps straight to X=300.0
        hist.redo(&mut proj).unwrap();
        let pos_redone = proj
            .composition(comp_id)
            .unwrap()
            .layer_by_id(layer_id)
            .unwrap()
            .transform
            .position
            .evaluate(TimeUs::ZERO);
        assert!((pos_redone[0] - 300.0).abs() < 1e-4);
    }

    #[test]
    fn cancel_transaction_rolls_back_and_max_entries_evicts_oldest() {
        let mut proj = Project::new_default("Cap", 1080, 1920, Rational::FPS_30);
        let comp_id = proj.root_comp_id;
        let mut hist = HistoryManager::with_max_entries(5);

        for i in 0..8 {
            hist.execute(
                &mut proj,
                EditCommand::AddLayer {
                    comp_id,
                    layer: Box::new(make_solid(&format!("L{i}"), 1, 0, 1_000)),
                    insert_index: None,
                },
            )
            .unwrap();
        }
        assert_eq!(hist.undo_len(), 5);

        // Open transaction, add temporary layer, then cancel -> rolled back cleanly
        hist.begin_transaction("Temp");
        hist.execute(
            &mut proj,
            EditCommand::AddLayer {
                comp_id,
                layer: Box::new(make_solid("Transient", 1, 0, 1_000)),
                insert_index: None,
            },
        )
        .unwrap();
        assert_eq!(proj.composition(comp_id).unwrap().layers.len(), 9);
        hist.cancel_transaction(&mut proj).unwrap();
        assert_eq!(proj.composition(comp_id).unwrap().layers.len(), 8);
        assert_eq!(hist.undo_len(), 5);
    }

    #[test]
    fn new_edit_clears_redo_stack() {
        let mut proj = Project::new_default("RedoClear", 1080, 1920, Rational::FPS_30);
        let comp_id = proj.root_comp_id;
        let mut hist = HistoryManager::default();

        hist.execute(
            &mut proj,
            EditCommand::AddLayer {
                comp_id,
                layer: Box::new(make_solid("A", 0, 0, 1_000)),
                insert_index: None,
            },
        )
        .unwrap();
        hist.undo(&mut proj).unwrap();
        assert!(hist.can_redo());

        hist.execute(
            &mut proj,
            EditCommand::AddLayer {
                comp_id,
                layer: Box::new(make_solid("B", 0, 0, 1_000)),
                insert_index: None,
            },
        )
        .unwrap();
        assert!(!hist.can_redo());
    }

    #[test]
    fn effect_stack_updates_coalesce_in_transaction_and_undo_cleanly() {
        let mut proj = Project::new_default("FxHist", 1080, 1920, Rational::FPS_30);
        let comp_id = proj.root_comp_id;
        let mut hist = HistoryManager::default();

        let layer = make_solid("Target", 0, 0, 4_000);
        let layer_id = layer.id;
        hist.execute(
            &mut proj,
            EditCommand::AddLayer {
                comp_id,
                layer: Box::new(layer),
                insert_index: None,
            },
        )
        .unwrap();

        let fx_id = Uuid::new_v4();
        hist.begin_transaction("Scrub Blur");
        for step in 1..=20 {
            let fx = EffectInstance {
                id: fx_id,
                effect_type_id: "blur.gaussian".to_owned(),
                ae_match_name: Some("ADBE Gaussian Blur 2".to_owned()),
                enabled: step % 2 == 0,
                is_unsupported_placeholder: false,
                params: Default::default(),
            };
            hist.execute(
                &mut proj,
                EditCommand::UpdateEffects {
                    comp_id,
                    layer_id,
                    new_effects: vec![fx],
                },
            )
            .unwrap();
        }
        hist.commit_transaction();

        assert_eq!(hist.undo_len(), 2);
        assert_eq!(
            proj.composition(comp_id)
                .unwrap()
                .layer_by_id(layer_id)
                .unwrap()
                .effects
                .len(),
            1
        );

        hist.undo(&mut proj).unwrap();
        assert!(proj
            .composition(comp_id)
            .unwrap()
            .layer_by_id(layer_id)
            .unwrap()
            .effects
            .is_empty());
    }

    #[test]
    fn add_asset_layer_undo_redo_roundtrips_registry_and_layers() {
        use aether_scene_model::{AssetKind, VideoColorSpace, VideoTransferFunc};

        let mut proj = Project::new_default("Assets", 1080, 1920, Rational::FPS_30);
        let comp_id = proj.root_comp_id;
        let mut hist = HistoryManager::default();

        let asset_id = Uuid::new_v4();
        let asset = MediaAsset {
            id: asset_id,
            uri: "content://media/video/42".to_owned(),
            display_name: "hero.mp4".to_owned(),
            kind: AssetKind::Video,
            duration_us: Some(TimeUs::from_millis(5_000)),
            width: Some(1920),
            height: Some(1080),
            color_space: VideoColorSpace::Bt709,
            transfer_func: VideoTransferFunc::Sdr,
            has_audio: true,
            rotation_deg: 0,
        };
        let layer = Layer::new(
            "hero.mp4",
            LayerSource::Video {
                asset_id,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                reversed: false,
            },
            0,
            TimeUs::ZERO,
            TimeUs::from_millis(5_000),
        );
        let layer_id = layer.id;

        hist.execute(
            &mut proj,
            EditCommand::AddAssetLayer {
                comp_id,
                asset,
                layer: Box::new(layer),
                insert_index: None,
            },
        )
        .unwrap();
        assert!(proj.assets.get(asset_id).is_some());
        assert!(proj
            .composition(comp_id)
            .unwrap()
            .layer_by_id(layer_id)
            .is_some());

        hist.undo(&mut proj).unwrap();
        assert!(proj.assets.get(asset_id).is_none());
        assert!(proj
            .composition(comp_id)
            .unwrap()
            .layer_by_id(layer_id)
            .is_none());

        hist.redo(&mut proj).unwrap();
        assert!(proj.assets.get(asset_id).is_some());
        assert!(proj
            .composition(comp_id)
            .unwrap()
            .layer_by_id(layer_id)
            .is_some());
    }
}
