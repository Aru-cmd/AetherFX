mod core;
pub mod ui_bridge;

use std::sync::Arc;

use aether_core_types::{CapabilityFlags, TimeUs};
use aether_render_plan::{build_smoke_test_plan, RenderCommand, RenderPlanSlice};

use crate::core::EngineCore;

uniffi::setup_scaffolding!();

/// Opaque handle owning all Rust engine state safely behind a RwLock.
pub struct EngineHandle {
    pub(crate) core: Arc<EngineCore>,
}

#[no_mangle]
pub extern "C" fn engine_create() -> *mut EngineHandle {
    let handle = Box::new(EngineHandle {
        core: Arc::new(EngineCore::new()),
    });
    Box::into_raw(handle)
}

/// # Safety
/// `handle` must be either null or a valid pointer returned by `engine_create`,
/// and must not be used after this call.
#[no_mangle]
pub unsafe extern "C" fn engine_destroy(handle: *mut EngineHandle) {
    if !handle.is_null() {
        drop(Box::from_raw(handle));
    }
}

/// # Safety
/// `handle` must be a valid non-null pointer returned by `engine_create`.
#[no_mangle]
pub unsafe extern "C" fn engine_set_capabilities(
    handle: *mut EngineHandle,
    flags: CapabilityFlags,
) {
    if handle.is_null() {
        return;
    }
    let engine = &*handle;
    let _ = engine.core.set_capabilities(flags);
}

/// # Safety
/// `handle` must be a valid non-null pointer returned by `engine_create`.
#[no_mangle]
pub unsafe extern "C" fn engine_get_capabilities(handle: *const EngineHandle) -> CapabilityFlags {
    if handle.is_null() {
        return CapabilityFlags::default();
    }
    let engine = &*handle;
    engine.core.snapshot.load().capabilities
}

/// Plans a single GPU frame deterministically for either preview or export.
/// Returned `RenderPlanSlice` must be released via `engine_free_plan`.
///
/// # Safety
/// `handle` must be a valid non-null pointer returned by `engine_create`.
#[no_mangle]
pub unsafe extern "C" fn engine_plan_frame(
    handle: *const EngineHandle,
    time_us: i64,
    viewport_w: u32,
    viewport_h: u32,
    is_export: u8,
) -> RenderPlanSlice {
    if handle.is_null() {
        return RenderPlanSlice {
            commands_ptr: std::ptr::null_mut(),
            commands_len: 0,
            commands_cap: 0,
            render_width: 0,
            render_height: 0,
            required_fbo_slots: 0,
            use_fp16_fbo: 0,
        };
    }
    let engine = &*handle;
    let snap = engine.core.snapshot.load();
    let plan = build_smoke_test_plan(
        TimeUs(time_us),
        viewport_w,
        viewport_h,
        &snap.capabilities,
        is_export != 0,
    );
    plan.into_ffi_slice()
}

/// Releases command buffer memory allocated by `engine_plan_frame`.
///
/// # Safety
/// `plan` must have been returned by `engine_plan_frame` and not previously freed.
#[no_mangle]
pub unsafe extern "C" fn engine_free_plan(plan: RenderPlanSlice) {
    if !plan.commands_ptr.is_null() && plan.commands_cap > 0 {
        let _ = Vec::<RenderCommand>::from_raw_parts(
            plan.commands_ptr,
            plan.commands_len,
            plan.commands_cap,
        );
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicI64, Ordering};

    use super::*;
    use crate::ui_bridge::{
        AetherEngine, RgbaDto, StateChangeCallback, UiEditCommand, UiInterpolation, Vec3Dto,
    };

    struct ReentrantListener {
        engine: Arc<AetherEngine>,
        last_seen: Arc<AtomicI64>,
    }

    impl StateChangeCallback for ReentrantListener {
        fn on_state_changed(&self, state_version: i64) {
            // Re-entrantly read timeline snapshot inside callback to prove zero deadlock.
            let root = self.engine.get_root_comp_id();
            let snap = self.engine.get_timeline_snapshot(root).unwrap();
            assert_eq!(snap.state_version, state_version);
            self.last_seen.store(state_version, Ordering::SeqCst);
        }
    }

    #[test]
    fn ffi_lifecycle_roundtrip_has_no_ub() {
        unsafe {
            let h = engine_create();
            assert!(!h.is_null());

            let caps = CapabilityFlags {
                total_ram_mb: 8192,
                has_fp16_fbo: 1,
                has_compute_shader: 1,
                max_hw_decoders: 8,
                ..Default::default()
            };
            engine_set_capabilities(h, caps);

            let stored = engine_get_capabilities(h);
            assert_eq!(stored.tier, 3);

            let plan = engine_plan_frame(h, 500_000, 1080, 1920, 0);
            assert_eq!(plan.commands_len, 4);
            assert_eq!(plan.use_fp16_fbo, 1);
            engine_free_plan(plan);
            engine_destroy(h);
        }
    }

    #[test]
    fn uniffi_engine_shares_core_with_c_abi_and_notifies_lock_free() {
        let ui = AetherEngine::new();
        let last_seen = Arc::new(AtomicI64::new(0));
        ui.register_state_listener(Arc::new(ReentrantListener {
            engine: Arc::clone(&ui),
            last_seen: Arc::clone(&last_seen),
        }));

        let raw_handle = ui.create_render_handle() as usize as *mut EngineHandle;
        let root_id = ui.get_root_comp_id();

        let v1 = ui
            .dispatch_command(UiEditCommand::AddSolidLayer {
                comp_id: root_id.clone(),
                name: "Hero".to_owned(),
                track_index: 0,
                in_point_us: 0,
                out_point_us: 3_000_000,
                color: RgbaDto {
                    r: 0.3,
                    g: 0.6,
                    b: 1.0,
                    a: 1.0,
                },
            })
            .unwrap();
        assert_eq!(last_seen.load(Ordering::SeqCst), v1);

        let timeline = ui.get_timeline_snapshot(root_id.clone()).unwrap();
        assert_eq!(timeline.layers.len(), 1);
        assert!(timeline.can_undo);
        let layer_id = timeline.layers[0].layer_id.clone();

        ui.dispatch_command(UiEditCommand::SetLayerPosition {
            comp_id: root_id.clone(),
            layer_id: layer_id.clone(),
            position: Vec3Dto {
                x: 250.0,
                y: 400.0,
                z: 0.0,
            },
            keyframe_time_us: Some(500_000),
            easing: UiInterpolation::Linear,
        })
        .unwrap();

        let insp = ui.get_layer_inspector(layer_id, 500_000).unwrap();
        assert!((insp.position.x - 250.0).abs() < 1e-4);
        assert_eq!(insp.position_keyframes.len(), 1);
        assert_eq!(insp.position_keyframes[0].time_us, 500_000);

        // Capabilities mutated via C-ABI share the exact same EngineCore & bump version!
        unsafe {
            let caps = CapabilityFlags {
                total_ram_mb: 8192,
                has_fp16_fbo: 1,
                has_compute_shader: 1,
                max_hw_decoders: 8,
                ..Default::default()
            };
            engine_set_capabilities(raw_handle, caps);
            let plan = engine_plan_frame(raw_handle, 100_000, 1080, 1920, 0);
            assert_eq!(plan.use_fp16_fbo, 1);
            engine_free_plan(plan);
            engine_destroy(raw_handle);
        }

        // Dropping raw_handle must leave `ui` alive and usable (shared Arc<EngineCore>)
        ui.undo().unwrap();
        let after_undo = ui.get_timeline_snapshot(root_id).unwrap();
        assert!(after_undo.can_redo);
        ui.clear_state_listeners();
    }
}
