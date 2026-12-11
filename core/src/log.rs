//! Logcat output (tag "DownVid-Core"); stderr with DV_LOG set elsewhere.

#[cfg(target_os = "android")]
mod sys {
    use std::ffi::{c_char, c_int, CString};

    #[link(name = "log")]
    extern "C" {
        fn __android_log_write(prio: c_int, tag: *const c_char, text: *const c_char) -> c_int;
    }

    pub fn write(prio: i32, msg: &str) {
        let text = CString::new(msg.replace('\0', " ")).unwrap_or_default();
        // SAFETY: both pointers are valid NUL-terminated strings for the call.
        unsafe {
            __android_log_write(prio, c"DownVid-Core".as_ptr(), text.as_ptr());
        }
    }
}

#[cfg(not(target_os = "android"))]
mod sys {
    pub fn write(_prio: i32, msg: &str) {
        if std::env::var_os("DV_LOG").is_some() {
            eprintln!("DownVid: {msg}");
        }
    }
}

// android/log.h priorities.
const INFO: i32 = 4;
const WARN: i32 = 5;
const ERROR: i32 = 6;

/// An informational line.
pub fn info(msg: &str) {
    sys::write(INFO, msg);
}

/// Something that failed but was handled.
pub fn warn(msg: &str) {
    sys::write(WARN, msg);
}

/// A bug (a caught panic).
pub fn error(msg: &str) {
    sys::write(ERROR, msg);
}
