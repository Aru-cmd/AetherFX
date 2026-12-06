use aether_animation::{AnimatableProperty, Keyframe};
use aether_core_types::TimeUs;
use glam::{Mat4, Vec3};
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub enum PositionProp {
    Combined(AnimatableProperty<[f32; 3]>),
    Separated {
        x: AnimatableProperty<f32>,
        y: AnimatableProperty<f32>,
        z: AnimatableProperty<f32>,
    },
}

impl PositionProp {
    pub fn combined(initial: [f32; 3]) -> Self {
        Self::Combined(AnimatableProperty::new_static(
            "transform.position",
            Some("ADBE Position"),
            initial,
        ))
    }

    pub fn separated(initial: [f32; 3]) -> Self {
        Self::Separated {
            x: AnimatableProperty::new_static(
                "transform.position.x",
                Some("ADBE Position_0"),
                initial[0],
            ),
            y: AnimatableProperty::new_static(
                "transform.position.y",
                Some("ADBE Position_1"),
                initial[1],
            ),
            z: AnimatableProperty::new_static(
                "transform.position.z",
                Some("ADBE Position_2"),
                initial[2],
            ),
        }
    }

    #[inline]
    pub fn is_separated(&self) -> bool {
        matches!(self, Self::Separated { .. })
    }

    #[inline]
    pub fn evaluate(&self, local_time_us: TimeUs) -> [f32; 3] {
        match self {
            Self::Combined(prop) => prop.evaluate(local_time_us),
            Self::Separated { x, y, z } => [
                x.evaluate(local_time_us),
                y.evaluate(local_time_us),
                z.evaluate(local_time_us),
            ],
        }
    }

    /// Converts Combined position into Separated X/Y/Z channels, preserving existing keyframes.
    pub fn to_separated(&self, sample_time_us: TimeUs) -> Self {
        match self {
            Self::Separated { .. } => self.clone(),
            Self::Combined(prop) => {
                let sampled = prop.evaluate(sample_time_us);
                let mut x = AnimatableProperty::new_static(
                    "transform.position.x",
                    Some("ADBE Position_0"),
                    sampled[0],
                );
                let mut y = AnimatableProperty::new_static(
                    "transform.position.y",
                    Some("ADBE Position_1"),
                    sampled[1],
                );
                let mut z = AnimatableProperty::new_static(
                    "transform.position.z",
                    Some("ADBE Position_2"),
                    sampled[2],
                );
                for kf in prop.keyframes() {
                    x.upsert_keyframe(Keyframe::new(kf.time_us, kf.value[0], kf.interp));
                    y.upsert_keyframe(Keyframe::new(kf.time_us, kf.value[1], kf.interp));
                    z.upsert_keyframe(Keyframe::new(kf.time_us, kf.value[2], kf.interp));
                }
                Self::Separated { x, y, z }
            }
        }
    }

    /// Converts Separated X/Y/Z position back into Combined `[f32; 3]`, merging unique keyframe times.
    pub fn to_combined(&self, sample_time_us: TimeUs) -> Self {
        match self {
            Self::Combined(_) => self.clone(),
            Self::Separated { x, y, z } => {
                let sampled = self.evaluate(sample_time_us);
                let mut combined = AnimatableProperty::new_static(
                    "transform.position",
                    Some("ADBE Position"),
                    sampled,
                );
                let mut times: Vec<TimeUs> = x
                    .keyframes()
                    .iter()
                    .map(|k| k.time_us)
                    .chain(y.keyframes().iter().map(|k| k.time_us))
                    .chain(z.keyframes().iter().map(|k| k.time_us))
                    .collect();
                times.sort();
                times.dedup();
                for t in times {
                    let interp = x
                        .keyframes()
                        .iter()
                        .find(|k| k.time_us == t)
                        .map(|k| k.interp)
                        .or_else(|| {
                            y.keyframes()
                                .iter()
                                .find(|k| k.time_us == t)
                                .map(|k| k.interp)
                        })
                        .or_else(|| {
                            z.keyframes()
                                .iter()
                                .find(|k| k.time_us == t)
                                .map(|k| k.interp)
                        })
                        .unwrap_or_default();
                    let val = [x.evaluate(t), y.evaluate(t), z.evaluate(t)];
                    combined.upsert_keyframe(Keyframe::new(t, val, interp));
                }
                Self::Combined(combined)
            }
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TransformComponent {
    pub anchor: AnimatableProperty<[f32; 3]>,
    pub position: PositionProp,
    /// Ratio scale (`1.0 == 100%` in After Effects).
    pub scale: AnimatableProperty<[f32; 3]>,
    /// Rotation angles in degrees `(X, Y, Z)`.
    pub rotation: AnimatableProperty<[f32; 3]>,
    /// Normalized opacity `0.0..=1.0`.
    pub opacity: AnimatableProperty<f32>,
}

impl Default for TransformComponent {
    fn default() -> Self {
        Self::at_position([0.0, 0.0, 0.0])
    }
}

impl TransformComponent {
    pub fn at_position(pos: [f32; 3]) -> Self {
        Self {
            anchor: AnimatableProperty::new_static(
                "transform.anchor",
                Some("ADBE Anchor Point"),
                [0.0, 0.0, 0.0],
            ),
            position: PositionProp::combined(pos),
            scale: AnimatableProperty::new_static(
                "transform.scale",
                Some("ADBE Scale"),
                [1.0, 1.0, 1.0],
            ),
            rotation: AnimatableProperty::new_static(
                "transform.rotation",
                Some("ADBE Rotate Z"),
                [0.0, 0.0, 0.0],
            ),
            opacity: AnimatableProperty::new_static(
                "transform.opacity",
                Some("ADBE Opacity"),
                1.0,
            ),
        }
    }

    /// Evaluates local 3D affine matrix at layer-local `local_time_us`:
    /// `Translate(pos) * RotateZ * RotateY * RotateX * Scale * Translate(-anchor)`.
    pub fn evaluate_local_matrix(&self, local_time_us: TimeUs) -> Mat4 {
        let anchor = Vec3::from_array(self.anchor.evaluate(local_time_us));
        let pos = Vec3::from_array(self.position.evaluate(local_time_us));
        let scale = Vec3::from_array(self.scale.evaluate(local_time_us));
        let rot_deg = self.rotation.evaluate(local_time_us);

        Mat4::from_translation(pos)
            * Mat4::from_rotation_z(rot_deg[2].to_radians())
            * Mat4::from_rotation_y(rot_deg[1].to_radians())
            * Mat4::from_rotation_x(rot_deg[0].to_radians())
            * Mat4::from_scale(scale)
            * Mat4::from_translation(-anchor)
    }
}
