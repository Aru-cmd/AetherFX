pub mod bezier;
pub mod property;
pub mod spatial;

pub use bezier::{
    eval_ae_temporal_ease, eval_ae_zero_delta_hermite, eval_cubic_bezier, solve_cubic_bezier_u,
};
pub use property::{AnimatableProperty, AnimatableValue, InterpolationType, Keyframe};
pub use spatial::{
    arc_length_to_param, build_arc_length_lut, eval_cubic_bezier_3d, has_spatial_curve,
    SPATIAL_LUT_SEGMENTS,
};

#[cfg(test)]
mod tests {
    use super::*;
    use aether_core_types::TimeUs;

    #[test]
    fn static_property_returns_static_value() {
        let prop = AnimatableProperty::new_static("opacity", Some("ADBE Opacity"), 0.75f32);
        assert!(!prop.is_animated());
        assert!((prop.evaluate(TimeUs::ZERO) - 0.75).abs() < 1e-6);
        assert!((prop.evaluate(TimeUs::from_millis(5_000)) - 0.75).abs() < 1e-6);
    }

    #[test]
    fn single_keyframe_clamps_everywhere() {
        let mut prop = AnimatableProperty::new_static("opacity", None, 1.0f32);
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(1_000),
            0.4f32,
            InterpolationType::Linear,
        ));
        assert!((prop.evaluate(TimeUs::ZERO) - 0.4).abs() < 1e-6);
        assert!((prop.evaluate(TimeUs::from_millis(1_000)) - 0.4).abs() < 1e-6);
        assert!((prop.evaluate(TimeUs::from_millis(9_000)) - 0.4).abs() < 1e-6);
    }

    #[test]
    fn clamps_before_first_and_after_last_keyframe() {
        let mut prop = AnimatableProperty::new_static("x", None, 0.0f32);
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(1_000),
            10.0,
            InterpolationType::Linear,
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(3_000),
            50.0,
            InterpolationType::Linear,
        ));
        assert!((prop.evaluate(TimeUs::ZERO) - 10.0).abs() < 1e-6);
        assert!((prop.evaluate(TimeUs::from_millis(5_000)) - 50.0).abs() < 1e-6);
    }

    #[test]
    fn out_of_order_insertion_sorts_and_replaces_duplicate_time() {
        let mut prop = AnimatableProperty::new_static("x", None, 0.0f32);
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(2_000),
            200.0,
            InterpolationType::Linear,
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::ZERO,
            0.0,
            InterpolationType::Linear,
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(1_000),
            50.0,
            InterpolationType::Linear,
        ));
        // Replace keyframe at 1_000 ms
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(1_000),
            100.0,
            InterpolationType::Linear,
        ));
        assert_eq!(prop.keyframes().len(), 3);
        assert_eq!(prop.keyframes()[0].time_us, TimeUs::ZERO);
        assert_eq!(prop.keyframes()[1].time_us, TimeUs::from_millis(1_000));
        assert_eq!(prop.keyframes()[2].time_us, TimeUs::from_millis(2_000));
        assert!((prop.evaluate(TimeUs::from_millis(1_000)) - 100.0).abs() < 1e-6);
    }

    #[test]
    fn hold_interpolation_steps_cleanly() {
        let mut prop = AnimatableProperty::new_static("step", None, 0.0f32);
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::ZERO,
            10.0,
            InterpolationType::Hold,
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(1_000),
            90.0,
            InterpolationType::Linear,
        ));
        assert!((prop.evaluate(TimeUs::from_millis(999)) - 10.0).abs() < 1e-6);
        assert!((prop.evaluate(TimeUs::from_millis(1_000)) - 90.0).abs() < 1e-6);
    }

    #[test]
    fn linear_interpolation_scalar_and_vectors() {
        let mut prop = AnimatableProperty::new_static("color", None, [0.0f32; 4]);
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::ZERO,
            [0.0, 1.0, 0.2, 0.5],
            InterpolationType::Linear,
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(2_000),
            [1.0, 0.0, 0.8, 1.0],
            InterpolationType::Linear,
        ));
        let mid = prop.evaluate(TimeUs::from_millis(1_000));
        assert!((mid[0] - 0.5).abs() < 1e-5);
        assert!((mid[1] - 0.5).abs() < 1e-5);
        assert!((mid[2] - 0.5).abs() < 1e-5);
        assert!((mid[3] - 0.75).abs() < 1e-5);
    }

    #[test]
    fn cubic_bezier_linear_identity_matches_linear() {
        for i in 0..=10 {
            let t = i as f64 / 10.0;
            let y = eval_cubic_bezier(1.0 / 3.0, 1.0 / 3.0, 2.0 / 3.0, 2.0 / 3.0, t);
            assert!((y - t).abs() < 1e-5, "t={t}, y={y}");
        }
    }

    #[test]
    fn cubic_bezier_symmetric_ease_in_out_hits_midpoint() {
        let y_mid = eval_cubic_bezier(0.42, 0.0, 0.58, 1.0, 0.5);
        assert!((y_mid - 0.5).abs() < 1e-5, "y_mid={y_mid}");
        let y_early = eval_cubic_bezier(0.42, 0.0, 0.58, 1.0, 0.25);
        let y_late = eval_cubic_bezier(0.42, 0.0, 0.58, 1.0, 0.75);
        assert!(y_early < 0.25);
        assert!(y_late > 0.75);
        assert!(((y_early + y_late) - 1.0).abs() < 1e-5);
    }

    #[test]
    fn cubic_bezier_vertical_tangent_triggers_bisection_without_nan() {
        // B'_x(0) = 0 and B'_x(1) = 0 when x1 = 0, x2 = 1 -> steep derivative extremes
        let cases = [
            (0.0, 0.0, 1.0, 1.0),
            (0.0, 1.0, 1.0, 0.0),
            (1.0, 0.0, 0.0, 1.0),
        ];
        for (x1, y1, x2, y2) in cases {
            for i in 0..=20 {
                let t = i as f64 / 20.0;
                let y = eval_cubic_bezier(x1, y1, x2, y2, t);
                assert!(y.is_finite(), "non-finite y for t={t}");
            }
        }
    }

    #[test]
    fn cubic_bezier_supports_negative_and_positive_overshoot() {
        let mut prop = AnimatableProperty::new_static("scale", None, 1.0f32);
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::ZERO,
            0.0,
            InterpolationType::CubicBezier {
                out_x: 0.3,
                out_y: -0.6,
                in_x: 0.7,
                in_y: 1.6,
            },
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(1_000),
            100.0,
            InterpolationType::Linear,
        ));

        let early = prop.evaluate(TimeUs::from_millis(150));
        let late = prop.evaluate(TimeUs::from_millis(850));
        assert!(early < 0.0, "expected negative overshoot, got {early}");
        assert!(late > 100.0, "expected positive overshoot, got {late}");
    }

    #[test]
    fn ae_temporal_ease_constant_speed_matches_linear() {
        let mut prop = AnimatableProperty::new_static("pos_x", None, 0.0f32);
        // 0 -> 100 over 2s => linear speed = 50 units/sec
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::ZERO,
            0.0,
            InterpolationType::AeTemporalEase {
                out_speed: 50.0,
                out_influence: 33.3333,
                in_speed: 50.0,
                in_influence: 33.3333,
            },
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(2_000),
            100.0,
            InterpolationType::Linear,
        ));

        for ms in [0, 250, 500, 1_000, 1_500, 2_000] {
            let expected = (ms as f32 / 2_000.0) * 100.0;
            let actual = prop.evaluate(TimeUs::from_millis(ms));
            assert!(
                (actual - expected).abs() < 1e-3,
                "ms={ms}: actual={actual}, expected={expected}"
            );
        }
    }

    #[test]
    fn ae_temporal_ease_decreasing_value_signed_dv() {
        let mut prop = AnimatableProperty::new_static("rot", None, 0.0f32);
        // 100 -> 0 over 2s => signed linear speed = -50 units/sec
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::ZERO,
            100.0,
            InterpolationType::AeTemporalEase {
                out_speed: -50.0,
                out_influence: 33.3333,
                in_speed: -50.0,
                in_influence: 33.3333,
            },
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(2_000),
            0.0,
            InterpolationType::Linear,
        ));

        let mid = prop.evaluate(TimeUs::from_millis(1_000));
        assert!((mid - 50.0).abs() < 1e-3, "mid={mid}");
        let q1 = prop.evaluate(TimeUs::from_millis(500));
        assert!((q1 - 75.0).abs() < 1e-3, "q1={q1}");
    }

    #[test]
    fn ae_temporal_ease_easy_ease_zero_speed_symmetry() {
        let mut prop = AnimatableProperty::new_static("opacity", None, 0.0f32);
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::ZERO,
            0.0,
            InterpolationType::AeTemporalEase {
                out_speed: 0.0,
                out_influence: 33.3333,
                in_speed: 0.0,
                in_influence: 33.3333,
            },
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(1_000),
            1.0,
            InterpolationType::Linear,
        ));

        let q1 = prop.evaluate(TimeUs::from_millis(250));
        let mid = prop.evaluate(TimeUs::from_millis(500));
        let q3 = prop.evaluate(TimeUs::from_millis(750));
        assert!(q1 < 0.25);
        assert!((mid - 0.5).abs() < 1e-4);
        assert!(q3 > 0.75);
        assert!(((q1 + q3) - 1.0).abs() < 1e-4);
    }

    #[test]
    fn ae_temporal_ease_zero_dv_flat_returns_constant_without_nan() {
        let mut prop = AnimatableProperty::new_static("x", None, 100.0f32);
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::ZERO,
            100.0,
            InterpolationType::AeTemporalEase {
                out_speed: 0.0,
                out_influence: 50.0,
                in_speed: 0.0,
                in_influence: 50.0,
            },
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(1_000),
            100.0,
            InterpolationType::Linear,
        ));

        let mid = prop.evaluate(TimeUs::from_millis(500));
        assert!(mid.is_finite());
        assert!((mid - 100.0).abs() < 1e-5);
    }

    #[test]
    fn ae_temporal_ease_zero_dv_hermite_bounce_has_no_nan() {
        let mut prop = AnimatableProperty::new_static("bounce", None, 100.0f32);
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::ZERO,
            100.0,
            InterpolationType::AeTemporalEase {
                out_speed: 200.0,
                out_influence: 50.0,
                in_speed: -200.0,
                in_influence: 50.0,
            },
        ));
        prop.upsert_keyframe(Keyframe::new(
            TimeUs::from_millis(1_000),
            100.0,
            InterpolationType::Linear,
        ));

        let mid = prop.evaluate(TimeUs::from_millis(500));
        assert!(mid.is_finite());
        assert!(mid > 130.0, "expected positive Hermite arc peak, got {mid}");
        assert!((prop.evaluate(TimeUs::ZERO) - 100.0).abs() < 1e-5);
        assert!((prop.evaluate(TimeUs::from_millis(1_000)) - 100.0).abs() < 1e-5);
    }

    #[test]
    fn spatial_bezier_3d_arc_length_lut_preserves_constant_speed() {
        // Strongly asymmetric tangents on a straight line along X so raw u=0.5 would NOT be at X=50,
        // while arc-length parameterization places t=0.5 near X=50!
        let mut prop = AnimatableProperty::new_static("pos", Some("ADBE Position"), [0.0f32; 3]);
        prop.upsert_keyframe(
            Keyframe::new(TimeUs::ZERO, [0.0, 0.0, 0.0], InterpolationType::Linear)
                .with_spatial_tangents(None, Some([90.0, 0.0, 0.0])),
        );
        prop.upsert_keyframe(
            Keyframe::new(
                TimeUs::from_millis(1_000),
                [100.0, 0.0, 0.0],
                InterpolationType::Linear,
            )
            .with_spatial_tangents(Some([-5.0, 0.0, 0.0]), None),
        );

        let mid = prop.evaluate(TimeUs::from_millis(500));
        assert!(
            (mid[0] - 50.0).abs() < 1.5,
            "arc-length midpoint should sit near X=50, got {:?}",
            mid
        );
    }

    #[test]
    fn spatial_bezier_3d_curves_along_tangent_and_handles_closed_loop() {
        // Closed loop returning to p0 == p3 with non-zero spatial tangents and AE ease
        let mut prop = AnimatableProperty::new_static("pos", Some("ADBE Position"), [0.0f32; 3]);
        prop.upsert_keyframe(
            Keyframe::new(
                TimeUs::ZERO,
                [0.0, 0.0, 0.0],
                InterpolationType::AeTemporalEase {
                    out_speed: 0.0,
                    out_influence: 33.33,
                    in_speed: 0.0,
                    in_influence: 33.33,
                },
            )
            .with_spatial_tangents(None, Some([0.0, 200.0, 50.0])),
        );
        prop.upsert_keyframe(
            Keyframe::new(
                TimeUs::from_millis(1_000),
                [0.0, 0.0, 0.0],
                InterpolationType::Linear,
            )
            .with_spatial_tangents(Some([200.0, 200.0, 50.0]), None),
        );

        let mid = prop.evaluate(TimeUs::from_millis(500));
        assert!(mid[0].is_finite() && mid[1].is_finite() && mid[2].is_finite());
        assert!(
            mid[1] > 100.0 && mid[2] > 20.0,
            "expected curved 3D loop arc, got {:?}",
            mid
        );
    }

    #[test]
    fn remove_keyframe_by_id_works() {
        let mut prop = AnimatableProperty::new_static("x", None, 42.0f32);
        let kf = Keyframe::new(TimeUs::from_millis(500), 10.0, InterpolationType::Linear);
        let id = kf.id;
        prop.upsert_keyframe(kf);
        assert_eq!(prop.keyframes().len(), 1);
        let removed = prop.remove_keyframe_by_id(id);
        assert!(removed.is_some());
        assert!(!prop.is_animated());
        assert!((prop.evaluate(TimeUs::from_millis(500)) - 42.0).abs() < 1e-6);
    }
}
