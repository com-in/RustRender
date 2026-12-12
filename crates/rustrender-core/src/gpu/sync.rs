use crate::gpu::device::VkDeviceContext;
use crate::RenderError;
use ash::vk;

pub struct FrameSyncSlot {
    pub image_available: vk::Semaphore,
    pub render_finished: vk::Semaphore,
    pub in_flight_fence: vk::Fence,
    pub command_pool: vk::CommandPool,
    pub command_buffer: vk::CommandBuffer,
}

pub struct FrameSyncManager {
    pub slots: Vec<FrameSyncSlot>,
    pub current_frame: usize,
}

impl FrameSyncManager {
    pub fn new(dev: &VkDeviceContext, frames_in_flight: usize) -> Result<Self, RenderError> {
        let mut slots = Vec::with_capacity(frames_in_flight);
        for _ in 0..frames_in_flight {
            let sem_info = vk::SemaphoreCreateInfo::default();
            let fence_info =
                vk::FenceCreateInfo::default().flags(vk::FenceCreateFlags::SIGNALED);
            let pool_info = vk::CommandPoolCreateInfo::default()
                .queue_family_index(dev.graphics_queue_family)
                .flags(vk::CommandPoolCreateFlags::TRANSIENT);

            let image_available = unsafe { dev.device.create_semaphore(&sem_info, None) }
                .map_err(|e| RenderError::Vulkan("vkCreateSemaphore(avail)", e))?;
            let render_finished = unsafe { dev.device.create_semaphore(&sem_info, None) }
                .map_err(|e| RenderError::Vulkan("vkCreateSemaphore(done)", e))?;
            let in_flight_fence = unsafe { dev.device.create_fence(&fence_info, None) }
                .map_err(|e| RenderError::Vulkan("vkCreateFence", e))?;
            let command_pool = unsafe { dev.device.create_command_pool(&pool_info, None) }
                .map_err(|e| RenderError::Vulkan("vkCreateCommandPool", e))?;

            let alloc_info = vk::CommandBufferAllocateInfo::default()
                .command_pool(command_pool)
                .level(vk::CommandBufferLevel::PRIMARY)
                .command_buffer_count(1);
            let command_buffer = unsafe { dev.device.allocate_command_buffers(&alloc_info) }
                .map_err(|e| RenderError::Vulkan("vkAllocateCommandBuffers", e))?[0];

            slots.push(FrameSyncSlot {
                image_available,
                render_finished,
                in_flight_fence,
                command_pool,
                command_buffer,
            });
        }

        Ok(Self {
            slots,
            current_frame: 0,
        })
    }

    pub fn current(&self) -> &FrameSyncSlot {
        &self.slots[self.current_frame]
    }

    pub fn advance(&mut self) {
        self.current_frame = (self.current_frame + 1) % self.slots.len();
    }

    pub unsafe fn destroy(&mut self, device: &ash::Device) {
        for slot in &self.slots {
            device.destroy_command_pool(slot.command_pool, None);
            device.destroy_fence(slot.in_flight_fence, None);
            device.destroy_semaphore(slot.render_finished, None);
            device.destroy_semaphore(slot.image_available, None);
        }
        self.slots.clear();
    }
}
