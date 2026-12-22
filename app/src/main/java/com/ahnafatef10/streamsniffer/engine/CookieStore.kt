package com.ahnafatef10.streamsniffer.engine

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.webkit.CookieManager
import com.ahnafatef10.streamsniffer.core.Cookies
import com.ahnafatef10.streamsniffer.core.Links
import java.io.File
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Cookies stay in the app's private storage, locked with a key that only this phone holds (see [Vault] below),
 * and are only handed to yt-dlp as a temp file.
 */
object CookieStore {

    /** A saved login is forgotten if the site is not visited again for this many seconds. */
    private const val KEEP_LOGINS = 180L * 24 * 60 * 60

    @Volatile private var restored = false

    private fun uploaded(c: Context) = File(c.filesDir, "imported_cookies.txt")

    private fun saved(c: Context) = File(c.filesDir, "saved_logins.txt")

    /** The browser name tag (User-Agent) the in-app browser used on each site. One "site<TAB>name tag" line each. */
    private fun agents(c: Context) = File(c.filesDir, "saved_agents.txt")

    /** Only this many sites keep a saved name tag; the ones changed longest ago are dropped first. */
    private const val MAX_AGENTS = 300

    private fun uploadedRows(c: Context): List<String> =
        uploaded(c).let { if (it.exists()) Cookies.rows(Vault.readText(it)) else emptyList() }

    private fun savedRows(c: Context): List<String> =
        saved(c).let { if (it.exists()) Cookies.rows(Vault.readText(it)) else emptyList() }

    /** Returns the number of sites in the uploaded file. */
    fun upload(c: Context, uri: Uri): Int {
        val text = c.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > 5_000_000) throw Exception("The file is too large.")
            }
            out.toString("UTF-8")
        } ?: throw Exception("Can't read the file.")
        val rows = Cookies.rows(text)
        if (rows.isEmpty()) throw Exception("This is not a Netscape cookies.txt file. JSON exports don't work.")
        Vault.writeText(uploaded(c), Cookies.file(Cookies.merge(uploadedRows(c), rows)))
        return Cookies.sites(rows).size
    }

    fun uploadedSites(c: Context): Int = Cookies.sites(uploadedRows(c)).size

    fun hasBrowserCookies(): Boolean = CookieManager.getInstance().hasCookies()

    private fun writeSaved(c: Context, rows: List<String>) {
        try {
            Vault.writeText(saved(c), Cookies.file(rows))
        } catch (e: Exception) {
            // Can't be locked on this phone: nothing is written, and never as readable text. Saved logins are only a convenience.
        }
    }

    @Synchronized
    private fun forgetLogins(c: Context) {
        saved(c).delete()
        agents(c).delete()
    }

    /**
     * Keeps a private copy of the logins the in-app browser has for this page's site, so they
     * survive a restart even if the WebView drops them (session cookies, a killed app).
     * A cookie that is gone from the browser (a logout) is removed from the copy too.
     * It also remembers the browser name tag (User-Agent) the browser used on this site, because a
     * site's login can be tied to it. Pass null to leave the saved name tag as it is.
     */
    @Synchronized
    fun saveLogins(c: Context, url: String, userAgent: String? = null) {
        if (!url.startsWith("http")) return
        val host = Links.host(url)
        if (host.isEmpty()) return
        val header = CookieManager.getInstance().getCookie(url.substringBefore("://") + "://" + host + "/")
        val until = System.currentTimeMillis() / 1000 + KEEP_LOGINS
        val fresh = if (header.isNullOrBlank()) emptyList()
        else Cookies.fromHeader(host, header).map { Cookies.withExpiry(it, until) }
        val kept = savedRows(c).filter { !Cookies.appliesTo(it, host) }
        writeSaved(c, Cookies.working(kept + fresh))
        rememberAgent(c, host, userAgent)
    }

    private fun savedAgents(c: Context): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        try {
            val f = agents(c)
            if (f.exists()) {
                for (line in f.readLines()) {
                    val site = line.substringBefore('\t')
                    val agent = line.substringAfter('\t', "").trim()
                    if (site.isNotEmpty() && agent.isNotEmpty()) map[site] = agent
                }
            }
        } catch (e: Exception) {
            // An unreadable list just means no name tag is saved yet
        }
        return map
    }

    private fun rememberAgent(c: Context, host: String, userAgent: String?) {
        val site = Cookies.site(host)
        val agent = userAgent?.trim().orEmpty()
        if (site.isEmpty() || agent.isEmpty() || agent.any { it == '\t' || it == '\n' || it == '\r' }) return
        val map = savedAgents(c)
        if (map[site] == agent) return   // nothing changed: no need to write the file again
        map.remove(site)
        map[site] = agent                // the newest goes last, so the oldest are dropped first
        val text = map.entries.toList().takeLast(MAX_AGENTS)
            .joinToString("\n", postfix = "\n") { it.key + "\t" + it.value }
        try {
            val tmp = File(c.filesDir, "saved_agents.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(agents(c))) {
                agents(c).writeText(text)
                tmp.delete()
            }
        } catch (e: Exception) {
            // The name tag is a convenience; it must never stop a page or a download
        }
    }

    /**
     * The browser name tag (User-Agent) the in-app browser last used on this link's site, or null if none is saved.
     * Always null for the five platform sites (YouTube, Facebook, Instagram, TikTok, X): yt-dlp has its own
     * support for them and keeps its default name tag there.
     */
    fun userAgentFor(c: Context, url: String): String? {
        if (!url.startsWith("http")) return null
        if (Links.platform(url).homes.isNotEmpty()) return null
        val host = Links.host(url)
        if (host.isEmpty()) return null
        return savedAgents(c)[Cookies.site(host)]
    }

    /**
     * Puts the saved logins back into the in-app browser if it no longer has them.
     * Runs once per app start, before the first page or download needs them.
     */
    @Synchronized
    fun restoreLogins(c: Context) {
        if (restored) return
        restored = true
        try {
            val now = System.currentTimeMillis() / 1000
            val rows = Cookies.working(savedRows(c), now)
            if (rows.isEmpty()) return
            val manager = CookieManager.getInstance()
            manager.setAcceptCookie(true)
            var added = false
            for ((domain, group) in rows.groupBy { Cookies.domainOf(it) }) {
                val url = "https://$domain/"
                val have = manager.getCookie(url)?.split(';')?.map { it.trim().substringBefore('=') }?.toSet()
                    ?: emptySet()
                for (row in group) {
                    val f = row.split('\t')
                    if (f.size != 7 || f[5] in have) continue
                    val cookie = StringBuilder("${f[5]}=${f[6]}; Path=/; Max-Age=${Cookies.expiryOf(row) - now}")
                    if (f[1] == "TRUE") cookie.append("; Domain=").append(domain)
                    if (f[3] == "TRUE") cookie.append("; Secure")
                    manager.setCookie(url, cookie.toString())
                    added = true
                }
            }
            if (added) manager.flush()
        } catch (e: Exception) {
            // Restoring logins is a convenience; it must never stop a page or a download
        }
    }

    /** Removes uploaded cookies and in-app logins. */
    fun clear(c: Context, done: () -> Unit) {
        uploaded(c).delete()
        forgetLogins(c)
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            forgetLogins(c)   // a save that ran while clearing must not bring the logins back
            done()
        }
    }

    /**
     * Temp cookie files left by a killed app would still hold live logins.
     * Files younger than minAge may belong to a check or download that is running right now.
     */
    fun removeLeftovers(c: Context, minAge: Long) {
        val limit = System.currentTimeMillis() - minAge
        c.cacheDir.listFiles { f -> f.name.startsWith("cookies") && f.name.endsWith(".txt") }
            ?.filter { it.lastModified() <= limit }?.forEach { it.delete() }
    }

    /** A temporary cookie file for one yt-dlp run, or null if there are none. Delete it afterwards. */
    fun export(c: Context, urls: List<String>): File? {
        restoreLogins(c)
        val browser = ArrayList<String>()
        val manager = CookieManager.getInstance()
        for (url in urls.filter { it.startsWith("http") }.flatMap { Cookies.relatedUrls(it) }.distinct()) {
            val header = manager.getCookie(url) ?: continue
            browser.addAll(Cookies.fromHeader(Links.host(url), header))
        }
        removeLeftovers(c, 4L * 60 * 60 * 1000)
        // Uploaded cookies win for their site, but only while they have not expired
        val rows = Cookies.combine(browser, Cookies.working(uploadedRows(c)))
        if (rows.isEmpty()) return null
        val f = File.createTempFile("cookies", ".txt", c.cacheDir)
        try {
            f.writeText(Cookies.file(rows))
        } catch (e: Exception) {
            f.delete()
            throw e
        }
        return f
    }
}

/**
 * Keeps the cookie files unreadable on disk. The text is locked with AES-GCM, and the key lives in the phone's
 * Android Keystore: this app can use it, but nothing can copy it out. A file that is still plain text (written by an
 * older version of the app) is read as it is and locked the first time it is read.
 */
private object Vault {
    private const val ALIAS = "stream_sniffer_cookies"
    private const val TAG_BITS = 128
    private const val IV_BYTES = 12

    /** The first bytes of a locked file ("SSV1"), so it can be told apart from plain text. */
    private val MAGIC = byteArrayOf(0x53, 0x53, 0x56, 0x31)

    @Volatile private var cached: SecretKey? = null

    @Synchronized
    private fun key(): SecretKey {
        cached?.let { return it }
        val store = KeyStore.getInstance("AndroidKeyStore")
        store.load(null)
        val key: SecretKey = (store.getKey(ALIAS, null) as? SecretKey) ?: newKey()
        cached = key
        return key
    }

    private fun newKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun seal(text: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        if (iv == null || iv.size != IV_BYTES) throw IllegalStateException("Unexpected lock size")
        return MAGIC + iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
    }

    private fun isSealed(data: ByteArray): Boolean =
        data.size >= MAGIC.size + IV_BYTES + TAG_BITS / 8 && MAGIC.indices.all { data[it] == MAGIC[it] }

    private fun unseal(data: ByteArray): String {
        val offset = MAGIC.size + IV_BYTES
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, data, MAGIC.size, IV_BYTES))
        return String(cipher.doFinal(data, offset, data.size - offset), Charsets.UTF_8)
    }

    /** The text of a cookie file, or "" if it can't be read. */
    @Synchronized
    fun readText(f: File): String {
        val data = try { f.readBytes() } catch (e: Exception) { return "" }
        if (isSealed(data)) {
            return try {
                unseal(data)
            } catch (e: AEADBadTagException) {
                // The key is gone or the file is damaged: it can never be opened again, so it is removed
                f.delete()
                ""
            } catch (e: Exception) {
                // The phone's key store did not answer just now: leave the file alone and try again next time
                ""
            }
        }
        // Plain text from an older version: use it, and lock it now
        val text = String(data, Charsets.UTF_8)
        try { writeText(f, text) } catch (e: Exception) { /* it stays as it is and is locked on a later read */ }
        return text
    }

    /** Locks the text and writes it. A half-written file never replaces a good one. */
    @Synchronized
    fun writeText(f: File, text: String) {
        val sealed = try {
            seal(text)
        } catch (e: Exception) {
            throw Exception("Can't keep the cookies safely on this phone.", e)
        }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(sealed)
        if (!tmp.renameTo(f)) {
            f.writeBytes(sealed)
            tmp.delete()
        }
    }
}