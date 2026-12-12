use crate::gpu::device::VkDeviceContext;
use crate::RenderError;
use ash::vk;

/// Holds shared DescriptorSetLayouts, Samplers, and per-frame transient DescriptorPools.
/// Uses O(1) `vkResetDescriptorPool` each frame to prevent descriptor leaks and allocation overhead.
pub struct DescriptorSystem {
    pub world_layout: vk::DescriptorSetLayout,
    pub sky_layout: vk::DescriptorSetLayout,
    pub gui_layout: vk::DescriptorSetLayout,
    pub nearest_sampler: vk::Sampler,
    pub linear_clamp_sampler: vk::Sampler,
    frame_pools: Vec<vk::DescriptorPool>,
}

impl DescriptorSystem {
    pub fn new(dev: &VkDeviceContext, frames_in_flight: usize) -> Result<Self, RenderError> {
        let world_bindings = [
            vk::DescriptorSetLayoutBinding::default()
                .binding(0)
                .descriptor_type(vk::DescriptorType::UNIFORM_BUFFER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::VERTEX | vk::ShaderStageFlags::FRAGMENT),
            vk::DescriptorSetLayoutBinding::default()
                .binding(1)
                .descriptor_type(vk::DescriptorType::SAMPLED_IMAGE)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::FRAGMENT),
            vk::DescriptorSetLayoutBinding::default()
                .binding(2)
                .descriptor_type(vk::DescriptorType::SAMPLER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::FRAGMENT),
            vk::DescriptorSetLayoutBinding::default()
                .binding(3)
                .descriptor_type(vk::DescriptorType::SAMPLED_IMAGE)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::FRAGMENT),
            vk::DescriptorSetLayoutBinding::default()
                .binding(4)
                .descriptor_type(vk::DescriptorType::SAMPLER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::FRAGMENT),
        ];

        let sky_bindings = [vk::DescriptorSetLayoutBinding::default()
            .binding(0)
            .descriptor_type(vk::DescriptorType::UNIFORM_BUFFER)
            .descriptor_count(1)
            .stage_flags(vk::ShaderStageFlags::VERTEX | vk::ShaderStageFlags::FRAGMENT)];

        let gui_bindings = [
            vk::DescriptorSetLayoutBinding::default()
                .binding(0)
                .descriptor_type(vk::DescriptorType::SAMPLED_IMAGE)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::FRAGMENT),
            vk::DescriptorSetLayoutBinding::default()
                .binding(1)
                .descriptor_type(vk::DescriptorType::SAMPLER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::FRAGMENT),
        ];

        let world_layout = unsafe {
            dev.device.create_descriptor_set_layout(
                &vk::DescriptorSetLayoutCreateInfo::default().bindings(&world_bindings),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreateDescriptorSetLayout(world)", e))?;

        let sky_layout = unsafe {
            dev.device.create_descriptor_set_layout(
                &vk::DescriptorSetLayoutCreateInfo::default().bindings(&sky_bindings),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreateDescriptorSetLayout(sky)", e))?;

        let gui_layout = unsafe {
            dev.device.create_descriptor_set_layout(
                &vk::DescriptorSetLayoutCreateInfo::default().bindings(&gui_bindings),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreateDescriptorSetLayout(gui)", e))?;

        // Crisp pixelated Minecraft block/GUI sampler
        let nearest_info = vk::SamplerCreateInfo::default()
            .mag_filter(vk::Filter::NEAREST)
            .min_filter(vk::Filter::NEAREST)
            .mipmap_mode(vk::SamplerMipmapMode::NEAREST)
            .address_mode_u(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .address_mode_v(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .address_mode_w(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .anisotropy_enable(false)
            .max_lod(vk::LOD_CLAMP_NONE);

        let nearest_sampler = unsafe { dev.device.create_sampler(&nearest_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateSampler(nearest)", e))?;

        // Smooth bilinear clamp sampler for 16x16 Minecraft lightmap texture
        let linear_info = vk::SamplerCreateInfo::default()
            .mag_filter(vk::Filter::LINEAR)
            .min_filter(vk::Filter::LINEAR)
            .mipmap_mode(vk::SamplerMipmapMode::NEAREST)
            .address_mode_u(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .address_mode_v(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .address_mode_w(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .anisotropy_enable(false)
            .max_lod(1.0);

        let linear_clamp_sampler = unsafe { dev.device.create_sampler(&linear_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateSampler(linear)", e))?;

        let mut frame_pools = Vec::with_capacity(frames_in_flight);
        let pool_sizes = [
            vk::DescriptorPoolSize::default()
                .ty(vk::DescriptorType::UNIFORM_BUFFER)
                .descriptor_count(512),
            vk::DescriptorPoolSize::default()
                .ty(vk::DescriptorType::SAMPLED_IMAGE)
                .descriptor_count(1024),
            vk::DescriptorPoolSize::default()
                .ty(vk::DescriptorType::SAMPLER)
                .descriptor_count(1024),
        ];

        for _ in 0..frames_in_flight {
            let pool_info = vk::DescriptorPoolCreateInfo::default()
                .max_sets(512)
                .pool_sizes(&pool_sizes);
            let pool = unsafe { dev.device.create_descriptor_pool(&pool_info, None) }
                .map_err(|e| RenderError::Vulkan("vkCreateDescriptorPool", e))?;
            frame_pools.push(pool);
        }

        Ok(Self {
            world_layout,
            sky_layout,
            gui_layout,
            nearest_sampler,
            linear_clamp_sampler,
            frame_pools,
        })
    }

    pub fn reset_frame_pool(&self, device: &ash::Device, frame_index: usize) -> Result<(), RenderError> {
        let pool = self.frame_pools[frame_index % self.frame_pools.len()];
        unsafe { device.reset_descriptor_pool(pool, vk::DescriptorPoolResetFlags::empty()) }
            .map_err(|e| RenderError::Vulkan("vkResetDescriptorPool", e))
    }

    pub fn allocate_world_set(
        &self,
        device: &ash::Device,
        frame_index: usize,
        ubo_buffer: vk::Buffer,
        ubo_offset: u64,
        ubo_range: u64,
        albedo_view: vk::ImageView,
        lightmap_view: vk::ImageView,
    ) -> Result<vk::DescriptorSet, RenderError> {
        let pool = self.frame_pools[frame_index % self.frame_pools.len()];
        let layouts = [self.world_layout];
        let alloc_info = vk::DescriptorSetAllocateInfo::default()
            .descriptor_pool(pool)
            .set_layouts(&layouts);
        let set = unsafe { device.allocate_descriptor_sets(&alloc_info) }
            .map_err(|e| RenderError::Vulkan("vkAllocateDescriptorSets(world)", e))?[0];

        let ubo_info = [vk::DescriptorBufferInfo::default()
            .buffer(ubo_buffer)
            .offset(ubo_offset)
            .range(ubo_range)];
        let albedo_info = [vk::DescriptorImageInfo::default()
            .image_view(albedo_view)
            .image_layout(vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL)];
        let albedo_sampler = [vk::DescriptorImageInfo::default().sampler(self.nearest_sampler)];
        let light_info = [vk::DescriptorImageInfo::default()
            .image_view(lightmap_view)
            .image_layout(vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL)];
        let light_sampler = [vk::DescriptorImageInfo::default().sampler(self.linear_clamp_sampler)];

        let writes = [
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(0)
                .descriptor_type(vk::DescriptorType::UNIFORM_BUFFER)
                .buffer_info(&ubo_info),
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(1)
                .descriptor_type(vk::DescriptorType::SAMPLED_IMAGE)
                .image_info(&albedo_info),
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(2)
                .descriptor_type(vk::DescriptorType::SAMPLER)
                .image_info(&albedo_sampler),
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(3)
                .descriptor_type(vk::DescriptorType::SAMPLED_IMAGE)
                .image_info(&light_info),
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(4)
                .descriptor_type(vk::DescriptorType::SAMPLER)
                .image_info(&light_sampler),
        ];

        unsafe { device.update_descriptor_sets(&writes, &[]) };
        Ok(set)
    }

    pub fn allocate_sky_set(
        &self,
        device: &ash::Device,
        frame_index: usize,
        ubo_buffer: vk::Buffer,
        ubo_offset: u64,
        ubo_range: u64,
    ) -> Result<vk::DescriptorSet, RenderError> {
        let pool = self.frame_pools[frame_index % self.frame_pools.len()];
        let layouts = [self.sky_layout];
        let alloc_info = vk::DescriptorSetAllocateInfo::default()
            .descriptor_pool(pool)
            .set_layouts(&layouts);
        let set = unsafe { device.allocate_descriptor_sets(&alloc_info) }
            .map_err(|e| RenderError::Vulkan("vkAllocateDescriptorSets(sky)", e))?[0];

        let ubo_info = [vk::DescriptorBufferInfo::default()
            .buffer(ubo_buffer)
            .offset(ubo_offset)
            .range(ubo_range)];

        let writes = [vk::WriteDescriptorSet::default()
            .dst_set(set)
            .dst_binding(0)
            .descriptor_type(vk::DescriptorType::UNIFORM_BUFFER)
            .buffer_info(&ubo_info)];
        unsafe { device.update_descriptor_sets(&writes, &[]) };
        Ok(set)
    }

    pub fn allocate_gui_set(
        &self,
        device: &ash::Device,
        frame_index: usize,
        tex_view: vk::ImageView,
    ) -> Result<vk::DescriptorSet, RenderError> {
        let pool = self.frame_pools[frame_index % self.frame_pools.len()];
        let layouts = [self.gui_layout];
        let alloc_info = vk::DescriptorSetAllocateInfo::default()
            .descriptor_pool(pool)
            .set_layouts(&layouts);
        let set = unsafe { device.allocate_descriptor_sets(&alloc_info) }
            .map_err(|e| RenderError::Vulkan("vkAllocateDescriptorSets(gui)", e))?[0];

        let img_info = [vk::DescriptorImageInfo::default()
            .image_view(tex_view)
            .image_layout(vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL)];
        let sampler_info = [vk::DescriptorImageInfo::default().sampler(self.nearest_sampler)];

        let writes = [
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(0)
                .descriptor_type(vk::DescriptorType::SAMPLED_IMAGE)
                .image_info(&img_info),
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(1)
                .descriptor_type(vk::DescriptorType::SAMPLER)
                .image_info(&sampler_info),
        ];
        unsafe { device.update_descriptor_sets(&writes, &[]) };
        Ok(set)
    }

    pub unsafe fn destroy(&mut self, device: &ash::Device) {
        for pool in self.frame_pools.drain(..) {
            device.destroy_descriptor_pool(pool, None);
        }
        device.destroy_sampler(self.linear_clamp_sampler, None);
        device.destroy_sampler(self.nearest_sampler, None);
        device.destroy_descriptor_set_layout(self.gui_layout, None);
        device.destroy_descriptor_set_layout(self.sky_layout, None);
        device.destroy_descriptor_set_layout(self.world_layout, None);
    }
}
