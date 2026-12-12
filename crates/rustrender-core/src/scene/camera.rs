use bytemuck::{Pod, Zeroable};
use glam::{DVec3, Mat4, Vec3, Vec4};

/// Per-frame uniform buffer layout matching WGSL `FrameUniforms` (208 bytes).
#[repr(C)]
#[derive(Debug, Clone, Copy, Pod, Zeroable)]
pub struct FrameUniforms {
    pub view_proj: [[f32; 4]; 4],
    pub sky_view_proj: [[f32; 4]; 4],
    pub camera_pos: [f32; 4],
    pub fog_color: [f32; 4],
    /// x = fog_start, y = fog_end, z = time_seconds, w = sky_light_factor
    pub fog_params: [f32; 4],
    pub sun_dir: [f32; 4],
    pub sky_zenith_color: [f32; 4],
    pub sky_horizon_color: [f32; 4],
}

impl Default for FrameUniforms {
    fn default() -> Self {
        Self {
            view_proj: Mat4::IDENTITY.to_cols_array_2d(),
            sky_view_proj: Mat4::IDENTITY.to_cols_array_2d(),
            camera_pos: [0.0, 64.0, 0.0, 1.0],
            fog_color: [0.68, 0.80, 0.96, 1.0],
            fog_params: [96.0, 192.0, 0.0, 1.0],
            sun_dir: [0.35, 0.85, 0.39, 0.0],
            sky_zenith_color: [0.28, 0.52, 0.92, 1.0],
            sky_horizon_color: [0.68, 0.82, 0.98, 1.0],
        }
    }
}

/// 6-plane viewing frustum for fast AABB chunk section culling.
#[derive(Debug, Clone, Copy)]
pub struct Frustum {
    /// Planes stored as (nx, ny, nz, d) where `dot(n, p) + d >= 0` is inside.
    pub planes: [Vec4; 6],
}

impl Frustum {
    /// Gribb-Hartmann frustum extraction from a column-major clip matrix (camera-relative).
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

    /// Tests whether an axis-aligned bounding box (camera-relative) is at least partially inside the frustum.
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

/// High-precision CPU camera state (uses f64 world coordinates to eliminate far-lands jitter).
#[derive(Debug, Clone)]
pub struct CameraState {
    pub world_pos: DVec3,
    /// Rotation-only view matrix (translation handled via camera-relative offsets).
    pub view_rotation: Mat4,
    /// Projection matrix (Vulkan depth 0..1, before Android pre-rotation).
    pub projection: Mat4,
    pub fog_color: [f32; 4],
    pub fog_start: f32,
    pub fog_end: f32,
    pub time_seconds: f32,
    pub sky_light_factor: f32,
    pub sun_dir: Vec3,
    pub sky_zenith_color: [f32; 4],
    pub sky_horizon_color: [f32; 4],
}

impl Default for CameraState {
    fn default() -> Self {
        let view_rotation = Mat4::look_to_rh(Vec3::ZERO, Vec3::new(0.0, -0.2, -1.0).normalize(), Vec3::Y);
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
            sun_dir: Vec3::new(0.35, 0.85, 0.39).normalize(),
            sky_zenith_color: [0.28, 0.52, 0.92, 1.0],
            sky_horizon_color: [0.68, 0.82, 0.98, 1.0],
        }
    }
}

impl CameraState {
    pub fn build_uniforms(&self, pre_rotation: Mat4) -> (FrameUniforms, Frustum) {
        let base_vp = self.projection * self.view_rotation;
        let frustum = Frustum::from_view_proj(base_vp);
        let final_vp = pre_rotation * base_vp;

        let uniforms = FrameUniforms {
            view_proj: final_vp.to_cols_array_2d(),
            sky_view_proj: final_vp.to_cols_array_2d(),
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
            sun_dir: [self.sun_dir.x, self.sun_dir.y, self.sun_dir.z, 0.0],
            sky_zenith_color: self.sky_zenith_color,
            sky_horizon_color: self.sky_horizon_color,
        };
        (uniforms, frustum)
    }
}
