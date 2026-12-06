pub mod asset;
pub mod composition;
pub mod layer;
pub mod project;
pub mod transform;

pub use asset::{
    uuid_to_key56, AssetKind, AssetRegistry, CompMarker, MediaAsset, TemplateSlot, VideoColorSpace,
    VideoTransferFunc,
};
pub use composition::{Composition, LayerTimingChange};
pub use layer::{
    EffectInstance, EffectParamValue, Layer, LayerBlendMode, LayerSource, MaskMode, MaskPath,
    Paint, StrokeStyle, TextAlign, TextShadow, TextStroke, TrackMatteConfig, TrackMatteMode,
    VectorPath, VectorVertex,
};
pub use project::{Project, AEFX_SCHEMA_VERSION};
pub use transform::{PositionProp, TransformComponent};

#[cfg(test)]
mod tests {
    use super::*;
    use aether_animation::{AnimatableProperty, InterpolationType, Keyframe};
    use aether_core_types::{Rational, TimeUs};
    use glam::Vec3;
    use uuid::Uuid;

    #[test]
    fn separated_and_combined_position_roundtrip_evaluates_identically() {
        let mut combined = PositionProp::combined([10.0, 20.0, 30.0]);
        if let PositionProp::Combined(ref mut prop) = combined {
            prop.upsert_keyframe(Keyframe::new(
                TimeUs::ZERO,
                [0.0, 100.0, 0.0],
                InterpolationType::Linear,
            ));
            prop.upsert_keyframe(Keyframe::new(
                TimeUs::from_millis(1_000),
                [200.0, 300.0, 50.0],
                InterpolationType::Linear,
            ));
        }

        let separated = combined.to_separated(TimeUs::ZERO);
        assert!(separated.is_separated());
        let p_comb = combined.evaluate(TimeUs::from_millis(500));
        let p_sep = separated.evaluate(TimeUs::from_millis(500));
        assert!((p_comb[0] - p_sep[0]).abs() < 1e-4);
        assert!((p_comb[1] - p_sep[1]).abs() < 1e-4);
        assert!((p_comb[2] - p_sep[2]).abs() < 1e-4);

        let recombined = separated.to_combined(TimeUs::ZERO);
        assert!(!recombined.is_separated());
        let p_re = recombined.evaluate(TimeUs::from_millis(500));
        assert!((p_re[0] - 100.0).abs() < 1e-4);
        assert!((p_re[1] - 200.0).abs() < 1e-4);
        assert!((p_re[2] - 25.0).abs() < 1e-4);
    }

    #[test]
    fn transform_local_matrix_applies_anchor_scale_rotation_translation() {
        let mut tr = TransformComponent::at_position([100.0, 50.0, 0.0]);
        tr.anchor.static_value = [10.0, 0.0, 0.0];
        tr.scale.static_value = [2.0, 2.0, 1.0];
        tr.rotation.static_value = [0.0, 0.0, 90.0];

        let mat = tr.evaluate_local_matrix(TimeUs::ZERO);
        // Point (10, 0, 0) == anchor -> after -anchor is (0,0,0) -> maps directly to position (100, 50, 0)
        let anchor_pt = mat.transform_point3(Vec3::new(10.0, 0.0, 0.0));
        assert!((anchor_pt.x - 100.0).abs() < 1e-4);
        assert!((anchor_pt.y - 50.0).abs() < 1e-4);

        // Point (20, 0, 0) -> offset (10, 0) -> scale (20, 0) -> rotZ +90 -> (0, 20) -> translate -> (100, 70)
        let offset_pt = mat.transform_point3(Vec3::new(20.0, 0.0, 0.0));
        assert!((offset_pt.x - 100.0).abs() < 1e-4);
        assert!((offset_pt.y - 70.0).abs() < 1e-4);
    }

    #[test]
    fn world_matrix_inherits_parent_null_and_guards_cycles() {
        let mut comp = Composition::new(
            "Main",
            1080,
            1920,
            Rational::FPS_30,
            TimeUs::from_millis(5_000),
        );
        let mut parent = Layer::new(
            "Null",
            LayerSource::NullObject,
            1,
            TimeUs::ZERO,
            TimeUs::from_millis(5_000),
        );
        parent.transform = TransformComponent::at_position([300.0, 200.0, 0.0]);
        let parent_id = parent.id;

        let mut child = Layer::new(
            "Solid",
            LayerSource::Solid {
                color: [1.0, 0.0, 0.0, 1.0],
                width: 100,
                height: 100,
            },
            2,
            TimeUs::ZERO,
            TimeUs::from_millis(5_000),
        );
        child.parent_layer_id = Some(parent_id);
        child.transform = TransformComponent::at_position([50.0, -20.0, 0.0]);
        let child_id = child.id;

        comp.layers.push(parent);
        comp.layers.push(child);

        let world = comp.evaluate_world_matrix(child_id, TimeUs::ZERO).unwrap();
        let origin = world.transform_point3(Vec3::ZERO);
        assert!((origin.x - 350.0).abs() < 1e-4);
        assert!((origin.y - 180.0).abs() < 1e-4);

        // Introduce an illegal cycle parent -> child -> parent; must terminate safely!
        comp.layer_by_id_mut(parent_id).unwrap().parent_layer_id = Some(child_id);
        let guarded = comp.evaluate_world_matrix(child_id, TimeUs::ZERO);
        assert!(guarded.is_some());
    }

    #[test]
    fn magnetic_primary_track_packs_gaps_and_shifts_anchored_overlays() {
        let mut comp = Composition::new(
            "Main",
            1080,
            1920,
            Rational::FPS_30,
            TimeUs::from_millis(10_000),
        );
        comp.magnetic_primary_track = true;

        let c1 = Layer::new(
            "Clip 1",
            LayerSource::Solid {
                color: [1.0; 4],
                width: 100,
                height: 100,
            },
            0,
            TimeUs::from_millis(1_000),
            TimeUs::from_millis(3_000),
        );
        let c2 = Layer::new(
            "Clip 2",
            LayerSource::Solid {
                color: [0.5; 4],
                width: 100,
                height: 100,
            },
            0,
            TimeUs::from_millis(5_000),
            TimeUs::from_millis(8_000),
        );
        let c2_id = c2.id;

        let mut overlay = Layer::new(
            "Title on Clip 2",
            LayerSource::Text {
                content: "Hello".to_owned(),
                font_id: None,
                font_size: 48.0,
                color: [1.0; 4],
                align: TextAlign::Center,
                stroke: None,
                shadow: None,
            },
            1,
            TimeUs::from_millis(5_500),
            TimeUs::from_millis(7_500),
        );
        overlay.anchored_to_layer_id = Some(c2_id);
        let overlay_id = overlay.id;

        comp.layers.extend([c1, c2, overlay]);
        let changes = comp.apply_magnetic_ripple();

        assert_eq!(changes.len(), 3);
        assert_eq!(comp.layers[0].in_point_us, TimeUs::ZERO);
        assert_eq!(comp.layers[0].out_point_us, TimeUs::from_millis(2_000));
        assert_eq!(comp.layers[1].in_point_us, TimeUs::from_millis(2_000));
        assert_eq!(comp.layers[1].out_point_us, TimeUs::from_millis(5_000));

        // Clip 2 moved by -3_000ms => anchored overlay moves from 5_500ms -> 2_500ms
        let ov = comp.layer_by_id(overlay_id).unwrap();
        assert_eq!(ov.in_point_us, TimeUs::from_millis(2_500));
        assert_eq!(ov.out_point_us, TimeUs::from_millis(4_500));
    }

    #[test]
    fn free_track_mode_preserves_gaps() {
        let mut comp = Composition::new(
            "Main",
            1080,
            1920,
            Rational::FPS_30,
            TimeUs::from_millis(10_000),
        );
        comp.magnetic_primary_track = false;

        let clip = Layer::new(
            "Clip",
            LayerSource::NullObject,
            0,
            TimeUs::from_millis(2_000),
            TimeUs::from_millis(4_000),
        );
        comp.layers.push(clip);

        let changes = comp.apply_magnetic_ripple();
        assert!(changes.is_empty());
        assert_eq!(comp.layers[0].in_point_us, TimeUs::from_millis(2_000));
    }

    #[test]
    fn project_json_roundtrip_preserves_all_layer_sources() {
        let mut project = Project::new_default("Test Project", 1080, 1920, Rational::FPS_60);
        let root_id = project.root_comp_id;
        let asset_id = Uuid::new_v4();
        project.assets.insert(MediaAsset {
            id: asset_id,
            uri: "content://media/video/1".to_owned(),
            display_name: "clip.mp4".to_owned(),
            kind: AssetKind::Video,
            duration_us: Some(TimeUs::from_millis(6_000)),
            width: Some(1920),
            height: Some(1080),
            color_space: VideoColorSpace::Bt2020,
            transfer_func: VideoTransferFunc::Pq,
            has_audio: true,
            rotation_deg: 0,
        });

        let comp = project.composition_mut(root_id).unwrap();
        comp.layers.push(Layer::new(
            "Video",
            LayerSource::Video {
                asset_id,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                reversed: false,
            },
            0,
            TimeUs::ZERO,
            TimeUs::from_millis(5_000),
        ));
        comp.layers.push(Layer::new(
            "Cam",
            LayerSource::Camera25D {
                fov_deg: AnimatableProperty::new_static("camera.fov", None, 50.0),
                point_of_interest: Some(Box::new(PositionProp::combined([540.0, 960.0, 0.0]))),
            },
            1,
            TimeUs::ZERO,
            TimeUs::from_millis(5_000),
        ));
        comp.layers.push(Layer::new(
            "Adj",
            LayerSource::Adjustment,
            2,
            TimeUs::ZERO,
            TimeUs::from_millis(5_000),
        ));

        let json = serde_json::to_string(&project).expect("serialize project");
        let parsed: Project = serde_json::from_str(&json).expect("deserialize project");
        assert_eq!(parsed, project);
    }
}
