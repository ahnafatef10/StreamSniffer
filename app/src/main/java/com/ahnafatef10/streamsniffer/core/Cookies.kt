package com.ahnafatef10.streamsniffer.core

/** Netscape cookie-file format, which yt-dlp reads. A "row" is one cookie line. */
object Cookies {
    const val HEADER = "# Netscape HTTP Cookie File"
    private const val HTTP_ONLY = "#HttpOnly_"

    /**
     * The main domain a host belongs to: m.youtube.com -> youtube.com, a.b.com.bd -> b.com.bd,
     * a.github.io -> a.github.io. Same function the ad blocker uses, so both always agree.
     */
    fun site(host: String): String = AdHost.registrable(host)

    fun siteOfRow(row: String): String = site(row.removePrefix(HTTP_ONLY).substringBefore('\t'))

    fun sites(rows: List<String>): Set<String> = rows.map { siteOfRow(it) }.toSet()

    /** Valid cookie rows from a file, cleaned so that Python's cookie loader accepts them. */
    fun rows(fileText: String): List<String> = fileText.removePrefix("\uFEFF").lines().mapNotNull { raw ->
        val line = raw.trimEnd('\r')
        if (line.startsWith("#") && !line.startsWith(HTTP_ONLY)) return@mapNotNull null
        val f = line.split('\t').toMutableList()
        if (f.size != 7) return@mapNotNull null
        val domain = f[0].removePrefix(HTTP_ONLY)
        if (domain.isBlank()) return@mapNotNull null
        f[1] = if (domain.startsWith(".")) "TRUE" else "FALSE"
        f[4] = f[4].trim().let { if (it.isEmpty()) "0" else (it.toDoubleOrNull()?.toLong()?.toString() ?: "0") }
        f.joinToString("\t")
    }

    /** Converts a browser "a=1; b=2" cookie string for one host into rows. */
    fun fromHeader(host: String, cookieHeader: String): List<String> {
        val h = host.lowercase()
        val site = site(h)
        if (site.isEmpty()) return emptyList()
        val isName = site.any { it.isLetter() } && site.contains('.')
        return cookieHeader.split(';').mapNotNull { part ->
            val p = part.trim()
            val eq = p.indexOf('=')
            if (eq <= 0 || p.any { it == '\t' || it == '\n' || it == '\r' }) return@mapNotNull null
            val name = p.substring(0, eq)
            val value = p.substring(eq + 1)
            val secure = if (name.startsWith("__Secure-") || name.startsWith("__Host-")) "TRUE" else "FALSE"
            val wide = isName && !name.startsWith("__Host-")
            val domain = if (wide) ".$site" else h
            // Expiry 0 = session cookie
            "$domain\t${if (wide) "TRUE" else "FALSE"}\t/\t$secure\t0\t$name\t$value"
        }
    }

    /** A new upload replaces the sites it contains and keeps all other sites. */
    fun merge(old: List<String>, new: List<String>): List<String> {
        val replaced = sites(new)
        return old.filter { siteOfRow(it) !in replaced } + new
    }

    /** For a site present in both, the uploaded cookies win over the in-app login. */
    fun combine(browser: List<String>, uploaded: List<String>): List<String> =
        merge(browser, uploaded).distinct()

    /** The expiry of a row in seconds; 0 means a session cookie. */
    fun expiryOf(row: String): Long = row.split('\t').getOrNull(4)?.toLongOrNull() ?: 0L

    fun withExpiry(row: String, expiry: Long): String {
        val f = row.split('\t').toMutableList()
        if (f.size == 7) f[4] = expiry.toString()
        return f.joinToString("\t")
    }

    /** The domain of a row, without the #HttpOnly_ marker and without a leading dot. */
    fun domainOf(row: String): String =
        row.removePrefix(HTTP_ONLY).substringBefore('\t').trimStart('.').lowercase()

    /** True if a cookie of this row is sent to the given host. */
    fun appliesTo(row: String, host: String): Boolean {
        val d = domainOf(row)
        val h = host.lowercase()
        return d.isNotEmpty() && (h == d || h.endsWith(".$d"))
    }

    /** Rows that can still work: session cookies and cookies that have not expired yet. */
    fun working(rows: List<String>, nowSeconds: Long = System.currentTimeMillis() / 1000): List<String> =
        rows.filter { val e = expiryOf(it); e == 0L || e > nowSeconds }

    /** Short links need the cookies of the platform they belong to (youtu.be -> youtube.com ...). */
    fun relatedUrls(url: String): List<String> = listOf(url) + Links.platform(url).homes

    fun file(rows: List<String>): String = HEADER + "\n" + rows.joinToString("\n") + "\n"
}