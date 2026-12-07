mod core;
pub mod ui_bridge;

use std::sync::{Arc, OnceLock};

use aether_audio_dsp::mix_composition_audio_lock_free;
use aether_core_types::{CapabilityFlags, TimeUs};
use aether_render_plan::{
    build_project_plan, build_smoke_test_plan, collect_active_video_requests,
    collect_video_window_requests, ActiveVideoRequest, RenderCommand, RenderPlanSlice,
    ShaderCatalogSlice, ShaderSourceEntry,
};

use crate::core::EngineCore;

uniffi::setup_scaffolding!();

static SHADER_CATALOG_CACHE: OnceLock<Box<[ShaderSourceEntry]>> = OnceLock::new();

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
    let plan = match snap.project.root_composition() {
        Some(comp) => build_project_plan(
            &snap.project,
            comp,
            TimeUs(time_us),
            viewport_w,
            viewport_h,
            &snap.capabilities,
            is_export != 0,
        ),
        None => build_smoke_test_plan(
            TimeUs(time_us),
            viewport_w,
            viewport_h,
            &snap.capabilities,
            is_export != 0,
        ),
    };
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

/// Returns the static catalog of clean-room GLSL ES 3.0 shaders embedded in Rust.
#[no_mangle]
pub extern "C" fn engine_get_shader_catalog() -> ShaderCatalogSlice {
    let entries = SHADER_CATALOG_CACHE.get_or_init(|| {
        aether_effect_registry::all_shader_programs()
            .iter()
            .map(|p| ShaderSourceEntry {
                shader_id: p.shader_id,
                vert_ptr: p.vert_src.as_ptr(),
                vert_len: p.vert_src.len(),
                frag_ptr: p.frag_src.as_ptr(),
                frag_len: p.frag_src.len(),
            })
            .collect::<Vec<_>>()
            .into_boxed_slice()
    });
    ShaderCatalogSlice {
        entries_ptr: entries.as_ptr(),
        entries_len: entries.len(),
    }
}

/// Queries active visible video layers at `time_us` lock-free into a caller-owned buffer.
///
/// # Safety
/// `handle` must be valid (or null), and `out_ptr` must be valid for `out_cap` elements when non-null.
#[no_mangle]
pub unsafe extern "C" fn engine_collect_active_video_requests(
    handle: *const EngineHandle,
    time_us: i64,
    out_ptr: *mut ActiveVideoRequest,
    out_cap: usize,
) -> usize {
    if handle.is_null() {
        return 0;
    }
    let engine = &*handle;
    let snap = engine.core.snapshot.load();
    let Some(comp) = snap.project.root_composition() else {
        return 0;
    };
    let slice = if out_ptr.is_null() || out_cap == 0 {
        &mut []
    } else {
        std::slice::from_raw_parts_mut(out_ptr, out_cap)
    };
    collect_active_video_requests(&snap.project, comp, TimeUs(time_us), slice)
}

/// Queries active and prewarming (`playhead ± window_radius_us`) video layers lock-free.
///
/// # Safety
/// `handle` must be valid (or null), and `out_ptr` must be valid for `out_cap` elements when non-null.
#[no_mangle]
pub unsafe extern "C" fn engine_collect_video_window_requests(
    handle: *const EngineHandle,
    time_us: i64,
    window_radius_us: i64,
    out_ptr: *mut ActiveVideoRequest,
    out_cap: usize,
) -> usize {
    if handle.is_null() {
        return 0;
    }
    let engine = &*handle;
    let snap = engine.core.snapshot.load();
    let Some(comp) = snap.project.root_composition() else {
        return 0;
    };
    let slice = if out_ptr.is_null() || out_cap == 0 {
        &mut []
    } else {
        std::slice::from_raw_parts_mut(out_ptr, out_cap)
    };
    collect_video_window_requests(
        &snap.project,
        comp,
        TimeUs(time_us),
        window_radius_us,
        slice,
    )
}

/// Renders stereo interleaved `f32` PCM (`num_frames * 2` floats) lock-free for Oboe or Export.
///
/// # Safety
/// `handle` must be valid (or null), and `out_interleaved_lr` must point to `num_frames * 2` floats.
#[no_mangle]
pub unsafe extern "C" fn engine_mix_audio_pcm(
    handle: *const EngineHandle,
    start_time_us: i64,
    sample_rate: u32,
    num_frames: usize,
    out_interleaved_lr: *mut f32,
) {
    if out_interleaved_lr.is_null() || num_frames == 0 {
        return;
    }
    let out = std::slice::from_raw_parts_mut(out_interleaved_lr, num_frames * 2);
    if handle.is_null() {
        out.fill(0.0);
        return;
    }
    let engine = &*handle;
    let snap = engine.core.snapshot.load();
    let Some(comp) = snap.project.root_composition() else {
        out.fill(0.0);
        return;
    };
    let audio_map = engine.core.audio_store.load_map();
    mix_composition_audio_lock_free(comp, &audio_map, start_time_us, sample_rate, out);
}

/// Appends decoded stereo interleaved `i16` PCM samples from background FFmpeg MediaHAL.
///
/// # Safety
/// `handle` must be valid (or null), and `samples_ptr` must be valid for `samples_len` `i16` elements.
#[no_mangle]
pub unsafe extern "C" fn engine_push_decoded_audio_chunk(
    handle: *const EngineHandle,
    asset_key56: u64,
    sample_rate: u32,
    samples_ptr: *const i16,
    samples_len: usize,
    reset_existing: u8,
) {
    if handle.is_null() {
        return;
    }
    let engine = &*handle;
    let samples = if samples_ptr.is_null() || samples_len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(samples_ptr, samples_len)
    };
    engine.core.audio_store.append_interleaved_i16_chunk(
        asset_key56,
        sample_rate,
        samples,
        reset_existing != 0,
    );
}

/// Releases all decoded PCM audio buffers from `AudioAssetStore`.
///
/// # Safety
/// `handle` must be valid or null.
#[no_mangle]
pub unsafe extern "C" fn engine_clear_decoded_audio(handle: *const EngineHandle) {
    if handle.is_null() {
        return;
    }
    let engine = &*handle;
    engine.core.audio_store.clear_all();
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicI64, Ordering};

    use super::*;
    use crate::ui_bridge::{
        AetherEngine, MediaImportSpec, RgbaDto, StateChangeCallback, UiEditCommand,
        UiInterpolation, Vec3Dto,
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
        let catalog = engine_get_shader_catalog();
        assert_eq!(catalog.entries_len, 13);
        assert!(!catalog.entries_ptr.is_null());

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

            // Empty default comp emits BindFbo(0), Clear, BlitToOutput(0)
            let plan = engine_plan_frame(h, 500_000, 1080, 1920, 0);
            assert_eq!(plan.commands_len, 3);
            assert_eq!(plan.use_fp16_fbo, 1);
            engine_free_plan(plan);
            engine_destroy(h);
        }
    }

    #[test]
    fn uniffi_engine_shares_core_with_c_abi_and_notifies_lock_free() {
        let ui = AetherEngine::new();
        assert_eq!(ui.list_effect_catalog().len(), 10);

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

        ui.dispatch_command(UiEditCommand::AddLayerEffect {
            comp_id: root_id.clone(),
            layer_id: layer_id.clone(),
            effect_type_id: "light.glow".to_owned(),
        })
        .unwrap();

        let insp = ui.get_layer_inspector(layer_id, 500_000).unwrap();
        assert!((insp.position.x - 250.0).abs() < 1e-4);
        assert_eq!(insp.position_keyframes.len(), 1);
        assert_eq!(insp.position_keyframes[0].time_us, 500_000);
        assert_eq!(insp.effects.len(), 1);
        assert_eq!(insp.effects[0].effect_type_id, "light.glow");

        // Capabilities mutated via C-ABI share the exact same EngineCore & emit 4 FBO slots for Glow!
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
            assert_eq!(plan.required_fbo_slots, 4);
            assert!(plan.commands_len >= 10);
            engine_free_plan(plan);
            engine_destroy(raw_handle);
        }

        // Dropping raw_handle must leave `ui` alive and usable (shared Arc<EngineCore>)
        ui.undo().unwrap();
        let after_undo = ui.get_timeline_snapshot(root_id).unwrap();
        assert!(after_undo.can_redo);
        ui.clear_state_listeners();
    }

    #[test]
    fn uniffi_s05_editor_commands_text_effects_reorder_and_keyframes() {
        let ui = AetherEngine::new();
        let comp_id = ui.get_root_comp_id();

        ui.dispatch_command(UiEditCommand::AddTextLayer {
            comp_id: comp_id.clone(),
            text: "AetherFX".to_owned(),
            track_index: 1,
            in_point_us: 0,
            out_point_us: 4_000_000,
            font_size: 64.0,
            color: RgbaDto {
                r: 1.0,
                g: 1.0,
                b: 1.0,
                a: 1.0,
            },
        })
        .unwrap();
        ui.dispatch_command(UiEditCommand::AddAudioClipLayer {
            comp_id: comp_id.clone(),
            name: "BGM".to_owned(),
            track_index: -1,
            in_point_us: 0,
            out_point_us: 8_000_000,
        })
        .unwrap();

        let tl = ui.get_timeline_snapshot(comp_id.clone()).unwrap();
        assert_eq!(tl.layers.len(), 2);
        let text_id = tl.layers[0].layer_id.clone();
        let audio_id = tl.layers[1].layer_id.clone();

        ui.dispatch_command(UiEditCommand::SetLayerSpeed {
            comp_id: comp_id.clone(),
            layer_id: audio_id.clone(),
            speed: 1.5,
        })
        .unwrap();
        assert!((ui.get_layer_inspector(audio_id, 0).unwrap().speed - 1.5).abs() < 1e-6);

        ui.dispatch_command(UiEditCommand::AddLayerEffect {
            comp_id: comp_id.clone(),
            layer_id: text_id.clone(),
            effect_type_id: "blur.gaussian".to_owned(),
        })
        .unwrap();
        ui.dispatch_command(UiEditCommand::AddLayerEffect {
            comp_id: comp_id.clone(),
            layer_id: text_id.clone(),
            effect_type_id: "light.glow".to_owned(),
        })
        .unwrap();
        ui.dispatch_command(UiEditCommand::ReorderLayerEffect {
            comp_id: comp_id.clone(),
            layer_id: text_id.clone(),
            from_index: 0,
            to_index: 1,
        })
        .unwrap();

        let insp = ui.get_layer_inspector(text_id.clone(), 0).unwrap();
        assert!(insp.intrinsic_width > 100.0 && insp.intrinsic_height > 100.0);
        assert_eq!(insp.effects[0].effect_type_id, "light.glow");
        assert_eq!(insp.effects[1].effect_type_id, "blur.gaussian");

        let blur_fx_id = insp.effects[1].effect_id.clone();
        ui.dispatch_command(UiEditCommand::SetLayerEffectFloatParam {
            comp_id: comp_id.clone(),
            layer_id: text_id.clone(),
            effect_id: blur_fx_id.clone(),
            param_name: "radius_px".to_owned(),
            value: 32.0,
            keyframe_time_us: Some(1_000_000),
            easing: UiInterpolation::Linear,
        })
        .unwrap();

        let insp2 = ui.get_layer_inspector(text_id.clone(), 1_000_000).unwrap();
        let radius_param = insp2.effects[1]
            .params
            .iter()
            .find(|p| p.name == "radius_px")
            .unwrap();
        assert_eq!(radius_param.keyframes.len(), 1);
        let kf_id = radius_param.keyframes[0].keyframe_id.clone();

        ui.dispatch_command(UiEditCommand::RemoveLayerEffectKeyframe {
            comp_id,
            layer_id: text_id.clone(),
            effect_id: blur_fx_id,
            param_name: "radius_px".to_owned(),
            keyframe_id: kf_id,
        })
        .unwrap();
        let insp3 = ui.get_layer_inspector(text_id, 1_000_000).unwrap();
        let radius_after = insp3.effects[1]
            .params
            .iter()
            .find(|p| p.name == "radius_px")
            .unwrap();
        assert!(radius_after.keyframes.is_empty());
    }

    #[test]
    fn s06_media_import_video_requests_and_lock_free_audio_mix_roundtrip() {
        let ui = AetherEngine::new();
        let comp_id = ui.get_root_comp_id();
        let raw_handle = ui.create_render_handle() as usize as *mut EngineHandle;

        let imported = ui
            .import_media_layer(MediaImportSpec {
                comp_id: comp_id.clone(),
                uri: "content://media/video/99".to_owned(),
                display_name: "hdr_clip.mp4".to_owned(),
                kind: "video".to_owned(),
                track_index: 0,
                in_point_us: 0,
                duration_us: 5_000_000,
                width: 1920,
                height: 1080,
                color_space: 2,   // BT.2020
                transfer_func: 1, // PQ HDR10
                has_audio: true,
                rotation_deg: 0,
            })
            .unwrap();

        assert_eq!(ui.list_project_assets().len(), 1);
        let insp = ui.get_layer_inspector(imported.layer_id, 0).unwrap();
        assert!((insp.intrinsic_width - 1920.0).abs() < 1e-3);
        assert!((insp.intrinsic_height - 1080.0).abs() < 1e-3);

        unsafe {
            let mut reqs = [ActiveVideoRequest::default(); 4];
            let count = engine_collect_active_video_requests(
                raw_handle,
                1_000_000,
                reqs.as_mut_ptr(),
                reqs.len(),
            );
            assert_eq!(count, 1);
            assert_eq!(reqs[0].asset_key56, imported.asset_key56 as u64);
            assert_eq!(reqs[0].media_time_us, 1_000_000);
            assert_eq!(reqs[0].color_space, 2);
            assert_eq!(reqs[0].transfer_func, 1);

            let pcm = vec![16384i16; 48_000 * 2];
            engine_push_decoded_audio_chunk(
                raw_handle,
                imported.asset_key56 as u64,
                48_000,
                pcm.as_ptr(),
                pcm.len(),
                1,
            );

            let mut mixed = [0.0f32; 128 * 2];
            engine_mix_audio_pcm(raw_handle, 200_000, 48_000, 128, mixed.as_mut_ptr());
            assert!((mixed[0] - 0.5).abs() < 0.02);

            engine_clear_decoded_audio(raw_handle);
            engine_destroy(raw_handle);
        }
    }

    #[test]
    fn aefx_project_create_export_and_load_roundtrip() {
        let ui = AetherEngine::new();
        ui.create_project(
            "Studio Demo".to_owned(),
            1920,
            1080,
            60,
            1,
            RgbaDto {
                r: 0.0,
                g: 0.0,
                b: 0.0,
                a: 1.0,
            },
            false,
        );
        let root = ui.get_root_comp_id();
        ui.dispatch_command(UiEditCommand::AddSolidLayer {
            comp_id: root,
            name: "Plate".to_owned(),
            track_index: 0,
            in_point_us: 0,
            out_point_us: 2_000_000,
            color: RgbaDto {
                r: 0.2,
                g: 0.4,
                b: 0.8,
                a: 1.0,
            },
        })
        .unwrap();

        let json = ui.export_project_aefx_json().unwrap();
        assert!(json.contains("\"Studio Demo\""));

        ui.reset_project(1080, 1920, 30, 1);
        assert_eq!(ui.get_project_title(), "Untitled Project");

        ui.load_project_aefx_json(json).unwrap();
        assert_eq!(ui.get_project_title(), "Studio Demo");
        let loaded_root = ui.get_root_comp_id();
        let tl = ui.get_timeline_snapshot(loaded_root).unwrap();
        assert_eq!(tl.width, 1920);
        assert_eq!(tl.height, 1080);
        assert_eq!(tl.fps_num, 60);
        assert!(!tl.magnetic_primary_track);
        assert_eq!(tl.layers.len(), 1);
    }

    #[test]
    fn s07_reverse_layer_and_video_window_prewarm_ffi_roundtrip() {
        let ui = AetherEngine::new();
        let comp_id = ui.get_root_comp_id();
        let raw_handle = ui.create_render_handle() as usize as *mut EngineHandle;

        let imported = ui
            .import_media_layer(MediaImportSpec {
                comp_id: comp_id.clone(),
                uri: "content://media/video/77".to_owned(),
                display_name: "action_4k.mp4".to_owned(),
                kind: "video".to_owned(),
                track_index: 0,
                in_point_us: 2_000_000,
                duration_us: 4_000_000,
                width: 3840,
                height: 2160,
                color_space: 0,
                transfer_func: 0,
                has_audio: false,
                rotation_deg: 0,
            })
            .unwrap();

        ui.dispatch_command(UiEditCommand::SetLayerReversed {
            comp_id,
            layer_id: imported.layer_id.clone(),
            reversed: true,
        })
        .unwrap();

        let insp = ui
            .get_layer_inspector(imported.layer_id.clone(), 2_500_000)
            .unwrap();
        assert!(insp.reversed);
        assert_eq!(insp.layer_kind, "video");
        assert_eq!(insp.asset_key56, Some(imported.asset_key56));
        assert_eq!(insp.source_width, 3840);
        assert_eq!(insp.source_height, 2160);

        unsafe {
            let mut reqs = [ActiveVideoRequest::default(); 4];
            // At t = 1.0s (1.0s before clip in_point at 2.0s), window ±2.5s should emit PREWARM reversed
            let n = engine_collect_video_window_requests(
                raw_handle,
                1_000_000,
                2_500_000,
                reqs.as_mut_ptr(),
                reqs.len(),
            );
            assert_eq!(n, 1);
            assert_eq!(reqs[0].is_prewarm, 1);
            assert_eq!(reqs[0].is_reversed, 1);
            assert_eq!(reqs[0].media_time_us, 3_999_999);
            engine_destroy(raw_handle);
        }

        ui.undo().unwrap();
        let insp_after_undo = ui
            .get_layer_inspector(imported.layer_id, 2_500_000)
            .unwrap();
        assert!(!insp_after_undo.reversed);
    }
}
