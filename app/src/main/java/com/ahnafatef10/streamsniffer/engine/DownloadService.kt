package com.ahnafatef10.streamsniffer.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import com.ahnafatef10.streamsniffer.MainActivity
import com.ahnafatef10.streamsniffer.R
import com.ahnafatef10.streamsniffer.core.Cookies
import com.ahnafatef10.streamsniffer.core.DownloadSpec
import com.ahnafatef10.streamsniffer.core.Errors
import com.ahnafatef10.streamsniffer.core.Fmt
import com.ahnafatef10.streamsniffer.core.Problem
import com.ahnafatef10.streamsniffer.core.Progress
import com.ahnafatef10.streamsniffer.core.Protection
import com.ahnafatef10.streamsniffer.core.Qualities
import com.ahnafatef10.streamsniffer.core.SaveFormat
import com.ahnafatef10.streamsniffer.core.Tracker
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Works through the queue, several downloads at the same time, also when the app is in the background. */
class DownloadService : Service() {

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTE_ID = 1
        private const val ACTION_CANCEL = "cancel"
        private const val ACTION_CANCEL_ALL = "cancel_all"
        const val EXTRA_JOB = "job"

        /**
         * How many downloads work at the same moment. The others wait and start by themselves as soon as one
         * finishes. Every download is its own yt-dlp process and a phone has limited memory: too many at once can
         * make the phone slow, or Android may close the app. Change this one number to allow more or fewer.
         */
        const val MAX_PARALLEL = 8

        /** How many videos are converted to H.264 at the same moment (converting needs a lot of memory and power). */
        private const val MAX_CONVERTING = 2

        private val main = Handler(Looper.getMainLooper())
        /** The downloads that are working right now. Changed on the main thread only. */
        private val running: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()
        /** Downloads the person cancelled. Cleared when the download is started again. */
        private val cancelled: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()
        /** Downloads that Android stopped because the service ran out of time (see onTimeout). Their partial files are kept. */
        private val timedOut: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()
        private val convertGate = Semaphore(MAX_CONVERTING, true)

        /** Starts working on the queue. Call from the visible app. */
        fun kick(c: Context) {
            try {
                c.startForegroundService(Intent(c, DownloadService::class.java))
            } catch (e: Exception) {
                Jobs.all().filter { it.state == State.QUEUED }.forEach { job ->
                    Jobs.change(job.id) {
                        it.copy(state = State.FAILED, status = "Failed: couldn't start",
                            detail = "Android didn't allow the download to start. Open the app and tap Retry.")
                    }
                }
            }
        }

        /** Cancels a running download, or removes a waiting one. Call on the main thread. */
        fun cancel(id: String) {
            val job = Jobs.get(id) ?: return
            if (!running.contains(id)) {
                if (job.state == State.QUEUED) Jobs.remove(id)
                return
            }
            // A job that has just finished is still "running" for a moment (it is cleared on the main thread afterwards):
            // its result (Saved, Failed, Cancelled) must stay as it is
            if (!job.active) return
            cancelled.add(id)
            Jobs.change(id, false) { if (it.active) it.copy(status = "Cancelling...") else it }
            thread {
                // The process may not exist yet, so keep trying until the job ends
                while (running.contains(id)) {
                    Engine.cancel("dl-$id")
                    Direct.cancel(id)
                    Thread.sleep(500)
                }
            }
        }

        /** Cancels every running download and removes every waiting one. Call on the main thread. */
        fun cancelAll() {
            Jobs.all().filter { it.active }.forEach { cancel(it.id) }
        }
    }

    private var lastStart = 0
    /** True once Android has told this service to stop (see onTimeout): no further job is started from it. */
    @Volatile private var outOfTime = false
    private var lastNote = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Jobs.load(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        if (intent?.action == ACTION_CANCEL) {
            intent.getStringExtra(EXTRA_JOB)?.let { cancel(it) }
            pump()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CANCEL_ALL) {
            cancelAll()
            pump()
            return START_NOT_STICKY
        }
        startForeground(NOTE_ID, summaryNote(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        pump()
        return START_NOT_STICKY
    }

    /**
     * Android 15+: a data-sync service may run for about 6 hours in a day. When that is used up Android calls this,
     * and the service must stop within a few seconds or the app crashes. The running downloads are stopped but their
     * partial files stay, so "Retry" carries on from there. Waiting downloads get the same message.
     * (Not called on older Android versions; the time limit starts again when the app is opened.)
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        outOfTime = true
        val note = "Android allows about 6 hours of background downloading per day. Open the app and tap Retry to continue."
        for (id in running.toList()) {
            timedOut.add(id)
            cancel(id)   // before the status below: it only acts on a job that is still active
            Jobs.change(id) {
                if (it.active) it.copy(state = State.FAILED, status = "Paused: Android's time limit", detail = note, eta = null) else it
            }
            finishedNote(id, "Paused: Android's time limit · tap to open")
        }
        Jobs.all().filter { it.state == State.QUEUED }.forEach { job ->
            Jobs.change(job.id) {
                it.copy(state = State.FAILED, status = "Paused: Android's time limit", detail = note)
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * Starts waiting downloads until [MAX_PARALLEL] are working, and stops the service when nothing is left to do.
     * Main thread only.
     */
    private fun pump() {
        if (outOfTime) return
        while (running.size < MAX_PARALLEL) {
            val job = Jobs.next() ?: break
            start(job)
        }
        if (running.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(lastStart)
        }
    }

    /** One download on its own thread. Main thread only. */
    private fun start(job: Job) {
        running.add(job.id)
        cancelled.remove(job.id)
        timedOut.remove(job.id)
        Jobs.change(job.id) { it.copy(state = State.RUNNING, percent = 0, status = "Preparing...", eta = null, detail = "") }
        updateNote(force = true)
        thread {
            try {
                work(job)
            } catch (e: Throwable) {
                // run() reports its own failures; this only stops the queue from ever getting stuck
                Jobs.change(job.id) {
                    if (it.active) it.copy(state = State.FAILED, status = "Failed: download error", eta = null) else it
                }
            } finally {
                main.post {
                    running.remove(job.id)
                    if (running.isNotEmpty()) updateNote(force = true)
                    pump()
                }
            }
        }
    }

    private fun run(queued: Job): Again? {
        var again: Again? = null
        var job = queued
        var lock: PowerManager.WakeLock? = null
        var cookies: File? = null
        var converting = false
        val stopped = { cancelled.contains(queued.id) }
        // Settings > Saving files format, read when the download starts, so a change also reaches waiting downloads
        val format = SaveFormat.of(Prefs.of(this).getInt(SaveFormat.PREF, SaveFormat.ORIGINAL.ordinal))
        try {
            lock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "streamsniffer:download")
            lock.acquire(3 * 60 * 60 * 1000L)
            if (!job.spec.direct && Engine.checkProtection(job.spec) == Protection.DRM) throw DrmException()

            cookies = CookieStore.export(this, listOf(job.page, job.spec.url))
            if (job.spec.auto) job = resolve(job, cookies?.absolutePath, stopped)
            // Only a video that goes through yt-dlp is converted: audio becomes MP3, direct files are saved as they are
            converting = format != SaveFormat.ORIGINAL && !job.spec.direct && !job.spec.audioOnly

            // One folder per job, so Retry resumes partial files
            val root = File(getExternalFilesDir(null) ?: filesDir, "work")
            removeOld(root)
            val dir = File(root, job.id).apply { mkdirs() }

            val spec = job.spec.copy(cookieFile = cookies?.absolutePath, saveFormat = format)
            var lastShown = 0L
            // An ordinary file from a website (zip, apk, pdf ...): yt-dlp is not used for these
            var plain: File? = null
            if (job.spec.direct) {
                val rows = cookies?.let { Cookies.rows(it.readText()) } ?: emptyList()
                plain = Direct.download(job, dir, rows, stopped) { done, total, speed ->
                    if (stopped()) return@download
                    val percent = if (total != null && total > 0) (done * 100 / total).toInt().coerceIn(0, 99) else 0
                    val speedText = speed?.let { " · " + Fmt.size(it.toLong()) + "/s" } ?: ""
                    val text = if (total != null && total > 0) "$percent% · ${Fmt.size(done)} of ${Fmt.size(total)}$speedText"
                    else "Downloading · ${Fmt.size(done)}$speedText"
                    val eta = if (total != null && speed != null && speed > 0) ((total - done) / speed).toLong() else null
                    Jobs.change(job.id, false) { it.copy(percent = percent, status = text, eta = eta) }
                    updateNote()
                }
            }
            if (!job.spec.direct) Engine.withRetry(this, stopped) {
                Output.removeHalfMade(dir, if (job.spec.audioOnly) "mp3" else "mp4")
                val tracker = Tracker(job.sizes, job.parts)
                Engine.download(spec, dir, "dl-${job.id}") { line ->
                    if (stopped()) return@download
                    val tick = Progress.parse(line)
                    if (tick != null) {
                        val s = tracker.update(tick)
                        val now = System.currentTimeMillis()
                        if (now - lastShown >= 800) {
                            lastShown = now
                            val total = s.total?.let { " of " + Fmt.size(it) } ?: ""
                            val speed = s.speed?.let { " · " + Fmt.size(it.toLong()) + "/s" } ?: ""
                            val text = "${s.percent}% · ${Fmt.size(s.done)}$total$speed"
                            Jobs.change(job.id, false) { it.copy(percent = s.percent, status = text, eta = s.eta) }
                            updateNote()
                        }
                    } else {
                        val step = when {
                            line.startsWith("[Merger]") -> "Joining video and audio..."
                            line.startsWith("[ExtractAudio]") -> "Converting to MP3..."
                            line.startsWith("[VideoRemuxer]") || line.startsWith("[Fixup") -> "Finishing the file..."
                            else -> null
                        }
                        if (step != null) {
                            Jobs.change(job.id, false) { it.copy(percent = 99, status = step, eta = null) }
                            updateNote()
                        }
                    }
                }
            }
            if (stopped()) throw InterruptedException()

            val files = plain?.let { listOf(it) } ?: Output.results(dir)
            if (files.isEmpty()) throw Exception("ERROR: no finished file was produced")
            var bytes = 0L
            var warning: String? = null
            var first: Saved? = null
            val ready = if (converting) files.map { toH264(job, it, format, stopped) } else files
            if (stopped()) throw InterruptedException()
            Jobs.change(job.id, false) { it.copy(percent = 99, status = "Saving...", eta = null) }
            for (f in ready) {
                if (!job.spec.direct) warning = Output.verify(f, job.spec.audioOnly, converting) ?: warning
                bytes += f.length()
                val saved = Output.publish(this, f)
                if (first == null) first = saved
            }
            dir.deleteRecursively()
            val done = first!!
            val count = if (files.size > 1) " · ${files.size} files" else ""
            val note = warning?.let { " · Warning: $it" } ?: ""
            Jobs.change(job.id) {
                it.copy(state = State.SAVED, percent = 100, uri = done.uri, mime = done.mime,
                    status = "Saved to ${done.folder} · ${Fmt.size(bytes)}$count$note",
                    attempt = 0, retryNote = "")
            }
            finishedNote(job.id, "Download complete · tap to open")
        } catch (e: Throwable) {
            if (timedOut.contains(job.id)) {
                // Stopped by Android's time limit: onTimeout already set the status. The partial files stay for Retry.
            } else if (stopped()) {
                // A cancelled download is not resumed, so its partial files go
                File(File(getExternalFilesDir(null) ?: filesDir, "work"), job.id).deleteRecursively()
                Jobs.change(job.id) { it.copy(state = State.CANCELLED, status = "Cancelled", eta = null) }
            } else {
                val raw = e.message ?: e.javaClass.simpleName
                val problem = if (job.spec.direct) Direct.explain(e) else Errors.explain(raw, converting)
                // Whatever the reason of the failure, if the setting allows one more try, work() waits and runs it again
                val offline = !Retry.online(this)
                val next = Retry.nextTry(Jobs.get(job.id)?.attempt ?: 0, offline)
                if (Retry.read(this).wants(next - 1)) {
                    again = Again(problem, next, offline)
                } else {
                    failForGood(job.id, problem)
                }
            }
        } finally {
            cookies?.delete()
            if (lock?.isHeld == true) lock.release()
        }
        return again
    }

    /** A failure that is tried again, with the number of the try that comes next (see [work]). */
    private class Again(val problem: Problem, val next: Int, val offline: Boolean)

    /**
     * Runs one download, and runs it again while it keeps failing and
     * Settings > Retry failed downloads allows one more try. The download keeps its place and its thread while it waits.
     */
    private fun work(first: Job) {
        var job = first
        while (true) {
            val again = run(job) ?: return
            val id = job.id
            // The number is saved first, so a retry that was waiting when the app closed carries on when it is opened again
            Jobs.change(id) { it.copy(attempt = again.next, eta = null, retryNote = "") }
            updateNote(force = true)
            if (!holdOn(id, if (again.offline) 2 else Retry.delaySeconds(again.next))) {
                leave(id)
                return
            }
            // Settings may have changed while it waited: the new choice decides about this try
            if (!Retry.read(this).wants(again.next - 1)) {
                failForGood(id, again.problem)
                return
            }
            job = Jobs.get(id) ?: return
            Jobs.change(id) { it.copy(percent = 0, status = "Preparing...", eta = null, detail = "", retryNote = "") }
            updateNote(force = true)
        }
    }

    /**
     * Waits [seconds], then, if the phone has no network, until it is back (a lost network does not use up tries).
     * False = stop waiting: the person cancelled, or Android's time limit ended the service.
     */
    private fun holdOn(id: String, seconds: Int): Boolean {
        fun stop() = cancelled.contains(id) || timedOut.contains(id) || outOfTime
        // Keeps the phone awake while it counts down, also with the screen off. Without a network it lets go
        // after 10 more minutes to save battery, and the wait goes on when the phone next wakes up.
        val awake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "streamsniffer:retry")
        awake.acquire((seconds + 10 * 60) * 1000L)
        try {
            var halves = seconds * 2
            while (halves-- > 0) {
                if (stop()) return false
                Thread.sleep(500)
            }
            var told = false
            while (!Retry.online(this)) {
                if (stop()) return false
                if (!told) {
                    told = true
                    Jobs.change(id, false) { it.copy(retryNote = getString(R.string.retry_waiting_network)) }
                    updateNote(force = true)
                }
                Thread.sleep(500)
            }
            if (told) Jobs.change(id, false) { it.copy(retryNote = "") }
            return !stop()
        } finally {
            if (awake.isHeld) awake.release()
        }
    }

    /** A wait ended by Cancel: same result as cancelling a running download. (Android's time limit already wrote its own status.) */
    private fun leave(id: String) {
        if (timedOut.contains(id) || outOfTime) return
        if (cancelled.contains(id)) {
            File(File(getExternalFilesDir(null) ?: filesDir, "work"), id).deleteRecursively()
            Jobs.change(id) { it.copy(state = State.CANCELLED, status = "Cancelled", eta = null, retryNote = "") }
        }
    }

    /** The download stays failed and shows the Retry button. */
    private fun failForGood(id: String, problem: Problem) {
        Jobs.change(id) {
            it.copy(state = State.FAILED, status = "Failed: ${problem.short}", detail = problem.long, eta = null, retryNote = "")
        }
        finishedNote(id, "Failed: ${problem.short}")
    }

    /**
     * A link from Batch download has not been looked at yet. This does what "Download Content" does before the
     * quality sheet (asks yt-dlp about the video, with cookies) and then takes the best quality that sheet would
     * offer, or the audio if there is no picture. The answer is kept on the job, so Retry does not ask again.
     */
    private fun resolve(job: Job, cookieFile: String?, stopped: () -> Boolean): Job {
        Jobs.change(job.id, false) { it.copy(status = "Checking link...") }
        updateNote()
        val spec = job.spec.copy(cookieFile = cookieFile)
        val check = Engine.withRetry(this, stopped) { Qualities.parse(Engine.infoJson(spec, "dl-${job.id}")) }
        if (stopped()) throw InterruptedException()
        val choice = check.all.first()
        val resolved = job.copy(
            title = check.title ?: job.title,
            thumb = check.thumbnail,
            spec = job.spec.copy(
                auto = false, selector = choice.selector, sortRes = choice.sortRes, audioOnly = choice.audioOnly
            ),
            sizes = choice.parts,
            parts = if (check.count > 1) check.count else maxOf(1, choice.parts.size)
        )
        Jobs.change(job.id) {
            it.copy(title = resolved.title, thumb = resolved.thumb, spec = resolved.spec,
                sizes = resolved.sizes, parts = resolved.parts, status = "Preparing...")
        }
        updateNote()
        return resolved
    }

    /**
     * Returns the one file to save: the H.264 version if Settings calls for a conversion (Always: every video,
     * Smart: anything but an H.264 MP4), otherwise the downloaded file. A failed conversion also keeps that file.
     */
    private fun toH264(job: Job, file: File, format: SaveFormat, stopped: () -> Boolean): File {
        if (stopped()) return file
        val ext = file.extension.lowercase()
        val codec = Output.videoType(file)
        if (codec == null && ext != "webm" && ext != "mkv") return file   // not a video
        if (format == SaveFormat.SMART && ext == "mp4" && codec == MediaFormat.MIMETYPE_VIDEO_AVC) return file
        // Converting is heavy, so only a few videos are converted at the same moment; the others wait here
        if (!convertGate.tryAcquire()) {
            Jobs.change(job.id, false) { it.copy(status = "Waiting to convert...", eta = null) }
            updateNote()
            while (!convertGate.tryAcquire(500, TimeUnit.MILLISECONDS)) {
                if (stopped()) return file
            }
        }
        try {
            return convert(job, file, stopped)
        } finally {
            convertGate.release()
        }
    }

    /** The conversion itself (see [toH264]). A failed conversion also keeps the downloaded file. */
    private fun convert(job: Job, file: File, stopped: () -> Boolean): File {
        val length = durationMs(file)
        Jobs.change(job.id, false) {
            it.copy(percent = 0, status = "Converting to H.264 (this can take a while)...", eta = null)
        }
        updateNote()
        val work = File(file.parentFile, "convert")
        val out = File(work, "out")
        // yt-dlp skips an MP4 -> MP4 conversion, so the file is handed to it under an .mkv name (content unchanged)
        val source = File(work, "source.mkv")
        val report = File(work, "progress.txt")
        val finished = AtomicBoolean(false)
        var watcher: Thread? = null
        var converted = false
        try {
            work.deleteRecursively()
            out.mkdirs()
            if (!file.renameTo(source)) return file
            val spec = DownloadSpec(
                url = Uri.fromFile(source).toString(), fileName = "h264",
                saveFormat = SaveFormat.ALWAYS, localFile = true, progressFile = report.absolutePath
            )
            watcher = watchConversion(job, report, length, finished, stopped)
            Engine.withRetry(this, stopped) {
                // A half-made file from a failed attempt would be taken as finished
                out.deleteRecursively()
                out.mkdirs()
                Engine.download(spec, out, "dl-${job.id}") {}
            }
            val made = Output.results(out).singleOrNull() ?: return file
            val target = File(file.parentFile, file.nameWithoutExtension + ".mp4")
            if (!made.renameTo(target)) return file
            converted = true
            return target
        } catch (e: Exception) {
            if (stopped()) throw e
            android.util.Log.e("StreamSniffer", "conversion to H.264 failed", e)
            return file
        } finally {
            finished.set(true)
            watcher?.join()
            // No converted file: put the downloaded one back before the folder is removed
            if (!converted && source.exists()) source.renameTo(file)
            work.deleteRecursively()
        }
    }

    /** Once a second, puts the percent done and time left of a conversion on the job, until [finished]. */
    private fun watchConversion(
        job: Job, report: File, lengthMs: Long, finished: AtomicBoolean, stopped: () -> Boolean
    ) = thread {
        while (!finished.get()) {
            Thread.sleep(1000)
            val (doneMs, speed) = conversionState(report) ?: continue
            if (lengthMs <= 0 || stopped() || finished.get()) continue
            val percent = (doneMs * 100 / lengthMs).toInt().coerceIn(0, 99)
            val left = speed?.let { ((lengthMs - doneMs).coerceAtLeast(0) / it / 1000).toLong() }
            val text = "Converting to H.264 · $percent%" + (left?.let { " · " + Fmt.left(it) } ?: "")
            Jobs.change(job.id, false) { if (it.active) it.copy(percent = percent, status = text, eta = left) else it }
            updateNote()
        }
    }

    /** Position (milliseconds of video) and speed from the end of FFmpeg's progress file, or null if not there yet. */
    private fun conversionState(report: File): Pair<Long, Double?>? = try {
        RandomAccessFile(report, "r").use { f ->
            val length = f.length()
            f.seek(maxOf(0L, length - 2000))
            val tail = ByteArray((length - f.filePointer).toInt())
            f.readFully(tail)
            val text = String(tail)
            // out_time_us is in microseconds
            val done = Regex("""out_time_us=(\d+)""").findAll(text).lastOrNull()?.groupValues?.get(1)?.toLong()
            val speed = Regex("""speed=\s*([\d.]+)x""").findAll(text).lastOrNull()?.groupValues?.get(1)?.toDoubleOrNull()
            done?.let { it / 1000 to speed?.takeIf { s -> s > 0 } }
        }
    } catch (e: IOException) {
        null
    }

    private fun durationMs(file: File): Long {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(file.absolutePath)
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            reader.release()
        }
    }

    /** Abandoned partial downloads are removed after 2 days. */
    private fun removeOld(root: File) {
        val limit = System.currentTimeMillis() - 2L * 24 * 60 * 60 * 1000
        root.listFiles()?.forEach { d ->
            val newest = d.walk().maxOfOrNull { it.lastModified() } ?: 0L
            if (newest < limit) d.deleteRecursively()
        }
    }

    private fun openApp(id: String?, request: Int): PendingIntent {
        val i = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_DOWNLOADS)
            .setData(Uri.parse("streamsniffer://job/${id ?: ""}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (id != null) i.putExtra(EXTRA_JOB, id)
        return PendingIntent.getActivity(this, request, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** What the notification says about one download. */
    private fun oneText(job: Job?): String {
        val percent = job?.percent ?: 0
        return when {
            job == null -> "Preparing..."
            job.retryNote.isNotEmpty() -> job.retryNote
            job.status.startsWith("Converting") -> job.status
            percent in 1..98 -> "Downloading $percent%" + (job.eta?.let { " · " + Fmt.left(it) } ?: "")
            percent >= 99 -> job.status
            job.spec.direct && job.status.startsWith("Downloading") -> job.status
            else -> "Preparing..."
        }
    }

    /** The one notification of the service: the download itself when there is one, otherwise a summary of all of them. */
    private fun summaryNote(): Notification {
        val all = Jobs.all()
        val going = all.filter { it.state == State.RUNNING }
        val waiting = all.count { it.state == State.QUEUED }
        val more = if (going.isNotEmpty() && waiting > 0) " · $waiting waiting" else ""
        val title: String
        val text: String
        val percent: Int
        val single: Job?
        if (going.size > 1) {
            single = null
            percent = going.sumOf { it.percent } / going.size
            title = "Downloading ${going.size} files"
            text = "$percent% overall$more"
        } else {
            single = going.firstOrNull() ?: all.firstOrNull { it.state == State.QUEUED }
            percent = single?.percent ?: 0
            title = single?.title ?: "Stream Sniffer"
            text = oneText(single) + more
        }
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, percent, percent <= 0 || percent >= 99)
            .setContentIntent(openApp(null, 0))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        val stop = when {
            going.size > 1 -> PendingIntent.getService(
                this, 3, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL_ALL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            ) to "Cancel all"
            single != null -> PendingIntent.getService(
                this, 1,
                Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_JOB, single.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            ) to "Cancel"
            else -> null
        }
        if (stop != null) {
            b.addAction(Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                stop.second, stop.first
            ).build())
        }
        return b.build()
    }

    /**
     * Refreshes the notification. Many downloads report progress many times a second, so unless [force] is set
     * it is only redrawn about once every 0.7 seconds (Android would drop the rest anyway).
     */
    private fun updateNote(force: Boolean = false) {
        if (outOfTime) return
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (!force && now - lastNote < 700) return
            lastNote = now
        }
        getSystemService(NotificationManager::class.java).notify(NOTE_ID, summaryNote())
    }

    private fun finishedNote(id: String, text: String) {
        val job = Jobs.get(id) ?: return
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(job.title)
            .setContentText(text)
            .setContentIntent(openApp(id, 2))
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(id.hashCode(), n)
    }
}