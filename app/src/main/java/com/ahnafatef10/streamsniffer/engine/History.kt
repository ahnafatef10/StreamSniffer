package com.ahnafatef10.streamsniffer.engine

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** One visited page. [title] is empty when the page had no name. */
data class HistoryEntry(val id: Long, val url: String, val title: String, val time: Long) {

    /** The address without "https://", "www." and a closing slash, e.g. video.example.com/watch */
    val shortUrl: String get() = url.substringAfter("://").removePrefix("www.").trimEnd('/')

    /** The site only, e.g. video.example.com */
    val host: String get() = shortUrl.substringBefore('/').substringBefore('?').substringBefore('#')

    /** What the list shows as the name: the page title, or the site when there is no title. */
    val name: String get() = title.ifEmpty { host }

    /** The big letter on the little square (first letter or digit of the name). */
    val letter: String get() = name.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "•"
}

/**
 * The pages you visited, newest first. Kept in a small file in the app's private storage,
 * so it is still there after the app is closed. At most [MAX] pages are kept.
 */
object History {
    private const val FILE = "history.json"
    private const val MAX = 1000

    /** Opening the same page again within this time (a reload, a late title) is not a new entry. */
    private const val SAME_VISIT_MS = 10 * 60_000L

    private val lock = Any()
    private var items: MutableList<HistoryEntry>? = null
    private var lastId = 0L
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "history-writer").apply { isDaemon = true } }

    /** Call with the lock held. */
    private fun load(app: Context): MutableList<HistoryEntry> {
        items?.let { return it }
        val list = ArrayList<HistoryEntry>()
        try {
            val file = File(app.filesDir, FILE)
            if (file.exists()) {
                val array = JSONArray(file.readText())
                for (n in 0 until array.length()) {
                    val o = array.getJSONObject(n)
                    list.add(HistoryEntry(o.getLong("i"), o.getString("u"), o.optString("t"), o.getLong("w")))
                }
            }
        } catch (e: Exception) {
            // A damaged file just means an empty list
        }
        list.forEach { if (it.id > lastId) lastId = it.id }
        items = list
        return list
    }

    /** Writes the list to disk in the background. Call with the lock held. */
    private fun save(app: Context, list: List<HistoryEntry>) {
        val array = JSONArray()
        list.forEach {
            array.put(JSONObject().put("i", it.id).put("u", it.url).put("t", it.title).put("w", it.time))
        }
        val text = array.toString()
        writer.execute {
            try {
                val file = File(app.filesDir, FILE)
                val temp = File(app.filesDir, "$FILE.tmp")
                temp.writeText(text)
                if (!temp.renameTo(file)) {
                    file.delete()
                    temp.renameTo(file)
                }
            } catch (e: Exception) {
                // History is a convenience; it must never break browsing
            }
        }
    }

    /** Notes that a page was visited, or that its title arrived. */
    fun record(context: Context, url: String, title: String?) {
        if (!url.startsWith("http")) return
        val app = context.applicationContext
        val clean = title?.trim().orEmpty()
        val name = if (clean.isEmpty() || clean == url) "" else clean.take(200)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val list = load(app)
            val last = list.firstOrNull()
            if (last != null && last.url == url && now - last.time < SAME_VISIT_MS) {
                // Same page again: only the title can be new
                if (name.isEmpty() || name == last.title) return
                list[0] = last.copy(title = name)
            } else {
                lastId = if (now > lastId) now else lastId + 1
                list.add(0, HistoryEntry(lastId, url, name, now))
                while (list.size > MAX) list.removeAt(list.size - 1)
            }
            save(app, list)
        }
    }

    /** All pages, newest first. */
    fun all(context: Context): List<HistoryEntry> = synchronized(lock) { ArrayList(load(context.applicationContext)) }

    fun remove(context: Context, id: Long) {
        val app = context.applicationContext
        synchronized(lock) {
            val list = load(app)
            if (list.removeAll { it.id == id }) save(app, list)
        }
    }

    fun clear(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            val list = load(app)
            list.clear()
            save(app, list)
        }
    }
}
