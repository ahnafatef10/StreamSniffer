package com.ahnafatef10.streamsniffer.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One row of a list that can be swiped away to the left or to the right.
 *
 * While the finger is down the row follows it 1:1, fades a little, and a red area with a bin and the word "Remove"
 * opens up behind it. Past [DISMISS_AT] of the width the bin's lid lifts and the phone ticks: letting go now removes the row. A quick flick
 * removes it too, and a flick back cancels a long pull. Otherwise the row springs back.
 *
 * The row only does the gesture and the fly-out. When it has left the screen it calls [gone], and the owner
 * closes the gap (Motion.shrink) and decides what "removed" means. Nothing is deleted here.
 *
 * Plain views and Motion only (the app has no RecyclerView or dynamicanimation), so the system's animation
 * scale ("Remove animations") applies to everything here too.
 */
@SuppressLint("ViewConstructor")
class DismissibleRow(
    private val k: Kit,
    private val content: View,
    /** Called once, the moment the row is let go in a way that removes it (before it flies off). Record the decision here. */
    private val committed: (DismissibleRow) -> Unit,
    /** Called once, when the row has flown off the screen. The row is empty from then on. */
    private val gone: (DismissibleRow) -> Unit
) : FrameLayout(k.c) {

    private val slop = ViewConfiguration.get(k.c).scaledTouchSlop
    private val maxFling = ViewConfiguration.get(k.c).scaledMaximumFlingVelocity.toFloat()
    private val flingSpeed = k.dp(700).toFloat()

    private val white = 0xFFFFFFFF.toInt()
    private val bin = Bin(k.c, white)

    /** The bin with "Remove" under it. It sits at the edge that the row has just uncovered. */
    private val badge = k.column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        // Taller than the icon on purpose: the extra room above is where the lid goes when it lifts
        addView(bin, k.lp(k.dp(24), k.dp(32)))
        addView(k.text("Remove", 11, white, 600), k.wrap(top = 2))
    }
    private var liftAnim: ValueAnimator? = null
    private val backdrop = FrameLayout(k.c).apply {
        setBackgroundColor(k.p.red)
        visibility = INVISIBLE
    }

    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var origin = 0f
    private var dragging = false
    private var armed = false
    private var side = 0          // -1 = pulled to the left, 1 = pulled to the right
    private var finished = false
    private var decided = false   // this touch is known to be a swipe or a scroll
    private var tracker: VelocityTracker? = null

    /** True while the row is under a finger, flying off or springing back: the owner must not rebuild the list under it. */
    val busy: Boolean get() = dragging || finished || content.translationX != 0f

    init {
        // The row must hide the red area when it is at rest
        content.setBackgroundColor(k.p.card)
        addView(backdrop, LayoutParams(-1, -1))
        addView(content, LayoutParams(-1, -2))
        backdrop.addView(badge, LayoutParams(-2, -2, Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply {
            leftMargin = k.dp(20)
            rightMargin = k.dp(20)
        })

        // A swipe has no equivalent for people who use TalkBack: offer "Dismiss" as an action on the row
        isScreenReaderFocusable = true
        setAccessibilityDelegate(object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (!finished) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action == AccessibilityNodeInfo.ACTION_DISMISS && !finished) {
                    dismissNow()
                    return true
                }
                return super.performAccessibilityAction(host, action, args)
            }
        })
    }

    /** Removes the row without a finger, as if it had been swiped to the right. */
    fun dismissNow() {
        if (finished) return
        content.animate().cancel()
        backdrop.visibility = VISIBLE
        side = 1
        (badge.layoutParams as LayoutParams).gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
        lid(true)
        flyOut(1f, 0f)
    }

    // ---------- touch ----------

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (finished) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(e)
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(e)
                decide(e)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (!dragging) recycleTracker()
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (finished) return true
        when (e.actionMasked) {
            // Nothing below took the touch (a tap beside the download button): it comes here, so the later moves do too
            MotionEvent.ACTION_DOWN -> down(e)
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(e)
                decide(e)
                if (dragging) follow(origin + e.rawX - startX)
            }
            MotionEvent.ACTION_UP -> if (dragging) release(e) else recycleTracker()
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    snapBack()
                }
                recycleTracker()
            }
        }
        return true
    }

    private fun down(e: MotionEvent) {
        downX = e.rawX
        downY = e.rawY
        dragging = false
        decided = false
        recycleTracker()
        tracker = VelocityTracker.obtain().also { it.addMovement(e) }
        // Keep the touch away from the list's ScrollView until we know which way the finger goes. Without this the
        // ScrollView takes it as soon as the finger has moved a little up or down, which a quick sideways flick
        // nearly always does, and the swipe is lost. decide() gives the touch back if it turns out to be a scroll.
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    /**
     * Once the finger has moved past the touch slop, settles it once: more sideways than up or down is a swipe (the row
     * takes it), otherwise it is a scroll and the touch goes back to the list.
     */
    private fun decide(e: MotionEvent) {
        if (dragging || decided) return
        val dx = e.rawX - downX
        val dy = e.rawY - downY
        if (max(abs(dx), abs(dy)) <= slop) return
        decided = true
        if (abs(dx) > abs(dy)) begin(e) else parent?.requestDisallowInterceptTouchEvent(false)
    }

    private fun begin(e: MotionEvent) {
        dragging = true
        // Start from where the finger is now, so the row does not jump by the touch slop
        startX = e.rawX
        // If the row was still springing back, the finger takes it over from where it is
        origin = content.translationX
        // The list's scrolling and the panel's dragging must leave this touch alone
        parent?.requestDisallowInterceptTouchEvent(true)
        content.animate().cancel()
        backdrop.visibility = VISIBLE
    }

    private fun follow(dx: Float) {
        content.translationX = dx
        val w = max(1f, width.toFloat())
        val progress = min(1f, abs(dx) / (w * DISMISS_AT))
        content.alpha = 1f - 0.4f * progress
        sync(dx)

        val now = if (dx > 0f) 1 else if (dx < 0f) -1 else side
        if (now != side && now != 0) {
            side = now
            // Pulled to the right shows the left edge, and the other way round (Gravity.LEFT/RIGHT, not START/END)
            (badge.layoutParams as LayoutParams).gravity =
                (if (now > 0) Gravity.LEFT else Gravity.RIGHT) or Gravity.CENTER_VERTICAL
            badge.requestLayout()
        }

        val far = abs(dx) >= w * DISMISS_AT
        if (far != armed) {
            armed = far
            tick(far)
            lid(far)
        }
    }

    /** What depends on how far the row is pulled: how red it is behind the row, and the bin with its label. */
    private fun sync(dx: Float) {
        val w = max(1f, width.toFloat())
        val pulled = abs(dx)
        val progress = min(1f, pulled / (w * DISMISS_AT))
        backdrop.alpha = min(1f, pulled / k.dp(24)) * (0.35f + 0.65f * progress)
        badge.alpha = min(1f, pulled / k.dp(64))
    }

    /** The bin's lid lifts (and the bin swells a little) when letting go would remove the row, and drops when it would not. */
    private fun lid(open: Boolean) {
        liftAnim?.cancel()
        liftAnim = ValueAnimator.ofFloat(bin.lift, if (open) 1f else 0f).apply {
            duration = Motion.FAST
            interpolator = Motion.OUT
            addUpdateListener { bin.lift = it.animatedValue as Float }
            start()
        }
        val s = if (open) 1.12f else 1f
        Motion.animate(bin, Motion.FAST, Motion.OUT).scaleX(s).scaleY(s).start()
    }

    private fun tick(on: Boolean) {
        if (Build.VERSION.SDK_INT >= 34) {
            performHapticFeedback(
                if (on) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                else HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE
            )
        } else if (on) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun release(e: MotionEvent) {
        tracker?.addMovement(e)
        tracker?.computeCurrentVelocity(1000, maxFling)
        val vx = tracker?.xVelocity ?: 0f
        recycleTracker()
        dragging = false

        val dx = content.translationX
        val w = max(1f, width.toFloat())
        val far = abs(dx) >= w * DISMISS_AT
        val fast = abs(vx) >= flingSpeed
        val along = vx * dx > 0f
        when {
            // A long pull followed by a flick back is a change of mind
            fast && !along -> snapBack()
            far || (fast && abs(dx) >= w * 0.08f) -> flyOut(if (dx != 0f) Math.signum(dx) else Math.signum(vx), vx)
            else -> snapBack()
        }
    }

    // ---------- the two ways it ends ----------

    private fun flyOut(direction: Float, vx: Float) {
        finished = true
        armed = false
        committed(this)
        parent?.requestDisallowInterceptTouchEvent(false)
        val w = max(1f, width.toFloat())
        // A hard flick leaves quickly; a slow pull still takes the usual time
        val distance = w - abs(content.translationX)
        val ms = (distance / max(abs(vx), flingSpeed) * 1000f).toLong().coerceIn(Motion.FAST, Motion.BASE)
        Motion.animate(content, ms, Motion.IN)
            .translationX(direction * w)
            .alpha(0f)
            .setUpdateListener { sync(content.translationX) }
            .withEndAction { gone(this) }
            .start()
    }

    private fun snapBack() {
        parent?.requestDisallowInterceptTouchEvent(false)
        armed = false
        lid(false)
        Motion.animate(content, Motion.SLOW, Motion.SETTLE)
            .translationX(0f)
            .alpha(1f)
            .setUpdateListener { sync(content.translationX) }
            .withEndAction {
                backdrop.visibility = INVISIBLE
                content.translationX = 0f
            }
            .start()
    }

    private fun recycleTracker() {
        tracker?.recycle()
        tracker = null
    }

    override fun onDetachedFromWindow() {
        recycleTracker()
        super.onDetachedFromWindow()
    }

    /**
     * A small outline bin in the style of line icons, drawn here so it needs no icon file.
     * [lift] (0 to 1) raises and tilts the lid.
     */
    private class Bin(c: Context, color: Int) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.color = color
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val body = Path()
        private val lid = Path()

        var lift = 0f
            set(value) {
                field = value
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            // Drawn in a 24 x 24 box as wide as the view and sitting at its bottom. A view cannot draw outside its
            // own edges, so the room left above the box is what lets the lid lift without being cut off.
            val u = width / 24f
            val ox = 0f
            val oy = height - 24f * u
            paint.strokeWidth = 1.8f * u
            fun x(v: Float) = ox + v * u
            fun y(v: Float) = oy + v * u

            body.rewind()
            body.moveTo(x(6.5f), y(9.5f))
            body.lineTo(x(7.4f), y(19.5f))
            body.quadTo(x(7.5f), y(20.5f), x(8.5f), y(20.5f))
            body.lineTo(x(15.5f), y(20.5f))
            body.quadTo(x(16.5f), y(20.5f), x(16.6f), y(19.5f))
            body.lineTo(x(17.5f), y(9.5f))
            body.moveTo(x(10f), y(12.5f))
            body.lineTo(x(10f), y(17f))
            body.moveTo(x(14f), y(12.5f))
            body.lineTo(x(14f), y(17f))
            canvas.drawPath(body, paint)

            // The lid and its handle turn about the left end and rise a little
            lid.rewind()
            lid.moveTo(x(4.5f), y(7f))
            lid.lineTo(x(19.5f), y(7f))
            lid.moveTo(x(9.5f), y(7f))
            lid.lineTo(x(9.5f), y(4.8f))
            lid.lineTo(x(14.5f), y(4.8f))
            lid.lineTo(x(14.5f), y(7f))
            canvas.save()
            canvas.rotate(-22f * lift, x(4.5f), y(7f))
            canvas.translate(0f, -1.4f * u * lift)
            canvas.drawPath(lid, paint)
            canvas.restore()
        }
    }

    private companion object {
        /** How far, as a part of the row's width, it must be pulled before letting go removes it. */
        const val DISMISS_AT = 0.38f
    }
}