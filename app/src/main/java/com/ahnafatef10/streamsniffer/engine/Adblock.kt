package com.ahnafatef10.streamsniffer.engine

import android.content.Context
import android.content.SharedPreferences
import android.webkit.WebResourceResponse
import com.ahnafatef10.streamsniffer.core.AdHost
import com.ahnafatef10.streamsniffer.core.AdMatcher
import com.ahnafatef10.streamsniffer.core.AdParser
import com.ahnafatef10.streamsniffer.core.AdType
import com.ahnafatef10.streamsniffer.core.CosmeticSet
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.text.NumberFormat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class AdMode { ON, PAUSED, OFF }

/**
 * The three switches in the Adblocker sheet. ids are AdGuard filter numbers:
 * 2 Base, 11 Mobile Ads, 3 Tracking Protection, 14 Annoyances.
 */
enum class AdList(val key: String, val label: String, val defaultOn: Boolean, val ids: List<String>) {
    ADS("ads", "Ads", true, listOf("2", "11")),
    TRACKERS("trackers", "Trackers", true, listOf("3")),
    ANNOYANCES("annoyances", "Pop-ups and annoyances", false, listOf("14"))
}

/** What was loaded from the filter lists. Replaced as a whole, never changed. */
private class Loaded(val matcher: AdMatcher, val cosmetic: CosmeticSet, val generic: String)

/**
 * The ad blocker. State (On / Paused / Off), the filter lists and the checks that the
 * browser asks for on every request. All of it is safe to call from any thread.
 */
object Adblock {
    /** Pause with no end: stays paused until the person resumes. */
    const val FOREVER = Long.MAX_VALUE

    // Lists are AdGuard's own, copied once a day to our own GitHub Pages site (the stream-sniffer-lists repository).
    // AdGuard only allows its own server for testing. Change this one line to use another copy of them.
    private const val BASE_URL = "https://ahnafatef10.github.io/stream-sniffer-lists/filters/"
    private const val MAX_AGE = 3L * 24 * 60 * 60 * 1000
    private const val MAX_FILE = 80L * 1024 * 1024

    /** The mode is saved by name. This older key held its position number; it is only read to keep old settings. */
    private const val K_MODE = "ad_mode"
    private const val K_MODE_NAME = "ad_mode_name"
    private const val K_UNTIL = "ad_paused_until"
    private const val K_SITES = "ad_sites"
    private const val K_TOTAL = "ad_total"

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "adblock").apply { isDaemon = true } }
    private val pageCount = AtomicInteger()
    private val totalCount = AtomicLong()

    @Volatile private var app: Context? = null
    @Volatile private var started = false
    @Volatile private var state = AdMode.ON
    @Volatile private var pausedUntil = 0L
    @Volatile private var exempt: Set<String> = emptySet()
    @Volatile private var loaded: Loaded? = null
    /** The last answer of "are ads allowed on this page?", kept as one piece so page and answer can never be mixed up. */
    private class PageAnswer(val lists: Loaded, val page: String, val allowed: Boolean)
    @Volatile private var pageAnswer: PageAnswer? = null

    /** True while the lists are being downloaded. */
    @Volatile var updating = false
        private set

    /** True if the last download did not work (offline, server error). */
    @Volatile var failed = false
        private set

    val blockedOnPage: Int get() = pageCount.get()
    val blockedTotal: Long get() = totalCount.get()
    val ruleCount: Int get() = loaded?.matcher?.ruleCount ?: 0

    // ---------- start ----------

    @Synchronized
    fun start(c: Context) {
        if (started) return
        started = true
        val context = c.applicationContext
        app = context
        val p = Prefs.of(context)
        state = readMode(p)
        pausedUntil = p.getLong(K_UNTIL, 0L)
        exempt = p.getStringSet(K_SITES, emptySet())?.toSet() ?: emptySet()
        totalCount.set(p.getLong(K_TOTAL, 0L))
        // Load what is on disk right away; download only if something is missing or old
        worker.execute {
            reload(context)
            if (state != AdMode.OFF && needsUpdate(context)) {
                if (download(context, false)) reload(context)
            }
        }
    }

    /**
     * The saved mode. It is stored by name (ON, PAUSED, OFF), so reordering AdMode can never change what a user chose.
     * Older versions stored a position number instead: 0 = On, 1 = Paused, 2 = Off. That is read once and replaced
     * the next time the mode is saved. Anything unreadable means On.
     */
    private fun readMode(p: SharedPreferences): AdMode {
        val name = try { p.getString(K_MODE_NAME, null) } catch (e: ClassCastException) { null }
        if (name != null) return try { AdMode.valueOf(name) } catch (e: IllegalArgumentException) { AdMode.ON }
        val old = try { p.getInt(K_MODE, 0) } catch (e: ClassCastException) { 0 }
        return when (old) {
            1 -> AdMode.PAUSED
            2 -> AdMode.OFF
            else -> AdMode.ON
        }
    }

    /** Writes the blocked counter to disk. */
    fun save(c: Context) {
        Prefs.of(c).edit().putLong(K_TOTAL, totalCount.get()).apply()
    }

    // ---------- on / paused / off ----------

    /** The mode right now. A pause that has run out turns back into On here. */
    fun mode(): AdMode {
        val now = System.currentTimeMillis()
        if (state == AdMode.PAUSED && pausedUntil != FOREVER && now >= pausedUntil) {
            val c = app
            if (c != null) setMode(c, AdMode.ON) else state = AdMode.ON
        }
        return state
    }

    fun active(): Boolean = mode() == AdMode.ON

    /** pauseMs: how long a pause lasts, or FOREVER. Only used with AdMode.PAUSED. */
    @Synchronized
    fun setMode(c: Context, next: AdMode, pauseMs: Long = 0L) {
        state = next
        pausedUntil = when {
            next != AdMode.PAUSED -> 0L
            pauseMs == FOREVER -> FOREVER
            else -> System.currentTimeMillis() + pauseMs
        }
        Prefs.of(c).edit().putString(K_MODE_NAME, next.name).remove(K_MODE).putLong(K_UNTIL, pausedUntil).apply()
        // Switching on after a long time off: bring the lists up to date
        if (next == AdMode.ON && (loaded == null || needsUpdate(c))) refresh(c)
    }

    /** Milliseconds of pause left, FOREVER for a pause with no end, 0 if not paused. */
    fun msLeft(): Long {
        if (mode() != AdMode.PAUSED) return 0L
        return if (pausedUntil == FOREVER) FOREVER else maxOf(0L, pausedUntil - System.currentTimeMillis())
    }

    /** The grey line under "Adblocker" in the menu. */
    fun summary(): String = when (mode()) {
        AdMode.ON -> "On · " + NumberFormat.getInstance().format(totalCount.get()) + " blocked"
        AdMode.PAUSED -> {
            val left = msLeft()
            if (left == FOREVER) "Paused" else "Paused · " + ((left + 59_999) / 60_000) + " min left"
        }
        AdMode.OFF -> "Off"
    }

    // ---------- sites and lists ----------

    fun isExempt(host: String): Boolean = exempt.any { AdHost.isSameOrChild(host, it) }

    /** "Don't block on this site". Covers the site's subdomains too. */
    @Synchronized
    fun setExempt(c: Context, host: String, on: Boolean) {
        val h = host.lowercase().removePrefix("www.")
        if (h.isEmpty()) return
        val next = HashSet<String>(exempt)
        if (on) next.add(h) else next.removeAll { AdHost.isSameOrChild(h, it) }
        exempt = next
        Prefs.of(c).edit().putStringSet(K_SITES, next).apply()
    }

    fun listOn(c: Context, list: AdList): Boolean = Prefs.of(c).getBoolean("ad_list_" + list.key, list.defaultOn)

    fun setList(c: Context, list: AdList, on: Boolean) {
        Prefs.of(c).edit().putBoolean("ad_list_" + list.key, on).apply()
        refresh(c)
    }

    private fun wanted(c: Context): List<String> =
        AdList.entries.filter { listOn(c, it) }.flatMap { it.ids }.distinct()

    private fun file(c: Context, id: String) = File(File(c.applicationContext.filesDir, "adblock"), "$id.txt")

    private fun needsUpdate(c: Context): Boolean {
        val now = System.currentTimeMillis()
        return wanted(c).any {
            val f = file(c, it)
            !f.exists() || now - f.lastModified() > MAX_AGE || !looksLikeList(f)
        }
    }

    /** When the oldest list in use was downloaded, or 0 if one is missing. */
    fun updatedAt(c: Context): Long {
        var oldest = Long.MAX_VALUE
        for (id in wanted(c)) {
            val f = file(c, id)
            if (!f.exists()) return 0L
            oldest = minOf(oldest, f.lastModified())
        }
        return if (oldest == Long.MAX_VALUE) 0L else oldest
    }

    /**
     * Downloads lists that are missing or old (all of them if force), then loads them.
     * done runs on a background thread when finished.
     */
    fun refresh(c: Context, force: Boolean = false, done: (() -> Unit)? = null) {
        val context = c.applicationContext
        worker.execute {
            if (force || needsUpdate(context)) download(context, force)
            reload(context)
            done?.invoke()
        }
    }

    private fun download(c: Context, force: Boolean): Boolean {
        updating = true
        var ok = true
        try {
            val now = System.currentTimeMillis()
            for (id in wanted(c)) {
                val f = file(c, id)
                if (!force && f.exists() && now - f.lastModified() <= MAX_AGE && looksLikeList(f)) continue
                if (!fetch(id, f)) ok = false
            }
        } finally {
            failed = !ok
            updating = false
        }
        return ok
    }

    private fun fetch(id: String, target: File): Boolean {
        val tmp = File(target.parentFile, "$id.tmp")
        var http: HttpURLConnection? = null
        var ok = false
        try {
            target.parentFile?.mkdirs()
            val connection = URI(BASE_URL + id + ".txt").toURL().openConnection() as HttpURLConnection
            http = connection
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.setRequestProperty("User-Agent", "StreamSniffer")
            // A Wi-Fi login page or an error page can also come back as 200, but as HTML: never a list
            if (connection.responseCode == 200 && connection.contentType?.lowercase()?.contains("html") != true) {
                var total = 0L
                connection.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_FILE) throw IOException("List is too big")
                            out.write(buf, 0, n)
                        }
                    }
                }
                // A tiny answer is an error page, not a list; and a list must start like one (the old file stays otherwise)
                if (total > 1000 && looksLikeList(tmp)) {
                    ok = tmp.renameTo(target)   // replaces the old file in one step
                    if (!ok) {
                        tmp.copyTo(target, overwrite = true)
                        ok = true
                    }
                }
            }
        } catch (e: Exception) {
            // Offline or the server said no: the old file (if any) stays
        } finally {
            http?.disconnect()
            if (tmp.exists()) tmp.delete()
        }
        return ok
    }

    /**
     * True if the file starts like an ad list: a "! comment" line or a "[Adblock ...]" line (AdGuard lists
     * start with one of them). A Wi-Fi login page or an error page is HTML and starts with "<" instead.
     * Reads only the first 1 KB.
     */
    private fun looksLikeList(f: File): Boolean = try {
        val head = ByteArray(1024)
        val n = f.inputStream().use { it.read(head) }
        val start = if (n > 0) {
            String(head, 0, n, Charsets.UTF_8).trimStart { it == '\uFEFF' || it.isWhitespace() }.lowercase()
        } else ""
        start.startsWith("!") || start.startsWith("[adblock")
    } catch (e: Exception) {
        false
    }

    /** Reads the downloaded lists into memory. Runs on the worker thread. */
    private fun reload(c: Context) {
        val matcher = AdMatcher()
        val cosmetic = CosmeticSet()
        try {
            for (list in AdList.entries) {
                if (!listOn(c, list)) continue
                for (id in list.ids) {
                    val f = file(c, id)
                    if (!f.exists()) continue
                    f.bufferedReader().useLines { lines -> lines.forEach { AdParser.feed(it, matcher, cosmetic) } }
                }
            }
            matcher.seal()
            loaded = Loaded(matcher, cosmetic, JSONObject.quote(cosmetic.generic.joinToString("\n")))
        } catch (e: OutOfMemoryError) {
            loaded = null   // not enough memory for the lists: browse without them
        } catch (e: Exception) {
            // A damaged list file: keep what was loaded before
        }
    }

    // ---------- the checks the browser asks for ----------

    /** True if this request is an ad or tracker and must not be sent. Never blocks the page itself. */
    fun blocks(url: String, pageUrl: String, mainFrame: Boolean, headers: Map<String, String>?): Boolean {
        if (mainFrame || !active()) return false
        val l = loaded ?: return false
        if (!url.startsWith("http")) return false
        val pageHost = AdHost.hostOf(pageUrl)
        if (pageHost.isNotEmpty() && isExempt(pageHost)) return false
        if (pageAllowed(l, pageUrl)) return false
        val lower = url.lowercase()
        if (!l.matcher.isBlocked(lower, pageHost, guessTypes(lower, headers))) return false
        pageCount.incrementAndGet()
        val total = totalCount.incrementAndGet()
        if (total % 25 == 0L) app?.let { Prefs.of(it).edit().putLong(K_TOTAL, total).apply() }
        return true
    }

    /** What the page gets instead of a blocked request: nothing. */
    fun blockedResponse() = WebResourceResponse(
        "text/plain", "utf-8", 403, "Blocked",
        mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0))
    )

    fun newPage() {
        pageCount.set(0)
    }

    private fun pageAllowed(l: Loaded, pageUrl: String): Boolean {
        val known = pageAnswer
        // Valid only for this page and these exact lists (a reload makes new lists, so an old answer is never reused)
        if (known != null && known.lists === l && known.page == pageUrl) return known.allowed
        val allowed = l.matcher.pageAllowed(pageUrl)
        pageAnswer = PageAnswer(l, pageUrl, allowed)
        return allowed
    }

    private fun header(headers: Map<String, String>?, name: String): String? =
        headers?.entries?.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /** WebView does not say what a request is for, so look at its headers and file ending. */
    private fun guessTypes(url: String, headers: Map<String, String>?): Int {
        when (header(headers, "Sec-Fetch-Dest")?.lowercase()) {
            "script", "worker", "sharedworker", "serviceworker" -> return AdType.SCRIPT
            "style" -> return AdType.STYLESHEET
            "image" -> return AdType.IMAGE
            "font" -> return AdType.FONT
            "iframe", "frame", "embed", "object" -> return AdType.SUBDOCUMENT
            "audio", "video", "track" -> return AdType.MEDIA
            "empty" -> return AdType.XHR or AdType.PING or AdType.OTHER
        }
        val path = url.substringBefore('?').substringBefore('#')
        val last = path.substringAfterLast('/')
        val ext = if (last.contains('.')) last.substringAfterLast('.') else ""
        when (ext) {
            "js", "mjs" -> return AdType.SCRIPT
            "css" -> return AdType.STYLESHEET
            "png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico", "bmp" -> return AdType.IMAGE
            "woff", "woff2", "ttf", "otf", "eot" -> return AdType.FONT
            "mp4", "webm", "m3u8", "mpd", "m4s", "ts", "mp3", "m4a", "aac", "ogg", "mov", "flv" -> return AdType.MEDIA
            "html", "htm" -> return AdType.SUBDOCUMENT
        }
        val accept = header(headers, "Accept")?.lowercase() ?: ""
        if (accept.contains("text/css")) return AdType.STYLESHEET
        if (accept.startsWith("image/")) return AdType.IMAGE
        if (accept.contains("text/html")) return AdType.SUBDOCUMENT
        if (header(headers, "Range") != null) return AdType.MEDIA
        return AdType.UNSURE
    }

    // ---------- hiding ad boxes ----------

    private const val SCRIPT_HEAD = """(function(){try{if(window.__ssAd)return;window.__ssAd=1;var s="""
    private const val SCRIPT_SPLIT = """.split("\n");"""
    private const val SCRIPT_MORE = """s=s.concat("""
    private const val SCRIPT_MORE_END = """.split("\n"));"""
    private const val SCRIPT_TAIL = """var css;try{css=new CSSStyleSheet()}catch(e){}
var st=null;
if(css){var a=Array.from(document.adoptedStyleSheets||[]);a.push(css);document.adoptedStyleSheets=a}
else{st=document.createElement("style");(document.head||document.documentElement).appendChild(st)}
var sh=css||st.sheet;var i=0;
var step=function(){var end=Math.min(i+1500,s.length);
for(;i<end;i++){if(s[i]){try{sh.insertRule(s[i]+"{display:none!important}",sh.cssRules.length)}catch(e){}}}
if(i<s.length)setTimeout(step,0)};
step()}catch(e){}})();"""

    /**
     * JavaScript that hides the boxes the lists name, or null if there is nothing to do.
     * It marks the page (window.__ssAd) so it only runs once per page.
     */
    fun cosmeticScript(pageUrl: String): String? {
        if (!active()) return null
        val l = loaded ?: return null
        val host = AdHost.hostOf(pageUrl)
        if (host.isEmpty() || isExempt(host) || pageAllowed(l, pageUrl)) return null
        // "site#@#selector" lines: boxes the lists say must stay visible on this site
        val off = l.cosmetic.exceptionsFor(host)
        val specific = l.cosmetic.forHost(host).let { list -> if (off.isEmpty()) list else list.filter { it !in off } }
        if (l.cosmetic.generic.isEmpty() && specific.isEmpty()) return null
        val generic = if (off.isEmpty()) l.generic
        else JSONObject.quote(l.cosmetic.generic.filter { it !in off }.joinToString("\n"))
        val sb = StringBuilder(generic.length + 1000)
        sb.append(SCRIPT_HEAD).append(generic).append(SCRIPT_SPLIT)
        if (specific.isNotEmpty()) {
            sb.append(SCRIPT_MORE).append(JSONObject.quote(specific.joinToString("\n"))).append(SCRIPT_MORE_END)
        }
        sb.append(SCRIPT_TAIL)
        return sb.toString()
    }
}