package com.ahnafatef10.streamsniffer.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.ahnafatef10.streamsniffer.engine.AdList
import com.ahnafatef10.streamsniffer.engine.AdMode
import com.ahnafatef10.streamsniffer.engine.Adblock
import java.text.NumberFormat

/** One pause choice: the chip's label, how long it lasts, and how the toast says it. */
private class Pause(val label: String, val ms: Long, val said: String)

private val PAUSES = listOf(
    Pause("15 min", 15 * 60_000L, "for 15 min"),
    Pause("1 hour", 60 * 60_000L, "for 1 hour"),
    Pause("Until I resume", Adblock.FOREVER, "until you resume")
)

/**
 * The contents of the Adblocker sheet: On / Paused / Off, the two counters, "Don't block on
 * this site" and the filter lists. Show it with Overlay.sheet().
 *
 * It refreshes itself twice a second while it is on screen (counters, countdown, update state)
 * and stops when the sheet is closed.
 */
@SuppressLint("ViewConstructor")
class AdblockSheet(
    private val k: Kit,
    /** The site of the open page, or null on the home screen (no "Don't block" switch then). */
    private val host: String?,
    private val close: () -> Unit,
    private val toast: (String) -> Unit,
    /** Reloads the open page. */
    private val reload: () -> Unit,
    /** Called after something changed, so the shield in the address bar can follow. */
    private val onChange: () -> Unit
) : LinearLayout(k.c) {

    private val main = Handler(Looper.getMainLooper())
    private val numbers = NumberFormat.getInstance()

    // Amber and grey are only used by this sheet, so they live here and not in Palette
    private val amber = if (k.p.dark) 0xFFD97706.toInt() else 0xFFB45309.toInt()
    private val amberTint = if (k.p.dark) 0xFF3B2A14.toInt() else 0xFFFEF1E0.toInt()
    private val amberText = if (k.p.dark) 0xFFF6B352.toInt() else 0xFF8A3A0B.toInt()
    private val grey = if (k.p.dark) k.p.handle else k.p.muted

    /** The mode this screen was drawn for. If the engine's mode differs, the sheet is redrawn. */
    private var shown = Adblock.mode()
    private var pauseChoice = firstChoice()
    private var listsOpen = shown == AdMode.ON
    private var needsReload = false
    private var pending = false
    private var grace = 0L
    private var footerKey = ""

    private var notice: LinearLayout? = null
    private var pageNumber: TextView? = null
    private var totalNumber: TextView? = null
    private var clock: TextView? = null
    private var listCount: TextView? = null
    private var footer: LinearLayout? = null

    private val tick = object : Runnable {
        override fun run() {
            step()
            this@AdblockSheet.postDelayed(this, 500)
        }
    }

    init {
        orientation = VERTICAL
        setPadding(k.dp(20), 0, k.dp(20), k.dp(4))
        render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(tick, 500)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    // ---------- drawing ----------

    /** Builds the whole sheet again. Used when the mode changes. */
    private fun render() {
        removeAllViews()
        shown = Adblock.mode()
        pageNumber = null
        totalNumber = null
        clock = null
        listCount = null
        footer = null
        footerKey = ""

        addView(k.row().apply {
            addView(k.text("Adblocker", 19, k.p.text, 700), k.grow())
            addView(k.iconButton(Icon.CLOSE, "Close") { close() })
        }, k.lp())
        addView(segments(), k.lp(top = 6))
        addView(k.text(describe(), 14, k.p.muted).apply { setLineSpacing(0f, 1.15f) }, k.lp(left = 2, top = 10))

        val slot = k.column()
        notice = slot
        addView(slot, k.lp())
        showNotice()

        if (shown == AdMode.PAUSED) pauseControls()
        addView(stats(), k.lp(top = 14))

        if (host != null) {
            addView(rule(top = 14))
            addView(switchRow("Don’t block on $host", Adblock.isExempt(host)) { on ->
                Adblock.setExempt(k.c, host, on)
                toast(if (on) "Not blocking on $host" else "Blocking on $host again")
                showNotice(true)
            })
        }

        if (shown == AdMode.ON) {
            addView(k.text("Filter lists", 14, k.p.muted, 700), k.lp(top = 14, bottom = 4))
            listRows()
        } else {
            // Paused or off: the lists fold into one row
            addView(rule(top = if (host == null) 14 else 0))
            addView(listsHeader())
            if (listsOpen) listRows()
        }
        update()
    }

    private fun describe() = when (shown) {
        AdMode.ON -> "Blocking ads and trackers on every page you open."
        AdMode.PAUSED ->
            if (Adblock.msLeft() == Adblock.FOREVER) "Paused. Ads will show until you resume."
            else "Paused. Ads will show until the timer ends."
        AdMode.OFF -> "Off. Ads and trackers are not blocked."
    }

    private fun colorOf(mode: AdMode) = when (mode) {
        AdMode.ON -> k.p.accent
        AdMode.PAUSED -> amber
        AdMode.OFF -> grey
    }

    /** The On / Paused / Off switch. */
    private fun segments() = k.row().apply {
        background = k.shape(k.p.button, 16)
        setPadding(k.dp(4), k.dp(4), k.dp(4), k.dp(4))
        listOf(AdMode.ON to "On", AdMode.PAUSED to "Paused", AdMode.OFF to "Off").forEach { (mode, label) ->
            val selected = mode == shown
            addView(k.text(label, 15, if (selected) (if (mode == AdMode.ON) k.p.onAccent else 0xFFFFFFFF.toInt()) else k.p.text, 700).apply {
                gravity = Gravity.CENTER
                minHeight = k.dp(44)
                background = k.pressable(k.shape(if (selected) colorOf(mode) else 0, 13))
                setOnClickListener { choose(mode) }
            }, k.grow())
        }
    }

    private fun chip(label: String, selected: Boolean, onClick: () -> Unit) =
        k.text(label, 14.5, if (selected) amberText else k.p.text, 700).apply {
            gravity = Gravity.CENTER
            minHeight = k.dp(44)
            setPadding(k.dp(18), 0, k.dp(18), 0)
            background = k.pressable(
                if (selected) k.shape(amberTint, 22, amber, 2) else k.shape(k.p.card, 22, k.p.border, 1)
            )
            setOnClickListener { onClick() }
        }

    /** "Pause for" chips, the countdown and "Resume now". Only while paused. */
    private fun pauseControls() {
        addView(k.text("Pause for", 14, k.p.muted, 700), k.lp(top = 12))
        val chips = k.row()
        PAUSES.forEachIndexed { i, pause ->
            chips.addView(chip(pause.label, i == pauseChoice) { repause(i) }, k.wrap(right = 9))
        }
        addView(chips, k.lp(top = 10))

        val left = Adblock.msLeft()
        val label = k.column()
        if (left == Adblock.FOREVER) {
            label.addView(k.text("Paused", 14, k.p.muted))
            label.addView(k.text("Until you resume", 17, k.p.text, 700), k.lp(top = 2))
        } else {
            val time = k.text(clockText(left), 26, k.p.text, 700)
            clock = time
            label.addView(k.text("Resumes in", 14, k.p.muted))
            label.addView(time, k.lp(top = 1))
        }
        addView(k.row().apply {
            addView(label, k.grow())
            addView(k.button("Resume now", true) { resume() }, k.wrap())
        }, k.lp(top = 14))
    }

    private fun number() = k.text("0", 24, k.p.text, 700)

    private fun card(number: TextView, label: String) = k.column().apply {
        background = k.shape(k.p.pill, 16)
        setPadding(k.dp(14), k.dp(11), k.dp(14), k.dp(11))
        addView(number)
        addView(k.text(label, 13.5, k.p.muted), k.lp(top = 1))
    }

    private fun stats() = k.row().apply {
        val page = number()
        val total = number()
        pageNumber = page
        totalNumber = total
        addView(card(page, "Blocked on this page"), k.grow(right = 5))
        addView(card(total, "Blocked in total"), k.grow(left = 5))
    }

    private fun rule(top: Number = 0) = k.divider().apply { layoutParams = k.lp(height = k.dp(1), top = top) }

    /** A line with a title and a switch at the right. Tapping anywhere on the line flips it. */
    private fun switchRow(title: String, on: Boolean, change: (Boolean) -> Unit): View {
        val toggle = SwitchView(k.c, k.p).apply {
            move(on)
            contentDescription = title
            onToggle = change
        }
        return k.row().apply {
            minimumHeight = k.dp(52)
            background = k.pressable(k.shape(0, 0))
            addView(k.oneLine(k.text(title, 16, k.p.text), 2), k.grow())
            addView(toggle, k.wrap(left = 12))
            setOnClickListener { toggle.performClick() }
        }
    }

    private fun countText() =
        "${AdList.entries.count { Adblock.listOn(k.c, it) }} of ${AdList.entries.size} on"

    /** The folded "Filter lists  2 of 3 on  >" row. */
    private fun listsHeader() = k.row().apply {
        minimumHeight = k.dp(52)
        setPadding(k.dp(6), 0, k.dp(6), 0)
        background = k.pressable(k.shape(0, 0))
        val count = k.text(countText(), 15, k.p.muted)
        listCount = count
        addView(k.text("Filter lists", 16, k.p.text), k.grow())
        addView(count, k.wrap(right = 6))
        addView(k.icon(Icon.CHEVRON, k.p.muted, 18).apply { rotation = if (listsOpen) 90f else 0f }, k.lp(k.dp(18), k.dp(18)))
        setOnClickListener {
            listsOpen = !listsOpen
            render()
        }
    }

    /** One switch per list, then the "Updated ..." line. */
    private fun listRows() {
        AdList.entries.forEach { list ->
            addView(rule())
            addView(switchRow(list.label, Adblock.listOn(k.c, list)) { on ->
                Adblock.setList(k.c, list, on)
                // A list that was never downloaded is fetched now: show that instead of "not downloaded"
                grace = SystemClock.uptimeMillis() + 2000
                toast("${list.label} list " + if (on) "on" else "off")
                showNotice(true)
                listCount?.text = countText()
                update()
            })
        }
        addView(rule())
        val bar = k.row().apply { minimumHeight = k.dp(52) }
        footer = bar
        addView(bar, k.lp())
    }

    private fun updateLink(label: String) = k.text(label, 15, k.p.accent, 700).apply {
        gravity = Gravity.CENTER
        minHeight = k.dp(44)
        setPadding(k.dp(12), 0, 0, 0)
        setOnClickListener { updateNow() }
    }

    /** "Reload the page to apply this." Only shown when a page is open and something changed. */
    private fun reloadNotice() = k.row().apply {
        background = k.shape(k.p.round, 14)
        setPadding(k.dp(14), k.dp(2), k.dp(6), k.dp(2))
        addView(k.text("Reload the page to apply this.", 13.5, k.p.text), k.grow())
        addView(k.link("Reload") {
            reload()
            close()
        }, k.wrap())
    }

    private fun showNotice(needed: Boolean = false) {
        if (needed) needsReload = true
        val slot = notice ?: return
        slot.removeAllViews()
        if (host != null && needsReload) slot.addView(reloadNotice(), k.lp(top = 10))
    }

    // ---------- live values ----------

    private fun put(view: TextView?, value: String) {
        if (view != null && view.text.toString() != value) view.text = value
    }

    private fun clockText(ms: Long): String {
        val seconds = (ms + 999) / 1000
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }

    private fun ago(time: Long): String {
        val minutes = (System.currentTimeMillis() - time).coerceAtLeast(0L) / 60_000
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 60 * 24 -> {
                val hours = minutes / 60
                if (hours == 1L) "1 hour ago" else "$hours hours ago"
            }
            else -> {
                val days = minutes / (60 * 24)
                if (days == 1L) "1 day ago" else "$days days ago"
            }
        }
    }

    /** Counters, countdown and the update line. Only touches what changed. */
    private fun update() {
        val onPage = if (host == null) 0 else Adblock.blockedOnPage
        put(pageNumber, numbers.format(onPage.toLong()))
        put(totalNumber, numbers.format(Adblock.blockedTotal))
        val left = Adblock.msLeft()
        if (left != Adblock.FOREVER) put(clock, clockText(left))
        renderFooter()
    }

    /** "Updated 2 days ago" + "Update now", or the progress, or the failed state. */
    private fun renderFooter() {
        val bar = footer ?: return
        val any = AdList.entries.any { Adblock.listOn(k.c, it) }
        val at = Adblock.updatedAt(k.c)
        val busy = pending || Adblock.updating || (SystemClock.uptimeMillis() < grace && at == 0L)
        val failed = !busy && Adblock.failed
        val text = when {
            busy -> "Updating filter lists…"
            failed -> "Couldn’t update the lists"
            !any -> "All filter lists are off"
            at == 0L -> "Not downloaded yet"
            else -> "Updated " + ago(at)
        }
        val key = "$busy|$failed|$any|$text"
        if (key == footerKey) return
        footerKey = key
        bar.removeAllViews()
        if (busy) bar.addView(SpinnerView(k.c, k.p), k.lp(k.dp(20), k.dp(20), right = 10))
        bar.addView(k.text(text, 15, if (failed) k.p.red else k.p.muted), k.grow())
        if (!busy && any) bar.addView(updateLink(if (failed) "Try again" else "Update now"), k.wrap())
    }

    /** Runs twice a second: redraws if the pause ran out, otherwise refreshes the numbers. */
    private fun step() {
        val now = Adblock.mode()
        if (now != shown) {
            if (shown == AdMode.PAUSED && now == AdMode.ON) toast("Pause ended. Adblocker is on")
            modeChanged()
            return
        }
        update()
    }

    // ---------- actions ----------

    private fun firstChoice(): Int {
        val left = Adblock.msLeft()
        return when {
            left == Adblock.FOREVER -> 2
            left > 15 * 60_000L -> 1
            else -> 0
        }
    }

    /** The mode changed: hide-rules already in the page stay until it reloads, so offer that. */
    private fun modeChanged() {
        needsReload = true
        listsOpen = Adblock.mode() == AdMode.ON
        render()
        onChange()
    }

    private fun choose(next: AdMode) {
        if (next == shown) return
        when (next) {
            AdMode.ON -> {
                Adblock.setMode(k.c, AdMode.ON)
                toast("Adblocker on")
            }
            AdMode.PAUSED -> {
                pauseChoice = 0   // tapping Paused starts 15 minutes
                startPause()
            }
            AdMode.OFF -> {
                Adblock.setMode(k.c, AdMode.OFF)
                toast("Adblocker off")
            }
        }
        modeChanged()
    }

    private fun startPause() {
        val pause = PAUSES[pauseChoice]
        Adblock.setMode(k.c, AdMode.PAUSED, pause.ms)
        toast("Adblocker paused " + pause.said)
    }

    /** A different "Pause for" chip while already paused: the timer starts again. */
    private fun repause(i: Int) {
        pauseChoice = i
        startPause()
        render()
        onChange()
    }

    private fun resume() {
        Adblock.setMode(k.c, AdMode.ON)
        toast("Adblocker resumed")
        modeChanged()
    }

    private fun updateNow() {
        if (pending) return
        pending = true
        renderFooter()
        // done runs on the engine's background thread
        Adblock.refresh(k.c, true) {
            main.post {
                pending = false
                if (isAttachedToWindow) {
                    renderFooter()
                    toast(if (Adblock.failed) "Couldn’t update the filter lists" else "Filter lists updated")
                }
            }
        }
    }
}