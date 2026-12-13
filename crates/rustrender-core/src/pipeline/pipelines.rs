use crate::gpu::device::VkDeviceContext;
use crate::pipeline::descriptors::DescriptorSystem;
use crate::scene::chunk::ChunkVertex;
use crate::scene::entity::EntityVertex;
use crate::scene::gui::GuiVertex;
use crate::scene::particle::{ParticleVertex, SkyVertex};
use crate::RenderError;
use ash::vk;
use std::ffi::CStr;

const CHUNK_VS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/chunk_vs.spv"));
const CHUNK_FS_SOLID_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/chunk_fs_solid.spv"));
const CHUNK_FS_CUTOUT_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/chunk_fs_cutout.spv"));
const SHADOW_VS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/shadow_vs.spv"));
const SHADOW_FS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/shadow_fs.spv"));
const ENTITY_VS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/entity_vs.spv"));
const ENTITY_FS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/entity_fs.spv"));
const PARTICLE_VS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/particle_vs.spv"));
const PARTICLE_FS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/particle_fs.spv"));
const SKY_VS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/sky_vs.spv"));
const SKY_FS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/sky_fs.spv"));
const GUI_VS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/gui_vs.spv"));
const GUI_FS_SPV: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/gui_fs.spv"));

pub struct RenderPipelines {
    pub chunk_layout: vk::PipelineLayout,
    pub chunk_solid: vk::Pipeline,
    pub chunk_cutout: vk::Pipeline,
    pub chunk_translucent: vk::Pipeline,
    pub chunk_shadow: vk::Pipeline,

    pub entity_layout: vk::PipelineLayout,
    pub entity_pipeline: vk::Pipeline,

    pub particle_layout: vk::PipelineLayout,
    pub particle_pipeline: vk::Pipeline,

    pub sky_layout: vk::PipelineLayout,
    pub sky_pipeline: vk::Pipeline,

    pub gui_layout: vk::PipelineLayout,
    pub gui_pipeline: vk::Pipeline,
}

fn create_shader_module(
    device: &ash::Device,
    bytes: &[u8],
) -> Result<vk::ShaderModule, RenderError> {
    assert!(
        bytes.len() % 4 == 0,
        "SPIR-V byte slice must be 4-byte aligned"
    );
    let mut words = Vec::with_capacity(bytes.len() / 4);
    for chunk in bytes.chunks_exact(4) {
        words.push(u32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]));
    }
    let info = vk::ShaderModuleCreateInfo::default().code(&words);
    unsafe { device.create_shader_module(&info, None) }
        .map_err(|e| RenderError::Vulkan("vkCreateShaderModule", e))
}

struct PipelineBuildSpec<'a> {
    vs_spv: &'a [u8],
    fs_spv: &'a [u8],
    fs_entry: &'a CStr,
    bindings: &'a [vk::VertexInputBindingDescription],
    attributes: &'a [vk::VertexInputAttributeDescription],
    layout: vk::PipelineLayout,
    render_pass: vk::RenderPass,
    depth_test: bool,
    depth_write: bool,
    depth_compare: vk::CompareOp,
    cull_mode: vk::CullModeFlags,
    blend_enable: bool,
    has_color_attachment: bool,
    depth_bias_enable: bool,
}

fn build_graphics_pipeline(
    dev: &VkDeviceContext,
    spec: PipelineBuildSpec<'_>,
) -> Result<vk::Pipeline, RenderError> {
    let vs_mod = create_shader_module(&dev.device, spec.vs_spv)?;
    let fs_mod = create_shader_module(&dev.device, spec.fs_spv)?;

    let vs_entry = CStr::from_bytes_with_nul(b"vs_main\0").unwrap();

    let stages = [
        vk::PipelineShaderStageCreateInfo::default()
            .stage(vk::ShaderStageFlags::VERTEX)
            .module(vs_mod)
            .name(vs_entry),
        vk::PipelineShaderStageCreateInfo::default()
            .stage(vk::ShaderStageFlags::FRAGMENT)
            .module(fs_mod)
            .name(spec.fs_entry),
    ];

    let vertex_input = vk::PipelineVertexInputStateCreateInfo::default()
        .vertex_binding_descriptions(spec.bindings)
        .vertex_attribute_descriptions(spec.attributes);

    let input_assembly = vk::PipelineInputAssemblyStateCreateInfo::default()
        .topology(vk::PrimitiveTopology::TRIANGLE_LIST);

    let viewport_state = vk::PipelineViewportStateCreateInfo::default()
        .viewport_count(1)
        .scissor_count(1);

    // Vulkan viewport Y-down and Naga's ADJUST_COORDINATE_SPACE Y-flip cancel out,
    // preserving CCW winding for outward-facing world-space triangles.
    let rasterizer = vk::PipelineRasterizationStateCreateInfo::default()
        .polygon_mode(vk::PolygonMode::FILL)
        .cull_mode(spec.cull_mode)
        .front_face(vk::FrontFace::COUNTER_CLOCKWISE)
        .depth_bias_enable(spec.depth_bias_enable)
        .depth_bias_constant_factor(if spec.depth_bias_enable { 1.25 } else { 0.0 })
        .depth_bias_slope_factor(if spec.depth_bias_enable { 1.75 } else { 0.0 })
        .line_width(1.0);

    let multisampling = vk::PipelineMultisampleStateCreateInfo::default()
        .rasterization_samples(vk::SampleCountFlags::TYPE_1);

    let depth_stencil = vk::PipelineDepthStencilStateCreateInfo::default()
        .depth_test_enable(spec.depth_test)
        .depth_write_enable(spec.depth_write)
        .depth_compare_op(spec.depth_compare)
        .depth_bounds_test_enable(false)
        .stencil_test_enable(false);

    let color_blend_attachment = [vk::PipelineColorBlendAttachmentState::default()
        .color_write_mask(vk::ColorComponentFlags::RGBA)
        .blend_enable(spec.blend_enable)
        .src_color_blend_factor(vk::BlendFactor::SRC_ALPHA)
        .dst_color_blend_factor(vk::BlendFactor::ONE_MINUS_SRC_ALPHA)
        .color_blend_op(vk::BlendOp::ADD)
        .src_alpha_blend_factor(vk::BlendFactor::ONE)
        .dst_alpha_blend_factor(vk::BlendFactor::ONE_MINUS_SRC_ALPHA)
        .alpha_blend_op(vk::BlendOp::ADD)];

    let color_blending = if spec.has_color_attachment {
        vk::PipelineColorBlendStateCreateInfo::default().attachments(&color_blend_attachment)
    } else {
        vk::PipelineColorBlendStateCreateInfo::default()
    };

    let dynamic_states = [vk::DynamicState::VIEWPORT, vk::DynamicState::SCISSOR];
    let dynamic_state =
        vk::PipelineDynamicStateCreateInfo::default().dynamic_states(&dynamic_states);

    let pipeline_info = vk::GraphicsPipelineCreateInfo::default()
        .stages(&stages)
        .vertex_input_state(&vertex_input)
        .input_assembly_state(&input_assembly)
        .viewport_state(&viewport_state)
        .rasterization_state(&rasterizer)
        .multisample_state(&multisampling)
        .depth_stencil_state(&depth_stencil)
        .color_blend_state(&color_blending)
        .dynamic_state(&dynamic_state)
        .layout(spec.layout)
        .render_pass(spec.render_pass)
        .subpass(0);

    let result = unsafe {
        dev.device
            .create_graphics_pipelines(dev.pipeline_cache, &[pipeline_info], None)
    };

    unsafe {
        dev.device.destroy_shader_module(vs_mod, None);
        dev.device.destroy_shader_module(fs_mod, None);
    }

    match result {
        Ok(pipes) => Ok(pipes[0]),
        Err((_, e)) => Err(RenderError::Vulkan("vkCreateGraphicsPipelines", e)),
    }
}

impl RenderPipelines {
    pub fn new(
        dev: &VkDeviceContext,
        descriptors: &DescriptorSystem,
        render_pass: vk::RenderPass,
        shadow_render_pass: vk::RenderPass,
    ) -> Result<Self, RenderError> {
        // 1. Chunk Pipeline Layout (uses SSBO chunk_layout + 16-byte per-layer push constant)
        let chunk_pc = [vk::PushConstantRange::default()
            .stage_flags(vk::ShaderStageFlags::FRAGMENT)
            .offset(0)
            .size(16)];
        let chunk_sets = [descriptors.chunk_layout];
        let world_sets = [descriptors.world_layout];
        let chunk_layout = unsafe {
            dev.device.create_pipeline_layout(
                &vk::PipelineLayoutCreateInfo::default()
                    .set_layouts(&chunk_sets)
                    .push_constant_ranges(&chunk_pc),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreatePipelineLayout(chunk)", e))?;

        let chunk_bindings = [ChunkVertex::binding_description()];
        let chunk_attrs = ChunkVertex::attribute_descriptions();

        let fs_solid_entry = CStr::from_bytes_with_nul(b"fs_solid\0").unwrap();
        let fs_cutout_entry = CStr::from_bytes_with_nul(b"fs_cutout\0").unwrap();
        let fs_main_entry = CStr::from_bytes_with_nul(b"fs_main\0").unwrap();

        let chunk_solid = build_graphics_pipeline(
            dev,
            PipelineBuildSpec {
                vs_spv: CHUNK_VS_SPV,
                fs_spv: CHUNK_FS_SOLID_SPV,
                fs_entry: fs_solid_entry,
                bindings: &chunk_bindings,
                attributes: &chunk_attrs,
                layout: chunk_layout,
                render_pass,
                depth_test: true,
                depth_write: true,
                depth_compare: vk::CompareOp::LESS,
                cull_mode: vk::CullModeFlags::BACK,
                blend_enable: false,
                has_color_attachment: true,
                depth_bias_enable: false,
            },
        )?;

        let chunk_cutout = build_graphics_pipeline(
            dev,
            PipelineBuildSpec {
                vs_spv: CHUNK_VS_SPV,
                fs_spv: CHUNK_FS_CUTOUT_SPV,
                fs_entry: fs_cutout_entry,
                bindings: &chunk_bindings,
                attributes: &chunk_attrs,
                layout: chunk_layout,
                render_pass,
                depth_test: true,
                depth_write: true,
                depth_compare: vk::CompareOp::LESS,
                cull_mode: vk::CullModeFlags::NONE,
                blend_enable: false,
                has_color_attachment: true,
                depth_bias_enable: false,
            },
        )?;

        let chunk_translucent = build_graphics_pipeline(
            dev,
            PipelineBuildSpec {
                vs_spv: CHUNK_VS_SPV,
                fs_spv: CHUNK_FS_SOLID_SPV,
                fs_entry: fs_solid_entry,
                bindings: &chunk_bindings,
                attributes: &chunk_attrs,
                layout: chunk_layout,
                render_pass,
                depth_test: true,
                depth_write: false,
                depth_compare: vk::CompareOp::LESS,
                cull_mode: vk::CullModeFlags::NONE,
                blend_enable: true,
                has_color_attachment: true,
                depth_bias_enable: false,
            },
        )?;

        // Depth-only Directional Sun Shadow Pipeline (zero color bandwidth, slope depth bias!)
        let chunk_shadow = build_graphics_pipeline(
            dev,
            PipelineBuildSpec {
                vs_spv: SHADOW_VS_SPV,
                fs_spv: SHADOW_FS_SPV,
                fs_entry: fs_main_entry,
                bindings: &chunk_bindings,
                attributes: &chunk_attrs,
                layout: chunk_layout,
                render_pass: shadow_render_pass,
                depth_test: true,
                depth_write: true,
                depth_compare: vk::CompareOp::LESS,
                cull_mode: vk::CullModeFlags::NONE,
                blend_enable: false,
                has_color_attachment: false,
                depth_bias_enable: true,
            },
        )?;

        // 2. Entity Pipeline Layout (32-byte push constant)
        let entity_pc = [vk::PushConstantRange::default()
            .stage_flags(vk::ShaderStageFlags::VERTEX | vk::ShaderStageFlags::FRAGMENT)
            .offset(0)
            .size(32)];
        let entity_layout = unsafe {
            dev.device.create_pipeline_layout(
                &vk::PipelineLayoutCreateInfo::default()
                    .set_layouts(&world_sets)
                    .push_constant_ranges(&entity_pc),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreatePipelineLayout(entity)", e))?;

        let entity_bindings = [EntityVertex::binding_description()];
        let entity_attrs = EntityVertex::attribute_descriptions();
        let entity_pipeline = build_graphics_pipeline(
            dev,
            PipelineBuildSpec {
                vs_spv: ENTITY_VS_SPV,
                fs_spv: ENTITY_FS_SPV,
                fs_entry: fs_main_entry,
                bindings: &entity_bindings,
                attributes: &entity_attrs,
                layout: entity_layout,
                render_pass,
                depth_test: true,
                depth_write: true,
                depth_compare: vk::CompareOp::LESS,
                cull_mode: vk::CullModeFlags::NONE,
                blend_enable: true,
                has_color_attachment: true,
                depth_bias_enable: false,
            },
        )?;

        // 3. Particle Pipeline Layout
        let particle_layout = unsafe {
            dev.device.create_pipeline_layout(
                &vk::PipelineLayoutCreateInfo::default().set_layouts(&world_sets),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreatePipelineLayout(particle)", e))?;

        let particle_bindings = [ParticleVertex::binding_description()];
        let particle_attrs = ParticleVertex::attribute_descriptions();
        let particle_pipeline = build_graphics_pipeline(
            dev,
            PipelineBuildSpec {
                vs_spv: PARTICLE_VS_SPV,
                fs_spv: PARTICLE_FS_SPV,
                fs_entry: fs_main_entry,
                bindings: &particle_bindings,
                attributes: &particle_attrs,
                layout: particle_layout,
                render_pass,
                depth_test: true,
                depth_write: false,
                depth_compare: vk::CompareOp::LESS,
                cull_mode: vk::CullModeFlags::NONE,
                blend_enable: true,
                has_color_attachment: true,
                depth_bias_enable: false,
            },
        )?;

        // 4. Sky Pipeline Layout
        let sky_sets = [descriptors.sky_layout];
        let sky_layout = unsafe {
            dev.device.create_pipeline_layout(
                &vk::PipelineLayoutCreateInfo::default().set_layouts(&sky_sets),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreatePipelineLayout(sky)", e))?;

        let sky_bindings = [SkyVertex::binding_description()];
        let sky_attrs = SkyVertex::attribute_descriptions();
        let sky_pipeline = build_graphics_pipeline(
            dev,
            PipelineBuildSpec {
                vs_spv: SKY_VS_SPV,
                fs_spv: SKY_FS_SPV,
                fs_entry: fs_main_entry,
                bindings: &sky_bindings,
                attributes: &sky_attrs,
                layout: sky_layout,
                render_pass,
                depth_test: true,
                depth_write: false,
                depth_compare: vk::CompareOp::LESS_OR_EQUAL,
                cull_mode: vk::CullModeFlags::NONE,
                blend_enable: false,
                has_color_attachment: true,
                depth_bias_enable: false,
            },
        )?;

        // 5. GUI / HUD / Font Pipeline Layout (16-byte push constant)
        let gui_sets = [descriptors.gui_layout];
        let gui_pc = [vk::PushConstantRange::default()
            .stage_flags(vk::ShaderStageFlags::VERTEX)
            .offset(0)
            .size(16)];
        let gui_layout = unsafe {
            dev.device.create_pipeline_layout(
                &vk::PipelineLayoutCreateInfo::default()
                    .set_layouts(&gui_sets)
                    .push_constant_ranges(&gui_pc),
                None,
            )
        }
        .map_err(|e| RenderError::Vulkan("vkCreatePipelineLayout(gui)", e))?;

        let gui_bindings = [GuiVertex::binding_description()];
        let gui_attrs = GuiVertex::attribute_descriptions();
        let gui_pipeline = build_graphics_pipeline(
            dev,
            PipelineBuildSpec {
                vs_spv: GUI_VS_SPV,
                fs_spv: GUI_FS_SPV,
                fs_entry: fs_main_entry,
                bindings: &gui_bindings,
                attributes: &gui_attrs,
                layout: gui_layout,
                render_pass,
                depth_test: false,
                depth_write: false,
                depth_compare: vk::CompareOp::ALWAYS,
                cull_mode: vk::CullModeFlags::NONE,
                blend_enable: true,
                has_color_attachment: true,
                depth_bias_enable: false,
            },
        )?;

        Ok(Self {
            chunk_layout,
            chunk_solid,
            chunk_cutout,
            chunk_translucent,
            chunk_shadow,
            entity_layout,
            entity_pipeline,
            particle_layout,
            particle_pipeline,
            sky_layout,
            sky_pipeline,
            gui_layout,
            gui_pipeline,
        })
    }

    pub unsafe fn destroy(&mut self, device: &ash::Device) {
        device.destroy_pipeline(self.gui_pipeline, None);
        device.destroy_pipeline_layout(self.gui_layout, None);
        device.destroy_pipeline(self.sky_pipeline, None);
        device.destroy_pipeline_layout(self.sky_layout, None);
        device.destroy_pipeline(self.particle_pipeline, None);
        device.destroy_pipeline_layout(self.particle_layout, None);
        device.destroy_pipeline(self.entity_pipeline, None);
        device.destroy_pipeline_layout(self.entity_layout, None);
        device.destroy_pipeline(self.chunk_shadow, None);
        device.destroy_pipeline(self.chunk_translucent, None);
        device.destroy_pipeline(self.chunk_cutout, None);
        device.destroy_pipeline(self.chunk_solid, None);
        device.destroy_pipeline_layout(self.chunk_layout, None);
    }
}
