package com.ahnafatef10.streamsniffer.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.ahnafatef10.streamsniffer.core.AdHost
import com.ahnafatef10.streamsniffer.core.Found
import com.ahnafatef10.streamsniffer.core.LinkKind
import com.ahnafatef10.streamsniffer.core.Links
import com.ahnafatef10.streamsniffer.core.Manifest
import com.ahnafatef10.streamsniffer.core.VideoList
import com.ahnafatef10.streamsniffer.engine.Adblock
import com.ahnafatef10.streamsniffer.engine.CookieStore
import com.ahnafatef10.streamsniffer.engine.Engine
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URL
import java.util.concurrent.Executors

/**
 * A file that a web page offers to save (a Download button, a file link), with everything needed to ask
 * the site for it again: the browser name tag the page saw, the page it came from, and the site address.
 */
class FileOffer(
    val url: String,
    val fileName: String,
    /** The size the site announced; 0 or less = not told. */
    val length: Long,
    val mime: String?,
    val contentDisposition: String?,
    val userAgent: String?,
    /** The page the file was offered on (sent to the site as "Referer"). */
    val page: String,
    val origin: String?
)

/**
 * One browsing session. With sniffing on (Search) it lists the videos the page loads.
 */
class Browser(
    private val activity: Activity,
    val sniffing: Boolean,
    /** True = show web pages the way a computer would see them ("Desktop site"). */
    private var desktop: Boolean,
    private val onAddress: (String) -> Unit,
    /** Called (a moment after a page settles) with its address and title, for the History list. */
    private val onVisit: (String, String?) -> Unit,
    private val downloadPage: () -> Unit,
    private val downloadItem: (PanelItem) -> Unit,
    /** Called when a page serves a file to save, like any browser's download. */
    private val downloadFile: (FileOffer) -> Unit
) {
    private class Page(var title: String? = null, var image: String? = null)

    private val main = Handler(Looper.getMainLooper())
    private val probes = Executors.newFixedThreadPool(2)
    private val saver = Executors.newSingleThreadExecutor { r -> Thread(r, "login-saver").apply { isDaemon = true } }
    private val videos = VideoList()
    /** What each page reported (title, picture), by address. Only the 200 most recent pages are kept. */
    private val pages: MutableMap<String, Page> = object : LinkedHashMap<String, Page>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Page>?): Boolean = size > 200
    }
    private val posters = HashMap<String, String>()
    private val lengths = HashMap<String, Double>()
    private var probed = 0
    private var generation = 0
    private var panel: VideoPanel? = null
    private var panelState = PanelState.LOW
    private var alive = true
    private var visitTask: Runnable? = null
    /** Addresses that were saved as files: they never show up in the video list. */
    private val taken = HashSet<String>()
    private var lastOffer: String? = null
    private var lastOfferTime = 0L

    // --- Full screen video and the file picker (see the chrome client in createWeb) ---
    /** The black layer holding a video that is playing full screen, or null. */
    private var fullView: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    /** What the system bars looked like before full screen, to put them back afterwards. */
    private var barsBefore = 0
    /** The page that is waiting for the file picker (a file input), or null. */
    private var uploadCallback: ValueCallback<Array<Uri>>? = null

    // --- Page hooks (see Hooks.kt). createWeb() sets them while the WebView is being built (see the init block below). ---
    /** True once the report channel is registered, so pages can talk to the app. */
    private var hooksReady = false
    /** True = the script is added at document start in every frame. False = it is injected in onPageStarted (main page only). */
    private var hooksAtStart = false
    /** Headers pages set, by exact address, until the video list has that address (at most 100, per page). */
    private val headerHints = LinkedHashMap<String, Map<String, String>>()
    /** How many more reports this page may make; the rest are ignored. */
    private var hookBudget = Hooks.PAGE_BUDGET
    /** Codecs the page gave to MediaSource on this page (it plays through MSE / blob:). */
    private val mseCodecs = LinkedHashSet<String>()
    private var drmAsked = false

    /** The browser name tag the phone sends by default. Used while [web] is being built. */
    private val mobileAgent: String by lazy { WebSettings.getDefaultUserAgent(activity) }

    @Volatile var address = ""
        private set

    val web: WebView
    private var container: FrameLayout? = null
    private var bar: android.view.View? = null
    /** The thin line at the top of the page that fills while it loads. */
    private var loadLine: View? = null
    /** How far the page has loaded, 0..100 (100 = nothing is loading). */
    private var loaded = 100

    /** The browser name tag (User-Agent) the page is being loaded with right now: the phone's or the desktop one. */
    val userAgent: String get() = web.settings.userAgentString ?: mobileAgent

    val foundCount: Int get() = videos.visible().count { it.url !in taken }

    /** Codecs this page gave to MediaSource (empty = none seen). Reported by the page hooks. */
    val mediaSourceCodecs: List<String> get() = mseCodecs.toList()

    /** True once this page asked the browser for DRM. Reported by the page hooks; only a signal. */
    val pageAskedForDrm: Boolean get() = drmAsked

    val onlyVideo: PanelItem? get() = items().singleOrNull()

    private val poll = object : Runnable {
        override fun run() {
            if (!alive) return
            readPage()
            main.postDelayed(this, 2000)
        }
    }

    /**
     * Builds the WebView. Keep this block below the last property of this class. The setup reads and sets other
     * properties (address, hooks, taken...), and each one must already have its starting value, or it would be
     * reset after the setup. A new property goes above this block.
     */
    init {
        web = createWeb()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWeb(): WebView = WebView(activity).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        hideAppName(settings)
        if (desktop) applyMode(settings)
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                // Ads and trackers never get a reply, and never reach the video list
                if (Adblock.blocks(url, address, request.isForMainFrame, request.requestHeaders)) {
                    return Adblock.blockedResponse()
                }
                if (!sniffing) return null
                val kind = Links.classify(url) ?: return null
                if (kind == LinkKind.SEGMENT) return null
                val headers = request.requestHeaders ?: emptyMap()
                fun header(n: String) = headers.entries.firstOrNull { it.key.equals(n, ignoreCase = true) }?.value
                val direct = request.isForMainFrame
                val page = if (direct) url else address
                val found = Found(url, kind, page, header("User-Agent"), header("Referer") ?: page, header("Origin"))
                main.post { add(found) }
                return null // let the request go through normally
            }

            // Block app links (intent://, fb:// ...) that would break the page
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme?.lowercase()
                return scheme != "http" && scheme != "https"
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url == null || !url.startsWith("http")) return
                if (url != address) newPage(url)
                setAddress(url)
                // No document-start scripts on this WebView: inject the hooks now (main page only)
                if (hooksReady && !hooksAtStart) view?.evaluateJavascript(Hooks.SCRIPT, null)
            }

            // Also fires on in-page navigation (YouTube, Instagram...)
            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                if (url != null && url.startsWith("http")) setAddress(url)
                visited(view)
            }

            // The new page is on screen: hide the empty boxes that blocked ads leave behind
            override fun onPageCommitVisible(view: WebView?, url: String?) {
                hideAds(view, url, false)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                hideAds(view, url, true)
                readPage()
                keepLogins(url, true)
                visited(view)
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                showProgress(newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                readPage()
                visited(view)
            }

            // The video's full screen button
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                showFullscreen(view, callback)
            }

            override fun onHideCustomView() {
                hideFullscreen()
            }

            // A page's "choose file" button
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean = chooseFile(filePathCallback, fileChooserParams)
        }
        // A page serves a file (a Download button): hand it to the download list, like a normal browser
        setDownloadListener { url, agent, disposition, mime, length ->
            offerFile(url, agent, disposition, mime, length)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        // Bring back the logins from the last run before any page needs them
        CookieStore.restoreLogins(activity.applicationContext)
        // Loads the filter lists (and downloads them the first time)
        Adblock.start(activity.applicationContext)
        // The JavaScript hooks go only where videos are listed (Search), and only while HOOKS_ENABLED
        if (HOOKS_ENABLED && sniffing) installHooks(this)
    }

    /**
     * By default a WebView adds "X-Requested-With: <the app's package name>" to every request, so every site can see
     * which app is browsing. An empty allow-list sends it to no site at all. Needs a WebView that supports it;
     * on an older one nothing changes and the header is simply still sent.
     */
    @SuppressLint("RestrictedApi")
    private fun hideAppName(s: WebSettings) {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, emptySet())
            }
        } catch (e: Exception) {
            // Privacy extra: browsing must never break because of it
        }
    }

    /**
     * Puts the page hooks in (Hooks.kt). Runs while the WebView is built, so it is done before any page loads.
     * Reports come back through addWebMessageListener. If that is not supported nothing is hooked: addJavascriptInterface
     * is not used as a stand-in, because every frame of a page (ads included) could call it.
     */
    private fun installHooks(view: WebView) {
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
            WebViewCompat.addWebMessageListener(view, Hooks.BRIDGE, setOf("*"), WebViewCompat.WebMessageListener { _, message, origin, isMainFrame, _ ->
                // Anything can arrive here: read it defensively, then check it on the main thread
                val text: String? = try { message.data } catch (e: Exception) { null }
                main.post { onHookMessage(text, origin, isMainFrame) }
            })
            hooksAtStart = false
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                try {
                    // All frames, before the page's own scripts
                    WebViewCompat.addDocumentStartJavaScript(view, Hooks.SCRIPT, setOf("*"))
                    hooksAtStart = true
                } catch (e: Exception) {
                    // Falls back to onPageStarted below
                }
            }
            hooksReady = true
        } catch (e: Exception) {
            // The hooks are an extra: browsing must never break because of them
            hooksReady = false
        }
    }

    /**
     * A report from a page. It can come from any frame, so nothing in it is trusted: [Hooks.parse] checks it,
     * and what is left only feeds the video list (the same list the network sniffing feeds).
     */
    private fun onHookMessage(raw: String?, origin: Uri, isMainFrame: Boolean) {
        if (!alive || !sniffing || hookBudget <= 0) return
        val scheme = origin.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return
        val event = Hooks.parse(raw) ?: return
        hookBudget--
        // What the page's own request would send as "Referer": the page for the main frame, the frame's site for an embed
        val referer = if (isMainFrame) address else "$origin/"
        when (event) {
            is HookEvent.Manifest -> {
                keepHeaders(event.url, event.headers)
                val kind = if (event.dash) LinkKind.DASH else LinkKind.HLS
                add(Found(event.url, kind, address, userAgent, referer, originOf(referer)))
            }
            is HookEvent.Headers -> {
                keepHeaders(event.url, event.headers)
            }
            is HookEvent.Mse -> {
                if (mseCodecs.size < 8) mseCodecs.add(event.codecs)
            }
            is HookEvent.Video -> {
                if (event.src.startsWith("http://", true) || event.src.startsWith("https://", true)) {
                    val video = VideoList.keyOf(event.src)
                    event.duration?.let { lengths[video] = maxOf(lengths[video] ?: 0.0, it) }
                    val w = event.width
                    val h = event.height
                    if (w != null && h != null) videos.get(event.src)?.let { it.width = w; it.height = h }
                    refresh()
                }
            }
            is HookEvent.Drm -> {
                if (!drmAsked) {
                    drmAsked = true
                    videos.visible().forEach { it.drmRequested = true }
                }
            }
        }
    }

    /** Remembers headers for exactly this address, and gives them to its list entry if it is already there. */
    private fun keepHeaders(url: String, found: Map<String, String>) {
        if (found.isEmpty()) return
        if (headerHints.size >= 100 && url !in headerHints) headerHints.remove(headerHints.keys.first())
        headerHints[url] = found
        videos.get(url)?.takeIf { it.url == url }?.headers = found
    }

    /** The page serves a file to save. It is passed on at once; the video list does not get it. */
    private fun offerFile(url: String?, agent: String?, disposition: String?, mime: String?, length: Long) {
        if (!alive || url.isNullOrBlank()) return
        // Some sites fire the same download twice in a row
        val now = SystemClock.uptimeMillis()
        if (url == lastOffer && now - lastOfferTime < 3000) return
        lastOffer = url
        lastOfferTime = now
        // The page that offered the file stays on screen; a download does not replace it
        val page = web.url?.takeIf { it.startsWith("http") } ?: address
        if (address == url && page != url) setAddress(page)
        // A file that is downloaded is not also a video to pick from the list
        if (taken.size < 200) taken.add(url)
        refresh()
        val isWebAddress = url.startsWith("http://", true) || url.startsWith("https://", true)
        val name = if (isWebAddress) URLUtil.guessFileName(url, disposition, mime) else "file"
        downloadFile(
            FileOffer(
                url, name, length, mime, disposition,
                agent?.takeIf { it.isNotBlank() } ?: web.settings.userAgentString,
                page, originOf(page)
            )
        )
    }

    /** "https://site.com" for any address on that site. */
    private fun originOf(page: String): String? {
        val scheme = page.substringBefore("://", "")
        val host = page.substringAfter("://", "").substringBefore('/').substringBefore('?')
            .substringBefore('#').substringAfterLast('@')
        return if (scheme.isEmpty() || host.isEmpty()) null else "$scheme://$host"
    }

    /** Puts the web page (and panel) into a freshly built screen. */
    fun attach(into: FrameLayout, kit: Kit) {
        (web.parent as? ViewGroup)?.removeView(web)
        panel?.detach()
        panel = null
        container = into
        (bar?.parent as? ViewGroup)?.removeView(bar)
        bar = null
        into.addView(web, FrameLayout.LayoutParams(-1, -1))
        (loadLine?.parent as? ViewGroup)?.removeView(loadLine)
        val line = View(activity).apply {
            setBackgroundColor(kit.p.accent)
            pivotX = 0f   // it grows from the left edge
            visibility = View.GONE
        }
        loadLine = line
        into.addView(line, FrameLayout.LayoutParams(-1, kit.dp(3), Gravity.TOP))
        showProgress(loaded)   // a page may still be loading when the screen is rebuilt
        if (!sniffing) {
            // No video list here (only Search finds videos), but the page can still be downloaded
            val strip = kit.column().apply {
                background = kit.topRounded(kit.p.card, 22)
                elevation = kit.dp(14).toFloat()
                isClickable = true
                setPadding(kit.dp(16), kit.dp(12), kit.dp(16), kit.dp(14))
                addView(kit.button("Download video", true, downloadPage), kit.lp())
            }
            bar = strip
            into.addView(strip, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            (web.layoutParams as? FrameLayout.LayoutParams)?.let {
                it.bottomMargin = kit.dp(72)
                web.layoutParams = it
            }
        }
        if (sniffing) {
            val view = VideoPanel(kit, panelState, downloadPage, downloadItem, { videos.clear(); refresh() }) { state, covered ->
                panelState = state
                setPageMargin(kit, covered)
            }
            panel = view
            into.addView(view, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            refresh()
            view.post { view.settle(panelState) }
        }
    }

    /** Moves the loading line to [percent]. At 100 it fills up, fades out and is gone. */
    private fun showProgress(percent: Int) {
        loaded = percent
        val line = loadLine ?: return
        if (percent >= 100 && line.visibility != View.VISIBLE) return
        val target = percent / 100f
        line.animate().cancel()
        // A new page starts from the left again instead of sliding backwards
        if (line.visibility != View.VISIBLE || target < line.scaleX) line.scaleX = 0f
        line.visibility = View.VISIBLE
        line.alpha = 1f
        line.animate().scaleX(target).alpha(1f).setDuration(200).withEndAction {
            if (percent >= 100) {
                line.animate().alpha(0f).setDuration(200).withEndAction { line.visibility = View.GONE }
            }
        }
    }

    private fun setPageMargin(kit: Kit, covered: Int) {
        val params = web.layoutParams as? FrameLayout.LayoutParams ?: return
        // Let the page show behind the rounded corners
        val margin = maxOf(0, covered - kit.dp(if (panelState == PanelState.HIDDEN) 0 else 16))
        if (params.bottomMargin != margin) {
            params.bottomMargin = margin
            web.layoutParams = params
        }
    }

    /** Where "Forward" would go, or null when there is no page ahead. */
    fun forwardAddress(): String? {
        val pages = web.copyBackForwardList()
        val next = pages.currentIndex + 1
        return if (next < pages.size) pages.getItemAtIndex(next)?.url else null
    }

    fun goForward() {
        if (web.canGoForward()) web.goForward()
    }

    /** Switches this page between the phone version and the desktop version, and reloads it. */
    fun setDesktop(on: Boolean) {
        if (on == desktop) return
        desktop = on
        applyMode(web.settings)
        web.reload()
    }

    /** Which browser name tag pages see, and how wide they are laid out (a desktop page is wide and can be pinched). */
    private fun applyMode(s: WebSettings) {
        s.userAgentString = if (desktop) desktopAgent() else null
        s.useWideViewPort = desktop
        s.loadWithOverviewMode = desktop
        s.builtInZoomControls = desktop
        s.displayZoomControls = false
    }

    /** The phone's own browser name tag, dressed as a Linux computer (the Chrome number is kept). */
    private fun desktopAgent(): String {
        val chrome = Regex("Chrome/[0-9.]+").find(mobileAgent)?.value ?: "Chrome/120.0.0.0"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
    }

    /**
     * Tells the History list about the page on screen, once it has stayed put for a moment
     * (so a chain of redirects counts as one visit, and the title has had time to arrive).
     */
    private fun visited(view: WebView?) {
        if (view == null || !alive) return
        visitTask?.let { main.removeCallbacks(it) }
        val task = Runnable {
            visitTask = null
            if (!alive) return@Runnable
            val page = view.url ?: return@Runnable
            if (page.startsWith("http")) onVisit(page, view.title)
        }
        visitTask = task
        main.postDelayed(task, 600)
    }

    fun load(url: String) {
        if (url != address) newPage(url)
        setAddress(url)
        web.loadUrl(url)
    }

    /** Lowers a raised panel. Returns false if there was nothing to lower. */
    fun lowerPanel(): Boolean {
        val view = panel ?: return false
        if (view.state != PanelState.HIGH) return false
        view.settle(PanelState.LOW)
        return true
    }

    /** Opens the video list to full height so a video can be picked from it. Returns false if there is no list. */
    fun raisePanel(): Boolean {
        val view = panel ?: return false
        view.settle(PanelState.HIGH)
        return true
    }

    fun resume() {
        if (!alive) return
        web.onResume()
        main.removeCallbacks(poll)
        if (sniffing) main.post(poll)
    }

    fun pause() {
        main.removeCallbacks(poll)
        web.onPause()
        keepLogins(null, false)
        Adblock.save(activity.applicationContext)
    }

    /** True while a video is playing full screen. */
    val isFullscreen: Boolean get() = fullView != null

    /** Leaves full screen video (the Back button). Returns false if no video was full screen. */
    fun exitFullscreen(): Boolean {
        if (fullView == null) return false
        hideFullscreen()
        return true
    }

    /** The page's full screen button was pressed: shows the video over the whole screen, system bars hidden. */
    private fun showFullscreen(view: View?, callback: WebChromeClient.CustomViewCallback?) {
        val decor = activity.window.decorView as? FrameLayout
        if (view == null || decor == null || fullView != null) {
            // Nothing to show, or one is already showing: tell the page it was not allowed
            callback?.onCustomViewHidden()
            return
        }
        val layer = FrameLayout(activity).apply {
            setBackgroundColor(0xFF000000.toInt())
            isClickable = true   // touches must not reach the page underneath
            addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        }
        decor.addView(layer, FrameLayout.LayoutParams(-1, -1))
        fullView = layer
        fullCallback = callback
        hideBars(true)
    }

    /** Takes the full screen video away and brings the system bars back. Safe to call more than once. */
    private fun hideFullscreen() {
        val layer = fullView ?: return
        val callback = fullCallback
        // Cleared first: the callback below makes the WebView call onHideCustomView, which comes back here
        fullView = null
        fullCallback = null
        (layer.parent as? ViewGroup)?.removeView(layer)
        hideBars(false)
        callback?.onCustomViewHidden()
    }

    @Suppress("DEPRECATION")
    private fun hideBars(hide: Boolean) {
        val window = activity.window
        if (Build.VERSION.SDK_INT >= 30) {
            val controller = window.insetsController ?: return
            if (hide) {
                barsBefore = controller.systemBarsBehavior
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsets.Type.systemBars())
            } else {
                controller.show(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior = barsBefore
            }
        } else {
            val decor = window.decorView
            if (hide) {
                barsBefore = decor.systemUiVisibility
                decor.systemUiVisibility = barsBefore or View.SYSTEM_UI_FLAG_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            } else {
                decor.systemUiVisibility = barsBefore
            }
        }
    }

    /** The page's file input was tapped: opens the phone's file picker. The answer comes back in [fileChosen]. */
    @Suppress("DEPRECATION")
    private fun chooseFile(callback: ValueCallback<Array<Uri>>?, params: WebChromeClient.FileChooserParams?): Boolean {
        if (callback == null) return false
        // An earlier picker that was never answered must still be told "nothing picked", or its button stays dead
        uploadCallback?.onReceiveValue(null)
        uploadCallback = callback
        val asked: Intent? = try { params?.createIntent() } catch (e: Exception) { null }
        val intent = asked ?: Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try {
            activity.startActivityForResult(intent, PICK_UPLOAD)
        } catch (e: Exception) {
            // No file picker on this phone
            uploadCallback = null
            callback.onReceiveValue(null)
        }
        return true
    }

    /** MainActivity passes the file picker's answer here. Also called when nothing was picked. */
    fun fileChosen(resultCode: Int, data: Intent?) {
        val callback = uploadCallback ?: return
        uploadCallback = null
        val picked = if (resultCode == Activity.RESULT_OK) WebChromeClient.FileChooserParams.parseResult(resultCode, data) else null
        callback.onReceiveValue(picked)
    }

    fun destroy() {
        alive = false
        hideFullscreen()
        uploadCallback?.onReceiveValue(null)
        uploadCallback = null
        main.removeCallbacks(poll)
        visitTask?.let { main.removeCallbacks(it) }
        probes.shutdownNow()
        keepLogins(null, false)
        saver.shutdown()
        panel?.detach()
        (web.parent as? ViewGroup)?.removeView(web)
        web.stopLoading()
        web.destroy()
    }

    /**
     * Writes the WebView cookies to disk and keeps a private copy of this site's logins,
     * so that they are still there after the app is restarted.
     */
    private fun keepLogins(url: String?, inBackground: Boolean) {
        val page = listOf(url, address).firstOrNull { it != null && it.startsWith("http") }
        // Asked here, on the main thread: the WebView may only be asked from there, and the saver runs elsewhere
        val agent = try { userAgent } catch (e: Exception) { null }
        val save = Runnable {
            try {
                CookieManager.getInstance().flush()
                if (page != null) CookieStore.saveLogins(activity.applicationContext, page, agent)
            } catch (e: Exception) {
                // Saving logins is a convenience; it must never break browsing
            }
        }
        try {
            if (inBackground) saver.execute(save) else save.run()
        } catch (e: Exception) {
            // The saver stops together with the page
        }
    }

    /**
     * Hides page boxes that the filter lists name (empty ad slots, banners).
     * onlyIfMissing: the page already got the script when it appeared, so only repeat it if that was missed.
     */
    private fun hideAds(view: WebView?, url: String?, onlyIfMissing: Boolean) {
        if (view == null || url == null || !url.startsWith("http") || !Adblock.active()) return
        if (onlyIfMissing) {
            view.evaluateJavascript("!!window.__ssAd") { done ->
                if (done != "true") Adblock.cosmeticScript(url)?.let { view.evaluateJavascript(it, null) }
            }
        } else {
            Adblock.cosmeticScript(url)?.let { view.evaluateJavascript(it, null) }
        }
    }

    private fun setAddress(url: String) {
        address = url
        onAddress(url)
    }

    private fun newPage(url: String) {
        Adblock.newPage()
        generation++
        probed = 0
        videos.clear(keep = url)
        posters.clear()
        lengths.clear()
        headerHints.clear()
        mseCodecs.clear()
        drmAsked = false
        hookBudget = Hooks.PAGE_BUDGET
        refresh()
    }

    private fun add(found: Found) {
        if (!alive || found.url in taken) return
        // What the page hooks reported earlier about this address or this page
        headerHints[found.url]?.let { found.headers = it }
        if (drmAsked) found.drmRequested = true
        if (!videos.add(found)) return
        if (found.kind != LinkKind.FILE) probe(found.url, found, true)
        refresh()
    }

    /** Reads a playlist to learn its length and which other addresses belong to it. */
    private fun probe(url: String, from: Found, followChild: Boolean) {
        if (probed >= 40 || probes.isShutdown) return
        probed++
        val started = generation
        // Headers belong to one exact address: the video's own for its playlist, only what the page set for a quality
        // playlist's own address for that one. Taken here on the main thread; the probe thread only gets the copy.
        val headers = if (url == from.url) from.headers else headerHints[url].orEmpty()
        probes.execute {
            val text = try {
                Engine.fetchText(url, from.userAgent, from.referer, from.origin, headers)
            } catch (e: Exception) {
                return@execute
            }
            val info = try {
                Manifest.parse(url, text)
            } catch (e: Exception) {
                return@execute
            }
            main.post {
                if (!alive || started != generation) return@post
                videos.addManifest(url, info)
                // A master playlist has no length itself: read one of its qualities
                if (followChild && info.duration == null) info.children.firstOrNull()?.let { probe(it, from, false) }
                refresh()
            }
            // The DRM check reuses the text just read, once per video (not for the quality playlists). The list above does not wait for it.
            if (followChild) {
                try {
                    from.protection = Engine.protectionOf(url, text, from.userAgent, from.referer, from.origin)
                } catch (e: Exception) {
                    // Not known: check() and the download will look for themselves
                }
            }
        }
    }

    private fun items(): List<PanelItem> {
        val list = videos.visible().filter { it.url !in taken }
        // Lengths the page reported are kept per video (not per exact address), see VideoList.keyOf
        for (f in list) {
            val seen = lengths[VideoList.keyOf(f.url, f.kind)] ?: 0.0
            if (seen > (f.duration ?: 0.0)) f.duration = seen
        }
        // The page's own title and picture describe the page's main video: the longest one. With no length known, the
        // first one, if everything comes from one place. A hover preview or an ad from somewhere else never borrows them.
        val main = list.filter { (it.duration ?: 0.0) > 0.0 }.maxByOrNull { it.duration ?: 0.0 }
            ?: list.firstOrNull()?.takeIf { first -> list.all { siteOf(it.url) == siteOf(first.url) } }
        val mainSite = main?.let { siteOf(it.url) }
        // The page on screen now comes first: on a site that changes pages without loading one (a single-page site),
        // f.page is the page the request was seen on, which can be the one before
        val current = pages[key(address)]
        return list.map { f ->
            val video = VideoList.keyOf(f.url, f.kind)
            val mine = siteOf(f.url)
            val page = when {
                f === main || (mainSite != null && mine == mainSite) -> current ?: pages[key(f.page)]
                mine == siteOf(f.page) -> pages[key(f.page)] ?: current
                else -> null
            }
            PanelItem(f, page?.title ?: "Untitled video", posters[video] ?: page?.image)
        }
    }

    /** The site of an address: cdn.example.co.uk -> example.co.uk. "" if there is no host. */
    private fun siteOf(url: String): String = AdHost.registrable(AdHost.hostOf(url))

    private fun refresh() {
        panel?.update(items())
    }

    private fun key(url: String) = url.substringBefore('#')

    /** Reads the title, preview picture and video lengths from the page. */
    private fun readPage() {
        if (!alive || !sniffing) return
        web.evaluateJavascript(SCRIPT) { result ->
            if (!alive || result == null) return@evaluateJavascript
            try {
                val text = JSONTokener(result).nextValue() as? String ?: return@evaluateJavascript
                val o = JSONObject(text)
                val url = o.optString("url")
                if (!url.startsWith("http")) return@evaluateJavascript
                val page = pages.getOrPut(key(url)) { Page() }
                o.optString("title").trim().take(200).takeIf { it.isNotEmpty() }?.let { page.title = it }
                var poster: String? = null
                var posterArea = 0.0
                val array = o.optJSONArray("videos")
                for (i in 0 until (array?.length() ?: 0)) {
                    val v = array!!.getJSONObject(i)
                    val src = v.optString("src")
                    val own = v.optString("poster").takeIf { it.isNotEmpty() }
                    // The page's picture is the poster of the biggest player on screen, not of the first <video> in the
                    // page (that can be a hover preview or a live-cam circle)
                    val area = v.optDouble("area", 0.0)
                    if (own != null && area >= MIN_PLAYER && area > posterArea) {
                        poster = own
                        posterArea = area
                    }
                    if (src.startsWith("http")) {
                        val video = VideoList.keyOf(src)
                        own?.let { posters[video] = it }
                        v.optDouble("duration", 0.0).takeIf { it > 0 }?.let { lengths[video] = maxOf(lengths[video] ?: 0.0, it) }
                    }
                }
                val image = poster ?: o.optString("image").takeIf { it.isNotEmpty() }
                if (image != null) page.image = try { URL(URL(url), image).toString() } catch (e: Exception) { image }
                refresh()
            } catch (e: Exception) {
                // A page can return anything; the list just keeps its old titles
            }
        }
    }

    companion object {
        /** Request code of the file picker opened for a page's file input. */
        const val PICK_UPLOAD = 3

        /** A <video> must show at least this many square pixels (CSS) for its poster to stand for the page. */
        private const val MIN_PLAYER = 30_000.0

        private const val SCRIPT = "(function(){" +
                "function m(s){var e=document.querySelector(s);return e&&e.content?e.content:''}" +
                "var v=Array.prototype.map.call(document.querySelectorAll('video'),function(v){" +
                "return {src:v.currentSrc||v.src||'',poster:v.poster||'',duration:isFinite(v.duration)?v.duration:0,area:(v.clientWidth||0)*(v.clientHeight||0)}});" +
                "return JSON.stringify({url:location.href," +
                "title:document.title||m('meta[property=\"og:title\"]')," +
                "image:m('meta[property=\"og:image\"]')||m('meta[name=\"twitter:image\"]')," +
                "videos:v})})()"
    }
}