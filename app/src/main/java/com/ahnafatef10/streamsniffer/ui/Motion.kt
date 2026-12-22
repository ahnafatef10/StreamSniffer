package com.ahnafatef10.streamsniffer.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.Transition
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewPropertyAnimator
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator

/** Runs [block] when the animation is over (also when it was cancelled). */
fun Animator.onEnd(block: () -> Unit): Animator {
    addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
            block()
        }
    })
    return this
}

/**
 * One place for every timing and curve in the app, so all motion feels like it belongs together.
 *
 *  - things that arrive slow down at the end (OUT)
 *  - things that leave speed up (IN)
 *  - things that only change place or size use BOTH
 *
 * Android's own "animator duration scale" setting (and Remove animations) is honoured by everything here.
 */
object Motion {
    /** The one knob for the app's speed: bigger is slower. 1.0 gives the old, quicker timings. */
    private const val SLOWNESS = 1.4f

    const val FAST = (120 * SLOWNESS).toLong()
    const val BASE = (220 * SLOWNESS).toLong()
    const val SLOW = (300 * SLOWNESS).toLong()

    private const val PRESS_DOWN = (90 * SLOWNESS).toLong()
    private const val PRESS_UP = (180 * SLOWNESS).toLong()

    /** Sets off softly and comes to rest gently. For anything that appears or moves into place. */
    val OUT: Interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)

    /** Starts gently and speeds up. For anything that leaves. */
    val IN: Interpolator = PathInterpolator(0.4f, 0f, 1f, 1f)

    /** Eases at both ends. For things that stay on screen but change size or place. */
    val BOTH: Interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    private val POP: Interpolator = OvershootInterpolator(2.2f)

    /** Comes back with a tiny overshoot, like a spring. For a row the finger let go of before it was far enough. */
    val SETTLE: Interpolator = OvershootInterpolator(0.9f)

    /**
     * Starts a property animation with every setting given, so nothing left over from an earlier animation of the
     * same view (a start delay, a listener) can leak into this one.
     */
    fun animate(view: View, ms: Long = BASE, curve: Interpolator = OUT, delay: Long = 0L): ViewPropertyAnimator =
        view.animate()
            .setStartDelay(delay)
            .setDuration(ms)
            .setInterpolator(curve)
            .setUpdateListener(null)
            .setListener(null)

    // ---------- touch feedback ----------

    /**
     * The view shrinks a little while a finger is on it and springs back on release. It never takes the touch,
     * so clicks, long presses, ripples and scrolling all work as before.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun press(view: View, scale: Float = 0.96f) {
        var down = false
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down = true
                    animate(v, PRESS_DOWN, OUT).scaleX(scale).scaleY(scale).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    // The finger slid off the view: the tap is gone, so let go of it
                    if (down && (e.x < 0f || e.y < 0f || e.x > v.width || e.y > v.height)) {
                        down = false
                        animate(v, PRESS_UP, OUT).scaleX(1f).scaleY(1f).start()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (down) {
                        down = false
                        animate(v, PRESS_UP, OUT).scaleX(1f).scaleY(1f).start()
                    }
                }
            }
            false
        }
    }

    /** The trash can's lid lifts and drops once, so a tap on it feels like something happened. */
    fun flick(icon: IconDrawable) {
        val up = ValueAnimator.ofFloat(icon.lift, 1f).apply {
            duration = FAST
            interpolator = OUT
            addUpdateListener { icon.lift = it.animatedValue as Float }
        }
        val down = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = BASE
            startDelay = 60L
            interpolator = BOTH
            addUpdateListener { icon.lift = it.animatedValue as Float }
        }
        AnimatorSet().apply {
            playSequentially(up, down)
            start()
        }
    }

    /** A button with nothing to do is dimmed and switched off; it fades back when there is something to do. */
    fun enable(view: View, on: Boolean, smooth: Boolean = true) {
        view.isEnabled = on
        val target = if (on) 1f else 0.38f
        view.animate().cancel()
        if (smooth && view.isAttachedToWindow) animate(view, BASE, OUT).alpha(target).start() else view.alpha = target
    }

    // ---------- single views ----------

    /** Fades a view in while it rises a few dp into place. */
    fun rise(view: View, dp: Float = 12f, delay: Long = 0L, ms: Long = SLOW) {
        view.animate().cancel()
        view.alpha = 0f
        view.translationY = dp * view.resources.displayMetrics.density
        animate(view, ms, OUT, delay).alpha(1f).translationY(0f).start()
    }

    /** A small bounce, for a badge or a counter that just changed. */
    fun pop(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.scaleX = 0.5f
        view.scaleY = 0.5f
        animate(view, SLOW, POP).scaleX(1f).scaleY(1f).start()
    }

    /**
     * Shows or hides a view with a short fade. Does nothing when it is already in that state. A view that is not on
     * screen right now (or sits inside something hidden) just switches, without animation.
     */
    fun fade(view: View, visible: Boolean) {
        val onScreen = view.isAttachedToWindow && (view.parent as? View)?.isShown == true
        if (visible) {
            if (view.visibility == View.VISIBLE && view.alpha >= 1f) return
            view.animate().cancel()
            if (!onScreen) {
                view.alpha = 1f
                view.visibility = View.VISIBLE
                return
            }
            if (view.visibility != View.VISIBLE) {
                view.alpha = 0f
                view.visibility = View.VISIBLE
            }
            animate(view, BASE, OUT).alpha(1f).start()
        } else {
            if (view.visibility != View.VISIBLE) return
            view.animate().cancel()
            if (!onScreen) {
                view.visibility = View.GONE
                view.alpha = 1f
                return
            }
            animate(view, FAST, IN).alpha(0f).withEndAction {
                view.visibility = View.GONE
                view.alpha = 1f
            }.start()
        }
    }

    // ---------- rows in a list ----------

    /**
     * A row that was just added to a vertical list opens up from nothing to its own height while it fades in.
     * [parentWidth] is the width of the list. Without a width (not laid out yet) the row simply stays as it is.
     */
    fun grow(view: View, parentWidth: Int, delay: Long = 0L) {
        val lp = view.layoutParams ?: return
        if (parentWidth <= 0) return
        view.measure(
            View.MeasureSpec.makeMeasureSpec(parentWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val target = view.measuredHeight
        if (target <= 0) return
        lp.height = 0
        view.layoutParams = lp
        view.alpha = 0f
        ValueAnimator.ofInt(0, target).apply {
            duration = SLOW
            startDelay = delay
            interpolator = OUT
            addUpdateListener {
                lp.height = it.animatedValue as Int
                view.layoutParams = lp
                view.alpha = it.animatedFraction
            }
            onEnd {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                view.layoutParams = lp
                view.alpha = 1f
            }
            start()
        }
    }

    /** A row that is leaving closes up while it fades, then [done] is called (remove the view there). */
    fun shrink(view: View, done: () -> Unit) {
        val lp = view.layoutParams
        if (lp == null || view.height <= 0 || !view.isAttachedToWindow) {
            done()
            return
        }
        ValueAnimator.ofInt(view.height, 0).apply {
            duration = BASE
            interpolator = BOTH
            addUpdateListener {
                lp.height = it.animatedValue as Int
                view.layoutParams = lp
                view.alpha = 1f - it.animatedFraction
            }
            onEnd { done() }
            start()
        }
    }

    // ---------- whole layouts ----------

    /** Views that appear or disappear fade, and views that move or change size glide to their new place. */
    fun change(): Transition = TransitionSet().apply {
        ordering = TransitionSet.ORDERING_TOGETHER
        addTransition(Fade())
        addTransition(ChangeBounds())
        duration = BASE
        interpolator = OUT
    }

    /**
     * Call this just before changing a layout (adding, removing or resizing views inside [root]); the change
     * then plays as an animation instead of jumping.
     */
    fun animateChange(root: ViewGroup) {
        if (root.isAttachedToWindow && root.isLaidOut) TransitionManager.beginDelayedTransition(root, change())
    }

    /**
     * The same for a view inside a sheet: the whole overlay layer is animated, because the sheet itself grows or
     * shrinks when its content changes.
     */
    fun animateChangeAround(view: View) {
        var up = view.parent
        var layer: ViewGroup? = null
        while (up is ViewGroup) {
            if (up.tag == Overlay.TAG) {
                layer = up
                break
            }
            up = up.parent
        }
        animateChange(layer ?: (view.parent as? ViewGroup) ?: return)
    }
}