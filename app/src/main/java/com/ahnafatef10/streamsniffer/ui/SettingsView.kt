package com.ahnafatef10.streamsniffer.ui

import android.view.View
import android.widget.ScrollView
import android.widget.TextView

/** The Settings screen: headings and rows, each row with an icon, a title, a grey line under it and an arrow. */
class SettingsView(private val k: Kit) {
    private class Row(val sub: TextView, val text: () -> String)

    private val list = k.column().apply { setPadding(0, k.dp(2), 0, k.dp(16)) }
    val view: View = ScrollView(k.c).apply { addView(list) }
    private val rows = ArrayList<Row>()

    fun heading(label: String) {
        list.addView(k.section(label))
    }

    /** [sub] is asked again by [refresh], so the grey line follows a setting that has changed. */
    fun row(icon: Icon, title: String, sub: () -> String, tap: () -> Unit) {
        val subView = k.text(sub(), 12.5, k.p.muted)
        val row = k.row().apply {
            setPadding(k.dp(16), k.dp(14), k.dp(14), k.dp(14))
            minimumHeight = k.dp(64)
            addView(k.icon(icon), k.lp(k.dp(22), k.dp(22), right = 16))
            addView(k.column().apply {
                addView(k.text(title, 15.5, k.p.text, 700))
                addView(subView, k.lp(top = 3))
            }, k.grow())
            addView(k.icon(Icon.CHEVRON, k.p.muted, 20), k.wrap(left = 8))
            background = k.pressable(k.shape(k.p.bg, 0))
            setOnClickListener { tap() }
        }
        list.addView(row)
        list.addView(k.divider(), k.lp(height = k.dp(1), left = 16, right = 16))
        rows.add(Row(subView, sub))
    }

    /** Reads every grey line again (after a setting was changed from a sheet on top of this screen). */
    fun refresh() {
        rows.forEach { it.sub.text = it.text() }
    }
}