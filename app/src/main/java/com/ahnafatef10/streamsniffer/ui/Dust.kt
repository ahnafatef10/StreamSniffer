package com.ahnafatef10.streamsniffer.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * A view turns to dust that streams, left side first, into another spot (Thanos / Telegram style).
 * The dust is painted in the host's overlay, so it takes no part in any layout.
 */
object Dust {
    private const val MS = 850L

    private class Grain(
        val src: Rect, val x: Float, val y: Float, val delay: Float,
        val swayX: Float, val swayY: Float, val aim: Float
    )

    /**
     * [view] must be inside [host]; only its part between [clipTop] and [clipBottom] (host coordinates) is used.
     * [target] is asked on every frame, so the spot may move. Returns false if no picture of the view could be made.
     */
    fun play(host: ViewGroup, view: View, clipTop: Int, clipBottom: Int,
             target: () -> RectF, done: () -> Unit): Boolean {
        if (view.width <= 0 || view.height <= 0) return false
        // The row's solid background is left out of the picture: only the thumbnail, text and button turn to dust
        val back = view.background
        view.background = null
        val shot = try {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        } catch (e: IllegalArgumentException) {
            return false // a hardware bitmap cannot be drawn this way
        } finally {
            view.background = back
        }
        val box = Rect(0, 0, view.width, view.height)
        host.offsetDescendantRectToMyCoords(view, box)

        val dp = view.resources.displayMetrics.density
        val cell = (3 * dp).toInt().coerceAtLeast(2)
        val pixels = IntArray(cell * cell)
        val grains = ArrayList<Grain>()
        for (top in 0 until shot.height step cell) {
            val y = box.top + top
            if (y < clipTop || y >= clipBottom) continue
            for (left in 0 until shot.width step cell) {
                val w = minOf(cell, shot.width - left)
                val h = minOf(cell, shot.height - top)
                shot.getPixels(pixels, 0, w, left, top, w, h)
                if ((0 until w * h).none { pixels[it] ushr 24 > 40 }) continue // nothing there
                grains.add(
                    Grain(
                        Rect(left, top, left + w, top + h), (box.left + left).toFloat(), y.toFloat(),
                        left.toFloat() / shot.width * 0.35f + Random.nextFloat() * 0.15f,
                        (Random.nextFloat() - 0.5f) * 28 * dp, (Random.nextFloat() - 0.7f) * 30 * dp,
                        Random.nextFloat()
                    )
                )
            }
        }

        var t = 0f
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val spot = RectF()
        val dust = object : Drawable() {
            override fun draw(canvas: Canvas) {
                val to = target()
                for (g in grains) {
                    val p = ((t - g.delay) / (1f - g.delay)).coerceIn(0f, 1f)
                    if (p >= 1f) continue
                    val pull = p * p
                    val puff = sin(p * PI).toFloat()
                    val x = g.x + (to.left + g.aim * to.width() - g.x) * pull + g.swayX * puff
                    val y = g.y + (to.centerY() - g.y) * pull + g.swayY * puff
                    val size = 1f - 0.6f * p
                    spot.set(x, y, x + g.src.width() * size, y + g.src.height() * size)
                    paint.alpha = (255 * (1f - p * p * p)).toInt()
                    canvas.drawBitmap(shot, g.src, spot, paint)
                }
            }

            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(colorFilter: ColorFilter?) {}

            @Deprecated("Deprecated in Java")
            override fun getOpacity() = PixelFormat.TRANSLUCENT
        }
        dust.setBounds(0, 0, host.width, (host.parent as? View)?.height ?: host.height)
        host.overlay.add(dust)

        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = MS
        anim.interpolator = LinearInterpolator()
        anim.addUpdateListener {
            t = it.animatedValue as Float
            dust.invalidateSelf()
        }
        anim.onEnd {
            host.overlay.remove(dust)
            done()
        }
        anim.start()
        return true
    }
}
