use glam::{DVec3, Mat4, Vec3};
use rustrender_core::gpu::surface::NativeWindowHandle;
use rustrender_core::pipeline::texture::TEX_DEFAULT_WHITE;
use rustrender_core::scene::chunk::{ChunkSectionPos, ChunkVertex};
use rustrender_core::scene::entity::EntityVertex;
use rustrender_core::scene::gui::GuiScissor;
use rustrender_core::scene::mesher::{ChunkMesher, PaddedChunkSection, VoxelCell};
use rustrender_core::scene::particle::ParticleVertex;
use rustrender_core::{RendererConfig, RustRenderer};
use std::fs::File;
use std::io::{BufWriter, Write};
use std::path::PathBuf;
use std::time::Instant;

/// Generates a realistic Minecraft-style terrain section (grass, dirt, stone, caves, water, trees).
fn generate_terrain_section(sx: i32, sy: i32, sz: i32) -> PaddedChunkSection {
    let mut sec = PaddedChunkSection::new_air();
    let base_y = sy * 16;

    for ly in -1..=16 {
        let wy = base_y + ly;
        for lz in -1..=16 {
            let wz = sz * 16 + lz;
            for lx in -1..=16 {
                let wx = sx * 16 + lx;

                let h_f = 22.0
                    + (wx as f32 * 0.045).sin() * 7.5
                    + (wz as f32 * 0.055).cos() * 6.5
                    + ((wx + wz) as f32 * 0.025).sin() * 4.0;
                let surface_y = h_f.round() as i32;

                let cell = if wy < surface_y - 3 {
                    // Occasional cave pocket
                    let cave = ((wx * 73 ^ wy * 151 ^ wz * 283) & 63) == 0 && wy > 4;
                    if cave {
                        VoxelCell::air()
                    } else {
                        VoxelCell::solid(3, 0, 0) // Stone
                    }
                } else if wy < surface_y {
                    VoxelCell::solid(2, 0, 8) // Dirt
                } else if wy == surface_y {
                    if wy <= 18 {
                        VoxelCell::solid(8, 0, 14) // Sand near water
                    } else {
                        VoxelCell::solid(1, 0, 15) // Grass
                    }
                } else if wy <= 18 {
                    VoxelCell::translucent(4, 0, 15) // Water
                } else if wy == surface_y + 1 && ((wx * 31 + wz * 17) & 31) == 0 && surface_y > 20 {
                    VoxelCell::cutout(7, 0, 15) // Foliage / leaves bush
                } else {
                    VoxelCell::air()
                };

                sec.set(lx, ly, lz, cell);
            }
        }
    }
    sec
}

fn build_demo_entity_cube(center: [f32; 3], half: f32) -> (Vec<EntityVertex>, Vec<u32>) {
    let [cx, cy, cz] = center;
    let h = half;
    let n_up = EntityVertex::pack_normal(0.0, 1.0, 0.0);
    let n_front = EntityVertex::pack_normal(0.0, 0.0, 1.0);
    let col = 0xFF40_A0FF;
    let light = 0x0000_FFFF;

    let verts = vec![
        // Front face
        EntityVertex {
            position: [cx - h, cy - h, cz + h],
            uv: [0.0, 1.0],
            color_rgba: col,
            normal_packed: n_front,
            light_packed: light,
        },
        EntityVertex {
            position: [cx + h, cy - h, cz + h],
            uv: [1.0, 1.0],
            color_rgba: col,
            normal_packed: n_front,
            light_packed: light,
        },
        EntityVertex {
            position: [cx + h, cy + h, cz + h],
            uv: [1.0, 0.0],
            color_rgba: col,
            normal_packed: n_front,
            light_packed: light,
        },
        EntityVertex {
            position: [cx - h, cy + h, cz + h],
            uv: [0.0, 0.0],
            color_rgba: col,
            normal_packed: n_front,
            light_packed: light,
        },
        // Top face
        EntityVertex {
            position: [cx - h, cy + h, cz + h],
            uv: [0.0, 1.0],
            color_rgba: col,
            normal_packed: n_up,
            light_packed: light,
        },
        EntityVertex {
            position: [cx + h, cy + h, cz + h],
            uv: [1.0, 1.0],
            color_rgba: col,
            normal_packed: n_up,
            light_packed: light,
        },
        EntityVertex {
            position: [cx + h, cy + h, cz - h],
            uv: [1.0, 0.0],
            color_rgba: col,
            normal_packed: n_up,
            light_packed: light,
        },
        EntityVertex {
            position: [cx - h, cy + h, cz - h],
            uv: [0.0, 0.0],
            color_rgba: col,
            normal_packed: n_up,
            light_packed: light,
        },
    ];
    let inds = vec![0, 1, 2, 0, 2, 3, 4, 5, 6, 4, 6, 7];
    (verts, inds)
}

fn write_ppm(path: &str, width: u32, height: u32, rgba: &[u8]) -> std::io::Result<()> {
    let file = File::create(path)?;
    let mut w = BufWriter::new(file);
    writeln!(w, "P6\n{} {}\n255", width, height)?;
    let mut rgb = Vec::with_capacity((width * height * 3) as usize);
    for px in rgba.chunks_exact(4) {
        rgb.push(px[0]);
        rgb.push(px[1]);
        rgb.push(px[2]);
    }
    w.write_all(&rgb)?;
    Ok(())
}

fn main() {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info")).init();

    let pc_stress = std::env::args().any(|a| a == "--pc-stress");
    let enable_shaders = std::env::args().any(|a| a == "--shaders");
    let (width, height, grid_xz, grid_y, entity_count, particle_count) = if pc_stress {
        (1920u32, 1080u32, 24i32, 3i32, 256usize, 1024u32)
    } else {
        (1280u32, 720u32, 16i32, 3i32, 64usize, 256u32)
    };

    println!("==================================================================");
    if pc_stress {
        println!("  RustRender v0.3 — PC High-Render-Distance Stress Bench (1080p)  ");
    } else {
        println!("  RustRender v0.3 — Unified PC + Mobile Vulkan Bench (720p)       ");
    }
    println!("==================================================================");

    let cache_path = PathBuf::from("target/rustrender_pipeline_cache.bin");

    let mut renderer = RustRenderer::new(
        NativeWindowHandle::Headless { width, height },
        RendererConfig {
            width,
            height,
            enable_validation: false,
            pipeline_cache_path: Some(cache_path),
            enable_greedy_meshing: true,
        },
    )
    .expect("Failed to initialize RustRenderer Vulkan backend");

    if enable_shaders {
        let preset = if pc_stress { 3 } else { 2 };
        let sc = rustrender_core::scene::camera::ShaderConfig::from_preset(preset);
        renderer
            .set_shader_config(sc)
            .expect("Failed to enable native built-in shaders");
        println!(
            "[SHADERS] Native Built-in Shaders ENABLED (preset={}, shadow={}x{}, PCF + PBR Water + Waving Foliage + ACES)",
            preset, sc.shadow_resolution, sc.shadow_resolution
        );
    }

    let prof = renderer.gpu_profile().clone();
    println!(
        "[GPU] {} | Tier: {} | FramesInFlight: {} | MaxChunks: {} | Aniso: {}x | LazyDepth: {}",
        prof.device_name,
        prof.tier.as_str(),
        prof.max_frames_in_flight,
        prof.max_chunk_instances,
        prof.max_anisotropy,
        prof.prefer_lazy_depth
    );

    // -------------------------------------------------------------------------
    // Benchmark 1: Chunk Section Generation & Greedy Meshing
    // -------------------------------------------------------------------------
    let mut coords = Vec::with_capacity((grid_xz * grid_xz * grid_y) as usize);
    let mut sections = Vec::with_capacity(coords.capacity());
    for sy in 0..grid_y {
        for sz in -grid_xz / 2..grid_xz / 2 {
            for sx in -grid_xz / 2..grid_xz / 2 {
                coords.push(ChunkSectionPos::new(sx, sy, sz));
                sections.push(generate_terrain_section(sx, sy, sz));
            }
        }
    }

    let t0 = Instant::now();
    let naive_meshes = ChunkMesher::mesh_batch_parallel(&sections, false);
    let naive_ms = t0.elapsed().as_secs_f64() * 1000.0;

    let t1 = Instant::now();
    let greedy_meshes = ChunkMesher::mesh_batch_parallel(&sections, true);
    let greedy_ms = t1.elapsed().as_secs_f64() * 1000.0;

    let naive_quads: u64 = naive_meshes.iter().map(|m| m.merged_quads as u64).sum();
    let greedy_quads: u64 = greedy_meshes.iter().map(|m| m.merged_quads as u64).sum();
    let naive_verts: u64 = naive_meshes
        .iter()
        .map(|m| {
            (m.solid.vertices.len() + m.cutout.vertices.len() + m.translucent.vertices.len()) as u64
        })
        .sum();
    let greedy_verts: u64 = greedy_meshes
        .iter()
        .map(|m| {
            (m.solid.vertices.len() + m.cutout.vertices.len() + m.translucent.vertices.len()) as u64
        })
        .sum();

    let vanilla_vb_mb = (naive_verts * 32) as f64 / (1024.0 * 1024.0);
    let rustrender_vb_mb =
        (greedy_verts * std::mem::size_of::<ChunkVertex>() as u64) as f64 / (1024.0 * 1024.0);
    let quad_reduction = (1.0 - greedy_quads as f64 / naive_quads.max(1) as f64) * 100.0;
    let vram_reduction = (1.0 - rustrender_vb_mb / vanilla_vb_mb.max(0.0001)) * 100.0;

    println!(
        "\n[BENCH 1] Rust Parallel Chunk Meshing ({} sections, 4 threads cap)",
        sections.len()
    );
    println!(
        "  Naive culled meshing : {:7.2} ms ({:.0} sec/s) | {} quads",
        naive_ms,
        sections.len() as f64 / (naive_ms / 1000.0),
        naive_quads
    );
    println!(
        "  Greedy + AO meshing  : {:7.2} ms ({:.0} sec/s) | {} quads ({:.1}% quad reduction)",
        greedy_ms,
        sections.len() as f64 / (greedy_ms / 1000.0),
        greedy_quads,
        quad_reduction
    );
    println!("  Vertex buffer memory : {:.2} MiB (Vanilla 32B naive) -> {:.2} MiB (RustRender 12B greedy + 0B per-chunk IBO) = {:.1}% bandwidth/VRAM saved!", vanilla_vb_mb, rustrender_vb_mb, vram_reduction);

    // Upload all meshed sections with Sodium 6-face directional buckets (zero per-chunk index buffers!)
    for (pos, m) in coords.iter().zip(greedy_meshes.into_iter()) {
        renderer.upload_chunk_section_directional(
            *pos,
            rustrender_core::scene::chunk::ChunkRenderLayer::Solid,
            m.solid.vertices,
            m.solid.face_quad_counts,
        );
        renderer.upload_chunk_section_directional(
            *pos,
            rustrender_core::scene::chunk::ChunkRenderLayer::Cutout,
            m.cutout.vertices,
            m.cutout.face_quad_counts,
        );
        renderer.upload_chunk_section_directional(
            *pos,
            rustrender_core::scene::chunk::ChunkRenderLayer::Translucent,
            m.translucent.vertices,
            m.translucent.face_quad_counts,
        );
    }

    // -------------------------------------------------------------------------
    // Benchmark 2: Full Multi-Pass Vulkan Frame Loop (200 frames, 1280x720)
    // -------------------------------------------------------------------------
    let (entity_verts, entity_inds) = build_demo_entity_cube([0.0, 0.0, 0.0], 0.45);
    let mut particle_verts = Vec::with_capacity((particle_count * 4) as usize);
    let mut particle_inds = Vec::with_capacity((particle_count * 6) as usize);
    for i in 0..particle_count {
        let angle = i as f32 * 0.37;
        let radius = 4.0 + (i % 24) as f32 * 0.9;
        let px = angle.cos() * radius;
        let py = -2.0 + ((i % 10) as f32) * 0.5;
        let pz = angle.sin() * radius - 14.0;
        let s = 0.14;
        let base = particle_verts.len() as u32;
        particle_verts.push(ParticleVertex {
            position: [px - s, py - s, pz],
            uv: [0.0, 1.0],
            color_rgba: 0xCCE8_F4FF,
            light_packed: 0x0000_FFFF,
        });
        particle_verts.push(ParticleVertex {
            position: [px + s, py - s, pz],
            uv: [1.0, 1.0],
            color_rgba: 0xCCE8_F4FF,
            light_packed: 0x0000_FFFF,
        });
        particle_verts.push(ParticleVertex {
            position: [px + s, py + s, pz],
            uv: [1.0, 0.0],
            color_rgba: 0xCCE8_F4FF,
            light_packed: 0x0000_FFFF,
        });
        particle_verts.push(ParticleVertex {
            position: [px - s, py + s, pz],
            uv: [0.0, 0.0],
            color_rgba: 0xCCE8_F4FF,
            light_packed: 0x0000_FFFF,
        });
        particle_inds.extend_from_slice(&[base, base + 1, base + 2, base, base + 2, base + 3]);
    }

    let warmup_frames = 15;
    let bench_frames = 200;
    let mut last_snap = Default::default();

    for frame in 0..(warmup_frames + bench_frames) {
        let t = frame as f32 * 0.016;
        let yaw = t * 0.45;
        let look_dir = Vec3::new(yaw.sin(), -0.28, -yaw.cos()).normalize();
        renderer.camera.world_pos = DVec3::new(0.0, 42.0, 0.0);
        renderer.camera.view_rotation = Mat4::look_to_rh(Vec3::ZERO, look_dir, Vec3::Y);
        renderer.camera.projection = Mat4::perspective_rh(
            70.0f32.to_radians(),
            width as f32 / height as f32,
            0.1,
            320.0,
        );
        renderer.camera.time_seconds = t;

        renderer.begin_frame();

        // Submit entities (all coalesced into 1 single GPU draw call!)
        let side = (entity_count as f32).sqrt().ceil() as usize;
        for e in 0..entity_count {
            let ex = ((e % side) as f32 - (side as f32 * 0.5)) * 4.5;
            let ez = ((e / side) as f32 - (side as f32 * 0.5)) * 4.5;
            let ey = -14.0 + (t * 2.0 + e as f32).sin() * 0.6;
            renderer.submit_entity_batch(
                TEX_DEFAULT_WHITE,
                [ex, ey, ez],
                0.0,
                [1.0, 0.2, 0.2, if e % 16 == 0 { 0.35 } else { 0.0 }],
                &entity_verts,
                &entity_inds,
            );
        }

        // Submit 256 billboard particles
        renderer.submit_particles(&particle_verts, &particle_inds);

        // Submit 2D HUD / Hotbar + Scissor test
        renderer
            .gui
            .push_solid_rect(360.0, 652.0, 560.0, 52.0, 0xB018_1818);
        renderer.push_gui_scissor(GuiScissor {
            x: 364,
            y: 656,
            width: 552,
            height: 44,
        });
        for slot in 0..9 {
            let sx = 370.0 + slot as f32 * 60.0;
            let col = if slot == 0 { 0xE0FF_D040 } else { 0xC060_6060 };
            renderer.gui.push_solid_rect(sx, 660.0, 48.0, 36.0, col);
        }
        renderer.pop_gui_scissor();
        // Crosshair
        renderer
            .gui
            .push_solid_rect(639.0, 350.0, 2.0, 20.0, 0xE0FF_FFFF);
        renderer
            .gui
            .push_solid_rect(630.0, 359.0, 20.0, 2.0, 0xE0FF_FFFF);

        last_snap = renderer
            .end_frame_and_present()
            .expect("Vulkan frame submission failed");
    }

    renderer.wait_idle();

    println!(
        "\n[BENCH 2] Real Vulkan Multi-Pass GPU Loop ({} frames @ {}x{})",
        bench_frames, width, height
    );
    println!(
        "  Avg FPS       : {:8.1} FPS ({:.3} ms avg)",
        last_snap.fps, last_snap.avg_frame_ms
    );
    println!(
        "  Frame Percent : P50={:.3} ms | P95={:.3} ms | P99={:.3} ms | 1% Low={:.1} FPS",
        last_snap.p50_frame_ms,
        last_snap.p95_frame_ms,
        last_snap.p99_frame_ms,
        last_snap.one_percent_low_fps
    );
    println!("  Jitter (std)  : {:.3} ms", last_snap.frame_jitter_ms);
    println!(
        "  Chunks        : {} total | {} drawn | {} frustum-culled ({:.1}% culled)",
        last_snap.counters.chunk_sections_total,
        last_snap.counters.chunk_sections_drawn,
        last_snap.counters.chunk_sections_culled,
        last_snap.counters.chunk_sections_culled as f64
            / last_snap.counters.chunk_sections_total.max(1) as f64
            * 100.0
    );
    println!(
        "  Draw Calls    : {} chunk + {} entity + 1 sky + 1 particle + {} GUI | {} chunk tris",
        last_snap.counters.chunk_draw_calls,
        last_snap.counters.entity_draw_calls,
        last_snap.counters.gui_draw_calls,
        last_snap.counters.chunk_triangles
    );
    println!(
        "  GPU Memory    : {:.2} MiB allocated ({:.2} MiB chunk data used) | ONLY {} VkDeviceMemory allocs (Android limit: 4096)",
        last_snap.counters.device_memory_allocated_bytes as f64 / (1024.0 * 1024.0),
        last_snap.counters.device_memory_used_bytes as f64 / (1024.0 * 1024.0),
        last_snap.counters.vk_allocation_count
    );

    // -------------------------------------------------------------------------
    // Verification 3: Readback Framebuffer & Assert Real Non-Trivial Pixels
    // -------------------------------------------------------------------------
    let pixels = renderer
        .readback_headless_rgba()
        .expect("Failed to readback Vulkan framebuffer");
    let mut non_black = 0usize;
    let mut unique_hashes = std::collections::HashSet::new();
    for px in pixels.chunks_exact(4) {
        if px[0] > 0 || px[1] > 0 || px[2] > 0 {
            non_black += 1;
        }
        unique_hashes.insert(((px[0] as u32) << 16) | ((px[1] as u32) << 8) | (px[2] as u32));
    }
    println!(
        "\n[VERIFY] Framebuffer readback: {}x{} | non-black pixels: {}/{} | unique RGB colors: {}",
        width,
        height,
        non_black,
        (width * height) as usize,
        unique_hashes.len()
    );
    assert!(
        non_black > (width * height) as usize / 2,
        "Framebuffer appears mostly blank!"
    );
    assert!(
        unique_hashes.len() > 64,
        "Framebuffer lacks shading/color diversity!"
    );

    let ppm_path = "target/rustrender_verify.ppm";
    write_ppm(ppm_path, width, height, &pixels).expect("Failed to write verification PPM");
    println!("[VERIFY] Saved rendered frame to {} — PASS!", ppm_path);
}
