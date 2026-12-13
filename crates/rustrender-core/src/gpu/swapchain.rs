use crate::gpu::device::VkDeviceContext;
use crate::gpu::instance::VkInstanceContext;
use crate::gpu::memory::create_image_2d;
use crate::RenderError;
use ash::vk;
use glam::{Mat4, Vec2};

/// Manages either a presentation Swapchain (Android/Win32/X11/Wayland)
/// or an Offscreen Headless render target (for CI / GPU verification / benchmarks).
pub struct SwapchainTarget {
    pub is_headless: bool,
    pub swapchain_loader: Option<ash::khr::swapchain::Device>,
    pub swapchain: vk::SwapchainKHR,
    pub color_format: vk::Format,
    pub depth_format: vk::Format,
    pub extent: vk::Extent2D,
    pub pre_transform: vk::SurfaceTransformFlagsKHR,
    pub color_images: Vec<vk::Image>,
    pub color_memories: Vec<vk::DeviceMemory>, // Only populated in headless mode
    pub color_views: Vec<vk::ImageView>,
    pub depth_image: vk::Image,
    pub depth_memory: vk::DeviceMemory,
    pub depth_view: vk::ImageView,
    pub framebuffers: Vec<vk::Framebuffer>,
}

impl SwapchainTarget {
    pub fn new(
        inst: &VkInstanceContext,
        dev: &VkDeviceContext,
        width: u32,
        height: u32,
        render_pass: Option<vk::RenderPass>,
    ) -> Result<Self, RenderError> {
        let depth_format = dev.find_supported_depth_format(inst);

        if inst.surface == vk::SurfaceKHR::null() {
            Self::new_headless(dev, width.max(1), height.max(1), depth_format, render_pass)
        } else {
            Self::new_windowed(
                inst,
                dev,
                width.max(1),
                height.max(1),
                depth_format,
                render_pass,
            )
        }
    }

    fn new_headless(
        dev: &VkDeviceContext,
        width: u32,
        height: u32,
        depth_format: vk::Format,
        render_pass: Option<vk::RenderPass>,
    ) -> Result<Self, RenderError> {
        let color_format = vk::Format::R8G8B8A8_UNORM;
        let extent = vk::Extent2D { width, height };

        let (color_img, color_mem) = create_image_2d(
            dev,
            width,
            height,
            color_format,
            vk::ImageUsageFlags::COLOR_ATTACHMENT | vk::ImageUsageFlags::TRANSFER_SRC,
            vk::MemoryPropertyFlags::DEVICE_LOCAL,
            vk::MemoryPropertyFlags::empty(),
        )?;

        let color_view = Self::create_view(
            &dev.device,
            color_img,
            color_format,
            vk::ImageAspectFlags::COLOR,
        )?;
        let (depth_image, depth_memory, depth_view) =
            Self::create_depth(dev, extent, depth_format)?;

        let mut target = Self {
            is_headless: true,
            swapchain_loader: None,
            swapchain: vk::SwapchainKHR::null(),
            color_format,
            depth_format,
            extent,
            pre_transform: vk::SurfaceTransformFlagsKHR::IDENTITY,
            color_images: vec![color_img],
            color_memories: vec![color_mem],
            color_views: vec![color_view],
            depth_image,
            depth_memory,
            depth_view,
            framebuffers: Vec::new(),
        };

        if let Some(rp) = render_pass {
            target.build_framebuffers(&dev.device, rp)?;
        }
        Ok(target)
    }

    fn new_windowed(
        inst: &VkInstanceContext,
        dev: &VkDeviceContext,
        width: u32,
        height: u32,
        depth_format: vk::Format,
        render_pass: Option<vk::RenderPass>,
    ) -> Result<Self, RenderError> {
        let surface_loader = inst
            .surface_loader
            .as_ref()
            .ok_or_else(|| RenderError::InvalidConfig("Missing surface loader".into()))?;

        let caps = unsafe {
            surface_loader
                .get_physical_device_surface_capabilities(dev.physical_device, inst.surface)
        }
        .map_err(|e| RenderError::Vulkan("get_physical_device_surface_capabilities", e))?;

        let formats = unsafe {
            surface_loader.get_physical_device_surface_formats(dev.physical_device, inst.surface)
        }
        .map_err(|e| RenderError::Vulkan("get_physical_device_surface_formats", e))?;

        let present_modes = unsafe {
            surface_loader
                .get_physical_device_surface_present_modes(dev.physical_device, inst.surface)
        }
        .map_err(|e| RenderError::Vulkan("get_physical_device_surface_present_modes", e))?;

        let surface_format = formats
            .iter()
            .copied()
            .find(|f| {
                matches!(
                    f.format,
                    vk::Format::R8G8B8A8_UNORM | vk::Format::B8G8R8A8_UNORM
                ) && f.color_space == vk::ColorSpaceKHR::SRGB_NONLINEAR
            })
            .unwrap_or(formats[0]);

        // Adaptive Present Mode:
        // - Mobile TBDR: FIFO (v-sync, battery & thermal stability)
        // - PC Uncapped (`RUSTRENDER_PRESENT_MODE=immediate`): IMMEDIATE -> MAILBOX -> FIFO
        // - PC Default: MAILBOX (zero tearing, minimal input latency) -> IMMEDIATE -> FIFO
        let present_mode = if dev.profile.prefer_fifo_present {
            vk::PresentModeKHR::FIFO
        } else if dev.profile.prefer_immediate_present
            && present_modes.contains(&vk::PresentModeKHR::IMMEDIATE)
        {
            vk::PresentModeKHR::IMMEDIATE
        } else if present_modes.contains(&vk::PresentModeKHR::MAILBOX) {
            vk::PresentModeKHR::MAILBOX
        } else if present_modes.contains(&vk::PresentModeKHR::IMMEDIATE) {
            vk::PresentModeKHR::IMMEDIATE
        } else {
            vk::PresentModeKHR::FIFO
        };

        let extent = if caps.current_extent.width != u32::MAX {
            caps.current_extent
        } else {
            vk::Extent2D {
                width: width.clamp(caps.min_image_extent.width, caps.max_image_extent.width),
                height: height.clamp(caps.min_image_extent.height, caps.max_image_extent.height),
            }
        };

        let mut image_count = (caps.min_image_count + 1).max(3);
        if caps.max_image_count > 0 && image_count > caps.max_image_count {
            image_count = caps.max_image_count;
        }

        // Android Pre-Rotation: match current_transform to avoid SurfaceFlinger GPU blit overhead!
        let pre_transform = if dev.profile.use_pre_rotation {
            caps.current_transform
        } else if caps
            .supported_transforms
            .contains(vk::SurfaceTransformFlagsKHR::IDENTITY)
        {
            vk::SurfaceTransformFlagsKHR::IDENTITY
        } else {
            caps.current_transform
        };

        // Android requires selecting a supported composite alpha (OPAQUE or INHERIT).
        let composite_alpha = if caps
            .supported_composite_alpha
            .contains(vk::CompositeAlphaFlagsKHR::OPAQUE)
        {
            vk::CompositeAlphaFlagsKHR::OPAQUE
        } else {
            vk::CompositeAlphaFlagsKHR::INHERIT
        };

        let queue_families = [dev.graphics_queue_family, dev.present_queue_family];
        let (sharing_mode, qf_slice): (vk::SharingMode, &[u32]) =
            if dev.graphics_queue_family != dev.present_queue_family {
                (vk::SharingMode::CONCURRENT, &queue_families)
            } else {
                (vk::SharingMode::EXCLUSIVE, &[])
            };

        let swapchain_loader = ash::khr::swapchain::Device::new(&inst.instance, &dev.device);
        let sc_info = vk::SwapchainCreateInfoKHR::default()
            .surface(inst.surface)
            .min_image_count(image_count)
            .image_format(surface_format.format)
            .image_color_space(surface_format.color_space)
            .image_extent(extent)
            .image_array_layers(1)
            .image_usage(vk::ImageUsageFlags::COLOR_ATTACHMENT)
            .image_sharing_mode(sharing_mode)
            .queue_family_indices(qf_slice)
            .pre_transform(pre_transform)
            .composite_alpha(composite_alpha)
            .present_mode(present_mode)
            .clipped(true);

        let swapchain = unsafe { swapchain_loader.create_swapchain(&sc_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateSwapchainKHR", e))?;

        let color_images = unsafe { swapchain_loader.get_swapchain_images(swapchain) }
            .map_err(|e| RenderError::Vulkan("vkGetSwapchainImagesKHR", e))?;

        let mut color_views = Vec::with_capacity(color_images.len());
        for &img in &color_images {
            color_views.push(Self::create_view(
                &dev.device,
                img,
                surface_format.format,
                vk::ImageAspectFlags::COLOR,
            )?);
        }

        let (depth_image, depth_memory, depth_view) =
            Self::create_depth(dev, extent, depth_format)?;

        let mut target = Self {
            is_headless: false,
            swapchain_loader: Some(swapchain_loader),
            swapchain,
            color_format: surface_format.format,
            depth_format,
            extent,
            pre_transform,
            color_images,
            color_memories: Vec::new(),
            color_views,
            depth_image,
            depth_memory,
            depth_view,
            framebuffers: Vec::new(),
        };

        if let Some(rp) = render_pass {
            target.build_framebuffers(&dev.device, rp)?;
        }
        Ok(target)
    }

    fn create_depth(
        dev: &VkDeviceContext,
        extent: vk::Extent2D,
        depth_format: vk::Format,
    ) -> Result<(vk::Image, vk::DeviceMemory, vk::ImageView), RenderError> {
        // CRITICAL TBDR OPTIMIZATION (Adreno / Mali):
        // Mark depth attachment as TRANSIENT + LAZILY_ALLOCATED so depth lives 100% in on-chip tile memory
        // and consumes ZERO external LPDDR bandwidth and ZERO physical RAM!
        let (usage, preferred_mem) = if dev.profile.prefer_lazy_depth {
            (
                vk::ImageUsageFlags::DEPTH_STENCIL_ATTACHMENT
                    | vk::ImageUsageFlags::TRANSIENT_ATTACHMENT,
                vk::MemoryPropertyFlags::LAZILY_ALLOCATED,
            )
        } else {
            (
                vk::ImageUsageFlags::DEPTH_STENCIL_ATTACHMENT,
                vk::MemoryPropertyFlags::empty(),
            )
        };

        let (img, mem) = create_image_2d(
            dev,
            extent.width,
            extent.height,
            depth_format,
            usage,
            vk::MemoryPropertyFlags::DEVICE_LOCAL,
            preferred_mem,
        )?;

        let view = Self::create_view(&dev.device, img, depth_format, vk::ImageAspectFlags::DEPTH)?;
        Ok((img, mem, view))
    }

    fn create_view(
        device: &ash::Device,
        image: vk::Image,
        format: vk::Format,
        aspect: vk::ImageAspectFlags,
    ) -> Result<vk::ImageView, RenderError> {
        let info = vk::ImageViewCreateInfo::default()
            .image(image)
            .view_type(vk::ImageViewType::TYPE_2D)
            .format(format)
            .subresource_range(vk::ImageSubresourceRange {
                aspect_mask: aspect,
                base_mip_level: 0,
                level_count: 1,
                base_array_layer: 0,
                layer_count: 1,
            });
        unsafe { device.create_image_view(&info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateImageView", e))
    }

    pub fn build_framebuffers(
        &mut self,
        device: &ash::Device,
        render_pass: vk::RenderPass,
    ) -> Result<(), RenderError> {
        unsafe {
            for fb in self.framebuffers.drain(..) {
                device.destroy_framebuffer(fb, None);
            }
        }
        for &color_view in &self.color_views {
            let attachments = [color_view, self.depth_view];
            let fb_info = vk::FramebufferCreateInfo::default()
                .render_pass(render_pass)
                .attachments(&attachments)
                .width(self.extent.width)
                .height(self.extent.height)
                .layers(1);
            let fb = unsafe { device.create_framebuffer(&fb_info, None) }
                .map_err(|e| RenderError::Vulkan("vkCreateFramebuffer", e))?;
            self.framebuffers.push(fb);
        }
        Ok(())
    }

    /// Returns the Android swapchain pre-rotation matrix to pre-multiply with the projection matrix.
    pub fn pre_rotation_matrix(&self) -> Mat4 {
        let angle = self.pre_rotation_radians();
        if angle == 0.0 {
            Mat4::IDENTITY
        } else {
            Mat4::from_rotation_z(angle)
        }
    }

    /// Returns (cos, sin) of pre-rotation angle for 2D GUI shader push constants.
    pub fn pre_rotation_cos_sin(&self) -> Vec2 {
        let angle = self.pre_rotation_radians();
        Vec2::new(angle.cos(), angle.sin())
    }

    fn pre_rotation_radians(&self) -> f32 {
        if self.pre_transform == vk::SurfaceTransformFlagsKHR::ROTATE_90 {
            std::f32::consts::FRAC_PI_2
        } else if self.pre_transform == vk::SurfaceTransformFlagsKHR::ROTATE_180 {
            std::f32::consts::PI
        } else if self.pre_transform == vk::SurfaceTransformFlagsKHR::ROTATE_270 {
            3.0 * std::f32::consts::FRAC_PI_2
        } else {
            0.0
        }
    }

    pub unsafe fn destroy(&mut self, device: &ash::Device) {
        for fb in self.framebuffers.drain(..) {
            device.destroy_framebuffer(fb, None);
        }
        device.destroy_image_view(self.depth_view, None);
        device.destroy_image(self.depth_image, None);
        device.free_memory(self.depth_memory, None);
        for view in self.color_views.drain(..) {
            device.destroy_image_view(view, None);
        }
        if self.is_headless {
            for img in self.color_images.drain(..) {
                device.destroy_image(img, None);
            }
            for mem in self.color_memories.drain(..) {
                device.free_memory(mem, None);
            }
        } else if let Some(ref loader) = self.swapchain_loader {
            if self.swapchain != vk::SwapchainKHR::null() {
                loader.destroy_swapchain(self.swapchain, None);
                self.swapchain = vk::SwapchainKHR::null();
            }
        }
    }
}
