package com.ahnafatef10.streamsniffer.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.ahnafatef10.streamsniffer.core.Batch
import com.ahnafatef10.streamsniffer.core.BatchLine

/**
 * The text box of the Links card. It is an ordinary multi-line text field, so the links can be edited like in
 * Notepad: tap to put the cursor anywhere, type, select, copy, paste, delete. On top of the text it draws the line
 * numbers (in the grey column on the left), a tick or a warning at the end of each link, and a soft band behind the
 * line the cursor is on.
 */
@SuppressLint("ViewConstructor")
private class LinksEditor(
    private val k: Kit,
    private val gutter: Int,
    private val numberColor: Int,
    private val currentColor: Int,
    bandColor: Int,
    readyColor: Int,
    attentionColor: Int
) : EditText(k.c) {

    /** One entry per line of text: true = ready, false = needs attention, null = blank line (no mark). */
    var marks: List<Boolean?> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    /** Called when the cursor moves, and when the box gets or loses the keyboard focus. */
    var onCursor: (() -> Unit)? = null

    private val numbers = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }
    private val bandPaint = Paint().apply { color = bandColor }
    private val iconSize = k.dp(16)
    private val readyMark = IconDrawable(Icon.CHECK, readyColor, iconSize)
    private val attentionMark = IconDrawable(Icon.WARNING, attentionColor, iconSize)

    override fun onDraw(canvas: Canvas) {
        val textLayout = layout
        // With no text there are no lines to number: the empty page only shows its hint, as in the design
        if (textLayout == null || text.isEmpty()) {
            super.onDraw(canvas)
            return
        }
        drawLines(canvas, textLayout, underText = true)
        super.onDraw(canvas)
        drawLines(canvas, textLayout, underText = false)
    }

    /** Goes through the lines of text (a line ends at a line break, not where the text wraps). */
    private fun drawLines(canvas: Canvas, textLayout: Layout, underText: Boolean) {
        val body = text
        val cursor = if (hasFocus()) selectionStart else -1
        val top = extendedPaddingTop.toFloat()
        numbers.textSize = textSize
        var start = 0
        var index = 0
        while (true) {
            var end = start
            while (end < body.length && body[end] != '\n') end++
            val first = textLayout.getLineForOffset(start)
            val last = textLayout.getLineForOffset(end)
            val here = cursor in start..end
            if (underText) {
                if (here) {
                    canvas.drawRect(
                        (gutter + k.dp(1)).toFloat(), top + textLayout.getLineTop(first),
                        width.toFloat(), top + textLayout.getLineBottom(last), bandPaint
                    )
                }
            } else {
                val baseline = top + textLayout.getLineBaseline(first)
                numbers.color = if (here) currentColor else numberColor
                canvas.drawText((index + 1).toString(), gutter / 2f, baseline, numbers)
                val mark = marks.getOrNull(index)
                if (mark != null) {
                    val icon = if (mark) readyMark else attentionMark
                    val middle = baseline - textSize * 0.32f
                    val right = width - k.dp(6)
                    val half = iconSize / 2
                    icon.setBounds(right - iconSize, (middle - half).toInt(), right, (middle + half).toInt())
                    icon.draw(canvas)
                }
            }
            if (end >= body.length) break
            start = end + 1
            index++
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        invalidate()
        onCursor?.invoke()
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        invalidate()
        onCursor?.invoke()
    }
}

/** The Batch download page: a hint, the Links card (a text box with numbered lines) and the download button. */
class BatchView(
    private val k: Kit,
    paste: () -> Unit,
    clear: () -> Unit,
    removeSkipped: () -> Unit,
    /** Called after every edit, with the links as they are now (blank lines left out). */
    private val edited: (List<String>) -> Unit,
    download: () -> Unit
) {
    /** The colour of a link's site name, so it stands out from the rest of the address. */
    private class LinkColour(color: Int) : ForegroundColorSpan(color)

    private fun pick(night: Long, light: Int) = if (k.p.dark) night.toInt() else light
    // The card, the highlighted line and the Paste button follow the theme in the dark look too
    // In the dark look the whole link panel is black (only its thin border and the Paste button keep a tint)
    private val cardColor = if (k.p.dark) 0xFF000000.toInt() else k.p.card
    private val selectedColor = k.p.selected
    private val pasteColor = k.p.button
    private val green = pick(0xFF4CC38A, 0xFF1E8E5A.toInt())
    private val amber = pick(0xFFF2B445, 0xFFA86400.toInt())

    private val gutterWidth = k.dp(38)

    /** The answer for every line of the text box, in order (null = blank line). */
    private var checks: List<BatchLine?> = emptyList()
    private var skippedCount = 0
    /** True while the app itself changes the text, so that is not mistaken for typing. */
    private var quiet = false

    private val count = k.text("", 14, k.p.muted)
    private val readyText = k.text("", 13, k.p.muted)
    private val attentionText = k.text("", 13, amber, 600)
    private val attention = k.row().apply {
        addView(k.icon(Icon.WARNING, amber, 15), k.wrap(left = 14, right = 6))
        addView(attentionText)
    }
    private val remove = k.link("Remove") { removeSkipped() }
    private val footer = k.column().apply {
        addView(k.divider())
        addView(k.row().apply {
            minimumHeight = k.dp(44)
            setPadding(k.dp(15), 0, k.dp(11), 0)
            addView(k.icon(Icon.CHECK, green, 15), k.wrap(right = 6))
            addView(readyText)
            addView(attention)
            addView(View(k.c), LinearLayout.LayoutParams(0, 1, 1f))
            addView(remove, k.wrap())
        }, k.lp())
    }

    private val editor = LinksEditor(k, gutterWidth, k.p.faint, k.p.accent, selectedColor, green, amber).apply {
        background = null
        setTextSize(12f)
        typeface = Typeface.MONOSPACE
        setTextColor(k.p.muted)
        gravity = Gravity.TOP or Gravity.START
        // Enter starts a new line. No spell-check underlines on web addresses.
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setLineSpacing(k.dp(7).toFloat(), 1f)
        // Left: the number column and a gap. Right: room for the tick / warning mark.
        setPadding(gutterWidth + k.dp(12), k.dp(9), k.dp(30), k.dp(14))
        highlightColor = (k.p.accent and 0x00FFFFFF) or 0x4D000000
        onCursor = { showAttention() }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                // A line break copied from Windows (CR + LF) would leave an invisible extra character in the line
                val cr = s.indexOf('\r')
                if (cr >= 0) {
                    s.replace(cr, cr + 1, "")
                    return
                }
                if (this@BatchView.quiet) return
                this@BatchView.refresh()
                this@BatchView.edited(this@BatchView.lines())
            }
        })
    }

    private val scroll = ScrollView(k.c).apply {
        // The text box is at least as tall as the card, so a tap below the last line also lands in it
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(editor, FrameLayout.LayoutParams(-1, -2))
    }

    private val empty = k.text("Copy your links, then tap Paste", 13, k.p.muted).apply {
        gravity = Gravity.CENTER
        setPadding(k.dp(48), 0, k.dp(12), 0)
    }

    private val card = k.column().apply {
        // The fill is the background, the border is drawn over everything inside (foreground). This way the grey
        // number column can never paint over the border in the rounded bottom-left corner.
        background = k.shape(cardColor, 16)
        foreground = k.shape(0, 16, k.p.line, 1)
        clipToOutline = true
        setPadding(k.dp(1), k.dp(1), k.dp(1), k.dp(1))
        addView(k.row().apply {
            setPadding(k.dp(15), k.dp(7), k.dp(7), k.dp(7))
            addView(k.text("Links", 16, k.p.text, 700))
            addView(count, k.wrap(left = 8))
            addView(View(k.c), LinearLayout.LayoutParams(0, 1, 1f))
            addView(k.row().apply {
                minimumHeight = k.dp(40)
                setPadding(k.dp(18), 0, k.dp(20), 0)
                background = k.pressable(k.shape(pasteColor, 12))
                addView(k.icon(Icon.PASTE, k.p.text, 18), k.wrap(right = 8))
                addView(k.text("Paste", 14, k.p.text, 700))
                setOnClickListener { paste() }
            }, k.wrap(right = 6))
            addView(k.iconButton(Icon.TRASH, "Clear all links") { clear() })
        }, k.lp())
        addView(k.divider())
        addView(FrameLayout(k.c).apply {
            // The number column runs the full height of the card, also below the last line.
            // It has the same colour as the area where the links are written.
            addView(View(k.c).apply { setBackgroundColor(cardColor) }, FrameLayout.LayoutParams(gutterWidth, -1))
            addView(View(k.c).apply { setBackgroundColor(k.p.line) },
                FrameLayout.LayoutParams(k.dp(1), -1).apply { leftMargin = gutterWidth })
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
            addView(empty, FrameLayout.LayoutParams(-1, -1))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(footer, k.lp())
    }

    private val button = k.wideButton(Icon.DOWNLOAD, "Download") { download() }

    val view: View = k.column().apply {
        setPadding(k.dp(15), 0, k.dp(15), k.dp(16))
        addView(k.text("Paste all of your links (facebook, tiktok, instagram etc.) to download in batch.", 14, k.p.muted),
            k.lp(left = 4, right = 4, bottom = 16))
        addView(card, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(button.view, k.lp(top = 16))
    }

    /** The links in the box, one per entry; blank lines left out. */
    private fun lines(): List<String> =
        editor.text.toString().split('\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** Which line of text (counted from 0) the cursor is on. */
    private fun cursorLine(): Int {
        val body = editor.text
        val upTo = editor.selectionStart.coerceIn(0, body.length)
        var n = 0
        for (i in 0 until upTo) if (body[i] == '\n') n++
        return n
    }

    /** The footer says why a link is skipped while the cursor is on it, otherwise how many need attention. */
    private fun attentionLabel(): String {
        val here = if (editor.hasFocus()) checks.getOrNull(cursorLine())?.problem else null
        return here?.label ?: if (skippedCount == 1) "1 needs attention" else "$skippedCount need attention"
    }

    private fun showAttention() {
        attentionText.text = attentionLabel()
    }

    /** The site in the normal text colour, the "https://" in the faintest grey, the rest of the address in grey. */
    private fun colour(body: Editable, raw: List<String>, found: List<BatchLine?>) {
        for (old in body.getSpans(0, body.length, LinkColour::class.java)) body.removeSpan(old)
        var offset = 0
        raw.forEachIndexed { i, line ->
            val result = found.getOrNull(i)
            // A skipped line stays all grey
            if (result != null && result.problem == null) {
                val lead = line.length - line.trimStart().length
                val address = result.text
                val scheme = address.indexOf("://").let { if (it < 0) 0 else it + 3 }
                val site = if (address.startsWith("www.", scheme)) scheme + 4 else scheme
                val end = address.indexOfAny(charArrayOf('/', '?', '#'), site).let { if (it < 0) address.length else it }
                val from = offset + lead
                if (site > 0) body.setSpan(LinkColour(k.p.faint), from, from + site, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (end > site) body.setSpan(LinkColour(k.p.text), from + site, from + end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            offset += line.length + 1
        }
    }

    /** Checks every line again and brings the marks, the footer and the Download button up to date. */
    private fun refresh() {
        val body = editor.text
        val raw = body.toString().split('\n')
        checks = Batch.checkEdited(raw)
        editor.marks = checks.map { c -> if (c == null) null else c.problem == null }
        colour(body, raw, checks)
        val skipped = checks.count { it != null && it.problem != null }
        val ready = checks.count { it != null && it.problem == null }
        skippedCount = skipped
        val total = ready + skipped
        count.text = total.toString()
        empty.visibility = if (body.isEmpty()) View.VISIBLE else View.GONE
        footer.visibility = if (total == 0) View.GONE else View.VISIBLE
        readyText.text = "$ready ready"
        attention.visibility = if (skipped > 0) View.VISIBLE else View.GONE
        attentionText.text = attentionLabel()
        remove.visibility = if (skipped > 0) View.VISIBLE else View.GONE
        remove.text = "Remove $skipped"
        button.label.text = when (ready) {
            0 -> "Download"
            1 -> "Download 1 link"
            else -> "Download $ready links"
        }
        button.view.isEnabled = ready > 0
        button.view.alpha = if (ready > 0) 1f else 0.4f
    }

    /**
     * Puts these links in the box (the app changed the list: Paste, Remove, Clear, or the page was just opened).
     * [reveal] = scroll to this link (the first one just pasted).
     */
    fun update(next: List<BatchLine>, reveal: Int = -1) {
        val joined = next.joinToString("\n") { it.text }
        val focused = editor.hasFocus()
        val keep = editor.selectionStart
        if (editor.text.toString() != joined) {
            quiet = true
            editor.setText(joined)
            quiet = false
        }
        refresh()
        if (focused) {
            // The cursor stays where it was, or goes to the end after a paste
            editor.setSelection(if (reveal >= 0) editor.text.length else keep.coerceIn(0, editor.text.length))
        } else if (reveal in 0 until next.size) {
            var offset = 0
            for (i in 0 until reveal) offset += next[i].text.length + 1
            editor.post {
                val textLayout = editor.layout ?: return@post
                val line = textLayout.getLineForOffset(offset.coerceAtMost(editor.text.length))
                scroll.scrollTo(0, textLayout.getLineTop(line))
            }
        }
    }
}