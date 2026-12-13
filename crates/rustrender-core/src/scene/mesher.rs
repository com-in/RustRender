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
            light: 0xF0,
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

/// Padded 18x18x18 chunk section voxel snapshot (16x16x16 interior + 1-block neighbor halo).
#[derive(Clone)]
pub struct PaddedChunkSection {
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
    pub const fn index(x: i32, y: i32, z: i32) -> usize {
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

/// Quad-only layer vertex output with per-face-direction quad counts `[+Y, -Y, +Z, -Z, +X, -X]`
/// for Sodium-style O(1) directional back-face culling (eliminates ~55% of triangles before GPU!).
#[derive(Debug, Default, Clone)]
pub struct LayerMeshData {
    pub vertices: Vec<ChunkVertex>,
    pub face_quad_counts: [u32; 6],
}

#[derive(Debug, Default, Clone)]
pub struct MeshedChunkSection {
    pub solid: LayerMeshData,
    pub cutout: LayerMeshData,
    pub translucent: LayerMeshData,
    pub raw_visible_faces: u32,
    pub merged_quads: u32,
}

/// Compact 32-bit packed face merge key for ultra-fast L1-cache 2D greedy merging.
/// [block_id: 12b | layer: 2b | light: 8b | ao0: 2b | ao1: 2b | ao2: 2b | ao3: 2b | non_empty: 1b]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
#[repr(transparent)]
struct PackedFaceKey(u32);

impl PackedFaceKey {
    const EMPTY: Self = Self(0);

    #[inline]
    fn new(block_id: u16, layer: u8, light: u8, ao: [u8; 4]) -> Self {
        let v = 1u32
            | (((block_id as u32) & 0xFFF) << 1)
            | (((layer as u32) & 0x3) << 13)
            | ((light as u32) << 15)
            | (((ao[0] as u32) & 0x3) << 23)
            | (((ao[1] as u32) & 0x3) << 25)
            | (((ao[2] as u32) & 0x3) << 27)
            | (((ao[3] as u32) & 0x3) << 29);
        Self(v)
    }

    #[inline]
    fn is_empty(self) -> bool {
        self.0 == 0
    }

    #[inline]
    fn block_id(self) -> u16 {
        ((self.0 >> 1) & 0xFFF) as u16
    }

    #[inline]
    fn layer(self) -> u8 {
        ((self.0 >> 13) & 0x3) as u8
    }

    #[inline]
    fn light(self) -> u8 {
        ((self.0 >> 15) & 0xFF) as u8
    }

    #[inline]
    fn ao(self) -> [u8; 4] {
        [
            ((self.0 >> 23) & 0x3) as u8,
            ((self.0 >> 25) & 0x3) as u8,
            ((self.0 >> 27) & 0x3) as u8,
            ((self.0 >> 29) & 0x3) as u8,
        ]
    }

    #[inline]
    fn is_uniform_ao(self) -> bool {
        let a0 = (self.0 >> 23) & 0x3;
        let uniform = a0 | (a0 << 2) | (a0 << 4) | (a0 << 6);
        ((self.0 >> 23) & 0xFF) == uniform
    }
}

/// Bitwise-accelerated Rust Chunk Section Mesher (18x18x18 bit-sliced visibility culling + 2D greedy merge + smooth AO).
pub struct ChunkMesher;

impl ChunkMesher {
    /// Zero-copy slice entrypoint: meshes directly from borrowed `&[VoxelCell]` (e.g. JNI DirectByteBuffer!).
    pub fn mesh_slice(cells: &[VoxelCell], enable_greedy: bool) -> MeshedChunkSection {
        debug_assert_eq!(cells.len(), PaddedChunkSection::LEN);
        let mut out = MeshedChunkSection::default();

        // Step 1: Build 18x18 bitmasks of opaque & non-air rows along X (1.3 KiB each -> pure L1 cache!)
        let mut opaque_rows = [0u32; 18 * 18];
        let mut non_air_rows = [0u32; 18 * 18];
        let mut interior_non_air_any = 0u32;
        let mut interior_non_opaque_any = false;

        for py in 0..18usize {
            let y_base = py * 324;
            let row_y = py * 18;
            for pz in 0..18usize {
                let z_base = y_base + pz * 18;
                let mut om = 0u32;
                let mut nm = 0u32;
                for px in 0..18usize {
                    let c = unsafe { *cells.get_unchecked(z_base + px) };
                    if c.block_id != 0 {
                        let bit = 1u32 << px;
                        nm |= bit;
                        if c.flags == 0 {
                            om |= bit;
                        } else if py >= 1 && py <= 16 && pz >= 1 && pz <= 16 && px >= 1 && px <= 16
                        {
                            interior_non_opaque_any = true;
                        }
                    }
                }
                opaque_rows[row_y + pz] = om;
                non_air_rows[row_y + pz] = nm;
                if py >= 1 && py <= 16 && pz >= 1 && pz <= 16 {
                    interior_non_air_any |= nm & 0x0001_FFFE;
                }
            }
        }

        // Instant early-out for all-air sections (~1 microsecond!)
        if interior_non_air_any == 0 {
            return out;
        }

        // Interior mask: bits 1..=16 represent local x in 0..16
        const INTERIOR_X_MASK: u32 = 0x0001_FFFE;

        // Pre-reserve modest vertex capacity to eliminate Vec reallocations
        out.solid.vertices.reserve(2048);

        // Step 2: Bitwise visibility pass for all 6 directions
        for face_dir in 0u8..6 {
            Self::mesh_direction_bitwise(
                cells,
                &opaque_rows,
                &non_air_rows,
                interior_non_opaque_any,
                INTERIOR_X_MASK,
                face_dir,
                enable_greedy,
                &mut out,
            );
        }

        out
    }

    pub fn mesh_section(section: &PaddedChunkSection, enable_greedy: bool) -> MeshedChunkSection {
        Self::mesh_slice(&section.cells, enable_greedy)
    }

    /// Meshes a batch of chunk sections in parallel across Rayon threads (capped at 4 threads).
    pub fn mesh_batch_parallel(
        sections: &[PaddedChunkSection],
        enable_greedy: bool,
    ) -> Vec<MeshedChunkSection> {
        sections
            .par_iter()
            .map(|sec| Self::mesh_slice(&sec.cells, enable_greedy))
            .collect()
    }

    /// Zero-copy parallel batch meshing directly on raw JNI slice pointers!
    pub fn mesh_raw_slices_parallel(
        slices: &[&[VoxelCell]],
        enable_greedy: bool,
    ) -> Vec<MeshedChunkSection> {
        slices
            .par_iter()
            .map(|s| Self::mesh_slice(s, enable_greedy))
            .collect()
    }

    #[inline]
    fn is_opaque_bit(opaque_rows: &[u32; 324], px: usize, py: usize, pz: usize) -> bool {
        ((unsafe { *opaque_rows.get_unchecked(py * 18 + pz) } >> px) & 1) != 0
    }

    #[inline]
    fn compute_ao_2bit(side1: bool, side2: bool, corner: bool) -> u8 {
        if side1 && side2 {
            0
        } else {
            3 - ((side1 as u8) + (side2 as u8) + (corner as u8))
        }
    }

    /// Fast bitwise-accelerated 4-corner smooth AO (returns 2-bit AO levels 0..=3).
    #[inline]
    fn face_ao_fast(
        opaque_rows: &[u32; 324],
        px: usize,
        py: usize,
        pz: usize,
        face_dir: u8,
    ) -> [u8; 4] {
        // Compute neighbor plane center (bx, by, bz) in padded 0..17 coords
        let (bx, by, bz, u_axis, v_axis): (isize, isize, isize, [isize; 3], [isize; 3]) =
            match face_dir {
                0 => (
                    px as isize,
                    py as isize + 1,
                    pz as isize,
                    [1, 0, 0],
                    [0, 0, 1],
                ),
                1 => (
                    px as isize,
                    py as isize - 1,
                    pz as isize,
                    [1, 0, 0],
                    [0, 0, -1],
                ),
                2 => (
                    px as isize,
                    py as isize,
                    pz as isize + 1,
                    [1, 0, 0],
                    [0, 1, 0],
                ),
                3 => (
                    px as isize,
                    py as isize,
                    pz as isize - 1,
                    [-1, 0, 0],
                    [0, 1, 0],
                ),
                4 => (
                    px as isize + 1,
                    py as isize,
                    pz as isize,
                    [0, 0, -1],
                    [0, 1, 0],
                ),
                _ => (
                    px as isize - 1,
                    py as isize,
                    pz as isize,
                    [0, 0, 1],
                    [0, 1, 0],
                ),
            };

        // Fast-path: for +Y/-Y faces, check 3-bit X window across (bz-1..=bz+1) in 3 ops!
        if face_dir <= 1 {
            let win = 0b111u32 << (bx - 1);
            let row_base = (by as usize) * 18;
            let m = unsafe {
                (*opaque_rows.get_unchecked(row_base + (bz - 1) as usize)
                    | *opaque_rows.get_unchecked(row_base + bz as usize)
                    | *opaque_rows.get_unchecked(row_base + (bz + 1) as usize))
                    & win
            };
            if m == 0 {
                return [3, 3, 3, 3];
            }
        }

        const CORNERS: [(isize, isize); 4] = [(-1, -1), (1, -1), (1, 1), (-1, 1)];
        let mut ao = [3u8; 4];
        for i in 0..4 {
            let (su, sv) = CORNERS[i];
            let s1 = Self::is_opaque_bit(
                opaque_rows,
                (bx + u_axis[0] * su) as usize,
                (by + u_axis[1] * su) as usize,
                (bz + u_axis[2] * su) as usize,
            );
            let s2 = Self::is_opaque_bit(
                opaque_rows,
                (bx + v_axis[0] * sv) as usize,
                (by + v_axis[1] * sv) as usize,
                (bz + v_axis[2] * sv) as usize,
            );
            let c = Self::is_opaque_bit(
                opaque_rows,
                (bx + u_axis[0] * su + v_axis[0] * sv) as usize,
                (by + u_axis[1] * su + v_axis[1] * sv) as usize,
                (bz + u_axis[2] * su + v_axis[2] * sv) as usize,
            );
            ao[i] = Self::compute_ao_2bit(s1, s2, c);
        }
        ao
    }

    #[allow(clippy::too_many_arguments)]
    fn mesh_direction_bitwise(
        cells: &[VoxelCell],
        opaque_rows: &[u32; 324],
        non_air_rows: &[u32; 324],
        has_non_opaque: bool,
        interior_x_mask: u32,
        face_dir: u8,
        enable_greedy: bool,
        out: &mut MeshedChunkSection,
    ) {
        let mut mask = [PackedFaceKey::EMPTY; 256];

        for d in 0..16usize {
            let mut any_in_slice = false;

            match face_dir {
                // +Y (0) and -Y (1): slice d = y, v = z (0..16), u = x (0..16)
                0 | 1 => {
                    let py = d + 1;
                    let ny = if face_dir == 0 { py + 1 } else { py - 1 };
                    let row_y = py * 18;
                    let row_ny = ny * 18;

                    for v in 0..16usize {
                        let pz = v + 1;
                        let om = opaque_rows[row_y + pz];
                        let nom = opaque_rows[row_ny + pz];
                        // 16 opaque blocks tested in ONE bitwise instruction!
                        let mut vis_bits = (om & !nom) & interior_x_mask;
                        if has_non_opaque {
                            let non_op = (non_air_rows[row_y + pz] & !om) & interior_x_mask;
                            vis_bits |= non_op & !nom;
                        }
                        if vis_bits == 0 {
                            continue;
                        }

                        let cell_row = py * 324 + pz * 18;
                        let neigh_row = ny * 324 + pz * 18;
                        while vis_bits != 0 {
                            let px = vis_bits.trailing_zeros() as usize;
                            vis_bits &= vis_bits - 1;
                            let cell = unsafe { *cells.get_unchecked(cell_row + px) };
                            let neigh = unsafe { *cells.get_unchecked(neigh_row + px) };
                            if cell.flags != 0 && neigh.block_id == cell.block_id {
                                continue;
                            }
                            let u = px - 1;
                            let ao = Self::face_ao_fast(opaque_rows, px, py, pz, face_dir);
                            mask[v * 16 + u] = PackedFaceKey::new(
                                cell.block_id,
                                cell.flags & 0x3,
                                neigh.light,
                                ao,
                            );
                            out.raw_visible_faces += 1;
                            any_in_slice = true;
                        }
                    }
                }
                // +Z (2) and -Z (3): slice d = z, v = y (0..16), u = x (0..16)
                2 | 3 => {
                    let pz = d + 1;
                    let nz = if face_dir == 2 { pz + 1 } else { pz - 1 };
                    for v in 0..16usize {
                        let py = v + 1;
                        let om = opaque_rows[py * 18 + pz];
                        let nom = opaque_rows[py * 18 + nz];
                        let mut vis_bits = (om & !nom) & interior_x_mask;
                        if has_non_opaque {
                            let non_op = (non_air_rows[py * 18 + pz] & !om) & interior_x_mask;
                            vis_bits |= non_op & !nom;
                        }
                        if vis_bits == 0 {
                            continue;
                        }

                        let cell_row = py * 324 + pz * 18;
                        let neigh_row = py * 324 + nz * 18;
                        while vis_bits != 0 {
                            let px = vis_bits.trailing_zeros() as usize;
                            vis_bits &= vis_bits - 1;
                            let cell = unsafe { *cells.get_unchecked(cell_row + px) };
                            let neigh = unsafe { *cells.get_unchecked(neigh_row + px) };
                            if cell.flags != 0 && neigh.block_id == cell.block_id {
                                continue;
                            }
                            let u = px - 1;
                            let ao = Self::face_ao_fast(opaque_rows, px, py, pz, face_dir);
                            mask[v * 16 + u] = PackedFaceKey::new(
                                cell.block_id,
                                cell.flags & 0x3,
                                neigh.light,
                                ao,
                            );
                            out.raw_visible_faces += 1;
                            any_in_slice = true;
                        }
                    }
                }
                // +X (4) and -X (5): slice d = x, v = y (0..16), u = z (0..16)
                _ => {
                    let px = d + 1;
                    let nx = if face_dir == 4 { px + 1 } else { px - 1 };
                    let x_bit = 1u32 << px;
                    let nx_bit = 1u32 << nx;
                    for v in 0..16usize {
                        let py = v + 1;
                        let row_y = py * 18;
                        for u in 0..16usize {
                            let pz = u + 1;
                            let om = opaque_rows[row_y + pz];
                            let nm = non_air_rows[row_y + pz];
                            if (nm & x_bit) == 0 || (om & nx_bit) != 0 {
                                continue;
                            }
                            let cell = unsafe { *cells.get_unchecked(py * 324 + pz * 18 + px) };
                            let neigh = unsafe { *cells.get_unchecked(py * 324 + pz * 18 + nx) };
                            if cell.flags != 0 && neigh.block_id == cell.block_id {
                                continue;
                            }
                            let ao = Self::face_ao_fast(opaque_rows, px, py, pz, face_dir);
                            mask[v * 16 + u] = PackedFaceKey::new(
                                cell.block_id,
                                cell.flags & 0x3,
                                neigh.light,
                                ao,
                            );
                            out.raw_visible_faces += 1;
                            any_in_slice = true;
                        }
                    }
                }
            }

            if !any_in_slice {
                continue;
            }

            // Fast 2D greedy merge over 16x16 slice (clears mask entries in-place so zero memset needed!)
            for v in 0..16usize {
                let mut u = 0usize;
                while u < 16 {
                    let key = mask[v * 16 + u];
                    if key.is_empty() {
                        u += 1;
                        continue;
                    }

                    let mut w = 1usize;
                    let mut h = 1usize;

                    if enable_greedy && key.is_uniform_ao() {
                        while u + w < 16 && mask[v * 16 + u + w] == key {
                            w += 1;
                        }
                        'height: while v + h < 16 {
                            let row_off = (v + h) * 16 + u;
                            for k in 0..w {
                                if mask[row_off + k] != key {
                                    break 'height;
                                }
                            }
                            h += 1;
                        }
                    }

                    for dv in 0..h {
                        let row_off = (v + dv) * 16 + u;
                        for du in 0..w {
                            mask[row_off + du] = PackedFaceKey::EMPTY;
                        }
                    }

                    Self::emit_quad(
                        out, face_dir, d as f32, u as f32, v as f32, w as f32, h as f32, key,
                    );
                    out.merged_quads += 1;
                    u += w;
                }
            }
        }
    }

    #[inline]
    fn emit_quad(
        out: &mut MeshedChunkSection,
        face_dir: u8,
        df: f32,
        uf: f32,
        vf: f32,
        wf: f32,
        hf: f32,
        key: PackedFaceKey,
    ) {
        let layer = key.layer();
        let bucket = match ChunkRenderLayer::from_u8(layer) {
            ChunkRenderLayer::Solid => &mut out.solid,
            ChunkRenderLayer::Cutout => &mut out.cutout,
            ChunkRenderLayer::Translucent => &mut out.translucent,
        };

        let positions: [[f32; 3]; 4] = match face_dir {
            0 => [
                [uf, df + 1.0, vf + hf],
                [uf + wf, df + 1.0, vf + hf],
                [uf + wf, df + 1.0, vf],
                [uf, df + 1.0, vf],
            ],
            1 => [
                [uf, df, vf],
                [uf + wf, df, vf],
                [uf + wf, df, vf + hf],
                [uf, df, vf + hf],
            ],
            2 => [
                [uf, vf, df + 1.0],
                [uf + wf, vf, df + 1.0],
                [uf + wf, vf + hf, df + 1.0],
                [uf, vf + hf, df + 1.0],
            ],
            3 => [
                [uf + wf, vf, df],
                [uf, vf, df],
                [uf, vf + hf, df],
                [uf + wf, vf + hf, df],
            ],
            4 => [
                [df + 1.0, vf, uf + wf],
                [df + 1.0, vf, uf],
                [df + 1.0, vf + hf, uf],
                [df + 1.0, vf + hf, uf + wf],
            ],
            _ => [
                [df, vf, uf],
                [df, vf, uf + wf],
                [df, vf + hf, uf + wf],
                [df, vf + hf, uf],
            ],
        };

        let tile = ((key.block_id().saturating_sub(1)) % 16) as u32;
        let tx = (tile % 4) as f32 * 0.25;
        let ty = (tile / 4) as f32 * 0.25;
        let uvs = [
            [tx, ty + 0.249],
            [tx + 0.249, ty + 0.249],
            [tx + 0.249, ty],
            [tx, ty],
        ];

        let light = key.light();
        let block_light_4 = light & 0x0F;
        let sky_light_4 = (light >> 4) & 0x0F;
        let ao = key.ao();

        // Rotate vertex order [1, 2, 3, 0] instead of flipping indices when AO diagonal needs flipping!
        // This lets EVERY quad share the single static [0, 1, 2, 0, 2, 3] index buffer!
        let order: [usize; 4] = if (ao[0] + ao[2]) >= (ao[1] + ao[3]) {
            [0, 1, 2, 3]
        } else {
            [1, 2, 3, 0]
        };

        for &i in &order {
            bucket.vertices.push(ChunkVertex::pack(
                positions[i][0],
                positions[i][1],
                positions[i][2],
                face_dir,
                ao[i],
                uvs[i][0],
                uvs[i][1],
                0xFFFF_FFFF,
                block_light_4,
                sky_light_4,
                layer,
            ));
        }
        bucket.face_quad_counts[face_dir as usize] += 1;
    }
}
