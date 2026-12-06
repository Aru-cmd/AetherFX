use std::collections::HashSet;

use aether_core_types::{Rational, TimeUs};
use glam::Mat4;
use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::asset::CompMarker;
use crate::layer::Layer;

/// Records a before/after timing transition for a single layer (used for lossless Magnetic Undo).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LayerTimingChange {
    pub layer_id: Uuid,
    pub old_start_time_us: TimeUs,
    pub old_in_point_us: TimeUs,
    pub old_out_point_us: TimeUs,
    pub old_track_index: i32,
    pub new_start_time_us: TimeUs,
    pub new_in_point_us: TimeUs,
    pub new_out_point_us: TimeUs,
    pub new_track_index: i32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Composition {
    pub id: Uuid,
    pub name: String,
    pub width: u32,
    pub height: u32,
    pub fps: Rational,
    pub duration_us: TimeUs,
    pub background_color: [f32; 4],
    /// When `true` (CapCut style), track 0 packs clips contiguously with zero gaps
    /// and shifts anchored overlay layers along with their primary clip.
    pub magnetic_primary_track: bool,
    pub layers: Vec<Layer>,
    pub markers: Vec<CompMarker>,
}

impl Composition {
    pub fn new(
        name: impl Into<String>,
        width: u32,
        height: u32,
        fps: Rational,
        duration_us: TimeUs,
    ) -> Self {
        Self {
            id: Uuid::new_v4(),
            name: name.into(),
            width: width.max(1),
            height: height.max(1),
            fps,
            duration_us,
            background_color: [0.05, 0.06, 0.09, 1.0],
            magnetic_primary_track: false,
            layers: Vec::new(),
            markers: Vec::new(),
        }
    }

    pub fn layer_by_id(&self, layer_id: Uuid) -> Option<&Layer> {
        self.layers.iter().find(|l| l.id == layer_id)
    }

    pub fn layer_by_id_mut(&mut self, layer_id: Uuid) -> Option<&mut Layer> {
        self.layers.iter_mut().find(|l| l.id == layer_id)
    }

    pub fn layer_index(&self, layer_id: Uuid) -> Option<usize> {
        self.layers.iter().position(|l| l.id == layer_id)
    }

    pub fn active_layers_at(&self, comp_time_us: TimeUs) -> Vec<&Layer> {
        self.layers
            .iter()
            .filter(|l| l.is_active_at(comp_time_us))
            .collect()
    }

    /// Computes effective timeline extent (`max(duration_us, max layer out_point_us)`).
    pub fn effective_duration_us(&self) -> TimeUs {
        let max_out = self
            .layers
            .iter()
            .map(|l| l.out_point_us)
            .max()
            .unwrap_or(TimeUs::ZERO);
        self.duration_us.max(max_out)
    }

    /// Resolves world-space transform matrix for `layer_id` at `comp_time_us`,
    /// walking `parent_layer_id` chains safely with cycle protection (max depth 32).
    pub fn evaluate_world_matrix(&self, layer_id: Uuid, comp_time_us: TimeUs) -> Option<Mat4> {
        let mut chain: Vec<Mat4> = Vec::new();
        let mut visited: HashSet<Uuid> = HashSet::new();
        let mut current = Some(layer_id);

        while let Some(id) = current {
            if chain.len() >= 32 || !visited.insert(id) {
                break;
            }
            let layer = self.layer_by_id(id)?;
            let local_time = layer.comp_to_local_time(comp_time_us);
            chain.push(layer.transform.evaluate_local_matrix(local_time));
            current = layer.parent_layer_id;
        }

        if chain.is_empty() {
            return None;
        }

        let mut world = Mat4::IDENTITY;
        for local in chain.into_iter().rev() {
            world *= local;
        }
        Some(world)
    }

    /// Runs the Primary Spine (`track_index == 0`) Magnetic Ripple pass when
    /// `self.magnetic_primary_track == true`. Returns exact timing deltas for Undo.
    pub fn apply_magnetic_ripple(&mut self) -> Vec<LayerTimingChange> {
        if !self.magnetic_primary_track {
            return Vec::new();
        }

        let mut spine_indices: Vec<(usize, TimeUs)> = self
            .layers
            .iter()
            .enumerate()
            .filter(|(_, l)| l.track_index == 0)
            .map(|(idx, l)| (idx, l.in_point_us))
            .collect();
        spine_indices.sort_by_key(|&(idx, in_us)| (in_us, idx));

        let mut changes = Vec::new();
        let mut primary_deltas: Vec<(Uuid, i64)> = Vec::new();
        let mut cursor = TimeUs::ZERO;

        for (idx, _) in spine_indices {
            let layer = &mut self.layers[idx];
            let dur = (layer.out_point_us.0 - layer.in_point_us.0).max(1);
            let delta = cursor.0 - layer.in_point_us.0;
            if delta != 0 {
                let old_start = layer.start_time_us;
                let old_in = layer.in_point_us;
                let old_out = layer.out_point_us;
                let new_start = TimeUs(old_start.0 + delta);
                let new_in = cursor;
                let new_out = TimeUs(cursor.0 + dur);

                layer.start_time_us = new_start;
                layer.in_point_us = new_in;
                layer.out_point_us = new_out;

                primary_deltas.push((layer.id, delta));
                changes.push(LayerTimingChange {
                    layer_id: layer.id,
                    old_start_time_us: old_start,
                    old_in_point_us: old_in,
                    old_out_point_us: old_out,
                    old_track_index: 0,
                    new_start_time_us: new_start,
                    new_in_point_us: new_in,
                    new_out_point_us: new_out,
                    new_track_index: 0,
                });
            }
            cursor = TimeUs(cursor.0 + dur);
        }

        if primary_deltas.is_empty() {
            return changes;
        }

        for layer in &mut self.layers {
            if layer.track_index == 0 {
                continue;
            }
            let Some(anchor_id) = layer.anchored_to_layer_id else {
                continue;
            };
            let Some(&(_, delta)) = primary_deltas.iter().find(|&&(id, _)| id == anchor_id) else {
                continue;
            };
            let new_in_raw = (layer.in_point_us.0 + delta).max(0);
            let effective_delta = new_in_raw - layer.in_point_us.0;
            if effective_delta == 0 {
                continue;
            }
            let old_start = layer.start_time_us;
            let old_in = layer.in_point_us;
            let old_out = layer.out_point_us;
            let new_start = TimeUs(old_start.0 + effective_delta);
            let new_in = TimeUs(old_in.0 + effective_delta);
            let new_out = TimeUs(old_out.0 + effective_delta);

            layer.start_time_us = new_start;
            layer.in_point_us = new_in;
            layer.out_point_us = new_out;

            changes.push(LayerTimingChange {
                layer_id: layer.id,
                old_start_time_us: old_start,
                old_in_point_us: old_in,
                old_out_point_us: old_out,
                old_track_index: layer.track_index,
                new_start_time_us: new_start,
                new_in_point_us: new_in,
                new_out_point_us: new_out,
                new_track_index: layer.track_index,
            });
        }

        changes
    }
}
