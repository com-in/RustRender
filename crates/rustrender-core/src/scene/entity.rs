use crate::gpu::memory::StagingRingBuffer;
use crate::pipeline::descriptors::DescriptorSystem;
use crate::pipeline::pipelines::RenderPipelines;
use crate::pipeline::texture::TextureRegistry;
use crate::RenderError;
use ash::vk;
use bytemuck::{Pod, Zeroable};

/// Compact 32-byte Entity / BlockEntity vertex.
#[repr(C)]
#[derive(Debug, Clone, Copy, Pod, Zeroable)]
pub struct EntityVertex {
    pub position: [f32; 3],
    pub uv: [f32; 2],
    pub color_rgba: u32,
    pub normal_packed: u32,
    pub light_packed: u32,
}

impl EntityVertex {
    pub fn pack_normal(nx: f32, ny: f32, nz: f32) -> u32 {
        let bx = (nx.clamp(-1.0, 1.0) * 127.0) as i8 as u8 as u32;
        let by = (ny.clamp(-1.0, 1.0) * 127.0) as i8 as u8 as u32;
        let bz = (nz.clamp(-1.0, 1.0) * 127.0) as i8 as u8 as u32;
        bx | (by << 8) | (bz << 16)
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
                .format(vk::Format::R32G32B32_SFLOAT)
                .offset(0),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(1)
                .format(vk::Format::R32G32_SFLOAT)
                .offset(12),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(2)
                .format(vk::Format::R32_UINT)
                .offset(20),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(3)
                .format(vk::Format::R32_UINT)
                .offset(24),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(4)
                .format(vk::Format::R32_UINT)
                .offset(28),
        ]
    }
}

#[derive(Debug, Clone, Copy)]
pub struct EntityBatchCmd {
    pub texture_id: u32,
    pub offset_and_cutoff: [f32; 4],
    pub overlay_color: [f32; 4],
    pub first_index: u32,
    pub index_count: u32,
}

/// Batched per-frame dynamic Entity & BlockEntity renderer backed by the frame StagingRingBuffer.
pub struct EntityRenderer {
    vertices: Vec<EntityVertex>,
    indices: Vec<u32>,
    batches: Vec<EntityBatchCmd>,
}

impl EntityRenderer {
    pub fn new() -> Self {
        Self {
            vertices: Vec::with_capacity(8192),
            indices: Vec::with_capacity(12288),
            batches: Vec::with_capacity(128),
        }
    }

    pub fn clear(&mut self) {
        self.vertices.clear();
        self.indices.clear();
        self.batches.clear();
    }

    pub fn submit_batch(
        &mut self,
        texture_id: u32,
        offset_xyz: [f32; 3],
        alpha_cutoff: f32,
        overlay_rgba: [f32; 4],
        verts: &[EntityVertex],
        inds: &[u32],
    ) {
        if verts.is_empty() || inds.is_empty() {
            return;
        }
        let base_vertex = self.vertices.len() as u32;
        let first_index = self.indices.len() as u32;

        // EXTREME COALESCING (crucial for PC mob farms & entity-heavy scenes!):
        // Bake per-entity world-relative offset into vertices and pack overlay mix into light_packed[16..23],
        // allowing hundreds of entities sharing the same texture to collapse into ONE single draw call!
        let ov_byte = ((overlay_rgba[3].clamp(0.0, 1.0) * 255.0).round() as u32) << 16;
        let [ox, oy, oz] = offset_xyz;
        self.vertices.reserve(verts.len());
        for &v in verts {
            let mut tv = v;
            tv.position[0] += ox;
            tv.position[1] += oy;
            tv.position[2] += oz;
            if ov_byte != 0 {
                tv.light_packed = (tv.light_packed & 0xFF00_FFFF) | ov_byte;
            }
            self.vertices.push(tv);
        }
        self.indices.extend(inds.iter().map(|&i| i + base_vertex));

        let offset_and_cutoff = [0.0, 0.0, 0.0, alpha_cutoff];
        let push_overlay = [overlay_rgba[0], overlay_rgba[1], overlay_rgba[2], 0.0];

        if let Some(last) = self.batches.last_mut() {
            if last.texture_id == texture_id
                && last.offset_and_cutoff[3] == alpha_cutoff
                && last.overlay_color[0] == push_overlay[0]
                && last.overlay_color[1] == push_overlay[1]
                && last.overlay_color[2] == push_overlay[2]
                && last.first_index + last.index_count == first_index
            {
                last.index_count += inds.len() as u32;
                return;
            }
        }

        self.batches.push(EntityBatchCmd {
            texture_id,
            offset_and_cutoff,
            overlay_color: push_overlay,
            first_index,
            index_count: inds.len() as u32,
        });
    }

    pub fn record(
        &self,
        device: &ash::Device,
        cmd: vk::CommandBuffer,
        pipelines: &RenderPipelines,
        descriptors: &DescriptorSystem,
        textures: &TextureRegistry,
        staging: &mut StagingRingBuffer,
        frame_index: usize,
        ubo_buffer: vk::Buffer,
        ubo_offset: u64,
        ubo_range: u64,
    ) -> Result<(u32, u32), RenderError> {
        if self.batches.is_empty() {
            return Ok((0, 0));
        }

        let vb_slice = staging.write_slice(frame_index, &self.vertices, 16)?;
        let ib_slice = staging.write_slice(frame_index, &self.indices, 16)?;
        let lightmap_view = textures.view_or_default(textures.active_lightmap);

        unsafe {
            device.cmd_bind_pipeline(
                cmd,
                vk::PipelineBindPoint::GRAPHICS,
                pipelines.entity_pipeline,
            );
            device.cmd_bind_vertex_buffers(cmd, 0, &[vb_slice.buffer], &[vb_slice.offset]);
            device.cmd_bind_index_buffer(
                cmd,
                ib_slice.buffer,
                ib_slice.offset,
                vk::IndexType::UINT32,
            );
        }

        let mut last_tex = u32::MAX;
        for batch in &self.batches {
            if batch.texture_id != last_tex {
                let view = textures.view_or_default(batch.texture_id);
                let set = descriptors.allocate_world_set(
                    device,
                    frame_index,
                    ubo_buffer,
                    ubo_offset,
                    ubo_range,
                    view,
                    lightmap_view,
                )?;
                unsafe {
                    device.cmd_bind_descriptor_sets(
                        cmd,
                        vk::PipelineBindPoint::GRAPHICS,
                        pipelines.entity_layout,
                        0,
                        &[set],
                        &[],
                    );
                }
                last_tex = batch.texture_id;
            }

            let push: [f32; 8] = [
                batch.offset_and_cutoff[0],
                batch.offset_and_cutoff[1],
                batch.offset_and_cutoff[2],
                batch.offset_and_cutoff[3],
                batch.overlay_color[0],
                batch.overlay_color[1],
                batch.overlay_color[2],
                batch.overlay_color[3],
            ];
            unsafe {
                device.cmd_push_constants(
                    cmd,
                    pipelines.entity_layout,
                    vk::ShaderStageFlags::VERTEX | vk::ShaderStageFlags::FRAGMENT,
                    0,
                    bytemuck::cast_slice(&push),
                );
                device.cmd_draw_indexed(cmd, batch.index_count, 1, batch.first_index, 0, 0);
            }
        }

        Ok((self.batches.len() as u32, self.vertices.len() as u32))
    }
}
