// RustRender Particle Shader (Vulkan SPIR-V 1.0)
// Lightweight batched billboard quads with lightmap & alpha blending.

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
@group(0) @binding(1) var particle_atlas: texture_2d<f32>;
@group(0) @binding(2) var particle_sampler: sampler;
@group(0) @binding(3) var lightmap_tex: texture_2d<f32>;
@group(0) @binding(4) var lightmap_sampler: sampler;

struct VertexInput {
    @location(0) position: vec3<f32>,
    @location(1) uv: vec2<f32>,
    @location(2) color_rgba: u32,
    @location(3) light_packed: u32,
};

struct VertexOutput {
    @builtin(position) clip_pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
    @location(1) color: vec4<f32>,
    @location(2) light_uv: vec2<f32>,
    @location(3) fog_factor: f32,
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
    let dist = length(in.position);
    let fog_start = frame.fog_params.x;
    let fog_end = max(frame.fog_params.y, fog_start + 0.001);
    let fog_factor = clamp((dist - fog_start) / (fog_end - fog_start), 0.0, 1.0);

    let block_light = (f32(in.light_packed & 0xFFu) / 255.0) * 0.9375 + 0.03125;
    let sky_light = (f32((in.light_packed >> 8u) & 0xFFu) / 255.0) * 0.9375 + 0.03125;

    var out: VertexOutput;
    out.clip_pos = frame.view_proj * vec4<f32>(in.position, 1.0);
    out.uv = in.uv;
    out.color = unpack_rgba8(in.color_rgba);
    out.light_uv = vec2<f32>(block_light, sky_light);
    out.fog_factor = fog_factor;
    return out;
}

@fragment
fn fs_main(in: VertexOutput) -> @location(0) vec4<f32> {
    let tex_color = textureSample(particle_atlas, particle_sampler, in.uv);
    let alpha = tex_color.a * in.color.a;
    if alpha < 0.004 {
        discard;
    }
    let light = textureSample(lightmap_tex, lightmap_sampler, in.light_uv).rgb;
    let rgb = mix(tex_color.rgb * in.color.rgb * light, frame.fog_color.rgb, in.fog_factor);
    return vec4<f32>(rgb, alpha);
}
