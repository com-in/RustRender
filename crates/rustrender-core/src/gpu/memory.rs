use crate::gpu::device::VkDeviceContext;
use crate::RenderError;
use ash::vk;
use std::ptr::NonNull;

#[inline]
pub fn align_up(value: u64, alignment: u64) -> u64 {
    if alignment <= 1 {
        return value;
    }
    (value + alignment - 1) & !(alignment - 1)
}

/// Handle to a sub-allocated slice inside a device-local Slab Arena.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ArenaAllocation {
    pub slab_index: usize,
    pub buffer: vk::Buffer,
    pub offset: u64,
    pub size: u64,
}

#[derive(Debug, Clone, Copy)]
struct FreeRange {
    offset: u64,
    size: u64,
}

struct DeviceBufferSlab {
    buffer: vk::Buffer,
    memory: vk::DeviceMemory,
    capacity: u64,
    free_list: Vec<FreeRange>,
    used_bytes: u64,
}

impl DeviceBufferSlab {
    fn new(
        dev: &VkDeviceContext,
        capacity: u64,
        usage: vk::BufferUsageFlags,
    ) -> Result<Self, RenderError> {
        let buf_info = vk::BufferCreateInfo::default()
            .size(capacity)
            .usage(usage | vk::BufferUsageFlags::TRANSFER_DST)
            .sharing_mode(vk::SharingMode::EXCLUSIVE);

        let buffer = unsafe { dev.device.create_buffer(&buf_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateBuffer(slab)", e))?;

        let mem_req = unsafe { dev.device.get_buffer_memory_requirements(buffer) };
        let mem_type = dev.find_memory_type(
            mem_req.memory_type_bits,
            vk::MemoryPropertyFlags::DEVICE_LOCAL,
            vk::MemoryPropertyFlags::empty(),
        )?;

        let alloc_info = vk::MemoryAllocateInfo::default()
            .allocation_size(mem_req.size)
            .memory_type_index(mem_type);

        let memory = unsafe { dev.device.allocate_memory(&alloc_info, None) }
            .map_err(|e| RenderError::Vulkan("vkAllocateMemory(slab)", e))?;

        unsafe { dev.device.bind_buffer_memory(buffer, memory, 0) }
            .map_err(|e| RenderError::Vulkan("vkBindBufferMemory(slab)", e))?;

        Ok(Self {
            buffer,
            memory,
            capacity,
            free_list: vec![FreeRange {
                offset: 0,
                size: capacity,
            }],
            used_bytes: 0,
        })
    }

    fn allocate(&mut self, size: u64, alignment: u64) -> Option<u64> {
        if size == 0 {
            return Some(0);
        }
        // Best-fit search keeps fragmentation low across thousands of chunk rebuilds.
        let mut best_idx: Option<usize> = None;
        let mut best_waste = u64::MAX;

        for (i, range) in self.free_list.iter().enumerate() {
            let aligned = align_up(range.offset, alignment);
            let pad = aligned - range.offset;
            if range.size >= pad + size {
                let waste = range.size - (pad + size);
                if waste < best_waste {
                    best_waste = waste;
                    best_idx = Some(i);
                }
            }
        }

        let idx = best_idx?;
        let range = self.free_list.remove(idx);
        let aligned = align_up(range.offset, alignment);
        let pad = aligned - range.offset;
        let tail_offset = aligned + size;
        let tail_size = (range.offset + range.size) - tail_offset;

        if pad > 0 {
            self.free_list.push(FreeRange {
                offset: range.offset,
                size: pad,
            });
        }
        if tail_size > 0 {
            self.free_list.push(FreeRange {
                offset: tail_offset,
                size: tail_size,
            });
        }
        self.free_list.sort_unstable_by_key(|r| r.offset);
        self.used_bytes += size;
        Some(aligned)
    }

    fn free(&mut self, offset: u64, size: u64) {
        if size == 0 {
            return;
        }
        self.used_bytes = self.used_bytes.saturating_sub(size);
        self.free_list.push(FreeRange { offset, size });
        self.free_list.sort_unstable_by_key(|r| r.offset);

        // Coalesce adjacent free blocks immediately.
        let mut merged: Vec<FreeRange> = Vec::with_capacity(self.free_list.len());
        for r in self.free_list.drain(..) {
            if let Some(last) = merged.last_mut() {
                if last.offset + last.size == r.offset {
                    last.size += r.size;
                    continue;
                }
            }
            merged.push(r);
        }
        self.free_list = merged;
    }

    unsafe fn destroy(&mut self, device: &ash::Device) {
        device.destroy_buffer(self.buffer, None);
        device.free_memory(self.memory, None);
    }
}

/// Mobile-first device-local arena allocator for chunk geometry.
/// Packs thousands of chunk sections into a handful of large VkDeviceMemory slabs,
/// respecting Android's 4096 `maxMemoryAllocationCount` limit and eliminating allocator stalls.
pub struct ChunkBufferArena {
    slabs: Vec<DeviceBufferSlab>,
    slab_size: u64,
    usage: vk::BufferUsageFlags,
}

impl ChunkBufferArena {
    pub fn new(slab_size: u64, usage: vk::BufferUsageFlags) -> Self {
        Self {
            slabs: Vec::new(),
            slab_size: slab_size.max(4 * 1024 * 1024),
            usage,
        }
    }

    pub fn allocate(
        &mut self,
        dev: &VkDeviceContext,
        size: u64,
        alignment: u64,
    ) -> Result<ArenaAllocation, RenderError> {
        let align = alignment.max(16);
        for (idx, slab) in self.slabs.iter_mut().enumerate() {
            if let Some(offset) = slab.allocate(size, align) {
                return Ok(ArenaAllocation {
                    slab_index: idx,
                    buffer: slab.buffer,
                    offset,
                    size,
                });
            }
        }

        let new_cap = self.slab_size.max(align_up(size, 65536));
        let mut slab = DeviceBufferSlab::new(dev, new_cap, self.usage)?;
        let offset = slab
            .allocate(size, align)
            .ok_or(RenderError::OutOfArenaMemory)?;
        let buffer = slab.buffer;
        let slab_index = self.slabs.len();
        self.slabs.push(slab);
        Ok(ArenaAllocation {
            slab_index,
            buffer,
            offset,
            size,
        })
    }

    pub fn free(&mut self, alloc: ArenaAllocation) {
        if let Some(slab) = self.slabs.get_mut(alloc.slab_index) {
            slab.free(alloc.offset, alloc.size);
        }
    }

    pub fn total_allocated_bytes(&self) -> u64 {
        self.slabs.iter().map(|s| s.capacity).sum()
    }

    pub fn total_used_bytes(&self) -> u64 {
        self.slabs.iter().map(|s| s.used_bytes).sum()
    }

    pub fn slab_count(&self) -> u32 {
        self.slabs.len() as u32
    }

    pub unsafe fn destroy(&mut self, device: &ash::Device) {
        for slab in &mut self.slabs {
            slab.destroy(device);
        }
        self.slabs.clear();
    }
}

/// Persistently-mapped Host-Visible Coherent ring buffer partitioned across frames-in-flight.
/// Used for zero-allocation per-frame uploads: entities, particles, GUI vertices, UBOs, and chunk/texture staging.
pub struct StagingRingBuffer {
    pub buffer: vk::Buffer,
    pub memory: vk::DeviceMemory,
    mapped_ptr: NonNull<u8>,
    total_size: u64,
    frame_slice_size: u64,
    frames_in_flight: usize,
    frame_cursor: Vec<u64>,
    bytes_written_this_frame: u64,
}

// SAFETY: Synchronized externally on the single Vulkan render thread.
unsafe impl Send for StagingRingBuffer {}
unsafe impl Sync for StagingRingBuffer {}

#[derive(Debug, Clone, Copy)]
pub struct StagingSlice {
    pub buffer: vk::Buffer,
    pub offset: u64,
    pub size: u64,
}

impl StagingRingBuffer {
    pub fn new(
        dev: &VkDeviceContext,
        total_bytes: u64,
        frames_in_flight: usize,
    ) -> Result<Self, RenderError> {
        let frames = frames_in_flight.max(1);
        let frame_slice_size = align_up(total_bytes / frames as u64, 4096);
        let total_size = frame_slice_size * frames as u64;

        let buf_info = vk::BufferCreateInfo::default()
            .size(total_size)
            .usage(
                vk::BufferUsageFlags::TRANSFER_SRC
                    | vk::BufferUsageFlags::VERTEX_BUFFER
                    | vk::BufferUsageFlags::INDEX_BUFFER
                    | vk::BufferUsageFlags::UNIFORM_BUFFER,
            )
            .sharing_mode(vk::SharingMode::EXCLUSIVE);

        let buffer = unsafe { dev.device.create_buffer(&buf_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateBuffer(staging)", e))?;

        let mem_req = unsafe { dev.device.get_buffer_memory_requirements(buffer) };
        let mem_type = dev.find_memory_type(
            mem_req.memory_type_bits,
            vk::MemoryPropertyFlags::HOST_VISIBLE | vk::MemoryPropertyFlags::HOST_COHERENT,
            vk::MemoryPropertyFlags::DEVICE_LOCAL, // Prefer ReBAR / Unified Mobile LPDDR!
        )?;

        let alloc_info = vk::MemoryAllocateInfo::default()
            .allocation_size(mem_req.size)
            .memory_type_index(mem_type);

        let memory = unsafe { dev.device.allocate_memory(&alloc_info, None) }
            .map_err(|e| RenderError::Vulkan("vkAllocateMemory(staging)", e))?;

        unsafe { dev.device.bind_buffer_memory(buffer, memory, 0) }
            .map_err(|e| RenderError::Vulkan("vkBindBufferMemory(staging)", e))?;

        let raw_ptr = unsafe {
            dev.device
                .map_memory(memory, 0, total_size, vk::MemoryMapFlags::empty())
        }
        .map_err(|e| RenderError::Vulkan("vkMapMemory(staging)", e))?;

        let mapped_ptr = NonNull::new(raw_ptr as *mut u8)
            .ok_or_else(|| RenderError::InvalidConfig("vkMapMemory returned null".into()))?;

        Ok(Self {
            buffer,
            memory,
            mapped_ptr,
            total_size,
            frame_slice_size,
            frames_in_flight: frames,
            frame_cursor: vec![0; frames],
            bytes_written_this_frame: 0,
        })
    }

    pub fn reset_frame(&mut self, frame_index: usize) {
        let idx = frame_index % self.frames_in_flight;
        self.frame_cursor[idx] = 0;
        self.bytes_written_this_frame = 0;
    }

    /// Writes `data` into the active frame's staging partition with the requested alignment.
    pub fn write_bytes(
        &mut self,
        frame_index: usize,
        data: &[u8],
        alignment: u64,
    ) -> Result<StagingSlice, RenderError> {
        let idx = frame_index % self.frames_in_flight;
        let local_offset = align_up(self.frame_cursor[idx], alignment.max(16));
        let len = data.len() as u64;
        if local_offset + len > self.frame_slice_size {
            return Err(RenderError::StagingRingFull {
                requested: len,
                available: self.frame_slice_size.saturating_sub(local_offset),
            });
        }
        let global_offset = idx as u64 * self.frame_slice_size + local_offset;
        unsafe {
            std::ptr::copy_nonoverlapping(
                data.as_ptr(),
                self.mapped_ptr.as_ptr().add(global_offset as usize),
                data.len(),
            );
        }
        self.frame_cursor[idx] = local_offset + len;
        self.bytes_written_this_frame += len;
        Ok(StagingSlice {
            buffer: self.buffer,
            offset: global_offset,
            size: len,
        })
    }

    pub fn write_slice<T: bytemuck::Pod>(
        &mut self,
        frame_index: usize,
        items: &[T],
        alignment: u64,
    ) -> Result<StagingSlice, RenderError> {
        self.write_bytes(frame_index, bytemuck::cast_slice(items), alignment)
    }

    pub fn bytes_written_this_frame(&self) -> u64 {
        self.bytes_written_this_frame
    }

    pub fn available_bytes(&self, frame_index: usize) -> u64 {
        let idx = frame_index % self.frames_in_flight;
        self.frame_slice_size.saturating_sub(self.frame_cursor[idx])
    }

    pub fn total_size(&self) -> u64 {
        self.total_size
    }

    pub unsafe fn destroy(&mut self, device: &ash::Device) {
        device.unmap_memory(self.memory);
        device.destroy_buffer(self.buffer, None);
        device.free_memory(self.memory, None);
    }
}

/// Helper to create a 2D image and bind memory (supports TBDR LAZILY_ALLOCATED transient depth!).
pub fn create_image_2d(
    dev: &VkDeviceContext,
    width: u32,
    height: u32,
    format: vk::Format,
    usage: vk::ImageUsageFlags,
    required_mem: vk::MemoryPropertyFlags,
    preferred_mem: vk::MemoryPropertyFlags,
) -> Result<(vk::Image, vk::DeviceMemory), RenderError> {
    let info = vk::ImageCreateInfo::default()
        .image_type(vk::ImageType::TYPE_2D)
        .format(format)
        .extent(vk::Extent3D {
            width: width.max(1),
            height: height.max(1),
            depth: 1,
        })
        .mip_levels(1)
        .array_layers(1)
        .samples(vk::SampleCountFlags::TYPE_1)
        .tiling(vk::ImageTiling::OPTIMAL)
        .usage(usage)
        .sharing_mode(vk::SharingMode::EXCLUSIVE)
        .initial_layout(vk::ImageLayout::UNDEFINED);

    let image = unsafe { dev.device.create_image(&info, None) }
        .map_err(|e| RenderError::Vulkan("vkCreateImage", e))?;

    let req = unsafe { dev.device.get_image_memory_requirements(image) };
    let mem_type = dev.find_memory_type(req.memory_type_bits, required_mem, preferred_mem)?;

    let alloc_info = vk::MemoryAllocateInfo::default()
        .allocation_size(req.size)
        .memory_type_index(mem_type);

    let memory = unsafe { dev.device.allocate_memory(&alloc_info, None) }
        .map_err(|e| RenderError::Vulkan("vkAllocateMemory(image)", e))?;

    unsafe { dev.device.bind_image_memory(image, memory, 0) }
        .map_err(|e| RenderError::Vulkan("vkBindImageMemory", e))?;

    Ok((image, memory))
}
