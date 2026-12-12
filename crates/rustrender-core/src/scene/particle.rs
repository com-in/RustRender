use crate::gpu::device::VkDeviceContext;
use crate::gpu::memory::{StagingRingBuffer, StaticGpuBuffer};
use crate::pipeline::pipelines::RenderPipelines;
use crate::RenderError;
use ash::vk;
use bytemuck::{Pod, Zeroable};

/// Compact 28-byte billboard particle vertex.
#[repr(C)]
#[derive(Debug, Clone, Copy, Pod, Zeroable)]
pub struct ParticleVertex {
    pub position: [f32; 3],
    pub uv: [f32; 2],
    pub color_rgba: u32,
    pub light_packed: u32,
}

impl ParticleVertex {
    pub fn binding_description() -> vk::VertexInputBindingDescription {
        vk::VertexInputBindingDescription::default()
            .binding(0)
            .stride(std::mem::size_of::<Self>() as u32)
            .input_rate(vk::VertexInputRate::VERTEX)
    }

    pub fn attribute_descriptions() -> [vk::VertexInputAttributeDescription; 4] {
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
        ]
    }
}

/// 16-byte sky dome vertex.
#[repr(C)]
#[derive(Debug, Clone, Copy, Pod, Zeroable)]
pub struct SkyVertex {
    pub position: [f32; 3],
    pub color_rgba: u32,
}

impl SkyVertex {
    pub fn binding_description() -> vk::VertexInputBindingDescription {
        vk::VertexInputBindingDescription::default()
            .binding(0)
            .stride(std::mem::size_of::<Self>() as u32)
            .input_rate(vk::VertexInputRate::VERTEX)
    }

    pub fn attribute_descriptions() -> [vk::VertexInputAttributeDescription; 2] {
        [
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(0)
                .format(vk::Format::R32G32B32_SFLOAT)
                .offset(0),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(1)
                .format(vk::Format::R32_UINT)
                .offset(12),
        ]
    }
}

/// Renders procedural/skybox sphere at far depth using a STATIC GPU buffer uploaded once at init
/// (ZERO per-frame staging writes + Early-Z skips every pixel covered by terrain!).
pub struct SkyRenderer {
    vb: StaticGpuBuffer,
    ib: StaticGpuBuffer,
    index_count: u32,
}

impl SkyRenderer {
    pub fn new(dev: &VkDeviceContext) -> Result<Self, RenderError> {
        let mut vertices = Vec::new();
        let mut indices = Vec::new();
        let rings = 8u32;
        let sectors = 16u32;

        for r in 0..=rings {
            let theta = std::f32::consts::PI * (r as f32 / rings as f32);
            let y = theta.cos();
            let sin_t = theta.sin();
            for s in 0..=sectors {
                let phi = std::f32::consts::TAU * (s as f32 / sectors as f32);
                let x = sin_t * phi.cos();
                let z = sin_t * phi.sin();
                vertices.push(SkyVertex {
                    position: [x, y, z],
                    color_rgba: 0xFFFF_FFFF,
                });
            }
        }

        let stride = sectors + 1;
        for r in 0..rings {
            for s in 0..sectors {
                let a = r * stride + s;
                let b = a + stride;
                indices.extend_from_slice(&[a, b, a + 1, a + 1, b, b + 1]);
            }
        }

        let vb = StaticGpuBuffer::from_slice(dev, vk::BufferUsageFlags::VERTEX_BUFFER, &vertices)?;
        let ib = StaticGpuBuffer::from_slice(dev, vk::BufferUsageFlags::INDEX_BUFFER, &indices)?;

        Ok(Self {
            vb,
            ib,
            index_count: indices.len() as u32,
        })
    }

    pub fn record(
        &self,
        device: &ash::Device,
        cmd: vk::CommandBuffer,
        pipelines: &RenderPipelines,
        sky_descriptor_set: vk::DescriptorSet,
    ) {
        unsafe {
            device.cmd_bind_pipeline(cmd, vk::PipelineBindPoint::GRAPHICS, pipelines.sky_pipeline);
            device.cmd_bind_descriptor_sets(
                cmd,
                vk::PipelineBindPoint::GRAPHICS,
                pipelines.sky_layout,
                0,
                &[sky_descriptor_set],
                &[],
            );
            device.cmd_bind_vertex_buffers(cmd, 0, &[self.vb.buffer], &[0]);
            device.cmd_bind_index_buffer(cmd, self.ib.buffer, 0, vk::IndexType::UINT32);
            device.cmd_draw_indexed(cmd, self.index_count, 1, 0, 0, 0);
        }
    }

    pub unsafe fn destroy(&mut self, device: &ash::Device) {
        self.ib.destroy(device);
        self.vb.destroy(device);
    }
}

/// Batched particle quad renderer (single draw call per frame for all particles sharing the atlas).
pub struct ParticleRenderer {
    vertices: Vec<ParticleVertex>,
    indices: Vec<u32>,
}

impl ParticleRenderer {
    pub fn new() -> Self {
        Self {
            vertices: Vec::with_capacity(4096),
            indices: Vec::with_capacity(6144),
        }
    }

    pub fn clear(&mut self) {
        self.vertices.clear();
        self.indices.clear();
    }

    pub fn push_vertices(&mut self, verts: &[ParticleVertex], inds: &[u32]) {
        if verts.is_empty() || inds.is_empty() {
            return;
        }
        let base = self.vertices.len() as u32;
        self.vertices.extend_from_slice(verts);
        self.indices.extend(inds.iter().map(|&i| i + base));
    }

    pub fn record(
        &self,
        device: &ash::Device,
        cmd: vk::CommandBuffer,
        pipelines: &RenderPipelines,
        particle_descriptor_set: vk::DescriptorSet,
        staging: &mut StagingRingBuffer,
        frame_index: usize,
    ) -> Result<u32, RenderError> {
        if self.indices.is_empty() {
            return Ok(0);
        }
        let vb = staging.write_slice(frame_index, &self.vertices, 16)?;
        let ib = staging.write_slice(frame_index, &self.indices, 16)?;

        unsafe {
            device.cmd_bind_pipeline(
                cmd,
                vk::PipelineBindPoint::GRAPHICS,
                pipelines.particle_pipeline,
            );
            device.cmd_bind_descriptor_sets(
                cmd,
                vk::PipelineBindPoint::GRAPHICS,
                pipelines.particle_layout,
                0,
                &[particle_descriptor_set],
                &[],
            );
            device.cmd_bind_vertex_buffers(cmd, 0, &[vb.buffer], &[vb.offset]);
            device.cmd_bind_index_buffer(cmd, ib.buffer, ib.offset, vk::IndexType::UINT32);
            device.cmd_draw_indexed(cmd, self.indices.len() as u32, 1, 0, 0, 0);
        }
        Ok(self.vertices.len() as u32)
    }
}
