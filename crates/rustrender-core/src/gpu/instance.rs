use crate::gpu::surface::NativeWindowHandle;
use crate::RenderError;
use ash::vk;
use std::ffi::{CStr, CString};

pub struct VkInstanceContext {
    pub entry: ash::Entry,
    pub instance: ash::Instance,
    pub surface_loader: Option<ash::khr::surface::Instance>,
    pub surface: vk::SurfaceKHR,
    pub validation_enabled: bool,
}

impl VkInstanceContext {
    pub fn new(
        window: NativeWindowHandle,
        enable_validation: bool,
    ) -> Result<Self, RenderError> {
        let entry = unsafe { ash::Entry::load() }
            .map_err(|e| RenderError::VulkanLoader(e.to_string()))?;

        let app_name = CString::new("RustRender").unwrap();
        let engine_name = CString::new("RustRender-Vulkan-Mobile").unwrap();

        // Target Vulkan 1.1 (broadly supported on Android 9+ Adreno 5xx/6xx/7xx & Mali Gxx)
        // while staying compatible with 1.0 loaders if 1.1 isn't reported.
        let loader_api = unsafe { entry.try_enumerate_instance_version() }
            .ok()
            .flatten()
            .unwrap_or(vk::API_VERSION_1_0);
        let api_version = if loader_api >= vk::API_VERSION_1_1 {
            vk::API_VERSION_1_1
        } else {
            vk::API_VERSION_1_0
        };

        let app_info = vk::ApplicationInfo::default()
            .application_name(&app_name)
            .application_version(vk::make_api_version(0, 0, 1, 0))
            .engine_name(&engine_name)
            .engine_version(vk::make_api_version(0, 0, 1, 0))
            .api_version(api_version);

        let extensions = window.required_instance_extensions();

        let validation_layer = CString::new("VK_LAYER_KHRONOS_validation").unwrap();
        let mut enabled_layers = Vec::new();
        let mut validation_active = false;

        if enable_validation {
            if let Ok(available) = unsafe { entry.enumerate_instance_layer_properties() } {
                let has_val = available.iter().any(|l| {
                    let name = unsafe { CStr::from_ptr(l.layer_name.as_ptr()) };
                    name == validation_layer.as_c_str()
                });
                if has_val {
                    enabled_layers.push(validation_layer.as_ptr());
                    validation_active = true;
                } else {
                    log::warn!("Validation requested but VK_LAYER_KHRONOS_validation not installed; continuing without validation.");
                }
            }
        }

        let create_info = vk::InstanceCreateInfo::default()
            .application_info(&app_info)
            .enabled_extension_names(&extensions)
            .enabled_layer_names(&enabled_layers);

        let instance = unsafe { entry.create_instance(&create_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateInstance", e))?;

        let (surface_loader, surface) = match unsafe { window.create_surface(&entry, &instance)? } {
            Some((loader, surf)) => (Some(loader), surf),
            None => (None, vk::SurfaceKHR::null()),
        };

        Ok(Self {
            entry,
            instance,
            surface_loader,
            surface,
            validation_enabled: validation_active,
        })
    }
}

impl Drop for VkInstanceContext {
    fn drop(&mut self) {
        unsafe {
            if let Some(ref loader) = self.surface_loader {
                if self.surface != vk::SurfaceKHR::null() {
                    loader.destroy_surface(self.surface, None);
                }
            }
            self.instance.destroy_instance(None);
        }
    }
}
