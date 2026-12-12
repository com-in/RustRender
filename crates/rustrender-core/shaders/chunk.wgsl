// RustRender v0.2 Extreme-Performance Chunk Shader (Vulkan SPIR-V 1.0, Adreno/Mali TBDR + RDNA2)
// - Ultra-compact 12-byte packed vertex (62.5% smaller than Minecraft's 32B vertex!)
// - Dedicated `fs_solid` entry point WITHOUT `discard` -> unlocks FULL Hardware Early-Z / Hi-Z / LRZ!
// - `fs_cutout` entry point WITH `discard` ONLY for cutout foliage/grass.
// - Pre-multiplied fog computed in Vertex Shader -> minimal ALU in Fragment Shader.

struct FrameUniforms {
    view_proj: mat4x4<f32>,
    sky_view_proj: mat4x4<f32>,
    camera_pos: vec4<f32>,
    fog_color: vec4<f32>,
    // x = fog_start, y = fog_end, z = time_seconds, w = sky_light_factor
    fog_params: vec4<f32>,
    sun_dir: vec4<f32>,
    sky_zenith_color: vec4<f32>,
    sky_horizon_color: vec4<f32>,
};

struct ChunkPushConstants {
    layer_params: vec4<f32>,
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

var<push_constant> push: ChunkPushConstants;

struct VertexInput {
    @location(0) pos_meta: u32,
    @location(1) uv_packed: u32,
    @location(2) color_light: u32,
};

struct VertexOutput {
    @builtin(position) clip_pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
    // Pre-multiplied by (1 - fog_factor) so fragment shader does a single FMA!
    @location(1) lit_color: vec4<f32>,
    @location(2) light_uv: vec2<f32>,
    @location(3) fog_add: vec3<f32>,
};

fn face_directional_shade(face_dir: u32) -> f32 {
    if face_dir == 0u {
        return 1.0;
    } else if face_dir == 1u {
        return 0.5;
    } else if face_dir == 2u || face_dir == 3u {
        return 0.8;
    } else {
        return 0.6;
    }
}

fn unpack_ao_2bit(ao: u32) -> f32 {
    return 0.53 + f32(ao) * 0.1566667;
}

@vertex
fn vs_main(in: VertexInput, @builtin(instance_index) instance_id: u32) -> VertexOutput {
    let local_x = f32(in.pos_meta & 0x1FFu) * 0.0625;
    let local_y = f32((in.pos_meta >> 9u) & 0x1FFu) * 0.0625;
    let local_z = f32((in.pos_meta >> 18u) & 0x1FFu) * 0.0625;
    let face_dir = (in.pos_meta >> 27u) & 0x7u;
    let ao_level = (in.pos_meta >> 30u) & 0x3u;

    let chunk_origin = chunk_instances.origins[instance_id].xyz;
    let rel_pos = chunk_origin + vec3<f32>(local_x, local_y, local_z);
    let dist = length(rel_pos);

    let fog_start = frame.fog_params.x;
    let fog_end = max(frame.fog_params.y, fog_start + 0.001);
    let fog_factor = clamp((dist - fog_start) / (fog_end - fog_start), 0.0, 1.0);
    let one_minus_fog = 1.0 - fog_factor;

    let u = f32(in.uv_packed & 0xFFFFu) * (1.0 / 65535.0);
    let v = f32((in.uv_packed >> 16u) & 0xFFFFu) * (1.0 / 65535.0);

    let cl = in.color_light;
    let r = f32(cl & 0x1Fu) * (1.0 / 31.0);
    let g = f32((cl >> 5u) & 0x3Fu) * (1.0 / 63.0);
    let b = f32((cl >> 11u) & 0x1Fu) * (1.0 / 31.0);
    let a = f32((cl >> 16u) & 0xFu) * (1.0 / 15.0);

    let shade = face_directional_shade(face_dir) * unpack_ao_2bit(ao_level) * one_minus_fog;

    let block_light = (f32((cl >> 20u) & 0xFu) * (1.0 / 15.0)) * 0.9375 + 0.03125;
    let sky_light = (f32((cl >> 24u) & 0xFu) * (1.0 / 15.0)) * 0.9375 + 0.03125;

    var out: VertexOutput;
    out.clip_pos = frame.view_proj * vec4<f32>(rel_pos, 1.0);
    out.uv = vec2<f32>(u, v);
    out.lit_color = vec4<f32>(r * shade, g * shade, b * shade, a);
    out.light_uv = vec2<f32>(block_light, sky_light);
    out.fog_add = frame.fog_color.rgb * fog_factor;
    return out;
}

// NO `discard` -> Full Hardware Early-Z / Hi-Z / LRZ on Adreno, Mali, AMD RDNA2, and NVIDIA!
@fragment
fn fs_solid(in: VertexOutput) -> @location(0) vec4<f32> {
    let tex_color = textureSample(block_atlas, block_sampler, in.uv);
    let light = textureSample(lightmap_tex, lightmap_sampler, in.light_uv).rgb;
    let final_rgb = tex_color.rgb * in.lit_color.rgb * light + in.fog_add;
    return vec4<f32>(final_rgb, tex_color.a * in.lit_color.a);
}

// Cutout foliage / leaves / grass with alpha test discard.
@fragment
fn fs_cutout(in: VertexOutput) -> @location(0) vec4<f32> {
    let tex_color = textureSample(block_atlas, block_sampler, in.uv);
    if tex_color.a < push.layer_params.x {
        discard;
    }
    let light = textureSample(lightmap_tex, lightmap_sampler, in.light_uv).rgb;
    let final_rgb = tex_color.rgb * in.lit_color.rgb * light + in.fog_add;
    return vec4<f32>(final_rgb, tex_color.a * in.lit_color.a);
}
