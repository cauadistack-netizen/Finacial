package com.aurora.cam.studio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/** Ícones de traço fino (estilo de app de fotos), desenhados por código. */
class FeedIcon(ctx: Context, var kind: Kind, var color: Int = Color.WHITE, var filled: Boolean = false) : View(ctx) {
    enum class Kind { HEART, COMMENT, SEND, BOOKMARK, MORE, GRID, REELS, TAGGED, HOME, SEARCH, ADD, CAROUSEL, PLAY, MENU, BACK, MUSIC, ADD_PERSON }

    override fun onDraw(c: Canvas) {
        val s = minOf(width, height).toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = this@FeedIcon.color; style = if (filled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
            strokeWidth = s * 0.075f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        c.save(); c.translate((width - s) / 2, (height - s) / 2)
        val u = s / 24f
        fun P(vararg xy: Float) = Path().apply { moveTo(xy[0] * u, xy[1] * u); var i = 2; while (i < xy.size) { lineTo(xy[i] * u, xy[i + 1] * u); i += 2 } }
        when (kind) {
            Kind.HEART -> c.drawPath(Path().apply {
                moveTo(12 * u, 20.5f * u); cubicTo(5 * u, 15.5f * u, 2.5f * u, 12 * u, 2.5f * u, 8.6f * u); cubicTo(2.5f * u, 5.6f * u, 4.8f * u, 3.5f * u, 7.4f * u, 3.5f * u)
                cubicTo(9.3f * u, 3.5f * u, 11 * u, 4.6f * u, 12 * u, 6.2f * u); cubicTo(13 * u, 4.6f * u, 14.7f * u, 3.5f * u, 16.6f * u, 3.5f * u)
                cubicTo(19.2f * u, 3.5f * u, 21.5f * u, 5.6f * u, 21.5f * u, 8.6f * u); cubicTo(21.5f * u, 12 * u, 19 * u, 15.5f * u, 12 * u, 20.5f * u); close() }, p)
            Kind.COMMENT -> c.drawPath(Path().apply { addArc(RectF(2.8f * u, 3 * u, 21.2f * u, 21 * u), 115f, 330f); lineTo(4.3f * u, 21.2f * u); lineTo(5.6f * u, 17.2f * u) }, p)
            Kind.SEND -> { c.drawPath(P(22f, 3f, 9.2f, 10.1f, 3f, 3f, 22f, 3f, 14.8f, 21f, 9.2f, 10.1f), p) }
            Kind.BOOKMARK -> c.drawPath(P(5f, 3f, 19f, 3f, 19f, 21f, 12f, 14.5f, 5f, 21f, 5f, 3f), p)
            Kind.MORE -> { p.style = Paint.Style.FILL; for (x in listOf(5f, 12f, 19f)) c.drawCircle(x * u, 12 * u, 1.5f * u, p) }
            Kind.GRID -> { c.drawRect(3 * u, 3 * u, 21 * u, 21 * u, p); c.drawLine(9 * u, 3 * u, 9 * u, 21 * u, p); c.drawLine(15 * u, 3 * u, 15 * u, 21 * u, p); c.drawLine(3 * u, 9 * u, 21 * u, 9 * u, p); c.drawLine(3 * u, 15 * u, 21 * u, 15 * u, p) }
            Kind.REELS -> { c.drawRoundRect(RectF(2.5f * u, 2.5f * u, 21.5f * u, 21.5f * u), 5 * u, 5 * u, p); c.drawLine(2.5f * u, 8 * u, 21.5f * u, 8 * u, p)
                c.drawLine(8 * u, 2.5f * u, 11 * u, 8 * u, p); c.drawLine(14 * u, 2.5f * u, 17 * u, 8 * u, p)
                c.drawPath(P(10f, 11f, 15.5f, 14.5f, 10f, 18f, 10f, 11f), Paint(p).apply { style = Paint.Style.FILL }) }
            Kind.TAGGED -> { c.drawRoundRect(RectF(3 * u, 3 * u, 21 * u, 21 * u), 3 * u, 3 * u, p); c.drawCircle(12 * u, 10 * u, 3 * u, p)
                c.drawArc(RectF(6.5f * u, 14 * u, 17.5f * u, 24 * u), 200f, 140f, false, p) }
            Kind.HOME -> c.drawPath(P(3f, 10f, 12f, 3f, 21f, 10f, 21f, 21f, 15f, 21f, 15f, 14f, 9f, 14f, 9f, 21f, 3f, 21f, 3f, 10f), p)
            Kind.SEARCH -> { c.drawCircle(10.5f * u, 10.5f * u, 7 * u, p); c.drawLine(15.5f * u, 15.5f * u, 21 * u, 21 * u, p) }
            Kind.ADD -> { c.drawRoundRect(RectF(3 * u, 3 * u, 21 * u, 21 * u), 5 * u, 5 * u, p); c.drawLine(12 * u, 7.5f * u, 12 * u, 16.5f * u, p); c.drawLine(7.5f * u, 12 * u, 16.5f * u, 12 * u, p) }
            Kind.CAROUSEL -> { c.drawRoundRect(RectF(7 * u, 3 * u, 21 * u, 17 * u), 2 * u, 2 * u, Paint(p).apply { style = Paint.Style.FILL })
                c.drawPath(P(3f, 7f, 3f, 21f, 17f, 21f), p) }
            Kind.PLAY -> c.drawPath(P(7f, 4f, 20f, 12f, 7f, 20f, 7f, 4f), Paint(p).apply { style = Paint.Style.FILL })
            Kind.MENU -> { for (y in listOf(6f, 12f, 18f)) c.drawLine(3 * u, y * u, 21 * u, y * u, p) }
            Kind.BACK -> c.drawPath(P(15f, 4f, 7f, 12f, 15f, 20f), p)
            Kind.ADD_PERSON -> { c.drawCircle(9 * u, 8 * u, 4 * u, p); c.drawArc(RectF(2 * u, 13.5f * u, 16 * u, 27 * u), 200f, 140f, false, p)
                c.drawLine(19 * u, 7 * u, 19 * u, 15 * u, p); c.drawLine(15 * u, 11 * u, 23 * u, 11 * u, p) }
            Kind.MUSIC -> { c.drawPath(P(9f, 18f, 9f, 5f, 20f, 3f, 20f, 16f), p); c.drawCircle(6.5f * u, 18 * u, 2.5f * u, Paint(p).apply { style = Paint.Style.FILL })
                c.drawCircle(17.5f * u, 16 * u, 2.5f * u, Paint(p).apply { style = Paint.Style.FILL }) }
        }
        c.restore()
    }
}
