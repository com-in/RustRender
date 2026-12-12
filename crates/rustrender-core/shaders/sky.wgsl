// RustRender Sky Dome / Horizon Shader (Vulkan SPIR-V 1.0)
// Drawn at depth = 1.0 (or before terrain with depth write off) for zero overdraw on TBDR GPUs.

struct FrameUniforms {
    view_proj: mat4x4<f32>,
    sky_view_proj: mat4x4<f32>,
    camera_pos: vec4<f32>,
    fog_color: vec4<f32>,
    fog_params: vec4<f32>,
    sun_dir: vec4<f32>,
    sky_zenith_color: vec4<f32>,
    sky_horizon_color: vec4<f32>,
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
        f32(c & 0xFFu) / 255.0,
        f32((c >> 8u) & 0xFFu) / 255.0,
        f32((c >> 16u) & 0xFFu) / 255.0,
        f32((c >> 24u) & 0xFFu) / 255.0,
    );
}

@vertex
fn vs_main(in: VertexInput) -> VertexOutput {
    let pos = frame.sky_view_proj * vec4<f32>(in.position, 1.0);
    var out: VertexOutput;
    // Place on far plane so early-Z rejects sky pixels behind terrain when drawn after opaque chunks.
    out.clip_pos = vec4<f32>(pos.xy, pos.w * 0.99999, pos.w);
    out.dir = normalize(in.position);
    out.tint = unpack_rgba8(in.color_rgba);
    return out;
}

@fragment
fn fs_main(in: VertexOutput) -> @location(0) vec4<f32> {
    let dir = normalize(in.dir);
    let h = clamp(dir.y * 0.5 + 0.5, 0.0, 1.0);
    let horizon_mix = pow(clamp(dir.y, 0.0, 1.0), 0.45);
    var sky = mix(frame.sky_horizon_color.rgb, frame.sky_zenith_color.rgb, horizon_mix);

    // Subtle sun disc glow
    let sun_dot = max(dot(dir, normalize(frame.sun_dir.xyz)), 0.0);
    let sun_glow = pow(sun_dot, 96.0) * 0.85 * frame.fog_params.w;
    sky = sky + vec3<f32>(1.0, 0.94, 0.8) * sun_glow;

    // Below horizon blends softly to fog color
    if dir.y < 0.0 {
        let void_mix = clamp(-dir.y * 3.0, 0.0, 1.0);
        sky = mix(frame.sky_horizon_color.rgb, frame.fog_color.rgb * 0.45, void_mix);
    }

    return vec4<f32>(sky * in.tint.rgb, in.tint.a);
}
