pub mod command;

pub use command::{
    pack_resource_handle, unpack_resource_id, unpack_resource_kind, ActiveVideoRequest, BlendMode,
    RenderCommand, RenderOp, RenderPlan, RenderPlanSlice, ResourceKind, ShaderCatalogSlice,
    ShaderSourceEntry, AETHER_SCREEN_FBO_SLOT,
};

use aether_core_types::{CapabilityFlags, TimeUs};
use aether_effect_registry::{
    plan_effect_instance, PlannedEffectTopology, SHADER_ID_BASE_QUAD, SHADER_ID_VIDEO_TONEMAP,
};
use aether_scene_model::{uuid_to_key56, AssetRegistry, Composition, Layer, LayerSource, Project};
use glam::{Mat4, Vec3};

const COMP_FBO_SLOT: u32 = 0;

/// Default lookahead/lookbehind prewarm radius (`±2.5s`) for the Active Window LRU Decoder Pool.
pub const DEFAULT_VIDEO_PREWARM_RADIUS_US: i64 = 2_500_000;

/// Computes backing FBO resolution respecting composition aspect ratio and device tier preview caps.
pub fn compute_backing_resolution(
    comp_w: u32,
    comp_h: u32,
    viewport_w: u32,
    viewport_h: u32,
    caps: &CapabilityFlags,
    is_export: bool,
) -> (u32, u32) {
    let cw = comp_w.max(1);
    let ch = comp_h.max(1);
    if is_export {
        if viewport_w > 0 && viewport_h > 0 {
            return (viewport_w.max(2), viewport_h.max(2));
        }
        return (cw, ch);
    }

    let tier = caps.classify_tier() as u8;
    let tier_cap = match tier {
        1 => 960u32,
        2 => 1440u32,
        _ => cw.max(ch),
    };
    let vp_cap = viewport_w.max(viewport_h).max(1);
    let max_long_edge = tier_cap.min(vp_cap).min(cw.max(ch)).max(64);

    let comp_long = cw.max(ch);
    if comp_long <= max_long_edge {
        return (cw, ch);
    }
    let scale = max_long_edge as f64 / comp_long as f64;
    let rw = ((cw as f64 * scale).round() as u32).max(2);
    let rh = ((ch as f64 * scale).round() as u32).max(2);
    (rw, rh)
}

/// Pipeline Planner v1 (spec_02 §4.3):
/// Culls inactive layers, sorts bottom-to-top by track order, resolves world `Mat4` hierarchy,
/// allocates ping-pong offscreen FBOs (`slots 1..=3`) for single- and multi-pass clean-room
/// shaders, composites into `CompTargetFbo` (`slot 0`), and blits to final output surface.
pub fn build_composition_plan(
    comp: &Composition,
    time_us: TimeUs,
    viewport_w: u32,
    viewport_h: u32,
    caps: &CapabilityFlags,
    is_export: bool,
) -> RenderPlan {
    let empty_assets = AssetRegistry::default();
    build_plan_with_assets(
        &empty_assets,
        comp,
        time_us,
        viewport_w,
        viewport_h,
        caps,
        is_export,
    )
}

/// Asset-aware pipeline planner resolving intrinsic Video/Image dimensions and HDR color metadata.
pub fn build_project_plan(
    project: &Project,
    comp: &Composition,
    time_us: TimeUs,
    viewport_w: u32,
    viewport_h: u32,
    caps: &CapabilityFlags,
    is_export: bool,
) -> RenderPlan {
    build_plan_with_assets(
        &project.assets,
        comp,
        time_us,
        viewport_w,
        viewport_h,
        caps,
        is_export,
    )
}

fn build_plan_with_assets(
    assets: &AssetRegistry,
    comp: &Composition,
    time_us: TimeUs,
    viewport_w: u32,
    viewport_h: u32,
    caps: &CapabilityFlags,
    is_export: bool,
) -> RenderPlan {
    let comp_w = comp.width.max(1);
    let comp_h = comp.height.max(1);
    let (render_width, render_height) =
        compute_backing_resolution(comp_w, comp_h, viewport_w, viewport_h, caps, is_export);
    let render_scale = render_width as f32 / comp_w as f32;

    // AE-aligned pixel space: origin top-left (0, 0), +X right, +Y down.
    let comp_proj = Mat4::orthographic_rh(0.0, comp_w as f32, comp_h as f32, 0.0, -2000.0, 2000.0);
    let fullscreen_mvp = Mat4::from_scale(Vec3::new(2.0, 2.0, 1.0));

    let mut commands = Vec::with_capacity(comp.layers.len() * 4 + 4);
    let mut required_fbo_slots: u16 = 1;

    // 1. Bind CompTargetFbo (slot 0) and clear with premultiplied composition background
    let bg = comp.background_color;
    let bg_a = bg[3].clamp(0.0, 1.0);
    commands.push(RenderCommand::bind_fbo(COMP_FBO_SLOT));
    commands.push(RenderCommand::clear([
        bg[0] * bg_a,
        bg[1] * bg_a,
        bg[2] * bg_a,
        bg_a,
    ]));

    // 2. Collect visible active layers and sort bottom-to-top by (track_index, original_index)
    let mut active: Vec<(usize, &Layer)> = comp
        .layers
        .iter()
        .enumerate()
        .filter(|(_, layer)| layer.is_active_at(time_us))
        .collect();
    active.sort_by_key(|&(idx, layer)| (layer.track_index, idx));

    // 3. Emit draw & ping-pong effect passes per layer
    for (_, layer) in active {
        if matches!(
            layer.source,
            LayerSource::Audio { .. } | LayerSource::NullObject | LayerSource::Camera25D { .. }
        ) {
            continue;
        }

        let local_t = layer.comp_to_local_time(time_us);
        let time_sec = local_t.as_seconds_f64() as f32;
        let dur_us = layer.duration_us().0.max(1);
        let progress = ((time_us.0 - layer.in_point_us.0) as f32 / dur_us as f32).clamp(0.0, 1.0);
        let opacity = layer.transform.opacity.evaluate(local_t).clamp(0.0, 1.0);
        if opacity <= 1e-5 {
            continue;
        }

        let planned_effects: Vec<PlannedEffectTopology> = layer
            .effects
            .iter()
            .filter_map(|fx| plan_effect_instance(fx, local_t, render_scale))
            .collect();

        // Adjustment Layer applies its effect stack directly over CompTargetFbo (slot 0)
        if matches!(layer.source, LayerSource::Adjustment) {
            if planned_effects.is_empty() {
                continue;
            }
            let final_slot = emit_effect_chain(
                &mut commands,
                &mut required_fbo_slots,
                COMP_FBO_SLOT,
                &planned_effects,
                time_sec,
                progress,
            );
            commands.push(RenderCommand::bind_fbo(COMP_FBO_SLOT));
            commands.push(RenderCommand::draw_quad(
                COMP_FBO_SLOT,
                pack_resource_handle(ResourceKind::FboSlot, u64::from(final_slot)),
                fullscreen_mvp,
                [1.0, 1.0, 1.0, opacity],
                layer.blend_mode as u8,
            ));
            continue;
        }

        let visual = resolve_layer_visual_source(layer, assets, comp_w, comp_h);
        let quad_to_layer =
            Mat4::from_translation(Vec3::new(visual.width * 0.5, visual.height * 0.5, 0.0))
                * Mat4::from_scale(Vec3::new(visual.width, visual.height, 1.0));
        let world_mat = comp
            .evaluate_world_matrix(layer.id, time_us)
            .unwrap_or(Mat4::IDENTITY);
        let mvp = comp_proj * world_mat * quad_to_layer;

        if planned_effects.is_empty() {
            // Fast path: draw directly onto CompTargetFbo (0 extra FBO binds)
            commands.push(RenderCommand::bind_fbo(COMP_FBO_SLOT));
            let mut draw_cmd = RenderCommand::draw_quad(
                COMP_FBO_SLOT,
                visual.source_handle,
                mvp,
                [
                    visual.base_color[0],
                    visual.base_color[1],
                    visual.base_color[2],
                    visual.base_color[3] * opacity,
                ],
                layer.blend_mode as u8,
            );
            draw_cmd.shader_id = visual.shader_id;
            draw_cmd.params = visual.params;
            commands.push(draw_cmd);
        } else {
            // Effect stack path: isolate layer into FBO slot 1 -> ping-pong -> composite to slot 0
            required_fbo_slots = required_fbo_slots.max(3);
            commands.push(RenderCommand::bind_fbo(1));
            commands.push(RenderCommand::clear([0.0, 0.0, 0.0, 0.0]));
            let mut draw_cmd = RenderCommand::draw_quad(
                1,
                visual.source_handle,
                mvp,
                visual.base_color,
                BlendMode::Normal as u8,
            );
            draw_cmd.shader_id = visual.shader_id;
            draw_cmd.params = visual.params;
            commands.push(draw_cmd);

            let final_slot = emit_effect_chain(
                &mut commands,
                &mut required_fbo_slots,
                1,
                &planned_effects,
                time_sec,
                progress,
            );

            commands.push(RenderCommand::bind_fbo(COMP_FBO_SLOT));
            commands.push(RenderCommand::draw_quad(
                COMP_FBO_SLOT,
                pack_resource_handle(ResourceKind::FboSlot, u64::from(final_slot)),
                fullscreen_mvp,
                [1.0, 1.0, 1.0, opacity],
                layer.blend_mode as u8,
            ));
        }
    }

    // 4. Blit CompTargetFbo (slot 0) to output window / encoder surface
    commands.push(RenderCommand::blit_to_output(COMP_FBO_SLOT));

    RenderPlan {
        commands,
        render_width,
        render_height,
        required_fbo_slots,
        use_fp16_fbo: u8::from(caps.can_use_fp16_pipeline()),
    }
}

fn emit_effect_chain(
    commands: &mut Vec<RenderCommand>,
    required_fbo_slots: &mut u16,
    initial_slot: u32,
    effects: &[PlannedEffectTopology],
    time_sec: f32,
    progress: f32,
) -> u32 {
    let mut cur_slot = initial_slot;
    let solid_none = pack_resource_handle(ResourceKind::Solid, 0);

    for topo in effects {
        match topo {
            PlannedEffectTopology::Sequential(passes) => {
                *required_fbo_slots = (*required_fbo_slots).max(3);
                for pass in passes {
                    let next_slot = if cur_slot == 1 { 2 } else { 1 };
                    commands.push(RenderCommand::bind_fbo(next_slot));
                    commands.push(RenderCommand::run_effect_pass(
                        next_slot,
                        cur_slot,
                        solid_none,
                        pass.shader_id,
                        time_sec,
                        progress,
                        pass.params,
                    ));
                    cur_slot = next_slot;
                }
            }
            PlannedEffectTopology::Glow3Pass {
                threshold,
                blur_h,
                composite_v,
            } => {
                *required_fbo_slots = (*required_fbo_slots).max(4);
                let orig_slot = cur_slot;
                let (scratch_a, scratch_b) = match orig_slot {
                    1 => (3u32, 2u32),
                    2 => (3u32, 1u32),
                    3 => (1u32, 2u32),
                    _ => (3u32, 2u32),
                };

                // Pass 1: Threshold (reads orig_slot -> writes scratch_a)
                commands.push(RenderCommand::bind_fbo(scratch_a));
                commands.push(RenderCommand::run_effect_pass(
                    scratch_a,
                    orig_slot,
                    solid_none,
                    threshold.shader_id,
                    time_sec,
                    progress,
                    threshold.params,
                ));

                // Pass 2: Horizontal Blur (reads scratch_a -> writes scratch_b)
                commands.push(RenderCommand::bind_fbo(scratch_b));
                commands.push(RenderCommand::run_effect_pass(
                    scratch_b,
                    scratch_a,
                    solid_none,
                    blur_h.shader_id,
                    time_sec,
                    progress,
                    blur_h.params,
                ));

                // Pass 3: Vertical Blur + Additive Composite (reads scratch_b + aux=orig_slot -> writes scratch_a)
                commands.push(RenderCommand::bind_fbo(scratch_a));
                commands.push(RenderCommand::run_effect_pass(
                    scratch_a,
                    scratch_b,
                    pack_resource_handle(ResourceKind::FboSlot, u64::from(orig_slot)),
                    composite_v.shader_id,
                    time_sec,
                    progress,
                    composite_v.params,
                ));

                cur_slot = scratch_a;
            }
        }
    }

    cur_slot
}

struct ResolvedLayerVisual {
    width: f32,
    height: f32,
    source_handle: u64,
    shader_id: u32,
    base_color: [f32; 4],
    params: [f32; 16],
}

fn resolve_layer_visual_source(
    layer: &Layer,
    assets: &AssetRegistry,
    comp_w: u32,
    comp_h: u32,
) -> ResolvedLayerVisual {
    let default_params = [0.0f32; 16];
    match &layer.source {
        LayerSource::Solid {
            color,
            width,
            height,
        } => ResolvedLayerVisual {
            width: (*width).max(1) as f32,
            height: (*height).max(1) as f32,
            source_handle: pack_resource_handle(ResourceKind::Solid, 0),
            shader_id: SHADER_ID_BASE_QUAD,
            base_color: *color,
            params: default_params,
        },
        LayerSource::Image { asset_id } => {
            let asset = assets.get(*asset_id);
            let w = asset.and_then(|a| a.width).unwrap_or(comp_w).max(1) as f32;
            let h = asset.and_then(|a| a.height).unwrap_or(comp_h).max(1) as f32;
            ResolvedLayerVisual {
                width: w,
                height: h,
                source_handle: pack_resource_handle(
                    ResourceKind::AssetTexture,
                    uuid_to_key56(*asset_id),
                ),
                shader_id: SHADER_ID_BASE_QUAD,
                base_color: [1.0, 1.0, 1.0, 1.0],
                params: default_params,
            }
        }
        LayerSource::Video { asset_id, .. } => {
            let asset = assets.get(*asset_id);
            let w = asset.and_then(|a| a.width).unwrap_or(comp_w).max(1) as f32;
            let h = asset.and_then(|a| a.height).unwrap_or(comp_h).max(1) as f32;
            let mut params = [0.0f32; 16];
            if let Some(meta) = asset {
                params[0] = f32::from(meta.color_space as u8);
                params[1] = f32::from(meta.transfer_func as u8);
            }
            // Key ExternalOes handle by `layer.id` so split/PiP layers sharing an asset stay independent.
            ResolvedLayerVisual {
                width: w,
                height: h,
                source_handle: pack_resource_handle(
                    ResourceKind::ExternalOes,
                    uuid_to_key56(layer.id),
                ),
                shader_id: SHADER_ID_VIDEO_TONEMAP,
                base_color: [1.0, 1.0, 1.0, 1.0],
                params,
            }
        }
        LayerSource::Text { color, .. } => ResolvedLayerVisual {
            width: comp_w as f32 * 0.6,
            height: comp_h as f32 * 0.15,
            source_handle: pack_resource_handle(ResourceKind::Solid, 0),
            shader_id: SHADER_ID_BASE_QUAD,
            base_color: *color,
            params: default_params,
        },
        LayerSource::VectorShape { .. } | LayerSource::Precomp { .. } => ResolvedLayerVisual {
            width: comp_w as f32,
            height: comp_h as f32,
            source_handle: pack_resource_handle(ResourceKind::Solid, 0),
            shader_id: SHADER_ID_BASE_QUAD,
            base_color: [1.0, 1.0, 1.0, 1.0],
            params: default_params,
        },
        LayerSource::Audio { .. }
        | LayerSource::NullObject
        | LayerSource::Adjustment
        | LayerSource::Camera25D { .. } => ResolvedLayerVisual {
            width: 1.0,
            height: 1.0,
            source_handle: pack_resource_handle(ResourceKind::Solid, 0),
            shader_id: SHADER_ID_BASE_QUAD,
            base_color: [0.0; 4],
            params: default_params,
        },
    }
}

#[derive(Clone, Copy, Default)]
struct WindowCandidate {
    is_prewarm: u8,
    distance_us: i64,
    layer_idx: usize,
    request: ActiveVideoRequest,
}

/// Populates caller-provided slice with active (`is_prewarm = 0`) and prewarming
/// (`is_prewarm = 1`, within `playhead ± window_radius_us`) video frame requests.
/// Sorted deterministically: all `ACTIVE` layers first, then closest `PREWARMING` layers.
/// Zero heap allocations; returns total matched video layers in the window.
pub fn collect_video_window_requests(
    project: &Project,
    comp: &Composition,
    time_us: TimeUs,
    window_radius_us: i64,
    out: &mut [ActiveVideoRequest],
) -> usize {
    const MAX_WINDOW_CANDIDATES: usize = 64;
    let radius = window_radius_us.max(0);
    let mut cands = [WindowCandidate::default(); MAX_WINDOW_CANDIDATES];
    let mut cand_len = 0usize;
    let mut total_matched = 0usize;

    for (layer_idx, layer) in comp.layers.iter().enumerate() {
        if !layer.visible {
            continue;
        }
        let LayerSource::Video {
            asset_id,
            source_in_us,
            speed,
            reversed,
        } = &layer.source
        else {
            continue;
        };

        let (is_prewarm, distance_us, sample_comp_us) =
            if layer.in_point_us.0 <= time_us.0 && time_us.0 < layer.out_point_us.0 {
                (0u8, 0i64, time_us.0)
            } else if radius > 0
                && time_us.0 < layer.in_point_us.0
                && layer.in_point_us.0 - time_us.0 <= radius
            {
                (1u8, layer.in_point_us.0 - time_us.0, layer.in_point_us.0)
            } else if radius > 0
                && time_us.0 >= layer.out_point_us.0
                && time_us.0 - layer.out_point_us.0 <= radius
            {
                let dist = (time_us.0 - layer.out_point_us.0).saturating_add(1);
                let tail_t = (layer.out_point_us.0 - 1).max(layer.in_point_us.0);
                (1u8, dist, tail_t)
            } else {
                continue;
            };

        let local_us = layer.comp_to_local_time(TimeUs(sample_comp_us)).0;
        let scaled = (local_us as f64 * speed.max(0.0)).round() as i64;
        let asset = project.assets.get(*asset_id);
        let asset_dur = asset.and_then(|a| a.duration_us).map(|d| d.0);

        let raw_media_us = if *reversed {
            let clip_span = (layer.duration_us().0 as f64 * speed.max(0.0)).round() as i64;
            source_in_us.0 + (clip_span - scaled).max(0)
        } else {
            source_in_us.0 + scaled
        };
        let clamped_media_us = match asset_dur {
            Some(dur) if dur > 0 => raw_media_us.clamp(0, (dur - 1).max(0)),
            _ => raw_media_us.max(0),
        };

        total_matched += 1;
        if cand_len < MAX_WINDOW_CANDIDATES {
            cands[cand_len] = WindowCandidate {
                is_prewarm,
                distance_us,
                layer_idx,
                request: ActiveVideoRequest {
                    layer_key56: uuid_to_key56(layer.id),
                    asset_key56: uuid_to_key56(*asset_id),
                    media_time_us: clamped_media_us,
                    color_space: asset.map_or(0, |a| a.color_space as u8),
                    transfer_func: asset.map_or(0, |a| a.transfer_func as u8),
                    is_prewarm,
                    is_reversed: u8::from(*reversed),
                    _pad: [0; 4],
                },
            };
            cand_len += 1;
        }
    }

    // Allocation-free insertion sort: ACTIVE (0) before PREWARMING (1), then closest distance first.
    for i in 1..cand_len {
        let key = cands[i];
        let mut j = i;
        while j > 0 {
            let prev = cands[j - 1];
            let prev_ord = (prev.is_prewarm, prev.distance_us, prev.layer_idx);
            let key_ord = (key.is_prewarm, key.distance_us, key.layer_idx);
            if prev_ord > key_ord {
                cands[j] = prev;
                j -= 1;
            } else {
                break;
            }
        }
        cands[j] = key;
    }

    let copy_len = cand_len.min(out.len());
    for (dst, cand) in out[..copy_len].iter_mut().zip(&cands[..copy_len]) {
        *dst = cand.request;
    }
    total_matched
}

/// Populates caller-provided slice with active visible video frame requests at `time_us`.
/// Zero heap allocations; returns total active video layer count.
pub fn collect_active_video_requests(
    project: &Project,
    comp: &Composition,
    time_us: TimeUs,
    out: &mut [ActiveVideoRequest],
) -> usize {
    collect_video_window_requests(project, comp, time_us, 0, out)
}

/// Fase 0 smoke-test planner retained for baseline benchmarks & regression checks.
pub fn build_smoke_test_plan(
    time_us: TimeUs,
    viewport_w: u32,
    viewport_h: u32,
    caps: &CapabilityFlags,
    is_export: bool,
) -> RenderPlan {
    let w = viewport_w.max(1);
    let h = viewport_h.max(1);
    let t = time_us.as_seconds_f64() as f32;

    let aspect = w as f32 / h as f32;
    let proj = Mat4::orthographic_rh(-aspect, aspect, -1.0, 1.0, -10.0, 10.0);
    let scale = 0.55 + 0.1 * (t * 2.0).sin();
    let model = Mat4::from_rotation_z(t * 0.9) * Mat4::from_scale(Vec3::splat(scale));
    let mvp = proj * model;

    let mut commands = Vec::with_capacity(4);
    commands.push(RenderCommand::bind_fbo(0));
    commands.push(RenderCommand::clear([0.07, 0.08, 0.11, 1.0]));

    let mut quad = RenderCommand::draw_solid_quad(0, mvp, [0.32, 0.56, 0.98, 1.0]);
    quad.params[0] = t;
    commands.push(quad);
    commands.push(RenderCommand::blit_to_output(0));

    let _ = is_export;
    RenderPlan {
        commands,
        render_width: w,
        render_height: h,
        required_fbo_slots: 1,
        use_fp16_fbo: u8::from(caps.can_use_fp16_pipeline()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use aether_core_types::Rational;
    use aether_effect_registry::{
        instantiate_default_effect, SHADER_ID_GAUSSIAN_BLUR, SHADER_ID_GLOW_COMPOSITE,
        SHADER_ID_GLOW_THRESHOLD,
    };
    use aether_scene_model::TransformComponent;

    fn make_solid_layer(name: &str, track: i32, in_ms: i64, out_ms: i64) -> Layer {
        let mut l = Layer::new(
            name,
            LayerSource::Solid {
                color: [0.3, 0.6, 1.0, 1.0],
                width: 400,
                height: 400,
            },
            track,
            TimeUs::from_millis(in_ms),
            TimeUs::from_millis(out_ms),
        );
        l.transform = TransformComponent::at_position([540.0, 960.0, 0.0]);
        l.transform.anchor.static_value = [200.0, 200.0, 0.0];
        l
    }

    #[test]
    fn smoke_plan_is_deterministic_and_uses_fbo_pipeline() {
        let caps = CapabilityFlags::default();
        let p1 = build_smoke_test_plan(TimeUs::from_millis(1000), 1080, 1920, &caps, false);
        let p2 = build_smoke_test_plan(TimeUs::from_millis(1000), 1080, 1920, &caps, false);
        assert_eq!(p1.commands.len(), 4);
        assert_eq!(p1.commands[0].op, RenderOp::BindFbo);
        assert_eq!(p1.commands[3].op, RenderOp::BlitToOutput);
        assert_eq!(p1.commands[2].transform, p2.commands[2].transform);
        assert_eq!(p1.use_fp16_fbo, 0);
    }

    #[test]
    fn composition_plan_culls_inactive_and_invisible_layers() {
        let mut comp = Composition::new(
            "Main",
            1080,
            1920,
            Rational::FPS_30,
            TimeUs::from_millis(10_000),
        );
        let active = make_solid_layer("Visible", 0, 0, 3_000);
        let future = make_solid_layer("Future", 1, 5_000, 8_000);
        let mut hidden = make_solid_layer("Hidden", 2, 0, 5_000);
        hidden.visible = false;
        comp.layers.extend([active, future, hidden]);

        let caps = CapabilityFlags::default();
        let plan =
            build_composition_plan(&comp, TimeUs::from_millis(1_000), 1080, 1920, &caps, true);

        let draw_count = plan
            .commands
            .iter()
            .filter(|c| c.op == RenderOp::DrawTexturedQuad)
            .count();
        assert_eq!(draw_count, 1);
        assert_eq!(plan.required_fbo_slots, 1);
        assert_eq!(plan.render_width, 1080);
        assert_eq!(plan.render_height, 1920);
    }

    #[test]
    fn composition_plan_scales_preview_resolution_and_blur_radius_on_tier1() {
        let mut comp = Composition::new(
            "Main",
            1080,
            1920,
            Rational::FPS_30,
            TimeUs::from_millis(5_000),
        );
        let mut layer = make_solid_layer("Blurred", 0, 0, 5_000);
        layer
            .effects
            .push(instantiate_default_effect("blur.gaussian").unwrap());
        comp.layers.push(layer);

        // Tier 1 caps long edge to 960 -> 540x960 (scale = 0.5)
        let tier1 = CapabilityFlags::default();
        let preview = build_composition_plan(&comp, TimeUs::ZERO, 1080, 1920, &tier1, false);
        let export = build_composition_plan(&comp, TimeUs::ZERO, 1080, 1920, &tier1, true);

        assert_eq!(preview.render_width, 540);
        assert_eq!(preview.render_height, 960);
        assert_eq!(export.render_width, 1080);
        assert_eq!(export.render_height, 1920);

        let prev_fx = preview
            .commands
            .iter()
            .find(|c| c.op == RenderOp::RunEffectPass && c.shader_id == SHADER_ID_GAUSSIAN_BLUR)
            .unwrap();
        let exp_fx = export
            .commands
            .iter()
            .find(|c| c.op == RenderOp::RunEffectPass && c.shader_id == SHADER_ID_GAUSSIAN_BLUR)
            .unwrap();
        assert!((prev_fx.params[0] - exp_fx.params[0] * 0.5).abs() < 1e-4);
    }

    #[test]
    fn stacked_glow_and_blur_passes_never_alias_read_and_write_fbo_slots() {
        let mut comp = Composition::new(
            "Main",
            1080,
            1920,
            Rational::FPS_30,
            TimeUs::from_millis(5_000),
        );
        let mut layer = make_solid_layer("StackedFX", 0, 0, 5_000);
        layer
            .effects
            .push(instantiate_default_effect("light.glow").unwrap());
        layer
            .effects
            .push(instantiate_default_effect("light.glow").unwrap());
        layer
            .effects
            .push(instantiate_default_effect("blur.gaussian").unwrap());
        layer
            .effects
            .push(instantiate_default_effect("distort.rgb_split").unwrap());
        comp.layers.push(layer);

        let caps = CapabilityFlags::default();
        let plan = build_composition_plan(&comp, TimeUs::from_millis(500), 1080, 1920, &caps, true);

        assert_eq!(plan.required_fbo_slots, 4);

        let fx_passes: Vec<&RenderCommand> = plan
            .commands
            .iter()
            .filter(|c| c.op == RenderOp::RunEffectPass)
            .collect();
        // 3 (glow1) + 3 (glow2) + 2 (gaussian) + 1 (rgb_split) = 9 passes
        assert_eq!(fx_passes.len(), 9);
        assert_eq!(fx_passes[0].shader_id, SHADER_ID_GLOW_THRESHOLD);
        assert_eq!(fx_passes[2].shader_id, SHADER_ID_GLOW_COMPOSITE);

        for pass in fx_passes {
            assert_eq!(
                unpack_resource_kind(pass.source_handle),
                ResourceKind::FboSlot as u8
            );
            let src_slot = unpack_resource_id(pass.source_handle) as u32;
            assert_ne!(
                pass.target_fbo, src_slot,
                "FBO read/write feedback loop detected on target_fbo={}",
                pass.target_fbo
            );
            if unpack_resource_kind(pass.aux_handle) == ResourceKind::FboSlot as u8 {
                let aux_slot = unpack_resource_id(pass.aux_handle) as u32;
                assert_ne!(
                    pass.target_fbo, aux_slot,
                    "FBO aux/write feedback loop detected on target_fbo={}",
                    pass.target_fbo
                );
            }
        }
    }

    #[test]
    fn adjustment_layer_applies_effects_over_comp_fbo_without_aliasing() {
        let mut comp = Composition::new(
            "Adj",
            1080,
            1920,
            Rational::FPS_30,
            TimeUs::from_millis(5_000),
        );
        comp.layers.push(make_solid_layer("Base", 0, 0, 5_000));
        let mut adj = Layer::new(
            "Grade",
            LayerSource::Adjustment,
            1,
            TimeUs::ZERO,
            TimeUs::from_millis(5_000),
        );
        adj.effects
            .push(instantiate_default_effect("color.vignette").unwrap());
        comp.layers.push(adj);

        let caps = CapabilityFlags::default();
        let plan = build_composition_plan(&comp, TimeUs::ZERO, 1080, 1920, &caps, true);

        let fx = plan
            .commands
            .iter()
            .find(|c| c.op == RenderOp::RunEffectPass)
            .expect("adjustment effect pass");
        assert_eq!(unpack_resource_id(fx.source_handle), 0);
        assert_ne!(fx.target_fbo, 0);
    }

    #[test]
    fn video_window_requests_classify_active_prewarm_idle_and_reversed_priority() {
        use aether_scene_model::{AssetKind, MediaAsset, VideoColorSpace, VideoTransferFunc};
        use uuid::Uuid;

        let mut project = Project::new_default("WindowTest", 1080, 1920, Rational::FPS_30);
        let asset_id = Uuid::new_v4();
        project.assets.insert(MediaAsset {
            id: asset_id,
            uri: "content://video/1".to_owned(),
            display_name: "clip.mp4".to_owned(),
            kind: AssetKind::Video,
            duration_us: Some(TimeUs::from_millis(5_000)),
            width: Some(1920),
            height: Some(1080),
            color_space: VideoColorSpace::Bt709,
            transfer_func: VideoTransferFunc::Sdr,
            has_audio: true,
            rotation_deg: 0,
        });

        let far_idle = Layer::new(
            "FarIdle",
            LayerSource::Video {
                asset_id,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                reversed: false,
            },
            0,
            TimeUs::from_millis(10_000),
            TimeUs::from_millis(14_000),
        );
        let prewarm_rev = Layer::new(
            "UpcomingRev",
            LayerSource::Video {
                asset_id,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                reversed: true,
            },
            0,
            TimeUs::from_millis(4_500),
            TimeUs::from_millis(7_500),
        );
        let active_clip = Layer::new(
            "ActiveNow",
            LayerSource::Video {
                asset_id,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                reversed: false,
            },
            0,
            TimeUs::from_millis(2_000),
            TimeUs::from_millis(4_500),
        );
        let recent_clip = Layer::new(
            "RecentPrev",
            LayerSource::Video {
                asset_id,
                source_in_us: TimeUs::ZERO,
                speed: 1.0,
                reversed: false,
            },
            0,
            TimeUs::from_millis(0),
            TimeUs::from_millis(2_000),
        );

        let active_key = uuid_to_key56(active_clip.id);
        let upcoming_key = uuid_to_key56(prewarm_rev.id);
        let recent_key = uuid_to_key56(recent_clip.id);

        let root_id = project.root_comp_id;
        project.composition_mut(root_id).unwrap().layers.extend([
            far_idle,
            prewarm_rev,
            active_clip,
            recent_clip,
        ]);

        let comp = project.root_composition().unwrap();
        let mut out = [ActiveVideoRequest::default(); 8];
        // At t = 3.5s: ActiveNow (dist 0), UpcomingRev (dist 1.0s), RecentPrev (dist 1.5s), FarIdle (>2.5s excluded)
        let n = collect_video_window_requests(
            &project,
            comp,
            TimeUs::from_millis(3_500),
            DEFAULT_VIDEO_PREWARM_RADIUS_US,
            &mut out,
        );
        assert_eq!(n, 3);
        assert_eq!(out[0].layer_key56, active_key);
        assert_eq!(out[0].is_prewarm, 0);
        assert_eq!(out[0].media_time_us, 1_500_000);

        assert_eq!(out[1].layer_key56, upcoming_key);
        assert_eq!(out[1].is_prewarm, 1);
        assert_eq!(out[1].is_reversed, 1);
        // Reversed clip (duration 3.0s) prewarmed at its in_point -> media_time = 3.0s
        assert_eq!(out[1].media_time_us, 3_000_000);

        assert_eq!(out[2].layer_key56, recent_key);
        assert_eq!(out[2].is_prewarm, 1);
        assert_eq!(out[2].is_reversed, 0);
    }
}
