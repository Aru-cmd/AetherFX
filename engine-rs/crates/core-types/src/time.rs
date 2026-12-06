use serde::{Deserialize, Serialize};

/// Canonical timestamp & duration in microseconds (1s = 1_000_000 us).
/// Never use floating-point seconds for canonical timeline timing.
#[repr(transparent)]
#[derive(
    Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Default, Serialize, Deserialize,
)]
pub struct TimeUs(pub i64);

impl TimeUs {
    pub const ZERO: Self = Self(0);
    pub const ONE_SECOND: Self = Self(1_000_000);

    #[inline]
    pub const fn from_millis(ms: i64) -> Self {
        Self(ms * 1_000)
    }

    #[inline]
    pub fn from_seconds_f64(sec: f64) -> Self {
        Self((sec * 1_000_000.0).round() as i64)
    }

    #[inline]
    pub fn as_seconds_f64(self) -> f64 {
        self.0 as f64 / 1_000_000.0
    }

    /// Exact frame index to microsecond timestamp using rational FPS.
    /// Uses ceiling division so `to_frame_floor(from_frame(f, fps), fps) == f`
    /// holds without off-by-one truncation drift for all rational frame rates.
    #[inline]
    pub fn from_frame(frame_idx: i64, fps: Rational) -> Self {
        debug_assert!(fps.num > 0 && fps.den > 0);
        let num = frame_idx as i128 * fps.den as i128 * 1_000_000i128;
        let den = fps.num as i128;
        let us = if num >= 0 {
            (num as u128).div_ceil(den as u128) as i128
        } else {
            num / den
        };
        Self(us as i64)
    }

    /// Floor frame index for a given timestamp.
    #[inline]
    pub fn to_frame_floor(self, fps: Rational) -> i64 {
        debug_assert!(fps.num > 0 && fps.den > 0);
        let num = self.0 as i128 * fps.num as i128;
        let den = fps.den as i128 * 1_000_000i128;
        num.div_euclid(den) as i64
    }
}

/// Rational frame rate (e.g. 24000/1001 for 23.976fps, 60/1 for 60fps).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub struct Rational {
    pub num: i64,
    pub den: i64,
}

impl Rational {
    pub const FPS_23_976: Self = Self {
        num: 24_000,
        den: 1_001,
    };
    pub const FPS_24: Self = Self { num: 24, den: 1 };
    pub const FPS_25: Self = Self { num: 25, den: 1 };
    pub const FPS_30: Self = Self { num: 30, den: 1 };
    pub const FPS_60: Self = Self { num: 60, den: 1 };

    #[inline]
    pub fn as_f64(self) -> f64 {
        self.num as f64 / self.den as f64
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn frame_roundtrip_30_and_60_fps() {
        for frame in [0, 1, 29, 30, 1800, 54_000] {
            let t30 = TimeUs::from_frame(frame, Rational::FPS_30);
            assert_eq!(t30.to_frame_floor(Rational::FPS_30), frame);
            let t60 = TimeUs::from_frame(frame, Rational::FPS_60);
            assert_eq!(t60.to_frame_floor(Rational::FPS_60), frame);
        }
    }

    #[test]
    fn ntsc_23_976_stays_accurate_over_30_minutes() {
        // 30 minutes at 23.976fps = ~43,156 frames
        let frame = 43_156;
        let t = TimeUs::from_frame(frame, Rational::FPS_23_976);
        assert_eq!(t.to_frame_floor(Rational::FPS_23_976), frame);
    }
}
