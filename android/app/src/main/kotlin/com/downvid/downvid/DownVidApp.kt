package com.downvid.downvid

import android.app.Application
import com.downvid.downvid.core.RustCore
import com.downvid.downvid.core.Settings
import com.downvid.downvid.ui.ImageCache

/**
 * Process setup that every entry point (activities, DownloadService, the
 * tile) needs. Kept cheap: the Rust core and yt-dlp load lazily, off the main
 * thread, when something first uses them.
 */
class DownVidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
        RustCore.attach(this)
        ImageCache.init(this)
    }
}
