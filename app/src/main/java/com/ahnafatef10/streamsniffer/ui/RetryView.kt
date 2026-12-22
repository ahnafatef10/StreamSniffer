package com.ahnafatef10.streamsniffer.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.ahnafatef10.streamsniffer.R
import com.ahnafatef10.streamsniffer.engine.Retry
import com.ahnafatef10.streamsniffer.engine.RetryMode
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The "Retry failed downloads" screen: three cards (Automatic, Manual, Customize), a number wheel inside
 * Customize, and a preview. Every tap is saved at once, there is no Save button.
 */
class RetryView(private val k: Kit) {
    private val c = k.c
    private val p = k.p
    private var mode = Retry.read(c).mode
    private var count = Retry.read(c).count

    private val list = k.column().apply { setPadding(0, k.dp(2), 0, k.dp(24)) }
    val view: View = ScrollView(c).apply { addView(list) }

    private val boxes = ArrayList<LinearLayout>()
    private val dots = ArrayList<Dot>()
    private val unit = k.text("", 16, p.text, 600)
    private val inner = k.column().apply { visibility = View.GONE }
    private val preview = k.column()
    private val caption = k.text("", 13.5, p.muted)

    init {
        list.addView(k.text(c.getString(R.string.retry_intro), 14, p.muted).apply {
            setPadding(k.dp(18), k.dp(14), k.dp(18), k.dp(14))
        })
        addCard(RetryMode.AUTOMATIC, R.string.retry_mode_automatic, R.string.retry_auto_desc, null, 0)
        addCard(RetryMode.MANUAL, R.string.retry_mode_manual, R.string.retry_manual_desc, null, 12)
        addCard(RetryMode.CUSTOM, R.string.retry_mode_custom, R.string.retry_custom_desc, buildWheel(), 12)
        list.addView(k.section(c.getString(R.string.retry_preview)), k.lp(top = 14))
        list.addView(preview, k.lp(left = 16, top = 6, right = 16))
        list.addView(caption, k.lp(left = 18, top = 10, right = 18))
        refresh()
    }

    private fun addCard(kind: RetryMode, title: Int, sub: Int, extra: View?, top: Int) {
        val dot = Dot(c, p)
        val box = k.column()
        box.addView(k.row().apply {
            setPadding(k.dp(16), k.dp(14), k.dp(16), k.dp(14))
            minimumHeight = k.dp(64)
            addView(dot, k.lp(k.dp(22), k.dp(22), right = 16))
            addView(k.column().apply {
                addView(k.text(c.getString(title), 16, p.text, 700))
                addView(k.text(c.getString(sub), 13.5, p.muted), k.lp(top = 3))
            }, k.grow())
        })
        if (extra != null) box.addView(extra)
        box.setOnClickListener { pick(kind) }
        boxes.add(box)
        dots.add(dot)
        list.addView(box, k.lp(left = 16, top = top, right = 16))
    }

    /** "Retry up to [wheel] times" and the hint under it. Shown only while Customize is selected. */
    private fun buildWheel(): View {
        val wheel = WheelView(c, p).apply {
            min = Retry.MIN_COUNT
            max = Retry.MAX_COUNT
            value = count
            onPick = { number ->
                count = number
                Retry.save(c, count = number)
                refreshCount()
            }
        }
        inner.addView(k.row().apply {
            addView(k.text(c.getString(R.string.retry_up_to), 16, p.text, 600).apply { gravity = Gravity.END },
                k.grow(right = 16))
            addView(wheel, k.lp(k.dp(92), k.dp(200)))
            addView(unit, k.grow(left = 16))
        }, k.lp(top = 12))
        inner.addView(k.text(c.getString(R.string.retry_hint, Retry.MIN_COUNT, Retry.MAX_COUNT), 13, p.muted).apply {
            gravity = Gravity.CENTER
        }, k.lp(top = 4, bottom = 16))
        return inner
    }

    private fun pick(kind: RetryMode) {
        mode = kind
        Retry.save(c, mode = kind)
        refresh()
    }

    private fun refresh() {
        RetryMode.values().forEachIndexed { i, kind ->
            val on = kind == mode
            dots[i].checked = on
            boxes[i].background = k.pressable(
                k.shape(if (on) p.retryFill else p.retryCard, 16, if (on) p.retryAccent else p.retryLine, 1.5)
            )
        }
        inner.visibility = if (mode == RetryMode.CUSTOM) View.VISIBLE else View.GONE
        refreshCount()
    }

    private fun refreshCount() {
        unit.text = c.resources.getQuantityString(R.plurals.retry_unit, count)
        fillPreview()
    }

    /** A sample download row that shows what the chosen mode does, and a one-line caption under it. */
    private fun fillPreview() {
        val failed = mode == RetryMode.MANUAL
        val color = if (failed) p.warn else p.retryAccent
        val status = when (mode) {
            RetryMode.AUTOMATIC -> c.getString(R.string.retry_attempt, 3)
            RetryMode.MANUAL -> c.getString(R.string.retry_sample_failed)
            RetryMode.CUSTOM -> c.getString(R.string.retry_attempt_of, minOf(2, count), count)
        }
        caption.text = when (mode) {
            RetryMode.AUTOMATIC -> c.getString(R.string.retry_caption_auto)
            RetryMode.MANUAL -> c.getString(R.string.retry_caption_manual)
            RetryMode.CUSTOM -> c.resources.getQuantityString(R.plurals.retry_caption_custom, count, count)
        }
        preview.removeAllViews()
        preview.background = k.shape(p.retryCard, 16, p.retryLine, 1.5)
        preview.setPadding(k.dp(14), k.dp(14), k.dp(14), k.dp(16))
        preview.addView(k.row().apply {
            addView(k.icon(Icon.FILE_VIDEO, p.text, 22).apply {
                scaleType = ImageView.ScaleType.CENTER
                background = k.shape(p.retryLine, 12)
            }, k.lp(k.dp(44), k.dp(44), right = 14))
            addView(k.column().apply {
                addView(k.oneLine(k.text(c.getString(R.string.retry_sample_name), 15.5, p.text, 700)))
                addView(k.text(status, 13, color, 500), k.lp(top = 3))
            }, k.grow())
            if (failed) {
                val onAccent = p.onAccent
                addView(k.text(c.getString(R.string.retry_button), 14, onAccent, 600).apply {
                    gravity = Gravity.CENTER
                    minHeight = k.dp(40)
                    setPadding(k.dp(22), 0, k.dp(22), 0)
                    background = k.shape(p.retryAccent, 24)
                }, k.wrap(left = 10))
            }
        })
        preview.addView(Meter(c, p.track, color, 0.38f), k.lp(height = k.dp(6), top = 12))
    }
}

/** The round radio mark: a ring, with a filled dot inside when chosen. */
@SuppressLint("ViewConstructor")
private class Dot(context: Context, private val p: Palette) : View(context) {
    var checked = false
        set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val r = width / 2f - d
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * d
        paint.color = if (checked) p.retryAccent else p.handle
        canvas.drawCircle(width / 2f, height / 2f, r, paint)
        if (checked) {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(width / 2f, height / 2f, r - 4.5f * d, paint)
        }
    }
}

/** A thin progress bar for the preview row. */
private class Meter(context: Context, private val track: Int, private val fill: Int, private val share: Float) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        paint.color = track
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        paint.color = fill
        canvas.drawRoundRect(0f, 0f, width * share, height.toFloat(), r, r, paint)
    }
}
/**
 * A number wheel (like Android's NumberPicker): five rows, the middle one big and bold with a rounded band behind it.
 * Swipe it, flick it, or tap a number. Always comes to rest on a whole number.
 */
@SuppressLint("ViewConstructor")
class WheelView(context: Context, private val p: Palette) : View(context) {
    var min = 1
    var max = 20

    /** Called with the new number each time a different number reaches the middle. */
    var onPick: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val rowHeight = 40 * d
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val plain = Typeface.create(Typeface.DEFAULT, 400, false)
    private val bold = Typeface.create(Typeface.DEFAULT, 700, false)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /** Which row is in the middle (0 = the smallest number). A fraction while the wheel moves. */
    private var position = 0f
    private var lastRow = 0
    private var downY = 0f
    private var startPosition = 0f
    private var dragging = false
    private var tracker: VelocityTracker? = null
    private var glide: ValueAnimator? = null

    /** The number in the middle. Setting it moves the wheel without calling onPick. */
    var value: Int
        get() = min + position.roundToInt()
        set(v) {
            position = (v - min).coerceIn(0, max - min).toFloat()
            lastRow = position.roundToInt()
            contentDescription = value.toString()
            invalidate()
        }

    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(resolveSize((92 * d).toInt(), widthSpec), resolveSize((5 * rowHeight).toInt(), heightSpec))
    }
    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        // The rounded band behind the middle number
        val band = RectF(cx - 40 * d, cy - 21 * d, cx + 40 * d, cy + 21 * d)
        paint.style = Paint.Style.FILL
        paint.color = (p.retryAccent and 0x00FFFFFF) or 0x33000000
        canvas.drawRoundRect(band, 12 * d, 12 * d, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * d
        paint.color = p.retryAccent
        canvas.drawRoundRect(band, 12 * d, 12 * d, paint)
        paint.style = Paint.Style.FILL
        // The numbers: the further from the middle, the smaller and dimmer
        val from = floor(position).toInt() - 2
        for (row in from..from + 5) {
            if (row < 0 || row > max - min) continue
            val offset = row - position
            val away = minOf(abs(offset), 2f)
            paint.textSize = sp(30f - 5.5f * away)
            paint.typeface = if (away < 0.5f) bold else plain
            paint.color = if (away < 0.5f) p.text else p.muted
            paint.alpha = (255 - 82 * away).toInt()
            val y = cy + offset * rowHeight - (paint.ascent() + paint.descent()) / 2
            canvas.drawText((min + row).toString(), cx, y, paint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                glide?.cancel()
                downY = e.y
                startPosition = position
                dragging = false
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                // The wheel sits inside a page that scrolls: while a finger is on the wheel, the wheel moves
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(e)
                val dy = e.y - downY
                if (!dragging && abs(dy) > slop) dragging = true
                if (dragging) {
                    position = (startPosition - dy / rowHeight).coerceIn(0f, (max - min).toFloat())
                    report()
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                tracker?.addMovement(e)
                if (dragging) {
                    tracker?.computeCurrentVelocity(1000)
                    val speed = tracker?.yVelocity ?: 0f
                    glideTo(position - speed / rowHeight * 0.22f)
                } else {
                    // A tap: the tapped row moves to the middle
                    val step = ((e.y - height / 2f) / rowHeight).roundToInt()
                    glideTo(position.roundToInt() + step.toFloat())
                    performClick()
                }
                tracker?.recycle()
                tracker = null
            }
            MotionEvent.ACTION_CANCEL -> {
                glideTo(position)
                tracker?.recycle()
                tracker = null
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun glideTo(target: Float) {
        val end = target.roundToInt().coerceIn(0, max - min).toFloat()
        glide?.cancel()
        glide = ValueAnimator.ofFloat(position, end).apply {
            duration = (120 + 60 * abs(end - position)).toLong().coerceAtMost(500L)
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                position = it.animatedValue as Float
                report()
                invalidate()
            }
            start()
        }
    }

    private fun report() {
        val row = position.roundToInt()
        if (row == lastRow) return
        lastRow = row
        contentDescription = (min + row).toString()
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onPick?.invoke(min + row)
    }

    override fun onDetachedFromWindow() {
        glide?.cancel()
        super.onDetachedFromWindow()
    }

    // Screen readers can step the number up and down
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { glideTo(position.roundToInt() + 1f); true }
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { glideTo(position.roundToInt() - 1f); true }
        else -> super.performAccessibilityAction(action, arguments)
    }
}