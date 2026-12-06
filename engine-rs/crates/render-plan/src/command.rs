use glam::Mat4;

pub const SCREEN_FBO_SLOT: u32 = 0xFFFF_FFFF;

#[repr(u32)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RenderOp {
    Clear = 0,
    BindFbo = 1,
    DrawTexturedQuad = 2,
    RunEffectPass = 3,
    BlitToOutput = 4,
}

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BlendMode {
    Normal = 0,
    Multiply = 1,
    Screen = 2,
    Overlay = 3,
    Darken = 4,
    Lighten = 5,
    ColorDodge = 6,
    ColorBurn = 7,
    HardLight = 8,
    SoftLight = 9,
    Difference = 10,
    Exclusion = 11,
    Add = 12,
    Subtract = 13,
}

/// Flat C-ABI GPU command emitted by Rust Render Planner and executed by C++ RenderHAL.
#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct RenderCommand {
    pub op: RenderOp,
    pub target_fbo: u32,
    pub source_tex_id: u64,
    pub aux_tex_id: u64,
    pub shader_id: u32,
    pub blend_mode: u8,
    pub is_external_oes: u8,
    pub _pad: [u8; 2],
    pub transform: [f32; 16],
    pub color: [f32; 4],
    pub params: [f32; 16],
}

impl Default for RenderCommand {
    fn default() -> Self {
        Self {
            op: RenderOp::Clear,
            target_fbo: SCREEN_FBO_SLOT,
            source_tex_id: 0,
            aux_tex_id: 0,
            shader_id: 0,
            blend_mode: BlendMode::Normal as u8,
            is_external_oes: 0,
            _pad: [0, 0],
            transform: Mat4::IDENTITY.to_cols_array(),
            color: [0.0, 0.0, 0.0, 1.0],
            params: [0.0; 16],
        }
    }
}

impl RenderCommand {
    pub fn bind_fbo(slot: u32) -> Self {
        Self {
            op: RenderOp::BindFbo,
            target_fbo: slot,
            ..Self::default()
        }
    }

    pub fn clear(rgba: [f32; 4]) -> Self {
        Self {
            op: RenderOp::Clear,
            color: rgba,
            ..Self::default()
        }
    }

    pub fn draw_solid_quad(target_fbo: u32, mvp: Mat4, rgba: [f32; 4]) -> Self {
        Self {
            op: RenderOp::DrawTexturedQuad,
            target_fbo,
            source_tex_id: 0, // 0 = solid color quad
            transform: mvp.to_cols_array(),
            color: rgba,
            ..Self::default()
        }
    }

    pub fn blit_to_output(source_fbo_slot: u32) -> Self {
        Self {
            op: RenderOp::BlitToOutput,
            target_fbo: SCREEN_FBO_SLOT,
            source_tex_id: u64::from(source_fbo_slot),
            ..Self::default()
        }
    }
}

pub struct RenderPlan {
    pub commands: Vec<RenderCommand>,
    pub render_width: u32,
    pub render_height: u32,
    pub required_fbo_slots: u16,
    pub use_fp16_fbo: u8,
}

/// FFI-safe slice returned to C++ RenderHAL. Must be freed via `engine_free_plan`.
#[repr(C)]
pub struct RenderPlanSlice {
    pub commands_ptr: *mut RenderCommand,
    pub commands_len: usize,
    pub commands_cap: usize,
    pub render_width: u32,
    pub render_height: u32,
    pub required_fbo_slots: u16,
    pub use_fp16_fbo: u8,
}

impl RenderPlan {
    pub fn into_ffi_slice(self) -> RenderPlanSlice {
        let mut cmds = std::mem::ManuallyDrop::new(self.commands);
        RenderPlanSlice {
            commands_ptr: cmds.as_mut_ptr(),
            commands_len: cmds.len(),
            commands_cap: cmds.capacity(),
            render_width: self.render_width,
            render_height: self.render_height,
            required_fbo_slots: self.required_fbo_slots,
            use_fp16_fbo: self.use_fp16_fbo,
        }
    }
}
