use ash::vk;
use std::ffi::CStr;

/// Detected GPU architecture vendor for driver-specific mobile Vulkan tuning.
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
/// Encodes best practices for Adreno, Mali, and desktop GPUs.
#[derive(Debug, Clone)]
pub struct MobileGpuProfile {
    pub device_name: String,
    pub vendor: GpuVendor,
    pub vendor_id: u32,
    pub device_id: u32,
    pub api_version: u32,
    pub driver_version: u32,
    pub is_tbdr: bool,
    pub prefer_lazy_depth: bool,
    pub prefer_fifo_present: bool,
    pub use_pre_rotation: bool,
    pub max_frames_in_flight: usize,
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
            || device_name.contains("Adreno")
            || device_name.contains("Mali")
            || device_name.contains("Immortalis")
            || device_name.contains("Xclipse");

        // On mobile TBDR GPUs (Adreno/Mali):
        // - Keep frames in flight at 2 to reduce RAM & touch latency.
        // - Use FIFO present mode to prevent battery drain & thermal throttling.
        // - Enable transient lazily-allocated depth attachment so depth never leaves on-chip tile SRAM.
        // - Use 16 MiB slabs for chunk vertex arena to keep vkAllocateMemory count tiny (< 32).
        let (staging_ring_bytes, chunk_arena_slab_bytes, max_anisotropy) = if is_tbdr {
            (
                16 * 1024 * 1024,
                16 * 1024 * 1024,
                props.limits.max_sampler_anisotropy.min(4.0),
            )
        } else {
            (
                32 * 1024 * 1024,
                32 * 1024 * 1024,
                props.limits.max_sampler_anisotropy.min(8.0),
            )
        };

        Self {
            device_name,
            vendor,
            vendor_id: props.vendor_id,
            device_id: props.device_id,
            api_version: props.api_version,
            driver_version: props.driver_version,
            is_tbdr,
            prefer_lazy_depth: is_tbdr,
            prefer_fifo_present: is_tbdr,
            use_pre_rotation: cfg!(target_os = "android") || is_tbdr,
            max_frames_in_flight: 2,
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
