package com.ahnafatef10.streamsniffer.core

/** A media address seen by the browser, with the headers the page used to request it. */
class Found(
    val url: String,
    val kind: LinkKind,
    val page: String,
    val userAgent: String? = null,
    val referer: String? = null,
    val origin: String? = null
) {
    /** Length in seconds, once known. */
    var duration: Double? = null

    /** DRM/protection result from the early check made while the page was browsed; null = not known (yet). */
    @Volatile var protection: Protection? = null

    /**
     * Headers the page's own code set for exactly this address (Authorization and X-* only, never Cookie),
     * as the page hooks reported them. Empty = none seen. Kept in memory only.
     */
    @Volatile var headers: Map<String, String> = emptyMap()

    /** True once the page asked the browser for DRM (a key system). Only a signal from the page hooks; nothing is bypassed. */
    @Volatile var drmRequested: Boolean = false

    /** Picture size in pixels, once a <video> element on the page reported it. */
    @Volatile var width: Int? = null
    @Volatile var height: Int? = null
}

/** The "Videos on this page" list: one entry per video, without pieces or duplicate playlists. */
class VideoList {
    /** One entry per video, by [keyOf]: other addresses of a video that is already listed are not added again. */
    private val items = LinkedHashMap<String, Found>()
    private val manifests = HashMap<String, ManifestInfo>()
    private val children = HashSet<String>()
    /** Pieces named by manifests, without their query strings (so changing tokens do not matter). */
    private val parts = HashSet<String>()
    /** The same pieces with the numbers in their file names ignored (seg1.mp4 -> seg#.mp4). */
    private val partNumbers = HashSet<String>()
    /** Patterns for pieces that a DASH manifest only describes, like seg-$Number$.mp4. By template. */
    private val templates = HashMap<String, Regex>()
    private val initFile = Regex("(?i)(^|[-_.])init([-_.]|\\d|$)")

    /** Returns true if this address is new and can be a video. */
    fun add(f: Found): Boolean {
        if (f.kind == LinkKind.SEGMENT) return false
        if (f.kind == LinkKind.FILE && initFile.containsMatchIn(f.url.substringBefore('?').substringAfterLast('/')))
            return false
        // A piece that a manifest already names is never a video; skipping it keeps the 300-entry limit free
        if (isPart(f)) return false
        val key = keyOf(f.url, f.kind)
        val known = items[key]
        if (known != null) {
            // The same video under another token, or another numbered piece of it: only a longer length is worth keeping
            known.duration = longer(known.duration, f.duration)
            return false
        }
        if (items.size >= 300) return false
        items[key] = f
        return true
    }

    fun addManifest(url: String, info: ManifestInfo) {
        manifests[url] = info
        children.addAll(info.children)
        parts.addAll(info.parts.map { bare(it) })
        partNumbers.addAll(info.parts.map { numbered(it) })
        info.templates.forEach { t -> if (templates.size < 200) templates.getOrPut(t) { templateRegex(t) } }
    }

    fun visible(): List<Found> {
        val masters = manifests.filter { it.value.children.isNotEmpty() }.keys.map { bare(it) }.toSet()
        // Some servers add changing tokens to playlist addresses, so also compare without them
        val bareChildren = children.map { bare(it) }.toSet() - masters
        val shown = items.values.filter { f ->
            f.url !in children &&
                    !(f.kind == LinkKind.HLS && bare(f.url) in bareChildren) &&
                    !isPart(f)
        }
        val lengths = manifestLengths()
        // The longest length known from any source counts
        shown.forEach { f -> f.duration = longer(f.duration, lengths[bare(f.url)]) }
        // Streams first: they are usually the main video
        return shown.sortedBy { if (it.kind == LinkKind.FILE) 1 else 0 }
    }

    /** True for a piece of a stream: listed by a manifest, a numbered sibling of a listed piece, or matching a DASH template. */
    private fun isPart(f: Found): Boolean {
        val name = bare(f.url)
        if (name in parts) return true
        if (f.kind != LinkKind.FILE) return false
        return numbered(f.url) in partNumbers || templates.values.any { it.matches(name) }
    }

    /** The longest length known for each playlist address (a master playlist has none itself, so its qualities count). */
    private fun manifestLengths(): Map<String, Double> {
        val lengths = HashMap<String, Double>()
        for ((url, info) in manifests) {
            var best = info.duration
            for (child in info.children) best = longer(best, manifests[child]?.duration)
            if (best != null) {
                val name = bare(url)
                lengths[name] = maxOf(lengths[name] ?: 0.0, best)
            }
        }
        return lengths
    }

    private fun longer(a: Double?, b: Double?): Double? = if (a == null) b else if (b == null) a else maxOf(a, b)

    /** Turns a DASH template into a pattern for addresses: every $...$ part stands for any text without a slash. */
    private fun templateRegex(template: String): Regex {
        val text = bare(template)
        val out = StringBuilder("^")
        var from = 0
        for (m in placeholder.findAll(text)) {
            out.append(Regex.escape(text.substring(from, m.range.first)))
            out.append(if (m.value == "\$\$") Regex.escape("\$") else "[^/]+")
            from = m.range.last + 1
        }
        out.append(Regex.escape(text.substring(from))).append('$')
        return Regex(out.toString())
    }

    fun get(url: String): Found? = items.values.firstOrNull { it.url == url } ?: items[keyOf(url)]

    /** Empties the list. keep = the address of a media file opened directly as a page. */
    fun clear(keep: String? = null) {
        val kept = keep?.let { k -> items.values.firstOrNull { it.url == k } }
        items.clear()
        manifests.clear()
        children.clear()
        parts.clear()
        partNumbers.clear()
        templates.clear()
        if (kept != null) items[keyOf(kept.url, kept.kind)] = kept
    }

    companion object {
        private val digits = Regex("\\d+")
        /** File names like seg1, segment_02, chunk-3, frag4 (the word must start the name or follow - _ .). */
        private val pieceName = Regex("(?i)(^|[-_.])(seg|segment|chunk|frag|fragment|slice)[-_.]?\\d")
        private val placeholder =
            Regex("""\$(?:RepresentationID|Number|Bandwidth|Time|SubNumber)(?:%0\d+d)?\$|\$\$""")

        /**
         * What makes two addresses the same video: the address without query string and #. Only plain files
         * whose name looks like a stream piece (seg1.mp4, chunk-2.mp4, frag3.mp4) also ignore the numbers in
         * the file name, so those pieces count as one. Other numbered files (episode1.mp4, episode2.mp4) stay
         * separate videos.
         */
        fun keyOf(url: String, kind: LinkKind? = Links.classify(url)): String =
            if (kind == LinkKind.FILE && looksLikePiece(url)) numbered(url) else bare(url)

        /** True if the file name looks like a numbered piece of a stream: seg1, segment_02, chunk-3, frag4, slice5. */
        private fun looksLikePiece(url: String): Boolean =
            pieceName.containsMatchIn(bare(url).substringAfterLast('/'))

        private fun bare(url: String) = url.substringBefore('#').substringBefore('?')

        /** Like [bare], with every number in the file name (not its extension) replaced by #. */
        private fun numbered(url: String): String {
            val path = bare(url)
            val slash = path.lastIndexOf('/') + 1
            val dot = path.lastIndexOf('.')
            val end = if (dot > slash) dot else path.length
            return path.substring(0, slash) + path.substring(slash, end).replace(digits, "#") + path.substring(end)
        }
    }
}