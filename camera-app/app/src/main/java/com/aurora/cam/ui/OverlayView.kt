package com.aurora.cam.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

/** Sobreposições do preview: grade, anel de foco, focus peaking e nível. */
class OverlayView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var gridMode = 1
        set(v) { field = v; invalidate() }
    private var focusX = -1f
    private var focusY = -1f
    private var focusTime = 0L
    private var peaking: Bitmap? = null
    /** inclinação do aparelho em graus (0 = nivelado) */
    var tilt = Float.NaN
        set(v) { field = v; invalidate() }

    private val gridPaint = Paint().apply { color = Color.argb(110, 255, 255, 255); strokeWidth = 1.5f }
    private val focusPaint = Paint().apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3f; isAntiAlias = true
    }
    private val levelPaint = Paint().apply { strokeWidth = 3f; isAntiAlias = true }
    private val peakPaint = Paint().apply { isFilterBitmap = false }
    private val dst = RectF()
    private val src = Rect()

    fun showFocus(x: Float, y: Float) {
        focusX = x; focusY = y; focusTime = System.currentTimeMillis()
        invalidate()
    }

    fun setPeaking(b: Bitmap?) {
        peaking = b
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        peaking?.let {
            src.set(0, 0, it.width, it.height)
            dst.set(0f, 0f, w, h)
            c.drawBitmap(it, src, dst, peakPaint)
        }
        when (gridMode) {
            1 -> {
                for (i in 1..2) {
                    c.drawLine(w * i / 3, 0f, w * i / 3, h, gridPaint)
                    c.drawLine(0f, h * i / 3, w, h * i / 3, gridPaint)
                }
            }
            2 -> {
                for (i in 1..3) {
                    c.drawLine(w * i / 4, 0f, w * i / 4, h, gridPaint)
                    c.drawLine(0f, h * i / 4, w, h * i / 4, gridPaint)
                }
                c.drawLine(0f, 0f, w, h, gridPaint)
                c.drawLine(w, 0f, 0f, h, gridPaint)
            }
        }
        if (gridMode > 0 && !tilt.isNaN()) {
            val leveled = abs(tilt) < 1.0f
            levelPaint.color = if (leveled) com.aurora.cam.ui.Y2K.PINK else Color.argb(180, 255, 255, 255)
            c.save()
            c.rotate(-tilt, w / 2, h / 2)
            c.drawLine(w / 2 - 90, h / 2, w / 2 - 20, h / 2, levelPaint)
            c.drawLine(w / 2 + 20, h / 2, w / 2 + 90, h / 2, levelPaint)
            c.restore()
        }
        val age = System.currentTimeMillis() - focusTime
        if (focusX >= 0 && age < 1500) {
            val r = 70f - (age.coerceAtMost(250) / 250f) * 20f
            focusPaint.alpha = (255 * (1f - age / 1500f)).toInt().coerceIn(0, 255)
            c.drawCircle(focusX, focusY, r, focusPaint)
            postInvalidateDelayed(16)
        }
    }
}
