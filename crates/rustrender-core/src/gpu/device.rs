use crate::gpu::instance::VkInstanceContext;
use crate::gpu::profile::MobileGpuProfile;
use crate::RenderError;
use ash::vk;
use std::fs;
use std::path::{Path, PathBuf};

pub struct VkDeviceContext {
    pub physical_device: vk::PhysicalDevice,
    pub device: ash::Device,
    pub graphics_queue: vk::Queue,
    pub present_queue: vk::Queue,
    pub graphics_queue_family: u32,
    pub present_queue_family: u32,
    pub memory_properties: vk::PhysicalDeviceMemoryProperties,
    pub profile: MobileGpuProfile,
    pub pipeline_cache: vk::PipelineCache,
    pub pipeline_cache_path: Option<PathBuf>,
    pub has_swapchain_ext: bool,
}

impl VkDeviceContext {
    pub fn new(
        inst: &VkInstanceContext,
        pipeline_cache_path: Option<PathBuf>,
    ) -> Result<Self, RenderError> {
        let physical_devices = unsafe { inst.instance.enumerate_physical_devices() }
            .map_err(|e| RenderError::Vulkan("vkEnumeratePhysicalDevices", e))?;
        if physical_devices.is_empty() {
            return Err(RenderError::NoSuitableGpu);
        }

        let need_surface = inst.surface != vk::SurfaceKHR::null();
        let mut best: Option<(i32, vk::PhysicalDevice, u32, u32, MobileGpuProfile)> = None;

        for pd in physical_devices {
            let props = unsafe { inst.instance.get_physical_device_properties(pd) };
            let features = unsafe { inst.instance.get_physical_device_features(pd) };
            let queue_families =
                unsafe { inst.instance.get_physical_device_queue_family_properties(pd) };

            let mut graphics_idx = None;
            let mut present_idx = None;

            for (idx, qf) in queue_families.iter().enumerate() {
                let idx_u32 = idx as u32;
                if qf.queue_flags.contains(vk::QueueFlags::GRAPHICS) && graphics_idx.is_none() {
                    graphics_idx = Some(idx_u32);
                }
                if need_surface {
                    if let Some(ref loader) = inst.surface_loader {
                        let supported = unsafe {
                            loader
                                .get_physical_device_surface_support(pd, idx_u32, inst.surface)
                                .unwrap_or(false)
                        };
                        if supported {
                            if graphics_idx == Some(idx_u32) {
                                present_idx = Some(idx_u32);
                                break;
                            } else if present_idx.is_none() {
                                present_idx = Some(idx_u32);
                            }
                        }
                    }
                }
            }

            let Some(g_idx) = graphics_idx else {
                continue;
            };
            let p_idx = if need_surface {
                match present_idx {
                    Some(p) => p,
                    None => continue,
                }
            } else {
                g_idx
            };

            let profile = MobileGpuProfile::detect(&props, &features);
            let prefer_integrated = std::env::var("RUSTRENDER_PREFER_INTEGRATED")
                .map(|v| v == "1" || v.eq_ignore_ascii_case("true"))
                .unwrap_or(false);
            let mut score = if prefer_integrated {
                match props.device_type {
                    vk::PhysicalDeviceType::INTEGRATED_GPU => 1000,
                    vk::PhysicalDeviceType::DISCRETE_GPU => 600,
                    vk::PhysicalDeviceType::VIRTUAL_GPU => 200,
                    _ => 100,
                }
            } else {
                match props.device_type {
                    vk::PhysicalDeviceType::DISCRETE_GPU => 1000,
                    vk::PhysicalDeviceType::INTEGRATED_GPU => 600,
                    vk::PhysicalDeviceType::VIRTUAL_GPU => 200,
                    _ => 100,
                }
            };
            if g_idx == p_idx {
                score += 50;
            }
            if profile.is_tbdr {
                // On mobile SoCs there is usually one integrated TBDR GPU; prefer it over software/CPU.
                score += 100;
            }

            if best.as_ref().map(|b| score > b.0).unwrap_or(true) {
                best = Some((score, pd, g_idx, p_idx, profile));
            }
        }

        let (_, physical_device, graphics_queue_family, present_queue_family, profile) =
            best.ok_or(RenderError::NoSuitableGpu)?;

        log::info!(
            "Selected Vulkan GPU: {} ({} | Tier: {}, frames_in_flight={}, max_chunks={}, lazy_depth={}, FIFO={})",
            profile.device_name,
            profile.vendor.as_str(),
            profile.tier.as_str(),
            profile.max_frames_in_flight,
            profile.max_chunk_instances,
            profile.prefer_lazy_depth,
            profile.prefer_fifo_present
        );

        let queue_priority = [1.0f32];
        let mut queue_infos = vec![vk::DeviceQueueCreateInfo::default()
            .queue_family_index(graphics_queue_family)
            .queue_priorities(&queue_priority)];
        if present_queue_family != graphics_queue_family {
            queue_infos.push(
                vk::DeviceQueueCreateInfo::default()
                    .queue_family_index(present_queue_family)
                    .queue_priorities(&queue_priority),
            );
        }

        let mut device_extensions = Vec::new();
        if need_surface {
            device_extensions.push(ash::khr::swapchain::NAME.as_ptr());
        }

        let mut enabled_features = vk::PhysicalDeviceFeatures::default();
        if profile.supports_sampler_anisotropy {
            enabled_features.sampler_anisotropy = vk::TRUE;
        }
        if profile.supports_multi_draw_indirect {
            enabled_features.multi_draw_indirect = vk::TRUE;
        }
        if profile.supports_draw_indirect_first_instance {
            enabled_features.draw_indirect_first_instance = vk::TRUE;
        }

        let device_create_info = vk::DeviceCreateInfo::default()
            .queue_create_infos(&queue_infos)
            .enabled_extension_names(&device_extensions)
            .enabled_features(&enabled_features);

        let device = unsafe {
            inst.instance
                .create_device(physical_device, &device_create_info, None)
        }
        .map_err(|e| RenderError::Vulkan("vkCreateDevice", e))?;

        let graphics_queue = unsafe { device.get_device_queue(graphics_queue_family, 0) };
        let present_queue = unsafe { device.get_device_queue(present_queue_family, 0) };
        let memory_properties = unsafe {
            inst.instance
                .get_physical_device_memory_properties(physical_device)
        };

        // Load persistent VkPipelineCache from disk (dramatically cuts Adreno/Mali shader jank).
        let initial_cache_data = pipeline_cache_path
            .as_deref()
            .and_then(|p| fs::read(p).ok())
            .unwrap_or_default();

        let cache_info = vk::PipelineCacheCreateInfo::default().initial_data(&initial_cache_data);
        let pipeline_cache = unsafe { device.create_pipeline_cache(&cache_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreatePipelineCache", e))?;

        Ok(Self {
            physical_device,
            device,
            graphics_queue,
            present_queue,
            graphics_queue_family,
            present_queue_family,
            memory_properties,
            profile,
            pipeline_cache,
            pipeline_cache_path,
            has_swapchain_ext: need_surface,
        })
    }

    pub fn save_pipeline_cache(&self) {
        if let Some(ref path) = self.pipeline_cache_path {
            if let Ok(data) = unsafe { self.device.get_pipeline_cache_data(self.pipeline_cache) } {
                if !data.is_empty() {
                    if let Some(parent) = Path::new(path).parent() {
                        let _ = fs::create_dir_all(parent);
                    }
                    if let Err(e) = fs::write(path, &data) {
                        log::warn!("Failed to persist VkPipelineCache to {:?}: {e}", path);
                    } else {
                        log::info!(
                            "Saved VkPipelineCache ({} bytes) to {:?}",
                            data.len(),
                            path
                        );
                    }
                }
            }
        }
    }

    /// Finds a suitable Vulkan memory type index matching `type_bits` and `required` flags,
    /// preferring `preferred` flags when available (e.g. LAZILY_ALLOCATED on Adreno/Mali).
    pub fn find_memory_type(
        &self,
        type_bits: u32,
        required: vk::MemoryPropertyFlags,
        preferred: vk::MemoryPropertyFlags,
    ) -> Result<u32, RenderError> {
        let count = self.memory_properties.memory_type_count;
        let combined = required | preferred;
        for i in 0..count {
            if (type_bits & (1 << i)) != 0
                && self.memory_properties.memory_types[i as usize]
                    .property_flags
                    .contains(combined)
            {
                return Ok(i);
            }
        }
        for i in 0..count {
            if (type_bits & (1 << i)) != 0
                && self.memory_properties.memory_types[i as usize]
                    .property_flags
                    .contains(required)
            {
                return Ok(i);
            }
        }
        Err(RenderError::NoSuitableMemoryType)
    }

    pub fn find_supported_depth_format(&self, inst: &VkInstanceContext) -> vk::Format {
        // Prefer D24_UNORM_S8_UINT on Adreno/Mali (32-bit compact depth tile), fallback to D32_SFLOAT.
        let candidates = if self.profile.is_tbdr {
            [
                vk::Format::D24_UNORM_S8_UINT,
                vk::Format::D32_SFLOAT,
                vk::Format::D16_UNORM,
            ]
        } else {
            [
                vk::Format::D32_SFLOAT,
                vk::Format::D24_UNORM_S8_UINT,
                vk::Format::D16_UNORM,
            ]
        };
        for fmt in candidates {
            let props = unsafe {
                inst.instance
                    .get_physical_device_format_properties(self.physical_device, fmt)
            };
            if props
                .optimal_tiling_features
                .contains(vk::FormatFeatureFlags::DEPTH_STENCIL_ATTACHMENT)
            {
                return fmt;
            }
        }
        vk::Format::D32_SFLOAT
    }
}

impl Drop for VkDeviceContext {
    fn drop(&mut self) {
        unsafe {
            let _ = self.device.device_wait_idle();
            self.save_pipeline_cache();
            self.device.destroy_pipeline_cache(self.pipeline_cache, None);
            self.device.destroy_device(None);
        }
    }
}
