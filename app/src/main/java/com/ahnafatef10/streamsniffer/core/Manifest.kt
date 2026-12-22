package com.ahnafatef10.streamsniffer.core

import java.net.URL

/** What the video list needs to know about a playlist or manifest. */
data class ManifestInfo(
    /** Quality or audio playlists that belong to a master playlist. */
    val children: List<String>,
    /** Pieces of the stream (segments, init files) that must not be listed as videos. */
    val parts: List<String>,
    val duration: Double?,
    /** Address patterns of pieces that a DASH manifest describes without listing them, like https://site/seg-$Number$.mp4 */
    val templates: List<String> = emptyList()
)

object Manifest {
    private val uri = Regex("URI=\"([^\"]+)\"")
    private val baseUrl = Regex("<BaseURL[^>]*>([^<]+)</BaseURL>")
    private val templateTag = Regex("<SegmentTemplate\\b[^>]*>")
    private val listedTag = Regex("<(?:SegmentURL|Initialization)\\b[^>]*>")
    private val pieceRef = Regex("\\s(?:media|initialization|sourceURL)=\"([^\"]+)\"")

    fun parse(url: String, text: String): ManifestInfo {
        val t = text.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        if (t.startsWith("#EXTM3U")) return hls(url, t)
        if (t.contains("<MPD")) {
            val bases = baseUrl.findAll(t).mapNotNull { resolve(url, unescape(it.groupValues[1].trim())) }.toList()
            val parts = LinkedHashSet<String>(bases)
            val templates = LinkedHashSet<String>()
            // Pieces the manifest names itself: listed ones are parts, templates (seg-$Number$.mp4) are patterns for parts.
            // A relative name counts from the manifest and from each BaseURL.
            for (root in listOf(url) + bases) {
                for (tag in listedTag.findAll(t)) {
                    for (ref in pieceRef.findAll(tag.value)) resolve(root, unescape(ref.groupValues[1]))?.let { parts.add(it) }
                }
                for (tag in templateTag.findAll(t)) {
                    for (ref in pieceRef.findAll(tag.value)) resolve(root, unescape(ref.groupValues[1]))?.let { templates.add(it) }
                }
            }
            return ManifestInfo(emptyList(), parts.toList(), dashDuration(t), templates.toList())
        }
        return ManifestInfo(emptyList(), emptyList(), null)
    }

    private fun resolve(base: String, ref: String): String? =
        try { URL(URL(base), ref).toString() } catch (e: Exception) { null }

    private val entity = Regex("&(#[xX][0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);")

    /**
     * An XML file writes & as &amp; (and < > " ' and numbers like &#38; in the same way), so an address read
     * from it must be turned back: a=1&amp;b=2 -> a=1&b=2. One pass only, so "&amp;lt;" becomes "&lt;".
     */
    private fun unescape(s: String): String {
        if ('&' !in s) return s
        return entity.replace(s) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                else -> {
                    val code = if (e[1] == 'x' || e[1] == 'X') e.substring(2).toIntOrNull(16) else e.substring(1).toIntOrNull()
                    if (code != null && code > 0 && Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
                }
            }
        }
    }

    private fun hls(url: String, text: String): ManifestInfo {
        val children = LinkedHashSet<String>()
        val parts = LinkedHashSet<String>()
        var variantNext = false
        var seconds = 0.0
        var ended = false
        for (line in text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) {
            when {
                line.startsWith("#EXT-X-STREAM-INF") -> variantNext = true
                line.startsWith("#EXT-X-MEDIA:") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF") ->
                    uri.find(line)?.let { m -> resolve(url, m.groupValues[1])?.let { children.add(it) } }
                line.startsWith("#EXT-X-MAP") ->
                    uri.find(line)?.let { m -> resolve(url, m.groupValues[1])?.let { parts.add(it) } }
                line.startsWith("#EXTINF:") ->
                    seconds += line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
                line.startsWith("#EXT-X-ENDLIST") -> ended = true
                !line.startsWith("#") -> {
                    val address = resolve(url, line)
                    if (address != null) (if (variantNext) children else parts).add(address)
                    variantNext = false
                }
            }
        }
        // Live streams have no fixed length
        return ManifestInfo(children.toList(), parts.toList(), if (ended && seconds > 0) seconds else null)
    }

    private fun dashDuration(text: String): Double? {
        val m = Regex("mediaPresentationDuration=\"PT(?:([\\d.]+)H)?(?:([\\d.]+)M)?(?:([\\d.]+)S)?\"")
            .find(text) ?: return null
        fun v(i: Int) = m.groupValues[i].toDoubleOrNull() ?: 0.0
        val s = v(1) * 3600 + v(2) * 60 + v(3)
        return if (s > 0) s else null
    }
}