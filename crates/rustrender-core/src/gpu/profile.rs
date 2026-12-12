use ash::vk;
use std::ffi::CStr;

/// Hardware tier automatically selected at startup to apply optimal PC or Mobile Vulkan paths.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GpuTier {
    /// Desktop discrete GPU (NVIDIA RTX / AMD Radeon RX / Intel Arc):
    /// 3 frames-in-flight, 64 MiB slabs, 16K chunk instances, MAILBOX/IMMEDIATE present, 8x anisotropy.
    DesktopDiscrete,
    /// Desktop/Laptop integrated GPU (AMD Radeon 610M/780M, Intel Iris Xe/Arc iGPU):
    /// Unified RAM aware, 2 frames-in-flight, 32 MiB slabs, 8K chunk instances, MAILBOX present, 4x anisotropy.
    DesktopIntegrated,
    /// Mobile TBDR GPU (Qualcomm Adreno, ARM Mali/Immortalis, PowerVR):
    /// Transient LAZILY_ALLOCATED tile depth, 2 frames-in-flight, 16 MiB slabs, 4K chunk instances,
    /// FIFO thermal-friendly present, Android Pre-Rotation.
    MobileTbdr,
}

impl GpuTier {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::DesktopDiscrete => "Desktop Discrete (High-Throughput)",
            Self::DesktopIntegrated => "Desktop Integrated (Unified Memory)",
            Self::MobileTbdr => "Mobile TBDR (Tile-Based Low-Power)",
        }
    }
}

/// Detected GPU architecture vendor for driver-specific PC & mobile Vulkan tuning.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GpuVendor {
    QualcommAdreno,
    ArmMali,
    ImgTecPowerVR,
    Nvidia,
    Amd,
    Intel,
    Unknown(u32),
}

impl GpuVendor {
    pub fn from_vendor_id(id: u32) -> Self {
        match id {
            0x5143 => Self::QualcommAdreno,
            0x13B5 => Self::ArmMali,
            0x1010 => Self::ImgTecPowerVR,
            0x10DE => Self::Nvidia,
            0x1002 => Self::Amd,
            0x8086 => Self::Intel,
            other => Self::Unknown(other),
        }
    }

    pub fn is_mobile_tbdr(self) -> bool {
        matches!(
            self,
            Self::QualcommAdreno | Self::ArmMali | Self::ImgTecPowerVR
        )
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::QualcommAdreno => "Qualcomm Adreno (TBDR)",
            Self::ArmMali => "ARM Mali (TBDR)",
            Self::ImgTecPowerVR => "Imagination PowerVR (TBDR)",
            Self::Nvidia => "NVIDIA",
            Self::Amd => "AMD",
            Self::Intel => "Intel",
            Self::Unknown(_) => "Unknown",
        }
    }
}

/// Hardware-tuned rendering profile automatically derived from VkPhysicalDeviceProperties.
/// Adapts memory slabs, frames-in-flight, anisotropy, present mode, and chunk instance limits
/// across Desktop PC (NVIDIA/AMD/Intel) and Mobile (Adreno/Mali).
#[derive(Debug, Clone)]
pub struct MobileGpuProfile {
    pub device_name: String,
    pub vendor: GpuVendor,
    pub tier: GpuTier,
    pub vendor_id: u32,
    pub device_id: u32,
    pub api_version: u32,
    pub driver_version: u32,
    pub is_tbdr: bool,
    pub prefer_lazy_depth: bool,
    pub prefer_fifo_present: bool,
    pub prefer_immediate_present: bool,
    pub use_pre_rotation: bool,
    pub max_frames_in_flight: usize,
    pub max_chunk_instances: usize,
    pub staging_ring_bytes: usize,
    pub chunk_arena_slab_bytes: usize,
    pub max_memory_allocation_count: u32,
    pub min_ubo_alignment: u64,
    pub min_ssbo_alignment: u64,
    pub max_push_constants_size: u32,
    pub max_anisotropy: f32,
    pub supports_sampler_anisotropy: bool,
    pub supports_multi_draw_indirect: bool,
    pub supports_draw_indirect_first_instance: bool,
}

impl MobileGpuProfile {
    pub fn detect(
        props: &vk::PhysicalDeviceProperties,
        features: &vk::PhysicalDeviceFeatures,
    ) -> Self {
        let device_name = unsafe { CStr::from_ptr(props.device_name.as_ptr()) }
            .to_string_lossy()
            .into_owned();
        let vendor = GpuVendor::from_vendor_id(props.vendor_id);
        let is_tbdr = vendor.is_mobile_tbdr()
            || cfg!(target_os = "android")
            || device_name.contains("Adreno")
            || device_name.contains("Mali")
            || device_name.contains("Immortalis")
            || device_name.contains("Xclipse");

        let tier = if is_tbdr {
            GpuTier::MobileTbdr
        } else if props.device_type == vk::PhysicalDeviceType::DISCRETE_GPU {
            GpuTier::DesktopDiscrete
        } else {
            GpuTier::DesktopIntegrated
        };

        let (
            max_frames_in_flight,
            max_chunk_instances,
            staging_ring_bytes,
            chunk_arena_slab_bytes,
            max_anisotropy,
        ) = match tier {
            GpuTier::DesktopDiscrete => (
                3,                      // Triple-buffered CPU/GPU pipeline for 144Hz-360Hz PC monitors
                16_384,                 // Supports up to 32-chunk PC render distance!
                64 * 1024 * 1024,       // 64 MiB staging ring (single-frame burst chunk uploads)
                64 * 1024 * 1024,       // 64 MiB VRAM slabs (1 slab holds ~8,500 chunk sections!)
                props.limits.max_sampler_anisotropy.min(16.0),
            ),
            GpuTier::DesktopIntegrated => (
                2,
                8_192,                  // Supports up to 24-chunk render distance
                32 * 1024 * 1024,
                32 * 1024 * 1024,
                props.limits.max_sampler_anisotropy.min(4.0),
            ),
            GpuTier::MobileTbdr => (
                2,                      // Low touch latency & lower RAM footprint
                4_096,                  // Optimal for 8-16 chunk mobile render distance
                16 * 1024 * 1024,
                16 * 1024 * 1024,
                props.limits.max_sampler_anisotropy.min(4.0),
            ),
        };

        let present_env = std::env::var("RUSTRENDER_PRESENT_MODE")
            .unwrap_or_default()
            .to_ascii_lowercase();
        let prefer_fifo_present = match present_env.as_str() {
            "fifo" | "vsync" => true,
            "mailbox" | "immediate" | "uncapped" => false,
            _ => tier == GpuTier::MobileTbdr,
        };
        let prefer_immediate_present = present_env == "immediate" || present_env == "uncapped";

        Self {
            device_name,
            vendor,
            tier,
            vendor_id: props.vendor_id,
            device_id: props.device_id,
            api_version: props.api_version,
            driver_version: props.driver_version,
            is_tbdr,
            prefer_lazy_depth: tier == GpuTier::MobileTbdr,
            prefer_fifo_present,
            prefer_immediate_present,
            use_pre_rotation: cfg!(target_os = "android") || tier == GpuTier::MobileTbdr,
            max_frames_in_flight,
            max_chunk_instances,
            staging_ring_bytes,
            chunk_arena_slab_bytes,
            max_memory_allocation_count: props.limits.max_memory_allocation_count,
            min_ubo_alignment: props.limits.min_uniform_buffer_offset_alignment.max(256),
            min_ssbo_alignment: props.limits.min_storage_buffer_offset_alignment.max(256),
            max_push_constants_size: props.limits.max_push_constants_size,
            max_anisotropy,
            supports_sampler_anisotropy: features.sampler_anisotropy == vk::TRUE,
            supports_multi_draw_indirect: features.multi_draw_indirect == vk::TRUE,
            supports_draw_indirect_first_instance: features.draw_indirect_first_instance == vk::TRUE,
        }
    }
}
