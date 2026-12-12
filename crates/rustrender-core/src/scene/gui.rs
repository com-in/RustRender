use crate::gpu::memory::StagingRingBuffer;
use crate::pipeline::descriptors::DescriptorSystem;
use crate::pipeline::pipelines::RenderPipelines;
use crate::pipeline::texture::{TextureRegistry, TEX_DEFAULT_WHITE};
use crate::RenderError;
use ash::vk;
use bytemuck::{Pod, Zeroable};
use glam::Vec2;

/// 24-byte 2D GUI / HUD / Font vertex.
#[repr(C)]
#[derive(Debug, Clone, Copy, Pod, Zeroable)]
pub struct GuiVertex {
    pub position: [f32; 2],
    pub uv: [f32; 2],
    pub color_rgba: u32,
    /// 0 = solid color quad, 1 = textured widget, 2 = alpha font glyph
    pub mode_flags: u32,
}

impl GuiVertex {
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
                .format(vk::Format::R32G32_SFLOAT)
                .offset(0),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(1)
                .format(vk::Format::R32G32_SFLOAT)
                .offset(8),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(2)
                .format(vk::Format::R32_UINT)
                .offset(16),
            vk::VertexInputAttributeDescription::default()
                .binding(0)
                .location(3)
                .format(vk::Format::R32_UINT)
                .offset(20),
        ]
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct GuiScissor {
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
}

#[derive(Debug, Clone, Copy)]
struct GuiBatch {
    texture_id: u32,
    scissor: Option<GuiScissor>,
    first_index: u32,
    index_count: u32,
}

/// Batched 2D GUI/HUD/Font renderer with scissor stack and Android pre-rotation support.
pub struct GuiRenderer {
    vertices: Vec<GuiVertex>,
    indices: Vec<u32>,
    batches: Vec<GuiBatch>,
    scissor_stack: Vec<GuiScissor>,
}

impl GuiRenderer {
    pub fn new() -> Self {
        Self {
            vertices: Vec::with_capacity(4096),
            indices: Vec::with_capacity(6144),
            batches: Vec::with_capacity(64),
            scissor_stack: Vec::with_capacity(8),
        }
    }

    pub fn clear(&mut self) {
        self.vertices.clear();
        self.indices.clear();
        self.batches.clear();
        self.scissor_stack.clear();
    }

    pub fn push_scissor(&mut self, scissor: GuiScissor) {
        self.scissor_stack.push(scissor);
    }

    pub fn pop_scissor(&mut self) {
        self.scissor_stack.pop();
    }

    pub fn push_quad(
        &mut self,
        texture_id: u32,
        x0: f32,
        y0: f32,
        x1: f32,
        y1: f32,
        u0: f32,
        v0: f32,
        u1: f32,
        v1: f32,
        color_rgba: u32,
        mode_flags: u32,
    ) {
        let verts = [
            GuiVertex {
                position: [x0, y0],
                uv: [u0, v0],
                color_rgba,
                mode_flags,
            },
            GuiVertex {
                position: [x1, y0],
                uv: [u1, v0],
                color_rgba,
                mode_flags,
            },
            GuiVertex {
                position: [x1, y1],
                uv: [u1, v1],
                color_rgba,
                mode_flags,
            },
            GuiVertex {
                position: [x0, y1],
                uv: [u0, v1],
                color_rgba,
                mode_flags,
            },
        ];
        let inds = [0u32, 1, 2, 0, 2, 3];
        self.submit_batch(texture_id, &verts, &inds);
    }

    pub fn push_solid_rect(&mut self, x: f32, y: f32, w: f32, h: f32, color_rgba: u32) {
        self.push_quad(
            TEX_DEFAULT_WHITE,
            x,
            y,
            x + w,
            y + h,
            0.0,
            0.0,
            1.0,
            1.0,
            color_rgba,
            0,
        );
    }

    pub fn submit_batch(&mut self, texture_id: u32, verts: &[GuiVertex], inds: &[u32]) {
        if verts.is_empty() || inds.is_empty() {
            return;
        }
        let base_vertex = self.vertices.len() as u32;
        let first_index = self.indices.len() as u32;
        self.vertices.extend_from_slice(verts);
        self.indices.extend(inds.iter().map(|&i| i + base_vertex));

        let active_scissor = self.scissor_stack.last().copied();
        if let Some(last) = self.batches.last_mut() {
            if last.texture_id == texture_id
                && last.scissor == active_scissor
                && last.first_index + last.index_count == first_index
            {
                last.index_count += inds.len() as u32;
                return;
            }
        }
        self.batches.push(GuiBatch {
            texture_id,
            scissor: active_scissor,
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
        extent: vk::Extent2D,
        pre_rot_cos_sin: Vec2,
    ) -> Result<(u32, u32), RenderError> {
        if self.batches.is_empty() {
            return Ok((0, 0));
        }
        let vb = staging.write_slice(frame_index, &self.vertices, 16)?;
        let ib = staging.write_slice(frame_index, &self.indices, 16)?;

        let push = [
            2.0 / extent.width.max(1) as f32,
            2.0 / extent.height.max(1) as f32,
            pre_rot_cos_sin.x,
            pre_rot_cos_sin.y,
        ];

        unsafe {
            device.cmd_bind_pipeline(cmd, vk::PipelineBindPoint::GRAPHICS, pipelines.gui_pipeline);
            device.cmd_push_constants(
                cmd,
                pipelines.gui_layout,
                vk::ShaderStageFlags::VERTEX,
                0,
                bytemuck::cast_slice(&push),
            );
            device.cmd_bind_vertex_buffers(cmd, 0, &[vb.buffer], &[vb.offset]);
            device.cmd_bind_index_buffer(cmd, ib.buffer, ib.offset, vk::IndexType::UINT32);
        }

        let full_scissor = vk::Rect2D {
            offset: vk::Offset2D { x: 0, y: 0 },
            extent,
        };
        let mut last_tex = u32::MAX;

        for batch in &self.batches {
            if batch.texture_id != last_tex {
                let view = textures.view_or_default(batch.texture_id);
                let set = descriptors.allocate_gui_set(device, frame_index, view)?;
                unsafe {
                    device.cmd_bind_descriptor_sets(
                        cmd,
                        vk::PipelineBindPoint::GRAPHICS,
                        pipelines.gui_layout,
                        0,
                        &[set],
                        &[],
                    );
                }
                last_tex = batch.texture_id;
            }

            let scissor = batch
                .scissor
                .map(|s| vk::Rect2D {
                    offset: vk::Offset2D {
                        x: s.x.max(0),
                        y: s.y.max(0),
                    },
                    extent: vk::Extent2D {
                        width: s.width.min(extent.width),
                        height: s.height.min(extent.height),
                    },
                })
                .unwrap_or(full_scissor);

            unsafe {
                device.cmd_set_scissor(cmd, 0, &[scissor]);
                device.cmd_draw_indexed(cmd, batch.index_count, 1, batch.first_index, 0, 0);
            }
        }

        // Restore full viewport scissor
        unsafe {
            device.cmd_set_scissor(cmd, 0, &[full_scissor]);
        }

        Ok((self.batches.len() as u32, self.vertices.len() as u32))
    }
}
