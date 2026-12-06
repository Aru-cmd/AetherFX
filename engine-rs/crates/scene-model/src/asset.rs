use std::collections::BTreeMap;

use aether_core_types::TimeUs;
use serde::{Deserialize, Serialize};
use uuid::Uuid;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum AssetKind {
    Video,
    Image,
    Audio,
    Font,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct MediaAsset {
    pub id: Uuid,
    pub uri: String,
    pub display_name: String,
    pub kind: AssetKind,
    pub duration_us: Option<TimeUs>,
    pub width: Option<u32>,
    pub height: Option<u32>,
}

/// Deterministic asset registry keyed by `Uuid` (uses `BTreeMap` for stable `.aefx` serialization).
#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
pub struct AssetRegistry {
    pub assets: BTreeMap<Uuid, MediaAsset>,
}

impl AssetRegistry {
    pub fn insert(&mut self, asset: MediaAsset) -> Option<MediaAsset> {
        self.assets.insert(asset.id, asset)
    }

    pub fn get(&self, id: Uuid) -> Option<&MediaAsset> {
        self.assets.get(&id)
    }

    pub fn remove(&mut self, id: Uuid) -> Option<MediaAsset> {
        self.assets.remove(&id)
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TemplateSlot {
    pub id: Uuid,
    pub label: String,
    pub bound_asset_id: Option<Uuid>,
    pub required_duration_us: TimeUs,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CompMarker {
    pub id: Uuid,
    pub time_us: TimeUs,
    pub label: String,
}
