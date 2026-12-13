use jni::objects::{JClass, JString};
use jni::sys::{jlong, jstring};
use jni::JNIEnv;
use rustrender_core::gl_compat;

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeGlCompatSharedStatePtr(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    gl_compat::shared_state_ptr() as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeGlCompatWrapProc(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
    real_addr: jlong,
) -> jlong {
    if real_addr == 0 || name.is_null() {
        return real_addr;
    }
    let Ok(sym) = env.get_string(&name) else {
        return real_addr;
    };
    let sym_str = sym.to_string_lossy();
    gl_compat::wrap_proc_address(&sym_str, real_addr as usize) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeGlCompatReportUnsupported(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) {
    if name.is_null() {
        return;
    }
    if let Ok(sym) = env.get_string(&name) {
        gl_compat::record_unsupported(&sym.to_string_lossy());
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_rustrender_nativebridge_NativeRenderer_nativeGlCompatGetSummary(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let summary = gl_compat::telemetry_summary();
    env.new_string(summary)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}
