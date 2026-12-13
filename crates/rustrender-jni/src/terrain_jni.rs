use jni::objects::JClass;
use jni::sys::{jdouble, jint, jlong};
use jni::JNIEnv;
use rustrender_core::terrain_mdi::{
    DrawElementsIndirectCommand, MdiFrameStats, TerrainMdiEngine, UploadMeta, MC_QUAD_BYTES,
};

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMdiCreate(
    _env: JNIEnv,
    _class: JClass,
    capacity_quads: jint,
) -> jlong {
    let engine = Box::new(TerrainMdiEngine::new(capacity_quads.max(65_536) as u32));
    Box::into_raw(engine) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMdiDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            let _ = Box::from_raw(handle as *mut TerrainMdiEngine);
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMdiStageLayer(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sx: jint,
    sy: jint,
    sz: jint,
    layer_id: jint,
    src_vert_ptr: jlong,
    quad_count: jint,
) -> jint {
    if handle == 0 || layer_id < 0 {
        return 0;
    }
    let engine = unsafe { &*(handle as *const TerrainMdiEngine) };
    let qn = quad_count.max(0) as u32;
    let slice: &[u8] = if qn == 0 || src_vert_ptr == 0 {
        &[]
    } else {
        unsafe {
            std::slice::from_raw_parts(src_vert_ptr as *const u8, (qn as usize) * MC_QUAD_BYTES)
        }
    };
    engine.stage_section_layer(sx, sy, sz, layer_id as usize, slice, qn)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMdiRemoveSection(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sx: jint,
    sy: jint,
    sz: jint,
) {
    if handle == 0 {
        return;
    }
    let engine = unsafe { &*(handle as *const TerrainMdiEngine) };
    engine.remove_section(sx, sy, sz);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMdiClearAll(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let engine = unsafe { &*(handle as *const TerrainMdiEngine) };
    engine.clear_all();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMdiSetVisibleSections(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    packed_xyz_ptr: jlong,
    section_count: jint,
) {
    if handle == 0 {
        return;
    }
    let engine = unsafe { &*(handle as *const TerrainMdiEngine) };
    let cnt = section_count.max(0) as usize;
    let slice: &[i32] = if cnt == 0 || packed_xyz_ptr == 0 {
        &[]
    } else {
        unsafe { std::slice::from_raw_parts(packed_xyz_ptr as *const i32, cnt * 3) }
    };
    engine.set_visible_sections(slice);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMdiDrainUploads(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    persistent_arena_ptr: jlong,
    arena_byte_capacity: jlong,
    fallback_meta_ptr: jlong,
    max_uploads: jint,
) -> jint {
    if handle == 0 {
        return 0;
    }
    let engine = unsafe { &*(handle as *const TerrainMdiEngine) };
    unsafe {
        engine.drain_uploads(
            persistent_arena_ptr as *mut u8,
            arena_byte_capacity.max(0) as usize,
            fallback_meta_ptr as *mut UploadMeta,
            max_uploads.max(0) as usize,
        ) as jint
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMdiEvictOutOfRange(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    cam_x: jdouble,
    cam_y: jdouble,
    cam_z: jdouble,
    max_horiz_dist: jdouble,
) -> jint {
    if handle == 0 {
        return 0;
    }
    let engine = unsafe { &*(handle as *const TerrainMdiEngine) };
    engine.evict_out_of_range(cam_x, cam_y, cam_z, max_horiz_dist) as jint
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMdiGetLayerRevision(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    layer_id: jint,
) -> jlong {
    if handle == 0 || layer_id < 0 {
        return 0;
    }
    let engine = unsafe { &*(handle as *const TerrainMdiEngine) };
    engine.layer_revision(layer_id as usize) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeMdiBuildDraws(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    layer_id: jint,
    cam_x: jdouble,
    cam_y: jdouble,
    cam_z: jdouble,
    anchor_x: jint,
    anchor_y: jint,
    anchor_z: jint,
    mvp_mat_ptr: jlong,
    out_cmds_ptr: jlong,
    out_offsets_ptr: jlong,
    max_draws: jint,
    out_stats_ptr: jlong,
) -> jint {
    if handle == 0
        || layer_id < 0
        || mvp_mat_ptr == 0
        || out_cmds_ptr == 0
        || out_offsets_ptr == 0
        || max_draws <= 0
    {
        return 0;
    }
    let engine = unsafe { &*(handle as *const TerrainMdiEngine) };
    let mvp = unsafe { &*(mvp_mat_ptr as *const [f32; 16]) };
    let cmds = unsafe {
        std::slice::from_raw_parts_mut(
            out_cmds_ptr as *mut DrawElementsIndirectCommand,
            max_draws as usize,
        )
    };
    let offs = unsafe {
        std::slice::from_raw_parts_mut(out_offsets_ptr as *mut [f32; 4], max_draws as usize)
    };
    let mut stats = MdiFrameStats::default();
    let count = engine.build_layer_draws(
        layer_id as usize,
        cam_x,
        cam_y,
        cam_z,
        anchor_x,
        anchor_y,
        anchor_z,
        mvp,
        cmds,
        offs,
        &mut stats,
    );
    if out_stats_ptr != 0 {
        unsafe {
            *(out_stats_ptr as *mut MdiFrameStats) = stats;
        }
    }
    count as jint
}
