package com.ahnafatef10.streamsniffer.core

import java.util.Locale

object Fmt {
    fun size(bytes: Long): String {
        val mb = bytes / 1048576.0
        return when {
            mb >= 1024 -> String.format(Locale.US, "%.1f GB", mb / 1024)
            mb >= 10 -> "${Math.round(mb)} MB"
            mb >= 1 -> String.format(Locale.US, "%.1f MB", mb)
            else -> "${maxOf(1L, bytes / 1024)} KB"
        }
    }

    fun duration(seconds: Double): String {
        val s = Math.round(seconds)
        val h = s / 3600
        val m = s % 3600 / 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s % 60)
        else String.format(Locale.US, "%d:%02d", m, s % 60)
    }

    fun left(seconds: Long): String = when {
        seconds >= 3600 -> "${seconds / 3600}h ${seconds % 3600 / 60}m left"
        seconds >= 60 -> "${seconds / 60}m ${seconds % 60}s left"
        else -> "${seconds}s left"
    }
}
