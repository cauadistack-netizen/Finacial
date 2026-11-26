package com.aurora.cam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/** Histograma de luminância ao vivo. */
class HistogramView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val bins = IntArray(64)
    private val fill = Paint().apply { color = Color.argb(200, 255, 255, 255); isAntiAlias = true }
    private val bg = Paint().apply { color = Color.argb(110, 0, 0, 0) }
    private val clip = Paint().apply { color = Color.argb(230, 255, 80, 80) }
    private val path = Path()

    fun update(src: IntArray) {
        System.arraycopy(src, 0, bins, 0, 64)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRoundRect(0f, 0f, w, h, 12f, 12f, bg)
        val max = (bins.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
        path.reset()
        path.moveTo(0f, h)
        for (i in 0 until 64) {
            val x = i / 63f * w
            val y = h - (bins[i] / max) * (h - 6f)
            path.lineTo(x, y)
        }
        path.lineTo(w, h)
        path.close()
        c.drawPath(path, fill)
        // alerta de altas luzes estouradas
        if (bins[63] > max * 0.15f) c.drawRect(w - 6f, 0f, w, h, clip)
        if (bins[0] > max * 0.15f) c.drawRect(0f, 0f, 6f, h, clip)
    }
}
