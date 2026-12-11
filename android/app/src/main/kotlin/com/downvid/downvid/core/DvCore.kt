package com.downvid.downvid.core

/**
 * The only JNI entry of the Rust core (core/src/lib.rs, api.rs), built on
 * dvcore, the engine shared with the DownVid CLI and web server.
 * Requests and responses are UTF-8 JSON byte arrays: JNI strings use
 * modified UTF-8, which mangles emoji in titles.
 */
object DvCore {
    init {
        System.loadLibrary("dvcore")
    }

    /** Response: {"ok":true,"data":...} or {"ok":false,"error":"...",...}. */
    @JvmStatic external fun nativeCall(method: String, request: ByteArray): ByteArray
}
