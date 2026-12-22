package com.ahnafatef10.streamsniffer.core

/**
 * What happens to the video codec when a video is saved (Settings > Saving files format).
 * The position is what is stored in the settings, so new values go at the end.
 */
enum class SaveFormat {
    /**
     * Keep an H.264 MP4 as it is, convert every other video to H.264 in an MP4 file.
     * DownloadService does the converting, after the download.
     */
    SMART,

    /** Re-encode every video to H.264 in an MP4 file, even one that already is H.264. */
    ALWAYS,

    /** Save what the site serves, without re-encoding. This is how the app behaved before the setting existed. */
    ORIGINAL;

    companion object {
        const val PREF = "save_format"

        fun of(position: Int): SaveFormat = values().getOrElse(position) { ORIGINAL }
    }
}

/** Everything needed to build one yt-dlp command. */
data class DownloadSpec(
    val url: String,
    val selector: String = "bv*+ba/b",
    val sortRes: Int = 0,
    val audioOnly: Boolean = false,
    /** Headers captured from the browser. Only set for sniffed stream links. */
    val userAgent: String? = null,
    val referer: String? = null,
    val origin: String? = null,
    val cookieFile: String? = null,
    /** Used instead of the site's title, e.g. for a stream called "master". */
    val fileName: String? = null,
    /** True = an ordinary file a website offered (zip, apk, pdf, mkv ...): saved as it is, yt-dlp is not used. */
    val direct: Boolean = false,
    /** True = from Batch download and not looked at yet: DownloadService reads the video and picks the quality first. */
    val auto: Boolean = false,
    /**
     * Headers the page set for exactly [url] (Authorization and X-* only, from Found.headers). Kept in memory only:
     * Jobs saves its fields one by one and does not save this one, so a login token never reaches downloads.json.
     */
    val headers: Map<String, String> = emptyMap(),
    /**
     * From Settings. DownloadService fills it in when the download starts, so a change in Settings also applies to
     * downloads that are still waiting. Not saved with the job. Ignored for audio and for [direct] files.
     */
    val saveFormat: SaveFormat = SaveFormat.ORIGINAL,
    /** True only when DownloadService converts a file it has just downloaded; [url] is then that file. */
    val localFile: Boolean = false,
    /** Where FFmpeg reports how far a conversion is. Only used with [localFile]. */
    val progressFile: String? = null
)

/** An option and its value (null = flag without value). */
typealias Arg = Pair<String, String?>

object Options {

    /** Options shared by "check video" and "download", so headers and cookies stay consistent. */
    private fun common(spec: DownloadSpec): MutableList<Arg> {
        val a = mutableListOf<Arg>(
            "--no-playlist" to null,
            "--playlist-end" to "20",          // safety cap for multi-video posts
            "--socket-timeout" to "30",
            "--retries" to "10",
            "--extractor-retries" to "3"
        )
        spec.userAgent?.takeIf { it.isNotBlank() }?.let { a.add("--user-agent" to clean(it)) }
        spec.referer?.takeIf { it.isNotBlank() }?.let { a.add("--referer" to clean(it)) }
        spec.origin?.takeIf { it.isNotBlank() }?.let { a.add("--add-headers" to "Origin:" + clean(it)) }
        // The page's own headers for this address, one --add-headers each, in the same "Name:Value" form as Origin
        for ((name, value) in forwardable(spec.headers)) a.add("--add-headers" to "$name:$value")
        spec.cookieFile?.let { a.add("--cookies" to it) }
        return a
    }

    private fun clean(v: String) = v.replace("\r", "").replace("\n", "")

    private val headerName = Regex("^[A-Za-z0-9-]{1,64}\$")

    /**
     * The only gate for page headers that go to yt-dlp or to a manifest request: Authorization and X-* by name,
     * and nothing else, so Cookie (and Cookie2, Set-Cookie ...) can never pass, whatever the caller hands in.
     * Cookies travel in the cookie file, per address. A header whose name or value could break the "Name:Value"
     * form (odd characters, line breaks and other control characters) is dropped, not repaired.
     */
    fun forwardable(headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((rawName, rawValue) in headers) {
            val name = rawName.trim()
            if (!headerName.matches(name)) continue
            val lower = name.lowercase()
            if (lower != "authorization" && !(lower.startsWith("x-") && lower.length > 2)) continue
            if (rawValue.isBlank() || rawValue.any { it < ' ' || it == '\u007f' }) continue
            out[name] = rawValue.trim()
        }
        return out
    }

    /** A safe literal file name for yt-dlp's output template (at most 120 bytes). */
    fun safeName(title: String): String {
        // '$' is removed because yt-dlp expands environment variables in file name templates
        var s = title.replace(Regex("[\\\\/:*?\"<>|$\\p{Cntrl}]+"), " ").replace(Regex("\\s+"), " ")
            .trim().trimStart('.', '-', '~', ' ').trim()
        while (s.toByteArray().size > 120) s = s.dropLast(1)
        if (s.isNotEmpty() && s.last().isHighSurrogate()) s = s.dropLast(1)
        return s.trim().ifEmpty { "video" }
    }

    fun info(spec: DownloadSpec): List<Arg> = common(spec) + listOf("--dump-single-json" to null)

    fun download(spec: DownloadSpec, outDir: String): List<Arg> {
        val a = common(spec)
        // Never decided from the address alone: a website must not be able to make yt-dlp read the phone's files
        if (spec.localFile) a.add("--enable-file-urls" to null)
        val name = spec.fileName?.let { safeName(it).replace("%", "%%") } ?: "%(title).80B"
        a.addAll(
            listOf(
                "--newline" to null,
                "--progress-template" to Progress.TEMPLATE,
                "--no-mtime" to null,
                "--continue" to null,
                "--fragment-retries" to "10",
                "--retry-sleep" to "fragment:2",
                // Fail instead of silently saving a video with holes in it
                "--abort-on-unavailable-fragments" to null,
                "--concurrent-fragments" to "3",
                "-P" to outDir,
                "-o" to "$name [%(id).40B].%(ext)s",
                "-f" to spec.selector
            )
        )
        if (spec.audioOnly) {
            a.add("-x" to null)
            a.add("--audio-format" to "mp3")
            a.add("--audio-quality" to "2")
        } else {
            // Only matters if the exact format is gone: closest quality at or below the choice
            if (spec.sortRes > 0) a.add("-S" to "res:${spec.sortRes},fps,vcodec:h264,acodec:aac")
            // Joining and remuxing never re-encode (stream copy). MKV is the fallback for codec mixes MP4 can't hold.
            a.add("--merge-output-format" to "mp4/webm/mkv")
            a.addAll(container(spec))
        }
        return a
    }

    /** The x264 settings used whenever a video is re-encoded. Audio goes to AAC, which MP4 players expect. */
    private const val H264 = "-c:v libx264 -preset veryfast -crf 23 -pix_fmt yuv420p " +
            "-vf scale=trunc(iw/2)*2:trunc(ih/2)*2 -c:a aac -b:a 192k"

    /**
     * A download is only ever copied, never re-encoded. Re-encoding is a separate step on the downloaded file
     * ([DownloadSpec.localFile]), so one place decides which single file is saved.
     */
    private fun container(spec: DownloadSpec): List<Arg> {
        if (!spec.localFile) return listOf("--remux-video" to "ts>mp4")
        val progress = spec.progressFile?.let { " -progress '$it'" } ?: ""
        return listOf("--recode-video" to "mp4", "--postprocessor-args" to "VideoConvertor:$H264$progress")
    }
}