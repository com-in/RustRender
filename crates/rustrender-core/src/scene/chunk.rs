use crate::gpu::device::VkDeviceContext;
use crate::gpu::memory::{ArenaAllocation, ChunkBufferArena, StagingRingBuffer};
use crate::pipeline::pipelines::RenderPipelines;
use crate::scene::camera::Frustum;
use crate::RenderError;
use ash::vk;
use bytemuck::{Pod, Zeroable};
use glam::{DVec3, Vec3};
use std::collections::HashMap;

/// Ultra-compact 20-byte chunk vertex (vs Minecraft vanilla's 32 bytes = 37.5% less LPDDR bandwidth).
#[repr(C)]
#[derive(Debug, Clone, Copy, Pod, Zeroable, PartialEq, Eq)]
pub struct ChunkVertex {
    /// low 16: local X (fixed-point * 256), high 16: local Y (fixed-point * 256)
    pub pos_xy: u32,
    /// low 16: local Z (fixed-point * 256), bits 16..23: face_dir (0..5), bits 24..31: AO factor (0..255)
    pub pos_z_meta: u32,
    /// low 16: U (0..65535), high 16: V (0..65535)
    pub uv_packed: u32,
    /// Packed RGBA8 tint/biome color
    pub color_rgba: u32,
    /// low 8: block_light (0..255), bits 8..15: sky_light (0..255), high 16: material flags
    pub light_packed: u32,
}

impl ChunkVertex {
    #[inline]
    pub fn pack(
        local_x: f32,
        local_y: f32,
        local_z: f32,
        face_dir: u8,
        ao_factor: u8,
        u: f32,
        v: f32,
        color_rgba: u32,
        block_light: u8,
        sky_light: u8,
        flags: u16,
    ) -> Self {
        let qx = (local_x.clamp(0.0, 255.99) * 256.0).round() as u16 as u32;
        let qy = (local_y.clamp(0.0, 255.99) * 256.0).round() as u16 as u32;
        let qz = (local_z.clamp(0.0, 255.99) * 256.0).round() as u16 as u32;
        let qu = (u.clamp(0.0, 1.0) * 65535.0).round() as u16 as u32;
        let qv = (v.clamp(0.0, 1.0) * 65535.0).round() as u16 as u32;

        Self {
            pos_xy: qx | (qy << 16),
            pos_z_meta: qz | ((face_dir as u32) << 16) | ((ao_factor as u32) << 24),
            uv_packed: qu | (qv << 16),
            color_rgba,
            light_packed: (block_light as u32) | ((sky_light as u32) << 8) | ((flags as u32) << 16),
        }
    }

    pub fn binding_description() -> vk::VertexInputBindingDescription {
        vk::VertexInputBindingDescription::default()
            .binding(0)
            .stride(std::mem::size_of::<Self>() as u32)
            .input_rate(vk::VertexInputRate::VERTEX)
    }

    pub fn attribute_descriptions() -> [vk::VertexInputAttributeDescription; 5] {
        [
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(0)
                .format(vk::Format::R32_UINT)
                .offset(0),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(1)
                .format(vk::Format::R32_UINT)
                .offset(4),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(2)
                .format(vk::Format::R32_UINT)
                .offset(8),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(3)
                .format(vk::Format::R32_UINT)
                .offset(12),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(4)
                .format(vk::Format::R32_UINT)
                .offset(16),
        ]
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct ChunkSectionPos {
    pub x: i32,
    pub y: i32,
    pub z: i32,
}

impl ChunkSectionPos {
    pub const fn new(x: i32, y: i32, z: i32) -> Self {
        Self { x, y, z }
    }

    pub fn world_origin(self) -> DVec3 {
        DVec3::new((self.x * 16) as f64, (self.y * 16) as f64, (self.z * 16) as f64)
    }
}

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum ChunkRenderLayer {
    Solid = 0,
    Cutout = 1,
    Translucent = 2,
}

impl ChunkRenderLayer {
    pub fn from_u8(v: u8) -> Self {
        match v {
            0 => Self::Solid,
            1 => Self::Cutout,
            _ => Self::Translucent,
        }
    }
}

pub struct PendingChunkUpload {
    pub pos: ChunkSectionPos,
    pub layer: ChunkRenderLayer,
    pub vertices: Vec<ChunkVertex>,
    pub indices: Vec<u32>,
}

struct GpuChunkSection {
    pos: ChunkSectionPos,
    layer: ChunkRenderLayer,
    vb_alloc: ArenaAllocation,
    ib_alloc: ArenaAllocation,
    index_count: u32,
}

#[derive(Debug, Clone, Copy, Default)]
pub struct ChunkDrawStats {
    pub total_sections: u32,
    pub drawn_sections: u32,
    pub culled_sections: u32,
    pub draw_calls: u32,
    pub triangles: u32,
}

/// Manages all GPU-resident Minecraft 16x16x16 chunk sections inside sub-allocated device-local arenas.
pub struct ChunkManager {
    vertex_arena: ChunkBufferArena,
    index_arena: ChunkBufferArena,
    sections: HashMap<(ChunkSectionPos, ChunkRenderLayer), GpuChunkSection>,
    pending_uploads: Vec<PendingChunkUpload>,
    pending_removals: Vec<(ChunkSectionPos, ChunkRenderLayer)>,
    // Reusable scratch vectors (zero per-frame heap allocation)
    visible_solid: Vec<(f32, (ChunkSectionPos, ChunkRenderLayer))>,
    visible_cutout: Vec<(f32, (ChunkSectionPos, ChunkRenderLayer))>,
    visible_translucent: Vec<(f32, (ChunkSectionPos, ChunkRenderLayer))>,
}

impl ChunkManager {
    pub fn new(slab_size_bytes: usize) -> Self {
        Self {
            vertex_arena: ChunkBufferArena::new(
                slab_size_bytes as u64,
                vk::BufferUsageFlags::VERTEX_BUFFER,
            ),
            index_arena: ChunkBufferArena::new(
                (slab_size_bytes / 2).max(4 * 1024 * 1024) as u64,
                vk::BufferUsageFlags::INDEX_BUFFER,
            ),
            sections: HashMap::with_capacity(2048),
            pending_uploads: Vec::new(),
            pending_removals: Vec::new(),
            visible_solid: Vec::with_capacity(1024),
            visible_cutout: Vec::with_capacity(512),
            visible_translucent: Vec::with_capacity(256),
        }
    }

    pub fn queue_section_upload(
        &mut self,
        pos: ChunkSectionPos,
        layer: ChunkRenderLayer,
        vertices: Vec<ChunkVertex>,
        indices: Vec<u32>,
    ) {
        if vertices.is_empty() || indices.is_empty() {
            self.pending_removals.push((pos, layer));
            return;
        }
        self.pending_uploads.push(PendingChunkUpload {
            pos,
            layer,
            vertices,
            indices,
        });
    }

    pub fn queue_section_remove(&mut self, pos: ChunkSectionPos) {
        self.pending_removals.push((pos, ChunkRenderLayer::Solid));
        self.pending_removals.push((pos, ChunkRenderLayer::Cutout));
        self.pending_removals
            .push((pos, ChunkRenderLayer::Translucent));
    }

    /// Commits queued chunk uploads via the frame staging ring buffer BEFORE entering the RenderPass.
    pub fn flush_uploads(
        &mut self,
        dev: &VkDeviceContext,
        cmd: vk::CommandBuffer,
        staging: &mut StagingRingBuffer,
        frame_index: usize,
    ) -> Result<(), RenderError> {
        for key in self.pending_removals.drain(..) {
            if let Some(old) = self.sections.remove(&key) {
                self.vertex_arena.free(old.vb_alloc);
                self.index_arena.free(old.ib_alloc);
            }
        }

        if self.pending_uploads.is_empty() {
            return Ok(());
        }

        let mut uploaded_any = false;
        let mut remaining = Vec::new();
        // Reserve 2 MiB in the per-frame staging slice for FrameUniforms, Entities, Particles, and GUI,
        // and cap chunk upload burst per frame to prevent mobile frame-time spikes!
        const RESERVED_DYNAMIC_HEADROOM: u64 = 2 * 1024 * 1024;

        for upload in self.pending_uploads.drain(..) {
            let vb_bytes = bytemuck::cast_slice::<ChunkVertex, u8>(&upload.vertices);
            let ib_bytes = bytemuck::cast_slice::<u32, u8>(&upload.indices);
            let needed = (vb_bytes.len() + ib_bytes.len()) as u64 + 64;

            if staging.available_bytes(frame_index) < needed + RESERVED_DYNAMIC_HEADROOM {
                // Defer excess chunk uploads cleanly to the next frame (prevents stutter & staging exhaustion).
                remaining.push(upload);
                continue;
            }

            let vb_stage = staging.write_bytes(frame_index, vb_bytes, 16)?;
            let ib_stage = staging.write_bytes(frame_index, ib_bytes, 16)?;

            let key = (upload.pos, upload.layer);
            if let Some(old) = self.sections.remove(&key) {
                self.vertex_arena.free(old.vb_alloc);
                self.index_arena.free(old.ib_alloc);
            }

            let vb_alloc = self
                .vertex_arena
                .allocate(dev, vb_bytes.len() as u64, 16)?;
            let ib_alloc = self
                .index_arena
                .allocate(dev, ib_bytes.len() as u64, 16)?;

            let vb_copy = [vk::BufferCopy::default()
                .src_offset(vb_stage.offset)
                .dst_offset(vb_alloc.offset)
                .size(vb_alloc.size)];
            let ib_copy = [vk::BufferCopy::default()
                .src_offset(ib_stage.offset)
                .dst_offset(ib_alloc.offset)
                .size(ib_alloc.size)];

            unsafe {
                dev.device
                    .cmd_copy_buffer(cmd, vb_stage.buffer, vb_alloc.buffer, &vb_copy);
                dev.device
                    .cmd_copy_buffer(cmd, ib_stage.buffer, ib_alloc.buffer, &ib_copy);
            }

            self.sections.insert(
                key,
                GpuChunkSection {
                    pos: upload.pos,
                    layer: upload.layer,
                    vb_alloc,
                    ib_alloc,
                    index_count: upload.indices.len() as u32,
                },
            );
            uploaded_any = true;
        }

        self.pending_uploads = remaining;

        if uploaded_any {
            // Single global memory barrier for all chunk copies -> vertex/index input read.
            let barrier = [vk::MemoryBarrier::default()
                .src_access_mask(vk::AccessFlags::TRANSFER_WRITE)
                .dst_access_mask(
                    vk::AccessFlags::VERTEX_ATTRIBUTE_READ | vk::AccessFlags::INDEX_READ,
                )];
            unsafe {
                dev.device.cmd_pipeline_barrier(
                    cmd,
                    vk::PipelineStageFlags::TRANSFER,
                    vk::PipelineStageFlags::VERTEX_INPUT,
                    vk::DependencyFlags::empty(),
                    &barrier,
                    &[],
                    &[],
                );
            }
        }

        Ok(())
    }

    /// Frustum-culls and sorts all loaded sections for the current camera.
    pub fn prepare_visible(&mut self, camera_pos: DVec3, frustum: &Frustum) -> ChunkDrawStats {
        self.visible_solid.clear();
        self.visible_cutout.clear();
        self.visible_translucent.clear();

        let mut stats = ChunkDrawStats {
            total_sections: self.sections.len() as u32,
            ..Default::default()
        };

        for (&key, sec) in &self.sections {
            let rel_origin = (sec.pos.world_origin() - camera_pos).as_vec3();
            let aabb_min = rel_origin;
            let aabb_max = rel_origin + Vec3::splat(16.0);

            if !frustum.intersects_aabb(aabb_min, aabb_max) {
                stats.culled_sections += 1;
                continue;
            }

            let center = rel_origin + Vec3::splat(8.0);
            let dist_sq = center.length_squared();
            stats.drawn_sections += 1;

            match sec.layer {
                ChunkRenderLayer::Solid => self.visible_solid.push((dist_sq, key)),
                ChunkRenderLayer::Cutout => self.visible_cutout.push((dist_sq, key)),
                ChunkRenderLayer::Translucent => self.visible_translucent.push((dist_sq, key)),
            }
        }

        // Front-to-back sorting for opaque layers maximizes Early-Z tile rejection on Adreno & Mali!
        self.visible_solid
            .sort_unstable_by(|a, b| a.0.total_cmp(&b.0));
        self.visible_cutout
            .sort_unstable_by(|a, b| a.0.total_cmp(&b.0));
        // Back-to-front sorting for translucent water/glass ensures correct alpha blending.
        self.visible_translucent
            .sort_unstable_by(|a, b| b.0.total_cmp(&a.0));

        stats
    }

    /// Records draw calls for a specific chunk layer, minimizing buffer re-binds across shared slabs.
    pub fn record_layer(
        &self,
        device: &ash::Device,
        cmd: vk::CommandBuffer,
        pipelines: &RenderPipelines,
        world_descriptor_set: vk::DescriptorSet,
        camera_pos: DVec3,
        layer: ChunkRenderLayer,
        stats: &mut ChunkDrawStats,
    ) {
        let (list, pipeline, alpha_cutoff) = match layer {
            ChunkRenderLayer::Solid => (&self.visible_solid, pipelines.chunk_solid, 0.0f32),
            ChunkRenderLayer::Cutout => (&self.visible_cutout, pipelines.chunk_cutout, 0.5f32),
            ChunkRenderLayer::Translucent => {
                (&self.visible_translucent, pipelines.chunk_translucent, 0.0f32)
            }
        };

        if list.is_empty() {
            return;
        }

        unsafe {
            device.cmd_bind_pipeline(cmd, vk::PipelineBindPoint::GRAPHICS, pipeline);
            device.cmd_bind_descriptor_sets(
                cmd,
                vk::PipelineBindPoint::GRAPHICS,
                pipelines.chunk_layout,
                0,
                &[world_descriptor_set],
                &[],
            );
        }

        let mut bound_vb = vk::Buffer::null();
        let mut bound_ib = vk::Buffer::null();

        for &(_, key) in list {
            let Some(sec) = self.sections.get(&key) else {
                continue;
            };
            let rel = (sec.pos.world_origin() - camera_pos).as_vec3();
            let push_data = [rel.x, rel.y, rel.z, alpha_cutoff];

            unsafe {
                if sec.vb_alloc.buffer != bound_vb {
                    device.cmd_bind_vertex_buffers(cmd, 0, &[sec.vb_alloc.buffer], &[0]);
                    bound_vb = sec.vb_alloc.buffer;
                }
                if sec.ib_alloc.buffer != bound_ib {
                    device.cmd_bind_index_buffer(cmd, sec.ib_alloc.buffer, 0, vk::IndexType::UINT32);
                    bound_ib = sec.ib_alloc.buffer;
                }

                device.cmd_push_constants(
                    cmd,
                    pipelines.chunk_layout,
                    vk::ShaderStageFlags::VERTEX | vk::ShaderStageFlags::FRAGMENT,
                    0,
                    bytemuck::cast_slice(&push_data),
                );

                let vertex_offset =
                    (sec.vb_alloc.offset / std::mem::size_of::<ChunkVertex>() as u64) as i32;
                let first_index = (sec.ib_alloc.offset / 4) as u32;
                device.cmd_draw_indexed(cmd, sec.index_count, 1, first_index, vertex_offset, 0);
            }

            stats.draw_calls += 1;
            stats.triangles += sec.index_count / 3;
        }
    }

    pub fn memory_stats(&self) -> (u64, u64, u32) {
        (
            self.vertex_arena.total_allocated_bytes() + self.index_arena.total_allocated_bytes(),
            self.vertex_arena.total_used_bytes() + self.index_arena.total_used_bytes(),
            self.vertex_arena.slab_count() + self.index_arena.slab_count(),
        )
    }

    pub fn section_count(&self) -> usize {
        self.sections.len()
    }

    pub unsafe fn destroy(&mut self, device: &ash::Device) {
        self.sections.clear();
        self.vertex_arena.destroy(device);
        self.index_arena.destroy(device);
    }
}
