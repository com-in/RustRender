// RustRender v0.4 Native Shadow Depth Shader (Vulkan SPIR-V 1.0)
// Renders chunk geometry into the directional sun shadow map using the exact same
// 12-byte packed ChunkVertex + SSBO ChunkInstanceBuffer + Multi-Draw Indirect!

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
    // x = shaders_enabled (0/1), y = shadow_strength (0..1), z = water_wave_amp, w = foliage_wave_amp
    shader_flags: vec4<f32>,
    // x = shadow_texel_size (1/res), y = exposure, z = saturation, w = aces_tonemap (0/1)
    shader_tuning: vec4<f32>,
};

struct ChunkInstanceBuffer {
    origins: array<vec4<f32>>,
};

@group(0) @binding(0) var<uniform> frame: FrameUniforms;
@group(0) @binding(1) var block_atlas: texture_2d<f32>;
@group(0) @binding(2) var block_sampler: sampler;
@group(0) @binding(3) var lightmap_tex: texture_2d<f32>;
@group(0) @binding(4) var lightmap_sampler: sampler;
@group(0) @binding(5) var<storage, read> chunk_instances: ChunkInstanceBuffer;

struct VertexInput {
    @location(0) pos_meta: u32,
    @location(1) uv_packed: u32,
    @location(2) color_light: u32,
};

@vertex
fn vs_main(in: VertexInput, @builtin(instance_index) instance_id: u32) -> @builtin(position) vec4<f32> {
    let local_x = f32(in.pos_meta & 0x1FFu) * 0.0625;
    let local_y = f32((in.pos_meta >> 9u) & 0x1FFu) * 0.0625;
    let local_z = f32((in.pos_meta >> 18u) & 0x1FFu) * 0.0625;

    let chunk_origin = chunk_instances.origins[instance_id].xyz;
    var rel_pos = chunk_origin + vec3<f32>(local_x, local_y, local_z);

    // Subtle waving foliage in shadow pass too so tree leaf shadows dance naturally
    let mat_flags = (in.color_light >> 28u) & 0xFu;
    if mat_flags == 1u && frame.shader_flags.w > 0.0 {
        let t = frame.fog_params.z * 2.2;
        let wp = rel_pos + frame.camera_pos.xyz;
        rel_pos.x = rel_pos.x + sin(t + wp.x * 0.7 + wp.z * 0.5) * frame.shader_flags.w * 0.08;
        rel_pos.z = rel_pos.z + cos(t * 0.9 + wp.z * 0.7 + wp.y * 0.4) * frame.shader_flags.w * 0.08;
    }

    return frame.sun_view_proj * vec4<f32>(rel_pos, 1.0);
}

@fragment
fn fs_main() {
    // Depth-only shadow pass: hardware writes depth automatically with zero color bandwidth!
}
