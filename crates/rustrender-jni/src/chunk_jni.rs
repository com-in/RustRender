use crate::with_renderer;
use jni::objects::JClass;
use jni::sys::{jint, jlong};
use jni::JNIEnv;
use rustrender_core::scene::chunk::{ChunkRenderLayer, ChunkSectionPos, ChunkVertex};
use rustrender_core::scene::mesher::{PaddedChunkSection, VoxelCell};

/// Zero-copy upload of pre-packed 20-byte `ChunkVertex` + `u32` indices from a Java `DirectByteBuffer`.
#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeUploadChunkMesh(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sx: jint,
    sy: jint,
    sz: jint,
    layer: jint,
    vertex_ptr: jlong,
    vertex_count: jint,
    index_ptr: jlong,
    index_count: jint,
) {
    if vertex_ptr == 0 || index_ptr == 0 || vertex_count < 0 || index_count < 0 {
        return;
    }
    let verts = if vertex_count == 0 {
        Vec::new()
    } else {
        unsafe {
            std::slice::from_raw_parts(vertex_ptr as *const ChunkVertex, vertex_count as usize)
                .to_vec()
        }
    };
    let inds = if index_count == 0 {
        Vec::new()
    } else {
        unsafe {
            std::slice::from_raw_parts(index_ptr as *const u32, index_count as usize).to_vec()
        }
    };

    with_renderer(handle, |r| {
        r.upload_chunk_section(
            ChunkSectionPos::new(sx, sy, sz),
            ChunkRenderLayer::from_u8(layer as u8),
            verts,
            inds,
        );
    });
}

/// Runs the high-speed Rust greedy mesher + AO directly on an off-heap 18x18x18 `VoxelCell` buffer
/// and schedules GPU arena upload. Returns `(raw_faces << 32) | merged_quads`.
#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMeshAndUploadSection(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sx: jint,
    sy: jint,
    sz: jint,
    voxel_cells_ptr: jlong,
    cell_count: jint,
) -> jlong {
    if voxel_cells_ptr == 0 || cell_count as usize != PaddedChunkSection::LEN {
        return 0;
    }
    let cells = unsafe {
        std::slice::from_raw_parts(voxel_cells_ptr as *const VoxelCell, PaddedChunkSection::LEN)
            .to_vec()
    };
    let section = PaddedChunkSection { cells };

    with_renderer(handle, |r| {
        let (raw, merged) = r.mesh_and_upload_section(ChunkSectionPos::new(sx, sy, sz), &section);
        ((raw as i64) << 32) | (merged as i64)
    })
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeRemoveChunkSection(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sx: jint,
    sy: jint,
    sz: jint,
) {
    with_renderer(handle, |r| {
        r.remove_chunk_section(ChunkSectionPos::new(sx, sy, sz));
    });
}
