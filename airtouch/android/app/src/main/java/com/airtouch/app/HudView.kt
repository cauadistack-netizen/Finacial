package com.airtouch.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.sin

/** Desenha o cursor neon, rastro, anéis de progresso e o mini painel da mão. */
class HudView(ctx: Context) : View(ctx) {

    private val dp = ctx.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private val cyan = 0xFF00E5FF.toInt()
    private val magenta = 0xFFFF2BD6.toInt()
    private val lime = 0xFF9DFF5B.toInt()
    private val white = 0xFFFFFFFF.toInt()

    private var state: HudState? = null

    // posição desenhada: corre atrás da posição real a cada quadro da tela (60x por segundo),
    // então o cursor desliza liso mesmo quando a câmera entrega menos quadros
    private var drawX = -1f
    private var drawY = -1f
    private val trail = ArrayList<FloatArray>()
    private val ripples = ArrayList<FloatArray>() // x, y, t0

    private val connections = intArrayOf(
        0, 1, 1, 2, 2, 3, 3, 4,
        0, 5, 5, 6, 6, 7, 7, 8,
        5, 9, 9, 10, 10, 11, 11, 12,
        9, 13, 13, 14, 14, 15, 15, 16,
        13, 17, 17, 18, 18, 19, 19, 20,
        0, 17
    )

    fun update(s: HudState) {
        state = s
        if (s.visible && s.showCursor && width > 0) {
            trail.add(floatArrayOf(s.x * width, s.y * height))
            while (trail.size > 16) trail.removeAt(0)
        } else {
            trail.clear()
        }
        invalidate()
    }

    fun ripple(nx: Float, ny: Float) {
        if (width <= 0) return
        ripples.add(floatArrayOf(nx * width, ny * height, SystemClock.uptimeMillis().toFloat()))
        invalidate()
    }

    private fun color(c: Int, alpha: Int) {
        paint.color = c
        paint.alpha = alpha.coerceIn(0, 255)
    }

    override fun onDraw(canvas: Canvas) {
        val s = state ?: return
        val now = SystemClock.uptimeMillis()
        val tx = s.x * width
        val ty = s.y * height
        if (drawX < 0f || !s.visible) { drawX = tx; drawY = ty }
        drawX += (tx - drawX) * 0.45f
        drawY += (ty - drawY) * 0.45f
        val t = (now % 100000L) / 1000f
        var animate = false

        // ---- pílula de status no topo ----
        if (s.status.isNotEmpty()) {
            paint.style = Paint.Style.FILL
            paint.textSize = 12 * dp
            paint.isFakeBoldText = true
            val tw = paint.measureText(s.status)
            val w = tw + 28 * dp
            val h = 26 * dp
            val l = (width - w) / 2f
            val top = 36 * dp
            rect.set(l, top, l + w, top + h)
            color(0xFF000A14.toInt(), 170)
            canvas.drawRoundRect(rect, h / 2, h / 2, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f * dp
            color(if (s.source == 2) magenta else cyan, 220)
            canvas.drawRoundRect(rect, h / 2, h / 2, paint)
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.CENTER
            color(white, 255)
            canvas.drawText(s.status, width / 2f, top + h / 2 + 4.5f * dp, paint)
        }

        // ---- borda acesa: dali dá para deslizar (início, voltar, notificações...)
        if (s.edge != Edge.NONE) {
            val th = 6 * dp
            val w = width.toFloat()
            val h = height.toFloat()
            when (s.edge) {
                Edge.BOTTOM -> rect.set(w * 0.25f, h - th - 4 * dp, w * 0.75f, h - 4 * dp)
                Edge.LEFT -> rect.set(2 * dp, h * 0.3f, 2 * dp + th, h * 0.7f)
                Edge.RIGHT -> rect.set(w - th - 2 * dp, h * 0.3f, w - 2 * dp, h * 0.7f)
                Edge.TOP -> rect.set(w * 0.25f, 4 * dp, w * 0.75f, 4 * dp + th)
                Edge.NONE -> {}
            }
            paint.style = Paint.Style.FILL
            for (k in 3 downTo 1) {
                color(lime, 40 * (4 - k))
                val g = k * 4 * dp
                canvas.drawRoundRect(rect.left - g, rect.top - g, rect.right + g, rect.bottom + g, th + g, th + g, paint)
            }
            color(lime, 255)
            canvas.drawRoundRect(rect, th, th, paint)
            animate = true
        }

        // ---- barra lateral (voltar, início, recentes, notificações)
        if (s.dock.isNotEmpty() && s.status.isNotEmpty()) {
            val first = s.dock.first()
            val last = s.dock.last()
            rect.set(first.x0 * width - 4 * dp, first.y0 * height - 4 * dp, last.x1 * width + 2 * dp, last.y1 * height + 4 * dp)
            paint.style = Paint.Style.FILL
            color(0xFF000A14.toInt(), 150)
            canvas.drawRoundRect(rect, 18 * dp, 18 * dp, paint)
            for (item in s.dock) {
                val cxI = (item.x0 + item.x1) / 2f * width
                val cyI = (item.y0 + item.y1) / 2f * height
                val hot = s.hover === item
                paint.style = Paint.Style.FILL
                color(if (hot) cyan else white, if (hot) 90 else 30)
                canvas.drawCircle(cxI, cyI, 22 * dp, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * dp
                color(cyan, if (hot) 255 else 120)
                canvas.drawCircle(cxI, cyI, 22 * dp, paint)
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 18 * dp
                paint.isFakeBoldText = true
                color(white, 240)
                canvas.drawText(item.icon, cxI, cyI + 6 * dp, paint)
            }
            val hv = s.hover
            if (hv != null) {
                paint.textSize = 12 * dp
                paint.textAlign = Paint.Align.RIGHT
                val ty = (hv.y0 + hv.y1) / 2f * height + 4 * dp
                val tx = hv.x0 * width - 10 * dp
                val tw = paint.measureText(hv.name)
                rect.set(tx - tw - 8 * dp, ty - 14 * dp, tx + 6 * dp, ty + 6 * dp)
                color(0xFF000A14.toInt(), 200)
                canvas.drawRoundRect(rect, 10 * dp, 10 * dp, paint)
                color(white, 255)
                canvas.drawText(hv.name, tx, ty, paint)
            }
        }

        // ---- mini painel com o esqueleto da mão ----
        val hand = s.hand
        if (hand != null && hand.size >= 42) {
            val size = 104 * dp
            val l = width - size - 12 * dp
            val top = height - size - 110 * dp
            rect.set(l, top, l + size, top + size)
            paint.style = Paint.Style.FILL
            color(0xFF000A14.toInt(), 150)
            canvas.drawRoundRect(rect, 14 * dp, 14 * dp, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f * dp
            color(cyan, 200)
            canvas.drawRoundRect(rect, 14 * dp, 14 * dp, paint)
            val pad = 10 * dp
            val inner = size - 2 * pad
            fun sx(i: Int) = l + pad + hand[i * 2] * inner
            fun sy(i: Int) = top + pad + hand[i * 2 + 1] * inner
            // a "tela no ar": deixe a ponta do indicador dentro deste quadrado
            s.box?.let { bx ->
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * dp
                color(lime, 200)
                canvas.drawRect(l + pad + bx[0] * inner, top + pad + bx[1] * inner,
                    l + pad + bx[2] * inner, top + pad + bx[3] * inner, paint)
            }
            paint.strokeWidth = 2 * dp
            color(cyan, 230)
            var i = 0
            while (i < connections.size) {
                canvas.drawLine(sx(connections[i]), sy(connections[i]), sx(connections[i + 1]), sy(connections[i + 1]), paint)
                i += 2
            }
            paint.style = Paint.Style.FILL
            color(magenta, 255)
            for (k in 0 until 21) canvas.drawCircle(sx(k), sy(k), 2.5f * dp, paint)
        }

        // ---- cursor ----
        if (s.visible && s.showCursor) {
            val cx = drawX
            val cy = drawY
            val col = if (s.source == 2) magenta else cyan

            // rastro
            paint.style = Paint.Style.FILL
            for (i in trail.indices) {
                val a = (i + 1f) / trail.size
                color(col, (70 * a).toInt())
                canvas.drawCircle(trail[i][0], trail[i][1], (2 + 7 * a) * dp, paint)
            }

            val r = (if (s.grabbing) 20 else 26) * dp

            // brilho (anéis largos e fracos)
            paint.style = Paint.Style.STROKE
            for (k in 0..3) {
                paint.strokeWidth = (3 + k * 5) * dp
                color(col, 46 - k * 10)
                canvas.drawCircle(cx, cy, r, paint)
            }
            // anel principal
            paint.strokeWidth = 2 * dp
            color(col, 255)
            canvas.drawCircle(cx, cy, r, paint)

            if (s.grabbing) {
                paint.style = Paint.Style.FILL
                color(col, 90)
                canvas.drawCircle(cx, cy, r, paint)
            }

            // arcos girando
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3 * dp
            paint.strokeCap = Paint.Cap.ROUND
            val ro = r + 9 * dp
            rect.set(cx - ro, cy - ro, cx + ro, cy + ro)
            color(white, 200)
            canvas.drawArc(rect, t * 140f, 50f, false, paint)
            canvas.drawArc(rect, t * 140f + 180f, 50f, false, paint)

            // ponto central
            paint.style = Paint.Style.FILL
            color(white, 255)
            canvas.drawCircle(cx, cy, 3 * dp, paint)

            // progresso
            if (s.progress > 0f) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 5 * dp
                val rp = r - 1 * dp
                rect.set(cx - rp, cy - rp, cx + rp, cy + rp)
                color(lime, 255)
                canvas.drawArc(rect, -90f, 360f * s.progress, false, paint)
            }
            paint.strokeCap = Paint.Cap.BUTT

            // texto
            val label = s.label
            if (label != null) {
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 13 * dp
                paint.isFakeBoldText = true
                val ty = if (cy > 110 * dp) cy - 52 * dp else cy + 66 * dp
                val tw = paint.measureText(label)
                rect.set(cx - tw / 2 - 10 * dp, ty - 15 * dp, cx + tw / 2 + 10 * dp, ty + 7 * dp)
                color(0xFF000A14.toInt(), 190)
                canvas.drawRoundRect(rect, 11 * dp, 11 * dp, paint)
                color(white, 255)
                canvas.drawText(label, cx, ty, paint)
            }
            animate = true
        }

        // ---- ondas ao tocar ----
        val it = ripples.iterator()
        while (it.hasNext()) {
            val rp = it.next()
            val age = (now - rp[2].toLong()) / 450f
            if (age >= 1f) {
                it.remove()
                continue
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3 * dp
            color(lime, ((1f - age) * 230).toInt())
            canvas.drawCircle(rp[0], rp[1], (18 + 70 * age) * dp, paint)
            animate = true
        }

        if (animate) postInvalidateOnAnimation()
    }
}
