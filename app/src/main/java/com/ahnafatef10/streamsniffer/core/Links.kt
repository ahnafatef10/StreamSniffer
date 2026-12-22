package com.ahnafatef10.streamsniffer.core

enum class LinkKind(val label: String) { HLS("HLS"), DASH("DASH"), FILE("FILE"), SEGMENT("SEG") }

/** The big platforms the app recognises from a link's address. Anything else is OTHER. */
enum class Platform(val label: String, val sites: Set<String>, val homes: List<String>) {
    YOUTUBE("YouTube", setOf("youtube.com", "youtu.be"), listOf("https://www.youtube.com/")),
    FACEBOOK("Facebook", setOf("facebook.com", "fb.watch", "fb.com"), listOf("https://www.facebook.com/")),
    INSTAGRAM("Instagram", setOf("instagram.com", "instagr.am"), listOf("https://www.instagram.com/")),
    TIKTOK("TikTok", setOf("tiktok.com"), listOf("https://www.tiktok.com/")),
    X("X (Twitter)", setOf("x.com", "twitter.com"), listOf("https://x.com/", "https://twitter.com/")),
    OTHER("Other", emptySet(), emptyList())
}

object Links {
    private val hls = Regex("""\.m3u8$""")
    private val dash = Regex("""\.mpd$""")
    private val file = Regex("""\.(mp4|webm|m4v|mov|mkv|m4a|mp3)$""")
    private val segment = Regex("""\.(m4s|ts|cmfv|cmfa)$""")
    // Query parameters that mean "this request is only a piece of a file"
    private val piece = Regex("""[?&](range|bytestart|byteend)=\d""")

    /** Returns null for requests that are not media. Only the path decides the extension. */
    fun classify(url: String): LinkKind? {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val noQuery = lower.substringBefore('#').substringBefore('?')
        val path = noQuery.substringAfter("://").substringAfter('/', "")
        return when {
            hls.containsMatchIn(path) -> LinkKind.HLS
            dash.containsMatchIn(path) -> LinkKind.DASH
            segment.containsMatchIn(path) -> LinkKind.SEGMENT
            path.endsWith("videoplayback") && lower.contains("mime=") -> LinkKind.SEGMENT
            file.containsMatchIn(path) -> if (piece.containsMatchIn(lower)) LinkKind.SEGMENT else LinkKind.FILE
            else -> null
        }
    }

    /** Which platform a link belongs to (m.youtube.com, youtu.be, vm.tiktok.com, fb.watch ...), from its address alone. */
    fun platform(url: String): Platform {
        val site = Cookies.site(host(url))
        return Platform.values().firstOrNull { site in it.sites } ?: Platform.OTHER
    }

    private val urlInText = Regex("""https?://[^\s"'<>]+""")

    /** Pulls the first web link out of shared text like "Watch this https://..." */
    fun firstUrl(text: String): String? = urlInText.find(text)?.value?.let { trimEnding(it) }

    /**
     * Removes what a sentence puts after a link: . , ; : ! ? always, and a closing ) or ] only when it has
     * no opening one in the link (so ".../Foo_(bar)" keeps its ")" but "(see https://x.com/a)" loses it).
     */
    private fun trimEnding(url: String): String {
        var u = url
        while (u.isNotEmpty()) {
            val drop = when (u.last()) {
                '.', ',', ';', ':', '!', '?' -> true
                ')' -> u.count { it == ')' } > u.count { it == '(' }
                ']' -> u.count { it == ']' } > u.count { it == '[' }
                else -> false
            }
            if (!drop) break
            u = u.dropLast(1)
        }
        return u
    }

    fun host(url: String): String =
        url.substringAfter("://", "").substringBefore('/').substringBefore('?')
            .substringBefore('#').substringAfterLast('@').substringBefore(':').lowercase()
}

/** The search sites the address box can use when you type words instead of a link. */
enum class SearchEngine(val label: String, val base: String) {
    GOOGLE("Google", "https://www.google.com/search?q="),
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q="),
    BING("Bing", "https://www.bing.com/search?q="),
    BRAVE("Brave", "https://search.brave.com/search?q=");

    /** The one after this in the list (the last one goes back to the first). */
    fun next(): SearchEngine = values()[(ordinal + 1) % values().size]
}

/** Endings of file names that are never a website: "notes.txt" is a file, not https://notes.txt. */
private val fileEndings = setOf(
    "txt", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "rtf", "csv", "json", "xml",
    "html", "htm", "css", "js", "ts", "kt", "log", "tmp", "bak", "part",
    "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "ico", "heic",
    "mkv", "avi", "wav", "flac", "aac", "ogg", "webm", "mov", "srt",
    "apk", "exe", "dmg", "iso", "zip", "rar", "gz", "tar"
)

private val webName = Regex("^[\\w-]+(\\.[\\w-]+)*\\.[a-zA-Z]{2,}([/?#:].*)?$")
private val localName = Regex("^localhost(:\\d{1,5})?([/?#].*)?$", RegexOption.IGNORE_CASE)
private val ipName = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?::(\\d{1,5}))?([/?#].*)?$")

/** 192.168.1.5, 192.168.1.5:8080 or 10.0.0.2/page: each part must be a real number (0-255, port 1-65535). */
private fun isIpAddress(text: String): Boolean {
    val m = ipName.matchEntire(text) ?: return false
    if (m.groupValues.subList(1, 5).any { it.toInt() > 255 }) return false
    val port = m.groupValues[5]
    return port.isEmpty() || port.toInt() in 1..65535
}

/**
 * Typed or pasted text -> a web address, or null if it is just search words.
 *  - A link inside the text is used as it is.
 *  - localhost and numbers like 192.168.1.5 (with or without :port) open with http://, because a server on your
 *    own computer or network almost never has https.
 *  - A name like example.com opens with https://.
 *  - A file name like notes.txt is not an address, so it is searched for.
 */
fun asAddress(raw: String): String? {
    val t = raw.trim()
    if (t.isEmpty()) return null
    Links.firstUrl(t)?.let { return it }
    if (t.any { it.isWhitespace() }) return null
    if (localName.matches(t) || isIpAddress(t)) return "http://$t"
    if (!webName.matches(t)) return null
    val host = t.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
    return if (host.substringAfterLast('.').lowercase() in fileEndings) null else "https://$t"
}