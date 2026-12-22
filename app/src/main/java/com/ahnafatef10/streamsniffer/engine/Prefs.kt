package com.ahnafatef10.streamsniffer.engine

import android.content.Context

object Prefs {
    fun of(c: Context) = c.applicationContext.getSharedPreferences("app", Context.MODE_PRIVATE)
}
