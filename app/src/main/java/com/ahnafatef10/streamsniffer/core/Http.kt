package com.ahnafatef10.streamsniffer.core

import java.net.HttpURLConnection
import java.net.URL

object Http {
    /**
     * Size of a direct file from the server's answer to a HEAD request, or null if it isn't told.
     * Each address gets only its own cookies, also after a redirect.
     */
    fun fileSize(
        url: String, userAgent: String?, referer: String?, origin: String?, cookieFor: (String) -> String?
    ): Long? = try {
        var address = url
        var size: Long? = null
        repeat(6) {
            val c = URL(address).openConnection() as HttpURLConnection
            c.requestMethod = "HEAD"
            c.connectTimeout = 10000
            c.readTimeout = 10000
            c.instanceFollowRedirects = false
            userAgent?.let { c.setRequestProperty("User-Agent", it) }
            referer?.let { c.setRequestProperty("Referer", it) }
            origin?.let { c.setRequestProperty("Origin", it) }
            cookieFor(address)?.let { c.setRequestProperty("Cookie", it) }
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    address = URL(URL(address), c.getHeaderField("Location") ?: return@repeat).toString()
                } else {
                    size = if (code in 200..299) c.contentLengthLong.takeIf { it > 0 } else null
                    return size
                }
            } finally {
                c.disconnect()
            }
        }
        size
    } catch (e: Exception) {
        null
    }
}
