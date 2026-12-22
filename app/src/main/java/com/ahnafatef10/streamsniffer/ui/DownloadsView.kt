package com.ahnafatef10.streamsniffer.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ahnafatef10.streamsniffer.engine.Job
import com.ahnafatef10.streamsniffer.engine.Retry
import com.ahnafatef10.streamsniffer.engine.State

/** How far a row must be dragged (a share of its width) before letting go removes it. */
private const val SWIPE_FRACTION = 0.35f

/**
 * A row you can drag to the left or to the right. A red layer with a bin is uncovered underneath while you drag.
 * Let go past a third of the width (or flick it) and the row slides away and closes up; otherwise it springs back.
 */
@SuppressLint("ViewConstructor")
internal class SwipeRow(
    private val k: Kit,
    private val front: View,
    private val removed: () -> Unit
) : FrameLayout(k.c) {

    /** False for a download that is still running, and while rows are being selected. */
    var swipeable = true

    private val slop = ViewConfiguration.get(k.c).scaledTouchSlop
    private val flick = 900f * k.c.resources.displayMetrics.density

    private val label = k.row().apply {
        addView(k.icon(Icon.TRASH, 0xFFFFFFFF.toInt(), 20), k.wrap(right = 8))
        addView(k.text("Remove", 13, 0xFFFFFFFF.toInt(), 700))
    }
    private val back = FrameLayout(k.c).apply {
        setBackgroundColor(k.p.red)
        visibility = View.INVISIBLE
        addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            setMargins(k.dp(22), 0, k.dp(22), 0)
        })
    }

    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var leaving = false
    private var armed = false
    private var side = 0
    private var velocity: VelocityTracker? = null

    init {
        addView(back, FrameLayout.LayoutParams(-1, -1))
        addView(front, FrameLayout.LayoutParams(-1, -2))
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        // A row that is already on its way out takes every touch, so nothing behind it can be tapped
        if (leaving) return true
        if (!swipeable) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                dragging = false
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (!dragging && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    dragging = true
                    // Start counting where the slop ends, so the row does not jump under the finger
                    downX += if (dx > 0) slop else -slop
                    // The list must not scroll while the row is being dragged sideways
                    parent?.requestDisallowInterceptTouchEvent(true)
                    back.visibility = View.VISIBLE
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocity?.recycle()
                velocity = null
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (leaving) return true
        if (!dragging) return super.onTouchEvent(e)
        velocity?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> drag(e.rawX - downX)
            MotionEvent.ACTION_UP -> {
                velocity?.computeCurrentVelocity(1000)
                finish(velocity?.xVelocity ?: 0f)
            }
            MotionEvent.ACTION_CANCEL -> springBack()
        }
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            dragging = false
            velocity?.recycle()
            velocity = null
        }
        return true
    }

    private fun drag(dx: Float) {
        val x = dx.coerceIn(-width.toFloat(), width.toFloat())
        front.translationX = x
        // The bin sits on the side that is being uncovered
        val now = if (x >= 0f) 1 else -1
        if (now != side) {
            side = now
            val params = label.layoutParams as FrameLayout.LayoutParams
            params.gravity = (if (now > 0) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
            label.layoutParams = params
        }
        // Past the point of no return the bin swells a little and the phone ticks once
        val past = Math.abs(x) > width * SWIPE_FRACTION
        if (past != armed) {
            armed = past
            val scale = if (past) 1.12f else 1f
            Motion.animate(label, Motion.FAST, Motion.OUT).scaleX(scale).scaleY(scale).start()
            if (past) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun finish(speed: Float) {
        val x = front.translationX
        val far = Math.abs(x) > width * SWIPE_FRACTION
        val flicked = Math.abs(speed) > flick && Math.abs(x) > k.dp(24) && (speed > 0) == (x > 0)
        if (far || flicked) slideOut(if (x > 0) 1 else -1) else springBack()
    }

    private fun slideOut(direction: Int) {
        leaving = true
        Motion.animate(front, Motion.BASE, Motion.IN)
            .translationX(direction * width.toFloat())
            .withEndAction { Motion.shrink(this) { removed() } }
            .start()
    }

    private fun springBack() {
        armed = false
        Motion.animate(label, Motion.FAST, Motion.OUT).scaleX(1f).scaleY(1f).start()
        Motion.animate(front, Motion.BASE, Motion.OUT)
            .translationX(0f)
            .withEndAction { back.visibility = View.INVISIBLE }
            .start()
    }

    override fun onDetachedFromWindow() {
        velocity?.recycle()
        velocity = null
        super.onDetachedFromWindow()
    }
}

/**
 * The Downloads screen: In progress, then Finished, then Failed.
 *
 *  - Long press a finished, failed or cancelled row to start selecting; tap more rows to add or remove them.
 *    The last row you un-select ends selecting.
 *  - Drag a finished, failed or cancelled row sideways to take it off the list (the file stays).
 *  - A download that is still running can only be cancelled with its own button.
 */
class DownloadsView(
    private val k: Kit,
    private val action: (Job) -> Unit,
    private val tap: (Job) -> Unit,
    /** A row was swiped away: take it off the list. */
    private val swiped: (Job) -> Unit,
    /** The selection changed: the title and the 3-dot menu follow it. */
    private val selectionChanged: () -> Unit
) {
    private class Row(
        val bar: BarView?,
        val status: TextView,
        val swipe: SwipeRow,
        val fill: GradientDrawable,
        val scrim: View,
        val check: View,
        val action: View,
        val canSelect: Boolean
    ) {
        /** The colour behind the row right now (it glides between normal and selected). */
        var tint: Int = 0
        var glide: ValueAnimator? = null
    }

    private val list = k.column().apply { setPadding(0, k.dp(2), 0, k.dp(16)) }
    val view: View = ScrollView(k.c).apply { addView(list) }
    private val rows = HashMap<String, Row>()
    private var signature: String? = null

    /** The ids of every row that can be selected (everything that is not running or waiting). */
    private var eligible: List<String> = emptyList()
    private val selected = LinkedHashSet<String>()

    val selecting: Boolean get() = selected.isNotEmpty()
    val selectedCount: Int get() = selected.size
    val selectableCount: Int get() = eligible.size
    fun selectedIds(): List<String> = selected.toList()

    /** Rows are only rebuilt when the list changes, so buttons stay tappable during progress. */
    fun update(jobs: List<Job>) {
        val next = jobs.joinToString { "${it.id}:${it.state}:${it.title}" }
        if (next == signature) {
            jobs.forEach { job ->
                rows[job.id]?.let {
                    it.bar?.percent = job.percent
                    show(it.status, job)
                }
            }
            return
        }
        signature = next
        eligible = jobs.filter { !it.active }.map { it.id }
        // A download that is gone (or running again) can no longer stay selected
        val before = selected.size
        selected.retainAll(eligible.toSet())
        list.removeAllViews()
        rows.clear()
        val active = jobs.filter { it.active }.sortedBy { if (it.state == State.RUNNING) 0 else 1 }
        // Failed downloads get their own section at the end of the list (newest first)
        val failed = jobs.filter { it.state == State.FAILED }.reversed()
        val finished = jobs.filter { !it.active && it.state != State.FAILED }.reversed()
        if (active.isNotEmpty()) {
            list.addView(k.section("IN PROGRESS"))
            active.forEach { add(it) }
        }
        if (finished.isNotEmpty()) {
            list.addView(k.section("FINISHED"))
            finished.forEach { add(it) }
        }
        if (failed.isNotEmpty()) {
            list.addView(k.section("FAILED"))
            failed.forEach { add(it) }
        }
        if (jobs.isEmpty()) {
            val empty = k.text("No downloads yet", 14, k.p.muted).apply {
                gravity = Gravity.CENTER
                setPadding(k.dp(16), k.dp(60), k.dp(16), k.dp(16))
            }
            list.addView(empty, k.lp())
            Motion.rise(empty, 10f)
        }
        if (selected.size != before) selectionChanged()
    }

    // ---------- selecting ----------

    /** Selects every row that can be selected. */
    fun selectAll() {
        val before = selecting
        eligible.forEach { id -> if (selected.add(id)) rows[id]?.let { paint(it, true, true) } }
        if (selecting != before) applyMode(true)
        selectionChanged()
    }

    /** Ends selecting. Returns false when nothing was selected (so Back can leave the screen instead). */
    fun exitSelection(): Boolean {
        if (!selecting) return false
        selected.toList().forEach { id -> rows[id]?.let { paint(it, false, true) } }
        selected.clear()
        applyMode(true)
        selectionChanged()
        return true
    }

    /**
     * The chosen rows close up and fade away one after the other, then [done] is called (take them off the list
     * there). Rows that stay (a file that could not be deleted) simply lose their tick.
     */
    fun dismiss(ids: List<String>, done: () -> Unit) {
        val leaving = ids.toSet()
        val had = selecting
        selected.clear()
        rows.forEach { (id, row) -> if (id !in leaving) paint(row, false, true) }
        applyMode(true)
        if (had) selectionChanged()
        val targets = ids.mapNotNull { rows[it]?.swipe }
        if (targets.isEmpty()) {
            done()
            return
        }
        var left = targets.size
        targets.forEachIndexed { i, row ->
            row.postDelayed({
                Motion.shrink(row) { if (--left == 0) done() }
            }, minOf(i, 8) * 30L)
        }
    }

    private fun toggle(id: String) {
        val before = selecting
        if (!selected.add(id)) selected.remove(id)
        rows[id]?.let { paint(it, id in selected, true) }
        if (selecting != before) applyMode(true)
        selectionChanged()
    }

    /** While selecting, a row's own button and swiping are switched off, so a tap or a drag can't do the wrong thing. */
    private fun applyMode(animate: Boolean) {
        val on = selecting
        rows.values.forEach { row ->
            if (!row.canSelect) return@forEach
            row.swipe.swipeable = !on
            Motion.enable(row.action, !on, animate)
        }
    }

    /** Draws a row as selected or not: the tint glides, the blue cover fades in and the tick pops. */
    private fun paint(row: Row, on: Boolean, animate: Boolean) {
        val to = if (on) k.p.selected else k.p.bg
        row.glide?.cancel()
        if (animate) {
            row.glide = ValueAnimator.ofObject(ArgbEvaluator(), row.tint, to).apply {
                duration = Motion.BASE
                interpolator = Motion.OUT
                addUpdateListener {
                    row.tint = it.animatedValue as Int
                    row.fill.setColor(row.tint)
                }
                start()
            }
        } else {
            row.tint = to
            row.fill.setColor(to)
        }
        if (on) {
            if (animate) {
                Motion.fade(row.scrim, true)
                Motion.pop(row.check)
            } else {
                row.scrim.visibility = View.VISIBLE
                row.scrim.alpha = 1f
            }
        } else {
            if (animate) Motion.fade(row.scrim, false) else row.scrim.visibility = View.GONE
        }
    }

    private fun pressed(job: Job) {
        if (selecting) {
            if (!job.active) toggle(job.id)
        } else {
            tap(job)
        }
    }

    /** Returns true when the long press was used (the phone then also gives its small buzz). */
    private fun held(job: Job): Boolean {
        if (job.active) return false
        toggle(job.id)
        return true
    }

    // ---------- rows ----------

    /**
     * The second line of a row. A download that is trying again by itself says "Retrying · attempt X" (or "X of N"),
     * worked out from the current Settings, so a change there shows at once. Everything else shows its own status.
     */
    private fun statusOf(job: Job): String {
        if (!job.active) return job.status
        if (job.attempt <= 0) return job.retryNote.ifEmpty { job.status }
        val label = Retry.label(k.c, job.attempt)
        return if (job.retryNote.isEmpty()) label else "$label · ${job.retryNote}"
    }

    /** Blue while it tries again, amber when it failed, grey otherwise. */
    private fun colorOf(job: Job): Int = when {
        job.active && (job.attempt > 0 || job.retryNote.isNotEmpty()) -> k.p.retryAccent
        job.state == State.FAILED -> k.p.warn
        else -> k.p.muted
    }

    private fun show(view: TextView, job: Job) {
        view.text = statusOf(job)
        view.setTextColor(colorOf(job))
    }

    private fun add(job: Job) {
        val canSelect = !job.active
        val row = k.row().apply { setPadding(k.dp(16), k.dp(9), k.dp(12), k.dp(9)) }

        // The picture, with a blue cover and a white tick that appear when the row is selected
        val thumb = ThumbView(k.c, k.p)
        Images.into(thumb, job.thumb, job.page)
        val scrim = FrameLayout(k.c).apply {
            background = k.shape((k.p.accent and 0x00FFFFFF) or 0xB3000000.toInt(), 9)
            visibility = View.GONE
        }
        val check = k.icon(Icon.CHECK, k.p.accent, 18).apply {
            scaleType = ImageView.ScaleType.CENTER
            background = k.shape(k.p.onAccent, 14)
        }
        scrim.addView(check, FrameLayout.LayoutParams(k.dp(28), k.dp(28), Gravity.CENTER))
        val box = FrameLayout(k.c).apply {
            addView(thumb, FrameLayout.LayoutParams(-1, -1))
            addView(scrim, FrameLayout.LayoutParams(-1, -1))
        }
        row.addView(box, k.lp(k.dp(58), k.dp(56), right = 10))

        val bar = if (job.active) BarView(k.c, k.p).apply { percent = job.percent } else null
        val status = k.oneLine(k.text(statusOf(job), 12, colorOf(job)), 2)
        row.addView(k.column().apply {
            addView(k.oneLine(k.text(job.title, 14.5, k.p.text, 700)))
            if (bar != null) addView(bar, LinearLayout.LayoutParams(-1, k.dp(7)).apply { topMargin = k.dp(8) })
            addView(status, k.lp(top = 4))
        }, k.grow(right = 6))
        val label = when (job.state) {
            State.RUNNING -> "Cancel"
            State.QUEUED -> "Remove"
            State.SAVED -> "Open"
            State.FAILED, State.CANCELLED -> "Retry"
        }
        val link = k.link(label) { action(job) }
        row.addView(link, k.wrap())

        val fill = k.shape(k.p.bg, 0)
        row.background = k.pressable(fill)
        row.setOnClickListener { pressed(job) }
        row.setOnLongClickListener { held(job) }

        val swipe = SwipeRow(k, row) { swiped(job) }
        swipe.swipeable = canSelect && !selecting
        list.addView(swipe)

        val built = Row(bar, status, swipe, fill, scrim, check, link, canSelect)
        built.tint = k.p.bg
        rows[job.id] = built
        // A rebuild (for example when another download finishes) keeps what was selected
        if (job.id in selected) paint(built, true, false)
        if (selecting && canSelect) Motion.enable(link, false, false)
    }
}