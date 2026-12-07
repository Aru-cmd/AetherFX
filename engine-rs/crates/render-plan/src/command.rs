use glam::Mat4;

pub const AETHER_SCREEN_FBO_SLOT: u32 = 0xFFFF_FFFF;

/// High-8-bit namespace tag for `RenderCommand::source_tex_id` / `aux_tex_id`
/// so FBO slots, GPU textures, external OES video frames, and text glyphs never collide.
#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ResourceKind {
    Solid = 0,
    FboSlot = 1,
    AssetTexture = 2,
    ExternalOes = 3,
    TextGlyph = 4,
}

#[inline]
pub const fn pack_resource_handle(kind: ResourceKind, id: u64) -> u64 {
    ((kind as u64) << 56) | (id & 0x00FF_FFFF_FFFF_FFFF)
}

#[inline]
pub const fn unpack_resource_kind(handle: u64) -> u8 {
    (handle >> 56) as u8
}

#[inline]
pub const fn unpack_resource_id(handle: u64) -> u64 {
    handle & 0x00FF_FFFF_FFFF_FFFF
}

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
    /// Typed resource handle packed via `pack_resource_handle(ResourceKind, id)`.
    pub source_handle: u64,
    /// Optional secondary typed handle (transition B / track matte / mask).
    pub aux_handle: u64,
    pub shader_id: u32,
    pub blend_mode: u8,
    pub _pad: [u8; 3],
    pub transform: [f32; 16],
    pub color: [f32; 4],
    pub params: [f32; 16],
}

impl Default for RenderCommand {
    fn default() -> Self {
        Self {
            op: RenderOp::Clear,
            target_fbo: AETHER_SCREEN_FBO_SLOT,
            source_handle: pack_resource_handle(ResourceKind::Solid, 0),
            aux_handle: pack_resource_handle(ResourceKind::Solid, 0),
            shader_id: 0,
            blend_mode: BlendMode::Normal as u8,
            _pad: [0, 0, 0],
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
        Self::draw_quad(
            target_fbo,
            pack_resource_handle(ResourceKind::Solid, 0),
            mvp,
            rgba,
            BlendMode::Normal as u8,
        )
    }

    pub fn draw_quad(
        target_fbo: u32,
        source_handle: u64,
        mvp: Mat4,
        rgba: [f32; 4],
        blend_mode: u8,
    ) -> Self {
        Self {
            op: RenderOp::DrawTexturedQuad,
            target_fbo,
            source_handle,
            blend_mode,
            transform: mvp.to_cols_array(),
            color: rgba,
            ..Self::default()
        }
    }

    pub fn run_effect_pass(
        target_fbo: u32,
        source_fbo_slot: u32,
        aux_handle: u64,
        shader_id: u32,
        time_sec: f32,
        progress: f32,
        params: [f32; 16],
    ) -> Self {
        Self {
            op: RenderOp::RunEffectPass,
            target_fbo,
            source_handle: pack_resource_handle(ResourceKind::FboSlot, u64::from(source_fbo_slot)),
            aux_handle,
            shader_id,
            color: [time_sec, progress, 0.0, 0.0],
            params,
            ..Self::default()
        }
    }

    pub fn blit_to_output(source_fbo_slot: u32) -> Self {
        Self {
            op: RenderOp::BlitToOutput,
            target_fbo: AETHER_SCREEN_FBO_SLOT,
            source_handle: pack_resource_handle(ResourceKind::FboSlot, u64::from(source_fbo_slot)),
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

/// Static GLSL ES 3.0 shader source pair exposed from Rust `.rodata` to C++ `ShaderCache`.
#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct ShaderSourceEntry {
    pub shader_id: u32,
    pub vert_ptr: *const u8,
    pub vert_len: usize,
    pub frag_ptr: *const u8,
    pub frag_len: usize,
}

// SAFETY: Pointers always reference `'static` UTF-8 shader slices embedded via `include_str!`.
unsafe impl Send for ShaderSourceEntry {}
unsafe impl Sync for ShaderSourceEntry {}

/// Non-owning static slice of all registered GLSL ES 3.0 shader programs.
#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct ShaderCatalogSlice {
    pub entries_ptr: *const ShaderSourceEntry,
    pub entries_len: usize,
}

/// Per-layer video frame request resolved by C++ MediaHAL prior to `Gles3Executor::execute`.
#[repr(C)]
#[derive(Debug, Clone, Copy, Default)]
pub struct ActiveVideoRequest {
    pub layer_key56: u64,
    pub asset_key56: u64,
    pub media_time_us: i64,
    pub color_space: u8,
    pub transfer_func: u8,
    pub is_prewarm: u8,
    pub is_reversed: u8,
    pub _pad: [u8; 4],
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn typed_resource_handle_roundtrips() {
        let h = pack_resource_handle(ResourceKind::ExternalOes, 42);
        assert_eq!(unpack_resource_kind(h), ResourceKind::ExternalOes as u8);
        assert_eq!(unpack_resource_id(h), 42);

        let fbo = pack_resource_handle(ResourceKind::FboSlot, 3);
        assert_eq!(unpack_resource_kind(fbo), ResourceKind::FboSlot as u8);
        assert_eq!(unpack_resource_id(fbo), 3);
    }
}
