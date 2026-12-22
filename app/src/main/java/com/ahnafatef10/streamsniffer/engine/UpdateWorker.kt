package com.ahnafatef10.streamsniffer.engine

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Updates yt-dlp about once a day, even when the app is not open. */
class UpdateWorker(c: Context, params: WorkerParameters) : Worker(c, params) {
    override fun doWork(): Result {
        Log.i("StreamSniffer", "daily update check")
        return try {
            if (Engine.backgroundUpdate(applicationContext)) Result.success() else Result.retry()
        } catch (e: Exception) {
            Log.e("StreamSniffer", "daily update failed", e)
            Result.retry()
        }
    }

    companion object {
        fun schedule(c: Context) {
            val work = PeriodicWorkRequestBuilder<UpdateWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(c)
                .enqueueUniquePeriodicWork("yt-dlp-update", ExistingPeriodicWorkPolicy.KEEP, work)
        }
    }
}
