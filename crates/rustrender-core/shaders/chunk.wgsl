// RustRender Chunk Shader (Vulkan SPIR-V 1.0, Adreno/Mali TBDR optimized)
// Uses 20-byte packed vertex layout to cut mobile LPDDR vertex fetch bandwidth by 37.5%.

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
    // xyz = chunk section world origin relative to camera (camera-relative avoids fp32 jitter!)
    // w = alpha cutoff (0.0 for solid/translucent, 0.5 for cutout leaves/grass)
    chunk_origin_and_cutoff: vec4<f32>,
};

@group(0) @binding(0) var<uniform> frame: FrameUniforms;
@group(0) @binding(1) var block_atlas: texture_2d<f32>;
@group(0) @binding(2) var block_sampler: sampler;
@group(0) @binding(3) var lightmap_tex: texture_2d<f32>;
@group(0) @binding(4) var lightmap_sampler: sampler;

var<push_constant> push: ChunkPushConstants;

struct VertexInput {
    @location(0) pos_xy: u32,
    @location(1) pos_z_meta: u32,
    @location(2) uv_packed: u32,
    @location(3) color_rgba: u32,
    @location(4) light_packed: u32,
};

struct VertexOutput {
    @builtin(position) clip_pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
    @location(1) color: vec4<f32>,
    @location(2) light_uv: vec2<f32>,
    @location(3) fog_factor: f32,
};

fn unpack_rgba8(c: u32) -> vec4<f32> {
    let r = f32(c & 0xFFu) / 255.0;
    let g = f32((c >> 8u) & 0xFFu) / 255.0;
    let b = f32((c >> 16u) & 0xFFu) / 255.0;
    let a = f32((c >> 24u) & 0xFFu) / 255.0;
    return vec4<f32>(r, g, b, a);
}

fn face_directional_shade(face_dir: u32) -> f32 {
    // Matches Minecraft's iconic per-face directional brightness:
    // 0: +Y (top) = 1.0, 1: -Y (bottom) = 0.5, 2/3: +/-Z (N/S) = 0.8, 4/5: +/-X (E/W) = 0.6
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

@vertex
fn vs_main(in: VertexInput) -> VertexOutput {
    let local_x = f32(in.pos_xy & 0xFFFFu) / 256.0;
    let local_y = f32((in.pos_xy >> 16u) & 0xFFFFu) / 256.0;
    let local_z = f32(in.pos_z_meta & 0xFFFFu) / 256.0;

    let face_dir = (in.pos_z_meta >> 16u) & 0xFFu;
    let ao_factor = f32((in.pos_z_meta >> 24u) & 0xFFu) / 255.0;

    let rel_pos = push.chunk_origin_and_cutoff.xyz + vec3<f32>(local_x, local_y, local_z);
    let dist = length(rel_pos);

    let fog_start = frame.fog_params.x;
    let fog_end = max(frame.fog_params.y, fog_start + 0.001);
    let fog_factor = clamp((dist - fog_start) / (fog_end - fog_start), 0.0, 1.0);

    let u = f32(in.uv_packed & 0xFFFFu) / 65535.0;
    let v = f32((in.uv_packed >> 16u) & 0xFFFFu) / 65535.0;

    let base_color = unpack_rgba8(in.color_rgba);
    let shade = face_directional_shade(face_dir) * ao_factor;

    let block_light = (f32(in.light_packed & 0xFFu) / 255.0) * 0.9375 + 0.03125;
    let sky_light = (f32((in.light_packed >> 8u) & 0xFFu) / 255.0) * 0.9375 + 0.03125;

    var out: VertexOutput;
    out.clip_pos = frame.view_proj * vec4<f32>(rel_pos, 1.0);
    out.uv = vec2<f32>(u, v);
    out.color = vec4<f32>(base_color.rgb * shade, base_color.a);
    out.light_uv = vec2<f32>(block_light, sky_light);
    out.fog_factor = fog_factor;
    return out;
}

@fragment
fn fs_main(in: VertexOutput) -> @location(0) vec4<f32> {
    let tex_color = textureSample(block_atlas, block_sampler, in.uv);
    let cutoff = push.chunk_origin_and_cutoff.w;
    if cutoff > 0.0 && tex_color.a < cutoff {
        discard;
    }

    let light = textureSample(lightmap_tex, lightmap_sampler, in.light_uv).rgb;
    let lit_rgb = tex_color.rgb * in.color.rgb * light;
    let final_rgb = mix(lit_rgb, frame.fog_color.rgb, in.fog_factor);
    return vec4<f32>(final_rgb, tex_color.a * in.color.a);
}
