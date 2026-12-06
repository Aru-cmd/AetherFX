use aether_core_types::TimeUs;
use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::bezier::{eval_ae_temporal_ease, eval_ae_zero_delta_hermite, eval_cubic_bezier};
use crate::spatial::{
    arc_length_to_param, build_arc_length_lut, eval_cubic_bezier_3d, has_spatial_curve,
    SPATIAL_LUT_SEGMENTS,
};

#[derive(Debug, Clone, Copy, PartialEq, Default, Serialize, Deserialize)]
pub enum InterpolationType {
    Hold,
    #[default]
    Linear,
    /// Normalized Cubic Bezier handles (`x` clamped `0..1`, `y` unbounded for overshoot).
    CubicBezier {
        out_x: f32,
        out_y: f32,
        in_x: f32,
        in_y: f32,
    },
    /// Direct After Effects temporal ease (`speed` in value-units/sec, `influence` in `0.1..100%`).
    AeTemporalEase {
        out_speed: f64,
        out_influence: f64,
        in_speed: f64,
        in_influence: f64,
    },
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Keyframe<T> {
    pub id: Uuid,
    /// Layer-local timestamp relative to `layer.start_time_us`.
    pub time_us: TimeUs,
    pub value: T,
    pub interp: InterpolationType,
    pub spatial_in_tangent: Option<[f32; 3]>,
    pub spatial_out_tangent: Option<[f32; 3]>,
}

impl<T> Keyframe<T> {
    pub fn new(time_us: TimeUs, value: T, interp: InterpolationType) -> Self {
        Self {
            id: Uuid::new_v4(),
            time_us,
            value,
            interp,
            spatial_in_tangent: None,
            spatial_out_tangent: None,
        }
    }

    pub fn with_spatial_tangents(
        mut self,
        in_tangent: Option<[f32; 3]>,
        out_tangent: Option<[f32; 3]>,
    ) -> Self {
        self.spatial_in_tangent = in_tangent;
        self.spatial_out_tangent = out_tangent;
        self
    }
}

pub trait AnimatableValue: Clone + PartialEq {
    /// Linearly interpolates `a -> b` with unbounded `t` so Bezier overshoot works accurately.
    fn lerp_unbounded(a: &Self, b: &Self, t: f64) -> Self;

    /// Signed delta for 1D values, or Euclidean distance for vector values.
    fn signed_or_euclidean_delta(a: &Self, b: &Self) -> f64;

    /// Direct 1D Hermite/Bezier value evaluation when `|dv| < 1e-7`.
    fn apply_zero_delta_hermite(
        v0: &Self,
        out_speed: f64,
        out_influence: f64,
        in_speed: f64,
        in_influence: f64,
        dt_sec: f64,
        t_norm: f64,
    ) -> Self;

    /// Evaluates the segment `[k0, k1]` at normalized time `t_norm` in `[0.0, 1.0]`.
    fn evaluate_segment(
        k0: &Keyframe<Self>,
        k1: &Keyframe<Self>,
        t_norm: f64,
        dt_sec: f64,
    ) -> Self {
        match k0.interp {
            InterpolationType::Hold => k0.value.clone(),
            InterpolationType::Linear => Self::lerp_unbounded(&k0.value, &k1.value, t_norm),
            InterpolationType::CubicBezier {
                out_x,
                out_y,
                in_x,
                in_y,
            } => {
                let eased = eval_cubic_bezier(
                    f64::from(out_x),
                    f64::from(out_y),
                    f64::from(in_x),
                    f64::from(in_y),
                    t_norm,
                );
                Self::lerp_unbounded(&k0.value, &k1.value, eased)
            }
            InterpolationType::AeTemporalEase {
                out_speed,
                out_influence,
                in_speed,
                in_influence,
            } => {
                let dv = Self::signed_or_euclidean_delta(&k0.value, &k1.value);
                if dv.abs() < 1e-7 {
                    return Self::apply_zero_delta_hermite(
                        &k0.value,
                        out_speed,
                        out_influence,
                        in_speed,
                        in_influence,
                        dt_sec,
                        t_norm,
                    );
                }
                let eased = eval_ae_temporal_ease(
                    out_speed,
                    out_influence,
                    in_speed,
                    in_influence,
                    dt_sec,
                    dv,
                    t_norm,
                );
                Self::lerp_unbounded(&k0.value, &k1.value, eased)
            }
        }
    }
}

impl AnimatableValue for f32 {
    #[inline]
    fn lerp_unbounded(a: &Self, b: &Self, t: f64) -> Self {
        (f64::from(*a) + (f64::from(*b) - f64::from(*a)) * t) as f32
    }

    #[inline]
    fn signed_or_euclidean_delta(a: &Self, b: &Self) -> f64 {
        f64::from(*b) - f64::from(*a)
    }

    #[inline]
    fn apply_zero_delta_hermite(
        v0: &Self,
        out_speed: f64,
        out_influence: f64,
        in_speed: f64,
        in_influence: f64,
        dt_sec: f64,
        t_norm: f64,
    ) -> Self {
        eval_ae_zero_delta_hermite(
            f64::from(*v0),
            out_speed,
            out_influence,
            in_speed,
            in_influence,
            dt_sec,
            t_norm,
        ) as f32
    }
}

impl AnimatableValue for f64 {
    #[inline]
    fn lerp_unbounded(a: &Self, b: &Self, t: f64) -> Self {
        *a + (*b - *a) * t
    }

    #[inline]
    fn signed_or_euclidean_delta(a: &Self, b: &Self) -> f64 {
        *b - *a
    }

    #[inline]
    fn apply_zero_delta_hermite(
        v0: &Self,
        out_speed: f64,
        out_influence: f64,
        in_speed: f64,
        in_influence: f64,
        dt_sec: f64,
        t_norm: f64,
    ) -> Self {
        eval_ae_zero_delta_hermite(
            *v0,
            out_speed,
            out_influence,
            in_speed,
            in_influence,
            dt_sec,
            t_norm,
        )
    }
}

impl AnimatableValue for [f32; 2] {
    #[inline]
    fn lerp_unbounded(a: &Self, b: &Self, t: f64) -> Self {
        [
            f32::lerp_unbounded(&a[0], &b[0], t),
            f32::lerp_unbounded(&a[1], &b[1], t),
        ]
    }

    #[inline]
    fn signed_or_euclidean_delta(a: &Self, b: &Self) -> f64 {
        let dx = f64::from(b[0]) - f64::from(a[0]);
        let dy = f64::from(b[1]) - f64::from(a[1]);
        (dx * dx + dy * dy).sqrt()
    }

    #[inline]
    fn apply_zero_delta_hermite(
        v0: &Self,
        _out_speed: f64,
        _out_influence: f64,
        _in_speed: f64,
        _in_influence: f64,
        _dt_sec: f64,
        _t_norm: f64,
    ) -> Self {
        *v0
    }
}

impl AnimatableValue for [f32; 3] {
    #[inline]
    fn lerp_unbounded(a: &Self, b: &Self, t: f64) -> Self {
        [
            f32::lerp_unbounded(&a[0], &b[0], t),
            f32::lerp_unbounded(&a[1], &b[1], t),
            f32::lerp_unbounded(&a[2], &b[2], t),
        ]
    }

    #[inline]
    fn signed_or_euclidean_delta(a: &Self, b: &Self) -> f64 {
        let dx = f64::from(b[0]) - f64::from(a[0]);
        let dy = f64::from(b[1]) - f64::from(a[1]);
        let dz = f64::from(b[2]) - f64::from(a[2]);
        (dx * dx + dy * dy + dz * dz).sqrt()
    }

    #[inline]
    fn apply_zero_delta_hermite(
        v0: &Self,
        _out_speed: f64,
        _out_influence: f64,
        _in_speed: f64,
        _in_influence: f64,
        _dt_sec: f64,
        _t_norm: f64,
    ) -> Self {
        *v0
    }

    fn evaluate_segment(
        k0: &Keyframe<Self>,
        k1: &Keyframe<Self>,
        t_norm: f64,
        dt_sec: f64,
    ) -> Self {
        if !has_spatial_curve(k0.spatial_out_tangent, k1.spatial_in_tangent) {
            return match k0.interp {
                InterpolationType::Hold => k0.value,
                InterpolationType::Linear => Self::lerp_unbounded(&k0.value, &k1.value, t_norm),
                InterpolationType::CubicBezier {
                    out_x,
                    out_y,
                    in_x,
                    in_y,
                } => {
                    let eased = eval_cubic_bezier(
                        f64::from(out_x),
                        f64::from(out_y),
                        f64::from(in_x),
                        f64::from(in_y),
                        t_norm,
                    );
                    Self::lerp_unbounded(&k0.value, &k1.value, eased)
                }
                InterpolationType::AeTemporalEase {
                    out_speed,
                    out_influence,
                    in_speed,
                    in_influence,
                } => {
                    let dv = Self::signed_or_euclidean_delta(&k0.value, &k1.value);
                    if dv.abs() < 1e-7 {
                        return k0.value;
                    }
                    let eased = eval_ae_temporal_ease(
                        out_speed,
                        out_influence,
                        in_speed,
                        in_influence,
                        dt_sec,
                        dv,
                        t_norm,
                    );
                    Self::lerp_unbounded(&k0.value, &k1.value, eased)
                }
            };
        }

        if matches!(k0.interp, InterpolationType::Hold) {
            return k0.value;
        }

        let p0 = k0.value;
        let p3 = k1.value;
        let out_t = k0.spatial_out_tangent.unwrap_or([0.0; 3]);
        let in_t = k1.spatial_in_tangent.unwrap_or([0.0; 3]);
        let c1 = [p0[0] + out_t[0], p0[1] + out_t[1], p0[2] + out_t[2]];
        let c2 = [p3[0] + in_t[0], p3[1] + in_t[1], p3[2] + in_t[2]];

        let lut = build_arc_length_lut(p0, c1, c2, p3);
        let total_arc_len = lut[SPATIAL_LUT_SEGMENTS];
        if total_arc_len < 1e-7 {
            return p0;
        }

        let eased_progress = match k0.interp {
            InterpolationType::Hold => 0.0,
            InterpolationType::Linear => t_norm,
            InterpolationType::CubicBezier {
                out_x,
                out_y,
                in_x,
                in_y,
            } => eval_cubic_bezier(
                f64::from(out_x),
                f64::from(out_y),
                f64::from(in_x),
                f64::from(in_y),
                t_norm,
            ),
            InterpolationType::AeTemporalEase {
                out_speed,
                out_influence,
                in_speed,
                in_influence,
            } => {
                // Uses total 3D arc length as dv, supporting even closed loops where p0 == p3!
                eval_ae_temporal_ease(
                    out_speed,
                    out_influence,
                    in_speed,
                    in_influence,
                    dt_sec,
                    total_arc_len,
                    t_norm,
                )
            }
        };

        let s = arc_length_to_param(&lut, eased_progress);
        eval_cubic_bezier_3d(p0, c1, c2, p3, s)
    }
}

impl AnimatableValue for [f32; 4] {
    #[inline]
    fn lerp_unbounded(a: &Self, b: &Self, t: f64) -> Self {
        [
            f32::lerp_unbounded(&a[0], &b[0], t),
            f32::lerp_unbounded(&a[1], &b[1], t),
            f32::lerp_unbounded(&a[2], &b[2], t),
            f32::lerp_unbounded(&a[3], &b[3], t),
        ]
    }

    #[inline]
    fn signed_or_euclidean_delta(a: &Self, b: &Self) -> f64 {
        a.iter()
            .zip(b.iter())
            .map(|(av, bv)| {
                let d = f64::from(*bv) - f64::from(*av);
                d * d
            })
            .sum::<f64>()
            .sqrt()
    }

    #[inline]
    fn apply_zero_delta_hermite(
        v0: &Self,
        _out_speed: f64,
        _out_influence: f64,
        _in_speed: f64,
        _in_influence: f64,
        _dt_sec: f64,
        _t_norm: f64,
    ) -> Self {
        *v0
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AnimatableProperty<T> {
    pub prop_id: String,
    pub ae_match_name: Option<String>,
    pub static_value: T,
    pub expression: Option<String>,
    /// Strictly sorted ascending by `time_us`.
    keyframes: Vec<Keyframe<T>>,
}

impl<T: AnimatableValue> AnimatableProperty<T> {
    pub fn new_static(
        prop_id: impl Into<String>,
        ae_match_name: Option<&str>,
        static_value: T,
    ) -> Self {
        Self {
            prop_id: prop_id.into(),
            ae_match_name: ae_match_name.map(str::to_owned),
            static_value,
            expression: None,
            keyframes: Vec::new(),
        }
    }

    #[inline]
    pub fn keyframes(&self) -> &[Keyframe<T>] {
        &self.keyframes
    }

    #[inline]
    pub fn is_animated(&self) -> bool {
        !self.keyframes.is_empty()
    }

    /// Inserts a keyframe maintaining ascending `time_us` order,
    /// replacing any existing keyframe at the exact same `time_us`.
    pub fn upsert_keyframe(&mut self, kf: Keyframe<T>) {
        match self
            .keyframes
            .binary_search_by_key(&kf.time_us, |k| k.time_us)
        {
            Ok(idx) => self.keyframes[idx] = kf,
            Err(idx) => self.keyframes.insert(idx, kf),
        }
    }

    /// Removes a keyframe by UUID, returning it if found.
    pub fn remove_keyframe_by_id(&mut self, id: Uuid) -> Option<Keyframe<T>> {
        let pos = self.keyframes.iter().position(|k| k.id == id)?;
        Some(self.keyframes.remove(pos))
    }

    /// Evaluates the property at layer-local `time_us` in `O(log N)`.
    pub fn evaluate(&self, time_us: TimeUs) -> T {
        let base = if self.keyframes.is_empty() {
            self.static_value.clone()
        } else if time_us <= self.keyframes[0].time_us {
            self.keyframes[0].value.clone()
        } else {
            let last_idx = self.keyframes.len() - 1;
            if time_us >= self.keyframes[last_idx].time_us {
                self.keyframes[last_idx].value.clone()
            } else {
                // First index whose time_us > target time_us
                let right_idx = self.keyframes.partition_point(|k| k.time_us <= time_us);
                let left_idx = right_idx - 1;
                let k0 = &self.keyframes[left_idx];
                if k0.time_us == time_us {
                    k0.value.clone()
                } else {
                    let k1 = &self.keyframes[right_idx];
                    let dt_us = k1.time_us.0 - k0.time_us.0;
                    if dt_us <= 0 {
                        k1.value.clone()
                    } else {
                        let t_norm = (time_us.0 - k0.time_us.0) as f64 / dt_us as f64;
                        let dt_sec = dt_us as f64 / 1_000_000.0;
                        T::evaluate_segment(k0, k1, t_norm, dt_sec)
                    }
                }
            }
        };

        // Fase 1 expression hook: pass-through; Fase 5 invokes Mini AE Expression Evaluator.
        if let Some(_expr) = &self.expression {
            return base;
        }
        base
    }
}
