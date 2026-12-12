use crate::with_renderer;
use glam::{DVec3, Mat4};
use jni::objects::JClass;
use jni::sys::{jdouble, jfloat, jint, jlong};
use jni::JNIEnv;
use rustrender_core::scene::entity::EntityVertex;
use rustrender_core::scene::gui::{GuiScissor, GuiVertex};
use rustrender_core::scene::particle::ParticleVertex;

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeSetCameraState(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    cam_x: jdouble,
    cam_y: jdouble,
    cam_z: jdouble,
    view_mat_ptr: jlong,
    proj_mat_ptr: jlong,
    fog_start: jfloat,
    fog_end: jfloat,
    fog_r: jfloat,
    fog_g: jfloat,
    fog_b: jfloat,
    time_sec: jfloat,
    sky_light: jfloat,
) {
    if view_mat_ptr == 0 || proj_mat_ptr == 0 {
        return;
    }
    let view_slice = unsafe { std::slice::from_raw_parts(view_mat_ptr as *const f32, 16) };
    let proj_slice = unsafe { std::slice::from_raw_parts(proj_mat_ptr as *const f32, 16) };

    let view_rotation = Mat4::from_cols_slice(view_slice);
    let projection = Mat4::from_cols_slice(proj_slice);

    with_renderer(handle, |r| {
        r.camera.world_pos = DVec3::new(cam_x, cam_y, cam_z);
        r.camera.view_rotation = view_rotation;
        r.camera.projection = projection;
        r.camera.fog_start = fog_start;
        r.camera.fog_end = fog_end;
        r.camera.fog_color = [fog_r, fog_g, fog_b, 1.0];
        r.camera.time_seconds = time_sec;
        r.camera.sky_light_factor = sky_light;
    });
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeUploadTexture(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    tex_id: jint,
    width: jint,
    height: jint,
    rgba_ptr: jlong,
    byte_len: jint,
) {
    if rgba_ptr == 0 || width <= 0 || height <= 0 || byte_len <= 0 {
        return;
    }
    let expected = (width as usize) * (height as usize) * 4;
    if (byte_len as usize) < expected {
        return;
    }
    let pixels = unsafe { std::slice::from_raw_parts(rgba_ptr as *const u8, expected).to_vec() };
    with_renderer(handle, |r| {
        r.upload_texture(tex_id as u32, width as u32, height as u32, pixels);
    });
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeRemoveTexture(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    tex_id: jint,
) {
    with_renderer(handle, |r| {
        r.remove_texture(tex_id as u32);
    });
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeSetActiveTextures(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    block_atlas_id: jint,
    lightmap_id: jint,
    particle_atlas_id: jint,
) {
    with_renderer(handle, |r| {
        if block_atlas_id >= 0 {
            r.set_active_block_atlas(block_atlas_id as u32);
        }
        if lightmap_id >= 0 {
            r.set_active_lightmap(lightmap_id as u32);
        }
        if particle_atlas_id >= 0 {
            r.set_active_particle_atlas(particle_atlas_id as u32);
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeSubmitEntityBatch(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    tex_id: jint,
    ox: jfloat,
    oy: jfloat,
    oz: jfloat,
    alpha_cutoff: jfloat,
    ov_r: jfloat,
    ov_g: jfloat,
    ov_b: jfloat,
    ov_a: jfloat,
    vertex_ptr: jlong,
    vertex_count: jint,
    index_ptr: jlong,
    index_count: jint,
) {
    if vertex_ptr == 0 || index_ptr == 0 || vertex_count <= 0 || index_count <= 0 {
        return;
    }
    let verts =
        unsafe { std::slice::from_raw_parts(vertex_ptr as *const EntityVertex, vertex_count as usize) };
    let inds = unsafe { std::slice::from_raw_parts(index_ptr as *const u32, index_count as usize) };
    with_renderer(handle, |r| {
        r.submit_entity_batch(
            tex_id as u32,
            [ox, oy, oz],
            alpha_cutoff,
            [ov_r, ov_g, ov_b, ov_a],
            verts,
            inds,
        );
    });
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeSubmitParticles(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    vertex_ptr: jlong,
    vertex_count: jint,
    index_ptr: jlong,
    index_count: jint,
) {
    if vertex_ptr == 0 || index_ptr == 0 || vertex_count <= 0 || index_count <= 0 {
        return;
    }
    let verts = unsafe {
        std::slice::from_raw_parts(vertex_ptr as *const ParticleVertex, vertex_count as usize)
    };
    let inds = unsafe { std::slice::from_raw_parts(index_ptr as *const u32, index_count as usize) };
    with_renderer(handle, |r| {
        r.submit_particles(verts, inds);
    });
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeSubmitGuiBatch(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    tex_id: jint,
    vertex_ptr: jlong,
    vertex_count: jint,
    index_ptr: jlong,
    index_count: jint,
) {
    if vertex_ptr == 0 || index_ptr == 0 || vertex_count <= 0 || index_count <= 0 {
        return;
    }
    let verts =
        unsafe { std::slice::from_raw_parts(vertex_ptr as *const GuiVertex, vertex_count as usize) };
    let inds = unsafe { std::slice::from_raw_parts(index_ptr as *const u32, index_count as usize) };
    with_renderer(handle, |r| {
        r.submit_gui_batch(tex_id as u32, verts, inds);
    });
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativePushGuiScissor(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    x: jint,
    y: jint,
    width: jint,
    height: jint,
) {
    with_renderer(handle, |r| {
        r.push_gui_scissor(GuiScissor {
            x,
            y,
            width: width.max(0) as u32,
            height: height.max(0) as u32,
        });
    });
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativePopGuiScissor(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    with_renderer(handle, |r| {
        r.pop_gui_scissor();
    });
}
