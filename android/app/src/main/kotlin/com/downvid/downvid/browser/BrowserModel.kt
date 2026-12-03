package com.downvid.downvid.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.downvid.downvid.InstagramQuery
import com.downvid.downvid.core.Headers
import com.downvid.downvid.core.MediaOption
import com.downvid.downvid.player.PlayItem
import com.downvid.downvid.player.PlayerHub
import com.downvid.downvid.core.Settings
import com.downvid.downvid.extract.LinkParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/** A request to open the native player. */
data class PlayRequest(
    val url: String,
    val title: String?,
    val pageUrl: String,
    val headers: Headers,
    val incognito: Boolean,
    val position: Double = 0.0,
)

/** A long-pressed link ([url]) or image ([image]) in [tab]'s page. */
data class LinkTarget(val tab: BrowserTab, val url: String?, val image: String?)

/** A tab group: a name (may be empty) and a color, an index of [GROUP_COLORS]. */
class TabGroup(val id: Long, val incognito: Boolean, title: String = "", color: Int = 0) {
    var title by mutableStateOf(title)
    var color by mutableIntStateOf(color)
}

/** One browser tab. Its WebView exists only while the tab is among the most recently used. */
class BrowserTab(
    val id: Long,
    val incognito: Boolean,
    initialUrl: String,
    /** WebView profile (private tabs); null = the default one. */
    internal val profile: String? = null,
    /** Stable across restarts: names the thumbnail file. */
    internal val key: String = newKey(),
) {
    var url by mutableStateOf(initialUrl)
    var title by mutableStateOf("")
    /** [TabGroup.id], or null. */
    var groupId by mutableStateOf<Long?>(null)
    /** The page as last seen, for the tab switcher. */
    var thumbnail by mutableStateOf<ImageBitmap?>(null)
    var favicon by mutableStateOf<ImageBitmap?>(null)
    /** Home pressed: the start page is shown over the page (Back shows the page again). */
    var home by mutableStateOf(false)
    /** Find in page: current match (from 1) and matches. */
    var findMatch by mutableIntStateOf(0)
    var findCount by mutableIntStateOf(0)
    /** The tab whose page opened this one (a link to a new window): Back returns to it. */
    internal var openerId: Long? = null
    /** Opened by a page and not loaded yet: an ad is closed before it shows. */
    @Volatile internal var popup = false
    var progress by mutableIntStateOf(100)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var desktop by mutableStateOf(Settings.current.desktopMode)
    var blocked by mutableIntStateOf(0)
    /** "Open in player" offer for a video that started playing in the page. */
    var playOffer by mutableStateOf<PlayRequest?>(null)
    internal var offerEvent: PlayEvent? = null
    /** DownVid's player in place of a page video. */
    var inline by mutableStateOf<InlineVideo?>(null)
    /** The URL of the last video played from this page (the sheet lists it first). */
    internal var watched: String? = null
    /** WebView scroll (device px), for the in-page player's position. */
    var scrollX by mutableIntStateOf(0)
    var scrollY by mutableIntStateOf(0)

    internal var webView: WebView? = null
    internal var saved: Bundle? = null
    internal var lastUsed = 0L
    internal val blockedCounter = AtomicInteger()
    @Volatile internal var pageHost: String? = LinkParser.hostOf(initialUrl)
    internal lateinit var detector: MediaDetector
    internal var autoScript: ScriptHandler? = null
    /** The page, for the ad blocker on WebView IO threads. */
    @Volatile internal var pageUrl: String = initialUrl
    /** Cosmetic filter scripts registered per origin (null: nothing to inject). */
    internal val cosmetics = LinkedHashMap<String, ScriptHandler?>()

    val isBlank get() = url.isEmpty()

    /**
     * Title for downloads and the player. A media URL opened directly has
     * its address as title: the file's name (without extension) is used.
     */
    val displayTitle: String?
        get() {
            val t = title.trim()
            if (t.isNotEmpty() && (t.contains(' ') || !t.contains('/'))) return t
            if (!MediaUrls.isCandidate(MediaUrls.classify(url))) return t.ifEmpty { null }
            return url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
                .substringBeforeLast('.').ifEmpty { null }
        }

    /** What the tab switcher shows. */
    val label: String
        get() = title.ifBlank { if (isBlank || url == "about:blank") "New tab" else LinkParser.hostOf(url) ?: url }

    internal companion object {
        fun newKey() = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
    }
}

/** Tab group colors (Chrome's set), readable on light and dark surfaces. */
val GROUP_COLORS = listOf(
    0xFF8E918F, // grey
    0xFF4C8DF6, // blue
    0xFFE5534B, // red
    0xFFD9A400, // yellow
    0xFF2DA44E, // green
    0xFFDB61A2, // pink
    0xFF9A6AF0, // purple
    0xFF1FA9B8, // cyan
    0xFFEC7A2C, // orange
)

/**
 * The browser: tabs, their WebViews and clients. Owned by MainActivity (the
 * WebViews need its context for dialogs and pickers) and destroyed with it;
 * open tabs are restored from BrowserStore.
 */
class BrowserModel(private val activity: Activity) {
    private val main = Handler(Looper.getMainLooper())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val tabs = mutableStateListOf<BrowserTab>()
    var current by mutableStateOf<BrowserTab?>(null)
        private set
    val groups = mutableStateListOf<TabGroup>()
    private var nextGroupId = 1L

    /** The tab switcher covers the page. */
    var switcherOpen by mutableStateOf(false)
        private set

    /** A long-pressed link or image: BrowserScreen shows its menu. */
    var linkMenu by mutableStateOf<LinkTarget?>(null)

    /** A tab just opened in the background ("Switch" offer). */
    var opened by mutableStateOf<BrowserTab?>(null)

    /** A page element in fullscreen (video), shown over everything. */
    var fullscreen by mutableStateOf<View?>(null)
        private set
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    /** Pending <input type=file> request; BrowserScreen launches the picker. */
    var fileChooser by mutableStateOf<Pair<ValueCallback<Array<Uri>>, WebChromeClient.FileChooserParams>?>(null)

    /** Called when a page offers a media download or the player opens. */
    var onPlay: (PlayRequest) -> Unit = {}
    var onDownloadLink: (url: String, headers: Headers) -> Unit = { _, _ -> }

    private var nextId = 1L
    private val multiProfile = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
    val incognitoSupported get() = multiProfile
    private val docStart = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)
    private val msgListener = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) }.getOrDefault(false)
    private val defaultUa by lazy { WebSettings.getDefaultUserAgent(activity) }

    init {
        BrowserStore.load(activity)
        AdBlocker.preload(activity)
        // Profiles of earlier private sessions: Chromium deletes a profile only
        // before this process has loaded it, i.e. now.
        if (multiProfile) dropIncognitoProfiles()
        val saved = BrowserStore.tabs()
        for (g in saved.groups) groups += TabGroup(g.id, incognito = false, g.title, g.color.coerceIn(GROUP_COLORS.indices))
        nextGroupId = (groups.maxOfOrNull { it.id } ?: 0) + 1
        for (s in saved.all) {
            tabs += newTab(s.url, incognito = false, key = s.key.ifEmpty { BrowserTab.newKey() }).apply {
                title = s.title
                groupId = s.group?.takeIf { id -> groups.any { it.id == id } }
            }
        }
        groups.removeAll { g -> tabs.none { it.groupId == g.id } }
        current = tabs.getOrNull(saved.current.coerceIn(0, (tabs.size - 1).coerceAtLeast(0)))
        loadThumbnails()
        Log.i(TAG, "browser: ${tabs.size} tabs in ${groups.size} groups restored; docStart=$docStart listener=$msgListener profiles=$multiProfile")
        scope.launch {
            Settings.state.map { it.autoPlayer }.distinctUntilChanged().drop(1).collect(::applyAutoPlayer)
        }
        scope.launch {
            // Ad blocking turned off, or a site allowed: drop the cosmetic scripts.
            Settings.state.map { it.adBlock to it.adBlockAllow }.distinctUntilChanged().drop(1).collect {
                tabs.forEach(::clearCosmetics)
            }
        }
    }

    /** Profile of the current private session; each session gets a fresh one. */
    private var incognitoProfile: String? = null

    private fun newTab(url: String, incognito: Boolean, key: String = BrowserTab.newKey()): BrowserTab {
        val profile = if (incognito && multiProfile) {
            incognitoProfile ?: "$INCOGNITO-${System.currentTimeMillis()}".also { incognitoProfile = it }
        } else {
            null
        }
        val tab = BrowserTab(nextId++, incognito, url, profile, key)
        tab.detector = MediaDetector(
            scope,
            headers = { headersFor(tab, null) },
            cookieFor = { cookieManager(tab).getCookie(it) },
        )
        tab.detector.reset(url)
        return tab
    }

    // ------------------------------------------------------------ tabs

    fun open(url: String?, incognito: Boolean = current?.incognito == true, inNewTab: Boolean = false): BrowserTab {
        val target = url?.let(::normalize).orEmpty()
        val cur = current
        if (!inNewTab && cur != null && cur.incognito == incognito) {
            if (target.isNotEmpty()) load(cur, target)
            return cur
        }
        val tab = newTab(target, incognito && multiProfile)
        tabs += tab
        select(tab)
        return tab
    }

    fun select(tab: BrowserTab) {
        val prev = current
        if (prev !== tab) {
            prev?.let { closeInline(it) }
            prev?.webView?.onPause()
        }
        current = tab
        tab.lastUsed = System.nanoTime()
        if (!tab.isBlank) ensureWebView(tab)?.onResume()
        persist()
    }

    fun close(tab: BrowserTab) {
        val i = tabs.indexOf(tab)
        if (i < 0) return
        tabs.removeAt(i)
        closeInline(tab, notify = false)
        val lastPrivate = tab.incognito && tabs.none { it.incognito }
        // The private session's HTTP cache, through its last WebView.
        if (lastPrivate) tab.webView?.clearCache(true)
        destroyWebView(tab)
        if (!tab.incognito) BrowserStore.deleteThumb(tab.key)
        if (opened === tab) opened = null
        if (current === tab) {
            current = null
            // The page that opened it, else a neighbour in its group, else in the list.
            val g = tab.groupId
            val next = tabs.firstOrNull { it.id == tab.openerId }
                ?: g?.let { tabs.getOrNull(i)?.takeIf { it.groupId == g } ?: tabs.getOrNull(i - 1)?.takeIf { it.groupId == g } }
                ?: tabs.getOrNull(i.coerceAtMost(tabs.size - 1))
            next?.let(::select)
        }
        dropIfEmpty(tab.groupId)
        if (lastPrivate) endIncognito()
        persist()
    }

    fun closeAll(incognito: Boolean) {
        for (t in tabs.filter { it.incognito == incognito }) close(t)
    }

    /** Back in a tab without history: it was opened by a page, which is shown again. */
    fun backToOpener(tab: BrowserTab): Boolean {
        if (tabs.none { it.id == tab.openerId }) return false
        close(tab)
        return true
    }

    /**
     * A new tab for [url] after [from] (and the tabs it already opened), in
     * [from]'s group with [inGroup] (a new group of both when it has none).
     * Opened in the background (WebView created when selected) unless [show].
     */
    fun openFrom(
        from: BrowserTab,
        url: String,
        show: Boolean,
        incognito: Boolean = from.incognito,
        inGroup: Boolean = false,
    ): BrowserTab {
        val tab = newTab(normalize(url), incognito && multiProfile)
        if (tab.incognito == from.incognito) {
            tab.openerId = from.id
            if (inGroup) tab.groupId = from.groupId
        }
        insertAfter(from, tab)
        if (inGroup && tab.incognito == from.incognito && from.groupId == null) newGroup(listOf(from, tab))
        if (show) {
            capture(from) { if (tab in tabs) select(tab) }
        } else {
            opened = tab
            persist()
        }
        return tab
    }

    private fun insertAfter(from: BrowserTab, tab: BrowserTab) {
        var i = tabs.indexOf(from)
        if (i < 0 || tab.incognito != from.incognito) {
            tabs += tab
            return
        }
        while (i + 1 < tabs.size && tabs[i + 1].openerId == from.id) i++
        tabs.add(i + 1, tab)
    }

    // ------------------------------------------------------------ groups

    fun groupOf(tab: BrowserTab): TabGroup? = tab.groupId?.let { id -> groups.firstOrNull { it.id == id } }

    fun tabsOf(group: TabGroup): List<BrowserTab> = tabs.filter { it.groupId == group.id }

    /** A new group holding [members] (tabs of one mode), in the next color. */
    fun newGroup(members: List<BrowserTab>, title: String = ""): TabGroup {
        val incognito = members.firstOrNull()?.incognito ?: false
        val used = groups.map { it.color }.toSet()
        val color = (1 until GROUP_COLORS.size).firstOrNull { it !in used } ?: (groups.size % GROUP_COLORS.size)
        val g = TabGroup(nextGroupId++, incognito, title, color)
        groups += g
        for (t in members) moveToGroup(t, g)
        persist()
        return g
    }

    /** Moves [tab] into [group] (after its tabs), or out of its group with null. */
    fun moveToGroup(tab: BrowserTab, group: TabGroup?) {
        if (group != null && group.incognito != tab.incognito) return
        val old = tab.groupId
        if (old == group?.id) return
        tab.groupId = group?.id
        if (group != null) {
            // A group's tabs stay together in the list.
            val last = tabs.indexOfLast { it.groupId == group.id && it !== tab }
            if (last >= 0) {
                tabs.remove(tab)
                tabs.add(tabs.indexOfLast { it.groupId == group.id && it !== tab } + 1, tab)
            }
        }
        dropIfEmpty(old)
        persist()
    }

    fun editGroup(group: TabGroup, title: String, color: Int) {
        group.title = title.trim()
        group.color = color.coerceIn(GROUP_COLORS.indices)
        persist()
    }

    /** The group goes away; its tabs stay open. */
    fun ungroup(group: TabGroup) {
        for (t in tabsOf(group)) t.groupId = null
        groups.remove(group)
        persist()
    }

    fun closeGroup(group: TabGroup) {
        for (t in tabsOf(group)) close(t)
        groups.remove(group)
        persist()
    }

    /** A new tab (home page) in [group]. */
    fun newTabIn(group: TabGroup): BrowserTab {
        val tab = newTab(Settings.current.homePage.let(::normalize), group.incognito && multiProfile)
        tab.groupId = group.id
        val last = tabs.indexOfLast { it.groupId == group.id }
        if (last >= 0) tabs.add(last + 1, tab) else tabs += tab
        select(tab)
        return tab
    }

    private fun dropIfEmpty(groupId: Long?) {
        if (groupId == null || tabs.any { it.groupId == groupId }) return
        groups.removeAll { it.id == groupId }
    }

    // ------------------------------------------------------------ switcher and thumbnails

    /** The group the switcher opens on (the group bar's grid button). */
    var switcherGroup: Long? = null
        private set

    /** Shows the tab switcher (on [group]'s panel), after taking the current page's picture. */
    fun showSwitcher(group: TabGroup? = null) {
        if (switcherOpen) return
        switcherGroup = group?.id
        capture(current) { switcherOpen = true }
    }

    fun hideSwitcher() {
        switcherOpen = false
    }

    private var captureJob: Job? = null

    /** A picture of [tab] once its page had time to draw. */
    private fun captureLater(tab: BrowserTab) {
        captureJob?.cancel()
        captureJob = scope.launch {
            delay(CAPTURE_DELAY_MS)
            if (tab === current) capture(tab)
        }
    }

    /**
     * Takes [tab]'s picture as its page is on screen now (not covered by the
     * switcher or a fullscreen video), then runs [then]. The top of the page,
     * [THUMB_W]×[THUMB_H] at most.
     */
    private fun capture(tab: BrowserTab?, then: () -> Unit = {}) {
        val wv = tab?.webView
        if (tab == null || wv == null || switcherOpen || fullscreen != null ||
            !wv.isAttachedToWindow || !wv.isShown || wv.width == 0 || wv.height == 0
        ) {
            then()
            return
        }
        val srcH = minOf(wv.height, wv.width * THUMB_H / THUMB_W)
        val h = (srcH.toLong() * THUMB_W / wv.width).toInt().coerceAtLeast(1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // What the screen shows (GPU-drawn page, videos included).
            val bmp = Bitmap.createBitmap(THUMB_W, h, Bitmap.Config.ARGB_8888)
            val at = IntArray(2).also(wv::getLocationInWindow)
            val src = Rect(at[0], at[1], at[0] + wv.width, at[1] + srcH)
            try {
                PixelCopy.request(activity.window, src, bmp, { r ->
                    if (r == PixelCopy.SUCCESS) setThumbnail(tab, bmp)
                    then()
                }, main)
            } catch (e: IllegalArgumentException) {
                then()
            }
        } else {
            val bmp = Bitmap.createBitmap(THUMB_W, h, Bitmap.Config.RGB_565)
            runCatching {
                val k = THUMB_W.toFloat() / wv.width
                val c = Canvas(bmp)
                c.scale(k, k)
                c.translate(-wv.scrollX.toFloat(), -wv.scrollY.toFloat())
                wv.draw(c)
                setThumbnail(tab, bmp)
            }
            then()
        }
    }

    private fun setThumbnail(tab: BrowserTab, bmp: Bitmap) {
        val small = if (bmp.config == Bitmap.Config.RGB_565) bmp else bmp.copy(Bitmap.Config.RGB_565, false) ?: bmp
        tab.thumbnail = small.asImageBitmap()
        // Private tabs: in memory only.
        if (!tab.incognito && tab in tabs) BrowserStore.saveThumb(tab.key, small)
    }

    /** The saved pictures of restored tabs; files of closed tabs are deleted. */
    private fun loadThumbnails() {
        val restored = tabs.toList()
        BrowserStore.pruneThumbs(restored.mapTo(HashSet()) { it.key })
        scope.launch {
            for (t in restored) {
                val b = withContext(Dispatchers.IO) { BrowserStore.readThumb(t.key) } ?: continue
                if (t.thumbnail == null) t.thumbnail = b.asImageBitmap()
            }
        }
    }

    /** Brave's Home button: the home page, else the start page over the current one. */
    fun goHome(tab: BrowserTab) {
        val home = Settings.current.homePage.let(::normalize)
        if (home.isNotEmpty()) {
            load(tab, home)
        } else if (!tab.isBlank) {
            pausePage(tab)
            closeInline(tab)
            tab.home = true
        }
    }

    fun load(tab: BrowserTab, url: String) {
        tab.home = false
        tab.url = url
        tab.pageHost = LinkParser.hostOf(url)
        tab.pageUrl = url
        tab.detector.reset(url)
        tab.playOffer = null
        val wv = ensureWebView(tab) ?: return
        prepareCosmetics(tab, url)
        wv.loadUrl(url)
        persist()
    }

    /** Address bar input: a URL, a host, or a search. */
    fun normalize(input: String): String {
        val t = input.trim()
        if (t.isEmpty()) return ""
        if (Regex("""^(https?|about|data|file):""", RegexOption.IGNORE_CASE).containsMatchIn(t)) return t
        if (!t.contains(' ') && Regex("""^[\w-]+(\.[\w-]+)+(:\d+)?(/.*)?$""").matches(t)) return "https://$t"
        return Settings.current.searchUrl(t)
    }

    fun webViewOf(tab: BrowserTab): WebView? = if (tab.isBlank) null else ensureWebView(tab)

    private fun ensureWebView(tab: BrowserTab): WebView? {
        tab.webView?.let { return it }
        evictIfNeeded(keep = tab)
        val wv = createWebView(tab)
        tab.webView = wv
        if (tab.url.isNotEmpty()) prepareCosmetics(tab, tab.url)
        val state = tab.saved
        if (state != null && wv.restoreState(state) != null) {
            tab.saved = null
        } else if (tab.url.isNotEmpty()) {
            wv.loadUrl(tab.url)
        }
        return wv
    }

    /** At most [LIVE_MAX] WebViews: the least recently used keep only their saved state. */
    private fun evictIfNeeded(keep: BrowserTab) {
        val live = tabs.filter { it.webView != null && it !== keep }
        if (live.size < LIVE_MAX) return
        val victim = live.minByOrNull { it.lastUsed } ?: return
        Log.i(TAG, "browser: tab ${victim.id} unloaded (only $LIVE_MAX pages stay in memory)")
        victim.saved = Bundle().also { victim.webView?.saveState(it) }
        destroyWebView(victim)
    }

    private fun destroyWebView(tab: BrowserTab) {
        val wv = tab.webView ?: return
        tab.webView = null
        // Script handlers belong to the WebView.
        tab.cosmetics.clear()
        tab.autoScript = null
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.stopLoading()
        wv.destroy()
    }

    private fun persist() {
        val normal = tabs.filter { !it.incognito && !it.isBlank && it.url != "about:blank" }
        val used = normal.mapNotNullTo(HashSet()) { it.groupId }
        BrowserStore.saveTabs(
            SavedTabs(
                current = normal.indexOf(current).coerceAtLeast(0),
                tabs = normal.map { SavedTab(it.url, it.title, it.groupId, it.key) },
                groups = groups.filter { it.id in used }.map { SavedGroup(it.id, it.title, it.color) },
            ),
        )
    }

    fun cookieManager(tab: BrowserTab): CookieManager =
        if (tab.profile != null) ProfileStore.getInstance().getOrCreateProfile(tab.profile).cookieManager
        else CookieManager.getInstance()

    /** Session headers for requests made outside the WebView (probe, downloads, player). */
    fun headersFor(tab: BrowserTab, mediaUrl: String?): Headers = Headers(
        userAgent = tab.webView?.settings?.userAgentString ?: defaultUa,
        referer = tab.url.ifEmpty { null },
        cookie = (mediaUrl ?: tab.url).takeIf { it.isNotEmpty() }?.let { cookieManager(tab).getCookie(it) },
    )

    /**
     * The last private tab closed: the session's cookies and storage are
     * wiped now; its (empty) profile folder at the next start. The next
     * private session uses a new profile.
     */
    private fun endIncognito() {
        val name = incognitoProfile ?: return
        incognitoProfile = null
        runCatching {
            ProfileStore.getInstance().getProfile(name)?.let {
                it.cookieManager.removeAllCookies(null)
                it.webStorage.deleteAllData()
            }
        }.onFailure { Log.w(TAG, "browser: cannot wipe the private session: ${it.message}") }
        Log.i(TAG, "browser: private session ended")
    }

    private fun dropIncognitoProfiles() {
        runCatching {
            val store = ProfileStore.getInstance()
            for (name in store.getAllProfileNames()) {
                if (name.startsWith(INCOGNITO)) Log.i(TAG, "browser: old private profile deleted=${store.deleteProfile(name)}")
            }
        }.onFailure { Log.w(TAG, "browser: cannot delete old private profiles: ${it.message}") }
    }

    fun clearBrowsingData() {
        for (t in tabs.toList()) close(t)
        groups.clear()
        switcherOpen = false
        BrowserStore.saveTabs(SavedTabs())
        BrowserStore.pruneThumbs(emptySet())
        CookieManager.getInstance().removeAllCookies(null)
        android.webkit.WebStorage.getInstance().deleteAllData()
        WebView(activity).apply { clearCache(true); destroy() }
        BrowserStore.clearHistory()
    }

    // ------------------------------------------------------------ lifecycle

    fun onPause() {
        // The in-page player belongs to the page: it stops with it.
        if (current?.inline != null) PlayerHub.playerOrNull?.pause()
        current?.webView?.onPause()
    }

    fun onResume() = current?.webView?.onResume()

    fun destroy() {
        persist()
        for (t in tabs) closeInline(t, notify = false)
        for (t in tabs) destroyWebView(t)
        scope.cancel()
    }

    fun exitFullscreen() {
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        fullscreen = null
    }

    /** "Open in player" (button or automatic): the media the page is playing. */
    fun playRequestFor(tab: BrowserTab, ev: PlayEvent): PlayRequest? {
        val d = tab.detector.state.value
        // Encrypted streams: only the page's player (with its keys) plays them.
        if (d.drm || ev.drm) return null
        val src = ev.src
        val url = when {
            src.startsWith("http") -> src
            // blob:/MSE: the manifest the page loaded; its master playlist
            // when it was a variant (all qualities, adaptive).
            else -> d.latestManifest?.let { m -> masterOf(d.options, m) } ?: d.latestFile
        } ?: return null
        return PlayRequest(url, tab.displayTitle, tab.url, headersFor(tab, url), tab.incognito, ev.position)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(tab: BrowserTab): WebView {
        val wv = WebView(activity)
        tab.profile?.let { WebViewCompat.setProfile(wv, it) }
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = if (tab.desktop) InstagramQuery.desktopUserAgent(defaultUa) else null
            if (tab.incognito) cacheMode = WebSettings.LOAD_NO_CACHE
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        installScript(wv, tab)
        wv.webViewClient = Client(tab)
        wv.webChromeClient = Chrome(tab)
        wv.setOnScrollChangeListener { _, x, y, _, _ ->
            tab.scrollX = x
            tab.scrollY = y
        }
        wv.setOnLongClickListener { onLongPress(tab, wv) }
        wv.setFindListener { ordinal, count, _ ->
            tab.findCount = count
            tab.findMatch = if (count > 0) ordinal + 1 else 0
        }
        wv.setDownloadListener { url, ua, disposition, mime, length ->
            Log.i(TAG, "browser: download $mime $length $url ($disposition)")
            val media = mime?.startsWith("video/") == true || mime?.startsWith("audio/") == true ||
                MediaUrls.isCandidate(MediaUrls.classify(url, mime))
            if (media) {
                tab.detector.onDownload(url, mime)
                onDownloadLink(url, headersFor(tab, url).copy(userAgent = ua))
            } else {
                openExternally(Uri.parse(url))
            }
        }
        return wv
    }

    /** A long press on a link or image opens its menu (else: the page's text selection). */
    private fun onLongPress(tab: BrowserTab, wv: WebView): Boolean {
        val hit = wv.hitTestResult
        val extra = hit.extra?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> linkMenu = LinkTarget(tab, extra ?: return false, null)
            WebView.HitTestResult.IMAGE_TYPE -> linkMenu = LinkTarget(tab, null, extra ?: return false)
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                // [extra] is the image; the link's address comes from the node.
                val msg = Handler(Looper.getMainLooper()) { m ->
                    val href = m.data.getString("url")?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    if (href != null || extra != null) linkMenu = LinkTarget(tab, href, extra)
                    true
                }.obtainMessage()
                wv.requestFocusNodeHref(msg)
            }
            else -> return false
        }
        return true
    }

    private fun installScript(wv: WebView, tab: BrowserTab) {
        val onMessage: (String, ((String) -> Unit)?) -> Unit = handler@{ json, reply ->
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return@handler
            when (o.optString("t")) {
                "cls" -> if (reply != null) genericCosmetics(tab, o.optString("page"), o.optString("v"), reply)
                "rect" -> tab.inline?.takeIf { it.id == o.optString("id") }?.let {
                    val x = o.optDouble("x").toFloat()
                    val y = o.optDouble("y").toFloat()
                    val w = o.optDouble("w").toFloat()
                    val h = o.optDouble("h").toFloat()
                    val r = VideoRect(
                        x, y, w, h, o.optDouble("k", 1.0).toFloat(),
                        o.optDouble("cx", x.toDouble()).toFloat(), o.optDouble("cy", y.toDouble()).toFloat(),
                        o.optDouble("cw", w.toDouble()).toFloat(), o.optDouble("ch", h.toDouble()).toFloat(),
                    )
                    if (it.rect == null) {
                        Log.i(TAG, "browser: in-page player at ${r.x.toInt()},${r.y.toInt()} ${r.w.toInt()}x${r.h.toInt()} css px (×${r.k})" +
                            if (r.cropped) ", shown ${r.cx.toInt()},${r.cy.toInt()} ${r.cw.toInt()}x${r.ch.toInt()}" else "")
                    }
                    it.rect = r
                }
                "gone" -> if (tab.inline?.id == o.optString("id")) closeInline(tab, notify = false)
                "at" -> tab.inline?.takeIf { it.id == o.optString("id") }?.let {
                    val ms = (o.optDouble("pos", 0.0) * 1000).toLong()
                    val p = PlayerHub.playerOrNull
                    if (p != null && PlayerHub.item.value === it.item && ms - p.currentPosition > 3000) {
                        Log.i(TAG, "browser: in-page player follows the page to ${ms / 1000}s")
                        p.seekTo(ms)
                    }
                }
                else -> tab.detector.onScript(o, reply) { ev -> onPagePlay(tab, ev) }
            }
        }
        if (msgListener) {
            WebViewCompat.addWebMessageListener(wv, "dvMedia", setOf("*")) { _, message, _, _, replyProxy ->
                message.data?.let { onMessage(it) { m -> replyProxy.postMessage(m) } }
            }
        } else {
            wv.addJavascriptInterface(
                object {
                    @android.webkit.JavascriptInterface
                    fun postMessage(json: String) = main.post { onMessage(json, null) }
                },
                "dvMedia",
            )
        }
        if (docStart) {
            tab.autoScript = WebViewCompat.addDocumentStartJavaScript(wv, autoPlayerJs(Settings.current.autoPlayer), setOf("*"))
            WebViewCompat.addDocumentStartJavaScript(wv, INJECTED_JS, setOf("*"))
        }
    }

    private fun adBlockOn(tab: BrowserTab): Boolean {
        val s = Settings.current
        val host = tab.pageHost
        return s.adBlock && (host == null || host !in s.adBlockAllow)
    }

    /**
     * Registers the cosmetic filters and scriptlets of [url]'s site to run
     * at document start in its frames (as Brave injects them). Called before
     * a navigation commits; returns the script when it was missing, so a
     * page already loading can still get it.
     */
    private fun prepareCosmetics(tab: BrowserTab, url: String): String? {
        val wv = tab.webView ?: return null
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        if (!docStart || (scheme != "http" && scheme != "https")) return null
        val host = uri.host ?: return null
        val s = Settings.current
        if (!s.adBlock || LinkParser.hostOf(url) in s.adBlockAllow) return null
        val origin = if (uri.port == -1) "$scheme://$host" else "$scheme://$host:${uri.port}"
        if (tab.cosmetics.containsKey(origin)) return null
        val c = AdBlocker.cosmetic(url) ?: return null
        val js = if (c.isEmpty && !c.genericHide) null else cosmeticJs(c)
        tab.cosmetics[origin] = js?.let { WebViewCompat.addDocumentStartJavaScript(wv, it, setOf(origin)) }
        if (tab.cosmetics.size > COSMETIC_ORIGINS) {
            val eldest = tab.cosmetics.keys.first()
            tab.cosmetics.remove(eldest)?.remove()
        }
        Log.i(TAG, "adblock: $host: ${c.css.count { it == '\n' }} hidden selectors, ${c.script.length} chars of scriptlets${if (c.genericHide) ", generichide" else ""}")
        return js
    }

    private fun clearCosmetics(tab: BrowserTab) {
        for (h in tab.cosmetics.values) h?.remove()
        tab.cosmetics.clear()
    }

    /** Generic cosmetic filters for the classes/ids a frame reported. */
    private fun genericCosmetics(tab: BrowserTab, frameUrl: String, tokens: String, reply: (String) -> Unit) {
        if (!adBlockOn(tab) || frameUrl.isEmpty()) return
        scope.launch {
            val css = withContext(Dispatchers.Default) { AdBlocker.hidden(frameUrl, tokens) } ?: return@launch
            reply("css:$css")
        }
    }

    /** The "Open videos in the player" setting changed: tell live pages. */
    private fun applyAutoPlayer(on: Boolean) {
        for (tab in tabs) {
            val wv = tab.webView ?: continue
            if (docStart) {
                tab.autoScript?.remove()
                tab.autoScript = WebViewCompat.addDocumentStartJavaScript(wv, autoPlayerJs(on), setOf("*"))
            }
            wv.evaluateJavascript(autoPlayerJs(on), null)
        }
    }

    private var takeover: Job? = null

    private fun onPagePlay(tab: BrowserTab, ev: PlayEvent) {
        if (ev.drm) tab.detector.markDrm("play on ${tab.url}")
        if (ev.takeover) {
            takeOver(tab, ev)
            return
        }
        val req = playRequestFor(tab, ev) ?: return
        Log.i(TAG, "browser: page plays ${ev.src.take(80)} -> ${req.url.take(120)}")
        tab.watched = req.url
        tab.playOffer = req
        tab.offerEvent = ev
    }

    /** "Open in player": DownVid's player takes the page video's place. */
    fun playOffered(tab: BrowserTab) {
        val offered = tab.playOffer ?: return
        val ev = tab.offerEvent
        tab.playOffer = null
        tab.offerEvent = null
        // Built when the page started playing: its master playlist may have
        // been resolved since.
        val req = ev?.let { playRequestFor(tab, it) } ?: offered
        val reply = ev?.reply
        if (ev == null || reply == null || ev.id.isEmpty()) {
            pausePage(tab)
            onPlay(req)
            return
        }
        startInline(tab, ev, req)
    }

    /** Plays [req] in place of the page's video [ev] (paused by the script). */
    private fun startInline(tab: BrowserTab, ev: PlayEvent, req: PlayRequest) {
        val reply = ev.reply ?: return
        closeInline(tab)
        val item = PlayItem(
            url = req.url,
            title = req.title,
            pageUrl = req.pageUrl,
            headers = req.headers,
            streamType = when (MediaUrls.classify(req.url)) {
                MediaKind.HLS -> "hls"
                MediaKind.DASH -> "dash"
                else -> null
            },
            incognito = req.incognito,
            startSec = req.position,
            detected = tab.detector.state.value.asResult(tab.displayTitle),
        )
        tab.inline = InlineVideo(ev.id, item, reply)
        tab.watched = req.url
        // (Re)starts the script's tracking: the position comes right after.
        reply("take:${ev.id}")
        PlayerHub.play(activity, item, inPage = true)
        Log.i(TAG, "browser: in-page player for ${ev.id} -> ${req.url.take(120)}")
    }

    /** Back to the page's own player (paused where it was). */
    fun closeInline(tab: BrowserTab, notify: Boolean = true) {
        val v = tab.inline ?: return
        tab.inline = null
        if (PlayerHub.item.value === v.item) PlayerHub.release(activity)
        if (notify) runCatching { v.reply("release") }
        Log.i(TAG, "browser: in-page player closed")
    }

    /**
     * The page's player was paused as it started (auto mode): DownVid's
     * player takes over. A blob:/MSE player may still be loading its
     * manifest, so wait for it a moment; without a playable URL (or with
     * DRM) the page's video resumes.
     */
    private fun takeOver(tab: BrowserTab, ev: PlayEvent) {
        takeover?.cancel()
        takeover = scope.launch {
            val req = withTimeoutOrNull(TAKEOVER_WAIT_MS) {
                var r = playRequestFor(tab, ev)
                while (r == null) {
                    delay(100)
                    r = playRequestFor(tab, ev)
                }
                r
            }
            val usable = req != null && tab === current && !tab.detector.state.value.drm && !MediaUrls.isPreview(req.url)
            if (!usable) {
                Log.i(TAG, "browser: takeover declined (${if (req == null) "no playable URL" else "drm/preview/background"}) for ${ev.src.take(80)}")
                ev.reply?.invoke("resume")
                if (req != null) tab.playOffer = req
                return@launch
            }
            Log.i(TAG, "browser: takeover ${ev.src.take(60)} -> ${req!!.url.take(120)}")
            tab.playOffer = null
            if (ev.reply != null && ev.id.isNotEmpty()) {
                startInline(tab, ev, req)
            } else {
                // Without a channel to the frame (old WebView): the full player.
                tab.webView?.evaluateJavascript(PAUSE_JS, null)
                onPlay(req)
            }
        }
    }

    private fun openExternally(uri: Uri): Boolean = try {
        val intent = if (uri.scheme == "intent") {
            Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).apply {
                // Only to apps that declare themselves browsable; no explicit components.
                addCategory(Intent.CATEGORY_BROWSABLE)
                component = null
                selector = null
            }
        } else {
            Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        }
        activity.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: Exception) {
        Log.w(TAG, "browser: cannot open $uri: ${e.message}")
        false
    }

    private fun syncNav(tab: BrowserTab, view: WebView) {
        tab.canGoBack = view.canGoBack()
        tab.canGoForward = view.canGoForward()
        tab.blocked = tab.blockedCounter.get()
    }

    private inner class Client(private val tab: BrowserTab) : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            if (request.isForMainFrame && tab.popup) {
                // The first page of a window a site opened: ads are closed
                // (pageUrl is still the opener's page).
                tab.popup = false
                if (adBlockOn(tab) && AdBlocker.blocksPopup(url.toString(), tab.pageUrl)) {
                    Log.i(TAG, "adblock: pop-up ${url.host} closed")
                    main.post { if (tab in tabs) close(tab) }
                    return WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                }
            }
            if (!request.isForMainFrame && adBlockOn(tab)) {
                AdBlocker.intercept(request, tab.pageUrl)?.let {
                    tab.blockedCounter.incrementAndGet()
                    return it
                }
            }
            tab.detector.onNetwork(url.toString(), request.requestHeaders["Referer"])
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val scheme = request.url.scheme?.lowercase() ?: return true
            if (scheme == "http" || scheme == "https") {
                if (request.isForMainFrame) prepareCosmetics(tab, request.url.toString())
                return false
            }
            if (scheme == "about" || scheme == "data" || scheme == "blob") return false
            // intent://, market://, tel:... only when the user tapped something
            // (in a new window, the tap was in the page that opened it).
            val fresh = tab.openerId != null && !view.canGoBack() && view.url.let { it == null || it == "about:blank" }
            if (request.hasGesture() || fresh) openExternally(request.url)
            // A window opened only for that link: back to its page.
            if (fresh) main.post { if (tab in tabs) close(tab) }
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            closeInline(tab, notify = false)
            tab.url = url
            tab.pageHost = LinkParser.hostOf(url)
            tab.pageUrl = url
            // History navigations and restored tabs skip shouldOverrideUrlLoading.
            prepareCosmetics(tab, url)?.let { view.evaluateJavascript(it, null) }
            tab.detector.reset(url)
            tab.playOffer = null
            tab.blockedCounter.set(0)
            syncNav(tab, view)
        }

        override fun onPageFinished(view: WebView, url: String) {
            syncNav(tab, view)
            if (!tab.incognito) BrowserStore.retitle(url, view.title.orEmpty())
            if (tab === current) captureLater(tab)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (url != tab.url) {
                tab.url = url
                tab.pageHost = LinkParser.hostOf(url)
                tab.pageUrl = url
                tab.detector.reset(url)
            }
            syncNav(tab, view)
            if (!tab.incognito && !isReload) BrowserStore.visit(url, view.title.orEmpty())
            if (!tab.incognito) persist()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Without this the system kills the whole app when a renderer dies.
            Log.w(TAG, "browser: renderer gone in tab ${tab.id} (crashed=${detail.didCrash()})")
            if (tab.webView === view) {
                tab.saved = null
                destroyWebView(tab)
                if (current === tab) main.post { select(tab) } // reloads the page
            }
            return true
        }
    }

    private inner class Chrome(private val tab: BrowserTab) : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            tab.progress = newProgress
            if (newProgress % 25 == 0) syncNav(tab, view)
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            tab.title = title.orEmpty()
            if (!tab.incognito) {
                BrowserStore.retitle(view.url.orEmpty(), title.orEmpty())
                persist()
            }
        }

        override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
            if (icon != null && icon.width > 0) tab.favicon = icon.asImageBitmap()
        }

        /**
         * target=_blank links and window.open(): a new tab next to this one
         * (in its group) that Back closes. Its WebView must not load anything
         * before the page hands it the new window's navigation.
         */
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            // Pop-ups only from a tap (the renderer already blocks the rest).
            if (!isUserGesture) {
                Log.i(TAG, "browser: pop-up without a tap blocked on ${tab.pageHost}")
                return false
            }
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            val tab2 = newTab("", tab.incognito)
            tab2.url = "about:blank"
            tab2.openerId = tab.id
            tab2.groupId = tab.groupId
            // Until its page starts: the opener's, for the ad blocker.
            tab2.pageUrl = tab.pageUrl
            tab2.pageHost = tab.pageHost
            tab2.popup = true
            insertAfter(tab, tab2)
            evictIfNeeded(keep = tab2)
            val wv = createWebView(tab2)
            tab2.webView = wv
            tab2.lastUsed = System.nanoTime()
            transport.webView = wv
            resultMsg.sendToTarget()
            Log.i(TAG, "browser: tab ${tab2.id} opened by tab ${tab.id} (new window)")
            capture(tab) { if (tab2 in tabs) select(tab2) }
            return true
        }

        override fun onCloseWindow(window: WebView) {
            tabs.firstOrNull { it.webView === window }?.let(::close)
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            fullscreenCallback?.onCustomViewHidden()
            fullscreenCallback = callback
            fullscreen = view
        }

        override fun onHideCustomView() {
            fullscreenCallback = null
            fullscreen = null
        }

        override fun onShowFileChooser(
            webView: WebView,
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: FileChooserParams,
        ): Boolean {
            fileChooser?.first?.onReceiveValue(null)
            fileChooser = filePathCallback to fileChooserParams
            return true
        }

        /**
         * Only protected media (Widevine): DRM sites (Vimeo, streaming
         * services) play in their own player, as in Chrome. DownVid never
         * downloads or takes over such videos. Camera, microphone, MIDI: no.
         */
        override fun onPermissionRequest(request: PermissionRequest) {
            val drm = PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
            if (drm in request.resources) {
                tab.detector.markDrm("protected media for ${request.origin}")
                tab.playOffer = null
                tab.offerEvent = null
                request.grant(arrayOf(drm))
            } else {
                request.deny()
            }
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
            callback.invoke(origin, false, false)
    }

    /** Desktop / mobile site for the tab (reloads). */
    fun setDesktop(tab: BrowserTab, desktop: Boolean) {
        tab.desktop = desktop
        tab.webView?.let {
            it.settings.userAgentString = if (desktop) InstagramQuery.desktopUserAgent(defaultUa) else null
            it.reload()
        }
    }

    /** Waits a moment, then lets the page's own player go (after opening ours). */
    fun pausePage(tab: BrowserTab) {
        scope.launch {
            tab.webView?.evaluateJavascript(PAUSE_JS, null)
            delay(300)
            tab.webView?.evaluateJavascript(PAUSE_JS, null)
        }
    }

    companion object {
        private const val TAG = "DownVid"
        private const val LIVE_MAX = 6
        private const val TAKEOVER_WAIT_MS = 4000L
        private const val COSMETIC_ORIGINS = 24
        private const val INCOGNITO = "incognito"

        /** Tab pictures: the top of the page, 4:5. */
        const val THUMB_W = 320
        const val THUMB_H = 400
        private const val CAPTURE_DELAY_MS = 1200L

        /**
         * The master playlist of manifest [m]: [m] itself when it is one, the
         * master listing it, or the page's only master (a master keeps one
         * variant per height, so the one the player picked may be unlisted).
         */
        internal fun masterOf(options: List<MediaOption>, m: String): String {
            val masters = options.filter { it.isHls && it.group.isNotEmpty() && it.group != it.url }.map { it.group }.distinct()
            if (m in masters) return m
            options.firstOrNull { it.url == m }?.group?.takeIf { it.isNotEmpty() && it != m }?.let { return it }
            return masters.singleOrNull() ?: m
        }
    }
}
