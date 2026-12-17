package app.azaan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/** The sound bars on the masjid card: they move while audio plays and rest, faint, otherwise. */
class WaveView(ctx: Context, attrs: AttributeSet?) : View(ctx, attrs) {
    var color = 0
        set(v) { field = v; invalidate() }
    var active = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = resources.displayMetrics.density
    private var phase = 0f

    override fun onDraw(c: Canvas) {
        val gap = 3 * dp; val w = 4 * dp
        val n = ((width + gap) / (w + gap)).toInt().coerceAtLeast(1)
        val x0 = (width - (n * w + (n - 1) * gap)) / 2
        paint.color = color
        paint.alpha = if (active) 235 else 70
        for (i in 0 until n) {
            val base = abs(sin(i * 1.7) * 0.62 + sin(i * 0.6) * 0.3).toFloat()
            val f = if (active) (0.25f + 0.75f * abs(sin(i * 0.9f + phase) * 0.6f + sin(i * 0.37f - phase * 1.3f) * 0.4f)) else 0.18f + base * 0.35f
            val h = (height * f).coerceAtLeast(w)
            val x = x0 + i * (w + gap); val y = (height - h) / 2
            c.drawRoundRect(x, y, x + w, y + h, w / 2, w / 2, paint)
        }
        if (active && isShown) { phase += 0.12f; postInvalidateDelayed(60) }
    }
}
