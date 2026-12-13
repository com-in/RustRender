use std::env;
use std::fs;
use std::path::{Path, PathBuf};

fn compile_wgsl_to_spv(wgsl_path: &Path, out_dir: &Path) {
    let stem = wgsl_path
        .file_stem()
        .and_then(|s| s.to_str())
        .expect("invalid shader filename");

    let source = fs::read_to_string(wgsl_path)
        .unwrap_or_else(|e| panic!("failed to read {}: {e}", wgsl_path.display()));

    let module = naga::front::wgsl::parse_str(&source).unwrap_or_else(|e| {
        panic!(
            "WGSL parse error in {}:\n{}",
            wgsl_path.display(),
            e.emit_to_string(&source)
        )
    });

    let mut validator = naga::valid::Validator::new(
        naga::valid::ValidationFlags::all(),
        naga::valid::Capabilities::PUSH_CONSTANT,
    );
    let info = validator
        .validate(&module)
        .unwrap_or_else(|e| panic!("WGSL validation error in {}:\n{e:?}", wgsl_path.display()));

    // Target SPIR-V 1.0 for maximum compatibility across Adreno 5xx/6xx/7xx, Mali Bifrost/Valhall, and Desktop GPUs.
    let options = naga::back::spv::Options {
        lang_version: (1, 0),
        flags: naga::back::spv::WriterFlags::ADJUST_COORDINATE_SPACE
            | naga::back::spv::WriterFlags::LABEL_VARYINGS,
        ..Default::default()
    };

    let entries: &[(&str, naga::ShaderStage, &str)] = if stem == "chunk" {
        &[
            ("vs_main", naga::ShaderStage::Vertex, "vs"),
            ("fs_solid", naga::ShaderStage::Fragment, "fs_solid"),
            ("fs_cutout", naga::ShaderStage::Fragment, "fs_cutout"),
        ]
    } else {
        &[
            ("vs_main", naga::ShaderStage::Vertex, "vs"),
            ("fs_main", naga::ShaderStage::Fragment, "fs"),
        ]
    };

    for &(entry, stage, suffix) in entries {
        let pipeline_opts = naga::back::spv::PipelineOptions {
            shader_stage: stage,
            entry_point: entry.to_string(),
        };

        let words = naga::back::spv::write_vec(&module, &info, &options, Some(&pipeline_opts))
            .unwrap_or_else(|e| {
                panic!(
                    "SPIR-V emit error in {} ({}): {e:?}",
                    wgsl_path.display(),
                    entry
                )
            });

        let bytes: Vec<u8> = words.iter().flat_map(|w| w.to_le_bytes()).collect();
        let out_file = out_dir.join(format!("{stem}_{suffix}.spv"));
        fs::write(&out_file, &bytes)
            .unwrap_or_else(|e| panic!("failed to write {}: {e}", out_file.display()));
    }
}

fn main() {
    let out_dir = PathBuf::from(env::var("OUT_DIR").expect("OUT_DIR not set"));
    let shader_dir = Path::new("shaders");

    let shaders = [
        "chunk.wgsl",
        "shadow.wgsl",
        "entity.wgsl",
        "particle.wgsl",
        "sky.wgsl",
        "gui.wgsl",
    ];
    for file in shaders {
        let path = shader_dir.join(file);
        println!("cargo:rerun-if-changed={}", path.display());
        compile_wgsl_to_spv(&path, &out_dir);
    }
    println!("cargo:rerun-if-changed=build.rs");
}
