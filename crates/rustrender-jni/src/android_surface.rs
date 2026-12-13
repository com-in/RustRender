use std::ffi::c_void;

/// Android `ANativeWindow` interop for PojavLauncher / Zalith / Fold Craft Launcher.
///
/// On `target_os = "android"`, links against `libandroid.so` to convert a Java `android.view.Surface`
/// into an `ANativeWindow*` and properly release the reference on renderer shutdown.
#[cfg(target_os = "android")]
mod imp {
    use jni::objects::JObject;
    use jni::JNIEnv;
    use std::ffi::c_void;

    #[link(name = "android")]
    extern "C" {
        fn ANativeWindow_fromSurface(env: *mut c_void, surface: *mut c_void) -> *mut c_void;
        fn ANativeWindow_release(window: *mut c_void);
    }

    pub unsafe fn window_from_java_surface(env: &JNIEnv, surface: &JObject) -> *mut c_void {
        ANativeWindow_fromSurface(
            env.get_raw() as *mut c_void,
            surface.as_raw() as *mut c_void,
        )
    }

    pub unsafe fn release_window(window: *mut c_void) {
        if !window.is_null() {
            ANativeWindow_release(window);
        }
    }
}

#[cfg(not(target_os = "android"))]
mod imp {
    use jni::objects::JObject;
    use jni::JNIEnv;
    use std::ffi::c_void;

    pub unsafe fn window_from_java_surface(_env: &JNIEnv, _surface: &JObject) -> *mut c_void {
        std::ptr::null_mut()
    }

    pub unsafe fn release_window(_window: *mut c_void) {}
}

pub unsafe fn window_from_java_surface(
    env: &jni::JNIEnv,
    surface: &jni::objects::JObject,
) -> *mut c_void {
    imp::window_from_java_surface(env, surface)
}

pub unsafe fn release_window(window: *mut c_void) {
    imp::release_window(window);
}
