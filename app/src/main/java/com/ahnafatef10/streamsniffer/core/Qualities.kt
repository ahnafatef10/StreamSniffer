package com.ahnafatef10.streamsniffer.core

import org.json.JSONObject

/** One row of the quality sheet, with everything needed to download it. */
data class Choice(
    val title: String,
    val subtitle: String,
    val bytes: Long?,
    val selector: String,
    /** Short side in pixels used as the fallback limit; 0 = no limit. */
    val sortRes: Int,
    val audioOnly: Boolean,
    /** Estimated size per format id, used for the progress bar. */
    val parts: Map<String, Long>
)

data class VideoCheck(
    val title: String?,
    val duration: Double?,
    val thumbnail: String?,
    /** Number of videos in the post. */
    val count: Int,
    val video: List<Choice>,
    val audio: Choice?
) {
    val all: List<Choice> get() = video + listOfNotNull(audio)
}

class NoFormats(val drm: Boolean) : Exception(if (drm) "ERROR: DRM protected" else "ERROR: no video formats")

object Qualities {
    private val slots = listOf(1080, 720, 480)
    private val standard = listOf(144, 240, 360, 480, 540, 576, 720, 1080, 1440, 2160, 4320)
    private const val MP3_BITS_PER_SECOND = 190_000
    private const val BEST = "bv*+ba/b"
    private val safeId = Regex("[A-Za-z0-9_.=-]+")

    /** Asks for exact format ids when they are safe to put in a selector. */
    private fun selector(ids: List<String>, fallback: String) =
        if (ids.all { safeId.matches(it) }) ids.joinToString("+") + "/" + fallback else fallback

    private class F(
        val id: String, val hasVideo: Boolean, val hasAudio: Boolean, val audioKnown: Boolean,
        val quality: Int, val shortSide: Int, val json: JSONObject, val bytes: Long?
    )

    /** The usual name of a resolution. Vertical and widescreen videos are handled. */
    fun qualityOf(width: Int, height: Int): Int {
        if (height <= 0) return 0
        val q = if (width <= 0) height else {
            val short = minOf(width, height)
            val long = maxOf(width, height)
            maxOf(short, Math.round(long * 9 / 16.0).toInt())
        }
        return standard.firstOrNull { Math.abs(it - q) <= it * 0.02 } ?: q
    }

    /** For each of 1080/720/480 take the closest quality at or below it. */
    fun pick(available: Collection<Int>): List<Int> {
        val sorted = available.filter { it > 0 }.distinct().sortedDescending()
        val picks = slots.mapNotNull { slot -> sorted.firstOrNull { it <= slot } }.distinct()
        // Nothing at 1080p or lower: offer the smallest higher one
        return if (picks.isEmpty()) listOfNotNull(sorted.lastOrNull()) else picks
    }

    fun parse(json: String, knownDuration: Double? = null): VideoCheck {
        val root = JSONObject(json)
        val entries = root.optJSONArray("entries")
        val item = entries?.optJSONObject(0) ?: root
        val count = entries?.length() ?: 1
        val duration = num(item, "duration") ?: knownDuration

        val formats = ArrayList<F>()
        var drm = 0
        val array = item.optJSONArray("formats")
        val raw = if (array != null) (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        else if (text(item, "url") != null) listOf(item) else emptyList()
        for (o in raw) {
            if (o.optBoolean("has_drm", false)) { drm++; continue }
            val id = text(o, "format_id") ?: "0"
            if (text(o, "ext") == "mhtml") continue   // storyboard thumbnails
            val vc = text(o, "vcodec")
            val width = o.optInt("width", 0)
            val height = o.optInt("height", 0)
            val audioExt = text(o, "audio_ext")
            // "none" means the track is absent; a missing value means unknown
            val hasVideo = vc != "none" && !(vc == null && height == 0 && audioExt != null && audioExt != "none")
            val acodec = text(o, "acodec")
            val hasAudio = acodec != "none"
            // Playlists often don't say if a video stream carries sound; the downloader can't tell either
            val audioKnown = acodec != null && acodec != "none"
            if (!hasVideo && !hasAudio) continue
            val short = if (width > 0 && height > 0) minOf(width, height) else height
            formats.add(F(id, hasVideo, hasAudio, audioKnown, if (hasVideo) qualityOf(width, height) else 0, short, o, bytes(o, duration)))
        }
        if (formats.isEmpty()) throw NoFormats(drm > 0)

        val audioOnly = formats.filter { !it.hasVideo }
        val bestAudio = audioOnly.maxWithOrNull(audioOrder)
        val videos = formats.filter { it.hasVideo }

        val choices = ArrayList<Choice>()
        val qualities = pick(videos.map { it.quality })
        for (q in qualities) {
            val v = videos.filter { it.quality == q }.maxWithOrNull(videoOrder) ?: continue
            // Unknown sound + a separate audio track on offer: ask for both. If the video already has
            // sound, merging simply uses the best audio track.
            val a = if (!v.audioKnown && bestAudio != null) bestAudio else null
            val ids = listOfNotNull(v.id, a?.id)
            val total = if (a == null) v.bytes else if (v.bytes != null && a.bytes != null) v.bytes + a.bytes else null
            val parts = LinkedHashMap<String, Long>()
            parts[v.id] = v.bytes ?: 0L
            if (a != null) parts[a.id] = a.bytes ?: 0L
            choices.add(
                if (count > 1) Choice(title(q), subtitle(q), null, BEST, v.shortSide, false, emptyMap())
                else Choice(title(q), subtitle(q), total, selector(ids, BEST), v.shortSide, false, parts)
            )
        }
        if (choices.isEmpty() && videos.isNotEmpty()) {
            val only = if (videos.size == 1 && count == 1) videos[0].bytes else null
            choices.add(Choice("Best available", "Quality not listed by this site", only, BEST, 0, false, emptyMap()))
        }

        val audio = if (formats.none { it.hasAudio }) null else {
            val size = if (duration != null && count == 1) (duration * MP3_BITS_PER_SECOND / 8).toLong() else null
            val wanted = if (bestAudio != null && count == 1) selector(listOf(bestAudio.id), "ba/b") else "ba/b"
            Choice("Audio only", "MP3", size, wanted, 0, true, emptyMap())
        }

        val name = text(root, "title") ?: text(item, "title")
        val thumb = text(item, "thumbnail") ?: text(root, "thumbnail")
        return VideoCheck(name, duration, thumb, count, choices, audio)
    }

    /** Direct files carry no quality information, but the size can be read from the server. */
    fun withFileSize(check: VideoCheck, bytes: Long): VideoCheck {
        val only = check.video.singleOrNull() ?: return check
        if (only.bytes != null || only.parts.isNotEmpty() || bytes <= 0) return check
        return check.copy(video = listOf(only.copy(bytes = bytes)))
    }

    private fun title(q: Int) = if (q >= 4320) "8K" else if (q >= 2160) "4K" else "${q}p"

    private fun subtitle(q: Int) = when {
        q >= 2160 -> "Ultra HD, large file"
        q >= 1440 -> "2K, large file"
        q >= 1080 -> "Full HD"
        q >= 720 -> "HD"
        q > 480 -> "Standard"
        else -> "Data saver"
    }

    /** Larger = better: not watermarked, site preference, plays widely (H.264, SDR), smooth, direct. */
    private val videoOrder: Comparator<F> =
        compareBy<F> { if (text(it.json, "format_note")?.contains("watermark", true) == true) 0 else 1 }
            .thenBy { it.json.optInt("preference", 0) }
            .thenBy { it.json.optInt("source_preference", 0) }
            .thenBy { val c = text(it.json, "vcodec") ?: ""; if (c.startsWith("avc") || c.startsWith("h264")) 1 else 0 }
            .thenBy { if ((text(it.json, "dynamic_range") ?: "SDR") == "SDR") 1 else 0 }
            .thenBy { num(it.json, "fps") ?: 0.0 }
            .thenBy { if (text(it.json, "protocol")?.startsWith("m3u8") == true) 0 else 1 }
            .thenBy { num(it.json, "tbr") ?: 0.0 }

    /** Original language first, then AAC (fits in MP4), then bitrate. */
    private val audioOrder: Comparator<F> =
        compareBy<F> { it.json.optInt("language_preference", -1) }
            .thenBy { it.json.optInt("preference", 0) }
            .thenBy { if (it.id.contains("drc", true)) 0 else 1 }
            .thenBy { val c = text(it.json, "acodec") ?: ""; if (c.startsWith("mp4a") || text(it.json, "ext") == "m4a") 1 else 0 }
            .thenBy { num(it.json, "abr") ?: num(it.json, "tbr") ?: 0.0 }

    private fun bytes(o: JSONObject, duration: Double?): Long? {
        num(o, "filesize")?.let { return it.toLong() }
        num(o, "filesize_approx")?.let { return it.toLong() }
        val kbps = num(o, "tbr") ?: return null
        return duration?.let { (kbps * 1000 / 8 * it).toLong() }
    }

    private fun text(o: JSONObject, k: String): String? =
        if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }

    private fun num(o: JSONObject, k: String): Double? {
        val d = o.optDouble(k, Double.NaN)
        return if (d.isNaN() || d <= 0) null else d
    }
}
