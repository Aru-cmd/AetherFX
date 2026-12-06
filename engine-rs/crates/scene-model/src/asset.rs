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

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum VideoColorSpace {
    #[default]
    Bt709 = 0,
    Bt601 = 1,
    Bt2020 = 2,
}

impl VideoColorSpace {
    pub const fn from_u8(val: u8) -> Self {
        match val {
            1 => Self::Bt601,
            2 => Self::Bt2020,
            _ => Self::Bt709,
        }
    }
}

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum VideoTransferFunc {
    #[default]
    Sdr = 0,
    Pq = 1,
    Hlg = 2,
}

impl VideoTransferFunc {
    pub const fn from_u8(val: u8) -> Self {
        match val {
            1 => Self::Pq,
            2 => Self::Hlg,
            _ => Self::Sdr,
        }
    }
}

/// Extracts the canonical 56-bit handle key from a `Uuid` for typed C-ABI resource handles.
#[inline]
pub const fn uuid_to_key56(id: Uuid) -> u64 {
    (id.as_u128() as u64) & 0x00FF_FFFF_FFFF_FFFF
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
    #[serde(default)]
    pub color_space: VideoColorSpace,
    #[serde(default)]
    pub transfer_func: VideoTransferFunc,
    #[serde(default)]
    pub has_audio: bool,
    #[serde(default)]
    pub rotation_deg: i32,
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

    pub fn find_by_key56(&self, key56: u64) -> Option<&MediaAsset> {
        let masked = key56 & 0x00FF_FFFF_FFFF_FFFF;
        self.assets
            .values()
            .find(|asset| uuid_to_key56(asset.id) == masked)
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
