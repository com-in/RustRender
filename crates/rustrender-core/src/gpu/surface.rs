use crate::RenderError;
use ash::vk;
use std::ffi::c_void;

/// Cross-platform native window handle passed from Minecraft (GLFW / Win32 / PojavLauncher ANativeWindow).
#[derive(Debug, Clone, Copy)]
pub enum NativeWindowHandle {
    /// Offscreen headless rendering mode for verification tests & benchmarks.
    Headless { width: u32, height: u32 },
    /// Windows desktop (GLFW `glfwGetWin32Window`).
    Win32 { hwnd: isize, hinstance: isize },
    /// Android ARM64 (`ANativeWindow*` from PojavLauncher / SurfaceHolder / Java Surface).
    Android { a_native_window: *mut c_void },
    /// Linux X11 (`Display*` + XID).
    Xlib { display: *mut c_void, window: u64 },
    /// Linux Wayland (`wl_display*` + `wl_surface*`).
    Wayland {
        display: *mut c_void,
        surface: *mut c_void,
    },
}

// SAFETY: Window handles are opaque OS pointers synchronized externally on the render thread.
unsafe impl Send for NativeWindowHandle {}
unsafe impl Sync for NativeWindowHandle {}

impl NativeWindowHandle {
    pub fn is_headless(&self) -> bool {
        matches!(self, Self::Headless { .. })
    }

    pub fn required_instance_extensions(&self) -> Vec<*const std::ffi::c_char> {
        match self {
            Self::Headless { .. } => Vec::new(),
            Self::Win32 { .. } => vec![
                ash::khr::surface::NAME.as_ptr(),
                ash::khr::win32_surface::NAME.as_ptr(),
            ],
            Self::Android { .. } => vec![
                ash::khr::surface::NAME.as_ptr(),
                ash::khr::android_surface::NAME.as_ptr(),
            ],
            Self::Xlib { .. } => vec![
                ash::khr::surface::NAME.as_ptr(),
                ash::khr::xlib_surface::NAME.as_ptr(),
            ],
            Self::Wayland { .. } => vec![
                ash::khr::surface::NAME.as_ptr(),
                ash::khr::wayland_surface::NAME.as_ptr(),
            ],
        }
    }

    /// Creates a `VkSurfaceKHR` for non-headless window handles.
    pub unsafe fn create_surface(
        &self,
        entry: &ash::Entry,
        instance: &ash::Instance,
    ) -> Result<Option<(ash::khr::surface::Instance, vk::SurfaceKHR)>, RenderError> {
        match *self {
            Self::Headless { .. } => Ok(None),
            Self::Win32 { hwnd, hinstance } => {
                let surface_loader = ash::khr::surface::Instance::new(entry, instance);
                let win32_loader = ash::khr::win32_surface::Instance::new(entry, instance);
                let info = vk::Win32SurfaceCreateInfoKHR::default()
                    .hwnd(hwnd)
                    .hinstance(hinstance);
                let surface = win32_loader
                    .create_win32_surface(&info, None)
                    .map_err(|e| RenderError::Vulkan("vkCreateWin32SurfaceKHR", e))?;
                Ok(Some((surface_loader, surface)))
            }
            Self::Android { a_native_window } => {
                if a_native_window.is_null() {
                    return Err(RenderError::InvalidConfig(
                        "ANativeWindow pointer is null".into(),
                    ));
                }
                let surface_loader = ash::khr::surface::Instance::new(entry, instance);
                let android_loader = ash::khr::android_surface::Instance::new(entry, instance);
                let info = vk::AndroidSurfaceCreateInfoKHR::default().window(a_native_window);
                let surface = android_loader
                    .create_android_surface(&info, None)
                    .map_err(|e| RenderError::Vulkan("vkCreateAndroidSurfaceKHR", e))?;
                Ok(Some((surface_loader, surface)))
            }
            Self::Xlib { display, window } => {
                let surface_loader = ash::khr::surface::Instance::new(entry, instance);
                let xlib_loader = ash::khr::xlib_surface::Instance::new(entry, instance);
                let info = vk::XlibSurfaceCreateInfoKHR::default()
                    .dpy(display as *mut _)
                    .window(window as _);
                let surface = xlib_loader
                    .create_xlib_surface(&info, None)
                    .map_err(|e| RenderError::Vulkan("vkCreateXlibSurfaceKHR", e))?;
                Ok(Some((surface_loader, surface)))
            }
            Self::Wayland { display, surface } => {
                let surface_loader = ash::khr::surface::Instance::new(entry, instance);
                let wayland_loader = ash::khr::wayland_surface::Instance::new(entry, instance);
                let info = vk::WaylandSurfaceCreateInfoKHR::default()
                    .display(display)
                    .surface(surface);
                let surf = wayland_loader
                    .create_wayland_surface(&info, None)
                    .map_err(|e| RenderError::Vulkan("vkCreateWaylandSurfaceKHR", e))?;
                Ok(Some((surface_loader, surf)))
            }
        }
    }
}
