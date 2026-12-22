package com.ahnafatef10.streamsniffer.core

/** short = one line for lists, long = what happened and what to try. */
data class Problem(val short: String, val long: String, val retryAfterUpdate: Boolean = false)

object Errors {

    /** Removes cookies, tokens and URL query strings before anything is shown. */
    fun redact(s: String): String = s
        .replace(Regex("(?im)\\b(set-cookie|cookie|authorization)\\s*[:=].*$"), "$1: [hidden]")
        .replace(Regex("(https?://)[^/\\s'\"]*@"), "$1[hidden]@")
        .replace(Regex("(https?://[^\\s?#'\"]+)[?#][^\\s'\"]*"), "$1?[hidden]")

    /** Web addresses are cut out before matching, so a word inside a link (drm, cookies ...) can't trigger a message. */
    private val urls = Regex("(?i)(?:\\b(?:https?|ftp)://|\\bwww\\.)\\S+")

    /**
     * Turns yt-dlp output into a plain explanation.
     * Only yt-dlp's "ERROR:" lines are read. If there are none (for example an error made by the app itself),
     * the whole text is read instead. The checks run in a fixed order and the first match wins.
     */
    fun explain(raw: String, converting: Boolean = false): Problem {
        val lines = raw.lines().filter { it.startsWith("ERROR:") }
        val e = (if (lines.isEmpty()) raw else lines.joinToString("\n")).replace(urls, " ").lowercase()
        // yt-dlp prints the impersonation notice as a "WARNING:" line, which the ERROR-only text above leaves out
        val all = raw.replace(urls, " ").lowercase()
        fun has(vararg k: String) = k.any { e.contains(it) }
        fun p(short: String, long: String, update: Boolean = false): Problem {
            val detail = lines.lastOrNull() ?: raw.lines().lastOrNull { it.isNotBlank() } ?: ""
            return Problem(short, long + "\n\n" + redact(detail).take(300), update)
        }
        fun blockedByImpersonation() = p("site blocked the app",
            "This site needs browser impersonation, which yt-dlp on Android doesn't include. Try opening the page with the Search button and pick a video from the list.")
        return when {
            // 1. DRM
            Regex("\\bdrm").containsMatchIn(e) -> p("DRM protected",
                "This video is DRM-protected, so it can't be downloaded. Use the service's own offline feature if it has one.")
            // 1b. Secure connection failed (certificate / SSL). Before "link expired", because a certificate error
            // can say "has expired", and before "network problem", which is not the usual cause.
            has("certificate", "ssl:", "sslerror", "ssl error", "sslv3", "tlsv1", "wrong version number",
                "eof occurred in violation of protocol", "unexpected_eof_while_reading") ->
                p("secure connection failed", "The secure (HTTPS) connection couldn't be verified. This is usually a wrong date or time on the phone, or a VPN, proxy or Wi-Fi login page getting in the way. Check the date and time, turn off any VPN or proxy, finish any Wi-Fi login, then retry.")
            // 2. Geo-blocked
            has("your country", "your region", "your location", "geo restrict", "geo-restrict", "geo block", "geo-block", "geoblock", "georestrict", "vpn or a proxy") ->
                p("blocked in your country", "This video isn't available in your country. A VPN on your phone may help.")
            // 3. Login required
            has("sign in", "log in", "login", "logged-in", "logged in", "registered users", "requires authentication", "authentication required", "members-only", "age-restricted", "confirm your age") ->
                p("needs login", "This site wants you to be logged in. Open the page with the Search button and log in on the site. Some sites, Google and YouTube especially, often refuse a sign-in inside an app's built-in browser. If that happens, upload a cookies.txt from the menu instead, taken from a browser where you are already signed in.")
            // 4. Expired link
            has("http error 404", "http error 410", "has expired", "link expired", "url expired", "signature expired", "token expired") ->
                p("link expired", "The link was not found or has expired. Open the page again, play the video and pick it again.")
            // 5. Removed or private
            has("video unavailable", "video is unavailable", "no longer available", "has been removed", "was removed", "has been deleted", "was deleted", "taken down", "private video", "is private", "video does not exist") ->
                p("removed or private", "This video was removed or is private, so it can't be downloaded. Check that it still plays on the site.")
            // 6. Live stream not started yet
            has("live event will begin", "will begin in", "premieres in", "premiere will begin", "scheduled to start", "has not started", "hasn't started", "not started yet", "starts in") ->
                p("not live yet", "This live stream or premiere hasn't started yet. Try again when it is live.")
            // 7. Rate limit
            has("http error 429", "too many requests", "rate-limit", "rate limit") -> p("too many requests",
                "The site is limiting you. Wait a while before retrying.")
            // 7b. The site's own server is failing (HTTP 5xx): not the phone, not the link, and an update won't help
            Regex("http error 5\\d\\d").containsMatchIn(e) || has("internal server error", "bad gateway", "service unavailable", "gateway time") ->
                p("site server problem", "The site's own server has a problem right now. This is usually temporary and not caused by your phone or the app. Wait a little, then retry.")
            // Existing messages that are not part of the new list keep their place here (same texts, same order as before),
            // except "impersonat", which now comes before 401/403: an impersonation error usually says 403 too, so it never showed
            has("impersonat") -> blockedByImpersonation()
            has("http error 401", "http error 403") -> p("access refused",
                "The site refused access (401/403). The link may have expired or need a login. Open the page again, play the video and retry.", true)
            has("http error 416", "range not satisfiable", "invalid range") -> p("server error",
                "The server rejected part of the download. Retry, or open the page again for a fresh link.")
            has("requested format is not available") -> p("quality unavailable",
                "That quality is no longer available. Check the video again.", true)
            has("unsupported url") -> p("not supported",
                "No downloader for this page. Open the page with the Search button, play the video and pick it from the list.", true)
            has("no video formats", "no video could be found", "there is no video") -> p("no video found",
                "No downloadable video was found. Open the video's own page and try again.", true)
            has("no space left", "enospc") -> p("storage full", "The phone is out of storage space.")
            has("create the file", "can't create", "cannot create", "couldn't create", "could not create",
                "permission denied", "eacces", "read-only file system", "erofs") ->
                p("can't save the file", "The app couldn't create the file in your Downloads folder. Check that the phone has free space and that the app is allowed to save files, then retry.")
            has("fragment") -> p("incomplete download",
                "Some parts couldn't be downloaded, so no broken file was saved. Check your connection and retry.")
            // converting = Settings asks for H.264, so the failed step may be the conversion. Point at the way out.
            has("ffmpeg", "postprocessing", "merging", "conversion failed") ->
                if (converting) p("processing failed",
                    "The video couldn't be joined or converted to H.264. If it keeps happening, open Settings from the menu, " +
                            "tap Saving files format, choose Keep original codec, and retry.")
                else p("processing failed", "The video and audio couldn't be processed. Try another quality.")
            // 8. Network
            has("timed out", "unable to resolve", "name resolution", "getaddrinfo", "connection reset", "connection refused", "network is unreachable", "incompleteread", "urlopen error") ->
                p("network problem", "Check your connection and retry. The download continues where it stopped.")
            // 9. Fallback. If no other message fits but yt-dlp warned about impersonation (the site is serving it a
            // page it can't read, which shows up as "extractor error ... KeyError"), say that instead. An update can't fix it.
            else -> if (all.contains("impersonat")) blockedByImpersonation()
            else p("download error", "Something went wrong. Please try again.", true)
        }
    }
}