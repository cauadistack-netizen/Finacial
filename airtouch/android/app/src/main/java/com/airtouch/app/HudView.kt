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

        // ---- calibração: um alvo que passeia pelos cantos ----
        if (s.calibrating) {
            val cx = s.calX * width
            val cy = s.calY * height
            val pulse = 0.5f + 0.5f * sin(t * 5f)
            paint.style = Paint.Style.FILL
            color(0xFF000A14.toInt(), 90)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.style = Paint.Style.STROKE
            for (k in 0..2) {
                paint.strokeWidth = 2 * dp
                color(magenta, (120 - k * 35) + (40 * pulse).toInt())
                canvas.drawCircle(cx, cy, (22 + k * 14 + 5 * pulse) * dp, paint)
            }
            paint.style = Paint.Style.FILL
            color(white, 255)
            canvas.drawCircle(cx, cy, 5 * dp, paint)
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 15 * dp
            paint.isFakeBoldText = true
            val mx = width / 2f
            val my = height / 2f + if (s.calY > 0.4f && s.calY < 0.6f) 110 * dp else 0f
            canvas.drawText("OLHE PARA A BOLINHA", mx, my, paint)
            paint.textSize = 12 * dp
            color(white, 200)
            canvas.drawText("aponte o rosto e olhe para ela", mx, my + 20 * dp, paint)
            val bw = 160 * dp
            rect.set(mx - bw / 2, my + 32 * dp, mx + bw / 2, my + 38 * dp)
            color(white, 60)
            canvas.drawRoundRect(rect, 3 * dp, 3 * dp, paint)
            rect.set(mx - bw / 2, my + 32 * dp, mx - bw / 2 + bw * s.progress.coerceIn(0f, 1f), my + 38 * dp)
            color(magenta, 255)
            canvas.drawRoundRect(rect, 3 * dp, 3 * dp, paint)
            animate = true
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
        if (s.visible && s.showCursor && !s.calibrating) {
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
