package com.ahnafatef10.streamsniffer.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.ahnafatef10.streamsniffer.R

/**
 * What the app does when a download fails (Settings > Retry failed downloads).
 * The position is what is stored in the settings, so new values go at the end.
 */
enum class RetryMode {
    /** Tries again until the download finishes, whatever the reason it failed. */
    AUTOMATIC,

    /** No automatic tries: the person taps Retry on the Downloads page. This is how the app behaved before the setting existed. */
    MANUAL,

    /** Tries again up to a number of times the person picks (1 to 20), whatever the reason it failed. */
    CUSTOM;
    companion object {
        const val PREF = "retry_mode"

        fun of(position: Int): RetryMode = values().getOrElse(position) { AUTOMATIC }
    }
}

/** The two saved choices. */
class RetrySetting(val mode: RetryMode, val count: Int) {
    /** True if one more try may start after [done] automatic tries have already started. */
    fun wants(done: Int): Boolean = when (mode) {
        RetryMode.AUTOMATIC -> true
        RetryMode.MANUAL -> false
        RetryMode.CUSTOM -> done < count
    }
}

object Retry {
    const val COUNT_PREF = "retry_count"
    const val DEFAULT_COUNT = 5
    const val MIN_COUNT = 1
    const val MAX_COUNT = 20

    fun read(c: Context): RetrySetting {
        val prefs = Prefs.of(c)
        return RetrySetting(
            RetryMode.of(prefs.getInt(RetryMode.PREF, 0)),
            prefs.getInt(COUNT_PREF, DEFAULT_COUNT).coerceIn(MIN_COUNT, MAX_COUNT)
        )
    }

    /** Saves whatever is given; the other value stays as it was. */
    fun save(c: Context, mode: RetryMode? = null, count: Int? = null) {
        val edit = Prefs.of(c).edit()
        if (mode != null) edit.putInt(RetryMode.PREF, mode.ordinal)
        if (count != null) edit.putInt(COUNT_PREF, count.coerceIn(MIN_COUNT, MAX_COUNT))
        edit.apply()
        // A new choice also applies to the downloads that are already failed
        if (mode != null || count != null) retryFailed(c)
    }

    /**
     * Puts the downloads that are already failed back in the queue, if the saved choice allows another try, and
     * starts the service. Call from the visible app: when it opens, and when the choice is saved.
     * The tries a download has used stay counted, so Customize does not hand out its tries again and the waiting
     * time keeps growing. Manual never does this: there the person taps Retry.
     */
    fun retryFailed(c: Context) {
        val setting = read(c)
        if (setting.mode == RetryMode.MANUAL) return
        var queued = false
        for (job in Jobs.all()) {
            if (job.state != State.FAILED || !setting.wants(job.attempt)) continue
            Jobs.change(job.id) {
                if (it.state == State.FAILED) {
                    it.copy(state = State.QUEUED, percent = 0, status = "Waiting in queue", detail = "", eta = null, retryNote = "")
                } else it
            }
            queued = true
        }
        if (queued) DownloadService.kick(c)
    }

    /** The grey line under "Retry failed downloads" in Settings. */
    fun summary(c: Context): String {
        val s = read(c)
        return when (s.mode) {
            RetryMode.AUTOMATIC -> c.getString(R.string.retry_mode_automatic)
            RetryMode.MANUAL -> c.getString(R.string.retry_mode_manual)
            RetryMode.CUSTOM -> c.getString(
                R.string.retry_summary_custom, c.resources.getQuantityString(R.plurals.retry_times, s.count, s.count)
            )
        }
    }

    /** "Retrying · attempt 2" (Automatic) or "Retrying · attempt 2 of 5" (Customize), read from the current setting. */
    fun label(c: Context, attempt: Int): String {
        val s = read(c)
        return if (s.mode == RetryMode.CUSTOM) {
            c.getString(R.string.retry_attempt_of, minOf(attempt, s.count), s.count)
        } else {
            c.getString(R.string.retry_attempt, attempt)
        }
    }

    /** Seconds to wait before retry number [retry]: 2, 4, 8, 16, 32, then 60. */
    fun delaySeconds(retry: Int): Int = if (retry >= 6) 60 else 2 shl ((retry - 1).coerceAtLeast(0))

    /**
     * The number of the try that follows a failure, when [done] automatic tries have started already.
     * Offline, the same number waits for the network, so a lost connection does not use up tries.
     */
    fun nextTry(done: Int, offline: Boolean): Int = if (offline && done > 0) done else done + 1

    /** True if the phone has a network connection. If that can't be found out, it says true, so nothing is held up. */
    fun online(c: Context): Boolean {
        try {
            val manager = c.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return true
            val network = manager.activeNetwork ?: return false
            val caps = manager.getNetworkCapabilities(network) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (e: Exception) {
            return true
        }
    }
}