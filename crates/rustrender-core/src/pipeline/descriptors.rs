use crate::gpu::device::VkDeviceContext;
use crate::gpu::memory::PerFrameGpuArena;
use crate::RenderError;
use ash::vk;

/// Holds shared DescriptorSetLayouts, Samplers, persistent cached per-frame DescriptorSets
/// (zero `vkUpdateDescriptorSets` on steady-state frames!), and transient pools for dynamic Entity/GUI textures.
pub struct DescriptorSystem {
    pub chunk_layout: vk::DescriptorSetLayout,
    pub world_layout: vk::DescriptorSetLayout,
    pub sky_layout: vk::DescriptorSetLayout,
    pub gui_layout: vk::DescriptorSetLayout,
    pub nearest_sampler: vk::Sampler,
    pub linear_clamp_sampler: vk::Sampler,

    persistent_pool: vk::DescriptorPool,
    chunk_sets: Vec<vk::DescriptorSet>,
    sky_sets: Vec<vk::DescriptorSet>,
    particle_sets: Vec<vk::DescriptorSet>,
    cached_chunk_views: Vec<(vk::ImageView, vk::ImageView, vk::ImageView)>,
    cached_particle_views: Vec<(vk::ImageView, vk::ImageView)>,
    sky_initialized: Vec<bool>,

    frame_pools: Vec<vk::DescriptorPool>,
}

impl DescriptorSystem {
    pub fn new(dev: &VkDeviceContext, frames_in_flight: usize) -> Result<Self, RenderError> {
        let frames = frames_in_flight.max(1);

        let chunk_bindings = [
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
            vk::DescriptorSetLayoutBinding::default()
                .binding(5)
                .descriptor_type(vk::DescriptorType::STORAGE_BUFFER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::VERTEX),
            vk::DescriptorSetLayoutBinding::default()
                .binding(6)
                .descriptor_type(vk::DescriptorType::SAMPLED_IMAGE)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::FRAGMENT),
            vk::DescriptorSetLayoutBinding::default()
                .binding(7)
                .descriptor_type(vk::DescriptorType::SAMPLER)
                .descriptor_count(1)
                .stage_flags(vk::ShaderStageFlags::FRAGMENT),
        ];

        let world_bindings = &chunk_bindings[..5];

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

        let chunk_layout = unsafe {
            dev.device.create_descriptor_set_layout(
                &vk::DescriptorSetLayoutCreateInfo::default().bindings(&chunk_bindings),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreateDescriptorSetLayout(chunk)", e))?;

        let world_layout = unsafe {
            dev.device.create_descriptor_set_layout(
                &vk::DescriptorSetLayoutCreateInfo::default().bindings(world_bindings),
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

        let use_aniso = !dev.profile.is_tbdr
            && dev.profile.supports_sampler_anisotropy
            && dev.profile.max_anisotropy > 1.0;
        let nearest_info = vk::SamplerCreateInfo::default()
            .mag_filter(vk::Filter::NEAREST)
            .min_filter(vk::Filter::NEAREST)
            .mipmap_mode(vk::SamplerMipmapMode::NEAREST)
            .address_mode_u(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .address_mode_v(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .address_mode_w(vk::SamplerAddressMode::CLAMP_TO_EDGE)
            .anisotropy_enable(use_aniso)
            .max_anisotropy(if use_aniso {
                dev.profile.max_anisotropy
            } else {
                1.0
            })
            .max_lod(vk::LOD_CLAMP_NONE);
        let nearest_sampler = unsafe { dev.device.create_sampler(&nearest_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateSampler(nearest)", e))?;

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

        // Persistent pool for Chunk, Sky, Particle sets (allocated ONCE, updated only on texture change!)
        let persist_sizes = [
            vk::DescriptorPoolSize::default()
                .ty(vk::DescriptorType::UNIFORM_BUFFER)
                .descriptor_count((frames * 4) as u32),
            vk::DescriptorPoolSize::default()
                .ty(vk::DescriptorType::STORAGE_BUFFER)
                .descriptor_count((frames * 2) as u32),
            vk::DescriptorPoolSize::default()
                .ty(vk::DescriptorType::SAMPLED_IMAGE)
                .descriptor_count((frames * 8) as u32),
            vk::DescriptorPoolSize::default()
                .ty(vk::DescriptorType::SAMPLER)
                .descriptor_count((frames * 8) as u32),
        ];
        let persistent_pool = unsafe {
            dev.device.create_descriptor_pool(
                &vk::DescriptorPoolCreateInfo::default()
                    .max_sets((frames * 4) as u32)
                    .pool_sizes(&persist_sizes),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreateDescriptorPool(persistent)", e))?;

        let chunk_layouts = vec![chunk_layout; frames];
        let chunk_sets = unsafe {
            dev.device.allocate_descriptor_sets(
                &vk::DescriptorSetAllocateInfo::default()
                    .descriptor_pool(persistent_pool)
                    .set_layouts(&chunk_layouts),
            )
        }
        .map_err(|e| RenderError::Vulkan("vkAllocateDescriptorSets(chunk_persist)", e))?;

        let sky_layouts = vec![sky_layout; frames];
        let sky_sets = unsafe {
            dev.device.allocate_descriptor_sets(
                &vk::DescriptorSetAllocateInfo::default()
                    .descriptor_pool(persistent_pool)
                    .set_layouts(&sky_layouts),
            )
        }
        .map_err(|e| RenderError::Vulkan("vkAllocateDescriptorSets(sky_persist)", e))?;

        let particle_layouts = vec![world_layout; frames];
        let particle_sets = unsafe {
            dev.device.allocate_descriptor_sets(
                &vk::DescriptorSetAllocateInfo::default()
                    .descriptor_pool(persistent_pool)
                    .set_layouts(&particle_layouts),
            )
        }
        .map_err(|e| RenderError::Vulkan("vkAllocateDescriptorSets(particle_persist)", e))?;

        // Transient per-frame pools (only used when entities or GUI draw calls are submitted!)
        let mut frame_pools = Vec::with_capacity(frames);
        let pool_sizes = [
            vk::DescriptorPoolSize::default()
                .ty(vk::DescriptorType::UNIFORM_BUFFER)
                .descriptor_count(256),
            vk::DescriptorPoolSize::default()
                .ty(vk::DescriptorType::SAMPLED_IMAGE)
                .descriptor_count(512),
            vk::DescriptorPoolSize::default()
                .ty(vk::DescriptorType::SAMPLER)
                .descriptor_count(512),
        ];
        for _ in 0..frames {
            let pool = unsafe {
                dev.device.create_descriptor_pool(
                    &vk::DescriptorPoolCreateInfo::default()
                        .max_sets(256)
                        .pool_sizes(&pool_sizes),
                    None,
                )
            }
            .map_err(|e| RenderError::Vulkan("vkCreateDescriptorPool(transient)", e))?;
            frame_pools.push(pool);
        }

        Ok(Self {
            chunk_layout,
            world_layout,
            sky_layout,
            gui_layout,
            nearest_sampler,
            linear_clamp_sampler,
            persistent_pool,
            chunk_sets,
            sky_sets,
            particle_sets,
            cached_chunk_views: vec![
                (
                    vk::ImageView::null(),
                    vk::ImageView::null(),
                    vk::ImageView::null()
                );
                frames
            ],
            cached_particle_views: vec![(vk::ImageView::null(), vk::ImageView::null()); frames],
            sky_initialized: vec![false; frames],
            frame_pools,
        })
    }

    pub fn reset_frame_pool(
        &self,
        device: &ash::Device,
        frame_index: usize,
    ) -> Result<(), RenderError> {
        let pool = self.frame_pools[frame_index % self.frame_pools.len()];
        unsafe { device.reset_descriptor_pool(pool, vk::DescriptorPoolResetFlags::empty()) }
            .map_err(|e| RenderError::Vulkan("vkResetDescriptorPool", e))
    }

    /// Returns the cached persistent Chunk DescriptorSet (UBO + Atlas + Lightmap + SSBO + ShadowMap).
    /// Zero Vulkan driver calls on steady-state frames!
    #[inline]
    pub fn get_or_update_chunk_set(
        &mut self,
        device: &ash::Device,
        frame_index: usize,
        per_frame: &PerFrameGpuArena,
        ubo_range: u64,
        albedo_view: vk::ImageView,
        lightmap_view: vk::ImageView,
        shadow_view: vk::ImageView,
        shadow_sampler: vk::Sampler,
    ) -> vk::DescriptorSet {
        let idx = frame_index % self.chunk_sets.len();
        let set = self.chunk_sets[idx];
        if self.cached_chunk_views[idx] == (albedo_view, lightmap_view, shadow_view) {
            return set;
        }

        let ubo_info = [vk::DescriptorBufferInfo::default()
            .buffer(per_frame.buffer)
            .offset(per_frame.ubo_offset(idx))
            .range(ubo_range)];
        let ssbo_info = [vk::DescriptorBufferInfo::default()
            .buffer(per_frame.buffer)
            .offset(per_frame.origins_offset(idx))
            .range(per_frame.origins_size)];
        let albedo_info = [vk::DescriptorImageInfo::default()
            .image_view(albedo_view)
            .image_layout(vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL)];
        let albedo_sampler = [vk::DescriptorImageInfo::default().sampler(self.nearest_sampler)];
        let light_info = [vk::DescriptorImageInfo::default()
            .image_view(lightmap_view)
            .image_layout(vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL)];
        let light_sampler = [vk::DescriptorImageInfo::default().sampler(self.linear_clamp_sampler)];
        let shadow_info = [vk::DescriptorImageInfo::default()
            .image_view(shadow_view)
            .image_layout(vk::ImageLayout::DEPTH_STENCIL_READ_ONLY_OPTIMAL)];
        let shadow_samp_info = [vk::DescriptorImageInfo::default().sampler(shadow_sampler)];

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
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(5)
                .descriptor_type(vk::DescriptorType::STORAGE_BUFFER)
                .buffer_info(&ssbo_info),
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(6)
                .descriptor_type(vk::DescriptorType::SAMPLED_IMAGE)
                .image_info(&shadow_info),
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(7)
                .descriptor_type(vk::DescriptorType::SAMPLER)
                .image_info(&shadow_samp_info),
        ];
        unsafe { device.update_descriptor_sets(&writes, &[]) };
        self.cached_chunk_views[idx] = (albedo_view, lightmap_view, shadow_view);
        set
    }

    #[inline]
    pub fn get_or_update_sky_set(
        &mut self,
        device: &ash::Device,
        frame_index: usize,
        per_frame: &PerFrameGpuArena,
        ubo_range: u64,
    ) -> vk::DescriptorSet {
        let idx = frame_index % self.sky_sets.len();
        let set = self.sky_sets[idx];
        if self.sky_initialized[idx] {
            return set;
        }
        let ubo_info = [vk::DescriptorBufferInfo::default()
            .buffer(per_frame.buffer)
            .offset(per_frame.ubo_offset(idx))
            .range(ubo_range)];
        let writes = [vk::WriteDescriptorSet::default()
            .dst_set(set)
            .dst_binding(0)
            .descriptor_type(vk::DescriptorType::UNIFORM_BUFFER)
            .buffer_info(&ubo_info)];
        unsafe { device.update_descriptor_sets(&writes, &[]) };
        self.sky_initialized[idx] = true;
        set
    }

    #[inline]
    pub fn get_or_update_particle_set(
        &mut self,
        device: &ash::Device,
        frame_index: usize,
        per_frame: &PerFrameGpuArena,
        ubo_range: u64,
        particle_view: vk::ImageView,
        lightmap_view: vk::ImageView,
    ) -> vk::DescriptorSet {
        let idx = frame_index % self.particle_sets.len();
        let set = self.particle_sets[idx];
        if self.cached_particle_views[idx] == (particle_view, lightmap_view) {
            return set;
        }
        let ubo_info = [vk::DescriptorBufferInfo::default()
            .buffer(per_frame.buffer)
            .offset(per_frame.ubo_offset(idx))
            .range(ubo_range)];
        let albedo_info = [vk::DescriptorImageInfo::default()
            .image_view(particle_view)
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
        self.cached_particle_views[idx] = (particle_view, lightmap_view);
        set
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
        device.destroy_descriptor_pool(self.persistent_pool, None);
        device.destroy_sampler(self.linear_clamp_sampler, None);
        device.destroy_sampler(self.nearest_sampler, None);
        device.destroy_descriptor_set_layout(self.gui_layout, None);
        device.destroy_descriptor_set_layout(self.sky_layout, None);
        device.destroy_descriptor_set_layout(self.world_layout, None);
        device.destroy_descriptor_set_layout(self.chunk_layout, None);
    }
}
