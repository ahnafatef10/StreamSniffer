package com.ahnafatef10.streamsniffer.core

import kotlin.math.abs

/**
 * Decides which of the detected videos are probably what the person came for, and which are probably
 * ads, hover previews or another copy of a video that is already listed.
 *
 * No single rule is reliable ("hide everything under 30 seconds" would hide a short clip on a social feed),
 * so every video collects points from several weak signals and only a clear pile of them counts as a doubt.
 * Doubtful videos are never deleted: they are returned in [Split.folded] and the panel keeps them one tap away.
 *
 * Plain Kotlin, no Android: it can be tested with ordinary unit tests.
 */
object Relevance {

    /**
     * [shown]: list these as usual. [folded]: probably ads or previews, behind a "show" row.
     * A copy of a video that is already listed is in neither. Both lists keep the order they came in.
     */
    class Split(val shown: List<Found>, val folded: List<Found>)

    /** One reason for a doubt, and how much it weighs. */
    class Signal(val points: Int, val why: String)

    /** Points a video needs to be folded. No single signal reaches it alone, except together with another. */
    const val FOLD_AT = 4

    /** Two files of one host and one length (within this many seconds) are the same video in two qualities, or the same ad. */
    private const val TWIN_SECONDS = 0.6
    private const val SHORT = 60.0
    private const val TINY = 20.0
    /** "Much shorter than the main video" means the main video is at least this many times longer. */
    private const val OUTWEIGHS = 4.0

    /**
     * This many files of unknown length from one other host (not the page's, not the longest video's) are a feed's
     * hover previews, live-cam clips or an ad network's pieces: one real video does not come as a swarm.
     */
    private const val CROWD = 3

    /** Words that name an ad when they are a whole piece of the address (ads.x.com, /ad/12.mp4), so "adult" or "download" never match. */
    private val adWords = setOf(
        "ad", "ads", "adv", "advert", "advertising", "advertisement", "adserver", "adsystem", "adnxs",
        "vast", "vpaid", "preroll", "midroll", "postroll", "banner", "sponsor", "sponsored", "promo",
        "doubleclick", "googlesyndication", "exoclick", "trafficjunky", "juicyads", "popads"
    )

    /** Words that name a short teaser of a longer video. */
    private val previewWords = setOf(
        "preview", "previews", "teaser", "trailer", "sample", "snippet", "thumb", "thumbs", "thumbnail", "hover"
    )

    private val notLetters = Regex("[^a-z0-9]+")

    fun split(items: List<Found>): Split {
        val unique = withoutTwins(items)
        if (unique.size < 2) return Split(unique, emptyList())

        // The longest known video is what everything else is compared with. Its first one if there are several.
        val main = unique.filter { it.duration != null }.maxByOrNull { it.duration ?: 0.0 }
        val mainSite = main?.let { siteOf(it.url) }

        val crowd = crowdOf(unique, main)
        val doubtful = unique.filter { points(it, main, mainSite, crowd) >= FOLD_AT }
        // A guess must never leave the person with an empty list
        if (doubtful.size == unique.size) return Split(unique, emptyList())
        val out = doubtful.toSet()
        return Split(unique.filter { it !in out }, doubtful)
    }

    /** The reasons for doubt about one video, among the same list. For logs and tests. */
    fun signals(item: Found, among: List<Found>): List<Signal> {
        val unique = withoutTwins(among)
        val main = unique.filter { it.duration != null }.maxByOrNull { it.duration ?: 0.0 }
        return signals(item, main, main?.let { siteOf(it.url) }, crowdOf(unique, main))
    }

    private fun points(f: Found, main: Found?, mainSite: String?, crowd: Map<String, Int>): Int =
        signals(f, main, mainSite, crowd).sumOf { it.points }

    /**
     * How many files of unknown length each other host has. Only counted when a longest video is known to compare with,
     * and never for the page's own site or the longest video's.
     */
    private fun crowdOf(items: List<Found>, main: Found?): Map<String, Int> {
        if (main == null) return emptyMap()
        val mainSite = siteOf(main.url)
        return items
            .filter { it.duration == null }
            .map { siteOf(it.url) to siteOf(it.page) }
            .filter { (site, page) -> site.isNotEmpty() && site != mainSite && site != page }
            .groupingBy { it.first }
            .eachCount()
    }

    private fun signals(f: Found, main: Found?, mainSite: String?, crowd: Map<String, Int>): List<Signal> {
        val out = ArrayList<Signal>(5)
        val words = wordsOf(f.url)
        if (words.any { it in adWords }) out.add(Signal(3, "an ad word in the address"))
        if (words.any { it in previewWords }) out.add(Signal(2, "a preview word in the address"))

        val d = f.duration
        if (d != null && d > 0) {
            if (d <= TINY) out.add(Signal(1, "very short"))
            if (main != null && main !== f && d <= SHORT && (main.duration ?: 0.0) >= d * OUTWEIGHS) {
                out.add(Signal(2, "much shorter than the longest video"))
            }
        }

        // Served from a place that is neither the page nor the longest video: where ads usually come from
        val site = siteOf(f.url)
        val pageSite = siteOf(f.page)
        if (site.isNotEmpty() && pageSite.isNotEmpty() && site != pageSite && (mainSite == null || site != mainSite)) {
            out.add(Signal(2, "hosted away from the page and the longest video"))
            if (d == null && (crowd[site] ?: 0) >= CROWD) out.add(Signal(2, "one of many from the same other host"))
        }

        // Hover previews are small pictures (the <video> element reported its size)
        val w = f.width
        val h = f.height
        if (w != null && h != null && maxOf(w, h) <= 480 && minOf(w, h) <= 270) out.add(Signal(1, "small picture"))
        return out
    }

    /**
     * Keeps one of every group of files that are the same thing: one host, one kind, the same length.
     * That is one video offered in several qualities, or one ad served twice. The bigger picture wins; if
     * pictures are unknown the one seen first stays. Needs a known length: without one nothing is called a twin.
     */
    private fun withoutTwins(items: List<Found>): List<Found> {
        val kept = ArrayList<Found>(items.size)
        for (f in items) {
            val d = f.duration
            val twin = if (d == null || d < 1.0) -1 else kept.indexOfFirst { o ->
                val od = o.duration
                od != null && o.kind == f.kind && abs(od - d) <= TWIN_SECONDS &&
                        AdHost.hostOf(o.url) == AdHost.hostOf(f.url)
            }
            if (twin < 0) kept.add(f)
            else if (area(f) > area(kept[twin])) kept[twin] = f
        }
        return kept
    }

    private fun area(f: Found): Long = (f.width ?: 0).toLong() * (f.height ?: 0)

    /** The site of an address: cdn.example.co.uk -> example.co.uk. "" if there is no host. */
    private fun siteOf(url: String): String = AdHost.registrable(AdHost.hostOf(url))

    /** Host and path (not the query) in pieces of letters and digits. */
    private fun wordsOf(url: String): List<String> =
        url.substringBefore('#').substringBefore('?').lowercase().substringAfter("://")
            .split(notLetters).filter { it.isNotEmpty() }
}