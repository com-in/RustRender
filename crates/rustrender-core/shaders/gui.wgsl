// RustRender 2D GUI / HUD / Font Shader (Vulkan SPIR-V 1.0)
// Supports solid colored quads, textured UI widgets, alpha-mask font glyphs, and Android pre-rotation.

struct GuiPushConstants {
    // xy = 2.0 / screen_width, 2.0 / screen_height
    // zw = pre-rotation (cos_theta, sin_theta) for Android SurfaceFlinger zero-copy transform
    inv_screen_and_rot: vec4<f32>,
};

@group(0) @binding(0) var gui_tex: texture_2d<f32>;
@group(0) @binding(1) var gui_sampler: sampler;

var<push_constant> push: GuiPushConstants;

struct VertexInput {
    @location(0) position: vec2<f32>,
    @location(1) uv: vec2<f32>,
    @location(2) color_rgba: u32,
    @location(3) mode_flags: u32,
};

struct VertexOutput {
    @builtin(position) clip_pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
    @location(1) color: vec4<f32>,
    @location(2) @interpolate(flat) mode: u32,
};

fn unpack_rgba8(c: u32) -> vec4<f32> {
    return vec4<f32>(
        f32(c & 0xFFu) / 255.0,
        f32((c >> 8u) & 0xFFu) / 255.0,
        f32((c >> 16u) & 0xFFu) / 255.0,
        f32((c >> 24u) & 0xFFu) / 255.0,
    );
}

@vertex
fn vs_main(in: VertexInput) -> VertexOutput {
    // Convert screen coordinates (origin top-left) to WGSL NDC (-1..1, y up).
    // Naga's ADJUST_COORDINATE_SPACE flips Y to Vulkan clip space automatically.
    let ndc_x = in.position.x * push.inv_screen_and_rot.x - 1.0;
    let ndc_y = 1.0 - in.position.y * push.inv_screen_and_rot.y;

    // Apply Android swapchain pre-rotation in NDC space
    let c = push.inv_screen_and_rot.z;
    let s = push.inv_screen_and_rot.w;
    let rot_x = ndc_x * c - ndc_y * s;
    let rot_y = ndc_x * s + ndc_y * c;

    var out: VertexOutput;
    out.clip_pos = vec4<f32>(rot_x, rot_y, 0.0, 1.0);
    out.uv = in.uv;
    out.color = unpack_rgba8(in.color_rgba);
    out.mode = in.mode_flags;
    return out;
}

@fragment
fn fs_main(in: VertexOutput) -> @location(0) vec4<f32> {
    if in.mode == 0u {
        // Solid untextured quad (HUD bars, chat background, tooltip box)
        return in.color;
    }
    let tex = textureSample(gui_tex, gui_sampler, in.uv);
    if in.mode == 2u {
        // Font glyph alpha mask
        let alpha = tex.a * in.color.a;
        if alpha < 0.01 {
            discard;
        }
        return vec4<f32>(in.color.rgb, alpha);
    }
    // Standard textured GUI widget
    let out_col = tex * in.color;
    if out_col.a < 0.004 {
        discard;
    }
    return out_col;
}
