// RustRender Fast-ALU Sky Dome Shader (Vulkan SPIR-V 1.0)
// Eliminates expensive pow() transcendental instructions for mobile Adreno/Mali & iGPU fragment speed.

struct FrameUniforms {
    view_proj: mat4x4<f32>,
    sky_view_proj: mat4x4<f32>,
    sun_view_proj: mat4x4<f32>,
    camera_pos: vec4<f32>,
    fog_color: vec4<f32>,
    fog_params: vec4<f32>,
    sun_dir: vec4<f32>,
    sky_zenith_color: vec4<f32>,
    sky_horizon_color: vec4<f32>,
    shader_flags: vec4<f32>,
    shader_tuning: vec4<f32>,
};

@group(0) @binding(0) var<uniform> frame: FrameUniforms;

struct VertexInput {
    @location(0) position: vec3<f32>,
    @location(1) color_rgba: u32,
};

struct VertexOutput {
    @builtin(position) clip_pos: vec4<f32>,
    @location(0) dir: vec3<f32>,
    @location(1) tint: vec4<f32>,
};

fn unpack_rgba8(c: u32) -> vec4<f32> {
    return vec4<f32>(
        f32(c & 0xFFu) * (1.0 / 255.0),
        f32((c >> 8u) & 0xFFu) * (1.0 / 255.0),
        f32((c >> 16u) & 0xFFu) * (1.0 / 255.0),
        f32((c >> 24u) & 0xFFu) * (1.0 / 255.0),
    );
}

@vertex
fn vs_main(in: VertexInput) -> VertexOutput {
    let pos = frame.sky_view_proj * vec4<f32>(in.position, 1.0);
    var out: VertexOutput;
    out.clip_pos = vec4<f32>(pos.xy, pos.w * 0.99999, pos.w);
    out.dir = normalize(in.position);
    out.tint = unpack_rgba8(in.color_rgba);
    return out;
}

@fragment
fn fs_main(in: VertexOutput) -> @location(0) vec4<f32> {
    let dir = normalize(in.dir);
    // sqrt(y) closely matches pow(y, 0.45) at ~6x lower ALU cost on mobile GPUs
    let horizon_mix = sqrt(max(dir.y, 0.0));
    var sky = mix(frame.sky_horizon_color.rgb, frame.sky_zenith_color.rgb, horizon_mix);

    // Fast 6-multiply sun disc glow (s^64) instead of expensive transcendental pow()
    let s1 = max(dot(dir, frame.sun_dir.xyz), 0.0);
    let s2 = s1 * s1;
    let s4 = s2 * s2;
    let s8 = s4 * s4;
    let s16 = s8 * s8;
    let s32 = s16 * s16;
    let sun_glow = (s32 * s32) * 0.85 * frame.fog_params.w;
    sky = sky + vec3<f32>(1.0, 0.94, 0.8) * sun_glow;

    if dir.y < 0.0 {
        let void_mix = min(-dir.y * 3.0, 1.0);
        sky = mix(frame.sky_horizon_color.rgb, frame.fog_color.rgb * 0.45, void_mix);
    }

    return vec4<f32>(sky * in.tint.rgb, in.tint.a);
}
