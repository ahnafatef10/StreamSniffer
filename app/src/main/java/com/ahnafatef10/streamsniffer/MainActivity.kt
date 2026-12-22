package com.ahnafatef10.streamsniffer

import android.os.Vibrator
import android.os.VibrationEffect
import android.media.SoundPool
import android.media.AudioAttributes
import android.Manifest
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.window.OnBackInvokedDispatcher
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ahnafatef10.streamsniffer.core.AdHost
import com.ahnafatef10.streamsniffer.core.Batch
import com.ahnafatef10.streamsniffer.core.Choice
import com.ahnafatef10.streamsniffer.core.DownloadSpec
import com.ahnafatef10.streamsniffer.core.Errors
import com.ahnafatef10.streamsniffer.core.Fmt
import com.ahnafatef10.streamsniffer.core.LinkKind
import com.ahnafatef10.streamsniffer.core.Links
import com.ahnafatef10.streamsniffer.core.Problem
import com.ahnafatef10.streamsniffer.core.Protection
import com.ahnafatef10.streamsniffer.core.Qualities
import com.ahnafatef10.streamsniffer.core.SaveFormat
import com.ahnafatef10.streamsniffer.core.SearchEngine
import com.ahnafatef10.streamsniffer.core.VideoCheck
import com.ahnafatef10.streamsniffer.core.asAddress
import com.ahnafatef10.streamsniffer.engine.AdMode
import com.ahnafatef10.streamsniffer.engine.Adblock
import com.ahnafatef10.streamsniffer.engine.CookieStore
import com.ahnafatef10.streamsniffer.engine.Direct
import com.ahnafatef10.streamsniffer.engine.DownloadService
import com.ahnafatef10.streamsniffer.engine.DrmException
import com.ahnafatef10.streamsniffer.engine.Engine
import com.ahnafatef10.streamsniffer.engine.History
import com.ahnafatef10.streamsniffer.engine.HistoryEntry
import com.ahnafatef10.streamsniffer.engine.Job
import com.ahnafatef10.streamsniffer.engine.Jobs
import com.ahnafatef10.streamsniffer.engine.Output
import com.ahnafatef10.streamsniffer.engine.Prefs
import com.ahnafatef10.streamsniffer.engine.Retry
import com.ahnafatef10.streamsniffer.engine.State
import com.ahnafatef10.streamsniffer.ui.AdblockSheet
import com.ahnafatef10.streamsniffer.ui.BatchView
import com.ahnafatef10.streamsniffer.ui.Browser
import com.ahnafatef10.streamsniffer.ui.DownloadsView
import com.ahnafatef10.streamsniffer.ui.FileOffer
import com.ahnafatef10.streamsniffer.ui.HistoryView
import com.ahnafatef10.streamsniffer.ui.HowToUse
import com.ahnafatef10.streamsniffer.ui.Icon
import com.ahnafatef10.streamsniffer.ui.IconDrawable
import com.ahnafatef10.streamsniffer.ui.Kit
import com.ahnafatef10.streamsniffer.ui.Motion
import com.ahnafatef10.streamsniffer.ui.Overlay
import com.ahnafatef10.streamsniffer.ui.Palette
import com.ahnafatef10.streamsniffer.ui.Schemes
import com.ahnafatef10.streamsniffer.ui.PanelItem
import com.ahnafatef10.streamsniffer.ui.Panels
import com.ahnafatef10.streamsniffer.ui.RetryView
import com.ahnafatef10.streamsniffer.ui.SettingsView
import com.ahnafatef10.streamsniffer.ui.Splash
import org.json.JSONArray
import org.json.JSONTokener
import java.util.UUID
import kotlin.concurrent.thread

class MainActivity : Activity() {

    companion object {
        const val ACTION_DOWNLOADS = "com.ahnafatef10.streamsniffer.DOWNLOADS"
        private const val PICK_COOKIES = 1
        private const val PICK_FOLDER = 2
        private const val THEME = "theme"
        /** Which of the five colour themes is chosen (0 to 4). */
        private const val COLOR = "color"
        /** After Apply: a short pause, so the little pop of the preview is seen before the screen starts to fade. */
        private const val APPLY_PAUSE = 160L
        /** How long the light / dark change takes. */
        private const val THEME_FADE = 650L
        /** A short pause before the fade starts, so the new screen has been laid out and drawn once. */
        private const val THEME_HOLD = 90L
        private const val DESKTOP = "desktop"
        private const val ENGINE = "engine"
        private const val BATCH_LINKS = "batch_links"
        private const val MAX_BATCH = 200
        private val themeNames = listOf("Light", "Dark", "Follow phone")

        /** Keyboard buttons that all mean "go": Go, Search, Send, Done, Next. */
        private val goActions = setOf(
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_NEXT
        )

        /** A complete link. It is used exactly as typed. */
        private val fullLink = Regex("""^https?://\S+$""", RegexOption.IGNORE_CASE)

        /** What yt-dlp says (in lower case) when a page has no video it can find, or the site is not supported. */
        private val noVideoSigns = listOf(
            "unsupported url", "no video formats found", "no video could be found", "no video found", "there is no video"
        )

        /** The short name Errors.kt gives to "this site needs browser impersonation". Must match Errors.kt. */
        private const val SITE_BLOCKED = "site blocked the app"

        /** How long the hidden browser may look for the video before the person gets the normal message (milliseconds). */
        private const val BACKGROUND_LIMIT = 25_000L

        /**
         * Runs inside the hidden page. Looks through the page's own data for stream addresses (.m3u8), because some
         * players only ask for the stream after someone presses Play, which a hidden page never does.
         * Returns them as a JSON list in a string.
         */
        private val FIND_STREAMS = """
            (function(){
              try{
                var h=document.documentElement.innerHTML;
                h=h.split('\\/').join('/').split('\\u002F').join('/').split('\\u0026').join('&').split('&amp;').join('&');
                var m=h.match(/https?:\/\/[^"'\s<>\\()]+?\.m3u8[^"'\s<>\\()]*/gi)||[];
                var seen={},out=[];
                for(var i=0;i<m.length&&out.length<20;i++){if(!seen[m[i]]){seen[m[i]]=1;out.push(m[i]);}}
                return JSON.stringify(out);
              }catch(e){return '[]';}
            })()
        """
    }

    private enum class Screen { HOME, BROWSER, DOWNLOADS, HISTORY, SETTINGS, BATCH, RETRY }

    /** A video to check: from a pasted link, the open page or the list. */
    private class Request(
        val spec: DownloadSpec,
        val page: String,
        /** Title and picture already shown in the list (sniffed videos). */
        val title: String? = null,
        val thumb: String? = null,
        val duration: Double? = null,
        /** "Download video" on the open page: if yt-dlp finds no video there, the videos the browser saw are offered. */
        val pageLink: Boolean = false,
        /** DRM/protection result the browser already found for this video; null = not known, so check() looks for itself. */
        val protection: Protection? = null,
        /**
         * True = [protection] is not known, this is a playlist/manifest, and the page asked the browser for DRM.
         * Only a hint for check(), which lets it count when the manifest itself cannot be read (see Engine.checkProtection).
         */
        val drmSignal: Boolean = false,
        /** True = this video was found by the hidden browser, so a failure never starts the hidden browser again. */
        val background: Boolean = false
    )

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var kit: Kit
    private lateinit var overlay: Overlay
    private lateinit var root: FrameLayout
    /** True while the light / dark change is fading, so a second tap cannot start another one. */
    private var themeSwitching = false
    /** Slow at both ends, fastest in the middle: the most even curve for a cross-fade. */
    private val THEME_CURVE = AccelerateDecelerateInterpolator()
    private lateinit var topBar: LinearLayout
    private lateinit var content: FrameLayout
    private lateinit var browserArea: FrameLayout
    private lateinit var topLine: View
    private var batch: BatchView? = null
    /** The links on the Batch download page. Also kept in the settings, so they survive copying links in other apps. */
    private val batchLinks = ArrayList<String>()
    private var addressBox: EditText? = null
    private var searchBox: EditText? = null
    private var badge: TextView? = null
    private var reloadButton: View? = null
    private var shield: ImageView? = null
    private var downloads: DownloadsView? = null
    private var downloadsTitle: TextView? = null
    private var history: HistoryView? = null
    private var trash: ImageView? = null
    private var settings: SettingsView? = null
    private var toastView: View? = null
    /** The "How to use?" and "Batch download" bar on Home. Messages are shown above it. */
    private var homeBar: View? = null

    /** Plays the pop when the search engine changes. */
    private lateinit var sounds: SoundPool
    private var popSound = 0

    private var screen = Screen.HOME
    private var beforeDownloads = Screen.HOME
    private var beforeHistory = Screen.HOME
    private var beforeSettings = Screen.HOME

    /** The page you left with the Back button from the first page; "Forward" brings it back. */
    private var forwardPage: String? = null
    private var browser: Browser? = null
    private var checkNumber = 0

    /** The hidden browser that looks for a video when a pasted link is blocked for yt-dlp (see startBackground). */
    private var hidden: Browser? = null
    private var hiddenHost: FrameLayout? = null
    private var hiddenTick: Runnable? = null
    @Volatile private var runningCheck: String? = null   // read from the check's background thread, changed on the main thread
    private var visible = false

    private val jobsChanged: () -> Unit = { refreshJobs() }

    // ---------- life cycle ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 13+: Back arrives through this callback (from Android 16 on, onBackPressed() is no longer called at all).
        // The manifest has enableOnBackInvokedCallback="true". Older Android versions still use onBackPressed() below.
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                if (!goBack()) {
                    // Nothing left to go back to: same as the system's own Back on the first screen of an app
                    if (isTaskRoot) moveTaskToBack(true) else finish()
                }
            }
        }
        sounds = SoundPool.Builder()
            .setMaxStreams(2)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .build()
        popSound = sounds.load(this, R.raw.engine_pop, 1)
        Jobs.load(this)
        // Downloads that were already trying again when the app was closed carry on
        if (Jobs.all().any { it.state == State.QUEUED }) DownloadService.kick(this)
        batchLinks.addAll(Prefs.of(this).getString(BATCH_LINKS, "").orEmpty().split('\n').filter { it.isNotEmpty() })
        // Nothing is running after a fresh start, so no cookie file can still be needed
        if (Jobs.activeCount() == 0) CookieStore.removeLeftovers(this, 0)
        buildUi()
        val fresh = savedInstanceState == null
        if (fresh && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) handle(intent)
        // The animated splash, on every fresh start from the app icon (not for shared links or notification taps)
        if (fresh && intent.action == Intent.ACTION_MAIN) Splash.show(this, root)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) handle(intent)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        Jobs.listen(jobsChanged)
        // Settings > Retry failed downloads: downloads that failed earlier are tried again (not with Manual)
        Retry.retryFailed(this)
        if (screen == Screen.BROWSER) browser?.resume()
        refreshShield()
    }

    override fun onStop() {
        visible = false
        Jobs.unlisten(jobsChanged)
        browser?.pause()
        CookieManager.getInstance().flush()
        super.onStop()
    }

    override fun onDestroy() {
        cancelCheck()
        browser?.destroy()
        browser = null
        sounds.release()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isDark() != kit.p.dark) buildUi()
    }

    /**
     * Back on Android 12 and older, and on Android 13 to 15 if the manifest switch for the new Back is missing.
     * Without this, Android's own Back runs and closes the app from any screen.
     */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!goBack()) super.onBackPressed()
    }

    /**
     * One step back inside the app: closes a sheet, leaves Downloads, History or Settings, lowers the video list,
     * goes back a page, or returns to Home. Returns false when there is nothing left to go back to
     * (the caller then leaves the app).
     */
    private fun goBack(): Boolean {
        val current = browser
        // A video playing full screen: Back leaves full screen first
        if (current != null && current.exitFullscreen()) return true
        when {
            overlay.open -> overlay.close()
            // First Back ends selecting, the next one leaves Downloads
            screen == Screen.DOWNLOADS -> downloadsBack()
            // First Back closes the search box, the next one leaves History
            screen == Screen.HISTORY -> if (history?.closeSearch() != true) closeHistory()
            screen == Screen.SETTINGS -> closeSettings()
            screen == Screen.RETRY -> closeRetry()
            screen == Screen.BATCH -> show(Screen.HOME)
            screen == Screen.BROWSER && current != null -> when {
                current.lowerPanel() -> Unit
                current.web.canGoBack() -> current.web.goBack()
                else -> backToHome(current)
            }
            else -> return false
        }
        return true
    }

    private fun handle(intent: Intent) {
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val url = intent.getStringExtra(Intent.EXTRA_TEXT)?.let { Links.firstUrl(it) }
                if (url == null) toast("No link was shared") else askShared(url)
            }
            ACTION_DOWNLOADS -> {
                overlay.close()
                showDownloads()
                val job = intent.getStringExtra(DownloadService.EXTRA_JOB)?.let { Jobs.get(it) }
                if (job?.state == State.SAVED) openFile(job)
            }
        }
    }

    // ---------- building the screen ----------

    private fun isDark(): Boolean = when (Prefs.of(this).getInt(THEME, 2)) {
        1 -> true
        2 -> systemDark()
        else -> false
    }

    /** True when the phone itself is set to dark. */
    private fun systemDark(): Boolean =
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** Which of the five colour themes is chosen (see Schemes in Style.kt). */
    private fun colorChoice(): Int = Prefs.of(this).getInt(COLOR, 2).coerceIn(0, Schemes.all.size - 1)

    /** The grey line under "Theme" in the menu, for example "Dark · Sage Garden". */
    private fun themeSummary(): String =
        themeNames[Prefs.of(this).getInt(THEME, 2).coerceIn(0, themeNames.size - 1)] + " · " + Schemes.get(colorChoice()).name

    /**
     * Colours of the status bar and navigation bar. From Android 15 the app is drawn behind both bars (the bar colour
     * can no longer be set; the screen colour shows through), so only the dark or light icons are chosen here.
     */
    @Suppress("DEPRECATION")
    private fun styleSystemBars(palette: Palette) {
        window.decorView.setBackgroundColor(palette.bg)
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = palette.bg
            window.navigationBarColor = palette.bg
        }
        barIcons(palette.dark)
    }

    /** White icons on the status and navigation bars for the dark theme, dark icons for the light one. */
    @Suppress("DEPRECATION")
    private fun barIcons(dark: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
        } else {
            window.decorView.systemUiVisibility =
                if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    /**
     * Keeps everything inside the visible area: below the status bar, above the navigation bar, clear of a camera
     * notch, and above the keyboard. Needed from Android 15, where the app is drawn edge to edge. On older versions
     * Android already does this, the insets arrive here as zero and nothing changes.
     */
    @Suppress("DEPRECATION")
    private fun fitSystemBars(view: View) {
        view.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
                WindowInsets.CONSUMED
            } else {
                v.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                )
                insets.consumeSystemWindowInsets()
            }
        }
    }

    private fun buildUi() {
        stopHidden()
        val palette = Palette(isDark(), colorChoice())
        kit = Kit(this, palette)
        val k = kit

        styleSystemBars(palette)

        topBar = k.row().apply {
            setPadding(k.dp(8), k.dp(6), k.dp(8), k.dp(6))
            minimumHeight = k.dp(56)
        }
        content = FrameLayout(this)
        browserArea = FrameLayout(this)
        topLine = k.divider()
        val column = k.column().apply {
            addView(topBar, k.lp())
            addView(topLine)
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val layer = FrameLayout(this)
        overlay = Overlay({ kit }, layer)
        root = FrameLayout(this).apply {
            setBackgroundColor(palette.bg)
            addView(column, FrameLayout.LayoutParams(-1, -1))
            addView(layer, FrameLayout.LayoutParams(-1, -1))
        }
        fitSystemBars(root)
        toastView = null
        setContentView(root)
        browser?.attach(browserArea, k)
        show(screen)
    }

    /**
     * Changes the screen and slides the new one in: from the right when going deeper into the app,
     * from the left when going back. Nothing moves when the same screen is drawn again
     * (for example after a theme change).
     */
    private fun show(next: Screen) {
        val before = screen
        draw(next)
        if (screen != before) slideIn(forward = level(screen) >= level(before))
    }

    /** How deep a screen is: Home, the open page, the pages opened from the menu, then Retry inside Settings. */
    private fun level(s: Screen): Int = when (s) {
        Screen.HOME -> 0
        Screen.BROWSER -> 1
        Screen.DOWNLOADS, Screen.HISTORY, Screen.SETTINGS, Screen.BATCH -> 2
        Screen.RETRY -> 3
    }

    /** The top bar and the page fade in while sliding a short way into place. */
    private fun slideIn(forward: Boolean) {
        val shift = kit.dp(28).toFloat() * (if (forward) 1 else -1)
        for (v in listOf<View>(topBar, content)) {
            v.animate().cancel()
            v.translationX = shift
            v.alpha = 0f
            Motion.animate(v, Motion.SLOW).translationX(0f).alpha(1f).start()
        }
    }

    /** Builds the screen, without any animation. Use show() instead. */
    private fun draw(next: Screen) {
        screen = next
        hideKeyboard()
        val k = kit
        content.removeAllViews()
        topBar.removeAllViews()
        addressBox = null
        searchBox = null
        homeBar = null
        badge = null
        shield = null
        downloads = null
        downloadsTitle = null
        history = null
        trash = null
        settings = null
        batch = null
        // The Batch download page has no line under its title
        topLine.visibility = if (next == Screen.BATCH) View.GONE else View.VISIBLE

        if (next == Screen.BATCH) {
            fillBatch()
            return
        }
        if (next == Screen.HISTORY) {
            fillHistory()
            return
        }
        if (next == Screen.SETTINGS) {
            fillSettings()
            return
        }
        if (next == Screen.RETRY) {
            fillRetry()
            return
        }
        if (next == Screen.DOWNLOADS) {
            fillDownloads()
            return
        }

        topBar.addView(k.iconButton(Icon.HOME, "Home") { goHome() })

        val address = createAddressBox(next)
        if (next == Screen.BROWSER && browser != null) {
            // The shield sits at the right end of the address box and opens the Adblocker sheet
            val icon = k.icon(Icon.SHIELD, shieldColor(), 18).apply {
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = "Adblocker"
                background = k.pressable(k.shape(0, 18))
                setOnClickListener { showAdblock() }
            }
            shield = icon
            val field = FrameLayout(this).apply {
                addView(address, FrameLayout.LayoutParams(-1, -2))
                addView(icon, FrameLayout.LayoutParams(k.dp(36), k.dp(36), Gravity.END or Gravity.CENTER_VERTICAL).apply {
                    rightMargin = k.dp(4)
                })
            }
            topBar.addView(field, k.grow(left = 6, right = 6))
        } else {
            topBar.addView(address, k.grow(left = 6, right = 6))
        }

        // Reload button: only shown while a web page is open
        if (next == Screen.BROWSER && browser != null) {
            val reload = k.iconButton(Icon.RELOAD, "Reload") {
                spin(reloadButton)
                browser?.web?.reload()
            }
            reloadButton = reload
            topBar.addView(reload)
        }

        val holder = FrameLayout(this)
        holder.addView(k.iconButton(Icon.DOWNLOAD, "Downloads") { showDownloads() })
        badge = k.text("", 10, k.p.onAccent, 700).apply {
            gravity = Gravity.CENTER
            minWidth = k.dp(16)
            minHeight = k.dp(16)
            setPadding(k.dp(4), 0, k.dp(4), 0)
            background = k.shape(k.p.accent, 9)
            visibility = View.GONE
        }
        holder.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        topBar.addView(holder, k.lp(k.dp(40), k.dp(40), right = 6))
        topBar.addView(k.iconButton(Icon.MORE, "Menu") { showMenu() })

        if (next == Screen.BROWSER && browser != null) {
            content.addView(browserArea)
            if (visible) browser?.resume()
        } else {
            screen = Screen.HOME
            content.addView(createHome())
        }
        refreshJobs()
    }

    private fun createAddressBox(next: Screen): EditText {
        val k = kit
        val box = EditText(this).apply {
            setSingleLine(true)
            setTextSize(if (next == Screen.HOME) 14f else 13f)
            setTextColor(k.p.text)
            setHintTextColor(k.p.faint)
            background = k.shape(k.p.pill, if (next == Screen.HOME) 12 else 20, k.p.edge, 1)
            // Extra room at the right for the shield, when a page is open
            setPadding(k.dp(14), k.dp(10), k.dp(if (next == Screen.BROWSER && browser != null) 44 else 14), k.dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        if (next == Screen.HOME) {
            // On the home page you can type here too: Go opens exactly what you typed
            box.hint = "Home"
            onSubmit(box) { text -> openTyped(text) }
        } else {
            box.setText(short(browser?.address ?: ""))
            box.setSelectAllOnFocus(true)
            box.setOnFocusChangeListener { _, focused ->
                val full = browser?.address ?: ""
                box.setText(if (focused) full else short(full))
                if (focused) box.selectAll()
            }
            onSubmit(box) { text ->
                val url = target(text)
                if (url != null) {
                    hideKeyboard()
                    box.clearFocus()
                    browser?.load(url)
                }
            }
        }
        addressBox = box
        return box
    }

    private fun createHome(): View {
        val k = kit
        val page = k.column().apply {
            gravity = Gravity.CENTER
            // More room below: the block sits above the middle and can scroll clear of Batch download.
            // The block moves up by half of the difference between the bottom and the top number (now 40dp up).
            setPadding(k.dp(15), k.dp(24), k.dp(15), k.dp(410))
        }
        page.addView(k.text("Stream Sniffer", 30, k.p.text, 700), k.wrap(bottom = 28))
        val search = EditText(this).apply {
            hint = "Search or paste a link"
            setSingleLine(true)
            setTextSize(15f)
            setTextColor(k.p.text)
            setHintTextColor(k.p.faint)
            background = null
            setPadding(0, k.dp(16), 0, k.dp(16))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        onSubmit(search) { text -> openTyped(text) }
        searchBox = search

        // Opens exactly what is in the box. It never reads the clipboard.
        val searchButton = k.text("Search", 14, k.p.onAccent, 700).apply {
            gravity = Gravity.CENTER
            minHeight = k.dp(40)
            setPadding(k.dp(17), k.dp(8), k.dp(17), k.dp(8))
            background = k.pressable(k.shape(k.p.accent, 11))
            setOnClickListener { openTyped(search.text.toString()) }
        }
        page.addView(k.row().apply {
            background = k.shape(k.p.pill, 16, k.p.edge, 1)
            setPadding(k.dp(20), 0, k.dp(8), 0)
            addView(k.icon(Icon.SEARCH, k.p.faint, 20), k.lp(k.dp(20), k.dp(20), right = 10))
            addView(search, k.grow())
            addView(searchButton, k.wrap(left = 8))
            setOnClickListener { focus(search) }
        }, k.lp())
        val download = k.wideButton(Icon.DOWNLOAD, "Download Content") { downloadTyped(search.text.toString()) }
        page.addView(download.view, k.lp(top = 12))

        // The floating buttons are a soft tint of the theme's colour, with the normal text colour on it
        val front = k.p.text
        fun floating(icon: Icon, label: String, tap: () -> Unit) = k.row().apply {
            minimumHeight = k.dp(52)
            setPadding(k.dp(19), 0, k.dp(21), 0)
            background = k.pressable(k.shape(k.p.selected, 16, k.p.line, 1))
            elevation = k.dp(6).toFloat()
            addView(k.icon(icon, front, 19), k.wrap(right = 11))
            addView(k.text(label, 15, front, 700))
            setOnClickListener { tap() }
            Motion.press(this, 0.95f)
        }
        // How to use on the left, Batch download on the right. The gap shrinks first, so they never overlap.
        val bottomBar = LinearLayout(this).apply {
            gravity = Gravity.BOTTOM
            clipToPadding = false   // keeps the buttons' shadows
            setPadding(k.dp(15), k.dp(12), k.dp(15), k.dp(26))
            addView(floating(Icon.HELP, "How to use?") { HowToUse.show(this@MainActivity, kit) })
            addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 0, 1f))
            addView(floating(Icon.BATCH, "Batch download") { show(Screen.BATCH) })
        }
        homeBar = bottomBar
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(page)
        }
        return FrameLayout(this).apply {
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
            addView(bottomBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
    }

    // ---------- batch download ----------

    /** The Batch download screen: back arrow and title in the top bar, the page below. */
    private fun fillBatch() {
        val k = kit
        // The design's back arrow is a plain chevron, pointing left
        topBar.addView(k.iconButton(Icon.CHEVRON, "Back") { show(Screen.HOME) }.apply { rotation = 180f })
        topBar.addView(k.text("Batch download", 20, k.p.text, 700), k.grow(left = 10))
        val view = BatchView(k, ::pasteLinks, ::confirmClearLinks, ::removeSkippedLinks, ::linksEdited, ::startBatch)
        batch = view
        content.addView(view.view)
        view.update(Batch.check(batchLinks))
    }

    private fun linksChanged(reveal: Int = -1) {
        Prefs.of(this).edit().putString(BATCH_LINKS, batchLinks.joinToString("\n")).apply()
        batch?.update(Batch.check(batchLinks), reveal)
    }

    /** The only place the app reads the clipboard: when the person taps Paste. New links go under the old ones. */
    private fun pasteLinks() {
        val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        val text = if (clip == null) "" else (0 until clip.itemCount)
            .joinToString("\n") { clip.getItemAt(it).coerceToText(this).toString() }
        val found = Batch.split(text)
        if (found.isEmpty()) {
            warn("Copy some links first")
            return
        }
        val before = batchLinks.size
        val room = MAX_BATCH - before
        batchLinks.addAll(found.take(room))
        linksChanged(reveal = before)
        if (found.size > room) toast("The list is full ($MAX_BATCH links)")
    }

    /** The person typed in the Links box: the list follows the text (blank lines left out) and is kept. */
    private fun linksEdited(lines: List<String>) {
        batchLinks.clear()
        batchLinks.addAll(lines.take(MAX_BATCH))
        Prefs.of(this).edit().putString(BATCH_LINKS, batchLinks.joinToString("\n")).apply()
        if (lines.size > MAX_BATCH) {
            toast("The list is full ($MAX_BATCH links)")
            batch?.update(Batch.check(batchLinks))
        }
    }

    private fun removeSkippedLinks() {
        val keep = Batch.check(batchLinks).filter { it.problem == null }.map { it.text }
        batchLinks.clear()
        batchLinks.addAll(keep)
        linksChanged()
    }

    private fun confirmClearLinks() {
        if (batchLinks.isEmpty()) return
        overlay.dialog(
            Panels.confirm(
                kit, "Clear all links?", "This empties the list. Downloads you already started are not affected.",
                "Cancel", "Clear", { overlay.close() }
            ) {
                overlay.close()
                batchLinks.clear()
                linksChanged()
            }
        )
    }

    /** Queues every ready link and opens Downloads. DownloadService starts them together (up to MAX_PARALLEL at a time). */
    private fun startBatch() {
        val ready = Batch.check(batchLinks).filter { it.problem == null }.map { it.text }
        if (ready.isEmpty()) return
        hideKeyboard()
        Jobs.addAll(ready.map { batchJob(it) })
        batchLinks.clear()
        linksChanged()
        askNotifications()
        DownloadService.kick(this)
        showDownloads()
        toast(if (ready.size == 1) "1 link added" else "${ready.size} links added")
    }

    /** A video link is looked at by yt-dlp later (auto); an ordinary file (zip, apk, pdf ...) is fetched as it is. */
    private fun batchJob(url: String): Job {
        val name = if (Batch.isPlainFile(url)) Direct.safeName(Uri.decode(Batch.fileName(url))) else null
        val spec = if (name == null) pageSpec(url).copy(auto = true)
        else DownloadSpec(url, userAgent = CookieStore.userAgentFor(applicationContext, url), fileName = name, direct = true)
        return Job(
            id = UUID.randomUUID().toString(), title = name ?: short(url), thumb = null, spec = spec, page = url,
            sizes = emptyMap(), parts = 1
        )
    }

    // ---------- navigation ----------

    /**
     * Runs submit with the box's text when the keyboard's Go / Search / Send / Done / Next
     * button is pressed, or Enter on a keyboard that sends a plain Enter key instead.
     */
    private fun onSubmit(box: EditText, submit: (String) -> Unit) {
        box.setOnEditorActionListener { v, actionId, event ->
            val enter = event != null &&
                    (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
            when {
                enter -> {
                    // Act on key-down only; swallow key-up too so focus doesn't jump around
                    if (event!!.action == KeyEvent.ACTION_DOWN) submit(v.text.toString())
                    true
                }
                actionId in goActions -> {
                    submit(v.text.toString())
                    true
                }
                else -> false
            }
        }
    }

    /** Opens exactly what was typed. Never touches the clipboard. */
    private fun openTyped(text: String) {
        val url = target(text)
        if (url == null) {
            warn("Type a link or search words first")
            return
        }
        openBrowser(url, sniffing = true)
    }

    /** The link in typed text, used exactly as typed. Null if the text is not a link. */
    private fun typedLink(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (fullLink.matches(text)) return text
        return asAddress(text)
    }

    /** A typed link opens that exact page; anything else becomes a web search. */
    private fun target(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return typedLink(text) ?: (engine().base + Uri.encode(text))
    }

    private fun short(url: String) = url.substringAfter("://").removePrefix("www.").trimEnd('/')

    /** Back on the first page of the browser: go home, but keep the page so "Forward" can reopen it. */
    private fun backToHome(current: Browser) {
        val page = current.address
        goHome()
        forwardPage = page.takeIf { it.startsWith("http") }
    }

    private fun goHome() {
        overlay.close()
        browser?.destroy()
        browser = null
        browserArea.removeAllViews()
        show(Screen.HOME)
    }

    private fun showDownloads() {
        if (screen != Screen.DOWNLOADS) beforeDownloads = screen
        show(Screen.DOWNLOADS)
    }

    private fun openBrowser(url: String, sniffing: Boolean) {
        overlay.close()
        forwardPage = null
        browser?.destroy()
        browserArea.removeAllViews()
        val app = applicationContext
        val session = Browser(
            this, sniffing, desktopOn(),
            onAddress = { address ->
                val box = addressBox
                if (screen == Screen.BROWSER && box != null && !box.hasFocus()) box.setText(short(address))
                refreshShield()
            },
            onVisit = { page, title -> History.record(app, page, title) },
            downloadPage = { downloadPage() },
            downloadItem = { check(request(it)) },
            downloadFile = { startFileDownload(it) }
        )
        browser = session
        session.attach(browserArea, kit)
        show(Screen.BROWSER)
        session.load(url)
    }

    /** Downloads exactly the link in the search box. Never touches the clipboard. */
    private fun downloadTyped(text: String) {
        val url = typedLink(text)
        if (url == null) {
            warn(if (text.isBlank()) "Type or paste a link first" else "That doesn't look like a link")
            return
        }
        check(Request(pageSpec(url), url))
    }

    private fun askShared(url: String) {
        overlay.dialog(
            Panels.message(
                kit, "Shared link", short(url).take(120),
                Triple("Open", false) { openBrowser(url, sniffing = true) },
                Triple("Download", false) { check(Request(pageSpec(url), url)) }
            )
        )
    }

    // ---------- checking a video and choosing quality ----------

    private fun request(item: PanelItem, background: Boolean = false): Request {
        val f = item.found
        val title = item.title.takeIf { it != "Untitled video" }
        val spec = DownloadSpec(
            url = f.url,
            userAgent = f.userAgent ?: browser?.web?.settings?.userAgentString,
            referer = f.referer, origin = f.origin, fileName = title,
            // What the page set for exactly this address; the same Found, so never another video's
            headers = f.headers
        )
        val stream = f.kind == LinkKind.HLS || f.kind == LinkKind.DASH
        return Request(
            spec, f.page, item.title, item.image, f.duration, protection = f.protection,
            drmSignal = f.protection == null && f.drmRequested && stream,
            background = background
        )
    }

    /**
     * A page link goes to yt-dlp as it is, with no Referer (the browser sends none for the page itself).
     * Ordinary sites also get the browser name tag the in-app browser used there; the five platform
     * sites get none (userAgentFor returns null for them).
     */
    private fun pageSpec(url: String): DownloadSpec =
        DownloadSpec(url, userAgent = CookieStore.userAgentFor(applicationContext, url))

    /** True when yt-dlp says the page has no video it can find, or the site is not supported. */
    private fun noVideoFound(error: Throwable): Boolean {
        val text = (error.message ?: "").lowercase()
        return noVideoSigns.any { it in text }
    }

    /** "Download video": the open page goes to yt-dlp first. The videos the browser saw are only the fallback (see showProblem). */
    private fun downloadPage() {
        val session = browser ?: return
        val page = session.web.url?.takeIf { it.startsWith("http") } ?: session.address
        if (!page.startsWith("http")) return
        check(Request(pageSpec(page), page, pageLink = true))
    }

    private fun cancelCheck() {
        stopHidden()
        val id = runningCheck ?: return
        runningCheck = null
        thread { Engine.cancel(id) }
    }

    private fun check(request: Request) {
        hideKeyboard()
        cancelCheck()
        overlay.sheet(Panels.checking(kit) { overlay.close() }) { cancelCheck() }
        val id = "check-${++checkNumber}"
        runningCheck = id
        val app = applicationContext
        thread {
            var cookies: java.io.File? = null
            val result: Result<VideoCheck> = try {
                if (Engine.checkProtection(request.spec, request.protection, request.drmSignal) == Protection.DRM) throw DrmException()
                cookies = CookieStore.export(app, listOf(request.page, request.spec.url))
                val spec = request.spec.copy(cookieFile = cookies?.absolutePath)
                Result.success(Engine.withRetry(app, { runningCheck != id }) {
                    Qualities.parse(Engine.infoJson(spec, id), request.duration)
                })
            } catch (e: Throwable) {
                Result.failure(e)
            } finally {
                cookies?.delete()
            }
            handler.post {
                // Ignore results of closed or replaced checks
                if (runningCheck != id || isDestroyed) return@post
                runningCheck = null
                result.fold({ showQualities(request, it) }, { showProblem(request, it) })
            }
        }
    }

    private fun showProblem(request: Request, error: Throwable) {
        val problem = Errors.explain(error.message ?: error.javaClass.simpleName)
        // A pasted page link that the site blocks for yt-dlp: let a hidden browser find the video instead
        if (problem.short == SITE_BLOCKED && !request.background && !request.pageLink &&
            request.spec.url == request.page && request.page.startsWith("http")
        ) {
            startBackground(request, problem)
            return
        }
        val session = if (request.pageLink) browser else null
        if (session != null && noVideoFound(error)) {
            // The page itself gave no video: use what the browser saw while the page loaded
            val only = session.onlyVideo
            if (only != null) {
                check(this.request(only))
                return
            }
            // Several videos: open the existing video list and let the person pick
            if (session.foundCount > 1 && session.raisePanel()) {
                overlay.close()
                return
            }
        }
        // Any other problem is shown as it is. With videos in the list, the list is still a way out.
        val hint = if (session != null && session.foundCount > 0) "\n\nOr drag the panel up and pick the video from the list." else ""
        overlay.sheet(Panels.problem(kit, problem.long + hint, { overlay.close() }) { check(request) })
    }

    // ---------- the hidden browser ----------

    private fun stopHidden() {
        hiddenTick?.let { handler.removeCallbacks(it) }
        hiddenTick = null
        val session = hidden
        hidden = null
        session?.destroy()
        hiddenHost?.let { (it.parent as? ViewGroup)?.removeView(it) }
        hiddenHost = null
    }

    /**
     * yt-dlp can't read this page (the site wants a real browser), so a real browser does it, out of sight:
     * the page loads in a hidden copy of the Search browser. The "checking" sheet stays on screen meanwhile.
     * When the video's stream shows up, it goes through the normal check and the person gets the usual quality
     * sheet. If several videos show up, the visible browser opens so the person can pick. If nothing shows up in
     * [BACKGROUND_LIMIT], the normal "site blocked the app" message is shown.
     */
    private fun startBackground(original: Request, problem: Problem) {
        stopHidden()
        val url = original.page
        val owner = this
        val host = object : FrameLayout(owner) {
            // The hidden page must never take a touch away from the real screen
            override fun dispatchTouchEvent(ev: MotionEvent?): Boolean = false
        }
        host.alpha = 0.01f
        host.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        root.addView(host, 0, FrameLayout.LayoutParams(-1, -1))
        val session = Browser(
            this, true, desktopOn(),
            onAddress = { },
            onVisit = { _, _ -> },          // hidden visits stay out of History
            downloadPage = { },
            downloadItem = { },
            downloadFile = { }
        )
        session.attach(host, kit)
        hidden = session
        hiddenHost = host
        session.resume()
        session.load(url)
        android.util.Log.i("StreamSniffer", "background: looking for the video in a hidden page: ${url.substringBefore('?')}")

        val started = SystemClock.uptimeMillis()
        var firstSeen = 0L
        var fromPage: String? = null
        var round = 0
        val tick = object : Runnable {
            override fun run() {
                if (hidden !== session) return   // stopped or replaced
                val now = SystemClock.uptimeMillis()
                round++
                if (firstSeen == 0L && session.foundCount > 0) firstSeen = now

                // 1. The browser saw a video stream load, the same way the Search list finds them
                if (firstSeen != 0L && now - firstSeen >= 2500) {
                    val only = session.onlyVideo
                    if (only != null) {
                        android.util.Log.i("StreamSniffer", "background: video found by the browser")
                        val next = this@MainActivity.request(only, background = true)
                        stopHidden()
                        this@MainActivity.check(next)
                    } else {
                        android.util.Log.i("StreamSniffer", "background: several videos found, opening the browser")
                        stopHidden()
                        overlay.close()
                        toast("Several videos found. Pick one from the list")
                        openBrowser(url, sniffing = true)
                    }
                    return
                }

                // 2. The page's own data names a stream (for players that wait for Play)
                if (round % 2 == 0 && fromPage == null) {
                    session.web.evaluateJavascript(FIND_STREAMS) { result ->
                        if (hidden === session) fromPage = firstStream(result)
                    }
                }
                val stream = fromPage
                if (stream != null && firstSeen == 0L && now - started >= 4000) {
                    android.util.Log.i("StreamSniffer", "background: video address found in the page data")
                    val page = session.web.url?.takeIf { it.startsWith("http") } ?: url
                    val title = session.web.title?.trim()?.takeIf { it.isNotEmpty() }
                    val spec = DownloadSpec(
                        url = stream, userAgent = session.userAgent, referer = page,
                        origin = siteOrigin(page), fileName = title
                    )
                    val next = Request(spec, page, title = title, background = true)
                    stopHidden()
                    this@MainActivity.check(next)
                    return
                }

                // 3. Nothing found in time: the normal message
                if (now - started >= BACKGROUND_LIMIT) {
                    android.util.Log.i("StreamSniffer", "background: nothing found")
                    stopHidden()
                    overlay.sheet(Panels.problem(kit, problem.long, { overlay.close() }) { this@MainActivity.check(original) })
                    return
                }
                handler.postDelayed(this, 1000)
            }
        }
        hiddenTick = tick
        handler.postDelayed(tick, 1000)
    }

    /** The first stream address in the script's answer (a JSON list inside a string). A "master" playlist comes first. */
    private fun firstStream(result: String?): String? {
        if (result == null) return null
        return try {
            val text = JSONTokener(result).nextValue() as? String ?: return null
            val list = JSONArray(text)
            val all = (0 until list.length()).map { list.getString(it) }
            all.firstOrNull { it.contains("master", ignoreCase = true) } ?: all.firstOrNull()
        } catch (e: Exception) {
            null
        }
    }

    private fun siteOrigin(page: String): String? = try {
        val u = java.net.URL(page)
        "${u.protocol}://${u.authority}"
    } catch (e: Exception) {
        null
    }

    private fun showQualities(request: Request, result: VideoCheck) {
        val title = request.title ?: result.title ?: "Untitled video"
        val length = result.duration?.let { Fmt.duration(it) + " · " } ?: ""
        val several = if (result.count > 1) "${result.count} videos · " else ""
        overlay.sheet(
            Panels.quality(kit, title, "$several${length}choose quality", result.video, result.audio,
                { overlay.close() }) { choice -> startDownload(request, result, title, choice) }
        )
    }

    private fun startDownload(request: Request, result: VideoCheck, title: String, choice: Choice) {
        overlay.close()
        val spec = request.spec.copy(selector = choice.selector, sortRes = choice.sortRes, audioOnly = choice.audioOnly)
        val parts = if (result.count > 1) result.count else maxOf(1, choice.parts.size)
        val busy = Jobs.activeCount() >= DownloadService.MAX_PARALLEL
        Jobs.add(
            Job(
                id = UUID.randomUUID().toString(), title = title, thumb = request.thumb ?: result.thumbnail,
                spec = spec, page = request.page, sizes = choice.parts, parts = parts
            )
        )
        askNotifications()
        DownloadService.kick(this)
        toast(if (busy) "Added to the queue" else "Download started")
    }

    /**
     * A web page served a file (a Download button or link). It starts downloading at once, like in any browser:
     * no quality sheet. It goes through the same list, notification and download folder as every other download.
     */
    private fun startFileDownload(offer: FileOffer) {
        val scheme = offer.url.substringBefore(':').lowercase()
        if (scheme != "http" && scheme != "https") {
            // blob: and data: files only exist inside the page; the app cannot ask the site for them
            val inside = scheme == "blob" || scheme == "data"
            overlay.dialog(
                Panels.message(
                    kit, "Can't download this file",
                    if (inside) "This website builds the file inside the page, so the app can't download it the usual way. " +
                            "Try another download button or link on the site."
                    else "The app can only download links that start with http or https.",
                    Triple("OK", false) { overlay.close() }
                )
            )
            return
        }
        val name = Direct.safeName(offer.fileName)
        val spec = DownloadSpec(
            url = offer.url, userAgent = offer.userAgent, referer = offer.page, origin = offer.origin,
            fileName = name, direct = true
        )
        val busy = Jobs.activeCount() >= DownloadService.MAX_PARALLEL
        Jobs.add(
            Job(
                id = UUID.randomUUID().toString(), title = name, thumb = null, spec = spec, page = offer.page,
                sizes = if (offer.length > 0) mapOf("file" to offer.length) else emptyMap(), parts = 1
            )
        )
        askNotifications()
        DownloadService.kick(this)
        toast(if (busy) "Added to the queue" else "Download started")
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
    }

    // ---------- downloads screen ----------

    private fun refreshJobs() {
        val count = Jobs.activeCount()
        badge?.let {
            it.text = count.toString()
            it.visibility = if (count > 0) View.VISIBLE else View.GONE
        }
        downloads?.update(Jobs.all())
    }

    private fun jobAction(shown: Job) {
        val job = Jobs.get(shown.id) ?: return
        when (job.state) {
            State.RUNNING, State.QUEUED -> DownloadService.cancel(job.id)
            State.SAVED -> openFile(job)
            State.FAILED, State.CANCELLED -> retry(job)
        }
    }

    private fun retry(job: Job) {
        Jobs.change(job.id) { it.copy(state = State.QUEUED, percent = 0, status = "Waiting in queue", detail = "", attempt = 0, retryNote = "") }
        askNotifications()
        DownloadService.kick(this)
    }

    private fun jobTapped(shown: Job) {
        val job = Jobs.get(shown.id) ?: return
        when (job.state) {
            State.SAVED -> openFile(job)
            State.FAILED -> overlay.dialog(
                Panels.message(
                    kit, job.title, job.detail,
                    Triple("Remove", true) { Jobs.remove(job.id); overlay.close() },
                    Triple("Close", false) { overlay.close() },
                    Triple("Retry", false) { overlay.close(); retry(job) }
                )
            )
            else -> Unit
        }
    }

    /** A row was swiped away: only the list entry goes, the saved file stays on the phone. */
    private fun jobSwiped(shown: Job) {
        Jobs.remove(shown.id)
    }

    /** The Downloads screen: back arrow, title and the 3-dot menu in the top bar, the list below. */
    private fun fillDownloads() {
        val k = kit
        topBar.addView(k.iconButton(Icon.BACK, "Back") { downloadsBack() })
        val title = k.text("Downloads", 19, k.p.text, 700)
        downloadsTitle = title
        topBar.addView(title, k.grow(left = 4))
        topBar.addView(k.iconButton(Icon.MORE, "Menu") { showDownloadsMenu() })
        val view = DownloadsView(k, ::jobAction, ::jobTapped, ::jobSwiped, ::downloadsSelectionChanged)
        downloads = view
        content.addView(view.view)
        view.update(Jobs.all())
        browser?.pause()
    }

    /** The arrow and the system Back: first ends selecting, then leaves the Downloads screen. */
    private fun downloadsBack() {
        if (downloads?.exitSelection() != true) closeDownloads()
    }

    private fun closeDownloads() {
        show(if (browser != null) beforeDownloads else Screen.HOME)
    }

    /** The title says how many are selected; it rises into place each time the number changes. */
    private fun downloadsSelectionChanged() {
        val view = downloads ?: return
        val title = downloadsTitle ?: return
        val text = if (view.selecting) "${view.selectedCount} selected" else "Downloads"
        if (title.text.toString() == text) return
        title.text = text
        Motion.rise(title, 6f, ms = Motion.BASE)
    }

    /** The 3-dot menu of the Downloads screen: Select All and Delete. */
    private fun showDownloadsMenu() {
        val view = downloads ?: return
        val total = view.selectableCount
        val chosen = view.selectedCount
        val allLine = when {
            total == 0 -> "Nothing to select"
            chosen == total -> "All selected"
            total == 1 -> "1 item"
            else -> "$total items"
        }
        overlay.menu(
            Panels.menu(
                kit, listOf(
                    listOf(
                        Panels.MenuItem(Icon.CHECK, "Select All", allLine, total > 0 && chosen < total) {
                            overlay.close()
                            view.selectAll()
                        },
                        Panels.MenuItem(
                            Icon.TRASH, "Delete", if (chosen == 0) "Select items first" else "$chosen selected", chosen > 0
                        ) { askDelete() }
                    )
                )
            )
        )
    }

    /** "Delete N items?": list only, files too, or cancel. */
    private fun askDelete() {
        val ids = downloads?.selectedIds().orEmpty()
        if (ids.isEmpty()) {
            overlay.close()
            return
        }
        overlay.dialog(
            Panels.deleteChoice(
                kit, ids.size,
                cancel = { overlay.close() },
                listOnly = { overlay.close(); deleteSelected(ids, files = false) },
                withFiles = { overlay.close(); deleteSelected(ids, files = true) }
            )
        )
    }

    /**
     * Takes the chosen downloads off the list. With files = true the saved files are deleted first (in the background);
     * a file that Android refuses to delete keeps its entry, so nothing is lost without the user knowing.
     */
    private fun deleteSelected(ids: List<String>, files: Boolean) {
        if (!files) {
            removeFromList(ids)
            toast(if (ids.size == 1) "Removed from list" else "${ids.size} removed from list")
            return
        }
        val app = applicationContext
        val targets = ids.mapNotNull { id -> Jobs.get(id)?.let { id to it.uri } }
        Thread {
            val gone = ArrayList<String>()
            targets.forEach { (id, uri) -> if (Output.delete(app, uri)) gone.add(id) }
            handler.post {
                removeFromList(gone)
                val failed = targets.size - gone.size
                toast(
                    when {
                        failed == 0 -> if (gone.size == 1) "File deleted" else "${gone.size} files deleted"
                        gone.isEmpty() -> "Couldn't delete the files"
                        else -> "${gone.size} deleted, $failed couldn't be deleted"
                    }
                )
            }
        }.start()
    }

    /** The rows close up one after the other, then the entries are taken off the list. */
    private fun removeFromList(ids: List<String>) {
        if (ids.isEmpty()) return
        val view = downloads
        if (view == null) Jobs.removeAll(ids) else view.dismiss(ids) { Jobs.removeAll(ids) }
    }

    private fun openFile(job: Job) {
        val uri = job.uri?.let { Uri.parse(it) } ?: return
        try {
            contentResolver.openFileDescriptor(uri, "r")!!.close()
        } catch (e: Exception) {
            toast("The file was moved or deleted")
            return
        }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, job.mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            toast("No app can open this file")
        }
    }

    // ---------- menu ----------

    private fun showMenu() {
        hideKeyboard()
        // Loads the saved Adblocker state, so the line under "Adblocker" is right
        Adblock.start(applicationContext)
        val sites = CookieStore.uploadedSites(this)
        val logins = CookieStore.hasBrowserCookies()
        val cookieText = when {
            sites > 0 -> "Uploaded: ${plural(sites)}" + if (logins) " + browser" else ""
            logins -> "From the app browser"
            else -> "No cookies added"
        }
        val ahead = forwardTarget()
        overlay.menu(
            Panels.menu(
                kit, listOf(
                    listOf(
                        Panels.MenuItem(
                            Icon.FORWARD, "Forward",
                            if (ahead != null) site(ahead) else "No page ahead", ahead != null
                        ) { goForward() },
                        Panels.MenuItem(Icon.HISTORY, "History", "Pages you visited", true) { showHistory() },
                        Panels.MenuItem(Icon.DESKTOP, "Desktop site", "", true, switchOn = desktopOn()) { toggleDesktop() }
                    ),
                    listOf(
                        Panels.MenuItem(Icon.SUN, "Theme", themeSummary(), true) { showTheme() },
                        Panels.MenuItem(Icon.SEARCH, "Search engine", engine().label, true) { nextEngine() },
                        Panels.MenuItem(Icon.SHIELD, "Adblocker", Adblock.summary(), true) { showAdblock() }
                    ),
                    listOf(
                        Panels.MenuItem(
                            Icon.UPLOAD, "Upload cookies",
                            if (sites > 0) "Add or update sites" else "For both paste options", true
                        ) { pickCookies() },
                        Panels.MenuItem(Icon.TRASH, "Clear cookies", cookieText, sites > 0 || logins) { confirmClear() }
                    ),
                    listOf(
                        Panels.MenuItem(Icon.SETTINGS, "Settings", "Saving format & app options", true) { showSettings() }
                    )
                )
            )
        )
    }

    // ---------- forward, desktop site, history ----------

    /** Where "Forward" would go: the next page of the open page, or the page you left with Back from the first page. */
    private fun forwardTarget(): String? = when (screen) {
        Screen.BROWSER -> browser?.forwardAddress()
        Screen.HOME -> forwardPage
        else -> null
    }

    /** Just the site of an address, e.g. video.example.com */
    private fun site(url: String) = short(url).substringBefore('/').substringBefore('?').substringBefore('#')

    private fun goForward() {
        overlay.close()
        val current = browser
        val page = forwardPage
        when {
            screen == Screen.BROWSER && current != null -> current.goForward()
            screen == Screen.HOME && page != null -> openBrowser(page, sniffing = true)
        }
    }

    private fun desktopOn(): Boolean = Prefs.of(this).getInt(DESKTOP, 0) == 1

    /** Flips "Desktop site", reloads the open page that way, and then lets the menu close. */
    private fun toggleDesktop() {
        val on = !desktopOn()
        Prefs.of(this).edit().putInt(DESKTOP, if (on) 1 else 0).apply()
        browser?.setDesktop(on)
        // A moment later, so the switch can be seen sliding
        val shown = overlay.layer.getChildAt(0)
        handler.postDelayed({
            if (overlay.open && overlay.layer.getChildAt(0) === shown) overlay.close()
        }, 220)
    }

    /** The search site used when you type words instead of a link. */
    private fun engine(): SearchEngine =
        SearchEngine.values().getOrElse(Prefs.of(this).getInt(ENGINE, 0)) { SearchEngine.GOOGLE }

    /** Switches to the next search site and shows the menu again, so the new name can be seen. */
    private fun nextEngine() {
        Prefs.of(this).edit().putInt(ENGINE, engine().next().ordinal).apply()
        sounds.play(popSound, 1f, 1f, 1, 0, 1f)
        showMenu()
    }

    private fun showHistory() {
        overlay.close()
        if (screen != Screen.HISTORY) beforeHistory = screen
        show(Screen.HISTORY)
    }

    private fun closeHistory() {
        show(if (browser != null) beforeHistory else Screen.HOME)
    }

    /** The History screen: back arrow, title, search and the dustbin in the top bar, the list below. */
    private fun fillHistory() {
        val k = kit
        topBar.addView(k.iconButton(Icon.BACK, "Back") { closeHistory() })
        topBar.addView(k.text("History", 19, k.p.text, 700), k.grow(left = 4))
        topBar.addView(k.iconButton(Icon.SEARCH, "Search history") { history?.toggleSearch() })
        // The dustbin: its lid flicks open as the "Clear history?" question appears
        val bin = k.iconButton(Icon.TRASH, "Clear history") {
            (trash?.drawable as? IconDrawable)?.let { Motion.flick(it) }
            confirmClearHistory()
        }
        trash = bin
        topBar.addView(bin)
        val view = HistoryView(k, ::historyOpen, ::historyRemove)
        history = view
        content.addView(view.view)
        view.update(History.all(this))
        refreshTrash(animate = false)
        browser?.pause()
    }

    /** The dustbin is dimmed and switched off while there is no history to clear. */
    private fun refreshTrash(animate: Boolean = true) {
        val bin = trash ?: return
        Motion.enable(bin, History.all(this).isNotEmpty(), animate)
    }

    // ---------- settings ----------

    private fun showSettings() {
        overlay.close()
        if (screen != Screen.SETTINGS) beforeSettings = screen
        show(Screen.SETTINGS)
    }

    private fun closeSettings() {
        show(if (browser != null) beforeSettings else Screen.HOME)
    }

    /** What Settings > Saving files format is set to (default to Keep original codec). */
    private fun saveFormat(): SaveFormat = SaveFormat.of(Prefs.of(this).getInt(SaveFormat.PREF, SaveFormat.ORIGINAL.ordinal))

    /** The Settings screen: back arrow and title in the top bar, the rows below. */
    private fun fillSettings() {
        val k = kit
        topBar.addView(k.iconButton(Icon.BACK, "Back") { closeSettings() })
        topBar.addView(k.text("Settings", 19, k.p.text, 700), k.grow(left = 4))
        val view = SettingsView(k)
        view.heading("DOWNLOADS")
        view.row(Icon.FILE_VIDEO, "Saving files format", { Panels.formatSummary(saveFormat()) }) { showSaveFormat() }
        view.row(Icon.FOLDER, "Download location", { Output.folderName(this) }) { showLocation() }
        view.row(Icon.BELL, "Notification settings", { "Alerts for finished downloads" }) { openNotificationSettings() }
        view.heading(getString(R.string.retry_section_other))
        view.row(Icon.RELOAD, getString(R.string.retry_title), { Retry.summary(this) }) { showRetry() }
        settings = view
        content.addView(view.view)
        browser?.pause()
    }

    private fun showRetry() {
        overlay.close()
        show(Screen.RETRY)
    }

    /** Back goes to Settings. Not through showSettings(), so the screen before Settings is not forgotten. */
    private fun closeRetry() {
        show(Screen.SETTINGS)
    }

    /** The "Retry failed downloads" screen: back arrow and title in the top bar, the cards below. */
    private fun fillRetry() {
        val k = kit
        topBar.addView(k.iconButton(Icon.BACK, getString(R.string.action_back)) { closeRetry() })
        topBar.addView(k.text(getString(R.string.retry_title), 19, k.p.text, 700), k.grow(left = 4))
        content.addView(RetryView(k).view)
        browser?.pause()
    }

    /** The choice is only kept when Done is tapped. It is read again whenever a download starts (DownloadService). */
    private fun showSaveFormat() {
        overlay.sheet(
            Panels.saveFormat(kit, saveFormat(), { overlay.close() }) { choice ->
                Prefs.of(this).edit().putInt(SaveFormat.PREF, choice.ordinal).apply()
                overlay.close()
                settings?.refresh()
            }
        ) { settings?.refresh() }
    }

    /** Opens Android's own notification page for this app, where alerts can be switched on or off. */
    private fun openNotificationSettings() {
        val page = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        try { startActivity(page) } catch (e: Exception) { toast("Couldn't open notification settings") }
    }

    /** Opens a page from the list. With a page already open it loads in that same tab, so Back returns to it. */
    private fun historyOpen(entry: HistoryEntry) {
        hideKeyboard()
        val current = browser
        if (current != null && beforeHistory == Screen.BROWSER) {
            show(Screen.BROWSER)
            current.load(entry.url)
        } else {
            openBrowser(entry.url, sniffing = true)
        }
    }

    private fun historyRemove(entry: HistoryEntry) {
        History.remove(this, entry.id)
        history?.update(History.all(this))
        refreshTrash()
    }

    private fun confirmClearHistory() {
        if (History.all(this).isEmpty()) {
            toast("History is already empty")
            return
        }
        overlay.dialog(
            Panels.confirm(
                kit, "Clear history?",
                "This removes every page you visited from this device. Downloads and cookies stay as they are.",
                "Cancel", "Clear history", { overlay.close() }
            ) {
                overlay.close()
                History.clear(this)
                history?.clearAnimated()
                refreshTrash()
                toast("History cleared")
            }
        )
    }

    private fun plural(sites: Int) = if (sites == 1) "1 site" else "$sites sites"

    private fun showLocation() {
        overlay.sheet(
            Panels.location(kit, Output.folderName(this), Output.folderDetail(this), { pickFolder() }) {
                Output.setFolder(this, null)
                showLocation()
            }
        ) { settings?.refresh() }
    }

    private fun showTheme() {
        val oldColor = colorChoice()
        overlay.dialog(
            Panels.theme(
                kit, Prefs.of(this).getInt(THEME, 2), oldColor, systemDark(),
                // While the screen is fading into the new look, the dialog cannot be closed by hand
                { if (!themeSwitching) overlay.close() }
            ) { mode, color ->
                if (!themeSwitching) {
                    val wasDark = isDark()
                    Prefs.of(this).edit().putInt(THEME, mode).putInt(COLOR, color).apply()
                    // When the light or dark look, or the colour theme, is different, the whole screen fades into the
                    // new look. The dialog is part of the picture that fades away, so it is not closed first.
                    if (isDark() != wasDark || color != oldColor) rebuildWithFade(wasDark) else overlay.close()
                }
            }
        )
    }

    /**
     * Switches between light and dark with one smooth cross-fade. A picture of the screen as it is now stays on top
     * while the new screen is built underneath, then the picture fades away. The status and navigation bars glide to
     * the new colour at the same time, and their icons change half way through.
     */
    private fun rebuildWithFade(wasDark: Boolean) {
        if (themeSwitching) return
        themeSwitching = true
        val oldBg = kit.p.bg
        // A short pause first, so the little pop of the Apply button is seen before the screen starts to fade
        handler.postDelayed({ snapshotWindow { picture ->
            if (isFinishing || isDestroyed) {
                themeSwitching = false
                return@snapshotWindow
            }
            buildUi()
            glideBars(oldBg, kit.p.bg, wasDark, kit.p.dark)
            if (picture == null) {
                // No picture could be taken: the new screen fades in over the gliding background colour instead
                root.alpha = 0f
                Motion.animate(root, THEME_FADE, THEME_CURVE, THEME_HOLD).alpha(1f).withEndAction { themeSwitching = false }.start()
                return@snapshotWindow
            }
            val decor = window.decorView as ViewGroup
            val cover = ImageView(this).apply {
                setImageBitmap(picture)
                scaleType = ImageView.ScaleType.FIT_XY
                isClickable = true   // taps wait until the fade is over
            }
            decor.addView(cover, FrameLayout.LayoutParams(-1, -1))
            Motion.animate(cover, THEME_FADE, THEME_CURVE, THEME_HOLD).alpha(0f).withEndAction {
                decor.removeView(cover)
                picture.recycle()
                themeSwitching = false
            }.start()
        } }, APPLY_PAUSE)
    }

    /** A picture of the whole window as it looks now, or null when one cannot be taken. */
    private fun snapshotWindow(done: (Bitmap?) -> Unit) {
        val decor = window.decorView
        if (decor.width <= 0 || decor.height <= 0) {
            done(null)
            return
        }
        val bitmap = try {
            Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            done(null)
            return
        }
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                // Copies what is really on screen, including a web page or a video
                PixelCopy.request(window, bitmap, PixelCopy.OnPixelCopyFinishedListener { result ->
                    done(if (result == PixelCopy.SUCCESS) bitmap else null)
                }, handler)
            } catch (e: IllegalArgumentException) {
                done(null)
            }
        } else {
            decor.draw(Canvas(bitmap))
            done(bitmap)
        }
    }

    /**
     * buildUi() has already switched the bars to the new theme. This takes the old colours back, glides the window
     * background and the status and navigation bars to the new ones, and changes their icons half way.
     */
    @Suppress("DEPRECATION")
    private fun glideBars(from: Int, to: Int, wasDark: Boolean, nowDark: Boolean) {
        val decor = window.decorView
        fun paint(color: Int) {
            decor.setBackgroundColor(color)
            if (Build.VERSION.SDK_INT < 35) {
                window.statusBarColor = color
                window.navigationBarColor = color
            }
        }
        paint(from)
        barIcons(wasDark)
        handler.postDelayed({ if (!isDestroyed) barIcons(nowDark) }, THEME_HOLD + THEME_FADE / 2)
        ValueAnimator.ofObject(ArgbEvaluator(), from, to).apply {
            duration = THEME_FADE
            startDelay = THEME_HOLD
            interpolator = THEME_CURVE
            addUpdateListener { paint(it.animatedValue as Int) }
            start()
        }
    }

    /** The Adblocker sheet. With a page open it also has "Don't block on this site" and can reload the page. */
    private fun showAdblock() {
        hideKeyboard()
        Adblock.start(applicationContext)
        overlay.sheet(
            AdblockSheet(kit, openHost(), { overlay.close() }, ::toast, { spin(reloadButton); browser?.web?.reload() }, { refreshShield() })
        ) { refreshShield() }
    }

    /** The site of the open page without "www.", or null on the home screen. */
    private fun openHost(): String? {
        if (screen != Screen.BROWSER) return null
        val page = browser?.address ?: return null
        return AdHost.hostOf(page).removePrefix("www.").takeIf { it.isNotEmpty() }
    }

    /** Blue while the page is being protected; grey when paused, off, or switched off for this site. */
    private fun shieldColor(): Int {
        val host = openHost()
        val on = Adblock.mode() == AdMode.ON && (host == null || !Adblock.isExempt(host))
        return if (on) kit.p.accent else kit.p.faint
    }

    private fun refreshShield() {
        shield?.setImageDrawable(IconDrawable(Icon.SHIELD, shieldColor(), kit.dp(18)))
    }

    private fun confirmClear() {
        overlay.dialog(
            Panels.message(
                kit, "Clear cookies?",
                "Your uploaded cookies and app browser logins will be removed. You'll be logged out, " +
                        "and sites that need login may stop downloading.",
                Triple("Cancel", false) { overlay.close() },
                Triple("Clear", true) {
                    overlay.close()
                    WebStorage.getInstance().deleteAllData()
                    CookieStore.clear(this) { toast("Cookies cleared") }
                }
            )
        )
    }

    @Suppress("DEPRECATION")
    private fun pickCookies() {
        overlay.close()
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try { startActivityForResult(pick, PICK_COOKIES) } catch (e: Exception) { toast("No file picker found") }
    }

    @Suppress("DEPRECATION")
    private fun pickFolder() {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FOLDER)
        } catch (e: Exception) {
            toast("No folder picker found")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        // A page's file picker must always get an answer, also when nothing was picked
        if (requestCode == Browser.PICK_UPLOAD) {
            browser?.fileChosen(resultCode, data)
            return
        }
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        try {
            when (requestCode) {
                PICK_COOKIES -> toast("Cookies added: " + plural(CookieStore.upload(this, uri)))
                PICK_FOLDER -> {
                    Output.setFolder(this, uri)
                    showLocation()
                }
            }
        } catch (e: Exception) {
            val title = if (requestCode == PICK_COOKIES) "Upload failed" else "Couldn't use this folder"
            overlay.dialog(
                Panels.message(
                    kit, title, Errors.redact(e.message ?: "Unknown error"),
                    Triple("OK", false) { overlay.close() }
                )
            )
        }
    }

    // ---------- small helpers ----------

    private fun focus(box: EditText) {
        box.requestFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(box, 0)
    }

    /** Spins a button two full turns (used by the reload button). */
    private fun spin(view: View?) {
        val v = view ?: return
        v.animate().cancel()
        v.rotation = 0f
        v.animate().rotation(720f).setDuration(1200).withEndAction { v.rotation = 0f }.start()
    }

    private fun hideKeyboard() {
        val view = currentFocus ?: return
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(view.windowToken, 0)
    }

    /** A message asking the person to fix something: shown like any other, with a short vibration. */
    private fun warn(message: String) {
        toast(message)
        vibrate()
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        if (Build.VERSION.SDK_INT >= 26) {
            vibrator.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            vibrator.vibrate(120)
        }
    }

    /** A short message near the bottom of the screen. */
    private fun toast(message: String) {
        toastView?.let { root.removeView(it) }
        val k = kit
        val view = k.text(message, 13, 0xFFFFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(k.dp(18), k.dp(11), k.dp(18), k.dp(11))
            background = k.shape(if (k.p.dark) 0xFF3A4050.toInt() else 0xFF262B36.toInt(), 22)
            elevation = k.dp(16).toFloat()
        }
        // While a sheet is open the message goes to the top, so it does not cover the sheet
        val top = overlay.open
        // On Home it sits just above "How to use?" and "Batch download", so it does not cover them
        val bottom = if (screen == Screen.HOME) homeBar?.height?.takeIf { it > 0 } ?: k.dp(90) else k.dp(40)
        val params = FrameLayout.LayoutParams(-2, -2, (if (top) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL)
        params.setMargins(k.dp(24), if (top) k.dp(70) else 0, k.dp(24), if (top) 0 else bottom)
        root.addView(view, params)
        toastView = view
        handler.postDelayed({
            (view.parent as? FrameLayout)?.removeView(view)
            if (toastView === view) toastView = null
        }, 2600)
    }
}