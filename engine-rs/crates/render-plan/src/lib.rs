pub mod command;

pub use command::{
    pack_resource_handle, unpack_resource_id, unpack_resource_kind, BlendMode, RenderCommand,
    RenderOp, RenderPlan, RenderPlanSlice, ResourceKind, AETHER_SCREEN_FBO_SLOT,
};

use aether_core_types::{CapabilityFlags, TimeUs};
use glam::{Mat4, Vec3};

/// Fase 0 smoke-test planner: generates a deterministic 60fps animated quad
/// rendered through an intermediate FBO ping-pong slot and blitted to output.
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

    // 1. Bind offscreen FBO slot 0 & clear dark studio background
    commands.push(RenderCommand::bind_fbo(0));
    commands.push(RenderCommand::clear([0.07, 0.08, 0.11, 1.0]));

    // 2. Draw rotating AetherFX accent quad into FBO 0
    let mut quad = RenderCommand::draw_solid_quad(0, mvp, [0.32, 0.56, 0.98, 1.0]);
    quad.params[0] = t;
    commands.push(quad);

    // 3. Blit FBO 0 to final screen/encoder surface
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
}
