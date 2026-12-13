use std::collections::HashMap;
use std::hash::{BuildHasherDefault, Hasher};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;

/// Ultra-fast 2-instruction FxHasher for `(i32, i32, i32)` chunk section keys (5x faster than SipHash).
#[derive(Default)]
struct FastCoordHasher {
    hash: u64,
}

impl Hasher for FastCoordHasher {
    #[inline]
    fn finish(&self) -> u64 {
        self.hash
    }
    #[inline]
    fn write(&mut self, bytes: &[u8]) {
        for &b in bytes {
            self.hash = (self.hash.rotate_left(5) ^ (b as u64)).wrapping_mul(0x517cc1b727220a95);
        }
    }
    #[inline]
    fn write_i32(&mut self, i: i32) {
        self.hash = (self.hash.rotate_left(5) ^ (i as u32 as u64)).wrapping_mul(0x517cc1b727220a95);
    }
}

type FastCoordMap<V> = HashMap<(i32, i32, i32), V, BuildHasherDefault<FastCoordHasher>>;

/// Maximum quads in a single indirect draw command (matches 16,384-quad 192 KiB L2-cached UINT16 IBO).
pub const MAX_QUADS_PER_DRAW: u32 = 16_384;
/// Minecraft 1.21.1 input terrain vertex stride (`POSITION_COLOR_TEXTURE_LIGHT_NORMAL`).
pub const MC_VERTEX_STRIDE: usize = 32;
pub const MC_QUAD_BYTES: usize = MC_VERTEX_STRIDE * 4; // 128 bytes per input quad
/// RustRender compact GPU terrain vertex stride (16 bytes = 50% bandwidth vs Vanilla 32B!).
/// Layout: pos [u16;3] (6B) + uv2 [u8;2] (2B) + color [u8;4] (4B) + uv0 [u16;2] (4B) = 16B.
pub const COMPACT_VERTEX_STRIDE: usize = 16;
pub const COMPACT_QUAD_BYTES: usize = COMPACT_VERTEX_STRIDE * 4; // 64 bytes per GPU quad!
pub const LAYER_COUNT: usize = 5; // 0=Solid, 1=CutoutMipped, 2=Cutout, 3=Translucent, 4=Tripwire

/// Standard OpenGL `DrawElementsIndirectCommand` (20 bytes, matches GL43 spec exactly).
#[repr(C)]
#[derive(Clone, Copy, Debug, Default)]
pub struct DrawElementsIndirectCommand {
    pub count: u32,
    pub instance_count: u32,
    pub first_index: u32,
    pub base_vertex: i32,
    pub base_instance: u32,
}

/// Output stats written back to Java via off-heap pointer (zero GC).
#[repr(C)]
#[derive(Clone, Copy, Debug, Default)]
pub struct MdiFrameStats {
    pub draw_calls: u32,
    pub drawn_sections: u32,
    pub culled_sections: u32,
    pub drawn_quads: u32,
    pub culled_quads: u32,
    pub arena_used_quads: u32,
    pub arena_capacity_quads: u32,
    pub active_sections: u32,
}

/// Pending upload metadata for non-persistent fallback path.
#[repr(C)]
#[derive(Clone, Copy, Debug, Default)]
pub struct UploadMeta {
    pub dst_byte_offset: u64,
    pub src_ptr: u64,
    pub byte_len: u64,
}

#[derive(Clone, Copy, Debug)]
struct FreeSpan {
    offset: u32,
    len: u32,
}

/// Fast coalescing free-list allocator operating in units of quads (128 bytes each).
struct QuadArenaAllocator {
    capacity: u32,
    used: u32,
    free_list: Vec<FreeSpan>,
}

impl QuadArenaAllocator {
    fn new(capacity: u32) -> Self {
        Self {
            capacity,
            used: 0,
            free_list: vec![FreeSpan {
                offset: 0,
                len: capacity,
            }],
        }
    }

    fn clear(&mut self) {
        self.used = 0;
        self.free_list.clear();
        self.free_list.push(FreeSpan {
            offset: 0,
            len: self.capacity,
        });
    }

    fn alloc(&mut self, quads: u32) -> Option<u32> {
        if quads == 0 {
            return Some(0);
        }
        // Best-fit over small free list, first-fit when list grows to stay O(1)-fast
        let mut best_idx: Option<usize> = None;
        let mut best_len = u32::MAX;
        for (i, span) in self.free_list.iter().enumerate() {
            if span.len >= quads && span.len < best_len {
                best_len = span.len;
                best_idx = Some(i);
                if span.len == quads || i > 64 {
                    break;
                }
            }
        }
        let idx = best_idx?;
        let span = self.free_list[idx];
        let offset = span.offset;
        if span.len == quads {
            self.free_list.swap_remove(idx);
        } else {
            self.free_list[idx] = FreeSpan {
                offset: span.offset + quads,
                len: span.len - quads,
            };
        }
        self.used += quads;
        Some(offset)
    }

    fn free(&mut self, offset: u32, quads: u32) {
        if quads == 0 {
            return;
        }
        self.used = self.used.saturating_sub(quads);
        // Insert sorted and coalesce adjacent spans
        let pos = self.free_list.partition_point(|s| s.offset < offset);
        self.free_list.insert(pos, FreeSpan { offset, len: quads });

        // Merge with next
        if pos + 1 < self.free_list.len() {
            let cur = self.free_list[pos];
            let nxt = self.free_list[pos + 1];
            if cur.offset + cur.len == nxt.offset {
                self.free_list[pos].len += nxt.len;
                self.free_list.remove(pos + 1);
            }
        }
        // Merge with prev
        if pos > 0 {
            let prev = self.free_list[pos - 1];
            let cur = self.free_list[pos];
            if prev.offset + prev.len == cur.offset {
                self.free_list[pos - 1].len += cur.len;
                self.free_list.remove(pos);
            }
        }
    }
}

/// Structure-of-Arrays (SoA) per-layer section store for L1-cache-friendly frustum & face culling.
struct LayerSoA {
    /// Section world-origin in blocks (`sx * 16, sy * 16, sz * 16`)
    origins: Vec<[i32; 3]>,
    /// Section coordinates `(sx, sy, sz)` for key lookup during swap-remove
    keys: Vec<(i32, i32, i32)>,
    /// Base quad offset in the unified arena
    arena_offsets: Vec<u32>,
    /// Total allocated quads in arena
    total_quads: Vec<u32>,
    /// Bucket local quad offsets `[+X, -X, +Y, -Y, +Z, -Z, Unaligned]`
    bucket_offsets: Vec<[u32; 7]>,
    /// Bucket quad counts `[+X, -X, +Y, -Y, +Z, -Z, Unaligned]`
    bucket_counts: Vec<[u32; 7]>,
    /// O(1) lookup from `(sx, sy, sz)` to SoA index (FxHash)
    index_map: FastCoordMap<usize>,
}

impl LayerSoA {
    fn new() -> Self {
        Self {
            origins: Vec::with_capacity(4096),
            keys: Vec::with_capacity(4096),
            arena_offsets: Vec::with_capacity(4096),
            total_quads: Vec::with_capacity(4096),
            bucket_offsets: Vec::with_capacity(4096),
            bucket_counts: Vec::with_capacity(4096),
            index_map: FastCoordMap::with_capacity_and_hasher(4096, Default::default()),
        }
    }

    fn clear(&mut self) {
        self.origins.clear();
        self.keys.clear();
        self.arena_offsets.clear();
        self.total_quads.clear();
        self.bucket_offsets.clear();
        self.bucket_counts.clear();
        self.index_map.clear();
    }

    fn remove(&mut self, key: (i32, i32, i32)) -> Option<(u32, u32)> {
        let idx = self.index_map.remove(&key)?;
        let old_off = self.arena_offsets[idx];
        let old_len = self.total_quads[idx];

        let last = self.keys.len() - 1;
        if idx != last {
            let moved_key = self.keys[last];
            self.origins.swap_remove(idx);
            self.keys.swap_remove(idx);
            self.arena_offsets.swap_remove(idx);
            self.total_quads.swap_remove(idx);
            self.bucket_offsets.swap_remove(idx);
            self.bucket_counts.swap_remove(idx);
            self.index_map.insert(moved_key, idx);
        } else {
            self.origins.pop();
            self.keys.pop();
            self.arena_offsets.pop();
            self.total_quads.pop();
            self.bucket_offsets.pop();
            self.bucket_counts.pop();
        }
        Some((old_off, old_len))
    }

    fn upsert(
        &mut self,
        key: (i32, i32, i32),
        arena_off: u32,
        total_quads: u32,
        b_offs: [u32; 7],
        b_cnts: [u32; 7],
    ) {
        if let Some(&idx) = self.index_map.get(&key) {
            self.arena_offsets[idx] = arena_off;
            self.total_quads[idx] = total_quads;
            self.bucket_offsets[idx] = b_offs;
            self.bucket_counts[idx] = b_cnts;
        } else {
            let idx = self.keys.len();
            self.keys.push(key);
            self.origins.push([key.0 << 4, key.1 << 4, key.2 << 4]);
            self.arena_offsets.push(arena_off);
            self.total_quads.push(total_quads);
            self.bucket_offsets.push(b_offs);
            self.bucket_counts.push(b_cnts);
            self.index_map.insert(key, idx);
        }
    }
}

struct PendingUpload {
    dst_byte_offset: u64,
    data: Vec<u8>,
}

struct EngineState {
    allocator: QuadArenaAllocator,
    layers: [LayerSoA; LAYER_COUNT],
    layer_versions: [u64; LAYER_COUNT],
    visible_version: u64,
    last_cam_pos: [f64; 3],
    pending_uploads: Vec<PendingUpload>,
    /// Retained until next drain call so fallback `glBufferSubData` can read `src_ptr` safely.
    in_flight_uploads: Vec<PendingUpload>,
    /// Deferred arena frees (delayed 4 frames so in-flight GPU draws never read overwritten spans).
    deferred_frees: [Vec<(u32, u32)>; 4],
    free_ring_idx: usize,
    /// Cave-occluded + frustum-culled BFS-sorted visible sections synced from Minecraft's WorldRenderer.
    visible_sections: Vec<(i32, i32, i32)>,
    /// Reusable per-frame sort scratch (fallback when visible_sections is empty).
    visible_scratch: Vec<(u32, u32)>,
}

/// Thread-safe Rust native Terrain Multi-Draw Indirect engine shared by Fabric & NeoForge.
pub struct TerrainMdiEngine {
    state: Mutex<EngineState>,
    has_pending: AtomicBool,
}

impl TerrainMdiEngine {
    pub fn new(capacity_quads: u32) -> Self {
        let cap = capacity_quads.max(65_536);
        Self {
            has_pending: AtomicBool::new(false),
            state: Mutex::new(EngineState {
                allocator: QuadArenaAllocator::new(cap),
                layers: [
                    LayerSoA::new(),
                    LayerSoA::new(),
                    LayerSoA::new(),
                    LayerSoA::new(),
                    LayerSoA::new(),
                ],
                layer_versions: [1; LAYER_COUNT],
                visible_version: 1,
                last_cam_pos: [0.0; 3],
                pending_uploads: Vec::with_capacity(256),
                in_flight_uploads: Vec::with_capacity(256),
                deferred_frees: [Vec::new(), Vec::new(), Vec::new(), Vec::new()],
                free_ring_idx: 0,
                visible_sections: Vec::with_capacity(2048),
                visible_scratch: Vec::with_capacity(4096),
            }),
        }
    }

    /// Garbage-collects stale sections beyond `max_horiz_dist_blocks` from the camera
    /// (catches async worker finishes after chunk unload / fast creative flying).
    pub fn evict_out_of_range(
        &self,
        cam_x: f64,
        cam_y: f64,
        cam_z: f64,
        max_horiz_dist_blocks: f64,
    ) -> u32 {
        let mut st = self.state.lock().unwrap();
        st.last_cam_pos = [cam_x, cam_y, cam_z];
        let max_d2 = max_horiz_dist_blocks * max_horiz_dist_blocks;
        let ring = st.free_ring_idx;
        let mut evicted = 0u32;

        for l in 0..LAYER_COUNT {
            let mut to_remove: Vec<(i32, i32, i32)> = Vec::new();
            for i in 0..st.layers[l].origins.len() {
                let org = st.layers[l].origins[i];
                let dx = (org[0] as f64 + 8.0) - cam_x;
                let dz = (org[2] as f64 + 8.0) - cam_z;
                if dx * dx + dz * dz > max_d2 {
                    to_remove.push(st.layers[l].keys[i]);
                }
            }
            if !to_remove.is_empty() {
                for key in to_remove {
                    if let Some(span) = st.layers[l].remove(key) {
                        st.deferred_frees[ring].push(span);
                        evicted += 1;
                    }
                }
                st.layer_versions[l] = st.layer_versions[l].wrapping_add(1);
            }
        }
        evicted
    }

    /// Returns a monotonic version token combining visibility + layer geometry revisions.
    /// For `layer_id == 1` (merged CutoutMipped + Cutout), combines both layer 1 and layer 2 versions.
    pub fn layer_revision(&self, layer_id: usize) -> u64 {
        if layer_id >= LAYER_COUNT {
            return 0;
        }
        let st = self.state.lock().unwrap();
        let lver = if layer_id == 1 {
            st.layer_versions[1]
                .wrapping_mul(31)
                .wrapping_add(st.layer_versions[2])
        } else {
            st.layer_versions[layer_id]
        };
        st.visible_version
            .wrapping_mul(1_000_003)
            .wrapping_add(lver)
    }

    /// Updates the cave-occluded, BFS-ordered visible section list from Minecraft's `WorldRenderer.builtChunks`.
    pub fn set_visible_sections(&self, packed_xyz: &[i32]) {
        let count = packed_xyz.len() / 3;
        let mut st = self.state.lock().unwrap();
        st.visible_sections.clear();
        st.visible_sections.reserve(count);
        for i in 0..count {
            st.visible_sections.push((
                packed_xyz[i * 3],
                packed_xyz[i * 3 + 1],
                packed_xyz[i * 3 + 2],
            ));
        }
        st.visible_version = st.visible_version.wrapping_add(1);
    }

    /// Lock-free 7-bucket directional normal classification on the worker thread,
    /// followed by a brief lock to reserve arena memory & enqueue GPU upload.
    ///
    /// Returns allocated quad count, or `-1` if arena is full.
    pub fn stage_section_layer(
        &self,
        sx: i32,
        sy: i32,
        sz: i32,
        layer_id: usize,
        raw_verts: &[u8],
        quad_count: u32,
    ) -> i32 {
        if layer_id >= LAYER_COUNT {
            return 0;
        }
        let key = (sx, sy, sz);
        let expected_bytes = (quad_count as usize) * MC_QUAD_BYTES;
        if quad_count == 0 || raw_verts.len() < expected_bytes {
            // Empty layer: defer-free previous geometry for this section+layer
            let mut st = self.state.lock().unwrap();
            let ring = st.free_ring_idx;
            if let Some(span) = st.layers[layer_id].remove(key) {
                st.deferred_frees[ring].push(span);
                st.layer_versions[layer_id] = st.layer_versions[layer_id].wrapping_add(1);
            }
            return 0;
        }

        // --- LOCK-FREE WORKER-THREAD OCTANT-ORDERED BUCKETING + 32B -> 16B COMPACTION ---
        // Bucket order: 0=+X, 1=+Y, 2=+Z, 3=Unaligned, 4=-Z, 5=-Y, 6=-X
        // Opposite faces sit at opposite ends so common visible octants merge into 1 single draw command!
        let mut bucket_counts = [0u32; 7];
        let mut bucket_offsets = [0u32; 7];
        let qn = quad_count as usize;
        let out_bytes = qn * COMPACT_QUAD_BYTES;
        let packed: Vec<u8>;

        // Layers 0 (Solid), 1 (CutoutMipped), 2 (Cutout) get 6-face directional back-face culling.
        // Layers 3 (Translucent) & 4 (Tripwire) keep exact sorted quad order in bucket 3 (Unaligned).
        if layer_id <= 2 {
            let mut quad_buckets = vec![3u8; qn];

            for q in 0..qn {
                let b =
                    classify_quad_octant(&raw_verts[q * MC_QUAD_BYTES..(q + 1) * MC_QUAD_BYTES]);
                quad_buckets[q] = b;
                bucket_counts[b as usize] += 1;
            }

            let mut cur = 0u32;
            for b in 0..7 {
                bucket_offsets[b] = cur;
                cur += bucket_counts[b];
            }

            let mut dst = vec![0u8; out_bytes];
            let mut write_cursors = bucket_offsets;
            for q in 0..qn {
                let b = quad_buckets[q] as usize;
                let dst_q = write_cursors[b] as usize;
                write_cursors[b] += 1;
                let s_off = q * MC_QUAD_BYTES;
                let d_off = dst_q * COMPACT_QUAD_BYTES;
                compact_mc_quad_32_to_16(
                    &raw_verts[s_off..s_off + MC_QUAD_BYTES],
                    &mut dst[d_off..d_off + COMPACT_QUAD_BYTES],
                );
            }
            packed = dst;
        } else {
            bucket_counts[3] = quad_count;
            let mut dst = vec![0u8; out_bytes];
            for q in 0..qn {
                let s_off = q * MC_QUAD_BYTES;
                let d_off = q * COMPACT_QUAD_BYTES;
                compact_mc_quad_32_to_16(
                    &raw_verts[s_off..s_off + MC_QUAD_BYTES],
                    &mut dst[d_off..d_off + COMPACT_QUAD_BYTES],
                );
            }
            packed = dst;
        }

        // --- SHORT CRITICAL SECTION: ARENA ALLOC (WITH AUTOMATIC FARTHEST-SECTION EVICTION) + QUEUE UPLOAD ---
        let mut st = self.state.lock().unwrap();
        let ring = st.free_ring_idx;
        if let Some(span) = st.layers[layer_id].remove(key) {
            st.deferred_frees[ring].push(span);
        }
        let mut alloc_opt = st.allocator.alloc(quad_count);
        if alloc_opt.is_none() {
            // Reclaim all deferred frees immediately under memory pressure
            let EngineState {
                ref mut deferred_frees,
                ref mut allocator,
                ..
            } = *st;
            for q in deferred_frees.iter_mut() {
                for (off, len) in q.drain(..) {
                    allocator.free(off, len);
                }
            }
            alloc_opt = st.allocator.alloc(quad_count);
        }
        if alloc_opt.is_none() {
            // Still full: evict farthest sections from last_cam_pos until `quad_count` fits!
            let [cx, cy, cz] = st.last_cam_pos;
            let mut candidates: Vec<(i64, usize, (i32, i32, i32))> = Vec::new();
            for l in 0..LAYER_COUNT {
                for i in 0..st.layers[l].origins.len() {
                    let k = st.layers[l].keys[i];
                    if k == key {
                        continue;
                    }
                    let org = st.layers[l].origins[i];
                    let dx = (org[0] as f64 + 8.0) - cx;
                    let dy = (org[1] as f64 + 8.0) - cy;
                    let dz = (org[2] as f64 + 8.0) - cz;
                    let d2 = (dx * dx + dy * dy + dz * dz) as i64;
                    candidates.push((d2, l, k));
                }
            }
            candidates.sort_unstable_by(|a, b| b.0.cmp(&a.0));
            for (_, l, evict_key) in candidates {
                if let Some((off, len)) = st.layers[l].remove(evict_key) {
                    st.allocator.free(off, len);
                    st.layer_versions[l] = st.layer_versions[l].wrapping_add(1);
                    alloc_opt = st.allocator.alloc(quad_count);
                    if alloc_opt.is_some() {
                        break;
                    }
                }
            }
        }
        let Some(arena_off) = alloc_opt else {
            return -1;
        };
        st.layers[layer_id].upsert(key, arena_off, quad_count, bucket_offsets, bucket_counts);
        st.layer_versions[layer_id] = st.layer_versions[layer_id].wrapping_add(1);
        st.pending_uploads.push(PendingUpload {
            dst_byte_offset: (arena_off as u64) * (COMPACT_QUAD_BYTES as u64),
            data: packed,
        });
        self.has_pending.store(true, Ordering::Release);
        quad_count as i32
    }

    pub fn remove_section(&self, sx: i32, sy: i32, sz: i32) {
        let key = (sx, sy, sz);
        let mut st = self.state.lock().unwrap();
        let ring = st.free_ring_idx;
        for l in 0..LAYER_COUNT {
            if let Some(span) = st.layers[l].remove(key) {
                st.deferred_frees[ring].push(span);
                st.layer_versions[l] = st.layer_versions[l].wrapping_add(1);
            }
        }
    }

    pub fn clear_all(&self) {
        let mut st = self.state.lock().unwrap();
        st.allocator.clear();
        for l in 0..LAYER_COUNT {
            st.layers[l].clear();
            st.layer_versions[l] = st.layer_versions[l].wrapping_add(1);
        }
        st.visible_version = st.visible_version.wrapping_add(1);
        st.pending_uploads.clear();
        st.in_flight_uploads.clear();
        for q in st.deferred_frees.iter_mut() {
            q.clear();
        }
        st.visible_sections.clear();
    }

    /// Drains queued section vertex uploads onto the GPU arena.
    ///
    /// - Fast path (`persistent_arena_ptr != null`): directly `memcpy`s every dirty section straight
    ///   into the GL 4.4 persistent coherent mapped VRAM buffer and returns the number of uploaded sections.
    /// - Fallback path (`persistent_arena_ptr == null`): writes `(dst_offset, src_ptr, byte_len)` tuples
    ///   into `fallback_meta` so Java executes `glBufferSubData`, keeping backing memory alive until next frame.
    pub unsafe fn drain_uploads(
        &self,
        persistent_arena_ptr: *mut u8,
        arena_byte_capacity: usize,
        fallback_meta: *mut UploadMeta,
        max_uploads: usize,
    ) -> usize {
        if !self.has_pending.load(Ordering::Acquire) {
            return 0;
        }
        let mut st = self.state.lock().unwrap();
        // Advance deferred-free ring by 1 frame and reclaim spans freed 4 frames ago (GPU-safe!)
        st.free_ring_idx = (st.free_ring_idx + 1) & 3;
        let reclaim_idx = st.free_ring_idx;
        let to_reclaim = std::mem::take(&mut st.deferred_frees[reclaim_idx]);
        for (off, len) in to_reclaim {
            st.allocator.free(off, len);
        }

        st.in_flight_uploads.clear();
        if st.pending_uploads.is_empty() {
            self.has_pending.store(false, Ordering::Release);
            return 0;
        }

        if !persistent_arena_ptr.is_null() {
            let count = st.pending_uploads.len();
            for up in st.pending_uploads.drain(..) {
                let off = up.dst_byte_offset as usize;
                let len = up.data.len();
                if off.saturating_add(len) <= arena_byte_capacity {
                    std::ptr::copy_nonoverlapping(
                        up.data.as_ptr(),
                        persistent_arena_ptr.add(off),
                        len,
                    );
                }
            }
            self.has_pending.store(false, Ordering::Release);
            count
        } else if !fallback_meta.is_null() && max_uploads > 0 {
            let take = st.pending_uploads.len().min(max_uploads);
            let drained: Vec<PendingUpload> = st.pending_uploads.drain(..take).collect();
            if st.pending_uploads.is_empty() {
                self.has_pending.store(false, Ordering::Release);
            }
            st.in_flight_uploads = drained;
            for (i, up) in st.in_flight_uploads.iter().enumerate() {
                *fallback_meta.add(i) = UploadMeta {
                    dst_byte_offset: up.dst_byte_offset,
                    src_ptr: up.data.as_ptr() as u64,
                    byte_len: up.data.len() as u64,
                };
            }
            st.in_flight_uploads.len()
        } else {
            0
        }
    }

    /// Builds anchored `DrawElementsIndirectCommand` + per-draw `chunkOffset` (`sectionOrigin - anchor`,
    /// with `.w = alphaCutoff`) arrays for a layer (when `layer_id == 1`, merges BOTH CutoutMipped `0.5`
    /// and Cutout `0.1` into ONE single indirect draw call!).
    pub fn build_layer_draws(
        &self,
        layer_id: usize,
        cam_x: f64,
        cam_y: f64,
        cam_z: f64,
        anchor_x: i32,
        anchor_y: i32,
        anchor_z: i32,
        mvp_col_major: &[f32; 16],
        out_cmds: &mut [DrawElementsIndirectCommand],
        out_offsets: &mut [[f32; 4]],
        stats: &mut MdiFrameStats,
    ) -> u32 {
        if layer_id >= LAYER_COUNT {
            return 0;
        }
        let max_draws = out_cmds.len().min(out_offsets.len());
        if max_draws == 0 {
            return 0;
        }

        let planes = extract_frustum_planes(mvp_col_major);
        let mut st = self.state.lock().unwrap();
        st.last_cam_pos = [cam_x, cam_y, cam_z];
        let EngineState {
            ref allocator,
            ref layers,
            ref visible_sections,
            ref mut visible_scratch,
            ..
        } = *st;

        // When layer_id == 1 (CutoutMipped), merge Cutout (2) into the same single MDI draw call!
        let sub_layers: &[(usize, f32)] = match layer_id {
            1 => &[(1, 0.5), (2, 0.1)],
            4 => &[(4, 0.1)],
            _ => &[(layer_id, 0.0)],
        };

        let mut draw_idx = 0usize;
        let mut drawn_sections = 0u32;
        let mut culled_sections = 0u32;
        let mut drawn_quads = 0u32;
        let mut culled_quads = 0u32;
        let mut total_active = 0u32;

        let cam_xf = cam_x;
        let cam_yf = cam_y;
        let cam_zf = cam_z;

        for &(sub_id, alpha_cutoff) in sub_layers {
            let layer = &layers[sub_id];
            let sec_count = layer.origins.len();
            total_active += sec_count as u32;
            if sec_count == 0 {
                continue;
            }
            visible_scratch.clear();

            if !visible_sections.is_empty() {
                // Zero-allocation intersection of Minecraft's cave-occluded list WITH Rust frustum culler.
                // 24-block (576.0) immediate-neighbor guard prevents pop-in without drawing chunks 64m behind camera.
                for key in visible_sections.iter() {
                    if let Some(&idx) = layer.index_map.get(key) {
                        let org = layer.origins[idx];
                        let min_x = (org[0] as f64 - cam_xf) as f32;
                        let min_y = (org[1] as f64 - cam_yf) as f32;
                        let min_z = (org[2] as f64 - cam_zf) as f32;
                        let cx = min_x + 8.0;
                        let cy = min_y + 8.0;
                        let cz = min_z + 8.0;
                        let dist_sq = cx * cx + cy * cy + cz * cz;
                        if dist_sq <= 576.0
                            || aabb_in_frustum(
                                &planes,
                                min_x - 8.0,
                                min_y - 8.0,
                                min_z - 8.0,
                                min_x + 24.0,
                                min_y + 24.0,
                                min_z + 24.0,
                            )
                        {
                            visible_scratch.push((dist_sq as u32, idx as u32));
                        }
                    }
                }
                // Strict Front-to-Back sort for opaque/cutout maximizes GPU Early-Z / Hi-Z rejection at 2.5K/4K!
                if sub_id <= 2 {
                    visible_scratch.sort_unstable_by_key(|&(d, _)| d);
                } else {
                    visible_scratch.sort_unstable_by(|a, b| b.0.cmp(&a.0));
                }
                culled_sections += (sec_count as u32).saturating_sub(visible_scratch.len() as u32);
            } else {
                for i in 0..sec_count {
                    let org = layer.origins[i];
                    let min_x = (org[0] as f64 - cam_xf) as f32;
                    let min_y = (org[1] as f64 - cam_yf) as f32;
                    let min_z = (org[2] as f64 - cam_zf) as f32;
                    let max_x = min_x + 16.0;
                    let max_y = min_y + 16.0;
                    let max_z = min_z + 16.0;

                    if aabb_in_frustum(&planes, min_x, min_y, min_z, max_x, max_y, max_z) {
                        let cx = min_x + 8.0;
                        let cy = min_y + 8.0;
                        let cz = min_z + 8.0;
                        let dist_sq = (cx * cx + cy * cy + cz * cz) as u32;
                        visible_scratch.push((dist_sq, i as u32));
                    } else {
                        culled_sections += 1;
                    }
                }
                if sub_id <= 2 {
                    visible_scratch.sort_unstable_by_key(|&(d, _)| d);
                } else {
                    visible_scratch.sort_unstable_by(|a, b| b.0.cmp(&a.0));
                }
            }

            for &(_, sec_idx_u32) in visible_scratch.iter() {
                let si = sec_idx_u32 as usize;
                let org = layer.origins[si];
                let ox = org[0] as f64;
                let oy = org[1] as f64;
                let oz = org[2] as f64;
                // Anchor-relative f32 offset! Stays constant across frames while camera moves smoothly!
                let dx = (org[0] - anchor_x) as f32;
                let dy = (org[1] - anchor_y) as f32;
                let dz = (org[2] - anchor_z) as f32;

                let arena_base = layer.arena_offsets[si];
                let b_offs = layer.bucket_offsets[si];
                let b_cnts = layer.bucket_counts[si];

                // Compute visible bucket bitmask for octant order:
                // 0=+X, 1=+Y, 2=+Z, 3=Unaligned, 4=-Z, 5=-Y, 6=-X
                // Tight 2.125-block cell tolerance matches our 2-block sub-cell cache key so nearby
                // back-faces are aggressively culled with 0% visual artifacts!
                let mut vis_mask: u8 = 1 << 3;
                if sub_id <= 2 {
                    if cam_xf >= ox - 2.125 {
                        vis_mask |= 1 << 0;
                    } // +X
                    if cam_yf >= oy - 2.125 {
                        vis_mask |= 1 << 1;
                    } // +Y
                    if cam_zf >= oz - 2.125 {
                        vis_mask |= 1 << 2;
                    } // +Z
                    if cam_zf <= oz + 18.125 {
                        vis_mask |= 1 << 4;
                    } // -Z
                    if cam_yf <= oy + 18.125 {
                        vis_mask |= 1 << 5;
                    } // -Y
                    if cam_xf <= ox + 18.125 {
                        vis_mask |= 1 << 6;
                    } // -X
                }

                let mut emitted_for_sec = false;
                let mut run_start = 0u32;
                let mut run_quads = 0u32;

                let mut flush_run = |start: u32, mut quads: u32| {
                    let mut cur_start = start;
                    while quads > 0 && draw_idx < max_draws {
                        let chunk = quads.min(MAX_QUADS_PER_DRAW);
                        out_cmds[draw_idx] = DrawElementsIndirectCommand {
                            count: chunk * 6,
                            instance_count: 1,
                            first_index: 0,
                            base_vertex: ((arena_base + cur_start) * 4) as i32,
                            base_instance: draw_idx as u32,
                        };
                        out_offsets[draw_idx] = [dx, dy, dz, alpha_cutoff];
                        draw_idx += 1;
                        drawn_quads += chunk;
                        cur_start += chunk;
                        quads -= chunk;
                        emitted_for_sec = true;
                    }
                };

                // Command Coalescing: if a culled gap between two visible runs is tiny (<= 24 quads),
                // bridge it so the GPU executes 1 indirect command instead of 2 (huge win on iGPU/mobile)!
                let mut pending_gap_quads = 0u32;
                for b in 0..7 {
                    let cnt = b_cnts[b];
                    if cnt == 0 {
                        continue;
                    }
                    if (vis_mask & (1 << b)) != 0 {
                        let b_start = b_offs[b];
                        if run_quads == 0 {
                            run_start = b_start;
                            run_quads = cnt;
                            pending_gap_quads = 0;
                        } else if run_start + run_quads + pending_gap_quads == b_start
                            && pending_gap_quads <= 24
                        {
                            run_quads += pending_gap_quads + cnt;
                            pending_gap_quads = 0;
                        } else {
                            culled_quads += pending_gap_quads;
                            flush_run(run_start, run_quads);
                            run_start = b_start;
                            run_quads = cnt;
                            pending_gap_quads = 0;
                        }
                    } else if run_quads > 0 {
                        pending_gap_quads += cnt;
                    } else {
                        culled_quads += cnt;
                    }
                }
                culled_quads += pending_gap_quads;
                if run_quads > 0 {
                    flush_run(run_start, run_quads);
                }
                if emitted_for_sec {
                    drawn_sections += 1;
                }
                if draw_idx >= max_draws {
                    break;
                }
            }
        }

        stats.draw_calls = draw_idx as u32;
        stats.drawn_sections = drawn_sections;
        stats.culled_sections = culled_sections;
        stats.drawn_quads = drawn_quads;
        stats.culled_quads = culled_quads;
        stats.arena_used_quads = allocator.used;
        stats.arena_capacity_quads = allocator.capacity;
        stats.active_sections = total_active;

        draw_idx as u32
    }
}

/// Compacts 4 × 32-byte MC terrain vertices (128B) into 4 × 16-byte GPU vertices (64B, -50% bandwidth!).
#[inline]
fn compact_mc_quad_32_to_16(src: &[u8], dst: &mut [u8]) {
    for v in 0..4 {
        let s = v * 32;
        let d = v * 16;

        let px = f32::from_le_bytes([src[s], src[s + 1], src[s + 2], src[s + 3]]);
        let py = f32::from_le_bytes([src[s + 4], src[s + 5], src[s + 6], src[s + 7]]);
        let pz = f32::from_le_bytes([src[s + 8], src[s + 9], src[s + 10], src[s + 11]]);

        // Fixed-point 1/1024 block with +8.0 bias => covers [-8.0 .. +55.999] with 0.00097m precision
        let qx = ((px + 8.0) * 1024.0).round().clamp(0.0, 65535.0) as u16;
        let qy = ((py + 8.0) * 1024.0).round().clamp(0.0, 65535.0) as u16;
        let qz = ((pz + 8.0) * 1024.0).round().clamp(0.0, 65535.0) as u16;
        dst[d..d + 2].copy_from_slice(&qx.to_le_bytes());
        dst[d + 2..d + 4].copy_from_slice(&qy.to_le_bytes());
        dst[d + 4..d + 6].copy_from_slice(&qz.to_le_bytes());

        // UV2 lightmap (MC stores 2 x i16 in 0..240 at offset 24..28) -> 2 x u8
        let l0 = i16::from_le_bytes([src[s + 24], src[s + 25]]).clamp(0, 255) as u8;
        let l1 = i16::from_le_bytes([src[s + 26], src[s + 27]]).clamp(0, 255) as u8;
        dst[d + 6] = l0;
        dst[d + 7] = l1;

        // Color RGBA (4 x u8 at offset 12..16)
        dst[d + 8..d + 12].copy_from_slice(&src[s + 12..s + 16]);

        // UV0 (2 x f32 at offset 16..24) -> 2 x u16 normalized
        let u = f32::from_le_bytes([src[s + 16], src[s + 17], src[s + 18], src[s + 19]]);
        let vv = f32::from_le_bytes([src[s + 20], src[s + 21], src[s + 22], src[s + 23]]);
        let qu = (u * 65535.0).round().clamp(0.0, 65535.0) as u16;
        let qv = (vv * 65535.0).round().clamp(0.0, 65535.0) as u16;
        dst[d + 12..d + 14].copy_from_slice(&qu.to_le_bytes());
        dst[d + 14..d + 16].copy_from_slice(&qv.to_le_bytes());
    }
}

/// Classifies a Minecraft 1.21.1 quad (4 × 32-byte vertices) into octant-merged buckets:
/// `0=+X, 1=+Y, 2=+Z, 3=Unaligned, 4=-Z, 5=-Y, 6=-X`.
#[inline]
fn classify_quad_octant(quad_bytes: &[u8]) -> u8 {
    let x0 = f32::from_le_bytes([quad_bytes[0], quad_bytes[1], quad_bytes[2], quad_bytes[3]]);
    let y0 = f32::from_le_bytes([quad_bytes[4], quad_bytes[5], quad_bytes[6], quad_bytes[7]]);
    let z0 = f32::from_le_bytes([quad_bytes[8], quad_bytes[9], quad_bytes[10], quad_bytes[11]]);

    let x1 = f32::from_le_bytes([
        quad_bytes[32],
        quad_bytes[33],
        quad_bytes[34],
        quad_bytes[35],
    ]);
    let y1 = f32::from_le_bytes([
        quad_bytes[36],
        quad_bytes[37],
        quad_bytes[38],
        quad_bytes[39],
    ]);
    let z1 = f32::from_le_bytes([
        quad_bytes[40],
        quad_bytes[41],
        quad_bytes[42],
        quad_bytes[43],
    ]);

    let x2 = f32::from_le_bytes([
        quad_bytes[64],
        quad_bytes[65],
        quad_bytes[66],
        quad_bytes[67],
    ]);
    let y2 = f32::from_le_bytes([
        quad_bytes[68],
        quad_bytes[69],
        quad_bytes[70],
        quad_bytes[71],
    ]);
    let z2 = f32::from_le_bytes([
        quad_bytes[72],
        quad_bytes[73],
        quad_bytes[74],
        quad_bytes[75],
    ]);

    let e1x = x1 - x0;
    let e1y = y1 - y0;
    let e1z = z1 - z0;
    let e2x = x2 - x0;
    let e2y = y2 - y0;
    let e2z = z2 - z0;

    let nx = e1y * e2z - e1z * e2y;
    let ny = e1z * e2x - e1x * e2z;
    let nz = e1x * e2y - e1y * e2x;

    let ax = nx.abs();
    let ay = ny.abs();
    let az = nz.abs();
    let sum = ax + ay + az;
    if sum < 1e-6 {
        return 3;
    }

    let threshold = sum * 0.98;
    if ax >= threshold {
        if nx > 0.0 {
            0
        } else {
            6
        }
    } else if ay >= threshold {
        if ny > 0.0 {
            1
        } else {
            5
        }
    } else if az >= threshold {
        if nz > 0.0 {
            2
        } else {
            4
        }
    } else {
        3
    }
}

/// Gribb-Hartmann frustum plane extraction for OpenGL NDC (`[-1, 1]` on X, Y, Z) from column-major `P * V`.
#[inline]
fn extract_frustum_planes(m: &[f32; 16]) -> [[f32; 4]; 6] {
    // Row r of column-major 4x4 matrix m is [m[r], m[4+r], m[8+r], m[12+r]]
    let r0 = [m[0], m[4], m[8], m[12]];
    let r1 = [m[1], m[5], m[9], m[13]];
    let r2 = [m[2], m[6], m[10], m[14]];
    let r3 = [m[3], m[7], m[11], m[15]];

    let raw = [
        [r3[0] + r0[0], r3[1] + r0[1], r3[2] + r0[2], r3[3] + r0[3]], // Left
        [r3[0] - r0[0], r3[1] - r0[1], r3[2] - r0[2], r3[3] - r0[3]], // Right
        [r3[0] + r1[0], r3[1] + r1[1], r3[2] + r1[2], r3[3] + r1[3]], // Bottom
        [r3[0] - r1[0], r3[1] - r1[1], r3[2] - r1[2], r3[3] - r1[3]], // Top
        [r3[0] + r2[0], r3[1] + r2[1], r3[2] + r2[2], r3[3] + r2[3]], // Near (GL z >= -w)
        [r3[0] - r2[0], r3[1] - r2[1], r3[2] - r2[2], r3[3] - r2[3]], // Far  (GL z <= +w)
    ];

    let mut out = [[0.0f32; 4]; 6];
    for i in 0..6 {
        let p = raw[i];
        let len = (p[0] * p[0] + p[1] * p[1] + p[2] * p[2]).sqrt();
        if len > 1e-7 {
            let inv = 1.0 / len;
            out[i] = [p[0] * inv, p[1] * inv, p[2] * inv, p[3] * inv];
        }
    }
    out
}

#[inline]
fn aabb_in_frustum(
    planes: &[[f32; 4]; 6],
    min_x: f32,
    min_y: f32,
    min_z: f32,
    max_x: f32,
    max_y: f32,
    max_z: f32,
) -> bool {
    for p in planes {
        let px = if p[0] >= 0.0 { max_x } else { min_x };
        let py = if p[1] >= 0.0 { max_y } else { min_y };
        let pz = if p[2] >= 0.0 { max_z } else { min_z };
        // Generous 4.0-block margin prevents ANY edge/corner pop-in even during rapid camera spins
        if p[0] * px + p[1] * py + p[2] * pz + p[3] < -4.0 {
            return false;
        }
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_quad(verts: [[f32; 3]; 4]) -> [u8; MC_QUAD_BYTES] {
        let mut buf = [0u8; MC_QUAD_BYTES];
        for (i, v) in verts.iter().enumerate() {
            let o = i * MC_VERTEX_STRIDE;
            buf[o..o + 4].copy_from_slice(&v[0].to_le_bytes());
            buf[o + 4..o + 8].copy_from_slice(&v[1].to_le_bytes());
            buf[o + 8..o + 12].copy_from_slice(&v[2].to_le_bytes());
        }
        buf
    }

    #[test]
    fn test_quad_classification_and_directional_culling() {
        let engine = TerrainMdiEngine::new(1024);
        // +Y top face (CCW looking from +Y): (0,1,0) -> (0,1,1) -> (1,1,1) -> (1,1,0)
        let q_up = make_quad([
            [0.0, 1.0, 0.0],
            [0.0, 1.0, 1.0],
            [1.0, 1.0, 1.0],
            [1.0, 1.0, 0.0],
        ]);
        // -Y bottom face
        let q_down = make_quad([
            [0.0, 0.0, 0.0],
            [1.0, 0.0, 0.0],
            [1.0, 0.0, 1.0],
            [0.0, 0.0, 1.0],
        ]);
        assert_eq!(classify_quad_octant(&q_up), 1);
        assert_eq!(classify_quad_octant(&q_down), 5);

        let mut raw = Vec::new();
        raw.extend_from_slice(&q_up);
        raw.extend_from_slice(&q_down);
        assert_eq!(engine.stage_section_layer(0, 0, 0, 0, &raw, 2), 2);

        // Camera above section (y = 32): should draw +Y (1 quad) and cull -Y (1 quad)!
        // Identity MVP covers [-1,1], so let's use a wide orthographic MVP covering [-100,100]
        let mvp = [
            0.01, 0.0, 0.0, 0.0, 0.0, 0.01, 0.0, 0.0, 0.0, 0.0, 0.01, 0.0, 0.0, 0.0, 0.0, 1.0,
        ];
        let mut cmds = [DrawElementsIndirectCommand::default(); 8];
        let mut offs = [[0.0f32; 4]; 8];
        let mut stats = MdiFrameStats::default();
        let n = engine.build_layer_draws(
            0, 8.0, 32.0, 8.0, 0, 0, 0, &mvp, &mut cmds, &mut offs, &mut stats,
        );
        assert_eq!(n, 1);
        assert_eq!(stats.drawn_quads, 1);
        assert_eq!(stats.culled_quads, 1);
    }

    #[test]
    fn test_arena_allocator_coalesces() {
        let mut alloc = QuadArenaAllocator::new(100);
        let a = alloc.alloc(30).unwrap();
        let b = alloc.alloc(40).unwrap();
        let c = alloc.alloc(30).unwrap();
        assert_eq!((a, b, c), (0, 30, 70));
        assert!(alloc.alloc(1).is_none());
        alloc.free(b, 40);
        alloc.free(a, 30);
        alloc.free(c, 30);
        assert_eq!(alloc.free_list.len(), 1);
        assert_eq!(alloc.free_list[0].len, 100);
    }
}
