package com.ahnafatef10.streamsniffer.core

/** Why a line on the Batch download page will be skipped. */
enum class LineProblem(val label: String) { DUPLICATE("Duplicate link"), NOT_A_LINK("Not a link") }

data class BatchLine(val text: String, val problem: LineProblem?)

object Batch {
    private val joined = Regex("""[,;](?=https?://)""", RegexOption.IGNORE_CASE)
    private val spaces = Regex("""\s+""")

    /** Endings yt-dlp does not handle. These are fetched directly, like a file a website offers. */
    private val plainFiles = setOf(
        "zip", "rar", "7z", "tar", "gz", "apk", "exe", "msi", "dmg", "iso", "pdf", "doc", "docx",
        "xls", "xlsx", "ppt", "pptx", "epub", "txt", "csv", "jpg", "jpeg", "png", "gif", "webp"
    )

    /** Pasted text -> one entry per link. A line with no link in it is kept as it is, so it can be flagged. */
    fun split(pasted: String): List<String> {
        val out = ArrayList<String>()
        for (raw in pasted.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val words = line.replace(joined, " ").split(spaces)
            val links = words.mapNotNull { Links.firstUrl(it) }
            if (links.isNotEmpty()) {
                out.addAll(links)
                continue
            }
            // Links written without https://
            val addresses = words.mapNotNull { asAddress(it) }
            if (addresses.size == words.size) out.addAll(addresses) else out.add(line)
        }
        return out
    }

    /** Marks the lines that will be skipped: text that is no link, and links that are already higher in the list. */
    fun check(lines: List<String>): List<BatchLine> {
        val seen = HashSet<String>()
        return lines.map { line ->
            val problem = when {
                !isLink(line) -> LineProblem.NOT_A_LINK
                !seen.add(key(line)) -> LineProblem.DUPLICATE
                else -> null
            }
            BatchLine(line, problem)
        }
    }

    /**
     * Same checks as [check], for the text in the Links box while it is being edited: one answer per line, in the
     * same order. A blank line gets null (no mark, not counted); every other line is trimmed and checked.
     */
    fun checkEdited(lines: List<String>): List<BatchLine?> {
        val seen = HashSet<String>()
        return lines.map { raw ->
            val line = raw.trim()
            if (line.isEmpty()) {
                null
            } else {
                val problem = when {
                    !isLink(line) -> LineProblem.NOT_A_LINK
                    !seen.add(key(line)) -> LineProblem.DUPLICATE
                    else -> null
                }
                BatchLine(line, problem)
            }
        }
    }

    private fun isLink(s: String): Boolean {
        if (s.any { it.isWhitespace() }) return false
        if (!s.startsWith("http://") && !s.startsWith("https://")) return false
        val host = Links.host(s)
        return host == "localhost" || host.indexOf('.') in 1 until host.length - 1
    }

    /** http/https, "www." and a closing "/" don't make a different link. The path stays case-sensitive (video ids). */
    private fun key(url: String): String {
        val rest = url.substringAfter("://")
        val end = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        return rest.substring(0, end).lowercase().removePrefix("www.") + rest.substring(end).trimEnd('/')
    }

    /** The last part of the address's path, e.g. "setup.apk". Empty if there is no path. */
    fun fileName(url: String): String = url.substringBefore('#').substringBefore('?')
        .substringAfter("://").substringAfter('/', "").trimEnd('/').substringAfterLast('/')

    fun isPlainFile(url: String): Boolean = fileName(url).substringAfterLast('.', "").lowercase() in plainFiles
}
