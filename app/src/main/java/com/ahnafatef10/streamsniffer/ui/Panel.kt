package com.ahnafatef10.streamsniffer.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ahnafatef10.streamsniffer.core.Fmt
import com.ahnafatef10.streamsniffer.core.Found
import com.ahnafatef10.streamsniffer.core.LinkKind
import com.ahnafatef10.streamsniffer.core.Links
import com.ahnafatef10.streamsniffer.core.Relevance
import com.ahnafatef10.streamsniffer.core.VideoList

enum class PanelState { HIDDEN, LOW, HIGH }

/** One row of the video list. */
class PanelItem(val found: Found, val title: String, val image: String?)

/**
 * The bottom panel over the browser. Drag it by its handle or header:
 * hidden (handle only), low (count and button) or high (the list).
 *
 * The list shows what the person most likely came for. Probable ads and previews (see [Relevance]) wait behind
 * a "Show" row instead of being thrown away. A row can be swiped away to either side; "Undo" in the header
 * brings back the last ones for a few seconds. Swiped rows stay away until the list is emptied (Clear, new page).
 */
@SuppressLint("ViewConstructor")
class VideoPanel(
    private val k: Kit,
    initial: PanelState,
    private val downloadPage: () -> Unit,
    private val downloadItem: (PanelItem) -> Unit,
    private val clear: () -> Unit,
    /** Called when the panel settles, with the height it covers at rest. */
    private val settled: (PanelState, Int) -> Unit
) : LinearLayout(k.c) {

    var state = initial
        private set

    private val lowTitle = k.text("", 14.5, k.p.text, 700)
    private val lowSub = k.text("", 12, k.p.muted)
    private val lowRow = k.row()
    private val highBox = k.column()
    private val list = k.column()
    private val highHeader = k.row()
    private val scroll = ScrollView(k.c)
    private var signature = ""
    private val clearLink: TextView = k.link("Clear") { clearAnimated() }
    private val undoLink: TextView = k.link("Undo") { undo() }
    private var clearing = false
    private var rowsAnim: ValueAnimator? = null
    private var heightAnim: ValueAnimator? = null

    // A list update that came while a finger or a leaving row was busy with the list: it is applied once they are done
    private var touching = false
    private var dirty = false
    private var dirtySince = 0L
    private val flushLater = Runnable { flush() }
    private val clearGuard = Runnable { if (clearing) finishClear() }

    /** The list as the host last gave it, before anything is hidden or swiped away. */
    private var lastItems: List<PanelItem> = emptyList()

    /** Rows swiped away, by [VideoList.keyOf]. */
    private val dismissed = HashSet<String>()

    /** The same keys, newest last, for as long as "Undo" is on offer. */
    private val undoStack = ArrayList<String>()
    private val hideUndo = Runnable { forgetUndo() }
    private var showFolded = false
    private var foldRow: View? = null
    private var foldLabel: TextView? = null
    private var foldAction: TextView? = null

    private val slop = ViewConfiguration.get(k.c).scaledTouchSlop
    private var downY = 0f
    private var downHeight = 0
    private var dragging = false
    private var canDrag = false
    private var velocity: VelocityTracker? = null

    private val hiddenHeight = k.dp(28)

    init {
        orientation = VERTICAL
        background = k.topRounded(k.p.card, 22)
        elevation = k.dp(14).toFloat()
        isClickable = true

        val handleBox = LinearLayout(k.c).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(0, k.dp(9), 0, k.dp(6))
            addView(k.handle(), LayoutParams(k.dp(42), k.dp(5)))
            contentDescription = "Video panel handle"
        }
        addView(handleBox, LayoutParams(-1, hiddenHeight))

        lowRow.setPadding(k.dp(16), k.dp(4), k.dp(16), k.dp(16))
        lowRow.addView(k.column().apply {
            addView(lowTitle)
            addView(lowSub, k.lp(top = 3))
        }, k.grow(right = 10))
        lowRow.addView(k.button("Download video", true, downloadPage), k.wrap())
        addView(lowRow, k.lp())

        highHeader.setPadding(k.dp(16), 0, k.dp(12), k.dp(4))
        highHeader.addView(k.titled("Videos on this page", "Drag down to hide"), k.grow())
        undoLink.visibility = GONE
        highHeader.addView(undoLink, k.wrap())
        highHeader.addView(clearLink, k.wrap())
        highBox.addView(highHeader, k.lp())
        scroll.addView(list)
        highBox.addView(scroll, LayoutParams(-1, 0, 1f))
        highBox.addView(k.button("Download video", true, downloadPage), k.lp(left = 16, top = 8, right = 16, bottom = 16))
        addView(highBox, LayoutParams(-1, 0, 1f))
        update(emptyList())
    }

    // ---------- what the list shows ----------

    /** The rows in the order they are listed, and the ones kept behind the "Show" row. */
    private class Arranged(val shown: List<PanelItem>, val folded: List<PanelItem>) {
        val total: Int get() = shown.size + folded.size
    }

    /** What closing one row changes, worked out the moment the row is let go. */
    private class Plan(val key: String, val before: Arranged, val after: Arranged)

    private fun keyOf(item: PanelItem): String = VideoList.keyOf(item.found.url, item.found.kind)

    private fun keys(items: List<PanelItem>): List<String> = items.map { keyOf(it) }

    private fun arrange(items: List<PanelItem>): Arranged {
        val left = items.filter { keyOf(it) !in dismissed }
        val split = Relevance.split(left.map { it.found })
        val byFound = left.associateBy { it.found }
        return Arranged(split.shown.mapNotNull { byFound[it] }, split.folded.mapNotNull { byFound[it] })
    }

    /** What a row shows: while this stays the same, the row is kept. */
    private fun line(i: PanelItem) =
        "${i.found.url}|${i.title}|${i.image}|${i.found.duration}|${i.found.width}x${i.found.height}"

    private fun signatureOf(a: Arranged): String {
        return a.shown.joinToString("\n") { line(it) } + "\n--\n" + a.folded.joinToString("\n") { line(it) } + "\n" + showFolded
    }

    private fun countText(n: Int) = when (n) {
        0 -> "No videos found yet"
        1 -> "1 video found"
        else -> "$n videos found"
    }

    fun update(items: List<PanelItem>) {
        // Leave the rows alone while they are sliding away
        if (clearing) return
        lastItems = items
        // An empty list means Clear or a new page: what was swiped away belonged to the old list
        if (items.isEmpty()) forgetDismissals()
        // Rebuilding the list pulls every row out from under a finger and cuts off the rows that are leaving, so wait
        // until they are done. An empty list (a new page, or Clear) goes ahead at once.
        if (items.isNotEmpty() && busy()) {
            if (!dirty) dirtySince = SystemClock.uptimeMillis()
            dirty = true
            removeCallbacks(flushLater)
            postDelayed(flushLater, 150L)
            return
        }
        dirty = false
        removeCallbacks(flushLater)
        render()
    }

    /** A finger is on the panel, or a row is being dragged, flying off or springing back. */
    private fun busy(): Boolean {
        if (touching || rowsAnim != null) return true
        for (i in 0 until list.childCount) {
            if ((list.getChildAt(i) as? DismissibleRow)?.busy == true) return true
        }
        return false
    }

    private fun flush() {
        if (!dirty) return
        // After 3 s go ahead anyway, so a row that never reports being done cannot hold the list back for good
        if (busy() && SystemClock.uptimeMillis() - dirtySince < 3000L) {
            postDelayed(flushLater, 150L)
            return
        }
        dirty = false
        render()
    }

    private fun render() {
        val now = arrange(lastItems)
        lowTitle.text = countText(now.shown.size)
        lowSub.text = if (now.total == 0) "Play the video on the page" else "Drag up to see them"

        val next = signatureOf(now)
        if (next == signature && list.childCount > 0) return
        signature = next
        setClearEnabled(now.total > 0)
        sync(now)
    }

    /**
     * Brings the list up to date without rebuilding it. Rows that did not change stay as they are, new rows open up,
     * rows that moved behind "Show" turn to dust that flies there, and the panel glides to its new height.
     */
    private fun sync(now: Arranged) {
        finishRows()
        val live = state == PanelState.HIGH && !dragging && isShown && list.width > 0
        val old = (0 until list.childCount).map { list.getChildAt(it) }
        val oldRows = HashMap<String, View>()
        old.forEach { view -> (view.tag as? RowTag)?.let { if (!it.gone) oldRows[it.key] = view } }

        fun rowOf(item: PanelItem): View {
            val had = oldRows[keyOf(item)]
            return if (had != null && (had.tag as RowTag).line == line(item)) had else swipeCard(item)
        }

        val wanted = ArrayList<View>()
        if (now.total == 0) wanted.add(emptyNote())
        now.shown.forEach { wanted.add(rowOf(it)) }
        if (now.folded.isEmpty()) {
            foldRow = null
            foldLabel = null
            foldAction = null
        } else {
            wanted.add(foldRow ?: foldToggle(now.folded.size))
            foldLabel?.text = foldText(now.folded.size)
            foldAction?.text = if (showFolded) "Hide" else "Show"
            if (showFolded) now.folded.forEach { wanted.add(rowOf(it)) }
        }

        val foldedKeys = keys(now.folded).toSet()
        val leaving = if (!live || showFolded) emptyList()
        else old.filter { view -> (view.tag as? RowTag)?.let { !it.gone && it.key in foldedKeys } == true }

        old.filter { it !in wanted && it !in leaving }.forEach { list.removeView(it) }
        var at = 0
        wanted.forEach { view ->
            while (list.getChildAt(at)?.let { it in leaving } == true) at++
            if (list.getChildAt(at) !== view) {
                (view.parent as? ViewGroup)?.removeView(view)
                list.addView(view, at)
            }
            at++
        }

        if (!live) {
            if (state == PanelState.HIGH && !dragging) post { settle(state, false, false) }
            return
        }

        // Rows that are really new (not just redrawn)
        val entering = wanted.filter { view ->
            view !in old && (view === foldRow || (view.tag as? RowTag)?.let { it.key !in oldRows } == true)
        }
        // The dust gets a head start before the gap closes
        val wait = if (leaving.isEmpty()) 0L else 200L
        // This also measures the new rows at their full height
        setHeight(highHeight(leaving.sumOf { it.height }), true, Motion.SLOW, wait)
        if (entering.isEmpty() && leaving.isEmpty()) return

        val moving = entering.map { Triple(it, 0, it.measuredHeight) } + leaving.map { Triple(it, it.height, 0) }
        leaving.forEach { dissolve(it) }
        entering.forEach { row ->
            row.layoutParams = row.layoutParams.also { it.height = 0 }
            row.alpha = 0f
        }

        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = Motion.SLOW
        anim.startDelay = wait
        anim.interpolator = Motion.BOTH
        anim.addUpdateListener { a ->
            val f = a.animatedValue as Float
            moving.forEach { (row, from, to) ->
                row.layoutParams = row.layoutParams.also { it.height = (from + (to - from) * f).toInt() }
                row.alpha = if (from == 0) f else 1f - f
            }
        }
        anim.onEnd {
            rowsAnim = null
            leaving.forEach { list.removeView(it) }
            entering.forEach { row ->
                row.layoutParams = row.layoutParams.also { it.height = ViewGroup.LayoutParams.WRAP_CONTENT }
                row.alpha = 1f
            }
        }
        rowsAnim = anim
        anim.start()
    }

    /** Jumps a running row animation to its end. */
    private fun finishRows() {
        rowsAnim?.end()
    }

    /** The row turns to dust that flies into the "probably ads or previews" line. */
    private fun dissolve(row: View) {
        val face = (row.tag as? RowTag)?.face ?: return
        val box = Rect()
        val spot = RectF()
        val target = {
            val label = foldLabel
            if (label != null && label.isAttachedToWindow) {
                box.set(0, 0, label.width, label.height)
                offsetDescendantRectToMyCoords(label, box)
                spot.set(box)
                // The line can be below the visible part of the list: then aim at the bottom edge
                val limit = (highBox.top + scroll.bottom).toFloat()
                if (spot.centerY() > limit) spot.offset(0f, limit - spot.centerY())
            }
            spot
        }
        val made = Dust.play(this, face, highBox.top + scroll.top, highBox.top + scroll.bottom, target) {
            // The line lights up as the dust lands. Only its colour changes, so the text never moves.
            foldLabel?.let { label ->
                ValueAnimator.ofArgb(k.p.muted, k.p.accent, k.p.muted).apply {
                    duration = Motion.SLOW * 2
                    addUpdateListener { label.setTextColor(it.animatedValue as Int) }
                    start()
                }
            }
        }
        if (made) row.visibility = INVISIBLE
    }

    private fun emptyNote(): View =
        k.text("No videos found yet. Play the video on the page.", 13, k.p.muted).apply {
            setPadding(k.dp(16), k.dp(18), k.dp(16), k.dp(18))
        }

    // ---------- the "probably ads" row ----------

    private fun foldText(n: Int) =
        if (n == 1) "1 more · probably an ad or a preview" else "$n more · probably ads or previews"

    private fun foldToggle(count: Int): View {
        val label = k.text(foldText(count), 13, k.p.muted)
        val action = k.text(if (showFolded) "Hide" else "Show", 13, k.p.accent, 700)
        foldLabel = label
        foldAction = action
        val row = k.row().apply {
            setPadding(k.dp(16), k.dp(12), k.dp(16), k.dp(12))
            minimumHeight = k.dp(44)
            addView(label, k.grow(right = 10))
            addView(action, k.wrap())
            background = k.pressable(k.shape(k.p.card, 0))
            setOnClickListener { toggleFolded() }
        }
        foldRow = row
        return row
    }

    /** Shows or hides the doubtful rows below the "Show" row, without rebuilding the rows above it. */
    private fun toggleFolded() {
        finishRows()
        val toggle = foldRow ?: return
        showFolded = !showFolded
        foldAction?.text = if (showFolded) "Hide" else "Show"
        val now = arrange(lastItems)
        signature = signatureOf(now)
        if (showFolded) {
            val added = now.folded.map { swipeCard(it) }
            added.forEach { list.addView(it) }
            // They fade in one after another while the panel grows to fit them
            added.forEachIndexed { i, row -> Motion.rise(row, 8f, i * 40L) }
            if (state == PanelState.HIGH) settle(state, false, true)
        } else {
            val tail = (list.indexOfChild(toggle) + 1 until list.childCount).map { list.getChildAt(it) }
            // The panel shrinks while the rows fade, so nothing is left hanging in empty space
            if (state == PanelState.HIGH) setHeight(highHeight(tail.sumOf { it.height }), true, Motion.BASE)
            val drop = { tail.forEach { list.removeView(it) } }
            if (tail.isEmpty()) drop()
            tail.forEachIndexed { i, row ->
                val fade = Motion.animate(row, Motion.BASE, Motion.IN).alpha(0f)
                if (i == tail.lastIndex) fade.withEndAction { drop() }
                fade.start()
            }
        }
    }

    // ---------- swiping a row away ----------

    private fun swipeCard(item: PanelItem): DismissibleRow {
        var plan: Plan? = null
        val face = card(item)
        val tag = RowTag(keyOf(item), line(item), face)
        val row = DismissibleRow(k, face, { tag.gone = true; plan = commit(item) }, { removed(it, item, plan) })
        row.tag = tag
        row.contentDescription = item.title
        return row
    }

    /** The row was let go and is leaving: the decision is final from here, so a rebuild in between cannot bring it back. */
    private fun commit(item: PanelItem): Plan {
        val key = keyOf(item)
        val before = arrange(lastItems)
        dismissed.add(key)
        undoStack.add(key)
        val after = arrange(lastItems)
        lowTitle.text = countText(after.shown.size)
        // An update() with the same videos now finds nothing to change, so it does not rebuild the list under the leaving row
        // (not while an update is waiting: what is on screen is older than lastItems then)
        if (!dirty) signature = signatureOf(after)
        showUndo()
        return Plan(key, before, after)
    }

    /** The row has left the screen: close its gap, and let the panel shrink in step with it. */
    private fun removed(row: DismissibleRow, item: PanelItem, plan: Plan?) {
        // A rebuild has already taken this row out of the list: nothing is left to close, and the height is the rebuild's
        if (row.parent !== list) return
        if (plan == null) {
            list.removeView(row)
            signature = ""
            render()
            return
        }
        // Normally only this row goes. If it was the longest video, what counts as an ad can change: then rebuild after it has closed.
        val plain = keys(plan.after.shown) == keys(plan.before.shown).filter { it != plan.key } &&
                keys(plan.after.folded) == keys(plan.before.folded).filter { it != plan.key }
        // Measured now, while the row still has its height; same duration and curve as the row, so they move as one
        if (state == PanelState.HIGH) setHeight(highHeight(row.height), true, Motion.BASE)
        Motion.shrink(row) {
            list.removeView(row)
            val lastFolded = plan.after.folded.isEmpty() && plan.before.folded.isNotEmpty()
            if (!plain || plan.after.total == 0 || lastFolded) {
                signature = ""
                render()
            } else {
                foldLabel?.text = foldText(plan.after.folded.size)
                if (state == PanelState.HIGH) settle(state, false, false)
            }
        }
    }

    private fun showUndo() {
        removeCallbacks(hideUndo)
        Motion.fade(undoLink, true)
        postDelayed(hideUndo, UNDO_MS)
    }

    private fun forgetUndo() {
        undoStack.clear()
        Motion.fade(undoLink, false)
    }

    private fun forgetDismissals() {
        removeCallbacks(hideUndo)
        dismissed.clear()
        undoStack.clear()
        showFolded = false
        undoLink.animate().cancel()
        undoLink.visibility = GONE
        undoLink.alpha = 1f
    }

    /** Brings back the row that was swiped away last. */
    private fun undo() {
        val key = undoStack.removeLastOrNull() ?: return
        dismissed.remove(key)
        removeCallbacks(hideUndo)
        if (undoStack.isEmpty()) Motion.fade(undoLink, false) else postDelayed(hideUndo, UNDO_MS)
        signature = ""
        render()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hideUndo)
        removeCallbacks(flushLater)
        finishRows()
        super.onDetachedFromWindow()
    }

    // ---------- clear ----------

    private fun setClearEnabled(on: Boolean) {
        clearLink.isEnabled = on
        val alpha = if (on) 1f else 0.38f
        // No cancel() here, so the link's press-release bounce can finish
        if (clearLink.isAttachedToWindow) Motion.animate(clearLink).alpha(alpha).start()
        else clearLink.alpha = alpha
    }

    /** The rows on screen leave to the right one after another, then the list is emptied. */
    private fun clearAnimated() {
        finishRows()
        if (clearing || arrange(lastItems).total == 0) return
        clearing = true
        // update() is ignored while clearing: if the last row's end action never comes, this lets go of it
        postDelayed(clearGuard, Motion.BASE + 6 * 45L + 300L)
        setClearEnabled(false)
        val top = scroll.scrollY
        val bottom = top + scroll.height
        val shown = (0 until list.childCount).map { list.getChildAt(it) }
            .filter { it.bottom > top && it.top < bottom }
        if (shown.isEmpty()) return finishClear()
        shown.forEachIndexed { i, row ->
            (row.tag as? RowTag)?.gone = true
            val anim = Motion.animate(row, Motion.BASE, Motion.IN, minOf(i, 6) * 45L)
                .translationX(list.width.toFloat())
                .alpha(0f)
            if (i == shown.lastIndex) anim.withEndAction { finishClear() }
            anim.start()
        }
    }

    private fun finishClear() {
        if (!clearing) return
        removeCallbacks(clearGuard)
        clearing = false
        foldRow = null // it has slid away with the rows
        scroll.scrollTo(0, 0)
        clear() // calls update() with the empty list
        list.getChildAt(0)?.let { Motion.rise(it, 10f, 80L) }
    }

    private fun setHeight(target: Int, glide: Boolean, ms: Long = Motion.SLOW, delay: Long = 0L) {
        heightAnim?.cancel()
        val params = layoutParams ?: return
        if (params.height == target) return
        if (!glide || height == 0) {
            params.height = target
            layoutParams = params
            return
        }
        heightAnim = ValueAnimator.ofInt(height, target).apply {
            duration = ms
            startDelay = delay
            interpolator = Motion.BOTH
            addUpdateListener {
                params.height = it.animatedValue as Int
                layoutParams = params
            }
            start()
        }
    }

    private fun card(item: PanelItem) = k.row().apply {
        setPadding(k.dp(16), k.dp(9), k.dp(16), k.dp(9))
        val thumb = ThumbView(k.c, k.p)
        thumb.badge = item.found.duration?.let { Fmt.duration(it) }
        Images.into(thumb, item.image, item.found.page)
        addView(thumb, k.lp(k.dp(88), k.dp(56), right = 10))
        val kind = when (item.found.kind) {
            LinkKind.FILE -> {
                val ext = item.found.url.substringBefore('?').substringAfterLast('.').uppercase()
                "$ext file"
            }
            else -> "Stream"
        }
        addView(k.column().apply {
            addView(k.oneLine(k.text(item.title, 14.5, k.p.text, 700), 2))
            addView(k.oneLine(k.text("$kind · ${Links.host(item.found.url).removePrefix("www.")}", 12, k.p.muted)), k.lp(top = 3))
        }, k.grow(right = 10))
        addView(k.icon(Icon.DOWNLOAD, k.p.accent, 20).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER
            background = k.pressable(k.shape(k.p.round, 19))
            contentDescription = "Download ${item.title}"
            setOnClickListener { downloadItem(item) }
        }, k.lp(k.dp(38), k.dp(38)))
        background = null
    }

    private fun areaHeight() = (parent as? View)?.height ?: 0

    private fun heightOf(view: View, width: Int): Int {
        view.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        return view.measuredHeight
    }

    private fun lowHeight() = hiddenHeight + heightOf(lowRow, maxOf(1, (parent as? View)?.width ?: width))

    /** [removing] = the height of rows that are about to leave the list, so the panel can start shrinking with them. */
    private fun highHeight(removing: Int = 0): Int {
        val w = maxOf(1, (parent as? View)?.width ?: width)
        val listHeight = maxOf(0, heightOf(list, w) - removing)
        val natural = hiddenHeight + heightOf(highHeader, w) + listHeight + k.dp(44 + 8 + 16)
        val max = (areaHeight() * 0.72f).toInt()
        return minOf(natural, max).coerceAtLeast(minOf(lowHeight() + k.dp(80), areaHeight()))
    }

    private fun showContent(s: PanelState) {
        lowRow.visibility = if (s == PanelState.LOW) VISIBLE else GONE
        highBox.visibility = if (s == PanelState.HIGH) VISIBLE else GONE
    }

    fun settle(next: PanelState, notify: Boolean = true, glide: Boolean = false) {
        if (areaHeight() == 0) {
            // Not laid out yet
            state = next
            showContent(next)
            post { if (areaHeight() > 0) settle(next, notify, glide) }
            return
        }
        state = next
        val height = when (next) {
            PanelState.HIDDEN -> hiddenHeight
            PanelState.LOW -> lowHeight()
            PanelState.HIGH -> highHeight()
        }
        showContent(next)
        setHeight(height, glide)
        // The high panel covers the page; otherwise the page ends where the panel starts
        if (notify) settled(next, if (next == PanelState.HIDDEN) hiddenHeight else lowHeight())
    }

    private fun inList(e: MotionEvent): Boolean =
        state == PanelState.HIGH && e.y >= highBox.top + scroll.top && e.y < highBox.top + scroll.bottom

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) touching = true
        val handled = super.dispatchTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            touching = false
            if (dirty) flush()
        }
        return handled
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> start(e)
            MotionEvent.ACTION_MOVE -> if (canDrag && Math.abs(e.rawY - downY) > slop) {
                dragging = true
                return true
            }
        }
        return false
    }

    private fun start(e: MotionEvent) {
        heightAnim?.cancel()
        downY = e.rawY
        downHeight = height
        dragging = false
        canDrag = !inList(e)
        velocity?.recycle()
        velocity = VelocityTracker.obtain()
        track(e)
    }

    /** Uses screen coordinates, because the panel itself moves while dragging. */
    private fun track(e: MotionEvent) {
        val copy = MotionEvent.obtain(e)
        copy.setLocation(e.rawX, e.rawY)
        velocity?.addMovement(copy)
        copy.recycle()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> start(e)
            MotionEvent.ACTION_MOVE -> {
                track(e)
                if (canDrag && !dragging && Math.abs(e.rawY - downY) > slop) dragging = true
                if (dragging) {
                    val low = lowHeight()
                    val h = (downHeight - (e.rawY - downY)).toInt().coerceIn(hiddenHeight, maxOf(hiddenHeight, highHeight()))
                    showContent(
                        when {
                            h > low + k.dp(24) -> PanelState.HIGH
                            h > hiddenHeight + k.dp(24) -> PanelState.LOW
                            else -> PanelState.HIDDEN
                        }
                    )
                    layoutParams = layoutParams.also { it.height = h }
                }
            }
            MotionEvent.ACTION_UP -> {
                track(e)
                if (dragging) {
                    velocity?.computeCurrentVelocity(1000)
                    val projected = height - (velocity?.yVelocity ?: 0f) * 0.15f
                    val target = listOf(
                        PanelState.HIDDEN to hiddenHeight,
                        PanelState.LOW to lowHeight(),
                        PanelState.HIGH to highHeight()
                    ).minByOrNull { Math.abs(it.second - projected) }!!.first
                    settle(target)
                } else if (e.y < hiddenHeight) {
                    // A tap on the handle also works
                    settle(if (state == PanelState.LOW) PanelState.HIGH else PanelState.LOW)
                }
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) settle(state)
                dragging = false
            }
        }
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(w, h, oldW, oldH)
        if (w != oldW && oldW != 0) post { settle(state) }
    }

    fun detach() {
        (parent as? ViewGroup)?.removeView(this)
    }

    /** Kept on each row. [face] is its see-through content; [gone] marks a row that is on its way out. */
    private class RowTag(val key: String, val line: String, val face: View) {
        var gone = false
    }

    private companion object {
        /** How long "Undo" stays on offer after a row is swiped away. */
        const val UNDO_MS = 6000L
    }
}