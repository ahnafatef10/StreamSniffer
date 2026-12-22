package com.ahnafatef10.streamsniffer.core

/**
 * What a request is for, as bit flags. WebView does not say, so the ad blocker guesses
 * (see Adblock.guessTypes). Plain numbers on purpose, so they can be combined with "or".
 */
object AdType {
    const val DOCUMENT = 1
    const val SUBDOCUMENT = 2
    const val SCRIPT = 4
    const val IMAGE = 8
    const val STYLESHEET = 16
    const val XHR = 32
    const val MEDIA = 64
    const val FONT = 128
    const val PING = 256
    const val OTHER = 512
    const val ALL = 1023

    /** A rule with no type in it covers everything except whole pages (ALL minus DOCUMENT). */
    const val DEFAULT = 1022

    /** A request whose type we cannot tell could be any of these (SCRIPT, XHR, MEDIA, FONT, PING, OTHER). */
    const val UNSURE = 996
}

/** Host name helpers. */
object AdHost {
    /**
     * Hosting services where every subdomain belongs to a different owner: a.github.io and b.github.io are
     * two separate sites. (blogspot is handled in [registrable], because it comes with country endings.)
     * Not the full Public Suffix List, but the common ones.
     */
    private val shared = setOf(
        "github.io", "gitlab.io", "bitbucket.io", "herokuapp.com", "netlify.app", "vercel.app", "pages.dev",
        "workers.dev", "web.app", "firebaseapp.com", "appspot.com", "azurewebsites.net", "cloudfront.net",
        "surge.sh", "glitch.me", "onrender.com", "fly.dev", "neocities.org", "pythonanywhere.com", "duckdns.org"
    )

    /** With a two-letter country ending, these are endings too (x.ac.bd, x.or.jp, x.co.in): the site is one label before. */
    private val countrySecond = setOf(
        "co", "com", "net", "org", "gov", "edu", "ac", "or", "ne", "go", "gr", "ed", "sch", "mil", "ltd", "plc"
    )

    /** Endings like co.uk, where the site name is the part before them. Not a full list. */
    private val twoPart = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "com.au", "net.au", "org.au", "edu.au", "gov.au",
        "co.nz", "org.nz", "co.jp", "ne.jp", "or.jp", "ac.jp", "co.kr", "or.kr", "co.in", "net.in", "org.in",
        "com.br", "net.br", "org.br", "com.cn", "net.cn", "org.cn", "com.hk", "com.tw", "com.sg", "com.my",
        "com.ph", "com.vn", "co.id", "co.th", "com.tr", "com.mx", "com.ar", "com.co", "com.pe", "com.ua",
        "co.za", "com.ng", "com.eg", "com.pk", "com.bd", "net.bd", "org.bd", "edu.bd", "gov.bd", "co.il",
        "com.sa", "com.lk", "com.np"
    )

    /** Where the host name starts and ends in an address: [start, end). Empty if there is none. */
    fun hostRange(url: String): IntArray {
        val scheme = url.indexOf("://")
        if (scheme < 0) return intArrayOf(0, 0)
        var start = scheme + 3
        var end = url.length
        for (i in start until url.length) {
            val c = url[i]
            if (c == '/' || c == '?' || c == '#') {
                end = i
                break
            }
        }
        if (end < start) end = start
        val at = url.lastIndexOf('@', end - 1)
        if (at >= start) start = at + 1
        val colon = url.indexOf(':', start)
        if (colon in start until end) end = colon
        return intArrayOf(start, end)
    }

    /** The lower-case host of an address, or "" if it has none. */
    fun hostOf(url: String): String {
        val r = hostRange(url)
        return if (r[1] > r[0]) url.substring(r[0], r[1]).lowercase() else ""
    }

    /**
     * The site name part of a host: news.bbc.co.uk gives bbc.co.uk, m.youtube.com gives youtube.com,
     * and a.github.io stays a.github.io (it is not the same site as b.github.io).
     * The ad blocker and the cookie code both use this one function ([Cookies.site] calls it).
     */
    fun registrable(host: String): String {
        val h = host.lowercase().trim().trim('.')
        val p = h.split('.')
        if (p.size <= 2) return h
        if (h.all { it.isDigit() || it == '.' }) return h   // an IP address
        val last2 = p[p.size - 2] + "." + p[p.size - 1]
        // Shared hosting: the owner's own name is one more label (a.github.io)
        if (last2 in shared) return p[p.size - 3] + "." + last2
        // blogspot.com, blogspot.co.uk, blogspot.in ...: everything from the label before "blogspot"
        val blog = p.indexOf("blogspot")
        if (blog >= 1 && blog < p.size - 1) return p.subList(blog - 1, p.size).joinToString(".")
        // Country endings like co.uk or ac.bd: one more label
        val countryEnding = last2 in twoPart || (p[p.size - 1].length == 2 && p[p.size - 2] in countrySecond)
        return if (countryEnding) p[p.size - 3] + "." + last2 else last2
    }

    fun isSameOrChild(host: String, domain: String): Boolean = host == domain || host.endsWith(".$domain")
}

private fun isTok(c: Char) = (c in 'a'..'z') || (c in '0'..'9')

/** What the ^ sign in a rule stands for: anything except letters, digits and _ - . % */
private fun isSeparator(c: Char) = !(isTok(c) || c == '_' || c == '-' || c == '.' || c == '%' || c.code > 127)

/** Where a part (letters, ^ signs) matches exactly at pos: the end of the match, or -1. */
private fun matchAt(part: String, url: String, pos: Int): Int {
    var u = pos
    for (ch in part) {
        if (ch == '^') {
            if (u == url.length) continue   // the end of the address also counts as a separator
            if (!isSeparator(url[u])) return -1
            u++
        } else {
            if (u >= url.length || url[u] != ch) return -1
            u++
        }
    }
    return u
}

/** The end of the first match of a part at or after from, or -1. */
private fun findEnd(part: String, url: String, from: Int): Int {
    var s = from
    while (s <= url.length) {
        if (part[0] != '^') {
            s = url.indexOf(part[0], s)
            if (s < 0) return -1
        }
        val e = matchAt(part, url, s)
        if (e >= 0) return e
        s++
    }
    return -1
}

/** One request, prepared for matching. The address is lower case. */
class Req(
    val url: String,
    val hostStart: Int,
    val hostEnd: Int,
    val types: Int,
    val thirdParty: Boolean,
    /** The host of the page that asked ("" if unknown). */
    val pageHost: String
)

/**
 * One address rule, split up for fast matching.
 * parts: the rule text cut at every * sign (so each part has only letters and ^ signs).
 * party: 0 = any request, 1 = only third-party, 2 = only first-party.
 */
class NetRule(
    private val parts: Array<String>,
    private val hostAnchor: Boolean,
    private val startAnchor: Boolean,
    private val endAnchor: Boolean,
    val types: Int,
    private val party: Int,
    private val include: Array<String>?,
    private val exclude: Array<String>?,
    val important: Boolean,
    /** An exception that switches the blocker off for a whole page. */
    val document: Boolean
) {
    fun matches(q: Req): Boolean {
        if ((types and q.types) == 0) return false
        if (party == 1 && !q.thirdParty) return false
        if (party == 2 && q.thirdParty) return false
        val inc = include
        if (inc != null && inc.none { AdHost.isSameOrChild(q.pageHost, it) }) return false
        val exc = exclude
        if (exc != null && exc.any { AdHost.isSameOrChild(q.pageHost, it) }) return false
        return matchesAddress(q)
    }

    /**
     * A whole word that every matching address must contain. Rules are filed under it,
     * so a request only has to be compared with the few rules that share one of its words.
     */
    fun token(): String? {
        var best: String? = null
        for (pi in parts.indices) {
            val part = parts[pi]
            var i = 0
            while (i < part.length) {
                if (!isTok(part[i])) {
                    i++
                    continue
                }
                var j = i + 1
                while (j < part.length && isTok(part[j])) j++
                // Safe only if the word cannot be a piece of a longer word in the address
                val leftOk = if (i > 0) true else (pi == 0 && (hostAnchor || startAnchor))
                val rightOk = if (j < part.length) true else (pi == parts.size - 1 && endAnchor)
                val current = best
                if (leftOk && rightOk && j - i >= 2 && (current == null || j - i > current.length)) {
                    best = part.substring(i, j)
                }
                i = j
            }
        }
        return best
    }

    private fun matchesAddress(q: Req): Boolean {
        val url = q.url
        if (hostAnchor) {
            // || means: starts at the beginning of the host or right after a dot in it
            var s = q.hostStart
            while (s < q.hostEnd) {
                if (matchFrom(url, s)) return true
                val dot = url.indexOf('.', s)
                if (dot < 0 || dot >= q.hostEnd) break
                s = dot + 1
            }
            return false
        }
        if (startAnchor) return matchFrom(url, 0)
        val head = parts[0][0]
        var s = 0
        while (s <= url.length) {
            if (head != '^') {
                s = url.indexOf(head, s)
                if (s < 0) return false
            }
            if (matchFrom(url, s)) return true
            s++
        }
        return false
    }

    /** All parts, in order, with the first one starting exactly at start. */
    private fun matchFrom(url: String, start: Int): Boolean {
        var pos = matchAt(parts[0], url, start)
        if (pos < 0) return false
        if (parts.size == 1) return !endAnchor || pos == url.length
        for (i in 1 until parts.size) {
            val part = parts[i]
            if (i == parts.size - 1 && endAnchor) {
                var s = pos
                while (s <= url.length) {
                    if (matchAt(part, url, s) == url.length) return true
                    s++
                }
                return false
            }
            pos = findEnd(part, url, pos)
            if (pos < 0) return false
        }
        return true
    }
}

/** Rules filed by word (see NetRule.token). */
private class RuleIndex {
    private val buckets = HashMap<String, ArrayList<NetRule>>()
    private val loose = ArrayList<NetRule>()
    var size = 0
        private set

    fun add(rule: NetRule) {
        size++
        val token = rule.token()
        if (token == null) loose.add(rule) else buckets.getOrPut(token) { ArrayList(2) }.add(rule)
    }

    fun find(q: Req): NetRule? {
        val url = q.url
        val n = minOf(url.length, 2048)
        var i = 0
        while (i < n) {
            if (isTok(url[i])) {
                var j = i + 1
                while (j < n && isTok(url[j])) j++
                if (j - i >= 2) {
                    val list = buckets[url.substring(i, j)]
                    if (list != null) {
                        for (r in list) if (r.matches(q)) return r
                    }
                }
                i = j
            } else {
                i++
            }
        }
        for (r in loose) if (r.matches(q)) return r
        return null
    }
}

/**
 * Plain host rules (||example.com^ and bare host names like ads.example.com$image), kept as
 * numbers instead of objects. AdGuard's lists have about half a million of these, and as
 * NetRule objects they would need over 100 MB; here they take about 4 MB.
 *
 * Each entry is one Long: the top 52 bits are a hash of the host name, the low 12 bits are
 * the resource types (10 bits) and the party flag (2 bits). A request matches if its host,
 * or any host above it (a.b.com, b.com, com), is in the table.
 */
class HostTable {
    private var keys = LongArray(4096)
    private var count = 0
    @Volatile private var sealed = false

    val size: Int get() = count

    fun add(host: String, types: Int, party: Int) {
        if (sealed || host.isEmpty()) return
        if (count == keys.size) keys = keys.copyOf(keys.size * 2)
        val flags = (types and 1023).toLong() or (party.toLong() shl 10)
        keys[count++] = (hash(host, 0, host.length) shl 12) or flags
    }

    /** Sorts the table. Call once, after the last add and before the first matches. */
    fun seal() {
        if (sealed) return
        java.util.Arrays.sort(keys, 0, count)
        keys = keys.copyOf(count)
        sealed = true
    }

    fun matches(q: Req): Boolean {
        if (!sealed || count == 0) return false
        val url = q.url
        var s = q.hostStart
        while (s < q.hostEnd) {
            if (hit(hash(url, s, q.hostEnd), q)) return true
            val dot = url.indexOf('.', s)
            if (dot < 0 || dot >= q.hostEnd) break
            s = dot + 1
        }
        return false
    }

    private fun hit(h: Long, q: Req): Boolean {
        val k = keys
        val low = h shl 12
        var lo = 0
        var hi = k.size
        while (lo < hi) {   // first entry that is >= low
            val mid = (lo + hi) ushr 1
            if (k[mid] < low) lo = mid + 1 else hi = mid
        }
        var i = lo
        while (i < k.size && (k[i] ushr 12) == h) {
            val flags = (k[i] and 0xFFF).toInt()
            val party = flags shr 10
            if ((flags and 1023 and q.types) != 0 &&
                (party == 0 || (party == 1 && q.thirdParty) || (party == 2 && !q.thirdParty))
            ) return true
            i++
        }
        return false
    }

    private companion object {
        /** 52-bit hash of text[from, to). */
        fun hash(text: String, from: Int, to: Int): Long {
            var h = -3750763034362895579L
            for (i in from until to) h = (h xor text[i].code.toLong()) * 1099511628211L
            h = h xor (h ushr 33)
            h *= -49064778989728563L
            h = h xor (h ushr 33)
            h *= -4265267296055464877L
            h = h xor (h ushr 33)
            return h ushr 12
        }
    }
}

/** Every address rule from the filter lists. Built once, then only read, so any thread may ask it. */
class AdMatcher {
    private val blockIndex = RuleIndex()
    private val importantIndex = RuleIndex()
    private val allowIndex = RuleIndex()
    private val pageAllows = ArrayList<NetRule>()
    private val blockHosts = HostTable()
    private val allowHosts = HostTable()

    val ruleCount: Int
        get() = blockIndex.size + importantIndex.size + allowIndex.size + pageAllows.size +
                blockHosts.size + allowHosts.size

    /** Call once after the last add(), before the first isBlocked(). */
    fun seal() {
        blockHosts.seal()
        allowHosts.seal()
    }

    fun add(parsed: AdParser.Parsed) {
        val host = parsed.host
        if (host != null) {
            (if (parsed.exception) allowHosts else blockHosts).add(host, parsed.types, parsed.party)
            return
        }
        val r = parsed.rule ?: return
        when {
            parsed.exception -> if (r.document) pageAllows.add(r) else allowIndex.add(r)
            r.document -> {}   // blocking whole pages is not done here
            r.important -> importantIndex.add(r)
            else -> blockIndex.add(r)
        }
    }

    /** url must be lower case. A rule with $important wins over an exception rule. */
    fun isBlocked(url: String, pageHost: String, types: Int): Boolean {
        val q = request(url, pageHost, types) ?: return false
        if (importantIndex.find(q) != null) return true
        if (blockIndex.find(q) == null && !blockHosts.matches(q)) return false
        return allowIndex.find(q) == null && !allowHosts.matches(q)
    }

    /** True if an exception rule ($document) switches blocking off for this page. */
    fun pageAllowed(pageUrl: String): Boolean {
        if (pageAllows.isEmpty()) return false
        val url = pageUrl.lowercase()
        val q = request(url, AdHost.hostOf(url), AdType.DOCUMENT) ?: return false
        return pageAllows.any { it.matches(q) }
    }

    private fun request(url: String, pageHost: String, types: Int): Req? {
        val range = AdHost.hostRange(url)
        if (range[1] <= range[0]) return null
        val host = url.substring(range[0], range[1])
        val third = pageHost.isNotEmpty() && AdHost.registrable(host) != AdHost.registrable(pageHost)
        return Req(url, range[0], range[1], types, third, pageHost)
    }
}

/** A rule that hides page elements, for sites that are not excluded. */
class CosmeticRule(val selector: String, val exclude: Array<String>?)

/** The "hide this box" rules. */
class CosmeticSet {
    /** Selectors for every site, without repeats. */
    val generic = LinkedHashSet<String>()
    private val byDomain = HashMap<String, ArrayList<CosmeticRule>>()

    fun addGeneric(selector: String) {
        if (generic.size < MAX_GENERIC) generic.add(selector)
    }

    fun addFor(domain: String, rule: CosmeticRule) {
        byDomain.getOrPut(domain) { ArrayList(2) }.add(rule)
    }

    /** site#@#selector: do not hide this selector on that site (or below it). */
    private val exceptions = HashMap<String, HashSet<String>>()

    fun addException(domain: String, selector: String) {
        exceptions.getOrPut(domain) { HashSet(2) }.add(selector)
    }

    /** Selectors that the lists say must not be hidden on this host. Usually empty. */
    fun exceptionsFor(host: String): Set<String> {
        if (exceptions.isEmpty() || host.isEmpty()) return emptySet()
        var out: HashSet<String>? = null
        var h = host
        while (true) {
            val e = exceptions[h]
            if (e != null) {
                val set = out ?: HashSet<String>().also { out = it }
                set.addAll(e)
            }
            val dot = h.indexOf('.')
            if (dot < 0) break
            h = h.substring(dot + 1)
        }
        return out ?: emptySet()
    }

    /** Selectors that only apply to this host (rules for it, or for a domain above it). */
    fun forHost(host: String): List<String> {
        if (host.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        var h = host
        while (true) {
            val rules = byDomain[h]
            if (rules != null) {
                for (r in rules) {
                    val ex = r.exclude
                    if (ex == null || ex.none { AdHost.isSameOrChild(host, it) }) out.add(r.selector)
                }
            }
            val dot = h.indexOf('.')
            if (dot < 0) break
            h = h.substring(dot + 1)
        }
        return out
    }

    companion object {
        /**
         * Every page gets these, so the number is kept down (all of AdGuard's current ones are
         * about 14,000, around 230 KB of text).
         */
        const val MAX_GENERIC = 16000
    }
}

/**
 * Reads AdGuard / Adblock Plus filter lines. Supported: address rules (||, |, *, ^, @@,
 * $third-party, $domain=, $important, resource types) and plain hide rules (##selector,
 * and site#@#selector to switch one off).
 * Everything else (scripts, extended CSS, $redirect, $removeparam ...) is skipped, not guessed.
 */
object AdParser {
    /** Either a full rule, or (host != null) a plain host rule for the HostTable. */
    class Parsed(
        val rule: NetRule?,
        val exception: Boolean,
        val host: String? = null,
        val types: Int = 0,
        val party: Int = 0
    )

    /** Endings that are file types, not domains: "banner.gif" is not a host name. */
    private val fileEndings = setOf(
        "js", "css", "gif", "png", "jpg", "jpeg", "php", "html", "htm", "swf", "json", "xml", "txt",
        "mp4", "svg", "ico", "webp", "asp", "aspx", "jsp", "mp3", "ogg", "webm", "woff", "woff2", "ttf"
    )

    private fun hostChars(t: String): Boolean {
        for (ch in t) if (!(isTok(ch) || ch == '.' || ch == '-' || ch == '_')) return false
        return true
    }

    /** True for text like ads.example.com (letters, digits, dots, dashes, ending in a real-looking domain ending). */
    private fun looksLikeHost(t: String): Boolean {
        if (t.length < 4 || t.startsWith('.') || t.endsWith('.') || t.contains("..") || !hostChars(t)) return false
        val last = t.substringAfterLast('.', "")
        if (last.length < 2 || last.length > 24 || last in fileEndings) return false
        return last.all { it in 'a'..'z' }
    }

    private val unsupportedCss = listOf(
        ":-abp-", ":has-text(", ":contains(", ":matches-", ":xpath(", ":nth-ancestor(", ":upward(",
        ":remove(", ":style(", ":-js(", ":watch-attr(", ":others(", ":if(", ":if-not(", ":min-text-length("
    )

    private val marks = listOf("##", "#@#", "#?#", "#\$#", "#%#", "#@?#", "#@\$#", "#@%#", "#\$?#", "#@\$?#")

    /** Reads one line of a filter list into the matcher or the cosmetic set. */
    fun feed(raw: String, matcher: AdMatcher, cosmetic: CosmeticSet) {
        val line = raw.trim()
        if (line.isEmpty()) return
        val first = line[0]
        if (first == '!' || first == '[') return
        val mark = cosmeticMark(line)
        if (mark >= 0) {
            if (line.startsWith("##", mark)) {
                addHide(line.substring(0, mark), line.substring(mark + 2), cosmetic)
            } else if (line.startsWith("#@#", mark)) {
                addHideException(line.substring(0, mark), line.substring(mark + 3), cosmetic)
            }
            return
        }
        if (first == '#') return
        net(line)?.let { matcher.add(it) }
    }

    /** Where the # of a page-rule marker is, or -1 if the line is an address rule. */
    private fun cosmeticMark(line: String): Int {
        val i = line.indexOf('#')
        if (i < 0) return -1
        for (k in 0 until i) {
            val c = line[k]
            if (!(c.isLetterOrDigit() || c == '.' || c == ',' || c == '~' || c == '-' || c == '_' || c == '*')) return -1
        }
        for (m in marks) if (line.startsWith(m, i)) return i
        return -1
    }

    private fun usable(selector: String): Boolean {
        if (selector.isEmpty() || selector.length > 300) return false
        val c = selector[0]
        if (c == '^' || c == '+') return false   // HTML filters and scriptlets
        if (selector == "*" || selector == "body" || selector == "html") return false
        if (selector.contains('{') || selector.contains('}')) return false
        for (ch in selector) if (ch < ' ' || ch == '\u2028' || ch == '\u2029') return false
        return unsupportedCss.none { selector.contains(it) }
    }

    private fun addHide(domains: String, selector: String, set: CosmeticSet) {
        val css = selector.trim()
        if (!usable(css)) return
        if (domains.isEmpty()) {
            set.addGeneric(css)
            return
        }
        val include = ArrayList<String>()
        val exclude = ArrayList<String>()
        for (d in domains.split(',')) {
            val t = d.trim().lowercase()
            if (t.isEmpty() || t.contains('*')) continue   // site.* rules are not supported
            if (t.startsWith("~")) exclude.add(t.substring(1)) else include.add(t)
        }
        if (include.isEmpty()) return
        val rule = CosmeticRule(css, if (exclude.isEmpty()) null else exclude.toTypedArray())
        for (d in include) set.addFor(d, rule)
    }

    private fun addHideException(domains: String, selector: String, set: CosmeticSet) {
        val css = selector.trim()
        if (css.isEmpty() || domains.isEmpty()) return   // a rule for every site is not supported
        for (d in domains.split(',')) {
            val t = d.trim().lowercase()
            if (t.isEmpty() || t.startsWith("~") || t.contains('*')) continue
            set.addException(t, css)
        }
    }

    private fun typeOf(name: String): Int? = when (name) {
        "script" -> AdType.SCRIPT
        "image" -> AdType.IMAGE
        "stylesheet", "css" -> AdType.STYLESHEET
        "xmlhttprequest", "xhr" -> AdType.XHR
        "subdocument", "frame" -> AdType.SUBDOCUMENT
        "media" -> AdType.MEDIA
        "font" -> AdType.FONT
        "ping" -> AdType.PING
        "other", "object", "object-subrequest", "websocket", "webrtc" -> AdType.OTHER
        else -> null
    }

    /** One address rule, or null if it is not a kind we can apply. */
    fun net(raw: String): Parsed? {
        var s = raw
        var exception = false
        if (s.startsWith("@@")) {
            exception = true
            s = s.substring(2)
        }

        var options = ""
        val dollar = s.lastIndexOf('$')
        if (dollar >= 0) {
            val tail = s.substring(dollar + 1)
            if (tail.isNotEmpty() && (tail[0].isLetter() || tail[0] == '~') && !tail.contains('*') && !tail.contains('^')) {
                options = tail
                s = s.substring(0, dollar)
            }
        }
        if (s.length > 2 && s.startsWith("/") && s.endsWith("/")) return null   // regular expression rules

        var types = 0
        var negTypes = 0
        var party = 0
        var important = false
        var document = false
        val includeList = ArrayList<String>()
        val excludeList = ArrayList<String>()
        if (options.isNotEmpty()) {
            for (opt in options.split(',')) {
                var name = opt.trim().lowercase()
                var value = ""
                val eq = name.indexOf('=')
                if (eq >= 0) {
                    value = name.substring(eq + 1)
                    name = name.substring(0, eq)
                }
                var neg = false
                if (name.startsWith("~")) {
                    neg = true
                    name = name.substring(1)
                }
                when (name) {
                    "third-party", "3p" -> party = if (neg) 2 else 1
                    "first-party", "1p" -> party = if (neg) 1 else 2
                    "important" -> important = true
                    "match-case" -> {}
                    "domain", "from" -> {
                        for (d in value.split('|')) {
                            if (d.isEmpty() || d.contains('*') || d.contains('/')) return null
                            if (d.startsWith("~")) excludeList.add(d.substring(1)) else includeList.add(d)
                        }
                    }
                    "document", "doc" -> {
                        if (neg) {
                            negTypes = negTypes or AdType.DOCUMENT
                        } else {
                            document = true
                            types = types or AdType.DOCUMENT
                        }
                    }
                    "all" -> types = AdType.ALL
                    else -> {
                        val t = typeOf(name) ?: return null   // $redirect, $removeparam, $popup ... are not supported
                        if (neg) {
                            negTypes = negTypes or t
                        } else {
                            types = types or t
                        }
                    }
                }
            }
        }
        var mask = if (types == 0) AdType.DEFAULT else types
        if (negTypes != 0) mask = mask and negTypes.inv()
        if (mask == 0) return null

        var hostAnchor = false
        var startAnchor = false
        var endAnchor = false
        var p = s
        if (p.startsWith("||")) {
            hostAnchor = true
            p = p.substring(2)
        } else if (p.startsWith("|")) {
            startAnchor = true
            p = p.substring(1)
        }
        if (p.endsWith("|")) {
            endAnchor = true
            p = p.substring(0, p.length - 1)
        }
        p = p.lowercase()
        if (p.startsWith("*")) {
            hostAnchor = false
            startAnchor = false
        }
        if (p.endsWith("*")) endAnchor = false
        val parts = p.split('*').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        // A rule with nothing but ^ signs would match far too much
        if (parts.none { part -> part.any { isTok(it) } }) return null

        // Plain host rules go to the compact table (no $domain=, no $important)
        if (includeList.isEmpty() && excludeList.isEmpty() && !important && !document && parts.size == 1 && !endAnchor) {
            val only = parts[0]
            if (hostAnchor && only.endsWith("^") && hostChars(only.dropLast(1)) && only.length > 2 &&
                !only.dropLast(1).startsWith('.') && !only.dropLast(1).endsWith('.') && !only.contains("..")
            ) {
                return Parsed(null, exception, only.dropLast(1), mask, party)   // ||example.com^
            }
            if (!hostAnchor && !startAnchor && looksLikeHost(only)) {
                return Parsed(null, exception, only, mask, party)               // example.com$image
            }
        }

        val rule = NetRule(
            parts.toTypedArray(), hostAnchor, startAnchor, endAnchor, mask, party,
            if (includeList.isEmpty()) null else includeList.toTypedArray(),
            if (excludeList.isEmpty()) null else excludeList.toTypedArray(),
            important, document && exception
        )
        return Parsed(rule, exception)
    }
}