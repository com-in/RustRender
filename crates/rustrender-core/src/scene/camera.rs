use bytemuck::{Pod, Zeroable};
use glam::{DVec3, Mat4, Vec3, Vec4};

/// Native built-in shader configuration (controlled live from the Sodium-style Video Options UI & JNI).
#[derive(Debug, Clone, Copy)]
pub struct ShaderConfig {
    /// Master built-in shaders toggle (0 = Ultra-fast Vanilla Vulkan, 1 = Native PBR + Shadows + Water + ACES)
    pub enabled: bool,
    /// Directional sun shadow pass toggle
    pub shadows_enabled: bool,
    /// Shadow map resolution (512 Mobile Low, 1024 Medium, 2048 PC High, 4096 PC Ultra)
    pub shadow_resolution: u32,
    /// Shadow darkness / strength (0.0..1.0)
    pub shadow_strength: f32,
    /// Shadow ortho half-extent in blocks (e.g. 64.0..128.0)
    pub shadow_distance: f32,
    /// Animated water ripples & specular sky reflections (0.0..1.5)
    pub water_wave_amp: f32,
    /// Waving leaves / foliage amplitude (0.0..1.5)
    pub foliage_wave_amp: f32,
    /// Tone-mapping exposure (default 1.08)
    pub exposure: f32,
    /// Color saturation boost (default 1.12)
    pub saturation: f32,
    /// Enable ACES Filmic tone mapping
    pub aces_tonemap: bool,
}

impl Default for ShaderConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            shadows_enabled: true,
            shadow_resolution: 1024,
            shadow_strength: 0.72,
            shadow_distance: 96.0,
            water_wave_amp: 1.0,
            foliage_wave_amp: 1.0,
            exposure: 1.08,
            saturation: 1.12,
            aces_tonemap: true,
        }
    }
}

impl ShaderConfig {
    /// Preset helper: 0=Off, 1=Mobile Low, 2=Medium, 3=PC High, 4=PC Ultra
    pub fn from_preset(preset: u32) -> Self {
        match preset {
            0 => Self {
                enabled: false,
                shadows_enabled: false,
                ..Default::default()
            },
            1 => Self {
                enabled: true,
                shadows_enabled: true,
                shadow_resolution: 512,
                shadow_strength: 0.65,
                shadow_distance: 64.0,
                water_wave_amp: 0.8,
                foliage_wave_amp: 0.7,
                exposure: 1.08,
                saturation: 1.10,
                aces_tonemap: true,
            },
            2 => Self {
                enabled: true,
                shadows_enabled: true,
                shadow_resolution: 1024,
                shadow_strength: 0.72,
                shadow_distance: 88.0,
                water_wave_amp: 1.0,
                foliage_wave_amp: 1.0,
                exposure: 1.08,
                saturation: 1.12,
                aces_tonemap: true,
            },
            3 => Self {
                enabled: true,
                shadows_enabled: true,
                shadow_resolution: 2048,
                shadow_strength: 0.76,
                shadow_distance: 112.0,
                water_wave_amp: 1.1,
                foliage_wave_amp: 1.0,
                exposure: 1.10,
                saturation: 1.14,
                aces_tonemap: true,
            },
            _ => Self {
                enabled: true,
                shadows_enabled: true,
                shadow_resolution: 4096,
                shadow_strength: 0.80,
                shadow_distance: 144.0,
                water_wave_amp: 1.2,
                foliage_wave_amp: 1.1,
                exposure: 1.10,
                saturation: 1.16,
                aces_tonemap: true,
            },
        }
    }
}

/// Per-frame uniform buffer layout matching WGSL `FrameUniforms` (320 bytes).
#[repr(C)]
#[derive(Debug, Clone, Copy, Pod, Zeroable)]
pub struct FrameUniforms {
    pub view_proj: [[f32; 4]; 4],
    pub sky_view_proj: [[f32; 4]; 4],
    pub sun_view_proj: [[f32; 4]; 4],
    pub camera_pos: [f32; 4],
    pub fog_color: [f32; 4],
    /// x = fog_start, y = fog_end, z = time_seconds, w = sky_light_factor
    pub fog_params: [f32; 4],
    pub sun_dir: [f32; 4],
    pub sky_zenith_color: [f32; 4],
    pub sky_horizon_color: [f32; 4],
    /// x = shaders_enabled, y = shadow_strength, z = water_wave_amp, w = foliage_wave_amp
    pub shader_flags: [f32; 4],
    /// x = shadow_texel_size (1/res), y = exposure, z = saturation, w = aces_tonemap
    pub shader_tuning: [f32; 4],
}

impl Default for FrameUniforms {
    fn default() -> Self {
        Self {
            view_proj: Mat4::IDENTITY.to_cols_array_2d(),
            sky_view_proj: Mat4::IDENTITY.to_cols_array_2d(),
            sun_view_proj: Mat4::IDENTITY.to_cols_array_2d(),
            camera_pos: [0.0, 64.0, 0.0, 1.0],
            fog_color: [0.68, 0.80, 0.96, 1.0],
            fog_params: [96.0, 192.0, 0.0, 1.0],
            sun_dir: [0.35, 0.85, 0.39, 0.0],
            sky_zenith_color: [0.28, 0.52, 0.92, 1.0],
            sky_horizon_color: [0.68, 0.82, 0.98, 1.0],
            shader_flags: [0.0, 0.0, 0.0, 0.0],
            shader_tuning: [1.0 / 1024.0, 1.08, 1.12, 1.0],
        }
    }
}

/// 6-plane viewing frustum for fast AABB chunk section culling.
#[derive(Debug, Clone, Copy)]
pub struct Frustum {
    pub planes: [Vec4; 6],
}

impl Frustum {
    pub fn from_view_proj(vp: Mat4) -> Self {
        let r0 = vp.row(0);
        let r1 = vp.row(1);
        let r2 = vp.row(2);
        let r3 = vp.row(3);

        let raw = [
            r3 + r0, // Left
            r3 - r0, // Right
            r3 + r1, // Bottom
            r3 - r1, // Top
            r2,      // Near (Vulkan [0, 1] depth)
            r3 - r2, // Far
        ];

        let mut planes = [Vec4::ZERO; 6];
        for (i, p) in raw.iter().enumerate() {
            let len = Vec3::new(p.x, p.y, p.z).length();
            planes[i] = if len > 1e-6 { *p / len } else { *p };
        }
        Self { planes }
    }

    #[inline]
    pub fn intersects_aabb(&self, min: Vec3, max: Vec3) -> bool {
        for p in &self.planes {
            let px = if p.x >= 0.0 { max.x } else { min.x };
            let py = if p.y >= 0.0 { max.y } else { min.y };
            let pz = if p.z >= 0.0 { max.z } else { min.z };
            if p.x * px + p.y * py + p.z * pz + p.w < 0.0 {
                return false;
            }
        }
        true
    }
}

/// High-precision CPU camera state + built-in shader parameters.
#[derive(Debug, Clone)]
pub struct CameraState {
    pub world_pos: DVec3,
    pub view_rotation: Mat4,
    pub projection: Mat4,
    pub fog_color: [f32; 4],
    pub fog_start: f32,
    pub fog_end: f32,
    pub time_seconds: f32,
    pub sky_light_factor: f32,
    pub sun_dir: Vec3,
    pub sky_zenith_color: [f32; 4],
    pub sky_horizon_color: [f32; 4],
    pub shader_config: ShaderConfig,
}

impl Default for CameraState {
    fn default() -> Self {
        let view_rotation =
            Mat4::look_to_rh(Vec3::ZERO, Vec3::new(0.0, -0.2, -1.0).normalize(), Vec3::Y);
        let projection = Mat4::perspective_rh(70.0f32.to_radians(), 16.0 / 9.0, 0.05, 512.0);
        Self {
            world_pos: DVec3::new(0.0, 72.0, 0.0),
            view_rotation,
            projection,
            fog_color: [0.68, 0.80, 0.96, 1.0],
            fog_start: 96.0,
            fog_end: 256.0,
            time_seconds: 0.0,
            sky_light_factor: 1.0,
            sun_dir: Vec3::new(0.48, 0.72, 0.50).normalize(),
            sky_zenith_color: [0.24, 0.50, 0.94, 1.0],
            sky_horizon_color: [0.70, 0.84, 0.98, 1.0],
            shader_config: ShaderConfig::default(),
        }
    }
}

impl CameraState {
    pub fn build_uniforms(&self, pre_rotation: Mat4, shadow_res: u32) -> (FrameUniforms, Frustum) {
        let base_vp = self.projection * self.view_rotation;
        let frustum = Frustum::from_view_proj(base_vp);
        let final_vp = pre_rotation * base_vp;

        // Build directional sun orthographic shadow matrix centered on camera (camera-relative space)
        let sun = self
            .sun_dir
            .normalize_or(Vec3::new(0.45, 0.75, 0.48).normalize());
        let up = if sun.y.abs() > 0.98 { Vec3::Z } else { Vec3::Y };
        let extent = self.shader_config.shadow_distance.clamp(32.0, 192.0);
        let sun_view = Mat4::look_at_rh(sun * extent, Vec3::ZERO, up);
        let sun_proj = Mat4::orthographic_rh(-extent, extent, -extent, extent, 1.0, extent * 3.0);
        let sun_view_proj = sun_proj * sun_view;

        let sc = self.shader_config;
        let uniforms = FrameUniforms {
            view_proj: final_vp.to_cols_array_2d(),
            sky_view_proj: final_vp.to_cols_array_2d(),
            sun_view_proj: sun_view_proj.to_cols_array_2d(),
            camera_pos: [
                self.world_pos.x as f32,
                self.world_pos.y as f32,
                self.world_pos.z as f32,
                1.0,
            ],
            fog_color: self.fog_color,
            fog_params: [
                self.fog_start,
                self.fog_end,
                self.time_seconds,
                self.sky_light_factor,
            ],
            sun_dir: [sun.x, sun.y, sun.z, 0.0],
            sky_zenith_color: self.sky_zenith_color,
            sky_horizon_color: self.sky_horizon_color,
            shader_flags: [
                if sc.enabled { 1.0 } else { 0.0 },
                if sc.enabled && sc.shadows_enabled {
                    sc.shadow_strength
                } else {
                    0.0
                },
                sc.water_wave_amp,
                sc.foliage_wave_amp,
            ],
            shader_tuning: [
                1.0 / shadow_res.max(256) as f32,
                sc.exposure,
                sc.saturation,
                if sc.aces_tonemap { 1.0 } else { 0.0 },
            ],
        };
        (uniforms, frustum)
    }
}
