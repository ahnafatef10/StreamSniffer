package com.ahnafatef10.streamsniffer.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Loads thumbnails in the background. A failed load leaves the "NA" picture. */
object Images {
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private val loading = HashSet<String>()
    /** Addresses that did not load, and when. They are tried again after a while: a bad moment must not leave "NA" for good. */
    private val failed = HashMap<String, Long>()
    private val waiting = HashMap<String, MutableList<ThumbView>>()

    fun into(view: ThumbView, url: String?, referer: String? = null) {
        if (view.source == url && (view.bitmap != null || url == null)) return
        view.source = url
        view.bitmap = url?.let { cache.get(it) }
        if (url == null || view.bitmap != null || !url.startsWith("http") || recentlyFailed(url)) return
        synchronized(loading) {
            waiting.getOrPut(url) { ArrayList() }.add(view)
            if (!loading.add(url)) return
        }
        pool.execute {
            val bitmap = load(url, referer)
            if (bitmap != null) cache.put(url, bitmap) else synchronized(loading) { failed.put(url, SystemClock.uptimeMillis()) }
            main.post {
                val views = synchronized(loading) { loading.remove(url); waiting.remove(url) ?: mutableListOf() }
                if (bitmap != null) views.forEach { if (it.source == url) it.bitmap = bitmap }
            }
        }
    }

    private fun recentlyFailed(url: String): Boolean {
        val at = synchronized(loading) { failed[url] } ?: return false
        return SystemClock.uptimeMillis() - at < 30_000L
    }

    private fun load(url: String, referer: String?): Bitmap? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 15000
        referer?.let { c.setRequestProperty("Referer", it) }
        try {
            if (c.responseCode !in 200..299) null else {
                val out = ByteArrayOutputStream()
                c.inputStream.use { input ->
                    val buf = ByteArray(32 * 1024)
                    while (out.size() < 8_000_000) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                val data = out.toByteArray()
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, size)
                var sample = 1
                while (size.outWidth / (sample * 2) >= 300) sample *= 2
                BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        } finally {
            c.disconnect()
        }
    } catch (e: Throwable) {
        null
    }
}