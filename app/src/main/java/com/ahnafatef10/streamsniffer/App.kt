package com.ahnafatef10.streamsniffer

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Process
import android.util.Log
import com.ahnafatef10.streamsniffer.engine.UpdateWorker
import java.io.File
import java.util.Date

/** Starts the log file and the daily yt-dlp update as soon as the app process starts. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        startLog()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private fun log(a: Activity, what: String) {
                Log.i(TAG, "${a.javaClass.simpleName} $what")
            }
            override fun onActivityCreated(a: Activity, s: Bundle?) = log(a, "created")
            override fun onActivityStarted(a: Activity) = log(a, "started")
            override fun onActivityResumed(a: Activity) = log(a, "resumed")
            override fun onActivityPaused(a: Activity) = log(a, "paused")
            override fun onActivityStopped(a: Activity) = log(a, "stopped")
            override fun onActivitySaveInstanceState(a: Activity, s: Bundle) = log(a, "saving state")
            override fun onActivityDestroyed(a: Activity) = log(a, "destroyed")
        })
        UpdateWorker.schedule(this)
    }

    /** Copies everything this process logs into logs/app.log (5 files of 1 MB at most). */
    private fun startLog() {
        val dir = getExternalFilesDir("logs") ?: File(filesDir, "logs").apply { mkdirs() }

        // Crashes are also written directly, in case logcat dies before saving them
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                File(dir, "crash.log").appendText("${Date()} ${t.name}\n${Log.getStackTraceString(e)}\n")
            }
            previous?.uncaughtException(t, e)
        }

        try {
            Runtime.getRuntime().exec(
                arrayOf(
                    "logcat", "--pid=${Process.myPid()}", "-v", "threadtime",
                    "-f", File(dir, "app.log").absolutePath, "-r", "1024", "-n", "5"
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "could not start the log file", e)
        }
        Log.i(TAG, "=== app process started ===")
    }

    private companion object {
        const val TAG = "StreamSniffer"
    }
}
