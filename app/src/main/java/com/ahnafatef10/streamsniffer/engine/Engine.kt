package com.ahnafatef10.streamsniffer.engine

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import com.ahnafatef10.streamsniffer.core.Arg
import com.ahnafatef10.streamsniffer.core.DownloadSpec
import com.ahnafatef10.streamsniffer.core.Errors
import com.ahnafatef10.streamsniffer.core.Http
import com.ahnafatef10.streamsniffer.core.Options
import com.ahnafatef10.streamsniffer.core.Protection
import com.ahnafatef10.streamsniffer.core.ProtectionCheck
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.thread

class DrmException : Exception("ERROR: DRM protected")

/** Thin wrapper around yt-dlp + FFmpeg. All calls block, so use a background thread. */
object Engine {
    private const val HOUR = 60L * 60 * 1000
    private const val TAG = "StreamSniffer"
    private const val ROUTINE_UPDATE = 20 * HOUR   // daily; under 24 h so the daily worker is not skipped
    private const val AFTER_ERROR_UPDATE = 12 * HOUR
    /**
     * After switching between stable and nightly, the app does not switch again for this long.
     * Only one yt-dlp is installed at a time, so a switch is a download. This stops failures that are not
     * yt-dlp's fault (an expired link that gives 401/403, a page with no video, a site that is down) from making
     * the app download back and forth: Errors marks all of those as retryAfterUpdate.
     */
    private const val SWITCH_COOLDOWN = 6 * HOUR
    /** The routine update waits at most this long for running checks and downloads to finish. */
    private const val UPDATE_WAIT_SECONDS = 30 * 60
    /** After a failed check or download, the update or switch before the retry waits at most this long for a free moment. */
    private const val RETRY_WAIT_SECONDS = 60
    /** The most characters fetchText reads from a playlist or manifest. */
    private const val MAX_TEXT = 2_000_000

    /**
     * The two yt-dlp release channels. Only one is installed at a time (the library replaces the files),
     * so the one in use is remembered in Prefs ("channel"). Stable is the default, as before.
     */
    private enum class Channel(val key: String, val repo: String) {
        STABLE("stable", "yt-dlp/yt-dlp"),
        NIGHTLY("nightly", "yt-dlp/yt-dlp-nightly-builds");

        val other: Channel get() = if (this == STABLE) NIGHTLY else STABLE
    }

    // Many downloads/checks may run together, but never during an update
    private val lock = ReentrantReadWriteLock()

    /** True while a routine update is waiting for a free moment or running. Only one at a time. */
    private val updating = AtomicBoolean(false)

    /** Set once yt-dlp and FFmpeg are ready, so later calls do not touch the yt-dlp library again. */
    @Volatile private var ready = false

    /** What the early DRM check found out, by address, so a download does not read the same manifest again. */
    private val knownProtection = ConcurrentHashMap<String, Protection>()

    @Synchronized
    fun init(c: Context) {
        if (ready) return
        YoutubeDL.getInstance().init(c.applicationContext)
        FFmpeg.getInstance().init(c.applicationContext)
        ready = true
    }

    /** The channel whose yt-dlp is installed now. */
    private fun channel(c: Context): Channel =
        if (Prefs.of(c).getString("channel", null) == Channel.NIGHTLY.key) Channel.NIGHTLY else Channel.STABLE

    /** True if the installed channel was checked (and updated if needed) less than maxAge ago. */
    private fun updatedRecently(c: Context, maxAge: Long): Boolean =
        System.currentTimeMillis() - Prefs.of(c).getLong("last_update", 0L) < maxAge

    /** True if the installed yt-dlp was really replaced (new version or other channel) at or after this moment. */
    private fun changedSince(c: Context, moment: Long): Boolean =
        Prefs.of(c).getLong("last_change", 0L) >= moment

    private fun switchedRecently(c: Context): Boolean =
        System.currentTimeMillis() - Prefs.of(c).getLong("last_switch", 0L) < SWITCH_COOLDOWN

    /**
     * Runs action while holding the write lock, so no check or download runs meanwhile.
     * waitSeconds = how long to keep looking for a free moment while a check or download is running
     * (0 = give up at once, which returns null). It never holds anyone up while it waits.
     * stop() ends the wait early (cancelled).
     */
    private fun <R : Any> exclusively(waitSeconds: Int, stop: () -> Boolean, action: () -> R): R? {
        // A thread that still holds a read lock itself could never get the write lock, so it must not wait for it
        val limit = if (lock.readHoldCount > 0) 0 else waitSeconds
        var waited = 0
        // tryLock never joins the queue, so a waiting update can't make new checks and downloads wait behind it
        while (!lock.writeLock().tryLock()) {
            if (waited++ >= limit || stop()) return null
            Thread.sleep(1000)
        }
        try {
            return action()
        } finally {
            lock.writeLock().unlock()
        }
    }

    /**
     * The latest release of a channel, read from the redirect of github.com's "latest" page
     * (.../releases/latest goes to .../releases/tag/<tag>). The library asks api.github.com instead, which allows
     * only 60 requests per hour for each IP address, and many phones on one mobile network share one address.
     */
    private fun latestTag(channel: Channel): String {
        val http = URL("https://github.com/${channel.repo}/releases/latest").openConnection() as HttpURLConnection
        try {
            http.instanceFollowRedirects = false
            http.connectTimeout = 15000
            http.readTimeout = 15000
            http.setRequestProperty("User-Agent", "StreamSniffer")
            val code = http.responseCode
            val location = http.getHeaderField("Location")
            if (code !in 300..399 || location == null || !location.contains("/tag/")) {
                throw java.io.IOException("No release found for ${channel.repo} (HTTP $code)")
            }
            return location.substringAfterLast("/tag/").substringBefore('?').substringBefore('#')
        } finally {
            http.disconnect()
        }
    }

    /** The yt-dlp file the library runs. Found by name, so it also works if the library keeps it somewhere else. */
    private fun ytdlpFile(c: Context): File {
        val app = c.applicationContext
        val found = listOf(app.noBackupFilesDir, app.filesDir)
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.name == "yt-dlp" }.toList() }
        if (found.size != 1) throw java.io.IOException("Could not find the installed yt-dlp file (${found.size} found)")
        return found[0]
    }

    /**
     * Installs the latest yt-dlp of this channel and remembers the channel as the one in use.
     * Downloads the same "yt-dlp" file the library would, straight from github.com (no API, so no rate limit),
     * and puts it in place of the installed one.
     * Returns true if that replaced the installed yt-dlp (false = it was already the latest).
     * Throws if the download fails. The caller holds the write lock.
     */
    private fun install(c: Context, channel: Channel): Boolean {
        val prefs = Prefs.of(c)
        val tag = latestTag(channel)
        val now = System.currentTimeMillis()
        if (prefs.getString("channel", null) == channel.key && prefs.getString("ytdlp_tag", null) == tag) {
            prefs.edit().putLong("last_update", now).apply()
            Log.i(TAG, "yt-dlp ${channel.key} is already the latest: $tag")
            return false
        }
        val target = ytdlpFile(c)
        val download = File(target.parentFile, "yt-dlp.download")
        var http: HttpURLConnection? = null
        try {
            val connection = URL("https://github.com/${channel.repo}/releases/download/$tag/yt-dlp")
                .openConnection() as HttpURLConnection
            http = connection
            connection.connectTimeout = 15000
            connection.readTimeout = 60000
            connection.setRequestProperty("User-Agent", "StreamSniffer")
            if (connection.responseCode != 200) throw java.io.IOException("Download failed (HTTP ${connection.responseCode})")
            connection.inputStream.use { input -> download.outputStream().use { out -> input.copyTo(out) } }
            // yt-dlp is a Python zip file: it starts with "#!" (script line) or "PK" (zip). Anything else is an error page.
            val head = ByteArray(2)
            download.inputStream().use { it.read(head) }
            val starts = String(head, Charsets.ISO_8859_1)
            if (download.length() < 500_000 || (starts != "#!" && starts != "PK")) {
                throw java.io.IOException("The download is not yt-dlp (${download.length()} bytes)")
            }
            if (!download.renameTo(target)) download.copyTo(target, overwrite = true)   // rename replaces it in one step
        } finally {
            http?.disconnect()
            if (download.exists()) download.delete()
        }
        prefs.edit()
            .putString("channel", channel.key)
            .putString("ytdlp_tag", tag)
            .putLong("last_update", now)
            .putLong("last_change", now)
            .apply()
        Log.i(TAG, "yt-dlp installed from the ${channel.key} channel: $tag")
        return true
    }

    /**
     * Sites change often, so an old yt-dlp stops working. Updates the channel in use.
     * Returns true if that installed a newer yt-dlp.
     * waitSeconds / stop: see [exclusively].
     */
    private fun refresh(c: Context, maxAge: Long, waitSeconds: Int = 0, stop: () -> Boolean = { false }): Boolean {
        if (updatedRecently(c, maxAge)) return false
        return exclusively(waitSeconds, stop) {
            if (updatedRecently(c, maxAge)) return@exclusively false   // another update finished while this one waited
            try {
                install(c, channel(c))
            } catch (e: Exception) {
                Log.e(TAG, "yt-dlp update failed", e)
                false   // offline or GitHub unavailable: keep the installed version
            }
        } ?: false
    }

    /**
     * When a site stops working, the other channel may work: installs the latest yt-dlp of the other channel
     * (stable <-> nightly) and keeps it as the one in use. Returns true if that replaced the installed yt-dlp.
     * Gives up at once (false) if it switched less than [SWITCH_COOLDOWN] ago.
     */
    private fun switchChannel(c: Context, waitSeconds: Int, stop: () -> Boolean): Boolean {
        if (switchedRecently(c)) return false
        return exclusively(waitSeconds, stop) {
            if (switchedRecently(c)) return@exclusively false   // another job switched while this one waited
            val target = channel(c).other
            try {
                val changed = install(c, target)
                Prefs.of(c).edit().putLong("last_switch", System.currentTimeMillis()).apply()
                Log.i(TAG, "yt-dlp switched to the ${target.key} channel")
                changed
            } catch (e: Exception) {
                Log.e(TAG, "switching to the ${target.key} channel failed", e)
                false   // offline or GitHub unavailable: keep the installed version
            }
        } ?: false
    }

    /** Starts the routine update on its own thread and returns at once. */
    private fun updateInBackground(c: Context) {
        val app = c.applicationContext
        if (updatedRecently(app, ROUTINE_UPDATE) || !updating.compareAndSet(false, true)) return
        thread(name = "yt-dlp-update", isDaemon = true) {
            try {
                refresh(app, ROUTINE_UPDATE, waitSeconds = UPDATE_WAIT_SECONDS)
            } catch (e: Exception) {
                // The routine update is a convenience; it must never break a check or a download
            } finally {
                updating.set(false)
            }
        }
    }

    /** For the daily worker. False means yt-dlp could not be updated, so try again later. */
    fun backgroundUpdate(c: Context): Boolean {
        init(c)
        refresh(c, ROUTINE_UPDATE, waitSeconds = 300)
        return updatedRecently(c, ROUTINE_UPDATE)
    }

    fun prepare(c: Context) {
        init(c)
        updateInBackground(c)
    }

    /**
     * Runs a yt-dlp job. After a site-related failure it tries, in this order, and runs the job again
     * after each one that really changed the installed yt-dlp:
     *   1. updating the channel in use (a newer build may exist),
     *   2. switching to the other channel (stable <-> nightly).
     * If nothing helps (or nothing could be changed, e.g. offline), the last error is thrown, as before.
     */
    fun <T> withRetry(c: Context, cancelled: () -> Boolean, block: () -> T): T {
        prepare(c)
        var startedAt = 0L   // when the attempt really began running (an update can't finish while it holds its lock)
        fun locked(): T {
            lock.readLock().lock()
            try {
                if (cancelled()) throw InterruptedException()
                startedAt = System.currentTimeMillis()
                // The tag is what this app installed; before the first update only the library's bundled version is known
                val version = Prefs.of(c).getString("ytdlp_tag", null)
                    ?: YoutubeDL.getInstance().version(c.applicationContext)
                Log.i(TAG, "yt-dlp job started, ${channel(c).key} version $version")
                return block()
            } catch (e: Exception) {
                Log.e(TAG, "yt-dlp job failed", e)
                throw e
            } finally {
                lock.readLock().unlock()
            }
        }

        var failure: Exception = try {
            return locked()
        } catch (e: Exception) {
            e
        }

        // Each fix returns true if it changed the installed yt-dlp. They wait a little for a free moment,
        // because other checks and downloads often run at the same time.
        val fixes = listOf<() -> Boolean>(
            { refresh(c, AFTER_ERROR_UPDATE, RETRY_WAIT_SECONDS, cancelled) },
            { switchChannel(c, RETRY_WAIT_SECONDS, cancelled) }
        )
        for (fix in fixes) {
            if (cancelled() || startedAt == 0L || !Errors.explain(failure.message ?: "").retryAfterUpdate) break
            // Also run again if yt-dlp was changed after this attempt began (another job did it)
            val changed = changedSince(c, startedAt) || fix() || changedSince(c, startedAt)
            if (!changed) continue
            failure = try {
                return locked()
            } catch (e: Exception) {
                e
            }
        }
        throw failure
    }

    private fun request(url: String, args: List<Arg>): YoutubeDLRequest {
        val r = YoutubeDLRequest(url)
        for ((name, value) in args) {
            if (value == null) r.addOption(name) else r.addOption(name, value)
        }
        return r
    }

    fun infoJson(spec: DownloadSpec, id: String): String {
        Log.i(TAG, "reading info $id: ${spec.url.substringBefore('?')}")
        return YoutubeDL.getInstance().execute(request(spec.url, Options.info(spec)), id, null).out
    }

    fun download(spec: DownloadSpec, dir: File, id: String, line: (String) -> Unit) {
        Log.i(TAG, "download started $id: ${spec.url.substringBefore('?')}")
        YoutubeDL.getInstance().execute(
            request(spec.url, Options.download(spec, dir.absolutePath)), id
        ) { _, _, text ->
            if (!text.startsWith("[download]")) Log.i(TAG, text)   // progress lines would flood the log
            line(text)
        }
        Log.i(TAG, "download finished $id")
    }

    fun cancel(id: String) {
        Log.i(TAG, "cancel $id")
        YoutubeDL.getInstance().destroyProcessById(id)
    }

    /** Same scheme, host and port: the one case in which a header the page set for an address may follow a request. */
    private fun sameSite(a: URL, b: URL): Boolean =
        a.protocol.equals(b.protocol, ignoreCase = true) && a.host.equals(b.host, ignoreCase = true) &&
                (if (a.port == -1) a.defaultPort else a.port) == (if (b.port == -1) b.defaultPort else b.port)

    private fun isManifest(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".mpd")
    }

    private fun remember(url: String, result: Protection): Protection {
        if (knownProtection.size >= 200) knownProtection.clear()
        knownProtection[url] = result
        return result
    }

    /**
     * Early, friendly DRM check for direct manifest links. If the check itself can't
     * run (network, headers), yt-dlp still reports the problem.
     * stored = an answer that was already found while the page was browsed (see [protectionOf]):
     * it is used as it is and nothing is downloaded. An answer found here is kept for the download that follows.
     * drmSignal = the answer is not known and the page asked the browser for DRM (Found.drmRequested). That alone
     * proves nothing (some sites ask even for videos without DRM), so it only counts when the manifest itself
     * cannot be read here: whatever the manifest says always wins. A network failure never counts.
     */
    fun checkProtection(spec: DownloadSpec, stored: Protection? = null, drmSignal: Boolean = false): Protection {
        stored?.let { return remember(spec.url, it) }
        knownProtection[spec.url]?.let { return it }
        if (!isManifest(spec.url)) return Protection.NONE
        val text = try {
            fetchText(spec.url, spec.userAgent, spec.referer, spec.origin, spec.headers)
        } catch (e: java.io.IOException) {
            return Protection.NONE   // not kept: the check could not run (network)
        } catch (e: Exception) {
            // The site answered but refused the manifest: not kept, and only here can the page's own DRM request decide
            return if (drmSignal) Protection.DRM else Protection.NONE
        }
        return try {
            remember(spec.url, protectionOf(spec.url, text, spec.userAgent, spec.referer, spec.origin))
        } catch (e: Exception) {
            Protection.NONE   // not kept: the check could not run
        }
    }

    /**
     * The same judgement as [checkProtection], made from a manifest that was already downloaded,
     * so only the first quality playlist (when needed) is read again. Throws if that read fails.
     */
    fun protectionOf(url: String, text: String, userAgent: String?, referer: String?, origin: String?): Protection {
        if (!isManifest(url)) return Protection.NONE
        var result = ProtectionCheck.inspect(text)
        val variant = ProtectionCheck.firstVariant(text)
        if (result == Protection.NONE && variant != null) {
            result = ProtectionCheck.inspect(fetchText(URL(URL(url), variant).toString(), userAgent, referer, origin))
        }
        return result
    }

    fun fileSize(url: String, userAgent: String?, referer: String?, origin: String?): Long? =
        Http.fileSize(url, userAgent, referer, origin) { CookieManager.getInstance().getCookie(it) }

    /**
     * Reads a playlist or manifest (at most 2 million characters). Like the browser, it sends
     * each address only that address's own cookies, also after a redirect.
     * headers = what the page set for exactly [url] (Authorization / X-*; Options.forwardable drops anything else,
     * Cookie included). They are sent only while the request is on the same site as [url]: after a redirect
     * to another site they are left off.
     */
    fun fetchText(
        url: String, userAgent: String?, referer: String?, origin: String?, headers: Map<String, String> = emptyMap()
    ): String {
        val first = URL(url)
        val own = Options.forwardable(headers)
        var address = url
        repeat(6) {
            val target = URL(address)
            val c = target.openConnection() as HttpURLConnection
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.instanceFollowRedirects = false
            userAgent?.let { c.setRequestProperty("User-Agent", it) }
            referer?.let { c.setRequestProperty("Referer", it) }
            origin?.let { c.setRequestProperty("Origin", it) }
            if (own.isNotEmpty() && sameSite(first, target)) own.forEach { (name, value) -> c.setRequestProperty(name, value) }
            CookieManager.getInstance().getCookie(address)?.let { c.setRequestProperty("Cookie", it) }
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: throw Exception("HTTP $code")
                    address = URL(URL(address), next).toString()
                } else {
                    if (code !in 200..299) throw Exception("HTTP $code")
                    return c.inputStream.bufferedReader().use { r ->
                        // Grows with the text (a small playlist needs a few KB), but never past MAX_TEXT
                        val out = StringBuilder()
                        val buf = CharArray(8192)
                        while (out.length < MAX_TEXT) {
                            val read = r.read(buf, 0, minOf(buf.size, MAX_TEXT - out.length))
                            if (read < 0) break
                            out.append(buf, 0, read)
                        }
                        out.toString()
                    }
                }
            } finally {
                c.disconnect()
            }
        }
        throw Exception("Too many redirects")
    }
}