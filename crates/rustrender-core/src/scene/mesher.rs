use crate::scene::chunk::{ChunkRenderLayer, ChunkVertex};
use rayon::prelude::*;

/// Compact voxel block representation passed from Minecraft Java or procedural test harness.
/// Fits 18x18x18 padded chunk section in ~23 KiB (L1 cache friendly on ARM64 Cortex-X/A cores!).
#[repr(C)]
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct VoxelCell {
    /// 0 = air; non-zero = block render ID (maps to atlas tile & render layer)
    pub block_id: u16,
    /// low 4 bits = block light (0..15), high 4 bits = sky light (0..15)
    pub light: u8,
    /// Render layer & transparency flags: 0=Solid, 1=Cutout, 2=Translucent
    pub flags: u8,
}

impl VoxelCell {
    #[inline]
    pub const fn air() -> Self {
        Self {
            block_id: 0,
            light: 0xF0, // Full sky light
            flags: 0,
        }
    }

    #[inline]
    pub const fn solid(block_id: u16, block_light: u8, sky_light: u8) -> Self {
        Self {
            block_id,
            light: (block_light & 0x0F) | ((sky_light & 0x0F) << 4),
            flags: 0,
        }
    }

    #[inline]
    pub const fn cutout(block_id: u16, block_light: u8, sky_light: u8) -> Self {
        Self {
            block_id,
            light: (block_light & 0x0F) | ((sky_light & 0x0F) << 4),
            flags: 1,
        }
    }

    #[inline]
    pub const fn translucent(block_id: u16, block_light: u8, sky_light: u8) -> Self {
        Self {
            block_id,
            light: (block_light & 0x0F) | ((sky_light & 0x0F) << 4),
            flags: 2,
        }
    }

    #[inline]
    pub fn is_air(self) -> bool {
        self.block_id == 0
    }

    #[inline]
    pub fn is_opaque(self) -> bool {
        self.block_id != 0 && self.flags == 0
    }

    #[inline]
    pub fn layer(self) -> ChunkRenderLayer {
        ChunkRenderLayer::from_u8(self.flags & 0x03)
    }
}

/// Padded 18x18x18 chunk section voxel snapshot (16x16x16 interior + 1-block neighbor halo for seamless culling & AO).
#[derive(Clone)]
pub struct PaddedChunkSection {
    /// Indexed as `(y + 1) * 324 + (z + 1) * 18 + (x + 1)` where x,y,z in -1..=16.
    pub cells: Vec<VoxelCell>,
}

impl PaddedChunkSection {
    pub const DIM: usize = 18;
    pub const LEN: usize = 18 * 18 * 18;

    pub fn new_air() -> Self {
        Self {
            cells: vec![VoxelCell::air(); Self::LEN],
        }
    }

    #[inline]
    pub fn index(x: i32, y: i32, z: i32) -> usize {
        ((y + 1) as usize) * 324 + ((z + 1) as usize) * 18 + ((x + 1) as usize)
    }

    #[inline]
    pub fn get(&self, x: i32, y: i32, z: i32) -> VoxelCell {
        self.cells[Self::index(x, y, z)]
    }

    #[inline]
    pub fn set(&mut self, x: i32, y: i32, z: i32, cell: VoxelCell) {
        let idx = Self::index(x, y, z);
        self.cells[idx] = cell;
    }
}

#[derive(Debug, Default, Clone)]
pub struct LayerMeshData {
    pub vertices: Vec<ChunkVertex>,
    pub indices: Vec<u32>,
}

#[derive(Debug, Default, Clone)]
pub struct MeshedChunkSection {
    pub solid: LayerMeshData,
    pub cutout: LayerMeshData,
    pub translucent: LayerMeshData,
    pub raw_visible_faces: u32,
    pub merged_quads: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct FaceKey {
    block_id: u16,
    layer: u8,
    light: u8,
    ao: [u8; 4],
}

/// High-performance Rust Chunk Section Mesher with face culling, 2D greedy quad merging, and smooth AO.
pub struct ChunkMesher;

impl ChunkMesher {
    /// Meshes a single 16x16x16 padded section into compact 20-byte vertex buffers per render layer.
    pub fn mesh_section(section: &PaddedChunkSection, enable_greedy: bool) -> MeshedChunkSection {
        let mut out = MeshedChunkSection::default();
        // 6 face directions:
        // 0: +Y (top), 1: -Y (bottom), 2: +Z (south), 3: -Z (north), 4: +X (east), 5: -X (west)
        for face_dir in 0u8..6 {
            Self::mesh_direction(section, face_dir, enable_greedy, &mut out);
        }
        out
    }

    /// Meshes a batch of chunk sections in parallel across the Rayon thread pool (capped at 4 threads).
    pub fn mesh_batch_parallel(
        sections: &[PaddedChunkSection],
        enable_greedy: bool,
    ) -> Vec<MeshedChunkSection> {
        sections
            .par_iter()
            .map(|sec| Self::mesh_section(sec, enable_greedy))
            .collect()
    }

    #[inline]
    fn compute_vertex_ao(side1: bool, side2: bool, corner: bool) -> u8 {
        if side1 && side2 {
            135 // Deepest Minecraft corner AO
        } else {
            let occ = (side1 as u8) + (side2 as u8) + (corner as u8);
            match occ {
                0 => 255,
                1 => 214,
                2 => 174,
                _ => 135,
            }
        }
    }

    fn face_ao(section: &PaddedChunkSection, x: i32, y: i32, z: i32, face_dir: u8) -> [u8; 4] {
        // Compute 4 corner AO values in face-local (u, v) order: (0,0), (1,0), (1,1), (0,1).
        let (n, u_axis, v_axis): ([i32; 3], [i32; 3], [i32; 3]) = match face_dir {
            0 => ([0, 1, 0], [1, 0, 0], [0, 0, 1]),   // +Y
            1 => ([0, -1, 0], [1, 0, 0], [0, 0, -1]), // -Y
            2 => ([0, 0, 1], [1, 0, 0], [0, 1, 0]),   // +Z
            3 => ([0, 0, -1], [-1, 0, 0], [0, 1, 0]), // -Z
            4 => ([1, 0, 0], [0, 0, -1], [0, 1, 0]),  // +X
            _ => ([-1, 0, 0], [0, 0, 1], [0, 1, 0]),  // -X
        };

        let bx = x + n[0];
        let by = y + n[1];
        let bz = z + n[2];

        let corners = [(-1i32, -1i32), (1, -1), (1, 1), (-1, 1)];
        let mut ao = [255u8; 4];
        for (i, &(su, sv)) in corners.iter().enumerate() {
            let s1 = section
                .get(bx + u_axis[0] * su, by + u_axis[1] * su, bz + u_axis[2] * su)
                .is_opaque();
            let s2 = section
                .get(bx + v_axis[0] * sv, by + v_axis[1] * sv, bz + v_axis[2] * sv)
                .is_opaque();
            let c = section
                .get(
                    bx + u_axis[0] * su + v_axis[0] * sv,
                    by + u_axis[1] * su + v_axis[1] * sv,
                    bz + u_axis[2] * su + v_axis[2] * sv,
                )
                .is_opaque();
            ao[i] = Self::compute_vertex_ao(s1, s2, c);
        }
        ao
    }

    fn mesh_direction(
        section: &PaddedChunkSection,
        face_dir: u8,
        enable_greedy: bool,
        out: &mut MeshedChunkSection,
    ) {
        let normal: [i32; 3] = match face_dir {
            0 => [0, 1, 0],
            1 => [0, -1, 0],
            2 => [0, 0, 1],
            3 => [0, 0, -1],
            4 => [1, 0, 0],
            _ => [-1, 0, 0],
        };

        // Sweep 16 slices perpendicular to `face_dir`
        for d in 0..16i32 {
            let mut mask: [Option<FaceKey>; 256] = [None; 256];
            let mut any_in_slice = false;

            for v in 0..16i32 {
                for u in 0..16i32 {
                    let (x, y, z) = match face_dir {
                        0 | 1 => (u, d, v),
                        2 | 3 => (u, v, d),
                        _ => (d, v, u),
                    };
                    let cell = section.get(x, y, z);
                    if cell.is_air() {
                        continue;
                    }
                    let neighbor = section.get(x + normal[0], y + normal[1], z + normal[2]);
                    let face_visible = if cell.is_opaque() {
                        !neighbor.is_opaque()
                    } else {
                        // Cutout / translucent: hide face between identical translucent blocks (e.g. water-water)
                        neighbor.block_id != cell.block_id && !neighbor.is_opaque()
                    };

                    if !face_visible {
                        continue;
                    }

                    out.raw_visible_faces += 1;
                    let ao = Self::face_ao(section, x, y, z, face_dir);
                    mask[(v * 16 + u) as usize] = Some(FaceKey {
                        block_id: cell.block_id,
                        layer: cell.flags & 0x03,
                        light: neighbor.light,
                        ao,
                    });
                    any_in_slice = true;
                }
            }

            if !any_in_slice {
                continue;
            }

            // Greedy 2D merge across the 16x16 slice (or emit 1x1 quads if disabled for benchmark comparison)
            for v in 0..16usize {
                let mut u = 0usize;
                while u < 16 {
                    let Some(key) = mask[v * 16 + u] else {
                        u += 1;
                        continue;
                    };

                    let mut w = 1usize;
                    let mut h = 1usize;

                    if enable_greedy {
                        // Only merge quads with uniform AO across all 4 corners to avoid lighting artifacts,
                        // OR identical AO pattern if uniform. Checking uniform AO guarantees 100% artifact-free lighting!
                        let uniform_ao = key.ao[0] == key.ao[1]
                            && key.ao[1] == key.ao[2]
                            && key.ao[2] == key.ao[3];
                        if uniform_ao {
                            while u + w < 16 && mask[v * 16 + u + w] == Some(key) {
                                w += 1;
                            }
                            'height: while v + h < 16 {
                                for k in 0..w {
                                    if mask[(v + h) * 16 + u + k] != Some(key) {
                                        break 'height;
                                    }
                                }
                                h += 1;
                            }
                        }
                    }

                    for dv in 0..h {
                        for du in 0..w {
                            mask[(v + dv) * 16 + u + du] = None;
                        }
                    }

                    Self::emit_quad(out, face_dir, d, u as i32, v as i32, w as i32, h as i32, key);
                    out.merged_quads += 1;
                    u += w;
                }
            }
        }
    }

    fn emit_quad(
        out: &mut MeshedChunkSection,
        face_dir: u8,
        d: i32,
        u: i32,
        v: i32,
        w: i32,
        h: i32,
        key: FaceKey,
    ) {
        let bucket = match ChunkRenderLayer::from_u8(key.layer) {
            ChunkRenderLayer::Solid => &mut out.solid,
            ChunkRenderLayer::Cutout => &mut out.cutout,
            ChunkRenderLayer::Translucent => &mut out.translucent,
        };

        let df = d as f32;
        let uf = u as f32;
        let vf = v as f32;
        let wf = w as f32;
        let hf = h as f32;

        // 4 CCW vertices for each face direction (facing outward)
        let positions: [[f32; 3]; 4] = match face_dir {
            0 => [
                // +Y
                [uf, df + 1.0, vf + hf],
                [uf + wf, df + 1.0, vf + hf],
                [uf + wf, df + 1.0, vf],
                [uf, df + 1.0, vf],
            ],
            1 => [
                // -Y
                [uf, df, vf],
                [uf + wf, df, vf],
                [uf + wf, df, vf + hf],
                [uf, df, vf + hf],
            ],
            2 => [
                // +Z
                [uf, vf, df + 1.0],
                [uf + wf, vf, df + 1.0],
                [uf + wf, vf + hf, df + 1.0],
                [uf, vf + hf, df + 1.0],
            ],
            3 => [
                // -Z
                [uf + wf, vf, df],
                [uf, vf, df],
                [uf, vf + hf, df],
                [uf + wf, vf + hf, df],
            ],
            4 => [
                // +X
                [df + 1.0, vf, uf + wf],
                [df + 1.0, vf, uf],
                [df + 1.0, vf + hf, uf],
                [df + 1.0, vf + hf, uf + wf],
            ],
            _ => [
                // -X
                [df, vf, uf],
                [df, vf, uf + wf],
                [df, vf + hf, uf + wf],
                [df, vf + hf, uf],
            ],
        };

        // Map block_id to a tile in the 4x4 atlas (UV sub-rect)
        let tile = ((key.block_id.saturating_sub(1)) % 16) as u32;
        let tx = (tile % 4) as f32 * 0.25;
        let ty = (tile / 4) as f32 * 0.25;
        let uvs = [
            [tx, ty + 0.249],
            [tx + 0.249, ty + 0.249],
            [tx + 0.249, ty],
            [tx, ty],
        ];

        let block_light = (key.light & 0x0F) * 17;
        let sky_light = ((key.light >> 4) & 0x0F) * 17;
        let color = 0xFFFF_FFFFu32;

        let base_idx = bucket.vertices.len() as u32;
        for i in 0..4 {
            bucket.vertices.push(ChunkVertex::pack(
                positions[i][0],
                positions[i][1],
                positions[i][2],
                face_dir,
                key.ao[i],
                uvs[i][0],
                uvs[i][1],
                color,
                block_light,
                sky_light,
                key.layer as u16,
            ));
        }

        // Flip triangulation diagonal when AO interpolation is smoother along (1,3)
        if (key.ao[0] as u16 + key.ao[2] as u16) > (key.ao[1] as u16 + key.ao[3] as u16) {
            bucket.indices.extend_from_slice(&[
                base_idx,
                base_idx + 1,
                base_idx + 2,
                base_idx,
                base_idx + 2,
                base_idx + 3,
            ]);
        } else {
            bucket.indices.extend_from_slice(&[
                base_idx + 1,
                base_idx + 2,
                base_idx + 3,
                base_idx + 1,
                base_idx + 3,
                base_idx,
            ]);
        }
    }
}
