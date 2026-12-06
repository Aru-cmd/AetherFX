use serde::{Deserialize, Serialize};

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
pub enum DeviceTier {
    Entry = 1,
    MidRange = 2,
    HighEnd = 3,
}

/// Hardware capabilities probed on device startup (Android JNI / Desktop).
/// Shared directly across C-ABI with platform-hal.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct CapabilityFlags {
    pub tier: u8,
    pub gles_major: u8,
    pub gles_minor: u8,
    pub has_vulkan_1_1: u8,
    pub has_fp16_fbo: u8,
    pub has_compute_shader: u8,
    pub max_texture_size: u16,
    pub max_hw_decoders: u16,
    pub total_ram_mb: u32,
    pub force_unlock_override: u8,
}

impl Default for CapabilityFlags {
    fn default() -> Self {
        // Conservative Tier 1 baseline safe for Android 9 (API 28) entry devices.
        Self {
            tier: DeviceTier::Entry as u8,
            gles_major: 3,
            gles_minor: 0,
            has_vulkan_1_1: 0,
            has_fp16_fbo: 0,
            has_compute_shader: 0,
            max_texture_size: 4096,
            max_hw_decoders: 3,
            total_ram_mb: 3072,
            force_unlock_override: 0,
        }
    }
}

impl CapabilityFlags {
    /// Deterministic hardware tier classification matching Spec 01 §2.2.
    pub fn classify_tier(&self) -> DeviceTier {
        if self.force_unlock_override != 0 {
            return DeviceTier::HighEnd;
        }
        if self.total_ram_mb >= 7500
            && self.has_fp16_fbo != 0
            && (self.has_compute_shader != 0 || self.has_vulkan_1_1 != 0)
            && self.max_hw_decoders >= 6
        {
            DeviceTier::HighEnd
        } else if self.total_ram_mb >= 5000 && self.max_hw_decoders >= 4 {
            DeviceTier::MidRange
        } else {
            DeviceTier::Entry
        }
    }

    pub fn effective_tier(&self) -> DeviceTier {
        match self.tier {
            3 => DeviceTier::HighEnd,
            2 => DeviceTier::MidRange,
            _ => self.classify_tier(),
        }
    }

    /// Adaptive motion blur samples per tier (preview vs export).
    pub fn motion_blur_samples(&self, is_export: bool) -> u8 {
        match (self.effective_tier(), is_export) {
            (DeviceTier::Entry, false) => 4,
            (DeviceTier::Entry, true) => 8,
            (DeviceTier::MidRange, false) => 8,
            (DeviceTier::MidRange, true) => 16,
            (DeviceTier::HighEnd, false) => 16,
            (DeviceTier::HighEnd, true) => 32,
        }
    }

    /// Active hardware decoder pool budget (always leaves 1 slot for system/encoder).
    pub fn decoder_pool_capacity(&self) -> u16 {
        self.max_hw_decoders.saturating_sub(1).clamp(2, 12)
    }

    pub fn can_use_fp16_pipeline(&self) -> bool {
        self.has_fp16_fbo != 0 && self.effective_tier() == DeviceTier::HighEnd
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn entry_android9_defaults_to_tier1() {
        let caps = CapabilityFlags::default();
        assert_eq!(caps.classify_tier(), DeviceTier::Entry);
        assert_eq!(caps.decoder_pool_capacity(), 2);
        assert!(!caps.can_use_fp16_pipeline());
    }

    #[test]
    fn flagship_unlocks_tier3_and_fp16() {
        let mut caps = CapabilityFlags {
            tier: 0,
            gles_major: 3,
            gles_minor: 2,
            has_vulkan_1_1: 1,
            has_fp16_fbo: 1,
            has_compute_shader: 1,
            max_texture_size: 16384,
            max_hw_decoders: 10,
            total_ram_mb: 12288,
            force_unlock_override: 0,
        };
        assert_eq!(caps.classify_tier(), DeviceTier::HighEnd);
        caps.tier = caps.classify_tier() as u8;
        assert!(caps.can_use_fp16_pipeline());
        assert_eq!(caps.motion_blur_samples(true), 32);
    }
}
