package com.ahnafatef10.streamsniffer.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/** A scroll view that is never taller than the screen area. */
private open class CappedScroll(context: Context) : ScrollView(context) {
    /** True while it is on its way out: it then swallows every touch, so nothing behind it can be tapped twice. */
    var closing = false

    override fun onMeasure(width: Int, height: Int) {
        val max = (View.MeasureSpec.getSize(height) * 0.94f).toInt()
        super.onMeasure(width, View.MeasureSpec.makeMeasureSpec(max, View.MeasureSpec.AT_MOST))
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = closing || super.onInterceptTouchEvent(e)

    override fun onTouchEvent(e: MotionEvent): Boolean = closing || super.onTouchEvent(e)
}

/**
 * A bottom sheet you can drag down to close. Drag from anywhere on it (handle, title, empty
 * space) as long as the content is scrolled to the top. Let go past 30% of its height, or
 * flick it down, and it slides away; otherwise it springs back.
 */
private class DraggableScroll(
    context: Context,
    private val dim: View,          // the dark layer behind the sheet, fades while dragging
    private val dismiss: () -> Unit
) : CappedScroll(context) {

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingSpeed = 600f * context.resources.displayMetrics.density   // px per second

    private var downY = 0f
    private var origin = 0f
    private var dragging = false
    private var lastY = 0f
    private var lastTime = 0L
    private var speed = 0f              // px per second, positive = moving down

    init {
        overScrollMode = View.OVER_SCROLL_NEVER
    }

    private fun begin(e: MotionEvent) {
        downY = e.rawY
        lastY = e.rawY
        lastTime = e.eventTime
        speed = 0f
        dragging = false
    }

    private fun sample(e: MotionEvent) {
        val dt = e.eventTime - lastTime
        if (dt > 0) {
            val v = (e.rawY - lastY) / dt * 1000f
            speed = speed * 0.4f + v * 0.6f
        }
        lastY = e.rawY
        lastTime = e.eventTime
    }

    private fun canStartDrag(e: MotionEvent) = !dragging && scrollY == 0 && e.rawY - downY > slop

    private fun startDrag(e: MotionEvent) {
        dragging = true
        // If the sheet is still sliding in, the finger takes over from where it is
        animate().cancel()
        alpha = 1f
        origin = e.rawY - translationY
    }

    private fun fade() {
        val gone = (translationY / maxOf(height, 1)).coerceIn(0f, 1f)
        dim.background?.alpha = (255 * (1f - gone)).toInt()
    }

    /** Slides up from the bottom edge while the dark layer fades in. Call once the sheet has its size. */
    fun enter() {
        translationY = height.toFloat()
        fade()
        Motion.animate(this, 320L, Motion.OUT)
            .translationY(0f)
            .setUpdateListener { fade() }
            .start()
    }

    /** Slides down out of sight while the dark layer fades out, then calls [done]. */
    fun leave(done: () -> Unit) {
        closing = true
        animate().cancel()
        Motion.animate(this, Motion.BASE, Motion.IN)
            .translationY(height.toFloat())
            .setUpdateListener { fade() }
            .withEndAction { done() }
            .start()
    }

    private fun settle(close: Boolean) {
        dragging = false
        if (close) {
            animate().translationY(height.toFloat())
                .setDuration(160)
                .setInterpolator(Motion.IN)
                .setUpdateListener { fade() }
                .withEndAction { dismiss() }
                .start()
        } else {
            animate().translationY(0f)
                .setDuration(220)
                .setInterpolator(Motion.OUT)
                .setUpdateListener { fade() }
                .start()
        }
    }

    // Touches that start on a button or row come through here first
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (closing) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(e)
            MotionEvent.ACTION_MOVE -> {
                sample(e)
                if (canStartDrag(e)) {
                    startDrag(e)
                    return true
                }
            }
        }
        return super.onInterceptTouchEvent(e)
    }

    // Touches on empty space (handle, padding) come straight here
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (closing) return true
        if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            sample(e)
            if (canStartDrag(e)) startDrag(e)
        }
        if (!dragging) return super.onTouchEvent(e)

        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                translationY = maxOf(0f, e.rawY - origin)
                fade()
            }
            MotionEvent.ACTION_UP -> {
                val v = if (e.eventTime - lastTime > 80) 0f else speed   // finger rested before letting go
                val far = translationY > height * 0.3f
                val flicked = v > flingSpeed && translationY > 0f
                settle(far || flicked)
            }
            MotionEvent.ACTION_CANCEL -> settle(false)
        }
        return true
    }
}

/**
 * The one layer on top of the screen used for sheets, dialogs and the menu.
 *
 * Everything that opens animates in and out:
 *  - a sheet slides up from the bottom edge, the dark layer fading with it
 *  - a dialog fades in while growing and rising a little (after a menu: once the menu has gone)
 *  - the menu pops out of the three-dot button
 * A sheet or dialog that is replaced by another one (for example "Checking video..." by the quality list) does
 * not slide out and in again: the new one fades in over the old one.
 */
class Overlay(private val kit: () -> Kit, val layer: FrameLayout) {

    companion object {
        /** Marks the layer, so a sheet can find it (see Motion.animateChangeAround). */
        const val TAG = "overlay-layer"

        /** How long a menu takes to leave when a dialog opens from it; the dialog starts just before it is gone. */
        private const val MENU_HANDOVER = 110L
    }

    private enum class Kind { SHEET, DIALOG, MENU }

    private var onClose: (() -> Unit)? = null
    private var shown: View? = null
    private var shownKind: Kind? = null
    /** A view that is on its way out (or waiting to be covered by its replacement). */
    private var leaving: View? = null
    private var dimAnimator: ValueAnimator? = null

    val open: Boolean get() = shown != null

    /** The sheet, dialog or menu that is showing now, or null. */
    val current: View? get() = shown

    init {
        layer.tag = TAG
        layer.visibility = View.GONE
    }

    /**
     * Closes whatever is showing (tapping outside, the cross button or Back). It animates out, unless
     * [animated] is false (the sheet has already slid away by itself after a drag).
     */
    fun close(animated: Boolean = true) {
        val view = shown
        val kind = shownKind
        val callback = onClose
        onClose = null
        shown = null
        shownKind = null
        if (view != null && kind != null) {
            // From now on a tap beside it goes to the page again
            layer.setOnClickListener(null)
            layer.isClickable = false
            if (animated) leave(view, kind) else discard(view)
        }
        callback?.invoke()
    }

    /** Takes a view away at once. */
    private fun discard(view: View) {
        finishLeaving()
        leaving = view
        finishLeaving()
    }

    /** Ends the exit that is going on, now. Hides the layer when nothing is left on it. */
    private fun finishLeaving() {
        val view = leaving
        if (view != null) {
            leaving = null
            view.animate().cancel()
            layer.removeView(view)
        }
        if (shown == null && layer.childCount == 0) {
            dimAnimator?.cancel()
            dimAnimator = null
            layer.visibility = View.GONE
            layer.background = null
        }
    }

    /** Animates a view out and removes it at the end. */
    private fun leave(view: View, kind: Kind, quick: Boolean = false) {
        finishLeaving()
        leaving = view
        (view as? CappedScroll)?.closing = true
        val done: () -> Unit = { if (leaving === view) finishLeaving() }
        when (kind) {
            Kind.SHEET -> (view as DraggableScroll).leave(done)
            Kind.DIALOG -> {
                val ms = Motion.FAST + 40L
                fadeAway(view, done, scale = 0.96f, drop = kit().dp(6).toFloat(), ms = ms)
                fadeDim(255, 0, ms)
            }
            // Followed by a dialog: gone quickly, so the two never share the screen
            Kind.MENU -> if (quick) fadeAway(view, done, scale = 0.97f, ms = MENU_HANDOVER) else fadeAway(view, done)
        }
    }

    private fun fadeAway(
        view: View,
        done: () -> Unit,
        scale: Float = 0.94f,
        drop: Float = 0f,
        ms: Long = Motion.FAST + 30L
    ) {
        view.animate().cancel()
        Motion.animate(view, ms, Motion.IN)
            .alpha(0f).scaleX(scale).scaleY(scale).translationY(drop)
            .withEndAction { done() }
            .start()
    }

    /**
     * Fades the dark layer behind a dialog from [from] to [to] (both 0..255, where 255 is the full dark layer).
     * The drawable's own alpha is not read back: a colour drawable reports its colour's alpha, not the level set.
     */
    private fun fadeDim(from: Int, to: Int, ms: Long, delay: Long = 0L) {
        val drawable = layer.background ?: return
        dimAnimator?.cancel()
        dimAnimator = ValueAnimator.ofInt(from, to).apply {
            duration = ms
            startDelay = delay
            interpolator = if (to == 0) Motion.IN else Motion.OUT
            addUpdateListener { drawable.alpha = it.animatedValue as Int }
            start()
        }
    }

    /** Runs [block] just before the view's first frame, when its size is known but nothing has been drawn. */
    private fun beforeFirstFrame(view: View, block: () -> Unit) {
        view.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnPreDrawListener(this)
                block()
                return true
            }
        })
    }

    /**
     * Gives the view an explicit rounded outline. This drives both the clipping and the
     * elevation shadow, so neither depends on what the background drawable reports.
     *
     * insetPx pulls the outline in from the edges (use the stroke width). The rows are
     * then clipped slightly inside the card, so they never paint over the card's own
     * antialiased edge or its border line.
     *
     * topOnly = true rounds only the top corners (bottom sheet).
     */
    private fun roundOutline(view: View, radiusPx: Float, insetPx: Int, topOnly: Boolean) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                // Pushing the bottom edge off-screen hides the bottom radius
                val extra = if (topOnly) radiusPx.toInt() else 0
                outline.setRoundRect(
                    insetPx,
                    insetPx,
                    v.width - insetPx,
                    v.height - insetPx + extra,
                    (radiusPx - insetPx).coerceAtLeast(0f)
                )
            }
        }
        view.clipToOutline = true
    }

    private fun show(
        view: View,
        params: FrameLayout.LayoutParams,
        kind: Kind,
        dim: Boolean,
        radiusPx: Float,
        insetPx: Int,
        topOnly: Boolean,
        closed: (() -> Unit)?
    ) {
        finishLeaving()
        val old = shown
        val oldKind = shownKind
        val callback = onClose
        onClose = null
        shown = null
        shownKind = null

        // What was open before: a menu swapped for a new menu changes in place, a menu that is followed by
        // something else shrinks away, and a sheet or dialog stays underneath until the new one has faded in.
        var swap = false
        var cover = false
        var afterMenu = false
        if (old != null && oldKind != null) {
            when {
                oldKind == Kind.MENU && kind == Kind.MENU -> {
                    discard(old)
                    swap = true
                }
                oldKind == Kind.MENU -> {
                    afterMenu = kind == Kind.DIALOG
                    leave(old, oldKind, quick = afterMenu)
                }
                else -> {
                    leaving = old
                    (old as? CappedScroll)?.closing = true
                    // Stop a drag-close that is still running, or it would close the new sheet when it ends
                    old.animate().cancel()
                    layer.background?.alpha = 255
                    cover = true
                }
            }
        }
        callback?.invoke()

        onClose = closed
        layer.setOnClickListener { close() }
        view.isClickable = true
        // Rows inside are square; the outline clip keeps them inside the rounded card
        roundOutline(view, radiusPx, insetPx, topOnly)
        if (!cover) {
            dimAnimator?.cancel()
            layer.setBackgroundColor(if (dim) 0x77000000 else 0)
        }
        layer.addView(view, params)
        layer.visibility = View.VISIBLE
        shown = view
        shownKind = kind

        if (swap) return
        // A dialog's dark layer fades in (a sheet's follows the sheet, see DraggableScroll)
        if (!cover && dim && kind == Kind.DIALOG) {
            layer.background?.alpha = 0
            fadeDim(0, 255, Motion.SLOW, if (afterMenu) MENU_HANDOVER - 20L else 0L)
        }
        // After a menu, the dialog waits until the menu has almost gone, so the two do not overlap
        val wait = if (afterMenu) MENU_HANDOVER - 20L else 0L
        beforeFirstFrame(view) { enter(view, kind, cover, wait) }
    }

    private fun enter(view: View, kind: Kind, cover: Boolean, wait: Long = 0L) {
        if (cover) {
            view.alpha = 0f
            Motion.animate(view, Motion.BASE, Motion.OUT).alpha(1f).start()
            // The old one fades out underneath, so a taller old sheet does not vanish with a jump
            val old = leaving ?: return
            Motion.animate(old, Motion.BASE, Motion.IN).alpha(0f)
                .withEndAction { if (leaving === old) finishLeaving() }
                .start()
            return
        }
        when (kind) {
            Kind.SHEET -> (view as DraggableScroll).enter()
            Kind.DIALOG -> {
                // The whole card fades in while growing from 94% and rising a few dp
                view.pivotX = view.width / 2f
                view.pivotY = view.height / 2f
                view.alpha = 0f
                view.scaleX = 0.94f
                view.scaleY = 0.94f
                view.translationY = kit().dp(10).toFloat()
                Motion.animate(view, Motion.SLOW, Motion.OUT, wait)
                    .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).start()
            }
            Kind.MENU -> {
                // Grows out of the three-dot button, at the top right
                view.pivotX = view.width - kit().dp(18).toFloat()
                view.pivotY = 0f
                view.alpha = 0f
                view.scaleX = 0.86f
                view.scaleY = 0.86f
                Motion.animate(view, Motion.BASE, Motion.OUT).alpha(1f).scaleX(1f).scaleY(1f).start()
            }
        }
    }

    private fun scrolling(content: View) = CappedScroll(layer.context).apply { addView(content) }

    fun sheet(content: LinearLayout, closed: (() -> Unit)? = null) {
        val k = kit()
        val box = k.column().apply {
            addView(k.handleArea())
            addView(content)
            setPadding(0, 0, 0, k.dp(16))
        }
        // When a drag has already slid the sheet away, it is only taken off the screen
        val view = DraggableScroll(layer.context, layer) { close(false) }.apply {
            addView(box)
            background = k.topRounded(k.p.card, 22)
        }
        show(view, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM), Kind.SHEET, true, k.dp(22).toFloat(), 0, true, closed)
    }

    fun dialog(content: LinearLayout) {
        val k = kit()
        val view = scrolling(content).apply { background = k.shape(k.p.card, 24) }
        val params = FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)
        params.setMargins(k.dp(24), k.dp(24), k.dp(24), k.dp(24))
        show(view, params, Kind.DIALOG, true, k.dp(24).toFloat(), 0, false, null)
    }

    /** The card under the three-dot button. */
    fun menu(content: LinearLayout) {
        val k = kit()
        // A dark card has no visible shadow, only a dark smudge that reads as a second
        // rectangle. In dark mode the border does the job, so the shadow is skipped.
        val card = k.p.card
        val luma = (0.299 * Color.red(card) + 0.587 * Color.green(card) + 0.114 * Color.blue(card)) / 255.0
        val dark = luma < 0.5
        val view = scrolling(content).apply {
            background = k.shape(k.p.card, 16, k.p.line, 1)
            elevation = if (dark) 0f else k.dp(12).toFloat()
        }
        val params = FrameLayout.LayoutParams(k.dp(262), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        params.setMargins(0, k.dp(58), k.dp(10), k.dp(10))
        // inset = the 1dp border, so the rows stay inside it
        show(view, params, Kind.MENU, false, k.dp(16).toFloat(), k.dp(1), false, null)
    }
}