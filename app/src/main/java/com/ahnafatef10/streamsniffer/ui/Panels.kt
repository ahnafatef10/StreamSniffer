package com.ahnafatef10.streamsniffer.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.ahnafatef10.streamsniffer.core.Choice
import com.ahnafatef10.streamsniffer.core.Fmt
import com.ahnafatef10.streamsniffer.core.SaveFormat

/** The contents of every sheet, dialog and menu. */
object Panels {

    private fun header(k: Kit, title: String, sub: String, close: (() -> Unit)?) = k.row().apply {
        setPadding(k.dp(16), k.dp(6), k.dp(10), k.dp(8))
        addView(k.column().apply {
            addView(k.oneLine(k.text(title, 14.5, k.p.text, 700), 2))
            addView(k.text(sub, 12, k.p.muted), k.lp(top = 3))
        }, k.grow())
        if (close != null) addView(k.iconButton(Icon.CLOSE, "Close", close))
    }

    fun checking(k: Kit, close: () -> Unit) = k.column().apply {
        addView(header(k, "Checking video...", "Finding available quality", close))
        addView(SpinnerView(k.c, k.p), k.lp(k.dp(42), k.dp(42), top = 22, bottom = 16).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
    }

    fun problem(k: Kit, message: String, close: () -> Unit, retry: () -> Unit) = k.column().apply {
        addView(header(k, "Couldn't get this video", "Here's what happened", close))
        addView(k.text(message, 14, k.p.text).apply {
            setTextIsSelectable(true)
            setPadding(k.dp(16), k.dp(4), k.dp(16), k.dp(8))
        })
        addView(k.button("Try again", true, retry), k.lp(left = 16, top = 8, right = 16))
    }

    private fun option(k: Kit, title: String, sub: String, size: String, left: View?) = k.row().apply {
        setPadding(k.dp(12), k.dp(9), k.dp(12), k.dp(9))
        minimumHeight = k.dp(48)
        if (left != null) addView(left, k.lp(k.dp(17), k.dp(17), right = 11))
        addView(k.titled(title, sub), k.grow())
        if (size.isNotEmpty()) addView(k.text(size, 13, k.p.text, 600), k.wrap(left = 8))
    }

    private fun mark(k: Kit, row: View, selected: Boolean) {
        row.background = k.pressable(
            k.shape(if (selected) k.p.selected else k.p.card, 13, if (selected) k.p.accent else k.p.line, 2)
        )
    }

    /** What one choice row looks like right now, so its colours can glide when the choice changes. */
    private class Look(val shape: GradientDrawable, var fill: Int, var stroke: Int) {
        var anim: ValueAnimator? = null
    }

    /** The row's fill and outline glide to the "picked" look, or back to the "not picked" one. */
    private fun glide(k: Kit, look: Look, picked: Boolean) {
        val toFill = if (picked) k.p.selected else k.p.card
        val toStroke = if (picked) k.p.accent else k.p.line
        val fromFill = look.fill
        val fromStroke = look.stroke
        if (fromFill == toFill && fromStroke == toStroke) return
        look.anim?.cancel()
        val blend = ArgbEvaluator()
        look.anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.BASE
            interpolator = Motion.OUT
            addUpdateListener {
                val t = it.animatedValue as Float
                look.fill = blend.evaluate(t, fromFill, toFill) as Int
                look.stroke = blend.evaluate(t, fromStroke, toStroke) as Int
                look.shape.setColor(look.fill)
                look.shape.setStroke(k.dp(2), look.stroke)
            }
            start()
        }
    }

    /** A list of radio rows; calls changed with the selected position. The picked row's highlight glides over. */
    private fun radios(k: Kit, into: LinearLayout, items: List<Triple<String, String, String>>, initial: Int,
                       headings: Map<Int, String>, changed: (Int) -> Unit) {
        val rows = ArrayList<Pair<Look, RadioView>>()
        items.forEachIndexed { i, item ->
            headings[i]?.let { into.addView(k.section(it)) }
            val dot = RadioView(k.c, k.p).apply { checked = i == initial }
            val row = option(k, item.first, item.second, item.third, dot)
            val first = i == initial
            val fill = if (first) k.p.selected else k.p.card
            val stroke = if (first) k.p.accent else k.p.line
            val look = Look(k.shape(fill, 13, stroke, 2), fill, stroke)
            row.background = k.pressable(look.shape)
            Motion.press(row, 0.98f)
            row.setOnClickListener {
                rows.forEachIndexed { n, pair ->
                    pair.second.checked = n == i
                    glide(k, pair.first, n == i)
                }
                changed(i)
            }
            rows.add(Pair(look, dot))
            into.addView(row, k.lp(left = 12, top = 4, right = 12, bottom = 2))
        }
    }

    fun quality(k: Kit, title: String, sub: String, video: List<Choice>, audio: Choice?,
                close: () -> Unit, download: (Choice) -> Unit) = k.column().apply {
        val all = video + listOfNotNull(audio)
        var selected = 0
        fun label(c: Choice) = "Download" + (c.bytes?.let { " · " + Fmt.size(it) } ?: "")
        val go = k.button(label(all[0]), true) { download(all[selected]) }
        addView(header(k, title, sub, close))
        val headings = HashMap<Int, String>()
        if (video.isNotEmpty()) headings[0] = "VIDEO"
        if (audio != null) headings[video.size] = "AUDIO"
        radios(k, this, all.map { Triple(it.title, it.subtitle, it.bytes?.let { b -> Fmt.size(b) } ?: "") }, 0, headings) {
            selected = it
            go.text = label(all[it])
        }
        addView(go, k.lp(left = 16, top = 10, right = 16))
    }

    fun location(k: Kit, name: String, detail: String, choose: () -> Unit, useDefault: () -> Unit) = k.column().apply {
        addView(header(k, "Download location", "New downloads are saved here", null))
        val row = option(k, name, detail, "", null)
        row.addView(k.icon(Icon.FOLDER), 0, k.lp(k.dp(22), k.dp(22), right = 11))
        mark(k, row, true)
        addView(row, k.lp(left = 12, top = 4, right = 12))
        addView(k.button("Choose another folder", true, choose), k.lp(left = 16, top = 10, right = 16))
        addView(k.button("Use default", false, useDefault), k.lp(left = 16, top = 10, right = 16))
    }

    private fun formatTitle(f: SaveFormat) = when (f) {
        SaveFormat.SMART -> "Smart H.264 (Recommended)"
        SaveFormat.ALWAYS -> "Always H.264"
        SaveFormat.ORIGINAL -> "Keep original codec"
    }

    private fun formatSub(f: SaveFormat) = when (f) {
        SaveFormat.SMART -> "Keep H.264 as-is; convert VP9/AV1 to MP4"
        SaveFormat.ALWAYS -> "Re-encode every video to H.264"
        SaveFormat.ORIGINAL -> "Save source format without re-encoding"
    }

    /** The grey line under "Saving files format" in Settings. */
    fun formatSummary(f: SaveFormat) = when (f) {
        SaveFormat.SMART -> "Smart H.264 (Convert non-H.264)"
        SaveFormat.ALWAYS -> "Always H.264 (Re-encode all)"
        SaveFormat.ORIGINAL -> "Keep original codec (No conversion)"
    }

    /**
     * "Saving files format": plain radio rows with a thin line between them, and Cancel / Done under them.
     * The choice is only kept when Done is tapped (the cross and Cancel leave everything as it was).
     */
    fun saveFormat(k: Kit, current: SaveFormat, close: () -> Unit, done: (SaveFormat) -> Unit) = k.column().apply {
        var selected = current
        addView(k.row().apply {
            setPadding(k.dp(20), k.dp(6), k.dp(10), k.dp(10))
            addView(k.text("Saving files format", 18, k.p.text, 700), k.grow())
            addView(k.iconButton(Icon.CLOSE, "Close", close))
        })
        val dots = ArrayList<RadioView>()
        SaveFormat.values().forEachIndexed { i, format ->
            if (i > 0) addView(k.divider(), k.lp(height = k.dp(1), left = 20, right = 20))
            val dot = RadioView(k.c, k.p).apply { checked = format == current }
            dots.add(dot)
            addView(k.row().apply {
                setPadding(k.dp(20), k.dp(13), k.dp(20), k.dp(13))
                minimumHeight = k.dp(64)
                addView(dot, k.lp(k.dp(20), k.dp(20), right = 16))
                addView(k.titled(formatTitle(format), formatSub(format), 15.5), k.grow())
                background = k.pressable(k.shape(0, 0))
                setOnClickListener {
                    selected = format
                    dots.forEachIndexed { n, d -> d.checked = n == i }
                }
            })
        }
        addView(k.divider(), k.lp(height = k.dp(1), top = 4))
        addView(actions(k, k.link("Cancel", onClick = close), k.link("Done") { done(selected) }))
    }

    private fun dialogTitle(k: Kit, title: String) = k.text(title, 18, k.p.text, 700).apply {
        setPadding(k.dp(20), 0, k.dp(20), k.dp(10))
    }

    private fun actions(k: Kit, vararg links: View) = k.row().apply {
        gravity = Gravity.END
        setPadding(k.dp(16), k.dp(10), k.dp(18), 0)
        links.forEach { addView(it, k.wrap(left = 20)) }
    }

    /** A red button, for something that cannot be undone. Same size and press feel as the other buttons. */
    private fun dangerButton(k: Kit, label: String, onClick: () -> Unit) =
        k.text(label, 14, 0xFFFFFFFF.toInt(), 600).apply {
            gravity = Gravity.CENTER
            minHeight = k.dp(44)
            setPadding(k.dp(16), k.dp(10), k.dp(16), k.dp(10))
            background = k.pressable(k.shape(k.p.red, 24))
            setOnClickListener { onClick() }
            Motion.press(this, 0.96f)
        }

    /**
     * "Delete N items?" on the Downloads screen: take them off the list only (the safe choice, first),
     * delete the files from the phone as well, or cancel.
     */
    fun deleteChoice(k: Kit, count: Int, cancel: () -> Unit, listOnly: () -> Unit, withFiles: () -> Unit) =
        k.column().apply {
            setPadding(0, k.dp(20), 0, k.dp(14))
            val one = count == 1
            addView(dialogTitle(k, if (one) "Delete 1 item?" else "Delete $count items?"))
            addView(k.text(
                if (one) "Remove it from the list only, or delete the file from your phone too?"
                else "Remove them from the list only, or delete the files from your phone too?",
                14, k.p.muted
            ).apply {
                setLineSpacing(0f, 1.2f)
                setPadding(k.dp(20), 0, k.dp(20), 0)
            })
            addView(k.button("Remove from list only", true, listOnly), k.lp(left = 20, top = 20, right = 20))
            addView(dangerButton(k, if (one) "Delete file too" else "Delete files too", withFiles), k.lp(left = 20, top = 10, right = 20))
            addView(k.link("Cancel", onClick = cancel), k.wrap(top = 6).apply { gravity = Gravity.CENTER_HORIZONTAL })
        }

    /**
     * The Theme dialog: a small preview of the app, the mode (Light / Dark / Follow phone) and one of the five colour
     * themes. Nothing changes in the app until Apply. Until then the preview shows what it will look like, and it
     * glides from one look to the next. [onApply] gets the picked mode (0, 1, 2) and colour theme (0 to 4).
     */
    fun theme(k: Kit, mode: Int, color: Int, systemDark: Boolean, cancel: () -> Unit,
              onApply: (Int, Int) -> Unit) = k.column().apply {
        setPadding(0, k.dp(18), 0, k.dp(10))
        var pickedMode = mode
        var pickedColor = color
        fun darkOf(m: Int) = when (m) {
            1 -> true
            2 -> systemDark
            else -> false
        }

        val preview = ThemePreview(k.c, darkOf(mode), color)
        val chips = ArrayList<ThemeSwatch>()
        val colorName = k.text(Schemes.get(color).name, 14.5, k.p.text, 700).apply { gravity = Gravity.CENTER }
        val colorMood = k.text(Schemes.get(color).mood, 12, k.p.muted).apply { gravity = Gravity.CENTER }

        addView(dialogTitle(k, "Theme"))
        addView(preview, k.lp(height = k.dp(124), left = 20, right = 20, bottom = 4))

        val modes = listOf(
            Triple("Light", "", ""), Triple("Dark", "", ""),
            Triple("Follow phone", "Matches your phone setting", "")
        )
        radios(k, this, modes, mode, mapOf(0 to "MODE")) {
            pickedMode = it
            val dark = darkOf(it)
            preview.show(dark, pickedColor)
            chips.forEach { chip -> chip.show(dark) }
        }

        addView(k.section("COLOR"))
        addView(k.row().apply {
            Schemes.all.forEachIndexed { i, scheme ->
                val chip = ThemeSwatch(k.c, k.p.accent, i, darkOf(mode), i == color).apply {
                    contentDescription = scheme.name
                    isClickable = true
                    setOnClickListener {
                        if (pickedColor != i) {
                            pickedColor = i
                            chips.forEachIndexed { n, other -> other.pick(n == i) }
                            preview.show(darkOf(pickedMode), i)
                            colorName.text = scheme.name
                            colorMood.text = scheme.mood
                            Motion.rise(colorName, 6f, 0L, Motion.BASE)
                            Motion.rise(colorMood, 6f, 40L, Motion.BASE)
                        }
                    }
                    Motion.press(this, 0.88f)
                }
                chips.add(chip)
                addView(chip, k.lp(0, k.dp(52), 1f))
            }
        }, k.lp(left = 14, top = 2, right = 14))
        addView(colorName, k.lp(top = 6))
        addView(colorMood, k.lp(top = 2))

        // Cancel: the preview glides back to the look the app has now while the dialog closes
        val back = {
            preview.show(darkOf(mode), color)
            cancel()
        }
        // Apply: the preview pops once; the screen behind starts to fade a moment later
        val confirm = {
            preview.bump(0.95f)
            onApply(pickedMode, pickedColor)
        }
        addView(actions(k, k.link("Cancel", onClick = back), k.link("Apply", onClick = confirm)))

        // When the dialog opens, everything under the title rises into place one after the other
        for (i in 1 until childCount) {
            Motion.rise(getChildAt(i), 10f, minOf(100L + (i - 1) * 40L, 380L), Motion.SLOW)
        }
    }

    /** A title, a message and up to two text buttons. */
    fun message(k: Kit, title: String, message: String, vararg buttons: Triple<String, Boolean, () -> Unit>) =
        k.column().apply {
            setPadding(0, k.dp(18), 0, k.dp(10))
            addView(dialogTitle(k, title))
            addView(k.text(message, 14, k.p.muted).apply {
                setLineSpacing(0f, 1.2f)
                setTextIsSelectable(true)
                setPadding(k.dp(20), 0, k.dp(20), 0)
            })
            val links = buttons.map { (label, danger, run) ->
                k.link(label, if (danger) k.p.red else k.p.accent, run)
            }
            addView(actions(k, *links.toTypedArray()))
        }

    /** A title, a message and two equal buttons side by side: the left one plain, the right one blue. */
    fun confirm(k: Kit, title: String, message: String, cancelLabel: String, okLabel: String,
                cancel: () -> Unit, ok: () -> Unit) = k.column().apply {
        setPadding(0, k.dp(20), 0, k.dp(18))
        addView(dialogTitle(k, title))
        addView(k.text(message, 14, k.p.muted).apply {
            setLineSpacing(0f, 1.2f)
            setPadding(k.dp(20), 0, k.dp(20), 0)
        })
        addView(k.row().apply {
            addView(k.button(cancelLabel, false, cancel), k.grow(right = 5))
            addView(k.button(okLabel, true, ok), k.grow(left = 5))
        }, k.lp(left = 20, top = 20, right = 20))
    }

    /**
     * One row of the 3-dot menu. If [switchOn] is not null the row has an on / off switch at its
     * right end (set to that position) and the line under the title says On or Off by itself.
     * [run] is called when the row is tapped (for a switch row: after the switch has flipped).
     */
    class MenuItem(
        val icon: Icon, val title: String, val sub: String, val enabled: Boolean,
        val switchOn: Boolean? = null, val run: () -> Unit
    )

    /** The 3-dot menu: groups of rows, with a thin line between the groups. */
    fun menu(k: Kit, groups: List<List<MenuItem>>) = k.column().apply {
        setPadding(0, k.dp(8), 0, k.dp(8))
        groups.forEachIndexed { n, items ->
            if (n > 0) addView(k.divider(), k.lp(height = k.dp(1), left = 14, top = 6, right = 14, bottom = 6))
            items.forEach { addView(menuRow(k, it)) }
        }
    }

    private fun menuRow(k: Kit, item: MenuItem): View {
        val on = item.switchOn
        val sub = k.text(if (on == null) item.sub else if (on) "On" else "Off", 12, k.p.muted)
        val row = k.row().apply {
            setPadding(k.dp(16), k.dp(11), k.dp(16), k.dp(11))
            addView(k.icon(item.icon), k.lp(k.dp(22), k.dp(22), right = 13))
            addView(k.column().apply {
                addView(k.text(item.title, 14.5, k.p.text, 700))
                if (sub.text.isNotEmpty()) addView(sub, k.lp(top = 3))
            }, k.grow())
            alpha = if (item.enabled) 1f else 0.35f
        }
        if (on != null) {
            val toggle = SwitchView(k.c, k.p)
            toggle.move(on)
            toggle.onToggle = { now ->
                sub.text = if (now) "On" else "Off"
                item.run()
            }
            row.addView(toggle, k.wrap(left = 8))
            if (item.enabled) {
                row.background = k.pressable(k.shape(k.p.card, 0))
                // Tapping anywhere on the row flips the switch
                row.setOnClickListener { toggle.performClick() }
            }
        } else if (item.enabled) {
            row.background = k.pressable(k.shape(k.p.card, 0))
            row.setOnClickListener { item.run() }
        }
        return row
    }
}


/** A few colours that glide from where they are now to new ones. */
private class ThemeTween(size: Int, private val frame: () -> Unit) {
    val now = IntArray(size)
    private val from = IntArray(size)
    private val blend = ArgbEvaluator()
    private var anim: ValueAnimator? = null

    fun go(target: IntArray, smooth: Boolean) {
        anim?.cancel()
        if (!smooth) {
            target.copyInto(now)
            frame()
            return
        }
        now.copyInto(from)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.SLOW
            interpolator = Motion.BOTH
            addUpdateListener {
                val t = it.animatedValue as Float
                for (i in now.indices) now[i] = blend.evaluate(t, from[i], target[i]) as Int
                frame()
            }
            start()
        }
    }

    fun stop() {
        anim?.cancel()
    }
}

/**
 * A tiny drawing of the app's home screen in the chosen mode and colour theme. When the choice changes, its colours
 * glide to the new ones and the whole picture gives a small spring.
 */
private class ThemePreview(context: Context, dark: Boolean, scheme: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val tween = ThemeTween(9) { invalidate() }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        tween.go(colors(dark, scheme), false)
    }

    /** Order: background, card, line, muted, text, accent, text on accent, search field, outline. */
    private fun colors(dark: Boolean, scheme: Int): IntArray {
        val p = Palette(dark, scheme)
        return intArrayOf(p.bg, p.card, p.line, p.muted, p.text, p.accent, p.onAccent, p.pill, p.edge)
    }

    fun show(dark: Boolean, scheme: Int) {
        tween.go(colors(dark, scheme), true)
        bump(0.975f)
    }

    /** The picture presses in a little and springs back. */
    fun bump(depth: Float = 0.97f) {
        animate().cancel()
        scaleX = 1f
        scaleY = 1f
        Motion.animate(this, 80L, Motion.OUT).scaleX(depth).scaleY(depth).withEndAction {
            Motion.animate(this, 280L, Motion.SETTLE).scaleX(1f).scaleY(1f).start()
        }.start()
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val c = tween.now
        val w = width.toFloat()
        val h = height.toFloat()

        fun fill(color: Int, l: Float, t: Float, r: Float, b: Float, radius: Float) {
            paint.style = Paint.Style.FILL
            paint.color = color
            box.set(l, t, r, b)
            canvas.drawRoundRect(box, radius, radius, paint)
        }

        fun outline(color: Int, l: Float, t: Float, r: Float, b: Float, radius: Float) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = d
            paint.color = color
            box.set(l + d / 2f, t + d / 2f, r - d / 2f, b - d / 2f)
            canvas.drawRoundRect(box, radius, radius, paint)
        }

        fun dot(color: Int, x: Float, y: Float, radius: Float) {
            paint.style = Paint.Style.FILL
            paint.color = color
            canvas.drawCircle(x, y, radius, paint)
        }

        // The screen
        fill(c[0], 0f, 0f, w, h, 16 * d)
        // Top bar: home, address, downloads, menu
        dot(c[4], 18 * d, 15 * d, 5 * d)
        fill(c[7], 34 * d, 7 * d, w - 62 * d, 23 * d, 8 * d)
        outline(c[8], 34 * d, 7 * d, w - 62 * d, 23 * d, 8 * d)
        dot(c[4], w - 44 * d, 15 * d, 4.5f * d)
        dot(c[4], w - 18 * d, 9 * d, 1.6f * d)
        dot(c[4], w - 18 * d, 15 * d, 1.6f * d)
        dot(c[4], w - 18 * d, 21 * d, 1.6f * d)
        fill(c[2], 0f, 30 * d, w, 31 * d, 0f)
        // Title
        fill(c[4], w / 2f - 44 * d, 44 * d, w / 2f + 44 * d, 52 * d, 4 * d)
        // Search field and its button
        fill(c[7], 16 * d, 62 * d, w - 16 * d, 84 * d, 11 * d)
        outline(c[8], 16 * d, 62 * d, w - 16 * d, 84 * d, 11 * d)
        fill(c[3], 28 * d, 71 * d, 92 * d, 75 * d, 2 * d)
        fill(c[5], w - 63 * d, 65 * d, w - 19 * d, 81 * d, 8 * d)
        fill(c[6], w - 51 * d, 71 * d, w - 31 * d, 75 * d, 2 * d)
        // Download button
        fill(c[5], 16 * d, 92 * d, w - 16 * d, 116 * d, 12 * d)
        fill(c[6], w / 2f - 36 * d, 101.5f * d, w / 2f + 36 * d, 106.5f * d, 2.5f * d)
        // The screen's edge
        outline(c[2], 0f, 0f, w, h, 16 * d)
    }

    override fun onDetachedFromWindow() {
        tween.stop()
        super.onDetachedFromWindow()
    }
}

/** One round colour choice: the theme's background and accent side by side, with a ring when it is picked. */
private class ThemeSwatch(
    context: Context, private val ring: Int, private val scheme: Int, dark: Boolean, picked: Boolean
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val tween = ThemeTween(3) { invalidate() }
    /** 0 = not picked, 1 = picked. It overshoots a little on the way, which makes the ring spring. */
    private var level = if (picked) 1f else 0f
    private var levelAnim: ValueAnimator? = null

    init {
        tween.go(colors(dark), false)
    }

    /** Order: background, accent, line. */
    private fun colors(dark: Boolean): IntArray {
        val p = Palette(dark, scheme)
        return intArrayOf(p.bg, p.accent, p.line)
    }

    /** The colours glide to the light or the dark version. */
    fun show(dark: Boolean) {
        tween.go(colors(dark), true)
    }

    fun pick(on: Boolean) {
        levelAnim?.cancel()
        levelAnim = ValueAnimator.ofFloat(level, if (on) 1f else 0f).apply {
            duration = Motion.SLOW
            interpolator = if (on) Motion.SETTLE else Motion.OUT
            addUpdateListener {
                level = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val c = tween.now
        val cx = width / 2f
        val cy = height / 2f
        val outer = minOf(width, height) / 2f - d
        val ringOn = level.coerceIn(0f, 1f)
        if (ringOn > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * d
            paint.color = ring
            paint.alpha = (255 * ringOn).toInt()
            canvas.drawCircle(cx, cy, outer - d, paint)
        }
        // The colour circle shrinks a little inside its ring when picked
        val r = outer - 6f * d * level.coerceAtLeast(0f)
        paint.style = Paint.Style.FILL
        paint.color = c[0]
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = c[1]
        box.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(box, -90f, 180f, true, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d
        paint.color = c[2]
        canvas.drawCircle(cx, cy, r - d / 2f, paint)
    }

    override fun onDetachedFromWindow() {
        tween.stop()
        levelAnim?.cancel()
        super.onDetachedFromWindow()
    }
}