package com.downvid.downvid.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.downvid.downvid.core.Candidate
import com.downvid.downvid.core.ExtractResult
import com.downvid.downvid.core.Headers
import com.downvid.downvid.core.RustCore
import com.downvid.downvid.core.Settings
import com.downvid.downvid.extract.LinkParser
import com.downvid.downvid.player.PlayItem
import com.downvid.downvid.player.PlayerHub
import com.downvid.downvid.ui.Banner
import com.downvid.downvid.ui.BrowserSheetContent
import com.downvid.downvid.ui.DownVidLogo
import com.downvid.downvid.ui.SectionTitle
import com.downvid.downvid.ui.currentActivity
import com.downvid.downvid.ui.warning
import kotlinx.coroutines.launch

/** What sheet the browser shows over the page. */
private sealed interface BrowserSheet {
    data object Media : BrowserSheet
    data object Shields : BrowserSheet
    data class Pages(val bookmarks: Boolean) : BrowserSheet
    data class Manual(val url: String, val headers: Headers?) : BrowserSheet
    data class Link(val target: LinkTarget) : BrowserSheet
}

/**
 * The browser, laid out as Brave: the address bar with the page's media
 * button (where Brave shows Playlist) and Shields, the page, the group bar
 * of a grouped tab, and the bottom toolbar (Home, Bookmarks, New tab, Tabs,
 * Menu). The tab switcher covers it all.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(model: BrowserModel, onHome: () -> Unit, onDownloads: () -> Unit = {}, onSettings: () -> Unit = {}) {
    val activity = currentActivity()
    val tab = model.current
    var sheet by remember { mutableStateOf<BrowserSheet?>(null) }
    var finding by remember { mutableStateOf(false) }

    DisposableEffect(model) {
        model.onPlay = { req -> openPlayer(activity, model, req) }
        model.onDownloadLink = { url, headers -> sheet = BrowserSheet.Manual(url, headers) }
        onDispose {
            model.onPlay = {}
            model.onDownloadLink = { _, _ -> }
        }
    }
    // Pages run only while the browser is on screen (battery).
    LifecycleResumeEffect(model) {
        model.onResume()
        onPauseOrDispose { model.onPause() }
    }
    LaunchedEffect(tab == null) { if (tab == null) model.open(Settings.current.homePage.ifEmpty { null }, inNewTab = true) }
    LaunchedEffect(tab?.id) { finding = false }
    // A long-pressed link or image: its menu.
    val longPressed = model.linkMenu
    LaunchedEffect(longPressed) {
        if (longPressed != null) {
            sheet = BrowserSheet.Link(longPressed)
            model.linkMenu = null
        }
    }

    // The in-page player's ExoPlayer (shared PlayerHub one). Something else
    // playing on it (the full player, a downloaded file) ends the in-page one.
    val playing by PlayerHub.item.collectAsStateWithLifecycle()
    val player = if (tab?.inline != null && playing === tab.inline?.item) PlayerHub.playerOrNull else null
    LaunchedEffect(playing) {
        model.tabs.forEach { t -> t.inline?.let { if (it.item !== playing) model.closeInline(t) } }
    }

    // Fullscreen page video (the page's own player).
    val full = model.fullscreen
    DisposableEffect(full) {
        val c = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (full != null) c.hide(WindowInsetsCompat.Type.systemBars()) else c.show(WindowInsetsCompat.Type.systemBars())
        onDispose { }
    }
    BackHandler(enabled = full != null) { model.exitFullscreen() }
    BackHandler(enabled = full == null && tab != null && !model.switcherOpen) {
        val wv = tab?.webView
        when {
            finding -> finding = false
            tab != null && tab.home -> tab.home = false
            wv != null && wv.canGoBack() -> wv.goBack()
            // A tab a page opened: back to that page.
            tab != null && model.backToOpener(tab) -> Unit
            else -> onHome()
        }
    }

    // <input type=file>.
    val chooser = model.fileChooser
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        model.fileChooser?.first?.onReceiveValue(android.webkit.WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        model.fileChooser = null
    }
    LaunchedEffect(chooser) {
        if (chooser != null) {
            runCatching { picker.launch(chooser.second.createIntent()) }.onFailure {
                chooser.first.onReceiveValue(null)
                model.fileChooser = null
            }
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        if (tab != null) {
            Column(Modifier.fillMaxSize()) {
                if (finding && !tab.isBlank && !tab.home) {
                    FindBar(tab, onClose = { finding = false })
                } else {
                    AddressBar(model, tab, onSheet = { sheet = it })
                }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                    if (tab.isBlank || tab.home) StartPage(model, tab) else PageView(model, tab)
                    val v = tab.inline
                    if (v != null && !v.fullscreen && player != null && !tab.home) {
                        InlinePlayer(
                            tab, v, player,
                            onDownload = { sheet = BrowserSheet.Media },
                            onFullscreen = { v.fullscreen = true },
                            onClose = { model.closeInline(tab) },
                        )
                    }
                    Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                        PlayOfferPill(model, tab, Modifier)
                        OpenedNotice(model, Modifier)
                    }
                }
                model.groupOf(tab)?.let { g -> GroupStrip(model, tab, g) }
                Toolbar(
                    model, tab,
                    onHome = onHome,
                    onSheet = { sheet = it },
                    onFind = { finding = true },
                    onDownloads = onDownloads,
                    onSettings = onSettings,
                )
            }
        }
        if (model.switcherOpen) TabSwitcher(model)
        if (full != null) {
            AndroidView(
                factory = { ctx -> FrameLayout(ctx).apply { setBackgroundColor(android.graphics.Color.BLACK) } },
                update = { box ->
                    if (box.getChildAt(0) !== full) {
                        box.removeAllViews()
                        (full.parent as? ViewGroup)?.removeView(full)
                        box.addView(full, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    }
                },
                onRelease = { it.removeAllViews() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        val v = tab?.inline
        if (v != null && v.fullscreen && player != null) {
            InlineFullscreen(v, player, onExit = { v.fullscreen = false })
        }
    }

    sheet?.let { s ->
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = s !is BrowserSheet.Pages)
        val scope = rememberCoroutineScope()
        val close: () -> Unit = { scope.launch { state.hide() }.invokeOnCompletion { sheet = null } }
        ModalBottomSheet(
            onDismissRequest = { sheet = null },
            sheetState = state,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            when (s) {
                BrowserSheet.Media -> tab?.let { MediaSheet(model, it, close) }
                BrowserSheet.Shields -> tab?.let { ShieldsSheet(it) }
                is BrowserSheet.Pages -> PagesSheet(model, s.bookmarks, close)
                is BrowserSheet.Manual -> ManualSheet(model, s, close)
                is BrowserSheet.Link -> LinkMenuContent(
                    model, s.target,
                    onCopy = { copyText(activity, it) },
                    onShare = { shareText(activity, it) },
                    onDownload = { url ->
                        // Replaces this menu once it is closed.
                        scope.launch { state.hide() }.invokeOnCompletion {
                            sheet = BrowserSheet.Manual(url, model.headersFor(s.target.tab, url))
                        }
                    },
                    close = { if (sheet is BrowserSheet.Link) close() },
                )
            }
        }
    }
}

private fun copyText(activity: Activity, text: String) {
    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("link", text))
    // Android 13+ shows its own confirmation.
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(activity, "Copied", Toast.LENGTH_SHORT).show()
}

private fun shareText(activity: Activity, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    runCatching { activity.startActivity(Intent.createChooser(send, null)) }
}

private fun streamTypeOf(url: String) = when (MediaUrls.classify(url)) {
    MediaKind.HLS -> "hls"
    MediaKind.DASH -> "dash"
    else -> null
}

private fun openPlayer(activity: Activity, model: BrowserModel, req: PlayRequest) {
    val tab = model.tabs.firstOrNull { it.url == req.pageUrl } ?: model.current
    tab?.let { model.pausePage(it); it.playOffer = null }
    PlayerHub.open(
        activity,
        PlayItem(
            url = req.url,
            title = req.title,
            pageUrl = req.pageUrl,
            headers = req.headers,
            streamType = streamTypeOf(req.url),
            incognito = req.incognito,
            startSec = req.position,
            detected = tab?.detector?.state?.value?.asResult(tab.displayTitle),
        ),
    )
}

@Composable
private fun PageView(model: BrowserModel, tab: BrowserTab) {
    AndroidView(
        factory = { ctx -> FrameLayout(ctx) },
        update = { box ->
            val wv = model.webViewOf(tab) ?: return@AndroidView
            if (box.getChildAt(0) !== wv) {
                box.removeAllViews()
                (wv.parent as? ViewGroup)?.removeView(wv)
                box.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        },
        // The WebView belongs to the tab, not to this view: keep it alive.
        onRelease = { it.removeAllViews() },
        modifier = Modifier.fillMaxSize(),
    )
}

private val PrivateBar = Color(0xFF2B2930)

/** Brave's address bar: the address, the media button (Playlist's place) and Shields. */
@Composable
private fun AddressBar(model: BrowserModel, tab: BrowserTab, onSheet: (BrowserSheet) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shown = if (tab.home) "" else tab.url
    var focused by remember { mutableStateOf(false) }
    var text by remember(tab.id) { mutableStateOf(TextFieldValue(shown)) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    val d by tab.detector.state.collectAsStateWithLifecycle()
    val settings by Settings.state.collectAsStateWithLifecycle()
    LaunchedEffect(shown, focused) { if (!focused) text = TextFieldValue(shown) }
    LaunchedEffect(tab.id) { if (tab.isBlank) runCatching { requester.requestFocus() } }
    val page = !tab.isBlank && !tab.home

    Column(
        Modifier
            .fillMaxWidth()
            .background(if (tab.incognito) PrivateBar else scheme.surfaceContainer)
            .statusBarsPadding(),
    ) {
        Row(Modifier.padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                placeholder = { Text("Search or type URL") },
                leadingIcon = {
                    Icon(
                        when {
                            tab.incognito -> Icons.Rounded.VisibilityOff
                            focused || !page -> Icons.Rounded.Search
                            tab.url.startsWith("https://") -> Icons.Rounded.Lock
                            else -> Icons.Rounded.Public
                        },
                        null,
                        Modifier.size(18.dp),
                    )
                },
                trailingIcon = {
                    when {
                        focused && text.text.isNotEmpty() -> IconButton(onClick = { text = TextFieldValue("") }) { Icon(Icons.Rounded.Close, "Clear") }
                        !focused && page -> MediaButton(d, onClick = { onSheet(BrowserSheet.Media) })
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = {
                    val url = model.normalize(text.text)
                    if (url.isNotEmpty()) model.load(tab, url)
                    keyboard?.hide()
                    focus.clearFocus()
                }),
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = scheme.surfaceContainerHighest,
                    unfocusedContainerColor = scheme.surfaceContainerHighest,
                ),
                textStyle = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .focusRequester(requester)
                    .onFocusChanged {
                        if (it.isFocused && !focused) text = TextFieldValue(shown, TextRange(0, shown.length))
                        focused = it.isFocused
                    },
            )
            if (!focused) ShieldsButton(tab, on = settings.adBlock && LinkParser.hostOf(tab.url) !in settings.adBlockAllow, enabled = page) {
                onSheet(BrowserSheet.Shields)
            }
        }
        if (tab.progress in 1..99 && page) {
            LinearProgressIndicator(progress = { tab.progress / 100f }, modifier = Modifier.fillMaxWidth().height(2.dp))
        } else {
            Spacer(Modifier.height(2.dp))
        }
    }
}

/** Shields: the ad blocker for this site, with what it blocked on the page. */
@Composable
private fun ShieldsButton(tab: BrowserTab, on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = "Shields" }) {
        BadgedBox(badge = {
            if (on && enabled && tab.blocked > 0) {
                Badge(containerColor = scheme.tertiary) { Text(if (tab.blocked > 99) "99+" else "${tab.blocked}") }
            }
        }) {
            Icon(
                Icons.Rounded.Shield,
                null,
                tint = if (on && enabled) scheme.primary else scheme.outline,
            )
        }
    }
}

/** Find in page, in place of the address bar (as Brave). */
@Composable
private fun FindBar(tab: BrowserTab, onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var query by remember(tab.id) { mutableStateOf("") }
    val requester = remember { FocusRequester() }
    val wv = tab.webView
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    LaunchedEffect(query, wv) {
        tab.findMatch = 0
        tab.findCount = 0
        if (query.isEmpty()) wv?.clearMatches() else wv?.findAllAsync(query)
    }
    DisposableEffect(wv) { onDispose { wv?.clearMatches() } }
    Column(Modifier.fillMaxWidth().background(if (tab.incognito) PrivateBar else scheme.surfaceContainer).statusBarsPadding()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text("Find in page") },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        Text(
                            "${tab.findMatch}/${tab.findCount}",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSearch = { wv?.findNext(true) }),
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = scheme.surfaceContainerHighest,
                    unfocusedContainerColor = scheme.surfaceContainerHighest,
                ),
                textStyle = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).focusRequester(requester),
            )
            IconButton(onClick = { wv?.findNext(false) }, enabled = tab.findCount > 0) { Icon(Icons.Rounded.KeyboardArrowUp, "Previous match") }
            IconButton(onClick = { wv?.findNext(true) }, enabled = tab.findCount > 0) { Icon(Icons.Rounded.KeyboardArrowDown, "Next match") }
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close find") }
        }
        Spacer(Modifier.height(2.dp))
    }
}

/** Brave's bottom toolbar: Home, Bookmarks, New tab, Tabs and the menu. */
@Composable
private fun Toolbar(
    model: BrowserModel,
    tab: BrowserTab,
    onHome: () -> Unit,
    onSheet: (BrowserSheet) -> Unit,
    onFind: () -> Unit,
    onDownloads: () -> Unit,
    onSettings: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val count = model.tabs.count { it.incognito == tab.incognito }

    Surface(color = if (tab.incognito) PrivateBar else scheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding().height(56.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { model.goHome(tab) }) { Icon(Icons.Rounded.Home, "Home") }
            IconButton(onClick = { onSheet(BrowserSheet.Pages(bookmarks = true)) }) { Icon(Icons.Rounded.BookmarkBorder, "Bookmarks") }
            IconButton(onClick = { model.open(Settings.current.homePage.ifEmpty { null }, incognito = tab.incognito, inNewTab = true) }) {
                Icon(Icons.Rounded.AddCircleOutline, if (tab.incognito) "New private tab" else "New tab", Modifier.size(28.dp))
            }
            IconButton(onClick = { model.showSwitcher() }, modifier = Modifier.semantics { contentDescription = "Tabs ($count)" }) {
                TabCountIcon(count, LocalContentColor.current)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Menu") }
                BrowserMenu(
                    model, tab, expanded = menu,
                    dismiss = { menu = false },
                    onHome = onHome, onSheet = onSheet, onFind = onFind, onDownloads = onDownloads, onSettings = onSettings,
                )
            }
        }
    }
}

/** Brave's menu: a row of page actions, then the browser's items. */
@Composable
private fun BrowserMenu(
    model: BrowserModel,
    tab: BrowserTab,
    expanded: Boolean,
    dismiss: () -> Unit,
    onHome: () -> Unit,
    onSheet: (BrowserSheet) -> Unit,
    onFind: () -> Unit,
    onDownloads: () -> Unit,
    onSettings: () -> Unit,
) {
    val activity = currentActivity()
    val bookmarks by BrowserStore.bookmarks.collectAsStateWithLifecycle()
    val page = !tab.isBlank && !tab.home
    val bookmarked = page && bookmarks.any { it.url == tab.url }
    fun act(f: () -> Unit) {
        dismiss()
        f()
    }
    DropdownMenu(expanded = expanded, onDismissRequest = dismiss, modifier = Modifier.widthIn(min = 248.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            IconButton(onClick = { act { tab.webView?.goForward() } }, enabled = tab.canGoForward && page) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Forward")
            }
            IconButton(onClick = { act { BrowserStore.toggleBookmark(tab.url, tab.title) } }, enabled = page) {
                Icon(if (bookmarked) Icons.Rounded.Star else Icons.Rounded.StarBorder, if (bookmarked) "Remove bookmark" else "Bookmark")
            }
            IconButton(onClick = { act { onSheet(BrowserSheet.Media) } }, enabled = page) { Icon(Icons.Rounded.Download, "Download from this page") }
            IconButton(onClick = { act { tab.webView?.let { if (tab.progress < 100) it.stopLoading() else it.reload() } } }, enabled = page) {
                Icon(if (tab.progress < 100 && page) Icons.Rounded.Close else Icons.Rounded.Refresh, if (tab.progress < 100) "Stop" else "Reload")
            }
        }
        HorizontalDivider()
        MenuItem(Icons.Rounded.Add, "New tab") { act { model.open(Settings.current.homePage.ifEmpty { null }, incognito = false, inNewTab = true) } }
        if (model.incognitoSupported) {
            MenuItem(Icons.Rounded.VisibilityOff, "New private tab") { act { model.open(null, incognito = true, inNewTab = true) } }
        }
        HorizontalDivider()
        MenuItem(Icons.Rounded.Bookmark, "Bookmarks") { act { onSheet(BrowserSheet.Pages(bookmarks = true)) } }
        MenuItem(Icons.Rounded.History, "History") { act { onSheet(BrowserSheet.Pages(bookmarks = false)) } }
        MenuItem(Icons.Rounded.DownloadForOffline, "Downloads") { act(onDownloads) }
        if (page) {
            HorizontalDivider()
            MenuItem(Icons.Rounded.Search, "Find in page") { act(onFind) }
            MenuItem(Icons.Rounded.Share, "Share…") { act { shareText(activity, tab.url) } }
            DropdownMenuItem(
                text = { Text("Desktop site") },
                leadingIcon = { Icon(Icons.Rounded.DesktopWindows, null) },
                trailingIcon = { Checkbox(checked = tab.desktop, onCheckedChange = null) },
                onClick = { act { model.setDesktop(tab, !tab.desktop) } },
            )
            MenuItem(Icons.Rounded.Shield, "Shields") { act { onSheet(BrowserSheet.Shields) } }
        }
        MenuItem(Icons.Rounded.Link, "Download link…") { act { onSheet(BrowserSheet.Manual("", null)) } }
        HorizontalDivider()
        MenuItem(Icons.Rounded.Settings, "Settings") { act(onSettings) }
        MenuItem(Icons.Rounded.Home, "DownVid home") { act(onHome) }
    }
}

@Composable
private fun MenuItem(icon: ImageVector, text: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, null) }, onClick = onClick)
}

/** Brave's Shields panel for the page's site. */
@Composable
private fun ShieldsSheet(tab: BrowserTab) {
    val scheme = MaterialTheme.colorScheme
    val settings by Settings.state.collectAsStateWithLifecycle()
    val host = LinkParser.hostOf(tab.url)
    val on = settings.adBlock && host != null && host !in settings.adBlockAllow
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TabIcon(tab, 18.dp)
            Spacer(Modifier.width(8.dp))
            Text(host ?: tab.url, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier.size(88.dp).clip(CircleShape).background((if (on) scheme.primary else scheme.outline).copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Shield, null, Modifier.size(52.dp), tint = if (on) scheme.primary else scheme.outline)
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (on) "Shields are UP" else "Shields are DOWN", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    if (on) "Ads and trackers are blocked on this site" else "This site is not protected",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = on,
                enabled = settings.adBlock && host != null,
                onCheckedChange = { up ->
                    if (host != null) {
                        Settings.update { s -> s.copy(adBlockAllow = if (up) s.adBlockAllow - host else s.adBlockAllow + host) }
                        tab.webView?.reload()
                    }
                },
            )
        }
        Spacer(Modifier.height(20.dp))
        Surface(shape = RoundedCornerShape(16.dp), color = scheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (on) "${tab.blocked}" else "–",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (on) scheme.primary else scheme.outline,
                )
                Spacer(Modifier.width(16.dp))
                Text("Ads, trackers and pop-ups blocked on this page", style = MaterialTheme.typography.bodyMedium)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            if (!settings.adBlock) "The ad blocker is off in Settings."
            else "If a site doesn't work right, turn Shields down for it.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** "▶ N": videos found on the page. */
@Composable
private fun MediaButton(d: DetectedMedia, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val n = d.count
    IconButton(onClick = onClick) {
        BadgedBox(badge = {
            when {
                n > 0 -> Badge(containerColor = scheme.primary) { Text("$n") }
                d.pending > 0 -> Badge(containerColor = scheme.outline) { Text("…") }
            }
        }) {
            Icon(
                if (d.drm && n == 0) Icons.Rounded.Lock else Icons.Rounded.Download,
                "Videos on this page",
                tint = if (n > 0) scheme.primary else LocalContentColor.current,
            )
        }
    }
}

@Composable
private fun PlayOfferPill(model: BrowserModel, tab: BrowserTab, modifier: Modifier) {
    val offer = tab.playOffer
    AnimatedVisibility(
        visible = offer != null,
        enter = slideInVertically { it },
        exit = slideOutVertically { it },
        modifier = modifier.padding(bottom = 16.dp),
    ) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primary, shadowElevation = 6.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, end = 4.dp)) {
                TextButton(onClick = { if (offer != null) model.playOffered(tab) }) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(6.dp))
                    Text("Play in DownVid", color = MaterialTheme.colorScheme.onPrimary)
                }
                IconButton(onClick = { tab.playOffer = null }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Close, "Dismiss", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun StartPage(model: BrowserModel, tab: BrowserTab) {
    val bookmarks by BrowserStore.bookmarks.collectAsStateWithLifecycle()
    val history by BrowserStore.history.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                DownVidLogo(56.dp)
                Spacer(Modifier.height(12.dp))
                Text(if (tab.incognito) "Private tab" else "Browse and download", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (tab.incognito) "History, cookies and site data of private tabs are deleted when you close the last one."
                    else "Open a page with a video: the download button in the address bar counts what it finds.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 4.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
        if (bookmarks.isNotEmpty()) {
            item { SectionTitle("Bookmarks") }
            items(bookmarks.take(8), key = { "b" + it.url }) { e -> PageRow(e, onClick = { model.load(tab, e.url) }) }
        }
        if (!tab.incognito && history.isNotEmpty()) {
            item { SectionTitle("Recent") }
            items(history.take(8), key = { "h" + it.url }) { e -> PageRow(e, onClick = { model.load(tab, e.url) }) }
        }
    }
}

@Composable
private fun PageRow(e: PageEntry, onClick: () -> Unit, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Public, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(e.title.ifBlank { e.url }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                LinkParser.hostOf(e.url) ?: e.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing?.invoke()
    }
}

@Composable
private fun MediaSheet(model: BrowserModel, tab: BrowserTab, close: () -> Unit) {
    val activity = currentActivity()
    val d by tab.detector.state.collectAsStateWithLifecycle()
    // The sheet's extraction starts from what was detected when it opened;
    // reopen it to include later finds.
    val detected = remember(tab.id) { d.asResult(tab.displayTitle) }
    Column {
        if (d.drm && d.count == 0) {
            Box(Modifier.padding(horizontal = 20.dp)) {
                Banner(Icons.Rounded.Lock, MaterialTheme.colorScheme.warning, "This site protects its videos (DRM): they cannot be downloaded.")
            }
            Spacer(Modifier.height(8.dp))
        }
        if (tab.isBlank) {
            Text("Open a page first.", modifier = Modifier.padding(24.dp))
            return
        }
        BrowserSheetContent(
            pageUrl = tab.url,
            detected = detected,
            headers = model.headersFor(tab, null),
            focus = remember(tab.id) { tab.inline?.item?.url ?: tab.playOffer?.url ?: tab.watched },
            onPlay = { o, x ->
                close()
                model.pausePage(tab)
                PlayerHub.open(
                    activity,
                    PlayItem(
                        url = o.url,
                        title = x.state.value.title ?: tab.displayTitle,
                        pageUrl = tab.url,
                        headers = x.headersFor(o),
                        audioUrl = o.audioUrl?.takeIf { o.kind == "merge" },
                        streamType = if (o.isHls) "hls" else streamTypeOf(o.url),
                        incognito = tab.incognito,
                        detected = detected,
                    ),
                )
            },
            onClose = close,
        )
    }
}

@Composable
private fun PagesSheet(model: BrowserModel, bookmarks: Boolean, close: () -> Unit) {
    val list by (if (bookmarks) BrowserStore.bookmarks else BrowserStore.history).collectAsStateWithLifecycle()
    Column(Modifier.padding(bottom = 16.dp)) {
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (bookmarks) "Bookmarks" else "History", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (!bookmarks && list.isNotEmpty()) TextButton(onClick = BrowserStore::clearHistory) { Text("Clear") }
        }
        if (list.isEmpty()) {
            Text(
                if (bookmarks) "No bookmarks yet." else "No history.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(20.dp),
            )
        }
        LazyColumn(Modifier.heightIn(max = 560.dp)) {
            items(list, key = { it.url + it.time }) { e ->
                PageRow(
                    e,
                    onClick = {
                        model.current?.let { model.load(it, e.url) } ?: model.open(e.url)
                        close()
                    },
                    trailing = {
                        IconButton(onClick = {
                            if (bookmarks) BrowserStore.toggleBookmark(e.url, e.title) else BrowserStore.removeHistory(e)
                        }) { Icon(Icons.Rounded.Close, "Remove") }
                    },
                )
            }
        }
    }
}

/** "Download link…": a media URL with optional Referer / User-Agent / Cookie. */
@Composable
private fun ManualSheet(model: BrowserModel, s: BrowserSheet.Manual, close: () -> Unit) {
    val tab = model.current
    val base = s.headers ?: tab?.let { model.headersFor(it, null) } ?: Headers()
    var url by remember { mutableStateOf(s.url) }
    var referer by remember { mutableStateOf(base.referer.orEmpty()) }
    var ua by remember { mutableStateOf(base.userAgent.orEmpty()) }
    var cookie by remember { mutableStateOf(s.headers?.cookie ?: tab?.takeIf { url.isNotEmpty() }?.let { model.cookieManager(it).getCookie(url) }.orEmpty()) }
    var result by remember { mutableStateOf<ExtractResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val headers = Headers(userAgent = ua.ifBlank { null }, referer = referer.ifBlank { null }, cookie = cookie.ifBlank { null })
    val activity = currentActivity()

    val r = result
    if (r != null) {
        BrowserSheetContent(
            pageUrl = referer.ifBlank { url },
            detected = r,
            headers = headers,
            onPlay = { o, x ->
                close()
                PlayerHub.open(
                    activity,
                    PlayItem(
                        url = o.url, title = x.state.value.title, pageUrl = referer.ifBlank { url }, headers = x.headersFor(o),
                        audioUrl = o.audioUrl?.takeIf { o.kind == "merge" }, streamType = if (o.isHls) "hls" else streamTypeOf(o.url),
                        incognito = tab?.incognito == true, detected = r,
                    ),
                )
            },
            onClose = close,
        )
        return
    }
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Download link", style = MaterialTheme.typography.titleLarge)
        Text(
            "A video or stream address (.mp4, .m3u8…). Headers are filled in from the current page; some sites require them.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(url, { url = it }, label = { Text("Link") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(referer, { referer = it }, label = { Text("Referer") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(ua, { ua = it }, label = { Text("User-Agent") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(cookie, { cookie = it }, label = { Text("Cookie") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Button(
            enabled = url.startsWith("http") && !busy,
            onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        val probe = RustCore.probe(
                            referer.ifBlank { url },
                            listOf(Candidate(url.trim(), "direct", referer = referer.ifBlank { null }, cookie = cookie.ifBlank { null })),
                            headers,
                            skipPage = true,
                        )
                        if (probe.options.isEmpty()) error = probe.skipped.firstOrNull()?.reason ?: "No video at this address"
                        else result = probe.copy(pageUrl = referer.ifBlank { url })
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: "Cannot open this link"
                    } finally {
                        busy = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            else {
                Icon(Icons.Rounded.Download, null)
                Spacer(Modifier.width(8.dp))
                Text("Find video")
            }
        }
    }
}
