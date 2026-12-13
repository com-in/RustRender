use crate::gpu::device::VkDeviceContext;
use crate::gpu::memory::{create_image_2d, StagingRingBuffer};
use crate::RenderError;
use ash::vk;
use std::collections::HashMap;

pub const TEX_DEFAULT_WHITE: u32 = 0;
pub const TEX_DEFAULT_LIGHTMAP: u32 = 1;
pub const TEX_DEFAULT_BLOCK_ATLAS: u32 = 2;

pub struct GpuTexture2D {
    pub image: vk::Image,
    pub memory: vk::DeviceMemory,
    pub view: vk::ImageView,
    pub width: u32,
    pub height: u32,
}

pub struct PendingTextureUpload {
    pub texture_id: u32,
    pub width: u32,
    pub height: u32,
    pub rgba8_pixels: Vec<u8>,
}

/// Registry mapping Minecraft texture IDs to Vulkan 2D images.
pub struct TextureRegistry {
    textures: HashMap<u32, GpuTexture2D>,
    pending_uploads: Vec<PendingTextureUpload>,
    retired_textures: Vec<GpuTexture2D>,
    pub active_block_atlas: u32,
    pub active_lightmap: u32,
    pub active_particle_atlas: u32,
}

impl TextureRegistry {
    pub fn new() -> Self {
        let mut reg = Self {
            textures: HashMap::new(),
            pending_uploads: Vec::new(),
            retired_textures: Vec::new(),
            active_block_atlas: TEX_DEFAULT_BLOCK_ATLAS,
            active_lightmap: TEX_DEFAULT_LIGHTMAP,
            active_particle_atlas: TEX_DEFAULT_WHITE,
        };
        reg.queue_builtin_defaults();
        reg
    }

    fn queue_builtin_defaults(&mut self) {
        // 0: 2x2 Pure White fallback
        self.queue_upload(TEX_DEFAULT_WHITE, 2, 2, vec![255u8; 2 * 2 * 4]);

        // 1: 16x16 Minecraft-style Lightmap (X = block light, Y = sky light)
        let mut lightmap = vec![0u8; 16 * 16 * 4];
        for sky in 0..16 {
            for block in 0..16 {
                let b = (block as f32 / 15.0).powf(1.4);
                let s = (sky as f32 / 15.0).powf(1.2);
                let r = (0.06 + b * 0.94 + s * 0.88).min(1.0);
                let g = (0.06 + b * 0.82 + s * 0.92).min(1.0);
                let bl = (0.08 + b * 0.65 + s * 0.96).min(1.0);
                let idx = (sky * 16 + block) * 4;
                lightmap[idx] = (r * 255.0) as u8;
                lightmap[idx + 1] = (g * 255.0) as u8;
                lightmap[idx + 2] = (bl * 255.0) as u8;
                lightmap[idx + 3] = 255;
            }
        }
        self.queue_upload(TEX_DEFAULT_LIGHTMAP, 16, 16, lightmap);

        // 2: 64x64 Procedural crisp voxel test atlas (4x4 tiles of 16x16)
        let mut atlas = vec![255u8; 64 * 64 * 4];
        for y in 0..64 {
            for x in 0..64 {
                let tile_x = x / 16;
                let tile_y = y / 16;
                let lx = x % 16;
                let ly = y % 16;
                let border = lx == 0 || ly == 0;
                let noise = (((x * 37 ^ y * 91) & 15) as i32 - 8) * 2;
                let base: [i32; 3] = match (tile_x, tile_y) {
                    (0, 0) => [110, 175, 72],  // Grass top
                    (1, 0) => [134, 96, 67],   // Dirt
                    (2, 0) => [128, 128, 128], // Stone
                    (3, 0) => [56, 118, 210],  // Water
                    (0, 1) => [156, 127, 78],  // Oak planks
                    (1, 1) => [102, 81, 50],   // Oak log
                    (2, 1) => [68, 140, 52],   // Leaves
                    _ => [212, 200, 152],      // Sand / misc
                };
                let shade = if border { -12 } else { noise };
                let idx = (y * 64 + x) * 4;
                atlas[idx] = (base[0] + shade).clamp(0, 255) as u8;
                atlas[idx + 1] = (base[1] + shade).clamp(0, 255) as u8;
                atlas[idx + 2] = (base[2] + shade).clamp(0, 255) as u8;
                atlas[idx + 3] = if (tile_x, tile_y) == (3, 0) { 185 } else { 255 };
            }
        }
        self.queue_upload(TEX_DEFAULT_BLOCK_ATLAS, 64, 64, atlas);
    }

    pub fn queue_upload(
        &mut self,
        texture_id: u32,
        width: u32,
        height: u32,
        rgba8_pixels: Vec<u8>,
    ) {
        if width == 0 || height == 0 || rgba8_pixels.len() < (width * height * 4) as usize {
            return;
        }
        self.pending_uploads.push(PendingTextureUpload {
            texture_id,
            width,
            height,
            rgba8_pixels,
        });
    }

    pub fn remove_texture(&mut self, texture_id: u32) {
        if texture_id <= TEX_DEFAULT_BLOCK_ATLAS {
            return;
        }
        if let Some(tex) = self.textures.remove(&texture_id) {
            self.retired_textures.push(tex);
        }
    }

    /// Flushes queued texture uploads into the active command buffer BEFORE entering the RenderPass.
    pub fn flush_uploads(
        &mut self,
        dev: &VkDeviceContext,
        cmd: vk::CommandBuffer,
        staging: &mut StagingRingBuffer,
        frame_index: usize,
    ) -> Result<(), RenderError> {
        let pending = std::mem::take(&mut self.pending_uploads);
        for item in pending {
            let expected_len = (item.width as usize) * (item.height as usize) * 4;
            let slice = staging.write_bytes(frame_index, &item.rgba8_pixels[..expected_len], 16)?;

            // Reuse existing image if dimensions match; otherwise recreate.
            let recreate = self
                .textures
                .get(&item.texture_id)
                .map(|t| t.width != item.width || t.height != item.height)
                .unwrap_or(true);

            if recreate {
                let (image, memory) = create_image_2d(
                    dev,
                    item.width,
                    item.height,
                    vk::Format::R8G8B8A8_UNORM,
                    vk::ImageUsageFlags::TRANSFER_DST | vk::ImageUsageFlags::SAMPLED,
                    vk::MemoryPropertyFlags::DEVICE_LOCAL,
                    vk::MemoryPropertyFlags::empty(),
                )?;
                let view_info = vk::ImageViewCreateInfo::default()
                    .image(image)
                    .view_type(vk::ImageViewType::TYPE_2D)
                    .format(vk::Format::R8G8B8A8_UNORM)
                    .subresource_range(vk::ImageSubresourceRange {
                        aspect_mask: vk::ImageAspectFlags::COLOR,
                        base_mip_level: 0,
                        level_count: 1,
                        base_array_layer: 0,
                        layer_count: 1,
                    });
                let view = unsafe { dev.device.create_image_view(&view_info, None) }
                    .map_err(|e| RenderError::Vulkan("vkCreateImageView(tex)", e))?;

                if let Some(old) = self.textures.insert(
                    item.texture_id,
                    GpuTexture2D {
                        image,
                        memory,
                        view,
                        width: item.width,
                        height: item.height,
                    },
                ) {
                    self.retired_textures.push(old);
                }
            }

            let tex = self.textures.get(&item.texture_id).unwrap();
            let subresource = vk::ImageSubresourceRange {
                aspect_mask: vk::ImageAspectFlags::COLOR,
                base_mip_level: 0,
                level_count: 1,
                base_array_layer: 0,
                layer_count: 1,
            };

            let to_dst = vk::ImageMemoryBarrier::default()
                .old_layout(vk::ImageLayout::UNDEFINED)
                .new_layout(vk::ImageLayout::TRANSFER_DST_OPTIMAL)
                .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                .dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                .image(tex.image)
                .subresource_range(subresource)
                .src_access_mask(vk::AccessFlags::empty())
                .dst_access_mask(vk::AccessFlags::TRANSFER_WRITE);

            unsafe {
                dev.device.cmd_pipeline_barrier(
                    cmd,
                    vk::PipelineStageFlags::TOP_OF_PIPE,
                    vk::PipelineStageFlags::TRANSFER,
                    vk::DependencyFlags::empty(),
                    &[],
                    &[],
                    &[to_dst],
                );
            }

            let region = vk::BufferImageCopy::default()
                .buffer_offset(slice.offset)
                .image_subresource(vk::ImageSubresourceLayers {
                    aspect_mask: vk::ImageAspectFlags::COLOR,
                    mip_level: 0,
                    base_array_layer: 0,
                    layer_count: 1,
                })
                .image_extent(vk::Extent3D {
                    width: item.width,
                    height: item.height,
                    depth: 1,
                });

            unsafe {
                dev.device.cmd_copy_buffer_to_image(
                    cmd,
                    slice.buffer,
                    tex.image,
                    vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                    &[region],
                );
            }

            let to_read = vk::ImageMemoryBarrier::default()
                .old_layout(vk::ImageLayout::TRANSFER_DST_OPTIMAL)
                .new_layout(vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL)
                .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                .dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                .image(tex.image)
                .subresource_range(subresource)
                .src_access_mask(vk::AccessFlags::TRANSFER_WRITE)
                .dst_access_mask(vk::AccessFlags::SHADER_READ);

            unsafe {
                dev.device.cmd_pipeline_barrier(
                    cmd,
                    vk::PipelineStageFlags::TRANSFER,
                    vk::PipelineStageFlags::FRAGMENT_SHADER,
                    vk::DependencyFlags::empty(),
                    &[],
                    &[],
                    &[to_read],
                );
            }
        }
        Ok(())
    }

    pub fn view_or_default(&self, texture_id: u32) -> vk::ImageView {
        self.textures
            .get(&texture_id)
            .or_else(|| self.textures.get(&TEX_DEFAULT_WHITE))
            .map(|t| t.view)
            .unwrap_or(vk::ImageView::null())
    }

    /// Destroys retired textures once GPU fence guarantees they are no longer in flight.
    pub unsafe fn collect_retired(&mut self, device: &ash::Device) {
        for tex in self.retired_textures.drain(..) {
            device.destroy_image_view(tex.view, None);
            device.destroy_image(tex.image, None);
            device.free_memory(tex.memory, None);
        }
    }

    pub unsafe fn destroy(&mut self, device: &ash::Device) {
        self.collect_retired(device);
        for (_, tex) in self.textures.drain() {
            device.destroy_image_view(tex.view, None);
            device.destroy_image(tex.image, None);
            device.free_memory(tex.memory, None);
        }
    }
}
