package com.ahnafatef10.streamsniffer.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ahnafatef10.streamsniffer.core.DownloadSpec
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class State { QUEUED, RUNNING, SAVED, FAILED, CANCELLED }

/** One entry on the Downloads screen. Immutable: changes go through Jobs.change. */
data class Job(
    val id: String,
    val title: String,
    val thumb: String?,
    val spec: DownloadSpec,
    /** The page the video came from; decides which login cookies are used. */
    val page: String,
    val sizes: Map<String, Long>,
    val parts: Int,
    val state: State = State.QUEUED,
    val percent: Int = 0,
    /** Second line shown in the list. */
    val status: String = "Waiting in queue",
    /** Seconds left, shown in the notification. */
    val eta: Long? = null,
    /** Full explanation for a failure. */
    val detail: String = "",
    val uri: String? = null,
    val mime: String? = null,
    /** How many automatic retries have started (Settings > Retry failed downloads). Saved. Back to 0 on Retry and on success. */
    val attempt: Int = 0,
    /** A short extra line while it waits, for example "Waiting for network". Not saved. */
    val retryNote: String = ""
) {
    val active: Boolean get() = state == State.QUEUED || state == State.RUNNING
}

/** The download list, saved to private storage. */
object Jobs {
    private val main = Handler(Looper.getMainLooper())
    private val items = ArrayList<Job>()
    private val listeners = ArrayList<() -> Unit>()
    private var file: File? = null

    @Synchronized
    fun load(c: Context) {
        if (file != null) return
        val f = File(c.applicationContext.filesDir, "downloads.json")
        file = f
        if (!f.exists()) return
        try {
            val a = JSONArray(f.readText())
            for (i in 0 until a.length()) {
                var j = try { read(a.getJSONObject(i)) } catch (e: Exception) { continue }
                // The app was closed while this was waiting or running
                if (j.active) j = if (j.attempt > 0 && Retry.read(c).wants(j.attempt - 1)) {
                    // It was already trying again by itself: it carries on (MainActivity starts the service)
                    j.copy(state = State.QUEUED, percent = 0, status = "Waiting in queue", eta = null, retryNote = "")
                } else j.copy(
                    state = State.FAILED, status = "Failed: interrupted",
                    detail = "The app was closed during this download. Tap Retry to continue."
                )
                items.add(j)
            }
        } catch (e: Exception) {
            items.clear()
        }
    }

    @Synchronized fun all(): List<Job> = ArrayList(items)
    @Synchronized fun get(id: String): Job? = items.firstOrNull { it.id == id }
    @Synchronized fun next(): Job? = items.firstOrNull { it.state == State.QUEUED }
    @Synchronized fun activeCount(): Int = items.count { it.active }

    @Synchronized
    fun add(job: Job) {
        items.add(job)
        save()
        changed()
    }

    /** Adds a whole batch, in order, with one save. */
    @Synchronized
    fun addAll(jobs: List<Job>) {
        items.addAll(jobs)
        save()
        changed()
    }

    /** persist = false for frequent progress updates. */
    @Synchronized
    fun change(id: String, persist: Boolean = true, edit: (Job) -> Job) {
        val i = items.indexOfFirst { it.id == id }
        if (i < 0) return
        items[i] = edit(items[i])
        if (persist) save()
        changed()
    }

    @Synchronized
    fun remove(id: String) {
        if (items.removeAll { it.id == id }) {
            save()
            changed()
        }
    }

    /** Takes several finished entries off the list with one save. A download that is still running is never removed this way. */
    @Synchronized
    fun removeAll(ids: Collection<String>) {
        val gone = ids.toHashSet()
        if (items.removeAll { it.id in gone && !it.active }) {
            save()
            changed()
        }
    }

    fun listen(l: () -> Unit) { listeners.add(l); l() }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }

    private fun changed() {
        main.post { listeners.toList().forEach { it() } }
    }

    private fun save() {
        val f = file ?: return
        // Keep the 100 newest finished entries
        val finished = items.filter { !it.active }
        if (finished.size > 100) items.removeAll(finished.take(finished.size - 100).toSet())
        try {
            val a = JSONArray()
            items.forEach { a.put(write(it)) }
            val tmp = File(f.path + ".tmp")
            tmp.writeText(a.toString())
            tmp.renameTo(f)
        } catch (e: Exception) {
            // The list is a convenience; a failed save must not stop a download
        }
    }

    private fun write(j: Job): JSONObject {
        val sizes = JSONObject()
        j.sizes.forEach { (k, v) -> sizes.put(k, v) }
        return JSONObject()
            .put("id", j.id).put("title", j.title).putOpt("thumb", j.thumb).put("page", j.page)
            .put("url", j.spec.url).put("selector", j.spec.selector).put("res", j.spec.sortRes)
            .put("audio", j.spec.audioOnly).putOpt("ua", j.spec.userAgent).putOpt("referer", j.spec.referer)
            .putOpt("origin", j.spec.origin).putOpt("name", j.spec.fileName).put("direct", j.spec.direct).put("auto", j.spec.auto)
            .put("sizes", sizes).put("parts", j.parts).put("state", j.state.name).put("percent", j.percent)
            .put("status", j.status).put("detail", j.detail).putOpt("uri", j.uri).putOpt("mime", j.mime)
            .put("attempt", j.attempt)
    }

    private fun read(o: JSONObject): Job {
        fun s(k: String): String? = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
        val sizes = LinkedHashMap<String, Long>()
        o.optJSONObject("sizes")?.let { m -> m.keys().forEach { sizes[it] = m.getLong(it) } }
        val spec = DownloadSpec(
            url = o.getString("url"), selector = o.getString("selector"), sortRes = o.optInt("res"),
            audioOnly = o.optBoolean("audio"), userAgent = s("ua"), referer = s("referer"),
            origin = s("origin"), fileName = s("name"), direct = o.optBoolean("direct"),
            auto = o.optBoolean("auto")
        )
        return Job(
            o.getString("id"), o.optString("title"), s("thumb"), spec, o.optString("page"), sizes,
            o.optInt("parts", 1), State.valueOf(o.getString("state")), o.optInt("percent"),
            o.optString("status"), null, o.optString("detail"), s("uri"), s("mime"),
            attempt = o.optInt("attempt")
        )
    }
}