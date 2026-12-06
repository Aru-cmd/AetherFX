use aether_core_types::{CapabilityFlags, TimeUs};
use aether_render_plan::{build_smoke_test_plan, RenderCommand, RenderPlanSlice};
use parking_lot::RwLock;

pub use aether_render_plan::AETHER_SCREEN_FBO_SLOT;

/// Opaque handle owning all Rust engine state safely behind a RwLock.
pub struct EngineHandle {
    state: RwLock<EngineState>,
}

struct EngineState {
    capabilities: CapabilityFlags,
}

#[no_mangle]
pub extern "C" fn engine_create() -> *mut EngineHandle {
    let handle = Box::new(EngineHandle {
        state: RwLock::new(EngineState {
            capabilities: CapabilityFlags::default(),
        }),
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
    mut flags: CapabilityFlags,
) {
    if handle.is_null() {
        return;
    }
    flags.tier = flags.classify_tier() as u8;
    let engine = &*handle;
    engine.state.write().capabilities = flags;
}

/// # Safety
/// `handle` must be a valid non-null pointer returned by `engine_create`.
#[no_mangle]
pub unsafe extern "C" fn engine_get_capabilities(handle: *const EngineHandle) -> CapabilityFlags {
    if handle.is_null() {
        return CapabilityFlags::default();
    }
    let engine = &*handle;
    engine.state.read().capabilities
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
    let caps = engine.state.read().capabilities;
    let plan = build_smoke_test_plan(
        TimeUs(time_us),
        viewport_w,
        viewport_h,
        &caps,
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
    use super::*;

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
}
