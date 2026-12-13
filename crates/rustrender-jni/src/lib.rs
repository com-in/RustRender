mod android_surface;
mod chunk_jni;
mod draw_jni;
mod gl_compat_jni;
mod terrain_jni;

// Signal Windows Optimus / AMD PowerXpress hybrid laptops to prefer the discrete GPU when loaded early.
#[cfg(target_os = "windows")]
#[unsafe(no_mangle)]
pub static NvOptimusEnablement: u32 = 1;

#[cfg(target_os = "windows")]
#[unsafe(no_mangle)]
pub static AmdPowerXpressRequestHighPerformance: u32 = 1;

use jni::objects::{JClass, JObject, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use parking_lot::Mutex;
use rustrender_core::gpu::surface::NativeWindowHandle;
use rustrender_core::{RendererConfig, RustRenderer};
use std::ffi::c_void;
use std::path::PathBuf;
use std::sync::Once;

static LOG_INIT: Once = Once::new();

fn init_logging() {
    LOG_INIT.call_once(|| {
        #[cfg(target_os = "android")]
        {
            android_logger::init_once(
                android_logger::Config::default()
                    .with_max_level(log::LevelFilter::Info)
                    .with_tag("RustRender"),
            );
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ =
                env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info"))
                    .try_init();
        }
    });
}

pub struct JniRendererHolder {
    pub renderer: Mutex<RustRenderer>,
    pub owned_android_window: *mut c_void,
}

unsafe impl Send for JniRendererHolder {}
unsafe impl Sync for JniRendererHolder {}

pub(crate) fn with_renderer<R, F: FnOnce(&mut RustRenderer) -> R>(
    handle: jlong,
    f: F,
) -> Option<R> {
    if handle == 0 {
        return None;
    }
    let holder = unsafe { &*(handle as *const JniRendererHolder) };
    let mut guard = holder.renderer.lock();
    Some(f(&mut guard))
}

fn read_optional_path(env: &mut JNIEnv, jstr: JString) -> Option<PathBuf> {
    if jstr.is_null() {
        return None;
    }
    env.get_string(&jstr)
        .ok()
        .map(|s| s.to_string_lossy().into_owned())
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
}

fn create_holder(
    window: NativeWindowHandle,
    width: jint,
    height: jint,
    cache_path: Option<PathBuf>,
    greedy: jboolean,
    owned_android_window: *mut c_void,
) -> jlong {
    init_logging();
    let cfg = RendererConfig {
        width: width.max(1) as u32,
        height: height.max(1) as u32,
        enable_validation: false,
        pipeline_cache_path: cache_path,
        enable_greedy_meshing: greedy != JNI_FALSE,
    };
    match RustRenderer::new(window, cfg) {
        Ok(renderer) => {
            let holder = Box::new(JniRendererHolder {
                renderer: Mutex::new(renderer),
                owned_android_window,
            });
            Box::into_raw(holder) as jlong
        }
        Err(e) => {
            log::error!("RustRenderer initialization failed: {e}");
            if !owned_android_window.is_null() {
                unsafe { android_surface::release_window(owned_android_window) };
            }
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeInitHeadless(
    mut env: JNIEnv,
    _class: JClass,
    width: jint,
    height: jint,
    cache_path: JString,
    greedy: jboolean,
) -> jlong {
    let path = read_optional_path(&mut env, cache_path);
    create_holder(
        NativeWindowHandle::Headless {
            width: width.max(1) as u32,
            height: height.max(1) as u32,
        },
        width,
        height,
        path,
        greedy,
        std::ptr::null_mut(),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeInitWin32(
    mut env: JNIEnv,
    _class: JClass,
    hwnd: jlong,
    hinstance: jlong,
    width: jint,
    height: jint,
    cache_path: JString,
    greedy: jboolean,
) -> jlong {
    let path = read_optional_path(&mut env, cache_path);
    create_holder(
        NativeWindowHandle::Win32 {
            hwnd: hwnd as isize,
            hinstance: hinstance as isize,
        },
        width,
        height,
        path,
        greedy,
        std::ptr::null_mut(),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeInitAndroid(
    mut env: JNIEnv,
    _class: JClass,
    a_native_window_ptr: jlong,
    width: jint,
    height: jint,
    cache_path: JString,
    greedy: jboolean,
) -> jlong {
    let path = read_optional_path(&mut env, cache_path);
    create_holder(
        NativeWindowHandle::Android {
            a_native_window: a_native_window_ptr as *mut c_void,
        },
        width,
        height,
        path,
        greedy,
        std::ptr::null_mut(),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeInitAndroidSurface(
    mut env: JNIEnv,
    _class: JClass,
    java_surface: JObject,
    width: jint,
    height: jint,
    cache_path: JString,
    greedy: jboolean,
) -> jlong {
    let path = read_optional_path(&mut env, cache_path);
    let win = unsafe { android_surface::window_from_java_surface(&env, &java_surface) };
    if win.is_null() {
        log::error!("ANativeWindow_fromSurface returned null");
        return 0;
    }
    create_holder(
        NativeWindowHandle::Android {
            a_native_window: win,
        },
        width,
        height,
        path,
        greedy,
        win,
    )
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeInitXlib(
    mut env: JNIEnv,
    _class: JClass,
    display_ptr: jlong,
    window_id: jlong,
    width: jint,
    height: jint,
    cache_path: JString,
    greedy: jboolean,
) -> jlong {
    let path = read_optional_path(&mut env, cache_path);
    create_holder(
        NativeWindowHandle::Xlib {
            display: display_ptr as *mut c_void,
            window: window_id as u64,
        },
        width,
        height,
        path,
        greedy,
        std::ptr::null_mut(),
    )
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeResize(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    width: jint,
    height: jint,
) {
    with_renderer(handle, |r| {
        r.request_resize(width.max(1) as u32, height.max(1) as u32);
    });
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeBeginFrame(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    with_renderer(handle, |r| r.begin_frame());
}

/// Ends and submits the frame. Writes 12 telemetry f32 values to `out_telemetry_ptr` (if non-null):
/// `[fps, avg_ms, p50_ms, p95_ms, p99_ms, one_pct_low_fps, jitter_ms, drawn_chunks, culled_chunks, triangles, vram_mb, vk_allocs]`
#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeEndFrame(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    out_telemetry_ptr: jlong,
) -> jboolean {
    let res = with_renderer(handle, |r| r.end_frame_and_present());
    match res {
        Some(Ok(snap)) => {
            if out_telemetry_ptr != 0 {
                let out =
                    unsafe { std::slice::from_raw_parts_mut(out_telemetry_ptr as *mut f32, 12) };
                out[0] = snap.fps;
                out[1] = snap.avg_frame_ms;
                out[2] = snap.p50_frame_ms;
                out[3] = snap.p95_frame_ms;
                out[4] = snap.p99_frame_ms;
                out[5] = snap.one_percent_low_fps;
                out[6] = snap.frame_jitter_ms;
                out[7] = snap.counters.chunk_sections_drawn as f32;
                out[8] = snap.counters.chunk_sections_culled as f32;
                out[9] = snap.counters.chunk_triangles as f32;
                out[10] = snap.counters.device_memory_allocated_bytes as f32 / (1024.0 * 1024.0);
                out[11] = snap.counters.vk_allocation_count as f32;
            }
            JNI_TRUE
        }
        Some(Err(e)) => {
            log::error!("RustRenderer end_frame failed: {e}");
            JNI_FALSE
        }
        None => JNI_FALSE,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeGetGpuInfo(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    let info = with_renderer(handle, |r| {
        let p = r.gpu_profile();
        format!(
            "{{\"device\":\"{}\",\"vendor\":\"{}\",\"tier\":\"{}\",\"tbdr\":{},\"frames_in_flight\":{},\"max_chunks\":{},\"lazy_depth\":{},\"fifo\":{},\"max_allocs\":{}}}",
            p.device_name.replace('"', "'"),
            p.vendor.as_str(),
            p.tier.as_str(),
            p.is_tbdr,
            p.max_frames_in_flight,
            p.max_chunk_instances,
            p.prefer_lazy_depth,
            p.prefer_fifo_present,
            p.max_memory_allocation_count
        )
    })
    .unwrap_or_else(|| "{}".to_string());

    env.new_string(info)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let holder = unsafe { Box::from_raw(handle as *mut JniRendererHolder) };
    let owned_win = holder.owned_android_window;
    drop(holder);
    if !owned_win.is_null() {
        unsafe { android_surface::release_window(owned_win) };
    }
}
