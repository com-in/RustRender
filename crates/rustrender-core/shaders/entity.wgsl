// RustRender Entity & BlockEntity Shader (Vulkan SPIR-V 1.0)
// Supports Minecraft dual-directional entity diffuse lighting, hurt/flash overlay, lightmap, and fog.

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

struct EntityPushConstants {
    // xyz = camera-relative offset, w = alpha_cutoff
    offset_and_cutoff: vec4<f32>,
    // rgb = overlay tint (e.g. red hurt flash), a = overlay mix strength
    overlay_color: vec4<f32>,
};

@group(0) @binding(0) var<uniform> frame: FrameUniforms;
@group(0) @binding(1) var entity_tex: texture_2d<f32>;
@group(0) @binding(2) var entity_sampler: sampler;
@group(0) @binding(3) var lightmap_tex: texture_2d<f32>;
@group(0) @binding(4) var lightmap_sampler: sampler;

var<push_constant> push: EntityPushConstants;

struct VertexInput {
    @location(0) position: vec3<f32>,
    @location(1) uv: vec2<f32>,
    @location(2) color_rgba: u32,
    @location(3) normal_packed: u32,
    @location(4) light_packed: u32,
};

struct VertexOutput {
    @builtin(position) clip_pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
    @location(1) color: vec4<f32>,
    @location(2) light_uv: vec2<f32>,
    @location(3) fog_factor: f32,
    @location(4) overlay_mix: f32,
};

fn unpack_rgba8(c: u32) -> vec4<f32> {
    return vec4<f32>(
        f32(c & 0xFFu) / 255.0,
        f32((c >> 8u) & 0xFFu) / 255.0,
        f32((c >> 16u) & 0xFFu) / 255.0,
        f32((c >> 24u) & 0xFFu) / 255.0,
    );
}

fn unpack_snorm8(v: u32) -> f32 {
    let b = v & 0xFFu;
    let signed_val = select(i32(b), i32(b) - 256, b >= 128u);
    return clamp(f32(signed_val) / 127.0, -1.0, 1.0);
}

@vertex
fn vs_main(in: VertexInput) -> VertexOutput {
    let rel_pos = in.position + push.offset_and_cutoff.xyz;
    let dist = length(rel_pos);
    let fog_start = frame.fog_params.x;
    let fog_end = max(frame.fog_params.y, fog_start + 0.001);
    let fog_factor = clamp((dist - fog_start) / (fog_end - fog_start), 0.0, 1.0);

    let nx = unpack_snorm8(in.normal_packed);
    let ny = unpack_snorm8(in.normal_packed >> 8u);
    let nz = unpack_snorm8(in.normal_packed >> 16u);
    let n = normalize(vec3<f32>(nx, ny, nz) + vec3<f32>(0.0, 0.0001, 0.0));

    // Minecraft vanilla two-light entity diffuse approximation
    let light0 = normalize(vec3<f32>(0.2, 1.0, -0.7));
    let light1 = normalize(vec3<f32>(-0.2, 1.0, 0.7));
    let ndl = max(dot(n, light0), 0.0) * 0.6 + max(dot(n, light1), 0.0) * 0.6;
    let diffuse = min(1.0, 0.4 + ndl);

    let base_color = unpack_rgba8(in.color_rgba);
    let block_light = (f32(in.light_packed & 0xFFu) / 255.0) * 0.9375 + 0.03125;
    let sky_light = (f32((in.light_packed >> 8u) & 0xFFu) / 255.0) * 0.9375 + 0.03125;
    let vert_overlay = f32((in.light_packed >> 16u) & 0xFFu) / 255.0;

    var out: VertexOutput;
    out.clip_pos = frame.view_proj * vec4<f32>(rel_pos, 1.0);
    out.uv = in.uv;
    out.color = vec4<f32>(base_color.rgb * diffuse, base_color.a);
    out.light_uv = vec2<f32>(block_light, sky_light);
    out.fog_factor = fog_factor;
    out.overlay_mix = max(vert_overlay, push.overlay_color.a);
    return out;
}

@fragment
fn fs_main(in: VertexOutput) -> @location(0) vec4<f32> {
    let tex_color = textureSample(entity_tex, entity_sampler, in.uv);
    let cutoff = push.offset_and_cutoff.w;
    if cutoff > 0.0 && tex_color.a < cutoff {
        discard;
    }

    let light = textureSample(lightmap_tex, lightmap_sampler, in.light_uv).rgb;
    var rgb = tex_color.rgb * in.color.rgb * light;
    rgb = mix(rgb, push.overlay_color.rgb, in.overlay_mix);
    rgb = mix(rgb, frame.fog_color.rgb, in.fog_factor);
    return vec4<f32>(rgb, tex_color.a * in.color.a);
}
