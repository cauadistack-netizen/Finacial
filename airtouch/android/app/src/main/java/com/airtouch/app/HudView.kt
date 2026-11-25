package com.airtouch.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * O visual "ficção científica": mão holográfica, cursor com mira, bordas que acendem,
 * menu em roda, feixe de zoom e animação de "sistema online".
 */
class HudView(ctx: Context) : View(ctx) {

    private val dp = ctx.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    // "brilho": traço largo e transparente por baixo (leve para a placa de vídeo, sem travar o celular)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private val cyan = 0xFF00E5FF.toInt()
    private val magenta = 0xFFFF2BD6.toInt()
    private val violet = 0xFF8A5CFF.toInt()
    private val lime = 0xFF9DFF5B.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val ink = 0xFF000A14.toInt()

    private var state: HudState? = null

    // posição desenhada: corre atrás da posição real a cada quadro da tela (60x por segundo)
    private var drawX = -1f
    private var drawY = -1f
    private val trail = ArrayList<FloatArray>()
    private val ripples = ArrayList<FloatArray>() // x, y, t0
    private var bootAt = 0L
    private var menuRef: List<MenuSlot>? = null
    private var menuAt = 0L

    private val bones = intArrayOf(
        0, 1, 1, 2, 2, 3, 3, 4,
        0, 5, 5, 6, 6, 7, 7, 8,
        5, 9, 9, 10, 10, 11, 11, 12,
        9, 13, 13, 14, 14, 15, 15, 16,
        13, 17, 17, 18, 18, 19, 19, 20,
        0, 17
    )

    fun update(s: HudState) {
        if (state?.status.isNullOrEmpty() && s.status.isNotEmpty()) bootAt = SystemClock.uptimeMillis()
        if (s.menu !== menuRef) { menuRef = s.menu; menuAt = SystemClock.uptimeMillis() } // roda nova: anima
        state = s
        if (s.visible && s.showCursor && width > 0 && drawX >= 0f) {
            trail.add(floatArrayOf(drawX, drawY))
            while (trail.size > 14) trail.removeAt(0)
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

    private fun color(p: Paint, c: Int, alpha: Int) {
        p.color = c
        p.alpha = alpha.coerceIn(0, 255)
    }

    private fun color(c: Int, alpha: Int) = color(paint, c, alpha)

    /** Ponto da câmera → ponto da tela, pela "tela no ar". */
    private fun mapX(s: HudState, x: Float): Float {
        val b = s.box ?: return x * width
        return (x - b[0]) / (b[2] - b[0]) * width
    }

    private fun mapY(s: HudState, y: Float): Float {
        val b = s.box ?: return y * height
        return (y - b[1]) / (b[3] - b[1]) * height
    }

    override fun onDraw(canvas: Canvas) {
        val s = state ?: return
        val now = SystemClock.uptimeMillis()
        val t = (now % 100000L) / 1000f
        var animate = false
        val w = width.toFloat()
        val h = height.toFloat()

        val tx = s.x * w
        val ty = s.y * h
        if (drawX < 0f || !s.visible) { drawX = tx; drawY = ty }
        drawX += (tx - drawX) * 0.38f
        drawY += (ty - drawY) * 0.38f

        // ---- "sistema online"
        val boot = (now - bootAt) / 1600f
        if (bootAt > 0 && boot < 1f) {
            val cx = w / 2; val cy = h / 2
            paint.style = Paint.Style.STROKE
            for (k in 0..2) {
                val a = ((boot - k * 0.15f) * 1.4f).coerceIn(0f, 1f)
                paint.strokeWidth = 2 * dp
                color(cyan, ((1f - a) * 200).toInt())
                canvas.drawCircle(cx, cy, (20 + a * 220) * dp, paint)
            }
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 20 * dp
            paint.isFakeBoldText = true
            color(cyan, (sin(boot * Math.PI).toFloat() * 255).toInt())
            canvas.drawText("AIRTOUCH ONLINE", cx, cy + 8 * dp, paint)
            animate = true
        }

        // ---- pílula de status no topo
        if (s.status.isNotEmpty()) {
            paint.style = Paint.Style.FILL
            paint.textSize = 12 * dp
            paint.isFakeBoldText = true
            val text = "◢ AIRTOUCH ◣  ${s.status}"
            val tw = paint.measureText(text)
            val pw = tw + 28 * dp
            val ph = 26 * dp
            val l = (w - pw) / 2f
            val top = 36 * dp
            rect.set(l, top, l + pw, top + ph)
            color(ink, 175)
            canvas.drawRoundRect(rect, ph / 2, ph / 2, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f * dp
            color(if (s.grabbing) magenta else cyan, 230)
            canvas.drawRoundRect(rect, ph / 2, ph / 2, paint)
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.CENTER
            color(white, 255)
            canvas.drawText(text, w / 2f, top + ph / 2 + 4.5f * dp, paint)
        }

        // ---- modo controle remoto: sem cursor; mãozinha embaixo + aviso grande da ação no meio
        if (s.remote) {
            s.hand?.let { drawHand(canvas, it, w / 2f, h - 120 * dp, if (s.grabbing) magenta else cyan, 0.8f) }
            if (s.progress > 0f) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 4 * dp
                rect.set(w / 2f - 40 * dp, h - 190 * dp, w / 2f + 40 * dp, h - 110 * dp)
                color(lime, 230)
                canvas.drawArc(rect, -90f, 360f * s.progress, false, paint)
            }
            val label = s.label
            if (label != null) {
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 26 * dp
                paint.isFakeBoldText = true
                val tw = paint.measureText(label)
                rect.set(w / 2f - tw / 2 - 26 * dp, h / 2f - 40 * dp, w / 2f + tw / 2 + 26 * dp, h / 2f + 24 * dp)
                color(ink, 200)
                canvas.drawRoundRect(rect, 30 * dp, 30 * dp, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2 * dp
                color(cyan, 230)
                canvas.drawRoundRect(rect, 30 * dp, 30 * dp, paint)
                paint.style = Paint.Style.FILL
                color(white, 255)
                canvas.drawText(label, w / 2f, h / 2f + 2 * dp, paint)
            }
            animate = true
            if (animate) postInvalidateOnAnimation()
            return
        }

        // ---- linha de varredura (bem fraquinha) enquanto vê a mão
        if (s.visible && s.showCursor) {
            val sy = (t * 0.35f % 1f) * h
            paint.style = Paint.Style.FILL
            color(cyan, 18)
            canvas.drawRect(0f, sy, w, sy + 2 * dp, paint)
            animate = true
        }

        // ---- borda acesa: dali dá para deslizar
        if (s.edge != Edge.NONE && s.showCursor) {
            val th = 6 * dp
            when (s.edge) {
                Edge.BOTTOM -> rect.set(w * 0.25f, h - th - 4 * dp, w * 0.75f, h - 4 * dp)
                Edge.LEFT -> rect.set(2 * dp, h * 0.3f, 2 * dp + th, h * 0.7f)
                Edge.RIGHT -> rect.set(w - th - 2 * dp, h * 0.3f, w - 2 * dp, h * 0.7f)
                Edge.TOP -> rect.set(w * 0.25f, 4 * dp, w * 0.75f, 4 * dp + th)
                Edge.NONE -> {}
            }
            glow.style = Paint.Style.FILL
            color(glow, lime, 90)
            canvas.drawRoundRect(rect.left - 5 * dp, rect.top - 5 * dp, rect.right + 5 * dp, rect.bottom + 5 * dp, th + 5 * dp, th + 5 * dp, glow)
            paint.style = Paint.Style.FILL
            color(lime, 255)
            canvas.drawRoundRect(rect, th, th, paint)
            animate = true
        }

        // ---- mãozinha holográfica do tamanho de um cursor, presa na ponta do cursor
        if (s.showCursor && s.visible) {
            s.hand2?.let { drawHand(canvas, it, mapX(s, it[16]), mapY(s, it[17]), violet, 0.6f) }
            s.hand?.let { drawHand(canvas, it, drawX, drawY, if (s.grabbing) magenta else cyan, 0.9f) }
        }

        // ---- feixe de zoom entre os dois indicadores
        val h1 = s.hand
        val h2 = s.hand2
        if (s.zoom > 0f && h1 != null && h2 != null && s.showCursor) {
            val ax = mapX(s, h1[16]); val ay = mapY(s, h1[17])
            val bx = mapX(s, h2[16]); val by = mapY(s, h2[17])
            glow.style = Paint.Style.STROKE
            glow.strokeWidth = 8 * dp
            color(glow, magenta, 90)
            canvas.drawLine(ax, ay, bx, by, glow)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3 * dp
            color(white, 230)
            canvas.drawLine(ax, ay, bx, by, paint)
            val mx = (ax + bx) / 2; val my = (ay + by) / 2
            paint.strokeWidth = 2 * dp
            color(magenta, 255)
            canvas.drawCircle(mx, my, 26 * dp * s.zoom.coerceIn(0.4f, 3f), paint)
            animate = true
        }

        // ---- menu em roda (abre com os itens saindo do meio)
        val menu = s.menu
        if (menu != null && s.showCursor) {
            val age = ((now - menuAt) / 340f).coerceIn(0f, 1f)
            paint.style = Paint.Style.FILL
            color(ink, (150 * min(1f, age * 2)).toInt())
            canvas.drawRect(0f, 0f, w, h, paint)
            val cx = w / 2; val cy = h / 2
            // anéis girando no fundo
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f * dp
            for (k in 0..1) {
                val rr = (110 + k * 46) * dp * easeOut(age)
                rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
                color(cyan, 50 - k * 15)
                canvas.drawArc(rect, (if (k == 0) t * 40f else -t * 30f), 300f, false, paint)
            }
            for ((idx, slot) in menu.withIndex()) {
                val a = itemAnim(age, idx, menu.size)
                color(cyan, (70 * a).toInt())
                canvas.drawLine(cx, cy, cx + (slot.cx * w - cx) * a, cy + (slot.cy * h - cy) * a, paint)
            }
            // centro: título; dentro de uma roda de dentro, o meio é "voltar"
            rect.set(cx - 50 * dp, cy - 50 * dp, cx + 50 * dp, cy + 50 * dp)
            paint.strokeWidth = 3 * dp
            color(cyan, 220)
            canvas.drawArc(rect, t * 90f, 270f * easeOut(age), false, paint)
            paint.style = Paint.Style.FILL
            color(ink, 230)
            canvas.drawCircle(cx, cy, 44 * dp, paint)
            paint.textAlign = Paint.Align.CENTER
            paint.isFakeBoldText = true
            paint.textSize = 12 * dp
            color(white, 255)
            canvas.drawText(s.menuTitle, cx, cy + (if (s.menuDepth > 0) -2 else 5) * dp, paint)
            if (s.menuDepth > 0) {
                paint.textSize = 10 * dp
                color(cyan, 255)
                canvas.drawText("◀ VOLTAR", cx, cy + 14 * dp, paint)
            }
            for ((idx, slot) in menu.withIndex()) {
                val a = itemAnim(age, idx, menu.size)
                if (a <= 0f) continue
                val hot = s.menuHover === slot
                val r = slot.rx * w * (if (hot) 1.12f else 1f) * (0.4f + 0.6f * a)
                val sx = cx + (slot.cx * w - cx) * a
                val sy = cy + (slot.cy * h - cy) * a
                if (hot) {
                    glow.style = Paint.Style.FILL
                    color(glow, cyan, 80)
                    canvas.drawCircle(sx, sy, r + 10 * dp, glow)
                }
                paint.style = Paint.Style.FILL
                color(ink, (225 * a).toInt())
                canvas.drawCircle(sx, sy, r, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2 * dp
                color(if (hot) white else cyan, ((if (hot) 255 else 200) * a).toInt())
                canvas.drawCircle(sx, sy, r, paint)
                paint.style = Paint.Style.FILL
                paint.textSize = 22 * dp * (0.5f + 0.5f * a)
                color(white, (255 * a).toInt())
                canvas.drawText(slot.item.icon, sx, sy + 4 * dp, paint)
                paint.textSize = 9.5f * dp
                color(if (hot) white else cyan, (255 * a).toInt())
                val more = if (slot.item.children.isNotEmpty()) " ▸" else ""
                canvas.drawText(slot.item.label + more, sx, sy + r * 0.62f, paint)
            }
            animate = true
        }

        // ---- botões laterais (se existirem)
        if (s.dock.isNotEmpty() && s.status.isNotEmpty()) {
            for (item in s.dock) {
                val cxI = (item.x0 + item.x1) / 2f * w
                val cyI = (item.y0 + item.y1) / 2f * h
                val hot = s.hover === item
                paint.style = Paint.Style.FILL
                color(if (hot) cyan else ink, if (hot) 120 else 170)
                canvas.drawCircle(cxI, cyI, 22 * dp, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * dp
                color(cyan, if (hot) 255 else 150)
                canvas.drawCircle(cxI, cyI, 22 * dp, paint)
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 18 * dp
                color(white, 240)
                canvas.drawText(item.icon, cxI, cyI + 6 * dp, paint)
            }
        }

        // ---- cursor com mira
        if (s.visible && s.showCursor) {
            val cx = drawX
            val cy = drawY
            val col = if (s.grabbing) magenta else cyan

            // rastro de cometa: fica mais fino e transparente para trás
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            for (i in 1 until trail.size) {
                val a = i.toFloat() / trail.size
                paint.strokeWidth = (1f + 7f * a) * dp
                color(col, (120 * a * a).toInt())
                canvas.drawLine(trail[i - 1][0], trail[i - 1][1], trail[i][0], trail[i][1], paint)
            }
            if (trail.isNotEmpty()) {
                paint.strokeWidth = 8 * dp
                color(col, 120)
                canvas.drawLine(trail.last()[0], trail.last()[1], cx, cy, paint)
            }
            paint.strokeCap = Paint.Cap.BUTT

            // arrastando: "elástico" do ponto onde começou até o dedo
            s.dragFrom?.let { df ->
                val ax = df[0] * w; val ay = df[1] * h
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2 * dp
                color(magenta, 150)
                canvas.drawLine(ax, ay, cx, cy, paint)
                paint.style = Paint.Style.FILL
                for (k in 1..6) {
                    val f = k / 7f
                    color(white, (200 * (1 - f)).toInt())
                    canvas.drawCircle(ax + (cx - ax) * f, ay + (cy - ay) * f, 2.5f * dp, paint)
                }
                color(magenta, 230)
                canvas.drawCircle(ax, ay, 6 * dp, paint)
            }

            val r = (if (s.grabbing) 16 else 24) * dp
            glow.style = Paint.Style.STROKE
            glow.strokeWidth = 10 * dp
            color(glow, col, 70)
            canvas.drawCircle(cx, cy, r, glow)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * dp
            color(col, 255)
            canvas.drawCircle(cx, cy, r, paint)
            if (s.grabbing) {
                paint.style = Paint.Style.FILL
                color(col, 80)
                canvas.drawCircle(cx, cy, r, paint)
                paint.style = Paint.Style.STROKE
            }

            // marcas da mira girando
            paint.strokeWidth = 2 * dp
            color(white, 220)
            val a0 = r + 6 * dp
            val a1 = r + 14 * dp
            for (k in 0 until 4) {
                val ang = (t * 1.2f + k * Math.PI / 2).toFloat()
                canvas.drawLine(cx + cos(ang) * a0, cy + sin(ang) * a0, cx + cos(ang) * a1, cy + sin(ang) * a1, paint)
            }

            paint.style = Paint.Style.FILL
            color(white, 255)
            canvas.drawCircle(cx, cy, 3 * dp, paint)

            if (s.progress > 0f) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 5 * dp
                paint.strokeCap = Paint.Cap.ROUND
                val rp = r - 1 * dp
                rect.set(cx - rp, cy - rp, cx + rp, cy + rp)
                color(lime, 255)
                canvas.drawArc(rect, -90f, 360f * s.progress, false, paint)
                paint.strokeCap = Paint.Cap.BUTT
            }

            val label = s.label
            if (label != null) {
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 13 * dp
                paint.isFakeBoldText = true
                val ly = if (cy > 110 * dp) cy - 50 * dp else cy + 64 * dp
                val lw = paint.measureText(label)
                val lx = cx.coerceIn(lw / 2 + 12 * dp, max(lw / 2 + 12 * dp, w - lw / 2 - 12 * dp))
                rect.set(lx - lw / 2 - 10 * dp, ly - 15 * dp, lx + lw / 2 + 10 * dp, ly + 7 * dp)
                color(ink, 200)
                canvas.drawRoundRect(rect, 11 * dp, 11 * dp, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1 * dp
                color(col, 200)
                canvas.drawRoundRect(rect, 11 * dp, 11 * dp, paint)
                paint.style = Paint.Style.FILL
                color(white, 255)
                canvas.drawText(label, lx, ly, paint)
            }
            animate = true
        }

        // ---- ondas ao tocar
        val it = ripples.iterator()
        while (it.hasNext()) {
            val rp = it.next()
            val age = (now - rp[2].toLong()) / 500f
            if (age >= 1f) {
                it.remove()
                continue
            }
            paint.style = Paint.Style.STROKE
            for (k in 0..1) {
                val a = (age - k * 0.2f).coerceIn(0f, 1f)
                paint.strokeWidth = (3 - k) * dp
                color(lime, ((1f - a) * 230).toInt())
                canvas.drawCircle(rp[0], rp[1], (14 + 80 * a) * dp, paint)
            }
            animate = true
        }

        if (animate) postInvalidateOnAnimation()
    }

    private fun easeOut(x: Float): Float {
        val c1 = 1.70158f; val c3 = c1 + 1f
        val u = x - 1f
        return 1f + c3 * u * u * u + c1 * u * u   // "easeOutBack": passa um tiquinho e volta
    }

    /** Cada item da roda sai do meio um pouquinho depois do outro. */
    private fun itemAnim(age: Float, idx: Int, n: Int): Float {
        val start = 0.35f * idx / max(1, n)
        return easeOut(((age - start) / (1f - 0.35f)).coerceIn(0f, 1f)).coerceAtLeast(0f)
    }

    /**
     * Esqueleto da mão pequenininho (uns 60dp), com a ponta do indicador no ponto (ax, ay).
     * A mão fica embaixo do cursor, como o ícone de "mãozinha" de um mouse.
     */
    private fun drawHand(canvas: Canvas, p: FloatArray, ax: Float, ay: Float, col: Int, strength: Float) {
        if (p.size < 42) return
        val camAspect = 0.75f // câmera da frente em pé (largura/altura)
        val hx = (p[16] - p[0]) * camAspect; val hy = p[17] - p[1]
        val handLen = max(hypot(hx, hy), 1e-3f)
        val k = 62 * dp / handLen
        fun sx(i: Int) = ax + (p[i * 2] - p[16]) * camAspect * k
        fun sy(i: Int) = ay + (p[i * 2 + 1] - p[17]) * k
        glow.style = Paint.Style.STROKE
        glow.strokeWidth = 4 * dp
        glow.strokeCap = Paint.Cap.ROUND
        color(glow, col, (70 * strength).toInt())
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.6f * dp
        paint.strokeCap = Paint.Cap.ROUND
        color(col, (220 * strength).toInt())
        var i = 0
        while (i < bones.size) {
            val a = bones[i]
            val b = bones[i + 1]
            canvas.drawLine(sx(a), sy(a), sx(b), sy(b), glow)
            canvas.drawLine(sx(a), sy(a), sx(b), sy(b), paint)
            i += 2
        }
        paint.strokeCap = Paint.Cap.BUTT
        paint.style = Paint.Style.FILL
        for (j in 0 until 21) {
            if (j == 8) continue
            color(if (j == 4) white else col, (230 * strength).toInt())
            canvas.drawCircle(sx(j), sy(j), 1.6f * dp, paint)
        }
    }
}
