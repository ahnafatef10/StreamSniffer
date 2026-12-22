package com.ahnafatef10.streamsniffer.engine

import android.webkit.CookieManager
import com.ahnafatef10.streamsniffer.core.Cookies
import com.ahnafatef10.streamsniffer.core.Links
import com.ahnafatef10.streamsniffer.core.Problem
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Why a plain file download stopped, already written in everyday words. */
class DirectException(val problem: Problem) : Exception("ERROR: " + problem.short)

/**
 * Downloads an ordinary file that a website offered (zip, apk, pdf, mkv ...), the way a normal
 * browser does. yt-dlp only understands videos, so these files are fetched here instead.
 * Blocks until done, so call it from a background thread.
 *
 * Cookies: they are only held in memory while the file is being fetched. Nothing here writes them
 * to a saved job or to the log.
 */
object Direct {
    private const val MAX_REDIRECTS = 8
    private val deadLink = Problem(
        "link expired",
        "The site stopped this download. Open the page and tap Download again."
    )

    @Volatile private var openJob: String? = null
    @Volatile private var openConnection: HttpURLConnection? = null

    /** Stops the connection of this job, so a read that is waiting for the site ends at once. */
    fun cancel(jobId: String) {
        if (openJob != jobId) return
        try {
            openConnection?.disconnect()
        } catch (e: Exception) {
            // Already closed
        }
    }

    /**
     * Fetches the file into [dir] and returns it (named like the job, without ".part").
     * [progress] is called about every second with the bytes so far, the full size if known
     * (null if the site does not say), and the speed in bytes per second.
     * A failed or cancelled download leaves no partial file behind; Retry starts again from the beginning.
     */
    fun download(
        job: Job, dir: File, cookieRows: List<String>, stopped: () -> Boolean,
        progress: (done: Long, total: Long?, speed: Double?) -> Unit
    ): File {
        val name = safeName(job.spec.fileName ?: job.title)
        val part = File(dir, "$name.part")
        val target = File(dir, name)
        part.delete()
        target.delete()
        var finished = false
        openJob = job.id
        try {
            val c = open(job, cookieRows, stopped)
            try {
                // A page of text where a file should be usually means the link has expired
                val type = (c.contentType ?: "").substringBefore(';').trim().lowercase()
                val asked = (c.getHeaderField("Content-Disposition") ?: "").contains("attachment", ignoreCase = true)
                val lower = name.lowercase()
                val pageWanted = lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xhtml")
                if ((type == "text/html" || type == "application/xhtml+xml") && !asked && !pageWanted) {
                    throw DirectException(deadLink)
                }

                val expected = c.contentLengthLong.takeIf { it > 0 }
                val hint = job.sizes["file"]?.takeIf { it > 0 }
                val total = expected ?: hint
                var done = 0L
                var mark = System.currentTimeMillis()
                var markBytes = 0L
                c.inputStream.use { input ->
                    FileOutputStream(part).use { out ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            if (stopped()) throw InterruptedException()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - mark >= 800) {
                                val speed = (done - markBytes) * 1000.0 / (now - mark)
                                mark = now
                                markBytes = done
                                // A size that turned out too small is dropped instead of showing over 100%
                                progress(done, total?.takeIf { it >= done }, speed)
                            }
                        }
                    }
                }
                if (expected != null && done != expected) {
                    throw DirectException(
                        Problem(
                            "incomplete download",
                            "The connection stopped before the whole file arrived, so nothing was saved. " +
                                "Tap Retry to start again."
                        )
                    )
                }
                if (done == 0L) throw DirectException(deadLink)
                if (!part.renameTo(target)) throw IOException("Can't finish the file")
                finished = true
                return target
            } finally {
                c.disconnect()
            }
        } finally {
            openConnection = null
            openJob = null
            if (!finished) part.delete()
        }
    }

    /**
     * Connects and follows redirects by hand, so that every address gets only its own cookies
     * (the same care Engine.fetchText takes). Returns a connection whose answer is a file.
     */
    private fun open(job: Job, rows: List<String>, stopped: () -> Boolean): HttpURLConnection {
        var address = job.spec.url
        for (hop in 0..MAX_REDIRECTS) {
            if (stopped()) throw InterruptedException()
            if (!address.startsWith("http://", ignoreCase = true) && !address.startsWith("https://", ignoreCase = true)) {
                throw DirectException(deadLink)
            }
            val c = connect(address, job, rows)
            openConnection = c
            var keep = false
            try {
                val code = c.responseCode
                if (code in 300..399 && code != 304) {
                    val next = c.getHeaderField("Location") ?: throw DirectException(deadLink)
                    address = try {
                        URL(URL(address), next).toString()
                    } catch (e: Exception) {
                        throw DirectException(deadLink)
                    }
                    continue
                }
                if (code !in 200..299) throw DirectException(problemFor(code))
                keep = true
                return c
            } finally {
                if (!keep) c.disconnect()
            }
        }
        throw DirectException(
            Problem(
                "too many redirects",
                "The site kept sending the app around in circles. Open the page and tap Download again."
            )
        )
    }

    private fun connect(address: String, job: Job, rows: List<String>): HttpURLConnection {
        val spec = job.spec
        val c = URL(address).openConnection() as HttpURLConnection
        c.requestMethod = "GET"
        c.connectTimeout = 20000
        c.readTimeout = 30000
        c.instanceFollowRedirects = false
        c.setRequestProperty("Accept", "*/*")
        // No compression, so the size the site announces is the size of the file
        c.setRequestProperty("Accept-Encoding", "identity")
        spec.userAgent?.takeIf { it.isNotBlank() }?.let { c.setRequestProperty("User-Agent", clean(it)) }
        spec.referer?.takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Referer", clean(it)) }
        spec.origin?.takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Origin", clean(it)) }
        cookieFor(address, rows)?.let { c.setRequestProperty("Cookie", clean(it)) }
        return c
    }

    private fun clean(v: String) = v.replace("\r", "").replace("\n", "")

    /**
     * The cookies one address should get: the ones from the temporary cookie file (uploaded cookies and
     * the browser's cookies for the page) plus whatever the in-app browser itself holds for this address.
     * Never logged and never stored.
     */
    private fun cookieFor(address: String, rows: List<String>): String? {
        val host = Links.host(address)
        val secure = address.startsWith("https://", ignoreCase = true)
        val path = "/" + address.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
        val have = LinkedHashMap<String, String>()
        for (row in rows) {
            val f = row.split('\t')
            if (f.size != 7 || !Cookies.appliesTo(row, host)) continue
            if (f[3] == "TRUE" && !secure) continue
            val base = f[2].ifEmpty { "/" }
            if (base != "/" && path != base && !path.startsWith(base.trimEnd('/') + "/")) continue
            have[f[5]] = f[6]
        }
        CookieManager.getInstance().getCookie(address)?.split(';')?.forEach { part ->
            val p = part.trim()
            val eq = p.indexOf('=')
            if (eq > 0) have.putIfAbsent(p.substring(0, eq), p.substring(eq + 1))
        }
        return if (have.isEmpty()) null else have.entries.joinToString("; ") { it.key + "=" + it.value }
    }

    private fun problemFor(code: Int): Problem = when {
        code == 400 || code == 401 || code == 403 || code == 404 || code == 410 -> deadLink
        code == 429 -> Problem("too many requests", "The site is limiting you. Wait a while, then tap Retry.")
        code in 500..599 -> Problem("site problem", "The site had a problem (error $code). Wait a moment, then tap Retry.")
        else -> Problem("download error", "The site answered with error $code. Open the page and tap Download again.")
    }

    /** A plain explanation for any failure of a plain download. */
    fun explain(e: Throwable): Problem {
        if (e is DirectException) return e.problem
        val text = e.message ?: ""
        return when {
            text.contains("ENOSPC", ignoreCase = true) || text.contains("no space left", ignoreCase = true) ->
                Problem("storage full", "The phone is out of storage space.")
            e is UnknownHostException || e is SocketTimeoutException || e is SocketException ||
                e is SSLException || e is EOFException || e is ProtocolException ->
                Problem(
                    "network problem",
                    "The connection was lost or the site couldn't be reached. Check your connection, then tap Retry. " +
                        "This download starts again from the beginning."
                )
            else -> Problem(
                "download error",
                "Something went wrong while saving this file. Tap Retry. If it keeps failing, open the page and tap Download again."
            )
        }
    }

    /** A safe file name: no folder marks or odd characters, at most 120 bytes, and the ending (.zip, .mkv ...) is kept. */
    fun safeName(raw: String): String {
        val s = raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+"), " ").replace(Regex("\\s+"), " ")
            .trim().trimStart('.', ' ').trim()
        val dot = s.lastIndexOf('.')
        val ending = if (dot > 0 && s.length - dot <= 11) s.substring(dot) else ""
        var base = if (ending.isEmpty()) s else s.substring(0, dot)
        while (base.isNotEmpty() && base.toByteArray().size + ending.toByteArray().size > 120) base = base.dropLast(1)
        if (base.isNotEmpty() && base.last().isHighSurrogate()) base = base.dropLast(1)
        return base.trim().ifEmpty { "download" } + ending
    }
}
