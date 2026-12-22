package com.ahnafatef10.streamsniffer.ui

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.ahnafatef10.streamsniffer.engine.HistoryEntry
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The History screen: pages grouped by day (Today, Yesterday, then the date), newest first.
 * Tap a row to open the page, tap the cross to remove it (the row closes up). The search box (opened from the
 * magnifier in the top bar) filters by name and address. The dustbin in the top bar clears everything;
 * [clearAnimated] plays the rows sliding away.
 */
class HistoryView(
    private val k: Kit,
    private val open: (HistoryEntry) -> Unit,
    private val remove: (HistoryEntry) -> Unit
) {
    /** One line of the list: a day heading or a page. */
    private class Line(val heading: String?, val entry: HistoryEntry?)

    private class Row(
        val root: LinearLayout, val letter: TextView, val title: TextView,
        val sub: TextView, val time: TextView, val close: ImageView
    )

    private var all: List<HistoryEntry> = emptyList()
    private var lines: List<Line> = emptyList()
    private var query = ""
    private var clearing = false
    private val timeFormat = DateFormat.getTimeFormat(k.c)

    // The message shown when there is nothing to list: a round icon above a line of text
    private val emptyIcon = ImageView(k.c).apply {
        scaleType = ImageView.ScaleType.CENTER
        background = k.shape(k.p.pill, 36)
    }
    private val emptyText = k.text("", 14, k.p.muted).apply { gravity = Gravity.CENTER }
    private val empty = k.column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(k.dp(16), k.dp(72), k.dp(16), k.dp(16))
        addView(emptyIcon, k.lp(k.dp(72), k.dp(72), bottom = 14))
        addView(emptyText, k.wrap())
        visibility = View.GONE
    }

    private val search = EditText(k.c).apply {
        hint = "Search history"
        setSingleLine(true)
        setTextSize(14f)
        setTextColor(k.p.text)
        setHintTextColor(k.p.faint)
        background = k.shape(k.p.pill, 20)
        setPadding(k.dp(16), k.dp(10), k.dp(16), k.dp(10))
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        visibility = View.GONE
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString() ?: ""
                rebuild()
            }
        })
        // The keyboard's search button just lowers the keyboard; the list already follows the typing
        setOnEditorActionListener { v, _, _ ->
            keyboard().hideSoftInputFromWindow(v.windowToken, 0)
            true
        }
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = lines.size
        override fun getItem(position: Int): Any = lines[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (lines[position].heading != null) 0 else 1
        override fun isEnabled(position: Int) = lines[position].entry != null

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val line = lines[position]
            val heading = line.heading
            if (heading != null) {
                val view = (convertView as? TextView) ?: newHeading()
                view.text = heading
                return view
            }
            val row = (convertView?.tag as? Row) ?: newRow()
            bind(row, line.entry!!)
            return row.root
        }
    }

    private val list = ListView(k.c).apply {
        divider = null
        dividerHeight = 0
        selector = ColorDrawable(0)
        overScrollMode = View.OVER_SCROLL_NEVER
        setPadding(0, 0, 0, k.dp(16))
        clipToPadding = false
        adapter = this@HistoryView.adapter
    }

    val view: View = k.column().apply {
        addView(search, k.lp(left = 16, top = 8, right = 16, bottom = 4))
        addView(FrameLayout(k.c).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(empty, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    /** Shows these pages (newest first), keeping whatever is typed in the search box. */
    fun update(entries: List<HistoryEntry>) {
        all = entries
        rebuild()
    }

    /**
     * "Clear history": the rows on screen slide away to the right one after another (top first) while they fade,
     * then the list is emptied and the "No history yet" message fades in. The pages themselves must already be
     * deleted by the caller; this only plays the animation and then shows the empty list.
     */
    fun clearAnimated() {
        if (clearing) return
        val rows = (0 until list.childCount).map { list.getChildAt(it) }
        if (rows.isEmpty() || !list.isShown) {
            update(emptyList())
            return
        }
        clearing = true
        val shift = k.dp(40).toFloat()
        rows.forEachIndexed { n, row ->
            // The first eight rows follow each other 30 ms apart; any further rows leave with the eighth
            val motion = Motion.animate(row, Motion.BASE, Motion.IN, minOf(n, 8) * 30L)
                .alpha(0f)
                .translationX(shift)
            if (n == rows.lastIndex) motion.withEndAction { finishClear(rows) }
            motion.start()
        }
    }

    private fun finishClear(rows: List<View>) {
        // The list reuses these views for other rows later, so they go back to normal first
        rows.forEach {
            it.alpha = 1f
            it.translationX = 0f
        }
        clearing = false
        update(emptyList())
    }

    /** The magnifier in the top bar: opens the search box, or closes it if it is already open. */
    fun toggleSearch() {
        if (closeSearch()) return
        search.visibility = View.VISIBLE
        search.requestFocus()
        search.post { keyboard().showSoftInput(search, 0) }
    }

    /** Closes the search box and shows the full list again. Returns false if it was not open. */
    fun closeSearch(): Boolean {
        if (search.visibility != View.VISIBLE) return false
        search.setText("")
        search.visibility = View.GONE
        keyboard().hideSoftInputFromWindow(search.windowToken, 0)
        return true
    }

    private fun keyboard() = k.c.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun rebuild() {
        val q = query.trim().lowercase()
        val shown = if (q.isEmpty()) all else all.filter {
            it.name.lowercase().contains(q) || it.url.lowercase().contains(q)
        }
        val now = Calendar.getInstance()
        val out = ArrayList<Line>()
        var lastLabel = ""
        shown.forEach { entry ->
            val label = dayLabel(entry.time, now)
            if (label != lastLabel) {
                out.add(Line(label, null))
                lastLabel = label
            }
            out.add(Line(null, entry))
        }
        lines = out
        adapter.notifyDataSetChanged()
        if (out.isEmpty()) {
            if (all.isEmpty()) showEmpty(Icon.HISTORY, "No history yet") else showEmpty(Icon.SEARCH, "Nothing found")
        }
        Motion.fade(empty, out.isEmpty())
    }

    private fun showEmpty(kind: Icon, message: String) {
        emptyIcon.setImageDrawable(IconDrawable(kind, k.p.faint, k.dp(30)))
        emptyText.text = message
    }

    /** TODAY, YESTERDAY, or e.g. FRI, DEC 4 (with the year when it is not this year). */
    private fun dayLabel(millis: Long, now: Calendar): String {
        val then = Calendar.getInstance().apply { timeInMillis = millis }
        return when (dayNumber(now) - dayNumber(then)) {
            0L -> "TODAY"
            1L -> "YESTERDAY"
            else -> {
                val pattern = if (then.get(Calendar.YEAR) == now.get(Calendar.YEAR)) "EEE, MMM d" else "EEE, MMM d, yyyy"
                SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis)).uppercase()
            }
        }
    }

    /** Whole days since 1970 on the phone's own calendar, so "today" follows the phone's time zone. */
    private fun dayNumber(c: Calendar): Long {
        val ms = c.timeInMillis + c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET)
        return Math.floorDiv(ms, 86_400_000L)
    }

    private fun newHeading() = k.text("", 11, k.p.faint, 700).apply {
        letterSpacing = 0.09f
        setPadding(k.dp(16), k.dp(16), k.dp(16), k.dp(4))
    }

    private fun newRow(): Row {
        val letter = k.text("", 16, k.p.muted, 700).apply {
            gravity = Gravity.CENTER
            background = k.shape(k.p.pill, 10)
        }
        val title = k.oneLine(k.text("", 14.5, k.p.text, 700))
        val sub = k.oneLine(k.text("", 12, k.p.muted))
        val time = k.text("", 12.5, k.p.muted)
        val close = k.icon(Icon.CLOSE, k.p.muted, 20).apply {
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Remove from history"
            background = k.pressable(k.shape(0, 20))
            Motion.press(this, 0.86f)
        }
        val root = k.row().apply {
            setPadding(k.dp(16), k.dp(7.5), k.dp(4), k.dp(7.5))
            addView(letter, k.lp(k.dp(40), k.dp(40), right = 12))
            addView(k.column().apply {
                addView(title)
                addView(sub, k.lp(top = 3))
            }, k.grow(right = 8))
            addView(time, k.wrap(right = 4))
            addView(close, k.lp(k.dp(40), k.dp(40)))
            background = k.pressable(k.shape(k.p.bg, 0))
        }
        val row = Row(root, letter, title, sub, time, close)
        root.tag = row
        return row
    }

    private fun bind(row: Row, entry: HistoryEntry) {
        // A reused row may still carry the look of an animation that was playing on it
        if (row.root.alpha != 1f || row.root.translationX != 0f) {
            row.root.animate().cancel()
            row.root.alpha = 1f
            row.root.translationX = 0f
        }
        row.letter.text = entry.letter
        row.title.text = entry.name
        row.sub.text = entry.shortUrl
        row.time.text = timeFormat.format(Date(entry.time))
        row.close.isEnabled = true
        row.root.setOnClickListener { open(entry) }
        row.close.setOnClickListener { removeRow(row, entry) }
    }

    /** The row closes up while it fades, and only then is the page removed from the list. */
    private fun removeRow(row: Row, entry: HistoryEntry) {
        row.close.isEnabled = false   // a second tap must not remove it twice
        Motion.shrink(row.root) {
            // The list reuses this row for another page, so it goes back to its normal height and look first
            row.root.layoutParams?.height = ViewGroup.LayoutParams.WRAP_CONTENT
            row.root.alpha = 1f
            remove(entry)
        }
    }
}