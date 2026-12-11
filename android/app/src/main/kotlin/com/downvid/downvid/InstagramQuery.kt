package com.downvid.downvid

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.RenderProcessGoneDetail
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Fetches a public Instagram post the way instagram.com does for visitors
 * who are not logged in: opens the site in a hidden WebView (a real Chrome),
 * reads the page's session token and runs the site's own post query
 * (/api/graphql). Only public content is returned; the response is parsed by
 * the core (dvcore's instagram module). Media files are then downloaded by the core
 * from Instagram's CDN, which needs no session.
 *
 * Mode "threads" opens a Threads post page instead and returns the post data
 * the page embeds (same media schema, parsed by the instagram module too).
 * Mode "storypage" opens a story page with the user's session and returns
 * every story the page embeds (the user picks which to save). The page only
 * asks "View as …?": nothing is marked as seen.
 */
class InstagramQuery(private val activity: Activity) {
    private val main = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var done = false
    private lateinit var callback: (Result<String>) -> Unit

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    fun run(query: JSONObject, onResult: (Result<String>) -> Unit) {
        callback = onResult
        val t0 = System.currentTimeMillis()
        val wv = WebView(activity)
        webView = wv
        wv.alpha = 0f
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        // Instagram serves desktop browsers more renditions (VP9 up to
        // 1440p) than mobile ones (H.264 720p): present the WebView as the
        // desktop build of the same Chrome version.
        // Story pages: the mobile site (the one the built-in browser shows,
        // which embeds the stories).
        if (query.optString("mode") != "storypage") {
            wv.settings.userAgentString = desktopUserAgent(WebSettings.getDefaultUserAgent(activity))
        }
        wv.addJavascriptInterface(Bridge(t0), "DVBridge")
        var started = false
        wv.webViewClient = object : WebViewClient() {
            // Without this the system kills the whole app when the renderer dies.
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "instagram: WebView renderer gone (crashed=${detail.didCrash()})")
                main.post { finish(Result.failure(IllegalStateException("Instagram WebView crashed"))) }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (started || done) return
                started = true
                val mode = query.optString("mode", "public")
                Log.i(TAG, "instagram: page ready in ${System.currentTimeMillis() - t0}ms, $mode query ${query.optString("shortcode").ifEmpty { query.optString("storyPk") }}")
                view.evaluateJavascript(
                    when (mode) {
                        "public" -> script(query)
                        "threads" -> threadsScript(query)
                        "storypage" -> storyPageScript()
                        else -> loggedInScript(query)
                    },
                    null,
                )
            }
        }
        activity.findViewById<ViewGroup>(android.R.id.content)
            .addView(wv, 0, ViewGroup.LayoutParams(1, 1))
        main.postDelayed({ finish(Result.failure(IllegalStateException("timed out querying Instagram"))) }, TIMEOUT_MS)
        val mode = query.optString("mode", "public")
        if ((mode == "threads" || mode == "storypage") && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(
                wv, MEDIA_HOOK,
                setOf("https://www.threads.com", "https://www.threads.net", "https://www.instagram.com"),
            )
        }
        // "public": the post page itself (session token + current id of the
        // post query, which Instagram rotates). "media"/"story" (logged in):
        // any instagram.com page, for the origin and the csrftoken cookie.
        // "threads": the Threads post page. "storypage": the story page.
        wv.loadUrl(
            if (mode == "public" || mode == "threads" || mode == "storypage") query.optString("referer").ifEmpty { "https://www.instagram.com/" }
            else "https://www.instagram.com/",
        )
    }

    private inner class Bridge(private val t0: Long) {
        @JavascriptInterface
        fun result(status: Int, body: String) {
            Log.i(TAG, "instagram: HTTP $status, ${body.length} chars in ${System.currentTimeMillis() - t0}ms")
            main.post { finish(Result.success(body)) }
        }

        @JavascriptInterface
        fun log(message: String) = Log.i(TAG, "instagram: $message")

        @JavascriptInterface
        fun error(message: String) {
            Log.w(TAG, "instagram: query failed: $message")
            main.post { finish(Result.failure(IllegalStateException(message))) }
        }
    }

    private fun finish(r: Result<String>) {
        if (done) return
        done = true
        main.removeCallbacksAndMessages(null)
        webView?.let {
            it.stopLoading()
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        webView = null
        callback(r)
    }

    /** The site's own request: session token from the page, csrftoken cookie. */
    private fun script(q: JSONObject) = """
        (async function () {
          const Q = $q;
          try {
            const html = document.documentElement.innerHTML;
            let lsd = (html.match(/"LSD",\[\],\{"token":"([^"]+)"/) || [])[1];
            if (!lsd) {
              const e = document.getElementById('__eqmc');
              if (e) { try { lsd = JSON.parse(e.textContent).l; } catch (_) {} }
            }
            const csrf = (document.cookie.match(/(?:^|; )csrftoken=([^;]+)/) || [])[1] || '';
            // Current query id, as preloaded by the page; the core's value is the fallback.
            const qid = (html.match(new RegExp('"queryID":"(\\d+)","variables":\\{[^}]*\\},"queryName":"' + Q.friendlyName + '"')) || [])[1];
            const docId = qid || Q.docId;
            const body = new URLSearchParams({
              lsd: lsd || '', fb_api_caller_class: 'RelayModern',
              fb_api_req_friendly_name: Q.friendlyName, server_timestamps: 'true',
              variables: Q.variables, doc_id: docId,
            });
            const r = await fetch('/api/graphql', {
              method: 'POST', credentials: 'include', referrer: Q.referer, body: body,
              headers: {
                'Content-Type': 'application/x-www-form-urlencoded',
                'X-IG-App-ID': Q.appId, 'X-FB-LSD': lsd || '', 'X-ASBD-ID': '129477',
                'X-FB-Friendly-Name': Q.friendlyName, 'X-Requested-With': 'XMLHttpRequest',
                'X-CSRFToken': csrf,
              },
            });
            DVBridge.log('doc_id=' + docId + (qid ? ' (from page)' : ' (default)'));
            DVBridge.result(r.status, await r.text());
          } catch (e) {
            DVBridge.error(String(e));
          }
        })();
    """.trimIndent()

    /**
     * Logged-in requests (the user's own session): media info for a post,
     * the user's current stories (the core picks the shared one, or lists them
     * all) or a highlight.
     */
    private fun loggedInScript(q: JSONObject) = """
        (async function () {
          const Q = $q;
          try {
            const csrf = (document.cookie.match(/(?:^|; )csrftoken=([^;]+)/) || [])[1] || '';
            const headers = {
              'X-IG-App-ID': Q.appId, 'X-ASBD-ID': '129477', 'X-CSRFToken': csrf,
              'X-Requested-With': 'XMLHttpRequest',
            };
            let r;
            if (Q.mode === 'story') {
              // Every story of a user, or a highlight: the stories API (which
              // the website stopped serving in 2026; one story goes through
              // the media info below).
              let reel = Q.reelId;
              if (!reel) {
                const pr = await fetch('/api/v1/users/web_profile_info/?username=' + encodeURIComponent(Q.username),
                                       { credentials: 'include', headers: headers });
                try { reel = JSON.parse(await pr.text()).data.user.id; } catch (_) {}
              }
              if (!reel) {
                // The profile page names the user's id.
                const html = await (await fetch('/' + encodeURIComponent(Q.username) + '/', { credentials: 'include' })).text();
                reel = (html.match(/"profilePage_(\d+)"/) || html.match(/"profile_id":"(\d+)"/) || [])[1];
              }
              if (!reel) { DVBridge.result(404, '{"status":"fail","message":"user not found"}'); return; }
              r = await fetch('/api/v1/feed/reels_media/?reel_ids=' + encodeURIComponent(reel), { credentials: 'include', headers: headers });
              if (r.status >= 500) { DVBridge.result(r.status, '{"status":"fail","message":"story_list_unavailable"}'); return; }
            } else {
              r = await fetch('/api/v1/media/' + Q.mediaId + '/info/', { credentials: 'include', headers: headers });
            }
            const t = await r.text();
            // A redirect to the login page means the session expired.
            DVBridge.result(r.status, t.startsWith('{') ? t : '{"status":"fail","message":"login_required"}');
          } catch (e) {
            DVBridge.error(String(e));
          }
        })();
    """.trimIndent()

    /**
     * Story page: the stories it embeds (server-rendered, or fetched after
     * loading and kept by [MEDIA_HOOK]), sent as {"reels_media": [...]}.
     */
    private fun storyPageScript() = """
        (async function () {
          try {
            if (/^\/(accounts\/login|challenge)/.test(location.pathname)) {
              DVBridge.result(200, '{"status":"fail","message":"login_required"}');
              return;
            }
            const KEY = 'xdt_api__v1__feed__reels_media';
            const find = () => {
              const texts = Array.from(document.querySelectorAll('script[type="application/json"]'))
                .map(s => s.textContent).concat(window.__dvData || []);
              for (const t of texts) {
                if (t.indexOf(KEY) < 0) continue;
                let j;
                try { j = JSON.parse(t.replace(/^for \(;;\);/, '')); } catch (_) { continue; }
                let found = null;
                const walk = o => {
                  if (found || !o || typeof o !== 'object') return;
                  for (const k in o) {
                    const v = o[k];
                    if (k.indexOf(KEY) === 0 && v && typeof v === 'object') {
                      // A list, or a connection (highlights).
                      const reels = v.reels_media || (v.edges || []).map(e => e && e.node).filter(Boolean);
                      if (reels.some(r => r && r.items && r.items.length)) { found = reels; return; }
                    }
                    walk(v);
                  }
                };
                walk(j);
                if (found) return found;
              }
              return null;
            };
            let reels = find();
            for (let i = 0; i < 30 && !reels; i++) {
              await new Promise(r => setTimeout(r, 300));
              reels = find();
            }
            if (!reels) {
              DVBridge.result(404, '{"status":"fail","message":"no stories in the page"}');
              return;
            }
            DVBridge.log('story page: ' + reels.map(r => (r.items || []).length).join('+') + ' stories');
            DVBridge.result(200, JSON.stringify({ reels_media: reels, status: 'ok' }));
          } catch (e) {
            DVBridge.error(String(e));
          }
        })();
    """.trimIndent()

    /**
     * Threads: the post page embeds its data in <script type="application/json">
     * tags, or fetches it after loading (kept by [MEDIA_HOOK]). Sends
     * {url, scripts} with the data that mentions the post; without any,
     * {url, html} with the page as served. The URL gives the core the post code of
     * share links (redirected to the post).
     */
    private fun threadsScript(q: JSONObject) = """
        (async function () {
          const Q = $q;
          try {
            const code = Q.shortcode || (location.pathname.match(/\/post\/([A-Za-z0-9_-]+)/) || [])[1] || '';
            // Data that mentions the post and carries media (the page also
            // references the code in data without the post itself).
            const pick = () => Array.from(document.querySelectorAll('script[type="application/json"]'))
              .map(s => s.textContent).concat(window.__dvData || [])
              .filter(t => code && t.indexOf('"' + code + '"') >= 0 && t.indexOf('image_versions2') >= 0);
            let found = pick();
            for (let i = 0; i < 40 && !found.length; i++) {
              await new Promise(r => setTimeout(r, 300));
              found = pick();
            }
            DVBridge.log('threads: ' + (window.__dvData || []).length + ' fetched responses with media');
            if (found.length) {
              DVBridge.log('threads: ' + found.length + ' data scripts for ' + code);
              DVBridge.result(200, JSON.stringify({ url: location.href, scripts: found }));
              return;
            }
            const r = await fetch(location.href, { credentials: 'include' });
            DVBridge.log('threads: no data in the page for "' + code + '", fetched it again');
            DVBridge.result(r.status, JSON.stringify({ url: r.url || location.href, html: await r.text() }));
          } catch (e) {
            DVBridge.error(String(e));
          }
        })();
    """.trimIndent()

    companion object {
        private const val TAG = "DownVid"
        private const val TIMEOUT_MS = 25_000L

        /** Keeps the responses of the page's own requests that carry media. */
        private val MEDIA_HOOK = """
            (function () {
              if (window.__dvData) return;
              window.__dvData = [];
              const keep = t => {
                if (typeof t === 'string' && (t.indexOf('image_versions2') >= 0 || t.indexOf('video_versions') >= 0)) window.__dvData.push(t);
              };
              const f = window.fetch;
              window.fetch = function () {
                return f.apply(this, arguments).then(r => {
                  try { r.clone().text().then(keep, () => {}); } catch (_) {}
                  return r;
                });
              };
              const send = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.send = function () {
                this.addEventListener('load', function () {
                  try { if (this.responseType === '' || this.responseType === 'text') keep(this.responseText); } catch (_) {}
                });
                return send.apply(this, arguments);
              };
            })();
        """.trimIndent()

        fun desktopUserAgent(mobile: String): String {
            val chrome = Regex("""Chrome/([\d.]+)""").find(mobile)?.groupValues?.get(1) ?: "140.0.0.0"
            return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome Safari/537.36"
        }
    }
}
