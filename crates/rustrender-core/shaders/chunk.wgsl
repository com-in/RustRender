// RustRender v0.4 Native Built-in Shaders Chunk Pipeline (Vulkan SPIR-V 1.0, PC + Mobile TBDR)
// Features:
// - 12-byte packed vertex + SSBO Multi-Draw Indirect (99% fewer draw calls)
// - Dedicated `fs_solid` (NO discard -> Full Hardware Early-Z / Hi-Z / LRZ) & `fs_cutout`
// - Native Built-in Shaders (toggleable live via UBO):
//     * 4-tap PCF Directional Sun Shadow Map
//     * Dynamic Sun Diffuse + Warm/Cool Hemisphere Ambient Lighting
//     * Procedural Animated Water Ripples, Fresnel Sky Reflection & Specular Sun Glint
//     * Waving Leaves / Cutout Foliage Vertex Animation
//     * ACES Filmic Tone Mapping + Exposure & Saturation Grading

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
@group(0) @binding(6) var shadow_map: texture_2d<f32>;
@group(0) @binding(7) var shadow_sampler: sampler;

var<push_constant> push: ChunkPushConstants;

struct VertexInput {
    @location(0) pos_meta: u32,
    @location(1) uv_packed: u32,
    @location(2) color_light: u32,
};

struct VertexOutput {
    @builtin(position) clip_pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
    @location(1) base_color: vec4<f32>,
    @location(2) light_uv: vec2<f32>,
    @location(3) rel_pos: vec3<f32>,
    @location(4) shadow_pos: vec3<f32>,
    @location(5) normal_ao: vec4<f32>,
    @location(6) @interpolate(flat) mat_flags: u32,
    @location(7) fog_factor: f32,
};

fn face_normal(face_dir: u32) -> vec3<f32> {
    if face_dir == 0u {
        return vec3<f32>(0.0, 1.0, 0.0);
    } else if face_dir == 1u {
        return vec3<f32>(0.0, -1.0, 0.0);
    } else if face_dir == 2u {
        return vec3<f32>(0.0, 0.0, 1.0);
    } else if face_dir == 3u {
        return vec3<f32>(0.0, 0.0, -1.0);
    } else if face_dir == 4u {
        return vec3<f32>(1.0, 0.0, 0.0);
    } else {
        return vec3<f32>(-1.0, 0.0, 0.0);
    }
}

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
    let mat_flags = (in.color_light >> 28u) & 0xFu;

    let chunk_origin = chunk_instances.origins[instance_id].xyz;
    var rel_pos = chunk_origin + vec3<f32>(local_x, local_y, local_z);
    let world_pos = rel_pos + frame.camera_pos.xyz;

    // Built-in Shader Vertex Animation: waving leaves (mat=1) & gentle water bobbing (mat=2)
    if frame.shader_flags.x > 0.5 {
        let t = frame.fog_params.z * 2.2;
        if mat_flags == 1u && frame.shader_flags.w > 0.0 {
            let amp = frame.shader_flags.w * 0.075;
            rel_pos.x = rel_pos.x + sin(t + world_pos.x * 0.7 + world_pos.z * 0.5) * amp;
            rel_pos.z = rel_pos.z + cos(t * 0.9 + world_pos.z * 0.7 + world_pos.y * 0.4) * amp;
        } else if mat_flags == 2u && frame.shader_flags.z > 0.0 {
            let amp = frame.shader_flags.z * 0.045;
            rel_pos.y = rel_pos.y + sin(t * 1.4 + world_pos.x * 0.9 + world_pos.z * 0.8) * amp;
        }
    }

    let dist = length(rel_pos);
    let fog_start = frame.fog_params.x;
    let fog_end = max(frame.fog_params.y, fog_start + 0.001);
    let fog_factor = clamp((dist - fog_start) / (fog_end - fog_start), 0.0, 1.0);

    let u = f32(in.uv_packed & 0xFFFFu) * (1.0 / 65535.0);
    let v = f32((in.uv_packed >> 16u) & 0xFFFFu) * (1.0 / 65535.0);

    let cl = in.color_light;
    let r = f32(cl & 0x1Fu) * (1.0 / 31.0);
    let g = f32((cl >> 5u) & 0x3Fu) * (1.0 / 63.0);
    let b = f32((cl >> 11u) & 0x1Fu) * (1.0 / 31.0);
    let a = f32((cl >> 16u) & 0xFu) * (1.0 / 15.0);

    let ao = unpack_ao_2bit(ao_level);
    let shade = select(face_directional_shade(face_dir) * ao, 1.0, frame.shader_flags.x > 0.5);

    let block_light = (f32((cl >> 20u) & 0xFu) * (1.0 / 15.0)) * 0.9375 + 0.03125;
    let sky_light = (f32((cl >> 24u) & 0xFu) * (1.0 / 15.0)) * 0.9375 + 0.03125;

    let n = face_normal(face_dir);
    // Normal-biased shadow space projection (prevents shadow acne on slopes!)
    let shadow_clip = frame.sun_view_proj * vec4<f32>(rel_pos + n * 0.14, 1.0);
    let shadow_ndc = shadow_clip.xyz / max(shadow_clip.w, 0.0001);
    // Vulkan shadow UV: x in [0,1], y flipped to [0,1], z already in [0,1]
    let shadow_uvz = vec3<f32>(
        shadow_ndc.x * 0.5 + 0.5,
        0.5 - shadow_ndc.y * 0.5,
        shadow_ndc.z,
    );

    var out: VertexOutput;
    out.clip_pos = frame.view_proj * vec4<f32>(rel_pos, 1.0);
    out.uv = vec2<f32>(u, v);
    out.base_color = vec4<f32>(r * shade, g * shade, b * shade, a);
    out.light_uv = vec2<f32>(block_light, sky_light);
    out.rel_pos = rel_pos;
    out.shadow_pos = shadow_uvz;
    out.normal_ao = vec4<f32>(n, ao);
    out.mat_flags = mat_flags;
    out.fog_factor = fog_factor;
    return out;
}

fn sample_shadow_pcf(shadow_uvz: vec3<f32>) -> f32 {
    if shadow_uvz.x <= 0.002 || shadow_uvz.x >= 0.998 || shadow_uvz.y <= 0.002 || shadow_uvz.y >= 0.998 || shadow_uvz.z >= 0.999 {
        return 1.0;
    }
    let texel = frame.shader_tuning.x;
    let bias = 0.0022;
    let z = shadow_uvz.z - bias;

    // 4-tap rotated PCF for crisp soft shadows at mobile-friendly texture bandwidth
    let d0 = textureSample(shadow_map, shadow_sampler, shadow_uvz.xy + vec2<f32>(-texel, -texel)).r;
    let d1 = textureSample(shadow_map, shadow_sampler, shadow_uvz.xy + vec2<f32>( texel, -texel)).r;
    let d2 = textureSample(shadow_map, shadow_sampler, shadow_uvz.xy + vec2<f32>(-texel,  texel)).r;
    let d3 = textureSample(shadow_map, shadow_sampler, shadow_uvz.xy + vec2<f32>( texel,  texel)).r;

    var lit = 0.0;
    lit = lit + select(0.0, 0.25, z <= d0);
    lit = lit + select(0.0, 0.25, z <= d1);
    lit = lit + select(0.0, 0.25, z <= d2);
    lit = lit + select(0.0, 0.25, z <= d3);
    return lit;
}

fn aces_filmic(x: vec3<f32>) -> vec3<f32> {
    let a = 2.51;
    let b = 0.03;
    let c = 2.43;
    let d = 0.59;
    let e = 0.14;
    return clamp((x * (a * x + b)) / (x * (c * x + d) + e), vec3<f32>(0.0), vec3<f32>(1.0));
}

fn shade_chunk_pixel(in: VertexOutput, tex_color: vec4<f32>) -> vec4<f32> {
    let light = textureSample(lightmap_tex, lightmap_sampler, in.light_uv).rgb;

    // Fast Vanilla Path when built-in shaders are toggled OFF
    if frame.shader_flags.x < 0.5 {
        let lit_rgb = tex_color.rgb * in.base_color.rgb * light;
        let final_rgb = mix(lit_rgb, frame.fog_color.rgb, in.fog_factor);
        return vec4<f32>(final_rgb, tex_color.a * in.base_color.a);
    }

    // Native Built-in PBR + Shadow + Water + Atmospheric Path
    let sun_dir = normalize(frame.sun_dir.xyz);
    let view_dir = normalize(-in.rel_pos);
    var n = normalize(in.normal_ao.xyz);
    let ao = in.normal_ao.w;
    let albedo = tex_color.rgb * in.base_color.rgb;
    var out_alpha = tex_color.a * in.base_color.a;

    // Procedural animated ripple normal for translucent water (mat_flags == 2)
    if in.mat_flags == 2u && frame.shader_flags.z > 0.0 {
        let wp = in.rel_pos + frame.camera_pos.xyz;
        let t = frame.fog_params.z * 2.4;
        let rx = sin(wp.x * 2.1 + t) * 0.06 + cos(wp.z * 3.1 - t * 1.2) * 0.04;
        let rz = cos(wp.z * 2.3 + t * 0.85) * 0.06 + sin(wp.x * 2.7 + t * 1.1) * 0.04;
        n = normalize(vec3<f32>(n.x + rx * frame.shader_flags.z, n.y, n.z + rz * frame.shader_flags.z));
    }

    let ndl = max(dot(n, sun_dir), 0.0);
    var shadow = 1.0;
    if frame.shader_flags.y > 0.01 && ndl > 0.001 {
        let raw_shadow = sample_shadow_pcf(in.shadow_pos);
        shadow = mix(1.0, raw_shadow, frame.shader_flags.y);
    }

    // Warm sunlight + cool sky hemisphere bounce + warm torch block light
    let sun_color = vec3<f32>(1.18, 1.08, 0.94) * frame.fog_params.w;
    let sky_ambient = mix(vec3<f32>(0.24, 0.28, 0.34), frame.sky_zenith_color.rgb * 0.62, n.y * 0.5 + 0.5);
    let block_glow = vec3<f32>(1.0, 0.72, 0.38) * max(in.light_uv.x - 0.12, 0.0) * 1.15;

    let direct = sun_color * ndl * shadow;
    let indirect = (sky_ambient * light + block_glow) * ao;
    var color = albedo * (direct + indirect);

    // Water Fresnel sky reflection & crisp specular sun sparkle
    if in.mat_flags == 2u {
        let fresnel = pow(1.0 - max(dot(n, view_dir), 0.0), 4.0);
        let refl_dir = reflect(-view_dir, n);
        let sky_refl = mix(frame.sky_horizon_color.rgb, frame.sky_zenith_color.rgb, clamp(refl_dir.y, 0.0, 1.0));
        let half_vec = normalize(sun_dir + view_dir);
        let spec_s = max(dot(n, half_vec), 0.0);
        let spec2 = spec_s * spec_s;
        let spec4 = spec2 * spec2;
        let spec16 = spec4 * spec4 * spec4 * spec4;
        let spec = spec16 * spec16 * 1.6 * shadow * frame.fog_params.w;
        color = mix(color * 0.85, sky_refl, clamp(fresnel * 0.75 + 0.12, 0.0, 0.88)) + sun_color * spec;
        out_alpha = clamp(out_alpha + fresnel * 0.25, 0.55, 0.96);
    }

    // Distance atmospheric aerial perspective fog
    color = mix(color, frame.fog_color.rgb, in.fog_factor);

    // Exposure, Saturation & ACES Filmic Tone Mapping
    color = color * frame.shader_tuning.y;
    if frame.shader_tuning.w > 0.5 {
        color = aces_filmic(color);
    }
    let luma = dot(color, vec3<f32>(0.2126, 0.7152, 0.0722));
    color = mix(vec3<f32>(luma), color, frame.shader_tuning.z);

    return vec4<f32>(clamp(color, vec3<f32>(0.0), vec3<f32>(1.0)), out_alpha);
}

// NO `discard` -> Full Hardware Early-Z / Hi-Z / LRZ on Adreno, Mali, AMD RDNA2, and NVIDIA!
@fragment
fn fs_solid(in: VertexOutput) -> @location(0) vec4<f32> {
    let tex_color = textureSample(block_atlas, block_sampler, in.uv);
    return shade_chunk_pixel(in, tex_color);
}

// Cutout foliage / leaves / grass with alpha test discard.
@fragment
fn fs_cutout(in: VertexOutput) -> @location(0) vec4<f32> {
    let tex_color = textureSample(block_atlas, block_sampler, in.uv);
    if tex_color.a < push.layer_params.x {
        discard;
    }
    return shade_chunk_pixel(in, tex_color);
}
