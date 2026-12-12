use crate::gpu::device::VkDeviceContext;
use crate::gpu::memory::create_image_2d;
use crate::RenderError;
use ash::vk;

/// Native Vulkan Depth-Only Directional Shadow Map (PC & Mobile TBDR friendly).
/// Uses `D16_UNORM` on mobile TBDR (half shadow bandwidth!) and `D32_SFLOAT` on Desktop PC.
pub struct ShadowMapTarget {
    pub resolution: u32,
    pub depth_format: vk::Format,
    pub image: vk::Image,
    pub memory: vk::DeviceMemory,
    pub view: vk::ImageView,
    pub sampler: vk::Sampler,
    pub render_pass: vk::RenderPass,
    pub framebuffer: vk::Framebuffer,
}

impl ShadowMapTarget {
    pub fn new(dev: &VkDeviceContext, resolution: u32) -> Result<Self, RenderError> {
        let res = resolution.clamp(256, 4096);
        let depth_format = if dev.profile.is_tbdr {
            vk::Format::D16_UNORM
        } else {
            vk::Format::D32_SFLOAT
        };

        let (image, memory) = create_image_2d(
            dev,
            res,
            res,
            depth_format,
            vk::ImageUsageFlags::DEPTH_STENCIL_ATTACHMENT | vk::ImageUsageFlags::SAMPLED,
            vk::MemoryPropertyFlags::DEVICE_LOCAL,
            vk::MemoryPropertyFlags::empty(),
        )?;

        let view_info = vk::ImageViewCreateInfo::default()
            .image(image)
            .view_type(vk::ImageViewType::TYPE_2D)
            .format(depth_format)
            .subresource_range(vk::ImageSubresourceRange {
                aspect_mask: vk::ImageAspectFlags::DEPTH,
                base_mip_level: 0,
                level_count: 1,
                base_array_layer: 0,
                layer_count: 1,
            });
        let view = unsafe { dev.device.create_image_view(&view_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateImageView(shadow)", e))?;

        let sampler_info = vk::SamplerCreateInfo::default()
            .mag_filter(vk::Filter::NEAREST)
            .min_filter(vk::Filter::NEAREST)
            .mipmap_mode(vk::SamplerMipmapMode::NEAREST)
            .address_mode_u(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .address_mode_v(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .address_mode_w(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .border_color(vk::BorderColor::FLOAT_OPAQUE_WHITE)
            .max_lod(1.0);
        let sampler = unsafe { dev.device.create_sampler(&sampler_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateSampler(shadow)", e))?;

        // Depth-only RenderPass: final_layout = DEPTH_STENCIL_READ_ONLY_OPTIMAL for direct fragment sampling!
        let attachments = [vk::AttachmentDescription::default()
            .format(depth_format)
            .samples(vk::SampleCountFlags::TYPE_1)
            .load_op(vk::AttachmentLoadOp::CLEAR)
            .store_op(vk::AttachmentStoreOp::STORE)
            .stencil_load_op(vk::AttachmentLoadOp::DONT_CARE)
            .stencil_store_op(vk::AttachmentStoreOp::DONT_CARE)
            .initial_layout(vk::ImageLayout::UNDEFINED)
            .final_layout(vk::ImageLayout::DEPTH_STENCIL_READ_ONLY_OPTIMAL)];

        let depth_ref = vk::AttachmentReference::default()
            .attachment(0)
            .layout(vk::ImageLayout::DEPTH_STENCIL_ATTACHMENT_OPTIMAL);

        let subpasses = [vk::SubpassDescription::default()
            .pipeline_bind_point(vk::PipelineBindPoint::GRAPHICS)
            .depth_stencil_attachment(&depth_ref)];

        let dependencies = [
            vk::SubpassDependency::default()
                .src_subpass(vk::SUBPASS_EXTERNAL)
                .dst_subpass(0)
                .src_stage_mask(vk::PipelineStageFlags::FRAGMENT_SHADER)
                .src_access_mask(vk::AccessFlags::SHADER_READ)
                .dst_stage_mask(vk::PipelineStageFlags::EARLY_FRAGMENT_TESTS)
                .dst_access_mask(vk::AccessFlags::DEPTH_STENCIL_ATTACHMENT_WRITE),
            vk::SubpassDependency::default()
                .src_subpass(0)
                .dst_subpass(vk::SUBPASS_EXTERNAL)
                .src_stage_mask(vk::PipelineStageFlags::LATE_FRAGMENT_TESTS)
                .src_access_mask(vk::AccessFlags::DEPTH_STENCIL_ATTACHMENT_WRITE)
                .dst_stage_mask(vk::PipelineStageFlags::FRAGMENT_SHADER)
                .dst_access_mask(vk::AccessFlags::SHADER_READ),
        ];

        let render_pass = unsafe {
            dev.device.create_render_pass(
                &vk::RenderPassCreateInfo::default()
                    .attachments(&attachments)
                    .subpasses(&subpasses)
                    .dependencies(&dependencies),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreateRenderPass(shadow)", e))?;

        let fb_attachments = [view];
        let framebuffer = unsafe {
            dev.device.create_framebuffer(
                &vk::FramebufferCreateInfo::default()
                    .render_pass(render_pass)
                    .attachments(&fb_attachments)
                    .width(res)
                    .height(res)
                    .layers(1),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreateFramebuffer(shadow)", e))?;

        // Transition shadow image once to DEPTH_STENCIL_READ_ONLY_OPTIMAL (depth=1.0)
        // so it is always valid to bind even when built-in shaders are toggled OFF!
        unsafe {
            let pool = dev
                .device
                .create_command_pool(
                    &vk::CommandPoolCreateInfo::default()
                        .queue_family_index(dev.graphics_queue_family)
                        .flags(vk::CommandPoolCreateFlags::TRANSIENT),
                    None,
                )
                .map_err(|e| RenderError::Vulkan("vkCreateCommandPool(shadow_init)", e))?;
            let cmd = dev
                .device
                .allocate_command_buffers(
                    &vk::CommandBufferAllocateInfo::default()
                        .command_pool(pool)
                        .level(vk::CommandBufferLevel::PRIMARY)
                        .command_buffer_count(1),
                )
                .map_err(|e| RenderError::Vulkan("vkAllocateCommandBuffers(shadow_init)", e))?[0];
            dev.device
                .begin_command_buffer(
                    cmd,
                    &vk::CommandBufferBeginInfo::default()
                        .flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT),
                )
                .map_err(|e| RenderError::Vulkan("vkBeginCommandBuffer(shadow_init)", e))?;
            let clear = [vk::ClearValue {
                depth_stencil: vk::ClearDepthStencilValue {
                    depth: 1.0,
                    stencil: 0,
                },
            }];
            let rp_begin = vk::RenderPassBeginInfo::default()
                .render_pass(render_pass)
                .framebuffer(framebuffer)
                .render_area(vk::Rect2D {
                    offset: vk::Offset2D { x: 0, y: 0 },
                    extent: vk::Extent2D {
                        width: res,
                        height: res,
                    },
                })
                .clear_values(&clear);
            dev.device
                .cmd_begin_render_pass(cmd, &rp_begin, vk::SubpassContents::INLINE);
            dev.device.cmd_end_render_pass(cmd);
            dev.device
                .end_command_buffer(cmd)
                .map_err(|e| RenderError::Vulkan("vkEndCommandBuffer(shadow_init)", e))?;
            let cmds = [cmd];
            dev.device
                .queue_submit(
                    dev.graphics_queue,
                    &[vk::SubmitInfo::default().command_buffers(&cmds)],
                    vk::Fence::null(),
                )
                .map_err(|e| RenderError::Vulkan("vkQueueSubmit(shadow_init)", e))?;
            dev.device
                .queue_wait_idle(dev.graphics_queue)
                .map_err(|e| RenderError::Vulkan("vkQueueWaitIdle(shadow_init)", e))?;
            dev.device.destroy_command_pool(pool, None);
        }

        Ok(Self {
            resolution: res,
            depth_format,
            image,
            memory,
            view,
            sampler,
            render_pass,
            framebuffer,
        })
    }

    pub unsafe fn destroy(&mut self, device: &ash::Device) {
        device.destroy_framebuffer(self.framebuffer, None);
        device.destroy_render_pass(self.render_pass, None);
        device.destroy_sampler(self.sampler, None);
        device.destroy_image_view(self.view, None);
        device.destroy_image(self.image, None);
        device.free_memory(self.memory, None);
    }
}
