use crate::with_renderer;
use jni::objects::JClass;
use jni::sys::{jint, jlong};
use jni::JNIEnv;
use rustrender_core::scene::chunk::{ChunkRenderLayer, ChunkSectionPos, ChunkVertex};
use rustrender_core::scene::mesher::{PaddedChunkSection, VoxelCell};

/// Zero-copy upload of pre-packed 12-byte quad-aligned `ChunkVertex` from a Java `DirectByteBuffer`.
/// Uses the global SharedQuadIndexBuffer (zero index upload required!).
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
    _index_ptr: jlong,
    _index_count: jint,
) {
    if vertex_ptr == 0 || vertex_count < 0 {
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

    with_renderer(handle, |r| {
        r.upload_chunk_section(
            ChunkSectionPos::new(sx, sy, sz),
            ChunkRenderLayer::from_u8(layer as u8),
            verts,
        );
    });
}

/// Zero-copy bitwise Greedy + AO meshing directly from an off-heap 18x18x18 `VoxelCell` buffer.
/// Returns `(raw_faces << 32) | merged_quads`.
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
    // Zero-copy borrow straight from DirectByteBuffer!
    let cells = unsafe {
        std::slice::from_raw_parts(voxel_cells_ptr as *const VoxelCell, PaddedChunkSection::LEN)
    };

    with_renderer(handle, |r| {
        let (raw, merged) = r.mesh_and_upload_slice(ChunkSectionPos::new(sx, sy, sz), cells);
        ((raw as i64) << 32) | (merged as i64)
    })
    .unwrap_or(0)
}

/// Parallel 4-thread Rayon batch meshing directly from contiguous off-heap arrays:
/// - `coords_ptr`: `section_count * 3` i32 values (`[sx, sy, sz, ...]`)
/// - `cells_ptrs_ptr`: `section_count` i64 native pointers, each pointing to `5832` `VoxelCell`s
/// Returns total merged quads across the batch.
#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMeshAndUploadBatch(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    coords_ptr: jlong,
    cells_ptrs_ptr: jlong,
    section_count: jint,
) -> jlong {
    if coords_ptr == 0 || cells_ptrs_ptr == 0 || section_count <= 0 {
        return 0;
    }
    let n = section_count as usize;
    let coords = unsafe { std::slice::from_raw_parts(coords_ptr as *const i32, n * 3) };
    let ptrs = unsafe { std::slice::from_raw_parts(cells_ptrs_ptr as *const u64, n) };

    let mut positions = Vec::with_capacity(n);
    let mut slices: Vec<&[VoxelCell]> = Vec::with_capacity(n);
    for i in 0..n {
        if ptrs[i] == 0 {
            continue;
        }
        positions.push(ChunkSectionPos::new(
            coords[i * 3],
            coords[i * 3 + 1],
            coords[i * 3 + 2],
        ));
        slices.push(unsafe {
            std::slice::from_raw_parts(ptrs[i] as *const VoxelCell, PaddedChunkSection::LEN)
        });
    }

    with_renderer(handle, |r| {
        let (_raw, merged) = r.mesh_and_upload_batch_slices(&positions, &slices);
        merged as i64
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
