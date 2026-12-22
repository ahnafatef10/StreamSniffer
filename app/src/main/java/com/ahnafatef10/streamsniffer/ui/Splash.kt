package com.ahnafatef10.streamsniffer.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import kotlin.math.hypot
import kotlin.math.max

/**
 * The welcome screen, shown on every fresh start from the app icon. It tells one short story: the play button
 * winds up and vanishes, streams rush in, it springs back layer by layer and sends out sonar pulses, the name
 * rises letter by letter, and a circle opens to show the app.
 */
object Splash {

    private const val INTRO = 2500L
    private const val EXIT = 650L
    /** How far up (dp) the picture moves, so logo, name and bars sit in the middle together. */
    private const val LIFT = 42f
    private const val NAME = "Stream Sniffer"
    private val BACKGROUND = 0xFFFFF1DC.toInt()

    /** 0..1: how far a step that begins at [start] and lasts [length] has got. */
    private fun step(now: Float, start: Float, length: Float) = ((now - start) / length).coerceIn(0f, 1f)

    /** Fast at first, then gently to a stop. */
    private fun easeOut(t: Float): Float {
        val u = 1f - t
        return 1f - u * u * u
    }

    private fun smooth(t: Float) = t * t * (3f - 2f * t)

    /** Goes a little too far, then settles. */
    private fun spring(t: Float): Float {
        val u = t - 1f
        return 1f + u * u * (2.7f * u + 1.7f)
    }

    /** Pulls back first, then goes. */
    private fun windUp(t: Float) = t * t * (2.7f * t - 1.7f)

    private class SplashView(context: Context) : View(context) {
        private val d = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        private var animator: ValueAnimator? = null
        private var leaving = false
        private var onGone: () -> Unit = {}
        /** How far the opening animation and the way out are, 0..1 each. */
        private var time = 0f
        private var exit = 0f
        /** Called on the way out, 0..1, for the system bar colours. */
        var onMix: (Float) -> Unit = {}

        private val navy = 0xFF2D2A4A.toInt()
        private val red = 0xFFE4572E.toInt()
        private val amber = 0xFFF3A712.toInt()
        private val accents = intArrayOf(red, amber, navy)

        /** A play triangle around the icon's centre point, the same as in the icon file. */
        private fun triangle(r: Float) = Path().apply {
            moveTo(51.12f + r, 54f)
            lineTo(51.12f - r / 2f, 54f - r * 0.866f)
            lineTo(51.12f - r / 2f, 54f + r * 0.866f)
            close()
        }

        private val layers = listOf(
            triangle(24.48f) to navy,
            triangle(18f) to red,
            triangle(11.52f) to amber,
            triangle(5.04f) to BACKGROUND
        )

        override fun onDraw(canvas: Canvas) {
            val ms = time * INTRO
            // Starts where Android's start screen has the icon, and moves up while the icon winds up
            val cx = width / 2f
            val cy = height / 2f - LIFT * d * smooth(step(ms, 100f, 450f))
            val s = 288f * d / 108f
            val px = cx - 2.88f * s   // the logo's pivot on screen

            val screen = canvas.saveLayer(null, null)
            canvas.drawColor(BACKGROUND)
            val content = canvas.saveLayerAlpha(null, (255 * (1f - (exit * 2.5f).coerceAtMost(1f))).toInt())
            val zoom = (1f - 0.2f * smooth(step(ms, 100f, 450f))) * (1f + 0.10f * exit)
            canvas.scale(zoom, zoom, px, cy)
            drawStreams(canvas, ms, px, cy)
            drawPulses(canvas, ms, px, cy)
            drawLogo(canvas, ms, cx, cy, s)
            drawName(canvas, ms, cx, cy)
            drawBars(canvas, ms, cx, cy)
            canvas.restoreToCount(content)

            // Way out: a circle opens from the logo and shows the app behind
            val far = hypot(max(px, width - px), max(cy, height - cy))
            val radius = far * smooth(step(exit, 0.15f, 0.85f))
            if (radius > 0f) canvas.drawCircle(px, cy, radius, hole)
            canvas.restoreToCount(screen)

            if (radius > 0f && exit < 0.98f) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 14f * d * (1f - exit)
                paint.color = red
                canvas.drawCircle(px, cy, radius, paint)
                paint.color = amber
                canvas.drawCircle(px, cy, radius + paint.strokeWidth, paint)
            }
        }

        /** Lines in the icon's colours that rush in from the left: a stream being caught. */
        private fun drawStreams(canvas: Canvas, ms: Float, px: Float, cy: Float) {
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 4f * d
            for (i in 0 until 9) {
                val t = step(ms, 300f + (i * 5 % 9) * 55f, 480f)
                if (t <= 0f || t >= 1f) continue
                val head = (px + 20f * d) * t * t - 20f * d
                val y = cy + (i - 4) * 12f * d
                paint.color = accents[i % 3]
                paint.alpha = (255 * (1f - t * t * t)).toInt()
                canvas.drawLine(head - (30f + i * 17 % 40) * d, y, head, y, paint)
            }
        }

        /** Sonar pulses once the logo has landed. */
        private fun drawPulses(canvas: Canvas, ms: Float, px: Float, cy: Float) {
            paint.style = Paint.Style.STROKE
            accents.forEachIndexed { i, color ->
                val t = step(ms, 1150f + i * 220f, 900f)
                if (t > 0f && t < 1f) {
                    paint.color = color
                    paint.alpha = (160 * (1f - t)).toInt()
                    paint.strokeWidth = (5f - 4f * t) * d
                    canvas.drawCircle(px, cy, (70f + 140f * easeOut(t)) * d, paint)
                }
            }
        }

        private fun drawLogo(canvas: Canvas, ms: Float, cx: Float, cy: Float, s: Float) {
            canvas.save()
            // The icon's 108 grid, sized as on Android's start screen
            canvas.translate(cx - 54f * s, cy - 54f * s)
            canvas.scale(s, s)
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = 5.76f
            paint.strokeJoin = Paint.Join.ROUND
            val away = step(ms, 100f, 450f)
            layers.forEachIndexed { i, (shape, color) ->
                // All layers leave together, then spring back one after another
                val back = step(ms, 700f + i * 110f, 600f)
                val scale = if (ms < 700f) 1f - windUp(away) else spring(back)
                val turn = if (ms < 700f) 240f * away * away else -240f * (1f - easeOut(back))
                if (scale > 0f) {
                    canvas.save()
                    canvas.rotate(turn, 51.12f, 54f)
                    canvas.scale(scale, scale, 51.12f, 54f)
                    paint.color = color
                    canvas.drawPath(shape, paint)
                    canvas.restore()
                }
            }
            canvas.restore()
        }

        /** Letters rise into place one by one, then a shine runs across them. */
        private fun drawName(canvas: Canvas, ms: Float, cx: Float, cy: Float) {
            paint.style = Paint.Style.FILL
            paint.typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 32f, resources.displayMetrics)
            paint.textAlign = Paint.Align.LEFT
            val wide = paint.measureText(NAME)
            val left = cx - wide / 2f
            val base = cy + 128f * d
            canvas.save()
            // Letters come up from behind the lower edge
            canvas.clipRect(0f, base - paint.textSize * 1.4f, width.toFloat(), base + paint.textSize * 0.35f)
            paint.color = navy
            NAME.forEachIndexed { i, letter ->
                val t = step(ms, 1200f + i * 45f, 450f)
                if (t > 0f) {
                    val y = base + (1f - spring(t)) * paint.textSize * 1.4f
                    canvas.drawText(letter.toString(), left + paint.measureText(NAME, 0, i), y, paint)
                }
            }
            val shine = step(ms, 2050f, 450f)
            if (shine > 0f && shine < 1f) {
                val x = left - 40f * d + (wide + 80f * d) * shine
                paint.color = Color.WHITE
                paint.shader = LinearGradient(
                    x - 30f * d, 0f, x + 30f * d, 0f,
                    intArrayOf(0x00FFFFFF, 0xCCFFFFFF.toInt(), 0x00FFFFFF), null, Shader.TileMode.CLAMP
                )
                canvas.drawText(NAME, left, base, paint)
                paint.shader = null
            }
            canvas.restore()
        }

        /** One bar, as wide as the name, springs open under it. */
        private fun drawBars(canvas: Canvas, ms: Float, cx: Float, cy: Float) {
            paint.style = Paint.Style.FILL
            // The paint still has the name's font and size, so this gives the name's width
            val half = paint.measureText(NAME) / 2f * spring(step(ms, 1750f, 500f))
            paint.color = navy
            canvas.drawRect(cx - half, cy + 144f * d, cx + half, cy + 149f * d, paint)
        }

        fun start(gone: () -> Unit) {
            onGone = gone
            // Taps do not reach the app behind it; a tap skips the welcome screen
            isClickable = true
            setOnClickListener { leave() }
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = 100   // lets the first frame get on screen
                duration = INTRO
                interpolator = LinearInterpolator()
                addUpdateListener { time = it.animatedValue as Float; invalidate() }
                start()
            }
            postDelayed({ leave() }, INTRO + 300)
        }

        private fun leave() {
            if (leaving) return
            leaving = true
            animator?.cancel()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = EXIT
                interpolator = LinearInterpolator()
                addUpdateListener {
                    exit = it.animatedValue as Float
                    onMix(exit)
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        post { onGone() }
                    }
                })
                start()
            }
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            super.onDetachedFromWindow()
        }
    }

    /** Puts the welcome screen over the whole window, system bars included. */
    @Suppress("DEPRECATION")
    fun show(activity: Activity, root: FrameLayout) {
        val window = activity.window
        // The window itself, not root: centred exactly like Android's own start screen
        val decor = window.decorView as ViewGroup
        val oldStatus = window.statusBarColor
        val oldNavigation = window.navigationBarColor
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        val oldIcons = if (Build.VERSION.SDK_INT >= 30) window.insetsController?.systemBarsAppearance ?: 0
        else decor.systemUiVisibility

        fun icons(value: Int) {
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.setSystemBarsAppearance(value, light)
            } else {
                decor.systemUiVisibility = value
            }
        }
        fun bars(status: Int, navigation: Int) {
            if (Build.VERSION.SDK_INT < 35) {
                window.statusBarColor = status
                window.navigationBarColor = navigation
            }
        }

        bars(BACKGROUND, BACKGROUND)
        // dark bar icons on the cream screen
        icons(
            if (Build.VERSION.SDK_INT >= 30) light
            else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        )

        val view = SplashView(activity)
        val blend = ArgbEvaluator()
        var iconsBack = false
        view.onMix = { f ->
            // root.parent == null: the screen was rebuilt (theme changed) and set its own bar colours
            if (root.parent != null) {
                bars(
                    blend.evaluate(f, BACKGROUND, oldStatus) as Int,
                    blend.evaluate(f, BACKGROUND, oldNavigation) as Int
                )
                if (f > 0.5f && !iconsBack) {
                    iconsBack = true
                    icons(oldIcons)
                }
            }
        }
        decor.addView(view, FrameLayout.LayoutParams(-1, -1))
        view.start { decor.removeView(view) }
    }
}