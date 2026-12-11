//! DownVid's native core (libdvcore.so): the shared Rust engine `dvcore`
//! (github.com/reinanbr/downvid_cli) behind one JNI function.
//!
//! ```kotlin
//! // com.downvid.downvid.core.DvCore
//! external fun nativeCall(method: String, request: ByteArray): ByteArray
//! ```
//!
//! Requests and responses are UTF-8 JSON byte arrays, which avoids JNI's
//! "modified UTF-8" strings (they mangle emoji in titles). The methods are
//! in [`api`]. Panics never cross the boundary: they become error responses.

pub mod api;
mod log;

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::jbyteArray;
use jni::JNIEnv;

/// The only JNI entry point. Blocking methods run on the caller's thread
/// (the app calls them from Dispatchers.IO); the job manager runs
/// downloads on its own bounded set of threads.
#[no_mangle]
pub extern "system" fn Java_com_downvid_downvid_core_DvCore_nativeCall(
    mut env: JNIEnv,
    _: JClass,
    method: JString,
    request: JByteArray,
) -> jbyteArray {
    // api::call catches panics itself; this also covers the conversions.
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let method: String = if method.is_null() {
            String::new()
        } else {
            env.get_string(&method).map(Into::into).unwrap_or_default()
        };
        let req = if request.is_null() {
            Vec::new()
        } else {
            env.convert_byte_array(&request).unwrap_or_default()
        };
        api::call(&method, &req)
    }))
    .unwrap_or_else(|_| br#"{"ok":false,"error":"internal error"}"#.to_vec());
    // On failure (out of memory) a Java exception is pending; null is
    // ignored by the VM in that case.
    env.byte_array_from_slice(&out)
        .map(JByteArray::into_raw)
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests;
