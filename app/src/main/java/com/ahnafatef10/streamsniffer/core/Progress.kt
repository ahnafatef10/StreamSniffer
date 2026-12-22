package com.ahnafatef10.streamsniffer.core

/** One machine-readable progress line printed by yt-dlp. */
data class Tick(
    val id: String, val done: Long, val total: Long?, val estimate: Long?,
    val speed: Double?, val eta: Long?, val fragment: Int?, val fragments: Int?
)

data class Snapshot(val percent: Int, val done: Long, val total: Long?, val speed: Double?, val eta: Long?)

object Progress {
    private const val PREFIX = "SSP|"
    const val TEMPLATE = "download:SSP|%(info.format_id)s|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|" +
        "%(progress.total_bytes_estimate)s|%(progress.speed)s|%(progress.eta)s|" +
        "%(progress.fragment_index)s|%(progress.fragment_count)s"

    fun parse(line: String): Tick? {
        val i = line.indexOf(PREFIX)
        if (i < 0) return null
        val f = line.substring(i + PREFIX.length).trim().split('|')
        if (f.size != 8) return null
        fun n(s: String) = s.toDoubleOrNull()
        return Tick(
            f[0], n(f[1])?.toLong() ?: return null, n(f[2])?.toLong(), n(f[3])?.toLong(),
            n(f[4]), n(f[5])?.toLong(), n(f[6])?.toInt(), n(f[7])?.toInt()
        )
    }
}

/** Combines video and audio downloads into one bar that never moves backwards. */
class Tracker(private val sizes: Map<String, Long>, expectedParts: Int) {
    private class Part(var done: Long, var total: Long?, var fraction: Double)

    private val parts = LinkedHashMap<String, Part>()
    private val expected = maxOf(1, expectedParts, sizes.size)
    private var shown = 0

    fun update(t: Tick): Snapshot {
        val p = parts.getOrPut(t.id) { Part(0, null, 0.0) }
        p.done = t.done
        val known = sizes[t.id]?.takeIf { it > 0 }
        val fraction = when {
            t.total != null && t.total > 0 -> t.done.toDouble() / t.total
            t.fragments != null && t.fragments > 0 && t.fragment != null -> t.fragment.toDouble() / t.fragments
            t.estimate != null && t.estimate > 0 -> t.done.toDouble() / t.estimate
            known != null -> t.done.toDouble() / known
            else -> 0.0
        }
        p.fraction = fraction.coerceIn(0.0, 1.0)
        p.total = t.total ?: t.estimate ?: known

        val waiting = sizes.filterKeys { it !in parts }
        val allKnown = parts.values.all { it.total != null } &&
            parts.size + waiting.count { it.value > 0 } >= expected
        val done = parts.values.sumOf { it.done }
        val total = if (allKnown) parts.values.sumOf { maxOf(it.total!!, it.done) } + waiting.values.sum() else null
        val ratio = if (total != null && total > 0) done.toDouble() / total
        else parts.values.sumOf { it.fraction } / maxOf(expected, parts.size)
        shown = maxOf(shown, (ratio * 100).toInt().coerceIn(0, 99))
        val eta = if (total != null && t.speed != null && t.speed > 0) ((total - done) / t.speed).toLong() else t.eta
        return Snapshot(shown, done, total, t.speed, eta)
    }
}
