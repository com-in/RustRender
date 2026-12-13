pub mod gl_compat;
pub mod gpu;
pub mod pipeline;
pub mod scene;
pub mod telemetry;
pub mod terrain_mdi;

use crate::gpu::device::VkDeviceContext;
use crate::gpu::instance::VkInstanceContext;
use crate::gpu::memory::{PerFrameGpuArena, StagingRingBuffer};
use crate::gpu::profile::MobileGpuProfile;
use crate::gpu::surface::NativeWindowHandle;
use crate::gpu::swapchain::SwapchainTarget;
use crate::gpu::sync::FrameSyncManager;
use crate::pipeline::descriptors::DescriptorSystem;
use crate::pipeline::pipelines::RenderPipelines;
use crate::pipeline::render_pass::create_main_render_pass;
use crate::pipeline::shadow::ShadowMapTarget;
use crate::pipeline::texture::TextureRegistry;
use crate::scene::camera::{CameraState, FrameUniforms, ShaderConfig};
use crate::scene::chunk::{ChunkManager, ChunkRenderLayer, ChunkSectionPos, ChunkVertex};
use crate::scene::entity::{EntityRenderer, EntityVertex};
use crate::scene::gui::{GuiRenderer, GuiScissor, GuiVertex};
use crate::scene::mesher::{ChunkMesher, PaddedChunkSection, VoxelCell};
use crate::scene::particle::{ParticleRenderer, ParticleVertex, SkyRenderer};
use crate::telemetry::{FrameCounters, FrameTelemetry, TelemetrySnapshot};
use ash::vk;
use std::path::PathBuf;
use thiserror::Error;

#[derive(Debug, Error)]
pub enum RenderError {
    #[error("Failed to load Vulkan runtime library: {0}")]
    VulkanLoader(String),
    #[error("Vulkan call `{0}` failed with {1:?}")]
    Vulkan(&'static str, vk::Result),
    #[error("No suitable Vulkan GPU found")]
    NoSuitableGpu,
    #[error("No suitable Vulkan memory type found")]
    NoSuitableMemoryType,
    #[error("Invalid renderer configuration: {0}")]
    InvalidConfig(String),
    #[error("Chunk GPU arena out of memory")]
    OutOfArenaMemory,
    #[error("Staging ring buffer full (requested {requested} bytes, available {available} bytes)")]
    StagingRingFull { requested: u64, available: u64 },
}

#[derive(Debug, Clone)]
pub struct RendererConfig {
    pub width: u32,
    pub height: u32,
    pub enable_validation: bool,
    pub pipeline_cache_path: Option<PathBuf>,
    pub enable_greedy_meshing: bool,
}

impl Default for RendererConfig {
    fn default() -> Self {
        Self {
            width: 1280,
            height: 720,
            enable_validation: false,
            pipeline_cache_path: Some(PathBuf::from("rustrender_pipeline_cache.bin")),
            enable_greedy_meshing: true,
        }
    }
}

/// Extreme-performance mobile-first Vulkan renderer for Minecraft Java Edition.
///
/// Field drop order is strictly ordered (child resources first, `dev` before `inst` last!)
/// so `vkDestroyDevice` ALWAYS completes before `vkDestroyInstance`.
pub struct RustRenderer {
    config: RendererConfig,
    render_pass: vk::RenderPass,
    target: SwapchainTarget,
    shadow_target: ShadowMapTarget,
    descriptors: DescriptorSystem,
    pipelines: RenderPipelines,
    per_frame: PerFrameGpuArena,
    staging: StagingRingBuffer,
    sync: FrameSyncManager,
    textures: TextureRegistry,
    pub camera: CameraState,
    pub chunks: ChunkManager,
    pub entities: EntityRenderer,
    pub sky: SkyRenderer,
    pub particles: ParticleRenderer,
    pub gui: GuiRenderer,
    telemetry: FrameTelemetry,
    needs_resize: Option<(u32, u32)>,
    frame_active: bool,
    dev: VkDeviceContext,
    inst: VkInstanceContext,
}

impl RustRenderer {
    pub fn new(window: NativeWindowHandle, config: RendererConfig) -> Result<Self, RenderError> {
        let inst = VkInstanceContext::new(window, config.enable_validation)?;
        let dev = VkDeviceContext::new(&inst, config.pipeline_cache_path.clone())?;

        let (init_w, init_h) = match window {
            NativeWindowHandle::Headless { width, height } => (width.max(1), height.max(1)),
            _ => (config.width.max(1), config.height.max(1)),
        };

        let mut target = SwapchainTarget::new(&inst, &dev, init_w, init_h, None)?;
        let render_pass = create_main_render_pass(
            &dev,
            target.color_format,
            target.depth_format,
            target.is_headless,
        )?;
        target.build_framebuffers(&dev.device, render_pass)?;

        let frames_in_flight = dev.profile.max_frames_in_flight;
        let default_shadow_res = if dev.profile.is_tbdr { 512 } else { 1024 };
        let shadow_target = ShadowMapTarget::new(&dev, default_shadow_res)?;
        let descriptors = DescriptorSystem::new(&dev, frames_in_flight)?;
        let pipelines =
            RenderPipelines::new(&dev, &descriptors, render_pass, shadow_target.render_pass)?;
        let per_frame = PerFrameGpuArena::new(&dev, frames_in_flight)?;
        let staging = StagingRingBuffer::new(
            &dev,
            dev.profile.staging_ring_bytes as u64,
            frames_in_flight,
        )?;
        let sync = FrameSyncManager::new(&dev, frames_in_flight)?;
        let textures = TextureRegistry::new();
        let chunks = ChunkManager::new(&dev, dev.profile.chunk_arena_slab_bytes)?;
        let sky = SkyRenderer::new(&dev)?;

        Ok(Self {
            config,
            render_pass,
            target,
            shadow_target,
            descriptors,
            pipelines,
            per_frame,
            staging,
            sync,
            textures,
            camera: CameraState::default(),
            chunks,
            entities: EntityRenderer::new(),
            sky,
            particles: ParticleRenderer::new(),
            gui: GuiRenderer::new(),
            telemetry: FrameTelemetry::new(240),
            needs_resize: None,
            frame_active: false,
            dev,
            inst,
        })
    }

    pub fn gpu_profile(&self) -> &MobileGpuProfile {
        &self.dev.profile
    }

    pub fn extent(&self) -> (u32, u32) {
        (self.target.extent.width, self.target.extent.height)
    }

    pub fn request_resize(&mut self, width: u32, height: u32) {
        if width > 0 && height > 0 {
            self.needs_resize = Some((width, height));
        }
    }

    fn apply_resize_if_needed(&mut self) -> Result<(), RenderError> {
        let Some((w, h)) = self.needs_resize.take() else {
            return Ok(());
        };
        unsafe {
            let _ = self.dev.device.device_wait_idle();
            self.target.destroy(&self.dev.device);
        }
        self.target = SwapchainTarget::new(&self.inst, &self.dev, w, h, Some(self.render_pass))?;
        Ok(())
    }

    pub fn set_shader_config(&mut self, cfg: ShaderConfig) -> Result<(), RenderError> {
        let target_res = cfg.shadow_resolution.clamp(256, 4096);
        if cfg.enabled && cfg.shadows_enabled && target_res != self.shadow_target.resolution {
            unsafe {
                let _ = self.dev.device.device_wait_idle();
                self.shadow_target.destroy(&self.dev.device);
            }
            self.shadow_target = ShadowMapTarget::new(&self.dev, target_res)?;
        }
        self.camera.shader_config = cfg;
        Ok(())
    }

    pub fn set_greedy_meshing(&mut self, enabled: bool) {
        self.config.enable_greedy_meshing = enabled;
    }

    pub fn upload_texture(&mut self, texture_id: u32, width: u32, height: u32, rgba8: Vec<u8>) {
        self.textures.queue_upload(texture_id, width, height, rgba8);
    }

    pub fn set_active_block_atlas(&mut self, texture_id: u32) {
        self.textures.active_block_atlas = texture_id;
    }

    pub fn set_active_lightmap(&mut self, texture_id: u32) {
        self.textures.active_lightmap = texture_id;
    }

    pub fn set_active_particle_atlas(&mut self, texture_id: u32) {
        self.textures.active_particle_atlas = texture_id;
    }

    pub fn remove_texture(&mut self, texture_id: u32) {
        self.textures.remove_texture(texture_id);
    }

    pub fn upload_chunk_section(
        &mut self,
        pos: ChunkSectionPos,
        layer: ChunkRenderLayer,
        vertices: Vec<ChunkVertex>,
    ) {
        self.chunks
            .queue_section_upload(pos, layer, vertices, [0; 6]);
    }

    pub fn upload_chunk_section_directional(
        &mut self,
        pos: ChunkSectionPos,
        layer: ChunkRenderLayer,
        vertices: Vec<ChunkVertex>,
        face_quad_counts: [u32; 6],
    ) {
        self.chunks
            .queue_section_upload(pos, layer, vertices, face_quad_counts);
    }

    /// Zero-copy bitwise Greedy + AO meshing on a borrowed 18x18x18 `VoxelCell` slice.
    pub fn mesh_and_upload_slice(
        &mut self,
        pos: ChunkSectionPos,
        cells: &[VoxelCell],
    ) -> (u32, u32) {
        let meshed = ChunkMesher::mesh_slice(cells, self.config.enable_greedy_meshing);
        let raw = meshed.raw_visible_faces;
        let merged = meshed.merged_quads;
        self.chunks.queue_section_upload(
            pos,
            ChunkRenderLayer::Solid,
            meshed.solid.vertices,
            meshed.solid.face_quad_counts,
        );
        self.chunks.queue_section_upload(
            pos,
            ChunkRenderLayer::Cutout,
            meshed.cutout.vertices,
            meshed.cutout.face_quad_counts,
        );
        self.chunks.queue_section_upload(
            pos,
            ChunkRenderLayer::Translucent,
            meshed.translucent.vertices,
            meshed.translucent.face_quad_counts,
        );
        (raw, merged)
    }

    pub fn mesh_and_upload_section(
        &mut self,
        pos: ChunkSectionPos,
        section: &PaddedChunkSection,
    ) -> (u32, u32) {
        self.mesh_and_upload_slice(pos, &section.cells)
    }

    /// Parallel 4-thread Rayon batch meshing directly from borrowed JNI slices (zero `.to_vec()` copy!).
    pub fn mesh_and_upload_batch_slices(
        &mut self,
        positions: &[ChunkSectionPos],
        slices: &[&[VoxelCell]],
    ) -> (u64, u64) {
        let results =
            ChunkMesher::mesh_raw_slices_parallel(slices, self.config.enable_greedy_meshing);
        let mut total_raw = 0u64;
        let mut total_merged = 0u64;
        for (&pos, meshed) in positions.iter().zip(results.into_iter()) {
            total_raw += meshed.raw_visible_faces as u64;
            total_merged += meshed.merged_quads as u64;
            if !meshed.solid.vertices.is_empty() {
                self.chunks.queue_section_upload(
                    pos,
                    ChunkRenderLayer::Solid,
                    meshed.solid.vertices,
                    meshed.solid.face_quad_counts,
                );
            }
            if !meshed.cutout.vertices.is_empty() {
                self.chunks.queue_section_upload(
                    pos,
                    ChunkRenderLayer::Cutout,
                    meshed.cutout.vertices,
                    meshed.cutout.face_quad_counts,
                );
            }
            if !meshed.translucent.vertices.is_empty() {
                self.chunks.queue_section_upload(
                    pos,
                    ChunkRenderLayer::Translucent,
                    meshed.translucent.vertices,
                    meshed.translucent.face_quad_counts,
                );
            }
        }
        (total_raw, total_merged)
    }

    pub fn remove_chunk_section(&mut self, pos: ChunkSectionPos) {
        self.chunks.queue_section_remove(pos);
    }

    pub fn submit_entity_batch(
        &mut self,
        texture_id: u32,
        offset_xyz: [f32; 3],
        alpha_cutoff: f32,
        overlay_rgba: [f32; 4],
        verts: &[EntityVertex],
        inds: &[u32],
    ) {
        self.entities.submit_batch(
            texture_id,
            offset_xyz,
            alpha_cutoff,
            overlay_rgba,
            verts,
            inds,
        );
    }

    pub fn submit_particles(&mut self, verts: &[ParticleVertex], inds: &[u32]) {
        self.particles.push_vertices(verts, inds);
    }

    pub fn submit_gui_batch(&mut self, texture_id: u32, verts: &[GuiVertex], inds: &[u32]) {
        self.gui.submit_batch(texture_id, verts, inds);
    }

    pub fn push_gui_scissor(&mut self, scissor: GuiScissor) {
        self.gui.push_scissor(scissor);
    }

    pub fn pop_gui_scissor(&mut self) {
        self.gui.pop_scissor();
    }

    pub fn begin_frame(&mut self) {
        self.telemetry.begin_frame();
        self.entities.clear();
        self.particles.clear();
        self.gui.clear();
        self.frame_active = true;
    }

    /// Executes the single-submit GPU-driven Vulkan frame:
    /// - ZERO per-frame `vkUpdateDescriptorSets` on steady-state frames
    /// - 1 single `vkCmdDrawIndexedIndirect` per chunk slab (replaces 300+ draw calls + 300+ push constants)
    /// - Static SharedQuadIndexBuffer & static SkyDome buffer (zero per-frame sky/index staging)
    pub fn end_frame_and_present(&mut self) -> Result<TelemetrySnapshot, RenderError> {
        if !self.frame_active {
            self.begin_frame();
        }
        self.frame_active = false;
        self.apply_resize_if_needed()?;

        let frame_idx = self.sync.current_frame;
        let slot = self.sync.current();
        let fence = slot.in_flight_fence;
        let cmd_pool = slot.command_pool;
        let cmd = slot.command_buffer;
        let image_avail = slot.image_available;
        let render_done = slot.render_finished;

        unsafe {
            self.dev
                .device
                .wait_for_fences(&[fence], true, u64::MAX)
                .map_err(|e| RenderError::Vulkan("vkWaitForFences", e))?;
        }

        let image_index = if self.target.is_headless {
            0u32
        } else {
            let loader = self.target.swapchain_loader.as_ref().unwrap();
            match unsafe {
                loader.acquire_next_image(
                    self.target.swapchain,
                    u64::MAX,
                    image_avail,
                    vk::Fence::null(),
                )
            } {
                Ok((idx, suboptimal)) => {
                    if suboptimal {
                        self.needs_resize =
                            Some((self.target.extent.width, self.target.extent.height));
                    }
                    idx
                }
                Err(vk::Result::ERROR_OUT_OF_DATE_KHR) => {
                    self.needs_resize = Some((self.target.extent.width, self.target.extent.height));
                    self.apply_resize_if_needed()?;
                    return Ok(self.telemetry.snapshot());
                }
                Err(e) => return Err(RenderError::Vulkan("vkAcquireNextImageKHR", e)),
            }
        };

        unsafe {
            self.dev
                .device
                .reset_fences(&[fence])
                .map_err(|e| RenderError::Vulkan("vkResetFences", e))?;
            self.dev
                .device
                .reset_command_pool(cmd_pool, vk::CommandPoolResetFlags::empty())
                .map_err(|e| RenderError::Vulkan("vkResetCommandPool", e))?;
            self.textures.collect_retired(&self.dev.device);
        }
        self.descriptors
            .reset_frame_pool(&self.dev.device, frame_idx)?;
        self.staging.reset_frame(frame_idx);

        let begin_info = vk::CommandBufferBeginInfo::default()
            .flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT);
        unsafe {
            self.dev
                .device
                .begin_command_buffer(cmd, &begin_info)
                .map_err(|e| RenderError::Vulkan("vkBeginCommandBuffer", e))?;
        }

        // Flush texture & chunk uploads BEFORE RenderPass
        self.textures
            .flush_uploads(&self.dev, cmd, &mut self.staging, frame_idx)?;
        self.chunks
            .flush_uploads(&self.dev, cmd, &mut self.staging, frame_idx)?;

        // Write FrameUniforms directly into persistent mapped PerFrameGpuArena (zero staging churn!)
        let pre_rot = self.target.pre_rotation_matrix();
        let (uniforms, frustum) = self
            .camera
            .build_uniforms(pre_rot, self.shadow_target.resolution);
        self.per_frame.write_ubo(frame_idx, &uniforms);
        let ubo_size = std::mem::size_of::<FrameUniforms>() as u64;

        // Cached persistent descriptor sets (ZERO vkUpdateDescriptorSets on steady-state frames!)
        let block_atlas_view = self
            .textures
            .view_or_default(self.textures.active_block_atlas);
        let lightmap_view = self.textures.view_or_default(self.textures.active_lightmap);
        let particle_atlas_view = self
            .textures
            .view_or_default(self.textures.active_particle_atlas);

        let chunk_set = self.descriptors.get_or_update_chunk_set(
            &self.dev.device,
            frame_idx,
            &self.per_frame,
            ubo_size,
            block_atlas_view,
            lightmap_view,
            self.shadow_target.view,
            self.shadow_target.sampler,
        );
        let sky_set = self.descriptors.get_or_update_sky_set(
            &self.dev.device,
            frame_idx,
            &self.per_frame,
            ubo_size,
        );
        let particle_set = self.descriptors.get_or_update_particle_set(
            &self.dev.device,
            frame_idx,
            &self.per_frame,
            ubo_size,
            particle_atlas_view,
            lightmap_view,
        );

        // Frustum cull dense SoA chunks & build GPU Indirect + SSBO origins buffer directly in mapped RAM!
        let mut chunk_stats = self.chunks.prepare_indirect(
            self.camera.world_pos,
            &frustum,
            &self.per_frame,
            frame_idx,
        );

        // Optional Pass 0: Native Built-in Directional Sun Shadow Map Pass (depth-only MDI!)
        if self.camera.shader_config.enabled && self.camera.shader_config.shadows_enabled {
            let sres = self.shadow_target.resolution;
            let shadow_clear = [vk::ClearValue {
                depth_stencil: vk::ClearDepthStencilValue {
                    depth: 1.0,
                    stencil: 0,
                },
            }];
            let shadow_rp_begin = vk::RenderPassBeginInfo::default()
                .render_pass(self.shadow_target.render_pass)
                .framebuffer(self.shadow_target.framebuffer)
                .render_area(vk::Rect2D {
                    offset: vk::Offset2D { x: 0, y: 0 },
                    extent: vk::Extent2D {
                        width: sres,
                        height: sres,
                    },
                })
                .clear_values(&shadow_clear);
            let s_vp = vk::Viewport {
                x: 0.0,
                y: 0.0,
                width: sres as f32,
                height: sres as f32,
                min_depth: 0.0,
                max_depth: 1.0,
            };
            let s_sc = vk::Rect2D {
                offset: vk::Offset2D { x: 0, y: 0 },
                extent: vk::Extent2D {
                    width: sres,
                    height: sres,
                },
            };
            unsafe {
                self.dev.device.cmd_begin_render_pass(
                    cmd,
                    &shadow_rp_begin,
                    vk::SubpassContents::INLINE,
                );
                self.dev.device.cmd_set_viewport(cmd, 0, &[s_vp]);
                self.dev.device.cmd_set_scissor(cmd, 0, &[s_sc]);
            }
            self.chunks.record_shadow_indirect(
                &self.dev,
                cmd,
                &self.pipelines,
                chunk_set,
                &self.per_frame,
                frame_idx,
            );
            unsafe {
                self.dev.device.cmd_end_render_pass(cmd);
            }
        }

        let clear_values = [
            vk::ClearValue {
                color: vk::ClearColorValue {
                    float32: self.camera.fog_color,
                },
            },
            vk::ClearValue {
                depth_stencil: vk::ClearDepthStencilValue {
                    depth: 1.0,
                    stencil: 0,
                },
            },
        ];

        let rp_begin = vk::RenderPassBeginInfo::default()
            .render_pass(self.render_pass)
            .framebuffer(self.target.framebuffers[image_index as usize])
            .render_area(vk::Rect2D {
                offset: vk::Offset2D { x: 0, y: 0 },
                extent: self.target.extent,
            })
            .clear_values(&clear_values);

        let viewport = vk::Viewport {
            x: 0.0,
            y: 0.0,
            width: self.target.extent.width as f32,
            height: self.target.extent.height as f32,
            min_depth: 0.0,
            max_depth: 1.0,
        };
        let scissor = vk::Rect2D {
            offset: vk::Offset2D { x: 0, y: 0 },
            extent: self.target.extent,
        };

        unsafe {
            self.dev
                .device
                .cmd_begin_render_pass(cmd, &rp_begin, vk::SubpassContents::INLINE);
            self.dev.device.cmd_set_viewport(cmd, 0, &[viewport]);
            self.dev.device.cmd_set_scissor(cmd, 0, &[scissor]);
        }

        // Bind global SharedQuadIndexBuffer ONCE for opaque + cutout chunks!
        self.chunks.bind_shared_index_buffer(&self.dev.device, cmd);

        // Pass 1: Opaque terrain (1 single vkCmdDrawIndexedIndirect per slab, front-to-back Early-Z!)
        self.chunks.record_layer_indirect(
            &self.dev,
            cmd,
            &self.pipelines,
            chunk_set,
            &self.per_frame,
            frame_idx,
            ChunkRenderLayer::Solid,
            &mut chunk_stats,
        );

        // Pass 2: Cutout terrain (1 single vkCmdDrawIndexedIndirect per slab!)
        self.chunks.record_layer_indirect(
            &self.dev,
            cmd,
            &self.pipelines,
            chunk_set,
            &self.per_frame,
            frame_idx,
            ChunkRenderLayer::Cutout,
            &mut chunk_stats,
        );

        // Pass 3: Static Sky Dome at far depth (Early-Z rejects pixels behind terrain, zero per-frame staging!)
        self.sky
            .record(&self.dev.device, cmd, &self.pipelines, sky_set);

        // Pass 4: Entities & BlockEntities
        let (entity_draws, entity_verts) = self.entities.record(
            &self.dev.device,
            cmd,
            &self.pipelines,
            &self.descriptors,
            &self.textures,
            &mut self.staging,
            frame_idx,
            self.per_frame.buffer,
            self.per_frame.ubo_offset(frame_idx),
            ubo_size,
        )?;

        // Pass 5: Translucent chunks (re-bind SharedQuadIndexBuffer after sky/entities)
        self.chunks.bind_shared_index_buffer(&self.dev.device, cmd);
        self.chunks.record_layer_indirect(
            &self.dev,
            cmd,
            &self.pipelines,
            chunk_set,
            &self.per_frame,
            frame_idx,
            ChunkRenderLayer::Translucent,
            &mut chunk_stats,
        );

        // Pass 6: Particles
        let particle_verts = self.particles.record(
            &self.dev.device,
            cmd,
            &self.pipelines,
            particle_set,
            &mut self.staging,
            frame_idx,
        )?;

        // Pass 7: 2D GUI / HUD / Font overlay
        let (gui_draws, gui_verts) = self.gui.record(
            &self.dev.device,
            cmd,
            &self.pipelines,
            &self.descriptors,
            &self.textures,
            &mut self.staging,
            frame_idx,
            self.target.extent,
            self.target.pre_rotation_cos_sin(),
        )?;

        unsafe {
            self.dev.device.cmd_end_render_pass(cmd);
            self.dev
                .device
                .end_command_buffer(cmd)
                .map_err(|e| RenderError::Vulkan("vkEndCommandBuffer", e))?;
        }

        // Single queue submit per frame
        let cmds = [cmd];
        if self.target.is_headless {
            let submit = vk::SubmitInfo::default().command_buffers(&cmds);
            unsafe {
                self.dev
                    .device
                    .queue_submit(self.dev.graphics_queue, &[submit], fence)
                    .map_err(|e| RenderError::Vulkan("vkQueueSubmit(headless)", e))?;
            }
        } else {
            let wait_sems = [image_avail];
            let wait_stages = [vk::PipelineStageFlags::COLOR_ATTACHMENT_OUTPUT];
            let sig_sems = [render_done];
            let submit = vk::SubmitInfo::default()
                .wait_semaphores(&wait_sems)
                .wait_dst_stage_mask(&wait_stages)
                .command_buffers(&cmds)
                .signal_semaphores(&sig_sems);
            unsafe {
                self.dev
                    .device
                    .queue_submit(self.dev.graphics_queue, &[submit], fence)
                    .map_err(|e| RenderError::Vulkan("vkQueueSubmit", e))?;
            }

            let swapchains = [self.target.swapchain];
            let img_indices = [image_index];
            let present_info = vk::PresentInfoKHR::default()
                .wait_semaphores(&sig_sems)
                .swapchains(&swapchains)
                .image_indices(&img_indices);

            let loader = self.target.swapchain_loader.as_ref().unwrap();
            match unsafe { loader.queue_present(self.dev.present_queue, &present_info) } {
                Ok(suboptimal) if suboptimal => {
                    self.needs_resize = Some((self.target.extent.width, self.target.extent.height));
                }
                Err(vk::Result::ERROR_OUT_OF_DATE_KHR) => {
                    self.needs_resize = Some((self.target.extent.width, self.target.extent.height));
                }
                Ok(_) => {}
                Err(e) => return Err(RenderError::Vulkan("vkQueuePresentKHR", e)),
            }
        }

        self.sync.advance();

        let (alloc_bytes, used_bytes, slabs) = self.chunks.memory_stats();
        let counters = FrameCounters {
            chunk_sections_total: chunk_stats.total_sections,
            chunk_sections_drawn: chunk_stats.drawn_sections,
            chunk_sections_culled: chunk_stats.culled_sections,
            chunk_draw_calls: chunk_stats.draw_calls,
            chunk_triangles: chunk_stats.triangles,
            entity_draw_calls: entity_draws,
            entity_vertices: entity_verts,
            particle_vertices: particle_verts,
            gui_draw_calls: gui_draws,
            gui_vertices: gui_verts,
            staging_bytes_uploaded: self.staging.bytes_written_this_frame(),
            device_memory_allocated_bytes: alloc_bytes + self.staging.total_size(),
            device_memory_used_bytes: used_bytes,
            vk_allocation_count: slabs + 3,
        };
        self.telemetry.end_frame(counters);
        Ok(self.telemetry.snapshot())
    }

    pub fn readback_headless_rgba(&self) -> Result<Vec<u8>, RenderError> {
        if !self.target.is_headless {
            return Err(RenderError::InvalidConfig(
                "readback_headless_rgba only available in Headless mode".into(),
            ));
        }
        unsafe {
            self.dev
                .device
                .device_wait_idle()
                .map_err(|e| RenderError::Vulkan("vkDeviceWaitIdle", e))?;
        }

        let w = self.target.extent.width;
        let h = self.target.extent.height;
        let byte_size = (w as u64) * (h as u64) * 4;

        let buf_info = vk::BufferCreateInfo::default()
            .size(byte_size)
            .usage(vk::BufferUsageFlags::TRANSFER_DST)
            .sharing_mode(vk::SharingMode::EXCLUSIVE);
        let readback_buf = unsafe { self.dev.device.create_buffer(&buf_info, None) }
            .map_err(|e| RenderError::Vulkan("vkCreateBuffer(readback)", e))?;
        let req = unsafe { self.dev.device.get_buffer_memory_requirements(readback_buf) };
        let mem_type = self.dev.find_memory_type(
            req.memory_type_bits,
            vk::MemoryPropertyFlags::HOST_VISIBLE | vk::MemoryPropertyFlags::HOST_COHERENT,
            vk::MemoryPropertyFlags::empty(),
        )?;
        let mem = unsafe {
            self.dev.device.allocate_memory(
                &vk::MemoryAllocateInfo::default()
                    .allocation_size(req.size)
                    .memory_type_index(mem_type),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkAllocateMemory(readback)", e))?;
        unsafe { self.dev.device.bind_buffer_memory(readback_buf, mem, 0) }
            .map_err(|e| RenderError::Vulkan("vkBindBufferMemory(readback)", e))?;

        let slot = self.sync.current();
        let cmd = slot.command_buffer;
        unsafe {
            self.dev
                .device
                .reset_command_pool(slot.command_pool, vk::CommandPoolResetFlags::empty())
                .map_err(|e| RenderError::Vulkan("vkResetCommandPool(readback)", e))?;
            self.dev
                .device
                .begin_command_buffer(
                    cmd,
                    &vk::CommandBufferBeginInfo::default()
                        .flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT),
                )
                .map_err(|e| RenderError::Vulkan("vkBeginCommandBuffer(readback)", e))?;

            let region = vk::BufferImageCopy::default()
                .image_subresource(vk::ImageSubresourceLayers {
                    aspect_mask: vk::ImageAspectFlags::COLOR,
                    mip_level: 0,
                    base_array_layer: 0,
                    layer_count: 1,
                })
                .image_extent(vk::Extent3D {
                    width: w,
                    height: h,
                    depth: 1,
                });

            self.dev.device.cmd_copy_image_to_buffer(
                cmd,
                self.target.color_images[0],
                vk::ImageLayout::TRANSFER_SRC_OPTIMAL,
                readback_buf,
                &[region],
            );
            self.dev
                .device
                .end_command_buffer(cmd)
                .map_err(|e| RenderError::Vulkan("vkEndCommandBuffer(readback)", e))?;

            let cmds = [cmd];
            let submit = vk::SubmitInfo::default().command_buffers(&cmds);
            self.dev
                .device
                .queue_submit(self.dev.graphics_queue, &[submit], vk::Fence::null())
                .map_err(|e| RenderError::Vulkan("vkQueueSubmit(readback)", e))?;
            self.dev
                .device
                .queue_wait_idle(self.dev.graphics_queue)
                .map_err(|e| RenderError::Vulkan("vkQueueWaitIdle(readback)", e))?;

            let ptr = self
                .dev
                .device
                .map_memory(mem, 0, byte_size, vk::MemoryMapFlags::empty())
                .map_err(|e| RenderError::Vulkan("vkMapMemory(readback)", e))?;
            let mut pixels = vec![0u8; byte_size as usize];
            std::ptr::copy_nonoverlapping(
                ptr as *const u8,
                pixels.as_mut_ptr(),
                byte_size as usize,
            );
            self.dev.device.unmap_memory(mem);
            self.dev.device.destroy_buffer(readback_buf, None);
            self.dev.device.free_memory(mem, None);
            Ok(pixels)
        }
    }

    pub fn wait_idle(&self) {
        unsafe {
            let _ = self.dev.device.device_wait_idle();
        }
    }

    pub fn telemetry_snapshot(&mut self) -> TelemetrySnapshot {
        self.telemetry.snapshot()
    }
}

impl Drop for RustRenderer {
    fn drop(&mut self) {
        unsafe {
            let _ = self.dev.device.device_wait_idle();
            self.sky.destroy(&self.dev.device);
            self.chunks.destroy(&self.dev.device);
            self.textures.destroy(&self.dev.device);
            self.sync.destroy(&self.dev.device);
            self.staging.destroy(&self.dev.device);
            self.per_frame.destroy(&self.dev.device);
            self.pipelines.destroy(&self.dev.device);
            self.descriptors.destroy(&self.dev.device);
            self.shadow_target.destroy(&self.dev.device);
            self.target.destroy(&self.dev.device);
            self.dev.device.destroy_render_pass(self.render_pass, None);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::scene::mesher::VoxelCell;

    #[test]
    fn test_chunk_vertex_compact_12_bytes() {
        assert_eq!(std::mem::size_of::<ChunkVertex>(), 12);
        assert_eq!(std::mem::size_of::<EntityVertex>(), 32);
        assert_eq!(std::mem::size_of::<ParticleVertex>(), 28);
        assert_eq!(std::mem::size_of::<GuiVertex>(), 24);
    }

    #[test]
    fn test_greedy_mesher_reduces_quads() {
        let mut sec = PaddedChunkSection::new_air();
        for x in 0..16 {
            for z in 0..16 {
                sec.set(x, 0, z, VoxelCell::solid(1, 0, 15));
            }
        }
        let naive = ChunkMesher::mesh_section(&sec, false);
        let greedy = ChunkMesher::mesh_section(&sec, true);

        // 16x16 flat slab has 256 top + 256 bottom + 4*16 sides = 576 raw faces
        assert_eq!(naive.raw_visible_faces, 576);
        assert_eq!(naive.merged_quads, 576);
        // Greedy merges each flat face into 1 quad -> 6 total quads! (98.9% reduction!)
        assert_eq!(greedy.merged_quads, 6);
        assert_eq!(greedy.solid.vertices.len(), 24);
    }

    #[test]
    fn test_frustum_aabb_culling() {
        let cam = CameraState::default();
        let (_, frustum) = cam.build_uniforms(glam::Mat4::IDENTITY, 1024);
        assert!(frustum.intersects_aabb(
            glam::Vec3::new(-8.0, -8.0, -40.0),
            glam::Vec3::new(8.0, 8.0, -24.0)
        ));
        assert!(!frustum.intersects_aabb(
            glam::Vec3::new(-8.0, -8.0, 20.0),
            glam::Vec3::new(8.0, 8.0, 36.0)
        ));
    }
}
