package com.ahnafatef10.streamsniffer.ui

import android.animation.Animator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import com.ahnafatef10.streamsniffer.R
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Shows res/raw/how_to_use.pdf full screen, inside the app, in the colours of the current theme.
 * Pinch or double-tap to zoom. Call HowToUse.show(activityContext, kit).
 */
object HowToUse {

    private const val OPEN_MS = Motion.SLOW
    private const val CLOSE_MS = Motion.BASE

    /** True while the guide is on screen, so a quick second tap does not open a second one. */
    private var showing = false

    fun show(c: Context, k: Kit) {
        if (showing) return
        showing = true
        val p = k.p

        lateinit var root: LinearLayout
        lateinit var scrim: View
        var closing = false

        val dialog = object : Dialog(c, android.R.style.Theme_Material_NoActionBar) {
            /** Slides the guide away, then closes the window. */
            fun leave() {
                if (closing) return
                closing = true
                Motion.animate(scrim, CLOSE_MS, Motion.IN).alpha(0f).start()
                Motion.animate(root, CLOSE_MS, Motion.IN)
                    .translationX(root.width.toFloat())
                    .withEndAction { dismiss() }
                    .start()
            }

            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                if (Build.VERSION.SDK_INT >= 33) {
                    onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { leave() }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onBackPressed() = leave()
        }

        // ---------- top bar: built the same way as on Settings and History ----------

        val bar = k.row().apply {
            setPadding(k.dp(8), k.dp(6), k.dp(8), k.dp(6))
            minimumHeight = k.dp(56)
            addView(k.iconButton(Icon.BACK, "Back") { dialog.leave() })
            addView(k.text("How to use", 19, p.text, 700), k.grow(left = 4))
        }

        // ---------- pages ----------

        val pages = PagesView(c, k)
        val spinner = SpinnerView(c, p)
        val counter = k.text("", 12, p.text, 700).apply {
            setPadding(k.dp(14), k.dp(7), k.dp(14), k.dp(7))
            background = k.shape(p.selected, 20, p.line, 1)
            elevation = k.dp(4).toFloat()
            alpha = 0f
        }
        pages.onPage = { page, total -> counter.text = "$page / $total" }

        val body = FrameLayout(c).apply {
            addView(pages, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(spinner, FrameLayout.LayoutParams(k.dp(40), k.dp(40), Gravity.CENTER))
            addView(counter, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = k.dp(16) })
        }

        root = k.column().apply {
            setBackgroundColor(p.bg)
            isClickable = true
            addView(bar, k.lp())
            addView(k.divider())
            addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        fitBars(root)

        scrim = View(c).apply {
            setBackgroundColor(0x66000000)
            alpha = 0f
        }
        val frame = FrameLayout(c).apply {
            addView(scrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(root, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(frame)
        dialog.window?.let { styleWindow(it, p) }
        dialog.setOnDismissListener {
            showing = false
            pages.close()
        }

        // Start just off the right edge, then slide in
        root.translationX = c.resources.displayMetrics.widthPixels.toFloat()
        dialog.show()
        root.post {
            root.translationX = root.width.toFloat()
            Motion.animate(scrim, OPEN_MS, Motion.OUT).alpha(1f).start()
            Motion.animate(root, OPEN_MS, Motion.OUT).translationX(0f).start()
        }

        pages.load(
            ready = {
                Motion.fade(spinner, false)
                Motion.rise(pages, 24f, delay = 80L)
                Motion.rise(counter, 12f, delay = 220L)
            },
            failed = {
                Toast.makeText(c, "Couldn't open the guide", Toast.LENGTH_SHORT).show()
                dialog.leave()
            }
        )
    }

    /** The window is see-through (for the slide) and its system bars match the theme. */
    @Suppress("DEPRECATION")
    private fun styleWindow(w: Window, p: Palette) {
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        w.setLayout(MATCH_PARENT, MATCH_PARENT)
        w.setWindowAnimations(0)   // the slide above replaces the system's own animation
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        if (Build.VERSION.SDK_INT < 35) {
            w.statusBarColor = p.bg
            w.navigationBarColor = p.bg
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            w.insetsController?.setSystemBarsAppearance(if (p.dark) 0 else light, light)
        } else {
            w.decorView.systemUiVisibility =
                if (p.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    /** Keeps the bar below the status bar and the pages above the navigation bar. */
    @Suppress("DEPRECATION")
    private fun fitBars(view: View) {
        view.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            } else {
                v.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                )
                insets.consumeSystemWindowInsets()
            }
        }
    }
}

/**
 * The pages of the guide in one column, with smooth scrolling, pinch zoom and double-tap zoom.
 * While zoomed, the visible part is drawn again at full sharpness as soon as the fingers stop.
 */
@SuppressLint("ViewConstructor")
private class PagesView(c: Context, private val k: Kit) : View(c) {

    private companion object {
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 4f
        const val DOUBLE_TAP_ZOOM = 2.2f
    }

    /** One page: its picture at normal size, and how much of its top is the title banner (0..1). */
    private class Sheet(val picture: Bitmap, val banner: Float)

    var onPage: ((page: Int, total: Int) -> Unit)? = null

    private val margin = k.dp(12).toFloat()
    private val corner = k.dp(14).toFloat()
    private var sheets: List<Sheet> = emptyList()
    /** Where each page sits at zoom 1. */
    private var places: List<RectF> = emptyList()
    private var contentHeight = 0f

    private var zoom = 1f
    private var scrollLeft = 0f
    private var scrollTop = 0f

    // PdfRenderer is not thread-safe, so everything that touches it runs on this one thread
    private val worker = Executors.newSingleThreadExecutor()
    private var renderer: PdfRenderer? = null
    @Volatile private var closed = false

    private var sharp: Bitmap? = null
    @Volatile private var version = 0

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Path()
    private val box = RectF()

    private val scroller = OverScroller(c)
    private var zoomAnimation: Animator? = null

    // ---------- loading ----------

    fun load(ready: () -> Unit, failed: () -> Unit) {
        val screen = resources.displayMetrics
        val width = minOf(screen.widthPixels, screen.heightPixels)
        val app = context.applicationContext
        worker.execute {
            try {
                // PdfRenderer needs a real file, so the PDF is copied out of the app first
                val file = File(app.cacheDir, "how_to_use.pdf")
                app.resources.openRawResource(R.raw.how_to_use).use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                val pdf = PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
                renderer = pdf
                val drawn = (0 until pdf.pageCount).map { i ->
                    pdf.openPage(i).use { page ->
                        val bitmap = Bitmap.createBitmap(width, width * page.height / page.width, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val banner = bannerShare(bitmap)
                        recolor(bitmap, Rect(0, 0, bitmap.width, bitmap.height), (banner * bitmap.height).roundToInt())
                        Sheet(bitmap, banner)
                    }
                }
                post {
                    if (closed) return@post
                    sheets = drawn
                    arrange()
                    invalidate()
                    ready()
                }
            } catch (e: Throwable) {
                post { if (!closed) failed() }
            }
        }
    }

    fun close() {
        closed = true
        version++
        zoomAnimation?.cancel()
        scroller.forceFinished(true)
        removeCallbacks(sharpen)
        worker.execute {
            renderer?.close()
            renderer = null
        }
        worker.shutdown()
    }

    // ---------- theme colours ----------

    /** How far down the page a dark, full-width band reaches (the cover title). 0 when there is none. */
    private fun bannerShare(bitmap: Bitmap): Float {
        var y = 0
        while (y < bitmap.height && Color.red(bitmap.getPixel(0, y)) < 128) y++
        return y.toFloat() / bitmap.height
    }

    /**
     * Repaints a black-on-white page in the theme: white paper becomes the card colour, grey text the
     * text colour, blue headings and bullets the accent. Rows above [bannerBottom] are the cover band.
     */
    private fun recolor(bitmap: Bitmap, area: Rect, bannerBottom: Int) {
        val p = k.p
        val w = area.width()
        if (w <= 0) return
        val row = IntArray(w)
        for (y in area.top until area.bottom) {
            bitmap.getPixels(row, 0, w, area.left, y, w, 1)
            val inBanner = y < bannerBottom
            for (i in 0 until w) {
                val px = row[i]
                val r = Color.red(px)
                val b = Color.blue(px)
                val light = (r * 3 + Color.green(px) * 6 + b) / 10
                row[i] = if (inBanner) {
                    // The band is about 50 bright, its lettering 255
                    mix(p.accent, p.onAccent, (light - 52) / 200f)
                } else {
                    val dark = 255 - light
                    if (dark <= 2) p.card else {
                        val blue = (((b - r).toFloat() / dark - 0.18f) / 0.08f).coerceIn(0f, 1f)
                        val ink = mix(p.text, p.accent, blue)
                        mix(p.card, ink, dark / (190f - 40f * blue))
                    }
                }
            }
            bitmap.setPixels(row, 0, w, area.left, y, w, 1)
        }
    }

    private fun mix(a: Int, b: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        fun ch(x: Int, y: Int) = (x + (y - x) * t).roundToInt()
        return Color.rgb(ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }

    // ---------- layout and limits ----------

    private fun arrange() {
        if (width == 0 || sheets.isEmpty()) return
        // Sideways, the page keeps a comfortable width instead of becoming huge
        val screen = resources.displayMetrics
        val pageWidth = minOf(width - 2 * margin, minOf(screen.widthPixels, screen.heightPixels).toFloat())
        val left = (width - pageWidth) / 2
        var top = margin
        places = sheets.map {
            val h = pageWidth * it.picture.height / it.picture.width
            RectF(left, top, left + pageWidth, top + h).also { top += h + margin }
        }
        contentHeight = top
        keepInside()
        changed()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        zoom = 1f
        sharp = null
        arrange()
    }

    private fun maxLeft() = maxOf(0f, width * zoom - width)
    private fun maxTop() = maxOf(0f, contentHeight * zoom - height)

    private fun keepInside() {
        scrollLeft = scrollLeft.coerceIn(0f, maxLeft())
        scrollTop = scrollTop.coerceIn(0f, maxTop())
    }

    /** Zooms so that the point under ([x], [y]) stays under it. */
    private fun zoomTo(next: Float, x: Float, y: Float) {
        val to = next.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val factor = to / zoom
        scrollLeft = (scrollLeft + x) * factor - x
        scrollTop = (scrollTop + y) * factor - y
        zoom = to
        keepInside()
        changed()
    }

    /** The view moved: drop the sharp picture, redraw, and make a new one when things settle. */
    private fun changed() {
        version++
        sharp = null
        removeCallbacks(sharpen)
        postDelayed(sharpen, 140L)
        reportPage()
        invalidate()
    }

    private fun reportPage() {
        if (places.isEmpty()) return
        val middle = (scrollTop + height / 2f) / zoom
        var index = places.indexOfLast { it.top <= middle }.coerceAtLeast(0)
        if (scrollTop >= maxTop() - 1f) index = places.lastIndex
        onPage?.invoke(index + 1, places.size)
    }

    // ---------- sharp picture while zoomed ----------

    private val sharpen = Runnable {
        if (closed || zoom < 1.15f || width == 0 || height == 0 || !scroller.isFinished) return@Runnable
        val wanted = version
        val z = zoom
        val sx = scrollLeft
        val sy = scrollTop
        val w = width
        val h = height
        val targets = places.map { RectF(it.left * z - sx, it.top * z - sy, it.right * z - sx, it.bottom * z - sy) }
        val banners = sheets.map { it.banner }
        worker.execute {
            val pdf = renderer
            if (pdf == null || wanted != version) return@execute
            try {
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val white = Paint().apply { color = Color.WHITE }
                targets.forEachIndexed { i, target ->
                    val seen = Rect()
                    target.round(seen)
                    if (!seen.intersect(0, 0, w, h)) return@forEachIndexed
                    canvas.drawRect(seen, white)
                    pdf.openPage(i).use { page ->
                        val matrix = Matrix().apply {
                            setScale(target.width() / page.width, target.height() / page.height)
                            postTranslate(target.left, target.top)
                        }
                        page.render(out, seen, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                    recolor(out, seen, (target.top + banners[i] * target.height()).roundToInt())
                }
                post {
                    if (!closed && wanted == version) {
                        sharp = out
                        invalidate()
                    }
                }
            } catch (e: Throwable) {
                // Not enough memory, for example: the normal picture simply stays on screen
            }
        }
    }

    // ---------- the two buttons inside the PDF ----------

    /**
     * The pages are pictures, so the buttons drawn in the PDF are matched by position.
     * [page] starts at 0; [area] is in PDF points on a 360 x 640 page. Change these if the PDF changes.
     */
    private class Link(val page: Int, val area: RectF, val address: String)

    private val links = listOf(
        Link(2, RectF(24f, 319f, 336f, 353f), "https://addons.mozilla.org/en-US/firefox/addon/cookie-exporter-for-android/"),
        Link(7, RectF(24f, 359f, 336f, 393f), "mailto:ahnafatef10@gmail.com")
    )

    private fun openLinkAt(x: Float, y: Float) {
        val cx = (x + scrollLeft) / zoom
        val cy = (y + scrollTop) / zoom
        val link = links.firstOrNull {
            val place = places.getOrNull(it.page) ?: return@firstOrNull false
            val scale = place.width() / 360f
            it.area.contains((cx - place.left) / scale, (cy - place.top) / scale)
        } ?: return
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(link.address))
        try {
            // The add-on can only be installed from Firefox, so Firefox is tried first
            if (!link.address.startsWith("http")) context.startActivity(view)
            else try {
                context.startActivity(Intent(view).setPackage("org.mozilla.firefox"))
            } catch (e: Exception) {
                context.startActivity(view)
            }
        } catch (e: Exception) {
            Toast.makeText(context, "No app can open this", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- drawing ----------

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(-scrollLeft, -scrollTop)
        canvas.scale(zoom, zoom)
        places.forEachIndexed { i, place ->
            canvas.save()
            clip.rewind()
            clip.addRoundRect(place, corner, corner, Path.Direction.CW)
            canvas.clipPath(clip)
            canvas.drawBitmap(sheets[i].picture, null, place, paint)
            canvas.restore()
        }
        canvas.restore()

        sharp?.let { picture ->
            canvas.save()
            clip.rewind()
            places.forEach {
                box.set(it.left * zoom - scrollLeft, it.top * zoom - scrollTop,
                    it.right * zoom - scrollLeft, it.bottom * zoom - scrollTop)
                clip.addRoundRect(box, corner * zoom, corner * zoom, Path.Direction.CW)
            }
            canvas.clipPath(clip)
            canvas.drawBitmap(picture, 0f, 0f, paint)
            canvas.restore()
        }

        // A thin border, so the pages stand out on every theme
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = k.dp(1).toFloat()
        paint.color = k.p.line
        places.forEach {
            box.set(it.left * zoom - scrollLeft, it.top * zoom - scrollTop,
                it.right * zoom - scrollLeft, it.bottom * zoom - scrollTop)
            canvas.drawRoundRect(box, corner * zoom, corner * zoom, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
    }

    // ---------- touch ----------

    private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var lastX = 0f
        private var lastY = 0f

        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            lastX = d.focusX
            lastY = d.focusY
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            // Two fingers can move the page while they zoom it
            scrollLeft -= d.focusX - lastX
            scrollTop -= d.focusY - lastY
            lastX = d.focusX
            lastY = d.focusY
            zoomTo(zoom * d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val gestures = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            zoomAnimation?.cancel()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (pinch.isInProgress || e2.pointerCount > 1) return false
            scrollLeft += distanceX
            scrollTop += distanceY
            keepInside()
            changed()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (abs(velocityX) + abs(velocityY) < 200f) return false
            scroller.fling(
                scrollLeft.toInt(), scrollTop.toInt(), -velocityX.toInt(), -velocityY.toInt(),
                0, maxLeft().toInt(), 0, maxTop().toInt()
            )
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            openLinkAt(e.x, e.y)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val target = if (zoom > 1.05f) MIN_ZOOM else DOUBLE_TAP_ZOOM
            zoomAnimation?.cancel()
            zoomAnimation = ValueAnimator.ofFloat(zoom, target).apply {
                duration = Motion.SLOW
                interpolator = Motion.BOTH
                addUpdateListener { zoomTo(it.animatedValue as Float, e.x, e.y) }
                start()
            }
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        scrollLeft = scroller.currX.toFloat()
        scrollTop = scroller.currY.toFloat()
        keepInside()
        changed()
        postInvalidateOnAnimation()
    }
}