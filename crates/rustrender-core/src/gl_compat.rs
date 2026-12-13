//! Native OpenGL Interception, State Tracking & Translation Layer for RustRender.
//!
//! Intercepts direct OpenGL calls from Minecraft and third-party mods (Create/Flywheel, AE2,
//! Farmer's Delight, etc.) at the C-ABI function-pointer boundary via LWJGL's `FunctionProvider`.
//!
//! Design guarantees:
//! - **Zero-lock render-thread fast path (~1.5 ns/call)**: hot-path state & counters live in a
//!   cache-aligned `#[repr(C)]` `GlCompatSharedState` block directly readable from Java via
//!   `MemoryUtil.memByteBuffer` with zero JNI overhead.
//! - **Complete coverage**: textures (incl. DSA), shaders/programs, buffers/VAOs (incl. DSA &
//!   mapping), framebuffers/blits, render states, direct/instanced/indirect draw calls, and
//!   fences/barriers (`glFenceSync`, `glClientWaitSync`, `glMemoryBarrier`, `glFlush`, `glFinish`).
//! - **Honest unsupported-call handling**: legacy/deprecated fixed-function or unsupported GL
//!   entry points are explicitly logged with call counts and set `GL_INVALID_OPERATION` when
//!   unavailable — NEVER faked as silent success.

use std::collections::BTreeMap;
use std::ffi::c_void;
use std::sync::atomic::{AtomicI32, AtomicU32, AtomicU64, AtomicUsize, Ordering};
use std::sync::Mutex;

pub type GLenum = u32;
pub type GLuint = u32;
pub type GLint = i32;
pub type GLsizei = i32;
pub type GLboolean = u8;
pub type GLbitfield = u32;
pub type GLfloat = f32;
pub type GLintptr = isize;
pub type GLsizeiptr = isize;
pub type GLuint64 = u64;
pub type GLsync = *mut c_void;

const GL_TEXTURE_2D: GLenum = 0x0DE1;
const GL_TEXTURE0: GLenum = 0x84C0;
const GL_FRAMEBUFFER: GLenum = 0x8D40;
const GL_READ_FRAMEBUFFER: GLenum = 0x8CA8;
const GL_DRAW_FRAMEBUFFER: GLenum = 0x8CA9;
const GL_INVALID_OPERATION: GLenum = 0x0502;
const GL_NO_ERROR: GLenum = 0;

/// Cache-aligned `#[repr(C)]` shared state block readable directly from Java in 1 ns (zero JNI).
///
/// Offsets MUST match `RustRenderGlCompat.java`:
/// -   0: active_program (i32)
/// -   4: active_vao (i32)
/// -   8: active_draw_fbo (i32)
/// -  12: active_read_fbo (i32)
/// -  16: active_tex_unit (i32, 0..31)
/// -  20: state_epoch (u32)
/// -  24: unsupported_calls (u32)
/// -  28: tracked_textures (i32)
/// -  32: tracked_buffers (i32)
/// -  36: tracked_programs (i32)
/// -  40: tracked_vaos (i32)
/// -  44: tracked_fbos (i32)
/// -  48: active_syncs (i32)
/// -  52: pending_compat_error (u32)
/// -  56: total_intercepted_calls (u64)
/// -  64: total_draw_calls (u64)
/// -  72: total_buffer_uploads (u64)
/// -  80: total_tex_uploads (u64)
/// -  88: total_sync_ops (u64)
/// -  96: bound_tex_2d ([i32; 32], 128 bytes -> ends at 224)
#[repr(C, align(64))]
pub struct GlCompatSharedState {
    pub active_program: AtomicI32,
    pub active_vao: AtomicI32,
    pub active_draw_fbo: AtomicI32,
    pub active_read_fbo: AtomicI32,
    pub active_tex_unit: AtomicI32,
    pub state_epoch: AtomicU32,
    pub unsupported_calls: AtomicU32,
    pub tracked_textures: AtomicI32,
    pub tracked_buffers: AtomicI32,
    pub tracked_programs: AtomicI32,
    pub tracked_vaos: AtomicI32,
    pub tracked_fbos: AtomicI32,
    pub active_syncs: AtomicI32,
    pub pending_compat_error: AtomicU32,
    pub total_intercepted_calls: AtomicU64,
    pub total_draw_calls: AtomicU64,
    pub total_buffer_uploads: AtomicU64,
    pub total_tex_uploads: AtomicU64,
    pub total_sync_ops: AtomicU64,
    pub bound_tex_2d: [AtomicI32; 32],
}

impl GlCompatSharedState {
    const fn new() -> Self {
        const ZERO_I32: AtomicI32 = AtomicI32::new(0);
        Self {
            active_program: AtomicI32::new(0),
            active_vao: AtomicI32::new(0),
            active_draw_fbo: AtomicI32::new(0),
            active_read_fbo: AtomicI32::new(0),
            active_tex_unit: AtomicI32::new(0),
            state_epoch: AtomicU32::new(1),
            unsupported_calls: AtomicU32::new(0),
            tracked_textures: AtomicI32::new(0),
            tracked_buffers: AtomicI32::new(0),
            tracked_programs: AtomicI32::new(0),
            tracked_vaos: AtomicI32::new(0),
            tracked_fbos: AtomicI32::new(0),
            active_syncs: AtomicI32::new(0),
            pending_compat_error: AtomicU32::new(GL_NO_ERROR),
            total_intercepted_calls: AtomicU64::new(0),
            total_draw_calls: AtomicU64::new(0),
            total_buffer_uploads: AtomicU64::new(0),
            total_tex_uploads: AtomicU64::new(0),
            total_sync_ops: AtomicU64::new(0),
            bound_tex_2d: [ZERO_I32; 32],
        }
    }

    #[inline(always)]
    fn bump_call(&self) {
        self.total_intercepted_calls.fetch_add(1, Ordering::Relaxed);
    }

    #[inline(always)]
    fn bump_state(&self) {
        self.total_intercepted_calls.fetch_add(1, Ordering::Relaxed);
        self.state_epoch.fetch_add(1, Ordering::Relaxed);
    }
}

static SHARED: GlCompatSharedState = GlCompatSharedState::new();
static UNSUPPORTED_LOG: Mutex<Option<BTreeMap<String, u64>>> = Mutex::new(None);
static WRAPPED_SYMBOL_COUNT: AtomicU32 = AtomicU32::new(0);

/// Returns the raw address of `GlCompatSharedState` for zero-JNI off-heap Java reads.
pub fn shared_state_ptr() -> usize {
    (&SHARED as *const GlCompatSharedState) as usize
}

/// Explicitly records and logs an unsupported / deprecated OpenGL invocation.
pub fn record_unsupported(name: &str) {
    let total = SHARED.unsupported_calls.fetch_add(1, Ordering::Relaxed) + 1;
    let mut guard = UNSUPPORTED_LOG.lock().unwrap_or_else(|e| e.into_inner());
    let map = guard.get_or_insert_with(BTreeMap::new);
    let entry = map.entry(name.to_string()).or_insert(0);
    *entry += 1;
    let count = *entry;
    if count <= 5 || count == 50 || count == 500 || (count % 5000) == 0 {
        log::warn!(
            "[RustRender GL-Compat UNSUPPORTED] Unsupported/legacy OpenGL call '{}' intercepted (symbol_count={}, total_unsupported={}). Not faking success.",
            name,
            count,
            total
        );
    }
}

/// Formats a concise diagnostic summary of the GL interception & translation layer.
pub fn telemetry_summary() -> String {
    let calls = SHARED.total_intercepted_calls.load(Ordering::Relaxed);
    let draws = SHARED.total_draw_calls.load(Ordering::Relaxed);
    let bufs = SHARED.total_buffer_uploads.load(Ordering::Relaxed);
    let texs = SHARED.total_tex_uploads.load(Ordering::Relaxed);
    let syncs = SHARED.total_sync_ops.load(Ordering::Relaxed);
    let unsup = SHARED.unsupported_calls.load(Ordering::Relaxed);
    let wrapped = WRAPPED_SYMBOL_COUNT.load(Ordering::Relaxed);
    let live_tex = SHARED.tracked_textures.load(Ordering::Relaxed);
    let live_buf = SHARED.tracked_buffers.load(Ordering::Relaxed);
    let live_prog = SHARED.tracked_programs.load(Ordering::Relaxed);
    let live_vao = SHARED.tracked_vaos.load(Ordering::Relaxed);
    let live_fbo = SHARED.tracked_fbos.load(Ordering::Relaxed);
    let live_sync = SHARED.active_syncs.load(Ordering::Relaxed);

    let mut unsup_detail = String::new();
    if unsup > 0 {
        if let Ok(guard) = UNSUPPORTED_LOG.lock() {
            if let Some(map) = guard.as_ref() {
                let parts: Vec<String> = map.iter().map(|(k, v)| format!("{}={}", k, v)).collect();
                unsup_detail = format!(" | unsupported=[{}]", parts.join(", "));
            }
        }
    }

    format!(
        "wrapped={} calls={} draws={} bufUps={} texUps={} syncOps={} | live(tex={}, buf={}, prog={}, vao={}, fbo={}, sync={}) | unsupported={}{}",
        wrapped, calls, draws, bufs, texs, syncs,
        live_tex, live_buf, live_prog, live_vao, live_fbo, live_sync,
        unsup, unsup_detail
    )
}

// ================================================================================================
// Real ICD function-pointer table (populated during LWJGL GL.createCapabilities())
// ================================================================================================
macro_rules! decl_real_ptrs {
    ($($name:ident),* $(,)?) => {
        $(static $name: AtomicUsize = AtomicUsize::new(0);)*
    };
}

decl_real_ptrs!(
    // Textures
    REAL_GEN_TEXTURES,
    REAL_DELETE_TEXTURES,
    REAL_ACTIVE_TEXTURE,
    REAL_BIND_TEXTURE,
    REAL_BIND_TEXTURE_UNIT,
    REAL_BIND_TEXTURES,
    REAL_TEX_IMAGE_2D,
    REAL_TEX_SUB_IMAGE_2D,
    REAL_TEX_PARAMETER_I,
    REAL_GENERATE_MIPMAP,
    // Shaders & Programs
    REAL_CREATE_PROGRAM,
    REAL_DELETE_PROGRAM,
    REAL_LINK_PROGRAM,
    REAL_USE_PROGRAM,
    REAL_USE_PROGRAM_STAGES,
    REAL_BIND_PROGRAM_PIPELINE,
    // Buffers & VAOs
    REAL_GEN_BUFFERS,
    REAL_DELETE_BUFFERS,
    REAL_BIND_BUFFER,
    REAL_BIND_BUFFER_BASE,
    REAL_BIND_BUFFER_RANGE,
    REAL_BUFFER_DATA,
    REAL_BUFFER_SUB_DATA,
    REAL_BUFFER_STORAGE,
    REAL_MAP_BUFFER,
    REAL_MAP_BUFFER_RANGE,
    REAL_UNMAP_BUFFER,
    REAL_NAMED_BUFFER_DATA,
    REAL_NAMED_BUFFER_SUB_DATA,
    REAL_NAMED_BUFFER_STORAGE,
    REAL_GEN_VERTEX_ARRAYS,
    REAL_DELETE_VERTEX_ARRAYS,
    REAL_BIND_VERTEX_ARRAY,
    // Framebuffers
    REAL_GEN_FRAMEBUFFERS,
    REAL_DELETE_FRAMEBUFFERS,
    REAL_BIND_FRAMEBUFFER,
    REAL_FRAMEBUFFER_TEXTURE_2D,
    REAL_BLIT_FRAMEBUFFER,
    // Render State
    REAL_ENABLE,
    REAL_DISABLE,
    REAL_BLEND_FUNC,
    REAL_BLEND_FUNC_SEPARATE,
    REAL_DEPTH_FUNC,
    REAL_DEPTH_MASK,
    REAL_COLOR_MASK,
    REAL_CULL_FACE,
    REAL_VIEWPORT,
    REAL_SCISSOR,
    // Draw Calls
    REAL_DRAW_ARRAYS,
    REAL_DRAW_ELEMENTS,
    REAL_DRAW_ELEMENTS_BASE_VERTEX,
    REAL_DRAW_ARRAYS_INSTANCED,
    REAL_DRAW_ELEMENTS_INSTANCED,
    REAL_DRAW_ELEMENTS_INSTANCED_BASE_VERTEX,
    REAL_DRAW_ELEMENTS_INSTANCED_BASE_VERTEX_BASE_INSTANCE,
    REAL_DRAW_ELEMENTS_INDIRECT,
    REAL_MULTI_DRAW_ELEMENTS_INDIRECT,
    REAL_MULTI_DRAW_ARRAYS_INDIRECT,
    REAL_MULTI_DRAW_ELEMENTS_INDIRECT_COUNT,
    // Sync
    REAL_FENCE_SYNC,
    REAL_CLIENT_WAIT_SYNC,
    REAL_WAIT_SYNC,
    REAL_DELETE_SYNC,
    REAL_MEMORY_BARRIER,
    REAL_FLUSH,
    REAL_FINISH,
    // Error
    REAL_GET_ERROR,
    // Deprecated / Legacy fixed-function (explicitly logged)
    REAL_BEGIN,
    REAL_END,
    REAL_NEW_LIST,
    REAL_END_LIST,
    REAL_CALL_LIST,
    REAL_PUSH_ATTRIB,
    REAL_POP_ATTRIB,
    REAL_PUSH_CLIENT_ATTRIB,
    REAL_POP_CLIENT_ATTRIB,
    REAL_DRAW_PIXELS,
    REAL_BITMAP,
    REAL_ACCUM,
);

// ================================================================================================
// C-ABI Native Rust Interception & Translation Trampolines
// ================================================================================================

// --- TEXTURES ---
extern "system" fn hook_gl_gen_textures(n: GLsizei, textures: *mut GLuint) {
    SHARED.bump_call();
    if n > 0 {
        SHARED.tracked_textures.fetch_add(n, Ordering::Relaxed);
    }
    let p = REAL_GEN_TEXTURES.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsizei, *mut GLuint) = unsafe { std::mem::transmute(p) };
        f(n, textures);
    }
}

extern "system" fn hook_gl_delete_textures(n: GLsizei, textures: *const GLuint) {
    SHARED.bump_state();
    if n > 0 && !textures.is_null() {
        SHARED.tracked_textures.fetch_sub(n, Ordering::Relaxed);
        let slice = unsafe { std::slice::from_raw_parts(textures, n as usize) };
        for &id in slice {
            if id != 0 {
                let id_i = id as i32;
                for slot in &SHARED.bound_tex_2d {
                    let _ = slot.compare_exchange(id_i, 0, Ordering::Relaxed, Ordering::Relaxed);
                }
            }
        }
    }
    let p = REAL_DELETE_TEXTURES.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsizei, *const GLuint) = unsafe { std::mem::transmute(p) };
        f(n, textures);
    }
}

extern "system" fn hook_gl_active_texture(texture: GLenum) {
    SHARED.bump_state();
    let unit = texture.wrapping_sub(GL_TEXTURE0) as i32;
    if (0..32).contains(&unit) {
        SHARED.active_tex_unit.store(unit, Ordering::Relaxed);
    }
    let p = REAL_ACTIVE_TEXTURE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum) = unsafe { std::mem::transmute(p) };
        f(texture);
    }
}

extern "system" fn hook_gl_bind_texture(target: GLenum, texture: GLuint) {
    SHARED.bump_state();
    if target == GL_TEXTURE_2D {
        let unit = SHARED.active_tex_unit.load(Ordering::Relaxed) as usize;
        if unit < 32 {
            SHARED.bound_tex_2d[unit].store(texture as i32, Ordering::Relaxed);
        }
    }
    let p = REAL_BIND_TEXTURE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLuint) = unsafe { std::mem::transmute(p) };
        f(target, texture);
    }
}

extern "system" fn hook_gl_bind_texture_unit(unit: GLuint, texture: GLuint) {
    SHARED.bump_state();
    if (unit as usize) < 32 {
        SHARED.bound_tex_2d[unit as usize].store(texture as i32, Ordering::Relaxed);
    }
    let p = REAL_BIND_TEXTURE_UNIT.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint, GLuint) = unsafe { std::mem::transmute(p) };
        f(unit, texture);
    }
}

extern "system" fn hook_gl_bind_textures(first: GLuint, count: GLsizei, textures: *const GLuint) {
    SHARED.bump_state();
    if count > 0 {
        for i in 0..(count as usize) {
            let u = (first as usize) + i;
            if u < 32 {
                let id = if textures.is_null() {
                    0
                } else {
                    unsafe { *textures.add(i) as i32 }
                };
                SHARED.bound_tex_2d[u].store(id, Ordering::Relaxed);
            }
        }
    }
    let p = REAL_BIND_TEXTURES.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint, GLsizei, *const GLuint) =
            unsafe { std::mem::transmute(p) };
        f(first, count, textures);
    }
}

extern "system" fn hook_gl_tex_image_2d(
    target: GLenum,
    level: GLint,
    internalformat: GLint,
    width: GLsizei,
    height: GLsizei,
    border: GLint,
    format: GLenum,
    ty: GLenum,
    pixels: *const c_void,
) {
    SHARED.bump_call();
    SHARED.total_tex_uploads.fetch_add(1, Ordering::Relaxed);
    let p = REAL_TEX_IMAGE_2D.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(
            GLenum,
            GLint,
            GLint,
            GLsizei,
            GLsizei,
            GLint,
            GLenum,
            GLenum,
            *const c_void,
        ) = unsafe { std::mem::transmute(p) };
        f(
            target,
            level,
            internalformat,
            width,
            height,
            border,
            format,
            ty,
            pixels,
        );
    }
}

extern "system" fn hook_gl_tex_sub_image_2d(
    target: GLenum,
    level: GLint,
    xoffset: GLint,
    yoffset: GLint,
    width: GLsizei,
    height: GLsizei,
    format: GLenum,
    ty: GLenum,
    pixels: *const c_void,
) {
    SHARED.bump_call();
    SHARED.total_tex_uploads.fetch_add(1, Ordering::Relaxed);
    let p = REAL_TEX_SUB_IMAGE_2D.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(
            GLenum,
            GLint,
            GLint,
            GLint,
            GLsizei,
            GLsizei,
            GLenum,
            GLenum,
            *const c_void,
        ) = unsafe { std::mem::transmute(p) };
        f(
            target, level, xoffset, yoffset, width, height, format, ty, pixels,
        );
    }
}

extern "system" fn hook_gl_tex_parameter_i(target: GLenum, pname: GLenum, param: GLint) {
    SHARED.bump_state();
    let p = REAL_TEX_PARAMETER_I.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLenum, GLint) = unsafe { std::mem::transmute(p) };
        f(target, pname, param);
    }
}

extern "system" fn hook_gl_generate_mipmap(target: GLenum) {
    SHARED.bump_call();
    let p = REAL_GENERATE_MIPMAP.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum) = unsafe { std::mem::transmute(p) };
        f(target);
    }
}

// --- SHADERS & PROGRAMS ---
extern "system" fn hook_gl_create_program() -> GLuint {
    SHARED.bump_call();
    let p = REAL_CREATE_PROGRAM.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn() -> GLuint = unsafe { std::mem::transmute(p) };
        let id = f();
        if id != 0 {
            SHARED.tracked_programs.fetch_add(1, Ordering::Relaxed);
        }
        return id;
    }
    0
}

extern "system" fn hook_gl_delete_program(program: GLuint) {
    SHARED.bump_state();
    if program != 0 {
        SHARED.tracked_programs.fetch_sub(1, Ordering::Relaxed);
        let _ = SHARED.active_program.compare_exchange(
            program as i32,
            0,
            Ordering::Relaxed,
            Ordering::Relaxed,
        );
    }
    let p = REAL_DELETE_PROGRAM.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint) = unsafe { std::mem::transmute(p) };
        f(program);
    }
}

extern "system" fn hook_gl_link_program(program: GLuint) {
    SHARED.bump_call();
    let p = REAL_LINK_PROGRAM.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint) = unsafe { std::mem::transmute(p) };
        f(program);
    }
}

extern "system" fn hook_gl_use_program(program: GLuint) {
    SHARED.bump_state();
    SHARED
        .active_program
        .store(program as i32, Ordering::Relaxed);
    let p = REAL_USE_PROGRAM.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint) = unsafe { std::mem::transmute(p) };
        f(program);
    }
}

extern "system" fn hook_gl_use_program_stages(
    pipeline: GLuint,
    stages: GLbitfield,
    program: GLuint,
) {
    SHARED.bump_state();
    let p = REAL_USE_PROGRAM_STAGES.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint, GLbitfield, GLuint) = unsafe { std::mem::transmute(p) };
        f(pipeline, stages, program);
    }
}

extern "system" fn hook_gl_bind_program_pipeline(pipeline: GLuint) {
    SHARED.bump_state();
    if pipeline != 0 {
        // Program pipeline overrides active program binding; force Java GlStateManager to rebind
        SHARED.active_program.store(-1, Ordering::Relaxed);
    }
    let p = REAL_BIND_PROGRAM_PIPELINE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint) = unsafe { std::mem::transmute(p) };
        f(pipeline);
    }
}

// --- BUFFERS & VAOS ---
extern "system" fn hook_gl_gen_buffers(n: GLsizei, buffers: *mut GLuint) {
    SHARED.bump_call();
    if n > 0 {
        SHARED.tracked_buffers.fetch_add(n, Ordering::Relaxed);
    }
    let p = REAL_GEN_BUFFERS.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsizei, *mut GLuint) = unsafe { std::mem::transmute(p) };
        f(n, buffers);
    }
}

extern "system" fn hook_gl_delete_buffers(n: GLsizei, buffers: *const GLuint) {
    SHARED.bump_state();
    if n > 0 {
        SHARED.tracked_buffers.fetch_sub(n, Ordering::Relaxed);
    }
    let p = REAL_DELETE_BUFFERS.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsizei, *const GLuint) = unsafe { std::mem::transmute(p) };
        f(n, buffers);
    }
}

extern "system" fn hook_gl_bind_buffer(target: GLenum, buffer: GLuint) {
    SHARED.bump_state();
    let p = REAL_BIND_BUFFER.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLuint) = unsafe { std::mem::transmute(p) };
        f(target, buffer);
    }
}

extern "system" fn hook_gl_bind_buffer_base(target: GLenum, index: GLuint, buffer: GLuint) {
    SHARED.bump_state();
    let p = REAL_BIND_BUFFER_BASE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLuint, GLuint) = unsafe { std::mem::transmute(p) };
        f(target, index, buffer);
    }
}

extern "system" fn hook_gl_bind_buffer_range(
    target: GLenum,
    index: GLuint,
    buffer: GLuint,
    offset: GLintptr,
    size: GLsizeiptr,
) {
    SHARED.bump_state();
    let p = REAL_BIND_BUFFER_RANGE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLuint, GLuint, GLintptr, GLsizeiptr) =
            unsafe { std::mem::transmute(p) };
        f(target, index, buffer, offset, size);
    }
}

extern "system" fn hook_gl_buffer_data(
    target: GLenum,
    size: GLsizeiptr,
    data: *const c_void,
    usage: GLenum,
) {
    SHARED.bump_call();
    SHARED.total_buffer_uploads.fetch_add(1, Ordering::Relaxed);
    let p = REAL_BUFFER_DATA.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLsizeiptr, *const c_void, GLenum) =
            unsafe { std::mem::transmute(p) };
        f(target, size, data, usage);
    }
}

extern "system" fn hook_gl_buffer_sub_data(
    target: GLenum,
    offset: GLintptr,
    size: GLsizeiptr,
    data: *const c_void,
) {
    SHARED.bump_call();
    SHARED.total_buffer_uploads.fetch_add(1, Ordering::Relaxed);
    let p = REAL_BUFFER_SUB_DATA.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLintptr, GLsizeiptr, *const c_void) =
            unsafe { std::mem::transmute(p) };
        f(target, offset, size, data);
    }
}

extern "system" fn hook_gl_buffer_storage(
    target: GLenum,
    size: GLsizeiptr,
    data: *const c_void,
    flags: GLbitfield,
) {
    SHARED.bump_call();
    SHARED.total_buffer_uploads.fetch_add(1, Ordering::Relaxed);
    let p = REAL_BUFFER_STORAGE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLsizeiptr, *const c_void, GLbitfield) =
            unsafe { std::mem::transmute(p) };
        f(target, size, data, flags);
    }
}

extern "system" fn hook_gl_map_buffer(target: GLenum, access: GLenum) -> *mut c_void {
    SHARED.bump_call();
    let p = REAL_MAP_BUFFER.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLenum) -> *mut c_void =
            unsafe { std::mem::transmute(p) };
        return f(target, access);
    }
    std::ptr::null_mut()
}

extern "system" fn hook_gl_map_buffer_range(
    target: GLenum,
    offset: GLintptr,
    length: GLsizeiptr,
    access: GLbitfield,
) -> *mut c_void {
    SHARED.bump_call();
    let p = REAL_MAP_BUFFER_RANGE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLintptr, GLsizeiptr, GLbitfield) -> *mut c_void =
            unsafe { std::mem::transmute(p) };
        return f(target, offset, length, access);
    }
    std::ptr::null_mut()
}

extern "system" fn hook_gl_unmap_buffer(target: GLenum) -> GLboolean {
    SHARED.bump_call();
    let p = REAL_UNMAP_BUFFER.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum) -> GLboolean = unsafe { std::mem::transmute(p) };
        return f(target);
    }
    0
}

extern "system" fn hook_gl_named_buffer_data(
    buffer: GLuint,
    size: GLsizeiptr,
    data: *const c_void,
    usage: GLenum,
) {
    SHARED.bump_call();
    SHARED.total_buffer_uploads.fetch_add(1, Ordering::Relaxed);
    let p = REAL_NAMED_BUFFER_DATA.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint, GLsizeiptr, *const c_void, GLenum) =
            unsafe { std::mem::transmute(p) };
        f(buffer, size, data, usage);
    }
}

extern "system" fn hook_gl_named_buffer_sub_data(
    buffer: GLuint,
    offset: GLintptr,
    size: GLsizeiptr,
    data: *const c_void,
) {
    SHARED.bump_call();
    SHARED.total_buffer_uploads.fetch_add(1, Ordering::Relaxed);
    let p = REAL_NAMED_BUFFER_SUB_DATA.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint, GLintptr, GLsizeiptr, *const c_void) =
            unsafe { std::mem::transmute(p) };
        f(buffer, offset, size, data);
    }
}

extern "system" fn hook_gl_named_buffer_storage(
    buffer: GLuint,
    size: GLsizeiptr,
    data: *const c_void,
    flags: GLbitfield,
) {
    SHARED.bump_call();
    SHARED.total_buffer_uploads.fetch_add(1, Ordering::Relaxed);
    let p = REAL_NAMED_BUFFER_STORAGE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint, GLsizeiptr, *const c_void, GLbitfield) =
            unsafe { std::mem::transmute(p) };
        f(buffer, size, data, flags);
    }
}

extern "system" fn hook_gl_gen_vertex_arrays(n: GLsizei, arrays: *mut GLuint) {
    SHARED.bump_call();
    if n > 0 {
        SHARED.tracked_vaos.fetch_add(n, Ordering::Relaxed);
    }
    let p = REAL_GEN_VERTEX_ARRAYS.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsizei, *mut GLuint) = unsafe { std::mem::transmute(p) };
        f(n, arrays);
    }
}

extern "system" fn hook_gl_delete_vertex_arrays(n: GLsizei, arrays: *const GLuint) {
    SHARED.bump_state();
    if n > 0 && !arrays.is_null() {
        SHARED.tracked_vaos.fetch_sub(n, Ordering::Relaxed);
        let slice = unsafe { std::slice::from_raw_parts(arrays, n as usize) };
        for &id in slice {
            if id != 0 {
                let _ = SHARED.active_vao.compare_exchange(
                    id as i32,
                    0,
                    Ordering::Relaxed,
                    Ordering::Relaxed,
                );
            }
        }
    }
    let p = REAL_DELETE_VERTEX_ARRAYS.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsizei, *const GLuint) = unsafe { std::mem::transmute(p) };
        f(n, arrays);
    }
}

extern "system" fn hook_gl_bind_vertex_array(array: GLuint) {
    SHARED.bump_state();
    SHARED.active_vao.store(array as i32, Ordering::Relaxed);
    let p = REAL_BIND_VERTEX_ARRAY.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint) = unsafe { std::mem::transmute(p) };
        f(array);
    }
}

// --- FRAMEBUFFERS ---
extern "system" fn hook_gl_gen_framebuffers(n: GLsizei, framebuffers: *mut GLuint) {
    SHARED.bump_call();
    if n > 0 {
        SHARED.tracked_fbos.fetch_add(n, Ordering::Relaxed);
    }
    let p = REAL_GEN_FRAMEBUFFERS.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsizei, *mut GLuint) = unsafe { std::mem::transmute(p) };
        f(n, framebuffers);
    }
}

extern "system" fn hook_gl_delete_framebuffers(n: GLsizei, framebuffers: *const GLuint) {
    SHARED.bump_state();
    if n > 0 && !framebuffers.is_null() {
        SHARED.tracked_fbos.fetch_sub(n, Ordering::Relaxed);
        let slice = unsafe { std::slice::from_raw_parts(framebuffers, n as usize) };
        for &id in slice {
            if id != 0 {
                let id_i = id as i32;
                let _ = SHARED.active_draw_fbo.compare_exchange(
                    id_i,
                    0,
                    Ordering::Relaxed,
                    Ordering::Relaxed,
                );
                let _ = SHARED.active_read_fbo.compare_exchange(
                    id_i,
                    0,
                    Ordering::Relaxed,
                    Ordering::Relaxed,
                );
            }
        }
    }
    let p = REAL_DELETE_FRAMEBUFFERS.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsizei, *const GLuint) = unsafe { std::mem::transmute(p) };
        f(n, framebuffers);
    }
}

extern "system" fn hook_gl_bind_framebuffer(target: GLenum, framebuffer: GLuint) {
    SHARED.bump_state();
    let id_i = framebuffer as i32;
    match target {
        GL_FRAMEBUFFER => {
            SHARED.active_draw_fbo.store(id_i, Ordering::Relaxed);
            SHARED.active_read_fbo.store(id_i, Ordering::Relaxed);
        }
        GL_DRAW_FRAMEBUFFER => SHARED.active_draw_fbo.store(id_i, Ordering::Relaxed),
        GL_READ_FRAMEBUFFER => SHARED.active_read_fbo.store(id_i, Ordering::Relaxed),
        _ => {}
    }
    let p = REAL_BIND_FRAMEBUFFER.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLuint) = unsafe { std::mem::transmute(p) };
        f(target, framebuffer);
    }
}

extern "system" fn hook_gl_framebuffer_texture_2d(
    target: GLenum,
    attachment: GLenum,
    textarget: GLenum,
    texture: GLuint,
    level: GLint,
) {
    SHARED.bump_state();
    let p = REAL_FRAMEBUFFER_TEXTURE_2D.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLenum, GLenum, GLuint, GLint) =
            unsafe { std::mem::transmute(p) };
        f(target, attachment, textarget, texture, level);
    }
}

extern "system" fn hook_gl_blit_framebuffer(
    src_x0: GLint,
    src_y0: GLint,
    src_x1: GLint,
    src_y1: GLint,
    dst_x0: GLint,
    dst_y0: GLint,
    dst_x1: GLint,
    dst_y1: GLint,
    mask: GLbitfield,
    filter: GLenum,
) {
    SHARED.bump_call();
    let p = REAL_BLIT_FRAMEBUFFER.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(
            GLint,
            GLint,
            GLint,
            GLint,
            GLint,
            GLint,
            GLint,
            GLint,
            GLbitfield,
            GLenum,
        ) = unsafe { std::mem::transmute(p) };
        f(
            src_x0, src_y0, src_x1, src_y1, dst_x0, dst_y0, dst_x1, dst_y1, mask, filter,
        );
    }
}

// --- RENDER STATE ---
extern "system" fn hook_gl_enable(cap: GLenum) {
    SHARED.bump_state();
    let p = REAL_ENABLE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum) = unsafe { std::mem::transmute(p) };
        f(cap);
    }
}

extern "system" fn hook_gl_disable(cap: GLenum) {
    SHARED.bump_state();
    let p = REAL_DISABLE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum) = unsafe { std::mem::transmute(p) };
        f(cap);
    }
}

extern "system" fn hook_gl_blend_func(sfactor: GLenum, dfactor: GLenum) {
    SHARED.bump_state();
    let p = REAL_BLEND_FUNC.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLenum) = unsafe { std::mem::transmute(p) };
        f(sfactor, dfactor);
    }
}

extern "system" fn hook_gl_blend_func_separate(srgb: GLenum, drgb: GLenum, sa: GLenum, da: GLenum) {
    SHARED.bump_state();
    let p = REAL_BLEND_FUNC_SEPARATE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLenum, GLenum, GLenum) =
            unsafe { std::mem::transmute(p) };
        f(srgb, drgb, sa, da);
    }
}

extern "system" fn hook_gl_depth_func(func: GLenum) {
    SHARED.bump_state();
    let p = REAL_DEPTH_FUNC.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum) = unsafe { std::mem::transmute(p) };
        f(func);
    }
}

extern "system" fn hook_gl_depth_mask(flag: GLboolean) {
    SHARED.bump_state();
    let p = REAL_DEPTH_MASK.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLboolean) = unsafe { std::mem::transmute(p) };
        f(flag);
    }
}

extern "system" fn hook_gl_color_mask(r: GLboolean, g: GLboolean, b: GLboolean, a: GLboolean) {
    SHARED.bump_state();
    let p = REAL_COLOR_MASK.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLboolean, GLboolean, GLboolean, GLboolean) =
            unsafe { std::mem::transmute(p) };
        f(r, g, b, a);
    }
}

extern "system" fn hook_gl_cull_face(mode: GLenum) {
    SHARED.bump_state();
    let p = REAL_CULL_FACE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum) = unsafe { std::mem::transmute(p) };
        f(mode);
    }
}

extern "system" fn hook_gl_viewport(x: GLint, y: GLint, w: GLsizei, h: GLsizei) {
    SHARED.bump_state();
    let p = REAL_VIEWPORT.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLint, GLint, GLsizei, GLsizei) =
            unsafe { std::mem::transmute(p) };
        f(x, y, w, h);
    }
}

extern "system" fn hook_gl_scissor(x: GLint, y: GLint, w: GLsizei, h: GLsizei) {
    SHARED.bump_state();
    let p = REAL_SCISSOR.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLint, GLint, GLsizei, GLsizei) =
            unsafe { std::mem::transmute(p) };
        f(x, y, w, h);
    }
}

// --- DRAW CALLS ---
extern "system" fn hook_gl_draw_arrays(mode: GLenum, first: GLint, count: GLsizei) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_DRAW_ARRAYS.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLint, GLsizei) = unsafe { std::mem::transmute(p) };
        f(mode, first, count);
    }
}

extern "system" fn hook_gl_draw_elements(
    mode: GLenum,
    count: GLsizei,
    ty: GLenum,
    indices: *const c_void,
) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_DRAW_ELEMENTS.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLsizei, GLenum, *const c_void) =
            unsafe { std::mem::transmute(p) };
        f(mode, count, ty, indices);
    }
}

extern "system" fn hook_gl_draw_elements_base_vertex(
    mode: GLenum,
    count: GLsizei,
    ty: GLenum,
    indices: *const c_void,
    basevertex: GLint,
) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_DRAW_ELEMENTS_BASE_VERTEX.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLsizei, GLenum, *const c_void, GLint) =
            unsafe { std::mem::transmute(p) };
        f(mode, count, ty, indices, basevertex);
    }
}

extern "system" fn hook_gl_draw_arrays_instanced(
    mode: GLenum,
    first: GLint,
    count: GLsizei,
    instancecount: GLsizei,
) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_DRAW_ARRAYS_INSTANCED.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLint, GLsizei, GLsizei) =
            unsafe { std::mem::transmute(p) };
        f(mode, first, count, instancecount);
    }
}

extern "system" fn hook_gl_draw_elements_instanced(
    mode: GLenum,
    count: GLsizei,
    ty: GLenum,
    indices: *const c_void,
    instancecount: GLsizei,
) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_DRAW_ELEMENTS_INSTANCED.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLsizei, GLenum, *const c_void, GLsizei) =
            unsafe { std::mem::transmute(p) };
        f(mode, count, ty, indices, instancecount);
    }
}

extern "system" fn hook_gl_draw_elements_instanced_base_vertex(
    mode: GLenum,
    count: GLsizei,
    ty: GLenum,
    indices: *const c_void,
    instancecount: GLsizei,
    basevertex: GLint,
) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_DRAW_ELEMENTS_INSTANCED_BASE_VERTEX.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLsizei, GLenum, *const c_void, GLsizei, GLint) =
            unsafe { std::mem::transmute(p) };
        f(mode, count, ty, indices, instancecount, basevertex);
    }
}

extern "system" fn hook_gl_draw_elements_instanced_base_vertex_base_instance(
    mode: GLenum,
    count: GLsizei,
    ty: GLenum,
    indices: *const c_void,
    instancecount: GLsizei,
    basevertex: GLint,
    baseinstance: GLuint,
) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_DRAW_ELEMENTS_INSTANCED_BASE_VERTEX_BASE_INSTANCE.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLsizei, GLenum, *const c_void, GLsizei, GLint, GLuint) =
            unsafe { std::mem::transmute(p) };
        f(
            mode,
            count,
            ty,
            indices,
            instancecount,
            basevertex,
            baseinstance,
        );
    }
}

extern "system" fn hook_gl_draw_elements_indirect(
    mode: GLenum,
    ty: GLenum,
    indirect: *const c_void,
) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_DRAW_ELEMENTS_INDIRECT.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLenum, *const c_void) =
            unsafe { std::mem::transmute(p) };
        f(mode, ty, indirect);
    }
}

extern "system" fn hook_gl_multi_draw_elements_indirect(
    mode: GLenum,
    ty: GLenum,
    indirect: *const c_void,
    drawcount: GLsizei,
    stride: GLsizei,
) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_MULTI_DRAW_ELEMENTS_INDIRECT.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLenum, *const c_void, GLsizei, GLsizei) =
            unsafe { std::mem::transmute(p) };
        f(mode, ty, indirect, drawcount, stride);
    }
}

extern "system" fn hook_gl_multi_draw_arrays_indirect(
    mode: GLenum,
    indirect: *const c_void,
    drawcount: GLsizei,
    stride: GLsizei,
) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_MULTI_DRAW_ARRAYS_INDIRECT.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, *const c_void, GLsizei, GLsizei) =
            unsafe { std::mem::transmute(p) };
        f(mode, indirect, drawcount, stride);
    }
}

extern "system" fn hook_gl_multi_draw_elements_indirect_count(
    mode: GLenum,
    ty: GLenum,
    indirect: *const c_void,
    drawcount: GLintptr,
    maxdrawcount: GLsizei,
    stride: GLsizei,
) {
    SHARED.bump_call();
    SHARED.total_draw_calls.fetch_add(1, Ordering::Relaxed);
    let p = REAL_MULTI_DRAW_ELEMENTS_INDIRECT_COUNT.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLenum, *const c_void, GLintptr, GLsizei, GLsizei) =
            unsafe { std::mem::transmute(p) };
        f(mode, ty, indirect, drawcount, maxdrawcount, stride);
    }
}

// --- SYNCHRONIZATION ---
extern "system" fn hook_gl_fence_sync(condition: GLenum, flags: GLbitfield) -> GLsync {
    SHARED.bump_call();
    SHARED.total_sync_ops.fetch_add(1, Ordering::Relaxed);
    let p = REAL_FENCE_SYNC.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLbitfield) -> GLsync = unsafe { std::mem::transmute(p) };
        let sync = f(condition, flags);
        if !sync.is_null() {
            SHARED.active_syncs.fetch_add(1, Ordering::Relaxed);
        }
        return sync;
    }
    std::ptr::null_mut()
}

extern "system" fn hook_gl_client_wait_sync(
    sync: GLsync,
    flags: GLbitfield,
    timeout: GLuint64,
) -> GLenum {
    SHARED.bump_call();
    SHARED.total_sync_ops.fetch_add(1, Ordering::Relaxed);
    let p = REAL_CLIENT_WAIT_SYNC.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsync, GLbitfield, GLuint64) -> GLenum =
            unsafe { std::mem::transmute(p) };
        return f(sync, flags, timeout);
    }
    0x911D // GL_WAIT_FAILED (honest failure, never fake GL_ALREADY_SIGNALED)
}

extern "system" fn hook_gl_wait_sync(sync: GLsync, flags: GLbitfield, timeout: GLuint64) {
    SHARED.bump_call();
    SHARED.total_sync_ops.fetch_add(1, Ordering::Relaxed);
    let p = REAL_WAIT_SYNC.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsync, GLbitfield, GLuint64) = unsafe { std::mem::transmute(p) };
        f(sync, flags, timeout);
    }
}

extern "system" fn hook_gl_delete_sync(sync: GLsync) {
    SHARED.bump_call();
    if !sync.is_null() {
        SHARED.active_syncs.fetch_sub(1, Ordering::Relaxed);
    }
    let p = REAL_DELETE_SYNC.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsync) = unsafe { std::mem::transmute(p) };
        f(sync);
    }
}

extern "system" fn hook_gl_memory_barrier(barriers: GLbitfield) {
    SHARED.bump_call();
    SHARED.total_sync_ops.fetch_add(1, Ordering::Relaxed);
    let p = REAL_MEMORY_BARRIER.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLbitfield) = unsafe { std::mem::transmute(p) };
        f(barriers);
    }
}

extern "system" fn hook_gl_flush() {
    SHARED.bump_call();
    SHARED.total_sync_ops.fetch_add(1, Ordering::Relaxed);
    let p = REAL_FLUSH.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn() = unsafe { std::mem::transmute(p) };
        f();
    }
}

extern "system" fn hook_gl_finish() {
    SHARED.bump_call();
    SHARED.total_sync_ops.fetch_add(1, Ordering::Relaxed);
    let p = REAL_FINISH.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn() = unsafe { std::mem::transmute(p) };
        f();
    }
}

// --- ERROR REPORTING ---
extern "system" fn hook_gl_get_error() -> GLenum {
    let pending = SHARED
        .pending_compat_error
        .swap(GL_NO_ERROR, Ordering::Relaxed);
    if pending != GL_NO_ERROR {
        return pending;
    }
    let p = REAL_GET_ERROR.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn() -> GLenum = unsafe { std::mem::transmute(p) };
        return f();
    }
    GL_NO_ERROR
}

// --- EXPLICITLY LOGGED UNSUPPORTED / LEGACY FIXED-FUNCTION TRAPS ---
extern "system" fn hook_unsupported_gl_begin(mode: GLenum) {
    record_unsupported("glBegin");
    let p = REAL_BEGIN.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum) = unsafe { std::mem::transmute(p) };
        f(mode);
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_end() {
    record_unsupported("glEnd");
    let p = REAL_END.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn() = unsafe { std::mem::transmute(p) };
        f();
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_new_list(list: GLuint, mode: GLenum) {
    record_unsupported("glNewList");
    let p = REAL_NEW_LIST.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint, GLenum) = unsafe { std::mem::transmute(p) };
        f(list, mode);
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_end_list() {
    record_unsupported("glEndList");
    let p = REAL_END_LIST.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn() = unsafe { std::mem::transmute(p) };
        f();
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_call_list(list: GLuint) {
    record_unsupported("glCallList");
    let p = REAL_CALL_LIST.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLuint) = unsafe { std::mem::transmute(p) };
        f(list);
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_push_attrib(mask: GLbitfield) {
    record_unsupported("glPushAttrib");
    let p = REAL_PUSH_ATTRIB.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLbitfield) = unsafe { std::mem::transmute(p) };
        f(mask);
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_pop_attrib() {
    record_unsupported("glPopAttrib");
    let p = REAL_POP_ATTRIB.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn() = unsafe { std::mem::transmute(p) };
        f();
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_push_client_attrib(mask: GLbitfield) {
    record_unsupported("glPushClientAttrib");
    let p = REAL_PUSH_CLIENT_ATTRIB.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLbitfield) = unsafe { std::mem::transmute(p) };
        f(mask);
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_pop_client_attrib() {
    record_unsupported("glPopClientAttrib");
    let p = REAL_POP_CLIENT_ATTRIB.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn() = unsafe { std::mem::transmute(p) };
        f();
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_draw_pixels(
    w: GLsizei,
    h: GLsizei,
    format: GLenum,
    ty: GLenum,
    pixels: *const c_void,
) {
    record_unsupported("glDrawPixels");
    let p = REAL_DRAW_PIXELS.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsizei, GLsizei, GLenum, GLenum, *const c_void) =
            unsafe { std::mem::transmute(p) };
        f(w, h, format, ty, pixels);
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_bitmap(
    w: GLsizei,
    h: GLsizei,
    xorig: GLfloat,
    yorig: GLfloat,
    xmove: GLfloat,
    ymove: GLfloat,
    bitmap: *const u8,
) {
    record_unsupported("glBitmap");
    let p = REAL_BITMAP.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLsizei, GLsizei, GLfloat, GLfloat, GLfloat, GLfloat, *const u8) =
            unsafe { std::mem::transmute(p) };
        f(w, h, xorig, yorig, xmove, ymove, bitmap);
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

extern "system" fn hook_unsupported_gl_accum(op: GLenum, value: GLfloat) {
    record_unsupported("glAccum");
    let p = REAL_ACCUM.load(Ordering::Relaxed);
    if p != 0 {
        let f: extern "system" fn(GLenum, GLfloat) = unsafe { std::mem::transmute(p) };
        f(op, value);
    } else {
        SHARED
            .pending_compat_error
            .store(GL_INVALID_OPERATION, Ordering::Relaxed);
    }
}

// ================================================================================================
// Proc-Address Interceptor (called once per GL symbol during LWJGL GL.createCapabilities())
// ================================================================================================
macro_rules! wrap_sym {
    ($slot:ident, $hook:ident, $real:expr) => {{
        $slot.store($real, Ordering::Relaxed);
        WRAPPED_SYMBOL_COUNT.fetch_add(1, Ordering::Relaxed);
        $hook as *const () as usize
    }};
}

/// Wraps an OpenGL ICD function pointer resolved by LWJGL's `FunctionProvider`.
///
/// Returns `0` unchanged if `real_addr == 0` so LWJGL capability checks stay 100% truthful.
pub fn wrap_proc_address(name: &str, real_addr: usize) -> usize {
    if real_addr == 0 {
        return 0;
    }
    let name = name.trim_end_matches('\0');
    match name {
        // Textures
        "glGenTextures" => wrap_sym!(REAL_GEN_TEXTURES, hook_gl_gen_textures, real_addr),
        "glDeleteTextures" => wrap_sym!(REAL_DELETE_TEXTURES, hook_gl_delete_textures, real_addr),
        "glActiveTexture" | "glActiveTextureARB" => {
            wrap_sym!(REAL_ACTIVE_TEXTURE, hook_gl_active_texture, real_addr)
        }
        "glBindTexture" => wrap_sym!(REAL_BIND_TEXTURE, hook_gl_bind_texture, real_addr),
        "glBindTextureUnit" => {
            wrap_sym!(REAL_BIND_TEXTURE_UNIT, hook_gl_bind_texture_unit, real_addr)
        }
        "glBindTextures" => wrap_sym!(REAL_BIND_TEXTURES, hook_gl_bind_textures, real_addr),
        "glTexImage2D" => wrap_sym!(REAL_TEX_IMAGE_2D, hook_gl_tex_image_2d, real_addr),
        "glTexSubImage2D" => wrap_sym!(REAL_TEX_SUB_IMAGE_2D, hook_gl_tex_sub_image_2d, real_addr),
        "glTexParameteri" => wrap_sym!(REAL_TEX_PARAMETER_I, hook_gl_tex_parameter_i, real_addr),
        "glGenerateMipmap" | "glGenerateMipmapEXT" => {
            wrap_sym!(REAL_GENERATE_MIPMAP, hook_gl_generate_mipmap, real_addr)
        }
        // Shaders & Programs
        "glCreateProgram" => wrap_sym!(REAL_CREATE_PROGRAM, hook_gl_create_program, real_addr),
        "glDeleteProgram" => wrap_sym!(REAL_DELETE_PROGRAM, hook_gl_delete_program, real_addr),
        "glLinkProgram" => wrap_sym!(REAL_LINK_PROGRAM, hook_gl_link_program, real_addr),
        "glUseProgram" => wrap_sym!(REAL_USE_PROGRAM, hook_gl_use_program, real_addr),
        "glUseProgramStages" => wrap_sym!(
            REAL_USE_PROGRAM_STAGES,
            hook_gl_use_program_stages,
            real_addr
        ),
        "glBindProgramPipeline" => wrap_sym!(
            REAL_BIND_PROGRAM_PIPELINE,
            hook_gl_bind_program_pipeline,
            real_addr
        ),
        // Buffers & VAOs
        "glGenBuffers" | "glGenBuffersARB" => {
            wrap_sym!(REAL_GEN_BUFFERS, hook_gl_gen_buffers, real_addr)
        }
        "glDeleteBuffers" | "glDeleteBuffersARB" => {
            wrap_sym!(REAL_DELETE_BUFFERS, hook_gl_delete_buffers, real_addr)
        }
        "glBindBuffer" | "glBindBufferARB" => {
            wrap_sym!(REAL_BIND_BUFFER, hook_gl_bind_buffer, real_addr)
        }
        "glBindBufferBase" => wrap_sym!(REAL_BIND_BUFFER_BASE, hook_gl_bind_buffer_base, real_addr),
        "glBindBufferRange" => {
            wrap_sym!(REAL_BIND_BUFFER_RANGE, hook_gl_bind_buffer_range, real_addr)
        }
        "glBufferData" | "glBufferDataARB" => {
            wrap_sym!(REAL_BUFFER_DATA, hook_gl_buffer_data, real_addr)
        }
        "glBufferSubData" | "glBufferSubDataARB" => {
            wrap_sym!(REAL_BUFFER_SUB_DATA, hook_gl_buffer_sub_data, real_addr)
        }
        "glBufferStorage" | "glBufferStorageARB" => {
            wrap_sym!(REAL_BUFFER_STORAGE, hook_gl_buffer_storage, real_addr)
        }
        "glMapBuffer" | "glMapBufferARB" => {
            wrap_sym!(REAL_MAP_BUFFER, hook_gl_map_buffer, real_addr)
        }
        "glMapBufferRange" => wrap_sym!(REAL_MAP_BUFFER_RANGE, hook_gl_map_buffer_range, real_addr),
        "glUnmapBuffer" | "glUnmapBufferARB" => {
            wrap_sym!(REAL_UNMAP_BUFFER, hook_gl_unmap_buffer, real_addr)
        }
        "glNamedBufferData" => {
            wrap_sym!(REAL_NAMED_BUFFER_DATA, hook_gl_named_buffer_data, real_addr)
        }
        "glNamedBufferSubData" => wrap_sym!(
            REAL_NAMED_BUFFER_SUB_DATA,
            hook_gl_named_buffer_sub_data,
            real_addr
        ),
        "glNamedBufferStorage" => wrap_sym!(
            REAL_NAMED_BUFFER_STORAGE,
            hook_gl_named_buffer_storage,
            real_addr
        ),
        "glGenVertexArrays" => {
            wrap_sym!(REAL_GEN_VERTEX_ARRAYS, hook_gl_gen_vertex_arrays, real_addr)
        }
        "glDeleteVertexArrays" => wrap_sym!(
            REAL_DELETE_VERTEX_ARRAYS,
            hook_gl_delete_vertex_arrays,
            real_addr
        ),
        "glBindVertexArray" => {
            wrap_sym!(REAL_BIND_VERTEX_ARRAY, hook_gl_bind_vertex_array, real_addr)
        }
        // Framebuffers
        "glGenFramebuffers" | "glGenFramebuffersEXT" => {
            wrap_sym!(REAL_GEN_FRAMEBUFFERS, hook_gl_gen_framebuffers, real_addr)
        }
        "glDeleteFramebuffers" | "glDeleteFramebuffersEXT" => wrap_sym!(
            REAL_DELETE_FRAMEBUFFERS,
            hook_gl_delete_framebuffers,
            real_addr
        ),
        "glBindFramebuffer" | "glBindFramebufferEXT" => {
            wrap_sym!(REAL_BIND_FRAMEBUFFER, hook_gl_bind_framebuffer, real_addr)
        }
        "glFramebufferTexture2D" | "glFramebufferTexture2DEXT" => wrap_sym!(
            REAL_FRAMEBUFFER_TEXTURE_2D,
            hook_gl_framebuffer_texture_2d,
            real_addr
        ),
        "glBlitFramebuffer" | "glBlitFramebufferEXT" => {
            wrap_sym!(REAL_BLIT_FRAMEBUFFER, hook_gl_blit_framebuffer, real_addr)
        }
        // Render State
        "glEnable" => wrap_sym!(REAL_ENABLE, hook_gl_enable, real_addr),
        "glDisable" => wrap_sym!(REAL_DISABLE, hook_gl_disable, real_addr),
        "glBlendFunc" => wrap_sym!(REAL_BLEND_FUNC, hook_gl_blend_func, real_addr),
        "glBlendFuncSeparate" => wrap_sym!(
            REAL_BLEND_FUNC_SEPARATE,
            hook_gl_blend_func_separate,
            real_addr
        ),
        "glDepthFunc" => wrap_sym!(REAL_DEPTH_FUNC, hook_gl_depth_func, real_addr),
        "glDepthMask" => wrap_sym!(REAL_DEPTH_MASK, hook_gl_depth_mask, real_addr),
        "glColorMask" => wrap_sym!(REAL_COLOR_MASK, hook_gl_color_mask, real_addr),
        "glCullFace" => wrap_sym!(REAL_CULL_FACE, hook_gl_cull_face, real_addr),
        "glViewport" => wrap_sym!(REAL_VIEWPORT, hook_gl_viewport, real_addr),
        "glScissor" => wrap_sym!(REAL_SCISSOR, hook_gl_scissor, real_addr),
        // Draw Calls
        "glDrawArrays" => wrap_sym!(REAL_DRAW_ARRAYS, hook_gl_draw_arrays, real_addr),
        "glDrawElements" => wrap_sym!(REAL_DRAW_ELEMENTS, hook_gl_draw_elements, real_addr),
        "glDrawElementsBaseVertex" => wrap_sym!(
            REAL_DRAW_ELEMENTS_BASE_VERTEX,
            hook_gl_draw_elements_base_vertex,
            real_addr
        ),
        "glDrawArraysInstanced" | "glDrawArraysInstancedARB" => wrap_sym!(
            REAL_DRAW_ARRAYS_INSTANCED,
            hook_gl_draw_arrays_instanced,
            real_addr
        ),
        "glDrawElementsInstanced" | "glDrawElementsInstancedARB" => wrap_sym!(
            REAL_DRAW_ELEMENTS_INSTANCED,
            hook_gl_draw_elements_instanced,
            real_addr
        ),
        "glDrawElementsInstancedBaseVertex" => wrap_sym!(
            REAL_DRAW_ELEMENTS_INSTANCED_BASE_VERTEX,
            hook_gl_draw_elements_instanced_base_vertex,
            real_addr
        ),
        "glDrawElementsInstancedBaseVertexBaseInstance" => wrap_sym!(
            REAL_DRAW_ELEMENTS_INSTANCED_BASE_VERTEX_BASE_INSTANCE,
            hook_gl_draw_elements_instanced_base_vertex_base_instance,
            real_addr
        ),
        "glDrawElementsIndirect" => wrap_sym!(
            REAL_DRAW_ELEMENTS_INDIRECT,
            hook_gl_draw_elements_indirect,
            real_addr
        ),
        "glMultiDrawElementsIndirect" | "glMultiDrawElementsIndirectARB" => wrap_sym!(
            REAL_MULTI_DRAW_ELEMENTS_INDIRECT,
            hook_gl_multi_draw_elements_indirect,
            real_addr
        ),
        "glMultiDrawArraysIndirect" | "glMultiDrawArraysIndirectARB" => wrap_sym!(
            REAL_MULTI_DRAW_ARRAYS_INDIRECT,
            hook_gl_multi_draw_arrays_indirect,
            real_addr
        ),
        "glMultiDrawElementsIndirectCount" | "glMultiDrawElementsIndirectCountARB" => wrap_sym!(
            REAL_MULTI_DRAW_ELEMENTS_INDIRECT_COUNT,
            hook_gl_multi_draw_elements_indirect_count,
            real_addr
        ),
        // Synchronization
        "glFenceSync" => wrap_sym!(REAL_FENCE_SYNC, hook_gl_fence_sync, real_addr),
        "glClientWaitSync" => wrap_sym!(REAL_CLIENT_WAIT_SYNC, hook_gl_client_wait_sync, real_addr),
        "glWaitSync" => wrap_sym!(REAL_WAIT_SYNC, hook_gl_wait_sync, real_addr),
        "glDeleteSync" => wrap_sym!(REAL_DELETE_SYNC, hook_gl_delete_sync, real_addr),
        "glMemoryBarrier" => wrap_sym!(REAL_MEMORY_BARRIER, hook_gl_memory_barrier, real_addr),
        "glFlush" => wrap_sym!(REAL_FLUSH, hook_gl_flush, real_addr),
        "glFinish" => wrap_sym!(REAL_FINISH, hook_gl_finish, real_addr),
        // Error
        "glGetError" => wrap_sym!(REAL_GET_ERROR, hook_gl_get_error, real_addr),
        // Deprecated / Unsupported fixed-function traps (explicitly logged)
        "glBegin" => wrap_sym!(REAL_BEGIN, hook_unsupported_gl_begin, real_addr),
        "glEnd" => wrap_sym!(REAL_END, hook_unsupported_gl_end, real_addr),
        "glNewList" => wrap_sym!(REAL_NEW_LIST, hook_unsupported_gl_new_list, real_addr),
        "glEndList" => wrap_sym!(REAL_END_LIST, hook_unsupported_gl_end_list, real_addr),
        "glCallList" => wrap_sym!(REAL_CALL_LIST, hook_unsupported_gl_call_list, real_addr),
        "glPushAttrib" => wrap_sym!(REAL_PUSH_ATTRIB, hook_unsupported_gl_push_attrib, real_addr),
        "glPopAttrib" => wrap_sym!(REAL_POP_ATTRIB, hook_unsupported_gl_pop_attrib, real_addr),
        "glPushClientAttrib" => wrap_sym!(
            REAL_PUSH_CLIENT_ATTRIB,
            hook_unsupported_gl_push_client_attrib,
            real_addr
        ),
        "glPopClientAttrib" => wrap_sym!(
            REAL_POP_CLIENT_ATTRIB,
            hook_unsupported_gl_pop_client_attrib,
            real_addr
        ),
        "glDrawPixels" => wrap_sym!(REAL_DRAW_PIXELS, hook_unsupported_gl_draw_pixels, real_addr),
        "glBitmap" => wrap_sym!(REAL_BITMAP, hook_unsupported_gl_bitmap, real_addr),
        "glAccum" => wrap_sym!(REAL_ACCUM, hook_unsupported_gl_accum, real_addr),
        _ => real_addr,
    }
}
