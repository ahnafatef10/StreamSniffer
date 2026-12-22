package com.ahnafatef10.streamsniffer.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * One colour theme. Eight main colours for the light look and eight for the dark look, in this order:
 * background, card, line, text, muted text, accent, text on the accent, soft tint.
 */
class Scheme(val name: String, val mood: String, val light: LongArray, val night: LongArray)

/** The five calm colour themes. The Theme dialog lists them in this order; the first one is the default. */
object Schemes {
    val all = listOf(
        Scheme(
            "Sage Garden", "Soft green, like leaves after rain",
            longArrayOf(0xFFF3F6F2, 0xFFFFFFFF, 0xFFDDE6DD, 0xFF1C2B22, 0xFF5F7367, 0xFF3F7D5C, 0xFFFFFFFF, 0xFFE1EBE3),
            longArrayOf(0xFF000000, 0xFF1C2420, 0xFF2A352F, 0xFFE6EEE8, 0xFF8FA396, 0xFF7FB69A, 0xFF0F1A14, 0xFF25332B)
        ),
        Scheme(
            "Dusk Lavender", "Quiet purple for a gentle evening feel",
            longArrayOf(0xFFF6F4FA, 0xFFFFFFFF, 0xFFE4DFEF, 0xFF25203A, 0xFF6B6585, 0xFF6F5FB0, 0xFFFFFFFF, 0xFFE8E3F5),
            longArrayOf(0xFF000000, 0xFF201D28, 0xFF302C3C, 0xFFECE9F3, 0xFF9C97AE, 0xFFA99BD6, 0xFF17151D, 0xFF2B2740)
        ),
        Scheme(
            "Warm Sand", "Earthy beige and soft clay, cozy and relaxed",
            longArrayOf(0xFFF8F4EE, 0xFFFFFDF9, 0xFFE8DFD2, 0xFF2B241D, 0xFF7A6E60, 0xFF9A6B3F, 0xFFFFFFFF, 0xFFF0E5D6),
            longArrayOf(0xFF000000, 0xFF25211D, 0xFF35302A, 0xFFF0EAE2, 0xFFA39A8E, 0xFFD2A679, 0xFF1B1815, 0xFF332B22)
        ),
        Scheme(
            "Misty Teal", "Muted sea-green, cool and fresh",
            longArrayOf(0xFFF1F6F6, 0xFFFFFFFF, 0xFFD8E6E6, 0xFF17292A, 0xFF587274, 0xFF2F7F7B, 0xFFFFFFFF, 0xFFDCECEB),
            longArrayOf(0xFF000000, 0xFF1A2426, 0xFF263336, 0xFFE3EEEE, 0xFF86A1A3, 0xFF6DB5B0, 0xFF0E1A1A, 0xFF1F3335)
        ),
        Scheme(
            "Rose Clay", "Dusty pink, soft and warm",
            longArrayOf(0xFFFAF4F4, 0xFFFFFFFF, 0xFFEDDFE0, 0xFF2D2024, 0xFF7B6469, 0xFFA65A67, 0xFFFFFFFF, 0xFFF5E3E5),
            longArrayOf(0xFF000000, 0xFF241D20, 0xFF352A2F, 0xFFF1E8EA, 0xFFA5959A, 0xFFD4A0A9, 0xFF1A1517, 0xFF36272B)
        )
    )

    fun get(index: Int): Scheme = all[index.coerceIn(0, all.size - 1)]
}

/**
 * The colours of the app for one look: light or dark, in one of the colour themes (see [Schemes]).
 * The scheme has a default, so a Palette(dark) written anywhere else in the app still works.
 */
class Palette(val dark: Boolean, val scheme: Int = 0) {
    private val base = Schemes.get(scheme).let { if (dark) it.night else it.light }
    private fun pick(i: Int) = base[i].toInt()

    /** A colour between [a] and [b]; [t] = 0 gives a, 1 gives b. */
    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, y: Int) = Math.round(x + (y - x) * t)
        return Color.argb(255, ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }

    val bg = pick(0)
    val card = pick(1)
    val line = pick(2)
    val text = pick(3)
    val muted = pick(4)
    val accent = pick(5)
    /** Text and icons that sit on the accent colour. White on the light looks, dark on the dark looks. */
    val onAccent = pick(6)
    val selected = pick(7)
    val round = selected
    val faint = mix(muted, bg, 0.25f)
    val border = mix(line, text, 0.10f)
    /** A slightly stronger line, for the outline of the address bar and the search box. */
    val edge = mix(line, text, 0.22f)
    val pill = mix(bg, card, 0.60f)
    val button = mix(card, line, 0.60f)
    val handle = mix(muted, bg, 0.45f)
    val track = mix(line, muted, 0.12f)
    val red = (if (dark) 0xFFF26B6B else 0xFFD33A3A).toInt()
    // Retry failed downloads: its screen and preview, and the status line of a download that is trying again
    val retryAccent = accent
    val retryCard = if (dark) mix(bg, card, 0.55f) else card
    val retryLine = border
    val retryFill = selected
    val warn = (if (dark) 0xFFF2B24A else 0xFFB7791F).toInt()
}

/** A wide blue button and its text, so the text can be changed. */
class WideButton(val view: LinearLayout, val label: TextView)

/** Small helpers for building views in code. Sizes are in dp, text in sp. */
class Kit(val c: Context, val p: Palette) {
    fun dp(v: Number): Int = Math.round(v.toFloat() * c.resources.displayMetrics.density)

    fun shape(color: Int, radius: Number, stroke: Int = 0, strokeWidth: Number = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(strokeWidth), stroke)
    }

    fun topRounded(color: Int, radius: Number) = GradientDrawable().apply {
        setColor(color)
        val r = dp(radius).toFloat()
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }

    fun pressable(content: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(0x33808080), content, content)

    fun text(value: String, size: Number, color: Int = p.text, weight: Int = 400) = TextView(c).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
    }

    fun oneLine(v: TextView, lines: Int = 1) = v.apply {
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }

    fun row() = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun column() = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }

    /** A title with a smaller grey line under it. */
    fun titled(title: String, sub: String, titleSize: Number = 14.5) = column().apply {
        addView(text(title, titleSize, p.text, 700))
        if (sub.isNotEmpty()) addView(text(sub, 12, p.muted), lp(top = 3))
    }

    fun button(label: String, primary: Boolean, onClick: () -> Unit) =
        text(label, 14, if (primary) p.onAccent else p.text, 600).apply {
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = pressable(shape(if (primary) p.accent else p.button, 24))
            setOnClickListener { onClick() }
            Motion.press(this, 0.96f)
        }

    /** The wide blue button with an icon and a soft blue glow, as on Home and Batch download. */
    fun wideButton(kind: Icon, label: String, onClick: () -> Unit): WideButton {
        val words = text(label, 16, p.onAccent, 700)
        val box = row().apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(52)
            background = pressable(shape(p.accent, 16))
            elevation = dp(if (p.dark) 3 else 8).toFloat()
            if (Build.VERSION.SDK_INT >= 28) {
                outlineAmbientShadowColor = p.accent
                outlineSpotShadowColor = p.accent
            }
            addView(icon(kind, p.onAccent, 20), wrap(right = 12))
            addView(words)
            setOnClickListener { onClick() }
            Motion.press(this, 0.975f)
        }
        return WideButton(box, words)
    }

    fun link(label: String, color: Int = p.accent, onClick: () -> Unit) = text(label, 13, color, 700).apply {
        gravity = Gravity.CENTER
        minHeight = dp(40)
        // Same tap ripple as the icon buttons
        background = pressable(shape(0, 20))
        setPadding(dp(8), dp(8), dp(4), dp(8))
        isClickable = true
        setOnClickListener { onClick() }
        Motion.press(this, 0.92f)
    }

    fun icon(kind: Icon, color: Int = p.text, size: Number = 22) = ImageView(c).apply {
        setImageDrawable(IconDrawable(kind, color, dp(size)))
    }

    /** A 40dp touch target around an icon. */
    fun iconButton(kind: Icon, label: String, onClick: () -> Unit) = icon(kind).apply {
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        background = pressable(shape(0, 20))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        Motion.press(this, 0.86f)
    }

    fun handle(): View = View(c).apply { background = shape(p.handle, 3) }

    fun handleArea() = LinearLayout(c).apply {
        gravity = Gravity.CENTER
        setPadding(0, dp(9), 0, dp(9))
        addView(handle(), LinearLayout.LayoutParams(dp(42), dp(5)))
    }

    fun divider(): View = View(c).apply {
        setBackgroundColor(p.line)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
    }

    fun section(label: String) = text(label, 11, p.faint, 700).apply {
        letterSpacing = 0.09f
        setPadding(dp(18), dp(10), dp(18), dp(4))
    }

    /** Full width by default. */
    fun lp(width: Int = -1, height: Int = -2, weight: Float = 0f, left: Number = 0, top: Number = 0,
           right: Number = 0, bottom: Number = 0) = LinearLayout.LayoutParams(width, height, weight).apply {
        setMargins(dp(left), dp(top), dp(right), dp(bottom))
    }

    fun wrap(left: Number = 0, top: Number = 0, right: Number = 0, bottom: Number = 0) =
        lp(-2, -2, 0f, left, top, right, bottom)

    fun grow(left: Number = 0, right: Number = 0) = lp(0, -2, 1f, left = left, right = right)
}