package com.ahnafatef10.streamsniffer.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator

enum class Icon { HOME, DOWNLOAD, MORE, SEARCH, CLOSE, FOLDER, SUN, UPLOAD, TRASH, ARROW, RELOAD, SHIELD, CHEVRON, BACK, FORWARD, HISTORY, DESKTOP, SETTINGS, BELL, FILE_VIDEO, PASTE, CHECK, WARNING, BATCH, HELP }

/** Line icons drawn on a 24 x 24 grid. */
class IconDrawable(private val kind: Icon, color: Int, private val size: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** 0 = lid closed, 1 = lid tipped open. Only the trash can uses it. */
    var lift = 0f
        set(v) {
            field = v
            invalidateSelf()
        }

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.scale(b.width() / 24f, b.height() / 24f)
        val path = Path()
        fun line(vararg v: Float) {
            path.moveTo(v[0], v[1])
            var i = 2
            while (i < v.size) { path.lineTo(v[i], v[i + 1]); i += 2 }
        }
        when (kind) {
            Icon.HOME -> { line(3f, 11f, 12f, 3f, 21f, 11f); line(5f, 10f, 5f, 20f, 19f, 20f, 19f, 10f) }
            Icon.DOWNLOAD -> { line(12f, 3f, 12f, 15f); line(7f, 11f, 12f, 16f, 17f, 11f); line(4f, 21f, 20f, 21f) }
            Icon.ARROW -> { line(12f, 3f, 12f, 16f); line(6f, 11f, 12f, 17f, 18f, 11f); line(5f, 21f, 19f, 21f) }
            Icon.UPLOAD -> { line(12f, 16f, 12f, 4f); line(7f, 9f, 12f, 4f, 17f, 9f); line(4f, 20f, 20f, 20f) }
            Icon.MORE -> {
                paint.style = Paint.Style.FILL
                listOf(5f, 12f, 19f).forEach { path.addCircle(12f, it, 1.8f, Path.Direction.CW) }
            }
            Icon.SEARCH -> { path.addCircle(11f, 11f, 7f, Path.Direction.CW); line(16f, 16f, 21f, 21f) }
            Icon.CLOSE -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
            Icon.FOLDER -> line(3f, 6f, 9f, 6f, 11f, 9f, 21f, 9f, 21f, 19f, 3f, 19f, 3f, 6f)
            Icon.SUN -> {
                path.addCircle(12f, 12f, 4f, Path.Direction.CW)
                line(12f, 2f, 12f, 5f); line(12f, 19f, 12f, 22f); line(2f, 12f, 5f, 12f); line(19f, 12f, 22f, 12f)
                line(5f, 5f, 7f, 7f); line(17f, 17f, 19f, 19f); line(5f, 19f, 7f, 17f); line(17f, 7f, 19f, 5f)
            }
            Icon.TRASH -> {
                // The body is part of the main path; the lid (top bar and handle) is drawn separately so it can tip open
                line(6f, 7f, 7f, 20f, 17f, 20f, 18f, 7f)
                val lid = Path()
                lid.moveTo(4f, 7f); lid.lineTo(20f, 7f)
                lid.moveTo(9f, 7f); lid.lineTo(9f, 4f); lid.lineTo(15f, 4f); lid.lineTo(15f, 7f)
                canvas.save()
                canvas.rotate(18f * lift, 20f, 7f)
                canvas.drawPath(lid, paint)
                canvas.restore()
            }
            Icon.RELOAD -> {
                // Circle with a gap at the top right, plus an arrow head
                path.addArc(RectF(4f, 4f, 20f, 20f), -30f, 300f)
                line(10.5f, 1f, 14f, 4f, 10.5f, 7f)
            }
            Icon.SHIELD -> {
                // Shield with a tick inside
                path.moveTo(12f, 3f)
                path.lineTo(19.5f, 6f)
                path.lineTo(19.5f, 11.5f)
                path.quadTo(19.5f, 17.2f, 12f, 21f)
                path.quadTo(4.5f, 17.2f, 4.5f, 11.5f)
                path.lineTo(4.5f, 6f)
                path.close()
                line(8.6f, 12f, 11f, 14.4f, 15.6f, 9.6f)
            }
            Icon.CHEVRON -> line(9f, 5f, 16f, 12f, 9f, 19f)
            Icon.BACK -> { line(20f, 12f, 4f, 12f); line(10f, 6f, 4f, 12f, 10f, 18f) }
            Icon.FORWARD -> { line(4f, 12f, 20f, 12f); line(14f, 6f, 20f, 12f, 14f, 18f) }
            Icon.HISTORY -> {
                // A circle with a gap at the top left, an arrow head there, and clock hands inside
                path.arcTo(RectF(3f, 3f, 21f, 21f), 180f, -300f, true)
                path.lineTo(3f, 8f)
                line(3f, 3f, 3f, 8f, 8f, 8f)
                line(12f, 7f, 12f, 12f, 16f, 14f)
            }
            Icon.DESKTOP -> {
                // A monitor on a stand
                path.addRoundRect(RectF(3f, 4f, 21f, 16f), 2f, 2f, Path.Direction.CW)
                line(8f, 20f, 16f, 20f)
                line(12f, 16f, 12f, 20f)
            }
            Icon.SETTINGS -> {
                // A gear: eight teeth around a ring, with a round hole in the middle
                val teeth = 8
                val step = 2 * Math.PI / teeth
                for (i in 0 until teeth) {
                    val angle = i * step
                    // One tooth: inner corner, outer corner, outer corner, inner corner (turn is a share of one step)
                    listOf(-0.30 to 7.4, -0.17 to 10.2, 0.17 to 10.2, 0.30 to 7.4).forEachIndexed { n, (turn, radius) ->
                        val x = (12 + radius * Math.cos(angle + turn * step)).toFloat()
                        val y = (12 + radius * Math.sin(angle + turn * step)).toFloat()
                        if (i == 0 && n == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                }
                path.close()
                path.addCircle(12f, 12f, 3f, Path.Direction.CW)
            }
            Icon.BELL -> {
                // The bell: a dome that flares into the rim, plus the little clapper under it
                path.moveTo(18f, 8f)
                path.arcTo(RectF(6f, 2f, 18f, 14f), 0f, -180f)
                path.cubicTo(6f, 15f, 3f, 17f, 3f, 17f)
                path.lineTo(21f, 17f)
                path.cubicTo(21f, 17f, 18f, 15f, 18f, 8f)
                path.moveTo(10.3f, 21f)
                path.quadTo(12f, 23.4f, 13.7f, 21f)
            }
            Icon.FILE_VIDEO -> {
                // A page with a folded corner and a play triangle on it
                line(14f, 3f, 6f, 3f, 6f, 21f, 18f, 21f, 18f, 7f, 14f, 3f, 14f, 7f, 18f, 7f)
                line(10f, 11f, 10f, 17f, 15f, 14f, 10f, 11f)
            }
            Icon.PASTE -> {
                // A clipboard with its clip on top
                path.addRoundRect(RectF(5f, 4f, 19f, 21f), 2f, 2f, Path.Direction.CW)
                path.addRoundRect(RectF(9f, 2.5f, 15f, 6f), 1f, 1f, Path.Direction.CW)
            }
            Icon.CHECK -> line(4f, 12.5f, 9.5f, 18f, 20f, 7f)
            Icon.WARNING -> { line(12f, 3.5f, 22f, 20.5f, 2f, 20.5f, 12f, 3.5f); line(12f, 10f, 12f, 14f); line(12f, 17f, 12f, 17.2f) }
            Icon.HELP -> {
                // A question mark in a circle
                path.addCircle(12f, 12f, 9.5f, Path.Direction.CW)
                path.moveTo(9.2f, 9.4f)
                path.cubicTo(9.2f, 5.8f, 14.8f, 5.8f, 14.8f, 9.4f)
                path.cubicTo(14.8f, 11.8f, 12f, 11.7f, 12f, 14f)
                line(12f, 17.2f, 12f, 17.3f)
            }
            Icon.BATCH -> {
                // Three lines of a list and a down arrow
                line(3f, 6f, 14f, 6f); line(3f, 12f, 11f, 12f); line(3f, 18f, 9f, 18f)
                line(18f, 10f, 18f, 19f); line(14.5f, 15.5f, 18f, 19f, 21.5f, 15.5f)
            }
        }
        canvas.drawPath(path, paint)
        canvas.restore()
    }
}

/**
 * Video thumbnail with a length badge. Without a picture it shows "NA" and a down arrow on white.
 * A picture that arrives later (it was still loading) fades in over the placeholder.
 */
@SuppressLint("ViewConstructor")
class ThumbView(context: Context, private val p: Palette) : View(context) {
    /** How much of the picture is shown while it fades in, 0..1. */
    private var reveal = 1f
    private var fadeIn: ValueAnimator? = null

    var bitmap: Bitmap? = null
        set(v) {
            val arrived = field == null && v != null
            field = v
            fadeIn?.cancel()
            if (arrived && isAttachedToWindow) {
                reveal = 0f
                fadeIn = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = Motion.SLOW
                    interpolator = Motion.OUT
                    addUpdateListener {
                        reveal = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else {
                reveal = 1f
            }
            invalidate()
        }
    var badge: String? = null
        set(v) { field = v; invalidate() }
    /** The picture address this view is waiting for. */
    var source: String? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val d = resources.displayMetrics.density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    override fun onDraw(canvas: Canvas) {
        val r = 9 * d
        val half = d / 2
        val box = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val b = bitmap
        val shown = if (b == null) 0f else reveal
        // The placeholder stays underneath until the picture has fully faded in
        if (shown < 1f) placeholder(canvas, r, half)
        if (b != null) {
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(box, r, r, Path.Direction.CW) })
            val scale = maxOf(width.toFloat() / b.width, height.toFloat() / b.height)
            val w = (width / scale).toInt().coerceIn(1, b.width)
            val h = (height / scale).toInt().coerceIn(1, b.height)
            val src = Rect((b.width - w) / 2, (b.height - h) / 2, (b.width + w) / 2, (b.height + h) / 2)
            paint.alpha = (255 * shown).toInt()
            canvas.drawBitmap(b, src, box, paint)
            paint.alpha = 255
            canvas.restore()
        }
        badge?.let {
            paint.textSize = sp(10f)
            paint.typeface = Typeface.DEFAULT
            val w = paint.measureText(it) + 8 * d
            val h = paint.textSize + 5 * d
            paint.color = 0xAA000000.toInt()
            canvas.drawRoundRect(width - 4 * d - w, height - 4 * d - h, width - 4 * d, height - 4 * d, 4 * d, 4 * d, paint)
            paint.color = 0xFFFFFFFF.toInt()
            canvas.drawText(it, width - 4 * d - w + 4 * d, height - 4 * d - 3.5f * d, paint)
        }
        paint.color = 0xFFFFFFFF.toInt()
    }

    /** The white "NA" tile with its 1dp border. */
    private fun placeholder(canvas: Canvas, r: Float, half: Float) {
        // The white tile is clipped to the middle of the 1dp border line, so its soft
        // edge hides under the border instead of showing past it at the corners.
        val clip = Path().apply {
            addRoundRect(half, half, width - half, height - half, r - half, r - half, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawColor(0xFFFFFFFF.toInt())
        val dark = 0xFF161A22.toInt()
        paint.color = dark
        paint.textSize = sp(11f)
        paint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText("NA", 7 * d, 5 * d - paint.fontMetrics.ascent * 0.85f, paint)
        val size = (24 * d).toInt()
        IconDrawable(Icon.ARROW, dark, size).apply {
            setBounds((width - size) / 2, (height - size) / 2 + (2 * d).toInt(),
                (width + size) / 2, (height + size) / 2 + (2 * d).toInt())
            draw(canvas)
        }
        canvas.restore()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d
        paint.color = p.border
        // Same centre as the clip above, so the border's outer edge sits on the card's edge
        canvas.drawRoundRect(half, half, width - half, height - half, r - half, r - half, paint)
        paint.style = Paint.Style.FILL
    }

    override fun onDetachedFromWindow() {
        fadeIn?.cancel()
        reveal = 1f
        super.onDetachedFromWindow()
    }
}

/** A progress bar. The drawn bar glides to each new value, so progress looks continuous instead of in steps. */
@SuppressLint("ViewConstructor")
class BarView(context: Context, private val p: Palette) : View(context) {
    /** The real value. What is drawn follows it (see [shown]). */
    var percent = 0
        set(v) {
            val next = v.coerceIn(0, 100)
            if (next == field) return
            field = next
            follow(next.toFloat())
        }
    private var shown = 0f
    private var glide: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun follow(target: Float) {
        glide?.cancel()
        // The first value, or a bar that starts over (a retry), is shown at once; going forward glides
        if (!isAttachedToWindow || target < shown) {
            shown = target
            invalidate()
            return
        }
        glide = ValueAnimator.ofFloat(shown, target).apply {
            duration = 600
            interpolator = LinearInterpolator()
            addUpdateListener {
                shown = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        paint.color = p.track
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        if (shown > 0f) {
            paint.color = p.accent
            canvas.drawRoundRect(0f, 0f, maxOf(height.toFloat(), width * shown / 100f), height.toFloat(), r, r, paint)
        }
    }

    override fun onDetachedFromWindow() {
        glide?.cancel()
        shown = percent.toFloat()
        super.onDetachedFromWindow()
    }
}

@SuppressLint("ViewConstructor")
class SpinnerView(context: Context, private val p: Palette) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    override fun onDraw(canvas: Canvas) {
        val w = 4 * resources.displayMetrics.density
        paint.strokeWidth = w
        val box = RectF(w / 2, w / 2, width - w / 2, height - w / 2)
        paint.color = p.track
        canvas.drawOval(box, paint)
        paint.color = p.accent
        canvas.drawArc(box, (SystemClock.uptimeMillis() % 900) * 0.4f, 90f, false, paint)
        postInvalidateOnAnimation()
    }
}

/** The round radio mark. Choosing it makes the ring thicken and turn blue; leaving it does the opposite. */
@SuppressLint("ViewConstructor")
class RadioView(context: Context, private val p: Palette) : View(context) {
    var checked = false
        set(v) {
            if (field == v) return
            field = v
            move(if (v) 1f else 0f)
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val blend = ArgbEvaluator()
    private var t = 0f   // 0 = off, 1 = on
    private var anim: ValueAnimator? = null

    private fun move(target: Float) {
        anim?.cancel()
        if (!isAttachedToWindow) {
            t = target
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(t, target).apply {
            duration = Motion.BASE
            interpolator = Motion.OUT
            addUpdateListener {
                t = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val w = (2 + 3 * t) * d
        paint.strokeWidth = w
        paint.color = blend.evaluate(t, p.handle, p.accent) as Int
        canvas.drawCircle(width / 2f, height / 2f, (width - w) / 2f, paint)
    }

    override fun onDetachedFromWindow() {
        anim?.cancel()
        t = if (checked) 1f else 0f
        super.onDetachedFromWindow()
    }
}

/** An on / off switch: a rounded track with a white knob that slides. */
@SuppressLint("ViewConstructor")
class SwitchView(context: Context, private val p: Palette) : View(context) {
    var checked = false
        private set
    /** Called when the person taps it, with the new position. */
    var onToggle: ((Boolean) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blend = ArgbEvaluator()
    private val d = resources.displayMetrics.density
    private val off = if (p.dark) p.handle else p.muted
    private var position = 0f   // 0 = off, 1 = on
    private var animator: ValueAnimator? = null

    init {
        isClickable = true
        setOnClickListener {
            move(!checked, true)
            onToggle?.invoke(checked)
        }
    }

    /** Puts the switch in a position without calling onToggle. */
    fun move(on: Boolean, animate: Boolean = false) {
        if (on == checked) return
        checked = on
        animator?.cancel()
        val target = if (on) 1f else 0f
        if (!animate || !isAttachedToWindow) {
            position = target
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(position, target).apply {
            duration = 140
            addUpdateListener {
                position = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(
            resolveSize((48 * d).toInt(), widthSpec),
            resolveSize((28 * d).toInt(), heightSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        paint.color = blend.evaluate(position, off, p.accent) as Int
        canvas.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(h / 2 + (w - h) * position, h / 2, h / 2 - 4 * d, paint)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Switch"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = checked
    }
}